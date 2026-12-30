package tw.gatepass.gate;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.gatepass.common.PageResult;
import tw.gatepass.permit.PermitDtos.Summary;
import tw.gatepass.permit.PermitRepository;
import tw.gatepass.permit.PermitService;
import tw.gatepass.user.UserAccount;

/**
 * 警衛出廠查驗（FR-04、FR-05、FR-06）。整個控制器限警衛角色。
 * 條碼槍在系統眼中就是鍵盤：掃描後輸入單號並送出 Enter，與手動輸入走同一個查詢。
 */
@RestController
@RequestMapping("/api/gate")
@PreAuthorize("hasRole('GUARD')")
public class GateController {

    public record ExitInput(Integer version, String method, List<Integer> checkedLines) {}

    public record GuardReturnInput(@Size(max = 500, message = "原因最多 500 個字") String reason, Integer version,
                                   String method) {}

    public record Overview(long awaitingCount, List<Summary> awaiting, List<PermitRepository.Inspection> recent) {}

    private final PermitService service;
    private final PermitRepository repo;
    private final ZoneId zone;

    public GateController(PermitService service, PermitRepository repo, ZoneId zone) {
        this.service = service;
        this.repo = repo;
        this.zone = zone;
    }

    @GetMapping("/lookup")
    public PermitService.GateLookup lookup(@RequestParam("no") String number) {
        return service.lookup(number);
    }

    /** 警衛只看得到「已核准且尚未出廠」的放行單與數量，以及近期查驗紀錄。 */
    @GetMapping("/overview")
    public Overview overview(@AuthenticationPrincipal UserAccount me) {
        Instant now = service.now();
        PageResult<Summary> awaiting = repo.search(new PermitRepository.Criteria("ALL", me.empNo(), me.deptCode(),
                List.of("APPROVED"), "ONLINE", null, null, null, null, null, null, zone.getId(), 1, 50), now);
        return new Overview(repo.countAwaitingExit(now), awaiting.items(), repo.recentInspections(20));
    }

    @PostMapping("/{id}/exit")
    public PermitService.GateLookup exit(@PathVariable long id, @RequestBody ExitInput in,
                                         @AuthenticationPrincipal UserAccount me) {
        var p = service.confirmExit(id, in.version(), in.method(), in.checkedLines(), me);
        return service.lookup(p.permitNo());
    }

    @PostMapping("/{id}/return")
    public PermitService.GateLookup returnIt(@PathVariable long id, @Valid @RequestBody GuardReturnInput in,
                                             @AuthenticationPrincipal UserAccount me) {
        var p = service.returnByGuard(id, in.reason(), in.version(), in.method(), me);
        return service.lookup(p.permitNo());
    }
}
