package com.doan.game.controller;

import com.doan.game.DTO.request.ArchiveSettingsRequest;
import com.doan.game.DTO.response.ApiResponse;
import com.doan.game.DTO.response.ArchiveSettingsPreviewResponse;
import com.doan.game.DTO.response.ArchiveSettingsResponse;
import com.doan.game.service.ArchiveService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Thời hạn tự dọn tệp (03/12, spec build/spec-don-tep-chinh-thoi-han-2026-12-03.md mục 2.4): chỉ ADMIN (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/archive-settings")
@RequiredArgsConstructor
public class ArchiveSettingsController {

    private final ArchiveService archiveService;

    @GetMapping
    public ApiResponse<ArchiveSettingsResponse> get() {
        return ApiResponse.ok(archiveService.settings());
    }

    @PostMapping("/preview")
    public ApiResponse<ArchiveSettingsPreviewResponse> preview(@RequestBody(required = false) ArchiveSettingsRequest req) {
        return ApiResponse.ok(archiveService.previewSettings(req));
    }

    @PutMapping
    public ApiResponse<ArchiveSettingsResponse> update(@AuthenticationPrincipal Jwt jwt,
                                                       @RequestBody(required = false) ArchiveSettingsRequest req) {
        return ApiResponse.ok(archiveService.updateSettings(UUID.fromString(jwt.getSubject()), req));
    }
}
