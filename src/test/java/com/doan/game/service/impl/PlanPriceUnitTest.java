package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.doan.game.DTO.request.SetPlanPriceRequest;
import com.doan.game.entity.Plan;
import com.doan.game.entity.SlotAddonPrice;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.PlanRepository;
import com.doan.game.repository.SlotAddonPriceRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Report 5 Unit Test UT-04: {@code PlanServiceImpl#requirePrice(req)} (private static), exercised through the public
 * {@code setPrice} (plan price) and {@code setAddonPrice} (seat-pack price) against BR-26 (administrator-configured plan
 * and seat-pack prices must be positive integers not exceeding 50,000,000 VND). Plan kind PARENT, repositories mocked,
 * fixed clock. One method per UTCID of sheet "UT-04"; expected values come from BR-26, not from the implementation.
 */
class PlanPriceUnitTest {

    private static final Instant T = Instant.parse("2026-12-05T10:00:00Z");
    /** Thông điệp 4007 của vế "số dương" (không có chi tiết) — PlanServiceImpl dòng 109. */
    private static final String NOT_POSITIVE = ErrorCode.PLAN_PRICE_INVALID.getMessage();
    /** Chi tiết 4007 của vế "không vượt trần" — PlanServiceImpl dòng 112; khác chuỗi trên nên phân biệt được hai vế. */
    private static final String OVER_CAP = "price tối đa 50000000 đ";

    private enum Target { PLAN, PACK }

    private final UUID adminId = UUID.randomUUID();
    private PlanRepository planRepo;
    private SlotAddonPriceRepository addonPriceRepo;
    private PlanServiceImpl service;

    @BeforeEach
    void setUp() {
        planRepo = mock(PlanRepository.class);
        addonPriceRepo = mock(SlotAddonPriceRepository.class);
        service = new PlanServiceImpl(planRepo, addonPriceRepo, mock(AccountRepository.class), Clock.fixed(T, ZoneOffset.UTC));
        when(planRepo.save(any(Plan.class))).thenAnswer(inv -> inv.getArgument(0));
        when(addonPriceRepo.save(any(SlotAddonPrice.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private void call(Target target, SetPlanPriceRequest req) {
        if (target == Target.PLAN) {
            service.setPrice(adminId, "PARENT", req);
        } else {
            service.setAddonPrice(adminId, "PARENT", req);
        }
    }

    private void assertSaved(Target target, long price) {
        call(target, new SetPlanPriceRequest(price));
        if (target == Target.PLAN) {
            ArgumentCaptor<Plan> saved = ArgumentCaptor.forClass(Plan.class);
            verify(planRepo).save(saved.capture());
            assertEquals(price, saved.getValue().getPrice());
        } else {
            ArgumentCaptor<SlotAddonPrice> saved = ArgumentCaptor.forClass(SlotAddonPrice.class);
            verify(addonPriceRepo).save(saved.capture());
            assertEquals(price, saved.getValue().getPrice());
        }
    }

    /** {@code req} null = không có body; {@code overCap} chọn vế luật phải kích hoạt. */
    private void assertRefused(Target target, SetPlanPriceRequest req, boolean overCap) {
        AppException ex = assertThrows(AppException.class, () -> call(target, req));
        assertEquals(4007, ex.getErrorCode().getCode());
        if (overCap) {
            assertTrue(ex.getMessage().contains(OVER_CAP), () -> "expected cap rule but got: " + ex.getMessage());
        } else {
            assertEquals(NOT_POSITIVE, ex.getMessage());
        }
        verify(planRepo, never()).save(any());
        verify(addonPriceRepo, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N plan price 399000 -> saved")
    void utcid01() {
        assertSaved(Target.PLAN, 399_000L);
    }

    @Test
    @DisplayName("UTCID02 B plan price 0 -> 4007 (not positive)")
    void utcid02() {
        assertRefused(Target.PLAN, new SetPlanPriceRequest(0L), false);
    }

    @Test
    @DisplayName("UTCID03 B plan price 1 -> saved")
    void utcid03() {
        assertSaved(Target.PLAN, 1L);
    }

    @Test
    @DisplayName("UTCID04 B plan price 2 -> saved")
    void utcid04() {
        assertSaved(Target.PLAN, 2L);
    }

    @Test
    @DisplayName("UTCID05 B plan price 49999999 -> saved")
    void utcid05() {
        assertSaved(Target.PLAN, 49_999_999L);
    }

    @Test
    @DisplayName("UTCID06 B plan price 50000000 -> saved (cap included)")
    void utcid06() {
        assertSaved(Target.PLAN, 50_000_000L);
    }

    @Test
    @DisplayName("UTCID07 B plan price 50000001 -> 4007 (over cap)")
    void utcid07() {
        assertRefused(Target.PLAN, new SetPlanPriceRequest(50_000_001L), true);
    }

    @Test
    @DisplayName("UTCID08 A plan price -1 -> 4007 (negative)")
    void utcid08() {
        assertRefused(Target.PLAN, new SetPlanPriceRequest(-1L), false);
    }

    @Test
    @DisplayName("UTCID09 A plan price null (no body) -> 4007")
    void utcid09() {
        assertRefused(Target.PLAN, null, false);
    }

    @Test
    @DisplayName("UTCID10 N pack price 399000 -> saved")
    void utcid10() {
        assertSaved(Target.PACK, 399_000L);
    }

    @Test
    @DisplayName("UTCID11 B pack price 0 -> 4007 (not positive)")
    void utcid11() {
        assertRefused(Target.PACK, new SetPlanPriceRequest(0L), false);
    }

    @Test
    @DisplayName("UTCID12 B pack price 1 -> saved")
    void utcid12() {
        assertSaved(Target.PACK, 1L);
    }

    @Test
    @DisplayName("UTCID13 B pack price 50000000 -> saved (cap included)")
    void utcid13() {
        assertSaved(Target.PACK, 50_000_000L);
    }

    @Test
    @DisplayName("UTCID14 B pack price 50000001 -> 4007 (over cap)")
    void utcid14() {
        assertRefused(Target.PACK, new SetPlanPriceRequest(50_000_001L), true);
    }

    @Test
    @DisplayName("UTCID15 A pack price null (no body) -> 4007")
    void utcid15() {
        assertRefused(Target.PACK, null, false);
    }
}
