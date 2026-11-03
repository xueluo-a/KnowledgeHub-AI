package com.knowledgehub.evaluation.dataset;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.evaluation.config.EvaluationProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从 YAML 加载评测集，并在加载期把"能静态发现的问题"全部发现掉。
 *
 * 为什么要在加载期做这么重的校验（而不是等跑到某一题再报错）：
 *   一次评测要跑 60 次检索，开生成阶段还要 60 次付费模型调用，耗时几分钟。
 *   如果第 47 题的 excerpt 写错了，等到那时才发现，前面 46 次调用全是浪费，
 *   而且报告会半真半假——最难查的那种结果。
 *   把"片段是否存在且唯一""题型与证据是否匹配""语料是否齐"这些纯静态检查
 *   全部前移到加载期，错的题集根本跑不起来，也就不会产出错的数字。
 *
 * 为什么用 snakeyaml 手工映射，而不是引 jackson-dataformat-yaml 直接反序列化成 record：
 *   snakeyaml 本来就在 classpath 上（Spring Boot 解析 application.yml 就用它），
 *   零新增依赖。代价是字段映射要手写约 60 行，好处是校验逻辑可以写在同一处、
 *   错误信息能指明"哪一题的哪个字段"。如果直接用 Jackson 反序列化，
 *   缺字段的表现是一句"missing creator property"，对改题的人毫无帮助；
 *   而且 Jackson 默认忽略未知字段，字段名写错（excerpts 写成 excerpt）
 *   会静默变成空列表。这里刻意选择了"手写 + 严格"。
 *
 * 为什么不做缓存：
 *   题集文件 30KB，解析耗时毫秒级，一次评测只加载一次。加缓存的唯一收益是
 *   省下这几毫秒，代价是"改了文件要重启才生效"——而快速迭代题集正是本周
 *   要支持的工作方式（见 EvaluationProperties.datasetLocation 的注释）。
 */
@Component
public class EvaluationDatasetLoader {

    private static final Logger log = LoggerFactory.getLogger(EvaluationDatasetLoader.class);

    /** excerpt 的下限。短于这个长度几乎必然在文档里重复出现，等于没标。 */
    private static final int MIN_EXCERPT_CHARS = 8;

    /** excerpt 的上限。太长的片段更容易跨段，而且不增加判别力。 */
    private static final int MAX_EXCERPT_CHARS = 200;

    /** 题干长度上限，与 retrieval.dto.RetrievalQuery 的 @Size(max = 500) 对齐。 */
    private static final int QUESTION_MAX_CHARS = 500;

    private final ResourceLoader resourceLoader;

    private final EvaluationProperties properties;

    public EvaluationDatasetLoader(
            ResourceLoader resourceLoader,
            EvaluationProperties properties) {
        this.resourceLoader = resourceLoader;
        this.properties = properties;
    }

    /**
     * 加载并校验题集。任何不合法都抛 EVALUATION_DATASET_INVALID（422）。
     *
     * @return 已校验的题集，含内容哈希
     */
    public EvaluationDataset load() {
        Resource resource = resourceLoader.getResource(properties.getDatasetLocation());
        if (!resource.exists()) {
            throw invalid("题集文件不存在: " + properties.getDatasetLocation());
        }

        byte[] raw = readBytes(resource);
        String hash = sha256(raw);

        Map<String, Object> root = parseYaml(raw);
        // 字段名就叫 dataset，与落库的 evaluation_runs.dataset 列、题集文件里的键三者一致。
        // 不叫 name 是为了在 YAML 里读起来是"这份数据集叫什么"，
        // 而不是一句孤零零的 name: ——题集文件是给人改的，键名要自解释。
        String name = requireString(root, "dataset");
        String description = optionalString(root, "description", "");
        List<String> corpus = requireStringList(root, "corpus");

        if (corpus.isEmpty()) {
            throw invalid("corpus 列表为空，无法校验 ground truth 片段");
        }

        // 语料正文只读一次：后面每道题的每个 excerpt 都要在它上面做出现次数统计。
        // 7 篇共 8KB，全读进内存比"每题重新打开文件"快几个数量级。
        Map<String, String> corpusText = loadCorpusText(corpus);

        List<EvaluationCase> cases = parseCases(root, corpus, corpusText);
        if (cases.size() > properties.getMaxCases()) {
            throw invalid("题目数量 " + cases.size()
                    + " 超过上限 knowledgehub.evaluation.max-cases="
                    + properties.getMaxCases());
        }

        EvaluationDataset dataset =
                new EvaluationDataset(name, description, corpus, cases, hash);
        log.info("evaluation dataset loaded: name={}, cases={}, corpus={}, byCategory={}, hash={}",
                name, dataset.size(), corpus.size(), dataset.countByCategory(),
                hash.substring(0, 12));
        return dataset;
    }

