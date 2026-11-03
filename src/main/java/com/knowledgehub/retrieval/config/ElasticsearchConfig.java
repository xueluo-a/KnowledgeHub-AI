package com.knowledgehub.retrieval.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import org.apache.http.HttpHost;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.elasticsearch.client.RestClient;
import org.elasticsearch.client.RestClientBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Elasticsearch 客户端装配。
 *
 * 为什么要两层 Bean（RestClient + ElasticsearchClient）：
 *   elasticsearch-java 是"协议层"——它把 Java 的 builder 调用序列化成 HTTP 请求；
 *   真正发请求的是底层的 RestClient。超时、认证、连接池这些参数全在 RestClient 上，
 *   必须单独持有它才能配置。只暴露 ElasticsearchClient 的话，超时就只能用默认值，
 *   而默认的 30 秒连接超时会让 ES 宕机时前端一直转圈（见 RetrievalProperties 里
 *   3 秒超时的理由）。
 *
 * 为什么不加 @ConditionalOnProperty：
 *   第 7 周这里原本挂着 backend=elasticsearch 的条件，配合 memory 后端让"无 ES 环境"
 *   也能启动。第 8 周删掉了 memory 后端（测试改用 Testcontainers 起真实 ES），
 *   条件判断失去意义：留着它只会让人以为"还有另一个后端可选"。
 *   现在连不上 ES = 启动失败，这是正确的信号。
 *
 * 为什么用 JacksonJsonpMapper 而不是自带的 SimpleJsonpMapper：
 *   Jackson 与我们已有的 Jackson 依赖是同一套，record、LocalDateTime 这些类型的支持
 *   都已经被验证过。换另一个 JSON 实现等于引入第二套序列化规则，
 *   以后排查"字段为什么没传过去"要多考虑一层。
 */
@Configuration
public class ElasticsearchConfig {

    /**
     * 底层 HTTP 客户端。
     *
     * destroyMethod="close"：RestClient 持有 Apache HttpAsyncClient 的连接池与 IO 线程。
     * 不显式关闭的话，应用重启时旧连接会残留到 JVM 退出，本地反复重启会看到
     * 文件句柄持续增长。
     */
    @Bean(destroyMethod = "close")
    public RestClient elasticsearchRestClient(RetrievalProperties properties) {
        List<String> uris = properties.getElasticsearch().getUris();
        if (uris == null || uris.isEmpty()) {
            throw new IllegalStateException(
                    "knowledgehub.retrieval.elasticsearch.uris must not be empty");
        }

        HttpHost[] hosts = uris.stream().map(HttpHost::create).toArray(HttpHost[]::new);
        RestClientBuilder builder = RestClient.builder(hosts);

        builder.setRequestConfigCallback(config -> config
                .setConnectTimeout((int) properties.getElasticsearch().getConnectTimeout().toMillis())
                .setSocketTimeout((int) properties.getElasticsearch().getSocketTimeout().toMillis())
                .setConnectionRequestTimeout(
                        (int) properties.getElasticsearch().getConnectionRequestTimeout().toMillis()));

        String username = properties.getElasticsearch().getUsername();
        if (username != null && !username.isBlank()) {
            // 只在配了用户名时才挂认证：本项目 docker-compose 关了 xpack.security，
            // 无条件加认证头会让 ES 返回 401（关闭安全时它不认 Authorization 头）。
            CredentialsProvider credentialsProvider = new BasicCredentialsProvider();
            credentialsProvider.setCredentials(
                    AuthScope.ANY,
                    new UsernamePasswordCredentials(
                            username, properties.getElasticsearch().getPassword()));
            builder.setHttpClientConfigCallback(
                    httpClient -> httpClient.setDefaultCredentialsProvider(credentialsProvider));
        }

        return builder.build();
    }

    @Bean
    public ElasticsearchClient elasticsearchClient(RestClient restClient) {
        RestClientTransport transport = new RestClientTransport(restClient, new JacksonJsonpMapper());
        return new ElasticsearchClient(transport);
    }
}
