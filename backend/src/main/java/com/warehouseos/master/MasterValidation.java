package com.warehouseos.master;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

@Component
@Profile("local")
class MasterValidation {
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
    private final MasterRepository records;

    MasterValidation(MasterRepository records) {
        this.records = records;
    }

    Map<String, Object> attributes(MasterResource resource, MasterWrite input) {
        var errors = new LinkedHashMap<String, String>();
        var result = new LinkedHashMap<String, Object>();
        for (var field : resource.fields) {
            try {
                result.put(field.key(), field.parse(input.attributes().get(field.key())));
            } catch (IllegalArgumentException exception) {
                errors.put(field.key(), exception.getMessage());
            }
        }
        if (!result.keySet().containsAll(input.attributes().keySet()) && errors.isEmpty()) {
            errors.put("attributes", "Remove unsupported fields.");
        }
        if (!errors.isEmpty()) throw invalid(errors);
        return result;
    }

    void check(MasterResource resource, MasterKey key, MasterRecord before, String status,
            Map<String, Object> values) {
        if (resource == MasterResource.ITEMS) {
            boolean expiration = Boolean.TRUE.equals(values.get("expirationRequired"));
            if (expiration && !Boolean.TRUE.equals(values.get("lotControlled"))) {
                throw invalid("expirationRequired", "Expiration tracking requires lot control.");
            }
            if (expiration != (values.get("shelfLifeDays") != null)) {
                throw invalid("shelfLifeDays", "Supply shelf life exactly when expiration tracking is enabled.");
            }
            reference(MasterResource.CATEGORIES, MasterKey.tenant(key.tenantId()), values, "categoryId", status);
            if (before != null && !values.get("baseUom").equals(before.attributes().get("baseUom"))
                    && records.exists(MasterResource.UOMS, new MasterKey(key.tenantId(), before.id(), null), Map.of())) {
                throw conflict("The base unit cannot change after defining item conversions.");
            }
            if (before != null && status.equals("INACTIVE") && records.exists(MasterResource.ASSIGNMENTS,
                    new MasterKey(key.tenantId(), before.id(), null), Map.of("status", "ACTIVE"))) {
                throw conflict("Deactivate warehouse assignments before deactivating this item.");
            }
        }
        if (resource == MasterResource.CATEGORIES && before != null && status.equals("INACTIVE")
                && records.exists(MasterResource.ITEMS, key, Map.of("category_id", before.id(), "status", "ACTIVE"))) {
            throw conflict("Deactivate or reclassify active items before deactivating their category.");
        }
        switch (resource) {
            case UOMS -> checkUom(key, before, status, values);
            case PACKAGING -> checkPackaging(key, before, status, values);
            case DIMENSIONS -> {
                for (String field : List.of("lengthMm", "widthMm", "heightMm", "weightG")) {
                    positive(values, field);
                }
            }
            case BARCODES -> checkBarcode(values);
            case ASSIGNMENTS -> {
                checkZone(key, values, "defaultZoneId");
                checkRange(values, "minQuantity", "maxQuantity", BigDecimal.ZERO, null);
                if (values.get("maxQuantity") instanceof BigDecimal max && max.signum() <= 0) {
                    throw invalid("maxQuantity", "Use a maximum greater than zero.");
                }
                if (status.equals("INACTIVE") && records.exists(MasterResource.STORAGE_RULES, key, Map.of("status", "ACTIVE"))) {
                    throw conflict("Deactivate storage rules before deactivating the warehouse assignment.");
                }
            }
            case STORAGE_RULES -> {
                checkZone(key, values, "zoneId");
                checkRange(values, "minTempC", "maxTempC", BigDecimal.valueOf(-100), BigDecimal.valueOf(100));
                if (!records.exists(MasterResource.ASSIGNMENTS, key,
                        status.equals("ACTIVE") ? Map.of("status", "ACTIVE") : Map.of())) {
                    throw conflict("A storage rule requires a warehouse assignment. Active rules require an active assignment.");
                }
                String handling = (String) values.get("handling");
                if ((handling.equals("CHILLED") || handling.equals("FROZEN")) && values.get("minTempC") == null) {
                    throw invalid("minTempC", "Cold storage requires a temperature range.");
                }
                if (handling.equals("HAZMAT") && !Boolean.TRUE.equals(values.get("hazmatAllowed"))) {
                    throw invalid("hazmatAllowed", "Hazardous-material handling requires hazardous-material storage.");
                }
            }
            case ADDRESSES -> checkAddress(key, before, status, values);
            case SUPPLIERS, CUSTOMERS, STORES, CARRIERS -> checkPartner(resource, key, before, status, values);
            case ROUTES -> checkRoute(key, status, values);
            default -> { }
        }
    }

