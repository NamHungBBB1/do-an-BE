package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Report 5 Unit Test UT-09: {@code ClassReportService#reached(active, submitted)} against BR-42 (a class comment is
 * written at 35 %, 70 % and 100 % of active learners, never with fewer than 5 learners; -1 = no milestone reached).
 * One method per UTCID of sheet "UT-09"; expected values come from BR-42, not from the implementation.
 */
class ClassReportReachedUnitTest {

    private static int reached(int active, int submitted) {
        return ClassReportService.reached(active, submitted);
    }

    @Test
    @DisplayName("UTCID01 N 20/40 -> 35")
    void utcid01() {
        assertEquals(35, reached(40, 20));
    }

    @Test
    @DisplayName("UTCID02 B 13/40 -> -1 (just under 35 %)")
    void utcid02() {
        assertEquals(-1, reached(40, 13));
    }

    @Test
    @DisplayName("UTCID03 B 14/40 -> 35 (exactly 35 %)")
    void utcid03() {
        assertEquals(35, reached(40, 14));
    }

    @Test
    @DisplayName("UTCID04 B 15/40 -> 35 (just over 35 %)")
    void utcid04() {
        assertEquals(35, reached(40, 15));
    }

    @Test
    @DisplayName("UTCID05 B 27/40 -> 35 (just under 70 %)")
    void utcid05() {
        assertEquals(35, reached(40, 27));
    }

    @Test
    @DisplayName("UTCID06 B 28/40 -> 70 (exactly 70 %)")
    void utcid06() {
        assertEquals(70, reached(40, 28));
    }

    @Test
    @DisplayName("UTCID07 B 29/40 -> 70 (just over 70 %)")
    void utcid07() {
        assertEquals(70, reached(40, 29));
    }

    @Test
    @DisplayName("UTCID08 B 39/40 -> 70 (just under 100 %)")
    void utcid08() {
        assertEquals(70, reached(40, 39));
    }

    @Test
    @DisplayName("UTCID09 B 40/40 -> 100 (exactly 100 %)")
    void utcid09() {
        assertEquals(100, reached(40, 40));
    }

    @Test
    @DisplayName("UTCID10 B 4/4 -> -1 (fewer than 5 learners)")
    void utcid10() {
        assertEquals(-1, reached(4, 4));
    }

    @Test
    @DisplayName("UTCID11 B 4/10 -> -1 (40 % but fewer than 5 learners)")
    void utcid11() {
        assertEquals(-1, reached(10, 4));
    }

    @Test
    @DisplayName("UTCID12 B 5/10 -> 35 (exactly 5 learners)")
    void utcid12() {
        assertEquals(35, reached(10, 5));
    }

    @Test
    @DisplayName("UTCID13 B 5/7 -> 70 (71.4 %, exactly 5 learners)")
    void utcid13() {
        assertEquals(70, reached(7, 5));
    }

    @Test
    @DisplayName("UTCID14 A 0/0 -> -1 (no active learners)")
    void utcid14() {
        assertEquals(-1, reached(0, 0));
    }
}
