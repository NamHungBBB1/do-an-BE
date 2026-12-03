package com.doan.game.service.impl;

import com.doan.game.DTO.request.CreateReleaseRequest;
import com.doan.game.DTO.request.RecallReleaseRequest;
import com.doan.game.DTO.request.ReviewDraftRequest;
import com.doan.game.DTO.request.SubmitDraftRequest;
import com.doan.game.DTO.response.ChapterSummaryResponse;
import com.doan.game.DTO.response.DraftContentResponse;
import com.doan.game.DTO.response.DraftSavedResponse;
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
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Ruột nội dung game, giai đoạn 1 (09/10). Nội dung lưu NGUYÊN hình dạng JSON của FE
 * (chapterNV2VisualNovel.js: id, title, initialStats, sprites, scenes[], endingRules…) — BE không hiểu
 * từng trường, chỉ kiểm phần cấu trúc dùng để chuyển cảnh và thay tiền tố kho file lúc trả.
 *
 * Đường dẫn ảnh / giọng trong JSON lưu dạng {{ASSET_BASE}}/a/<hash>.webp: bản phát hành vẫn đóng băng
 * đúng tệp nào, còn đổi domain CDN chỉ đổi app.assets.base-url, không phải phát hành lại.
 */
@Service
public class ContentServiceImpl implements ContentService {