    private void checkAddress(MasterKey key, MasterRecord before, String status, Map<String, Object> values) {
        if (!COUNTRIES.contains(values.get("countryCode"))) {
            throw invalid("countryCode", "Enter an ISO 3166-1 alpha-2 country code.");
        }
        if (before == null || !status.equals("INACTIVE")) return;
        for (var partner : List.of(MasterResource.SUPPLIERS, MasterResource.CUSTOMERS,
                MasterResource.STORES, MasterResource.CARRIERS)) {
            rejectActiveDependency(partner, key, "address_id", before.id(), "Deactivate partners using this address first.");
        }
        for (var column : List.of("origin_address_id", "destination_address_id")) {
            rejectActiveDependency(MasterResource.ROUTES, key, column, before.id(),
                    "Deactivate routes using this address first.");
        }
    }

    private void checkPartner(MasterResource resource, MasterKey key, MasterRecord before, String status,
            Map<String, Object> values) {
        if (values.get("email") instanceof String email && !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw invalid("email", "Enter a valid email address.");
        }
        reference(MasterResource.ADDRESSES, key, values, "addressId", status);
        if (resource == MasterResource.STORES) reference(MasterResource.CUSTOMERS, key, values, "customerId", status);
        if (before != null && status.equals("INACTIVE")) {
            if (resource == MasterResource.CUSTOMERS) rejectActiveDependency(MasterResource.STORES, key,
                    "customer_id", before.id(), "Deactivate the customer's stores first.");
            if (resource == MasterResource.CARRIERS) rejectActiveDependency(MasterResource.ROUTES, key,
                    "carrier_id", before.id(), "Deactivate the carrier's routes first.");
        }
    }

    private void checkRoute(MasterKey key, String status, Map<String, Object> values) {
        long origin = (Long) values.get("originAddressId");
        long destination = (Long) values.get("destinationAddressId");
        if (origin == destination) throw invalid("destinationAddressId", "Choose a different destination address.");
        String first = origin < destination ? "originAddressId" : "destinationAddressId";
        String second = origin < destination ? "destinationAddressId" : "originAddressId";
        reference(MasterResource.ADDRESSES, key, values, first, status);
        reference(MasterResource.ADDRESSES, key, values, second, status);
        reference(MasterResource.CARRIERS, key, values, "carrierId", status);
    }

    private void rejectActiveDependency(MasterResource resource, MasterKey key, String column, long id, String detail) {
        if (records.exists(resource, key, Map.of(column, id, "status", "ACTIVE"))) throw conflict(detail);
    }

    private void checkZone(MasterKey key, Map<String, Object> fields, String field) {
        if (fields.get(field) instanceof Long zone && !records.hasZone(key.warehouseId(), zone)) {
            throw invalid(field, "Choose a zone in the selected warehouse.");
        }
    }

    private static void checkRange(Map<String, Object> values, String minField, String maxField,
            BigDecimal floor, BigDecimal ceiling) {
        var min = (BigDecimal) values.get(minField);
        var max = (BigDecimal) values.get(maxField);
        if (min == null && max == null) return;
        if (min == null) throw invalid(minField, "Supply both bounds.");
        if (max == null) throw invalid(maxField, "Supply both bounds.");
        if (min.compareTo(floor) < 0) throw invalid(minField, "The lower bound is below the allowed range.");
        if (max.compareTo(min) < 0 || ceiling != null && max.compareTo(ceiling) > 0) {
            throw invalid(maxField, "The upper bound must be at least the lower bound and within the allowed range.");
        }
    }

