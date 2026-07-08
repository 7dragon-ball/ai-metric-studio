package io.dataease.fork.context;

public final class ForkRequestContext {

    private static final ThreadLocal<String> TENANT_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> USERNAME = new ThreadLocal<>();
    private static final ThreadLocal<Integer> LEVEL = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> AUTHENTICATED = new ThreadLocal<>();

    private ForkRequestContext() {
    }

    public static void setTenantId(String tenantId) {
        TENANT_ID.set(tenantId);
    }

    public static String getTenantId() {
        return TENANT_ID.get();
    }

    public static void setUsername(String username) {
        USERNAME.set(username);
    }

    public static String getUsername() {
        return USERNAME.get();
    }

    public static void setLevel(int level) {
        LEVEL.set(level);
    }

    public static int getLevel() {
        Integer level = LEVEL.get();
        return level != null ? level : 0;
    }

    public static void markAuthenticated() {
        AUTHENTICATED.set(Boolean.TRUE);
    }

    public static boolean isAuthenticated() {
        return Boolean.TRUE.equals(AUTHENTICATED.get());
    }

    public static void clear() {
        TENANT_ID.remove();
        USERNAME.remove();
        LEVEL.remove();
        AUTHENTICATED.remove();
    }
}
