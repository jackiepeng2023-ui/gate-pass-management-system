package tw.gatepass.user;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tw.gatepass.audit.AuditService;
import tw.gatepass.config.AppProperties;
import tw.gatepass.erp.ErpClient;

/**
 * ERP 人員、單位同步（FR-12「帳號與員工 ERP 同步」）。
 * 觸發時機：每次登入（該員）、每日排程（全部）、管理員手動（全部）。
 */
@Service
public class UserSyncService {

    private static final Logger log = LoggerFactory.getLogger(UserSyncService.class);

    private final ErpClient erp;
    private final UserRepository users;
    private final AuditService audit;
    private final AppProperties props;

    public UserSyncService(ErpClient erp, UserRepository users, AuditService audit, AppProperties props) {
        this.erp = erp;
        this.users = users;
        this.audit = audit;
        this.props = props;
    }

    public record SyncResult(int departments, int employees, int deactivated) {}

    @Transactional
    public SyncResult syncAll(AuditService.Actor actor) {
        List<ErpClient.Department> depts = erp.departments();
        List<ErpClient.Employee> emps = erp.employees();
        if (emps.isEmpty()) {
            // ERP 回傳空名單多半是介接異常，不可因此把所有人停用
            log.warn("ERP 回傳的員工名單為空，略過本次同步");
            return new SyncResult(0, 0, 0);
        }
        depts.forEach(d -> users.upsertDepartment(d.code(), d.name(), d.active()));
        Set<String> present = new HashSet<>();
        for (ErpClient.Employee e : emps) {
            apply(e);
            present.add(e.employeeNo());
        }
        int deactivated = users.deactivateMissing(present);
        applyBootstrapAdmins();
        SyncResult result = new SyncResult(depts.size(), emps.size(), deactivated);
        audit.append(null, null, "ERP_SYNCED", actor, AuditService.detail("來源", erp.describe(),
                "單位數", result.departments(), "人員數", result.employees(), "停用人數", result.deactivated()));
        log.info("ERP 同步完成：單位 {}、人員 {}、停用 {}", result.departments(), result.employees(), deactivated);
        return result;
    }

    /** 登入成功時以 ERP 回傳的資料更新該員。 */
    @Transactional
    public void syncOne(ErpClient.Employee e) {
        if (e.deptCode() != null && users.department(e.deptCode()).isEmpty()) {
            users.upsertDepartment(e.deptCode(), e.deptName() == null ? e.deptCode() : e.deptName(), true);
        }
        apply(e);
        applyBootstrapAdmins();
    }

    private void apply(ErpClient.Employee e) {
        int level = e.managerLevel() == 1 || e.managerLevel() == 2 ? e.managerLevel() : 0;
        users.upsertUser(e.employeeNo(), e.name(), e.email(), e.deptCode(), e.title(), level, e.active());
    }

    /** 設定檔指定的初始管理員：帳號出現在名單後自動取得系統管理員與總務角色。 */
    private void applyBootstrapAdmins() {
        for (String empNo : props.bootstrapAdminList()) {
            if (users.find(empNo).isPresent()) {
                users.addRole(empNo, UserAccount.ROLE_ADMIN, "BOOTSTRAP");
                users.addRole(empNo, UserAccount.ROLE_GA, "BOOTSTRAP");
            }
        }
    }
}
