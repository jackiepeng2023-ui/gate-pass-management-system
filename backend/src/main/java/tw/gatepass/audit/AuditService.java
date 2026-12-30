package tw.gatepass.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;
import tw.gatepass.common.PageResult;
import tw.gatepass.config.AppProperties;
import tw.gatepass.user.UserAccount;

/**
 * 稽核軌跡（FR-09）。
 *
 * <p>每筆紀錄包含工號、姓名、角色、動作、伺服器時間，並以 HMAC-SHA256 串接前一筆紀錄的雜湊值：
 * <pre>hash(n) = HMAC(key, hash(n-1) | id | 單號 | 動作 | 工號 | 姓名 | 角色 | 時間 | 明細)</pre>
 * 任何一筆被修改、刪除或插入，從該筆起的雜湊都對不上，{@link #verify()} 會指出第一筆不一致的編號。
 * 資料庫另以觸發程序禁止 UPDATE、DELETE、TRUNCATE；金鑰只存在應用程式設定，不在資料庫內。
 */
@Service
public class AuditService {

    /** 以資料庫 advisory lock 讓「讀上一筆雜湊 → 寫入新紀錄」序列化，多台主機同時寫也不會分岔。 */
    private static final long CHAIN_LOCK_KEY = 7420_0001L;
    private static final String GENESIS = "0".repeat(64);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final Clock clock;
    private final byte[] hmacKey;

