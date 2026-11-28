package com.warehouseos.operations;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobScheduleTest {
    @Test
    void keepsWarehouseWallTimeAcrossDaylightSavingAndSkipsMissingLocalTime() {
        var first=Instant.parse("2026-03-07T00:00:00Z");
        var local=JobSchedule.of("CRON","0 30 2 * * *",null,first,"America/New_York","SKIP");
        assertThat(local.firstFire()).isEqualTo(Instant.parse("2026-03-07T07:30:00Z"));
        assertThat(local.nextAfter(local.firstFire())).isEqualTo(Instant.parse("2026-03-09T06:30:00Z"));
        var india=JobSchedule.of("CRON","0 0 8 * * *",null,first,"Asia/Kolkata","FIRE_ONCE");
        assertThat(india.firstFire()).isEqualTo(Instant.parse("2026-03-07T02:30:00Z"));
        var overlap=JobSchedule.of("CRON","0 30 1 * * *",null,Instant.parse("2026-11-01T00:00:00Z"),"America/New_York","SKIP");
        assertThat(overlap.firstFire()).isEqualTo(Instant.parse("2026-11-01T05:30:00Z"));
        assertThat(overlap.nextAfter(overlap.firstFire())).isEqualTo(Instant.parse("2026-11-01T06:30:00Z"));
    }

    @Test
    void preservesIntervalAnchorAndValidatesOneTimeSchedules() {
        var anchor=Instant.parse("2026-11-28T09:00:00Z");
        var schedule=JobSchedule.of("INTERVAL",null,30,anchor,"UTC","FIRE_ONCE");
        assertThat(schedule.nextAfter(anchor.plusSeconds(71))).isEqualTo(anchor.plusSeconds(90));
        assertThat(JobSchedule.of("ONCE",null,null,anchor,"UTC","SKIP").nextAfter(anchor)).isNull();
        assertThatThrownBy(()->JobSchedule.of("CRON","every friday",null,anchor,"UTC","SKIP"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->JobSchedule.of("INTERVAL",null,0,anchor,"UTC","SKIP"))
                .isInstanceOf(ResponseStatusException.class);
    }
}
