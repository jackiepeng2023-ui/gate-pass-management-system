package tw.gatepass;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tw.gatepass.support.Api;
import tw.gatepass.support.IntegrationTestBase;

/** 申請、草稿、單號、簽核、撤回作廢、查詢（FR-01、02、03、05、06、07、11）。 */
class WorkflowTest extends IntegrationTestBase {

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private static List<String> actions(Api.Resp detail) {
        List<String> out = new ArrayList<>();
        detail.json().get("actions").forEach(n -> out.add(n.asString()));
        return out;
    }

    private static List<String> eventActions(Api.Resp detail) {
        List<String> out = new ArrayList<>();
        detail.json().get("events").forEach(n -> out.add(n.get("action").asString()));
        return out;
    }

    @Test
    @DisplayName("FR-01 草稿不等於送審：不產生單據、不佔單號；送出後一次性草稿刪除、常用範本保留")
    void draftsAreNotSubmissions() {
        Api a = login("1001");
        long permitsBefore = count("permits");
        long seqBefore = jdbc.sql("SELECT COALESCE(sum(last_value), 0) FROM permit_sequences").query(Long.class)
                .single();

        Api.Resp template = a.post("/api/drafts", Map.of("title", "大同物流常用", "template", true,
                "payload", permitBody("大同物流有限公司")));
        // 草稿可以只填一部分
        Api.Resp oneOff = a.post("/api/drafts", Map.of("title", "還沒填完", "template", false,
                "payload", Map.of("recipientName", "只填了對象")));
        assertThat(template.status()).isEqualTo(200);
        assertThat(oneOff.status()).isEqualTo(200);
        assertThat(count("permits")).isEqualTo(permitsBefore);
        assertThat(jdbc.sql("SELECT COALESCE(sum(last_value), 0) FROM permit_sequences").query(Long.class).single())
                .isEqualTo(seqBefore);

        // 別人看不到、也改不到我的草稿
        Api other = login("1003");
        long templateId = template.json().get("id").asLong();
        long oneOffId = oneOff.json().get("id").asLong();
        assertThat(other.get("/api/drafts").json().size()).isZero();
        assertThat(other.get("/api/drafts/" + templateId).status()).isEqualTo(404);
        assertThat(other.delete("/api/drafts/" + templateId).status()).isEqualTo(404);

        // 由常用範本送出：產生單號，範本保留
        Map<String, Object> body = permitBody("大同物流有限公司");
        body.put("draftId", templateId);
        Api.Resp submitted = a.post("/api/permits", body);
        assertThat(submitted.status()).isEqualTo(200);
        assertThat(submitted.json().get("permit").get("permitNo").asString()).matches("ER\\d{12}");
        assertThat(a.get("/api/drafts/" + templateId).status()).isEqualTo(200);

        // 由一次性草稿送出：草稿刪除
        body = permitBody("一次性對象");
        body.put("draftId", oneOffId);
        assertThat(a.post("/api/permits", body).status()).isEqualTo(200);
        assertThat(a.get("/api/drafts/" + oneOffId).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("FR-02 單號唯一且連續：20 個請求同時送出，取得 20 個不重複、不跳號的單號")
    void numbersAreUniqueAndGaplessUnderConcurrency() throws Exception {
        List<Api> clients = new ArrayList<>();
        for (String emp : List.of("1001", "1002", "1003", "2002")) {
            clients.add(login(emp));
        }
        Map<String, String> approverOf = Map.of("1001", "2002", "1002", "2004", "1003", "2005", "2002", "2001");
        List<String> emps = List.of("1001", "1002", "1003", "2002");
        ExecutorService pool = Executors.newFixedThreadPool(20);
        List<Callable<String>> jobs = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            int k = i % 4;
            jobs.add(() -> {
                Map<String, Object> body = permitBody("併發測試");
                body.put("approverEmpNo", approverOf.get(emps.get(k)));
                Api.Resp r = clients.get(k).post("/api/permits", body);
                assertThat(r.status()).isEqualTo(200);
                return r.json().get("permit").get("permitNo").asString();
            });
        }
        Set<String> numbers = new TreeSet<>();
        for (Future<String> f : pool.invokeAll(jobs)) {
            numbers.add(f.get());
        }
        pool.shutdown();

        assertThat(numbers).hasSize(20);
        String prefix = "ER" + clock.today().format(DateTimeFormatter.BASIC_ISO_DATE);
        List<Integer> seqs = numbers.stream().peek(n -> assertThat(n).startsWith(prefix).hasSize(14))
                .map(n -> Integer.parseInt(n.substring(10))).sorted().toList();
        assertThat(seqs.get(19) - seqs.get(0)).as("20 張單的流水號連續").isEqualTo(19);
    }

    @Test
    @DisplayName("FR-02 送審失敗不會空耗單號")
    void failedSubmissionDoesNotConsumeNumber() {
        Api a = login("1001");
        Created first = submit(a, "跳號測試一");
        Map<String, Object> bad = permitBody("不會成立");
        bad.put("approverEmpNo", "1002"); // 不是主管
        assertThat(a.post("/api/permits", bad).status()).isEqualTo(422);
        Created second = submit(a, "跳號測試二");
        assertThat(Integer.parseInt(second.no().substring(10)))
                .isEqualTo(Integer.parseInt(first.no().substring(10)) + 1);
    }

    @Test
    @DisplayName("邊界：單號日期以台北時間為準（跨日與時區）")
    void numberUsesBusinessDate() {
        clock.advanceToNext(LocalTime.of(0, 30)); // 台北 00:30，UTC 仍是前一天
        Created c = submit(login("1001"), "跨日測試");
        assertThat(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)).isNotEqualTo(clock.today());
        assertThat(c.no()).startsWith("ER" + clock.today().format(DateTimeFormatter.BASIC_ISO_DATE));
    }

