package com.doan.game.service;

import com.doan.game.DTO.response.ClassReportResponse;
import com.doan.game.DTO.response.LearnerReportResponse;
import java.util.UUID;

/** Báo cáo người lớn của game 14 ngày. Người gọi phải là CHỦ NHÓM: service tự kiểm, không tin vai trong JWT. */
public interface ReportService {

    /** GET /api/slots/{id}/report: một bé. */
    LearnerReportResponse slotReport(UUID callerId, UUID slotId);

    /** GET /api/groups/{id}/report: cả lớp; nhóm gia đình → 1001. */
    ClassReportResponse groupReport(UUID callerId, UUID groupId);
}
