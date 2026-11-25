package com.warehouseos.foundation;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CatalogWrite(
        @NotBlank @Pattern(regexp = "^[A-Z0-9][A-Z0-9_-]{0,31}$",
                message = "Use 1 to 32 uppercase letters, digits, underscores or hyphens, starting with a letter or digit.")
        String code,
        @NotBlank @Size(max = 120) String name) {
}
