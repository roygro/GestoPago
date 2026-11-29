package com.proyecto.servicios.service.Impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.proyecto.servicios.service.EmailService;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

@Service
@Slf4j
public class EmailServiceImpl implements EmailService {

    @Autowired(required = false)
    private JavaMailSender mailSender;

    @Value("${spring.mail.username:}")
    private String mailFrom;

    @Value("${app.mail.bridge-url:}")
    private String bridgeUrl;

    @Value("${app.mail.bridge-token:}")
    private String bridgeToken;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Override
    public boolean enviarCorreo(String to, String subject, String htmlBody, String textBody) {
        if (to == null || to.isBlank()) {
            return false;
        }

        // 1. Si hay puente HTTPS configurado (para Render donde los puertos SMTP están bloqueados)
        if (bridgeUrl != null && !bridgeUrl.isBlank()) {
            try {
                Map<String, String> payload = new HashMap<>();
                payload.put("token", bridgeToken != null ? bridgeToken : "");
                payload.put("to", to);
                payload.put("subject", subject);
                payload.put("html", htmlBody != null ? htmlBody : "");
                payload.put("text", textBody != null ? textBody : "");

                String jsonBody = objectMapper.writeValueAsString(payload);

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(bridgeUrl.trim()))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                        .build();

                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    log.info("Correo enviado exitosamente vía puente HTTPS a {}", to);
                    return true;
                } else {
                    log.warn("El puente HTTPS de correo devolvió status {} para {}: {}",
                            response.statusCode(), to, response.body());
                }
            } catch (Exception e) {
                log.warn("Error al enviar correo vía puente HTTPS a {}: {}", to, e.getMessage());
            }
        }

        // 2. Envío SMTP estándar (para entorno local)
        if (mailSender != null) {
            try {
                MimeMessage message = mailSender.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
                if (mailFrom != null && !mailFrom.isBlank()) {
                    helper.setFrom(mailFrom, "GestoPago PuntoRed");
                }
                helper.setTo(to);
                helper.setSubject(subject);
                if (htmlBody != null && !htmlBody.isBlank()) {
                    helper.setText(textBody != null ? textBody : htmlBody, htmlBody);
                } else {
                    helper.setText(textBody != null ? textBody : "", false);
                }
                mailSender.send(message);
                log.info("Correo enviado exitosamente vía SMTP a {}", to);
                return true;
            } catch (Exception e) {
                log.warn("No se pudo enviar correo vía SMTP a {}: {}", to, e.getMessage());
            }
        }

        return false;
    }
}
