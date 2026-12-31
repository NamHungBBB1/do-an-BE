package com.doan.game.service.impl;

import com.doan.game.DTO.response.ClassReportResponse;
import com.doan.game.DTO.response.LearnerReportResponse;
import com.doan.game.entity.ClassReport;
import com.doan.game.entity.GameRun;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.SlotStatus;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.ClassReportRepository;
import com.doan.game.repository.GameRunRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.service.ReportService;
import com.doan.game.service.impl.ReportRules.ClassFacts;
import com.doan.game.service.impl.ReportRules.Facts;
import com.doan.game.service.impl.ReportStore.Stored;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Đọc báo cáo (hợp đồng báo cáo 30/12, mục 6). Kiểm quyền trước, {@link ReportStore} dựng và giữ kết quả. */
@Service
@RequiredArgsConstructor
public class ReportServiceImpl implements ReportService {

    private static final String NOT_STARTED = "NOT_STARTED";
    private static final String PLAYING = "PLAYING";
    private static final String STOPPED = "STOPPED";
    private static final String WAITING = "WAITING";

    private final LearnerSlotRepository slotRepo;
    private final LearnerGroupRepository groupRepo;
    private final GameRunRepository runRepo;
    private final ClassReportRepository classRepo;
    private final ReportStore store;
    private final GameRunService games;
    private final TransactionTemplate tx;

    /** {@code runId} chỉ có khi đã chơi xong 14 ngày. */
    private record Seat(UUID slotId, String displayName, String state, Integer day, UUID runId, Instant finishedAt) {
    }

    @Override
    public LearnerReportResponse slotReport(UUID callerId, UUID slotId) {
        record Found(Seat seat, String you) {
        }
        Found found = tx.execute(s -> {
            LearnerSlot slot = slotRepo.findById(slotId).orElseThrow(() -> new AppException(ErrorCode.SLOT_NOT_FOUND));
            requireOwner(callerId, slot.getGroup());
            return new Found(seat(slot, runRepo.findBySlot_Id(slotId).orElse(null)), ReportStore.you(slot.getGroup()));
        });
        Seat seat = found.seat;
        var learner = new LearnerReportResponse.Learner(seat.slotId, seat.displayName);
        if (seat.runId == null) return new LearnerReportResponse(seat.state, learner, seat.day, null, null, null, null, null, null);

        Stored report = store.learner(seat.runId);
        Facts f = report.facts();
        return new LearnerReportResponse(report.state(), learner, seat.day, seat.finishedAt, overall(report, found.you),
                sections(report, found.you), f.cards().stream().map(c -> card(c, found.you)).toList(),
                f.remembered() == null ? null : new LearnerReportResponse.Remembered(f.remembered().card(), f.remembered().again(),
                        fill(f.remembered().ask(), found.you)), games.coins(seat.runId));
    }

    @Override
    public ClassReportResponse groupReport(UUID callerId, UUID groupId) {
        List<Seat> seats = tx.execute(s -> {
            LearnerGroup group = groupRepo.findById(groupId)
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có nhóm " + groupId));
            requireOwner(callerId, group);
            if (group.getContext() != LearningContext.CLASS) {
                throw new AppException(ErrorCode.VALIDATION_FAILED, "báo cáo chung chỉ có ở lớp học");
            }
            Map<UUID, GameRun> runs = store.runsBySlot(groupId);
            return store.roster(group).stream().map(slot -> seat(slot, runs.get(slot.getId()))).toList();
        });
        Map<UUID, Stored> reports = store.learners(seats.stream().map(Seat::runId).filter(r -> r != null).toList());
        List<ClassReportResponse.Learner> learners = seats.stream().map(x -> new ClassReportResponse.Learner(x.slotId, x.displayName,
                x.runId == null ? x.state : reports.containsKey(x.runId) ? reports.get(x.runId).state() : ReportStore.PREPARING,
                x.day)).toList();
        int finished = (int) seats.stream().filter(x -> x.runId != null).count();
        int notStarted = (int) seats.stream().filter(x -> NOT_STARTED.equals(x.state)).count();
        var progress = new ClassReportResponse.Progress(finished, seats.size() - finished - notStarted, notStarted);

        ClassFacts facts = store.classFacts(reports.values());
        if (facts.finished() < ReportRules.CLASS_MIN) {
            return new ClassReportResponse(WAITING, progress, null, null, null, learners);
        }
        store.ensureClassReport(groupId);
        List<ClassReport> written = tx.execute(s -> classRepo.findByGroup_IdOrderByCreatedAtDesc(groupId));
        // Bản viết gần nhất; đang viết bản mới thì vẫn hiện bản cũ, chưa có bản nào thì câu theo luật.
        var overall = written.stream().filter(r -> r.getWords() != null).findFirst()
                .map(r -> new ClassReportResponse.Overall(store.parse(r.getWords()).path("text").asText(), r.getBasedOn()))
                .orElseGet(() -> new ClassReportResponse.Overall(ReportRules.ruleClassOverall(facts), facts.finished()));
        boolean preparing = !written.isEmpty() && ReportStore.PREPARING.equals(written.get(0).getState());
        return new ClassReportResponse(preparing ? ReportStore.PREPARING : ReportStore.READY, progress, overall,
                facts.shifts().stream().map(x -> new ClassReportResponse.Shift(x.measure(), x.label(), x.total(), x.ask(),
                        scene(x.first(), x.total()), scene(x.second(), x.total()))).toList(),
                facts.measures().stream().map(m -> new ClassReportResponse.Measure(m.measure(), m.label(), m.trait(), m.style(),
                        m.both(), m.mixed(), m.neither(), m.unsure())).toList(),
                learners);
    }

