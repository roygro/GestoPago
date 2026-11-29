package com.proyecto.servicios.model.cliente;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RangoSalarioResponse {

    @Schema(example = "1")
    private Integer id;

    @Schema(example = "$10,000.00 - $20,000.00 MXN")
    private String descripcion;

    @Schema(example = "10000.00")
    private BigDecimal minimo;

    @Schema(example = "20000.00")
    private BigDecimal maximo;
}
