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

    public static class Context {
        public final String userId;
        public final String username;
        public final Set<String> source;
        public final Set<String> resource;
        public final boolean isAll;

        Context(String userId, String username, Set<String> source, Set<String> resource, boolean isAll) {
            this.userId = userId;
            this.username = username;
            this.source = Collections.unmodifiableSet(new HashSet<>(source));
            this.resource = Collections.unmodifiableSet(new HashSet<>(resource));
            this.isAll = isAll;
        }
    }
}
