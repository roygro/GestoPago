package com.proyecto.servicios.model.cliente;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CodigoPostalResponse {

    @Schema(example = "37800")
    private String codigoPostal;

    @Schema(example = "Guanajuato")
    private String estado;

    @Schema(example = "Dolores Hidalgo")
    private String municipio;

    @Schema(example = "[\"Centro\", \"Lindavista\", \"La Alameda\"]")
    private List<String> colonias;
}
