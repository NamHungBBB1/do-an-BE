package com.doan.game.service.impl;

import com.doan.game.DTO.request.CreateReleaseRequest;
import com.doan.game.DTO.request.GamePreviewRequest;
import com.doan.game.DTO.request.RecallReleaseRequest;
import com.doan.game.DTO.request.ReviewDraftRequest;
import com.doan.game.DTO.request.SubmitDraftRequest;
import com.doan.game.DTO.response.ChapterSummaryResponse;
import com.doan.game.DTO.response.ContentIssue;
import com.doan.game.DTO.response.DraftContentResponse;
import com.doan.game.DTO.response.DraftSavedResponse;
import com.doan.game.DTO.response.GamePreviewResponse;
import com.doan.game.DTO.response.ReleasePlanResponse;
import com.doan.game.DTO.response.DraftSummaryResponse;
import com.doan.game.DTO.response.ReleaseSummaryResponse;
import com.doan.game.entity.Account;
import com.doan.game.entity.Chapter;
import com.doan.game.entity.ChapterDraft;
import com.doan.game.entity.GameRelease;
import com.doan.game.entity.ReleaseChapter;
import com.doan.game.enums.ChangeClass;
import com.doan.game.enums.DraftStatus;
import com.doan.game.enums.Role;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.AccountRoleRepository;
import com.doan.game.repository.ChapterDraftRepository;
import com.doan.game.repository.ChapterRepository;
import com.doan.game.repository.GameReleaseRepository;
import com.doan.game.repository.ReleaseChapterRepository;
import com.doan.game.service.ContentService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Ruột nội dung game: nháp, duyệt, phát hành, chơi thử. Khuôn chương là {@code days-1} ({@link ContentSchema}); trường lạ giữ nguyên.
 *
 * Đường dẫn ảnh / giọng trong JSON lưu dạng {{ASSET_BASE}}/a/<hash>.webp: bản phát hành vẫn đóng băng
 * đúng tệp nào, còn đổi domain CDN chỉ đổi app.assets.base-url, không phải phát hành lại.
 */
@Service
public class ContentServiceImpl implements ContentService {

    private static final Logger log = LoggerFactory.getLogger(ContentServiceImpl.class);
    static final String ASSET_PLACEHOLDER = "{{ASSET_BASE}}";
    /** Game 14 ngày luôn đủ bốn chương; bản phát hành nào cũng gồm đúng bốn chương này. */
    private static final List<String> GAME_CHAPTERS = List.of("CH01", "CH02", "CH03", "CH04");
    private static final String PREVIEW_GOAL = "Món em thích";
    /** JSON một chương FE hiện ~20–35 KB; chặn 2 MB để không ai nhét ảnh base64 vào DB. */
    private static final int MAX_CONTENT_BYTES = 2 * 1024 * 1024;

    private final ChapterRepository chapterRepo;
    private final ChapterDraftRepository draftRepo;
    private final GameReleaseRepository releaseRepo;
    private final ReleaseChapterRepository releaseChapterRepo;
    private final AccountRepository accountRepo;
    private final AccountRoleRepository accountRoleRepo;
    private final ObjectMapper objectMapper;
    private final ContentSchema contentSchema;
    private final Clock clock;
    private final String assetBase;
    private final VoiceKeys voiceKeys;
    private final Personalizer personalizer;
    private final ArchivePolicy archivePolicy;
    /** Nội dung chơi máy đạt gần nhất: xem trước rồi phát hành ngay thì khỏi chơi lại vài giây. */
    private volatile String machineChecked;

    public ContentServiceImpl(ChapterRepository chapterRepo, ChapterDraftRepository draftRepo,
                              GameReleaseRepository releaseRepo, ReleaseChapterRepository releaseChapterRepo,
                              AccountRepository accountRepo, AccountRoleRepository accountRoleRepo,
                              ObjectMapper objectMapper, ContentSchema contentSchema, Clock clock,
                              @Value("${app.assets.base-url}") String assetBase, VoiceKeys voiceKeys,
                              Personalizer personalizer, ArchivePolicy archivePolicy) {
        this.chapterRepo = chapterRepo;
        this.draftRepo = draftRepo;
        this.releaseRepo = releaseRepo;
        this.releaseChapterRepo = releaseChapterRepo;
        this.accountRepo = accountRepo;
        this.accountRoleRepo = accountRoleRepo;
        this.objectMapper = objectMapper;
        this.contentSchema = contentSchema;
        this.clock = clock;
        this.assetBase = assetBase.replaceAll("/+$", "");
        this.voiceKeys = voiceKeys;
        this.personalizer = personalizer;
        this.archivePolicy = archivePolicy;
    }

