package com.knowledgehub.document.controller;

import com.knowledgehub.auth.security.UserPrincipal;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.api.PageResult;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.dto.DocumentCreateRequest;
import com.knowledgehub.document.dto.DocumentQuery;
import com.knowledgehub.document.dto.DocumentView;
import com.knowledgehub.document.dto.DownloadUrlView;
import com.knowledgehub.document.service.DocumentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 文档接口。
 *
 * 路径设计：
 *   集合类接口挂在知识库下（/kbs/{kbId}/documents）——文档在语义上属于某个库，
 *   路径里带上 kbId，鉴权时不需要额外解析，看路径就知道要校验哪个库。
 *   单文档接口用扁平路径（/documents/{docId}）——docId 全局唯一，
 *   再套一层 kbId 只会让前端多传一个可能不一致的参数
 *   （传了别的库的 kbId 怎么办？还得额外校验两者是否匹配）。
 *
 * 本类没有任何 status 参数：
 *   "状态只由服务端推进"在接口形状上就成立了——客户端没有地方可以指定状态。
 *   唯一的例外是 /retry，它的目标状态写死在 Service 里。
 */
@RestController
@RequestMapping("/api/v1")
public class DocumentController {

    private final DocumentService documentService;

    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @PostMapping("/kbs/{kbId}/documents")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<DocumentView> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId,
            @Valid @RequestBody DocumentCreateRequest request) {
        return ApiResponse.success(
                documentService.create(currentUserId(principal), kbId, request));
    }

    @GetMapping("/kbs/{kbId}/documents")
    public ApiResponse<PageResult<DocumentView>> list(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId,
            @ModelAttribute DocumentQuery query) {
        return ApiResponse.success(
                documentService.list(currentUserId(principal), kbId, query));
    }

    @GetMapping("/documents/{docId}")
    public ApiResponse<DocumentView> get(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long docId) {
        return ApiResponse.success(documentService.get(currentUserId(principal), docId));
    }

    @DeleteMapping("/documents/{docId}")
    public ApiResponse<Void> delete(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long docId) {
        documentService.delete(currentUserId(principal), docId);
        return ApiResponse.success();
    }

    /**
     * 上传文件并创建文档。
     *
     * 为什么路径是 /documents/upload 而不是复用 POST /documents：
     *   两者语义不同：/documents 只登记元数据（JSON），/documents/upload 接收文件本体。
     *   同一个路径上按 Content-Type 分流（JSON vs multipart）技术上可行，
     *   但 Spring 需要两个 @PostMapping 加 consumes 条件，Swagger 里会显示成两个
     *   同名接口，前端也容易搞混"到底该发哪个"。分开路径，语义一目了然。
     *
     * consumes 显式声明为 multipart/form-data：
     *   不声明的话，一个错误的 Content-Type 会先进到方法里再解析失败，
     *   报错位置离真正的原因很远。声明之后由 Spring 在路由阶段就拒掉，回 415。
     */
    @PostMapping(
            value = "/kbs/{kbId}/documents/upload",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<DocumentView> upload(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long kbId,
            @RequestPart("file") MultipartFile file) {
        return ApiResponse.success(
                documentService.upload(currentUserId(principal), kbId, file));
    }

    /**
     * 获取文档的下载链接（预签名 URL）。
     *
     * 用 GET 而不是 POST：它是只读操作、可缓存，且幂等（重复调用只会拿到新的签名）。
     * 路径用 /download-url 明确表达"返回的是链接而不是文件流"——
     * 如果叫 /download 却返回 JSON，前端第一次接入时一定会困惑。
     */
    @GetMapping("/documents/{docId}/download-url")
    public ApiResponse<DownloadUrlView> downloadUrl(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long docId) {
        return ApiResponse.success(
                documentService.createDownloadUrl(currentUserId(principal), docId));
    }

    /**
     * 重试。用 POST 而不是 PUT：
     *   这个动作每次调用都会产生一次新的处理任务，不是幂等的"把状态设置成 X"。
     *   用 PUT 描述它会让调用方以为重复调用无害。
     */
    @PostMapping("/documents/{docId}/retry")
    public ApiResponse<DocumentView> retry(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long docId) {
        return ApiResponse.success(documentService.retry(currentUserId(principal), docId));
    }

    private static Long currentUserId(UserPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "no principal in context");
        }
        return principal.id();
    }
}
