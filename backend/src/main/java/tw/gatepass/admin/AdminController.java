package tw.gatepass.admin;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.gatepass.audit.AuditService;
import tw.gatepass.audit.AuditService.Actor;
import tw.gatepass.auth.AuthController;
import tw.gatepass.common.ApiException;
import tw.gatepass.common.PageResult;
import tw.gatepass.config.AppProperties;
import tw.gatepass.directory.DirectoryService;
import tw.gatepass.erp.ErpClient;
import tw.gatepass.notify.DigestService;
import tw.gatepass.notify.NotificationService;
import tw.gatepass.settings.SettingsService;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;
import tw.gatepass.user.UserSyncService;

/**
 * 後台管理。
 * 總務（GA）：統計、逾期彙整、通知紀錄、稽核查詢、授權管理。
 * 系統管理員（ADMIN）：另可調整系統設定、維護員工目錄、指派管理員。
 */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasAnyRole('GA', 'ADMIN')")
public class AdminController {

    private final StatsRepository stats;
    private final DigestService digest;
    private final NotificationService notifications;
    private final UserRepository users;
    private final UserSyncService sync;
    private final ErpClient erp;
    private final AuditService audit;
    private final SettingsService settings;
    private final DirectoryService directory;
    private final AppProperties props;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final ZoneId zone;

