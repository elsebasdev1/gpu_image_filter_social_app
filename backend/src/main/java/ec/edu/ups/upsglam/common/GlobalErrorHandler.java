package ec.edu.ups.upsglam.common;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebInputException;

@RestControllerAdvice
public class GlobalErrorHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalErrorHandler.class);

    static ResponseEntity<Map<String, Object>> cuerpo(org.springframework.http.HttpStatusCode st, String code, String msg,
                                                      Map<String, String> headers) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", msg);
        var rb = ResponseEntity.status(st);
        headers.forEach(rb::header);
        return rb.body(Map.of("error", error));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, Object>> api(ApiException e) {
        return cuerpo(e.status(), e.code(), e.getMessage(), e.headers());
    }

    @ExceptionHandler(WebExchangeBindException.class)
    ResponseEntity<Map<String, Object>> validacion(WebExchangeBindException e) {
        String msg = e.getFieldErrors().stream().map(f -> f.getField() + ": " + f.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return cuerpo(HttpStatus.UNPROCESSABLE_ENTITY, "validacion", msg.isBlank() ? "Datos inválidos." : msg, Map.of());
    }

    @ExceptionHandler(DataBufferLimitException.class)
    ResponseEntity<Map<String, Object>> limite(DataBufferLimitException e) {
        return cuerpo(HttpStatus.PAYLOAD_TOO_LARGE, "archivo_demasiado_grande", "El archivo supera el tamaño máximo permitido.", Map.of());
    }

    @ExceptionHandler(ServerWebInputException.class)
    ResponseEntity<Map<String, Object>> entrada(ServerWebInputException e) {
        return cuerpo(HttpStatus.UNPROCESSABLE_ENTITY, "entrada_invalida",
                e.getReason() == null ? "Solicitud mal formada." : e.getReason(), Map.of());
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, Object>> estado(ResponseStatusException e) {
        return cuerpo(e.getStatusCode(), "solicitud_invalida", e.getReason() == null ? "Solicitud inválida." : e.getReason(), Map.of());
    }

    @ExceptionHandler(Throwable.class)
    ResponseEntity<Map<String, Object>> inesperado(Throwable e) {
        log.error("Error no controlado", e);
        return cuerpo(HttpStatus.INTERNAL_SERVER_ERROR, "error_interno", "Error interno del servidor.", Map.of());
    }
}
