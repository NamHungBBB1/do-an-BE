package com.doan.game.service.impl;

import com.doan.game.DTO.request.ArchiveSettingsRequest;
import com.doan.game.DTO.response.ArchiveSettingValues;
import com.doan.game.entity.ArchiveItem;
import com.doan.game.entity.ArchiveLog;
import com.doan.game.entity.ArchiveSetting;
import com.doan.game.enums.ArchiveAction;
import com.doan.game.enums.ArchiveKind;
import com.doan.game.enums.ArchiveState;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.ArchiveItemRepository;
import com.doan.game.repository.ArchiveLogRepository;
import com.doan.game.repository.ArchiveSettingRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.stream.Collectors;

/**
 * Luật chung của vòng đời lưu trữ (27/11, spec build/spec-luu-tru-be-2026-11-27.md): chế độ, thời hạn, và chốt chặn ở các luồng
 * đang chạy (mục 8). Tách khỏi ArchiveServiceImpl vì kho ảnh và nội dung cần các chốt này, còn ArchiveServiceImpl lại cần kho ảnh
 * (tập đang dùng) — để chung một lớp là vòng phụ thuộc. Lớp này chỉ đụng hai bảng lưu trữ, không đụng đĩa.
 */
@Component
public class ArchivePolicy {

    private static final Logger log = LoggerFactory.getLogger(ArchivePolicy.class);

    public enum Mode { OFF, DRY_RUN, ON }

    /** Tệp không còn (hoặc sắp không còn) trên máy chủ: không được gắn vào nội dung, không hiện ở kho. */
    static final Set<ArchiveState> GONE = EnumSet.of(ArchiveState.ARCHIVING, ArchiveState.ARCHIVED, ArchiveState.RESTORING);
    static final Set<ArchiveKind> FILE_KINDS = EnumSet.of(ArchiveKind.IMAGE, ArchiveKind.AUDIO);
    private static final Duration DAY = Duration.ofDays(1);

    private final ArchiveItemRepository itemRepo;
    private final ArchiveLogRepository logRepo;
    private final ArchiveSettingRepository settingRepo;
    private final AccountRepository accountRepo;
    private final VoiceKeys voiceKeys;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    /** volatile: test đổi chế độ giữa chừng (ReflectionTestUtils), job đọc ở luồng lập lịch. */
    private volatile Mode mode;
    /** Mặc định của máy chủ (app.archive.*); bảng archive_setting đè từng ô khi khác NULL (03/12). */
    private final ArchiveSettingValues defaults;

    public ArchivePolicy(ArchiveItemRepository itemRepo, ArchiveLogRepository logRepo, ArchiveSettingRepository settingRepo,
                         AccountRepository accountRepo, VoiceKeys voiceKeys, ObjectMapper objectMapper, Clock clock,
                         @Value("${app.archive.mode:OFF}") String mode,
                         @Value("${app.archive.image-days:15}") int imageDays,
                         @Value("${app.archive.audio-days:15}") int audioDays,
                         @Value("${app.archive.release-days:14}") int releaseDays,
                         @Value("${app.archive.warn-asset-days:7}") int warnAssetDays,
                         @Value("${app.archive.warn-release-days:3}") int warnReleaseDays,
                         @Value("${app.archive.keep-releases:4}") int keepReleases) {
        this.itemRepo = itemRepo;
        this.logRepo = logRepo;
        this.settingRepo = settingRepo;
        this.accountRepo = accountRepo;
        this.voiceKeys = voiceKeys;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.mode = parseMode(mode);
        this.defaults = new ArchiveSettingValues(imageDays, audioDays, releaseDays, warnAssetDays, warnReleaseDays,
                Math.max(0, keepReleases));
    }

