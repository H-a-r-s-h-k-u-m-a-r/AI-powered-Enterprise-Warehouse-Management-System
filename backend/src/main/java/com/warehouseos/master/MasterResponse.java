package com.warehouseos.master;

import java.time.Instant;
import java.util.Map;

public record MasterResponse(String id, String tenantId, String itemId, String warehouseId, String version,
        String status, Instant createdAt, Instant updatedAt, Map<String, Object> attributes) {
}
