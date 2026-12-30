package com.doan.game.controller;

import com.doan.game.DTO.request.CreateReleaseRequest;
import com.doan.game.DTO.request.GamePreviewRequest;
import com.doan.game.DTO.request.RecallReleaseRequest;
import com.doan.game.DTO.request.ReviewDraftRequest;
import com.doan.game.DTO.request.SubmitDraftRequest;
import com.doan.game.DTO.response.ApiResponse;
import com.doan.game.DTO.response.ChapterSummaryResponse;
import com.doan.game.DTO.response.DraftContentResponse;
import com.doan.game.DTO.response.DraftSavedResponse;
import com.doan.game.DTO.response.GamePreviewResponse;
import com.doan.game.DTO.response.DraftSummaryResponse;
import com.doan.game.DTO.response.ReleasePlanResponse;
import com.doan.game.DTO.response.ReleaseSummaryResponse;
import com.doan.game.service.ContentService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import com.doan.game.DTO.response.VoiceSuggestResponse;
import com.doan.game.service.impl.VoiceSuggestService;
import com.doan.game.service.impl.VoiceRenderService;

/**
 * Studio (PR B, 21/10): cổng mở cho ADMIN và ba vai Editor / Reviewer / Manager; ai làm được việc gì thì service
 * tra AccountRole trong DB. Tầng này MỎNG: nhận, gọi service, trả về.
 */
@RestController
@RequestMapping("/api/studio")
@RequiredArgsConstructor
public class StudioController {

    private final ContentService contentService;
    private final VoiceSuggestService voiceSuggestService;
    private final VoiceRenderService voiceRenderService;

    /**
     * Body = nguyên object chương theo khuôn days-1. Lưu đè bản nháp; còn lỗi vẫn lưu, trả trong {@code issues}.
     * {@code baseRevision}: bản đang mở; máy chủ đã khác → 409 / 6015.
     */
    @PutMapping("/chapters/{code}/draft")
    public ApiResponse<DraftSavedResponse> saveDraft(@AuthenticationPrincipal Jwt jwt,
                                                         @PathVariable String code,
                                                         @RequestParam(required = false) Integer baseRevision,
                                                         @RequestBody JsonNode content) {
        return ApiResponse.ok(contentService.saveDraft(currentAccountId(jwt), code.trim().toUpperCase(), baseRevision, content));
    }

    /** Chơi thử nháp đã lưu của cả bốn chương; trả cùng dạng với POST /api/play/choice. Không ghi gì. */
    @PostMapping("/preview")
    public ApiResponse<GamePreviewResponse> preview(@Valid @RequestBody GamePreviewRequest req) {
        return ApiResponse.ok(contentService.preview(req));
    }

    /** Khuôn cảnh days-1 + rules. */
    @GetMapping("/scene-schema")
    public ApiResponse<JsonNode> sceneSchema() {
        return ApiResponse.ok(contentService.sceneSchema());
    }

    /** Nháp mới nhất của một chương KÈM nội dung — Editor sửa tiếp, Reviewer chơi thử. */
    @GetMapping("/chapters/{code}/draft")
    public ApiResponse<DraftContentResponse> draft(@PathVariable String code) {
        return ApiResponse.ok(contentService.draftContent(code.trim().toUpperCase()));
    }

    /**
     * Gợi ý cách đọc cho giọng đọc: câu thoại có người nói của nháp mới nhất, lọc câu dễ đọc sai, gọi AI MỘT lần cho cả chương.
     * Không lưu — người soạn bấm Nhận thì ghi spokenText vào nháp. Không có khoá AI → 409 / 9003; AI lỗi → 502 / 9004.
     */
    @PostMapping("/chapters/{code}/voice/suggest")
    public ApiResponse<VoiceSuggestResponse> suggestVoice(@PathVariable String code) {
        return ApiResponse.ok(voiceSuggestService.suggest(code.trim().toUpperCase()));
    }

    /** Giọng đọc từng câu của nháp mới nhất: READY (có tệp khớp khoá) / MISSING / PENDING (đang chờ máy sinh) / FAILED. */
    @GetMapping("/chapters/{code}/voice")
    public ApiResponse<VoiceRenderService.ChapterVoice> voiceStatus(@PathVariable String code) {
        return ApiResponse.ok(voiceRenderService.status(code.trim().toUpperCase()));
    }

