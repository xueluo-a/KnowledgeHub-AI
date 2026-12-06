package com.knowledgehub.support;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.lifecycle.Startables;

import java.time.Duration;
import java.util.stream.Stream;

/**
 * 集成测试基类：用 Testcontainers 起真实的 MySQL 8 / Elasticsearch 8 / MinIO / Redis 7。
 *
 * 为什么从 H2 + 内存替身换成真实容器（第 8 周的改动）：
 *   之前那套的目的只有一个——让 mvn test 零外部依赖。代价是测试跑的数据库、
 *   对象存储、检索引擎都不是生产用的那个：
 *     - H2 的 UPDATE 影响行数、唯一索引冲突、DATETIME(3) 精度与 MySQL 不完全一致，
 *       而本项目大量依赖"影响行数 == 1 表示抢到"这种语义（状态机 CAS、任务领取）；
 *     - 内存索引没有 BM25、没有 filter 缓存、没有 HNSW，测不出"权限过滤有没有生效"；
 *     - 内存对象存储不校验 key 规则、不校验 bucket 存在性。
 *   "测试通过"与"线上正确"之间隔着这些差异，而第 8 周要验证的恰恰是并发与版本一致性。
 *
 * 第 11 周加 Redis 的理由与上面一致（且更不可替代）：
 *   令牌桶与幂等的正确性全部依赖"原子执行"这个事实：
 *     - 令牌桶的正确性来自 Lua 在 Redis 里单线程执行，用内存 Map 模拟等于
 *       把被测的那一步换成自己写的、本来就不会有并发问题的版本；
 *     - SETNX 的语义（不存在才写）与过期时间行为，用 ConcurrentHashMap 模拟
 *       只会测出"我写了一个能跑的 Map"。
 *   所以这两块没有替身，只能起真容器。
 *   GenericContainer 直接用 redis 官方镜像：官方没有单独的 testcontainers-redis 模块，
 *   而引第三方模块（com.redis:testcontainers-redis）只为省这几行不值得。
 *
 * 为什么容器是 static final + static 块启动，而不是每个测试类各起一套：
 *   四个容器冷启动合计约 60~90 秒。30 多个测试类各起一套就是半小时，
 *   没人会愿意跑。静态单例让整个测试 JVM 共用一套，只有第一次访问时启动。
 *
 * 为什么用 @DynamicPropertySource 而不是写死 localhost:端口：
 *   Testcontainers 映射到宿主的端口是随机的。写死端口就必须固定端口，
 *   而固定端口在并发构建（或开发者本机已占该端口）时直接失败。
 *   动态属性把"容器实际端口"注入 Spring 环境，是无需人工介入的唯一正确做法。
 *
 * 前置条件：本机要能跑 Docker（Docker Desktop 或远端 DOCKER_HOST）。
 *   没有 Docker 时本基类的静态块会抛异常，所有子类一起失败——这是刻意的：
 *   宁可"跑不了"也不要"跑了一套和生产不一样的替代品还显示绿色"。
 */
@Tag("integration")
public abstract class IntegrationTestSupport {

    /**
     * 镜像版本与根目录 docker-compose.yml 保持一致。
     * 版本不一致时会出现"测试通过但线上建索引失败"（最常见的是 ES mapping 差异），
     * 所以这里刻意抄同一组版本号，而不是各自 latest。
     */
    private static final DockerImageName MYSQL_IMAGE = DockerImageName.parse("mysql:8.0");

    private static final DockerImageName ELASTICSEARCH_IMAGE =
            DockerImageName.parse("docker.elastic.co/elasticsearch/elasticsearch:8.17.8");

    private static final DockerImageName MINIO_IMAGE = DockerImageName.parse("minio/minio:latest");

    /** 测试桶名。与生产桶分开，避免误连生产环境时把测试数据写进去。 */
    protected static final String BUCKET = "knowledgehub-test";

    private static final String MINIO_ACCESS_KEY = "test-access-key";

    private static final String MINIO_SECRET_KEY = "test-secret-key";

