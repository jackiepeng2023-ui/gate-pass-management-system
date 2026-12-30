package tw.gatepass.directory;

import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tw.gatepass.common.ApiException;
import tw.gatepass.config.AppProperties;
import tw.gatepass.erp.ErpClient;

/**
 * 內建員工目錄：帳號、單位、密碼雜湊與登入鎖定。
 *
 * <p>鎖定規則（FR-12）：同一帳號連續錯誤「超過」max-failures 次（預設 3，即第 4 次錯誤）即鎖定
 * lock-duration（預設 4 小時）。鎖定以帳號為單位、寫在資料庫，所有使用此目錄的系統與主機共用，
 * 重啟不會解除。帳號不存在時同樣計數與鎖定，回應內容無法用來探測帳號是否存在。
 */
@Service
public class DirectoryService {

    private static final String PASSWORD_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";

    private final JdbcClient jdbc;
    private final AppProperties.Directory cfg;
    private final Clock clock;
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(10);
    private final SecureRandom random = new SecureRandom();
    /** 帳號不存在時也做一次雜湊比對，讓回應時間與帳號存在時相近。 */
    private final String dummyHash;

    public DirectoryService(JdbcClient jdbc, AppProperties props, Clock clock) {
        this.jdbc = jdbc;
        this.cfg = props.directory();
        this.clock = clock;
        this.dummyHash = encoder.encode("dummy-" + System.nanoTime());
    }

    private record Guard(int failedCount, Instant lastFailedAt, Instant lockedUntil) {}

    private record Stored(ErpClient.Employee employee, String passwordHash) {}

    private static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static String guardKey(String loginId) {
        return loginId.trim().toLowerCase(Locale.ROOT);
    }

    private static final String EMP_SELECT = """
            SELECT e.emp_no, e.name, e.email, e.dept_code, d.name AS dept_name, e.title, e.manager_level,
                   e.active, e.password_hash, g.locked_until
              FROM directory.employees e
              JOIN directory.departments d ON d.code = e.dept_code
              LEFT JOIN directory.login_guard g ON g.login_id = lower(e.emp_no)
            """;

    private Stored mapStored(ResultSet rs, int n) throws SQLException {
        Instant locked = ts(rs, "locked_until");
        if (locked != null && !locked.isAfter(clock.instant())) {
            locked = null;
        }
        return new Stored(new ErpClient.Employee(rs.getString("emp_no"), rs.getString("name"), rs.getString("email"),
                rs.getString("dept_code"), rs.getString("dept_name"), rs.getString("title"),
                rs.getInt("manager_level"), rs.getBoolean("active"), locked), rs.getString("password_hash"));
    }

    private Optional<Stored> findStored(String empNo) {
        return jdbc.sql(EMP_SELECT + " WHERE e.emp_no = ?").param(empNo).query(this::mapStored).optional();
    }

    // ------------------------------------------------------------------ 驗證與鎖定

    @Transactional
    public ErpClient.AuthResult verify(String loginId, String password) {
        Instant now = clock.instant();
        String key = guardKey(loginId);
        jdbc.sql("INSERT INTO directory.login_guard (login_id) VALUES (?) ON CONFLICT (login_id) DO NOTHING")
                .param(key).update();
        Guard guard = jdbc.sql("SELECT failed_count, last_failed_at, locked_until FROM directory.login_guard "
                        + "WHERE login_id = ? FOR UPDATE").param(key)
                .query((rs, n) -> new Guard(rs.getInt(1), ts(rs, "last_failed_at"), ts(rs, "locked_until")))
                .single();

        if (guard.lockedUntil() != null && guard.lockedUntil().isAfter(now)) {
            return ErpClient.AuthResult.locked(guard.lockedUntil());
        }

        Optional<Stored> stored = findStored(loginId.trim());
        boolean match = encoder.matches(password, stored.map(Stored::passwordHash).orElse(dummyHash));
        if (stored.isPresent() && match) {
            if (!stored.get().employee().active()) {
                return ErpClient.AuthResult.disabled();
            }
            jdbc.sql("UPDATE directory.login_guard SET failed_count = 0, last_failed_at = NULL, locked_until = NULL "
                    + "WHERE login_id = ?").param(key).update();
            return ErpClient.AuthResult.ok(stored.get().employee());
        }

        // 距離上次錯誤已超過鎖定時間長度，重新起算
        boolean stale = guard.lastFailedAt() != null && guard.lastFailedAt().isBefore(now.minus(cfg.lockDuration()));
        int failed = (stale ? 0 : guard.failedCount()) + 1;
        if (failed > cfg.maxFailures()) {
            Instant until = now.plus(cfg.lockDuration());
            jdbc.sql("UPDATE directory.login_guard SET failed_count = 0, last_failed_at = ?, locked_until = ? "
                    + "WHERE login_id = ?").params(Timestamp.from(now), Timestamp.from(until), key).update();
            return ErpClient.AuthResult.locked(until);
        }
        jdbc.sql("UPDATE directory.login_guard SET failed_count = ?, last_failed_at = ?, locked_until = NULL "
                + "WHERE login_id = ?").params(failed, Timestamp.from(now), key).update();
        return ErpClient.AuthResult.invalid(cfg.maxFailures() - failed + 1);
    }

    @Transactional
    public void unlock(String empNo) {
        jdbc.sql("UPDATE directory.login_guard SET failed_count = 0, last_failed_at = NULL, locked_until = NULL "
                + "WHERE login_id = ?").param(guardKey(empNo)).update();
    }

