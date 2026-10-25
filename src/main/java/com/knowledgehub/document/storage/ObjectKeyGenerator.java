package com.knowledgehub.document.storage;

import com.knowledgehub.document.enums.DocumentType;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 生成对象存储的 key。
 *
 * 格式：kb/{kbId}/{32 位随机十六进制}.{ext}
 * 例：  kb/42/6f1c0b9e4d7a4c9b8e2f1a3d5c7b9e0f.pdf
 *
 * 为什么用随机 UUID 而不是原始文件名：
 *   1) 路径穿越：文件名里可以有 `../../etc/passwd`，虽然 MinIO 会把 key 当字符串，
 *      但任何"用用户输入拼路径"的代码都是安全隐患，不如从根上不给机会；
 *   2) 覆盖：两个用户传同名文件（"需求.pdf"）会互相覆盖，
 *      而且这种覆盖是静默的 —— 后传的赢，前一个人的文件直接消失；
 *   3) 枚举：可预测的 key 让攻击者能在拿到一个签名 URL 后猜测其他文档的位置；
 *   4) 编码：中文、空格、`#`、`?` 在 URL 里都要转义，随机十六进制没有这个问题。
 *   原始文件名保存在 documents.name 里，用于展示与下载时的 Content-Disposition，
 *   两个职责分开，互不干扰。
 *
 * 为什么保留 kb/{kbId}/ 前缀（不完全是随机）：
 *   删除知识库时要清理它下面的所有对象，有前缀就只需要按前缀批量删除；
 *   全随机 key 就得依赖数据库里的 key 列表逐条删，一旦 DB 与存储不一致就删不干净。
 *   前缀里只有数字 id，不泄露任何敏感信息。
 *
 * 为什么不加日期层级（如 kb/42/2026/10/）：
 *   对象存储没有目录，日期前缀不会提升任何性能，只会让"按知识库前缀删除"
 *   变成"按多层前缀删除"，反而多一层遍历。日期信息在 created_at 里已经有了。
 */
@Component
public class ObjectKeyGenerator {

    /**
     * 32 位十六进制 = UUID 去掉横线，128 位随机。
     * 用 UUID.randomUUID() 而不是 SecureRandom 自拼：前者基于 SecureRandom 实现，
     * 且不会有人写出"用 Math.random 生成 key"这种可预测的实现。
     */
    public String generate(Long kbId, DocumentType type) {
        String random = UUID.randomUUID().toString().replace("-", "");
        return "kb/" + kbId + "/" + random + "." + type.extension();
    }
}
