package com.warehouseos.wave;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.wave.WaveData.*;

@Service
@Profile("local")
class WaveReleaseFailure {
    private final WaveData data;
    private final WavePlanning planning;

    WaveReleaseFailure(WaveData data,WavePlanning planning) { this.data=data;this.planning=planning; }

    @Transactional
    public void record(long tenant,long warehouse,long id,String expected,String key,long planVersion,String reason) {
        if (key==null || !key.matches("[A-Za-z0-9._:-]{1,120}")) return;
        var scope=data.locked(tenant,warehouse,RELEASE);
        var wave=data.db.find(HEADER,scope,id);
        if (!"PLANNED".equals(wave.get("status")) || !("\""+number(wave,"version")+"\"").equals(expected) || wave.get("active_plan_id")==null) return;
        var plan=data.db.find("wave.wave_plan",scope,number(wave,"active_plan_id"));
        if (number(plan,"plan_version")!=planVersion || data.db.count("""
                SELECT count(*) FROM wave.release_attempt WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND request_key=:key
                """,scope,v("key",key))>0) return;

        String detail=reason==null?"The release could not be committed.":reason.substring(0,Math.min(500,reason.length()));
        var attempt=data.add("wave.release_attempt",scope,v("wave_id",id,"plan_version",planVersion,"request_key",key,
                "success",false,"detail",detail));
        planning.failure(scope,id,"RELEASE_FAILED",detail);
        var after=data.change(scope,wave,"RELEASE_FAILED",v("status","RELEASE_FAILED"));
        data.db.audit("FAIL","wave_release_attempt",scope,null,attempt);
        data.emit(scope,"wave.release.failed",after,v("attempt_id",attempt.get("id"),"plan_version",planVersion,"reason",detail));
    }
}
