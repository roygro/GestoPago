package com.proyecto.servicios.model.cliente;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class DepositoRequest {

    @NotBlank(message = "El número de cuenta es obligatorio")
    @Pattern(regexp = "^\\d{16}$", message = "El número de cuenta debe contener exactamente 16 dígitos")
    @Schema(example = "1234567890123456")
    private String numeroCuenta;

    @NotNull(message = "El monto a depositar es obligatorio")
    @DecimalMin(value = "1.00", message = "El monto mínimo de depósito es $1.00")
    @DecimalMax(value = "50000.00", message = "El monto máximo por depósito es $50,000.00")
    @Schema(example = "500.00")
    private BigDecimal monto;
}
