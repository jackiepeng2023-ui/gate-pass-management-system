package tw.gatepass;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tw.gatepass.audit.AuditService;
import tw.gatepass.auth.LoginRateLimiter;
import tw.gatepass.config.AppProperties;
import tw.gatepass.directory.DirectoryService.EmployeeInput;
import tw.gatepass.erp.ErpClient;
import tw.gatepass.erp.HttpErpClient;
import tw.gatepass.support.Api;
import tw.gatepass.support.IntegrationTestBase;

/** 權限與資安（FR-12、非功能需求「安全」）：登入、鎖定、CSRF、資料範圍、ERP 介接。 */
class SecurityTest extends IntegrationTestBase {

    private static final String SIM_KEY = "test-simulator-api-key-0123456789";

    private void employee(String empNo, String name) {
        directory.createEmployee(new EmployeeInput(empNo, name, empNo + "@gatepass.example", "D200", "測試人員", 0,
                true), PASSWORD);
    }

    private Api.Resp tryLogin(Api api, String empNo, String password) {
        return api.post("/api/auth/login", Map.of("employeeNo", empNo, "password", password));
    }

    private HttpErpClient erpClient(String baseUrl, String key) {
        return new HttpErpClient(new AppProperties.Erp("http", baseUrl, key, Duration.ofSeconds(2),
                Duration.ofSeconds(5), true, SIM_KEY));
    }

