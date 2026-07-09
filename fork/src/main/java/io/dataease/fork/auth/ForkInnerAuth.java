package io.dataease.fork.auth;

/**
 * Metric Studio 与 ai-platform 服务间 Inner API 共享密钥（固定值，双方代码保持一致）。
 */
public final class ForkInnerAuth {

    public static final String INNER_SECRET_HEADER = "X-Inner-Secret";

    public static final String INNER_SECRET = "Yq&metric_inner_2026ns";

    private ForkInnerAuth() {
    }
}
