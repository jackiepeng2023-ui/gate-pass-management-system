package tw.gatepass;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tw.gatepass.audit.AuditService;
import tw.gatepass.notify.DigestService;
import tw.gatepass.notify.NotificationService;
import tw.gatepass.permit.PermitService;
import tw.gatepass.support.Api;
import tw.gatepass.support.IntegrationTestBase;

/** 例外紙本補登（FR-10）、逾期彙整與通知（FR-08）、統計與系統設定。 */
class PaperAndNotificationTest extends IntegrationTestBase {

    private static final byte[] PDF = "%PDF-1.4\n% 測試用掃描檔\n%%EOF\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

    @Autowired
    PermitService permits;

    @Autowired
    DigestService digest;

    @Autowired
    NotificationService notifications;

    private Map<String, Object> paperBody(String serial, LocalDate exitDate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("paperSerial", serial);
        m.put("paperExitDate", exitDate.toString());
        m.put("deptCode", "D200");
        m.put("recipientType", "VENDOR");
        m.put("recipientName", "斷網期間出貨對象");
        m.put("recipientPhone", "");
        m.put("purpose", "出貨");
        m.put("remark", "系統異常期間依紙本流程放行");
        m.put("approverEmpNo", "2002");
        m.put("items", List.of(item("維修材料", "", 6, "件")));
        return m;
    }

    private static List<Api.Part> scan() {
        return List.of(new Api.Part("紙本放行單.pdf", "application/pdf", PDF));
    }

    private void drainMail() {
        while (notifications.dispatchPending() > 0) {
            // 寄完所有待寄通知
        }
    }

    private static List<MimeMessage> mailsTo(String address, String subjectPart) throws Exception {
        List<MimeMessage> out = new ArrayList<>();
        for (MimeMessage m : MAIL.getReceivedMessages()) {
            if (m.getAllRecipients()[0].toString().equals(address) && m.getSubject().contains(subjectPart)) {
                out.add(m);
            }
        }
        return out;
    }

    @Test
    @DisplayName("FR-10 紙本補登：補錄單號、出廠日期、掃描附件 → 單位主管審核 → 留存，警衛可用系統單號或紙本單號查詢")
    void paperBackfillFlow() {
        Api clerk = login("1001"); // 具紙本補登授權
        Api manager = login("2002");
        Api guard = login("3001");

        Api.Resp created = clerk.multipart("POST", "/api/paper", paperBody("P-2026-0001", clock.today().minusDays(1)),
                scan());
        assertThat(created.status()).isEqualTo(200);
        JsonNode p = created.json().get("permit");
        long id = p.get("id").asLong();
        String no = p.get("permitNo").asString();
        assertThat(no).matches("PB\\d{12}");
        assertThat(p.get("source").asString()).isEqualTo("PAPER");
        assertThat(p.get("status").asString()).isEqualTo("PENDING");
        JsonNode att = created.json().get("attachments").get(0);
        assertThat(att.get("filename").asString()).isEqualTo("紙本放行單.pdf");
        assertThat(att.get("contentType").asString()).isEqualTo("application/pdf");
        assertThat(att.get("sha256").asString()).hasSize(64);

        // 主管審核前，警衛查不到內容
        assertThat(guard.get("/api/gate/lookup?no=" + no).json().get("viewable").asBoolean()).isFalse();

        // 主管可看附件；審核後留存為已出廠，出廠日期為紙本上的日期
        Api.Resp file = manager.get("/api/attachments/" + att.get("id").asLong());
        assertThat(file.status()).isEqualTo(200);
        assertThat(file.raw()).isEqualTo(PDF);
        assertThat(file.http().headers().firstValue("x-content-type-options").orElse("")).isEqualTo("nosniff");
        Api.Resp approved = manager.post("/api/permits/" + id + "/approve", Map.of("version", p.get("version").asInt()));
        assertThat(approved.json().get("permit").get("status").asString()).isEqualTo("EXITED");
        assertThat(approved.json().get("permit").get("paperExitDate").asString())
                .isEqualTo(clock.today().minusDays(1).toString());

        for (String key : List.of(no, "P-2026-0001", "p-2026-0001")) {
            JsonNode lookup = guard.get("/api/gate/lookup?no=" + key).json();
            assertThat(lookup.get("viewable").asBoolean()).as("警衛以 %s 查詢", key).isTrue();
            assertThat(lookup.get("canExit").asBoolean()).isFalse();
            assertThat(lookup.get("permit").get("paperSerial").asString()).isEqualTo("P-2026-0001");
        }
        // 紙本單沒有系統 PDF；不相干的人看不到附件
        assertThat(clerk.get("/api/permits/" + id + "/pdf").status()).isEqualTo(409);
        assertThat(login("1002").get("/api/attachments/" + att.get("id").asLong()).status()).isEqualTo(404);
        // 補登紀錄清單
        assertThat(clerk.get("/api/paper").json().get("items").get(0).get("permitNo").asString()).isEqualTo(no);
        List<String> actions = new ArrayList<>();
        approved.json().get("events").forEach(e -> actions.add(e.get("action").asString()));
        assertThat(actions).containsExactly("PAPER_SUBMITTED", "PAPER_APPROVED");
    }

