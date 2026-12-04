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

import com.doan.game.DTO.request.CreateGroupRequest;
import com.doan.game.entity.Account;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.PlanKind;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.AccountRoleRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.service.EntitlementService;
import com.doan.game.service.ReportService;
import com.doan.game.service.SlotQuota;
import com.doan.game.service.SlotQuotaService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Report 5 Unit Test UT-06: {@code GroupServiceImpl#openGroup(ownerId, req)} (CLASS branch) against BR-12 (every class
 * declares a planned size of at least 5 seats reserved from the teacher's free wallet seats) and FR-17 (a family group
 * opens only when the Family wallet has at least 1 free seat). Customer account with active TEACHER and PARENT plans,
 * no open family group; group name "Nhóm thử"; repositories and SlotQuotaService mocked, fixed clock. One method per
 * UTCID of sheet "UT-06"; expected values come from BR-12 / FR-17, not from the implementation.
 */
class GroupOpenClassUnitTest {

    private static final Instant T = Instant.parse("2026-12-05T10:00:00Z");
    /** Chi tiết 1001 khi lớp không khai sĩ số — GroupServiceImpl dòng 116. */
    private static final String SIZE_REQUIRED = "plannedSize: bắt buộc, ít nhất 5";
    /** Chi tiết 1001 khi sĩ số dưới 5 — GroupServiceImpl dòng 120; khác chuỗi trên ở phần cuối thông điệp. */
    private static final String SIZE_BELOW_MIN = " — plannedSize: ít nhất 5";
    private static final String SLOT_LIMIT = ErrorCode.SLOT_LIMIT_REACHED.getMessage();

    private final UUID ownerId = UUID.randomUUID();
    private LearnerGroupRepository groupRepo;
    private SlotQuotaService quotaService;
    private GroupServiceImpl service;

