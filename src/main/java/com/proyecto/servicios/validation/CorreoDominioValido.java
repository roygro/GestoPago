package com.proyecto.servicios.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.*;

@Documented
@Constraint(validatedBy = CorreoDominioValidoValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface CorreoDominioValido {
    String message() default "El dominio del correo electrónico no es válido (usa un proveedor reconocido como @gmail.com, @hotmail.com, @outlook.com, @yahoo.com o institucional .edu.mx)";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}
