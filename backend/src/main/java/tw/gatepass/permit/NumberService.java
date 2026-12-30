package tw.gatepass.permit;

import java.sql.Date;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 單號產生（FR-02）：字首 + 西元年月日 + 當日流水號，例如 ER202612290001。
 *
 * <p>配號與放行單新增在同一個資料庫交易內：
 * <ul>
 *   <li>唯一：計數列在交易期間被鎖定，同時送出的申請會依序取得不同號碼；permit_no 另有唯一索引。</li>
 *   <li>不跳號：交易失敗時計數一併回復，號碼不會被空耗。</li>
 * </ul>
 */
@Service
public class NumberService {

    private final JdbcClient jdbc;

    public NumberService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(String prefix, LocalDate date, int digits) {
        int seq = jdbc.sql("""
                        INSERT INTO permit_sequences (prefix, seq_date, last_value) VALUES (?, ?, 1)
                        ON CONFLICT (prefix, seq_date) DO UPDATE SET last_value = permit_sequences.last_value + 1
                        RETURNING last_value
                        """).params(prefix, Date.valueOf(date)).query(Integer.class).single();
        return prefix + date.format(DateTimeFormatter.BASIC_ISO_DATE) + String.format("%0" + digits + "d", seq);
    }
}
