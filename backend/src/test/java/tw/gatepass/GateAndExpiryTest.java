package tw.gatepass;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tw.gatepass.permit.PermitService;
import tw.gatepass.support.Api;
import tw.gatepass.support.IntegrationTestBase;

/** 警衛查驗、退回重送、三日曆天失效、重複放行攔截（FR-04、05、06、08 與邊界測試）。 */
class GateAndExpiryTest extends IntegrationTestBase {

    @Autowired
    PermitService permits;

    private static List<String> eventActions(Api.Resp detail) {
        List<String> out = new ArrayList<>();
        detail.json().get("events").forEach(n -> out.add(n.get("action").asString()));
        return out;
    }

    @Test
    @DisplayName("FR-04／05 警衛以單號查詢：未核准的單只回報狀態、不提供內容；已核准才看得到")
    void guardSeesOnlyApproved() {
        Api applicant = login("1001");
        Api manager = login("2002");
        Api guard = login("3001");
        Created c = submit(applicant, "警衛遮蔽測試");

        JsonNode pending = guard.get("/api/gate/lookup?no=" + c.no()).json();
        assertThat(pending.get("found").asBoolean()).isTrue();
        assertThat(pending.get("viewable").asBoolean()).isFalse();
        assertThat(pending.get("permit").isNull()).as("未核准的單不提供內容").isTrue();
        assertThat(pending.get("message").asString()).contains("尚未經主管核准");
        // 警衛也不能繞過查驗畫面直接讀取未核准的單
        assertThat(guard.get("/api/permits/" + c.id()).status()).isEqualTo(404);
        assertThat(guard.get("/api/permits/" + c.id() + "/pdf").status()).isEqualTo(404);

        long before = guard.get("/api/gate/overview").json().get("awaitingCount").asLong();
        manager.post("/api/permits/" + c.id() + "/approve", Map.of("version", c.version()));

        // 掃碼槍送出的內容可能帶空白或小寫，都應查得到
        JsonNode ok = guard.get("/api/gate/lookup?no=" + Api.enc(" " + c.no().toLowerCase() + " ")).json();
        assertThat(ok.get("viewable").asBoolean()).isTrue();
        assertThat(ok.get("canExit").asBoolean()).isTrue();
        assertThat(ok.get("permit").get("items").size()).isEqualTo(2);
        JsonNode overview = guard.get("/api/gate/overview").json();
        assertThat(overview.get("awaitingCount").asLong()).isEqualTo(before + 1);

        assertThat(guard.get("/api/gate/lookup?no=ER000000000000").json().get("found").asBoolean()).isFalse();
        // 查驗功能限警衛
        assertThat(applicant.get("/api/gate/lookup?no=" + c.no()).status()).isEqualTo(403);
        assertThat(manager.get("/api/gate/overview").status()).isEqualTo(403);
        assertThat(applicant.post("/api/gate/" + c.id() + "/exit", Map.of("checkedLines", List.of(1, 2))).status())
                .isEqualTo(403);
    }

    @Test
    @DisplayName("FR-04 確認出廠：必須逐項核對；出廠後留下警衛、時間；不可重複放行")
    void exitRequiresAllLinesAndHappensOnce() {
        Api applicant = login("1001");
        Api guard = login("3001");
        Created c = approved(applicant, login("2002"), "出廠測試");

        Api.Resp partial = guard.post("/api/gate/" + c.id() + "/exit",
                Map.of("version", c.version(), "method", "SCAN", "checkedLines", List.of(1)));
        assertThat(partial.status()).isEqualTo(422);
        assertThat(partial.message()).contains("項次 2");

        Api.Resp done = guard.post("/api/gate/" + c.id() + "/exit",
                Map.of("version", c.version(), "method", "SCAN", "checkedLines", List.of(1, 2)));
        assertThat(done.status()).isEqualTo(200);
        assertThat(done.json().get("status").asString()).isEqualTo("EXITED");
        assertThat(done.json().get("canExit").asBoolean()).isFalse();
        JsonNode p = done.json().get("permit");
        assertThat(p.get("exitedByEmpNo").asString()).isEqualTo("3001");
        assertThat(p.get("exitedByName").asString()).isEqualTo("張志明");
        assertThat(Instant.parse(p.get("exitedAt").asString())).isEqualTo(clock.instant());

        Api.Resp again = login("3002").post("/api/gate/" + c.id() + "/exit",
                Map.of("method", "MANUAL", "checkedLines", List.of(1, 2)));
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.message()).contains("不可重複放行").contains("張志明");