    /** 清掉已無作用的計數列（未鎖定且超過一天沒有錯誤），避免資料表被隨機帳號撐大。 */
    @Transactional
    public int cleanupGuards() {
        Instant now = clock.instant();
        return jdbc.sql("""
                DELETE FROM directory.login_guard
                 WHERE (locked_until IS NULL OR locked_until < ?)
                   AND (last_failed_at IS NULL OR last_failed_at < ?)
                """).params(Timestamp.from(now), Timestamp.from(now.minus(java.time.Duration.ofDays(1)))).update();
    }

    // ------------------------------------------------------------------ 查詢

    public List<ErpClient.Employee> employees() {
        return jdbc.sql(EMP_SELECT + " ORDER BY e.dept_code, e.manager_level DESC, e.emp_no")
                .query(this::mapStored).list().stream().map(Stored::employee).toList();
    }

    public List<ErpClient.Department> departments() {
        return jdbc.sql("SELECT code, name, active FROM directory.departments ORDER BY code")
                .query((rs, n) -> new ErpClient.Department(rs.getString(1), rs.getString(2), rs.getBoolean(3)))
                .list();
    }

    public boolean isEmpty() {
        return jdbc.sql("SELECT count(*) FROM directory.employees").query(Long.class).single() == 0;
    }

    // ------------------------------------------------------------------ 維護

    public record EmployeeInput(String empNo, String name, String email, String deptCode, String title,
                                int managerLevel, boolean active) {}

    @Transactional
    public void saveDepartment(String code, String name, boolean active) {
        jdbc.sql("""
                INSERT INTO directory.departments (code, name, active) VALUES (?, ?, ?)
                ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, active = EXCLUDED.active, updated_at = now()
                """).params(code, name, active).update();
    }

    /** 新增員工；rawPassword 為 null 時自動產生並回傳一次性初始密碼。 */
    @Transactional
    public String createEmployee(EmployeeInput in, String rawPassword) {
        if (findStored(in.empNo()).isPresent()) {
            throw ApiException.field("empNo", "工號 " + in.empNo() + " 已存在");
        }
        requireDepartment(in.deptCode());
        String password = rawPassword == null ? generatePassword() : rawPassword;
        validatePassword(password, in.empNo());
        jdbc.sql("""
                INSERT INTO directory.employees (emp_no, name, email, dept_code, title, manager_level,
                                                 password_hash, active)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """).params(in.empNo(), in.name(), blankToNull(in.email()), in.deptCode(), blankToNull(in.title()),
                in.managerLevel(), encoder.encode(password), in.active()).update();
        return password;
    }

    @Transactional
    public void updateEmployee(EmployeeInput in) {
        requireDepartment(in.deptCode());
        int n = jdbc.sql("""
                UPDATE directory.employees
                   SET name = ?, email = ?, dept_code = ?, title = ?, manager_level = ?, active = ?,
                       updated_at = now()
                 WHERE emp_no = ?
                """).params(in.name(), blankToNull(in.email()), in.deptCode(), blankToNull(in.title()),
                in.managerLevel(), in.active(), in.empNo()).update();
        if (n == 0) {
            throw ApiException.notFound("找不到工號 " + in.empNo());
        }
    }

    /** 管理員重設密碼：產生一次性密碼並解除鎖定。 */
    @Transactional
    public String resetPassword(String empNo) {
        String password = generatePassword();
        int n = jdbc.sql("UPDATE directory.employees SET password_hash = ?, updated_at = now() WHERE emp_no = ?")
                .params(encoder.encode(password), empNo).update();
        if (n == 0) {
            throw ApiException.notFound("找不到工號 " + empNo);
        }
        unlock(empNo);
        return password;
    }

    @Transactional
    public void changePassword(String empNo, String oldPassword, String newPassword) {
        Stored stored = findStored(empNo).orElseThrow(() -> ApiException.notFound("找不到帳號"));
        if (!encoder.matches(oldPassword, stored.passwordHash())) {
            throw ApiException.field("oldPassword", "目前密碼不正確");
        }
        validatePassword(newPassword, empNo);
        if (encoder.matches(newPassword, stored.passwordHash())) {
            throw ApiException.field("newPassword", "新密碼不可與目前密碼相同");
        }
        jdbc.sql("UPDATE directory.employees SET password_hash = ?, updated_at = now() WHERE emp_no = ?")
                .params(encoder.encode(newPassword), empNo).update();
    }

    private void requireDepartment(String code) {
        boolean exists = jdbc.sql("SELECT count(*) FROM directory.departments WHERE code = ?").param(code)
                .query(Long.class).single() > 0;
        if (!exists) {
            throw ApiException.field("deptCode", "單位代碼 " + code + " 不存在");
        }
    }

    public static void validatePassword(String password, String empNo) {
        if (password == null || password.length() < 8 || password.length() > 64) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", "密碼長度需為 8 到 64 個字元",
                    java.util.Map.of("newPassword", "密碼長度需為 8 到 64 個字元"));
        }
        boolean letter = password.chars().anyMatch(Character::isLetter);
        boolean digit = password.chars().anyMatch(Character::isDigit);
        if (!letter || !digit) {
            throw ApiException.field("newPassword", "密碼需同時包含英文字母與數字");
        }
        if (empNo != null && password.toLowerCase(Locale.ROOT).contains(empNo.toLowerCase(Locale.ROOT))) {
            throw ApiException.field("newPassword", "密碼不可包含工號");
        }
    }

    private String generatePassword() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            sb.append(PASSWORD_CHARS.charAt(random.nextInt(PASSWORD_CHARS.length())));
        }
        // 保證同時含字母與數字
        sb.setCharAt(random.nextInt(6), (char) ('a' + random.nextInt(8)));
        sb.setCharAt(6 + random.nextInt(6), (char) ('2' + random.nextInt(8)));
        return sb.toString();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