    /** Giá trị lạ → OFF (chốt chặn số 1): gõ nhầm biến môi trường không được bật thứ gì. */
    static Mode parseMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Mode.OFF;
        }
        try {
            return Mode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            log.warn("app.archive.mode = '{}' không hợp lệ (OFF | DRY_RUN | ON) — coi như OFF", raw);
            return Mode.OFF;
        }
    }

    public Mode mode() {
        return mode;
    }

    public boolean enabled() {
        return mode != Mode.OFF;
    }

    // ------------------------------------------------------------------ thời hạn (03/12, spec 2.1–2.4)
    public ArchiveSettingValues defaults() {
        return defaults;
    }

    /** Dòng cấu hình duy nhất (rỗng khi admin chưa đổi lần nào). */
    public Optional<ArchiveSetting> settingRow() {
        return settingRepo.findAll().stream().findFirst();
    }

    /** Giá trị hiệu lực, đọc lại mỗi lần gọi: đổi trên web có hiệu lực ngay. Một truy vấn — vòng lặp lấy một lần rồi dùng lại. */
    public ArchiveSettingValues values() {
        return effective(settingRow().orElse(null));
    }

    public ArchiveSettingValues effective(ArchiveSetting row) {
        return row == null ? defaults : merge(new ArchiveSettingsRequest(row.getImageDays(), row.getAudioDays(),
                row.getReleaseDays(), row.getWarnAssetDays(), row.getWarnReleaseDays(), row.getKeepReleases()));
    }

    private ArchiveSettingValues merge(ArchiveSettingsRequest r) {
        return new ArchiveSettingValues(or(r.imageDays(), defaults.imageDays()), or(r.audioDays(), defaults.audioDays()),
                or(r.releaseDays(), defaults.releaseDays()), or(r.warnAssetDays(), defaults.warnAssetDays()),
                or(r.warnReleaseDays(), defaults.warnReleaseDays()), or(r.keepReleases(), defaults.keepReleases()));
    }

    private static int or(Integer v, int fallback) {
        return v == null ? fallback : v;
    }

    /** Giá trị admin gửi (null = mặc định) → bộ hiệu lực; sai ràng buộc → 400 kèm mọi ô sai. */
    public ArchiveSettingValues validate(ArchiveSettingsRequest req) {
        ArchiveSettingValues v = merge(req == null ? new ArchiveSettingsRequest(null, null, null, null, null, null) : req);
        List<String> errors = new ArrayList<>();
        range(errors, "imageDays", v.imageDays(), 0, 365);
        range(errors, "audioDays", v.audioDays(), 0, 365);
        range(errors, "releaseDays", v.releaseDays(), 0, 365);
        range(errors, "warnAssetDays", v.warnAssetDays(), 0, 60);
        range(errors, "warnReleaseDays", v.warnReleaseDays(), 0, 60);
        range(errors, "keepReleases", v.keepReleases(), 1, 20);
        if (v.warnAssetDays() > Math.min(v.imageDays(), v.audioDays())) {
            errors.add("warnAssetDays: không được lớn hơn số ngày giữ ảnh và giọng đọc");
        }
        if (v.warnReleaseDays() > v.releaseDays()) {
            errors.add("warnReleaseDays: không được lớn hơn số ngày giữ bản phát hành");
        }
        if (!errors.isEmpty()) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, String.join("; ", errors));
        }
        return v;
    }

    private static void range(List<String> errors, String field, int value, int min, int max) {
        if (value < min || value > max) {
            errors.add(field + ": từ " + min + " đến " + max);
        }
    }

    /** dueAt của dòng đang đếm khớp thời hạn hiện hành (luật 3): countdownFrom + số ngày. true = có đổi. */
    boolean alignDueAt(ArchiveItem row, ArchiveSettingValues v) {
        if (row.getState() != ArchiveState.COUNTING || row.getCountdownFrom() == null) {
            return false;
        }
        Instant due = row.getCountdownFrom().plus(v.countdown(row.getKind()));
        if (due.equals(row.getDueAt())) {
            return false;
        }
        row.setDueAt(due);
        return true;
    }

    /** Số ngày còn lại làm tròn lên, tối thiểu 0. */
    static int daysLeft(Instant dueAt, Instant now) {
        long seconds = Duration.between(now, dueAt).getSeconds();
        return seconds <= 0 ? 0 : (int) ((seconds + DAY.getSeconds() - 1) / DAY.getSeconds());
    }

    /** Đếm lại từ đầu (Giữ lại, khôi phục xong, đối soát). */
    void restartCountdown(ArchiveItem item, Instant now) {
        restartCountdown(item, now, values());
    }

    void restartCountdown(ArchiveItem item, Instant now, ArchiveSettingValues v) {
        item.setState(ArchiveState.COUNTING);
        item.setCountdownFrom(now);
        item.setDueAt(now.plus(v.countdown(item.getKind())));
        item.setClaimedAt(null);
    }

    void log(ArchiveKind kind, String ref, ArchiveAction action, UUID actorId, String note) {
        ArchiveLog l = new ArchiveLog();
        l.setKind(kind);
        l.setItemRef(ref);
        l.setAction(action);
        l.setActor(actorId == null ? null : accountRepo.findById(actorId).orElse(null));
        l.setCreatedAt(Instant.now(clock));
        l.setNote(cut(note));
        logRepo.save(l);
    }

    void log(ArchiveItem item, ArchiveAction action, UUID actorId, String note) {
        log(item.getKind(), item.getItemRef(), action, actorId, note);
    }

    static String cut(String s) {
        return s == null ? null : s.length() > 255 ? s.substring(0, 255) : s;
    }

    // ------------------------------------------------------------------ kho ảnh
    static boolean isGone(ArchiveItem row) {
        return row != null && GONE.contains(row.getState());
    }

    /** Đường dẫn tệp → dòng lưu trữ (một truy vấn; bảng rỗng khi chưa bật). */
    public Map<String, ArchiveItem> fileRows() {
        return itemRepo.findByKindIn(FILE_KINDS).stream()
                .collect(Collectors.toMap(ArchiveItem::getItemRef, Function.identity(), (a, b) -> a));
    }

    /** archiveDaysLeft của kho ảnh: chỉ khi đang đếm và chế độ khác OFF (OFF thì không có gì sắp xảy ra). */
    public Integer daysLeft(ArchiveItem row) {
        if (row == null || mode == Mode.OFF || row.getState() != ArchiveState.COUNTING || row.getDueAt() == null) {
            return null;
        }
        return daysLeft(row.getDueAt(), Instant.now(clock));
    }

    public Integer daysLeft(String path) {
        ArchiveKind kind = path.startsWith("v/") ? ArchiveKind.AUDIO : ArchiveKind.IMAGE;
        return daysLeft(itemRepo.findByKindAndItemRef(kind, path).orElse(null));
    }

    /** Xoá tay ảnh mồ côi: đã lưu trữ → 409; đang đếm → bỏ dòng (cùng giao dịch với lần xoá). */
    public void onAssetDelete(String path, UUID actorId) {
        itemRepo.lockByKindAndRef(ArchiveKind.IMAGE, path).ifPresent(row -> {
            if (GONE.contains(row.getState())) {
                throw new AppException(ErrorCode.ASSET_ARCHIVED, path, List.of(path));
            }
            itemRepo.delete(row);
            log(row, ArchiveAction.COUNT_CLEAR, actorId, "xoá tay khỏi kho");
        });
    }

    /**
     * Tải lên lại đúng tệp đã lưu trữ: tệp đã nằm lại trên đĩa nên dòng về đếm ngay, không chờ job. Chỉ ARCHIVED: dòng ARCHIVING
     * có thể sắp bị gỡ (máy lưu trữ đã nhận việc) — để job đối soát sau; RESTORING thì máy lưu trữ tự báo xong.
     */
    public void onFileRewritten(ArchiveKind kind, String path) {
        itemRepo.lockByKindAndRef(kind, path).filter(row -> row.getState() == ArchiveState.ARCHIVED).ifPresent(row -> {
            restartCountdown(row, Instant.now(clock));
            log(row, ArchiveAction.RECONCILED, null, "tệp được tải lên lại");
        });
    }

    // ------------------------------------------------------------------ chốt chặn số 6 (nội dung) + gỡ đồng hồ (03/12)
    static final String IN_DRAFT = "được dùng trong nháp";
    static final String IN_CURRENT = "được đặt làm bản đang chạy";

    /**
     * JSON chương trỏ tới tệp đang ARCHIVING / ARCHIVED / RESTORING → 409 ASSET_ARCHIVED kèm danh sách đường dẫn. Qua được thì tệp
     * đang đếm được gỡ đồng hồ ngay (luật 1, 03/12). draft = true (lưu / gửi duyệt nháp): gỡ cả giọng mọi tổ hợp cá nhân hoá nháp sẽ
     * cần (không nằm trong JSON, không chặn — giọng đã cất thì câu chỉ thiếu giọng); false = đóng băng khi phát hành.
     */
    public void requireFilesUsable(String json, boolean draft, UUID actorId) {
        Set<String> paths = filePaths(json);
        Set<String> extra = draft ? draftVoicePaths(json) : Set.of();
        lockAndUse(paths, extra, null, draft ? IN_DRAFT : IN_CURRENT, actorId);
    }

    /**
     * Bản đưa lên chạy (đặt làm hiện tại / lùi về): bản đã lưu trữ → 6012; bản đã khôi phục nhưng còn tệp (kể cả giọng voiceReady)
     * chưa về máy chủ → 6011 kèm danh sách đường dẫn, để trẻ không tải phải bản thiếu ảnh / giọng. Bản / tệp đang đếm → gỡ đồng hồ
     * ngay (luật 7, 03/12).
     */
    public void requireReleaseUsable(String version, List<String> chapterJsons, UUID actorId) {
        Set<String> paths = new LinkedHashSet<>();
        chapterJsons.forEach(j -> paths.addAll(filePaths(j)));
        lockAndUse(paths, Set.of(), version, IN_CURRENT, actorId);
    }

    /**
     * Một truy vấn khoá mọi dòng liên quan (tệp + bản), xếp theo id như job / claim / khôi phục; claim chạy cùng lúc phải chờ lần ghi
     * này rồi mới tính lại chỗ dùng. Kiểm hết rồi mới gỡ: bị chặn thì không đổi gì. Không có dòng nào thì không thêm truy vấn.
     */
    private void lockAndUse(Set<String> paths, Set<String> extra, String version, String note, UUID actorId) {
        Set<String> refs = new LinkedHashSet<>(paths);
        refs.addAll(extra);
        if (version != null) {
            refs.add(version);
        }
        if (refs.isEmpty()) {
            return;
        }
        List<ArchiveItem> rows = itemRepo.lockByRefs(refs, version == null ? FILE_KINDS : EnumSet.allOf(ArchiveKind.class));
        if (version != null && rows.stream().anyMatch(r -> r.getKind() == ArchiveKind.RELEASE && version.equals(r.getItemRef())
                && r.getState() != ArchiveState.COUNTING)) {
            throw new AppException(ErrorCode.RELEASE_ARCHIVED, version);
        }
        List<String> blocked = rows.stream()
                .filter(r -> r.getKind() != ArchiveKind.RELEASE && isGone(r) && paths.contains(r.getItemRef()))
                .map(ArchiveItem::getItemRef).sorted().toList();
        if (!blocked.isEmpty()) {
            throw new AppException(ErrorCode.ASSET_ARCHIVED, String.join(", ", blocked), blocked);
        }
        for (ArchiveItem r : rows) {
            boolean mine = r.getKind() == ArchiveKind.RELEASE ? r.getItemRef().equals(version) : refs.contains(r.getItemRef());
            if (mine && r.getState() == ArchiveState.COUNTING) {
                itemRepo.delete(r);
                log(r, ArchiveAction.COUNT_CLEAR, actorId, note);
            }
        }
    }

    /** v/<khoá>.mp3 của mọi câu nháp sẽ cần (mọi tổ hợp cá nhân hoá) — cùng danh sách AssetServiceImpl.draftVoiceRefs. */
    private Set<String> draftVoicePaths(String json) {
        Set<String> out = new LinkedHashSet<>();
        if (json == null) {
            return out;
        }
        try {
            voiceKeys.lines(objectMapper.readTree(json)).forEach(l -> out.add("v/" + l.key() + ".mp3"));
        } catch (IOException e) {
            log.warn("JSON nháp hỏng, bỏ qua giọng khi gỡ đồng hồ: {}", e.getMessage());
        }
        return out;
    }

    /** Đường dẫn tệp kho trong một JSON chương: chuỗi {{ASSET_BASE}}/… và giọng biến thể đóng băng (voiceReady). */
    Set<String> filePaths(String json) {
        Set<String> out = new LinkedHashSet<>();
        if (json == null) {
            return out;
        }
        Matcher m = AssetServiceImpl.REF.matcher(json);
        while (m.find()) {
            out.add(m.group(1));
        }
        if (json.contains("\"voiceReady\"")) {
            try {
                out.addAll(voiceReadyPaths(objectMapper.readTree(json)));
            } catch (IOException e) {
                // JSON đã qua kiểm ở bước trước; hỏng ở đây thì chỉ còn các đường dẫn dạng chuỗi
                log.warn("Không đọc được voiceReady: {}", e.getMessage());
            }
        }
        return out;
    }

    /** personalization.voiceReady (khoá giọng) → v/<khoá>.mp3. */
    static Set<String> voiceReadyPaths(JsonNode chapter) {
        Set<String> keys = VoiceKeys.frozenReady(chapter);
        Set<String> out = new LinkedHashSet<>();
        if (keys != null) {
            keys.stream().filter(k -> k.matches("[0-9a-f]{20}")).sorted().forEach(k -> out.add("v/" + k + ".mp3"));
        }
        return out;
    }
}
