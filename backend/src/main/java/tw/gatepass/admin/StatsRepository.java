package tw.gatepass.admin;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 總務統計（FR-05「依日期進行單據數量統計，以便總務單位安排相關人力」）。 */
@Repository
public class StatsRepository {

    public record Cards(long appliedToday, long pendingApproval, long awaitingExit, long exitedToday,
                        long expiredInRange, long expectedToday, long expectedTomorrow) {}

    public record Daily(LocalDate date, long applied, long approved, long exited, long expired, long expected) {}

    public record DeptRow(String deptName, long total, long pending, long approved, long exited, long returned,
                          long cancelled, long expired) {}

    private final JdbcClient jdbc;

    public StatsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 實際上已失效：排程已轉為失效，或已核准但超過有效期限（排程尚未處理）。
     * 寫成 status IN (...) 加上時間條件，才能使用 (status, expires_at) 索引。
     */
    private static final String EXPIRED_COND =
            "p.status IN ('EXPIRED', 'APPROVED') AND (p.status = 'EXPIRED' OR p.expires_at <= ?)";

    private static Timestamp startOf(LocalDate d, ZoneId zone) {
        return Timestamp.from(d.atStartOfDay(zone).toInstant());
    }

    /**
     * 統計卡片。日期條件一律用「業務時區當日 00:00 到隔日 00:00」的時間區間比對，
     * 讓每個數字都走索引，不掃描整張表。
     */
    public Cards cards(LocalDate today, LocalDate from, LocalDate to, String zoneId, Instant now) {
        ZoneId zone = ZoneId.of(zoneId);
        Timestamp ts = Timestamp.from(now);
        Date day = Date.valueOf(today);
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM permits p WHERE p.apply_date = ?),
                               (SELECT count(*) FROM permits p WHERE p.status = 'PENDING'),
                               (SELECT count(*) FROM permits p
                                 WHERE p.status = 'APPROVED' AND p.source = 'ONLINE' AND p.expires_at > ?),
                               (SELECT count(*) FROM permits p WHERE p.status = 'EXITED' AND p.source = 'ONLINE'
                                   AND p.exited_at >= ? AND p.exited_at < ?)
                             + (SELECT count(*) FROM permits p WHERE p.status = 'EXITED' AND p.source = 'PAPER'
                                   AND p.paper_exit_date = ?),
                               (SELECT count(*) FROM permits p WHERE %s AND p.expires_at >= ? AND p.expires_at < ?),
                               (SELECT count(*) FROM permits p WHERE p.source = 'ONLINE' AND p.expected_exit_date = ?
                                   AND (p.status = 'PENDING' OR (p.status = 'APPROVED' AND p.expires_at > ?))),
                               (SELECT count(*) FROM permits p WHERE p.source = 'ONLINE' AND p.expected_exit_date = ?
                                   AND (p.status = 'PENDING' OR (p.status = 'APPROVED' AND p.expires_at > ?)))
                        """.formatted(EXPIRED_COND))
                .params(day, ts, startOf(today, zone), startOf(today.plusDays(1), zone), day,
                        ts, startOf(from, zone), startOf(to.plusDays(1), zone),
                        day, ts, Date.valueOf(today.plusDays(1)), ts)
                .query((rs, n) -> new Cards(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                        rs.getLong(5), rs.getLong(6), rs.getLong(7))).single();
    }

    /** 每日統計：每個指標各用一次區間查詢彙總，再依日期合併（期間內沒有資料的日期補 0）。 */
    public List<Daily> daily(LocalDate from, LocalDate to, String zoneId, Instant now) {
        ZoneId zone = ZoneId.of(zoneId);
        Date f = Date.valueOf(from);
        Date t = Date.valueOf(to);
        Timestamp fromTs = startOf(from, zone);
        Timestamp toTs = startOf(to.plusDays(1), zone);
        return jdbc.sql("""
                        WITH days AS (SELECT generate_series(?::date, ?::date, interval '1 day')::date AS d),
                        applied AS (
                            SELECT p.apply_date AS d, count(*) AS n FROM permits p
                             WHERE p.apply_date BETWEEN ? AND ? GROUP BY 1),
                        approved AS (
                            SELECT (p.approved_at AT TIME ZONE ?)::date AS d, count(*) AS n FROM permits p
                             WHERE p.source = 'ONLINE' AND p.approved_at >= ? AND p.approved_at < ? GROUP BY 1),
                        exited AS (
                            SELECT x.d, sum(x.n) AS n FROM (
                                SELECT (p.exited_at AT TIME ZONE ?)::date AS d, count(*) AS n FROM permits p
                                 WHERE p.status = 'EXITED' AND p.source = 'ONLINE'
                                   AND p.exited_at >= ? AND p.exited_at < ? GROUP BY 1
                                UNION ALL
                                SELECT p.paper_exit_date, count(*) FROM permits p
                                 WHERE p.status = 'EXITED' AND p.source = 'PAPER'
                                   AND p.paper_exit_date BETWEEN ? AND ? GROUP BY 1) x GROUP BY x.d),
                        expired AS (
                            SELECT (p.expires_at AT TIME ZONE ?)::date AS d, count(*) AS n FROM permits p
                             WHERE %s AND p.expires_at >= ? AND p.expires_at < ? GROUP BY 1),
                        expected AS (
                            SELECT p.expected_exit_date AS d, count(*) AS n FROM permits p
                             WHERE p.source = 'ONLINE' AND p.expected_exit_date BETWEEN ? AND ?
                               AND p.status IN ('PENDING', 'APPROVED', 'EXITED') GROUP BY 1)
                        SELECT days.d, COALESCE(applied.n, 0), COALESCE(approved.n, 0), COALESCE(exited.n, 0),
                               COALESCE(expired.n, 0), COALESCE(expected.n, 0)
                          FROM days
                          LEFT JOIN applied ON applied.d = days.d
                          LEFT JOIN approved ON approved.d = days.d
                          LEFT JOIN exited ON exited.d = days.d
                          LEFT JOIN expired ON expired.d = days.d
                          LEFT JOIN expected ON expected.d = days.d
                         ORDER BY days.d
                        """.formatted(EXPIRED_COND))
                .params(f, t,
                        f, t,
                        zoneId, fromTs, toTs,
                        zoneId, fromTs, toTs, f, t,
                        zoneId, Timestamp.from(now), fromTs, toTs,
                        f, t)
                .query((rs, n) -> new Daily(rs.getDate(1).toLocalDate(), rs.getLong(2), rs.getLong(3),
                        rs.getLong(4), rs.getLong(5), rs.getLong(6))).list();
    }

    public List<DeptRow> byDepartment(LocalDate from, LocalDate to, Instant now) {
        return jdbc.sql("""
                        SELECT t.dept_name, count(*),
                               count(*) FILTER (WHERE t.st = 'PENDING'), count(*) FILTER (WHERE t.st = 'APPROVED'),
                               count(*) FILTER (WHERE t.st = 'EXITED'), count(*) FILTER (WHERE t.st = 'RETURNED'),
                               count(*) FILTER (WHERE t.st = 'CANCELLED'), count(*) FILTER (WHERE t.st = 'EXPIRED')
                          FROM (SELECT p.dept_name,
                                       CASE WHEN p.status = 'APPROVED' AND p.expires_at <= ? THEN 'EXPIRED'
                                            ELSE p.status END AS st
                                  FROM permits p WHERE p.apply_date BETWEEN ? AND ?) t
                         GROUP BY t.dept_name ORDER BY count(*) DESC, t.dept_name
                        """).params(Timestamp.from(now), Date.valueOf(from), Date.valueOf(to))
                .query((rs, n) -> new DeptRow(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                        rs.getLong(5), rs.getLong(6), rs.getLong(7), rs.getLong(8))).list();
    }
}
