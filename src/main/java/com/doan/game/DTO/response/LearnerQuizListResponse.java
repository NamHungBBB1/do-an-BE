package com.doan.game.DTO.response;

/** GET /api/learner/quizzes: đề giáo viên đã publish của lớp và bài em đã nộp. */
public record LearnerQuizListResponse(java.util.List<LearnerQuizPendingResponse> pending, java.util.List<LearnerQuizCompletedResponse> completed) {
}
