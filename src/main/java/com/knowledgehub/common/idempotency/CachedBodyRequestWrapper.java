package com.knowledgehub.common.idempotency;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * 把请求体缓存进内存，允许被读两次（过滤器读一次算摘要，控制器再读一次做反序列化）。
 *
 * 为什么必须有这个东西：
 *   Servlet 的请求体是"一次性"的流。过滤器里 readAllBytes() 之后，
 *   控制器再调 @RequestBody 会读到空内容，报
 *   "Required request body is missing" —— 而这个错误看起来与幂等毫无关系，
 *   会让人以为是自己把接口签名改坏了。
 *   HttpServletRequestWrapper 的作用就是"包一层，把流换成可重复读的"。
 *
 * 为什么只在"长度已知且不大"时用它：
 *   本类的构造前提是调用方已经把整个 body 读进 byte[]。这对 JSON 请求
 *   （几百字节到几十 KB）没问题，对 20MB 的文件上传就是一次堆内存事故。
 *   所以过滤器只在 Content-Length 已知、且不超过配置上限、且不是 multipart 时才包装。
 *
 * 为什么不覆盖 getParameter*：
 *   本项目的接口全部是 @RequestBody + JSON，没有 application/x-www-form-urlencoded
 *   的表单提交。表单请求的参数解析会消费掉输入流，那时本类需要额外实现
 *   parseParameters 的转发逻辑。V2 若引入表单接口，这里要补。
 */
public class CachedBodyRequestWrapper extends HttpServletRequestWrapper {

    private final byte[] body;

    public CachedBodyRequestWrapper(HttpServletRequest request, byte[] body) {
        super(request);
        this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() {
        return new ByteArrayServletInputStream(body);
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(
                new ByteArrayInputStream(body), charset()));
    }

    /**
     * 长度必须跟着改。
     *
     * 不覆盖的话，下游读到的是原始请求的 Content-Length。
     * 两者一致时看不出问题，但一旦有人在过滤器里对 body 做了改写
     * （比如压缩、截断），下游就会按错误的长度读——表现是截断或阻塞等待。
     * 这里保持一致，是为了让"包装后的请求"在所有观察角度下都与真实内容相同。
     */
    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    private Charset charset() {
        String encoding = getCharacterEncoding();
        if (encoding == null || encoding.isBlank()) {
            // 与 Spring 的默认一致：没有显式声明编码时按 UTF-8 解析。
            // 用平台默认编码会让同一份代码在 Windows（GBK）与 Linux（UTF-8）上
            // 得到不同结果，中文请求体在本地好好的、上线变乱码。
            return StandardCharsets.UTF_8;
        }
        return Charset.forName(encoding);
    }

    /**
     * 基于 byte[] 的输入流。
     *
     * isReady 恒为 true、isFinished 依据剩余量：本项目的过滤器不注册 ReadListener
     * （没有异步读的需求），这两个方法只是 Servlet 3.1 接口要求实现的。
     * 但也不能乱填——若将来有人在这里用异步读，isReady=false 会让容器挂住。
     */
    private static final class ByteArrayServletInputStream extends ServletInputStream {

        private final ByteArrayInputStream delegate;

        private ByteArrayServletInputStream(byte[] body) {
            this.delegate = new ByteArrayInputStream(body);
        }

        @Override
        public int read() {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
            return delegate.read(b, off, len);
        }

        @Override
        public boolean isFinished() {
            return delegate.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException(
                    "async read is not supported by CachedBodyRequestWrapper");
        }
    }
}
