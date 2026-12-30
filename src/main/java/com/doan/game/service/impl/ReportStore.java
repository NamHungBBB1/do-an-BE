package com.doan.game.service.impl;

import com.doan.game.entity.AiJob;
import com.doan.game.entity.ClassReport;
import com.doan.game.entity.GameRun;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerReport;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.SlotStatus;
import com.doan.game.exception.DbErrors;
import com.doan.game.repository.AiJobRepository;
import com.doan.game.repository.ClassReportRepository;
import com.doan.game.repository.GameRunRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerReportRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.service.NotificationService;
import com.doan.game.service.impl.ReportRules.ClassFacts;
import com.doan.game.service.impl.ReportRules.Facts;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dựng và lưu báo cáo (hợp đồng báo cáo 30/12, mục 7 và 8): báo cáo một em chụp lại lúc bé chơi xong, nhận xét chung của lớp viết
 * ở mốc 35 / 70 / 100 % số em xong và lúc đóng lớp. Lời theo luật có ngay; lời viết sau do {@link AiJobQueue} mang về.
 *
 * Mọi hàm tự mở transaction riêng. Bước nào hỏng ở đây không làm hỏng lượt chơi: người lớn mở mà chưa có thì dựng lại lúc đó.
 */
@Slf4j
@Component
class ReportStore {

    static final String PREPARING = "PREPARING";
    static final String READY = "READY";
    static final String CLOSED = "CLOSED";
    private static final List<Integer> MILESTONES = List.of(35, 70, 100);

    /** Bé vừa bấm lựa chọn cuối tối ngày 14. */
    record RunFinishedEvent(UUID runId) {
    }

    record ClassClosedEvent(UUID groupId) {
    }

    private final GameRunService games;
    private final GameRunRepository runRepo;
    private final LearnerReportRepository learnerRepo;
    private final ClassReportRepository classRepo;
    private final LearnerGroupRepository groupRepo;
    private final LearnerSlotRepository slotRepo;
    private final AiJobRepository jobRepo;
    private final NotificationService notifications;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String assetBase;
    private final JsonNode rules;

    ReportStore(GameRunService games, GameRunRepository runRepo, LearnerReportRepository learnerRepo, ClassReportRepository classRepo,
                LearnerGroupRepository groupRepo, LearnerSlotRepository slotRepo, AiJobRepository jobRepo,
                NotificationService notifications, ObjectMapper json, PlatformTransactionManager txManager, Clock clock,
                @Value("${app.assets.base-url}") String assetBase) {
        this.games = games;
        this.runRepo = runRepo;
        this.learnerRepo = learnerRepo;
        this.classRepo = classRepo;
        this.groupRepo = groupRepo;
        this.slotRepo = slotRepo;
        this.jobRepo = jobRepo;
        this.notifications = notifications;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
        this.assetBase = assetBase.replaceAll("/+$", "");
        try (InputStream in = new ClassPathResource("game/rules.json").getInputStream()) {
            this.rules = json.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("không đọc được game/rules.json", e);
        }
    }

    // ------------------------------------------------------------------ một em

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRunFinished(RunFinishedEvent event) {
        try {
            learner(event.runId());
            UUID classId = tx.execute(s -> runRepo.findById(event.runId()).map(r -> r.getSlot().getGroup())
                    .filter(g -> g.getContext() == LearningContext.CLASS).map(LearnerGroup::getId).orElse(null));
            if (classId != null) ensureClassReport(classId);
        } catch (RuntimeException e) {
            log.warn("Chưa dựng được báo cáo của lượt {}, sẽ dựng lại khi có người mở", event.runId(), e);
        }
    }

    /** Báo cáo đã lưu của một lượt chơi xong, chưa có thì dựng. Hai người mở cùng lúc thì bên chậm đọc lại dòng của bên nhanh. */
    Stored learner(UUID runId) {
        return insertOrRead(() -> tx.execute(s -> stored(learnerRepo.findByRun_Id(runId).orElseGet(() -> create(runId)))),
                () -> tx.execute(s -> stored(learnerRepo.findByRun_Id(runId).orElseThrow())));
    }

    /** {@code words} null khi dùng lời theo luật. */
    record Stored(String state, Facts facts, JsonNode words) {
    }

