package tw.gatepass.permit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tw.gatepass.common.ApiException;
import tw.gatepass.user.UserAccount;

/** 我的草稿（FR-01）：只有本人看得到、改得到自己的草稿。 */
@RestController
@RequestMapping("/api/drafts")
public class DraftController {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_DRAFTS = 100;
    private static final int MAX_PAYLOAD_CHARS = 20_000;

    public record DraftInput(
            @NotBlank(message = "請填寫草稿名稱") @Size(max = 100, message = "草稿名稱最多 100 個字") String title,
            boolean template,
            @NotNull(message = "缺少草稿內容") JsonNode payload) {}

    public record DraftView(long id, String title, boolean template, JsonNode payload, Instant createdAt,
                            Instant updatedAt) {}

    private final DraftRepository repo;
    private final Clock clock;

    public DraftController(DraftRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    private static DraftView view(DraftRepository.Draft d) {
        return new DraftView(d.id(), d.title(), d.template(), JSON.readTree(d.payloadJson()), d.createdAt(),
                d.updatedAt());
    }

    private static String payloadOf(DraftInput in) {
        if (!in.payload().isObject()) {
            throw ApiException.badRequest("草稿內容格式不正確");
        }
        String json = in.payload().toString();
        if (json.length() > MAX_PAYLOAD_CHARS) {
            throw ApiException.badRequest("草稿內容過大");
        }
        return json;
    }

    @GetMapping
    public List<DraftView> list(@AuthenticationPrincipal UserAccount me) {
        return repo.listOf(me.empNo()).stream().map(DraftController::view).toList();
    }

    @GetMapping("/{id}")
    public DraftView get(@PathVariable long id, @AuthenticationPrincipal UserAccount me) {
        return repo.find(id, me.empNo()).map(DraftController::view)
                .orElseThrow(() -> ApiException.notFound("找不到這份草稿"));
    }

    @PostMapping
    public DraftView create(@Valid @RequestBody DraftInput in, @AuthenticationPrincipal UserAccount me) {
        if (repo.countOf(me.empNo()) >= MAX_DRAFTS) {
            throw ApiException.conflict("草稿最多保存 " + MAX_DRAFTS + " 份，請先刪除不需要的草稿");
        }
        long id = repo.insert(me.empNo(), in.title().trim(), in.template(), payloadOf(in), clock.instant());
        return get(id, me);
    }

    @PutMapping("/{id}")
    public DraftView update(@PathVariable long id, @Valid @RequestBody DraftInput in,
                            @AuthenticationPrincipal UserAccount me) {
        if (!repo.update(id, me.empNo(), in.title().trim(), in.template(), payloadOf(in), clock.instant())) {
            throw ApiException.notFound("找不到這份草稿");
        }
        return get(id, me);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id, @AuthenticationPrincipal UserAccount me) {
        if (!repo.delete(id, me.empNo())) {
            throw ApiException.notFound("找不到這份草稿");
        }
        return Map.of("ok", true);
    }
}
