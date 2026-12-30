package tw.gatepass.permit;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tw.gatepass.audit.AuditService;
import tw.gatepass.audit.AuditService.Actor;
import tw.gatepass.common.ApiException;
import tw.gatepass.common.Texts;
import tw.gatepass.notify.NotificationService;
import tw.gatepass.permit.PermitDtos.Detail;
import tw.gatepass.permit.PermitDtos.ItemInput;
import tw.gatepass.permit.PermitDtos.PaperInput;
import tw.gatepass.permit.PermitDtos.Permit;
import tw.gatepass.permit.PermitDtos.PermitInput;
import tw.gatepass.settings.SettingsService;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;

/**
 * 放行單狀態機（需求規格書第 5 章）。所有狀態轉移都集中在這個類別：
 *
 * <pre>
 *  送審 ──▶ 待簽核 ──核准──▶ 已核准 ──警衛確認──▶ 已出廠
 *             │  ▲             │  │
 *        主管退回 │        警衛退回 └─逾三日曆天─▶ 逾期失效 ──(可設定) 修改重送──▶ 待簽核
 *             ▼  │             ▼
 *             退回 ──修改重送──┘
 *  待簽核／退回／已核准（未出廠） ──經辦撤回或作廢──▶ 撤回／作廢
 *  紙本補登：送審 ──▶ 待簽核 ──主管審核──▶ 已出廠（留存）
 * </pre>
 *
 * 每個轉移都在單一資料庫交易內完成：鎖定單據 → 檢查身分與目前狀態 → 更新 → 寫入稽核軌跡（FR-09）。
 * 任何一步失敗，整筆回復，不會出現「狀態改了但沒有稽核紀錄」的情形。
 */
@Service
public class PermitService {

    private final PermitRepository repo;
    private final DraftRepository drafts;
    private final UserRepository users;
    private final AuditService audit;
    private final NumberService numbers;
    private final SettingsService settings;
    private final NotificationService notify;
    private final Clock clock;
    private final ZoneId zone;

    public PermitService(PermitRepository repo, DraftRepository drafts, UserRepository users, AuditService audit,
                         NumberService numbers, SettingsService settings, NotificationService notify, Clock clock,
                         ZoneId zone) {
        this.repo = repo;
        this.drafts = drafts;
        this.users = users;
        this.audit = audit;
        this.numbers = numbers;
        this.settings = settings;
        this.notify = notify;
        this.clock = clock;
        this.zone = zone;
    }

