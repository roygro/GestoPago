package com.proyecto.servicios.service;

import com.proyecto.servicios.model.cliente.CodigoPostalResponse;
import com.proyecto.servicios.model.cliente.EstadoCivilResponse;
import com.proyecto.servicios.model.cliente.NacionalidadResponse;
import com.proyecto.servicios.model.cliente.ProfesionResponse;
import com.proyecto.servicios.model.cliente.RangoSalarioResponse;

import java.util.List;

public interface CatalogoService {

    /** Estados civiles activos del catálogo, en el orden en que se dieron de alta. */
    List<EstadoCivilResponse> consultarEstadosCiviles();

    /** Nacionalidades activas del catálogo, ordenadas por país. */
    List<NacionalidadResponse> consultarNacionalidades();

    /** Consulta información de un código postal (estado, municipio y colonias). */
    CodigoPostalResponse consultarCodigoPostal(String codigoPostal);

    /** Catálogo estandarizado de profesiones. */
    List<ProfesionResponse> consultarProfesiones();

    /** Tabulador salarial por rangos. */
    List<RangoSalarioResponse> consultarRangosSalario();
}

