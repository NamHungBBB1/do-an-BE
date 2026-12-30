package com.doan.game.service.impl;

import com.doan.game.DTO.request.ChangePinRequest;
import com.doan.game.DTO.request.CreateSlotRequest;
import com.doan.game.DTO.request.CreateSlotsRequest;
import com.doan.game.DTO.request.UpdateSlotRequest;
import com.doan.game.DTO.response.SlotResponse;
import com.doan.game.DTO.response.SlotLoginResponse;
import com.doan.game.DTO.response.SlotProfileResponse;
import com.doan.game.DTO.response.TokenResponse;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.PlanKind;
import com.doan.game.enums.SlotStatus;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.mapper.SlotMapper;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.GameRunRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.service.EntitlementService;
import com.doan.game.service.SlotQuota;
import com.doan.game.service.SlotQuotaService;
import com.doan.game.service.SlotService;
import com.doan.game.service.TokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Slot của trẻ: AVAILABLE không có dòng, mở slot (tên + PIN) mới tạo dòng và sinh mã; mở nhiều slot
 * một lần cho lớp; xoá ẩn danh, đổi tên / PIN; trẻ đăng nhập bằng mã + PIN, sai 5 lần khoá 15 phút
 * (tính từ lockedUntil, không có job mở khoá).
 *
 * CÓ RUỘT tất cả hàm (loginSlot 02/10, openSlot 07/10, PR 2a đọc/xoá/đổi PIN, PR 2b bulk, PATCH tên
 * 18/11/2026).
 */
@Service
@RequiredArgsConstructor
public class SlotServiceImpl implements SlotService {

    /** PIN gốc 6 số là 1 triệu tổ hợp. Không khoá thì dò hết trong một buổi. */
    private static final int MAX_PIN_ATTEMPTS = 5;
    private static final Duration PIN_LOCK_DURATION = Duration.ofMinutes(15);

    /**
     * Bảng chữ sinh mã slot: bỏ ký tự dễ nhầm (0, O, 1, I, L). 31 ký tự ^ 8 vị trí ≈ 8.5e11 tổ
     * hợp — trùng khoá là may rủi siêu hiếm, nhưng vẫn thử lại tối đa 5 lần rồi mới báo lỗi.
     */
    private static final String CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final int CODE_LENGTH = 8;
    private static final int MAX_CODE_ATTEMPTS = 5;
    private static final SecureRandom CODE_RANDOM = new SecureRandom();