    /** Sinh giọng các câu còn thiếu (câu trùng khoá dùng lại tệp cũ) — xếp hàng rồi gọi GitHub Actions. ADMIN / GAME_EDITOR. */
    @PostMapping("/chapters/{code}/voice")
    public ApiResponse<VoiceRenderService.EnqueueResult> renderVoice(@AuthenticationPrincipal Jwt jwt,
                                                                      @PathVariable String code) {
        return ApiResponse.ok(voiceRenderService.enqueue(currentAccountId(jwt), code.trim().toUpperCase()));
    }

    /**
     * Tải bản thu (mp3 ≤ 5 MB) cho một câu thoại của nháp mới nhất. Trả {@code voice} để FE ghi vào cảnh rồi lưu nháp — BE không
     * tự sửa nháp. Tải lại đúng tệp cũ → cùng kết quả. ADMIN / GAME_EDITOR.
     */
    @PostMapping(value = "/chapters/{code}/voice/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<VoiceRenderService.UploadedVoice> uploadVoice(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                                                     @RequestParam("file") MultipartFile file,
                                                                     @RequestParam("sceneId") String sceneId,
                                                                     @RequestParam(value = "seconds", required = false)
                                                                     BigDecimal seconds) throws IOException {
        return ApiResponse.ok(voiceRenderService.upload(currentAccountId(jwt), code.trim().toUpperCase(), sceneId,
                file.getBytes(), seconds));
    }

    /** Trạng thái nháp mới nhất của mọi chương (không kèm nội dung). */
    @GetMapping("/chapters")
    public ApiResponse<List<DraftSummaryResponse>> listDrafts() {
        return ApiResponse.ok(contentService.listDrafts());
    }

    @PostMapping("/chapters/{code}/submit")
    public ApiResponse<DraftSummaryResponse> submit(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                                    @RequestBody SubmitDraftRequest req) {
        return ApiResponse.ok(contentService.submitDraft(currentAccountId(jwt), code.trim().toUpperCase(), req));
    }

    @PostMapping("/chapters/{code}/withdraw")
    public ApiResponse<DraftSummaryResponse> withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return ApiResponse.ok(contentService.withdrawDraft(currentAccountId(jwt), code.trim().toUpperCase()));
    }

    @PostMapping("/chapters/{code}/review")
    public ApiResponse<DraftSummaryResponse> review(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                                    @RequestBody ReviewDraftRequest req) {
        return ApiResponse.ok(contentService.reviewDraft(currentAccountId(jwt), code.trim().toUpperCase(), req));
    }

    @GetMapping("/releases")
    public ApiResponse<List<ReleaseSummaryResponse>> listReleases() {
        return ApiResponse.ok(contentService.listReleases());
    }

    /** Xem trước bản sắp phát hành: số hiệu BE sẽ tính + các nháp đã duyệt sẽ vào bản. Không ghi gì. */
    @GetMapping("/releases/next")
    public ApiResponse<ReleasePlanResponse> previewRelease(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(contentService.previewRelease(currentAccountId(jwt)));
    }

    @PostMapping("/releases")
    public ApiResponse<ReleaseSummaryResponse> publish(@AuthenticationPrincipal Jwt jwt,
                                                       @RequestBody CreateReleaseRequest req) {
        return ApiResponse.ok(contentService.publish(currentAccountId(jwt), req));
    }

    /** Lùi / tiến bản: đổi con trỏ bản hiện tại, không xoá gì. */
    @PostMapping("/releases/{version}/current")
    public ApiResponse<ReleaseSummaryResponse> setCurrent(@AuthenticationPrincipal Jwt jwt,
                                                          @PathVariable String version) {
        return ApiResponse.ok(contentService.setCurrent(currentAccountId(jwt), version));
    }

    /** Thu hồi bản đang chạy (lý do bắt buộc): lùi về bản cũ hơn chưa thu hồi; bản bị thu hồi không dùng lại được. */
    @PostMapping("/releases/{version}/recall")
    public ApiResponse<ReleaseSummaryResponse> recall(@AuthenticationPrincipal Jwt jwt, @PathVariable String version,
                                                      @RequestBody RecallReleaseRequest req) {
        return ApiResponse.ok(contentService.recall(currentAccountId(jwt), version, req));
    }

    private static UUID currentAccountId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
