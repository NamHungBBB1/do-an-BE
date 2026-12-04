package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.doan.game.DTO.request.CreateQuizRequest;
import com.doan.game.DTO.response.QuizResponse;
import com.doan.game.entity.Account;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.Question;
import com.doan.game.entity.Quiz;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.PlanKind;
import com.doan.game.exception.AppException;
import com.doan.game.repository.AccountRoleRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.repository.QuestionRepository;
import com.doan.game.repository.QuizAnswerRepository;
import com.doan.game.repository.QuizAttemptRepository;
import com.doan.game.repository.QuizRepository;
import com.doan.game.repository.QuizResultRepository;
import com.doan.game.service.EntitlementService;
import com.doan.game.service.QuizAttemptService;
import com.doan.game.service.TeacherQuestionService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Report 5 Unit Test UT-12: {@code QuizServiceImpl#requireDueAtFuture(dueAt)} (private), exercised through the public
 * {@code createQuiz(callerId, req)} against BR-35 (a teacher quiz is created only for an open class, a quiz with a
 * Practice or Test mode must have a deadline, and any deadline must be later than the time the quiz is saved).
 * Fixed clock T = 2026-12-05T10:00:00Z is the save time. One method per UTCID of sheet "UT-12"; expected values come
 * from BR-35, not from the implementation.
 */
class QuizDueAtUnitTest {

    private static final Instant T = Instant.parse("2026-12-05T10:00:00Z");
    private static final Instant T_MINUS_1S = T.minusSeconds(1);
    private static final Instant T_PLUS_1S = T.plusSeconds(1);
    private static final Instant T_PLUS_1D = T.plus(Duration.ofDays(1));

    /** Chi tiết 1001 của requireDueAtFuture (hạn không sau lúc lưu) — QuizServiceImpl dòng 714. */
    private static final String DUE_NOT_AFTER_SAVE = "dueAt: phải sau thời điểm hiện tại";
    /** Chi tiết 1001 của applySettings (có mode mà thiếu hạn) — QuizServiceImpl dòng 686; khác chuỗi trên nên phân biệt được hai luật. */
    private static final String DUE_REQUIRED_WITH_MODE = "dueAt: bắt buộc với đề có chế độ";

    private enum GroupKind { OPEN, CLOSED, FAMILY }

    private final UUID callerId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();
    private final UUID questionId = UUID.randomUUID();

    private QuizRepository quizRepo;
    private LearnerGroupRepository groupRepo;
    private EntitlementService entitlementService;
    private QuizSupport support;
    private QuizServiceImpl service;

    @BeforeEach
    void setUp() {
        quizRepo = mock(QuizRepository.class);
        groupRepo = mock(LearnerGroupRepository.class);
        entitlementService = mock(EntitlementService.class);
        support = mock(QuizSupport.class);
        service = new QuizServiceImpl(mock(QuestionRepository.class), quizRepo, mock(QuizResultRepository.class),
                mock(QuizAnswerRepository.class), mock(QuizAttemptRepository.class), groupRepo,
                mock(LearnerSlotRepository.class), mock(AccountRoleRepository.class), entitlementService,
                mock(TeacherQuestionService.class), mock(QuizAttemptService.class), support,
                Clock.fixed(T, ZoneOffset.UTC), mock(TransactionTemplate.class));

        when(entitlementService.activePlans(callerId)).thenReturn(Set.of(PlanKind.TEACHER));
        Question shared = new Question();   // kho chung: không chủ, không chương, chưa rút
        shared.setId(questionId);
        when(support.loadQuestions(any())).thenReturn(Map.of(questionId, shared));
        when(quizRepo.save(any(Quiz.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private void givenGroup(GroupKind kind) {
        Account owner = new Account();
        owner.setId(callerId);
        LearnerGroup group = new LearnerGroup();
        group.setId(groupId);
        group.setOwner(owner);
        group.setContext(kind == GroupKind.FAMILY ? LearningContext.FAMILY : LearningContext.CLASS);
        group.setClosedAt(kind == GroupKind.CLOSED ? T.minus(Duration.ofDays(1)) : null);
        when(groupRepo.findById(groupId)).thenReturn(Optional.of(group));
    }

    private QuizResponse create(GroupKind kind, Instant dueAt, String mode) {
        givenGroup(kind);
        return service.createQuiz(callerId,
                new CreateQuizRequest(groupId, "Quiz 1", List.of(questionId), dueAt, mode, null, null, null));
    }

    private void assertDraft(GroupKind kind, Instant dueAt, String mode) {
        QuizResponse res = create(kind, dueAt, mode);
        assertEquals(groupId, res.groupId());
        assertEquals(dueAt, res.dueAt());
        assertEquals(mode, res.mode());
        assertNull(res.publishedAt());   // nháp: chưa phát hành
        verify(quizRepo).save(any(Quiz.class));
    }

    /** {@code rule} = chi tiết riêng của luật phải kích hoạt (null khi mã lỗi đã đủ phân biệt, vd 8008). */
    private void assertRefused(GroupKind kind, Instant dueAt, String mode, int code, String rule) {
        AppException ex = assertThrows(AppException.class, () -> create(kind, dueAt, mode));
        assertEquals(code, ex.getErrorCode().getCode());
        if (rule != null) {
            assertTrue(ex.getMessage().contains(rule), () -> "expected rule '" + rule + "' but got: " + ex.getMessage());
        }
        verify(quizRepo, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N open class, dueAt T+1d, no mode -> draft quiz")
    void utcid01() {
        assertDraft(GroupKind.OPEN, T_PLUS_1D, null);
    }

    @Test
    @DisplayName("UTCID02 N open class, dueAt T+1d, PRACTICE -> draft quiz")
    void utcid02() {
        assertDraft(GroupKind.OPEN, T_PLUS_1D, "PRACTICE");
    }

    @Test
    @DisplayName("UTCID03 N open class, dueAt T+1d, TEST -> draft quiz")
    void utcid03() {
        assertDraft(GroupKind.OPEN, T_PLUS_1D, "TEST");
    }

    @Test
    @DisplayName("UTCID04 B open class, dueAt T-1s, no mode -> AppException 1001 (just before save time)")
    void utcid04() {
        assertRefused(GroupKind.OPEN, T_MINUS_1S, null, 1001, DUE_NOT_AFTER_SAVE);
    }

    @Test
    @DisplayName("UTCID05 B open class, dueAt T, no mode -> AppException 1001 (equal to save time)")
    void utcid05() {
        assertRefused(GroupKind.OPEN, T, null, 1001, DUE_NOT_AFTER_SAVE);
    }

    @Test
    @DisplayName("UTCID06 B open class, dueAt T+1s, no mode -> draft quiz (just after save time)")
    void utcid06() {
        assertDraft(GroupKind.OPEN, T_PLUS_1S, null);
    }

    @Test
    @DisplayName("UTCID07 B open class, dueAt T, TEST -> AppException 1001 (equal to save time)")
    void utcid07() {
        assertRefused(GroupKind.OPEN, T, "TEST", 1001, DUE_NOT_AFTER_SAVE);
    }

    @Test
    @DisplayName("UTCID08 B open class, dueAt T+1s, PRACTICE -> draft quiz (just after save time)")
    void utcid08() {
        assertDraft(GroupKind.OPEN, T_PLUS_1S, "PRACTICE");
    }

    @Test
    @DisplayName("UTCID09 N open class, no dueAt, no mode -> draft quiz")
    void utcid09() {
        assertDraft(GroupKind.OPEN, null, null);
    }

    @Test
    @DisplayName("UTCID10 A open class, no dueAt, PRACTICE -> AppException 1001 (mode needs a deadline)")
    void utcid10() {
        assertRefused(GroupKind.OPEN, null, "PRACTICE", 1001, DUE_REQUIRED_WITH_MODE);
    }

    @Test
    @DisplayName("UTCID11 A open class, no dueAt, TEST -> AppException 1001 (mode needs a deadline)")
    void utcid11() {
        assertRefused(GroupKind.OPEN, null, "TEST", 1001, DUE_REQUIRED_WITH_MODE);
    }

    @Test
    @DisplayName("UTCID12 A closed class, dueAt T+1d, no mode -> AppException 8008")
    void utcid12() {
        assertRefused(GroupKind.CLOSED, T_PLUS_1D, null, 8008, null);
    }

    @Test
    @DisplayName("UTCID13 A open family group, dueAt T+1d, no mode -> AppException 8008 (not a class)")
    void utcid13() {
        assertRefused(GroupKind.FAMILY, T_PLUS_1D, null, 8008, null);
    }
}
