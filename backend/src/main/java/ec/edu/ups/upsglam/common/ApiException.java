package ec.edu.ups.upsglam.common;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

/** Error de negocio con código estable; el manejador global lo convierte en {"error":{"code","message"}}. */
public class ApiException extends RuntimeException {
    private final HttpStatusCode status;
    private final String code;
    private final Map<String, String> headers;

    public ApiException(HttpStatusCode status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ApiException(HttpStatusCode status, String code, String message, Map<String, String> headers) {
        super(message);
        this.status = status;
        this.code = code;
        this.headers = headers;
    }

    public static ApiException of(HttpStatus status, String code, String message) {
        return new ApiException(status, code, message);
    }

    public HttpStatusCode status() { return status; }
    public String code() { return code; }
    public Map<String, String> headers() { return headers; }
}
