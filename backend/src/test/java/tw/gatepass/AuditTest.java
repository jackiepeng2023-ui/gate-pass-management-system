package tw.gatepass;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tw.gatepass.audit.AuditService;
import tw.gatepass.support.Api;
import tw.gatepass.support.IntegrationTestBase;

/** 稽核軌跡（FR-09）：每個動作記錄工號、姓名、動作與伺服器時間；紀錄唯讀、竄改可偵測。 */
class AuditTest extends IntegrationTestBase {

    @Autowired
    AuditService audit;

    @Test
    @DisplayName("送出、主管審核、警衛出廠各留一筆：工號、姓名、角色、動作、精確到秒的伺服器時間")
    void everyActionIsRecorded() {
        Api applicant = login("1001");
        Api manager = login("2002");
        Api guard = login("3001");

        Instant t1 = clock.instant();
        Created c = submit(applicant, "稽核測試");
        clock.advance(java.time.Duration.ofSeconds(75));
        Instant t2 = clock.instant();
        manager.post("/api/permits/" + c.id() + "/approve", Map.of("version", c.version()));
        clock.advance(java.time.Duration.ofSeconds(3));
        Instant t3 = clock.instant();
        guard.post("/api/gate/" + c.id() + "/exit", Map.of("method", "SCAN", "checkedLines", List.of(1, 2)));

        JsonNode events = applicant.get("/api/permits/" + c.id()).json().get("events");
        assertThat(events.size()).isEqualTo(3);
        Object[][] expected = {
                {"SUBMITTED", "1001", "王小明", "經辦", t1},
                {"APPROVED", "2002", "李建國", "二級主管", t2},
                {"EXIT_CONFIRMED", "3001", "張志明", "警衛", t3}};
        for (int i = 0; i < 3; i++) {
            JsonNode e = events.get(i);
            assertThat(e.get("action").asString()).isEqualTo(expected[i][0]);
            assertThat(e.get("actorEmpNo").asString()).isEqualTo(expected[i][1]);
            assertThat(e.get("actorName").asString()).isEqualTo(expected[i][2]);
            assertThat(e.get("actorRole").asString()).isEqualTo(expected[i][3]);
            assertThat(Instant.parse(e.get("occurredAt").asString())).isEqualTo(expected[i][4]);
            assertThat(e.get("hash").asString()).hasSize(64);
        }
        // 時間來自伺服器時鐘：用戶端送什麼時間都不影響
        assertThat(events.get(1).get("detail").get("有效期限").asString()).matches("\\d{4}-\\d{2}-\\d{2} 23:59:59");
    }

    @Test
    @DisplayName("稽核日誌唯讀：資料庫層拒絕 UPDATE、DELETE、TRUNCATE")
    void auditTableIsAppendOnly() {
        submit(login("1001"), "唯讀測試");
        long count = jdbc.sql("SELECT count(*) FROM audit_events").query(Long.class).single();

        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_events SET actor_name = '竄改' WHERE id = 1").update())
                .hasMessageContaining("稽核日誌為唯讀");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_events WHERE id = 1").update())
                .hasMessageContaining("稽核日誌為唯讀");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE audit_events").update())
                .hasMessageContaining("稽核日誌為唯讀");
        // 有稽核紀錄的放行單也刪不掉
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM permits").update()).isNotNull();

        assertThat(jdbc.sql("SELECT count(*) FROM audit_events").query(Long.class).single()).isEqualTo(count);
        assertThat(audit.verify().ok()).isTrue();
    }

    @Test
    @DisplayName("即使有人以資料庫管理權限停用觸發程序後竄改，雜湊鏈驗證也會指出被改的那一筆")
    void tamperingIsDetectedByHashChain() {
        Created c = submit(login("1001"), "竄改偵測測試");
        long id = jdbc.sql("SELECT max(id) FROM audit_events WHERE permit_id = ?").param(c.id()).query(Long.class)
                .single();
        String original = jdbc.sql("SELECT detail FROM audit_events WHERE id = ?").param(id).query(String.class)
                .single();
        assertThat(audit.verify().ok()).isTrue();

        jdbc.sql("ALTER TABLE audit_events DISABLE TRIGGER trg_audit_events_no_change").update();
        try {
            jdbc.sql("UPDATE audit_events SET detail = ? WHERE id = ?")
                    .params(original.replace("電腦設備 3 台", "電腦設備 30 台"), id).update();
            AuditService.VerifyResult tampered = audit.verify();
            assertThat(tampered.ok()).isFalse();
            assertThat(tampered.brokenAtId()).isEqualTo(id);
            assertThat(tampered.message()).contains("第 " + id + " 筆");
            // 管理畫面的驗證功能回報相同結果
            JsonNode viaApi = login("4001").get("/api/admin/audit/verify").json();
            assertThat(viaApi.get("ok").asBoolean()).isFalse();
            assertThat(viaApi.get("brokenAtId").asLong()).isEqualTo(id);
        } finally {
            jdbc.sql("UPDATE audit_events SET detail = ? WHERE id = ?").params(original, id).update();
            jdbc.sql("ALTER TABLE audit_events ENABLE TRIGGER trg_audit_events_no_change").update();
        }
        assertThat(audit.verify().ok()).as("還原後雜湊鏈恢復完整").isTrue();
    }

    @Test
    @DisplayName("稽核查詢：可依單號、人員、動作查詢；僅總務與系統管理員可用")
    void auditSearch() {
        Created c = submit(login("1001"), "稽核查詢測試");
        Api ga = login("4002");
        JsonNode byNo = ga.get("/api/admin/audit?permitNo=" + c.no()).json();
        assertThat(byNo.get("total").asLong()).isEqualTo(1);
        assertThat(byNo.get("items").get(0).get("actionLabel").asString()).isEqualTo("送出申請");
        assertThat(ga.get("/api/admin/audit?actor=1001&action=SUBMITTED").json().get("total").asLong())
                .isGreaterThanOrEqualTo(1);
        assertThat(ga.get("/api/admin/audit?from=" + clock.today().plusDays(1)).json().get("total").asLong()).isZero();
        assertThat(login("2002").get("/api/admin/audit").status()).isEqualTo(403);
    }
}