    /** 伺服器時間，取到微秒（與資料庫 timestamptz 精度一致）。 */
    public Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    public LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), zone);
    }

    // =====================================================================================
    // 讀取與權限
    // =====================================================================================

    /**
     * 資料可見範圍（FR-11）：經辦看自己送的單；主管看本單位；總務／管理員看全部；
     * 警衛只能看已核准與已出廠的單（FR-05：未完成簽核的單據對警衛遮蔽）。
     */
    public boolean canView(Permit p, UserAccount u) {
        if (u.canSeeAll()) {
            return true;
        }
        if (p.applicantEmpNo().equals(u.empNo()) || p.approverEmpNo().equals(u.empNo())) {
            return true;
        }
        if (u.isManager() && Objects.equals(p.deptCode(), u.deptCode())) {
            return true;
        }
        return u.isGuard() && (p.status() == PermitStatus.APPROVED || p.status() == PermitStatus.EXITED);
    }

    /** 目前登入者對這張單可以做的動作；前端依此顯示按鈕，後端各動作仍會再檢查一次。 */
    public List<String> actions(Permit p, UserAccount u) {
        List<String> a = new ArrayList<>();
        boolean applicant = p.applicantEmpNo().equals(u.empNo());
        boolean approver = p.approverEmpNo().equals(u.empNo());
        PermitStatus s = p.status();
        if (applicant) {
            if (s == PermitStatus.RETURNED
                    || (s == PermitStatus.EXPIRED && !p.isPaper() && settings.flag(SettingsService.RESUBMIT_EXPIRED))) {
                a.add("EDIT");
            }
            if (s == PermitStatus.PENDING) {
                a.add("REASSIGN");
            }
            if (s == PermitStatus.PENDING || s == PermitStatus.RETURNED
                    || (s == PermitStatus.APPROVED && !p.isPaper())) {
                a.add("CANCEL");
            }
            if (!p.isPaper()) {
                a.add("COPY");
            }
        }
        if (approver && s == PermitStatus.PENDING) {
            a.add("APPROVE");
            a.add("RETURN");
        }
        if (u.isGuard() && s == PermitStatus.APPROVED && !p.isPaper()) {
            a.add("EXIT");
            a.add("GUARD_RETURN");
        }
        if (printable(p)) {
            a.add("PDF");
        }
        return a;
    }

    /**
     * 放行單 PDF 只在主管核准後才能輸出（需求規格書的作業流程：主管核准 → 輸出 PDF 並列印貼貨）。
     * 已出廠的單可重印留存，版面會加上「已出廠」浮水印，不能再當作出廠憑證。
     */
    public static boolean printable(Permit p) {
        return !p.isPaper() && (p.status() == PermitStatus.APPROVED || p.status() == PermitStatus.EXITED);
    }

    public Permit get(long id) {
        return repo.find(id, now()).orElseThrow(() -> ApiException.notFound("找不到這張放行單"));
    }

    public Permit getVisible(long id, UserAccount me) {
        Permit p = get(id);
        if (!canView(p, me)) {
            // 無權檢視時一律回「找不到」，不透露單據是否存在
            throw ApiException.notFound("找不到這張放行單");
        }
        return p;
    }

    public Detail detail(long id, UserAccount me) {
        Permit p = getVisible(id, me);
        return new Detail(p, p.statusLabel(), p.recipientTypeLabel(), actions(p, me), audit.forPermit(id),
                repo.attachments(id));
    }

    private Permit lock(long id) {
        return repo.lock(id, now()).orElseThrow(() -> ApiException.notFound("找不到這張放行單"));
    }

    private static void requireVersion(Permit p, Integer version) {
        if (version != null && version != p.version()) {
            throw ApiException.conflict("這張單據剛剛已被更新（目前狀態：" + p.statusLabel() + "），請重新整理後再操作");
        }
    }

    private static ApiException wrongState(Permit p, String action) {
        return ApiException.conflict("此單目前狀態為「" + p.statusLabel() + "」，無法" + action);
    }

    // =====================================================================================
    // 經辦：送審、修改重送、改派、撤回／作廢
    // =====================================================================================

    @Transactional
    public Permit submit(PermitInput in, UserAccount me) {
        requireDept(me);
        LocalDate today = today();
        validateExpectedDate(in.expectedExitDate(), today);
        validateUnits(in.items());
        UserAccount approver = resolveApprover(in.approverEmpNo(), me.deptCode(), me);
        Instant now = now();

        String no = numbers.next(settings.text(SettingsService.PERMIT_PREFIX), today,
                settings.number(SettingsService.SEQ_DIGITS));
        long id = repo.insert(new PermitRepository.NewPermit(no, "ONLINE", me.empNo(), me.name(), me.deptCode(),
                me.deptName(), today, in.expectedExitDate(), in.recipientType(), in.recipientName().trim(),
                Texts.trimToNull(in.recipientPhone()), Texts.trimToNull(in.purpose()), Texts.trimToNull(in.remark()),
                approver.empNo(), approver.name(), approver.managerLevel(), now, null, null, null,
                searchText(no, me.empNo(), me.name(), me.deptName(), in.recipientName(), in.purpose(), in.remark(),
                        null, in.items())));
        repo.replaceItems(id, in.items());

        audit.append(id, no, "SUBMITTED", Actor.of(me, "經辦"), AuditService.detail(
                "核准主管", who(approver),
                "攜出對象", PermitDtos.RECIPIENT_TYPES.get(in.recipientType()) + " " + in.recipientName().trim(),
                "貨品", itemText(in.items()),
                "預計出廠日期", in.expectedExitDate().toString()), now);

        if (in.draftId() != null) {
            drafts.consume(in.draftId(), me.empNo());
        }
        Permit p = get(id);
        notify.permitSubmitted(p);
        return p;
    }

    /** 退回（或可設定的逾期失效）後，經辦修改原單並重新送審；單號不變，送審次數 +1（FR-06）。 */
    @Transactional
    public Permit resubmit(long id, PermitInput in, UserAccount me) {
        Permit p = lock(id);
        requireApplicant(p, me);
        requireVersion(p, in.version());
        if (p.isPaper()) {
            throw ApiException.conflict("紙本補登單請從「紙本補登」頁面修改");
        }
        boolean expiredOk = p.status() == PermitStatus.EXPIRED && settings.flag(SettingsService.RESUBMIT_EXPIRED);
        if (p.status() != PermitStatus.RETURNED && !expiredOk) {
            throw wrongState(p, "修改重送");
        }
        validateExpectedDate(in.expectedExitDate(), today());
        validateUnits(in.items());
        UserAccount approver = resolveApprover(in.approverEmpNo(), p.deptCode(), me);
        Instant now = now();

        repo.resubmit(id, new PermitRepository.Resubmit(in.expectedExitDate(), in.recipientType(),
                in.recipientName().trim(), Texts.trimToNull(in.recipientPhone()), Texts.trimToNull(in.purpose()),
                Texts.trimToNull(in.remark()), approver.empNo(), approver.name(), approver.managerLevel(), now,
                p.deptCode(), p.deptName(), null, null, null,
                searchText(p.permitNo(), p.applicantEmpNo(), p.applicantName(), p.deptName(), in.recipientName(),
                        in.purpose(), in.remark(), null, in.items())));
        repo.replaceItems(id, in.items());

        audit.append(id, p.permitNo(), "RESUBMITTED", Actor.of(me, "經辦"), AuditService.detail(
                "送審次數", p.revision() + 1,
                "原狀態", p.statusLabel(),
                "前次退回原因", p.returnReason(),
                "核准主管", who(approver),
                "貨品", itemText(in.items()),
                "預計出廠日期", in.expectedExitDate().toString()), now);
        Permit updated = get(id);
        notify.permitSubmitted(updated);
        return updated;
    }

    /** 待簽核期間可改派核准人（例如原指定主管請假）。 */
    @Transactional
    public Permit reassign(long id, String approverEmpNo, Integer version, UserAccount me) {
        Permit p = lock(id);
        requireApplicant(p, me);
        requireVersion(p, version);
        if (p.status() != PermitStatus.PENDING) {
            throw wrongState(p, "改派核准人");
        }
        if (p.approverEmpNo().equals(approverEmpNo)) {
            throw ApiException.field("approverEmpNo", "新的核准主管與原本相同");
        }
        UserAccount approver = resolveApprover(approverEmpNo, p.deptCode(), me);
        Instant now = now();
        repo.reassign(id, now, approver.empNo(), approver.name(), approver.managerLevel());
        audit.append(id, p.permitNo(), "REASSIGNED", Actor.of(me, "經辦"), AuditService.detail(
                "原核准主管", p.approverName() + "（" + p.approverEmpNo() + "）", "新核准主管", who(approver)), now);
        Permit updated = get(id);
        notify.permitSubmitted(updated);
        return updated;
    }

    /** 未核准時為「撤回」，已核准但尚未出廠時為「作廢」；兩者都保留紀錄（FR-07）。 */
    @Transactional
    public Permit cancel(long id, String reason, Integer version, UserAccount me) {
        Permit p = lock(id);
        requireApplicant(p, me);
        requireVersion(p, version);
        String why = Texts.trimToNull(reason);
        String action;
        switch (p.status()) {
            case PENDING, RETURNED -> action = "WITHDRAWN";
            case APPROVED -> {
                if (p.isPaper()) {
                    throw wrongState(p, "作廢");
                }
                if (why == null || why.length() < 2) {
                    throw ApiException.field("reason", "作廢已核准的放行單必須填寫原因");
                }
                action = "VOIDED";
            }
            case EXITED -> throw ApiException.conflict("此單已出廠，不可撤回或作廢");
            default -> throw wrongState(p, "撤回或作廢");
        }
        Instant now = now();
        repo.markCancelled(id, now, why);
        audit.append(id, p.permitNo(), action, Actor.of(me, "經辦"),
                AuditService.detail("原狀態", p.statusLabel(), "原因", why), now);
        return get(id);
    }

    // =====================================================================================
    // 主管：核准、退回
    // =====================================================================================

    @Transactional
    public Permit approve(long id, Integer version, UserAccount me) {
        Permit p = lock(id);
        requireApprover(p, me);
        requireVersion(p, version);
        if (p.status() != PermitStatus.PENDING) {
            throw wrongState(p, "核准");
        }
        Instant now = now();
        if (p.isPaper()) {
            Instant exitedAt = p.paperExitDate().atStartOfDay(zone).toInstant();
            repo.markPaperArchived(id, now, exitedAt);
            audit.append(id, p.permitNo(), "PAPER_APPROVED", Actor.of(me, me.managerLevelLabel()),
                    AuditService.detail("紙本單號", p.paperSerial(), "出廠日期", p.paperExitDate().toString()), now);
        } else {
            Instant expiresAt = expiryOf(now);
            repo.markApproved(id, now, expiresAt);
            audit.append(id, p.permitNo(), "APPROVED", Actor.of(me, me.managerLevelLabel()),
                    AuditService.detail("有效期限", Texts.dateTime(expiresAt.minusSeconds(1), zone)), now);
        }
        Permit updated = get(id);
        notify.permitApproved(updated);
        return updated;
    }

    @Transactional
    public Permit returnByManager(long id, String reason, Integer version, UserAccount me) {
        Permit p = lock(id);
        requireApprover(p, me);
        requireVersion(p, version);
        if (p.status() != PermitStatus.PENDING) {
            throw wrongState(p, "退回");
        }
        String why = requireReason(reason, "退回必須填寫原因，讓經辦知道要修改什麼");
        Instant now = now();
        repo.markReturned(id, now, "MANAGER", why);
        audit.append(id, p.permitNo(), "MANAGER_RETURNED", Actor.of(me, me.managerLevelLabel()),
                AuditService.detail("原因", why), now);
        Permit updated = get(id);
        notify.permitReturned(updated, "主管 " + me.name() + " ", why);
        return updated;
    }

    /**
     * 有效期限（FR-08）：核准當日不計，往後第 N 個日曆天結束前有效。
     * 例：N=3，12/29 任何時間核准 → 有效至 1/1 23:59:59，1/2 00:00:00 起失效。
     */
    Instant expiryOf(Instant approvedAt) {
        int days = settings.number(SettingsService.VALIDITY_DAYS);
        return LocalDate.ofInstant(approvedAt, zone).plusDays(days + 1L).atStartOfDay(zone).toInstant();
    }

    // =====================================================================================
    // 警衛：查詢、確認出廠、退回
    // =====================================================================================

    public record GateLookup(boolean found, boolean viewable, boolean canExit, String status, String statusLabel,
                             String tone, String message, Permit permit) {}

    /** 掃碼或輸入單號查詢（FR-04）。未完成簽核的單據只回報狀態，不提供內容（FR-05）。 */
    public GateLookup lookup(String rawNumber) {
        String number = rawNumber == null ? "" : rawNumber.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (number.isEmpty() || number.length() > 50) {
            return new GateLookup(false, false, false, null, null, "error", "請掃描條碼或輸入放行單單號", null);
        }
        Permit p = repo.findByNumber(number, now()).orElse(null);
        if (p == null) {
            return new GateLookup(false, false, false, null, null, "error",
                    "查無此單號「" + number + "」，請確認條碼或輸入內容", null);
        }
        String st = p.status().name();
        String label = p.statusLabel();
        return switch (p.status()) {
            case APPROVED -> new GateLookup(true, true, true, st, label, "success",
                    "已核准，請逐項核對貨品與數量後確認出廠（有效至 "
                            + Texts.dateTime(p.expiresAt().minusSeconds(1), zone) + "）", p);
            case EXITED -> new GateLookup(true, true, false, st, label, "warning",
                    p.isPaper()
                            ? "紙本補登單，已於 " + p.paperExitDate() + " 出廠（僅供查詢）"
                            : "此單已於 " + Texts.dateTime(p.exitedAt(), zone) + " 由 " + p.exitedByName()
                            + " 確認出廠，不可重複放行", p);
            case PENDING -> new GateLookup(true, false, false, st, label, "error",
                    "此單尚未經主管核准，不得放行", null);
            case RETURNED -> new GateLookup(true, false, false, st, label, "error",
                    "此單已被退回，尚未重新核准，不得放行", null);
            case CANCELLED -> new GateLookup(true, false, false, st, label, "error",
                    "此單已撤回／作廢，不得放行", null);
            case EXPIRED -> new GateLookup(true, false, false, st, label, "error",
                    "此單已逾期失效（有效期限 " + Texts.dateTime(p.expiresAt().minusSeconds(1), zone)
                            + "），不得放行，請經辦重新申請", null);
        };
    }

    @Transactional
    public Permit confirmExit(long id, Integer version, String method, List<Integer> checkedLines, UserAccount guard) {
        Permit p = lock(id);
        requireVersion(p, version);
        if (p.isPaper()) {
            throw ApiException.conflict("紙本補登單僅供查詢，不需確認出廠");
        }
        if (p.status() == PermitStatus.EXITED) {
            throw ApiException.conflict("此單已於 " + Texts.dateTime(p.exitedAt(), zone) + " 由 " + p.exitedByName()
                    + " 確認出廠，不可重複放行");
        }
        if (p.status() == PermitStatus.EXPIRED) {
            throw ApiException.conflict("此單已逾期失效，不得放行");
        }
        if (p.status() != PermitStatus.APPROVED) {
            throw wrongState(p, "放行");
        }
        Set<Integer> checked = checkedLines == null ? Set.of() : new HashSet<>(checkedLines);
        List<Integer> missing = p.items().stream().map(PermitDtos.Item::lineNo).filter(n -> !checked.contains(n))
                .toList();
        if (!missing.isEmpty()) {
            throw ApiException.field("checkedLines", "尚有 " + missing.size() + " 項貨品未核對（項次 "
                    + missing.stream().map(String::valueOf).collect(Collectors.joining("、")) + "），請逐項核對後再確認出廠");
        }
        Instant now = now();
        if (!repo.markExited(id, now, guard.empNo(), guard.name())) {
            throw ApiException.conflict("此單狀態已改變，無法放行，請重新查詢");
        }
        String m = normalizeMethod(method);
        repo.insertInspection(id, p.permitNo(), guard.empNo(), guard.name(), m, "EXITED", null,
                Texts.abbreviate(itemText(p), 300), now);
        audit.append(id, p.permitNo(), "EXIT_CONFIRMED", Actor.of(guard, "警衛"), AuditService.detail(
                "查詢方式", "SCAN".equals(m) ? "條碼掃描" : "手動輸入單號",
                "核對結果", p.items().size() + " 項貨品全數相符"), now);
        return get(id);
    }

    /** 貨品與核准單據不符時，警衛退回經辦（FR-06）。 */
    @Transactional
    public Permit returnByGuard(long id, String reason, Integer version, String method, UserAccount guard) {
        Permit p = lock(id);
        requireVersion(p, version);
        if (p.isPaper() || p.status() != PermitStatus.APPROVED) {
            throw wrongState(p, "退回");
        }
        String why = requireReason(reason, "退回必須填寫不符的情形，讓經辦知道要修改什麼");
        Instant now = now();
        repo.markReturned(id, now, "GUARD", why);
        String m = normalizeMethod(method);
        repo.insertInspection(id, p.permitNo(), guard.empNo(), guard.name(), m, "RETURNED", why,
                Texts.abbreviate(itemText(p), 300), now);
        audit.append(id, p.permitNo(), "GUARD_RETURNED", Actor.of(guard, "警衛"),
                AuditService.detail("原因", why), now);
        Permit updated = get(id);
        notify.permitReturned(updated, "警衛 " + guard.name() + " ", why);
        return updated;
    }

    private static String normalizeMethod(String method) {
        return "SCAN".equalsIgnoreCase(method) ? "SCAN" : "MANUAL";
    }

    // =====================================================================================
    // 紙本補登（FR-10）
    // =====================================================================================

    public record Upload(String filename, byte[] data) {}

    @Transactional
    public Permit submitPaper(PaperInput in, List<Upload> files, UserAccount me) {
        requirePaperGrant(me);
        String serial = in.paperSerial().trim().toUpperCase(Locale.ROOT);
        UserRepository.Department dept = validatePaper(in, serial, null, me);
        if (files == null || files.isEmpty()) {
            throw ApiException.field("files", "請上傳紙本放行單的掃描檔或照片");
        }
        UserAccount approver = resolveApprover(in.approverEmpNo(), dept.code(), me);
        LocalDate today = today();
        Instant now = now();

        String no = numbers.next(settings.text(SettingsService.PAPER_PREFIX), today,
                settings.number(SettingsService.SEQ_DIGITS));
        long id = repo.insert(new PermitRepository.NewPermit(no, "PAPER", me.empNo(), me.name(), dept.code(),
                dept.name(), today, in.paperExitDate(), in.recipientType(), in.recipientName().trim(),
                Texts.trimToNull(in.recipientPhone()), Texts.trimToNull(in.purpose()), Texts.trimToNull(in.remark()),
                approver.empNo(), approver.name(), approver.managerLevel(), now, serial, in.paperExitDate(),
                Texts.trimToNull(in.lateReason()),
                searchText(no, me.empNo(), me.name(), dept.name(), in.recipientName(), in.purpose(), in.remark(),
                        serial, in.items())));
        repo.replaceItems(id, in.items());
        List<String> stored = storeFiles(id, files, me, now);

        audit.append(id, no, "PAPER_SUBMITTED", Actor.of(me, "補登人"), AuditService.detail(
                "紙本單號", serial, "出廠日期", in.paperExitDate().toString(), "申請單位", dept.name(),
                "審核主管", who(approver), "貨品", itemText(in.items()), "附件", String.join("；", stored),
                "逾期補登原因", Texts.trimToNull(in.lateReason())), now);
        Permit p = get(id);
        notify.permitSubmitted(p);
        return p;
    }

    @Transactional
    public Permit resubmitPaper(long id, PaperInput in, List<Upload> files, UserAccount me) {
        Permit p = lock(id);
        requireApplicant(p, me);
        requireVersion(p, in.version());
        if (!p.isPaper()) {
            throw ApiException.conflict("這不是紙本補登單");
        }
        if (p.status() != PermitStatus.RETURNED) {
            throw wrongState(p, "修改重送");
        }
        requirePaperGrant(me);
        String serial = in.paperSerial().trim().toUpperCase(Locale.ROOT);
        UserRepository.Department dept = validatePaper(in, serial, id, me);
        UserAccount approver = resolveApprover(in.approverEmpNo(), dept.code(), me);
        Instant now = now();

        repo.resubmit(id, new PermitRepository.Resubmit(in.paperExitDate(), in.recipientType(),
                in.recipientName().trim(), Texts.trimToNull(in.recipientPhone()), Texts.trimToNull(in.purpose()),
                Texts.trimToNull(in.remark()), approver.empNo(), approver.name(), approver.managerLevel(), now,
                dept.code(), dept.name(), serial, in.paperExitDate(), Texts.trimToNull(in.lateReason()),
                searchText(p.permitNo(), p.applicantEmpNo(), p.applicantName(), dept.name(), in.recipientName(),
                        in.purpose(), in.remark(), serial, in.items())));
        repo.replaceItems(id, in.items());
        String attachmentNote = "沿用原附件";
        if (files != null && !files.isEmpty()) {
            repo.deleteAttachments(id);
            attachmentNote = String.join("；", storeFiles(id, files, me, now));
        }
        audit.append(id, p.permitNo(), "PAPER_RESUBMITTED", Actor.of(me, "補登人"), AuditService.detail(
                "送審次數", p.revision() + 1, "前次退回原因", p.returnReason(), "紙本單號", serial,
                "出廠日期", in.paperExitDate().toString(), "審核主管", who(approver),
                "貨品", itemText(in.items()), "附件", attachmentNote), now);
        Permit updated = get(id);
        notify.permitSubmitted(updated);
        return updated;
    }

    private UserRepository.Department validatePaper(PaperInput in, String serial, Long excludeId, UserAccount me) {
        if (!me.canSeeAll() && !Objects.equals(in.deptCode(), me.deptCode())) {
            throw ApiException.field("deptCode", "只能補登自己單位的紙本放行單");
        }
        UserRepository.Department dept = users.department(in.deptCode()).filter(UserRepository.Department::active)
                .orElseThrow(() -> ApiException.field("deptCode", "申請單位不存在"));
        validateUnits(in.items());
        LocalDate today = today();
        if (in.paperExitDate().isAfter(today)) {
            throw ApiException.field("paperExitDate", "出廠日期不可晚於今天");
        }
        if (in.paperExitDate().isBefore(today.minusYears(2))) {
            throw ApiException.field("paperExitDate", "出廠日期不可早於兩年前");
        }
        int deadline = settings.number(SettingsService.PAPER_DEADLINE_DAYS);
        if (in.paperExitDate().isBefore(today.minusDays(deadline)) && Texts.trimToNull(in.lateReason()) == null) {
            throw ApiException.field("lateReason", "出廠日期已超過補登時限（" + deadline + " 天），請填寫逾期補登原因");
        }
        if (repo.paperSerialInUse(serial, excludeId)) {
            throw ApiException.field("paperSerial", "紙本單號 " + serial + " 已經補登過，不可重複補登");
        }
        return dept;
    }

    private static final int MAX_FILE_BYTES = 10 * 1024 * 1024;

    private List<String> storeFiles(long permitId, List<Upload> files, UserAccount me, Instant now) {
        if (files.size() > 5) {
            throw ApiException.field("files", "附件最多 5 個");
        }
        List<String> notes = new ArrayList<>();
        for (Upload f : files) {
            if (f.data().length == 0) {
                throw ApiException.field("files", "附件「" + f.filename() + "」是空檔案");
            }
            if (f.data().length > MAX_FILE_BYTES) {
                throw ApiException.field("files", "附件「" + f.filename() + "」超過 10 MB");
            }
            String type = sniff(f.data());
            if (type == null) {
                throw ApiException.field("files", "附件「" + f.filename() + "」不是 PDF、JPG 或 PNG 檔");
            }
            String name = safeFilename(f.filename());
            String sha = Texts.sha256(f.data());
            repo.insertAttachment(permitId, name, type, f.data(), sha, me.empNo(), now);
            notes.add(name + "（SHA-256 " + sha.substring(0, 12) + "…）");
        }
        return notes;
    }

    /** 以檔案內容開頭的特徵碼判斷類型，不採信副檔名或瀏覽器回報的類型。 */
    static String sniff(byte[] d) {
        if (d.length >= 5 && d[0] == '%' && d[1] == 'P' && d[2] == 'D' && d[3] == 'F' && d[4] == '-') {
            return "application/pdf";
        }
        if (d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (d.length >= 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G'
                && d[4] == 0x0D && d[5] == 0x0A && d[6] == 0x1A && d[7] == 0x0A) {
            return "image/png";
        }
        return null;
    }

    static String safeFilename(String original) {
        String name = original == null ? "" : original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}\"<>:|?*]", "_").trim();
        if (name.isEmpty()) {
            name = "attachment";
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }

    // =====================================================================================
    // 逾期失效（FR-08）
    // =====================================================================================

    /** 把已超過有效期限的「已核准」單據轉為「逾期失效」。由排程每分鐘執行；多台主機不會重複處理同一筆。 */
    @Transactional
    public int expireDue() {
        Instant now = now();
        List<Long> ids = repo.lockDueForExpiry(now, 200);
        for (Long id : ids) {
            Permit p = repo.find(id, now).orElseThrow();
            repo.markExpired(id, now);
            audit.append(id, p.permitNo(), "EXPIRED", Actor.SYSTEM, AuditService.detail(
                    "核准時間", Texts.dateTime(p.approvedAt(), zone),
                    "有效期限", Texts.dateTime(p.expiresAt().minusSeconds(1), zone)), now);
            notify.permitExpired(p);
        }
        return ids.size();
    }

    // =====================================================================================
    // 共用檢查
    // =====================================================================================

    private static void requireDept(UserAccount me) {
        if (me.deptCode() == null) {
            throw ApiException.conflict("您的帳號在 ERP 沒有所屬單位，無法申請放行單，請洽總務單位");
        }
    }

    private static void requireApplicant(Permit p, UserAccount me) {
        if (!p.applicantEmpNo().equals(me.empNo())) {
            throw ApiException.forbidden("只有申請人本人可以執行這個動作");
        }
    }

    private static void requireApprover(Permit p, UserAccount me) {
        if (!p.approverEmpNo().equals(me.empNo())) {
            throw ApiException.forbidden("這張單不是指定給您簽核的");
        }
    }

    private static void requirePaperGrant(UserAccount me) {
        if (!me.canPaperBackfill()) {
            throw ApiException.forbidden("您沒有紙本補登的授權，請洽總務單位");
        }
    }

    private static String requireReason(String reason, String message) {
        String why = Texts.trimToNull(reason);
        if (why == null || why.length() < 2) {
            throw ApiException.field("reason", message);
        }
        return why;
    }

    /** 單位必須是系統設定的貨品單位之一，統計才能依單位加總；清單由系統管理員維護。 */
    private void validateUnits(List<ItemInput> items) {
        List<String> units = settings.items(SettingsService.PERMIT_UNITS);
        for (int i = 0; i < items.size(); i++) {
            String unit = items.get(i).unit().trim();
            if (!units.contains(unit)) {
                throw ApiException.field("items[" + i + "].unit",
                        "單位「" + unit + "」不在可選的單位內，請重新選擇；需要新增單位請洽系統管理員");
            }
        }
    }

    private void validateExpectedDate(LocalDate d, LocalDate today) {
        if (d.isBefore(today)) {
            throw ApiException.field("expectedExitDate", "預計出廠日期不可早於今天（" + today + "）");
        }
        int max = settings.number(SettingsService.MAX_EXPECTED_DAYS);
        if (d.isAfter(today.plusDays(max))) {
            throw ApiException.field("expectedExitDate", "預計出廠日期最晚只能填到 " + today.plusDays(max));
        }
    }

    /** 核准人必須是申請單位內在職的一級或二級主管，且不能是申請人自己（FR-03）。 */
    private UserAccount resolveApprover(String approverEmpNo, String deptCode, UserAccount me) {
        UserAccount a = users.find(approverEmpNo).filter(UserAccount::active)
                .orElseThrow(() -> ApiException.field("approverEmpNo", "指定的核准主管不存在或已停用"));
        if (!a.isManager()) {
            throw ApiException.field("approverEmpNo", a.name() + " 不是一級或二級主管，不能指定為核准人");
        }
        if (!Objects.equals(a.deptCode(), deptCode)) {
            throw ApiException.field("approverEmpNo", "核准主管必須是申請單位內的一級或二級主管");
        }
        if (a.empNo().equals(me.empNo())) {
            throw ApiException.field("approverEmpNo", "不可指定自己為核准主管");
        }
        return a;
    }

    private static String who(UserAccount u) {
        return u.name() + "（" + u.empNo() + "，" + u.managerLevelLabel() + "）";
    }

    static String itemText(List<ItemInput> items) {
        return items.stream()
                .map(i -> i.name().trim() + " " + PermitRepository.plain(i.quantity()).toPlainString() + " " + i.unit().trim())
                .collect(Collectors.joining("、"));
    }

    static String itemText(Permit p) {
        return NotificationService.itemLine(p.items());
    }

    private static String searchText(String no, String empNo, String name, String dept, String recipient,
                                     String purpose, String remark, String paperSerial, List<ItemInput> items) {
        StringBuilder sb = new StringBuilder();
        for (String s : new String[]{no, empNo, name, dept, recipient, purpose, remark, paperSerial}) {
            if (s != null && !s.isBlank()) {
                sb.append(s.trim()).append(' ');
            }
        }
        for (ItemInput i : items) {
            sb.append(i.name().trim()).append(' ');
            if (i.spec() != null && !i.spec().isBlank()) {
                sb.append(i.spec().trim()).append(' ');
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT).trim();
    }

    /** 給控制器使用：把 Map 形式的錯誤轉成 422。 */
    public static ApiException invalid(Map<String, String> fields) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", fields.values().iterator().next(),
                fields);
    }
}
