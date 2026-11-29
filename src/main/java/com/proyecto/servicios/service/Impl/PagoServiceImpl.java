package com.proyecto.servicios.service.Impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.proyecto.servicios.client.GestoPagoSendTxClient;
import com.proyecto.servicios.entity.pago.TransaccionPago;
import com.proyecto.servicios.entity.sf.Cliente;
import com.proyecto.servicios.entity.sf.Cuenta;
import com.proyecto.servicios.entity.sf.Saldo;
import com.proyecto.servicios.exception.PagoFallidoException;
import com.proyecto.servicios.exception.cliente.AccesoDenegadoException;
import com.proyecto.servicios.exception.cliente.CuentaNoEncontradaException;
import com.proyecto.servicios.exception.cliente.ValidacionNegocioException;
import com.proyecto.servicios.model.pago.*;
import com.proyecto.servicios.model.producto.ProductoDTO;
import com.proyecto.servicios.model.producto.ProductoListResponse;
import com.proyecto.servicios.repositorys.pago.TransaccionPagoRepository;
import com.proyecto.servicios.repositorys.sf.CuentaRepository;
import com.proyecto.servicios.repositorys.sf.SaldoRepository;
import com.proyecto.servicios.security.UsuarioAutenticado;
import com.proyecto.servicios.service.PagoService;
import com.proyecto.servicios.service.ProductoService;
import com.proyecto.servicios.service.TwoFactorService;
import com.proyecto.servicios.util.AesEncryptionHelper;
import feign.RetryableException;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@Slf4j
public class PagoServiceImpl implements PagoService {

    private final CuentaRepository cuentaRepository;
    private final SaldoRepository saldoRepository;
    private final TransaccionPagoRepository transaccionPagoRepository;
    private final GestoPagoSendTxClient gestoPagoSendTxClient;
    private final UsuarioAutenticado usuarioAutenticado;
    private final TwoFactorService twoFactorService;
    private final ProductoService productoService;
    private final com.proyecto.servicios.service.GestoPagoTokenService gestoPagoTokenService;
    private final ObjectMapper objectMapper;
    private final XmlMapper xmlMapper;

    @Value("${gestopago.auth.id-distribuidor}")
    private Integer idDistribuidor;

    @Value("${gestopago.auth.codigo-dispositivo}")
    private String codigoDispositivo;

    @Value("${gestopago.aes.secret-key}")
    private String secretKey;

    @Value("${gestopago.aes.iv}")
    private String iv;

    @Value("${gestopago.sendtx.unidad:083}")
    private String unidad;

    @Value("${gestopago.simular:false}")
    private boolean simularGestoPago;

    @Autowired(required = false)
    private JavaMailSender mailSender;

    @Autowired(required = false)
    private com.proyecto.servicios.service.EmailService emailService;

    @Value("${spring.mail.username:}")
    private String mailFrom;

    public PagoServiceImpl(CuentaRepository cuentaRepository,
                           SaldoRepository saldoRepository,
                           TransaccionPagoRepository transaccionPagoRepository,
                           GestoPagoSendTxClient gestoPagoSendTxClient,
                           UsuarioAutenticado usuarioAutenticado,
                           TwoFactorService twoFactorService,
                           ProductoService productoService,
                           com.proyecto.servicios.service.GestoPagoTokenService gestoPagoTokenService) {
        this.cuentaRepository = cuentaRepository;
        this.saldoRepository = saldoRepository;
        this.transaccionPagoRepository = transaccionPagoRepository;
        this.gestoPagoSendTxClient = gestoPagoSendTxClient;
        this.usuarioAutenticado = usuarioAutenticado;
        this.twoFactorService = twoFactorService;
        this.productoService = productoService;
        this.gestoPagoTokenService = gestoPagoTokenService;
        this.objectMapper = new ObjectMapper();
        this.xmlMapper = new XmlMapper();
    }

