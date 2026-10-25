package com.knowledgehub.document.dto;

import java.time.Instant;

/**
 * 下载链接。
 *
 * 为什么返回 URL 而不直接把文件流给客户端：
 *   应用不转发文件字节，省掉一次"下载 → 再上传"的带宽与内存开销，
 *   大文件也不会占用应用线程。代价是 URL 本身成了能力凭证：
 *   任何人在有效期内拿到它就能下载，不经过我们的权限校验。
 *   所以有效期必须短（默认 5 分钟），并且绝不能写进日志。
 *
 * 为什么附带 expiresAt：
 *   前端可以据此判断"链接快过期了，先重新请求再跳转"，
 *   避免用户点了下载却看到一个 S3 的 AccessDenied XML 页面。
 */
public record DownloadUrlView(
        String url,
        Instant expiresAt) {
}