    public AuditService(JdbcClient jdbc, Clock clock, AppProperties props) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.hmacKey = props.audit().hmacKey().getBytes(StandardCharsets.UTF_8);
    }

    /** 動作的執行者。系統排程以 SYSTEM 身分記錄。 */
    public record Actor(String empNo, String name, String role) {

        public static final Actor SYSTEM = new Actor("SYSTEM", "系統排程", "系統");

        public static Actor of(UserAccount u, String role) {
            return new Actor(u.empNo(), u.name(), role);
        }
    }

    public record AuditEvent(long id, Long permitId, String permitNo, String action, String actionLabel,
                             String actorEmpNo, String actorName, String actorRole, Instant occurredAt,
                             Map<String, Object> detail, String clientIp, String hash) {}

    public record VerifyResult(boolean ok, long count, Long brokenAtId, String message, Instant verifiedAt) {}

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("SUBMITTED", "送出申請"),
            Map.entry("RESUBMITTED", "修改後重新送審"),
            Map.entry("REASSIGNED", "改派核准人"),
            Map.entry("APPROVED", "主管核准"),
            Map.entry("MANAGER_RETURNED", "主管退回"),
            Map.entry("GUARD_RETURNED", "警衛退回"),
            Map.entry("EXIT_CONFIRMED", "警衛確認出廠"),
            Map.entry("WITHDRAWN", "經辦撤回"),
            Map.entry("VOIDED", "經辦作廢"),
            Map.entry("EXPIRED", "逾期失效"),
            Map.entry("PAPER_SUBMITTED", "紙本補登送審"),
            Map.entry("PAPER_RESUBMITTED", "紙本補登重新送審"),
            Map.entry("PAPER_APPROVED", "紙本補登核准留存"),
            Map.entry("PDF_GENERATED", "產生放行單 PDF"),
            Map.entry("ACCESS_CHANGED", "調整使用者授權"),
            Map.entry("USER_UNLOCKED", "解除帳號鎖定"),
            Map.entry("SETTINGS_CHANGED", "修改系統設定"),
            Map.entry("DIGEST_SENT", "逾期彙整通知"),
            Map.entry("ERP_SYNCED", "同步 ERP 人員資料"),
            Map.entry("DIRECTORY_CHANGED", "維護員工目錄"),
            Map.entry("PASSWORD_RESET", "重設密碼"),
            Map.entry("PASSWORD_CHANGED", "變更密碼"));

    public static String label(String action) {
        return LABELS.getOrDefault(action, action);
    }

    /** 寫入一筆稽核紀錄；必須在業務交易內呼叫，業務失敗時紀錄一併回復。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Long permitId, String permitNo, String action, Actor actor, Map<String, Object> detail) {
        append(permitId, permitNo, action, actor, detail, clock.instant());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Long permitId, String permitNo, String action, Actor actor, Map<String, Object> detail,
                       Instant occurredAt) {
        Instant at = occurredAt.truncatedTo(ChronoUnit.MICROS);
        String detailJson = JSON.writeValueAsString(detail == null ? Map.of() : detail);

        jdbc.sql("SELECT pg_advisory_xact_lock(?)").param(CHAIN_LOCK_KEY).query((rs, n) -> 0).list();
        record Tail(long id, String hash) {}
        Tail tail = jdbc.sql("SELECT id, hash FROM audit_events ORDER BY id DESC LIMIT 1")
                .query((rs, n) -> new Tail(rs.getLong(1), rs.getString(2))).optional()
                .orElse(new Tail(0, GENESIS));
        long id = tail.id() + 1;
        String hash = hmac(payload(tail.hash(), id, permitNo, action, actor.empNo(), actor.name(), actor.role(),
                at, detailJson));

        jdbc.sql("""
                INSERT INTO audit_events (id, permit_id, permit_no, action, actor_emp_no, actor_name, actor_role,
                                          occurred_at, detail, client_ip, prev_hash, hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(id, permitId, permitNo, action, actor.empNo(), actor.name(), actor.role(),
                Timestamp.from(at), detailJson, clientIp(), tail.hash(), hash).update();
    }

    /** 方便組明細：鍵值依序放入，值為 null 的鍵略過。 */
    public static Map<String, Object> detail(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put(String.valueOf(kv[i]), kv[i + 1]);
            }
        }
        return m;
    }

    // ------------------------------------------------------------------ 查詢

    private static final String SELECT = "SELECT id, permit_id, permit_no, action, actor_emp_no, actor_name, "
            + "actor_role, occurred_at, detail, client_ip, prev_hash, hash FROM audit_events ";

    @SuppressWarnings("unchecked")
    private static AuditEvent map(ResultSet rs, int n) throws SQLException {
        long pid = rs.getLong("permit_id");
        Long permitId = rs.wasNull() ? null : pid;
        Map<String, Object> detail;
        try {
            detail = JSON.readValue(rs.getString("detail"), LinkedHashMap.class);
        } catch (RuntimeException e) {
            detail = Map.of("raw", rs.getString("detail"));
        }
        return new AuditEvent(rs.getLong("id"), permitId, rs.getString("permit_no"), rs.getString("action"),
                label(rs.getString("action")), rs.getString("actor_emp_no"), rs.getString("actor_name"),
                rs.getString("actor_role"), rs.getTimestamp("occurred_at").toInstant(), detail,
                rs.getString("client_ip"), rs.getString("hash"));
    }

    public List<AuditEvent> forPermit(long permitId) {
        return jdbc.sql(SELECT + "WHERE permit_id = ? ORDER BY id").param(permitId).query(AuditService::map).list();
    }

    public PageResult<AuditEvent> search(String permitNo, String actor, String action, Instant from, Instant to,
                                         int page, int size) {
        StringBuilder where = new StringBuilder("WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (permitNo != null && !permitNo.isBlank()) {
            // 單號一律是「字首＋日期＋流水號」的大寫英數字。輸入以字首開頭時用開頭比對（走索引）；
            // 只輸入中間或尾端的數字時才做包含比對。
            String no = escapeLike(permitNo.trim().toUpperCase(java.util.Locale.ROOT));
            boolean fromStart = Character.isLetter(no.charAt(0));
            where.append(" AND permit_no LIKE ? ESCAPE '\\'");
            args.add((fromStart ? "" : "%") + no + "%");
        }
        if (actor != null && !actor.isBlank()) {
            String like = "%" + escapeLike(actor.trim()) + "%";
            where.append(" AND (actor_emp_no ILIKE ? ESCAPE '\\' OR actor_name ILIKE ? ESCAPE '\\')");
            args.add(like);
            args.add(like);
        }
        if (action != null && !action.isBlank()) {
            where.append(" AND action = ?");
            args.add(action);
        }
        if (from != null) {
            where.append(" AND occurred_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" AND occurred_at < ?");
            args.add(Timestamp.from(to));
        }
        long total = jdbc.sql("SELECT count(*) FROM audit_events " + where).params(args).query(Long.class).single();
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) (page - 1) * size);
        List<AuditEvent> items = jdbc.sql(SELECT + where + " ORDER BY id DESC LIMIT ? OFFSET ?")
                .params(pageArgs).query(AuditService::map).list();
        return new PageResult<>(items, total, page, size);
    }

    /** 使用者輸入的 %、_ 只當一般文字比對。 */
    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    // ------------------------------------------------------------------ 完整性驗證

    private static final int VERIFY_BATCH = 5000;

    /**
     * 從第一筆逐筆重算雜湊，確認編號連續、前後串接正確、內容未被更動。
     * 稽核紀錄只增不減，所以分批（依編號）讀取，記憶體用量固定，不隨資料量成長。
     */
    public VerifyResult verify() {
        long[] count = {0};
        long[] expectedId = {1};
        String[] prev = {GENESIS};
        Long[] broken = {null};
        String[] message = {null};
        long[] lastId = {0};
        int[] rows = {0};
        do {
            rows[0] = 0;
            jdbc.sql("SELECT id, permit_no, action, actor_emp_no, actor_name, actor_role, occurred_at, detail, "
                            + "prev_hash, hash FROM audit_events WHERE id > ? ORDER BY id LIMIT ?")
                    .params(lastId[0], VERIFY_BATCH)
                    .query(rs -> {
                        rows[0]++;
                        long id = rs.getLong(1);
                        lastId[0] = id;
                        if (broken[0] != null) {
                            return;
                        }
                        count[0]++;
                        if (id != expectedId[0]) {
                            broken[0] = id;
                            message[0] = "紀錄編號不連續：預期 " + expectedId[0] + "，實際 " + id + "（可能有紀錄被刪除）";
                            return;
                        }
                        String calc = hmac(payload(prev[0], id, rs.getString(2), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(), rs.getString(8)));
                        if (!prev[0].equals(rs.getString(9)) || !calc.equals(rs.getString(10))) {
                            broken[0] = id;
                            message[0] = "第 " + id + " 筆紀錄的內容與雜湊不符（可能已被竄改）";
                            return;
                        }
                        prev[0] = rs.getString(10);
                        expectedId[0]++;
                    });
        } while (rows[0] == VERIFY_BATCH && broken[0] == null);
        boolean ok = broken[0] == null;
        return new VerifyResult(ok, count[0], broken[0],
                ok ? "共 " + count[0] + " 筆稽核紀錄，雜湊鏈完整" : message[0], clock.instant());
    }

    // ------------------------------------------------------------------ 內部

    private static String payload(String prevHash, long id, String permitNo, String action, String empNo,
                                  String name, String role, Instant at, String detailJson) {
        long micros = at.getEpochSecond() * 1_000_000L + at.getNano() / 1_000L;
        return String.join("\n", prevHash, Long.toString(id), permitNo == null ? "" : permitNo, action, empNo,
                name, role, Long.toString(micros), detailJson);
    }

    private String hmac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("無法計算稽核雜湊", e);
        }
    }

    private static String clientIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest req = attrs.getRequest();
            String ip = req.getRemoteAddr();
            return ip != null && ip.length() > 45 ? ip.substring(0, 45) : ip;
        }
        return null;
    }
}