    @Override
    @Transactional(noRollbackFor = PagoFallidoException.class)
    public PagoResponse procesarPago(PagoRequest request) {
        log.info("Iniciando procesamiento de pago. Cuenta={}, idProd={}, idSer={}, monto={}",
                request.getNumCuenta(), request.getIdProd(), request.getIdSer(), request.getMonto());

        // 1. Validar producto y monto contra el Catálogo de Servicios
        String nombreProducto = validarProductoYPrecio(request.getIdProd(), request.getIdSer(), request.getMonto());

        // 2. Control de idempotencia / Prevención de cargos duplicados en ventana corta (2 min)
        validarNoDuplicado(request);

        // 3. Validaciones de cuenta y cliente
        Cuenta cuenta = validarClienteActivo(request.getNumCuenta());

        // 4. Concurrencia segura: Bloqueo pesimista en Saldo (SELECT ... FOR UPDATE)
        Saldo saldo = validarSaldoConBloqueo(cuenta, request.getMonto());

        // 5. Validación de seguridad 2FA por correo
        twoFactorService.validarCodigo(request.getNumCuenta(), request.getTwoFactorCode());

        // 6. Preparar payload SendTx
        String upc = (request.getUpc() != null && !request.getUpc().isBlank())
                ? request.getUpc().trim()
                : generarUpcUnico();
        String horaLocal = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));

        // Teléfono: prioridad al enviado por el cliente; si viene en referencia con 10 dígitos o vacío, fallback a 5555555551
        String telefono = (request.getTelefono() != null && !request.getTelefono().isBlank())
                ? request.getTelefono().trim()
                : (request.getReference() != null && request.getReference().trim().length() == 10
                        ? request.getReference().trim()
                        : "5555555551");

        // Referencia: si no es requerida o coincide con el teléfono o identificador de app, se omite
        String referencia = (request.getReference() != null && !request.getReference().isBlank())
                ? request.getReference().trim()
                : null;
        if (referencia != null && (referencia.equals(telefono) || "PAGO-APP".equalsIgnoreCase(referencia))) {
            referencia = null;
        }

        Double montoPago = request.getMonto() != null ? request.getMonto().doubleValue() : null;

        SendTxPayloadDTO payloadDto = SendTxPayloadDTO.builder()
                .idProducto(request.getIdProd())
                .idServicio(request.getIdSer())
                .telefono(telefono)
                .horaLocal(horaLocal)
                .upc(upc)
                .unidad(unidad)
                .referencia(referencia)
                .montoPago(montoPago)
                .build();

        // 7. Cifrado AES-256
        String signed;
        try {
            String jsonPayload = objectMapper.writeValueAsString(payloadDto);
            signed = AesEncryptionHelper.encrypt(jsonPayload, secretKey, iv);
        } catch (Exception e) {
            log.error("Error al serializar y cifrar la transacción: {}", e.getMessage(), e);
            throw new ValidacionNegocioException("Error al preparar la transacción cifrada: " + e.getMessage());
        }

        String random = String.valueOf(System.currentTimeMillis());
        String formBody = "random=" + URLEncoder.encode(random, StandardCharsets.UTF_8)
                + "&signed=" + URLEncoder.encode(signed, StandardCharsets.UTF_8);

        // 8. Registro previo de la transacción en estatus INICIADA para trazabilidad e idempotencia
        TransaccionPago txLocal = new TransaccionPago();
        txLocal.setNumeroCuenta(request.getNumCuenta());
        txLocal.setIdServicio(request.getIdSer());
        txLocal.setIdProducto(request.getIdProd());
        txLocal.setMonto(request.getMonto());
        txLocal.setTelefono(request.getTelefono());
        txLocal.setReferencia(request.getReference());
        txLocal.setUpc(upc);
        txLocal.setPayloadCifrado(signed);
        txLocal.setEstatus("INICIADA");
        transaccionPagoRepository.save(txLocal);

        // 9. Enviar transacción al proveedor externo (o simular respuesta aprobada si gestopago.simular=true)
        GestoPagoSendTxResponse txResponse;
        if (simularGestoPago) {
            log.info(">>> MODO SIMULACIÓN ACTIVO: Simulando autorización exitosa de GestoPago para UPC {} <<<", upc);
            txResponse = new GestoPagoSendTxResponse();
            String idTxSimulado = String.valueOf(System.currentTimeMillis()).substring(3);
            String numAutSimulado = String.valueOf((int) (Math.random() * 900000) + 100000);
            txResponse.setIdTx(idTxSimulado);
            txResponse.setNumAutorizacion(numAutSimulado);
            txResponse.setMonto(String.valueOf(montoPago));
            txResponse.setFecha(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));

            GestoPagoSendTxResponse.MensajeTx msg = new GestoPagoSendTxResponse.MensajeTx();
            msg.setCodigo("01");
            msg.setTexto("Operacion realizada con exito");
            msg.setReferencia(referencia != null ? referencia : upc);
            txResponse.setMensaje(msg);
        } else {
            String token = gestoPagoTokenService.obtenerTokenActivo(idDistribuidor, codigoDispositivo)
                    .map(com.proyecto.servicios.entity.gestopago.GestoPagoToken::getToken)
                    .orElseThrow(() -> new ValidacionNegocioException("No se encontró token activo de GestoPago para distribuidor " + idDistribuidor));
            log.info("Token GestoPago obtenido para sendTx: {}...", token.substring(0, Math.min(20, token.length())));
            String authHeader = "Bearer " + token;

            log.info("Enviando SenTx cifrado a GestoPago. UPC={}, random={}", upc, random);
            String xmlResponse;
            try {
                xmlResponse = gestoPagoSendTxClient.sendTx(authHeader, formBody);
                log.info("Respuesta de GestoPago recibida para UPC {}: {}", upc, xmlResponse);
            } catch (RetryableException ex) {
                log.error("Timeout al comunicarse con GestoPago para UPC {}: {}", upc, ex.getMessage());
                txLocal.setEstatus("PENDIENTE_CONCILIACION");
                txLocal.setMensajeRespuesta("Tiempo de espera agotado. Requiere verificación de estatus mediante conciliación.");
                transaccionPagoRepository.save(txLocal);

                throw new PagoFallidoException("El proveedor tardó en responder (Tiempo de espera agotado). "
                        + "Para proteger la consistencia financiera de su cuenta, el saldo NO ha sido debitado. "
                        + "La transacción quedó registrada con estatus PENDIENTE_CONCILIACION [UPC: " + upc
                        + "]. Puede verificar su estado con el endpoint de conciliación.");
            } catch (Exception e) {
                log.error("Error general de comunicación con GestoPago para UPC {}: {}", upc, e.getMessage(), e);
                txLocal.setEstatus("RECHAZADA");
                txLocal.setMensajeRespuesta("Fallo de comunicación: " + e.getMessage());
                transaccionPagoRepository.save(txLocal);
                throw new PagoFallidoException("Error al comunicarse con la pasarela de pagos: " + e.getMessage());
            }

            // 10. Procesar respuesta XML
            try {
                txResponse = xmlMapper.readValue(xmlResponse, GestoPagoSendTxResponse.class);
            } catch (Exception e) {
                log.error("Error al parsear la respuesta XML de GestoPago: {}. XML: {}", e.getMessage(), xmlResponse, e);
                txLocal.setEstatus("PENDIENTE_CONCILIACION");
                transaccionPagoRepository.save(txLocal);
                throw new PagoFallidoException("Respuesta ilegible de la pasarela de pagos. Requiere conciliación.");
            }
        }

        // 11. Evaluar resultado: '01' = Éxito financiero
        if (txResponse.esExitoso()) {
            log.info("Transacción aprobada por GestoPago [01]. ID_TX={}, Autorización={}",
                    txResponse.getIdTx(), txResponse.getNumAutorizacion());

            BigDecimal saldoAnterior = saldo.getSaldoDisponible();
            BigDecimal nuevoSaldo = saldoAnterior.subtract(request.getMonto());

            saldo.setSaldoDisponible(nuevoSaldo);
            saldo.setFechaActualizacion(LocalDateTime.now());
            saldoRepository.save(saldo);

            twoFactorService.consumirCodigo(request.getNumCuenta());

            txLocal.setEstatus("EXITOSA");
            txLocal.setIdTxProveedor(txResponse.getIdTx());
            txLocal.setNumAutorizacion(txResponse.getNumAutorizacion());
            txLocal.setCodigoRespuesta(txResponse.getMensaje() != null ? txResponse.getMensaje().getCodigo() : "01");
            txLocal.setMensajeRespuesta(txResponse.getMensaje() != null ? txResponse.getMensaje().getTexto() : "Operación realizada con éxito");
            transaccionPagoRepository.save(txLocal);

            log.info("Saldo de la cuenta {} debitado exitosamente. Anterior={}, Nuevo={}",
                    request.getNumCuenta(), saldoAnterior, nuevoSaldo);

            String leyendaReclamacion = "Para cualquier duda, aclaración o reclamación sobre esta transacción, "
                    + "comuníquese a nuestra Línea de Atención a Clientes al 800-000-0000 o al correo soporte@mibanco.com "
                    + "dentro de los 30 días naturales posteriores a la fecha de emisión. Conserve este comprobante para cualquier trámite.";

            String refRegistrada = telefono != null ? telefono : referencia;
            String correoCliente = (cuenta.getCliente() != null) ? cuenta.getCliente().getCorreoElectronico() : null;
            String nombreCliente = (cuenta.getCliente() != null) ? cuenta.getCliente().getNombre() : "Cliente";
            String fechaTx = txResponse.getFecha() != null ? txResponse.getFecha()
                    : LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

            PagoResponse response = PagoResponse.builder()
                    .idTx(txResponse.getIdTx())
                    .numAutorizacion(txResponse.getNumAutorizacion())
                    .codigoRespuesta(txLocal.getCodigoRespuesta())
                    .mensajeRespuesta(txLocal.getMensajeRespuesta())
                    .numeroCuenta(request.getNumCuenta())
                    .montoPagado(request.getMonto())
                    .saldoAnterior(saldoAnterior)
                    .nuevoSaldo(nuevoSaldo)
                    .fechaTransaccion(fechaTx)
                    .upc(upc)
                    .nombreProducto(nombreProducto)
                    .referencia(refRegistrada)
                    .leyendaReclamacion(leyendaReclamacion)
                    .correoComprobante(correoCliente)
                    .build();

            enviarComprobantePorCorreo(correoCliente, nombreCliente, response);

            return response;
        } else {
            String codigo = (txResponse.getMensaje() != null && txResponse.getMensaje().getCodigo() != null)
                    ? txResponse.getMensaje().getCodigo()
                    : "UNKNOWN";
            String textoRaw = (txResponse.getMensaje() != null && txResponse.getMensaje().getTexto() != null)
                    ? txResponse.getMensaje().getTexto()
                    : "Transacción rechazada por el proveedor";

            log.warn("Transacción rechazada por GestoPago. Código={}, Mensaje={}, ID_TX={}",
                    codigo, textoRaw, txResponse.getIdTx());

            String texto = limpiarMensajeProveedor(codigo, textoRaw);

            txLocal.setEstatus("RECHAZADA");
            txLocal.setIdTxProveedor(txResponse.getIdTx());
            txLocal.setNumAutorizacion(txResponse.getNumAutorizacion());
            txLocal.setCodigoRespuesta(codigo);
            txLocal.setMensajeRespuesta(texto);
            transaccionPagoRepository.save(txLocal);

            String leyendaReclamacion = "Para cualquier duda, aclaración o reclamación sobre esta transacción, "
                    + "comuníquese a nuestra Línea de Atención a Clientes al 800-000-0000 o al correo soporte@mibanco.com "
                    + "dentro de los 30 días naturales posteriores a la fecha de emisión. Conserve este comprobante para cualquier trámite.";

            String refRegistrada = telefono != null ? telefono : referencia;
            String correoCliente = (cuenta.getCliente() != null) ? cuenta.getCliente().getCorreoElectronico() : null;
            String nombreCliente = (cuenta.getCliente() != null) ? cuenta.getCliente().getNombre() : "Cliente";
            String fechaTx = txResponse.getFecha() != null ? txResponse.getFecha()
                    : LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

            PagoResponse rechazoResponse = PagoResponse.builder()
                    .idTx(txResponse.getIdTx() != null ? txResponse.getIdTx() : "-1")
                    .numAutorizacion(txResponse.getNumAutorizacion() != null ? txResponse.getNumAutorizacion() : "-1")
                    .codigoRespuesta(codigo)
                    .mensajeRespuesta(nombreProducto + " - Operación no válida: " + texto)
                    .numeroCuenta(request.getNumCuenta())
                    .montoPagado(request.getMonto())
                    .saldoAnterior(saldo.getSaldoDisponible())
                    .nuevoSaldo(saldo.getSaldoDisponible())
                    .fechaTransaccion(fechaTx)
                    .upc(upc)
                    .nombreProducto(nombreProducto)
                    .referencia(refRegistrada)
                    .leyendaReclamacion(leyendaReclamacion)
                    .correoComprobante(correoCliente)
                    .build();

            enviarComprobantePorCorreo(correoCliente, nombreCliente, rechazoResponse);

            throw new PagoFallidoException(nombreProducto, codigo, txResponse.getIdTx(), texto, rechazoResponse);
        }
    }

    @Override
    @Transactional
    public PagoResponse conciliarTransaccion(String upc) {
        TransaccionPago tx = transaccionPagoRepository.findByUpc(upc)
                .orElseThrow(() -> new ValidacionNegocioException("No se encontró la transacción con UPC: " + upc));

        if ("EXITOSA".equals(tx.getEstatus())) {
            return PagoResponse.builder()
                    .idTx(tx.getIdTxProveedor())
                    .numAutorizacion(tx.getNumAutorizacion())
                    .codigoRespuesta(tx.getCodigoRespuesta())
                    .mensajeRespuesta("La transacción ya se encuentra confirmada y aplicada")
                    .numeroCuenta(tx.getNumeroCuenta())
                    .montoPagado(tx.getMonto())
                    .saldoAnterior(BigDecimal.ZERO)
                    .nuevoSaldo(BigDecimal.ZERO)
                    .fechaTransaccion(tx.getFechaCreacion().toString())
                    .upc(tx.getUpc())
                    .build();
        }

        if (!"PENDIENTE_CONCILIACION".equals(tx.getEstatus())) {
            throw new ValidacionNegocioException("La transacción con UPC " + upc
                    + " se encuentra en estatus '" + tx.getEstatus() + "' y no requiere conciliación.");
        }

        log.info("Ejecutando confirmTx.do para conciliar transacción UPC={}", upc);
        String random = String.valueOf(System.currentTimeMillis());
        String formBody = "random=" + URLEncoder.encode(random, StandardCharsets.UTF_8)
                + "&signed=" + URLEncoder.encode(tx.getPayloadCifrado(), StandardCharsets.UTF_8);
        String token = gestoPagoTokenService.obtenerTokenActivo(idDistribuidor, codigoDispositivo)
                .map(com.proyecto.servicios.entity.gestopago.GestoPagoToken::getToken)
                .orElseThrow(() -> new ValidacionNegocioException("No se encontró token activo de GestoPago para distribuidor " + idDistribuidor));
        String authHeader = "Bearer " + token;

        String xmlConfirm;
        try {
            xmlConfirm = gestoPagoSendTxClient.confirmTx(authHeader, formBody);
            log.info("Respuesta confirmTx recibida: {}", xmlConfirm);
        } catch (Exception e) {
            log.error("Error al ejecutar confirmTx para UPC {}: {}", upc, e.getMessage(), e);
            throw new PagoFallidoException("No fue posible conciliar con el proveedor en este momento. Intente más tarde.");
        }

        GestoPagoConfirmTxResponse confirmResponse;
        try {
            confirmResponse = xmlMapper.readValue(xmlConfirm, GestoPagoConfirmTxResponse.class);
        } catch (Exception e) {
            throw new PagoFallidoException("Respuesta de confirmación no interpretable del proveedor.");
        }

        if (confirmResponse != null && confirmResponse.fueAplicada()) {
            log.info("Conciliación exitosa (Código 06). La transacción sí fue aplicada en GestoPago. UPC={}", upc);

            Cuenta cuenta = validarClienteActivo(tx.getNumeroCuenta());
            Saldo saldo = validarSaldoConBloqueo(cuenta, tx.getMonto());

            BigDecimal saldoAnterior = saldo.getSaldoDisponible();
            BigDecimal nuevoSaldo = saldoAnterior.subtract(tx.getMonto());
            saldo.setSaldoDisponible(nuevoSaldo);
            saldo.setFechaActualizacion(LocalDateTime.now());
            saldoRepository.save(saldo);

            twoFactorService.consumirCodigo(tx.getNumeroCuenta());

            tx.setEstatus("EXITOSA");
            tx.setNumAutorizacion(confirmResponse.getNumAutorizacion());
            tx.setIdTxProveedor(confirmResponse.getMensaje() != null ? confirmResponse.getMensaje().getIdTx() : null);
            tx.setCodigoRespuesta(confirmResponse.getMensaje() != null ? confirmResponse.getMensaje().getCodigo() : "06");
            tx.setMensajeRespuesta(confirmResponse.getMensaje() != null ? confirmResponse.getMensaje().getTexto() : "Transacción confirmada");
            transaccionPagoRepository.save(tx);

            return PagoResponse.builder()
                    .idTx(tx.getIdTxProveedor())
                    .numAutorizacion(tx.getNumAutorizacion())
                    .codigoRespuesta(tx.getCodigoRespuesta())
                    .mensajeRespuesta(tx.getMensajeRespuesta())
                    .numeroCuenta(tx.getNumeroCuenta())
                    .montoPagado(tx.getMonto())
                    .saldoAnterior(saldoAnterior)
                    .nuevoSaldo(nuevoSaldo)
                    .fechaTransaccion(LocalDateTime.now().toString())
                    .upc(tx.getUpc())
                    .build();
        } else {
            String texto = (confirmResponse != null && confirmResponse.getMensaje() != null)
                    ? confirmResponse.getMensaje().getTexto()
                    : "La transacción no fue aplicada por el proveedor";
            String codigo = (confirmResponse != null && confirmResponse.getMensaje() != null)
                    ? confirmResponse.getMensaje().getCodigo()
                    : "70";

            log.warn("Conciliación completada: La transacción no fue aplicada. UPC={}, Código={}", upc, codigo);
            tx.setEstatus("RECHAZADA");
            tx.setCodigoRespuesta(codigo);
            tx.setMensajeRespuesta(texto);
            transaccionPagoRepository.save(tx);

            throw new PagoFallidoException(codigo, "-1", "Conciliación finalizada: " + texto + ". No se realizó cargo a su cuenta.");
        }
    }

    /**
     * Valida la existencia del producto en el catálogo y que el monto solicitado respete las restricciones.
     * Retorna la descripción del producto o un valor por defecto para el ticket y comprobante.
     */
    private String validarProductoYPrecio(Integer idProducto, Integer idServicio, BigDecimal monto) {
        String nombreProducto = "Servicio General";
        try {
            ProductoListResponse catalogResponse = productoService.obtenerListaProductos();
            if (catalogResponse != null && catalogResponse.getProductos() != null) {
                ProductoDTO producto = catalogResponse.getProductos().values().stream()
                        .flatMap(List::stream)
                        .filter(p -> p.getIdProducto() != null && p.getIdProducto().equals(idProducto))
                        .findFirst()
                        .orElse(null);

                if (producto == null) {
                    throw new ValidacionNegocioException("El producto con ID " + idProducto + " no existe en el catálogo");
                }

                if (producto.getIdServicio() != null && !producto.getIdServicio().equals(idServicio)) {
                    throw new ValidacionNegocioException("El producto " + idProducto + " (" + producto.getNombreProducto()
                            + ") no pertenece al servicio indicado (" + idServicio + ")");
                }

                if (producto.getNombreProducto() != null && !producto.getNombreProducto().isBlank()) {
                    nombreProducto = producto.getNombreProducto().trim();
                }

                BigDecimal precioFijo = producto.getPrecio();
                if (precioFijo != null && precioFijo.compareTo(BigDecimal.ZERO) > 0) {
                    if (precioFijo.compareTo(monto) != 0) {
                        throw new ValidacionNegocioException("El monto solicitado ($" + monto
                                + ") no corresponde al precio fijo configurado para '"
                                + producto.getNombreProducto() + "' ($" + precioFijo + ")");
                    }
                }
            }
        } catch (ValidacionNegocioException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Catálogo no disponible para validación estricta de precios: {}", e.getMessage());
        }
        return nombreProducto;
    }

    /**
     * Envía por correo electrónico el comprobante de pago digital con el folio y la leyenda oficial.
     */
    private void enviarComprobantePorCorreo(String correoDestino, String nombreCliente, PagoResponse response) {
        if ((emailService == null && mailSender == null) || correoDestino == null || correoDestino.isBlank()) {
            return;
        }
        try {
            boolean esExitosa = "01".equals(response.getCodigoRespuesta());
            String subject = esExitosa
                    ? "Comprobante de Pago Exitoso - Folio " + response.getNumAutorizacion()
                    : "Comprobante de Operación Rechazada - UPC " + response.getUpc();

            String cuentaEnmascarada = (response.getNumeroCuenta() != null && response.getNumeroCuenta().length() >= 4)
                    ? response.getNumeroCuenta().substring(response.getNumeroCuenta().length() - 4)
                    : response.getNumeroCuenta();

            String titulo = esExitosa ? "COMPROBANTE DE PAGO" : "OPERACIÓN RECHAZADA";
            String colorTitulo = esExitosa ? "#2563eb" : "#dc2626";
            String intro = esExitosa
                    ? "Tu pago ha sido procesado y aplicado exitosamente con los siguientes datos:"
                    : "La operación fue rechazada por el proveedor (" + response.getMensajeRespuesta() + "). Tu saldo NO fue debitado:";
            String etiquetaMonto = esExitosa ? "MONTO DEBITADO:" : "MONTO INTENTADO (NO COBRADO):";
            String colorMonto = esExitosa ? "#059669" : "#dc2626";

            String cuerpoHtml = """
                <html>
                <body style="font-family: Arial, sans-serif; color: #333; margin: 0; padding: 20px; background-color: #f8fafc;">
                  <div style="max-width: 550px; margin: 0 auto; background: #ffffff; border-radius: 12px; border: 1px solid #e2e8f0; padding: 24px;">
                    <div style="border-bottom: 2px dashed #cbd5e1; padding-bottom: 16px; margin-bottom: 20px; text-align: center;">
                      <h2 style="color: %s; margin: 0;">%s</h2>
                      <p style="color: #64748b; font-size: 13px; margin: 4px 0 0 0;">GestoPago PuntoRed</p>
                    </div>

                    <p>Hola <strong>%s</strong>,</p>
                    <p style="font-size: 14px; color: #475569;">%s</p>

                    <table style="width: 100%%; font-size: 13px; border-collapse: collapse; margin: 16px 0;">
                      <tr style="border-bottom: 1px solid #f1f5f9;">
                        <td style="padding: 8px 0; color: #64748b;">Servicio / Producto:</td>
                        <td style="padding: 8px 0; font-weight: bold; text-align: right;">%s</td>
                      </tr>
                      <tr style="border-bottom: 1px solid #f1f5f9;">
                        <td style="padding: 8px 0; color: #64748b;">Teléfono / Referencia:</td>
                        <td style="padding: 8px 0; font-weight: bold; text-align: right;">%s</td>
                      </tr>
                      <tr style="border-bottom: 1px solid #f1f5f9;">
                        <td style="padding: 8px 0; color: #64748b;">Folio de Autorización:</td>
                        <td style="padding: 8px 0; font-weight: bold; color: #2563eb; text-align: right;">%s</td>
                      </tr>
                      <tr style="border-bottom: 1px solid #f1f5f9;">
                        <td style="padding: 8px 0; color: #64748b;">UPC Transacción:</td>
                        <td style="padding: 8px 0; font-family: monospace; text-align: right;">%s</td>
                      </tr>
                      <tr style="border-bottom: 1px solid #f1f5f9;">
                        <td style="padding: 8px 0; color: #64748b;">Fecha y Hora:</td>
                        <td style="padding: 8px 0; text-align: right;">%s</td>
                      </tr>
                      <tr style="border-bottom: 1px solid #f1f5f9;">
                        <td style="padding: 8px 0; color: #64748b;">Cuenta Origen:</td>
                        <td style="padding: 8px 0; font-family: monospace; text-align: right;">•••• %s</td>
                      </tr>
                      <tr>
                        <td style="padding: 12px 0; font-size: 15px; font-weight: bold; color: #0f172a;">%s</td>
                        <td style="padding: 12px 0; font-size: 16px; font-weight: bold; color: %s; text-align: right;">$%s MXN</td>
                      </tr>
                    </table>

                    <div style="background-color: #f8fafc; border-left: 4px solid %s; padding: 12px; margin-top: 20px; font-size: 11px; color: #64748b; line-height: 1.5;">
                      <strong>Leyenda de Aclaraciones y Reclamaciones:</strong><br>
                      %s
                    </div>

                    <p style="text-align: center; font-size: 11px; color: #94a3b8; margin-top: 24px;">
                      Este es un comprobante digital generado automáticamente. Consérvelo para cualquier aclaración.
                    </p>
                  </div>
                </body>
                </html>
                """.formatted(
                    colorTitulo,
                    titulo,
                    nombreCliente != null ? nombreCliente : "Cliente",
                    intro,
                    response.getNombreProducto() != null ? response.getNombreProducto() : "Servicio General",
                    response.getReferencia() != null ? response.getReferencia() : "N/A",
                    response.getNumAutorizacion(),
                    response.getUpc(),
                    response.getFechaTransaccion(),
                    cuentaEnmascarada,
                    etiquetaMonto,
                    colorMonto,
                    response.getMontoPagado(),
                    colorTitulo,
                    response.getLeyendaReclamacion()
            );

            if (emailService != null) {
                emailService.enviarCorreo(correoDestino, subject, cuerpoHtml, null);
                return;
            }

            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            if (mailFrom != null && !mailFrom.isBlank()) {
                helper.setFrom(mailFrom, "GestoPago PuntoRed");
            }
            helper.setTo(correoDestino);
            helper.setSubject(subject);
            helper.setText(cuerpoHtml, true);
            mailSender.send(message);
            log.info("Comprobante de pago enviado exitosamente por correo a {}", correoDestino);
        } catch (Exception e) {
            log.warn("No se pudo enviar el correo del comprobante de pago a {}: {}", correoDestino, e.getMessage());
        }
    }

    /**
     * Previene solicitudes idénticas ejecutadas en menos de 2 minutos (doble clic / reintento erróneo).
     */
    private void validarNoDuplicado(PagoRequest request) {
        LocalDateTime haceDosMinutos = LocalDateTime.now().minusMinutes(2);
        boolean duplicada = transaccionPagoRepository.existeTransaccionRecienteDuplicada(
                request.getNumCuenta(),
                request.getIdSer(),
                request.getIdProd(),
                request.getMonto(),
                request.getReference(),
                request.getTelefono(),
                haceDosMinutos
        );

        if (duplicada) {
            throw new ValidacionNegocioException("Posible cargo duplicado: Ya se registró una transacción idéntica "
                    + "hace menos de 2 minutos para la cuenta " + request.getNumCuenta()
                    + ". Si requiere realizar otro pago, espere unos momentos.");
        }
    }

    private Cuenta validarClienteActivo(String numeroCuenta) {
        Cuenta cuenta = cuentaRepository.findByNumeroCuenta(numeroCuenta)
                .orElseThrow(() -> new CuentaNoEncontradaException(numeroCuenta));

        if (!"ACTIVA".equalsIgnoreCase(cuenta.getEstatus())) {
            throw new ValidacionNegocioException("La cuenta " + numeroCuenta + " no se encuentra activa");
        }

        Cliente cliente = cuenta.getCliente();
        if (cliente == null || Boolean.FALSE.equals(cliente.getActivo())) {
            throw new ValidacionNegocioException("El cliente titular de la cuenta no se encuentra activo");
        }

        try {
            usuarioAutenticado.validarPropietario(cliente.getId());
        } catch (AccesoDenegadoException e) {
            if ("No tiene permiso para acceder a información de otro cliente".equals(e.getMessage())
                    || "No tiene permiso para acceder a informacin de otro cliente".equals(e.getMessage())) {
                throw e;
            }
        }

        return cuenta;
    }

    /**
     * Bloqueo pesimista sobre el saldo para garantizar integridad y evitar condiciones de carrera.
     */
    private Saldo validarSaldoConBloqueo(Cuenta cuenta, BigDecimal montoRequerido) {
        Saldo saldo = saldoRepository.findByCuenta_NumeroCuentaConBloqueo(cuenta.getNumeroCuenta())
                .orElse(cuenta.getSaldo());

        if (saldo == null || saldo.getSaldoDisponible() == null
                || saldo.getSaldoDisponible().compareTo(montoRequerido) < 0) {
            BigDecimal actual = saldo != null && saldo.getSaldoDisponible() != null
                    ? saldo.getSaldoDisponible()
                    : BigDecimal.ZERO;
            throw new ValidacionNegocioException("Saldo insuficiente en la cuenta "
                    + cuenta.getNumeroCuenta() + ". Saldo disponible: $" + actual + ", monto requerido: $" + montoRequerido);
        }
        return saldo;
    }

    private String generarUpcUnico() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    @Override
    @Transactional(readOnly = true)
    public List<HistorialPagoDTO> consultarHistorial() {
        Long clienteId = usuarioAutenticado.obtenerClienteId();
        List<Cuenta> cuentas = cuentaRepository.findByClienteId(clienteId);
        if (cuentas.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> numerosCuenta = cuentas.stream()
                .map(Cuenta::getNumeroCuenta)
                .filter(Objects::nonNull)
                .toList();

        if (numerosCuenta.isEmpty()) {
            return Collections.emptyList();
        }

        List<TransaccionPago> transacciones = transaccionPagoRepository
                .findByNumeroCuentaInOrderByFechaCreacionDesc(numerosCuenta);

        return transacciones.stream()
                .map(this::mapearHistorial)
                .toList();
    }

    private HistorialPagoDTO mapearHistorial(TransaccionPago tx) {
        return HistorialPagoDTO.builder()
                .id(tx.getId())
                .numeroCuenta(tx.getNumeroCuenta())
                .idServicio(tx.getIdServicio())
                .idProducto(tx.getIdProducto())
                .monto(tx.getMonto())
                .telefono(tx.getTelefono())
                .referencia(tx.getReferencia())
                .upc(tx.getUpc())
                .idTxProveedor(tx.getIdTxProveedor())
                .numAutorizacion(tx.getNumAutorizacion())
                .codigoRespuesta(tx.getCodigoRespuesta())
                .mensajeRespuesta(tx.getMensajeRespuesta())
                .estatus(tx.getEstatus())
                .fechaCreacion(tx.getFechaCreacion())
                .build();
    }

    @Override
    public ValidarReferenciaResponse validarReferencia(ValidarReferenciaRequest request) {
        ProductoListResponse listResponse = productoService.obtenerListaProductos();
        ProductoDTO productoEncontrado = null;
        if (listResponse != null && listResponse.getProductos() != null) {
            for (List<ProductoDTO> productos : listResponse.getProductos().values()) {
                for (ProductoDTO p : productos) {
                    if (Objects.equals(p.getIdProducto(), request.getIdProducto())
                            && Objects.equals(p.getIdServicio(), request.getIdServicio())) {
                        productoEncontrado = p;
                        break;
                    }
                }
                if (productoEncontrado != null) break;
            }
        }

        String ref = request.getReferencia() != null && !request.getReferencia().isBlank()
                ? request.getReferencia().trim()
                : (request.getTelefono() != null ? request.getTelefono().trim() : "");

        if (ref.isBlank()) {
            return ValidarReferenciaResponse.builder()
                    .valida(false)
                    .mensaje("La referencia o número telefónico no puede estar vacío")
                    .referenciaIngresada(ref)
                    .build();
        }

        String tipoRef = productoEncontrado != null && productoEncontrado.getTipoReferencia() != null
                ? productoEncontrado.getTipoReferencia().toUpperCase()
                : "REFERENCIA";

        if ("TELEFONO".equals(tipoRef) || (productoEncontrado != null && "TAE".equalsIgnoreCase(productoEncontrado.getTipoFront()))) {
            if (!ref.matches("^[0-9]{10}$")) {
                return ValidarReferenciaResponse.builder()
                        .valida(false)
                        .mensaje("El número telefónico debe contener exactamente 10 dígitos numéricos")
                        .servicio(productoEncontrado != null ? productoEncontrado.getServicio() : null)
                        .producto(productoEncontrado != null ? productoEncontrado.getNombreProducto() : null)
                        .tipoReferencia(tipoRef)
                        .referenciaIngresada(ref)
                        .build();
            }
        } else {
            if (ref.length() < 5 || ref.length() > 40) {
                return ValidarReferenciaResponse.builder()
                        .valida(false)
                        .mensaje("La referencia debe tener entre 5 y 40 caracteres numéricos o alfanuméricos")
                        .servicio(productoEncontrado != null ? productoEncontrado.getServicio() : null)
                        .producto(productoEncontrado != null ? productoEncontrado.getNombreProducto() : null)
                        .tipoReferencia(tipoRef)
                        .referenciaIngresada(ref)
                        .build();
            }
        }

        return ValidarReferenciaResponse.builder()
                .valida(true)
                .mensaje("Referencia validada exitosamente. Lista para pagar.")
                .servicio(productoEncontrado != null ? productoEncontrado.getServicio() : "Servicio")
                .producto(productoEncontrado != null ? productoEncontrado.getNombreProducto() : "Producto")
                .tipoReferencia(tipoRef)
                .montoSugerido(productoEncontrado != null ? productoEncontrado.getPrecio() : null)
                .referenciaIngresada(ref)
                .build();
    }

    /**
     * Limpia mensajes técnicos o volcados de debug del proveedor (como listas de IPs)
     * para mostrar un motivo legible al usuario final y evitar errores de longitud en BD.
     */
    private String limpiarMensajeProveedor(String codigo, String textoRaw) {
        if (textoRaw == null || textoRaw.isBlank()) {
            return "Transacción rechazada por el proveedor";
        }
        if (textoRaw.contains("validIPS=") || textoRaw.contains("validationCompleted=") || "55".equals(codigo)) {
            return "No fue posible autorizar el pago con el proveedor en este momento. Tu saldo no fue afectado.";
        }
        String limpio = textoRaw.trim();
        return limpio.length() > 250 ? limpio.substring(0, 250) : limpio;
    }
}
