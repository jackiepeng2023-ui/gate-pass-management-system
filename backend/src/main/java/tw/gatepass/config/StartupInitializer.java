package tw.gatepass.config;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tw.gatepass.audit.AuditService;
import tw.gatepass.auth.AuthController;
import tw.gatepass.directory.DirectoryService;
import tw.gatepass.directory.DirectoryService.EmployeeInput;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;
import tw.gatepass.user.UserSyncService;

/**
 * 啟動時的初始化：
 * <ol>
 *   <li>內建員工目錄是空的 → 建立帳號。DEMO_DATA=true 建立示範組織；否則只建立一位系統管理員。</li>
 *   <li>向帳號來源（ERP 或內建目錄）同步一次人員與單位。</li>
 *   <li>DEMO_DATA=true 時，第一次啟動替示範帳號指派警衛、總務等角色。</li>
 * </ol>
 * 初始密碼由環境變數 DIRECTORY_INITIAL_PASSWORD 提供，程式內沒有任何預設密碼。
 */
@Component
public class StartupInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupInitializer.class);

    private final AppProperties props;
    private final DirectoryService directory;
    private final UserSyncService sync;
    private final UserRepository users;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public StartupInitializer(AppProperties props, DirectoryService directory, UserSyncService sync,
                              UserRepository users, JdbcClient jdbc, TransactionTemplate tx) {
        this.props = props;
        this.directory = directory;
        this.sync = sync;
        this.users = users;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** 範例設定檔與示範資料庫使用的稽核金鑰都以此開頭；正式環境啟動時會拒絕，避免忘記更換。 */
    static final String DEMO_KEY_PREFIX = "demo-only-";

    private record Demo(String empNo, String name, String dept, String title, int level) {}

    private static final List<String[]> DEMO_DEPTS = List.of(
            new String[]{"D100", "總務部"}, new String[]{"D200", "製造部"}, new String[]{"D300", "研發部"},
            new String[]{"D400", "資材部"}, new String[]{"D900", "警衛室"});

    private static final List<Demo> DEMO_STAFF = List.of(
            new Demo("1001", "王小明", "D200", "生管專員", 0),
            new Demo("1002", "林雅婷", "D300", "研發工程師", 0),
            new Demo("1003", "張志豪", "D400", "資材管理師", 0),
            new Demo("2001", "陳大華", "D200", "製造部經理", 1),
            new Demo("2002", "李建國", "D200", "生產課課長", 2),
            new Demo("2003", "黃淑芬", "D300", "研發部經理", 1),
            new Demo("2004", "吳俊賢", "D300", "研發課課長", 2),
            new Demo("2005", "劉美玲", "D400", "資材部經理", 1),
            new Demo("3001", "張志明", "D900", "警衛", 0),
            new Demo("3002", "許文雄", "D900", "警衛", 0),
            new Demo("4001", "蔡宜君", "D100", "總務專員", 0),
            new Demo("4002", "周建宏", "D100", "總務部經理", 1));

    @Override
    public void run(ApplicationArguments args) {
        if (!props.demoData() && props.audit().hmacKey().startsWith(DEMO_KEY_PREFIX)) {
            throw new IllegalStateException("正式環境（DEMO_DATA=false）不可使用示範用的 AUDIT_HMAC_KEY。"
                    + "請以 openssl rand -hex 32 產生新的金鑰並妥善保存");
        }
        boolean seededDirectory = false;
        if (AuthController.directoryManaged(props) && directory.isEmpty()) {
            String password = props.directory().initialPassword();
            if (password == null || password.isBlank()) {
                throw new IllegalStateException("員工目錄是空的，需要設定 DIRECTORY_INITIAL_PASSWORD 才能建立初始帳號");
            }
            tx.executeWithoutResult(s -> {
                if (props.demoData()) {
                    DEMO_DEPTS.forEach(d -> directory.saveDepartment(d[0], d[1], true));
                    for (Demo e : DEMO_STAFF) {
                        directory.createEmployee(new EmployeeInput(e.empNo(), e.name(),
                                e.empNo() + "@gatepass.example", e.dept(), e.title(), e.level(), true), password);
                    }
                } else {
                    String admin = props.bootstrapAdminList().isEmpty() ? "admin" : props.bootstrapAdminList().get(0);
                    directory.saveDepartment("ADMIN", "系統管理", true);
                    directory.createEmployee(new EmployeeInput(admin, "系統管理員", null, "ADMIN", "系統管理員", 0, true),
                            password);
                    log.warn("已建立初始系統管理員帳號「{}」，請登入後立即變更密碼", admin);
                }
            });
            seededDirectory = true;
        }

        try {
            if (seededDirectory || users.count() == 0) {
                sync.syncAll(AuditService.Actor.SYSTEM);
            }
        } catch (RuntimeException e) {
            log.error("啟動時無法向帳號來源同步人員資料（{}）；系統仍會啟動，登入時會再同步", e.toString());
        }

        if (props.demoData()) {
            assignDemoRoles();
        } else if (seededDirectory) {
            String admin = props.bootstrapAdminList().isEmpty() ? "admin" : props.bootstrapAdminList().get(0);
            tx.executeWithoutResult(s -> {
                if (users.find(admin).isPresent()) {
                    users.addRole(admin, UserAccount.ROLE_ADMIN, "BOOTSTRAP");
                    users.addRole(admin, UserAccount.ROLE_GA, "BOOTSTRAP");
                }
            });
        }
    }

    /** 示範角色只在第一次指派；之後管理員在畫面上的調整不會被覆蓋。 */
    private void assignDemoRoles() {
        tx.executeWithoutResult(s -> {
            if (users.find("4001").isEmpty()) {
                return;
            }
            int first = jdbc.sql("INSERT INTO app_settings (key, value, updated_by) VALUES ('demo.rolesAssigned', "
                    + "'true', 'SYSTEM') ON CONFLICT DO NOTHING").update();
            if (first == 0) {
                return;
            }
            for (String guard : List.of("3001", "3002")) {
                users.addRole(guard, UserAccount.ROLE_GUARD, "DEMO");
            }
            users.addRole("4001", UserAccount.ROLE_GA, "DEMO");
            users.addRole("4001", UserAccount.ROLE_ADMIN, "DEMO");
            users.addRole("4002", UserAccount.ROLE_GA, "DEMO");
            users.setPaperGrant("4001", true);
            users.setPaperGrant("1001", true);
            log.info("已指派示範帳號角色：警衛 3001、3002；總務 4001、4002；系統管理員 4001；紙本補登授權 4001、1001");
        });
    }
}