    private final LearnerSlotRepository slotRepo;
    private final GameRunRepository gameRunRepo;
    private final LearnerGroupRepository groupRepo;
    private final AccountRepository accountRepo;
    private final TokenService tokenService;
    private final EntitlementService entitlementService;
    private final SlotQuotaService quotaService;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    /**
     * Người lớn mở một slot: tên + PIN 6 số; mã chữ do BE sinh (trẻ gõ mã + PIN để vào).
     *
     * Thứ tự kiểm (Hưng chốt 07/10): nhóm tồn tại (1003) → nhóm là của người gọi (3004)
     * → nhóm chưa đóng (5002) → gói còn hạn đúng loại (3005, Hưng chốt thêm 07/10) →
     * nhóm CLASS đã có consent (5003, FAMILY không cần) → tên / PIN hợp lệ (1001) →
     * ví còn lượt (3006) và lớp còn sĩ số (3026, 17/11/2026).
     *
     * Kiểm gói TẠI ĐÂY (PR 2b): mở nhóm đã kiểm rồi, nhưng gói có thể hết hạn sau khi mở nhóm —
     * đúng loại FAMILY→PARENT, CLASS→TEACHER như openGroup. Slot cũ vẫn chơi bình thường.
     */
    @Override
    @Transactional
    public SlotResponse openSlot(UUID callerId, CreateSlotRequest req) {
        if (req == null || req.groupId() == null) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "groupId: bắt buộc");
        }
        UUID groupId = req.groupId();
        // lockById = khóa dòng nhóm (FOR UPDATE) trước khi đếm: đếm-cho-roi-chen không khóa thì
        // hai request song song cùng đếm 3/4 rồi cùng chèn, nhóm thành 5/4 (Kidz góp ý review
        // 07/10, mẫu TransactionRepository.lockByOrderCode).
        LearnerGroup group = groupRepo.lockById(groupId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có nhóm " + groupId));
        requireOwner(group, callerId);
        if (group.getClosedAt() != null) {
            throw new AppException(ErrorCode.GROUP_CLOSED);
        }
        requireActivePlan(callerId, group);
        // Hưng chốt 07/10: lớp phải có xác nhận đồng ý của phụ huynh trước khi có slot.
        if (group.getContext() == LearningContext.CLASS && group.getConsentConfirmedAt() == null) {
            throw new AppException(ErrorCode.GROUP_CONSENT_REQUIRED);
        }
        validateSlotInput(req.displayName(), req.pin(), req.badge());
        String goalName = cleanGoal(req.goalName());
        requireNameFree(group.getId(), req.displayName().trim(), null);

        // 17/11/2026: hạn mức nằm trên TÀI KHOẢN. Khoá dòng tài khoản trước khi đếm để hai request mở
        // slot ở HAI lớp khác nhau không cùng đọc "còn 1 lượt" rồi cùng chèn (khoá nhóm chỉ tuần tự
        // hoá trong cùng một lớp). Thứ tự khoá: nhóm → tài khoản, mọi đường đều vậy nên không deadlock.
        accountRepo.lockById(callerId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có tài khoản " + callerId));
        requireSlotRoom(callerId, group, 1);

        LearnerSlot slot = new LearnerSlot();
        slot.setGroup(group);
        slot.setPinHash(passwordEncoder.encode(req.pin()));
        slot.setDisplayName(req.displayName().trim());
        slot.setBadge(req.badge() == null ? null : req.badge().trim());
        slot.setGoalName(goalName);
        slot.setStatus(SlotStatus.ACTIVE);
        slot.setFailedAttempts(0);
        slot.setCreatedAt(Instant.now(clock));
        slot.setCode(nextFreeCode());
        slotRepo.saveAndFlush(slot);
        return SlotMapper.toResponse(slot, false, false);
    }

    /**
     * Mở hàng loạt cho lớp (PR 2b): MỘT transaction, khoá dòng nhóm MỘT lần, vượt hạn mức thì
     * TỪ CHỐI CẢ LÔ (3006) — không mở được nửa lô rồi treo. Cùng thứ tự kiểm với openSlot;
     * phần tử rời rạc không cùng groupId hay thiếu trường thì 1001 ngay khi còn chưa chèn gì.
     */
    @Override
    @Transactional
    public List<SlotResponse> openSlots(UUID callerId, CreateSlotsRequest req) {
        List<CreateSlotRequest> items = req == null ? null : req.slots();
        if (items == null || items.isEmpty()) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "slots: ít nhất một slot");
        }
        UUID groupId = null;
        for (CreateSlotRequest item : items) {
            if (item == null || item.groupId() == null) {
                throw new AppException(ErrorCode.VALIDATION_FAILED, "groupId: bắt buộc");
            }
            if (groupId == null) {
                groupId = item.groupId();
            } else if (!groupId.equals(item.groupId())) {
                throw new AppException(ErrorCode.VALIDATION_FAILED,
                        "slots: mọi phần tử phải cùng một groupId");
            }
        }
        final UUID bulkGroupId = groupId;
        LearnerGroup group = groupRepo.lockById(bulkGroupId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có nhóm " + bulkGroupId));
        requireOwner(group, callerId);
        if (group.getClosedAt() != null) {
            throw new AppException(ErrorCode.GROUP_CLOSED);
        }
        requireActivePlan(callerId, group);
        if (group.getContext() == LearningContext.CLASS && group.getConsentConfirmedAt() == null) {
            throw new AppException(ErrorCode.GROUP_CONSENT_REQUIRED);
        }
        // Kiểm dữ liệu TRƯỚC hạn mức: lô không hợp lệ thì 1001, lô hợp lệ nhưng nhiều quá thì 3006.
        java.util.Set<String> names = new java.util.HashSet<>();
        for (CreateSlotRequest item : items) {
            validateSlotInput(item.displayName(), item.pin(), item.badge());
            cleanGoal(item.goalName());
            String name = item.displayName().trim();
            if (!names.add(name)) {
                throw new AppException(ErrorCode.VALIDATION_FAILED,
                        "displayName: trùng tên trong cùng lô (" + name + ")");
            }
            requireNameFree(bulkGroupId, name, null);
        }
        accountRepo.lockById(callerId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "không có tài khoản " + callerId));
        requireSlotRoom(callerId, group, items.size());

        Instant now = Instant.now(clock);
        List<SlotResponse> result = new ArrayList<>(items.size());
        for (CreateSlotRequest item : items) {
            LearnerSlot slot = new LearnerSlot();
            slot.setGroup(group);
            slot.setPinHash(passwordEncoder.encode(item.pin()));
            slot.setDisplayName(item.displayName().trim());
            slot.setBadge(item.badge() == null ? null : item.badge().trim());
            slot.setGoalName(cleanGoal(item.goalName()));
            slot.setStatus(SlotStatus.ACTIVE);
            slot.setFailedAttempts(0);
            slot.setCreatedAt(now);
            slot.setCode(nextFreeCode());
            slotRepo.saveAndFlush(slot);
            result.add(SlotMapper.toResponse(slot, false, false));
        }
        return result;
    }

    /**
     * Gói đúng loại với loại nhóm — chung luật với openGroup, dùng lại 3005 PLAN_REQUIRED
     * (Hưng chốt 07/10). Gói hết hạn giữa chừng thì không mở thêm slot; slot cũ vẫn chơi.
     */
    private void requireActivePlan(UUID callerId, LearnerGroup group) {
        PlanKind required = group.getContext() == LearningContext.FAMILY
                ? PlanKind.PARENT : PlanKind.TEACHER;
        if (!entitlementService.activePlans(callerId).contains(required)) {
            throw new AppException(ErrorCode.PLAN_REQUIRED);
        }
    }

    /**
     * Còn chỗ mở thêm {@code opening} slot không. CLASS: sĩ số lớp (3026) — chỗ này đã được GIỮ trong
     * `reserved` của ví nên KHÔNG kiểm `free` lần nữa. FAMILY: ví là trần duy nhất (3006).
     * Gọi SAU khi đã khoá dòng tài khoản.
     */
    private void requireSlotRoom(UUID callerId, LearnerGroup group, int opening) {
        if (group.getContext() == LearningContext.CLASS && group.getSlotLimit() != null) {
            long created = slotRepo.countByGroup_Id(group.getId());
            if (created + opening > group.getSlotLimit()) {
                throw new AppException(ErrorCode.CLASS_FULL);
            }
            return;
        }
        SlotQuota quota = quotaService.quota(callerId, group.getContext());
        if (quota.free() < opening) {
            throw new AppException(ErrorCode.SLOT_LIMIT_REACHED);
        }
    }

    /** Nhóm phải là của người gọi (3004) — một cửa cho mọi thao tác trên slot của nhóm. */
    private static void requireOwner(LearnerGroup group, UUID callerId) {
        if (callerId == null || group.getOwner() == null || !callerId.equals(group.getOwner().getId())) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
    }

    /** Tên bắt buộc ≤ 40, PIN đúng 6 chữ số, badge (nếu có) ≤ 40 — một chỗ cho cả open lẫn bulk. */
    private static void validateSlotInput(String displayName, String pin, String badge) {
        if (displayName == null || displayName.isBlank()) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "displayName: bắt buộc");
        }
        if (displayName.trim().length() > 40) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "displayName: tối đa 40 ký tự");
        }
        if (pin == null || !pin.matches("\\d{6}")) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "pin: PIN gồm 6 chữ số");
        }
        if (badge != null && badge.length() > 40) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "badge: tối đa 40 ký tự");
        }
    }

    /** Tên món bé để dành: bỏ khoảng trắng thừa, trống thành null, tối đa 40 ký tự. */
    private static String cleanGoal(String goalName) {
        if (goalName == null || goalName.isBlank()) {
            return null;
        }
        if (goalName.trim().length() > 40) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "goalName: tối đa 40 ký tự");
        }
        return goalName.trim();
    }

    /**
     * Sinh mã chưa có ai dùng — kiểm existsByCode TRƯỚC, chèn MỘT lần sau đó.
     *
     * Không được bắt lỗi chèn trong vòng lặp: trong @Transactional, saveAndFlush ném
     * DataIntegrityViolation thì session Hibernate đã hỏng và transaction bị đánh dấu
     * rollback-only — thử lại trong cùng transaction không cứu được, cuối cùng ra
     * UnexpectedRollbackException (500). Kiểm rồi mới chèn chỉ để lại khe hai request cùng lúc
     * chọn trùng một mã (31^8 gần như không xảy ra) — nếu trúng thì để 500, không vì xác suất
     * 1e-11 mà khoá bảng.
     */
    private String nextFreeCode() {
        for (int attempt = 1; attempt <= MAX_CODE_ATTEMPTS; attempt++) {
            String code = randomCode();
            if (!slotRepo.existsByCode(code)) {
                return code;
            }
        }
        throw new AppException(ErrorCode.UNCATEGORIZED,
                "sinh mã slot thất bại sau " + MAX_CODE_ATTEMPTS + " lần — thử lại");
    }

    /**
     * Tên chưa bị slot ACTIVE khác trong nhóm dùng (Q9, 18/11/2026). Chỉ so slot ACTIVE: slot đã xoá
     * mất tên nên không giữ chỗ. {@code exceptSlotId} = slot đang sửa tên (PATCH), null khi mở mới.
     */
    private void requireNameFree(UUID groupId, String displayName, UUID exceptSlotId) {
        boolean taken = exceptSlotId == null
                ? slotRepo.existsByGroup_IdAndStatusAndDisplayName(groupId, SlotStatus.ACTIVE, displayName)
                : slotRepo.existsByGroup_IdAndStatusAndDisplayNameAndIdNot(groupId, SlotStatus.ACTIVE,
                        displayName, exceptSlotId);
        if (taken) {
            throw new AppException(ErrorCode.VALIDATION_FAILED,
                    "displayName: đã có slot khác trong nhóm trùng tên");
        }
    }

    /**
     * Xoá slot = ẨN DANH HOÁ THẬT (Q14, 18/11/2026): bỏ tên, PIN, cá nhân hoá, badge — dữ liệu trẻ em
     * phải xoá được theo luật. GIỮ {@code code} trong DB để mã cũ không cấp lại cho bé khác (login tra
     * ra WIPED → 3007). Giữ dòng + 8 bảng kết quả học, nên báo cáo cũ vẫn đủ số, chỉ mất danh tính.
     *
     * {@code tokenVersion += 1}: token trẻ đang cầm chết ngay (401). Nhận cả ACTIVE lẫn ARCHIVED
     * (nhóm đã đóng vẫn xoá được tên con); WIPED thì 5004.
     */
    @Override
    @Transactional
    public void wipeSlot(UUID callerId, UUID slotId) {
        LearnerSlot slot = requireOwned(callerId, slotId);
        if (slot.getStatus() == SlotStatus.WIPED) {
            throw new AppException(ErrorCode.SLOT_NOT_ACTIVE);
        }
        int version = slot.getTokenVersion() == null ? 0 : slot.getTokenVersion();
        slot.setStatus(SlotStatus.WIPED);
        slot.setWipedAt(Instant.now(clock));
        slot.setDisplayName(null);
        slot.setPinHash(null);
        slot.setPersonalization(null);   // khảo sát cá nhân hoá là dữ liệu của trẻ (spec 11/11)
        slot.setGoalName(null);          // tên món người lớn gõ, có thể chứa tên bé
        slot.setBadge(null);             // badge là nhãn của trẻ, không phải số liệu báo cáo
        slot.setTokenVersion(version + 1);
        // code KHÔNG xoá — giữ chỗ để không cấp lại cho bé khác; API không trả (SlotMapper).
        slotRepo.save(slot);
    }

    /**
     * Đổi tên slot (+ PIN tuỳ chọn), Q18 18/11/2026. Chỉ slot ACTIVE; tên mới không trùng slot ACTIVE
     * khác trong nhóm. Có PIN mới thì reset luôn bộ đếm sai / thời khoá như changePin.
     */
    @Override
    @Transactional
    public SlotResponse renameSlot(UUID callerId, UUID slotId, UpdateSlotRequest req) {
        slotRepo.lockById(slotId); // bé bấm "Bắt đầu" cùng lúc thì chờ nhau, không lọt món mới vào lượt đã ghim
        LearnerSlot slot = requireOwned(callerId, slotId);
        requireStatus(slot, SlotStatus.ACTIVE);
        String displayName = req == null ? null : req.displayName();
        if (displayName == null || displayName.isBlank()) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "displayName: bắt buộc");
        }
        displayName = displayName.trim();
        if (displayName.length() > 40) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "displayName: tối đa 40 ký tự");
        }
        requireNameFree(slot.getGroup().getId(), displayName, slot.getId());

        String pin = req.pin();
        if (pin != null && !pin.isBlank()) {
            if (!pin.matches("\\d{6}")) {
                throw new AppException(ErrorCode.VALIDATION_FAILED, "pin: PIN gồm 6 chữ số");
            }
            slot.setPinHash(passwordEncoder.encode(pin));
            slot.setFailedAttempts(0);
            slot.setLockedUntil(null);
        }
        String goalName = cleanGoal(req.goalName());
        boolean started = gameRunRepo.existsBySlot_Id(slotId);
        if (goalName != null && !goalName.equals(slot.getGoalName())) {
            if (started) {
                throw new AppException(ErrorCode.PLAY_GOAL_LOCKED);
            }
            slot.setGoalName(goalName);
        }
        slot.setDisplayName(displayName);
        slotRepo.save(slot);
        return SlotMapper.toResponse(slot, false, started);
    }

    /**
     * Đổi PIN: vẫn ACTIVE (ERD mục 5). Reset failedAttempts + lockedUntil — đổi PIN là hành động
     * của người lớn tin cậy, gỡ luôn thời khoá đang treo cho trẻ.
     */
    @Override
    @Transactional
    public void changePin(UUID callerId, UUID slotId, ChangePinRequest req) {
        LearnerSlot slot = requireOwned(callerId, slotId);
        requireStatus(slot, SlotStatus.ACTIVE);
        String pin = req == null ? null : req.pin();
        if (pin == null || !pin.matches("\\d{6}")) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "pin: PIN gồm 6 chữ số");
        }
        slot.setPinHash(passwordEncoder.encode(pin));
        slot.setFailedAttempts(0);
        slot.setLockedUntil(null);
        slotRepo.save(slot);
    }

    /**
     * Cửa chung cho xoá / đổi PIN / đổi tên: slot phải có (3007) → là của người gọi (3004, kiểm qua
     * chủ nhóm). Thứ tự này cố ý: người khác không được biết slot của người khác có tồn tại hay
     * đang ở trạng thái gì. Trạng thái kiểm riêng từng việc (5004).
     */
    private LearnerSlot requireOwned(UUID callerId, UUID slotId) {
        LearnerSlot slot = slotRepo.findById(slotId)
                .orElseThrow(() -> new AppException(ErrorCode.SLOT_NOT_FOUND));
        requireOwner(slot.getGroup(), callerId);
        return slot;
    }

    private static void requireStatus(LearnerSlot slot, SlotStatus expected) {
        if (slot.getStatus() != expected) {
            throw new AppException(ErrorCode.SLOT_NOT_ACTIVE);
        }
    }

    /**
     * Trẻ vào bằng mã in trên giấy + PIN 6 số.
     *
     * CỐ Ý KHÔNG @Transactional, y hệt login: sai PIN thì phải tăng bộ đếm rồi NÉM lỗi, mà ném
     * lỗi trong transaction là rollback — bộ đếm bị xoá và khoá chống dò không bao giờ đóng. Đây
     * là bẫy đã có test ở commit a982abc; học theo nguyên văn lần này.
     */
    @Override
    public SlotLoginResponse loginSlot(String code, String pin) {
        if (code == null || code.isBlank() || pin == null || pin.isBlank()) {
            throw new AppException(ErrorCode.BAD_CREDENTIALS);
        }
        LearnerSlot s = slotRepo.findByCode(code.trim().toUpperCase())
                .orElseThrow(() -> new AppException(ErrorCode.SLOT_NOT_FOUND));

        Instant now = Instant.now(clock);
        // WIPED không phải ARCHIVED: dữ liệu cũ còn giữ cho báo cáo nhưng mã này không còn là của ai,
        // nên trả NOT_FOUND chứ không phải SLOT_ARCHIVED ("lớp đã kết thúc" — không đúng chuyện đã xảy ra).
        if (s.getStatus() == SlotStatus.WIPED) {
            throw new AppException(ErrorCode.SLOT_NOT_FOUND);
        }
        if (s.getStatus() == SlotStatus.ARCHIVED) {
            throw new AppException(ErrorCode.SLOT_ARCHIVED);
        }
        // "Đang khoá" = lockedUntil > now. Không có cột LOCKED và không có job mở khoá, nên không
        // có cách nào để cờ và đồng hồ lệch nhau.
        if (s.getLockedUntil() != null && s.getLockedUntil().isAfter(now)) {
            throw new AppException(ErrorCode.SLOT_LOCKED);
        }

        if (!passwordEncoder.matches(pin, s.getPinHash())) {
            // Một câu UPDATE nguyên tử trong DB thay cho đọc → +1 → save (rà soát 09/10, G-02 / G-04).
            slotRepo.recordFailedPin(s.getId(), MAX_PIN_ATTEMPTS, now.plus(PIN_LOCK_DURATION));
            throw new AppException(ErrorCode.BAD_CREDENTIALS);
        }

        slotRepo.resetFailedPin(s.getId());
        // 18/11/2026: login mới làm token cũ chết (chống nhiều em dùng chung một slot). Đọc lại số
        // MỚI sau câu UPDATE nguyên tử rồi mới phát token.
        slotRepo.bumpTokenVersion(s.getId());
        Integer version = slotRepo.findTokenVersionById(s.getId());
        TokenResponse t = tokenService.issueForSlot(s.getId(), version == null ? 0 : version);
        LearnerGroup g = s.getGroup();
        return new SlotLoginResponse(t.accessToken(), t.refreshToken(), t.expiresIn(), new SlotProfileResponse(
                s.getId(), s.getDisplayName(), s.getBadge(),
                g == null || g.getContext() == null ? null : g.getContext().name()));
    }

    /** 8 ký tự HOA từ bảng chữ bỏ ký tự dễ nhầm — trẻ gõ tay nên từng chữ phải đọc được. */
    private static String randomCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(CODE_ALPHABET.charAt(CODE_RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return code.toString();
    }

}
