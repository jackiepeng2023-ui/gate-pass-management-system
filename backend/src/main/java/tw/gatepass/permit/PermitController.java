package tw.gatepass.permit;

import jakarta.validation.Valid;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.gatepass.audit.AuditService;
import tw.gatepass.common.ApiException;
import tw.gatepass.common.PageResult;
import tw.gatepass.common.Texts;
import tw.gatepass.pdf.BarcodeSvg;
import tw.gatepass.pdf.PdfService;
import tw.gatepass.permit.PermitDtos.Detail;
import tw.gatepass.permit.PermitDtos.Permit;
import tw.gatepass.permit.PermitDtos.PermitInput;
import tw.gatepass.permit.PermitDtos.ReasonInput;
import tw.gatepass.permit.PermitDtos.ReassignInput;
import tw.gatepass.permit.PermitDtos.Summary;
import tw.gatepass.permit.PermitDtos.VersionInput;
import tw.gatepass.settings.SettingsService;
import tw.gatepass.user.UserAccount;

/** 放行單：申請、查詢、簽核、PDF 與條碼。 */
@RestController
@RequestMapping("/api")
public class PermitController {

    /** CSV 一次最多匯出的筆數。 */
    static final int EXPORT_MAX_ROWS = 20_000;

    private static final Set<String> STATUS_CODES = Set.of("PENDING", "APPROVED", "RETURNED", "EXITED", "CANCELLED",
            "EXPIRED");

    private final PermitService service;
    private final PermitRepository repo;
    private final DraftRepository drafts;
    private final PdfService pdf;
    private final AuditService audit;
    private final SettingsService settings;
    private final TransactionTemplate tx;
    private final ZoneId zone;

    public PermitController(PermitService service, PermitRepository repo, DraftRepository drafts, PdfService pdf,
                            AuditService audit, SettingsService settings, TransactionTemplate tx, ZoneId zone) {
        this.service = service;
        this.repo = repo;
        this.drafts = drafts;
        this.pdf = pdf;
        this.audit = audit;
        this.settings = settings;
        this.tx = tx;
        this.zone = zone;
    }

    // ------------------------------------------------------------------ 工作台

    /** recentExpired：最近 7 天內失效、還沒處理的單（用來提醒經辦；更早的不再提醒）。 */
    public record Dashboard(Map<String, Long> counts, long drafts, List<Summary> recent, long approvalsPending,
                            long gateAwaiting, long recentExpired) {}

    @GetMapping("/dashboard")
    public Dashboard dashboard(@AuthenticationPrincipal UserAccount me) {
        Instant now = service.now();
        PageResult<Summary> recent = repo.search(new PermitRepository.Criteria("MINE", me.empNo(), me.deptCode(),
                null, null, null, null, null, null, null, null, zone.getId(), 1, 8), now);
        return new Dashboard(repo.countByStatus("MINE", me.empNo(), now), drafts.countOf(me.empNo()),
                recent.items(), me.isManager() ? repo.countPendingFor(me.empNo()) : 0,
                me.isGuard() ? repo.countAwaitingExit(now) : 0,
                repo.countRecentlyExpired(me.empNo(), now, now.minus(java.time.Duration.ofDays(7))));
    }

    // ------------------------------------------------------------------ 查詢（FR-11：依角色限定範圍）

