package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Report 5 Unit Test UT-08: {@code ReportPackage#classBand(correct, total)} against BR-41 (a class's concept level:
 * fewer than 10 answers for a class give no level; under 50 % Practice; under 70 % Familiar; otherwise Good).
 * One method per UTCID of sheet "UT-08"; expected values come from BR-41, not from the implementation.
 */
class ReportPackageClassBandUnitTest {

    private static String classBand(int correct, int total) {
        return ReportPackage.classBand(correct, total);
    }

    @Test
    @DisplayName("UTCID01 N 8/12 -> FAMILIAR")
    void utcid01() {
        assertEquals("FAMILIAR", classBand(8, 12));
    }

    @Test
    @DisplayName("UTCID02 B 9/9 -> NO_DATA (fewer than 10 answers)")
    void utcid02() {
        assertEquals("NO_DATA", classBand(9, 9));
    }

    @Test
    @DisplayName("UTCID03 B 10/10 -> GOOD (exactly 10 answers)")
    void utcid03() {
        assertEquals("GOOD", classBand(10, 10));
    }

    @Test
    @DisplayName("UTCID04 B 4/10 -> PRACTICE")
    void utcid04() {
        assertEquals("PRACTICE", classBand(4, 10));
    }

    @Test
    @DisplayName("UTCID05 B 0/11 -> PRACTICE (just over 10 answers, 0 %)")
    void utcid05() {
        assertEquals("PRACTICE", classBand(0, 11));
    }

    @Test
    @DisplayName("UTCID06 B 49/100 -> PRACTICE (just under 50 %)")
    void utcid06() {
        assertEquals("PRACTICE", classBand(49, 100));
    }

    @Test
    @DisplayName("UTCID07 B 50/100 -> FAMILIAR (exactly 50 %)")
    void utcid07() {
        assertEquals("FAMILIAR", classBand(50, 100));
    }

    @Test
    @DisplayName("UTCID08 B 51/100 -> FAMILIAR (just over 50 %)")
    void utcid08() {
        assertEquals("FAMILIAR", classBand(51, 100));
    }

    @Test
    @DisplayName("UTCID09 B 69/100 -> FAMILIAR (just under 70 %)")
    void utcid09() {
        assertEquals("FAMILIAR", classBand(69, 100));
    }

    @Test
    @DisplayName("UTCID10 B 70/100 -> GOOD (exactly 70 %)")
    void utcid10() {
        assertEquals("GOOD", classBand(70, 100));
    }

    @Test
    @DisplayName("UTCID11 B 71/100 -> GOOD (just over 70 %)")
    void utcid11() {
        assertEquals("GOOD", classBand(71, 100));
    }

    @Test
    @DisplayName("UTCID12 A 0/0 -> NO_DATA (no answers)")
    void utcid12() {
        assertEquals("NO_DATA", classBand(0, 0));
    }

    @Test
    @DisplayName("UTCID13 B 9/10 -> GOOD (exactly 10 answers, 90 %)")
    void utcid13() {
        assertEquals("GOOD", classBand(9, 10));
    }
}
