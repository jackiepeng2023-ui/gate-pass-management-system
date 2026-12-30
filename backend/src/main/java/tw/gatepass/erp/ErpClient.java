package tw.gatepass.erp;

import java.time.Instant;
import java.util.List;

/**
 * 企業 ERP 介接介面（FR-12）。
 *
 * <p>本系統不保存員工密碼；登入時把帳密交給 ERP 驗證，並由 ERP 依企業既有機制執行錯誤鎖定。
 * 目前有兩個實作：
 * <ul>
 *   <li>{@link HttpErpClient}：透過 HTTPS Web API 呼叫 ERP（正式介接）。</li>
 *   <li>{@link BuiltinErpClient}：使用內建員工目錄（尚未接上 ERP 的場域，或驗收、訓練環境）。</li>
 * </ul>
 * 接上實際 ERP 時，若對方 API 格式不同，只需要新增一個實作，其餘程式不必修改。
 */
public interface ErpClient {

    /** 驗證帳密。任何連線問題都回傳 UNAVAILABLE，不丟例外。 */
    AuthResult authenticate(String employeeNo, String password);

    List<Department> departments();

    List<Employee> employees();

    /** 解除帳號鎖定；ERP 不提供此功能時丟 UnsupportedOperationException。 */
    void unlock(String employeeNo);

    /** 介接方式的顯示名稱，用於管理畫面。 */
    String describe();

    enum AuthStatus { OK, INVALID_CREDENTIALS, LOCKED, DISABLED, UNAVAILABLE }

    record Department(String code, String name, boolean active) {}

    record Employee(String employeeNo, String name, String email, String deptCode, String deptName,
                    String title, int managerLevel, boolean active, Instant lockedUntil) {}

    record AuthResult(AuthStatus status, Employee employee, Instant lockedUntil, Integer remainingAttempts) {

        public static AuthResult ok(Employee e) {
            return new AuthResult(AuthStatus.OK, e, null, null);
        }

        public static AuthResult invalid(Integer remaining) {
            return new AuthResult(AuthStatus.INVALID_CREDENTIALS, null, null, remaining);
        }

        public static AuthResult locked(Instant until) {
            return new AuthResult(AuthStatus.LOCKED, null, until, null);
        }

        public static AuthResult disabled() {
            return new AuthResult(AuthStatus.DISABLED, null, null, null);
        }

        public static AuthResult unavailable() {
            return new AuthResult(AuthStatus.UNAVAILABLE, null, null, null);
        }
    }
}
