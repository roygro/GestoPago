package com.proyecto.servicios.model.cliente;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProfesionResponse {

    @Schema(example = "1")
    private Integer id;

    @Schema(example = "Ingeniería en Software")
    private String nombre;
}
