package tw.gatepass.notify;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tw.gatepass.audit.AuditService;
import tw.gatepass.common.ApiException;
import tw.gatepass.common.Texts;
import tw.gatepass.config.AppProperties;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;

/**
 * 逾期失效彙整（FR-08）：
 * 「已核准超過三日曆天仍未出廠即失效；總務每週彙整，並分別 email 通知相關單位主管。」
 *
 * <p>每週排程（預設週一 08:00）彙整上一週失效的放行單：依申請單位分組，寄給該單位所有在職的一級、二級主管；
 * 另寄一份全公司彙總給總務人員。總務也可在畫面指定期間手動彙整寄送。
 */
@Service
public class DigestService {

    public record ExpiredRow(long id, String permitNo, String deptCode, String deptName, String applicantName,
                             String recipientName, String approverName, Instant approvedAt, Instant expiresAt,
                             String items) {}

    public record DigestResult(String period, LocalDate from, LocalDate to, int permits, int departments,
                               int managerMails, int gaMails, List<String> departmentsWithoutManager,
                               boolean alreadyDone) {}

    private final JdbcClient jdbc;
    private final NotificationService notifications;
    private final UserRepository users;
    private final AuditService audit;
    private final AppProperties props;
    private final ZoneId zone;
    private final Clock clock;

