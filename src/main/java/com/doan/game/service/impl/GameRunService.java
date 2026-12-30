package com.doan.game.service.impl;

import com.doan.game.DTO.request.GameChoiceRequest;
import com.doan.game.DTO.request.GameDemoRequest;
import com.doan.game.DTO.response.GameRunResponse;
import com.doan.game.DTO.response.GameWalletResponse;
import com.doan.game.DTO.response.LearnerReportResponse.Coins;
import com.doan.game.entity.GameChoice;
import com.doan.game.entity.GameRelease;
import com.doan.game.entity.GameRun;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.entity.ReleaseChapter;
import com.doan.game.enums.SlotStatus;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.GameChoiceRepository;
import com.doan.game.repository.GameReleaseRepository;
import com.doan.game.repository.GameRunRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.repository.ReleaseChapterRepository;
import com.doan.game.service.impl.GamePlayer.Choice;
import com.doan.game.service.impl.GamePlayer.Content;
import com.doan.game.service.impl.GamePlayer.Posted;
import com.doan.game.service.impl.GamePlayer.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lượt chơi 14 ngày của bé (hợp đồng chơi game 30/12). Chỉ lưu bé đã chọn gì; xu và nhánh truyện tính lại mỗi lần gọi
 * từ bản phát hành đã ghim. Mọi thay đổi đều khoá dòng slot trước nên hai lần bấm cùng lúc chạy lần lượt.
 */
@Service
public class GameRunService {

    static final String FORMAT = "days-1";
    private static final String DEMO_GOAL = "Món em thích";

    private final LearnerSlotRepository slotRepo;
    private final GameRunRepository runRepo;
    private final GameChoiceRepository choiceRepo;
    private final GameReleaseRepository releaseRepo;
    private final ReleaseChapterRepository releaseChapterRepo;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final String assetBase;

    /** Bản phát hành không đổi được nên đọc một lần rồi giữ. shortcut: giữ mãi, vài bản / lần khởi động; nhiều hơn thì thêm trần. */
    private final Map<UUID, Content> contents = new ConcurrentHashMap<>();

    public GameRunService(LearnerSlotRepository slotRepo, GameRunRepository runRepo, GameChoiceRepository choiceRepo,
                          GameReleaseRepository releaseRepo, ReleaseChapterRepository releaseChapterRepo, ObjectMapper objectMapper,
                          Clock clock, ApplicationEventPublisher events, @Value("${app.assets.base-url}") String assetBase) {
        this.slotRepo = slotRepo;
        this.runRepo = runRepo;
        this.choiceRepo = choiceRepo;
        this.releaseRepo = releaseRepo;
        this.releaseChapterRepo = releaseChapterRepo;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.events = events;
        this.assetBase = assetBase.replaceAll("/+$", "");
    }

    /** Bắt đầu, ghim bản đang phát hành. Đã có lượt thì trả lượt đó: không có chơi lại. */
    @Transactional
    public GameRunResponse start(UUID slotId) {
        LearnerSlot slot = requirePlayable(slotRepo.lockById(slotId).orElse(null));
        GameRun run = runRepo.findBySlot_Id(slotId).orElse(null);
        if (run != null) return current(slot, run);
        if (slot.getGoalName() == null) throw new AppException(ErrorCode.PLAY_GOAL_REQUIRED);
        GameRelease release = currentRelease();
        Snapshot start = GamePlayer.replay(content(release), List.of()).snapshot();
        Instant now = Instant.now(clock);
        run = new GameRun();
        run.setSlot(slot);
        run.setRelease(release);
        run.setCurrentDay(start.day());
        run.setStartedAt(now);
        run.setLastPlayedAt(now);
        runRepo.save(run);
        return start.toResponse(slot.getGoalName());
    }

    /** Đang ở đâu; null khi chưa bắt đầu. */
    @Transactional(readOnly = true)
    public GameRunResponse current(UUID slotId) {
        LearnerSlot slot = requirePlayable(slotRepo.findById(slotId).orElse(null));
        GameRun run = runRepo.findBySlot_Id(slotId).orElse(null);
        if (run == null) {
            content(currentRelease()); // game đang cập nhật thì báo ngay, đừng để bé bấm "Bắt đầu" rồi mới biết
            return null;
        }
        return current(slot, run);
    }

    /** Ví xu; null khi chưa bắt đầu. */
    @Transactional(readOnly = true)
    public GameWalletResponse wallet(UUID slotId) {
        LearnerSlot slot = requirePlayable(slotRepo.findById(slotId).orElse(null));
        return runRepo.findBySlot_Id(slotId)
                .map(run -> GamePlayer.wallet(content(run.getRelease()), choices(run), slot.getGoalName())).orElse(null);
    }

