package com.doan.game.controller;

import com.doan.game.DTO.response.ApiResponse;
import com.doan.game.DTO.response.ChapterBatchResponse;
import com.doan.game.DTO.response.RunStateResponse;
import com.doan.game.DTO.request.ChapterBatchRequest;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.service.PlayService;
import com.doan.game.service.impl.GameRunService;
import com.doan.game.DTO.request.GameChoiceRequest;
import com.doan.game.DTO.request.GameDemoRequest;
import com.doan.game.DTO.response.GameRunResponse;
import jakarta.validation.Valid;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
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
 * sub của token, FE không gửi slotId / learnerId. Gói hết hạn vẫn nhận lô (Hưng 03/10).
 */
@RestController
@RequestMapping("/api/play")
@RequiredArgsConstructor
public class PlayController {

    /** Trần body lô (Hưng chốt 12/10): 64 KB — quá thì 413/2003 như quá 100 dòng một mảng. */
    private static final long MAX_BATCH_BYTES = 64 * 1024;
    /** Trần body lô schema: 2 (play-v2.md mục 2). */
    private static final long MAX_BATCH_V2_BYTES = 128 * 1024;

    private final PlayService playService;
    private final ObjectMapper objectMapper;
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

    /**
     * Cuối chương gửi đúng một lô; giữa chương không gửi gì. Gửi lại vô hại. Hai dạng chạy song song (play-v2 mục 11): có trường
     * schema → bản 2 (kiểm chặt, trường lạ 1001); không có → bản 1 y như cũ (trường lạ bỏ qua, FE đang chạy dựa vào đó).
     */
    @PostMapping("/chapter")
    public ApiResponse<ChapterBatchResponse> submitChapterBatch(
            @AuthenticationPrincipal Jwt jwt,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(schema = @Schema(
                    oneOf = {ChapterBatchRequest.class, com.doan.game.DTO.request.ChapterBatchV2Request.class})))
            @RequestBody JsonNode body,
            HttpServletRequest httpReq) {
        // Bản 1 trước đây bind thẳng vào record: body không phải object → 1002 như Spring trả khi không đọc được.
        if (body == null || !body.isObject()) {
            throw new AppException(ErrorCode.MALFORMED_BODY);
        }
        // Content-Length: MockMvc luôn set, client thật có thì mới kiểm được — thiếu thì bỏ qua.
        long length = httpReq.getContentLengthLong();
        if (body.has("schema")) {
            if (length > MAX_BATCH_V2_BYTES) {
                throw new AppException(ErrorCode.BATCH_TOO_LARGE);
            }
            return ApiResponse.ok(playService.submitChapterBatchV2(currentSlotId(jwt), body));
        }
        // Đọc thành record trước rồi mới kiểm trần, đúng thứ tự cũ (Spring bind xong mới vào hàm).
        ChapterBatchRequest req;
        try {
            req = objectMapper.treeToValue(body, ChapterBatchRequest.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new AppException(ErrorCode.MALFORMED_BODY);
        }
        if (length > MAX_BATCH_BYTES) {
            throw new AppException(ErrorCode.BATCH_TOO_LARGE);
        }
        return ApiResponse.ok(playService.submitChapterBatch(currentSlotId(jwt), req));
    }

    /** Bản đồ chương đọc tiến độ; màn dashboard vẫn gọi GET /api/learner/dashboard. */
    @GetMapping("/state")
    public ApiResponse<RunStateResponse> getRunState(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(playService.getRunState(currentSlotId(jwt)));
    }

    /** Token SLOT: subject là id slot, KHÔNG phải id tài khoản (trẻ không có tài khoản). */
    private static UUID currentSlotId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

}