    private LearnerReport create(UUID runId) {
        GameRun run = runRepo.findById(runId).orElseThrow();
        LearnerSlot slot = run.getSlot();
        Facts facts = games.reportFacts(run);
        Instant now = Instant.now(clock);
        LearnerReport r = new LearnerReport();
        r.setRun(run);
        // Ghi đường ảnh dạng {{ASSET_BASE}} để đổi chỗ đặt kho không hỏng báo cáo cũ.
        r.setFacts(write(facts).replace(assetBase + "/", ContentServiceImpl.ASSET_PLACEHOLDER + "/"));
        r.setCreatedAt(now);
        if (ReportRules.worthWriting(facts)) {
            r.setState(PREPARING);
            r.setAiJob(enqueue(AiJobQueue.LEARNER_REPORT, ReportAiOutput.learnerPackage(facts, you(slot.getGroup())), now));
        } else {
            r.setState(READY);
            r.setReadyAt(now);
        }
        r = learnerRepo.saveAndFlush(r);
        if (READY.equals(r.getState())) notifications.notifyLearnerReportReady(slot);
        return r;
    }

    private Stored stored(LearnerReport r) {
        return new Stored(r.getState(), read(r), r.getWords() == null ? null : parse(r.getWords()));
    }

    private Facts read(LearnerReport r) {
        try {
            return json.readValue(r.getFacts().replace(ContentServiceImpl.ASSET_PLACEHOLDER, assetBase), Facts.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("báo cáo " + r.getId() + " hỏng", e);
        }
    }

    /** Cách gọi bé: phụ huynh đọc "con", giáo viên đọc "em". */
    static String you(LearnerGroup group) {
        return group.getContext() == LearningContext.CLASS ? "em" : "con";
    }

    // ------------------------------------------------------------------ cả lớp

    /** Sĩ số của báo cáo: lớp đang mở tính em đang hoạt động; lớp đã đóng thì mọi em chưa xoá. */
    List<LearnerSlot> roster(LearnerGroup group) {
        boolean closed = group.getClosedAt() != null;
        return slotRepo.findByGroup_IdOrderByCreatedAtAsc(group.getId()).stream()
                .filter(s -> closed ? s.getStatus() != SlotStatus.WIPED : s.getStatus() == SlotStatus.ACTIVE).toList();
    }

    Map<UUID, GameRun> runsBySlot(UUID groupId) {
        Map<UUID, GameRun> out = new HashMap<>();
        runRepo.findBySlot_Group_Id(groupId).forEach(r -> out.put(r.getSlot().getId(), r));
        return out;
    }

    /** Cộng báo cáo của các lượt đã xong, dựng bù dòng còn thiếu. Lượt nào không dựng được thì bỏ qua để cả lớp vẫn xem được. */
    Map<UUID, Stored> learners(List<UUID> finishedRuns) {
        Map<UUID, Stored> out = tx.execute(s -> {
            Map<UUID, Stored> found = new HashMap<>();
            if (!finishedRuns.isEmpty()) learnerRepo.findByRun_IdIn(finishedRuns).forEach(r -> found.put(r.getRun().getId(), stored(r)));
            return found;
        });
        for (UUID run : finishedRuns) {
            if (out.containsKey(run)) continue;
            try {
                out.put(run, learner(run));
            } catch (RuntimeException e) {
                log.error("Không dựng được báo cáo của lượt {}", run, e);
            }
        }
        return out;
    }

    ClassFacts classFacts(Iterable<Stored> learners) {
        List<Facts> facts = new ArrayList<>();
        learners.forEach(l -> facts.add(l.facts()));
        return ReportRules.buildClass(facts, rules);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onClassClosed(ClassClosedEvent event) {
        try {
            ensureClassReport(event.groupId());
        } catch (RuntimeException e) {
            log.warn("Chưa ghi được nhận xét chốt của lớp {}, sẽ ghi lại khi có người mở", event.groupId(), e);
        }
    }

    private record Due(String milestone, List<UUID> finishedRuns) {
    }

    /** Lớp vừa chạm mốc mới (hoặc vừa đóng mà có thêm em xong) thì ghi một nhận xét; không có gì mới thì thôi. Gọi lại vô hại. */
    void ensureClassReport(UUID groupId) {
        Due due = tx.execute(s -> due(groupId));
        if (due == null) return;
        ClassFacts facts = classFacts(learners(due.finishedRuns).values());
        if (facts.finished() < ReportRules.CLASS_MIN) return;
        insertOrRead(() -> tx.execute(s -> {
            Instant now = Instant.now(clock);
            ClassReport r = new ClassReport();
            r.setGroup(groupRepo.getReferenceById(groupId));
            r.setMilestone(due.milestone);
            r.setBasedOn(facts.finished());
            r.setState(PREPARING);
            r.setCreatedAt(now);
            r.setAiJob(enqueue(AiJobQueue.CLASS_REPORT, ReportAiOutput.classPackage(facts), now));
            return classRepo.saveAndFlush(r);
        }), () -> null);
    }

    private Due due(UUID groupId) {
        LearnerGroup group = groupRepo.findById(groupId).orElse(null);
        if (group == null || group.getContext() != LearningContext.CLASS) return null;
        Map<UUID, GameRun> runs = runsBySlot(groupId);
        List<LearnerSlot> roster = roster(group);
        List<UUID> finished = roster.stream().map(s -> runs.get(s.getId())).filter(r -> r != null && r.getFinishedAt() != null)
                .map(GameRun::getId).toList();
        List<ClassReport> written = classRepo.findByGroup_IdOrderByCreatedAtDesc(groupId);
        String milestone;
        if (group.getClosedAt() != null) {
            milestone = CLOSED;
            boolean nothingNew = written.stream().anyMatch(r -> CLOSED.equals(r.getMilestone()) || r.getBasedOn() >= finished.size());
            if (finished.size() < ReportRules.CLASS_MIN || nothingNew) return null;
        } else {
            int reached = reached(roster.size(), finished.size());
            if (reached < 0 || written.stream().anyMatch(r -> percent(r.getMilestone()) >= reached)) return null;
            milestone = "M" + reached;
        }
        return new Due(milestone, finished);
    }

    /** Số em xong → mốc (%). Mốc đầu ít nhất 5 em; lớp nhỏ hai mốc trùng số em thì lấy mốc cao. */
    static TreeMap<Integer, Integer> thresholds(int roster) {
        TreeMap<Integer, Integer> out = new TreeMap<>();
        for (int m : MILESTONES) out.put(Math.max(ReportRules.CLASS_MIN, (int) Math.ceil(m * roster / 100.0)), m);
        return out;
    }

    /** Mốc cao nhất đã chạm; chưa chạm mốc nào thì -1. */
    static int reached(int roster, int finished) {
        Map.Entry<Integer, Integer> e = thresholds(roster).floorEntry(finished);
        return roster <= 0 || e == null ? -1 : e.getValue();
    }

    private static int percent(String milestone) {
        return milestone.startsWith("M") ? Integer.parseInt(milestone.substring(1)) : -1;
    }

    // ------------------------------------------------------------------ lời viết xong hoặc không viết được (gọi trong transaction của hàng chờ)

    /** {@code words} null: không viết được lời, bản theo luật là bản cuối. Đã READY rồi thì lời tới sau bỏ. */
    void finish(UUID jobId, String words) {
        learnerRepo.findByAiJob_Id(jobId).filter(r -> PREPARING.equals(r.getState())).ifPresent(r -> {
            r.setWords(words);
            r.setState(READY);
            r.setReadyAt(Instant.now(clock));
            notifications.notifyLearnerReportReady(r.getRun().getSlot());
        });
        classRepo.findByAiJob_Id(jobId).filter(r -> PREPARING.equals(r.getState())).ifPresent(r -> {
            r.setWords(words);
            r.setState(READY);
            notifications.notifyClassReportReady(r.getGroup());
        });
    }

    // ------------------------------------------------------------------ phụ trợ

    private AiJob enqueue(String kind, ObjectNode input, Instant now) {
        AiJob job = new AiJob();
        job.setKind(kind);
        job.setLane(kind);
        job.setInput(input.toString());
        job.setStatus(AiJobQueue.QUEUED);
        job.setTier(1);
        job.setAttempts(0);
        job.setCreatedAt(now);
        return jobRepo.save(job);
    }

    /** Hai bên cùng ghi một dòng duy nhất: bên đụng UNIQUE đọc lại dòng của bên kia, không trả 500. */
    private static <T> T insertOrRead(Supplier<T> insert, Supplier<T> read) {
        try {
            return insert.get();
        } catch (DataIntegrityViolationException e) {
            if (!DbErrors.isUniqueViolation(e)) throw e;
            return read.get();
        }
    }

    JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("lời báo cáo hỏng", e);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
