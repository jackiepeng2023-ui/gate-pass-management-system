package tw.gatepass.paper;

import jakarta.validation.Valid;
import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tw.gatepass.common.ApiException;
import tw.gatepass.common.PageResult;
import tw.gatepass.permit.PermitDtos.Detail;
import tw.gatepass.permit.PermitDtos.PaperInput;
import tw.gatepass.permit.PermitDtos.Permit;
import tw.gatepass.permit.PermitDtos.Summary;
import tw.gatepass.permit.PermitRepository;
import tw.gatepass.permit.PermitService;
import tw.gatepass.user.UserAccount;

/**
 * 例外紙本補登（FR-10）：網路或系統異常期間依紙本流程放行後，由獲授權者補錄實體單號、出廠日期並上傳掃描檔，
 * 送單位主管審核後留存；留存後警衛可用系統單號或紙本單號查詢。
 */
@RestController
@RequestMapping("/api/paper")
public class PaperController {

    private final PermitService service;
    private final PermitRepository repo;
    private final ZoneId zone;

    public PaperController(PermitService service, PermitRepository repo, ZoneId zone) {
        this.service = service;
        this.repo = repo;
        this.zone = zone;
    }

    /** 補登紀錄：總務看全部，其他人看自己補登的。 */
    @GetMapping
    public PageResult<Summary> list(@RequestParam(required = false) String keyword,
                                    @RequestParam(required = false) Integer page,
                                    @RequestParam(required = false) Integer size,
                                    @AuthenticationPrincipal UserAccount me) {
        if (!me.canPaperBackfill() && !me.canSeeAll()) {
            throw ApiException.forbidden("您沒有紙本補登的授權，請洽總務單位");
        }
        return repo.search(new PermitRepository.Criteria(me.canSeeAll() ? "ALL" : "MINE", me.empNo(), me.deptCode(),
                null, "PAPER", null, null, null, keyword, null, null, zone.getId(), PageResult.clampPage(page),
                PageResult.clampSize(size)), service.now());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Detail create(@Valid @RequestPart("data") PaperInput data,
                         @RequestPart(value = "files", required = false) List<MultipartFile> files,
                         @AuthenticationPrincipal UserAccount me) {
        Permit p = service.submitPaper(data, uploads(files), me);
        return service.detail(p.id(), me);
    }

    @PutMapping(value = "/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Detail update(@PathVariable long id, @Valid @RequestPart("data") PaperInput data,
                         @RequestPart(value = "files", required = false) List<MultipartFile> files,
                         @AuthenticationPrincipal UserAccount me) {
        service.resubmitPaper(id, data, uploads(files), me);
        return service.detail(id, me);
    }

    private static List<PermitService.Upload> uploads(List<MultipartFile> files) {
        List<PermitService.Upload> out = new ArrayList<>();
        if (files == null) {
            return out;
        }
        for (MultipartFile f : files) {
            try {
                out.add(new PermitService.Upload(f.getOriginalFilename(), f.getBytes()));
            } catch (IOException e) {
                throw ApiException.badRequest("附件上傳失敗，請重新選擇檔案");
            }
        }
        return out;
    }
}