    @Test
    @DisplayName("未登入：所有業務 API 回 401；登入頁需要的公開資訊與健康檢查可存取")
    void anonymousIsRejected() {
        Api anon = anonymous();
        for (String path : List.of("/api/dashboard", "/api/permits", "/api/permits/1", "/api/drafts", "/api/meta",
                "/api/gate/overview", "/api/admin/stats", "/api/admin/users", "/api/permits/1/pdf", "/api/attachments/1")) {
            assertThat(anon.get(path).status()).as(path).isEqualTo(401);
        }
        assertThat(anon.post("/api/permits", permitBody("未登入")).status()).isEqualTo(401);
        assertThat(anon.get("/api/meta/public").status()).isEqualTo(200);
        assertThat(anon.get("/actuator/health").json().get("status").asString()).isEqualTo("UP");
        assertThat(anon.get("/api/auth/session").json().get("authenticated").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("CSRF：沒有帶安全權杖的寫入請求一律拒絕（防止他站偽造請求）")
    void csrfTokenIsRequired() {
        Api forged = login("1001").withoutCsrf();
        Api.Resp r = forged.post("/api/permits", permitBody("偽造請求"));
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.code()).isEqualTo("CSRF");
        assertThat(forged.post("/api/auth/logout", Map.of()).status()).isEqualTo(403);
        // 讀取不受影響
        assertThat(forged.get("/api/dashboard").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("FR-11 資料範圍：經辦只看自己送的單；主管看本單位；總務看全部；其他人查不到")
    void dataScopeByRole() {
        Api owner = login("1001");
        Created c = submit(owner, "範圍測試專用對象");
        String q = "&keyword=" + Api.enc("範圍測試專用對象");

        assertThat(login("1002").get("/api/permits/" + c.id()).status()).as("其他單位員工").isEqualTo(404);
        Api otherManager = login("2003");
        assertThat(otherManager.get("/api/permits/" + c.id()).status()).as("其他單位主管").isEqualTo(404);
        assertThat(otherManager.get("/api/permits?scope=dept" + q).json().get("total").asLong()).isZero();

        Api deptManager = login("2001"); // 同單位、但不是這張單的核准人
        assertThat(deptManager.get("/api/permits/" + c.id()).status()).isEqualTo(200);
        assertThat(deptManager.get("/api/permits?scope=dept" + q).json().get("total").asLong()).isEqualTo(1);
        assertThat(deptManager.get("/api/permits?scope=mine" + q).json().get("total").asLong()).isZero();
        assertThat(deptManager.get("/api/permits?scope=all" + q).status()).isEqualTo(403);

        Api ga = login("4001");
        assertThat(ga.get("/api/permits/" + c.id()).status()).isEqualTo(200);
        assertThat(ga.get("/api/permits?scope=all" + q).json().get("total").asLong()).isEqualTo(1);

        assertThat(owner.get("/api/permits?scope=all").status()).isEqualTo(403);
        assertThat(owner.get("/api/permits?scope=dept").status()).isEqualTo(403);
        assertThat(owner.get("/api/permits/export?scope=all").status()).as("匯出套用相同範圍").isEqualTo(403);
        // 警衛不能用一般查詢瀏覽單據
        assertThat(login("3001").get("/api/permits?scope=all").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("最小權限：一般員工不可用管理功能；總務不可改系統設定與員工目錄")
    void adminFunctionsAreRestricted() {
        Api staff = login("1001");
        for (String path : List.of("/api/admin/stats", "/api/admin/users", "/api/admin/audit",
                "/api/admin/audit/verify", "/api/admin/notifications", "/api/admin/settings", "/api/admin/overdue")) {
            assertThat(staff.get(path).status()).as(path).isEqualTo(403);
        }
        assertThat(staff.put("/api/admin/users/1001/access", Map.of("roles", List.of("ADMIN"),
                "canPaperBackfill", true)).status()).isEqualTo(403);

        Api gaOnly = login("4002");
        assertThat(gaOnly.get("/api/admin/stats").status()).isEqualTo(200);
        assertThat(gaOnly.put("/api/admin/settings", Map.of("permit.validityDays", "30")).status()).isEqualTo(403);
        assertThat(gaOnly.get("/api/admin/directory/departments").status()).isEqualTo(403);
        assertThat(gaOnly.get("/api/admin/login-events").status()).isEqualTo(403);
        assertThat(gaOnly.put("/api/admin/users/4002/access", Map.of("roles", List.of("GA", "ADMIN"),
                "canPaperBackfill", false)).status()).as("總務不能把自己升為系統管理員").isEqualTo(403);
    }

    @Test
    @DisplayName("FR-12 登入錯誤超過三次鎖定四小時：鎖定期間密碼正確也不能登入；四小時後恢復")
    void lockoutAfterMoreThanThreeFailures() {
        employee("T9001", "鎖定測試");
        Api api = anonymous();
        for (int remaining = 3; remaining >= 1; remaining--) {
            Api.Resp r = tryLogin(api, "T9001", "wrong-password");
            assertThat(r.status()).isEqualTo(401);
            assertThat(r.message()).contains("再錯 " + remaining + " 次");
        }
        Api.Resp fourth = tryLogin(api, "T9001", "wrong-password");
        assertThat(fourth.status()).as("第 4 次錯誤即鎖定").isEqualTo(423);
        assertThat(fourth.code()).isEqualTo("ACCOUNT_LOCKED");
        assertThat(Instant.parse(fourth.json().get("fields").get("lockedUntil").asString()))
                .isEqualTo(clock.instant().plus(Duration.ofHours(4)));

        // 鎖定是帳號層級、存在資料庫：換一個瀏覽器、用正確密碼也一樣被擋
        assertThat(tryLogin(anonymous(), "T9001", PASSWORD).status()).isEqualTo(423);
        clock.advance(Duration.ofHours(3).plusMinutes(59));
        assertThat(tryLogin(anonymous(), "T9001", PASSWORD).status()).isEqualTo(423);

        clock.advance(Duration.ofMinutes(2));
        assertThat(tryLogin(anonymous(), "T9001", PASSWORD).status()).isEqualTo(200);
        // 成功登入後錯誤次數歸零
        assertThat(tryLogin(anonymous(), "T9001", "wrong-password").message()).contains("再錯 3 次");
        tryLogin(anonymous(), "T9001", PASSWORD);

        // 登入紀錄
        List<String> outcomes = jdbc.sql("SELECT outcome FROM login_events WHERE login_id = 'T9001' ORDER BY id")
                .query(String.class).list();
        assertThat(outcomes).startsWith("INVALID_CREDENTIALS", "INVALID_CREDENTIALS", "INVALID_CREDENTIALS",
                "LOCKED", "LOCKED", "LOCKED", "OK");
    }

    @Test
    @DisplayName("帳號不存在時的回應與帳號存在時完全相同，無法用來探測工號")
    void unknownAccountsLookTheSame() {
        employee("T9005", "探測對照");
        List<String> known = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Api.Resp a = tryLogin(anonymous(), "T9005", "wrong-password");
            Api.Resp b = tryLogin(anonymous(), "NOPE9005", "wrong-password");
            known.add(a.status() + "|" + a.code() + "|" + a.message());
            unknown.add(b.status() + "|" + b.code() + "|" + b.message());
        }
        assertThat(unknown).isEqualTo(known);
        assertThat(known.get(3)).startsWith("423|ACCOUNT_LOCKED");
        // 格式不合的帳號直接被欄位檢核擋下，不會進到驗證
        assertThat(tryLogin(anonymous(), "a'; DROP TABLE users;--", "x").status()).isEqualTo(422);
    }

    @Test
    @DisplayName("管理員可解除鎖定，並留下稽核紀錄")
    void adminCanUnlock() {
        employee("T9002", "解鎖測試");
        sync.syncAll(AuditService.Actor.SYSTEM);
        for (int i = 0; i < 4; i++) {
            tryLogin(anonymous(), "T9002", "wrong-password");
        }
        assertThat(tryLogin(anonymous(), "T9002", PASSWORD).status()).isEqualTo(423);

        Api admin = login("4001");
        JsonNode users = admin.get("/api/admin/users?keyword=T9002").json();
        assertThat(users.get(0).get("lockedUntil").isNull()).as("授權管理畫面看得到鎖定狀態").isFalse();
        assertThat(login("1001").post("/api/admin/users/T9002/unlock", Map.of()).status()).isEqualTo(403);
        assertThat(admin.post("/api/admin/users/T9002/unlock", Map.of()).status()).isEqualTo(200);
        assertThat(tryLogin(anonymous(), "T9002", PASSWORD).status()).isEqualTo(200);
        assertThat(admin.get("/api/admin/audit?action=USER_UNLOCKED").json().get("items").get(0).get("detail")
                .get("對象").asString()).contains("T9002");
    }

    @Test
    @DisplayName("ERP 停用帳號後立即失效：已登入的工作階段下一個請求就被拒絕")
    void deactivatedAccountLosesAccessImmediately() {
        employee("T9003", "停用測試");
        Api session = anonymous();
        assertThat(tryLogin(session, "T9003", PASSWORD).status()).isEqualTo(200);
        assertThat(session.get("/api/dashboard").status()).isEqualTo(200);

        directory.updateEmployee(new EmployeeInput("T9003", "停用測試", null, "D200", "測試人員", 0, false));
        sync.syncAll(AuditService.Actor.SYSTEM);

        assertThat(session.get("/api/dashboard").status()).isEqualTo(401);
        Api.Resp again = tryLogin(anonymous(), "T9003", PASSWORD);
        assertThat(again.status()).isEqualTo(403);
        assertThat(again.code()).isEqualTo("ACCOUNT_DISABLED");
    }

    @Test
    @DisplayName("FR-12 透過 Web API 向 ERP 驗證：以內建模擬器走完整介接路徑（驗證、名單同步、鎖定、解鎖）")
    void erpWebApiContract() {
        String base = "http://localhost:" + port + "/erp-sim/api/v1";
        employee("T9006", "介接測試");
        HttpErpClient erp = erpClient(base, SIM_KEY);

        ErpClient.AuthResult ok = erp.authenticate("T9006", PASSWORD);
        assertThat(ok.status()).isEqualTo(ErpClient.AuthStatus.OK);
        assertThat(ok.employee().name()).isEqualTo("介接測試");
        assertThat(ok.employee().deptCode()).isEqualTo("D200");
        assertThat(ok.employee().deptName()).isEqualTo("製造部");

        ErpClient.AuthResult bad = erp.authenticate("T9006", "wrong-password");
        assertThat(bad.status()).isEqualTo(ErpClient.AuthStatus.INVALID_CREDENTIALS);
        assertThat(bad.remainingAttempts()).isEqualTo(3);
        for (int i = 0; i < 2; i++) {
            erp.authenticate("T9006", "wrong-password");
        }
        ErpClient.AuthResult locked = erp.authenticate("T9006", "wrong-password");
        assertThat(locked.status()).isEqualTo(ErpClient.AuthStatus.LOCKED);
        assertThat(locked.lockedUntil()).isEqualTo(clock.instant().plus(Duration.ofHours(4)));
        assertThat(erp.employees().stream().filter(e -> e.employeeNo().equals("T9006")).findFirst().orElseThrow()
                .lockedUntil()).isNotNull();
        erp.unlock("T9006");
        assertThat(erp.authenticate("T9006", PASSWORD).status()).isEqualTo(ErpClient.AuthStatus.OK);

        assertThat(erp.departments()).extracting(ErpClient.Department::code).contains("D100", "D200", "D900");
        assertThat(erp.employees()).extracting(ErpClient.Employee::employeeNo).contains("1001", "2001", "3001", "4001");

        // API 金鑰錯誤：不是使用者密碼錯，而是介接設定問題
        assertThat(erpClient(base, "wrong-key-wrong-key-wrong-key").authenticate("T9006", PASSWORD).status())
                .isEqualTo(ErpClient.AuthStatus.UNAVAILABLE);
        Api.Resp noKey = anonymous().get("/erp-sim/api/v1/employees");
        assertThat(noKey.status()).isEqualTo(401);
        assertThat(noKey.code()).isEqualTo("INVALID_API_KEY");
        assertThat(noKey.text()).doesNotContain("1001");
    }

    @Test
    @DisplayName("ERP 無法連線時回報服務中斷，不會當成密碼錯誤、也不會讓人登入")
    void erpUnavailable() {
        HttpErpClient down = erpClient("http://localhost:9/erp", SIM_KEY);
        assertThat(down.authenticate("1001", PASSWORD).status()).isEqualTo(ErpClient.AuthStatus.UNAVAILABLE);
    }

    @Test
    @DisplayName("安全標頭與 Cookie 屬性")
    void securityHeadersAndCookies() {
        Api api = anonymous();
        var headers = api.get("/api/meta/public").http().headers();
        assertThat(headers.firstValue("content-security-policy").orElse("")).contains("default-src 'self'")
                .contains("object-src 'none'");
        assertThat(headers.firstValue("x-content-type-options").orElse("")).isEqualTo("nosniff");
        assertThat(headers.firstValue("x-frame-options").orElse("")).isEqualToIgnoringCase("SAMEORIGIN");
        assertThat(headers.firstValue("referrer-policy").orElse("")).isEqualTo("same-origin");

        Api.Resp login = tryLogin(api, "1001", PASSWORD);
        String setCookie = String.join("\n", login.http().headers().allValues("set-cookie"));
        assertThat(setCookie).contains("GATEPASS_SESSION=").containsIgnoringCase("HttpOnly")
                .containsIgnoringCase("SameSite=Lax");
        // 回應內容不含密碼或雜湊
        assertThat(login.text()).doesNotContain(PASSWORD).doesNotContain("$2a$").doesNotContain("passwordHash");
    }

    @Test
    @DisplayName("登入後換發新的工作階段識別碼；登出後原工作階段失效")
    void sessionRotatesOnLogin() {
        Api api = anonymous();
        tryLogin(api, "1001", PASSWORD);
        String first = api.cookie("GATEPASS_SESSION");
        tryLogin(api, "1001", PASSWORD);
        String second = api.cookie("GATEPASS_SESSION");
        assertThat(first).isNotBlank();
        assertThat(second).isNotBlank().isNotEqualTo(first);

        assertThat(api.post("/api/auth/logout", Map.of()).status()).isEqualTo(200);
        assertThat(api.get("/api/dashboard").status()).isEqualTo(401);
    }

    @Test
    @DisplayName("內建目錄：使用者可自行變更密碼；密碼需符合強度規則")
    void changePassword() {
        employee("T9004", "改密碼測試");
        Api api = anonymous();
        tryLogin(api, "T9004", PASSWORD);
        assertThat(api.post("/api/auth/change-password", Map.of("oldPassword", "not-it", "newPassword", "New2027pass"))
                .json().get("fields").has("oldPassword")).isTrue();
        assertThat(api.post("/api/auth/change-password", Map.of("oldPassword", PASSWORD, "newPassword", "short1"))
                .status()).isEqualTo(422);
        assertThat(api.post("/api/auth/change-password", Map.of("oldPassword", PASSWORD, "newPassword", "onlyletters"))
                .status()).isEqualTo(422);
        assertThat(api.post("/api/auth/change-password", Map.of("oldPassword", PASSWORD, "newPassword", "T9004abcd1"))
                .message()).contains("不可包含工號");
        assertThat(api.post("/api/auth/change-password", Map.of("oldPassword", PASSWORD, "newPassword", "New2027pass"))
                .status()).isEqualTo(200);
        assertThat(tryLogin(anonymous(), "T9004", PASSWORD).status()).isEqualTo(401);
        assertThat(tryLogin(anonymous(), "T9004", "New2027pass").status()).isEqualTo(200);
        // 資料庫只存雜湊
        String hash = jdbc.sql("SELECT password_hash FROM directory.employees WHERE emp_no = 'T9004'")
                .query(String.class).single();
        assertThat(hash).startsWith("$2").doesNotContain("New2027pass");
    }

    @Test
    @DisplayName("同一來源 IP 的登入嘗試有頻率上限")
    void ipRateLimiter() {
        AppProperties props = new AppProperties("Asia/Taipei", List.of(), false,
                new AppProperties.Audit("x".repeat(32)),
                new AppProperties.Erp("builtin", null, null, Duration.ofSeconds(1), Duration.ofSeconds(1), false, null),
                new AppProperties.Directory(3, Duration.ofHours(4), null),
                new AppProperties.Login(3, Duration.ofMinutes(10)),
                new AppProperties.Mail(false, "a@b.c", "http://localhost"),
                new AppProperties.Jobs(false, "0 0 8 * * MON", "0 0 2 * * *", "0 30 2 * * *"));
        LoginRateLimiter limiter = new LoginRateLimiter(props);
        assertThat(limiter.tryAcquire("10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire("10.0.0.1")).as("第 4 次超過上限").isFalse();
        assertThat(limiter.tryAcquire("10.0.0.2")).as("其他來源不受影響").isTrue();
    }
}
