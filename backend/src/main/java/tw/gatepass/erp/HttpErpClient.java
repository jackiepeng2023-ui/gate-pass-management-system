package tw.gatepass.erp;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tw.gatepass.config.AppProperties;

/**
 * 以 Web API 向 ERP 驗證帳密並同步人員、單位（FR-12）。
 *
 * <p>API 合約（與 /erp-sim/api/v1 模擬器相同，詳見 docs/04-API.md）：
 * <pre>
 * POST {base}/auth/verify             {employeeNo, password} → 200 OK / 401 帳密錯誤 / 423 已鎖定 / 403 已停用
 * GET  {base}/departments             → {items:[{code,name,active}]}
 * GET  {base}/employees               → {items:[{employeeNo,name,email,deptCode,deptName,title,managerLevel,active,lockedUntil}]}
 * POST {base}/employees/{no}/unlock   → 204
 * </pre>
 * 每個請求都帶 X-API-Key；正式環境 base-url 必須是 https。
 */
public class HttpErpClient implements ErpClient {

    private static final Logger log = LoggerFactory.getLogger(HttpErpClient.class);

    public record VerifyRequest(String employeeNo, String password) {}

    public record VerifyResponse(String result, Employee employee, Instant lockedUntil, Integer remainingAttempts) {}

    public record DepartmentList(List<Department> items) {}

    public record EmployeeList(List<Employee> items) {}

    private final RestClient http;
    private final String baseUrl;

    public HttpErpClient(AppProperties.Erp cfg) {
        if (cfg.baseUrl() == null || cfg.baseUrl().isBlank()) {
            throw new IllegalStateException("ERP_MODE=http 時必須設定 ERP_BASE_URL");
        }
        if (cfg.apiKey() == null || cfg.apiKey().isBlank()) {
            throw new IllegalStateException("ERP_MODE=http 時必須設定 ERP_API_KEY");
        }
        this.baseUrl = cfg.baseUrl().replaceAll("/+$", "");
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(cfg.connectTimeout()).build());
        factory.setReadTimeout(cfg.readTimeout());
        this.http = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(this.baseUrl)
                .defaultHeader("X-API-Key", cfg.apiKey())
                .build();
    }

    @Override
    public AuthResult authenticate(String employeeNo, String password) {
        try {
            return http.post().uri("/auth/verify")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new VerifyRequest(employeeNo, password))
                    .exchange((req, res) -> {
                        int code = res.getStatusCode().value();
                        if (code == 200) {
                            VerifyResponse body = res.bodyTo(VerifyResponse.class);
                            return body == null || body.employee() == null
                                    ? AuthResult.unavailable() : AuthResult.ok(body.employee());
                        }
                        if (code == 401) {
                            VerifyResponse body = res.bodyTo(VerifyResponse.class);
                            if (body == null || !"INVALID_CREDENTIALS".equals(body.result())) {
                                // 401 但不是「帳密錯誤」：多半是 API 金鑰被 ERP 拒絕，屬於介接設定問題，
                                // 不可回報成使用者密碼錯誤
                                log.error("ERP 拒絕本系統的 API 金鑰或回應格式不符（HTTP 401）");
                                return AuthResult.unavailable();
                            }
                            return AuthResult.invalid(body.remainingAttempts());
                        }
                        if (code == 423) {
                            VerifyResponse body = res.bodyTo(VerifyResponse.class);
                            return AuthResult.locked(body == null ? null : body.lockedUntil());
                        }
                        if (code == 403) {
                            return AuthResult.disabled();
                        }
                        log.error("ERP 驗證回應非預期狀態碼 {}", code);
                        return AuthResult.unavailable();
                    });
        } catch (RuntimeException e) {
            log.error("ERP 驗證服務無法連線：{}", e.toString());
            return AuthResult.unavailable();
        }
    }

    @Override
    public List<Department> departments() {
        DepartmentList list = http.get().uri("/departments").retrieve().body(DepartmentList.class);
        return list == null || list.items() == null ? List.of() : list.items();
    }

    @Override
    public List<Employee> employees() {
        EmployeeList list = http.get().uri("/employees").retrieve().body(EmployeeList.class);
        return list == null || list.items() == null ? List.of() : list.items();
    }

    @Override
    public void unlock(String employeeNo) {
        http.post().uri("/employees/{no}/unlock", Map.of("no", employeeNo)).retrieve().toBodilessEntity();
    }

    @Override
    public String describe() {
        return "ERP Web API（" + baseUrl + "）";
    }
}
