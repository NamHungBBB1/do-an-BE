package com.doan.game.controller;

import com.doan.game.DTO.request.BuyAddonRequest;
import com.doan.game.DTO.request.BuyPlanRequest;
import com.doan.game.DTO.response.ApiResponse;
import com.doan.game.DTO.response.PaymentResponse;
import com.doan.game.DTO.response.PaymentStatusResponse;
import com.doan.game.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * Cửa vào HTTP cho thanh toán. Tầng này MỎNG: nhận, gọi service, trả về. Có ruột (02/10), bộ sinh
 * khung giữ nguyên tệp này.
 *
 * Quy ước: subject của JWT là id tài khoản (UUID). Mọi controller cần "tôi là ai" đọc theo cách này.
 */
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private static final Logger log = LoggerFactory.getLogger(PaymentController.class);

    private final PaymentService paymentService;

    @PostMapping
    public ApiResponse<PaymentResponse> createPayment(@AuthenticationPrincipal Jwt jwt,
                                                    @RequestBody BuyPlanRequest req) {
        return ApiResponse.ok(paymentService.createPayment(currentAccountId(jwt), req));
    }

    /** Mua gói slot thêm (pack) — body {kind, packs}; chỉ chủ gói gốc cùng loại. */
    @PostMapping("/addon")
    public ApiResponse<PaymentResponse> createAddonPayment(@AuthenticationPrincipal Jwt jwt,
                                                          @RequestBody BuyAddonRequest req) {
        return ApiResponse.ok(paymentService.createAddonPayment(currentAccountId(jwt), req));
    }

    /**
     * Lịch sử giao dịch của tôi, mới nhất trước. Chỉ trả đơn đã có kết quả (PAID/FAILED); đơn còn
     * PENDING ("chờ thanh toán") là trạng thái nội bộ, không hiện cho người dùng (GV chốt).
     */
    @GetMapping
    public ApiResponse<java.util.List<com.doan.game.DTO.response.TransactionAdminResponse>> listMyPayments(
            @AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(paymentService.listMyTransactions(currentAccountId(jwt), page, size));
    }

    @GetMapping("/{orderCode}")
    public ApiResponse<PaymentStatusResponse> getPayment(@AuthenticationPrincipal Jwt jwt,
                                                          @PathVariable long orderCode) {
        return ApiResponse.ok(paymentService.getPayment(currentAccountId(jwt), orderCode));
    }

    @PostMapping("/{orderCode}/cancel")
    public ApiResponse<Void> cancelPayment(@AuthenticationPrincipal Jwt jwt, @PathVariable long orderCode,
                                         @RequestParam(required = false) String reason) {
        paymentService.cancelPayment(currentAccountId(jwt), orderCode, reason);
        return ApiResponse.ok();
    }

    /**
     * PayOS gọi, không có JWT (SecurityConfig mở đường này). Luôn trả 200: PayOS chỉ coi URL là hợp lệ
     * khi nhận 200, và một lỗi của mình không phải lý do để PayOS gửi đi gửi lại. Đây là chỗ DUY NHẤT
     * controller bắt lỗi — vì giao thức bên kia đòi, không phải để dựng response.
     */
    @PostMapping("/webhook")
    public ApiResponse<Void> handleWebhook(@RequestBody String body) {
        try {
            paymentService.handleWebhook(body);
        } catch (Exception e) {
            log.error("Xử lý webhook PayOS lỗi — vẫn trả 200", e);
        }
        return ApiResponse.ok();
    }

    /** Admin (SecurityConfig). Body tuỳ chọn {"url": "..."}; để trống thì dùng app.payos.webhook-url. */
    @PostMapping("/webhook/confirm")
    public ApiResponse<String> confirmWebhook(@RequestBody(required = false) Map<String, String> body) {
        return ApiResponse.ok(paymentService.confirmWebhook(body == null ? null : body.get("url")));
    }

    private static UUID currentAccountId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
