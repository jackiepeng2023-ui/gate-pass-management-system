package tw.gatepass.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Optional;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tw.gatepass.user.UserAccount;
import tw.gatepass.user.UserRepository;

/**
 * 工作階段只存工號；每個請求依工號從資料庫載入最新的人員狀態與角色，
 * 因此停用帳號或調整權限後，下一個請求立即生效，不必等對方重新登入。
 */
@Component
public class SessionAuthFilter extends OncePerRequestFilter {

    public static final String SESSION_EMP_NO = "EMP_NO";

    private final UserRepository users;

    public SessionAuthFilter(UserRepository users) {
        this.users = users;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !uri.startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(SESSION_EMP_NO) instanceof String empNo) {
            Optional<UserAccount> user = users.find(empNo).filter(UserAccount::active);
            if (user.isPresent()) {
                UserAccount u = user.get();
                SecurityContext ctx = SecurityContextHolder.createEmptyContext();
                ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(u, null, u.authorities()));
                SecurityContextHolder.setContext(ctx);
            } else {
                session.invalidate();
            }
        }
        chain.doFilter(request, response);
    }
}
