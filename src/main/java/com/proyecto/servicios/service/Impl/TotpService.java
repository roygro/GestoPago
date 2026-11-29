package com.proyecto.servicios.service.Impl;

import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;

/**
 * Servicio TOTP (RFC 6238) compatible con Google Authenticator.
 */
@Service
public class TotpService {

    private static final String BASE32_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int INTERVALO_SEGUNDOS = 30;
    private static final int DIGITOS = 6;

    public String generarSecreto() {
        byte[] bytes = new byte[20];
        RANDOM.nextBytes(bytes);
        return encodeBase32(bytes);
    }

    public String construirOtpAuthUrl(String cuentaOIdentificador, String secreto) {
        String issuer = "GestoPago";
        String label = URLEncoder.encode(issuer + ":" + cuentaOIdentificador, StandardCharsets.UTF_8)
                .replace("+", "%20");
        return "otpauth://totp/" + label
                + "?secret=" + secreto
                + "&issuer=" + URLEncoder.encode(issuer, StandardCharsets.UTF_8)
                + "&algorithm=SHA1&digits=" + DIGITOS + "&period=" + INTERVALO_SEGUNDOS;
    }

    public String construirQrUrl(String otpAuthUrl) {
        return "https://api.qrserver.com/v1/create-qr-code/?size=220x220&data="
                + URLEncoder.encode(otpAuthUrl, StandardCharsets.UTF_8);
    }

    public boolean verificarCodigo(String secretoBase32, String codigoIngresado) {
        if (secretoBase32 == null || secretoBase32.isBlank() || codigoIngresado == null) {
            return false;
        }
        String limpio = codigoIngresado.trim();
        if (!limpio.matches("^\\d{6}$")) {
            return false;
        }

        byte[] key = decodeBase32(secretoBase32);
        long pasoActual = Instant.now().getEpochSecond() / INTERVALO_SEGUNDOS;

        // Ventana de tolerancia: -1, 0, +1 intervalo (90 segundos totales por desfase de reloj)
        for (int offset = -1; offset <= 1; offset++) {
            String esperado = generarCodigoParaPaso(key, pasoActual + offset);
            if (esperado.equals(limpio)) {
                return true;
            }
        }
        return false;
    }

    private String generarCodigoParaPaso(byte[] key, long paso) {
        try {
            byte[] data = ByteBuffer.allocate(8).putLong(paso).array();
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(data);

            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);

            int otp = binary % (int) Math.pow(10, DIGITOS);
            return String.format("%0" + DIGITOS + "d", otp);
        } catch (Exception e) {
            throw new IllegalStateException("Error al calcular código TOTP", e);
        }
    }

    private String encodeBase32(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                sb.append(BASE32_CHARS.charAt((buffer >> (bitsLeft - 5)) & 0x1F));
                bitsLeft -= 5;
            }
        }
        if (bitsLeft > 0) {
            sb.append(BASE32_CHARS.charAt((buffer << (5 - bitsLeft)) & 0x1F));
        }
        return sb.toString();
    }

    private byte[] decodeBase32(String base32) {
        String limpio = base32.trim().toUpperCase().replace("=", "");
        byte[] result = new byte[limpio.length() * 5 / 8];
        int buffer = 0;
        int bitsLeft = 0;
        int index = 0;
        for (char c : limpio.toCharArray()) {
            int val = BASE32_CHARS.indexOf(c);
            if (val < 0) continue;
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                result[index++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
        }
        return result;
    }
}
