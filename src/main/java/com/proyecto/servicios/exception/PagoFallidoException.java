package com.proyecto.servicios.exception;

import com.proyecto.servicios.model.pago.PagoResponse;
import lombok.Getter;

@Getter
public class PagoFallidoException extends RuntimeException {

    private final String codigo;
    private final String idTx;
    private final PagoResponse datos;

    public PagoFallidoException(String mensaje) {
        super(mensaje);
        this.codigo = null;
        this.idTx = null;
        this.datos = null;
    }

    public PagoFallidoException(String codigo, String idTx, String mensaje) {
        super("Transacción rechazada por el proveedor [Código " + codigo + "]: " + mensaje);
        this.codigo = codigo;
        this.idTx = idTx;
        this.datos = null;
    }

    public PagoFallidoException(String producto, String codigo, String idTx, String mensaje) {
        this(producto, codigo, idTx, mensaje, null);
    }

    public PagoFallidoException(String producto, String codigo, String idTx, String mensaje, PagoResponse datos) {
        super((producto != null && !producto.isBlank() ? producto + " - " : "")
                + "Operación no válida: " + mensaje);
        this.codigo = codigo;
        this.idTx = idTx;
        this.datos = datos;
    }
}
