package io.dataease.fork.context;

/**
 * 控制 MyBatis 数据权限拦截器是否临时跳过（定时任务、inner API 等场景）。
 */
public final class DataPermissionContext {

    private static final ThreadLocal<Boolean> DISABLED = new ThreadLocal<>();

    private DataPermissionContext() {
    }

    public static void disableFilter() {
        DISABLED.set(Boolean.TRUE);
    }

    public static void clear() {
        DISABLED.remove();
    }

    public static boolean isFilterDisabled() {
        return Boolean.TRUE.equals(DISABLED.get());
    }
}
