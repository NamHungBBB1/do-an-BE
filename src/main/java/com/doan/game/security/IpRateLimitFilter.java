package com.doan.game.security;

import com.doan.game.DTO.response.ApiResponse;
import com.doan.game.exception.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Giới hạn theo IP cho ba cửa công khai có GỬI MAIL (rà soát 09/10, S-02): /api/auth/register,
 * /api/auth/verify/resend, /api/auth/password/forgot. Không có nó, một vòng for là cạn quota Brevo
 * (tài khoản dùng chung với Kidz) và bảng account đầy tài khoản rác.
 *
 * IP lấy từ phần tử CUỐI của X-Forwarded-For: nginx nối IP thật vào cuối ($proxy_add_x_forwarded_for),
 * phần đầu client tự ghi gì cũng được. Không có header mà gọi từ loopback = gọi nội bộ trên máy chủ
 * (health check, test MockMvc) → không đếm.
 *
 * Sự cố 24/10: VPS nhận request qua đường hầm cloudflared chạy trên chính máy → nginx thấy 127.0.0.1, phần tử cuối
 * luôn là 127.0.0.1 → MỌI người chung một bộ đếm, vài lượt đăng ký là cả hệ thống 429. Phần tử cuối là loopback nghĩa là
 * request đi qua đường hầm → IP thật ở CF-Connecting-IP (Cloudflare tự đặt, client không ghi đè được qua đường hầm).
 * Gọi thẳng vào nginx thì phần tử cuối là IP công khai → giữ như cũ, giả CF-Connecting-IP không có tác dụng.
 *
 * 429 tự gắn header CORS (filter này chạy trước CORS của Security): thiếu header thì trình duyệt chặn phản hồi
 * và FE chỉ thấy "không kết nối được máy chủ" thay vì "thao tác quá nhiều lần".
 *
 * Chạy TRƯỚC Spring Security (HIGHEST_PRECEDENCE): chặn spam trước khi tốn công đọc JWT.
 *
 * ponytail: cửa sổ trượt trong bộ nhớ, một instance; nhiều instance thì chuyển sang Redis.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class IpRateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> MAIL_PATHS = Set.of(
            "/api/auth/register", "/api/auth/verify/resend", "/api/auth/password/forgot");
    /** Khách chơi thử: mỗi lần bấm là một lần gọi nên trần rộng hơn, đếm riêng với cửa gửi mail. */
    private static final String DEMO_PATH = "/api/play/demo";
    /** Quá số IP này thì xoá sạch bảng đếm: mất đếm một lần còn hơn phình bộ nhớ. */
    private static final int MAX_TRACKED_IPS = 50_000;

    private final int limit;
    private final int demoLimit;
    private final Duration window;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final CorsConfigurationSource cors;
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    public IpRateLimitFilter(@Value("${app.ratelimit.mail-per-window:30}") int limit,
                             @Value("${app.ratelimit.demo-per-window:300}") int demoLimit,
                             @Value("${app.ratelimit.window-seconds:900}") long windowSeconds,
                             ObjectMapper mapper, Clock clock,
                             @Qualifier("corsConfigurationSource") CorsConfigurationSource cors) {
        this.limit = limit;
        this.demoLimit = demoLimit;
        this.window = Duration.ofSeconds(windowSeconds);
        this.mapper = mapper;
        this.clock = clock;
        this.cors = cors;
    }

    /**
     * So trên đường đã giải mã, bỏ context path (/finteen ở production) và phần ";..." — như Spring MVC khớp controller.
     * 25/11: so getRequestURI() thô thì /api/auth/password/%66orgot lọt bộ lọc mà vẫn tới controller gửi mail.
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(req);
        return !"POST".equals(req.getMethod()) || !(MAIL_PATHS.contains(path) || DEMO_PATH.equals(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String ip = clientIp(req);
        if (ip == null) {
            chain.doFilter(req, res);
            return;
        }
        boolean demo = DEMO_PATH.equals(UrlPathHelper.defaultInstance.getPathWithinApplication(req));
        long now = clock.millis();
        if (hits.size() > MAX_TRACKED_IPS) {
            hits.clear();
        }
        Deque<Long> q = hits.computeIfAbsent(demo ? "demo " + ip : ip, k -> new ArrayDeque<>());
        boolean allowed;
        synchronized (q) {
            long cutoff = now - window.toMillis();
            while (!q.isEmpty() && q.peekFirst() < cutoff) {
                q.pollFirst();
            }
            allowed = q.size() < (demo ? demoLimit : limit);
            if (allowed) {
                q.addLast(now);
            }
        }
        if (!allowed) {
            ErrorCode ec = ErrorCode.TOO_MANY_REQUESTS;
            CorsConfiguration c = cors.getCorsConfiguration(req);
            String origin = c == null ? null : c.checkOrigin(req.getHeader("Origin"));
            if (origin != null) {
                res.setHeader("Access-Control-Allow-Origin", origin);
                res.addHeader("Vary", "Origin");
            }
            res.setStatus(ec.getStatus().value());
            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
            res.setCharacterEncoding(StandardCharsets.UTF_8.name());
            mapper.writeValue(res.getWriter(), ApiResponse.error(ec.getCode(), ec.getMessage()));
            return;
        }
        chain.doFilter(req, res);
    }

    /** null = nội bộ (loopback, không qua nginx) → không giới hạn. */
    private static String clientIp(HttpServletRequest req) {
        String forwarded = req.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] parts = forwarded.split(",");
            String last = parts[parts.length - 1].trim();
            String cfIp = req.getHeader("CF-Connecting-IP");
            if (isLoopback(last) && cfIp != null && !cfIp.isBlank()) {
                return cfIp.trim();
            }
            return last;
        }
        String addr = req.getRemoteAddr();
        if (addr == null || isLoopback(addr)) {
            return null;
        }
        return addr;
    }

    private static boolean isLoopback(String ip) {
        return ip.equals("127.0.0.1") || ip.equals("0:0:0:0:0:0:0:1") || ip.equals("::1");
    }
}
