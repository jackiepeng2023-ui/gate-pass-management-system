package tw.gatepass.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.gatepass.audit.AuditService;
import tw.gatepass.common.ApiException;
import tw.gatepass.config.AppProperties;
import tw.gatepass.config.SessionAuthFilter;
import tw.gatepass.directory.DirectoryService;
import tw.gatepass.erp.ErpClient;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;
import tw.gatepass.user.UserSyncService;

/** 登入、登出、目前登入者。帳密一律交由 ERP（或內建員工目錄）驗證，本系統不保存密碼（FR-12）。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final DateTimeFormatter LOCK_TIME = DateTimeFormatter.ofPattern("M/d HH:mm");

    public record LoginRequest(
            @NotBlank(message = "請輸入員工帳號")
            @Size(max = 20, message = "員工帳號最多 20 個字元")
            @Pattern(regexp = "[A-Za-z0-9_.-]*", message = "員工帳號只能包含英數字")
            String employeeNo,
            @NotBlank(message = "請輸入密碼") @Size(max = 128, message = "密碼過長") String password) {}

    public record ChangePasswordRequest(@NotBlank(message = "請輸入目前密碼") String oldPassword,
                                        @NotBlank(message = "請輸入新密碼") String newPassword) {}

    public record Me(String empNo, String name, String email, String deptCode, String deptName, String title,
                     int managerLevel, String managerLevelLabel, List<String> roles, boolean canPaperBackfill,
                     boolean passwordChangeEnabled) {}

    public record SessionInfo(boolean authenticated, Me user) {}

    private final ErpClient erp;
    private final UserRepository users;
    private final UserSyncService sync;
    private final LoginRateLimiter limiter;
    private final JdbcClient jdbc;
    private final AppProperties props;
    private final DirectoryService directory;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ZoneId zone;

    public AuthController(ErpClient erp, UserRepository users, UserSyncService sync, LoginRateLimiter limiter,
                          JdbcClient jdbc, AppProperties props, DirectoryService directory, AuditService audit,
                          TransactionTemplate tx, Clock clock, ZoneId zone) {
        this.erp = erp;
        this.users = users;
        this.sync = sync;
        this.limiter = limiter;
        this.jdbc = jdbc;
        this.props = props;
        this.directory = directory;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
        this.zone = zone;
    }

    /** 密碼由本系統的員工目錄管理時，才提供變更密碼功能；接外部 ERP 時由 ERP 管理。 */
    public static boolean directoryManaged(AppProperties props) {
        return !props.erp().isHttp() || props.erp().simulatorApiEnabled();
    }

    private Me toMe(UserAccount u) {
        List<String> roles = new ArrayList<>();
        roles.add("EMPLOYEE");
        if (u.isManager()) {
            roles.add("MANAGER");
        }
        roles.addAll(u.roles().stream().sorted().toList());
        return new Me(u.empNo(), u.name(), u.email(), u.deptCode(), u.deptName(), u.title(), u.managerLevel(),
                u.managerLevelLabel(), roles, u.canPaperBackfill(), directoryManaged(props));
    }

    @GetMapping("/session")
    public SessionInfo session(@AuthenticationPrincipal UserAccount me) {
        return me == null ? new SessionInfo(false, null) : new SessionInfo(true, toMe(me));
    }

    @PostMapping("/login")
    public SessionInfo login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        String empNo = req.employeeNo().trim();
        if (!limiter.tryAcquire(ip)) {
            record(empNo, false, "RATE_LIMITED", http);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS", "登入嘗試次數過多，請稍後再試");
        }

        ErpClient.AuthResult result = erp.authenticate(empNo, req.password());
        switch (result.status()) {
            case OK -> { }
            case INVALID_CREDENTIALS -> {
                record(empNo, false, "INVALID_CREDENTIALS", http);
                String hint = result.remainingAttempts() == null ? ""
                        : "（再錯 " + result.remainingAttempts() + " 次，帳號將被鎖定）";
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "員工帳號或密碼錯誤" + hint);
            }
            case LOCKED -> {
                record(empNo, false, "LOCKED", http);
                Map<String, String> extra = new LinkedHashMap<>();
                String until = "";
                if (result.lockedUntil() != null) {
                    extra.put("lockedUntil", result.lockedUntil().toString());
                    until = "，請於 " + LOCK_TIME.format(result.lockedUntil().atZone(zone)) + " 之後再試";
                }
                throw new ApiException(HttpStatus.LOCKED, "ACCOUNT_LOCKED",
                        "此帳號因連續輸入錯誤已被鎖定" + until + "，或洽系統管理員協助", extra);
            }
            case DISABLED -> {
                record(empNo, false, "DISABLED", http);
                throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "此帳號已停用，請洽總務單位");
            }
            case UNAVAILABLE -> {
                record(empNo, false, "ERP_UNAVAILABLE", http);
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ERP_UNAVAILABLE",
                        "帳號驗證服務（ERP）暫時無法連線。如需緊急出廠，請依紙本流程辦理，系統恢復後再補登");
            }
        }

        ErpClient.Employee emp = result.employee();
        sync.syncOne(emp);
        UserAccount user = users.find(emp.employeeNo()).filter(UserAccount::active).orElseThrow(() -> {
            record(empNo, false, "DISABLED", http);
            return new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "此帳號已停用，請洽總務單位");
        });
        Instant now = clock.instant();
        users.touchLogin(user.empNo(), now);
        record(user.empNo(), true, "OK", http);

        // 登入成功後換發新的工作階段，避免沿用登入前的識別碼
        HttpSession old = http.getSession(false);
        if (old != null) {
            old.invalidate();
        }
        HttpSession session = http.getSession(true);
        session.setAttribute(SessionAuthFilter.SESSION_EMP_NO, user.empNo());
        return new SessionInfo(true, toMe(user));
    }

    @PostMapping("/logout")
    public SessionInfo logout(HttpServletRequest http) {
        HttpSession session = http.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return new SessionInfo(false, null);
    }

    @PostMapping("/change-password")
    public Map<String, Object> changePassword(@Valid @RequestBody ChangePasswordRequest req,
                                              @AuthenticationPrincipal UserAccount me) {
        if (!directoryManaged(props)) {
            throw ApiException.conflict("密碼由企業 ERP 管理，請至 ERP 變更密碼");
        }
        tx.executeWithoutResult(s -> {
            directory.changePassword(me.empNo(), req.oldPassword(), req.newPassword());
            audit.append(null, null, "PASSWORD_CHANGED", AuditService.Actor.of(me, "本人"), Map.of());
        });
        return Map.of("ok", true);
    }

    private void record(String loginId, boolean success, String outcome, HttpServletRequest http) {
        String ua = http.getHeader("User-Agent");
        // 時間一律取自應用程式的時鐘，與單據、稽核紀錄使用同一個時間來源
        jdbc.sql("INSERT INTO login_events (login_id, success, outcome, client_ip, user_agent, occurred_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")
                .params(loginId.length() > 50 ? loginId.substring(0, 50) : loginId, success, outcome,
                        http.getRemoteAddr(), ua == null ? null : ua.substring(0, Math.min(ua.length(), 300)),
                        java.sql.Timestamp.from(clock.instant()))
                .update();
    }
}
