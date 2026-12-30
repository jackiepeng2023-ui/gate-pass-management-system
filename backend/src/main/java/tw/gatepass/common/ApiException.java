package tw.gatepass.common;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 可預期的業務錯誤；由 GlobalExceptionHandler 轉成一致的 JSON 回應。 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, String> fields;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ApiException(HttpStatus status, String code, String message, Map<String, String> fields) {
        super(message);
        this.status = status;
        this.code = code;
        this.fields = fields;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, String> fields() {
        return fields;
    }

    public static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", message);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", message);
    }

    /** 狀態已被別人改變、或操作與目前狀態不符。 */
    public static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, "CONFLICT", message);
    }

    public static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", message);
    }

    /** 單一欄位的檢核錯誤，前端會標示在該欄位上。 */
    public static ApiException field(String field, String message) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(field, message);
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", message, m);
    }

    public static ApiException fields(Map<String, String> fields) {
        String first = fields.values().iterator().next();
        String msg = fields.size() == 1 ? first : "有 " + fields.size() + " 個欄位需要修正：" + first + " 等";
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", msg, fields);
    }
}
