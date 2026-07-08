package io.dataease.fork.context;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 当前请求用户与平台数据权限上下文，由 PlatformTokenFilter 写入，DataPermissionInterceptor 读取。
 */
public final class ForkUserContext {

    private static final ThreadLocal<Context> CONTEXT = new ThreadLocal<>();

    private ForkUserContext() {
    }

    public static void set(
            String userId,
            String username,
            Set<String> source,
            Set<String> resource,
            boolean isAll) {
        CONTEXT.set(new Context(userId, username, source, resource, isAll));
    }

    public static Context get() {
        return CONTEXT.get();
    }

    public static void clear() {
        CONTEXT.remove();
    }

    public static void setSkipPermission(boolean skip) {
        Context ctx = CONTEXT.get();
        if (ctx != null) {
            CONTEXT.set(new Context(ctx.userId, ctx.username, ctx.source, ctx.resource, ctx.isAll, skip));
        }
    }

    public static class Context {
        public final String userId;
        public final String username;
        public final Set<String> source;
        public final Set<String> resource;
        public final boolean isAll;
        public final boolean skipPermission;

        Context(String userId, String username, Set<String> source, Set<String> resource, boolean isAll) {
            this(userId, username, source, resource, isAll, false);
        }

        Context(
                String userId,
                String username,
                Set<String> source,
                Set<String> resource,
                boolean isAll,
                boolean skipPermission) {
            this.userId = userId;
            this.username = username;
            this.source = Collections.unmodifiableSet(new HashSet<>(source));
            this.resource = Collections.unmodifiableSet(new HashSet<>(resource));
            this.isAll = isAll;
            this.skipPermission = skipPermission;
        }
    }
}