    // ------------------------------------------------------------------
    // 解析
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseYaml(byte[] raw) {
        Object loaded;
        try (InputStream in = new ByteArrayInputStream(raw)) {
            loaded = new Yaml().load(in);
        } catch (IOException | RuntimeException e) {
            // YAML 语法错误常常带行号，原样带出去才对改题的人有用
            throw invalid("YAML 解析失败: " + e.getMessage());
        }
        if (!(loaded instanceof Map)) {
            throw invalid("题集根节点必须是映射");
        }
        return (Map<String, Object>) loaded;
    }

    private List<EvaluationCase> parseCases(
            Map<String, Object> root,
            List<String> corpus,
            Map<String, String> corpusText) {

        Object node = root.get("cases");
        if (!(node instanceof List<?> list) || list.isEmpty()) {
            throw invalid("cases 必须是非空列表");
        }

        List<EvaluationCase> cases = new ArrayList<>(list.size());
        Set<String> seenIds = new HashSet<>();

        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> rawCase)) {
                throw invalid("第 " + (i + 1) + " 道题不是映射");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) rawCase;

            String id = requireString(map, "id");
            String where = "第 " + (i + 1) + " 题(" + id + ")";
            if (!seenIds.add(id)) {
                throw invalid(where + ": id 重复。id 是跨运行对比同一道题的唯一依据，必须唯一");
            }

            EvaluationCategory category;
            try {
                category = EvaluationCategory.parse(optionalString(map, "category", null));
            } catch (BusinessException e) {
                throw invalid(where + ": " + e.getMessage());
            }

            String question = requireString(map, "question");
            if (question.length() > QUESTION_MAX_CHARS) {
                // RetrievalQuery 上有 @Size(max = 500)，但那只在 Controller 边界生效；
                // 评测是直接构造 RetrievalQuery 调 Service，绕过了参数校验。
                // 在这里拦住，避免超长题干（其实是"把一段文档当问题"）悄悄进去，
                // 让 BM25 的分词结果失去意义、指标变得无法解释。
                throw invalid(where + ": 题干长度 " + question.length()
                        + " 超过 " + QUESTION_MAX_CHARS + " 字符上限");
            }
            List<Evidence> evidence = parseEvidence(map, corpus, corpusText, where);

            if (category.scoreable() && evidence.isEmpty()) {
                throw invalid(where + ": 题型 " + category
                        + " 需要 ground truth，但 evidence 为空。"
                        + "没有 ground truth 就无法算 Recall/MRR，"
                        + "这样的题只会污染分母");
            }
            if (!category.scoreable() && !evidence.isEmpty()) {
                throw invalid(where + ": 题型 " + category
                        + " 不应带 evidence。它不参与 Recall/MRR，"
                        + "写上的片段只会让人误以为它会参与指标");
            }

            cases.add(new EvaluationCase(id, category, question, evidence));
        }
        return cases;
    }

    private List<Evidence> parseEvidence(
            Map<String, Object> map,
            List<String> corpus,
            Map<String, String> corpusText,
            String where) {

        Object node = map.get("evidence");
        if (node == null) {
            return List.of();
        }
        if (!(node instanceof List<?> list)) {
            throw invalid(where + ": evidence 必须是列表");
        }

        List<Evidence> evidence = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> raw)) {
                throw invalid(where + ": evidence 的每一项必须是 {document, excerpt} 映射");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> ev = (Map<String, Object>) raw;
            String document = requireString(ev, "document");
            String excerpt = requireString(ev, "excerpt");

            if (!corpus.contains(document)) {
                throw invalid(where + ": 引用的文档 " + document
                        + " 不在 corpus 列表里。题集的 corpus 段必须列出参与评测的全部语料");
            }
            if (excerpt.length() < MIN_EXCERPT_CHARS || excerpt.length() > MAX_EXCERPT_CHARS) {
                throw invalid(where + ": excerpt 长度 " + excerpt.length()
                        + " 超出 [" + MIN_EXCERPT_CHARS + ", " + MAX_EXCERPT_CHARS + "] 范围: " + excerpt);
            }
            if (excerpt.contains("\n") || excerpt.contains("\r")) {
                throw invalid(where + ": excerpt 含换行。跨行的片段会被切进两个 chunk，"
                        + "两边都不包含完整片段，这道题永远 resolved=false: " + excerpt);
            }

            String text = corpusText.get(document);
            int hits = countOccurrences(text, excerpt);
            if (hits == 0) {
                throw invalid(where + ": 片段在 " + document + " 中找不到。"
                        + "excerpt 必须从语料里逐字复制（注意全角/半角空格与标点）: " + excerpt);
            }
            if (hits > 1) {
                throw invalid(where + ": 片段在 " + document + " 中出现 " + hits
                        + " 次。相关 chunk 集合会因此虚高、Recall 被人为抬高，"
                        + "请换一段在文中唯一的文字: " + excerpt);
            }

            evidence.add(new Evidence(document, excerpt));
        }
        return evidence;
    }

    /**
     * 读语料正文，并顺手校验"题集声明的语料都确实存在"。
     *
     * 为什么这里不校验"目录里有多余文件"：
     *   多余文件不影响任何指标——它只是没被题集引用而已，可能是下一篇要用的语料。
     *   报错会让人为了"过检查"而删掉有用的文件。
     */
    private Map<String, String> loadCorpusText(List<String> corpus) {
        Map<String, String> text = new LinkedHashMap<>(corpus.size());
        for (String name : corpus) {
            String location = trimTrailingSlash(properties.getCorpusLocation()) + "/" + name;
            Resource resource = resourceLoader.getResource(location);
            if (!resource.exists()) {
                throw invalid("语料文件不存在: " + location
                        + "。题集引用了它，但 " + properties.getCorpusLocation()
                        + " 下找不到，评测会拿不到 ground truth");
            }
            text.put(name, new String(readBytes(resource), StandardCharsets.UTF_8));
        }
        return text;
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private static String trimTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    /**
     * 统计子串出现次数（不重叠）。
     *
     * 为什么不用 String.split 或正则：excerpt 来自用户写的 YAML，
     * 可能含正则元字符（"（"、"[]"、"$"），直接当正则会抛 PatternSyntaxException
     * 或者匹配出完全不同的东西。indexOf 逐次推进是最不容易出错的写法。
     */
    private static int countOccurrences(String text, String needle) {
        if (text == null || needle == null || needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int from = 0;
        while (true) {
            int idx = text.indexOf(needle, from);
            if (idx < 0) {
                break;
            }
            count++;
            from = idx + needle.length();
        }
        return count;
    }

    private static byte[] readBytes(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw invalid("读取资源失败: " + resource.getDescription() + " - " + e.getMessage());
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            // Java 规范保证 SHA-256 一定存在；真出现说明 JRE 是残缺的
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String requireString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw invalid("缺少必填字段 " + key + "，或它不是非空字符串");
        }
        return s.trim();
    }

    private static String optionalString(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    private static List<String> requireStringList(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof List<?> list)) {
            throw invalid(key + " 必须是列表");
        }
        List<String> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item == null) {
                continue;
            }
            String s = String.valueOf(item).trim();
            if (!s.isEmpty()) {
                result.add(s);
            }
        }
        return result;
    }

    private static BusinessException invalid(String detail) {
        // 这条 message 会直接返回给调用方（评测接口仅 ADMIN 可调），
        // 所以写得越具体越好——它唯一的读者就是需要去改题集的人。
        return new BusinessException(ErrorCode.EVALUATION_DATASET_INVALID, detail);
    }
}
