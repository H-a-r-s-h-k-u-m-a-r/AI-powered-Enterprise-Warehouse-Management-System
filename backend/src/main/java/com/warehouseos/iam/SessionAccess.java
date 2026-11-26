package com.warehouseos.iam;

import java.util.List;
import java.util.Objects;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

@Component
@Profile("local")
@RequestScope
public class SessionAccess {

    public static final String READ_CATALOG = "catalog.read";
    public static final String WRITE_CATALOG = "catalog.write";
    public static final String MANAGE_IAM = "iam.manage";
    public static final String READ_AUDIT = "audit.read";
    public static final String DENIED_SCOPE = "warehouse.deniedScope";

    public record Actor(long id, String displayName) {
    }

    public record Grant(String permission, Long tenantId, Long companyId, Long warehouseId) {

        public boolean covers(Scope scope) {
            return tenantId == null || Objects.equals(tenantId, scope.tenantId())
                    && (warehouseId == null || Objects.equals(warehouseId, scope.warehouseId()));
        }

        boolean sharesAncestor(Scope scope) {
            return covers(scope) || warehouseId != null && Objects.equals(tenantId, scope.tenantId())
                    && scope.warehouseId() == null
                    && (scope.companyId() == null || Objects.equals(companyId, scope.companyId()));
        }
    }

    private final JdbcTemplate jdbc;
    private final HttpServletRequest request;
    private Actor actor;
    private List<Grant> grants;

    SessionAccess(JdbcTemplate jdbc, HttpServletRequest request) {
        this.jdbc = jdbc;
        this.request = request;
    }

    public Actor actor() {
        Actor current = actorIfPresent();
        if (current == null) {
            throw new AccessDeniedException("An active WarehouseOS identity is required.");
        }
        return current;
    }

    public Actor actorIfPresent() {
        if (actor != null) {
            return actor;
        }
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken principal)) {
            return null;
        }
        var token = principal.getToken();
        actor = jdbc.query("""
                SELECT profile.id, profile.display_name
                FROM iam.user_profile profile
                LEFT JOIN iam.service_account service ON service.user_id = profile.id
                WHERE profile.issuer = ? AND profile.subject = ? AND profile.enabled
                  AND (profile.kind = 'PERSON' OR (service.enabled AND service.client_id = ?))
                """, (row, rowNumber) -> new Actor(row.getLong("id"), row.getString("display_name")),
                token.getClaimAsString("iss"), token.getSubject(), token.getClaimAsString("azp"))
                .stream().findFirst().orElse(null);
        return actor;
    }

    public Long securityActorId() {
        if (actor != null) {
            return actor.id();
        }
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken principal)) {
            return null;
        }
        var token = principal.getToken();
        return jdbc.queryForList("SELECT id FROM iam.user_profile WHERE issuer = ? AND subject = ?", Long.class,
                token.getClaimAsString("iss"), token.getSubject()).stream().findFirst().orElse(null);
    }

    public List<Grant> grants() {
        if (grants == null) {
            grants = jdbc.query("""
                    SELECT DISTINCT permission.code, grant_role.tenant_id, membership.company_id, grant_role.warehouse_id
                    FROM iam.user_role grant_role
                    JOIN iam.role_permission role_permission ON role_permission.role_id = grant_role.role_id
                    JOIN iam.permission_master permission ON permission.id = role_permission.permission_id
                    LEFT JOIN iam.user_warehouse membership
                        ON membership.user_id = grant_role.user_id AND membership.warehouse_id = grant_role.warehouse_id
                    WHERE grant_role.user_id = ? AND (NOT permission.global_only OR grant_role.scope = 'GLOBAL')
                    ORDER BY permission.code, grant_role.tenant_id, membership.company_id, grant_role.warehouse_id
                    """, (row, rowNumber) -> new Grant(row.getString("code"), row.getObject("tenant_id", Long.class),
                    row.getObject("company_id", Long.class), row.getObject("warehouse_id", Long.class)), actor().id());
        }
        return grants;
    }

    public boolean can(String permission, Scope scope) {
        return grants().stream().anyMatch(grant -> grant.permission().equals(permission) && grant.covers(scope));
    }

    public List<Grant> withPermission(String permission) {
        var matching = grants().stream().filter(grant -> grant.permission().equals(permission)).toList();
        if (matching.isEmpty()) {
            throw new AccessDeniedException("This identity does not have the required permission.");
        }
        return matching;
    }

    public void require(String permission, Scope scope) {
        if (!can(permission, scope)) {
            deny(scope);
        }
    }

    public void requireCatalogRead(Scope scope) {
        if (grants().stream().noneMatch(grant -> READ_CATALOG.equals(grant.permission())
                && grant.sharesAncestor(scope))) {
            deny(scope);
        }
    }

    private void deny(Scope scope) {
        request.setAttribute(DENIED_SCOPE, scope);
        throw new AccessDeniedException("This identity does not have access to the requested scope.");
    }
}
