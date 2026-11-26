package com.warehouseos.master;

record MasterKey(long tenantId, Long itemId, Long warehouseId) {
    static MasterKey tenant(long tenantId) {
        return new MasterKey(tenantId, null, null);
    }
}