        // 出廠後仍可用單號查詢紀錄；查驗紀錄有一筆
        JsonNode lookup = guard.get("/api/gate/lookup?no=" + c.no()).json();
        assertThat(lookup.get("viewable").asBoolean()).isTrue();
        assertThat(lookup.get("canExit").asBoolean()).isFalse();
        JsonNode recent = guard.get("/api/gate/overview").json().get("recent").get(0);
        assertThat(recent.get("permitNo").asString()).isEqualTo(c.no());
        assertThat(recent.get("method").asString()).isEqualTo("SCAN");
        assertThat(recent.get("result").asString()).isEqualTo("EXITED");
        assertThat(eventActions(applicant.get("/api/permits/" + c.id())))
                .containsExactly("SUBMITTED", "APPROVED", "EXIT_CONFIRMED");
    }

    @Test
    @DisplayName("資料完整性：10 個確認出廠請求同時送達，只有 1 個成功，其餘被擋下")
    void concurrentExitOnlyOneWins() throws Exception {
        Created c = approved(login("1001"), login("2002"), "併發放行測試");
        List<Api> guards = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            guards.add(login(i % 2 == 0 ? "3001" : "3002"));
        }
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> jobs = new ArrayList<>();
        for (Api g : guards) {
            jobs.add(() -> {
                start.await();
                return g.post("/api/gate/" + c.id() + "/exit",
                        Map.of("method", "SCAN", "checkedLines", List.of(1, 2))).status();
            });
        }
        List<Future<Integer>> futures = new ArrayList<>();
        jobs.forEach(j -> futures.add(pool.submit(j)));
        start.countDown();
        int ok = 0;
        int conflict = 0;
        for (Future<Integer> f : futures) {
            int status = f.get();
            if (status == 200) {
                ok++;
            } else if (status == 409) {
                conflict++;
            }
        }
        pool.shutdown();
        assertThat(ok).isEqualTo(1);
        assertThat(conflict).isEqualTo(9);
        assertThat(jdbc.sql("SELECT count(*) FROM gate_inspections WHERE permit_id = ?").param(c.id())
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_events WHERE permit_id = ? AND action = 'EXIT_CONFIRMED'")
                .param(c.id()).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("FR-06 貨品不符：警衛退回經辦 → 經辦修改原單重送 → 重新核准 → 放行；單號不變")
    void guardReturnThenResubmit() {
        Api applicant = login("1001");
        Api manager = login("2002");
        Api guard = login("3001");
        Created c = approved(applicant, manager, "警衛退回測試");

        assertThat(guard.post("/api/gate/" + c.id() + "/return", Map.of("reason", "", "version", c.version()))
                .status()).as("退回必須寫原因").isEqualTo(422);
        Api.Resp returned = guard.post("/api/gate/" + c.id() + "/return",
                Map.of("reason", "實際為 4 台，單上為 3 台", "version", c.version(), "method", "MANUAL"));
        assertThat(returned.status()).isEqualTo(200);
        assertThat(returned.json().get("viewable").asBoolean()).as("退回後警衛不再看得到內容").isFalse();

        JsonNode p = applicant.get("/api/permits/" + c.id()).json().get("permit");
        assertThat(p.get("status").asString()).isEqualTo("RETURNED");
        assertThat(p.get("returnedByRole").asString()).isEqualTo("GUARD");
        assertThat(p.get("returnReason").asString()).contains("4 台");
        assertThat(p.get("approvedAt").isNull()).as("原核准失效，須重新核准").isTrue();

        Map<String, Object> edited = permitBody("警衛退回測試");
        edited.put("items", List.of(item("電腦設備", "Dell XPS 15", 4, "台"), item("辦公椅", "人體工學椅", 5, "張")));
        edited.put("version", p.get("version").asInt());
        JsonNode again = applicant.put("/api/permits/" + c.id(), edited).json().get("permit");
        assertThat(again.get("permitNo").asString()).isEqualTo(c.no());
        assertThat(again.get("status").asString()).isEqualTo("PENDING");
        assertThat(guard.post("/api/gate/" + c.id() + "/exit", Map.of("checkedLines", List.of(1, 2))).status())
                .as("重新核准前不可放行").isEqualTo(409);

        manager.post("/api/permits/" + c.id() + "/approve", Map.of("version", again.get("version").asInt()));
        Api.Resp exit = guard.post("/api/gate/" + c.id() + "/exit",
                Map.of("method", "SCAN", "checkedLines", List.of(1, 2)));
        assertThat(exit.status()).isEqualTo(200);
        assertThat(eventActions(applicant.get("/api/permits/" + c.id()))).containsExactly("SUBMITTED", "APPROVED",
                "GUARD_RETURNED", "RESUBMITTED", "APPROVED", "EXIT_CONFIRMED");
    }

    @Test
    @DisplayName("FR-08 三日曆天失效邊界：核准日不計，第 3 個日曆天 23:59:59 仍可放行，隔天 00:00:00 起失效")
    void expiryBoundary() {
        Api applicant = login("1001");
        Api manager = login("2002");
        Api guard = login("3001");

        clock.advanceToNext(LocalTime.of(23, 30)); // 接近午夜核准，驗證以「日曆天」而非 72 小時計算
        Created c = approved(applicant, manager, "失效邊界測試");
        JsonNode p = applicant.get("/api/permits/" + c.id()).json().get("permit");
        Instant expected = clock.today().plusDays(4).atStartOfDay(TAIPEI).toInstant();
        assertThat(Instant.parse(p.get("expiresAt").asString())).isEqualTo(expected);

        // 第 3 個日曆天的最後一秒：仍有效
        clock.advance(Duration.between(clock.instant(), expected.minusSeconds(1)));
        JsonNode lastSecond = guard.get("/api/gate/lookup?no=" + c.no()).json();
        assertThat(lastSecond.get("canExit").asBoolean()).isTrue();
        assertThat(status(applicant, c.id())).isEqualTo("APPROVED");

        // 隔天 00:00:00：失效。排程還沒跑之前，查詢與放行就已經視為失效
        clock.advance(Duration.ofSeconds(1));
        JsonNode expired = guard.get("/api/gate/lookup?no=" + c.no()).json();
        assertThat(expired.get("status").asString()).isEqualTo("EXPIRED");
        assertThat(expired.get("viewable").asBoolean()).isFalse();
        assertThat(expired.get("message").asString()).contains("逾期失效");
        assertThat(status(applicant, c.id())).isEqualTo("EXPIRED");
        Api.Resp exit = guard.post("/api/gate/" + c.id() + "/exit", Map.of("checkedLines", List.of(1, 2)));
        assertThat(exit.status()).isEqualTo(409);
        assertThat(applicant.get("/api/permits?status=EXPIRED&keyword=" + Api.enc("失效邊界測試")).json()
                .get("total").asLong()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM permits WHERE id = ?").param(c.id()).query(String.class).single())
                .as("排程執行前資料庫仍為已核准").isEqualTo("APPROVED");

        // 排程把狀態寫回並留下系統稽核紀錄
        assertThat(permits.expireDue()).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM permits WHERE id = ?").param(c.id()).query(String.class).single())
                .isEqualTo("EXPIRED");
        Api.Resp detail = applicant.get("/api/permits/" + c.id());
        assertThat(eventActions(detail)).containsExactly("SUBMITTED", "APPROVED", "EXPIRED");
        JsonNode last = detail.json().get("events").get(2);
        assertThat(last.get("actorEmpNo").asString()).isEqualTo("SYSTEM");
        assertThat(permits.expireDue()).as("同一張單不會重複失效").isZero();

        // 預設允許沿用原單修改後重新送審（單號不變、須重新核准）
        Map<String, Object> edited = permitBody("失效邊界測試");
        edited.put("version", detail.json().get("permit").get("version").asInt());
        JsonNode again = applicant.put("/api/permits/" + c.id(), edited).json().get("permit");
        assertThat(again.get("status").asString()).isEqualTo("PENDING");
        assertThat(again.get("permitNo").asString()).isEqualTo(c.no());
        assertThat(again.get("expiresAt").isNull()).isTrue();
    }

    @Test
    @DisplayName("規則可設定：關閉「失效後沿用原單重送」時，失效的單不可再修改送審")
    void resubmitExpiredCanBeDisabled() {
        Api applicant = login("1001");
        Api admin = login("4001");
        Created c = approved(applicant, login("2002"), "失效不可重送測試");
        clock.advance(Duration.ofDays(5));

        try {
            assertThat(admin.put("/api/admin/settings", Map.of("permit.allowResubmitExpired", "false")).status())
                    .isEqualTo(200);
            clock.advance(Duration.ofSeconds(20)); // 設定快取 15 秒
            // 設定快取以系統時間計，這裡直接再讀一次確保生效
            Api.Resp detail = applicant.get("/api/permits/" + c.id());
            assertThat(detail.json().get("permit").get("status").asString()).isEqualTo("EXPIRED");
            List<String> actions = new ArrayList<>();
            detail.json().get("actions").forEach(n -> actions.add(n.asString()));
            assertThat(actions).doesNotContain("EDIT");
            assertThat(applicant.put("/api/permits/" + c.id(), permitBody("失效不可重送測試")).status()).isEqualTo(409);
        } finally {
            admin.put("/api/admin/settings", Map.of("permit.allowResubmitExpired", "true"));
        }
    }
}
