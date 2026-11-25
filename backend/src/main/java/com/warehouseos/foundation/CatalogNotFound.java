package com.warehouseos.foundation;

import java.util.Optional;

public class CatalogNotFound extends RuntimeException {

    public CatalogNotFound(String resource) {
        super(resource + " was not found in this scope.");
    }

    public static <Item> Item require(Optional<Item> result, String resource) {
        return result.orElseThrow(() -> new CatalogNotFound(resource));
    }
}
