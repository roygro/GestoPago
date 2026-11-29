package com.proyecto.servicios.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.util.Set;

public class CorreoDominioValidoValidator implements ConstraintValidator<CorreoDominioValido, String> {

    private static final Set<String> DOMINIOS_PERMITIDOS = Set.of(
            "gmail.com",
            "hotmail.com",
            "hotmail.es",
            "outlook.com",
            "outlook.es",
            "live.com",
            "live.com.mx",
            "yahoo.com",
            "yahoo.com.mx",
            "yahoo.es",
            "icloud.com",
            "me.com",
            "proton.me",
            "protonmail.com",
            "msn.com",
            "aol.com"
    );

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null || value.isBlank()) {
            return true; // @NotBlank se encarga de validar requerido
        }
        String correo = value.trim().toLowerCase();
        int arroba = correo.lastIndexOf('@');
        if (arroba <= 0 || arroba == correo.length() - 1) {
            return false;
        }
        String dominio = correo.substring(arroba + 1);
        if (DOMINIOS_PERMITIDOS.contains(dominio)) {
            return true;
        }
        return dominio.endsWith(".edu.mx")
                || dominio.endsWith(".gob.mx")
                || dominio.endsWith(".org.mx")
                || dominio.endsWith(".edu");
    }
}
