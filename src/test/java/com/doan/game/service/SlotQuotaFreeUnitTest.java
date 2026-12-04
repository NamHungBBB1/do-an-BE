package com.doan.game.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.doan.game.enums.PlanKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Report 5 Unit Test UT-05: {@code SlotQuota#free()} against BR-10 (free wallet seats = base + extra − used − reserved,
 * never below 0). Pure function on a record: no mock, no clock. Base 4 = PARENT plan, base 40 = TEACHER plan,
 * base 0 = no plan; {@code wiped} is 0 and not part of the formula. One method per UTCID of sheet "UT-05"; expected
 * values come from BR-10, not from the implementation.
 */
class SlotQuotaFreeUnitTest {

    private static int free(PlanKind kind, int base, int extra, int used, int reserved) {
        return new SlotQuota(kind, base, extra, used, reserved, 0).free();
    }

    @Test
    @DisplayName("UTCID01 N PARENT 4+0-1-0 -> 3")
    void utcid01() {
        assertEquals(3, free(PlanKind.PARENT, 4, 0, 1, 0));
    }

    @Test
    @DisplayName("UTCID02 N TEACHER 40+20-3-37 -> 20")
    void utcid02() {
        assertEquals(20, free(PlanKind.TEACHER, 40, 20, 3, 37));
    }

    @Test
    @DisplayName("UTCID03 B PARENT 4+0-3-0 -> 1 (just above floor)")
    void utcid03() {
        assertEquals(1, free(PlanKind.PARENT, 4, 0, 3, 0));
    }

    @Test
    @DisplayName("UTCID04 B PARENT 4+0-4-0 -> 0 (at floor)")
    void utcid04() {
        assertEquals(0, free(PlanKind.PARENT, 4, 0, 4, 0));
    }

    @Test
    @DisplayName("UTCID05 B PARENT 4+0-5-0 -> 0 (never negative)")
    void utcid05() {
        assertEquals(0, free(PlanKind.PARENT, 4, 0, 5, 0));
    }

    @Test
    @DisplayName("UTCID06 B TEACHER 40+0-3-36 -> 1 (just above floor)")
    void utcid06() {
        assertEquals(1, free(PlanKind.TEACHER, 40, 0, 3, 36));
    }

    @Test
    @DisplayName("UTCID07 B TEACHER 40+0-3-37 -> 0 (reservation fills the rest)")
    void utcid07() {
        assertEquals(0, free(PlanKind.TEACHER, 40, 0, 3, 37));
    }

    @Test
    @DisplayName("UTCID08 B TEACHER 40+0-3-38 -> 0 (never negative)")
    void utcid08() {
        assertEquals(0, free(PlanKind.TEACHER, 40, 0, 3, 38));
    }

    @Test
    @DisplayName("UTCID09 B PARENT 4+2-5-0 -> 1 (pack seats count)")
    void utcid09() {
        assertEquals(1, free(PlanKind.PARENT, 4, 2, 5, 0));
    }

    @Test
    @DisplayName("UTCID10 A no plan 0+0-0-0 -> 0 (empty wallet)")
    void utcid10() {
        assertEquals(0, free(PlanKind.PARENT, 0, 0, 0, 0));
    }
}
