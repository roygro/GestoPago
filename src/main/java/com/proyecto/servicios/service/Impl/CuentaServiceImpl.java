package com.proyecto.servicios.service.Impl;

import com.proyecto.servicios.entity.sf.Cuenta;
import com.proyecto.servicios.entity.sf.Saldo;
import com.proyecto.servicios.exception.cliente.CuentaNoEncontradaException;
import com.proyecto.servicios.exception.cliente.ValidacionNegocioException;
import com.proyecto.servicios.model.cliente.CuentaResponse;
import com.proyecto.servicios.model.cliente.SaldoResponse;
import com.proyecto.servicios.repositorys.sf.CuentaRepository;
import com.proyecto.servicios.repositorys.sf.SaldoRepository;
import com.proyecto.servicios.security.UsuarioAutenticado;
import com.proyecto.servicios.service.CuentaService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class CuentaServiceImpl implements CuentaService {

    @Autowired
    private CuentaRepository cuentaRepository;

    @Autowired
    private SaldoRepository saldoRepository;

    @Autowired
    private UsuarioAutenticado usuarioAutenticado;

    @Override
    public CuentaResponse consultarPorNumeroCuenta(String numeroCuenta) {
        return toCuentaResponse(buscarPropiaOFallar(numeroCuenta));
    }

    @Override
    public SaldoResponse consultarSaldo(String numeroCuenta) {
        Cuenta cuenta = buscarPropiaOFallar(numeroCuenta);
        SaldoResponse dto = new SaldoResponse();
        if (cuenta.getSaldo() != null) {
            dto.setSaldoDisponible(cuenta.getSaldo().getSaldoDisponible());
            dto.setFechaActualizacion(cuenta.getSaldo().getFechaActualizacion());
        }
        return dto;
    }

    @Override
    public List<CuentaResponse> consultarActivas() {
        // Solo las cuentas activas del cliente autenticado, no las de todos
        return cuentaRepository.findByClienteId(usuarioAutenticado.obtenerClienteId()).stream()
                .filter(c -> "ACTIVA".equals(c.getEstatus()))
                .map(this::toCuentaResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public SaldoResponse depositarSaldo(String numeroCuenta, BigDecimal monto) {
        if (monto == null || monto.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidacionNegocioException("El monto a depositar debe ser mayor a cero");
        }
        Cuenta cuenta = buscarPropiaOFallar(numeroCuenta);
        if (!"ACTIVA".equalsIgnoreCase(cuenta.getEstatus())) {
            throw new ValidacionNegocioException("La cuenta " + numeroCuenta + " no se encuentra activa");
        }

        Saldo saldo = saldoRepository.findByCuenta_NumeroCuentaConBloqueo(numeroCuenta)
                .orElseGet(() -> {
                    Saldo nuevo = new Saldo();
                    nuevo.setCuenta(cuenta);
                    nuevo.setSaldoDisponible(BigDecimal.ZERO);
                    return nuevo;
                });

        BigDecimal nuevoSaldo = saldo.getSaldoDisponible().add(monto);
        saldo.setSaldoDisponible(nuevoSaldo);
        saldo.setFechaActualizacion(LocalDateTime.now());
        saldoRepository.save(saldo);

        SaldoResponse dto = new SaldoResponse();
        dto.setSaldoDisponible(saldo.getSaldoDisponible());
        dto.setFechaActualizacion(saldo.getFechaActualizacion());
        return dto;
    }

    private Cuenta buscarPropiaOFallar(String numeroCuenta) {
        Cuenta cuenta = buscarOFallar(numeroCuenta);
        usuarioAutenticado.validarPropietario(cuenta.getCliente().getId());
        return cuenta;
    }

    private Cuenta buscarOFallar(String numeroCuenta) {
        return cuentaRepository.findByNumeroCuenta(numeroCuenta)
                .orElseThrow(() -> new CuentaNoEncontradaException(numeroCuenta));
    }

    private CuentaResponse toCuentaResponse(Cuenta cuenta) {
        CuentaResponse dto = new CuentaResponse();
        dto.setId(cuenta.getId());
        dto.setNumeroCuenta(cuenta.getNumeroCuenta());
        dto.setFechaApertura(cuenta.getFechaApertura());
        dto.setEstatus(cuenta.getEstatus());
        if (cuenta.getSaldo() != null) {
            SaldoResponse saldoDto = new SaldoResponse();
            saldoDto.setSaldoDisponible(cuenta.getSaldo().getSaldoDisponible());
            saldoDto.setFechaActualizacion(cuenta.getSaldo().getFechaActualizacion());
            dto.setSaldo(saldoDto);
        }
        return dto;
    }
}