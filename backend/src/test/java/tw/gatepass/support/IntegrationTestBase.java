package tw.gatepass.support;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetupTest;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tw.gatepass.directory.DirectoryService;
import tw.gatepass.user.UserSyncService;

/**
 * 整合測試基底：啟動完整應用程式（真實的 HTTP、工作階段、CSRF、PostgreSQL），
 * 測試程式以 HTTP 用戶端扮演各個角色操作，與瀏覽器實際送出的請求相同。
 *
 * <p>時間由 {@link MutableClock} 控制，只往前走，用來驗證三日曆天失效、鎖定四小時等與時間有關的規則。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(IntegrationTestBase.Config.class)
public abstract class IntegrationTestBase {

    public static final String PASSWORD = "Test2026pass";
    public static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");

    /** 測試用 SMTP 伺服器（整個測試過程共用一個）。 */
    protected static final GreenMail MAIL = new GreenMail(ServerSetupTest.SMTP);

    static {
        MAIL.start();
    }

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        MutableClock testClock() {
            // 預設 2026-12-29（週二）10:00 台北時間；示範資料產生器會以環境變數指定較早的起點
            String start = System.getenv("TEST_CLOCK_START");
            return new MutableClock(Instant.parse(start == null || start.isBlank() ? "2026-12-29T02:00:00Z" : start));
        }

        /** 每次啟動測試環境都從空資料庫開始，確保結果可重現。 */
        @Bean
        FlywayMigrationStrategy rebuildSchema() {
            return flyway -> {
                try (Connection c = flyway.getConfiguration().getDataSource().getConnection();
                     Statement s = c.createStatement()) {
                    s.execute("DROP SCHEMA IF EXISTS directory CASCADE");
                    s.execute("DROP SCHEMA public CASCADE");
                    s.execute("CREATE SCHEMA public");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                flyway.migrate();
            };
        }
    }

    /** 可調整的時鐘。 */
    public static class MutableClock extends Clock {

        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        /** 前進到指定時間；已經超過則不動（時鐘只往前）。 */
        public void advanceTo(Instant target) {
            if (target.isAfter(now)) {
                now = target;
            }
        }

        public void advance(Duration d) {
            if (d.isNegative()) {
                throw new IllegalArgumentException("測試時鐘只能往前");
            }
            now = now.plus(d);
        }

        /** 前進到下一個指定的台北時間（例如隔天 23:30）。 */
        public void advanceToNext(LocalTime time) {
            ZonedDateTime z = now.atZone(TAIPEI);
            ZonedDateTime target = z.with(time);
            if (!target.isAfter(z)) {
                target = target.plusDays(1);
            }
            now = target.toInstant();
        }

        public LocalDate today() {
            return LocalDate.ofInstant(now, TAIPEI);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected MutableClock clock;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected DirectoryService directory;

    @Autowired
    protected UserSyncService sync;

    protected Api anonymous() {
        return new Api(port);
    }

    protected Api login(String empNo) {
        Api api = new Api(port);
        Api.Resp r = api.post("/api/auth/login", Map.of("employeeNo", empNo, "password", PASSWORD));
        if (r.status() != 200) {
            throw new AssertionError("登入 " + empNo + " 失敗：" + r.status() + " " + r.text());
        }
        return api;
    }

    // ------------------------------------------------------------------ 測試資料

    protected static Map<String, Object> item(String name, String spec, Number qty, String unit) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("spec", spec);
        m.put("quantity", qty);
        m.put("unit", unit);
        m.put("remark", "");
        return m;
    }

    /** 製造部經辦 1001 的標準申請內容，核准人為二級主管 2002。 */
    protected Map<String, Object> permitBody(String recipient) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("expectedExitDate", clock.today().toString());
        m.put("recipientType", "VENDOR");
        m.put("recipientName", recipient);
        m.put("recipientPhone", "04-2345-6789");
        m.put("purpose", "出貨");
        m.put("remark", "");
        m.put("approverEmpNo", "2002");
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(item("電腦設備", "Dell XPS 15", 3, "台"));
        items.add(item("辦公椅", "人體工學椅", 5, "張"));
        m.put("items", items);
        return m;
    }

    protected record Created(long id, String no, int version) {}

    protected Created submit(Api applicant, String recipient) {
        Api.Resp r = applicant.post("/api/permits", permitBody(recipient));
        if (r.status() != 200) {
            throw new AssertionError("送審失敗：" + r.status() + " " + r.text());
        }
        return created(r);
    }

    protected static Created created(Api.Resp r) {
        var p = r.json().get("permit");
        return new Created(p.get("id").asLong(), p.get("permitNo").asString(), p.get("version").asInt());
    }

    protected Created approved(Api applicant, Api manager, String recipient) {
        Created c = submit(applicant, recipient);
        Api.Resp r = manager.post("/api/permits/" + c.id() + "/approve", Map.of("version", c.version()));
        if (r.status() != 200) {
            throw new AssertionError("核准失敗：" + r.status() + " " + r.text());
        }
        return created(r);
    }

    protected String status(Api viewer, long id) {
        return viewer.get("/api/permits/" + id).json().get("permit").get("status").asString();
    }
}
