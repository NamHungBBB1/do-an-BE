package com.doan.game.controller;

import com.doan.game.DTO.response.ApiResponse;
import com.doan.game.DTO.response.ClassReportResponse;
import com.doan.game.DTO.response.LearnerReportResponse;
import com.doan.game.service.ReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Cửa vào HTTP. Tầng này MỎNG: nhận, gọi service, trả về. Không nghiệp vụ.
 *
 * Hai đường báo cáo người lớn (Hưng duyệt 12/10) đặt path đầy đủ từng method thay vì
 * class-level /api/reports — hợp đồng bỏ hai endpoint khung cũ (POST /api/reports/freeze/{groupId},
 * GET /api/reports/{id}) và đổi đường dẫn theo tài nguyên. Cổng rơi vào anyRequest → chỉ token
 * typ ACCOUNT; token trẻ (typ SLOT) bị 403/3004 ngay ở cửa Security, service vẫn tự kiểm chủ nhóm.
 */
@RestController
@RequiredArgsConstructor
public class ReportController {

    private final ReportService reportService;

    /** Báo cáo của một bé, phụ huynh và giáo viên xem cùng một mẫu; chỉ chủ nhóm. */
    @GetMapping("/api/slots/{id}/report")
    public ApiResponse<LearnerReportResponse> slotReport(@AuthenticationPrincipal Jwt jwt,
                                                      @PathVariable UUID id) {
        return ApiResponse.ok(reportService.slotReport(UUID.fromString(jwt.getSubject()), id));
    }

    /** Báo cáo chung của lớp; chỉ chủ nhóm, nhóm gia đình thì 1001. */
    @GetMapping("/api/groups/{id}/report")
    public ApiResponse<ClassReportResponse> groupReport(@AuthenticationPrincipal Jwt jwt,
                                                        @PathVariable UUID id) {
        return ApiResponse.ok(reportService.groupReport(UUID.fromString(jwt.getSubject()), id));
    }
}