    @Transactional
    public GameRunResponse choose(UUID slotId, GameChoiceRequest req) {
        LearnerSlot slot = requirePlayable(slotRepo.lockById(slotId).orElse(null));
        GameRun run = runRepo.findBySlot_Id(slotId).orElseThrow(() -> new AppException(ErrorCode.PLAY_OUT_OF_SYNC));
        Posted posted = GamePlayer.choose(content(run.getRelease()), choices(run), req.step(), req.sceneId(), req.optionId(), req.thinkMs());
        Choice saved = posted.saved();
        if (saved != null) {
            Instant now = Instant.now(clock);
            GameChoice row = new GameChoice();
            row.setRun(run);
            row.setStep(req.step());
            row.setSceneId(saved.sceneId());
            row.setOptionId(saved.optionId());
            row.setCoinsAfter(saved.coinsAfter());
            row.setThinkMs(saved.thinkMs());
            row.setChosenAt(now);
            choiceRepo.save(row);
            run.setCurrentDay(posted.snapshot().day());
            run.setLastPlayedAt(now);
            if (posted.snapshot().finished()) {
                run.setFinishedAt(now);
                events.publishEvent(new ReportStore.RunFinishedEvent(run.getId())); // báo cáo dựng sau commit, hỏng không ảnh hưởng lượt chơi
            }
        }
        return posted.snapshot().toResponse(slot.getGoalName());
    }

    /** Khách chơi thử ngày 1. Không đọc ghi gì của bé nào. */
    @Transactional(readOnly = true)
    public GameRunResponse demo(GameDemoRequest req) {
        Content firstDay = content(currentRelease()).firstDay();
        List<Choice> choices = new ArrayList<>();
        Snapshot at = GamePlayer.replay(firstDay, choices).snapshot();
        for (GameDemoRequest.Pick p : req.choices()) {
            Posted posted = GamePlayer.choose(firstDay, choices, choices.size(), p.sceneId(), p.optionId(), null);
            // gửi hai dòng y hệt nhau: step luôn là dòng mới nên không rơi vào nhánh "gửi lại"
            choices.add(posted.saved());
            at = posted.snapshot();
        }
        return at.toResponse(DEMO_GOAL);
    }

    /** Kết quả bộ luật của một lượt đã chơi xong. Gọi trong transaction. */
    ReportRules.Facts reportFacts(GameRun run) {
        Content content = content(run.getRelease());
        return ReportRules.build(GamePlayer.replay(content, choices(run)).evidence(), content.rules(), content::recallAsk);
    }

    /** Xu theo ngày cho báo cáo. Bản phát hành đang có lượt chơi thì không bị cất đi nên lúc nào cũng tính lại được. */
    @Transactional(readOnly = true)
    public Coins coins(UUID runId) {
        GameRun run = runRepo.findById(runId).orElseThrow();
        return GamePlayer.coins(content(run.getRelease()), choices(run));
    }

    private GameRunResponse current(LearnerSlot slot, GameRun run) {
        return GamePlayer.replay(content(run.getRelease()), choices(run)).snapshot().toResponse(slot.getGoalName());
    }

    private List<Choice> choices(GameRun run) {
        return choiceRepo.findByRun_IdOrderByStep(run.getId()).stream()
                .map(c -> new Choice(c.getSceneId(), c.getOptionId(), c.getCoinsAfter(), c.getThinkMs())).toList();
    }

    private GameRelease currentRelease() {
        return releaseRepo.findFirstByIsCurrentTrue().orElseThrow(() -> new AppException(ErrorCode.PLAY_PAUSED));
    }

    /** Bản không phải khuôn days-1 (nội dung game cũ, lúc đang chuyển) → 7007. */
    private Content content(GameRelease release) {
        Content cached = contents.get(release.getId());
        if (cached != null) return cached;
        List<JsonNode> chapters = new ArrayList<>();
        for (ReleaseChapter rc : releaseChapterRepo.findByRelease_IdOrderByChapter_ChapterNumberAsc(release.getId())) {
            try {
                chapters.add(objectMapper.readTree(rc.getContent().replace(ContentServiceImpl.ASSET_PLACEHOLDER, assetBase)));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("JSON bản phát hành " + release.getVersion() + " hỏng", e);
            }
        }
        if (chapters.isEmpty() || !chapters.stream().allMatch(c -> FORMAT.equals(c.path("format").asText()) && c.has("rules"))) {
            throw new AppException(ErrorCode.PLAY_PAUSED);
        }
        Content content = new Content(chapters, chapters.get(0).get("rules"));
        contents.put(release.getId(), content);
        return content;
    }

    private static LearnerSlot requirePlayable(LearnerSlot slot) {
        if (slot == null || slot.getStatus() == SlotStatus.WIPED) throw new AppException(ErrorCode.SLOT_NOT_FOUND);
        if (slot.getStatus() == SlotStatus.ARCHIVED) throw new AppException(ErrorCode.SLOT_ARCHIVED);
        return slot;
    }
}
