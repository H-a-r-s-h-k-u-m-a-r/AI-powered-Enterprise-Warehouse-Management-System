package com.warehouseos.outbound;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

record OutboundOrderInput(@Size(max=80) String code, @Size(max=120) String externalReference,
        @NotNull @Valid Header header, @NotEmpty @Size(max=100) List<@NotNull @Valid Line> lines) {

    record Header(@NotBlank @Size(max=24) String type, @NotBlank @Size(max=16) String priority,
            @NotBlank @Size(max=16) String serviceLevel, @Size(max=60) String customer,
            @Size(max=60) String store, @Size(max=60) String supplier, @Positive Long destinationWarehouseId,
            @Size(max=60) String destination, @Size(max=60) String route, @Size(max=60) String eventCode,
            @NotNull LocalDate requestedShipDate, @NotNull LocalDate lateShipDate, LocalDate deliveryDate,
            @Size(max=500) String deliveryInstructions) {}

    record Line(@NotBlank @Size(max=80) String lineReference, @NotBlank @Size(max=80) String item,
            @NotBlank @Size(max=16) String uom, @NotNull @Positive @Digits(integer=18,fraction=6) BigDecimal quantity,
            @Size(max=80) String lot, @Min(0) @Max(36500) Integer minShelfLifeDays) {}
}