    @Test
    @DisplayName("FR-10 紙本補登需個別授權；只能補登自己單位（總務可代其他單位）")
    void paperRequiresGrant() {
        Api noGrant = login("1002");
        assertThat(noGrant.multipart("POST", "/api/paper", paperBody("P-NOGRANT", clock.today()), scan()).status())
                .isEqualTo(403);
        assertThat(noGrant.get("/api/paper").status()).isEqualTo(403);

        Map<String, Object> otherDept = paperBody("P-OTHERDEPT", clock.today());
        otherDept.put("deptCode", "D300");
        otherDept.put("approverEmpNo", "2003");
        Api.Resp r = login("1001").multipart("POST", "/api/paper", otherDept, scan());
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.json().get("fields").has("deptCode")).isTrue();
        // 總務（4001，有授權）可代研發部補登
        assertThat(login("4001").multipart("POST", "/api/paper", otherDept, scan()).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("FR-10 附件檢查：以檔案內容判斷類型（PDF、JPG、PNG），偽裝副檔名、空檔、未附檔都不收")
    void attachmentValidation() {
        Api clerk = login("1001");
        Map<String, Object> body = paperBody("P-FILES", clock.today());
        assertThat(clerk.multipart("POST", "/api/paper", body, List.of()).json().get("fields").get("files")
                .asString()).contains("請上傳");
        assertThat(clerk.multipart("POST", "/api/paper", body, List.of(new Api.Part("偽裝.pdf", "application/pdf",
                "MZ 這其實是執行檔".getBytes(StandardCharsets.UTF_8)))).message()).contains("不是 PDF、JPG 或 PNG");
        assertThat(clerk.multipart("POST", "/api/paper", body, List.of(new Api.Part("空白.pdf", "application/pdf",
                new byte[0]))).message()).contains("空檔案");
        assertThat(jdbc.sql("SELECT count(*) FROM permits WHERE paper_serial = 'P-FILES'").query(Long.class).single())
                .as("附件不合格時整筆不成立").isZero();

        // 檔名帶路徑也只留檔名；圖片可接受；瀏覽器回報的類型不採信
        Api.Resp ok = clerk.multipart("POST", "/api/paper", body, List.of(
                new Api.Part("..\\\\..\\\\etc\\\\照片.png", "text/html", PNG), new Api.Part("第二頁.pdf", "x/y", PDF)));
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.json().get("attachments").get(0).get("filename").asString()).isEqualTo("照片.png");
        assertThat(ok.json().get("attachments").get(0).get("contentType").asString()).isEqualTo("image/png");
        assertThat(ok.json().get("attachments").size()).isEqualTo(2);
    }

    @Test
    @DisplayName("FR-10 同一張紙本單不可重複補登；退回可修改重送；撤回後可重新補登")
    void paperSerialUniqueness() {
        Api clerk = login("1001");
        Api manager = login("2002");
        Api.Resp first = clerk.multipart("POST", "/api/paper", paperBody("P-DUP-1", clock.today()), scan());
        assertThat(first.status()).isEqualTo(200);
        long id = first.json().get("permit").get("id").asLong();
        Api.Resp dup = clerk.multipart("POST", "/api/paper", paperBody("p-dup-1", clock.today()), scan());
        assertThat(dup.status()).isEqualTo(422);
        assertThat(dup.json().get("fields").get("paperSerial").asString()).contains("已經補登過");

        // 主管退回 → 補登人修改重送（沿用原附件）
        int v = first.json().get("permit").get("version").asInt();
        manager.post("/api/permits/" + id + "/return", Map.of("reason", "掃描檔看不清楚數量", "version", v));
        Map<String, Object> edited = paperBody("P-DUP-1", clock.today());
        edited.put("items", List.of(item("維修材料", "", 8, "件")));
        Api.Resp again = clerk.multipart("PUT", "/api/paper/" + id, edited, List.of());
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.json().get("permit").get("status").asString()).isEqualTo("PENDING");
        assertThat(again.json().get("attachments").size()).as("沿用原附件").isEqualTo(1);

