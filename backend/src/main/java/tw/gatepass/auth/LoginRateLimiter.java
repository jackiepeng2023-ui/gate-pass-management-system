package tw.gatepass.auth;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tw.gatepass.config.AppProperties;

/**
 * 以來源 IP 限制登入嘗試頻率，減緩對多個帳號輪流猜密碼、或故意鎖住他人帳號的攻擊。
 * 計數存在記憶體，每台主機各自計算；帳號層級的鎖定則在 ERP／員工目錄端，為全域一致。
 */
@Component
public class LoginRateLimiter {

    private final int maxAttempts;
    private final long windowMillis;
    private final Map<String, Deque<Long>> attempts = new ConcurrentHashMap<>();

    public LoginRateLimiter(AppProperties props) {
        this.maxAttempts = props.login().ipMaxAttempts();
        this.windowMillis = props.login().ipWindow().toMillis();
    }

    /** 記錄一次嘗試；超過上限時回傳 false。 */
    public boolean tryAcquire(String ip) {
        long now = System.currentTimeMillis();
        Deque<Long> q = attempts.computeIfAbsent(ip == null ? "unknown" : ip, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > windowMillis) {
                q.pollFirst();
            }
            if (q.size() >= maxAttempts) {
                return false;
            }
            q.addLast(now);
            return true;
        }
    }

    @Scheduled(fixedDelay = 300_000)
    void cleanup() {
        long now = System.currentTimeMillis();
        attempts.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                return e.getValue().isEmpty() || now - e.getValue().peekLast() > windowMillis;
            }
        });
    }
}
