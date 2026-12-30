package com.doan.game.service.impl;

import com.doan.game.DTO.response.LearnerDashboardResponse;
import com.doan.game.DTO.response.LearnerQuizCompletedResponse;
import com.doan.game.DTO.response.LearnerQuizListResponse;
import com.doan.game.DTO.response.LearnerQuizPendingResponse;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.entity.GameRun;
import com.doan.game.enums.SlotStatus;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.repository.GameRunRepository;
import com.doan.game.service.LearnerDashboardService;
import com.doan.game.service.QuizAttemptService;
import com.doan.game.service.QuizService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Ruột dashboard người học: slot, ngày đang chơi (GameRun) và khối quiz — đúng dữ liệu của GET /api/learner/quizzes. */
@Service
@RequiredArgsConstructor
public class LearnerDashboardServiceImpl implements LearnerDashboardService {

    private static final int MAX_ACTIVITIES = 10;
    private static final int TOTAL_DAYS = 14;

    private final LearnerSlotRepository slotRepo;
    private final GameRunRepository runRepo;
    private final QuizService quizService;
    private final QuizAttemptService quizAttemptService;
    private final TransactionTemplate txTemplate;

    @Override
    public LearnerDashboardResponse getDashboard(UUID slotId) {
        // 25/11 (cạn pool): chốt lượt quá giờ TRƯỚC khi mở giao dịch dashboard — trong giao dịch, listForLearner chỉ còn
        // một câu đọc rẻ, không mở giao dịch riêng (= không xin kết nối DB thứ hai).
        UUID groupId = txTemplate.execute(s -> slotRepo.findById(slotId)
                .map(x -> x.getGroup() == null ? null : x.getGroup().getId()).orElse(null));
        if (groupId != null) {
            quizAttemptService.finalizeExpiredInGroup(groupId);
        }
        return txTemplate.execute(s -> buildDashboard(slotId));
    }

    private LearnerDashboardResponse buildDashboard(UUID slotId) {
        LearnerSlot slot = slotRepo.findById(slotId)
                .orElseThrow(() -> new AppException(ErrorCode.SLOT_NOT_FOUND));
        // Cùng luật loginSlot (08/10): WIPED / không có → 3007, ARCHIVED → 3009. Token SLOT vẫn
        // sống sau khi slot bị trả / bị xoá (RevocationAwareJwtDecoder bỏ qua typ=SLOT), nên chặn
        // ở đây chứ không phải ở cửa Security.
        if (slot.getStatus() == SlotStatus.WIPED) {
            throw new AppException(ErrorCode.SLOT_NOT_FOUND);
        }
        if (slot.getStatus() == SlotStatus.ARCHIVED) {
            throw new AppException(ErrorCode.SLOT_ARCHIVED);
        }

        LearnerGroup group = slot.getGroup();
        String groupContext = group == null || group.getContext() == null ? null : group.getContext().name();
        LearnerDashboardResponse.Learner learner = new LearnerDashboardResponse.Learner(
                slot.getId(), slot.getDisplayName(), slot.getBadge(), groupContext,
                group == null ? null : group.getName());

        GameRun run = runRepo.findBySlot_Id(slotId).orElse(null);
        List<LearnerDashboardResponse.RecentActivity> activities = new ArrayList<>();

        LearnerDashboardResponse.Quizzes quizzes = null;
        if (group != null) {
            LearnerQuizListResponse quizList = quizService.listForLearner(slotId);
            List<LearnerDashboardResponse.PendingQuiz> pending = new ArrayList<>();
            for (LearnerQuizPendingResponse p : quizList.pending()) {
                pending.add(new LearnerDashboardResponse.PendingQuiz(p.id(), p.title(), p.dueAt()));
            }
            List<LearnerDashboardResponse.CompletedQuiz> completed = new ArrayList<>();
            for (LearnerQuizCompletedResponse c : quizList.completed()) {
                completed.add(new LearnerDashboardResponse.CompletedQuiz(c.id(), c.title(),
                        c.score(), c.submittedAt()));
                activities.add(new LearnerDashboardResponse.RecentActivity("QUIZ_SUBMITTED",
                        "Nộp quiz " + c.title(), c.submittedAt()));
            }
            quizzes = new LearnerDashboardResponse.Quizzes(pending, completed);
            activities.sort(Comparator
                    .comparing(LearnerDashboardResponse.RecentActivity::at).reversed());
            if (activities.size() > MAX_ACTIVITIES) {
                activities = new ArrayList<>(activities.subList(0, MAX_ACTIVITIES));
            }
        }

        LearnerDashboardResponse.Progress progress = new LearnerDashboardResponse.Progress(TOTAL_DAYS,
                run == null ? null : run.getCurrentDay(), run != null && run.getFinishedAt() != null,
                run == null ? null : run.getLastPlayedAt());
        return new LearnerDashboardResponse(learner, progress, quizzes, activities);
    }
}
