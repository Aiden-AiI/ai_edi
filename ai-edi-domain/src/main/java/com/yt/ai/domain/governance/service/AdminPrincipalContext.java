package com.yt.ai.domain.governance.service;

import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import java.util.Optional;

/** 当前请求认证主体上下文（由 AdminAccessFilter 写入并在 finally 清理）。 */
public final class AdminPrincipalContext {

    private static final ThreadLocal<AdminPrincipal> CURRENT = new ThreadLocal<>();

    private AdminPrincipalContext() {}

    public static void set(AdminPrincipal principal) {
        if (principal == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(principal);
        }
    }

    public static Optional<AdminPrincipal> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static void clear() {
        CURRENT.remove();
    }
}
