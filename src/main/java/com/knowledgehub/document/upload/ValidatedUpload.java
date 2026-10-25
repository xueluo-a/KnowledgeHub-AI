package com.knowledgehub.document.upload;

import com.knowledgehub.document.enums.DocumentType;

/**
 * 通过校验的上传文件描述。
 *
 * 为什么用 record 返回而不是让 validate 直接改传入的对象：
 *   校验的产物有三个（归一化后的文件名、识别出的类型、实际字节数），
 *   三者必须来自同一次校验，否则调用方可能拿 A 次的文件名配 B 次的类型。
 *   一个不可变对象把这三者绑在一起，调用方没有机会拼错。
 */
public record ValidatedUpload(
        String filename,
        DocumentType type,
        long size) {
}