        // 撤回後，同一實體單號可以重新補登
        assertThat(clerk.post("/api/permits/" + id + "/cancel", Map.of("reason", "單號打錯")).status()).isEqualTo(200);
        assertThat(clerk.multipart("POST", "/api/paper", paperBody("P-DUP-1", clock.today()), scan()).status())
                .isEqualTo(200);
    }

    @Test
    @DisplayName("FR-10 補登規則：出廠日期不可晚於今天；超過補登時限必須寫原因")
    void paperDateRules() {
        Api clerk = login("1001");
        assertThat(clerk.multipart("POST", "/api/paper", paperBody("P-FUTURE", clock.today().plusDays(1)), scan())
                .json().get("fields").get("paperExitDate").asString()).contains("不可晚於今天");
        Map<String, Object> late = paperBody("P-LATE", clock.today().minusDays(20));
        assertThat(clerk.multipart("POST", "/api/paper", late, scan()).json().get("fields").get("lateReason")
                .asString()).contains("補登時限");
        late.put("lateReason", "承辦人出差，返廠後才補登");
        assertThat(clerk.multipart("POST", "/api/paper", late, scan()).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("FR-08 每週逾期彙整：分別寄給各單位主管，另寄彙總給總務；同一期只寄一次")
    void weeklyDigest() throws Exception {
        Created d200 = approved(login("1001"), login("2002"), "逾期彙整甲");
        Map<String, Object> body = permitBody("逾期彙整乙");
        body.put("approverEmpNo", "2004");
        Api rd = login("1002");
        Created d300 = created(rd.post("/api/permits", body));
        login("2004").post("/api/permits/" + d300.id() + "/approve", Map.of("version", d300.version()));
        LocalDate approvedOn = clock.today();

        clock.advance(Duration.ofDays(5));
        assertThat(permits.expireDue()).isGreaterThanOrEqualTo(2);

        String period = "TEST-" + approvedOn;
        DigestService.DigestResult result = digest.send(approvedOn.plusDays(4), approvedOn.plusDays(4), period,
                AuditService.Actor.SYSTEM);
        assertThat(result.alreadyDone()).isFalse();
        assertThat(result.permits()).isGreaterThanOrEqualTo(2);
        assertThat(result.departments()).isGreaterThanOrEqualTo(2);
        assertThat(result.gaMails()).isEqualTo(2);
        drainMail();

        // 製造部兩位主管各收到一封，內容只有製造部的單
        for (String manager : List.of("2001", "2002")) {
            List<MimeMessage> mails = mailsTo(manager + "@gatepass.example", "製造部 逾期失效彙整");
            assertThat(mails).as("主管 %s", manager).isNotEmpty();
            String text = (String) mails.get(mails.size() - 1).getContent();
            assertThat(text).contains(d200.no()).doesNotContain(d300.no());
        }
        List<MimeMessage> rdMails = mailsTo("2003@gatepass.example", "研發部 逾期失效彙整");
        assertThat((String) rdMails.get(rdMails.size() - 1).getContent()).contains(d300.no()).doesNotContain(d200.no());
        // 總務收到全公司彙總
        List<MimeMessage> ga = mailsTo("4001@gatepass.example", "每週逾期失效彙整");
        assertThat((String) ga.get(ga.size() - 1).getContent()).contains(d200.no()).contains(d300.no());
        // 一般員工不會收到主管彙整
        assertThat(mailsTo("1003@gatepass.example", "逾期失效彙整")).isEmpty();

        // 同一期別再執行一次（例如兩台主機同時觸發）：不會重複寄
        long before = jdbc.sql("SELECT count(*) FROM notifications").query(Long.class).single();
        assertThat(digest.send(approvedOn.plusDays(4), approvedOn.plusDays(4), period, AuditService.Actor.SYSTEM)
                .alreadyDone()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM notifications").query(Long.class).single()).isEqualTo(before);

        // 總務畫面：逾期清單、手動寄送、通知紀錄
        Api gaUser = login("4002");
        List<String> overdue = new ArrayList<>();
        gaUser.get("/api/admin/overdue?from=" + approvedOn + "&to=" + clock.today()).json()
                .forEach(n -> overdue.add(n.get("permitNo").asString()));
        assertThat(overdue).contains(d200.no(), d300.no());
        assertThat(gaUser.post("/api/admin/overdue/digest", Map.of("from", approvedOn.toString(),
                "to", clock.today().toString())).json().get("permits").asInt()).isGreaterThanOrEqualTo(2);
        JsonNode log = gaUser.get("/api/admin/notifications?type=WEEKLY_EXPIRED_DIGEST&status=SENT").json();
        assertThat(log.get("total").asLong()).isGreaterThanOrEqualTo(3);
        assertThat(gaUser.get("/api/admin/audit?action=DIGEST_SENT").json().get("total").asLong())
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("簽核事件通知：送審通知核准主管，核准與退回通知經辦；沒有電子郵件時標示未寄送，補上後可重新寄送")
    void eventNotifications() throws Exception {
        Api applicant = login("1001");
        Created c = submit(applicant, "通知測試");
        login("2002").post("/api/permits/" + c.id() + "/approve", Map.of("version", c.version()));
        drainMail();

        MimeMessage toApprover = mailsTo("2002@gatepass.example", c.no() + " 待您簽核").get(0);
        assertThat((String) toApprover.getContent()).contains("王小明").contains("電腦設備 3 台").contains("/approvals");
        assertThat(toApprover.getFrom()[0].toString()).isEqualTo("gatepass@test.example");
        MimeMessage toApplicant = mailsTo("1001@gatepass.example", c.no() + " 已核准").get(0);
        assertThat((String) toApplicant.getContent()).contains("有效期限").contains("/permits/" + c.id());

        // 收件人沒有電子郵件：標示為略過，流程照常
        directory.updateEmployee(new tw.gatepass.directory.DirectoryService.EmployeeInput("2005", "劉美玲", null, "D400",
                "資材部經理", 1, true));
        sync.syncAll(AuditService.Actor.SYSTEM);
        Map<String, Object> body = permitBody("無信箱主管");
        body.put("approverEmpNo", "2005");
        Api.Resp r = login("1003").post("/api/permits", body);
        assertThat(r.status()).isEqualTo(200);
        drainMail();
        String no = r.json().get("permit").get("permitNo").asString();
        long skippedId = jdbc.sql("SELECT id FROM notifications WHERE ref = ? AND type = 'PERMIT_SUBMITTED'")
                .param(no).query(Long.class).single();
        assertThat(notificationStatus(skippedId)).isEqualTo("SKIPPED");

        // 在 ERP 補上電子郵件後，總務可以重新寄送這則通知
        directory.updateEmployee(new tw.gatepass.directory.DirectoryService.EmployeeInput("2005", "劉美玲",
                "2005@gatepass.example", "D400", "資材部經理", 1, true));
        sync.syncAll(AuditService.Actor.SYSTEM);
        Api ga = login("4002");
        assertThat(login("1001").post("/api/admin/notifications/" + skippedId + "/retry", Map.of()).status())
                .as("一般員工不能重寄").isEqualTo(403);
        assertThat(ga.post("/api/admin/notifications/" + skippedId + "/retry", Map.of()).status()).isEqualTo(200);
        drainMail();
        assertThat(notificationStatus(skippedId)).isEqualTo("SENT");
        assertThat(mailsTo("2005@gatepass.example", no + " 待您簽核")).hasSize(1);
        assertThat(ga.post("/api/admin/notifications/" + skippedId + "/retry", Map.of()).status())
                .as("已寄出的通知不能再重寄").isEqualTo(409);
    }

    private String notificationStatus(long id) {
        return jdbc.sql("SELECT status FROM notifications WHERE id = ?").param(id).query(String.class).single();
    }

    @Test
    @DisplayName("郵件伺服器中斷：簽核流程照常；通知保留並拉長間隔重試，伺服器恢復後補寄，不會重複寄")
    void mailOutageRetriesWithBackoff() throws Exception {
        Created c;
        long id;
        MAIL.stop();
        try {
            c = submit(login("1001"), "郵件中斷測試");
            id = jdbc.sql("SELECT id FROM notifications WHERE ref = ? AND type = 'PERMIT_SUBMITTED'")
                    .param(c.no()).query(Long.class).single();
            drainMail();
            assertThat(notificationStatus(id)).as("寄送失敗後保留在待寄").isEqualTo("PENDING");
            assertThat(attempts(id)).isEqualTo(1);
            assertThat(jdbc.sql("SELECT next_attempt_at FROM notifications WHERE id = ?").param(id)
                    .query(java.sql.Timestamp.class).single().toInstant())
                    .as("第一次失敗後 2 分鐘再試").isEqualTo(clock.instant().plus(Duration.ofMinutes(2)));

            drainMail();
            assertThat(attempts(id)).as("還沒到重試時間，不會一直重試").isEqualTo(1);

            clock.advance(Duration.ofMinutes(2).plusSeconds(1));
            drainMail();
            assertThat(attempts(id)).as("到了重試時間再試一次，仍失敗").isEqualTo(2);
            assertThat(notificationStatus(id)).isEqualTo("PENDING");

            // 郵件中斷期間，簽核照常進行
            assertThat(login("2002").post("/api/permits/" + c.id() + "/approve", Map.of("version", c.version())).status())
                    .isEqualTo(200);
        } finally {
            MAIL.start();
        }
        clock.advance(Duration.ofMinutes(5));
        drainMail();
        assertThat(notificationStatus(id)).isEqualTo("SENT");
        assertThat(attempts(id)).isEqualTo(3);
        assertThat(mailsTo("2002@gatepass.example", c.no() + " 待您簽核")).as("恢復後補寄一次").hasSize(1);
        drainMail();
        assertThat(mailsTo("2002@gatepass.example", c.no() + " 待您簽核")).as("不會重複寄").hasSize(1);
    }

    private int attempts(long id) {
        return jdbc.sql("SELECT attempts FROM notifications WHERE id = ?").param(id).query(Integer.class).single();
    }

    @Test
    @DisplayName("總務統計：依日期統計申請、核准、出廠、失效與預計出廠數量；依單位彙總")
    void statistics() {
        Api applicant = login("1001");
        Created c = approved(applicant, login("2002"), "統計測試");
        login("3001").post("/api/gate/" + c.id() + "/exit", Map.of("method", "SCAN", "checkedLines", List.of(1, 2)));

        Api ga = login("4002");
        JsonNode stats = ga.get("/api/admin/stats?from=" + clock.today() + "&to=" + clock.today()).json();
        assertThat(stats.get("cards").get("appliedToday").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(stats.get("cards").get("exitedToday").asLong()).isGreaterThanOrEqualTo(1);
        JsonNode day = stats.get("daily").get(0);
        assertThat(day.get("date").asString()).isEqualTo(clock.today().toString());
        assertThat(day.get("applied").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(day.get("approved").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(day.get("exited").asLong()).isGreaterThanOrEqualTo(1);
        boolean hasDept = false;
        for (JsonNode d : stats.get("departments")) {
            hasDept |= d.get("deptName").asString().equals("製造部") && d.get("exited").asLong() >= 1;
        }
        assertThat(hasDept).isTrue();
        assertThat(ga.get("/api/admin/stats?from=2026-01-01&to=2026-12-31").status()).as("期間過長").isEqualTo(422);
    }

    @Test
    @DisplayName("統計與查詢的日期、狀態條件：走索引的區間寫法，結果與逐筆換算日期的定義完全相同")
    void indexedDateAndStatusFiltersMatchPlainDefinitions() {
        // 準備各種情況：今天出廠、紙本補登（出廠日為兩天前）、核准後放到失效、仍在有效期內、待簽核、退回
        Api applicant = login("1001");
        Api manager = login("2002");
        Created exited = approved(applicant, manager, "區間比對－已出廠");
        login("3001").post("/api/gate/" + exited.id() + "/exit", Map.of("method", "SCAN", "checkedLines", List.of(1, 2)));
        Api.Resp paper = applicant.multipart("POST", "/api/paper",
                paperBody("P-RANGE-0001", clock.today().minusDays(2)), scan());
        assertThat(paper.status()).isEqualTo(200);
        manager.post("/api/permits/" + paper.json().get("permit").get("id").asLong() + "/approve",
                Map.of("version", paper.json().get("permit").get("version").asInt()));
        approved(applicant, manager, "區間比對－將失效");
        clock.advance(Duration.ofDays(4)); // 上面那張超過三個日曆天，排程尚未處理（即時判斷為失效）
        approved(applicant, manager, "區間比對－有效期內");
        submit(applicant, "區間比對－待簽核");
        Created returned = submit(applicant, "區間比對－退回");
        manager.post("/api/permits/" + returned.id() + "/return", Map.of("reason", "測試退回", "version", returned.version()));

        Api ga = login("4002");
        java.sql.Timestamp now = java.sql.Timestamp.from(clock.instant());
        LocalDate from = clock.today().minusDays(12);
        LocalDate to = clock.today().plusDays(3);
        String effective = "CASE WHEN status = 'APPROVED' AND expires_at <= ? THEN 'EXPIRED' ELSE status END";

        // 每日統計
        JsonNode stats = ga.get("/api/admin/stats?from=" + from + "&to=" + to).json();
        assertThat(stats.get("daily").size()).isEqualTo(16);
        long sumExpired = 0;
        for (JsonNode day : stats.get("daily")) {
            java.sql.Date d = java.sql.Date.valueOf(day.get("date").asString());
            assertThat(day.get("applied").asLong()).as("申請 " + d).isEqualTo(count(
                    "SELECT count(*) FROM permits WHERE apply_date = ?", d));
            assertThat(day.get("approved").asLong()).as("核准 " + d).isEqualTo(count(
                    "SELECT count(*) FROM permits WHERE source = 'ONLINE' "
                            + "AND (approved_at AT TIME ZONE 'Asia/Taipei')::date = ?", d));
            assertThat(day.get("exited").asLong()).as("出廠 " + d).isEqualTo(count(
                    "SELECT count(*) FROM permits WHERE status = 'EXITED' "
                            + "AND COALESCE(paper_exit_date, (exited_at AT TIME ZONE 'Asia/Taipei')::date) = ?", d));
            long expired = count("SELECT count(*) FROM permits WHERE " + effective + " = 'EXPIRED' "
                    + "AND (expires_at AT TIME ZONE 'Asia/Taipei')::date = ?", now, d);
            assertThat(day.get("expired").asLong()).as("失效 " + d).isEqualTo(expired);
            sumExpired += expired;
            assertThat(day.get("expected").asLong()).as("預計出廠 " + d).isEqualTo(count(
                    "SELECT count(*) FROM permits WHERE source = 'ONLINE' AND expected_exit_date = ? "
                            + "AND status IN ('PENDING', 'APPROVED', 'EXITED')", d));
        }
        assertThat(sumExpired).as("測試資料確實包含失效的單").isGreaterThanOrEqualTo(1);
        JsonNode cards = stats.get("cards");
        assertThat(cards.get("expiredInRange").asLong()).isEqualTo(sumExpired);
        assertThat(cards.get("exitedToday").asLong()).isEqualTo(count(
                "SELECT count(*) FROM permits WHERE status = 'EXITED' "
                        + "AND COALESCE(paper_exit_date, (exited_at AT TIME ZONE 'Asia/Taipei')::date) = ?",
                java.sql.Date.valueOf(clock.today())));
        assertThat(cards.get("awaitingExit").asLong()).isEqualTo(count(
                "SELECT count(*) FROM permits WHERE source = 'ONLINE' AND " + effective + " = 'APPROVED'", now));

        // 經辦工作台的提醒：只算最近 7 天內失效的單
        long recentExpired = count("SELECT count(*) FROM permits WHERE applicant_emp_no = '1001' AND " + effective
                + " = 'EXPIRED' AND expires_at > ?", now, java.sql.Timestamp.from(clock.instant().minus(Duration.ofDays(7))));
        assertThat(recentExpired).isGreaterThanOrEqualTo(1);
        assertThat(applicant.get("/api/dashboard").json().get("recentExpired").asLong()).isEqualTo(recentExpired);

        // 歷史查詢：日期類別
        java.sql.Date f = java.sql.Date.valueOf(clock.today().minusDays(6));
        java.sql.Date t = java.sql.Date.valueOf(clock.today().minusDays(1));
        Map<String, String> plain = Map.of(
                "APPLY", "apply_date BETWEEN ? AND ?",
                "EXPECTED", "expected_exit_date BETWEEN ? AND ?",
                "EXIT", "COALESCE(paper_exit_date, (exited_at AT TIME ZONE 'Asia/Taipei')::date) BETWEEN ? AND ?",
                "EXPIRE", "(expires_at AT TIME ZONE 'Asia/Taipei')::date BETWEEN ? AND ?");
        for (Map.Entry<String, String> e : plain.entrySet()) {
            long expected = count("SELECT count(*) FROM permits WHERE " + e.getValue(), f, t);
            assertThat(ga.get("/api/permits?scope=all&size=1&dateField=" + e.getKey() + "&from=" + f + "&to=" + t)
                    .json().get("total").asLong()).as("日期類別 " + e.getKey()).isEqualTo(expected);
        }
        assertThat(count("SELECT count(*) FROM permits WHERE " + plain.get("EXIT"), f, t))
                .as("區間內確實有出廠的單（含紙本補登）").isGreaterThanOrEqualTo(1);

        // 歷史查詢：狀態（含即時判斷的逾期失效），單選與複選
        for (String st : List.of("PENDING", "APPROVED", "RETURNED", "EXITED", "CANCELLED", "EXPIRED")) {
            assertThat(ga.get("/api/permits?scope=all&size=1&status=" + st).json().get("total").asLong())
                    .as("狀態 " + st).isEqualTo(count("SELECT count(*) FROM permits WHERE " + effective + " = ?", now, st));
        }
        assertThat(ga.get("/api/permits?scope=all&size=1&status=APPROVED,EXPIRED,PENDING").json().get("total").asLong())
                .isEqualTo(count("SELECT count(*) FROM permits WHERE " + effective + " IN ('APPROVED', 'EXPIRED', 'PENDING')",
                        now));

        // 翻頁：每一頁的單號都不重複，筆數加總等於總數
        long total = ga.get("/api/permits?scope=all&size=7").json().get("total").asLong();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (int page = 1; seen.size() < total && page < 200; page++) {
            for (JsonNode row : ga.get("/api/permits?scope=all&size=7&page=" + page).json().get("items")) {
                assertThat(seen.add(row.get("permitNo").asString())).as("單號不應重複出現").isTrue();
            }
        }
        assertThat((long) seen.size()).isEqualTo(total);
    }

    private long count(String sql, Object... args) {
        return jdbc.sql(sql).params(args).query(Long.class).single();
    }

    @Test
    @DisplayName("系統設定：數值有範圍檢核、異動留稽核紀錄；有效天數調整後新核准的單立即適用")
    void settings() {
        Api admin = login("4001");
        assertThat(admin.put("/api/admin/settings", Map.of("permit.validityDays", "0")).status()).isEqualTo(422);
        assertThat(admin.put("/api/admin/settings", Map.of("permit.validityDays", "abc")).status()).isEqualTo(422);
        assertThat(admin.put("/api/admin/settings", Map.of("permit.prefix", "er1")).status()).isEqualTo(422);
        assertThat(admin.put("/api/admin/settings", Map.of("paper.prefix", "ER")).message()).contains("不可與放行單");
        assertThat(admin.put("/api/admin/settings", Map.of("no.such.key", "1")).status()).isEqualTo(400);

        try {
            assertThat(admin.put("/api/admin/settings", Map.of("permit.validityDays", "1")).status()).isEqualTo(200);
            Created c = approved(login("1001"), login("2002"), "有效天數測試");
            JsonNode p = login("1001").get("/api/permits/" + c.id()).json().get("permit");
            assertThat(p.get("expiresAt").asString())
                    .isEqualTo(clock.today().plusDays(2).atStartOfDay(TAIPEI).toInstant().toString());
            JsonNode last = admin.get("/api/admin/audit?action=SETTINGS_CHANGED").json().get("items").get(0);
            assertThat(last.get("detail").get("核准後有效日曆天數").asString()).isEqualTo("3 → 1");
            assertThat(last.get("actorEmpNo").asString()).isEqualTo("4001");
        } finally {
            admin.put("/api/admin/settings", Map.of("permit.validityDays", "3"));
        }
    }

    @Test
    @DisplayName("貨品單位與事由選項由管理員維護：清單外的單位不能送出；新增後立即可用；清單會去除重複與空白")
    @SuppressWarnings("unchecked")
    void unitsAndPurposesAreConfigurable() {
        Api admin = login("4001");
        Api applicant = login("1001");
        Map<String, Object> body = permitBody("單位設定測試");
        ((List<Map<String, Object>>) body.get("items")).get(1).put("unit", "PCS");

        Api.Resp rejected = applicant.post("/api/permits", body);
        assertThat(rejected.status()).isEqualTo(422);
        assertThat(rejected.json().get("fields").get("items[1].unit").asString()).contains("PCS").contains("系統管理員");

        String original = setting(admin, "permit.units");
        assertThat(original).contains("台").contains("條");
        try {
            assertThat(admin.put("/api/admin/settings", Map.of("permit.units", original + ", PCS，PCS ； SET\n")).status())
                    .isEqualTo(200);
            assertThat(setting(admin, "permit.units")).as("統一以頓號分隔並去除重複").isEqualTo(original + "、PCS、SET");
            List<String> units = new ArrayList<>();
            applicant.get("/api/meta").json().get("units").forEach(u -> units.add(u.asString()));
            assertThat(units).contains("PCS", "SET").doesNotHaveDuplicates();
            assertThat(applicant.post("/api/permits", body).status()).as("新增單位後立即可用").isEqualTo(200);
            JsonNode last = admin.get("/api/admin/audit?action=SETTINGS_CHANGED").json().get("items").get(0);
            assertThat(last.get("detail").get("貨品單位").asString()).endsWith("PCS、SET");
        } finally {
            admin.put("/api/admin/settings", Map.of("permit.units", original));
        }
        assertThat(applicant.post("/api/permits", body).status()).as("移除單位後不能再使用").isEqualTo(422);

        assertThat(admin.put("/api/admin/settings", Map.of("permit.units", " 、 ，")).status()).as("不可清空").isEqualTo(422);
        assertThat(admin.put("/api/admin/settings", Map.of("permit.units", "台、" + "長".repeat(21))).status()).isEqualTo(422);
        assertThat(login("4002").put("/api/admin/settings", Map.of("permit.units", "台")).status())
                .as("只有系統管理員可以修改設定").isEqualTo(403);

        String purposes = setting(admin, "permit.purposes");
        try {
            assertThat(admin.put("/api/admin/settings", Map.of("permit.purposes", "出貨、委外加工")).status()).isEqualTo(200);
            assertThat(applicant.get("/api/meta").json().get("purposes").toString()).isEqualTo("[\"出貨\",\"委外加工\"]");
            Map<String, Object> free = permitBody("事由自行輸入");
            free.put("purpose", "展覽結束運回");
            assertThat(applicant.post("/api/permits", free).status()).as("事由仍可自行輸入").isEqualTo(200);
        } finally {
            admin.put("/api/admin/settings", Map.of("permit.purposes", purposes));
        }
    }

    private static String setting(Api admin, String key) {
        for (JsonNode e : admin.get("/api/admin/settings").json()) {
            if (e.get("key").asString().equals(key)) {
                return e.get("value").asString();
            }
        }
        throw new AssertionError("找不到設定 " + key);
    }

    @Test
    @DisplayName("授權管理：指派警衛、總務、紙本補登授權立即生效並留紀錄；至少保留一位系統管理員")
    void accessManagement() {
        Api admin = login("4001");
        Api staff = login("1003");
        assertThat(staff.get("/api/gate/overview").status()).isEqualTo(403);
        assertThat(admin.put("/api/admin/users/1003/access", Map.of("roles", List.of("GUARD"),
                "canPaperBackfill", true)).status()).isEqualTo(200);
        // 不必重新登入，下一個請求就生效
        assertThat(staff.get("/api/gate/overview").status()).isEqualTo(200);
        assertThat(staff.get("/api/auth/session").json().get("user").get("canPaperBackfill").asBoolean()).isTrue();
        admin.put("/api/admin/users/1003/access", Map.of("roles", List.of(), "canPaperBackfill", false));
        assertThat(staff.get("/api/gate/overview").status()).isEqualTo(403);

        Api.Resp lastAdmin = admin.put("/api/admin/users/4001/access", Map.of("roles", List.of("GA"),
                "canPaperBackfill", true));
        assertThat(lastAdmin.status()).isEqualTo(409);
        assertThat(lastAdmin.message()).contains("至少要保留一位系統管理員");
        assertThat(admin.put("/api/admin/users/4001/access", Map.of("roles", List.of("HACKER"),
                "canPaperBackfill", true)).status()).isEqualTo(400);
        JsonNode log = admin.get("/api/admin/audit?action=ACCESS_CHANGED").json().get("items").get(0);
        assertThat(log.get("detail").get("對象").asString()).contains("1003");
        assertThat(Arrays.asList("GUARD", "")).contains(log.get("detail").path("原角色").asString(""));
    }
}