    private static final Logger log = LoggerFactory.getLogger(ContentServiceImpl.class);
    static final String ASSET_PLACEHOLDER = "{{ASSET_BASE}}";
    private static final Pattern CODE = Pattern.compile("^CH(\\d{1,2})$");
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
        return chapterOf(release, code, java.util.Map.of(), false);
    }

    @Override
    @Transactional(readOnly = true)
    public JsonNode releaseChapterFor(String version, String code, java.util.Map<String, String> labels) {
        GameRelease release = releaseRepo.findByVersion(version)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có phiên bản " + version));
        return chapterOf(release, code, labels, true);
    }

    @Override
    @Transactional(readOnly = true)
    public JsonNode currentChapter(String code) {
        return chapterOf(requireCurrent(), code, java.util.Map.of(), false);
    }

    // ------------------------------------------------------------------ ghi (Studio, theo vai — PR B 21/10)
    @Override
    @Transactional
    public DraftSavedResponse saveDraft(UUID callerId, String code, JsonNode content) {
        requireAnyRole(callerId, Role.ADMIN, Role.GAME_EDITOR);
        int number = parseChapterNumber(code);
        // Giọng đọc (03/11, spec 4.3): BE tự gắn voiceUrl cho câu đã có tệp khớp khoá, gỡ câu không khớp — editor không tự ghi.
        voiceKeys.attach(content);
        Normalized normalized = validateAndNormalize(content);
        String json = normalized.json();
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
        return new DraftSavedResponse(saved.getCode(), saved.getChapterNumber(), saved.getTitle(), normalized.warnings());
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
        // Đóng băng: chép nguyên JSON sang ReleaseChapter kèm hash; nháp sửa tiếp không ảnh hưởng.
        Set<UUID> changed = new HashSet<>();
        for (ChapterDraft d : approved) {
            // Đóng băng kèm giọng đã sinh tới lúc phát hành (câu chưa có giọng thì không có voiceUrl — FE hiện chữ).
            String frozenJson = voiceKeys.freezeJson(d.getContent());
            archivePolicy.requireFilesUsable(frozenJson, false, callerId);
            saveReleaseChapter(release, d.getChapter(), frozenJson, sha256(frozenJson));
            d.setStatus(DraftStatus.RELEASED);
            changed.add(d.getChapter().getId());
        }
        // Chương không có nháp duyệt giữ nguyên nội dung (và hash) của bản đang chạy.
        for (ReleaseChapter old : frozen.values()) {
            if (!changed.contains(old.getChapter().getId())) {
                saveReleaseChapter(release, old.getChapter(), old.getContent(), old.getContentHash());
            }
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
    private record ReleasePlan(GameRelease current, Map<UUID, ReleaseChapter> frozen, List<ChapterDraft> approved,
                               ChangeClass top, String version) {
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
        ChangeClass top = null;
        for (Chapter c : chapterRepo.findAllByOrderByChapterNumberAsc()) {
            ChapterDraft d = (lock ? draftRepo.findFirstByChapter_IdOrderByRevisionDesc(c.getId())
                    : draftRepo.findTopByChapter_IdOrderByRevisionDesc(c.getId())).orElse(null);
            if (d == null || d.getStatus() != DraftStatus.APPROVED) {
                continue;
            }
            if (d.getEditor() != null && d.getEditor().getId().equals(callerId)) {
                throw new AppException(ErrorCode.SELF_PUBLISH_FORBIDDEN, c.getCode());
            }
            // Thêm chương luôn là MAJOR (quy tắc 05/10 mục 3), dù nháp ghi loại thấp hơn.
            ChangeClass cls = frozen.containsKey(c.getId()) ? d.getChangeClass() : ChangeClass.MAJOR;
            top = top == null || rank(cls) > rank(top) ? normalize(cls) : top;
            approved.add(d);
        }
        if (approved.isEmpty()) {
            throw new AppException(ErrorCode.NO_APPROVED_DRAFT);
        }
        String version = nextVersion(all.stream().map(GameRelease::getVersion).toList(), top);
        return new ReleasePlan(current, frozen, approved, top, version);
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
        try {
            // Gắn giọng lúc đọc: câu vừa được máy sinh nộp có voiceUrl ngay, không cần lưu lại nháp.
            return new DraftContentResponse(toDraftSummary(d),
                    objectMapper.readTree(voiceKeys.attachJson(d.getContent()).replace(ASSET_PLACEHOLDER, assetBase)),
                    personalizer.check(objectMapper.readTree(d.getContent())).stream().map(p -> "cá nhân hoá: " + p).toList());
        } catch (JsonProcessingException e) {
            throw new AppException(ErrorCode.UNCATEGORIZED, "JSON nháp hỏng trong DB: " + code);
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
        // Bản đưa người duyệt phải chơi được từ đầu tới Kết: lưu nháp cho soạn dở, gửi duyệt thì chặn đường đi chưa trọn.
        try {
            JsonNode root = objectMapper.readTree(draft.getContent());
            contentSchema.requireCompleteFlow(root);
            // Cá nhân hoá là ràng buộc MỀM (Hưng 17/11): cảnh báo hiện khi lưu nháp và trong GET …/draft để Reviewer thấy.
            // Chỉ chặn token ở trường chấm điểm / đường đi — lọt lên thì bé thấy "đúng" mà báo cáo người lớn ghi sai.
            List<String> scoring = personalizer.tokensInScoringFields(root);
            if (!scoring.isEmpty()) {
                throw new AppException(ErrorCode.VALIDATION_FAILED, "cá nhân hoá: "
                        + String.join("; ", scoring.subList(0, Math.min(5, scoring.size())))
                        + (scoring.size() > 5 ? "; … còn " + (scoring.size() - 5) + " chỗ" : ""));
            }
        } catch (JsonProcessingException e) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "content: nháp không đọc được");
        }
        archivePolicy.requireFilesUsable(draft.getContent(), true, callerId);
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

    private JsonNode chapterOf(GameRelease release, String code, java.util.Map<String, String> labels, boolean withKey) {
        ReleaseChapter rc = releaseChapterRepo.findByRelease_IdAndChapter_Code(release.getId(), code)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND,
                        "phiên bản " + release.getVersion() + " không có chương " + code));
        try {
            // Thay tiền tố kho file lúc trả: JSON đóng băng giữ placeholder, đổi domain không cần phát hành lại.
            String raw = rc.getContent();
            // Cá nhân hoá (spec 11/11): đường công khai luôn trả BẢN GỐC (nhãn rỗng) — không bao giờ lộ "{{goal}}" cho FE. Giọng gắn lại
            // sau khi ghép vì khoá giọng tính trên chữ đã thay token. Chương không cá nhân hoá: đi đường cũ, giọng đã gắn lúc phát hành.
            String variantKey = Personalizer.BASE_KEY;
            if (raw.contains("\"personalization\"") || raw.contains("\"variants\"")) {
                JsonNode src = objectMapper.readTree(raw);
                variantKey = personalizer.variantKey(src, labels);
                java.util.Set<String> ready = VoiceKeys.frozenReady(src);   // đóng băng lúc phát hành; bản cũ không có → hỏi DB
                JsonNode composed = personalizer.compose(src, labels);
                raw = objectMapper.writeValueAsString(
                        ready != null ? voiceKeys.attachWith(composed, ready) : voiceKeys.attach(composed));
            }
            JsonNode node = objectMapper.readTree(raw.replace(ASSET_PLACEHOLDER, assetBase));
            ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("releaseVersion", release.getVersion());
            if (withKey) {
                // FE giữ tới hết chương như releaseVersion; báo cáo đợt sau dùng để hiện đúng chữ trẻ đã thấy.
                ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("variantKey", variantKey);
            }
            return node;
        } catch (JsonProcessingException e) {
            throw new AppException(ErrorCode.UNCATEGORIZED, "JSON chương hỏng trong DB: " + code);
        }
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

    static int parseChapterNumber(String code) {
        Matcher m = code == null ? null : CODE.matcher(code.trim().toUpperCase());
        if (m == null || !m.matches()) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "code: dạng CH01…CH99");
        }
        return Integer.parseInt(m.group(1));
    }

    /** Nội dung đã kiểm theo bộ khuôn ({@link ContentSchema}) + cảnh báo trả cho Studio. */
    record Normalized(String json, List<String> warnings) {
    }

    Normalized validateAndNormalize(JsonNode root) {
        // Bộ khuôn: loại cảnh, trường, link cảnh, lựa chọn + khoá, chỉ số, điều kiện, mini-game kind; đường đi chưa trọn chỉ cảnh báo.
        List<String> warnings = contentSchema.validate(root);
        // Cá nhân hoá: chỉ cảnh báo, kể cả lúc gửi duyệt (ràng buộc mềm, Hưng 17/11) — Reviewer thấy lại trong GET …/draft.
        personalizer.check(root).forEach(p -> warnings.add("cá nhân hoá: " + p));
        String json;
        try {
            json = objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "content: không ghi được JSON");
        }
        // Nháp tải về (GET …/draft) đã thay placeholder bằng URL thật; lưu lại thì đổi về placeholder để bản phát hành
        // không dính domain kho file (đổi domain chỉ cần đổi app.assets.base-url).
        json = json.replace(assetBase, ASSET_PLACEHOLDER);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_BYTES) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "content: quá 2 MB — ảnh / giọng để ở kho file");
        }
        return new Normalized(json, warnings);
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