    private static void requireOwner(UUID callerId, LearnerGroup group) {
        if (callerId == null || group.getOwner() == null || !callerId.equals(group.getOwner().getId())) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
    }

    private static Seat seat(LearnerSlot slot, GameRun run) {
        if (run == null) return new Seat(slot.getId(), slot.getDisplayName(), NOT_STARTED, null, null, null);
        boolean finished = run.getFinishedAt() != null;
        String state = finished ? ReportStore.READY
                : slot.getStatus() != SlotStatus.ACTIVE || slot.getGroup().getClosedAt() != null ? STOPPED : PLAYING;
        return new Seat(slot.getId(), slot.getDisplayName(), state, run.getCurrentDay(), finished ? run.getId() : null, run.getFinishedAt());
    }

    // ------------------------------------------------------------------ ghép lời với kết quả đã chụp

    private static LearnerReportResponse.Overall overall(Stored r, String you) {
        if (r.words() == null) {
            ReportRules.Overall o = ReportRules.ruleOverall(r.facts(), you);
            return new LearnerReportResponse.Overall(o.text(), o.cards());
        }
        JsonNode o = r.words().path("overall");
        return new LearnerReportResponse.Overall(o.path("text").asText(), ints(o.path("cards")));
    }

    private static List<LearnerReportResponse.Section> sections(Stored r, String you) {
        Map<String, JsonNode> words = new HashMap<>();
        if (r.words() != null) r.words().path("items").forEach(w -> words.put(w.path("measure").asText(), w));
        List<LearnerReportResponse.Section> out = new ArrayList<>();
        for (String type : ReportRules.SECTIONS) {
            var items = r.facts().items().stream().filter(i -> type.equals(i.section())).map(i -> {
                JsonNode w = words.get(i.measure());
                return new LearnerReportResponse.Item(i.measure(), i.label(), w == null ? i.reading() : w.path("title").asText(),
                        w == null ? null : w.path("text").asText(), fill(i.ask(), you), i.reason(), i.cards());
            }).toList();
            if (!items.isEmpty()) out.add(new LearnerReportResponse.Section(type, items));
        }
        return out;
    }

    private static LearnerReportResponse.Card card(ReportRules.Card c, String you) {
        boolean told = c.measure() != null && c.measure().context() != null && c.measure().fact() != null;
        String line = told ? ReportRules.up(c.measure().context()) + ", " + you + " " + c.measure().fact() + "."
                : c.question() + " " + ReportRules.up(you) + " chọn “" + c.chosen() + "”.";
        return new LearnerReportResponse.Card(c.step(), c.day(), c.period(), line, c.extent(), c.chosen(), c.others(),
                c.notEnoughCoins(), c.coinsBefore(), c.coinsAfter(), c.skipped(), c.picture(), c.story(), c.after());
    }

    private static ClassReportResponse.Scene scene(ReportRules.Side s, int total) {
        return new ClassReportResponse.Scene(s.day(), s.question(), s.picture(), List.of(
                new ClassReportResponse.Side(s.showsText(), s.shows()), new ClassReportResponse.Side(s.notText(), total - s.shows())));
    }

    private static String fill(String text, String you) {
        return text == null ? null : text.replace("{you}", you);
    }

    private static List<Integer> ints(JsonNode array) {
        List<Integer> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asInt()));
        return out;
    }
}
