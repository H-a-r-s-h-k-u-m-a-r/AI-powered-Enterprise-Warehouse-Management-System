package com.warehouseos.master;

import java.time.Instant;
import java.util.Map;

record MasterRecord(long id, long tenantId, Long itemId, Long warehouseId, long version, String status,
        Instant createdAt, Instant updatedAt, Map<String, Object> attributes) {
    MasterResponse response(MasterResource resource) {
        var fields = new java.util.LinkedHashMap<String, Object>();
        for (var field : resource.fields) {
            fields.put(field.key(), field.format(attributes.get(field.key())));
        }
        return new MasterResponse(Long.toString(id), Long.toString(tenantId), text(itemId), text(warehouseId),
                Long.toString(version), status, createdAt, updatedAt, fields);
    }

    private static String text(Long value) {
        return value == null ? null : value.toString();
    }
}
