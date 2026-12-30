package tw.gatepass.permit;

import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.gatepass.auth.AuthController;
import tw.gatepass.common.ApiException;
import tw.gatepass.config.AppProperties;
import tw.gatepass.erp.ErpClient;
import tw.gatepass.settings.SettingsService;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;

/** 畫面需要的共用資料：選項清單、業務規則參數、可指定的核准主管。 */
@RestController
@RequestMapping("/api")
public class MetaController {

    public record Option(String code, String label) {}

    public record PublicMeta(String systemName, String companyName, int lockMaxFailures, long lockHours) {}

    public record Meta(String systemName, String companyName, String timezone, String accountSource,
                       boolean directoryManaged, boolean mailEnabled, List<Option> statuses,
                       List<Option> recipientTypes, List<String> units, List<String> purposes, int validityDays,
                       int maxExpectedDays, int paperDeadlineDays, boolean allowResubmitExpired) {}

    public record Approver(String empNo, String name, String title, int managerLevel, String managerLevelLabel) {}

    private static final String SYSTEM_NAME = "出廠放行單電子化作業系統";

    private final SettingsService settings;
    private final AppProperties props;
    private final ErpClient erp;
    private final UserRepository users;

    public MetaController(SettingsService settings, AppProperties props, ErpClient erp, UserRepository users) {
        this.settings = settings;
        this.props = props;
        this.erp = erp;
        this.users = users;
    }

    /** 登入頁使用，不需登入；只提供公司名稱與鎖定規則說明。 */
    @GetMapping("/meta/public")
    public PublicMeta publicMeta() {
        return new PublicMeta(SYSTEM_NAME, settings.text(SettingsService.COMPANY_NAME),
                props.directory().maxFailures(), props.directory().lockDuration().toHours());
    }

    @GetMapping("/meta")
    public Meta meta() {
        List<Option> statuses = java.util.Arrays.stream(PermitStatus.values())
                .map(s -> new Option(s.name(), s.label())).toList();
        List<Option> types = List.of("VENDOR", "CUSTOMER", "EMPLOYEE", "OTHER").stream()
                .map(c -> new Option(c, PermitDtos.RECIPIENT_TYPES.get(c))).toList();
        return new Meta(SYSTEM_NAME, settings.text(SettingsService.COMPANY_NAME), props.timezone(), erp.describe(),
                AuthController.directoryManaged(props), props.mail().enabled(), statuses, types,
                settings.items(SettingsService.PERMIT_UNITS), settings.items(SettingsService.PERMIT_PURPOSES),
                settings.number(SettingsService.VALIDITY_DAYS),
                settings.number(SettingsService.MAX_EXPECTED_DAYS),
                settings.number(SettingsService.PAPER_DEADLINE_DAYS),
                settings.flag(SettingsService.RESUBMIT_EXPIRED));
    }

    /**
     * 可指定的核准主管（FR-03）：申請單位內在職的一級、二級主管，不含本人。
     * 一般申請只能查自己單位；紙本補登時，總務可代其他單位補登，因此可查指定單位。
     */
    @GetMapping("/approvers")
    public List<Approver> approvers(@RequestParam(required = false) String deptCode,
                                    @AuthenticationPrincipal UserAccount me) {
        String dept = deptCode == null || deptCode.isBlank() ? me.deptCode() : deptCode;
        if (dept == null) {
            return List.of();
        }
        if (!dept.equals(me.deptCode()) && !me.canSeeAll()) {
            throw ApiException.forbidden("只能查詢自己單位的主管");
        }
        return users.managersOf(dept).stream().filter(u -> !u.empNo().equals(me.empNo()))
                .map(u -> new Approver(u.empNo(), u.name(), u.title(), u.managerLevel(), u.managerLevelLabel()))
                .toList();
    }

    @GetMapping("/departments")
    public List<UserRepository.Department> departments(@AuthenticationPrincipal UserAccount me) {
        if (me.canSeeAll()) {
            return users.departments();
        }
        return users.departments().stream().filter(d -> d.code().equals(me.deptCode())).toList();
    }

    @GetMapping("/ping")
    public Map<String, Object> ping() {
        return Map.of("ok", true);
    }
}
