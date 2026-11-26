package com.warehouseos.master;

import java.util.List;
import java.util.Set;

import com.warehouseos.foundation.CatalogNotFound;

import static com.warehouseos.master.MasterField.Kind.*;
import static com.warehouseos.master.MasterField.field;
import static com.warehouseos.master.MasterField.choice;

enum MasterResource {
    CATEGORIES("categories", "item_category", Scope.TENANT, "item", List.of(
            field("code", CODE, true, 60), field("name", TEXT, true, 160),
            field("description", TEXT, false, 500)), "code", "name"),
    ITEMS("items", "item_master", Scope.TENANT, "item", List.of(
            field("code", CODE, true, 60), field("name", TEXT, true, 160),
            field("description", TEXT, false, 500), field("externalId", TEXT, false, 100),
            field("categoryId", ID, false, 0), field("baseUom", CODE, true, 16),
            field("lotControlled", BOOLEAN, true, 0), field("serialControlled", BOOLEAN, true, 0),
            field("expirationRequired", BOOLEAN, true, 0), field("shelfLifeDays", INTEGER, false, 0),
            field("hazmat", BOOLEAN, true, 0), field("temperatureControlled", BOOLEAN, true, 0),
            field("conveyable", BOOLEAN, true, 0)), "code", "name", "external_id"),
    UOMS("uoms", "item_uom", Scope.ITEM, "item", List.of(
            field("code", CODE, true, 16), field("name", TEXT, true, 160),
            field("baseFactor", DECIMAL, true, 0)), "code", "name"),
    PACKAGING("packaging", "item_packaging", Scope.ITEM, "item", List.of(
            packageKind(), field("uomId", ID, false, 0)), "kind"),
    DIMENSIONS("dimensions", "item_dimension", Scope.ITEM, "item", List.of(
            packageKind(), field("lengthMm", DECIMAL, true, 0), field("widthMm", DECIMAL, true, 0),
            field("heightMm", DECIMAL, true, 0), field("weightG", DECIMAL, true, 0)), "kind"),
    BARCODES("barcodes", "item_barcode", Scope.ITEM, "item", List.of(
            choice("kind", true, "UPC", "EAN", "OTHER"), field("value", TEXT, true, 80)), "kind", "value"),
    ASSIGNMENTS("assignments", "item_warehouse", Scope.WAREHOUSE, "warehouse", List.of(
            choice("pickMode", true, "EACH", "CASE", "PALLET", "MIXED"), field("defaultZoneId", ID, false, 0),
            field("replenishmentEnabled", BOOLEAN, true, 0), field("minQuantity", DECIMAL, false, 0),
            field("maxQuantity", DECIMAL, false, 0), field("handlingInstructions", TEXT, false, 500)), "pick_mode"),
    STORAGE_RULES("storage-rules", "item_storage_rule", Scope.WAREHOUSE, "warehouse", List.of(
            field("code", CODE, true, 60), field("name", TEXT, true, 160), field("zoneId", ID, false, 0),
            choice("handling", true, "STANDARD", "FRAGILE", "CHILLED", "FROZEN", "HAZMAT"),
            field("minTempC", DECIMAL, false, 0), field("maxTempC", DECIMAL, false, 0),
            field("maxStack", INTEGER, false, 0), field("hazmatAllowed", BOOLEAN, true, 0)), "code", "name", "handling"),
    ADDRESSES("addresses", "address_master", Scope.TENANT, "partner", List.of(
            field("code", CODE, true, 60), field("name", TEXT, true, 160),
            field("line1", TEXT, true, 200), field("line2", TEXT, false, 200),
            field("city", TEXT, true, 120), field("region", TEXT, false, 120),
            field("postalCode", TEXT, false, 30), field("countryCode", CODE, true, 2)), "code", "name", "city", "postal_code"),
    SUPPLIERS("suppliers", "supplier_master", Scope.TENANT, "partner", partner(false), "code", "name", "email"),
    CUSTOMERS("customers", "customer_master", Scope.TENANT, "partner", partner(false), "code", "name", "email"),
    STORES("stores", "store_master", Scope.TENANT, "partner", partner(true), "code", "name", "email"),
    CARRIERS("carriers", "carrier_master", Scope.TENANT, "partner", partner(false), "code", "name", "email"),
    ROUTES("routes", "route_master", Scope.TENANT, "partner", List.of(
            field("code", CODE, true, 60), field("name", TEXT, true, 160),
            field("originAddressId", ID, true, 0), field("destinationAddressId", ID, true, 0),
            field("carrierId", ID, false, 0)), "code", "name"),
    REASONS("reason-codes", "reason_code", Scope.TENANT, "reason", List.of(
            field("code", CODE, true, 60), field("name", TEXT, true, 160), field("description", TEXT, false, 500),
            choice("transactionType", true, "ADJUSTMENT", "HOLD", "CANCELLATION", "SHORT_PICK",
                    "RECEIVING_DISCREPANCY", "OTHER"), field("requiresComment", BOOLEAN, true, 0)),
            "code", "name", "transaction_type");

    enum Scope { TENANT, ITEM, WAREHOUSE }

    private static MasterField packageKind() {
        return choice("kind", true, "EACH", "INNER", "CASE", "PALLET");
    }

    private static List<MasterField> partner(boolean retailStore) {
        var fields = new java.util.ArrayList<>(List.of(field("code", CODE, true, 60), field("name", TEXT, true, 160),
                field("addressId", ID, false, 0), field("contactName", TEXT, false, 160),
                field("email", TEXT, false, 254), field("phone", TEXT, false, 40)));
        if (retailStore) fields.add(field("customerId", ID, true, 0));
        return List.copyOf(fields);
    }

    final String path;
    final String table;
    final Scope scope;
    final String permissionGroup;
    final List<MasterField> fields;
    final List<String> search;

    MasterResource(String path, String table, Scope scope, String permissionGroup, List<MasterField> fields,
            String... search) {
        this.path = path;
        this.table = table;
        this.scope = scope;
        this.permissionGroup = permissionGroup;
        this.fields = fields;
        this.search = List.of(search);
    }

    static MasterResource find(String path, Scope scope) {
        for (var resource : values()) {
            if (resource.path.equals(path) && resource.scope == scope) return resource;
        }
        throw new CatalogNotFound("Master data resource");
    }

    String permission(boolean write) {
        return "master." + permissionGroup + (write ? ".write" : ".read");
    }

    String sortColumn(String sort) {
        if (Set.of("status", "updated_at", "id").contains(sort)) return sort;
        return fields.stream().filter(field -> field.key().equals(sort) && search.contains(field.column()))
                .map(MasterField::column).findFirst()
                .orElseThrow(() -> MasterValidation.invalid("sort", "Choose a searchable field, status, updated_at or id."));
    }
}