    private static final int MINIO_PORT = 9000;

    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MYSQL_IMAGE)
            .withDatabaseName("knowledgehub")
            .withUsername("knowledgehub")
            .withPassword("knowledgehub")
            // 与生产 compose 的参数对齐：UTC 时区（本项目所有时间列按 UTC 存）、
            // utf8mb4（中文 chunk 正文与 emoji 必须靠它）。
            // MySQL 官方镜像的 entrypoint 允许参数以 "-" 开头，会自动补 mysqld。
            .withCommand(
                    "--default-time-zone=+00:00",
                    "--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_unicode_ci");

    private static final ElasticsearchContainer ELASTICSEARCH = new ElasticsearchContainer(ELASTICSEARCH_IMAGE)
            // 单节点 + 关安全：与 docker-compose 一致。
            // 不关安全的话客户端要配证书与用户名，测试配置会多出一堆与业务无关的参数。
            .withEnv("xpack.security.enabled", "false")
            .withEnv("discovery.type", "single-node")
            // 堆内存压到 512m：ES 默认按宿主内存的一半申请，CI 机器上常见 2g+，
            // 三个容器一起跑很容易把内存打满。测试数据量只有几十条 chunk，512m 足够。
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withStartupTimeout(Duration.ofMinutes(3));

    private static final GenericContainer<?> MINIO = new GenericContainer<>(MINIO_IMAGE)
            .withExposedPorts(MINIO_PORT)
            .withEnv("MINIO_ROOT_USER", MINIO_ACCESS_KEY)
            .withEnv("MINIO_ROOT_PASSWORD", MINIO_SECRET_KEY)
            .withCommand("server", "/data")
            // /minio/health/ready 在"进程起来了但还没准备好接请求"时返回非 200，
            // 比等端口可连更准确——否则第一次 putObject 会偶发 ConnectException。
            .waitingFor(Wait.forHttp("/minio/health/ready")
                    .forPort(MINIO_PORT)
                    .withStartupTimeout(Duration.ofMinutes(2)));

    private static final DockerImageName REDIS_IMAGE = DockerImageName.parse("redis:7");

    private static final int REDIS_PORT = 6379;

    /** 测试用的 Redis 密码。与生产一样设上，否则"密码配错"这条路径永远测不到。 */
    private static final String REDIS_PASSWORD = "knowledgehub-test";

    private static final GenericContainer<?> REDIS = new GenericContainer<>(REDIS_IMAGE)
            .withExposedPorts(REDIS_PORT)
            // 带 --requirepass 启动：如果测试用无密码实例，application.yml 里
            // REDIS_PASSWORD 那一行写错了也照样全绿，问题会留到部署时才出现。
            .withCommand("redis-server", "--requirepass", REDIS_PASSWORD)
            // 等日志而不是等端口：redis 端口可连时可能还在加载 RDB，
            // 此时第一条命令会被拒绝（LOADING），偶发失败。
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*", 1)
                    .withStartupTimeout(Duration.ofMinutes(1)));

    static {
        // deepStart 并行启动四个容器，比串行快一倍以上
        Startables.deepStart(Stream.of(MYSQL, ELASTICSEARCH, MINIO, REDIS)).join();

        // 桶不会自动创建：项目的 StorageConfig 明确把"建桶"划给部署步骤（见其类注释），
        // 测试里由测试自己承担这一步，正好复现了 compose 里 minio-init 容器的职责。
        createBucket();
    }

    private static void createBucket() {
        MinioClient client = MinioClient.builder()
                .endpoint(minioEndpoint())
                .credentials(MINIO_ACCESS_KEY, MINIO_SECRET_KEY)
                .build();
        try {
            boolean exists = client.bucketExists(
                    BucketExistsArgs.builder().bucket(BUCKET).build());
            if (!exists) {
                client.makeBucket(MakeBucketArgs.builder().bucket(BUCKET).build());
            }
        } catch (Exception e) {
            // 桶建不出来就不该继续跑测试：后面所有上传用例都会以 NoSuchBucket 失败，
            // 而那个异常信息离真正的原因（容器没起来）很远。在这里直接失败，堆栈最短。
            throw new IllegalStateException("failed to prepare MinIO bucket: " + BUCKET, e);
        }
    }

    protected static String minioEndpoint() {
        return "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(MINIO_PORT);
    }

    protected static String elasticsearchEndpoint() {
        return "http://" + ELASTICSEARCH.getHttpHostAddress();
    }

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);

        // 用 uris[0] 而不是 uris：List 类型的绑定要按索引键给，
        // 直接给一个 List 对象在 MapPropertySource 里会退化成字符串，绑不上 List<String>。
        registry.add("knowledgehub.retrieval.elasticsearch.uris[0]", IntegrationTestSupport::elasticsearchEndpoint);

        registry.add("knowledgehub.storage.endpoint", IntegrationTestSupport::minioEndpoint);
        registry.add("knowledgehub.storage.bucket", () -> BUCKET);
        registry.add("knowledgehub.storage.access-key", () -> MINIO_ACCESS_KEY);
        registry.add("knowledgehub.storage.secret-key", () -> MINIO_SECRET_KEY);

        // Redis：host / port 都要给。只给 uri 的话 Lettuce 的配置绑定走不到
        // spring.data.redis.host 那两个字段，连接会指向 application.yml 里的默认地址
        // （如 localhost:6380），表现是"测试里所有限流与缓存用例连接超时"。
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(REDIS_PORT));
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
    }
}
