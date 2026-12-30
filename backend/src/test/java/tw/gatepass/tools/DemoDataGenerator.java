package tw.gatepass.tools;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tw.gatepass.audit.AuditService;
import tw.gatepass.notify.DigestService;
import tw.gatepass.notify.NotificationService;
import tw.gatepass.permit.PermitService;
import tw.gatepass.support.Api;
import tw.gatepass.support.IntegrationTestBase;

/**
 * 示範資料產生器：以可控制的時鐘，讓示範組織的經辦、主管、警衛、總務「照實際流程」操作約六週，
 * 產生一份有歷史的資料庫，用於展示、教育訓練與驗收。
 *
 * <p>所有資料都經由正式的 HTTP API 與服務產生（不直接寫入資料表），所以單號連續、
 * 簽核歷程完整、稽核雜湊鏈可通過驗證，與正式環境的資料沒有差別。
 *
 * <p>平常執行測試時不會跑；產生方式見 scripts/generate-demo-data.sh。
 */
@EnabledIfEnvironmentVariable(named = "DEMO_GENERATE", matches = "true")
class DemoDataGenerator extends IntegrationTestBase {

    @Autowired
    PermitService permits;

    @Autowired
    DigestService digest;

    @Autowired
    NotificationService notifications;

    private final Random rnd = new Random(20261229L);

    // ------------------------------------------------------------------ 事件佇列（依時間先後執行）

    private record Event(Instant at, long seq, Runnable run) {}

    private final PriorityQueue<Event> queue = new PriorityQueue<>(
            Comparator.comparing(Event::at).thenComparingLong(Event::seq));
    private long seq = 0;
    private Instant end;

    private void at(Instant when, Runnable run) {
        queue.add(new Event(when, seq++, run));
    }

    private static Instant taipei(LocalDate d, LocalTime t) {
        return LocalDateTime.of(d, t).atZone(TAIPEI).toInstant();
    }

