package tw.gatepass.user;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private static final String SELECT = """
            SELECT u.emp_no, u.name, u.email, u.dept_code, d.name AS dept_name, u.title, u.manager_level,
                   u.active, u.can_paper_backfill, u.last_login_at,
                   COALESCE((SELECT array_agg(r.role ORDER BY r.role) FROM user_roles r WHERE r.emp_no = u.emp_no),
                            '{}') AS roles
              FROM users u
              LEFT JOIN departments d ON d.code = u.dept_code
            """;

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static UserAccount map(ResultSet rs, int n) throws SQLException {
        Set<String> roles = new LinkedHashSet<>();
        Array arr = rs.getArray("roles");
        if (arr != null) {
            for (String r : (String[]) arr.getArray()) {
                roles.add(r);
            }
        }
        Timestamp last = rs.getTimestamp("last_login_at");
        return new UserAccount(rs.getString("emp_no"), rs.getString("name"), rs.getString("email"),
                rs.getString("dept_code"), rs.getString("dept_name"), rs.getString("title"),
                rs.getInt("manager_level"), rs.getBoolean("active"), rs.getBoolean("can_paper_backfill"),
                last == null ? null : last.toInstant(), Set.copyOf(roles));
    }

    public Optional<UserAccount> find(String empNo) {
        return jdbc.sql(SELECT + " WHERE u.emp_no = ?").param(empNo).query(UserRepository::map).optional();
    }

    public List<UserAccount> search(String keyword) {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        return jdbc.sql(SELECT + """
                         WHERE (:kw = '' OR lower(u.emp_no) LIKE :like OR lower(u.name) LIKE :like
                                OR lower(COALESCE(d.name, '')) LIKE :like)
                         ORDER BY u.active DESC, u.dept_code, u.manager_level DESC, u.emp_no
                        """)
                .param("kw", kw).param("like", "%" + kw + "%")
                .query(UserRepository::map).list();
    }

    /** 某單位可被指定為核准人的主管（一級或二級、在職）。 */
    public List<UserAccount> managersOf(String deptCode) {
        return jdbc.sql(SELECT + """
                         WHERE u.dept_code = ? AND u.active AND u.manager_level IN (1, 2)
                         ORDER BY u.manager_level DESC, u.emp_no
                        """)
                .param(deptCode).query(UserRepository::map).list();
    }

    public List<UserAccount> withRole(String role) {
        return jdbc.sql(SELECT + " WHERE u.active AND EXISTS (SELECT 1 FROM user_roles r "
                        + "WHERE r.emp_no = u.emp_no AND r.role = ?) ORDER BY u.emp_no")
                .param(role).query(UserRepository::map).list();
    }

    public record Department(String code, String name, boolean active) {}

    public List<Department> departments() {
        return jdbc.sql("SELECT code, name, active FROM departments WHERE active ORDER BY code")
                .query((rs, n) -> new Department(rs.getString(1), rs.getString(2), rs.getBoolean(3))).list();
    }

    public Optional<Department> department(String code) {
        return jdbc.sql("SELECT code, name, active FROM departments WHERE code = ?").param(code)
                .query((rs, n) -> new Department(rs.getString(1), rs.getString(2), rs.getBoolean(3))).optional();
    }

    // ---------- ERP 同步 ----------

    public void upsertDepartment(String code, String name, boolean active) {
        jdbc.sql("""
                INSERT INTO departments (code, name, active, synced_at) VALUES (?, ?, ?, now())
                ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, active = EXCLUDED.active, synced_at = now()
                """).params(code, name, active).update();
    }

    public void upsertUser(String empNo, String name, String email, String deptCode, String title,
                           int managerLevel, boolean active) {
        jdbc.sql("""
                INSERT INTO users (emp_no, name, email, dept_code, title, manager_level, active, synced_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, now())
                ON CONFLICT (emp_no) DO UPDATE
                   SET name = EXCLUDED.name, email = EXCLUDED.email, dept_code = EXCLUDED.dept_code,
                       title = EXCLUDED.title, manager_level = EXCLUDED.manager_level,
                       active = EXCLUDED.active, synced_at = now()
                """).params(empNo, name, email, deptCode, title, managerLevel, active).update();
    }

    /** ERP 名單中已不存在的人員一律停用（不刪除，保留歷史單據的關聯）。 */
    public int deactivateMissing(Collection<String> presentEmpNos) {
        if (presentEmpNos.isEmpty()) {
            return 0;
        }
        return jdbc.sql("UPDATE users SET active = false, synced_at = now() "
                        + "WHERE active AND emp_no NOT IN (:ids)")
                .param("ids", presentEmpNos).update();
    }

    public void touchLogin(String empNo, Instant at) {
        jdbc.sql("UPDATE users SET last_login_at = ? WHERE emp_no = ?").params(Timestamp.from(at), empNo).update();
    }

    // ---------- 應用層授權 ----------

    public void replaceRoles(String empNo, Set<String> roles, String grantedBy) {
        jdbc.sql("DELETE FROM user_roles WHERE emp_no = ?").param(empNo).update();
        for (String role : roles) {
            jdbc.sql("INSERT INTO user_roles (emp_no, role, granted_by) VALUES (?, ?, ?)")
                    .params(empNo, role, grantedBy).update();
        }
    }

    public void addRole(String empNo, String role, String grantedBy) {
        jdbc.sql("INSERT INTO user_roles (emp_no, role, granted_by) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(empNo, role, grantedBy).update();
    }

    public void setPaperGrant(String empNo, boolean granted) {
        jdbc.sql("UPDATE users SET can_paper_backfill = ? WHERE emp_no = ?").params(granted, empNo).update();
    }

    public int countActiveAdmins() {
        return jdbc.sql("SELECT count(*) FROM user_roles r JOIN users u ON u.emp_no = r.emp_no "
                + "WHERE r.role = 'ADMIN' AND u.active").query(Integer.class).single();
    }

    public long count() {
        return jdbc.sql("SELECT count(*) FROM users").query(Long.class).single();
    }
}
