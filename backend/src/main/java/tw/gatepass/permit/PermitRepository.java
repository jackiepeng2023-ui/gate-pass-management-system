package tw.gatepass.permit;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tw.gatepass.common.PageResult;
import tw.gatepass.permit.PermitDtos.AttachmentInfo;
import tw.gatepass.permit.PermitDtos.Item;
import tw.gatepass.permit.PermitDtos.ItemInput;
import tw.gatepass.permit.PermitDtos.Permit;
import tw.gatepass.permit.PermitDtos.Summary;

/**
 * 放行單資料存取。所有時間比較都使用呼叫端傳入的「現在時間」（應用程式時鐘），
 * 不使用資料庫的 now()，確保單一時間來源。
 */
@Repository
public class PermitRepository {

    /** 已核准但超過有效期限者，在排程把狀態寫回之前，查詢時就視為逾期失效。 */
    private static final String EFFECTIVE_STATUS =
            "CASE WHEN p.status = 'APPROVED' AND p.expires_at <= ? THEN 'EXPIRED' ELSE p.status END";

    private final JdbcClient jdbc;

    public PermitRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static LocalDate date(ResultSet rs, String col) throws SQLException {
        Date d = rs.getDate(col);
        return d == null ? null : d.toLocalDate();
    }

    static BigDecimal plain(BigDecimal q) {
        BigDecimal s = q.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    // ------------------------------------------------------------------ 單筆

    private Permit mapPermit(ResultSet rs, Instant now) throws SQLException {
        long id = rs.getLong("id");
        PermitStatus status = PermitStatus.valueOf(rs.getString("status"));
        Instant expiresAt = ts(rs, "expires_at");
        if (status == PermitStatus.APPROVED && expiresAt != null && !expiresAt.isAfter(now)) {
            status = PermitStatus.EXPIRED;
        }
        return new Permit(id, rs.getString("permit_no"), rs.getString("source"), status,
                rs.getString("applicant_emp_no"), rs.getString("applicant_name"),
                rs.getString("dept_code"), rs.getString("dept_name"),
                date(rs, "apply_date"), date(rs, "expected_exit_date"),
                rs.getString("recipient_type"), rs.getString("recipient_name"), rs.getString("recipient_phone"),
                rs.getString("purpose"), rs.getString("remark"),
                rs.getString("approver_emp_no"), rs.getString("approver_name"), rs.getInt("approver_level"),
                rs.getInt("revision"),
                ts(rs, "submitted_at"), ts(rs, "approved_at"), expiresAt, ts(rs, "exited_at"),
                rs.getString("exited_by_emp_no"), rs.getString("exited_by_name"),
                ts(rs, "returned_at"), rs.getString("returned_by_role"), rs.getString("return_reason"),
                ts(rs, "cancelled_at"), rs.getString("cancel_reason"),
                rs.getString("paper_serial"), date(rs, "paper_exit_date"), rs.getString("late_reason"),
                rs.getInt("version"), List.of());
    }

    /**
     * 貨品明細在主查詢結束、連線歸還之後才另外讀取。
     * 不可在資料列對應函式裡再發查詢：那會讓一個請求同時佔用兩條連線，尖峰時把連線池耗盡。
     */
    private Optional<Permit> withItems(Optional<Permit> p) {
        return p.map(x -> x.withItems(items(x.id())));
    }

    public List<Item> items(long permitId) {
        return jdbc.sql("SELECT line_no, name, spec, quantity, unit, remark FROM permit_items "
                        + "WHERE permit_id = ? ORDER BY line_no").param(permitId)
                .query((rs, n) -> new Item(rs.getInt(1), rs.getString(2), rs.getString(3),
                        plain(rs.getBigDecimal(4)), rs.getString(5), rs.getString(6))).list();
    }

    public Optional<Permit> find(long id, Instant now) {
        return withItems(jdbc.sql("SELECT * FROM permits WHERE id = ?").param(id)
                .query((rs, n) -> mapPermit(rs, now)).optional());
    }

    /** 鎖定該筆單據直到交易結束：同一張單的簽核、放行、撤回等動作因此逐一執行，不會互相覆蓋。 */
    public Optional<Permit> lock(long id, Instant now) {
        return withItems(jdbc.sql("SELECT * FROM permits WHERE id = ? FOR UPDATE").param(id)
                .query((rs, n) -> mapPermit(rs, now)).optional());
    }

    /** 以系統單號或紙本單號查詢（警衛掃碼／輸入單號，FR-04）。 */
    public Optional<Permit> findByNumber(String number, Instant now) {
        return withItems(jdbc.sql("""
                        SELECT * FROM permits
                         WHERE permit_no = ? OR (source = 'PAPER' AND status <> 'CANCELLED' AND upper(paper_serial) = ?)
                         ORDER BY (permit_no = ?) DESC LIMIT 1
                        """).params(number, number, number)
                .query((rs, n) -> mapPermit(rs, now)).optional());
    }

    // ------------------------------------------------------------------ 新增與明細

    public record NewPermit(String permitNo, String source, String applicantEmpNo, String applicantName,
                            String deptCode, String deptName, LocalDate applyDate, LocalDate expectedExitDate,
                            String recipientType, String recipientName, String recipientPhone, String purpose,
                            String remark, String approverEmpNo, String approverName, int approverLevel,
                            Instant submittedAt, String paperSerial, LocalDate paperExitDate, String lateReason,
                            String searchText) {}

    public long insert(NewPermit p) {
        return jdbc.sql("""
                        INSERT INTO permits (permit_no, source, status, applicant_emp_no, applicant_name, dept_code,
                                             dept_name, apply_date, expected_exit_date, recipient_type,
                                             recipient_name, recipient_phone, purpose, remark, approver_emp_no,
                                             approver_name, approver_level, submitted_at, paper_serial,
                                             paper_exit_date, late_reason, search_text, created_at, updated_at)
                        VALUES (?, ?, 'PENDING', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        RETURNING id
                        """)
                .params(p.permitNo(), p.source(), p.applicantEmpNo(), p.applicantName(), p.deptCode(), p.deptName(),
                        Date.valueOf(p.applyDate()), Date.valueOf(p.expectedExitDate()), p.recipientType(),
                        p.recipientName(), p.recipientPhone(), p.purpose(), p.remark(), p.approverEmpNo(),
                        p.approverName(), p.approverLevel(), Timestamp.from(p.submittedAt()), p.paperSerial(),
                        p.paperExitDate() == null ? null : Date.valueOf(p.paperExitDate()), p.lateReason(),
                        p.searchText(), Timestamp.from(p.submittedAt()), Timestamp.from(p.submittedAt()))
                .query(Long.class).single();
    }

    public void replaceItems(long permitId, List<ItemInput> items) {
        jdbc.sql("DELETE FROM permit_items WHERE permit_id = ?").param(permitId).update();
        int line = 1;
        for (ItemInput it : items) {
            jdbc.sql("INSERT INTO permit_items (permit_id, line_no, name, spec, quantity, unit, remark) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                    .params(permitId, line++, it.name().trim(), blank(it.spec()), it.quantity(), it.unit().trim(),
                            blank(it.remark())).update();
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ------------------------------------------------------------------ 狀態異動（呼叫前必須已 lock）

    public void markApproved(long id, Instant at, Instant expiresAt) {
        jdbc.sql("""
                UPDATE permits SET status = 'APPROVED', approved_at = ?, expires_at = ?, returned_at = NULL,
                       returned_by_role = NULL, return_reason = NULL, version = version + 1, updated_at = ?
                 WHERE id = ?
                """).params(Timestamp.from(at), Timestamp.from(expiresAt), Timestamp.from(at), id).update();
    }

    /** 紙本補登經主管審核後直接留存為已出廠，出廠時間取紙本上的出廠日期。 */
    public void markPaperArchived(long id, Instant at, Instant exitedAt) {
        jdbc.sql("""
                UPDATE permits SET status = 'EXITED', approved_at = ?, exited_at = ?, returned_at = NULL,
                       returned_by_role = NULL, return_reason = NULL, version = version + 1, updated_at = ?
                 WHERE id = ?
                """).params(Timestamp.from(at), Timestamp.from(exitedAt), Timestamp.from(at), id).update();
    }

    public void markReturned(long id, Instant at, String byRole, String reason) {
        jdbc.sql("""
                UPDATE permits SET status = 'RETURNED', returned_at = ?, returned_by_role = ?, return_reason = ?,
                       approved_at = NULL, expires_at = NULL, version = version + 1, updated_at = ?
                 WHERE id = ?
                """).params(Timestamp.from(at), byRole, reason, Timestamp.from(at), id).update();
    }

    /**
     * 確認出廠。WHERE 條件再次限定「已核准且未逾期」，即使程式流程有漏洞，
     * 資料庫層也不可能讓同一張單出廠兩次（非功能需求：防止重複放行）。
     */
    public boolean markExited(long id, Instant at, String guardEmpNo, String guardName) {
        return jdbc.sql("""
                UPDATE permits SET status = 'EXITED', exited_at = ?, exited_by_emp_no = ?, exited_by_name = ?,
                       version = version + 1, updated_at = ?
                 WHERE id = ? AND status = 'APPROVED' AND expires_at > ?
                """).params(Timestamp.from(at), guardEmpNo, guardName, Timestamp.from(at), id, Timestamp.from(at))
                .update() == 1;
    }

    public void markCancelled(long id, Instant at, String reason) {
        jdbc.sql("""
                UPDATE permits SET status = 'CANCELLED', cancelled_at = ?, cancel_reason = ?,
                       version = version + 1, updated_at = ?
                 WHERE id = ?
                """).params(Timestamp.from(at), reason, Timestamp.from(at), id).update();
    }

    public void markExpired(long id, Instant at) {
        jdbc.sql("UPDATE permits SET status = 'EXPIRED', version = version + 1, updated_at = ? WHERE id = ?")
                .params(Timestamp.from(at), id).update();
    }

    public void reassign(long id, Instant at, String approverEmpNo, String approverName, int approverLevel) {
        jdbc.sql("""
                UPDATE permits SET approver_emp_no = ?, approver_name = ?, approver_level = ?,
                       version = version + 1, updated_at = ?
                 WHERE id = ?
                """).params(approverEmpNo, approverName, approverLevel, Timestamp.from(at), id).update();
    }

    public record Resubmit(LocalDate expectedExitDate, String recipientType, String recipientName,
                           String recipientPhone, String purpose, String remark, String approverEmpNo,
                           String approverName, int approverLevel, Instant at, String deptCode, String deptName,
                           String paperSerial, LocalDate paperExitDate, String lateReason, String searchText) {}

    public void resubmit(long id, Resubmit r) {
        jdbc.sql("""
                UPDATE permits SET status = 'PENDING', expected_exit_date = ?, recipient_type = ?, recipient_name = ?,
                       recipient_phone = ?, purpose = ?, remark = ?, approver_emp_no = ?, approver_name = ?,
                       approver_level = ?, submitted_at = ?, approved_at = NULL, expires_at = NULL,
                       returned_at = NULL, returned_by_role = NULL, return_reason = NULL,
                       dept_code = ?, dept_name = ?, paper_serial = ?, paper_exit_date = ?, late_reason = ?,
                       search_text = ?, revision = revision + 1, version = version + 1, updated_at = ?
                 WHERE id = ?
                """).params(Date.valueOf(r.expectedExitDate()), r.recipientType(), r.recipientName(),
                r.recipientPhone(), r.purpose(), r.remark(), r.approverEmpNo(), r.approverName(), r.approverLevel(),
                Timestamp.from(r.at()), r.deptCode(), r.deptName(), r.paperSerial(),
                r.paperExitDate() == null ? null : Date.valueOf(r.paperExitDate()), r.lateReason(), r.searchText(),
                Timestamp.from(r.at()), id).update();
    }

    /** 取出已到期仍為「已核准」的單據並鎖定；其他主機正在處理的列會被跳過。 */
    public List<Long> lockDueForExpiry(Instant now, int limit) {
        return jdbc.sql("SELECT id FROM permits WHERE status = 'APPROVED' AND expires_at <= ? "
                        + "ORDER BY expires_at LIMIT ? FOR UPDATE SKIP LOCKED")
                .params(Timestamp.from(now), limit).query(Long.class).list();
    }

    public boolean paperSerialInUse(String paperSerial, Long excludeId) {
        return jdbc.sql("SELECT count(*) FROM permits WHERE source = 'PAPER' AND status <> 'CANCELLED' "
                        + "AND upper(paper_serial) = upper(?) AND id <> ?")
                .params(paperSerial, excludeId == null ? -1L : excludeId).query(Long.class).single() > 0;
    }

    // ------------------------------------------------------------------ 查詢清單

    public record Criteria(String scope, String empNo, String deptCode, List<String> statuses, String source,
                           String dateField, LocalDate from, LocalDate to, String keyword, String permitNo,
                           String approverEmpNo, String zone, int page, int size) {}

    private static final String SUMMARY_SELECT = """
            SELECT p.id, p.permit_no, p.source, %s AS status, p.applicant_emp_no, p.applicant_name, p.dept_name,
                   p.apply_date, p.expected_exit_date, p.recipient_type, p.recipient_name, p.approver_emp_no,
                   p.approver_name, p.submitted_at, p.approved_at, p.expires_at, p.exited_at, p.exited_by_name,
                   p.returned_by_role, p.return_reason, p.paper_serial, p.paper_exit_date, p.version,
                   i.item_names, i.item_count,
                   (SELECT string_agg(trim_scale(s.q)::text || ' ' || s.unit, '、' ORDER BY s.unit)
                      FROM (SELECT unit, sum(quantity) AS q FROM permit_items
                             WHERE permit_id = p.id GROUP BY unit) s) AS qty_summary
              FROM permits p
              LEFT JOIN LATERAL (SELECT string_agg(x.name, '、' ORDER BY x.line_no) AS item_names,
                                        count(*) AS item_count
                                   FROM permit_items x WHERE x.permit_id = p.id) i ON true
            """.formatted(EFFECTIVE_STATUS);

    private static Summary mapSummary(ResultSet rs, int n) throws SQLException {
        PermitStatus status = PermitStatus.valueOf(rs.getString("status"));
        String type = rs.getString("recipient_type");
        return new Summary(rs.getLong("id"), rs.getString("permit_no"), rs.getString("source"), status,
                status.label(), rs.getString("applicant_emp_no"), rs.getString("applicant_name"),
                rs.getString("dept_name"), date(rs, "apply_date"), date(rs, "expected_exit_date"), type,
                PermitDtos.RECIPIENT_TYPES.getOrDefault(type, type), rs.getString("recipient_name"),
                rs.getString("approver_emp_no"), rs.getString("approver_name"), ts(rs, "submitted_at"),
                ts(rs, "approved_at"), ts(rs, "expires_at"), ts(rs, "exited_at"), rs.getString("exited_by_name"),
                rs.getString("returned_by_role"), rs.getString("return_reason"), rs.getString("paper_serial"),
                date(rs, "paper_exit_date"), rs.getString("item_names"), rs.getString("qty_summary"),
                rs.getInt("item_count"), rs.getInt("version"));
    }

    private void where(Criteria c, Instant now, StringBuilder sql, List<Object> args) {
        sql.append(" WHERE 1 = 1");
        switch (c.scope()) {
            case "MINE" -> {
                sql.append(" AND p.applicant_emp_no = ?");
                args.add(c.empNo());
            }
            case "DEPT" -> {
                sql.append(" AND p.dept_code = ?");
                args.add(c.deptCode());
            }
            case "APPROVER" -> {
                sql.append(" AND p.approver_emp_no = ?");
                args.add(c.empNo());
            }
            case "ALL" -> { }
            default -> throw new IllegalArgumentException("unknown scope " + c.scope());
        }
        if (c.statuses() != null && !c.statuses().isEmpty()) {
            // 「逾期失效」是即時判斷的狀態（已核准但超過有效期限）。這裡展開成可以使用索引的條件，
            // 不對整張表逐筆計算狀態。
            List<String> parts = new ArrayList<>();
            for (String st : c.statuses()) {
                switch (st) {
                    case "APPROVED" -> {
                        parts.add("(p.status = 'APPROVED' AND p.expires_at > ?)");
                        args.add(Timestamp.from(now));
                    }
                    case "EXPIRED" -> {
                        parts.add("(p.status = 'EXPIRED' OR (p.status = 'APPROVED' AND p.expires_at <= ?))");
                        args.add(Timestamp.from(now));
                    }
                    default -> {
                        parts.add("p.status = ?");
                        args.add(st);
                    }
                }
            }
            sql.append(" AND (").append(String.join(" OR ", parts)).append(")");
        }
        if (c.source() != null && !c.source().isBlank()) {
            sql.append(" AND p.source = ?");
            args.add(c.source());
        }
        if (c.from() != null || c.to() != null) {
            String field = c.dateField() == null ? "APPLY" : c.dateField();
            LocalDate from = c.from() == null ? LocalDate.of(1970, 1, 1) : c.from();
            LocalDate to = c.to() == null ? LocalDate.of(9999, 12, 30) : c.to();
            // 時間欄位以「業務時區當日 00:00 到隔日 00:00」的區間比對，才能使用索引
            ZoneId zone = ZoneId.of(c.zone());
            Timestamp fromTs = Timestamp.from(from.atStartOfDay(zone).toInstant());
            Timestamp toTs = Timestamp.from(to.plusDays(1).atStartOfDay(zone).toInstant());
            switch (field) {
                case "EXPECTED" -> {
                    sql.append(" AND p.expected_exit_date BETWEEN ? AND ?");
                    args.add(Date.valueOf(from));
                    args.add(Date.valueOf(to));
                }
                case "EXIT" -> {
                    // 線上單看警衛確認出廠的時間；紙本補登看紙本上的出廠日期
                    sql.append(" AND ((p.source = 'ONLINE' AND p.exited_at >= ? AND p.exited_at < ?)"
                            + " OR (p.source = 'PAPER' AND p.paper_exit_date BETWEEN ? AND ?))");
                    args.add(fromTs);
                    args.add(toTs);
                    args.add(Date.valueOf(from));
                    args.add(Date.valueOf(to));
                }
                case "EXPIRE" -> {
                    sql.append(" AND p.expires_at >= ? AND p.expires_at < ?");
                    args.add(fromTs);
                    args.add(toTs);
                }
                default -> {
                    sql.append(" AND p.apply_date BETWEEN ? AND ?");
                    args.add(Date.valueOf(from));
                    args.add(Date.valueOf(to));
                }
            }
        }
        if (c.keyword() != null && !c.keyword().isBlank()) {
            sql.append(" AND p.search_text LIKE ? ESCAPE '\\'");
            args.add("%" + escapeLike(c.keyword().trim().toLowerCase()) + "%");
        }
        if (c.permitNo() != null && !c.permitNo().isBlank()) {
            sql.append(" AND (upper(p.permit_no) LIKE ? ESCAPE '\\' OR upper(COALESCE(p.paper_serial, '')) LIKE ? ESCAPE '\\')");
            String like = "%" + escapeLike(c.permitNo().trim().toUpperCase()) + "%";
            args.add(like);
            args.add(like);
        }
        if (c.approverEmpNo() != null && !c.approverEmpNo().isBlank()) {
            sql.append(" AND p.approver_emp_no = ?");
            args.add(c.approverEmpNo());
        }
    }

    /** 使用者輸入的 %、_ 只當一般文字比對，不作為萬用字元。 */
    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public PageResult<Summary> search(Criteria c, Instant now) {
        StringBuilder where = new StringBuilder();
        List<Object> whereArgs = new ArrayList<>();
        where(c, now, where, whereArgs);

        long total = jdbc.sql("SELECT count(*) FROM permits p" + where).params(whereArgs).query(Long.class).single();

        // 先取出這一頁的單據編號，再只替這 20 筆彙整貨品與數量；
        // 否則翻到很後面的頁數時，被略過的每一筆都會白白計算一次彙整。
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(now));
        args.addAll(whereArgs);
        args.add(c.size());
        args.add((long) (c.page() - 1) * c.size());
        List<Summary> items = jdbc.sql(SUMMARY_SELECT
                        + " JOIN (SELECT p.id FROM permits p" + where
                        + " ORDER BY p.submitted_at DESC, p.id DESC LIMIT ? OFFSET ?) pg ON pg.id = p.id"
                        + " ORDER BY p.submitted_at DESC, p.id DESC")
                .params(args).query(PermitRepository::mapSummary).list();
        return new PageResult<>(items, total, c.page(), c.size());
    }

    /** 依實際狀態統計筆數（經辦工作台卡片、總務統計）。 */
    public Map<String, Long> countByStatus(String scope, String key, Instant now) {
        String cond = switch (scope) {
            case "MINE" -> " WHERE p.applicant_emp_no = ?";
            case "DEPT" -> " WHERE p.dept_code = ?";
            default -> "";
        };
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(now));
        if (!cond.isEmpty()) {
            args.add(key);
        }
        Map<String, Long> out = new LinkedHashMap<>();
        for (PermitStatus s : PermitStatus.values()) {
            out.put(s.name(), 0L);
        }
        jdbc.sql("SELECT " + EFFECTIVE_STATUS + " AS st, count(*) FROM permits p" + cond + " GROUP BY 1")
                .params(args).query(rs -> {
                    out.put(rs.getString(1), rs.getLong(2));
                });
        return out;
    }

    /** 某位經辦最近失效（有效期限落在 since 之後、且已過期）的放行單數量。 */
    public long countRecentlyExpired(String applicantEmpNo, Instant now, Instant since) {
        return jdbc.sql("SELECT count(*) FROM permits WHERE applicant_emp_no = ? AND status IN ('EXPIRED', 'APPROVED') "
                        + "AND expires_at <= ? AND expires_at > ?")
                .params(applicantEmpNo, Timestamp.from(now), Timestamp.from(since)).query(Long.class).single();
    }

    public long countPendingFor(String approverEmpNo) {
        return jdbc.sql("SELECT count(*) FROM permits WHERE approver_emp_no = ? AND status = 'PENDING'")
                .param(approverEmpNo).query(Long.class).single();
    }

    /** 警衛端：已核准、尚未出廠且仍在有效期限內的放行單數量（FR-05）。 */
    public long countAwaitingExit(Instant now) {
        return jdbc.sql("SELECT count(*) FROM permits WHERE status = 'APPROVED' AND source = 'ONLINE' "
                + "AND expires_at > ?").param(Timestamp.from(now)).query(Long.class).single();
    }

    // ------------------------------------------------------------------ 警衛查驗紀錄

    public record Inspection(long id, long permitId, String permitNo, String guardEmpNo, String guardName,
                             String method, String result, String reason, String itemSummary, Instant inspectedAt,
                             String applicantName, String recipientName) {}

    public void insertInspection(long permitId, String permitNo, String guardEmpNo, String guardName, String method,
                                 String result, String reason, String itemSummary, Instant at) {
        jdbc.sql("""
                INSERT INTO gate_inspections (permit_id, permit_no, guard_emp_no, guard_name, method, result, reason,
                                              item_summary, inspected_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(permitId, permitNo, guardEmpNo, guardName, method, result, reason, itemSummary,
                Timestamp.from(at)).update();
    }

    public List<Inspection> recentInspections(int limit) {
        return jdbc.sql("""
                        SELECT g.id, g.permit_id, g.permit_no, g.guard_emp_no, g.guard_name, g.method, g.result,
                               g.reason, g.item_summary, g.inspected_at, p.applicant_name, p.recipient_name
                          FROM gate_inspections g JOIN permits p ON p.id = g.permit_id
                         ORDER BY g.inspected_at DESC, g.id DESC LIMIT ?
                        """).param(limit)
                .query((rs, n) -> new Inspection(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                        rs.getTimestamp(10).toInstant(), rs.getString(11), rs.getString(12))).list();
    }

    // ------------------------------------------------------------------ 附件

    public long insertAttachment(long permitId, String filename, String contentType, byte[] data, String sha256,
                                 String uploadedBy, Instant at) {
        return jdbc.sql("""
                        INSERT INTO attachments (permit_id, filename, content_type, size_bytes, sha256, data,
                                                 uploaded_by, uploaded_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                        """).params(permitId, filename, contentType, data.length, sha256, data, uploadedBy,
                        Timestamp.from(at)).query(Long.class).single();
    }

    public List<AttachmentInfo> attachments(long permitId) {
        return jdbc.sql("SELECT id, filename, content_type, size_bytes, sha256, uploaded_by, uploaded_at "
                        + "FROM attachments WHERE permit_id = ? ORDER BY id").param(permitId)
                .query((rs, n) -> new AttachmentInfo(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5).trim(), rs.getString(6), rs.getTimestamp(7).toInstant())).list();
    }

    public record AttachmentData(long permitId, String filename, String contentType, byte[] data) {}

    public Optional<AttachmentData> attachmentData(long attachmentId) {
        return jdbc.sql("SELECT permit_id, filename, content_type, data FROM attachments WHERE id = ?")
                .param(attachmentId)
                .query((rs, n) -> new AttachmentData(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBytes(4)))
                .optional();
    }

    public void deleteAttachments(long permitId) {
        jdbc.sql("DELETE FROM attachments WHERE permit_id = ?").param(permitId).update();
    }
}
