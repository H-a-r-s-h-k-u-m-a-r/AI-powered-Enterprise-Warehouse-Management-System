package com.warehouseos.iam;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.audit.AuditLog;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;

@Service
@Profile("local")
@Transactional
public class IdentityDirectory {

    public enum RoleScope { GLOBAL, TENANT, WAREHOUSE }

    public record User(String id, String subject, String displayName, String kind, boolean enabled) {
    }

    public record Permission(String code, String name, boolean globalOnly) {
    }

    public record Role(String id, String code, String name, RoleScope scope, boolean systemRole,
            List<String> permissions) {
    }

    public record RoleGrant(String id, String userId, String roleId, String roleCode, String tenantId,
            String warehouseId) {
    }

    public record NewUser(@NotBlank @Size(max = 255) @Pattern(regexp = "\\S+") String subject,
            @NotBlank @Size(max = 120) String displayName) {
    }

    public record UserUpdate(@NotBlank @Size(max = 120) String displayName, @NotNull Boolean enabled) {
    }

    public record RoleWrite(@NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{0,39}") String code,
            @NotBlank @Size(max = 120) String name, @NotNull RoleScope scope,
            @NotNull @Size(max = 100) List<@NotBlank @Size(max = 80) String> permissions) {
    }

    public record GrantWrite(@NotNull @Positive Long roleId, @Positive Long tenantId, @Positive Long warehouseId) {
    }

    private static final String USER_FIELDS = "id, subject, display_name, kind, enabled";
    private static final RowMapper<User> USER_MAPPER = (row, rowNumber) -> new User(row.getString("id"),
            row.getString("subject"), row.getString("display_name"), row.getString("kind"), row.getBoolean("enabled"));
    private static final RowMapper<Role> ROLE_MAPPER = (row, rowNumber) -> new Role(row.getString("id"),
            row.getString("code"), row.getString("name"), RoleScope.valueOf(row.getString("scope")),
            row.getBoolean("system_role"), List.of((String[]) row.getArray("permissions").getArray()));
    private static final RowMapper<RoleGrant> GRANT_MAPPER = (row, rowNumber) -> new RoleGrant(row.getString("id"),
            row.getString("user_id"), row.getString("role_id"), row.getString("role_code"), row.getString("tenant_id"),
            row.getString("warehouse_id"));

    private static final String ROLE_FIELDS = """
            SELECT role.id, role.code, role.name, role.scope, role.system_role,
                 ARRAY(SELECT permission.code::text FROM iam.role_permission link
                       JOIN iam.permission_master permission ON permission.id = link.permission_id
                       WHERE link.role_id = role.id ORDER BY permission.code) AS permissions
            FROM iam.role_master role
            """;
    private static final String ROLE_FILTER = """
            WHERE strpos(lower(role.code), lower(?)) > 0 OR strpos(lower(role.name), lower(?)) > 0
            """;
    private static final String GRANT_FIELDS = """
            SELECT grant_role.id, grant_role.user_id, grant_role.role_id, role.code AS role_code,
                   grant_role.tenant_id, grant_role.warehouse_id
            FROM iam.user_role grant_role JOIN iam.role_master role ON role.id = grant_role.role_id
            WHERE grant_role.user_id = ?
            """;

    private final JdbcTemplate jdbc;
    private final SessionAccess access;
    private final ScopeDirectory scopes;
    private final AuditLog audit;
    private final String issuer;

    IdentityDirectory(JdbcTemplate jdbc, SessionAccess access, ScopeDirectory scopes, AuditLog audit,
            @Value("${warehouse.oidc.issuer}") String issuer) {
        this.jdbc = jdbc;
        this.access = access;
        this.scopes = scopes;
        this.audit = audit;
        this.issuer = issuer;
    }

    @Transactional(readOnly = true)
    public ResultPage<User> users(CatalogPagination pagination) {
        requireAdmin();
        var page = pagination.toPageRequest();
        var items = jdbc.query("SELECT " + USER_FIELDS + """
                 FROM iam.user_profile ORDER BY id LIMIT ? OFFSET ?
                """, USER_MAPPER, page.getPageSize(), page.getOffset());
        return ResultPage.of(items, page, count("SELECT count(*) FROM iam.user_profile"));
    }

    @Transactional(readOnly = true)
    public ResultPage<Role> roles(CatalogPagination pagination) {
        return roles(pagination, null);
    }

