package tw.gatepass.permit;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 草稿（FR-01）。內容以 JSON 保存，允許尚未填完；送審時才做完整檢核並配號。 */
@Repository
public class DraftRepository {

    public record Draft(long id, String ownerEmpNo, String title, boolean template, String payloadJson,
                        Instant createdAt, Instant updatedAt) {}

    private final JdbcClient jdbc;

    public DraftRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static final String SELECT =
            "SELECT id, owner_emp_no, title, is_template, payload::text, created_at, updated_at FROM drafts ";

    private static Draft map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Draft(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getString(5),
                rs.getTimestamp(6).toInstant(), rs.getTimestamp(7).toInstant());
    }

    public List<Draft> listOf(String ownerEmpNo) {
        return jdbc.sql(SELECT + "WHERE owner_emp_no = ? ORDER BY is_template DESC, updated_at DESC")
                .param(ownerEmpNo).query(DraftRepository::map).list();
    }

    public Optional<Draft> find(long id, String ownerEmpNo) {
        return jdbc.sql(SELECT + "WHERE id = ? AND owner_emp_no = ?").params(id, ownerEmpNo)
                .query(DraftRepository::map).optional();
    }

    public long countOf(String ownerEmpNo) {
        return jdbc.sql("SELECT count(*) FROM drafts WHERE owner_emp_no = ?").param(ownerEmpNo)
                .query(Long.class).single();
    }

    public long insert(String ownerEmpNo, String title, boolean template, String payloadJson, Instant at) {
        return jdbc.sql("""
                        INSERT INTO drafts (owner_emp_no, title, is_template, payload, created_at, updated_at)
                        VALUES (?, ?, ?, ?::jsonb, ?, ?) RETURNING id
                        """).params(ownerEmpNo, title, template, payloadJson, Timestamp.from(at), Timestamp.from(at))
                .query(Long.class).single();
    }

    public boolean update(long id, String ownerEmpNo, String title, boolean template, String payloadJson,
                          Instant at) {
        return jdbc.sql("""
                UPDATE drafts SET title = ?, is_template = ?, payload = ?::jsonb, updated_at = ?
                 WHERE id = ? AND owner_emp_no = ?
                """).params(title, template, payloadJson, Timestamp.from(at), id, ownerEmpNo).update() == 1;
    }

    public boolean delete(long id, String ownerEmpNo) {
        return jdbc.sql("DELETE FROM drafts WHERE id = ? AND owner_emp_no = ?").params(id, ownerEmpNo).update() == 1;
    }

    /** 由草稿送出申請後：一次性草稿刪除，常用範本保留供下次再用。 */
    public void consume(long id, String ownerEmpNo) {
        jdbc.sql("DELETE FROM drafts WHERE id = ? AND owner_emp_no = ? AND NOT is_template")
                .params(id, ownerEmpNo).update();
    }
}
