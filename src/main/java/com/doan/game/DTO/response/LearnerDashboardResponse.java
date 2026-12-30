package com.doan.game.DTO.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Dashboard người học — contract Hưng duyệt 08/10 (đề xuất của Triệu,
 * build/api-docs/learner-dashboard.md).
 *
 * 30/12 (game 14 ngày): progress theo ngày; bỏ chương, thành tựu và khoá hậu trắc. Không số liệu đo, không xu,
 * không bao giờ có PIN.
 */
public record LearnerDashboardResponse(
        Learner learner,
        Progress progress,
        /** Object {pending, completed}; gia đình thì hai mảng thường rỗng. */
        Quizzes quizzes,
        List<RecentActivity> recentActivities) {

    /** CHILD hay STUDENT không có trường riêng — suy từ groupContext (FAMILY = con, CLASS = học sinh). */
    public record Learner(UUID id, String displayName, String badge, String groupContext, String groupName) {}

    /** Đang ở ngày mấy trong {@code totalDays}; chưa chơi: day và lastPlayedAt null. */
    public record Progress(int totalDays, Integer day, boolean finished, Instant lastPlayedAt) {}

    public record Quizzes(List<PendingQuiz> pending, List<CompletedQuiz> completed) {}

    public record PendingQuiz(UUID id, String title, Instant dueAt) {}

    public record CompletedQuiz(UUID id, String title, Integer score, Instant submittedAt) {}

    /** Tối đa 10, mới nhất trước, không phân trang. type: QUIZ_SUBMITTED. */
    public record RecentActivity(String type, String label, Instant at) {}
}
