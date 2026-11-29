package com.proyecto.servicios.service;

public interface EmailService {

    /**
     * Envía un correo electrónico utilizando el puente HTTPS (para Render) si está configurado,
     * o SMTP (JavaMailSender) en entorno local.
     *
     * @return true si el correo se envió correctamente, false en caso contrario.
     */
    boolean enviarCorreo(String to, String subject, String htmlBody, String textBody);
}