    public DigestService(JdbcClient jdbc, NotificationService notifications, UserRepository users,
                         AuditService audit, AppProperties props, ZoneId zone, Clock clock) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.users = users;
        this.audit = audit;
        this.props = props;
        this.zone = zone;
        this.clock = clock;
    }

    /** 指定期間（含起訖日）內失效的放行單。 */
    public List<ExpiredRow> expiredBetween(LocalDate from, LocalDate to) {
        Instant start = from.atStartOfDay(zone).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(zone).toInstant();
        Instant now = clock.instant();
        return jdbc.sql("""
                        SELECT p.id, p.permit_no, p.dept_code, p.dept_name, p.applicant_name, p.recipient_name,
                               p.approver_name, p.approved_at, p.expires_at,
                               (SELECT string_agg(x.name || ' ' || trim_scale(x.quantity)::text || ' ' || x.unit, '、'
                                                  ORDER BY x.line_no)
                                  FROM permit_items x WHERE x.permit_id = p.id) AS items
                          FROM permits p
                         WHERE (p.status = 'EXPIRED' OR (p.status = 'APPROVED' AND p.expires_at <= ?))
                           AND p.expires_at >= ? AND p.expires_at < ?
                         ORDER BY p.dept_code, p.expires_at, p.id
                        """).params(Timestamp.from(now), Timestamp.from(start), Timestamp.from(end))
                .query((rs, n) -> new ExpiredRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant(),
                        rs.getTimestamp(9).toInstant(), rs.getString(10))).list();
    }

    /**
     * 彙整並排入寄送。period 作為去重鍵：排程以「年-週」為鍵，同一週不論幾台主機都只會寄一次；
     * 手動執行以時間為鍵，每次都會寄。
     */
    @Transactional
    public DigestResult send(LocalDate from, LocalDate to, String period, AuditService.Actor actor) {
        if (from.isAfter(to)) {
            throw ApiException.field("from", "起始日期不可晚於結束日期");
        }
        int claimed = jdbc.sql("INSERT INTO job_runs (job, period, started_at) VALUES ('WEEKLY_EXPIRED_DIGEST', ?, ?) "
                        + "ON CONFLICT DO NOTHING").params(period, Timestamp.from(clock.instant())).update();
        if (claimed == 0) {
            return new DigestResult(period, from, to, 0, 0, 0, 0, List.of(), true);
        }

        List<ExpiredRow> rows = expiredBetween(from, to);
        Map<String, List<ExpiredRow>> byDept = new LinkedHashMap<>();
        rows.forEach(r -> byDept.computeIfAbsent(r.deptCode(), k -> new ArrayList<>()).add(r));

        String range = from + " ～ " + to;
        String base = props.mail().baseUrl().replaceAll("/+$", "");
        int managerMails = 0;
        List<String> noManager = new ArrayList<>();
        for (Map.Entry<String, List<ExpiredRow>> e : byDept.entrySet()) {
            List<ExpiredRow> list = e.getValue();
            String deptName = list.get(0).deptName();
            List<UserAccount> managers = users.managersOf(e.getKey());
            if (managers.isEmpty()) {
                noManager.add(deptName);
                continue;
            }
            for (UserAccount m : managers) {
                StringBuilder body = new StringBuilder();
                body.append(m.name()).append(" 您好：\n\n").append(deptName).append(" 在 ").append(range)
                        .append(" 期間，共有 ").append(list.size())
                        .append(" 張放行單核准後超過有效期限仍未出廠，已自動失效，明細如下：\n\n");
                appendRows(body, list);
                body.append("\n如貨品仍需出廠，請經辦重新申請或修改原單後重新送審。\n查詢頁面：").append(base).append("/history\n")
                        .append("\n※ 本信件由「出廠放行單電子化作業系統」依總務單位每週彙整自動寄出，請勿直接回覆。\n");
                notifications.enqueue("WEEKLY_EXPIRED_DIGEST", m.empNo(), m.name(), m.email(),
                        "【出廠放行單】" + deptName + " 逾期失效彙整（" + range + "，共 " + list.size() + " 張）",
                        body.toString(), period);
                managerMails++;
            }
        }

        int gaMails = 0;
        for (UserAccount ga : users.withRole(UserAccount.ROLE_GA)) {
            StringBuilder body = new StringBuilder();
            body.append(ga.name()).append(" 您好：\n\n").append(range).append(" 期間逾期失效的放行單共 ")
                    .append(rows.size()).append(" 張，分屬 ").append(byDept.size()).append(" 個單位；已分別通知各單位主管（共 ")
                    .append(managerMails).append(" 封）。\n\n");
            for (Map.Entry<String, List<ExpiredRow>> e : byDept.entrySet()) {
                body.append("■ ").append(e.getValue().get(0).deptName()).append("（").append(e.getValue().size())
                        .append(" 張）\n");
                appendRows(body, e.getValue());
                body.append('\n');
            }
            if (rows.isEmpty()) {
                body.append("本期沒有逾期失效的放行單。\n\n");
            }
            if (!noManager.isEmpty()) {
                body.append("注意：下列單位在 ERP 查無在職的一級或二級主管，未寄出通知：").append(String.join("、", noManager))
                        .append("\n\n");
            }
            body.append("逾期彙整頁面：").append(base).append("/admin/overdue\n")
                    .append("\n※ 本信件由「出廠放行單電子化作業系統」自動寄出，請勿直接回覆。\n");
            notifications.enqueue("WEEKLY_EXPIRED_SUMMARY", ga.empNo(), ga.name(), ga.email(),
                    "【出廠放行單】每週逾期失效彙整（" + range + "，共 " + rows.size() + " 張）", body.toString(), period);
            gaMails++;
        }

        DigestResult result = new DigestResult(period, from, to, rows.size(), byDept.size(), managerMails, gaMails,
                noManager, false);
        jdbc.sql("UPDATE job_runs SET finished_at = ?, result = ? WHERE job = 'WEEKLY_EXPIRED_DIGEST' AND period = ?")
                .params(Timestamp.from(clock.instant()), "失效 " + rows.size() + " 張；主管通知 " + managerMails
                        + " 封；總務彙總 " + gaMails + " 封", period).update();
        audit.append(null, null, "DIGEST_SENT", actor, AuditService.detail("期間", range, "失效張數", rows.size(),
                "單位數", byDept.size(), "主管通知", managerMails, "總務彙總", gaMails,
                "查無主管的單位", noManager.isEmpty() ? null : String.join("、", noManager)));
        return result;
    }

    private void appendRows(StringBuilder body, List<ExpiredRow> list) {
        for (ExpiredRow r : list) {
            body.append("・").append(r.permitNo()).append("　申請人 ").append(r.applicantName())
                    .append("　攜出對象 ").append(r.recipientName())
                    .append("\n　貨品：").append(Texts.abbreviate(r.items(), 120))
                    .append("\n　核准：").append(Texts.dateTimeMinute(r.approvedAt(), zone))
                    .append("（").append(r.approverName()).append("）　失效：")
                    .append(Texts.dateTimeMinute(r.expiresAt(), zone)).append('\n');
        }
    }
}
