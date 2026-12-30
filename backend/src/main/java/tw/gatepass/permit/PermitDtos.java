package tw.gatepass.permit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import tw.gatepass.audit.AuditService;

/** 放行單的輸入與輸出資料結構。 */
public final class PermitDtos {

    private PermitDtos() {}

    public static final Map<String, String> RECIPIENT_TYPES = Map.of(
            "VENDOR", "廠商", "CUSTOMER", "客戶", "EMPLOYEE", "員工", "OTHER", "其他");

    // ------------------------------------------------------------------ 輸入

    public record ItemInput(
            @NotBlank(message = "請填寫貨品名稱") @Size(max = 100, message = "貨品名稱最多 100 個字") String name,
            @Size(max = 200, message = "規格／型號最多 200 個字") String spec,
            @NotNull(message = "請填寫數量")
            @DecimalMin(value = "0.001", message = "數量必須大於 0")
            @DecimalMax(value = "999999999", message = "數量過大")
            @Digits(integer = 9, fraction = 3, message = "數量最多 9 位整數、3 位小數") BigDecimal quantity,
            @NotBlank(message = "請選擇單位") @Size(max = 20, message = "單位最多 20 個字") String unit,
            @Size(max = 200, message = "貨品備註最多 200 個字") String remark) {}

    public record PermitInput(
            @NotNull(message = "請選擇預計出廠日期") LocalDate expectedExitDate,
            @NotBlank(message = "請選擇攜出對象類別")
            @Pattern(regexp = "VENDOR|CUSTOMER|EMPLOYEE|OTHER", message = "攜出對象類別不正確") String recipientType,
            @NotBlank(message = "請填寫攜出對象名稱") @Size(max = 100, message = "攜出對象名稱最多 100 個字")
            String recipientName,
            @Size(max = 30, message = "聯絡電話最多 30 個字元")
            @Pattern(regexp = "[0-9+()#\\- ]*", message = "聯絡電話只能包含數字與 + - ( ) # 空白") String recipientPhone,
            @Size(max = 100, message = "事由最多 100 個字") String purpose,
            @Size(max = 500, message = "備註最多 500 個字") String remark,
            @NotBlank(message = "請指定核准主管") String approverEmpNo,
            @NotEmpty(message = "至少要有一筆貨品明細") @Size(max = 50, message = "貨品明細最多 50 筆")
            List<@Valid @NotNull ItemInput> items,
            Long draftId,
            Integer version) {}

    /** 紙本補登（FR-10）：除放行單欄位外，另需實體單號、實際出廠日期與掃描附件。 */
    public record PaperInput(
            @NotBlank(message = "請填寫紙本單號") @Size(max = 50, message = "紙本單號最多 50 個字元")
            @Pattern(regexp = "[A-Za-z0-9\\-_/]+", message = "紙本單號只能包含英數字與 - _ /") String paperSerial,
            @NotNull(message = "請選擇出廠日期") LocalDate paperExitDate,
            @Size(max = 500, message = "逾期補登原因最多 500 個字") String lateReason,
            @NotBlank(message = "請選擇申請單位") String deptCode,
            @NotBlank(message = "請選擇攜出對象類別")
            @Pattern(regexp = "VENDOR|CUSTOMER|EMPLOYEE|OTHER", message = "攜出對象類別不正確") String recipientType,
            @NotBlank(message = "請填寫攜出對象名稱") @Size(max = 100, message = "攜出對象名稱最多 100 個字")
            String recipientName,
            @Size(max = 30, message = "聯絡電話最多 30 個字元")
            @Pattern(regexp = "[0-9+()#\\- ]*", message = "聯絡電話只能包含數字與 + - ( ) # 空白") String recipientPhone,
            @Size(max = 100, message = "事由最多 100 個字") String purpose,
            @Size(max = 500, message = "備註最多 500 個字") String remark,
            @NotBlank(message = "請指定審核主管") String approverEmpNo,
            @NotEmpty(message = "至少要有一筆貨品明細") @Size(max = 50, message = "貨品明細最多 50 筆")
            List<@Valid @NotNull ItemInput> items,
            Integer version) {}

    public record ReasonInput(@Size(max = 500, message = "原因最多 500 個字") String reason, Integer version) {}

    public record VersionInput(Integer version) {}

    public record ReassignInput(@NotBlank(message = "請指定核准主管") String approverEmpNo, Integer version) {}

    // ------------------------------------------------------------------ 輸出

    public record Item(int lineNo, String name, String spec, BigDecimal quantity, String unit, String remark) {}

    public record Permit(
            long id, String permitNo, String source, PermitStatus status,
            String applicantEmpNo, String applicantName, String deptCode, String deptName,
            LocalDate applyDate, LocalDate expectedExitDate,
            String recipientType, String recipientName, String recipientPhone, String purpose, String remark,
            String approverEmpNo, String approverName, int approverLevel, int revision,
            Instant submittedAt, Instant approvedAt, Instant expiresAt, Instant exitedAt,
            String exitedByEmpNo, String exitedByName,
            Instant returnedAt, String returnedByRole, String returnReason,
            Instant cancelledAt, String cancelReason,
            String paperSerial, LocalDate paperExitDate, String lateReason,
            int version, List<Item> items) {

        public Permit withItems(List<Item> loaded) {
            return new Permit(id, permitNo, source, status, applicantEmpNo, applicantName, deptCode, deptName,
                    applyDate, expectedExitDate, recipientType, recipientName, recipientPhone, purpose, remark,
                    approverEmpNo, approverName, approverLevel, revision, submittedAt, approvedAt, expiresAt,
                    exitedAt, exitedByEmpNo, exitedByName, returnedAt, returnedByRole, returnReason, cancelledAt,
                    cancelReason, paperSerial, paperExitDate, lateReason, version, loaded);
        }

        public boolean isPaper() {
            return "PAPER".equals(source);
        }

        public String statusLabel() {
            return status.label();
        }

        public String recipientTypeLabel() {
            return RECIPIENT_TYPES.getOrDefault(recipientType, recipientType);
        }

        public String approverLevelLabel() {
            return approverLevel == 1 ? "一級主管" : "二級主管";
        }
    }

    public record Summary(
            long id, String permitNo, String source, PermitStatus status, String statusLabel,
            String applicantEmpNo, String applicantName, String deptName,
            LocalDate applyDate, LocalDate expectedExitDate, String recipientType, String recipientTypeLabel,
            String recipientName, String approverEmpNo, String approverName,
            Instant submittedAt, Instant approvedAt, Instant expiresAt, Instant exitedAt, String exitedByName,
            String returnedByRole, String returnReason, String paperSerial, LocalDate paperExitDate,
            String itemNames, String quantitySummary, int itemCount, int version) {}

    public record AttachmentInfo(long id, String filename, String contentType, int sizeBytes, String sha256,
                                 String uploadedBy, Instant uploadedAt) {}

    /** 單據明細頁：單據內容、目前登入者可執行的動作、簽核歷程、附件。 */
    public record Detail(Permit permit, String statusLabel, String recipientTypeLabel, List<String> actions,
                         List<AuditService.AuditEvent> events, List<AttachmentInfo> attachments) {}
}
