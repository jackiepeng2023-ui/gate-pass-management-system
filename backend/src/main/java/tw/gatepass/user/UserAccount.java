package tw.gatepass.user;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * 登入者（每個請求都從資料庫重新載入，因此停權與角色異動立即生效）。
 * 身分與單位來自 ERP；GUARD／GA／ADMIN 與紙本補登授權由本系統維護。
 */
public record UserAccount(
        String empNo,
        String name,
        String email,
        String deptCode,
        String deptName,
        String title,
        int managerLevel,
        boolean active,
        boolean canPaperBackfill,
        Instant lastLoginAt,
        Set<String> roles) {

    public static final String ROLE_GUARD = "GUARD";
    public static final String ROLE_GA = "GA";
    public static final String ROLE_ADMIN = "ADMIN";

    public boolean isManager() {
        return managerLevel == 1 || managerLevel == 2;
    }

    public boolean isGuard() {
        return roles.contains(ROLE_GUARD);
    }

    public boolean isGa() {
        return roles.contains(ROLE_GA);
    }

    public boolean isAdmin() {
        return roles.contains(ROLE_ADMIN);
    }

    /** 總務或系統管理員：可調閱全部單據。 */
    public boolean canSeeAll() {
        return isGa() || isAdmin();
    }

    public String managerLevelLabel() {
        return switch (managerLevel) {
            case 1 -> "一級主管";
            case 2 -> "二級主管";
            default -> "";
        };
    }

    public List<GrantedAuthority> authorities() {
        List<GrantedAuthority> list = new ArrayList<>();
        list.add(new SimpleGrantedAuthority("ROLE_EMPLOYEE"));
        if (isManager()) {
            list.add(new SimpleGrantedAuthority("ROLE_MANAGER"));
        }
        roles.forEach(r -> list.add(new SimpleGrantedAuthority("ROLE_" + r)));
        if (canPaperBackfill) {
            list.add(new SimpleGrantedAuthority("PAPER_BACKFILL"));
        }
        return list;
    }
}