    @BeforeEach
    void setUp() {
        groupRepo = mock(LearnerGroupRepository.class);
        AccountRepository accountRepo = mock(AccountRepository.class);
        AccountRoleRepository accountRoleRepo = mock(AccountRoleRepository.class);
        EntitlementService entitlementService = mock(EntitlementService.class);
        quotaService = mock(SlotQuotaService.class);
        service = new GroupServiceImpl(groupRepo, mock(LearnerSlotRepository.class), accountRepo, accountRoleRepo,
                entitlementService, quotaService, mock(ReportService.class), Clock.fixed(T, ZoneOffset.UTC),
                mock(ApplicationEventPublisher.class));

        Account owner = new Account();
        owner.setId(ownerId);
        when(accountRoleRepo.isInternal(ownerId)).thenReturn(false);
        when(entitlementService.activePlans(ownerId)).thenReturn(Set.of(PlanKind.TEACHER, PlanKind.PARENT));
        when(groupRepo.existsByOwner_IdAndContextAndClosedAtIsNull(any(), any())).thenReturn(false);
        when(accountRepo.lockById(ownerId)).thenReturn(Optional.of(owner));
        when(accountRepo.findById(ownerId)).thenReturn(Optional.of(owner));
        when(groupRepo.saveAndFlush(any(LearnerGroup.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    /** Ví có đúng {@code free} ghế trống, dựng theo bảng "Cách test gọi hàm" của thiết kế UT-06. */
    private void givenFree(LearningContext context, int free) {
        PlanKind kind = context == LearningContext.CLASS ? PlanKind.TEACHER : PlanKind.PARENT;
        SlotQuota quota = switch (free) {
            case 20 -> new SlotQuota(PlanKind.TEACHER, 40, 0, 20, 0, 0);
            case 4 -> new SlotQuota(kind, 4, 0, 0, 0, 0);
            case 1 -> new SlotQuota(PlanKind.PARENT, 4, 0, 3, 0, 0);
            case 0 -> new SlotQuota(PlanKind.PARENT, 4, 0, 4, 0, 0);
            default -> throw new IllegalArgumentException("free " + free);
        };
        assertEquals(free, quota.free());
        when(quotaService.quota(ownerId, context)).thenReturn(quota);
    }

    private void open(LearningContext context, Integer plannedSize, int free) {
        givenFree(context, free);
        service.openGroup(ownerId, new CreateGroupRequest("Nhóm thử", context.name(), plannedSize));
    }

    /** CLASS: chỗ giữ = sĩ số; FAMILY: không giữ chỗ (slotLimit null). */
    private void assertOpened(LearningContext context, Integer plannedSize, int free) {
        open(context, plannedSize, free);
        ArgumentCaptor<LearnerGroup> saved = ArgumentCaptor.forClass(LearnerGroup.class);
        verify(groupRepo).saveAndFlush(saved.capture());
        assertEquals(context, saved.getValue().getContext());
        if (context == LearningContext.CLASS) {
            assertEquals(plannedSize, saved.getValue().getSlotLimit());
        } else {
            assertNull(saved.getValue().getSlotLimit());
        }
    }

    /** {@code rule}: thông điệp riêng của luật phải kích hoạt (so bằng nếu là thông điệp gốc, so đuôi nếu là chi tiết). */
    private void assertRefused(LearningContext context, Integer plannedSize, int free, int code, String rule) {
        AppException ex = assertThrows(AppException.class, () -> open(context, plannedSize, free));
        assertEquals(code, ex.getErrorCode().getCode());
        assertTrue(ex.getMessage().endsWith(rule), () -> "expected rule '" + rule + "' but got: " + ex.getMessage());
        verify(groupRepo, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("UTCID01 N CLASS size 10, free 20 -> opened, reserved 10")
    void utcid01() {
        assertOpened(LearningContext.CLASS, 10, 20);
    }

    @Test
    @DisplayName("UTCID02 B CLASS size 4, free 20 -> 1001 (below 5)")
    void utcid02() {
        assertRefused(LearningContext.CLASS, 4, 20, 1001, SIZE_BELOW_MIN);
    }

    @Test
    @DisplayName("UTCID03 B CLASS size 5, free 20 -> opened, reserved 5")
    void utcid03() {
        assertOpened(LearningContext.CLASS, 5, 20);
    }

    @Test
    @DisplayName("UTCID04 B CLASS size 6, free 20 -> opened, reserved 6")
    void utcid04() {
        assertOpened(LearningContext.CLASS, 6, 20);
    }

    @Test
    @DisplayName("UTCID05 B CLASS size 19, free 20 -> opened, reserved 19")
    void utcid05() {
        assertOpened(LearningContext.CLASS, 19, 20);
    }

    @Test
    @DisplayName("UTCID06 B CLASS size 20, free 20 -> opened, reserved 20")
    void utcid06() {
        assertOpened(LearningContext.CLASS, 20, 20);
    }

    @Test
    @DisplayName("UTCID07 B CLASS size 21, free 20 -> 3006 (over free seats)")
    void utcid07() {
        assertRefused(LearningContext.CLASS, 21, 20, 3006, SLOT_LIMIT);
    }

    @Test
    @DisplayName("UTCID08 A CLASS size null, free 20 -> 1001 (size required)")
    void utcid08() {
        assertRefused(LearningContext.CLASS, null, 20, 1001, SIZE_REQUIRED);
    }

    @Test
    @DisplayName("UTCID09 A CLASS size 0, free 20 -> 1001 (below 5)")
    void utcid09() {
        assertRefused(LearningContext.CLASS, 0, 20, 1001, SIZE_BELOW_MIN);
    }

    @Test
    @DisplayName("UTCID10 B CLASS size 5, free 4 -> 3006 (wallet cannot hold 5)")
    void utcid10() {
        assertRefused(LearningContext.CLASS, 5, 4, 3006, SLOT_LIMIT);
    }

    @Test
    @DisplayName("UTCID11 N FAMILY size null, free 4 -> opened, no reservation")
    void utcid11() {
        assertOpened(LearningContext.FAMILY, null, 4);
    }

    @Test
    @DisplayName("UTCID12 B FAMILY size null, free 0 -> 3006 (no free seat)")
    void utcid12() {
        assertRefused(LearningContext.FAMILY, null, 0, 3006, SLOT_LIMIT);
    }

    @Test
    @DisplayName("UTCID13 B FAMILY size null, free 1 -> opened, no reservation")
    void utcid13() {
        assertOpened(LearningContext.FAMILY, null, 1);
    }
}