    private static boolean workday(LocalDate d) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;
    }

    private static LocalDate nextWorkday(LocalDate d) {
        LocalDate n = d.plusDays(1);
        while (!workday(n)) {
            n = n.plusDays(1);
        }
        return n;
    }

    /** 把時間調整到上班時間內（08:10–17:20）；超過就排到下一個工作日早上。 */
    private Instant inOfficeHours(Instant t) {
        LocalDateTime l = LocalDateTime.ofInstant(t, TAIPEI);
        LocalDate d = l.toLocalDate();
        if (!workday(d) || l.toLocalTime().isAfter(LocalTime.of(17, 20))) {
            d = nextWorkday(d);
            return taipei(d, LocalTime.of(8, 10).plusMinutes(rnd.nextInt(80)).plusSeconds(rnd.nextInt(60)));
        }
        if (l.toLocalTime().isBefore(LocalTime.of(8, 10))) {
            return taipei(d, LocalTime.of(8, 10).plusMinutes(rnd.nextInt(40)).plusSeconds(rnd.nextInt(60)));
        }
        return t;
    }

    private Instant plusMinutes(Instant t, int min, int max) {
        return t.plusSeconds(60L * (min + rnd.nextInt(max - min + 1)) + rnd.nextInt(60));
    }

    // ------------------------------------------------------------------ 每人每天登入一次

    private final Map<String, Api> sessions = new HashMap<>();
    private LocalDate sessionDay;

    private Api as(String empNo) {
        if (!clock.today().equals(sessionDay)) {
            sessions.clear();
            sessionDay = clock.today();
        }
        return sessions.computeIfAbsent(empNo, e -> {
            Api api = new Api(port);
            Api.Resp r = api.post("/api/auth/login", Map.of("employeeNo", e, "password", demoPassword()));
            if (r.status() != 200) {
                throw new IllegalStateException("登入 " + e + " 失敗：" + r.text());
            }
            return api;
        });
    }

    private static String demoPassword() {
        String p = System.getenv("APP_DIRECTORY_INITIAL_PASSWORD");
        return p == null || p.isBlank() ? PASSWORD : p;
    }

    private void drainMail() {
        while (notifications.dispatchPending() > 0) {
            // 把這個時間點產生的通知寄完，寄出時間才會貼近事件時間
        }
    }

    // ------------------------------------------------------------------ 示範內容

    private record Line(String name, String spec, int min, int max, String unit) {}

    private record Template(String type, String recipient, String phone, String purpose, String remark, List<Line> lines) {}

    private record Desk(String empNo, List<String> approvers, List<Template> templates, double perDay) {}

    private static Line line(String name, String spec, int min, int max, String unit) {
        return new Line(name, spec, min, max, unit);
    }

    private static final List<Desk> DESKS = List.of(
            new Desk("1001", List.of("2002", "2002", "2002", "2001"), List.of(
                    new Template("CUSTOMER", "瑞昇電子股份有限公司", "04-2359-1188", "出貨", "隨貨附出貨單與檢驗報告",
                            List.of(line("線束成品", "WH-2208 主線束", 4, 12, "箱"), line("線束成品", "WH-2215 門線束", 2, 8, "箱"))),
                    new Template("CUSTOMER", "立達車電工業", "04-2533-7620", "出貨", "",
                            List.of(line("控制器線組", "CH-118", 200, 800, "條"), line("沖壓端子", "T-110", 2, 6, "箱"))),
                    new Template("VENDOR", "全盛物流有限公司", "04-2350-6677", "出貨", "棧板出貨，請協助堆高機",
                            List.of(line("線束成品", "WH-3301", 1, 4, "棧板"))),
                    new Template("VENDOR", "永進機械工業", "04-2561-4455", "送修", "模具外修，預計兩週後歸還",
                            List.of(line("沖壓模具", "MV-2208-03", 1, 2, "組"))),
                    new Template("VENDOR", "宏遠精密工業", "04-2496-3312", "送修", "",
                            List.of(line("端子壓著機壓著頭", "AP-K2", 1, 3, "件"), line("送料導板", "AP-K2 用", 1, 2, "件"))),
                    new Template("CUSTOMER", "禾新科技", "03-578-2210", "樣品", "客戶承認用樣品",
                            List.of(line("線束樣品", "WH-NEW-07", 5, 30, "條")))), 2.6),
            new Desk("1002", List.of("2004", "2004", "2003"), List.of(
                    new Template("CUSTOMER", "禾新科技", "03-578-2210", "樣品", "附測試報告",
                            List.of(line("試作線束", "RD-P2 版", 3, 15, "條"), line("連接器樣品", "CN-24P", 10, 50, "個"))),
                    new Template("VENDOR", "精測儀器校正中心", "04-2291-8080", "送修", "年度校正",
                            List.of(line("數位示波器", "DSO-X 3024", 1, 1, "台"), line("拉力試驗機荷重元", "500 N", 1, 2, "件"))),
                    new Template("EMPLOYEE", "林雅婷", "0912-345-678", "借用／展示", "客戶端會議使用，隔日歸還",
                            List.of(line("筆記型電腦", "ThinkPad T14", 1, 2, "台"), line("投影機", "EB-1795F", 1, 1, "台"))),
                    new Template("CUSTOMER", "立達車電工業", "04-2533-7620", "樣品", "",
                            List.of(line("防水線束樣品", "RD-W11", 2, 10, "條")))), 1.3),
            new Desk("1003", List.of("2005"), List.of(
                    new Template("VENDOR", "昇陽端子工業", "04-2630-1299", "退貨", "進料檢驗不合格，退回供應商",
                            List.of(line("不良端子", "T-205 批號 1124", 1, 5, "箱"))),
                    new Template("VENDOR", "大綠環保科技", "04-2639-5500", "報廢", "報廢單已核准",
                            List.of(line("廢銅線", "", 80, 400, "公斤"), line("廢塑膠粒", "", 30, 150, "公斤"))),
                    new Template("VENDOR", "全盛物流有限公司", "04-2350-6677", "其他", "歸還周轉容器",
                            List.of(line("空棧板", "木製 110×110", 6, 24, "個"), line("周轉箱", "藍色 60 L", 10, 60, "個"))),
                    new Template("VENDOR", "聯興電線電纜", "04-2681-7733", "退貨", "規格不符",
                            List.of(line("PVC 電線", "AVSS 0.5 sq 紅", 2, 10, "卷")))), 1.2));

    private static final List<String> MANAGER_RETURNS = List.of(
            "數量與出貨通知單不符，請確認後重送", "請補上客戶訂單編號", "攜出對象請寫公司全名", "請在備註補上預計歸還日期");
    private static final List<String> GUARD_RETURNS = List.of(
            "實際數量比單上多 1 箱", "現場有一件貨品未列在單上", "規格與單上不符，請確認");
    private static final List<String> WITHDRAW_REASONS = List.of("客戶改期，暫不出貨", "重複申請", "改併入下一批出貨");
    private static final List<String> VOID_REASONS = List.of("車輛調度取消，本次不出貨", "客戶取消本次交貨");

    private <T> T pick(List<T> list) {
        return list.get(rnd.nextInt(list.size()));
    }

    private Map<String, Object> body(Template t, String approver, LocalDate expected) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("expectedExitDate", expected.toString());
        m.put("recipientType", t.type());
        m.put("recipientName", t.recipient());
        m.put("recipientPhone", t.phone());
        m.put("purpose", t.purpose());
        m.put("remark", t.remark());
        m.put("approverEmpNo", approver);
        List<Map<String, Object>> items = new ArrayList<>();
        int count = 1 + rnd.nextInt(t.lines().size());
        for (Line l : t.lines().subList(0, count)) {
            items.add(item(l.name(), l.spec(), l.min() + rnd.nextInt(l.max() - l.min() + 1), l.unit()));
        }
        m.put("items", items);
        return m;
    }

    private int version(Api api, long id) {
        return api.get("/api/permits/" + id).json().get("permit").get("version").asInt();
    }

    private static boolean ok(Api.Resp r, String what) {
        if (r.status() != 200) {
            System.out.println("  （略過）" + what + "：" + r.status() + " " + r.message());
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 一張放行單的生命週期

    private int created = 0;

    private void submitOne(Desk desk, Instant when) {
        at(when, () -> {
            Template t = pick(desk.templates());
            String approver = pick(desk.approvers());
            LocalDate today = clock.today();
            int r = rnd.nextInt(10);
            LocalDate expected = r < 7 ? today : r < 9 ? nextWorkday(today) : nextWorkday(nextWorkday(today));
            Map<String, Object> body = body(t, approver, expected);
            Api.Resp res = as(desk.empNo()).post("/api/permits", body);
            if (!ok(res, "送審")) {
                return;
            }
            long id = res.json().get("permit").get("id").asLong();
            String no = res.json().get("permit").get("permitNo").asString();
            created++;
            double fate = rnd.nextDouble();
            Instant decide = inOfficeHours(plusMinutes(clock.instant(), 4, 110));
            if (fate < 0.045) {
                at(inOfficeHours(plusMinutes(clock.instant(), 3, 40)), () -> ok(as(desk.empNo()).post(
                        "/api/permits/" + id + "/cancel",
                        Map.of("reason", pick(WITHDRAW_REASONS), "version", version(as(desk.empNo()), id))), "撤回"));
            } else if (fate < 0.12) {
                at(decide, () -> {
                    if (ok(as(approver).post("/api/permits/" + id + "/return",
                            Map.of("reason", pick(MANAGER_RETURNS), "version", version(as(approver), id))), "主管退回")) {
                        resubmit(desk, id, no, body, approver, inOfficeHours(plusMinutes(clock.instant(), 15, 90)), fate);
                    }
                });
            } else {
                approveThenExit(desk, id, no, approver, expected, decide, fate, body);
            }
        });
    }

    private void resubmit(Desk desk, long id, String no, Map<String, Object> body, String approver, Instant when,
                          double fate) {
        at(when, () -> {
            Map<String, Object> next = new LinkedHashMap<>(body);
            LocalDate expected = LocalDate.parse((String) body.get("expectedExitDate"));
            if (expected.isBefore(clock.today())) {
                expected = clock.today();
            }
            next.put("expectedExitDate", expected.toString());
            next.put("remark", (body.get("remark") + "　已依退回意見修正").strip());
            next.put("version", version(as(desk.empNo()), id));
            if (ok(as(desk.empNo()).put("/api/permits/" + id, next), "修改重送")) {
                approveThenExit(desk, id, no, approver, expected, inOfficeHours(plusMinutes(clock.instant(), 5, 60)),
                        0.5, next);
            }
        });
    }

    private void approveThenExit(Desk desk, long id, String no, String approver, LocalDate expected, Instant decide,
                                 double fate, Map<String, Object> body) {
        at(decide, () -> {
            if (!ok(as(approver).post("/api/permits/" + id + "/approve",
                    Map.of("version", version(as(approver), id))), "核准")) {
                return;
            }
            // 經辦收到核准通知後列印放行單
            at(inOfficeHours(plusMinutes(clock.instant(), 2, 25)),
                    () -> as(desk.empNo()).get("/api/permits/" + id + "/pdf"));

            if (fate >= 0.12 && fate < 0.15) {
                at(inOfficeHours(plusMinutes(clock.instant(), 30, 200)), () -> ok(as(desk.empNo()).post(
                        "/api/permits/" + id + "/cancel",
                        Map.of("reason", pick(VOID_REASONS), "version", version(as(desk.empNo()), id))), "作廢"));
                return;
            }
            if (fate >= 0.15 && fate < 0.195) {
                return; // 核准後一直沒出廠：三個日曆天後自動失效
            }
            LocalDate day = expected.isBefore(clock.today()) ? clock.today() : expected;
            Instant gate = taipei(day, LocalTime.of(9, 0).plusMinutes(rnd.nextInt(470)).plusSeconds(rnd.nextInt(60)));
            if (!gate.isAfter(clock.instant().plusSeconds(600))) {
                gate = plusMinutes(clock.instant(), 12, 70);
            }
            gate = inOfficeHours(gate);
            String guard = rnd.nextInt(3) == 0 ? "3002" : "3001";
            boolean guardReturns = fate >= 0.195 && fate < 0.235;
            at(gate, () -> {
                Api g = as(guard);
                String method = rnd.nextInt(100) < 86 ? "SCAN" : "MANUAL";
                JsonNode found = g.get("/api/gate/lookup?no=" + no).json();
                if (!found.path("canExit").asBoolean(false)) {
                    System.out.println("  （略過）" + no + " 到大門時已不能放行：" + found.path("message").asString(""));
                    return;
                }
                int ver = found.get("permit").get("version").asInt();
                if (guardReturns) {
                    if (ok(g.post("/api/gate/" + id + "/return",
                            Map.of("reason", pick(GUARD_RETURNS), "version", ver, "method", method)), "警衛退回")) {
                        resubmit(desk, id, no, body, approver, inOfficeHours(plusMinutes(clock.instant(), 20, 120)), 0.5);
                    }
                    return;
                }
                List<Integer> lines = new ArrayList<>();
                found.get("permit").get("items").forEach(i -> lines.add(i.get("lineNo").asInt()));
                ok(g.post("/api/gate/" + id + "/exit", Map.of("version", ver, "method", method, "checkedLines", lines)),
                        "確認出廠");
            });
        });
    }

    // ------------------------------------------------------------------ 紙本補登（系統異常日）

    private byte[] paperScan(String serial, LocalDate date, String dept, String applicant, String recipient,
                             List<Map<String, Object>> items, String manager, String guard) {
        try (InputStream regular = getClass().getResourceAsStream("/fonts/NotoSansTC-Regular.ttf");
             InputStream bold = getClass().getResourceAsStream("/fonts/NotoSansTC-Bold.ttf")) {
            Font fr = Font.createFont(Font.TRUETYPE_FONT, regular);
            Font fb = Font.createFont(Font.TRUETYPE_FONT, bold);
            int w = 1240;
            int h = 874;
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(250, 248, 242));
            g.fillRect(0, 0, w, h);
            g.setColor(new Color(60, 60, 60));
            g.setStroke(new BasicStroke(3));
            g.drawRect(40, 40, w - 80, h - 80);
            g.setFont(fb.deriveFont(42f));
            g.drawString("出 廠 放 行 單（紙本三聯單）", 300, 120);
            g.setFont(fr.deriveFont(26f));
            g.setColor(new Color(170, 40, 40));
            g.drawString("No. " + serial, w - 330, 118);
            Color label = new Color(70, 70, 70);
            Color ink = new Color(20, 30, 110);
            String[][] rows = {
                    {"申請單位", dept, "申請人", applicant},
                    {"攜出對象", recipient, "出廠日期", date.getYear() + " 年 " + date.getMonthValue() + " 月 " + date.getDayOfMonth() + " 日"}};
            int y = 170;
            g.setStroke(new BasicStroke(2));
            for (String[] r : rows) {
                g.setColor(new Color(90, 90, 90));
                g.drawLine(60, y, w - 60, y);
                g.setColor(label);
                g.drawString(r[0], 80, y + 42);
                g.drawString(r[2], 700, y + 42);
                g.setColor(ink);
                g.drawString(r[1], 240, y + 42);
                g.drawString(r[3], 860, y + 42);
                y += 64;
            }
            g.setColor(new Color(90, 90, 90));
            g.drawLine(60, y, w - 60, y);
            g.setColor(label);
            g.drawString("項次", 80, y + 42);
            g.drawString("貨品名稱", 200, y + 42);
            g.drawString("規格／型號", 600, y + 42);
            g.drawString("數量", 900, y + 42);
            g.drawString("單位", 1020, y + 42);
            y += 64;
            int n = 1;
            for (Map<String, Object> it : items) {
                g.setColor(new Color(90, 90, 90));
                g.drawLine(60, y, w - 60, y);
                g.setColor(ink);
                g.drawString(String.valueOf(n++), 96, y + 42);
                g.drawString(String.valueOf(it.get("name")), 200, y + 42);
                g.drawString(String.valueOf(it.get("spec")), 600, y + 42);
                g.drawString(String.valueOf(it.get("quantity")), 910, y + 42);
                g.drawString(String.valueOf(it.get("unit")), 1026, y + 42);
                y += 64;
            }
            g.setColor(new Color(90, 90, 90));
            g.drawLine(60, y, w - 60, y);
            int sy = h - 190;
            String[][] signs = {{"經辦簽章", applicant}, {"單位主管簽章", manager}, {"警衛簽章", guard}};
            int x = 90;
            for (String[] s : signs) {
                g.setFont(fr.deriveFont(24f));
                g.setColor(label);
                g.drawString(s[0], x, sy);
                g.setFont(fb.deriveFont(32f));
                g.setColor(ink);
                g.drawString(s[1], x + 170, sy + 2);
                g.setColor(new Color(90, 90, 90));
                g.drawLine(x, sy + 22, x + 320, sy + 22);
                x += 380;
            }
            g.setFont(fr.deriveFont(19f));
            g.setColor(new Color(120, 120, 120));
            g.drawString("第一聯：警衛室留存　　本圖為示範資料用的示意掃描檔，非真實單據", 80, h - 78);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void paper(Instant when, String clerk, String deptCode, String deptName, String applicantName,
                       String approver, String approverName, String serial, LocalDate exitDate, Template t,
                       String lateReason, Instant approveAt) {
        at(when, () -> {
            Map<String, Object> m = body(t, approver, exitDate);
            m.remove("expectedExitDate");
            m.put("paperSerial", serial);
            m.put("paperExitDate", exitDate.toString());
            m.put("deptCode", deptCode);
            m.put("remark", "系統異常期間依紙本流程放行");
            if (lateReason != null) {
                m.put("lateReason", lateReason);
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) m.get("items");
            byte[] png = paperScan(serial, exitDate, deptName, applicantName, t.recipient(), items, approverName, "張志明");
            Api.Resp r = as(clerk).multipart("POST", "/api/paper", m,
                    List.of(new Api.Part("紙本放行單_" + serial + ".png", "image/png", png)));
            if (!ok(r, "紙本補登 " + serial)) {
                return;
            }
            long id = r.json().get("permit").get("id").asLong();
            at(approveAt, () -> ok(as(approver).post("/api/permits/" + id + "/approve",
                    Map.of("version", version(as(approver), id))), "紙本補登審核"));
        });
    }

    /** 指定結果的放行單：停在待簽核、已核准（已列印、等出廠）或退回（等經辦修改）。 */
    private void inFlight(Desk desk, int template, String approver, LocalDate expected, Instant when, String outcome,
                          String reason) {
        if (when.isAfter(end)) {
            return;
        }
        at(when, () -> {
            Api.Resp res = as(desk.empNo()).post("/api/permits", body(desk.templates().get(template), approver, expected));
            if (!ok(res, "送審")) {
                return;
            }
            created++;
            long id = res.json().get("permit").get("id").asLong();
            Instant decide = plusMinutes(clock.instant(), 6, 22);
            if (outcome.equals("APPROVED")) {
                at(decide, () -> {
                    if (ok(as(approver).post("/api/permits/" + id + "/approve",
                            Map.of("version", version(as(approver), id))), "核准")) {
                        at(plusMinutes(clock.instant(), 2, 9), () -> as(desk.empNo()).get("/api/permits/" + id + "/pdf"));
                    }
                });
            } else if (outcome.equals("RETURNED")) {
                at(decide, () -> ok(as(approver).post("/api/permits/" + id + "/return",
                        Map.of("reason", reason, "version", version(as(approver), id))), "主管退回"));
            }
        });
    }

    // ------------------------------------------------------------------ 產生

    @Test
    @DisplayName("產生示範資料")
    void generate() {
        LocalDate first = clock.today();
        String endText = System.getenv("DEMO_END");
        end = endText == null || endText.isBlank() ? Instant.now() : Instant.parse(endText);
        LocalDate last = LocalDate.ofInstant(end, TAIPEI);
        System.out.println("示範資料期間：" + first + " 到 " + last);

        for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) {
            LocalDate day = d;
            // 每日 00:05：逾期失效排程
            at(taipei(day, LocalTime.of(0, 5)), () -> {
                int n = permits.expireDue();
                if (n > 0) {
                    System.out.println(day + " 逾期失效 " + n + " 張");
                }
            });
            // 每週一 08:00：逾期彙整通知
            if (day.getDayOfWeek() == DayOfWeek.MONDAY && day.isAfter(first)) {
                at(taipei(day, LocalTime.of(8, 0)), () -> {
                    LocalDate from = day.minusDays(7);
                    String period = from.get(IsoFields.WEEK_BASED_YEAR) + "-W"
                            + String.format("%02d", from.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
                    digest.send(from, day.minusDays(1), period, AuditService.Actor.SYSTEM);
                });
            }
            if (!workday(day)) {
                continue;
            }
            for (Desk desk : DESKS) {
                int n = (int) Math.floor(desk.perDay()) + (rnd.nextDouble() < desk.perDay() % 1 ? 1 : 0)
                        + (rnd.nextInt(6) == 0 ? 1 : 0) - (rnd.nextInt(7) == 0 ? 1 : 0);
                for (int i = 0; i < Math.max(0, n); i++) {
                    submitOne(desk, taipei(day, LocalTime.of(8, 20).plusMinutes(rnd.nextInt(500)).plusSeconds(rnd.nextInt(60))));
                }
            }
        }

        // 第二天：系統管理員把紙本補登授權開給資材部的經辦
        at(taipei(nextWorkday(first), LocalTime.of(9, 5, 12)), () -> ok(as("4001").put("/api/admin/users/1003/access",
                Map.of("roles", List.of(), "canPaperBackfill", true)), "開啟紙本補登授權"));

        // 系統異常日（開始後第四週的週四）：下午網路中斷，當天以紙本放行；隔天補登。另有一張晚了十幾天才補登。
        LocalDate outage = first.plusDays(21);
        while (outage.getDayOfWeek() != DayOfWeek.THURSDAY) {
            outage = outage.plusDays(1);
        }
        String y = String.valueOf(outage.getYear());
        if (outage.plusDays(12).isBefore(last)) {
            LocalDate next = outage.plusDays(1);
            paper(taipei(next, LocalTime.of(9, 12, 20)), "1001", "D200", "製造部", "王小明", "2002", "李建國",
                    "P-" + y + "-0031", outage, DESKS.get(0).templates().get(0), null, taipei(next, LocalTime.of(10, 3, 41)));
            paper(taipei(next, LocalTime.of(9, 20, 5)), "1001", "D200", "製造部", "王小明", "2002", "李建國",
                    "P-" + y + "-0032", outage, DESKS.get(0).templates().get(2), null, taipei(next, LocalTime.of(10, 5, 12)));
            paper(taipei(next, LocalTime.of(11, 2, 48)), "1003", "D400", "資材部", "張志豪", "2005", "劉美玲",
                    "P-" + y + "-0033", outage, DESKS.get(2).templates().get(2), null, taipei(next, LocalTime.of(13, 40, 9)));
            LocalDate lateDay = outage.plusDays(12);
            paper(taipei(lateDay, LocalTime.of(14, 15, 33)), "4001", "D300", "研發部", "蔡宜君（代研發部補登）", "2004", "吳俊賢",
                    "P-" + y + "-0034", outage, DESKS.get(1).templates().get(0), "紙本單遺留在警衛室，月中盤點時才發現",
                    taipei(lateDay, LocalTime.of(15, 2, 17)));
        }

        // 最後一個工作日下午：留下各種「進行中」的單，登入後每個角色都有待辦可以操作
        LocalDate lastDay = last;
        while (!workday(lastDay)) {
            lastDay = lastDay.minusDays(1);
        }
        LocalDate soon = nextWorkday(lastDay);
        inFlight(DESKS.get(0), 0, "2002", soon, taipei(lastDay, LocalTime.of(14, 6, 31)), "APPROVED", null);
        inFlight(DESKS.get(0), 2, "2002", lastDay, taipei(lastDay, LocalTime.of(14, 48, 9)), "APPROVED", null);
        inFlight(DESKS.get(0), 3, "2002", soon, taipei(lastDay, LocalTime.of(15, 21, 50)), "RETURNED", "請在備註補上預計歸還日期");
        inFlight(DESKS.get(0), 1, "2002", soon, taipei(lastDay, LocalTime.of(16, 2, 14)), "PENDING", null);
        inFlight(DESKS.get(0), 5, "2001", soon, taipei(lastDay, LocalTime.of(16, 37, 45)), "PENDING", null);
        inFlight(DESKS.get(1), 0, "2004", soon, taipei(lastDay, LocalTime.of(15, 10, 3)), "APPROVED", null);
        inFlight(DESKS.get(1), 2, "2004", soon, taipei(lastDay, LocalTime.of(16, 20, 27)), "PENDING", null);
        inFlight(DESKS.get(2), 1, "2005", soon, taipei(lastDay, LocalTime.of(15, 44, 18)), "APPROVED", null);
        inFlight(DESKS.get(2), 3, "2005", nextWorkday(soon), taipei(lastDay, LocalTime.of(16, 51, 2)), "PENDING", null);

        // 一次帳號鎖定與解除：資材部同仁休假回來記錯密碼
        LocalDate lockDay = outage.plusDays(4);
        if (lockDay.isBefore(last)) {
            at(taipei(lockDay, LocalTime.of(8, 2, 10)), () -> {
                Api a = new Api(port);
                for (int i = 0; i < 4; i++) {
                    a.post("/api/auth/login", Map.of("employeeNo", "1003", "password", "holiday-forgot-" + i));
                    clock.advance(Duration.ofSeconds(20));
                }
            });
            at(taipei(lockDay, LocalTime.of(8, 16, 45)),
                    () -> ok(as("4001").post("/api/admin/users/1003/unlock", Map.of()), "解除鎖定"));
        }

        int done = 0;
        while (!queue.isEmpty() && !queue.peek().at().isAfter(end)) {
            Event e = queue.poll();
            clock.advanceTo(e.at());
            e.run().run();
            drainMail();
            done++;
        }
        clock.advanceTo(end);

        // 目前還在進行中的工作：各經辦的草稿與常用範本
        saveDraft("1001", "瑞昇電子每週出貨", true, DESKS.get(0).templates().get(0));
        saveDraft("1001", "永進機械模具外修", false, DESKS.get(0).templates().get(3));
        saveDraft("1002", "儀器年度校正", true, DESKS.get(1).templates().get(1));
        saveDraft("1003", "大綠環保廢料清運", true, DESKS.get(2).templates().get(1));
        drainMail();

        AuditService.VerifyResult verify = audit().verify();
        System.out.println("示範資料完成：執行 " + done + " 個事件，放行單 " + created + " 張；" + verify.message());
        if (!verify.ok()) {
            throw new IllegalStateException("稽核雜湊鏈驗證失敗：" + verify.message());
        }
        jdbc.sql("SELECT status, count(*) FROM permits GROUP BY status ORDER BY status")
                .query((rs, i) -> rs.getString(1) + "=" + rs.getLong(2)).list().forEach(System.out::println);
    }

    @Autowired
    AuditService auditService;

    private AuditService audit() {
        return auditService;
    }

    private void saveDraft(String empNo, String title, boolean template, Template t) {
        Map<String, Object> payload = body(t, DESKS.stream().filter(d -> d.empNo().equals(empNo)).findFirst()
                .orElseThrow().approvers().get(0), clock.today());
        ok(as(empNo).post("/api/drafts", Map.of("title", title, "template", template, "payload", payload)), "草稿");
    }
}