    // ------------------------------------------------------------------ đọc (công khai)
    @Override
    @Transactional(readOnly = true)
    public ReleaseSummaryResponse currentRelease() {
        return toSummary(requireCurrent());
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReleaseSummaryResponse> listReleases() {
        // Theo số hiệu, mới nhất trước — không theo releasedAt: sau thu hồi / lùi bản hai thứ tự này lệch nhau.
        return releaseRepo.findAll().stream()
                .sorted((a, b) -> compareVersion(b.getVersion(), a.getVersion()))
                .map(this::toSummary).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public JsonNode releaseChapter(String version, String code) {
        GameRelease release = releaseRepo.findByVersion(version)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có phiên bản " + version));
        return publicView(release, code);
    }

    @Override
    @Transactional(readOnly = true)
    public JsonNode releaseChapterFor(String version, String code, java.util.Map<String, String> labels) {
        GameRelease release = releaseRepo.findByVersion(version)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có phiên bản " + version));
        return chapterOf(release, code, labels);
    }

    @Override
    @Transactional(readOnly = true)
    public JsonNode currentChapter(String code) {
        return publicView(requireCurrent(), code);
    }

    // ------------------------------------------------------------------ ghi (Studio, theo vai — PR B 21/10)
    @Override
    @Transactional
    public DraftSavedResponse saveDraft(UUID callerId, String code, Integer baseRevision, JsonNode content) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_EDITOR);
        if (!GAME_CHAPTERS.contains(code)) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "code: một trong " + GAME_CHAPTERS);
        }
        contentSchema.requireShape(content);
        int number = GAME_CHAPTERS.indexOf(code) + 1;
        // Giọng đọc (03/11, spec 4.3): BE tự gắn voiceUrl cho câu đã có tệp khớp khoá, gỡ câu không khớp — editor không tự ghi.
        voiceKeys.attach(content);
        String json = normalize(content);
        Instant now = Instant.now(clock);
        Account editor = accountRepo.findById(callerId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "account " + callerId));

        Chapter chapter = chapterRepo.findByCode(code).orElseGet(() -> {
            Chapter c = new Chapter();
            c.setCode(code);
            c.setChapterNumber(number);
            c.setCreatedAt(now);
            return c;
        });
        chapter.setTitle(content.path("title").asText(chapter.getTitle() == null ? code : chapter.getTitle()));
        Chapter saved = chapterRepo.save(chapter);

        // Một bản nháp sống mỗi chương, lưu đè. Đang chờ duyệt thì khoá: Reviewer phải duyệt đúng thứ đã gửi.
        // Sửa nháp REJECTED / APPROVED thì về DRAFT — phiếu duyệt cũ hết giá trị. Dòng RELEASED là lịch sử (state
        // machine X.5: trạng thái cuối) — sửa tiếp thì mở dòng mới, revision nối tiếp (PR C, 23/10).
        ChapterDraft latest = draftRepo.findFirstByChapter_IdOrderByRevisionDesc(saved.getId()).orElse(null);
        // Chốt chặn lưu trữ (27/11): tệp đã chuyển đi không được thành "đang dùng" lại khi chưa khôi phục; tệp đang đếm thì gỡ
        // đồng hồ ngay (03/12). Đặt SAU khoá dòng nháp để thứ tự khoá (nháp → dòng lưu trữ) giống phát hành.
        archivePolicy.requireFilesUsable(json, true, callerId);
        if (latest != null && latest.getStatus() == DraftStatus.SUBMITTED) {
            throw new AppException(ErrorCode.DRAFT_STATE_CONFLICT, code + " đang chờ duyệt — rút lại rồi mới sửa");
        }
        if (baseRevision != null && baseRevision != (latest == null ? 0 : latest.getRevision())) {
            throw new AppException(ErrorCode.DRAFT_CHANGED, code + " đang ở bản " + (latest == null ? 0 : latest.getRevision()));
        }
        ChapterDraft draft = latest;
        if (draft == null || draft.getStatus() == DraftStatus.RELEASED) {
            draft = new ChapterDraft();
            draft.setChapter(saved);
            draft.setCreatedAt(now);
            draft.setRevision(latest == null ? 0 : latest.getRevision());
        }
        draft.setContent(json);
        draft.setStatus(DraftStatus.DRAFT);
        draft.setEditor(editor);
        draft.setRevision(draft.getRevision() + 1);
        draft.setUpdatedAt(now);
        draftRepo.save(draft);
        log.info("Lưu nháp chương {} (revision {}) bởi {}", code, draft.getRevision(), callerId);
        return new DraftSavedResponse(saved.getCode(), saved.getChapterNumber(), saved.getTitle(), draft.getRevision(),
                contentSchema.check(workingGame()), personalizationWarnings(content));
    }

    @Override
    public JsonNode sceneSchema() {
        return contentSchema.schema();
    }

    @Override
    @Transactional
    public ReleaseSummaryResponse publish(UUID callerId, CreateReleaseRequest req) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_MANAGER);
        ReleasePlan plan = plan(callerId, true);
        String version = plan.version();
        ChangeClass top = plan.top();
        String asked = req == null || req.version() == null ? "" : req.version().trim();
        if (!asked.isEmpty() && !asked.equals(version)) {
            throw new AppException(ErrorCode.RELEASE_VERSION_MISMATCH, "loại " + top + " → phải là " + version);
        }
        Map<UUID, ReleaseChapter> frozen = plan.frozen();
        List<ChapterDraft> approved = plan.approved();
        Instant now = Instant.now(clock);
        Account publisher = accountRepo.findById(callerId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "account " + callerId));

        GameRelease release = new GameRelease();
        release.setVersion(version);
        release.setNote(req == null || req.note() == null || req.note().isBlank() ? null : req.note().trim());
        release.setReleasedBy(publisher);
        release.setReleasedAt(now);
        release.setCurrent(false);
        release.setChangeClass(top);
        try {
            release = releaseRepo.saveAndFlush(release);
        } catch (DataIntegrityViolationException e) {
            // Lần phát hành đầu chưa có dòng current để khoá: hai lần bấm cùng lúc đụng UNIQUE(version).
            throw new AppException(ErrorCode.RELEASE_VERSION_TAKEN, version);
        }
        // Đóng băng: chép nguyên JSON sang ReleaseChapter kèm hash; nháp sửa tiếp không ảnh hưởng. Luật chơi chép vào cả bốn chương,
        // kể cả chương không sửa: lượt đang chơi chỉ đọc bản đã ghim nên đổi rules trong code không đổi luật giữa chừng.
        Map<UUID, ChapterDraft> changed = approved.stream().collect(Collectors.toMap(d -> d.getChapter().getId(), Function.identity()));
        for (Chapter c : plan.chapters()) {
            ChapterDraft d = changed.get(c.getId());
            // Đóng băng kèm giọng đã sinh tới lúc phát hành (câu chưa có giọng thì không có voiceUrl — FE hiện chữ).
            String content = d == null ? frozen.get(c.getId()).getContent() : voiceKeys.freezeJson(d.getContent());
            ObjectNode root = (ObjectNode) parse(content, c.getCode());
            root.set("rules", contentSchema.rules());
            String frozenJson = write(root);
            if (d != null) {
                archivePolicy.requireFilesUsable(frozenJson, false, callerId);
                d.setStatus(DraftStatus.RELEASED);
            }
            saveReleaseChapter(release, c, frozenJson, sha256(frozenJson));
        }
        moveCurrentPointer(release);
        log.info("Phát hành {} ({}, {} chương đổi) bởi {}", version, top, approved.size(), callerId);
        return toSummary(release);
    }

    @Override
    @Transactional(readOnly = true)
    public ReleasePlanResponse previewRelease(UUID callerId) {
        ReleasePlan plan = plan(callerId, false);
        return new ReleasePlanResponse(plan.version(), plan.top(),
                plan.current() == null ? null : plan.current().getVersion(),
                plan.approved().stream().map(ContentServiceImpl::toDraftSummary).toList());
    }

    /** Kết quả gom nháp của một lần phát hành — dùng chung cho publish và xem trước. */
    private record ReleasePlan(GameRelease current, List<Chapter> chapters, Map<UUID, ReleaseChapter> frozen,
                               List<ChapterDraft> approved, ChangeClass top, String version) {
    }

    /** lock = true: khoá con trỏ bản hiện tại và các dòng nháp (publish); false: chỉ đọc (xem trước). */
    private ReleasePlan plan(UUID callerId, boolean lock) {
        // Khoá con trỏ trước: phát hành / đổi bản / thu hồi chạy lần lượt.
        GameRelease current = (lock ? releaseRepo.lockCurrent() : releaseRepo.findByIsCurrentTrue())
                .stream().findFirst().orElse(null);
        List<GameRelease> all = releaseRepo.findAll();
        if (current != null && all.stream().anyMatch(r -> r.getRecalledAt() == null
                && compareVersion(r.getVersion(), current.getVersion()) > 0)) {
            // Phát hành chồng lên bản đã bị lùi sẽ lặng lẽ đánh rơi thay đổi của bản mới hơn.
            throw new AppException(ErrorCode.RELEASE_STATE_CONFLICT, "bản đang chạy " + current.getVersion()
                    + " không phải bản mới nhất — thu hồi bản mới hơn hoặc đặt lại nó làm hiện tại trước");
        }
        Map<UUID, ReleaseChapter> frozen = current == null ? Map.of()
                : releaseChapterRepo.findByRelease_IdOrderByChapter_ChapterNumberAsc(current.getId()).stream()
                        .collect(Collectors.toMap(rc -> rc.getChapter().getId(), Function.identity()));

        // Chỉ nháp ĐÃ DUYỆT (lưu sau khi duyệt thì về DRAFT, nên APPROVED luôn là đúng bản đã duyệt).
        List<ChapterDraft> approved = new ArrayList<>();
        List<Chapter> chapters = new ArrayList<>();
        Map<String, JsonNode> game = new LinkedHashMap<>();
        ChangeClass top = null;
        for (Chapter c : gameChapters()) {
            ReleaseChapter running = frozen.get(c.getId());
            ChapterDraft d = (lock ? draftRepo.findFirstByChapter_IdOrderByRevisionDesc(c.getId())
                    : draftRepo.findTopByChapter_IdOrderByRevisionDesc(c.getId())).orElse(null);
            if (d == null || d.getStatus() != DraftStatus.APPROVED) {
                if (running != null) {
                    chapters.add(c);
                    game.put(c.getCode(), parse(running.getContent(), c.getCode()));
                }
                continue;
            }
            if (d.getEditor() != null && d.getEditor().getId().equals(callerId)) {
                throw new AppException(ErrorCode.SELF_PUBLISH_FORBIDDEN, c.getCode());
            }
            // Thêm chương luôn là MAJOR (quy tắc 05/10 mục 3), dù nháp ghi loại thấp hơn.
            ChangeClass cls = frozen.containsKey(c.getId()) ? d.getChangeClass() : ChangeClass.MAJOR;
            top = top == null || rank(cls) > rank(top) ? normalize(cls) : top;
            approved.add(d);
            chapters.add(c);
            game.put(c.getCode(), parse(d.getContent(), c.getCode()));
        }
        // Không có nháp nào nhưng luật trong code đã khác luật của bản đang chạy thì vẫn phát hành được, tính là đổi lớn.
        if (approved.isEmpty() && (game.size() < GAME_CHAPTERS.size() || game.values().stream()
                .anyMatch(c -> !c.has("rules") || c.get("rules").equals(contentSchema.rules())))) {
            throw new AppException(ErrorCode.NO_APPROVED_DRAFT);
        }
        List<String> missing = GAME_CHAPTERS.stream().filter(code -> !game.containsKey(code)).toList();
        if (!missing.isEmpty()) {
            throw new AppException(ErrorCode.RELEASE_INCOMPLETE, "còn thiếu " + String.join(", ", missing));
        }
        requireNoErrors(contentSchema.check(game));
        requireMachinePlay(game);
        top = normalize(top);
        String version = nextVersion(all.stream().map(GameRelease::getVersion).toList(), top);
        return new ReleasePlan(current, chapters, frozen, approved, top, version);
    }

    @Override
    @Transactional
    public ReleaseSummaryResponse setCurrent(UUID callerId, String version) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_MANAGER);
        releaseRepo.lockCurrent();
        GameRelease release = releaseRepo.findByVersion(version)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có phiên bản " + version));
        if (release.getRecalledAt() != null) {
            throw new AppException(ErrorCode.RELEASE_STATE_CONFLICT, version + " đã bị thu hồi — phát hành bản sửa");
        }
        archivePolicy.requireReleaseUsable(version, chapterJsons(release), callerId);
        moveCurrentPointer(release);
        log.info("Đổi bản hiện tại sang {} bởi {}", version, callerId);
        return toSummary(release);
    }

    @Override
    @Transactional
    public ReleaseSummaryResponse recall(UUID callerId, String version, RecallReleaseRequest req) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_MANAGER);
        String reason = req == null || req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
        if (reason == null) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "reason: thu hồi phải ghi lý do");
        }
        releaseRepo.lockCurrent();
        GameRelease target = releaseRepo.findByVersion(version)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có phiên bản " + version));
        if (!target.isCurrent()) {
            throw new AppException(ErrorCode.RELEASE_STATE_CONFLICT, "chỉ thu hồi được bản đang chạy");
        }
        // Lùi về bản chưa thu hồi, cũ hơn, mới nhất. Không còn bản nào thì từ chối: không có bản hiện tại là game chết.
        GameRelease previous = releaseRepo.findAll().stream()
                .filter(r -> r.getRecalledAt() == null && compareVersion(r.getVersion(), version) < 0)
                .max((a, b) -> compareVersion(a.getVersion(), b.getVersion()))
                .orElseThrow(() -> new AppException(ErrorCode.RELEASE_STATE_CONFLICT,
                        "không còn bản cũ hơn để lùi về — phát hành bản sửa thay vì thu hồi"));
        // Lùi về bản đã lưu trữ = đưa nó lên chạy khi tệp của nó có thể không còn: khôi phục bản đó trước.
        archivePolicy.requireReleaseUsable(previous.getVersion(), chapterJsons(previous), callerId);
        target.setRecalledAt(Instant.now(clock));
        target.setRecalledBy(accountRepo.findById(callerId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "account " + callerId)));
        target.setRecallReason(reason);
        moveCurrentPointer(previous);
        log.info("Thu hồi {} → bản hiện tại {} bởi {}: {}", version, previous.getVersion(), callerId, reason);
        return toSummary(previous);
    }

    @Override
    @Transactional(readOnly = true)
    public DraftContentResponse draftContent(String code) {
        Chapter chapter = chapterRepo.findByCode(code)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có chương " + code));
        ChapterDraft d = draftRepo.findTopByChapter_IdOrderByRevisionDesc(chapter.getId())
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "chương " + code + " chưa có nháp"));
        // Gắn giọng lúc đọc: câu vừa được máy sinh nộp có voiceUrl ngay, không cần lưu lại nháp.
        return new DraftContentResponse(toDraftSummary(d),
                parse(voiceKeys.attachJson(d.getContent()).replace(ASSET_PLACEHOLDER, assetBase), code),
                contentSchema.check(workingGame()), personalizationWarnings(parse(d.getContent(), code)));
    }

    @Override
    @Transactional(readOnly = true)
    public GamePreviewResponse preview(GamePreviewRequest req) {
        Map<String, JsonNode> game = workingGame();
        List<JsonNode> playable = game.entrySet().stream().filter(e -> ContentSchema.isDays(e.getValue()))
                .map(e -> parse(write(e.getValue()).replace(ASSET_PLACEHOLDER, assetBase), e.getKey())).toList();
        if (playable.stream().allMatch(c -> c.path("scenes").isEmpty())) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "chưa có cảnh nào để chơi thử");
        }
        try {
            return GameTrial.preview(new GamePlayer.Content(playable, contentSchema.rules()), req, PREVIEW_GOAL);
        } catch (AppException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("Chơi thử dừng giữa chừng: {}", e.toString());
            requireNoErrors(contentSchema.check(game));
            throw new AppException(ErrorCode.UNCATEGORIZED, "chơi thử dừng giữa chừng");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<DraftSummaryResponse> listDrafts() {
        // ponytail: một truy vấn mỗi chương (8 chương); gộp thành một query nếu số chương lớn lên.
        List<DraftSummaryResponse> out = new ArrayList<>();
        for (Chapter c : chapterRepo.findAllByOrderByChapterNumberAsc()) {
            draftRepo.findTopByChapter_IdOrderByRevisionDesc(c.getId()).ifPresent(d -> out.add(toDraftSummary(d)));
        }
        return out;
    }

    @Override
    @Transactional
    public DraftSummaryResponse submitDraft(UUID callerId, String code, SubmitDraftRequest req) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_EDITOR);
        ChapterDraft draft = requireDraft(code);
        requireStatus(draft, DraftStatus.DRAFT, "chỉ gửi duyệt được nháp DRAFT (bị trả về thì sửa trước)");
        if (req == null || req.changeClass() == null) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "changeClass: PATCH, MINOR hoặc MAJOR");
        }
        archivePolicy.requireFilesUsable(draft.getContent(), true, callerId);
        // Lỗi của cả game (thiếu chương, thiếu lần đo) chưa chặn ở đây: bốn chương gửi duyệt lần lượt, phát hành mới kiểm trọn.
        requireNoErrors(contentSchema.check(workingGame()).stream().filter(i -> code.equals(i.chapter())).toList());
        draft.setChangeClass(req.changeClass());
        if (req.note() != null && !req.note().isBlank()) {
            draft.setChangeNote(req.note().trim());
        }
        draft.setStatus(DraftStatus.SUBMITTED);
        draft.setSubmittedAt(Instant.now(clock));
        log.info("Gửi duyệt {} (revision {}, {}) bởi {}", code, draft.getRevision(), req.changeClass(), callerId);
        return toDraftSummary(draftRepo.save(draft));
    }

    @Override
    @Transactional
    public DraftSummaryResponse withdrawDraft(UUID callerId, String code) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_EDITOR);
        ChapterDraft draft = requireDraft(code);
        requireStatus(draft, DraftStatus.SUBMITTED, "chỉ rút được nháp đang chờ duyệt");
        if (draft.getEditor() == null || !draft.getEditor().getId().equals(callerId)) {
            throw new AppException(ErrorCode.FORBIDDEN, "chỉ người sửa nháp mới rút lại được");
        }
        draft.setStatus(DraftStatus.DRAFT);
        return toDraftSummary(draftRepo.save(draft));
    }

    @Override
    @Transactional
    public DraftSummaryResponse reviewDraft(UUID callerId, String code, ReviewDraftRequest req) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_REVIEWER);
        ChapterDraft draft = requireDraft(code);
        requireStatus(draft, DraftStatus.SUBMITTED, "chỉ duyệt được nháp đang chờ duyệt");
        if (req == null || req.pass() == null) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "pass: true (duyệt) hoặc false (trả về)");
        }
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        if (!req.pass() && note == null) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "note: trả về phải ghi lý do");
        }
        // Duyệt hai người: so với người lưu nháp cuối cùng, kể cả khi người duyệt là ADMIN.
        if (draft.getEditor() != null && draft.getEditor().getId().equals(callerId)) {
            throw new AppException(ErrorCode.SELF_REVIEW_FORBIDDEN, code);
        }
        Account reviewer = accountRepo.findById(callerId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "account " + callerId));
        if (req.changeClass() != null) {
            draft.setChangeClass(req.changeClass());
        }
        draft.setStatus(req.pass() ? DraftStatus.APPROVED : DraftStatus.REJECTED);
        draft.setReviewer(reviewer);
        draft.setReviewNote(note);
        draft.setReviewedAt(Instant.now(clock));
        draft.setReviewedRevision(draft.getRevision());
        log.info("Duyệt {} (revision {}) → {} bởi {}", code, draft.getRevision(), draft.getStatus(), callerId);
        return toDraftSummary(draftRepo.save(draft));
    }

    // ------------------------------------------------------------------ lõi
    /** Vai tra DB (AccountRole), không tin JWT — cùng cách QuestionBankServiceImpl. */
    private void requireAnyRole(UUID callerId, Role... roles) {
        for (Role r : roles) {
            if (accountRoleRepo.existsByAccount_IdAndRole(callerId, r)) {
                return;
            }
        }
        throw new AppException(ErrorCode.FORBIDDEN, "cần một trong các vai " + Arrays.toString(roles));
    }

    private ChapterDraft requireDraft(String code) {
        Chapter chapter = chapterRepo.findByCode(code)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có chương " + code));
        return draftRepo.findFirstByChapter_IdOrderByRevisionDesc(chapter.getId())
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "chương " + code + " chưa có nháp"));
    }

    private static void requireStatus(ChapterDraft draft, DraftStatus expected, String message) {
        if (draft.getStatus() != expected) {
            throw new AppException(ErrorCode.DRAFT_STATE_CONFLICT, message + " (đang " + draft.getStatus() + ")");
        }
    }

    private static DraftSummaryResponse toDraftSummary(ChapterDraft d) {
        Chapter c = d.getChapter();
        Account editor = d.getEditor();
        Account reviewer = d.getReviewer();
        return new DraftSummaryResponse(c.getCode(), c.getChapterNumber(), c.getTitle(), d.getStatus(),
                d.getChangeClass(), d.getRevision(), d.getChangeNote(),
                editor == null ? null : editor.getId(), editor == null ? null : editor.getDisplayName(),
                d.getSubmittedAt(),
                reviewer == null ? null : reviewer.getId(), reviewer == null ? null : reviewer.getDisplayName(),
                d.getReviewNote(), d.getReviewedAt(), d.getReviewedRevision(), d.getUpdatedAt());
    }

    private GameRelease requireCurrent() {
        return releaseRepo.findFirstByIsCurrentTrue()
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "chưa phát hành bản nào"));
    }

    /** Đường công khai: tên chương và ngày, không bao giờ có cảnh (mã đo, điều kiện nằm trong đó). */
    private JsonNode publicView(GameRelease release, String code) {
        JsonNode c = parse(requireReleaseChapter(release, code).getContent(), code);
        ObjectNode out = objectMapper.createObjectNode();
        out.put("id", code);
        out.set("title", c.path("title"));
        if (c.has("days")) {
            out.set("days", c.get("days"));
        }
        return out.put("releaseVersion", release.getVersion());
    }

    private ReleaseChapter requireReleaseChapter(GameRelease release, String code) {
        return releaseChapterRepo.findByRelease_IdAndChapter_Code(release.getId(), code)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND,
                        "phiên bản " + release.getVersion() + " không có chương " + code));
    }

    /** Chương game CŨ ghép theo nhãn cá nhân hoá của bé; gỡ cùng phần cá nhân hoá. */
    private JsonNode chapterOf(GameRelease release, String code, Map<String, String> labels) {
        String raw = requireReleaseChapter(release, code).getContent();
        JsonNode src = parse(raw, code);
        if (ContentSchema.isDays(src)) {
            throw new AppException(ErrorCode.NOT_FOUND, "phiên bản " + release.getVersion() + " chơi qua /api/play/run");
        }
        // Giọng gắn lại sau khi ghép vì khoá giọng tính trên chữ đã thay token. Chương không cá nhân hoá: giọng đã gắn lúc phát hành.
        String variantKey = Personalizer.BASE_KEY;
        if (raw.contains("\"personalization\"") || raw.contains("\"variants\"")) {
            variantKey = personalizer.variantKey(src, labels);
            Set<String> ready = VoiceKeys.frozenReady(src);   // đóng băng lúc phát hành; bản cũ không có → hỏi DB
            JsonNode composed = personalizer.compose(src, labels);
            raw = write(ready != null ? voiceKeys.attachWith(composed, ready) : voiceKeys.attach(composed));
        }
        // Thay tiền tố kho file lúc trả: JSON đóng băng giữ placeholder, đổi domain không cần phát hành lại.
        ObjectNode node = (ObjectNode) parse(raw.replace(ASSET_PLACEHOLDER, assetBase), code);
        // FE giữ tới hết chương như releaseVersion; báo cáo đợt sau dùng để hiện đúng chữ trẻ đã thấy.
        return node.put("releaseVersion", release.getVersion()).put("variantKey", variantKey);
    }

    private List<String> chapterJsons(GameRelease release) {
        return releaseChapterRepo.findByRelease_IdOrderByChapter_ChapterNumberAsc(release.getId()).stream()
                .map(ReleaseChapter::getContent).toList();
    }

    /** Đúng một bản isCurrent = true. */
    private void moveCurrentPointer(GameRelease target) {
        for (GameRelease r : releaseRepo.findByIsCurrentTrue()) {
            if (!r.getId().equals(target.getId())) {
                r.setCurrent(false);
                releaseRepo.save(r);
            }
        }
        target.setCurrent(true);
        releaseRepo.save(target);
    }

    private ReleaseSummaryResponse toSummary(GameRelease r) {
        List<ChapterSummaryResponse> chapters = releaseChapterRepo
                .findByRelease_IdOrderByChapter_ChapterNumberAsc(r.getId()).stream()
                .map(rc -> new ChapterSummaryResponse(rc.getChapter().getCode(),
                        rc.getChapter().getChapterNumber(), rc.getChapter().getTitle()))
                .toList();
        return new ReleaseSummaryResponse(r.getVersion(), r.getReleasedAt(), r.getNote(), r.isCurrent(),
                r.getChangeClass(), r.getRecalledAt(), chapters);
    }

    private void saveReleaseChapter(GameRelease release, Chapter chapter, String content, String hash) {
        ReleaseChapter rc = new ReleaseChapter();
        rc.setRelease(release);
        rc.setChapter(chapter);
        rc.setContent(content);
        rc.setContentHash(hash);
        releaseChapterRepo.save(rc);
    }

    /** So SemVer theo SỐ — so chuỗi thì "1.10.0" < "1.9.0". */
    static int compareVersion(String a, String b) {
        int[] x = parseVersion(a);
        int[] y = parseVersion(b);
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) {
                return Integer.compare(x[i], y[i]);
            }
        }
        return 0;
    }

    private static int[] parseVersion(String v) {
        return Arrays.stream(v.split("\\.")).mapToInt(Integer::parseInt).toArray();
    }

    /**
     * Số hiệu kế tiếp tính từ bản LỚN NHẤT từng phát hành, kể cả bản đã thu hồi (tính từ bản hiện tại thì sau khi lùi
     * bản sẽ ra số đã có). Chưa có bản nào → 1.0.0.
     */
    static String nextVersion(List<String> existing, ChangeClass cls) {
        String max = existing.stream().max(ContentServiceImpl::compareVersion).orElse(null);
        if (max == null) {
            return "1.0.0";
        }
        int[] v = parseVersion(max);
        return switch (normalize(cls)) {
            case MAJOR -> (v[0] + 1) + ".0.0";
            case MINOR -> v[0] + "." + (v[1] + 1) + ".0";
            case PATCH -> v[0] + "." + v[1] + "." + (v[2] + 1);
        };
    }

    /** Thiếu loại thì xếp cao nhất (quy tắc 05/10: nghi ngờ thì xếp loại cao hơn). */
    private static ChangeClass normalize(ChangeClass c) {
        return c == null ? ChangeClass.MAJOR : c;
    }

    /** Xếp hạng bằng tay: enum ChangeClass sinh theo abc (MAJOR, MINOR, PATCH) nên ordinal() / compareTo sai thứ tự. */
    private static int rank(ChangeClass c) {
        return switch (normalize(c)) {
            case PATCH -> 1;
            case MINOR -> 2;
            case MAJOR -> 3;
        };
    }

    private List<Chapter> gameChapters() {
        return chapterRepo.findAllByOrderByChapterNumberAsc().stream().filter(c -> GAME_CHAPTERS.contains(c.getCode())).toList();
    }

    /** Cả game như người soạn đang thấy: nháp mới nhất của từng chương, chương không có nháp mới thì lấy bản đang chạy. */
    private Map<String, JsonNode> workingGame() {
        GameRelease current = releaseRepo.findFirstByIsCurrentTrue().orElse(null);
        Map<String, JsonNode> game = new LinkedHashMap<>();
        for (Chapter c : gameChapters()) {
            ChapterDraft d = draftRepo.findTopByChapter_IdOrderByRevisionDesc(c.getId()).orElse(null);
            String running = current == null || d != null && d.getStatus() != DraftStatus.RELEASED ? null
                    : releaseChapterRepo.findByRelease_IdAndChapter_Code(current.getId(), c.getCode())
                            .map(ReleaseChapter::getContent).orElse(null);
            String json = running != null ? running : d == null ? null : d.getContent();
            if (json != null) {
                game.put(c.getCode(), parse(json, c.getCode()));
            }
        }
        return game;
    }

    private void requireMachinePlay(Map<String, JsonNode> game) {
        String hash = sha256(game.toString());
        if (hash.equals(machineChecked)) {
            return;
        }
        String problem;
        try {
            problem = GameTrial.machineProblem(new GamePlayer.Content(game.values(), contentSchema.rules()));
        } catch (RuntimeException e) {
            log.error("Chơi máy hỏng", e);
            problem = "chơi máy bị dừng giữa chừng: " + e.getMessage();
        }
        if (problem != null) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, problem);
        }
        machineChecked = hash;
    }

    private static void requireNoErrors(List<ContentIssue> issues) {
        List<ContentIssue> errors = issues.stream().filter(ContentIssue::error).toList();
        if (!errors.isEmpty()) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, ContentSchema.summary(errors));
        }
    }

    /** Chỉ chương game cũ mới có; gỡ cùng phần cá nhân hoá. */
    private List<String> personalizationWarnings(JsonNode content) {
        return personalizer.check(content).stream().map(p -> "cá nhân hoá: " + p).toList();
    }

    /**
     * Nháp tải về (GET …/draft) đã thay placeholder bằng URL thật; lưu lại thì đổi về placeholder để bản phát hành không dính
     * domain kho file (đổi domain chỉ cần đổi app.assets.base-url).
     */
    private String normalize(JsonNode content) {
        String json = write(content).replace(assetBase, ASSET_PLACEHOLDER);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_BYTES) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "content: quá 2 MB — ảnh / giọng để ở kho file");
        }
        return json;
    }

    private JsonNode parse(String json, String code) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new AppException(ErrorCode.UNCATEGORIZED, "JSON chương hỏng trong DB: " + code);
        }
    }

    private String write(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "content: không ghi được JSON");
        }
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
