package com.warehouseos.master;

import java.util.Map;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record MasterWrite(@NotNull @Pattern(regexp = "ACTIVE|INACTIVE") String status,
        @NotNull Map<String, Object> attributes) {
}
