package com.warehouseos.foundation;

import java.util.List;

import org.springframework.data.domain.Page;

public record CatalogPage(List<CatalogItem> items, int page, int size, long totalElements, int totalPages) {

    public static CatalogPage from(Page<? extends CatalogEntity> result) {
        return new CatalogPage(result.getContent().stream().map(CatalogItem::from).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }
}
