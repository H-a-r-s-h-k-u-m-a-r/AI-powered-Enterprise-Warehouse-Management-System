package com.warehouseos.operations;

import java.util.Map;
import com.warehouseos.iam.Scope;
import com.warehouseos.iam.ScopeDirectory;
import com.warehouseos.iam.SessionAccess;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class IntegrationServiceAccounts {
    record Registration(@NotBlank @Size(max=255) @Pattern(regexp="\\S+") String subject,
                        @NotBlank @Size(max=255) @Pattern(regexp="[A-Za-z0-9._-]+") String clientId,
                        @NotBlank @Size(max=120) String displayName) {}
    private final OpsDatabase db;
    private final SessionAccess access;
    private final ScopeDirectory scopes;
    private final String issuer;

    IntegrationServiceAccounts(OpsDatabase db,SessionAccess access,ScopeDirectory scopes,
            @Value("${warehouse.oidc.issuer}") String issuer) {
        this.db=db;this.access=access;this.scopes=scopes;this.issuer=issuer;
    }

    @Transactional
    public Map<String,Object> provision(long tenant,long warehouse,Registration input) {
        access.require(SessionAccess.MANAGE_IAM,Scope.global());
        var scope=scopes.warehouse(warehouse);
        if (!scope.tenantId().equals(tenant)) throw invalid("Choose a warehouse in the stated tenant.");
        db.lock(scope);
        var user=db.one("""
                INSERT INTO iam.user_profile(issuer,subject,display_name,kind)
                VALUES (:issuer,:subject,:name,'SERVICE') RETURNING id
                """,scope,v("issuer",issuer,"subject",input.subject(),"name",input.displayName().strip()),"Service identity");
        var identity=db.one("""
                INSERT INTO iam.service_account(user_id,client_id) VALUES (:user,:client)
                RETURNING id,user_id,client_id,enabled,created_at
                """,scope,v("user",user.get("id"),"client",input.clientId()),"Client binding");
        db.execute("INSERT INTO iam.user_tenant(user_id,tenant_id) VALUES (:user,:tenant_id)",scope,v("user",user.get("id")));
        db.execute("""
                INSERT INTO iam.user_warehouse(user_id,tenant_id,company_id,warehouse_id)
                VALUES (:user,:tenant_id,:company,:warehouse_id)
                """,scope,v("user",user.get("id"),"company",scope.companyId()));
        db.execute("""
                INSERT INTO iam.user_role(user_id,role_id,scope,tenant_id,warehouse_id)
                SELECT :user,id,'WAREHOUSE',:tenant_id,:warehouse_id FROM iam.role_master WHERE code='INTEGRATION_SOURCE'
                """,scope,v("user",user.get("id")));
        db.audit("REGISTER","integration_service_account",scope,null,identity);
        return present(identity);
    }
}