    public AdminController(StatsRepository stats, DigestService digest, NotificationService notifications,
                           UserRepository users, UserSyncService sync, ErpClient erp, AuditService audit,
                           SettingsService settings, DirectoryService directory, AppProperties props,
                           TransactionTemplate tx, JdbcClient jdbc, Clock clock, ZoneId zone) {
        this.stats = stats;
        this.digest = digest;
        this.notifications = notifications;
        this.users = users;
        this.sync = sync;
        this.erp = erp;
        this.audit = audit;
        this.settings = settings;
        this.directory = directory;
        this.props = props;
        this.tx = tx;
        this.jdbc = jdbc;
        this.clock = clock;
        this.zone = zone;
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), zone);
    }

    private static Actor actor(UserAccount me) {
        return Actor.of(me, me.isAdmin() ? "系統管理員" : "總務");
    }

    // ------------------------------------------------------------------ 統計

    public record Stats(LocalDate from, LocalDate to, StatsRepository.Cards cards, List<StatsRepository.Daily> daily,
                        List<StatsRepository.DeptRow> departments) {}

    @GetMapping("/stats")
    public Stats stats(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        LocalDate t = to == null ? today().plusDays(7) : to;
        LocalDate f = from == null ? today().minusDays(21) : from;
        if (f.isAfter(t)) {
            throw ApiException.field("from", "起始日期不可晚於結束日期");
        }
        if (f.plusDays(186).isBefore(t)) {
            throw ApiException.field("to", "統計期間最長 186 天");
        }
        Instant now = clock.instant();
        return new Stats(f, t, stats.cards(today(), f, t, zone.getId(), now), stats.daily(f, t, zone.getId(), now),
                stats.byDepartment(f, t, now));
    }

    // ------------------------------------------------------------------ 逾期彙整與通知（FR-08）

    public record DigestRequest(@NotNull(message = "請選擇起始日期") LocalDate from,
                                @NotNull(message = "請選擇結束日期") LocalDate to) {}

    @GetMapping("/overdue")
    public List<DigestService.ExpiredRow> overdue(@RequestParam(required = false) LocalDate from,
                                                  @RequestParam(required = false) LocalDate to) {
        LocalDate t = to == null ? today() : to;
        LocalDate f = from == null ? t.minusDays(6) : from;
        return digest.expiredBetween(f, t);
    }

    @PostMapping("/overdue/digest")
    public DigestService.DigestResult sendDigest(@Valid @RequestBody DigestRequest req,
                                                 @AuthenticationPrincipal UserAccount me) {
        return digest.send(req.from(), req.to(), "手動 " + clock.instant().toString(), actor(me));
    }

    @GetMapping("/notifications")
    public PageResult<NotificationService.NotificationView> notifications(
            @RequestParam(required = false) String status, @RequestParam(required = false) String type,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return notifications.list(status, type, PageResult.clampPage(page), PageResult.clampSize(size));
    }

    /** 重新寄送失敗或當時未寄出的通知（郵件伺服器修復、補上電子郵件之後）。 */
    @PostMapping("/notifications/{id}/retry")
    public Map<String, Object> retryNotification(@PathVariable long id) {
        if (!notifications.retry(id)) {
            throw ApiException.conflict("這則通知已寄出或正在等待寄送，不需要重新寄送");
        }
        return Map.of("ok", true);
    }

    // ------------------------------------------------------------------ 稽核

    @GetMapping("/audit")
    public PageResult<AuditService.AuditEvent> audit(@RequestParam(required = false) String permitNo,
                                                     @RequestParam(required = false) String actor,
                                                     @RequestParam(required = false) String action,
                                                     @RequestParam(required = false) LocalDate from,
                                                     @RequestParam(required = false) LocalDate to,
                                                     @RequestParam(required = false) Integer page,
                                                     @RequestParam(required = false) Integer size) {
        Instant f = from == null ? null : from.atStartOfDay(zone).toInstant();
        Instant t = to == null ? null : to.plusDays(1).atStartOfDay(zone).toInstant();
        return audit.search(permitNo, actor, action, f, t, PageResult.clampPage(page), PageResult.clampSize(size));
    }

    @GetMapping("/audit/verify")
    public AuditService.VerifyResult verifyAudit() {
        return audit.verify();
    }

    // ------------------------------------------------------------------ 授權管理

    public record UserView(String empNo, String name, String email, String deptCode, String deptName, String title,
                           int managerLevel, String managerLevelLabel, boolean active, boolean canPaperBackfill,
                           List<String> roles, Instant lastLoginAt, Instant lockedUntil) {}

    public record AccessRequest(@NotNull(message = "缺少角色清單") Set<String> roles, boolean canPaperBackfill) {}

    @GetMapping("/users")
    public List<UserView> users(@RequestParam(required = false) String keyword) {
        Map<String, Instant> locks = new HashMap<>();
        try {
            erp.employees().forEach(e -> {
                if (e.lockedUntil() != null) {
                    locks.put(e.employeeNo(), e.lockedUntil());
                }
            });
        } catch (RuntimeException ignored) {
            // ERP 暫時連不上時仍顯示本系統的人員與授權，只是看不到鎖定狀態
        }
        return users.search(keyword).stream().map(u -> new UserView(u.empNo(), u.name(), u.email(), u.deptCode(),
                u.deptName(), u.title(), u.managerLevel(), u.managerLevelLabel(), u.active(), u.canPaperBackfill(),
                u.roles().stream().sorted().toList(), u.lastLoginAt(), locks.get(u.empNo()))).toList();
    }

    @PutMapping("/users/{empNo}/access")
    public Map<String, Object> setAccess(@PathVariable String empNo, @Valid @RequestBody AccessRequest req,
                                         @AuthenticationPrincipal UserAccount me) {
        UserAccount target = users.find(empNo).orElseThrow(() -> ApiException.notFound("找不到工號 " + empNo));
        Set<String> roles = new HashSet<>(req.roles());
        if (!Set.of(UserAccount.ROLE_GUARD, UserAccount.ROLE_GA, UserAccount.ROLE_ADMIN).containsAll(roles)) {
            throw ApiException.badRequest("角色代碼不正確");
        }
        boolean adminChanged = roles.contains(UserAccount.ROLE_ADMIN) != target.isAdmin();
        if (adminChanged && !me.isAdmin()) {
            throw ApiException.forbidden("只有系統管理員可以指派或移除系統管理員");
        }
        if (target.isAdmin() && !roles.contains(UserAccount.ROLE_ADMIN) && users.countActiveAdmins() <= 1) {
            throw ApiException.conflict("至少要保留一位系統管理員");
        }
        tx.executeWithoutResult(s -> {
            users.replaceRoles(empNo, roles, me.empNo());
            users.setPaperGrant(empNo, req.canPaperBackfill());
            audit.append(null, null, "ACCESS_CHANGED", actor(me), AuditService.detail(
                    "對象", target.name() + "（" + empNo + "）",
                    "原角色", String.join("、", target.roles().stream().sorted().toList()),
                    "新角色", String.join("、", roles.stream().sorted().toList()),
                    "紙本補登授權", (target.canPaperBackfill() ? "有" : "無") + " → " + (req.canPaperBackfill() ? "有" : "無")));
        });
        return Map.of("ok", true);
    }

    @PostMapping("/users/sync")
    public UserSyncService.SyncResult syncNow(@AuthenticationPrincipal UserAccount me) {
        try {
            return sync.syncAll(actor(me));
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY, "ERP_UNAVAILABLE",
                    "無法連線到 ERP，人員資料未更新");
        }
    }

    @PostMapping("/users/{empNo}/unlock")
    public Map<String, Object> unlock(@PathVariable String empNo, @AuthenticationPrincipal UserAccount me) {
        UserAccount target = users.find(empNo).orElseThrow(() -> ApiException.notFound("找不到工號 " + empNo));
        try {
            erp.unlock(empNo);
        } catch (UnsupportedOperationException e) {
            throw ApiException.conflict("目前介接的 ERP 不提供解除鎖定功能，請至 ERP 處理");
        }
        tx.executeWithoutResult(s -> audit.append(null, null, "USER_UNLOCKED", actor(me),
                AuditService.detail("對象", target.name() + "（" + empNo + "）")));
        return Map.of("ok", true);
    }

    // ------------------------------------------------------------------ 系統設定（限系統管理員）

    public record SystemInfo(String accountSource, boolean directoryManaged, boolean mailEnabled, String mailFrom,
                             String timezone, int lockMaxFailures, long lockHours, String weeklyDigestCron) {}

    @GetMapping("/system")
    public SystemInfo system() {
        return new SystemInfo(erp.describe(), AuthController.directoryManaged(props), props.mail().enabled(),
                props.mail().from(), props.timezone(), props.directory().maxFailures(),
                props.directory().lockDuration().toHours(), props.jobs().weeklyDigestCron());
    }

    @GetMapping("/settings")
    public List<SettingsService.Entry> settings() {
        return settings.list();
    }

    @PutMapping("/settings")
    @PreAuthorize("hasRole('ADMIN')")
    public List<SettingsService.Entry> updateSettings(@RequestBody Map<String, String> changes,
                                                      @AuthenticationPrincipal UserAccount me) {
        tx.executeWithoutResult(s -> {
            Map<String, String> changed = settings.update(changes, me.empNo());
            if (!changed.isEmpty()) {
                audit.append(null, null, "SETTINGS_CHANGED", actor(me), new LinkedHashMap<>(changed));
            }
        });
        return settings.list();
    }

    @GetMapping("/login-events")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> loginEvents() {
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.sql("SELECT login_id, success, outcome, client_ip, occurred_at FROM login_events "
                + "ORDER BY id DESC LIMIT 200").query(rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("loginId", rs.getString(1));
            m.put("success", rs.getBoolean(2));
            m.put("outcome", rs.getString(3));
            m.put("clientIp", rs.getString(4));
            m.put("occurredAt", rs.getTimestamp(5).toInstant());
            out.add(m);
        });
        return out;
    }

    // ------------------------------------------------------------------ 員工目錄維護（限系統管理員；接外部 ERP 時停用）

    public record EmployeeRequest(
            @NotBlank(message = "請填寫工號") @Size(max = 20, message = "工號最多 20 個字元")
            @Pattern(regexp = "[A-Za-z0-9_.-]+", message = "工號只能包含英數字") String empNo,
            @NotBlank(message = "請填寫姓名") @Size(max = 100, message = "姓名最多 100 個字") String name,
            @Size(max = 254, message = "電子郵件過長")
            @Pattern(regexp = "^$|^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$", message = "電子郵件格式不正確") String email,
            @NotBlank(message = "請選擇單位") String deptCode,
            @Size(max = 100, message = "職稱最多 100 個字") String title,
            @Min(value = 0, message = "主管層級不正確") @Max(value = 2, message = "主管層級不正確") int managerLevel,
            boolean active) {}

    public record DepartmentRequest(
            @NotBlank(message = "請填寫單位代碼") @Size(max = 20, message = "單位代碼最多 20 個字元")
            @Pattern(regexp = "[A-Za-z0-9_-]+", message = "單位代碼只能包含英數字") String code,
            @NotBlank(message = "請填寫單位名稱") @Size(max = 100, message = "單位名稱最多 100 個字") String name,
            boolean active) {}

    private void requireDirectory() {
        if (!AuthController.directoryManaged(props)) {
            throw ApiException.conflict("目前帳號來源為外部 ERP，人員與單位請在 ERP 維護後按「立即同步」");
        }
    }

    @GetMapping("/directory/departments")
    @PreAuthorize("hasRole('ADMIN')")
    public List<ErpClient.Department> directoryDepartments() {
        requireDirectory();
        return directory.departments();
    }

    @PostMapping("/directory/departments")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> saveDepartment(@Valid @RequestBody DepartmentRequest req,
                                              @AuthenticationPrincipal UserAccount me) {
        requireDirectory();
        tx.executeWithoutResult(s -> {
            directory.saveDepartment(req.code().trim(), req.name().trim(), req.active());
            audit.append(null, null, "DIRECTORY_CHANGED", actor(me),
                    AuditService.detail("單位", req.name() + "（" + req.code() + "）", "啟用", req.active() ? "是" : "否"));
        });
        sync.syncAll(actor(me));
        return Map.of("ok", true);
    }

    @PostMapping("/directory/employees")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> createEmployee(@Valid @RequestBody EmployeeRequest req,
                                              @AuthenticationPrincipal UserAccount me) {
        requireDirectory();
        String[] password = new String[1];
        tx.executeWithoutResult(s -> {
            password[0] = directory.createEmployee(new DirectoryService.EmployeeInput(req.empNo().trim(),
                    req.name().trim(), req.email(), req.deptCode(), req.title(), req.managerLevel(), req.active()),
                    null);
            audit.append(null, null, "DIRECTORY_CHANGED", actor(me), AuditService.detail(
                    "新增人員", req.name() + "（" + req.empNo() + "）", "單位", req.deptCode(),
                    "主管層級", req.managerLevel()));
        });
        sync.syncAll(actor(me));
        // 初始密碼只在這一次回應中顯示，系統不保存明碼
        return Map.of("ok", true, "initialPassword", password[0]);
    }

    @PutMapping("/directory/employees/{empNo}")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> updateEmployee(@PathVariable String empNo, @Valid @RequestBody EmployeeRequest req,
                                              @AuthenticationPrincipal UserAccount me) {
        requireDirectory();
        if (!empNo.equals(req.empNo())) {
            throw ApiException.badRequest("工號不可變更");
        }
        if (empNo.equals(me.empNo()) && !req.active()) {
            throw ApiException.conflict("不可停用自己的帳號");
        }
        tx.executeWithoutResult(s -> {
            directory.updateEmployee(new DirectoryService.EmployeeInput(empNo, req.name().trim(), req.email(),
                    req.deptCode(), req.title(), req.managerLevel(), req.active()));
            audit.append(null, null, "DIRECTORY_CHANGED", actor(me), AuditService.detail(
                    "修改人員", req.name() + "（" + empNo + "）", "單位", req.deptCode(),
                    "主管層級", req.managerLevel(), "在職", req.active() ? "是" : "否"));
        });
        sync.syncAll(actor(me));
        return Map.of("ok", true);
    }

    @PostMapping("/directory/employees/{empNo}/reset-password")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> resetPassword(@PathVariable String empNo, @AuthenticationPrincipal UserAccount me) {
        requireDirectory();
        String[] password = new String[1];
        tx.executeWithoutResult(s -> {
            password[0] = directory.resetPassword(empNo);
            audit.append(null, null, "PASSWORD_RESET", actor(me), AuditService.detail("對象", empNo));
        });
        return Map.of("ok", true, "initialPassword", password[0]);
    }
}
