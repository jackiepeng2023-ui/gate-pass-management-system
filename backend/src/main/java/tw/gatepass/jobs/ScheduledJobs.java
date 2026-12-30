package tw.gatepass.jobs;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tw.gatepass.audit.AuditService;
import tw.gatepass.directory.DirectoryService;
import tw.gatepass.notify.DigestService;
import tw.gatepass.notify.NotificationService;
import tw.gatepass.permit.PermitService;
import tw.gatepass.user.UserSyncService;

/**
 * 背景排程。每個工作都設計成可在多台主機同時執行而不重複處理：
 * 逾期與寄信以資料列鎖（SKIP LOCKED）分工；每週彙整以 job_runs 的唯一鍵去重。
 */
@Component
@ConditionalOnProperty(prefix = "app.jobs", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ScheduledJobs {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobs.class);

    private final PermitService permits;
    private final NotificationService notifications;
    private final DigestService digest;
    private final UserSyncService sync;
    private final AuditService audit;
    private final DirectoryService directory;
    private final Clock clock;
    private final ZoneId zone;

    public ScheduledJobs(PermitService permits, NotificationService notifications, DigestService digest,
                         UserSyncService sync, AuditService audit, DirectoryService directory, Clock clock,
                         ZoneId zone) {
        this.permits = permits;
        this.notifications = notifications;
        this.digest = digest;
        this.sync = sync;
        this.audit = audit;
        this.directory = directory;
        this.clock = clock;
        this.zone = zone;
    }

    /** 逾期失效（FR-08）：每分鐘把超過有效期限的已核准單據轉為失效。查詢與放行當下另有即時判斷，不依賴排程。 */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT20S")
    public void expirePermits() {
        try {
            int n = permits.expireDue();
            if (n > 0) {
                log.info("逾期失效：{} 張放行單", n);
            }
        } catch (RuntimeException e) {
            log.error("逾期失效排程失敗", e);
        }
    }

    @Scheduled(fixedDelayString = "PT20S", initialDelayString = "PT30S")
    public void dispatchNotifications() {
        try {
            while (notifications.dispatchPending() == 10) {
                // 一次處理一批，直到沒有待寄通知
            }
        } catch (RuntimeException e) {
            log.error("通知寄送排程失敗", e);
        }
    }

    /** 每週逾期彙整（FR-08）：彙整上週一到上週日失效的放行單，通知各單位主管與總務。 */
    @Scheduled(cron = "${app.jobs.weekly-digest-cron}", zone = "${app.timezone}")
    public void weeklyDigest() {
        try {
            LocalDate thisMonday = LocalDate.ofInstant(clock.instant(), zone)
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            LocalDate from = thisMonday.minusDays(7);
            LocalDate to = thisMonday.minusDays(1);
            String period = from.get(IsoFields.WEEK_BASED_YEAR) + "-W"
                    + String.format("%02d", from.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            DigestService.DigestResult r = digest.send(from, to, period, AuditService.Actor.SYSTEM);
            log.info("每週逾期彙整 {}：{}", period, r.alreadyDone() ? "已由其他主機執行" : "失效 " + r.permits() + " 張");
        } catch (RuntimeException e) {
            log.error("每週逾期彙整排程失敗", e);
        }
    }

    @Scheduled(cron = "${app.jobs.erp-sync-cron}", zone = "${app.timezone}")
    public void syncFromErp() {
        try {
            sync.syncAll(AuditService.Actor.SYSTEM);
        } catch (RuntimeException e) {
            log.error("ERP 人員同步排程失敗", e);
        }
    }

    /** 每日驗證稽核雜湊鏈；發現不一致時以 ERROR 記錄，供監控告警。 */
    @Scheduled(cron = "${app.jobs.audit-verify-cron}", zone = "${app.timezone}")
    public void verifyAudit() {
        try {
            AuditService.VerifyResult r = audit.verify();
            if (r.ok()) {
                log.info("稽核日誌驗證通過：{}", r.message());
            } else {
                log.error("稽核日誌驗證失敗：{}", r.message());
            }
            directory.cleanupGuards();
        } catch (RuntimeException e) {
            log.error("稽核日誌驗證排程失敗", e);
        }
    }
}
