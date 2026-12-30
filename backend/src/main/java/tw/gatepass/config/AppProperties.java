package tw.gatepass.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 對應 application.yml 的 app.* 設定；啟動時驗證，缺必要設定就直接失敗並指出是哪一項。 */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @NotBlank String timezone,
        List<String> bootstrapAdmins,
        boolean demoData,
        @Valid @NotNull Audit audit,
        @Valid @NotNull Erp erp,
        @Valid @NotNull Directory directory,
        @Valid @NotNull Login login,
        @Valid @NotNull Mail mail,
        @Valid @NotNull Jobs jobs) {

    public record Audit(
            @NotBlank(message = "必須設定 AUDIT_HMAC_KEY（稽核日誌金鑰），可用 openssl rand -hex 32 產生")
            @Size(min = 32, message = "AUDIT_HMAC_KEY 長度至少 32 個字元")
            String hmacKey) {}

    public record Erp(
            @NotBlank String mode,
            String baseUrl,
            String apiKey,
            @NotNull Duration connectTimeout,
            @NotNull Duration readTimeout,
            boolean simulatorApiEnabled,
            String simulatorApiKey) {

        public boolean isHttp() {
            return "http".equalsIgnoreCase(mode);
        }
    }

    public record Directory(@Min(1) int maxFailures, @NotNull Duration lockDuration, String initialPassword) {}

    public record Login(@Min(1) int ipMaxAttempts, @NotNull Duration ipWindow) {}

    public record Mail(boolean enabled, @NotBlank String from, @NotBlank String baseUrl) {}

    public record Jobs(boolean enabled, @NotBlank String weeklyDigestCron, @NotBlank String erpSyncCron,
                       @NotBlank String auditVerifyCron) {}

    public List<String> bootstrapAdminList() {
        return bootstrapAdmins == null ? List.of()
                : bootstrapAdmins.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
