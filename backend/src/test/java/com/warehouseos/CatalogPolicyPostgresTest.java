package com.warehouseos;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import com.warehouseos.audit.AuditController;
import com.warehouseos.audit.CorrelationFilter;
import com.warehouseos.facility.FacilityDirectory;
import com.warehouseos.foundation.CatalogItem;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.CatalogWrite;
import com.warehouseos.iam.IdentityDirectory;
import com.warehouseos.tenant.TenantDirectory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "WAREHOUSE_TEST_POSTGRES", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
@Transactional
class CatalogPolicyPostgresTest {

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.require(registry);
    }

    private static final String ISSUER = "https://principal-fixtures.invalid";
    private static final CatalogPagination PAGE = new CatalogPagination(0, 20);
    private final String prefix = "DB_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TenantDirectory tenants;
    @Autowired private FacilityDirectory facilities;
    @Autowired private IdentityDirectory identity;
    @Autowired private AuditController audit;

    private ServletRequestAttributes request;
    private UUID correlation;

    @AfterEach
    void clearServiceContext() {
        if (request != null) request.requestCompleted();
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
    }

    @Test
    void transactionalCatalogWritesStoreSnapshotsAndRejectStaleRevisions() {
        String subject = insertProfile();
        long actorId = userId(subject);
        admin(subject);
        CatalogItem item = tenants.createTenant(new CatalogWrite(prefix, "Original"));
        assertThat(item.version()).isEqualTo("0");

        var changed = tenants.updateTenant(id(item), "\"0\"", new CatalogWrite(prefix, "Renamed"));
        assertThat(changed.version()).isEqualTo("1");
        var name = jdbc.queryForObject("""
                SELECT change.before_values->>'name' FROM audit.audit_event event
                JOIN audit.entity_change change ON change.event_id = event.id
                WHERE event.actor_id = ? AND event.tenant_id = ? AND event.entity_id = event.tenant_id
                  AND event.action = 'UPDATE' AND event.correlation_id = ?
                  AND change.after_values->>'name' = 'Renamed'
                """, String.class, actorId, id(item), correlation);
        assertThat(name).isEqualTo("Original");
        assertThatThrownBy(() -> tenants.updateTenant(id(item), "\"0\"", new CatalogWrite(prefix, "Stale")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(412));
    }

    @Test
    void warehouseReadGrantFiltersListsAndCannotWriteOrCrossScope() {
        admin(insertProfile());
        long tenant = id(tenants.createTenant(new CatalogWrite(prefix, "Assigned tenant")));
        long otherTenant = id(tenants.createTenant(new CatalogWrite(prefix + "_OTHER", "Other tenant")));
        long company = id(tenants.createCompany(tenant, new CatalogWrite("COMPANY", "Company")));
        long warehouse = id(facilities.createWarehouse(company, new CatalogWrite("FIRST", "First")));
        long otherWarehouse = id(facilities.createWarehouse(company, new CatalogWrite("OTHER", "Other")));
        facilities.createZone(warehouse, new CatalogWrite("ZONE", "Visible zone"));
        facilities.createZone(otherWarehouse, new CatalogWrite("ZONE", "Hidden zone"));

        String viewer = insertProfile();
        long viewerId = userId(viewer);
        jdbc.update("INSERT INTO iam.user_tenant (user_id, tenant_id) VALUES (?, ?)", viewerId, tenant);
        jdbc.update("""
                INSERT INTO iam.user_warehouse (user_id, tenant_id, company_id, warehouse_id) VALUES (?, ?, ?, ?)
                """, viewerId, tenant, company, warehouse);
        jdbc.update("""
                INSERT INTO iam.user_role (user_id, role_id, scope, tenant_id, warehouse_id)
                SELECT ?, id, scope, ?, ? FROM iam.role_master WHERE code = 'WAREHOUSE_VIEWER'
                """, viewerId, tenant, warehouse);
        servicePrincipal(viewer);

        assertThat(tenants.listTenants(PAGE).items()).extracting(CatalogItem::id)
                .containsExactly(Long.toString(tenant));
        assertThat(facilities.listWarehouses(company, PAGE).items()).extracting(CatalogItem::id)
                .containsExactly(Long.toString(warehouse));
        assertThat(facilities.listZones(warehouse, PAGE).items()).extracting(CatalogItem::name)
                .containsExactly("Visible zone");
        assertThatThrownBy(() -> tenants.getTenant(otherTenant)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facilities.listZones(otherWarehouse, PAGE)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facilities.createZone(warehouse, new CatalogWrite("DENIED", "Denied")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void managesProfilesRolePermissionsAndGrantsWithAuditHistory() {
        String administrator = insertProfile();
        admin(administrator);
        long tenant = id(tenants.createTenant(new CatalogWrite(prefix, "Tenant")));
        long company = id(tenants.createCompany(tenant, new CatalogWrite("COMPANY", "Company")));
        long warehouse = id(facilities.createWarehouse(company, new CatalogWrite("DOCK", "Warehouse")));

        String subject = UUID.randomUUID().toString();
        var user = identity.createUser(new IdentityDirectory.NewUser(subject, "New operator"));
        long userId = Long.parseLong(user.id());
        assertThat(identity.updateUser(userId, new IdentityDirectory.UserUpdate("Operator", true)).displayName())
                .isEqualTo("Operator");
        assertThat(identity.permissions()).extracting(IdentityDirectory.Permission::code)
                .contains("iam.manage", "wms.wave.plan", "ai.diagnostics.read");
        var scope = IdentityDirectory.RoleScope.WAREHOUSE;
        var role = identity.createRole(new IdentityDirectory.RoleWrite(prefix, "Local operator", scope,
                java.util.List.of("catalog.read")));
        long roleId = Long.parseLong(role.id());
        var changed = identity.updateRole(roleId, new IdentityDirectory.RoleWrite(prefix, "Auditing operator", scope,
                java.util.List.of("audit.read", "catalog.read")));
        assertThat(changed.permissions()).containsExactly("audit.read", "catalog.read");
        assertThat(identity.roles(new CatalogPagination(0, 100)).items()).contains(changed);
        var grant = identity.grant(userId, new IdentityDirectory.GrantWrite(roleId, tenant, warehouse));
        assertThat(identity.grants(userId)).containsExactly(grant);

        servicePrincipal(subject);
        assertThat(facilities.listWarehouses(company, PAGE).items()).extracting(CatalogItem::id)
                .containsExactly(Long.toString(warehouse));
        assertThat(audit.events(PAGE, warehouse, null, null, null).totalElements()).isPositive();

        servicePrincipal(administrator);
        identity.revoke(userId, Long.parseLong(grant.id()));
        assertThat(identity.grants(userId)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM iam.user_warehouse WHERE user_id = ?", Long.class,
                userId)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit.audit_event WHERE entity_type = 'USER_ROLE' AND entity_id = ?
                """, Long.class, Long.valueOf(grant.id()))).isEqualTo(2);
    }

    private String insertProfile() {
        String subject = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO iam.user_profile (issuer, subject, display_name) VALUES (?, ?, ?)",
                ISSUER, subject, "Service test identity");
        return subject;
    }

    private void admin(String subject) {
        jdbc.update("""
                INSERT INTO iam.user_role (user_id, role_id, scope)
                SELECT ?, id, scope FROM iam.role_master WHERE code = 'PLATFORM_ADMIN'
                """, userId(subject));
        servicePrincipal(subject);
    }

    private long userId(String subject) {
        return jdbc.queryForObject("SELECT id FROM iam.user_profile WHERE issuer = ? AND subject = ?",
                Long.class, ISSUER, subject);
    }

    private void servicePrincipal(String subject) {
        if (request != null) request.requestCompleted();
        var servletRequest = new MockHttpServletRequest();
        correlation = UUID.randomUUID();
        servletRequest.setAttribute(CorrelationFilter.HEADER, correlation);
        request = new ServletRequestAttributes(servletRequest);
        RequestContextHolder.setRequestAttributes(request);
        Instant now = Instant.now();
        String issuer = jdbc.queryForObject("SELECT issuer FROM iam.user_profile WHERE subject = ?",
                String.class, subject);
        Jwt fixture = new Jwt("service-principal-fixture", now, now.plusSeconds(60), Map.of("alg", "RS256"),
                Map.of("iss", issuer, "sub", subject));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(fixture));
    }

    private long id(CatalogItem item) {
        return Long.parseLong(item.id());
    }
}
