package com.warehouseos.foundation;

import java.util.List;

import org.springframework.data.domain.PageRequest;

public record ResultPage<Item>(List<Item> items, int page, int size, long totalElements) {

    public static <Item> ResultPage<Item> of(List<Item> items, PageRequest page, long total) {
        return new ResultPage<>(items, page.getPageNumber(), page.getPageSize(), total);
    }
}
