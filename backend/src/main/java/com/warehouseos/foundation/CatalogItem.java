package com.warehouseos.foundation;

import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

public record CatalogItem(String id, String code, String name, String version) {

    public static CatalogItem from(CatalogEntity entity) {
        return new CatalogItem(entity.getId().toString(), entity.getCode(), entity.getName(),
                Long.toString(entity.getVersion()));
    }

    public ResponseEntity<CatalogItem> created() {
        var location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .pathSegment(id).build().toUri();
        return ResponseEntity.created(location).eTag(version).body(this);
    }

    public ResponseEntity<CatalogItem> response() {
        return ResponseEntity.ok().eTag(version).body(this);
    }
}
