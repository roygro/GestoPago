package com.proyecto.servicios.controller;

import com.proyecto.servicios.entity.sf.Cliente;
import com.proyecto.servicios.exception.ErrorResponse;
import com.proyecto.servicios.exception.cliente.ClienteNoEncontradoException;
import com.proyecto.servicios.exception.cliente.ValidacionNegocioException;
import com.proyecto.servicios.model.RespuestaApi;
import com.proyecto.servicios.model.cliente.CredencialesRequest;
import com.proyecto.servicios.model.cliente.LoginRequest;
import com.proyecto.servicios.model.cliente.LoginResponse;
import com.proyecto.servicios.repositorys.sf.ClienteRepository;
import com.proyecto.servicios.security.UsuarioAutenticado;
import com.proyecto.servicios.service.Impl.TotpService;
import com.proyecto.servicios.service.LoginService;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/auth")
public class LoginController {

    @Autowired
    private LoginService loginService;

    @Autowired
    private ClienteRepository clienteRepository;

    @Autowired
    private UsuarioAutenticado usuarioAutenticado;

    @Autowired
    private TotpService totpService;

    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Created"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Conflict", content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping(value = "/credenciales", produces = MediaType.APPLICATION_JSON_VALUE, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RespuestaApi<LoginResponse>> crearCredenciales(@Valid @RequestBody CredencialesRequest req) {
        LoginResponse sesion = loginService.crearCredenciales(req.getClienteId(), req.getUsuario(), req.getPassword());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(RespuestaApi.de(HttpStatus.CREATED, "Credenciales creadas correctamente", sesion));
    }

    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping(value = "/login", produces = MediaType.APPLICATION_JSON_VALUE, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RespuestaApi<LoginResponse>> login(@Valid @RequestBody LoginRequest request) {
        LoginResponse sesion = loginService.autenticar(request);
        return ResponseEntity.ok(RespuestaApi.de(HttpStatus.OK, "Inicio de sesión exitoso", sesion));
    }

    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping(value = "/logout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RespuestaApi<Void>> logout(HttpServletRequest request) {
        // El filtro ya validó que el header exista y empiece con "Bearer "
        String token = request.getHeader("Authorization").substring(7).trim();
        loginService.cerrarSesion(token);
        return ResponseEntity.ok(RespuestaApi.de(HttpStatus.OK, "Sesión cerrada correctamente", null));
    }

    @GetMapping(value = "/2fa/totp/estado", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RespuestaApi<Map<String, Boolean>>> estadoTotp() {
        Long clienteId = usuarioAutenticado.obtenerClienteId();
        Cliente cliente = clienteRepository.findById(clienteId)
                .orElseThrow(() -> new ClienteNoEncontradoException("id " + clienteId));
        boolean habilitado = Boolean.TRUE.equals(cliente.getTotpHabilitado());
        return ResponseEntity.ok(RespuestaApi.de(HttpStatus.OK, "Estado de Google Authenticator consultado",
                Map.of("habilitado", habilitado)));
    }

    @PostMapping(value = "/2fa/totp/configurar", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RespuestaApi<Map<String, String>>> configurarTotp() {
        Long clienteId = usuarioAutenticado.obtenerClienteId();
        Cliente cliente = clienteRepository.findById(clienteId)
                .orElseThrow(() -> new ClienteNoEncontradoException("id " + clienteId));

        String secreto = totpService.generarSecreto();
        cliente.setTotpSecret(secreto);
        cliente.setTotpHabilitado(false);
        clienteRepository.save(cliente);

        String identificador = cliente.getCorreoElectronico() != null ? cliente.getCorreoElectronico() : "cliente-" + clienteId;
        String otpauthUrl = totpService.construirOtpAuthUrl(identificador, secreto);
        String qrUrl = totpService.construirQrUrl(otpauthUrl);

        return ResponseEntity.ok(RespuestaApi.de(HttpStatus.OK,
                "Escanea el código QR con Google Authenticator e ingresa el código de 6 dígitos para activarlo",
                Map.of(
                        "secret", secreto,
                        "otpauthUrl", otpauthUrl,
                        "qrUrl", qrUrl
                )));
    }

    @PostMapping(value = "/2fa/totp/activar", produces = MediaType.APPLICATION_JSON_VALUE, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RespuestaApi<Map<String, Boolean>>> activarTotp(@RequestBody Map<String, String> body) {
        Long clienteId = usuarioAutenticado.obtenerClienteId();
        Cliente cliente = clienteRepository.findById(clienteId)
                .orElseThrow(() -> new ClienteNoEncontradoException("id " + clienteId));

        String codigo = body != null ? body.get("codigo") : null;
        if (cliente.getTotpSecret() == null || cliente.getTotpSecret().isBlank()) {
            throw new ValidacionNegocioException("Primero debes generar el código QR en /auth/2fa/totp/configurar");
        }
        if (!totpService.verificarCodigo(cliente.getTotpSecret(), codigo)) {
            throw new ValidacionNegocioException("El código de Google Authenticator es incorrecto o expiró");
        }

        cliente.setTotpHabilitado(true);
        clienteRepository.save(cliente);

        return ResponseEntity.ok(RespuestaApi.de(HttpStatus.OK,
                "Google Authenticator activado correctamente",
                Map.of("habilitado", true)));
    }
}