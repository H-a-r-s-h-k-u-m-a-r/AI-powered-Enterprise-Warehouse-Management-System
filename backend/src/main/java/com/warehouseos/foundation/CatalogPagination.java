package com.warehouseos.foundation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

public record CatalogPagination(@Min(0) @Max(21_474_836) Integer page, @Min(1) @Max(100) Integer size) {

    public PageRequest toPageRequest() {
        return PageRequest.of(page == null ? 0 : page, size == null ? 20 : size,
                Sort.by("code", "id"));
    }
}
