package com.warehouseos.wave;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import static com.warehouseos.inbound.OpsDatabase.*;

@Component
@Profile("local")
class WaveData {
    static final String ROOT = "/api/v1/waves/tenants/{tenant}/warehouses/{warehouse}";
    static final String READ = "wave.read";
    static final String CREATE = "wave.create";
    static final String PLAN = "wave.plan";
    static final String RELEASE = "wave.release";
    static final String HOLD = "wave.hold";
    static final String CANCEL = "wave.cancel";
    static final String SETTINGS = "wave.template";
    static final String DIAGNOSTICS = "wave.diagnostics";
    static final String HEADER = "wave.wave_header";
    final OpsDatabase db;

    WaveData(OpsDatabase db) { this.db = db; }

    Scope locked(long tenant,long warehouse,String permission) {
        var scope = db.scope(tenant,warehouse,permission);
        db.lock(scope);
        return scope;
    }

    Map<String,Object> actor() {
        return v("actor_id",db.actor(),"correlation_id",db.correlation());
    }

    Map<String,Object> add(String table,Scope scope,Map<String,Object> values) {
        values.putAll(actor());
        return db.insert(table,scope,values);
    }

    Map<String,Object> current(Scope scope,long wave,String expected) {
        var header = db.find(HEADER,scope,wave);
        match(expected,number(header,"version"));
        return header;
    }

    void history(Scope scope,Map<String,Object> before,Map<String,Object> after,String action) {
        add("wave.wave_history",scope,v("wave_id",after.get("id"),"action",action,"previous_status",before==null?null:before.get("status"),
                "status",after.get("status"),"wave_version",after.get("version"),"notes",after.get("notes")));
        db.audit(action,"wave",scope,before,after);
    }

    Map<String,Object> change(Scope scope,Map<String,Object> before,String action,Map<String,Object> fields) {
        fields.put("updated_at",now());
        var after = db.revise(HEADER,scope,before,fields);
        history(scope,before,after,action);
        return after;
    }

    void emit(Scope scope,String event,Map<String,Object> wave,Map<String,Object> details) {
        var payload = v("schema_version",1,"wave_id",wave.get("id"),"wave_code",wave.get("code"),
                "wave_version",wave.get("version"),"status",wave.get("status"));
        payload.putAll(details);
        db.event(event,"wave",scope,number(wave,"id"),payload);
    }

    static OffsetDateTime now() { return OffsetDateTime.now(ZoneOffset.UTC); }
    static LocalDate date(Object value) { return value instanceof java.sql.Date day ? day.toLocalDate() : (LocalDate)value; }
    static Long id(Map<String,Object> row,String field) { return row.get(field)==null ? null : number(row,field); }
    static String code(String value) {
        return value==null || value.isBlank()?null:value.strip().toUpperCase(Locale.ROOT);
    }
    static String requiredCode(String value,int max) {
        String result=code(value);
        if (result==null || result.length()>max || !result.matches("[A-Z0-9][A-Z0-9._-]*")) throw invalid("Supply a valid code.");
        return result;
    }
}