    @Transactional(readOnly = true)
    public ResultPage<Role> roles(CatalogPagination pagination, String query) {
        requireAdmin();
        var page = pagination.toPageRequest();
        String term = query == null ? "" : query.strip();
        var items = jdbc.query(ROLE_FIELDS + ROLE_FILTER + " ORDER BY role.code LIMIT ? OFFSET ?", ROLE_MAPPER,
                term, term, page.getPageSize(), page.getOffset());
        long total = jdbc.queryForObject("SELECT count(*) FROM iam.role_master role " + ROLE_FILTER,
                Long.class, term, term);
        return ResultPage.of(items, page, total);
    }

    @Transactional(readOnly = true)
    public List<Permission> permissions() {
        requireAdmin();
        return jdbc.query("SELECT code, name, global_only FROM iam.permission_master ORDER BY code",
                (row, rowNumber) -> new Permission(row.getString("code"), row.getString("name"),
                        row.getBoolean("global_only")));
    }

    public User createUser(NewUser input) {
        requireAdmin();
        User created = jdbc.queryForObject("""
                INSERT INTO iam.user_profile (issuer, subject, display_name)
                VALUES (?, ?, ?) RETURNING
                """ + USER_FIELDS, USER_MAPPER, issuer, input.subject(), input.displayName().strip());
        audit.change("CREATE", "USER", Long.parseLong(created.id()), Scope.global(), null, created);
        return created;
    }

    public User updateUser(long userId, UserUpdate input) {
        requireAdmin();
        User before = lockUser(userId);
        if (userId == access.actor().id() && !input.enabled()) {
            throw conflict("You cannot disable your own identity.");
        }
        User after = jdbc.queryForObject("""
                UPDATE iam.user_profile SET display_name = ?, enabled = ?, updated_at = clock_timestamp()
                WHERE id = ? RETURNING
                """ + USER_FIELDS, USER_MAPPER, input.displayName().strip(), input.enabled(), userId);
        audit.change("UPDATE", "USER", userId, Scope.global(), before, after);
        return after;
    }

    public Role createRole(RoleWrite input) {
        requireAdmin();
        var codes = checkedPermissions(input);
        long roleId = jdbc.queryForObject("""
                INSERT INTO iam.role_master (code, name, scope) VALUES (?, ?, ?) RETURNING id
                """, Long.class, input.code(), input.name().strip(), input.scope().name());
        savePermissions(roleId, codes);
        Role after = findRole(roleId);
        audit.change("CREATE", "ROLE", roleId, Scope.global(), null, after);
        return after;
    }

    public Role updateRole(long roleId, RoleWrite input) {
        requireAdmin();
        var codes = checkedPermissions(input);
        jdbc.queryForObject("SELECT count(*) FROM (SELECT id FROM iam.role_master WHERE id = ? FOR UPDATE) locked",
                Long.class, roleId);
        Role before = findRole(roleId);
        if (before.systemRole() || !before.code().equals(input.code()) || before.scope() != input.scope()) {
            throw conflict("System roles, role codes, and role scopes are fixed.");
        }
        jdbc.update("UPDATE iam.role_master SET name = ?, updated_at = clock_timestamp() WHERE id = ?",
                input.name().strip(), roleId);
        jdbc.update("DELETE FROM iam.role_permission WHERE role_id = ?", roleId);
        savePermissions(roleId, codes);
        Role after = findRole(roleId);
        audit.change("UPDATE", "ROLE", roleId, Scope.global(), before, after);
        return after;
    }

    @Transactional(readOnly = true)
    public List<RoleGrant> grants(long userId) {
        requireAdmin();
        requireUser(userId, false);
        return jdbc.query(GRANT_FIELDS + " ORDER BY grant_role.id", GRANT_MAPPER, userId);
    }

