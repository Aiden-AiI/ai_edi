package com.yt.ai.governance;

import com.yt.ai.config.RbacSettings;
import com.yt.ai.domain.governance.adapter.repository.IRbacRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.UserRoleBinding;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.RbacRole;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 管理台用户主体解析与角色绑定管理服务。 */
@Service
public class RbacService {

    public static final String TOKEN_ACCOUNT = "token-admin";
    public static final String LOCAL_DEV_ACCOUNT = "local-dev";

    private final IRbacRepository repository;
    private final RbacSettings settings;

    public RbacService(IRbacRepository repository, RbacSettings settings) {
        this.repository = repository;
        this.settings = settings;
    }

    public AdminPrincipal resolveOaPrincipal(String account, String displayName) {
        return resolveSessionPrincipal(account, displayName, "OA_SESSION");
    }

    public AdminPrincipal resolveSessionPrincipal(String account, String displayName, String authSource) {
        String cleanAccount = Objects.toString(account, "").trim();
        String source = (authSource == null || authSource.isBlank()) ? "OA_SESSION" : authSource.trim();
        UserRoleBinding binding = cleanAccount.isEmpty()
                ? null
                : repository.find(RbacModels.DEFAULT_ORG_ID, cleanAccount).orElse(null);
        // 仅 OA 会话允许走可选迁移默认伙伴范围；本地账号未绑定一律 Fail-Closed 空集合
        Set<String> unboundScopes = "OA_SESSION".equals(source) ? settings.unboundDefaultScopeSet() : Set.of();
        var resolved = RbacPolicy.resolveRole(
                cleanAccount, binding, settings.bootstrapAdminSet(), settings.getDefaultRole(), unboundScopes);
        return new AdminPrincipal(
                RbacModels.DEFAULT_ORG_ID,
                cleanAccount,
                displayName == null || displayName.isBlank() ? cleanAccount : displayName,
                resolved.role(),
                resolved.partnerScopes(),
                source);
    }

    public AdminPrincipal resolveTokenPrincipal() {
        UserRoleBinding binding = repository.find(RbacModels.DEFAULT_ORG_ID, TOKEN_ACCOUNT).orElse(null);
        if (binding != null) {
            return new AdminPrincipal(
                    RbacModels.DEFAULT_ORG_ID,
                    TOKEN_ACCOUNT,
                    "API 访问令牌",
                    binding.role(),
                    RbacPolicy.normalizeScopes(binding.partnerScopes()),
                    "BEARER_TOKEN");
        }
        return new AdminPrincipal(
                RbacModels.DEFAULT_ORG_ID, TOKEN_ACCOUNT, "API 访问令牌", RbacRole.ADMIN, Set.of("*"), "BEARER_TOKEN");
    }

    public AdminPrincipal localDevPrincipal() {
        return new AdminPrincipal(
                RbacModels.DEFAULT_ORG_ID,
                LOCAL_DEV_ACCOUNT,
                "本地开发直连",
                RbacRole.ADMIN,
                Set.of("*"),
                "LOCAL_DEV");
    }

    public List<UserRoleBinding> listBindings() {
        return repository.list(RbacModels.DEFAULT_ORG_ID);
    }

    public UserRoleBinding saveBinding(
            String account, RbacRole role, List<String> partnerScopes, String operatorAccount) {
        String clean = Objects.toString(account, "").trim();
        if (clean.isEmpty() || clean.length() > 128) {
            throw new IllegalArgumentException("账号不能为空且长度不超过128字符");
        }
        if (role == null) {
            throw new IllegalArgumentException("角色不能为空");
        }
        List<String> normalized = List.copyOf(RbacPolicy.normalizeScopes(partnerScopes));
        if (clean.equals(operatorAccount) && role != RbacRole.ADMIN) {
            throw new IllegalArgumentException("不能将当前登录的管理员自身降级为非管理员角色");
        }
        var next = new UserRoleBinding(
                RbacModels.DEFAULT_ORG_ID,
                clean,
                role,
                normalized,
                Objects.toString(operatorAccount, "system"),
                System.currentTimeMillis());
        return repository.upsert(next);
    }

    public void deleteBinding(String account, String operatorAccount) {
        String clean = Objects.toString(account, "").trim();
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("账号不能为空");
        }
        if (clean.equals(operatorAccount)) {
            throw new IllegalArgumentException("不能移除当前登录管理员自身的角色配置");
        }
        repository.delete(RbacModels.DEFAULT_ORG_ID, clean);
    }

    public List<String> permissions(RbacRole role) {
        return PermissionCode.permissionsOf(role).stream().map(Enum::name).sorted().toList();
    }
}
