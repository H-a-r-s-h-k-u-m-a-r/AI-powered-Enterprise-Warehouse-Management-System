package com.warehouseos.operations;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import org.springframework.scheduling.support.CronExpression;
import static com.warehouseos.inbound.OpsDatabase.invalid;

/** Schedule arithmetic is expressed as instants, with a zone used only for cron evaluation. */
record JobSchedule(String kind, String cron, Integer seconds, Instant first, ZoneId zone, String misfire) {
    static JobSchedule of(String kind, String cron, Integer seconds, Instant first, String zone, String misfire) {
        try {
            var parsed = ZoneId.of(zone);
            if (!parsed.getId().equals("UTC") && !ZoneId.getAvailableZoneIds().contains(zone)) {
                throw invalid("Use an IANA time zone.");
            }
            switch (kind) {
                case "CRON" -> {
                    if (seconds != null || cron == null) throw invalid("Provide a cron expression for a cron schedule.");
                    CronExpression.parse(cron);
                }
                case "INTERVAL" -> {
                    if (cron != null || seconds == null || seconds < 1 || seconds > 31_536_000) {
                        throw invalid("Provide interval seconds for a fixed schedule.");
                    }
                }
                case "ONCE" -> {
                    if (cron != null || seconds != null) throw invalid("A one-time schedule needs only its start time.");
                }
                default -> throw invalid("Choose an approved schedule type.");
            }
            if (!"SKIP".equals(misfire) && !"FIRE_ONCE".equals(misfire)) throw invalid("Choose a misfire policy.");
            return new JobSchedule(kind, cron, seconds, first, parsed, misfire);
        } catch (DateTimeException | IllegalArgumentException invalid) {
            throw invalid("The schedule has an invalid time zone or cron expression.");
        }
    }

    Instant firstFire() {
        return "CRON".equals(kind) ? nextAfter(first.minusNanos(1)) : first;
    }

    Instant nextAfter(Instant cursor) {
        return switch (kind) {
            case "ONCE" -> null;
            case "INTERVAL" -> first.plusSeconds(Math.multiplyExact(
                    Math.max(1, Math.floorDiv(cursor.getEpochSecond() - first.getEpochSecond(), seconds) + 1), (long) seconds));
            case "CRON" -> {
                var next = CronExpression.parse(cron).next(cursor.atZone(zone));
                yield next == null ? null : next.toInstant();
            }
            default -> throw new IllegalStateException("Invalid persistent schedule");
        };
    }
}
