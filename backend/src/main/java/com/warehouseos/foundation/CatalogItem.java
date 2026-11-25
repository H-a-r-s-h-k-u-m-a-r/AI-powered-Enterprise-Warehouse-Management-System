package com.warehouseos.foundation;

import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

public record CatalogItem(String id, String code, String name) {

    public static CatalogItem from(CatalogEntity entity) {
        return new CatalogItem(entity.getId().toString(), entity.getCode(), entity.getName());
    }

    public ResponseEntity<CatalogItem> created() {
        var location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .pathSegment(id).build().toUri();
        return ResponseEntity.created(location).body(this);
    }
}
