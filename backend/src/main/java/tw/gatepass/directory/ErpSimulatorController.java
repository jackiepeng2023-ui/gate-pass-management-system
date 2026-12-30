package tw.gatepass.directory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.gatepass.common.ApiException;
import tw.gatepass.config.AppProperties;
import tw.gatepass.erp.ErpClient;
import tw.gatepass.erp.HttpErpClient;

/**
 * ERP Web API 模擬器：把內建員工目錄以與 {@link HttpErpClient} 相同的合約對外提供。
 * 只有 ERP_SIMULATOR_API=true 時才會啟用；每個請求都要帶正確的 X-API-Key。
 * 用途：在沒有實際 ERP 的環境，完整走一次「透過 Web API 驗證帳密」的介接路徑（FR-12）。
 */
@RestController
@RequestMapping("/erp-sim/api/v1")
@ConditionalOnProperty(prefix = "app.erp", name = "simulator-api-enabled", havingValue = "true")
public class ErpSimulatorController {

    private final DirectoryService directory;
    private final byte[] apiKey;

    public ErpSimulatorController(DirectoryService directory, AppProperties props) {
        String key = props.erp().simulatorApiKey();
        if (key == null || key.length() < 16) {
            throw new IllegalStateException("ERP_SIMULATOR_API=true 時必須設定至少 16 個字元的 ERP_SIMULATOR_API_KEY");
        }
        this.directory = directory;
        this.apiKey = key.getBytes(StandardCharsets.UTF_8);
    }

    private void requireKey(String provided) {
        byte[] given = provided == null ? new byte[0] : provided.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(apiKey, given)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_API_KEY", "API 金鑰不正確");
        }
    }

    @PostMapping("/auth/verify")
    public ResponseEntity<HttpErpClient.VerifyResponse> verify(
            @RequestHeader(value = "X-API-Key", required = false) String key,
            @RequestBody HttpErpClient.VerifyRequest req) {
        requireKey(key);
        if (req.employeeNo() == null || req.password() == null || req.employeeNo().length() > 50) {
            throw ApiException.badRequest("employeeNo 與 password 為必填");
        }
        ErpClient.AuthResult r = directory.verify(req.employeeNo(), req.password());
        HttpErpClient.VerifyResponse body = new HttpErpClient.VerifyResponse(
                r.status().name(), r.employee(), r.lockedUntil(), r.remainingAttempts());
        HttpStatus status = switch (r.status()) {
            case OK -> HttpStatus.OK;
            case INVALID_CREDENTIALS -> HttpStatus.UNAUTHORIZED;
            case LOCKED -> HttpStatus.LOCKED;
            case DISABLED -> HttpStatus.FORBIDDEN;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status).body(body);
    }

    @GetMapping("/departments")
    public HttpErpClient.DepartmentList departments(@RequestHeader(value = "X-API-Key", required = false) String key) {
        requireKey(key);
        return new HttpErpClient.DepartmentList(directory.departments());
    }

    @GetMapping("/employees")
    public HttpErpClient.EmployeeList employees(@RequestHeader(value = "X-API-Key", required = false) String key) {
        requireKey(key);
        return new HttpErpClient.EmployeeList(directory.employees());
    }

    @PostMapping("/employees/{no}/unlock")
    public ResponseEntity<Map<String, Object>> unlock(@RequestHeader(value = "X-API-Key", required = false) String key,
                                                      @PathVariable String no) {
        requireKey(key);
        directory.unlock(no);
        return ResponseEntity.noContent().build();
    }
}
