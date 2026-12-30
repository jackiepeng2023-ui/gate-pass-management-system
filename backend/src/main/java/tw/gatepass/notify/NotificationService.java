package tw.gatepass.notify;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tw.gatepass.common.PageResult;
import tw.gatepass.common.Texts;
import tw.gatepass.config.AppProperties;
import tw.gatepass.permit.PermitDtos.Item;
import tw.gatepass.permit.PermitDtos.Permit;
import tw.gatepass.settings.SettingsService;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;

/**
 * 通知（FR-08 與簽核事件）。採「先記錄、後寄送」：
 * 通知先與業務資料在同一交易寫入 notifications，再由排程寄出並回寫結果。
 * 郵件伺服器異常時不影響簽核與放行，寄送結果在「通知紀錄」可查，失敗會自動重試。
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    /** 最多嘗試 8 次；每次失敗後等待 2、4、8、16、32、60、60 分鐘再試，合計約三小時。 */
    private static final int MAX_ATTEMPTS = 8;

    static Duration backoff(int attempts) {
        return Duration.ofMinutes(Math.min(60, 1L << Math.min(attempts, 6)));
    }

    private final JdbcClient jdbc;
    private final ObjectProvider<JavaMailSender> mailSender;
    private final AppProperties props;
    private final SettingsService settings;
    private final UserRepository users;
    private final ZoneId zone;
    private final Clock clock;

    public NotificationService(JdbcClient jdbc, ObjectProvider<JavaMailSender> mailSender, AppProperties props,
                               SettingsService settings, UserRepository users, ZoneId zone, Clock clock) {
        this.jdbc = jdbc;
        this.mailSender = mailSender;
        this.props = props;
        this.settings = settings;
        this.users = users;
        this.zone = zone;
        this.clock = clock;
    }

    public record NotificationView(long id, String type, String typeLabel, String recipientEmpNo,
                                   String recipientName, String recipientEmail, String subject, String body,
                                   String status, int attempts, String error, String ref, Instant createdAt,
                                   Instant sentAt) {}

    private static String typeLabel(String type) {
        return switch (type) {
            case "PERMIT_SUBMITTED" -> "待簽核通知";
            case "PERMIT_APPROVED" -> "核准通知";
            case "PERMIT_RETURNED" -> "退回通知";
            case "PERMIT_EXPIRED" -> "逾期失效通知";
            case "WEEKLY_EXPIRED_DIGEST" -> "每週逾期彙整（主管）";
            case "WEEKLY_EXPIRED_SUMMARY" -> "每週逾期彙整（總務）";
            default -> type;
        };
    }

    // ------------------------------------------------------------------ 寫入

    public void enqueue(String type, String empNo, String name, String email, String subject, String body,
                        String ref) {
        jdbc.sql("""
                INSERT INTO notifications (type, recipient_emp_no, recipient_name, recipient_email, subject, body,
                                           ref, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """).params(type, empNo, name, email, Texts.abbreviate(subject, 200), body, ref,
                Timestamp.from(clock.instant())).update();
    }

    private void toUser(String type, String empNo, String subject, String body, String ref) {
        users.find(empNo).filter(UserAccount::active)
                .ifPresent(u -> enqueue(type, u.empNo(), u.name(), u.email(), subject, body, ref));
    }

    private boolean eventsEnabled() {
        return settings.flag(SettingsService.NOTIFY_EVENTS);
    }

    public static String itemLine(List<Item> items) {
        return items.stream().map(i -> i.name() + " " + i.quantity().toPlainString() + " " + i.unit())
                .collect(Collectors.joining("、"));
    }

    private String permitBlock(Permit p) {
        StringBuilder sb = new StringBuilder();
        sb.append("單號：").append(p.permitNo()).append('\n');
        if (p.isPaper()) {
            sb.append("紙本單號：").append(p.paperSerial()).append("（紙本補登）\n");
        }
        sb.append("申請人：").append(p.applicantName()).append("（").append(p.deptName()).append("）\n");
        sb.append("攜出對象：").append(p.recipientTypeLabel()).append(" ").append(p.recipientName()).append('\n');
        sb.append("貨品：").append(itemLine(p.items())).append('\n');
        sb.append(p.isPaper() ? "出廠日期：" : "預計出廠日期：")
                .append(p.isPaper() ? p.paperExitDate() : p.expectedExitDate()).append('\n');
        return sb.toString();
    }

    private String footer() {
        return "\n※ 本信件由「出廠放行單電子化作業系統」自動寄出，請勿直接回覆。\n";
    }

    private String link(String path) {
        return props.mail().baseUrl().replaceAll("/+$", "") + path;
    }

    public void permitSubmitted(Permit p) {
        if (!eventsEnabled()) {
            return;
        }
        String kind = p.isPaper() ? "紙本補登單" : "出廠放行單";
        toUser("PERMIT_SUBMITTED", p.approverEmpNo(), "【出廠放行單】" + p.permitNo() + " 待您簽核",
                p.approverName() + " 您好：\n\n" + p.applicantName() + " 送出一張" + kind + "，請您簽核。\n\n"
                        + permitBlock(p) + "\n簽核頁面：" + link("/approvals") + "\n" + footer(), p.permitNo());
    }

    public void permitApproved(Permit p) {
        if (!eventsEnabled()) {
            return;
        }
        String body = p.isPaper()
                ? "您補登的紙本放行單已由 " + p.approverName() + " 審核通過並留存。\n\n" + permitBlock(p)
                : "您的出廠放行單已由 " + p.approverName() + " 核准。\n\n" + permitBlock(p)
                + "有效期限：" + Texts.dateTime(p.expiresAt().minusSeconds(1), zone) + " 前出廠，逾期失效。\n"
                + "請列印放行單貼附於貨品上。\n";
        toUser("PERMIT_APPROVED", p.applicantEmpNo(), "【出廠放行單】" + p.permitNo() + " 已核准",
                p.applicantName() + " 您好：\n\n" + body + "\n單據頁面：" + link("/permits/" + p.id()) + "\n" + footer(),
                p.permitNo());
    }

    public void permitReturned(Permit p, String byWhom, String reason) {
        if (!eventsEnabled()) {
            return;
        }
        toUser("PERMIT_RETURNED", p.applicantEmpNo(), "【出廠放行單】" + p.permitNo() + " 被退回",
                p.applicantName() + " 您好：\n\n您的放行單已被" + byWhom + "退回，請修改後重新送審。\n\n退回原因：" + reason
                        + "\n\n" + permitBlock(p) + "\n單據頁面：" + link("/permits/" + p.id()) + "\n" + footer(),
                p.permitNo());
    }

    public void permitExpired(Permit p) {
        if (!eventsEnabled()) {
            return;
        }
        toUser("PERMIT_EXPIRED", p.applicantEmpNo(), "【出廠放行單】" + p.permitNo() + " 已逾期失效",
                p.applicantName() + " 您好：\n\n您的放行單核准後超過有效期限仍未出廠，已自動失效。\n\n" + permitBlock(p)
                        + "核准時間：" + Texts.dateTime(p.approvedAt(), zone) + "\n\n單據頁面："
                        + link("/permits/" + p.id()) + "\n" + footer(), p.permitNo());
    }

    // ------------------------------------------------------------------ 寄送

    private record Pending(long id, String email, String subject, String body, int attempts) {}

    /** 取出待寄通知並寄送；其他主機正在處理的列會被跳過，不會重複寄。 */
    @Transactional
    public int dispatchPending() {
        Instant now = clock.instant();
        List<Pending> batch = jdbc.sql("""
                        SELECT id, recipient_email, subject, body, attempts FROM notifications
                         WHERE status = 'PENDING' AND (next_attempt_at IS NULL OR next_attempt_at <= ?)
                         ORDER BY id LIMIT 10 FOR UPDATE SKIP LOCKED
                        """).param(Timestamp.from(now))
                .query((rs, n) -> new Pending(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5))).list();
        JavaMailSender sender = props.mail().enabled() ? mailSender.getIfAvailable() : null;
        for (Pending p : batch) {
            if (sender == null) {
                finish(p.id(), "SKIPPED", p.attempts(), "系統未啟用寄信功能（MAIL_ENABLED=false 或未設定 SMTP）", null);
                continue;
            }
            if (p.email() == null || p.email().isBlank()) {
                finish(p.id(), "SKIPPED", p.attempts(), "收件人在 ERP 沒有電子郵件", null);
                continue;
            }
            try {
                SimpleMailMessage msg = new SimpleMailMessage();
                msg.setFrom(props.mail().from());
                msg.setTo(p.email());
                msg.setSubject(p.subject());
                msg.setText(p.body());
                sender.send(msg);
                finish(p.id(), "SENT", p.attempts() + 1, null, null);
            } catch (RuntimeException e) {
                int attempts = p.attempts() + 1;
                boolean giveUp = attempts >= MAX_ATTEMPTS;
                log.warn("通知 {} 寄送失敗（第 {} 次{}）：{}", p.id(), attempts,
                        giveUp ? "，不再重試" : "，" + backoff(attempts).toMinutes() + " 分鐘後重試", e.toString());
                finish(p.id(), giveUp ? "FAILED" : "PENDING", attempts,
                        Texts.abbreviate(e.getMessage() == null ? e.toString() : e.getMessage(), 500),
                        giveUp ? null : now.plus(backoff(attempts)));
            }
        }
        return batch.size();
    }

    private void finish(long id, String status, int attempts, String error, Instant nextAttemptAt) {
        jdbc.sql("UPDATE notifications SET status = ?, attempts = ?, error = ?, sent_at = ?, next_attempt_at = ? "
                        + "WHERE id = ?")
                .params(status, attempts, error, "SENT".equals(status) ? Timestamp.from(clock.instant()) : null,
                        nextAttemptAt == null ? null : Timestamp.from(nextAttemptAt), id)
                .update();
    }

    /**
     * 重新寄送：把寄送失敗或當時未寄出（未啟用寄信、沒有電子郵件）的通知放回待寄。
     * 用在郵件伺服器修復、補上收件人電子郵件之後。
     */
    @Transactional
    public boolean retry(long id) {
        // 當時沒有電子郵件的收件人，重寄時改用目前人員資料裡的電子郵件
        return jdbc.sql("""
                UPDATE notifications n
                   SET status = 'PENDING', attempts = 0, error = NULL, next_attempt_at = NULL,
                       recipient_email = COALESCE(NULLIF(n.recipient_email, ''),
                                                  (SELECT u.email FROM users u WHERE u.emp_no = n.recipient_emp_no))
                 WHERE n.id = ? AND n.status IN ('FAILED', 'SKIPPED')
                """).param(id).update() == 1;
    }

    // ------------------------------------------------------------------ 查詢

    public PageResult<NotificationView> list(String status, String type, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (type != null && !type.isBlank()) {
            where.append(" AND type = ?");
            args.add(type);
        }
        long total = jdbc.sql("SELECT count(*) FROM notifications" + where).params(args).query(Long.class).single();
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) (page - 1) * size);
        List<NotificationView> items = jdbc.sql("""
                        SELECT id, type, recipient_emp_no, recipient_name, recipient_email, subject, body, status,
                               attempts, error, ref, created_at, sent_at
                          FROM notifications""" + where + " ORDER BY id DESC LIMIT ? OFFSET ?")
                .params(pageArgs)
                .query((rs, n) -> new NotificationView(rs.getLong(1), rs.getString(2), typeLabel(rs.getString(2)),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getString(8), rs.getInt(9), rs.getString(10), rs.getString(11),
                        rs.getTimestamp(12).toInstant(),
                        rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant())).list();
        return new PageResult<>(items, total, page, size);
    }
}
