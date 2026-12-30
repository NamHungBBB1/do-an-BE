package com.doan.game.controller;

import com.doan.game.DTO.response.ApiResponse;
import com.doan.game.service.impl.GameRunService;
import com.doan.game.DTO.request.GameChoiceRequest;
import com.doan.game.DTO.request.GameDemoRequest;
import com.doan.game.DTO.response.GameRunResponse;
import com.doan.game.DTO.response.GameWalletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Cửa vào HTTP. Tầng này MỎNG: nhận, gọi service, trả về. Không nghiệp vụ.
 *
 * Cổng /api/play/** yêu cầu TYP_SLOT (token SLOT — SecurityConfig chặn theo typ, không theo
 * scope CHILD): token người lớn 403/3004. Slot lấy từ
 * sub của token, FE không gửi slotId / learnerId.
 */
@RestController
@RequestMapping("/api/play")
@RequiredArgsConstructor
public class PlayController {

    private final GameRunService gameRunService;

    /** Bắt đầu game 14 ngày. Đã có lượt thì trả lượt đó. */
    @PostMapping("/run")
    public ApiResponse<GameRunResponse> startRun(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(gameRunService.start(currentSlotId(jwt)));
    }

    /** Bé đang ở đâu; result null khi chưa bắt đầu. Gọi khi mở game và mỗi khi có mạng lại. */
    @GetMapping("/run")
    public ApiResponse<GameRunResponse> currentRun(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(gameRunService.current(currentSlotId(jwt)));
    }

    /** Ví xu của bé: số dư, món mục tiêu và từng lần xu đổi; result null khi chưa bắt đầu. */
    @GetMapping("/wallet")
    public ApiResponse<GameWalletResponse> wallet(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(gameRunService.wallet(currentSlotId(jwt)));
    }

    /** Bé bấm một nút. Gửi lại y nguyên thì vô hại. */
    @PostMapping("/choice")
    public ApiResponse<GameRunResponse> choose(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody GameChoiceRequest req) {
        return ApiResponse.ok(gameRunService.choose(currentSlotId(jwt), req));
    }

    /** Khách chơi thử ngày 1, không cần đăng nhập, không lưu gì. */
    @PostMapping("/demo")
    public ApiResponse<GameRunResponse> demo(@Valid @RequestBody GameDemoRequest req) {
        return ApiResponse.ok(gameRunService.demo(req));
    }

    /** Token SLOT: subject là id slot, KHÔNG phải id tài khoản (trẻ không có tài khoản). */
    private static UUID currentSlotId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

}
