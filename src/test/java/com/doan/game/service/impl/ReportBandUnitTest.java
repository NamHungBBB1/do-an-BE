package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Report 5 Unit Test UT-07: {@code ReportServiceImpl#band(correct, total)} against BR-41 (a learner's concept level:
 * fewer than 3 answers give no level; under 50 % Practice; under 70 % Familiar; otherwise Good).
 * One method per UTCID of sheet "UT-07"; expected values come from BR-41, not from the implementation.
 */
class ReportBandUnitTest {

    private static String band(int correct, int total) {
        return ReportServiceImpl.band(correct, total);
    }

    @Test
    @DisplayName("UTCID01 N 2/10 -> PRACTICE")
    void utcid01() {
        assertEquals("PRACTICE", band(2, 10));
    }

    @Test
    @DisplayName("UTCID02 N 6/10 -> FAMILIAR")
    void utcid02() {
        assertEquals("FAMILIAR", band(6, 10));
    }

    @Test
    @DisplayName("UTCID03 B 2/2 -> NO_DATA (fewer than 3 answers)")
    void utcid03() {
        assertEquals("NO_DATA", band(2, 2));
    }

    @Test
    @DisplayName("UTCID04 B 3/3 -> GOOD (exactly 3 answers)")
    void utcid04() {
        assertEquals("GOOD", band(3, 3));
    }

    @Test
    @DisplayName("UTCID05 B 1/3 -> PRACTICE")
    void utcid05() {
        assertEquals("PRACTICE", band(1, 3));
    }

    @Test
    @DisplayName("UTCID06 B 2/3 -> FAMILIAR")
    void utcid06() {
        assertEquals("FAMILIAR", band(2, 3));
    }

    @Test
    @DisplayName("UTCID07 B 49/100 -> PRACTICE (just under 50 %)")
    void utcid07() {
        assertEquals("PRACTICE", band(49, 100));
    }

    @Test
    @DisplayName("UTCID08 B 50/100 -> FAMILIAR (exactly 50 %)")
    void utcid08() {
        assertEquals("FAMILIAR", band(50, 100));
    }

    @Test
    @DisplayName("UTCID09 B 51/100 -> FAMILIAR (just over 50 %)")
    void utcid09() {
        assertEquals("FAMILIAR", band(51, 100));
    }

    @Test
    @DisplayName("UTCID10 B 69/100 -> FAMILIAR (just under 70 %)")
    void utcid10() {
        assertEquals("FAMILIAR", band(69, 100));
    }

    @Test
    @DisplayName("UTCID11 B 70/100 -> GOOD (exactly 70 %)")
    void utcid11() {
        assertEquals("GOOD", band(70, 100));
    }

    @Test
    @DisplayName("UTCID12 B 71/100 -> GOOD (just over 70 %)")
    void utcid12() {
        assertEquals("GOOD", band(71, 100));
    }

    @Test
    @DisplayName("UTCID13 A 0/0 -> NO_DATA (no answers)")
    void utcid13() {
        assertEquals("NO_DATA", band(0, 0));
    }

    @Test
    @DisplayName("UTCID14 B 0/4 -> PRACTICE (just over 3 answers, 0 %)")
    void utcid14() {
        assertEquals("PRACTICE", band(0, 4));
    }
}
