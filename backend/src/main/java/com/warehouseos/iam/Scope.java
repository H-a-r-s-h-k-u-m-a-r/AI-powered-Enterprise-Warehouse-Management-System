package com.warehouseos.iam;

public record Scope(Long tenantId, Long companyId, Long warehouseId) {

    public static Scope global() {
        return new Scope(null, null, null);
    }

    public static Scope tenant(long tenantId) {
        return new Scope(tenantId, null, null);
    }
}