    private void checkUom(MasterKey key, MasterRecord before, String status, Map<String, Object> values) {
        BigDecimal factor = positive(values, "baseFactor");
        var item = records.find(MasterResource.ITEMS, MasterKey.tenant(key.tenantId()), key.itemId(), false).orElseThrow();
        if (item.attributes().get("baseUom").equals(values.get("code"))) {
            throw invalid("code", "The item's base unit already has an implicit factor of 1.");
        }
        if (before == null) return;
        boolean changed = factor.compareTo((BigDecimal) before.attributes().get("baseFactor")) != 0
                || !before.attributes().get("code").equals(values.get("code"));
        if (changed && records.exists(MasterResource.PACKAGING, key, Map.of("uom_id", before.id()))) {
            throw conflict("A unit referenced by packaging cannot change code or factor.");
        }
        if (status.equals("INACTIVE") && records.exists(MasterResource.PACKAGING, key,
                Map.of("uom_id", before.id(), "status", "ACTIVE"))) {
            throw conflict("Deactivate the packaging configuration before deactivating this unit.");
        }
    }

    private void checkPackaging(MasterKey key, MasterRecord before, String status, Map<String, Object> values) {
        String kind = (String) values.get("kind");
        var unit = reference(MasterResource.UOMS, key, values, "uomId", status);
        if (kind.equals("EACH") != (unit == null)) {
            throw invalid("uomId", "Each uses the base unit. Other tiers require an item unit.");
        }
        BigDecimal factor = unit == null ? BigDecimal.ONE : (BigDecimal) unit.attributes().get("baseFactor");
        if (unit != null && (factor.compareTo(BigDecimal.ONE) <= 0 || factor.stripTrailingZeros().scale() > 0)) {
            throw invalid("uomId", "A packaging unit must contain a whole number of more than one base unit.");
        }
        if (!status.equals("ACTIVE")) return;
        var tiers = List.of("EACH", "INNER", "CASE", "PALLET");
        int rank = tiers.indexOf(kind);
        for (var sibling : records.active(MasterResource.PACKAGING, key)) {
            if (before != null && sibling.id() == before.id()) continue;
            int siblingRank = tiers.indexOf((String) sibling.attributes().get("kind"));
            if (rank == siblingRank) continue;
            var siblingId = (Long) sibling.attributes().get("uomId");
            var siblingFactor = siblingId == null ? BigDecimal.ONE : (BigDecimal) records
                    .find(MasterResource.UOMS, key, siblingId, false).orElseThrow().attributes().get("baseFactor");
            BigDecimal larger = rank > siblingRank ? factor : siblingFactor;
            BigDecimal smaller = rank > siblingRank ? siblingFactor : factor;
            if (larger.compareTo(smaller) <= 0 || larger.remainder(smaller).signum() != 0) {
                throw invalid("uomId", "Larger packaging tiers must contain a whole multiple of smaller active tiers.");
            }
        }
    }

    private void checkBarcode(Map<String, Object> values) {
        String kind = (String) values.get("kind");
        String code = (String) values.get("value");
        String allowed = switch (kind) {
            case "UPC" -> "[0-9]{12}";
            case "EAN" -> "[0-9]{8}|[0-9]{13}";
            default -> "[A-Za-z0-9][A-Za-z0-9._-]{0,79}";
        };
        if (!code.matches(allowed)) throw invalid("value", "Enter a valid " + kind + " identifier.");
        if (kind.equals("OTHER")) return;
        int sum = 0;
        for (int i = code.length() - 1, weight = 1; i >= 0; i--, weight = 4 - weight) {
            sum += (code.charAt(i) - '0') * weight;
        }
        if (sum % 10 != 0) throw invalid("value", "The GS1 check digit does not match.");
    }

    private static BigDecimal positive(Map<String, Object> fields, String field) {
        var value = (BigDecimal) fields.get(field);
        if (value.signum() <= 0) throw invalid(field, "Use a decimal greater than zero.");
        return value;
    }

    MasterRecord reference(MasterResource resource, MasterKey key, Map<String, Object> values, String field,
            String status) {
        if (!(values.get(field) instanceof Long id)) return null;
        var record = records.find(resource, key, id, true).orElseThrow(() ->
                invalid(field, "Choose a record in this scope."));
        if (status.equals("ACTIVE") && !record.status().equals("ACTIVE")) {
            throw invalid(field, "Choose an active record.");
        }
        return record;
    }

    static ErrorResponseException conflict(String detail) {
        return new ErrorResponseException(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, detail), null);
    }

    static ErrorResponseException invalid(String field, String message) {
        return invalid(Map.of(field, message));
    }

    private static ErrorResponseException invalid(Map<String, String> errors) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Check the supplied fields.");
        problem.setProperty("errors", errors);
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
    }
}
