package com.warehouseos.audit;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.warehouseos.iam.Scope;
import com.warehouseos.iam.SessionAccess;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("local")
public class AuditLog {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SessionAccess access;
    private final HttpServletRequest request;

    AuditLog(JdbcTemplate jdbc, ObjectMapper json, SessionAccess access, HttpServletRequest request) {
        this.jdbc = jdbc;
        this.json = json;
        this.access = access;
        this.request = request;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void change(String action, String type, long id, Scope scope, Object before, Object after) {
        long eventId = jdbc.queryForObject("""
                INSERT INTO audit.audit_event (actor_id, action, entity_type, entity_id, tenant_id, warehouse_id,
                    correlation_id) VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, access.actor().id(), action, type, id, scope.tenantId(), scope.warehouseId(),
                correlation());
        jdbc.update("""
                INSERT INTO audit.entity_change (event_id, before_values, after_values)
                VALUES (?, CAST(? AS jsonb), CAST(? AS jsonb))
                """, eventId, serialize(before), serialize(after));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void security(String action) {
        Long actorId = access.securityActorId();
        Scope scope = request.getAttribute(SessionAccess.DENIED_SCOPE) instanceof Scope denied
                ? denied : Scope.global();
        jdbc.update("""
                INSERT INTO audit.security_event (actor_id, action, tenant_id, warehouse_id, correlation_id)
                VALUES (?, ?, ?, ?, ?)
                """, actorId, action, scope.tenantId(), scope.warehouseId(), correlation());
    }

    private UUID correlation() {
        return (UUID) request.getAttribute(CorrelationFilter.HEADER);
    }

    private String serialize(Object snapshot) {
        return snapshot == null ? null : json.writeValueAsString(snapshot);
    }
}