    public RoleGrant grant(long userId, GrantWrite input) {
        requireAdmin();
        lockUser(userId);
        Role role = findRole(input.roleId());
        Scope scope = targetScope(role.scope(), input);
        if (scope.tenantId() != null) {
            jdbc.update("INSERT INTO iam.user_tenant (user_id, tenant_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    userId, scope.tenantId());
        }
        if (scope.warehouseId() != null) {
            jdbc.update("""
                    INSERT INTO iam.user_warehouse (user_id, tenant_id, company_id, warehouse_id)
                    VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                    """, userId, scope.tenantId(), scope.companyId(), scope.warehouseId());
        }
        long id = jdbc.queryForObject("""
                INSERT INTO iam.user_role (user_id, role_id, scope, tenant_id, warehouse_id)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, Long.class, userId, input.roleId(), role.scope().name(), scope.tenantId(), scope.warehouseId());
        RoleGrant after = findGrant(userId, id);
        audit.change("GRANT", "USER_ROLE", id, scope, null, after);
        return after;
    }

    public void revoke(long userId, long grantId) {
        requireAdmin();
        lockUser(userId);
        RoleGrant before = findGrant(userId, grantId);
        if (userId == access.actor().id() && before.tenantId() == null) {
            throw conflict("You cannot revoke your own global role grants.");
        }
        Scope scope = before.warehouseId() != null ? scopes.warehouse(Long.parseLong(before.warehouseId()))
                : before.tenantId() != null ? Scope.tenant(Long.parseLong(before.tenantId())) : Scope.global();
        jdbc.update("DELETE FROM iam.user_role WHERE id = ? AND user_id = ?", grantId, userId);
        jdbc.update("""
                DELETE FROM iam.user_warehouse membership WHERE membership.user_id = ?
                AND NOT EXISTS (SELECT 1 FROM iam.user_role grant_role
                    WHERE grant_role.user_id = membership.user_id AND grant_role.warehouse_id = membership.warehouse_id)
                """, userId);
        jdbc.update("""
                DELETE FROM iam.user_tenant membership WHERE membership.user_id = ?
                AND NOT EXISTS (SELECT 1 FROM iam.user_role grant_role
                    WHERE grant_role.user_id = membership.user_id AND grant_role.tenant_id = membership.tenant_id)
                AND NOT EXISTS (SELECT 1 FROM iam.user_warehouse warehouse
                    WHERE warehouse.user_id = membership.user_id AND warehouse.tenant_id = membership.tenant_id)
                """, userId);
        audit.change("REVOKE", "USER_ROLE", grantId, scope, before, null);
    }

    private Scope targetScope(RoleScope scope, GrantWrite input) {
        return switch (scope) {
            case GLOBAL -> {
                if (input.tenantId() != null || input.warehouseId() != null) throw invalidScope();
                yield Scope.global();
            }
            case TENANT -> {
                if (input.tenantId() == null || input.warehouseId() != null) throw invalidScope();
                if (jdbc.queryForObject("SELECT count(*) FROM tenant.tenant_master WHERE id = ?",
                        Long.class, input.tenantId()) == 0) throw new CatalogNotFound("Tenant");
                yield Scope.tenant(input.tenantId());
            }
            case WAREHOUSE -> {
                if (input.warehouseId() == null) throw invalidScope();
                Scope warehouse = scopes.warehouse(input.warehouseId());
                if (input.tenantId() != null && !input.tenantId().equals(warehouse.tenantId())) throw invalidScope();
                yield warehouse;
            }
        };
    }

    private List<String> checkedPermissions(RoleWrite input) {
        var codes = input.permissions().stream().distinct().sorted().toList();
        var available = permissions();
        for (String code : codes) {
            Permission permission = available.stream().filter(candidate -> candidate.code().equals(code)).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown permission."));
            if (permission.globalOnly() && input.scope() != RoleScope.GLOBAL) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "A global permission requires a global role.");
            }
        }
        return codes;
    }

    private void savePermissions(long roleId, List<String> permissions) {
        for (String code : permissions) {
            jdbc.update("""
                    INSERT INTO iam.role_permission (role_id, permission_id)
                    SELECT ?, id FROM iam.permission_master WHERE code = ?
                    """, roleId, code);
        }
    }

    private Role findRole(long roleId) {
        return jdbc.query(ROLE_FIELDS + " WHERE role.id = ?", ROLE_MAPPER, roleId).stream().findFirst()
                .orElseThrow(() -> new CatalogNotFound("Role"));
    }

    private RoleGrant findGrant(long userId, long id) {
        return jdbc.query(GRANT_FIELDS + " AND grant_role.id = ?", GRANT_MAPPER, userId, id).stream()
                .findFirst().orElseThrow(() -> new CatalogNotFound("Role grant"));
    }

    private User lockUser(long userId) {
        return requireUser(userId, true);
    }

    private User requireUser(long userId, boolean lock) {
        return jdbc.query("SELECT " + USER_FIELDS + " FROM iam.user_profile WHERE id = ?"
                        + (lock ? " FOR UPDATE" : ""), USER_MAPPER, userId).stream()
                .findFirst().orElseThrow(() -> new CatalogNotFound("User"));
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private void requireAdmin() {
        access.require(SessionAccess.MANAGE_IAM, Scope.global());
    }

    private ResponseStatusException invalidScope() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a scope that matches the role.");
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
