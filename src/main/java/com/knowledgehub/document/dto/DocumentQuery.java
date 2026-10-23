package com.knowledgehub.document.dto;

import com.knowledgehub.common.api.PageQuery;

/**
 * 文档列表查询参数。
 *
 * status 为什么是 String 而不是 DocumentStatus：
 *   绑定枚举时若传入未知值，Spring 会抛 MethodArgumentTypeMismatchException，
 *   被全局处理器翻译成一条不指明字段的错误信息。用 String 接收后在 Service 里
 *   显式校验，可以返回"status 只支持 X/Y/Z"这样能直接指导前端的错误。
 */
public class DocumentQuery extends PageQuery {

    /** 可选的状态过滤，取值必须是 DocumentStatus 的枚举名 */
    private String status;

    /** 可选的名称模糊匹配 */
    private String keyword;

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getKeyword() {
        return keyword;
    }

    public void setKeyword(String keyword) {
        this.keyword = keyword;
    }
}