    private PermitRepository.Criteria criteria(String scope, String status, String source, String dateField,
                                               LocalDate from, LocalDate to, String keyword, String permitNo,
                                               String approver, Integer page, Integer size, UserAccount me) {
        String sc = scope == null ? "MINE" : scope.toUpperCase();
        switch (sc) {
            case "MINE" -> { }
            case "APPROVER", "DEPT" -> {
                if (!me.isManager()) {
                    throw ApiException.forbidden("只有單位主管可以查詢本單位或經手簽核的單據");
                }
            }
            case "ALL" -> {
                if (!me.canSeeAll()) {
                    throw ApiException.forbidden("只有總務單位可以查詢全部單據");
                }
            }
            default -> throw ApiException.badRequest("查詢範圍不正確");
        }
        List<String> statuses = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            for (String s : status.split(",")) {
                String code = s.trim().toUpperCase();
                if (!STATUS_CODES.contains(code)) {
                    throw ApiException.badRequest("狀態代碼不正確：" + s);
                }
                statuses.add(code);
            }
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.field("from", "起始日期不可晚於結束日期");
        }
        String df = dateField == null ? "APPLY" : dateField.toUpperCase();
        if (!Set.of("APPLY", "EXPECTED", "EXIT", "EXPIRE").contains(df)) {
            throw ApiException.badRequest("日期類別不正確");
        }
        String src = source == null || source.isBlank() ? null : source.toUpperCase();
        if (src != null && !Set.of("ONLINE", "PAPER").contains(src)) {
            throw ApiException.badRequest("來源不正確");
        }
        return new PermitRepository.Criteria(sc, me.empNo(), me.deptCode(), statuses, src, df, from, to, keyword,
                permitNo, approver, zone.getId(), PageResult.clampPage(page), PageResult.clampSize(size));
    }

    @GetMapping("/permits")
    public PageResult<Summary> search(@RequestParam(required = false) String scope,
                                      @RequestParam(required = false) String status,
                                      @RequestParam(required = false) String source,
                                      @RequestParam(required = false) String dateField,
                                      @RequestParam(required = false) LocalDate from,
                                      @RequestParam(required = false) LocalDate to,
                                      @RequestParam(required = false) String keyword,
                                      @RequestParam(required = false) String permitNo,
                                      @RequestParam(required = false) String approver,
                                      @RequestParam(required = false) Integer page,
                                      @RequestParam(required = false) Integer size,
                                      @AuthenticationPrincipal UserAccount me) {
        return repo.search(criteria(scope, status, source, dateField, from, to, keyword, permitNo, approver, page,
                size, me), service.now());
    }

    /** 匯出查詢結果為 CSV（UTF-8 含 BOM，Excel 可直接開啟）；範圍限制與畫面查詢相同。 */
    @GetMapping("/permits/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String scope,
                                         @RequestParam(required = false) String status,
                                         @RequestParam(required = false) String source,
                                         @RequestParam(required = false) String dateField,
                                         @RequestParam(required = false) LocalDate from,
                                         @RequestParam(required = false) LocalDate to,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(required = false) String permitNo,
                                         @RequestParam(required = false) String approver,
                                         @AuthenticationPrincipal UserAccount me) {
        Instant now = service.now();
        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append(String.join(",", "單號", "來源", "狀態", "申請日期", "申請人", "工號", "申請單位", "攜出對象類別", "攜出對象",
                "貨品", "數量合計", "核准主管", "核准時間", "有效期限", "預計出廠日期", "出廠時間", "放行警衛", "退回原因",
                "紙本單號")).append("\r\n");
        int page = 1;
        long written = 0;
        while (true) {
            PermitRepository.Criteria c = criteria(scope, status, source, dateField, from, to, keyword, permitNo,
                    approver, page, 100, me);
            PageResult<Summary> result = repo.search(c, now);
            if (result.total() > EXPORT_MAX_ROWS) {
                // 寧可請使用者縮小範圍，也不要悄悄只匯出一部分
                throw ApiException.field("from", "符合條件的放行單有 " + result.total() + " 筆，超過一次匯出的上限 "
                        + EXPORT_MAX_ROWS + " 筆，請縮小日期範圍後分次匯出");
            }
            for (Summary s : result.items()) {
                boolean paper = "PAPER".equals(s.source());
                sb.append(String.join(",", csv(s.permitNo()), csv(paper ? "紙本補登" : "線上申請"),
                        csv(s.statusLabel()), csv(String.valueOf(s.applyDate())), csv(s.applicantName()),
                        csv(s.applicantEmpNo()), csv(s.deptName()), csv(s.recipientTypeLabel()),
                        csv(s.recipientName()), csv(s.itemNames()), csv(s.quantitySummary()),
                        csv(s.approverName()), csv(Texts.dateTime(s.approvedAt(), zone)),
                        csv(s.expiresAt() == null ? "" : Texts.dateTime(s.expiresAt().minusSeconds(1), zone)),
                        csv(String.valueOf(s.expectedExitDate())),
                        csv(paper ? String.valueOf(s.paperExitDate()) : Texts.dateTime(s.exitedAt(), zone)),
                        csv(s.exitedByName()), csv(s.returnReason()), csv(s.paperSerial()))).append("\r\n");
                written++;
            }
            if (result.items().size() < 100) {
                break;
            }
            page++;
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''"
                        + URLEncoder.encode("放行單查詢_" + service.today() + ".csv", StandardCharsets.UTF_8))
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** CSV 欄位跳脫；以 = + - @ 開頭的內容前面加單引號，避免試算表把它當公式執行。 */
    static String csv(String v) {
        if (v == null || v.equals("null")) {
            return "";
        }
        String s = v;
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    // ------------------------------------------------------------------ 申請與簽核

    @PostMapping("/permits")
    public Detail submit(@Valid @RequestBody PermitInput in, @AuthenticationPrincipal UserAccount me) {
        Permit p = service.submit(in, me);
        return service.detail(p.id(), me);
    }

    @GetMapping("/permits/{id}")
    public Detail detail(@PathVariable long id, @AuthenticationPrincipal UserAccount me) {
        return service.detail(id, me);
    }

    @PutMapping("/permits/{id}")
    public Detail resubmit(@PathVariable long id, @Valid @RequestBody PermitInput in,
                           @AuthenticationPrincipal UserAccount me) {
        service.resubmit(id, in, me);
        return service.detail(id, me);
    }

    @PostMapping("/permits/{id}/reassign")
    public Detail reassign(@PathVariable long id, @Valid @RequestBody ReassignInput in,
                           @AuthenticationPrincipal UserAccount me) {
        service.reassign(id, in.approverEmpNo(), in.version(), me);
        return service.detail(id, me);
    }

    @PostMapping("/permits/{id}/cancel")
    public Detail cancel(@PathVariable long id, @Valid @RequestBody ReasonInput in,
                         @AuthenticationPrincipal UserAccount me) {
        service.cancel(id, in.reason(), in.version(), me);
        return service.detail(id, me);
    }

    @PostMapping("/permits/{id}/approve")
    public Detail approve(@PathVariable long id, @RequestBody VersionInput in,
                          @AuthenticationPrincipal UserAccount me) {
        service.approve(id, in.version(), me);
        return service.detail(id, me);
    }

    @PostMapping("/permits/{id}/return")
    public Detail returnIt(@PathVariable long id, @Valid @RequestBody ReasonInput in,
                           @AuthenticationPrincipal UserAccount me) {
        service.returnByManager(id, in.reason(), in.version(), me);
        return service.detail(id, me);
    }

    // ------------------------------------------------------------------ PDF、條碼、附件

    @GetMapping("/permits/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable long id, @RequestParam(defaultValue = "false") boolean download,
                                      @AuthenticationPrincipal UserAccount me) {
        Permit p = service.getVisible(id, me);
        if (p.isPaper()) {
            throw ApiException.conflict("紙本補登單沒有系統放行單 PDF，請查看掃描附件");
        }
        if (!PermitService.printable(p)) {
            throw ApiException.conflict("此單目前狀態為「" + p.statusLabel() + "」，主管核准後才能列印放行單");
        }
        Instant now = service.now();
        byte[] bytes = pdf.render(p, settings.text(SettingsService.COMPANY_NAME), me.name() + "（" + me.empNo() + "）",
                now);
        tx.executeWithoutResult(s -> audit.append(p.id(), p.permitNo(), "PDF_GENERATED",
                AuditService.Actor.of(me, "使用者"),
                AuditService.detail("單據狀態", p.statusLabel(), "方式", download ? "下載" : "開啟列印"), now));
        String filename = URLEncoder.encode("出廠放行單_" + p.permitNo() + ".pdf", StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        (download ? "attachment" : "inline") + "; filename*=UTF-8''" + filename)
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PDF)
                .body(bytes);
    }

    @GetMapping(value = "/permits/{id}/barcode.svg", produces = "image/svg+xml")
    public ResponseEntity<String> barcode(@PathVariable long id, @AuthenticationPrincipal UserAccount me) {
        Permit p = service.getVisible(id, me);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.valueOf("image/svg+xml")).body(BarcodeSvg.code128(p.permitNo()));
    }

    @GetMapping("/attachments/{attachmentId}")
    public ResponseEntity<byte[]> attachment(@PathVariable long attachmentId,
                                             @AuthenticationPrincipal UserAccount me) {
        PermitRepository.AttachmentData a = repo.attachmentData(attachmentId)
                .orElseThrow(() -> ApiException.notFound("找不到附件"));
        service.getVisible(a.permitId(), me);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename*=UTF-8''"
                        + URLEncoder.encode(a.filename(), StandardCharsets.UTF_8).replace("+", "%20"))
                .header("X-Content-Type-Options", "nosniff")
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.valueOf(a.contentType()))
                .body(a.data());
    }

    static List<String> split(String csv) {
        return csv == null || csv.isBlank() ? List.of() : Arrays.stream(csv.split(",")).map(String::trim).toList();
    }
}