    @Test
    @DisplayName("FR-03 主管簽核：只有被指定的主管可以核准或退回；退回必須寫原因；退回後原單修改重送")
    void approveAndReturn() {
        Api applicant = login("1001");
        Api designated = login("2002");
        Api sameDeptOther = login("2001");
        Api otherDept = login("2003");
        Created c = submit(applicant, "核退測試");

        Map<String, Object> v = Map.of("version", c.version());
        assertThat(applicant.post("/api/permits/" + c.id() + "/approve", v).status()).isEqualTo(403);
        assertThat(sameDeptOther.post("/api/permits/" + c.id() + "/approve", v).status()).isEqualTo(403);
        assertThat(otherDept.post("/api/permits/" + c.id() + "/approve", v).status()).isEqualTo(403);

        // 退回沒寫原因
        Api.Resp noReason = designated.post("/api/permits/" + c.id() + "/return",
                Map.of("reason", " ", "version", c.version()));
        assertThat(noReason.status()).isEqualTo(422);
        assertThat(noReason.json().get("fields").has("reason")).isTrue();

        Api.Resp returned = designated.post("/api/permits/" + c.id() + "/return",
                Map.of("reason", "規格尚未確認", "version", c.version()));
        assertThat(returned.status()).isEqualTo(200);
        assertThat(returned.json().get("permit").get("status").asString()).isEqualTo("RETURNED");

        // 經辦看到退回原因與「修改」動作，修改原單後重新送審
        Api.Resp detail = applicant.get("/api/permits/" + c.id());
        assertThat(detail.json().get("permit").get("returnReason").asString()).isEqualTo("規格尚未確認");
        assertThat(actions(detail)).contains("EDIT", "CANCEL");
        Map<String, Object> edited = permitBody("核退測試（已補規格）");
        edited.put("version", detail.json().get("permit").get("version").asInt());
        Api.Resp resubmitted = applicant.put("/api/permits/" + c.id(), edited);
        assertThat(resubmitted.status()).isEqualTo(200);
        JsonNode p = resubmitted.json().get("permit");
        assertThat(p.get("permitNo").asString()).as("單號不變").isEqualTo(c.no());
        assertThat(p.get("status").asString()).isEqualTo("PENDING");
        assertThat(p.get("revision").asInt()).isEqualTo(2);
        assertThat(p.get("returnReason").isNull()).isTrue();

        Api.Resp ok = designated.post("/api/permits/" + c.id() + "/approve", Map.of("version", p.get("version").asInt()));
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.json().get("permit").get("status").asString()).isEqualTo("APPROVED");
        assertThat(eventActions(ok)).containsExactly("SUBMITTED", "MANAGER_RETURNED", "RESUBMITTED", "APPROVED");
    }

    @Test
    @DisplayName("FR-03 核准人必須是本單位一級或二級主管，且不可為申請人自己")
    void approverRules() {
        Api manager = login("2002"); // 二級主管自己也可以申請
        Map<String, Object> body = permitBody("主管自己申請");
        body.put("approverEmpNo", "2002");
        assertThat(manager.post("/api/permits", body).json().get("fields").get("approverEmpNo").asString())
                .contains("不可指定自己");
        body.put("approverEmpNo", "2003");
        assertThat(manager.post("/api/permits", body).json().get("fields").get("approverEmpNo").asString())
                .contains("申請單位內");
        body.put("approverEmpNo", "1001");
        assertThat(manager.post("/api/permits", body).json().get("fields").get("approverEmpNo").asString())
                .contains("不是一級或二級主管");
        body.put("approverEmpNo", "2001"); // 二級主管請假或迴避時，改由一級主管簽核
        assertThat(manager.post("/api/permits", body).status()).isEqualTo(200);

        // 可指定的主管清單：本單位主管，不含本人
        List<String> list = new ArrayList<>();
        manager.get("/api/approvers").json().forEach(n -> list.add(n.get("empNo").asString()));
        assertThat(list).containsExactly("2001");
        List<String> forStaff = new ArrayList<>();
        login("1001").get("/api/approvers").json().forEach(n -> forStaff.add(n.get("empNo").asString()));
        assertThat(forStaff).containsExactlyInAnyOrder("2001", "2002");
    }

    @Test
    @DisplayName("FR-03 待簽核期間可改派核准人；原核准人不能再簽")
    void reassign() {
        Api applicant = login("1001");
        Created c = submit(applicant, "改派測試");
        Api.Resp r = applicant.post("/api/permits/" + c.id() + "/reassign",
                Map.of("approverEmpNo", "2001", "version", c.version()));
        assertThat(r.status()).isEqualTo(200);
        int version = r.json().get("permit").get("version").asInt();
        assertThat(login("2002").post("/api/permits/" + c.id() + "/approve", Map.of("version", version)).status())
                .isEqualTo(403);
        assertThat(login("2001").post("/api/permits/" + c.id() + "/approve", Map.of("version", version)).status())
                .isEqualTo(200);
        // 核准後不可再改派
        assertThat(applicant.post("/api/permits/" + c.id() + "/reassign", Map.of("approverEmpNo", "2002")).status())
                .isEqualTo(409);
    }

    @Test
    @DisplayName("FR-07 撤回／作廢：未核准可撤回；已核准未出廠可作廢（須寫原因）；已出廠不可；紀錄都保留")
    void withdrawAndVoid() {
        Api applicant = login("1001");
        Api manager = login("2002");
        Api guard = login("3001");

        Created pending = submit(applicant, "撤回測試");
        assertThat(login("1002").post("/api/permits/" + pending.id() + "/cancel", Map.of()).status())
                .as("別人不能撤回我的單").isEqualTo(403);
        Api.Resp withdrawn = applicant.post("/api/permits/" + pending.id() + "/cancel",
                Map.of("version", pending.version()));
        assertThat(withdrawn.json().get("permit").get("status").asString()).isEqualTo("CANCELLED");
        assertThat(eventActions(withdrawn)).containsExactly("SUBMITTED", "WITHDRAWN");

        Created ok = approved(applicant, manager, "作廢測試");
        Api.Resp noReason = applicant.post("/api/permits/" + ok.id() + "/cancel", Map.of("version", ok.version()));
        assertThat(noReason.status()).isEqualTo(422);
        Api.Resp voided = applicant.post("/api/permits/" + ok.id() + "/cancel",
                Map.of("version", ok.version(), "reason", "客戶取消訂單"));
        assertThat(voided.json().get("permit").get("status").asString()).isEqualTo("CANCELLED");
        assertThat(eventActions(voided)).contains("VOIDED");
        // 作廢後警衛不能放行
        assertThat(guard.get("/api/gate/lookup?no=" + ok.no()).json().get("viewable").asBoolean()).isFalse();
        assertThat(guard.post("/api/gate/" + ok.id() + "/exit", Map.of("checkedLines", List.of(1, 2))).status())
                .isEqualTo(409);

        Created exited = approved(applicant, manager, "已出廠不可作廢");
        assertThat(guard.post("/api/gate/" + exited.id() + "/exit",
                Map.of("version", exited.version(), "method", "SCAN", "checkedLines", List.of(1, 2))).status())
                .isEqualTo(200);
        Api.Resp tooLate = applicant.post("/api/permits/" + exited.id() + "/cancel", Map.of("reason", "想取消"));
        assertThat(tooLate.status()).isEqualTo(409);
        assertThat(tooLate.message()).contains("已出廠");
        // 撤回、作廢的單據仍查得到
        assertThat(applicant.get("/api/permits/" + pending.id()).status()).isEqualTo(200);
        assertThat(count("permits WHERE id = " + pending.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("併行操作：用舊畫面（舊版本號）操作會被擋下，要求重新整理")
    void staleVersionIsRejected() {
        Api applicant = login("1001");
        Api manager = login("2002");
        Created c = submit(applicant, "舊畫面測試");
        // 經辦改派了核准人，主管手上的畫面還是舊的
        applicant.post("/api/permits/" + c.id() + "/reassign", Map.of("approverEmpNo", "2001", "version", c.version()));
        applicant.post("/api/permits/" + c.id() + "/reassign",
                Map.of("approverEmpNo", "2002", "version", c.version() + 1));
        Api.Resp stale = manager.post("/api/permits/" + c.id() + "/approve", Map.of("version", c.version()));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.message()).contains("重新整理");
    }

    @Test
    @DisplayName("欄位檢核：每個錯誤都指出是哪一欄；不合理的日期與超長內容不收")
    void validationPointsAtFields() {
        Api a = login("1001");
        Map<String, Object> body = new LinkedHashMap<>(permitBody(""));
        body.put("expectedExitDate", "2026-02-30");
        assertThat(a.post("/api/permits", body).status()).as("不存在的日期").isEqualTo(400);

        body = permitBody("");
        body.put("recipientPhone", "abc");
        body.put("items", List.of(item("", "", 0, ""), item("好".repeat(101), "", 1, "台")));
        Api.Resp r = a.post("/api/permits", body);
        assertThat(r.status()).isEqualTo(422);
        JsonNode f = r.json().get("fields");
        assertThat(f.get("recipientName").asString()).contains("攜出對象名稱");
        assertThat(f.get("recipientPhone").asString()).contains("聯絡電話");
        assertThat(f.get("items[0].name").asString()).contains("貨品名稱");
        assertThat(f.get("items[0].quantity").asString()).contains("大於 0");
        assertThat(f.get("items[0].unit").asString()).contains("單位");
        assertThat(f.get("items[1].name").asString()).contains("100");

        body = permitBody("日期測試");
        body.put("expectedExitDate", clock.today().minusDays(1).toString());
        assertThat(a.post("/api/permits", body).json().get("fields").get("expectedExitDate").asString())
                .contains("不可早於今天");
        body.put("expectedExitDate", clock.today().plusDays(400).toString());
        assertThat(a.post("/api/permits", body).json().get("fields").get("expectedExitDate").asString())
                .contains("最晚");
        body.put("expectedExitDate", clock.today().toString());
        body.put("items", List.of());
        assertThat(a.post("/api/permits", body).json().get("fields").get("items").asString()).contains("至少");
    }

    @Test
    @DisplayName("FR-11 查詢：關鍵字只比對單據內容；% 與 _ 當一般文字；不同單位的數量分開合計")
    void search() {
        Api a = login("1001");
        Map<String, Object> body = permitBody("獨特關鍵字物流");
        body.put("items", List.of(item("螺絲", "M6", 20, "件"), item("紙箱", "", 5, "箱"), item("墊片", "", 2.5, "件")));
        assertThat(a.post("/api/permits", body).status()).isEqualTo(200);

        JsonNode hit = a.get("/api/permits?keyword=" + Api.enc("獨特關鍵字")).json();
        assertThat(hit.get("total").asLong()).isEqualTo(1);
        assertThat(hit.get("items").get(0).get("quantitySummary").asString()).isEqualTo("22.5 件、5 箱");
        assertThat(hit.get("items").get(0).get("itemNames").asString()).isEqualTo("螺絲、紙箱、墊片");
        assertThat(a.get("/api/permits?keyword=m6").json().get("total").asLong()).as("規格也可查、不分大小寫")
                .isGreaterThanOrEqualTo(1);

        for (String fieldName : List.of("recipientName", "title", "phone", "status", "items")) {
            assertThat(a.get("/api/permits?keyword=" + fieldName).json().get("total").asLong())
                    .as("欄位代號 %s 不應被查到", fieldName).isZero();
        }
        assertThat(a.get("/api/permits?keyword=%25").json().get("total").asLong()).as("% 不是萬用字元").isZero();
        assertThat(a.get("/api/permits?keyword=_").json().get("total").asLong()).as("_ 不是萬用字元").isZero();

        // 狀態與日期條件
        assertThat(a.get("/api/permits?status=PENDING&from=" + clock.today() + "&to=" + clock.today()).json()
                .get("total").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(a.get("/api/permits?from=" + clock.today().plusDays(1)).json().get("total").asLong()).isZero();
        assertThat(a.get("/api/permits?status=BOGUS").status()).isEqualTo(400);
    }

    @Test
    @DisplayName("匯出 CSV：內容以公式字元開頭時加上單引號，避免在試算表中被執行")
    void csvExportNeutralisesFormulas() {
        Api a = login("1001");
        submit(a, "=HYPERLINK(\"http://evil.example\",\"點我\")");
        Api.Resp r = a.get("/api/permits/export?keyword=hyperlink");
        assertThat(r.status()).isEqualTo(200);
        String csv = new String(r.raw(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFF單號,");
        assertThat(csv).contains("\"'=HYPERLINK(\"\"http://evil.example\"\",\"\"點我\"\")\"");
    }

    @Test
    @DisplayName("FR-02 放行單 PDF 與畫面條碼：送審後畫面即有條碼；PDF 要等主管核准後才能輸出")
    void pdfAndBarcode() {
        Api a = login("1001");
        Created c = submit(a, "PDF 測試");
        assertThat(a.get("/api/permits/" + c.id()).json().get("actions").toString()).doesNotContain("PDF");
        Api.Resp early = a.get("/api/permits/" + c.id() + "/pdf");
        assertThat(early.status()).as("尚未核准不能列印").isEqualTo(409);
        assertThat(early.message()).contains("待簽核").contains("核准後才能列印");
        assertThat(a.get("/api/permits/" + c.id() + "/barcode.svg").text()).as("送審後畫面即顯示條碼").contains(c.no());

        assertThat(login("2002").post("/api/permits/" + c.id() + "/approve", Map.of("version", c.version())).status())
                .isEqualTo(200);
        assertThat(a.get("/api/permits/" + c.id()).json().get("actions").toString()).contains("PDF");
        Api.Resp pdf = a.get("/api/permits/" + c.id() + "/pdf");
        assertThat(pdf.status()).isEqualTo(200);
        assertThat(pdf.contentType()).startsWith("application/pdf");
        assertThat(new String(pdf.raw(), 0, 5, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF-");
        assertThat(pdf.http().headers().firstValue("content-disposition").orElse("")).startsWith("inline");
        assertThat(a.get("/api/permits/" + c.id() + "/pdf?download=true").http().headers()
                .firstValue("content-disposition").orElse("")).startsWith("attachment");

        Api.Resp svg = a.get("/api/permits/" + c.id() + "/barcode.svg");
        assertThat(svg.contentType()).startsWith("image/svg+xml");
        assertThat(svg.text()).startsWith("<svg").contains(c.no());

        // 沒有權限看這張單的人，拿不到 PDF 也拿不到條碼
        Api stranger = login("1002");
        assertThat(stranger.get("/api/permits/" + c.id() + "/pdf").status()).isEqualTo(404);
        assertThat(stranger.get("/api/permits/" + c.id() + "/barcode.svg").status()).isEqualTo(404);
    }
}
