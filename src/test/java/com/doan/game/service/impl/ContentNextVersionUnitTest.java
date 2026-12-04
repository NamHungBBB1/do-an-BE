package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.doan.game.enums.ChangeClass;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Report 5 Unit Test UT-11: {@code ContentServiceImpl#nextVersion(existing, cls)} against BR-48 (a release's version
 * increases by the largest change class, SemVer 2.0.0 sections 5–8; numbered from the highest release ever published,
 * recalled ones included; the first release is 1.0.0).
 * One method per UTCID of sheet "UT-11"; expected values come from BR-48, not from the implementation.
 */
class ContentNextVersionUnitTest {

    private static String nextVersion(List<String> existing, ChangeClass cls) {
        return ContentServiceImpl.nextVersion(existing, cls);
    }

    @Test
    @DisplayName("UTCID01 N [1.0.0] PATCH -> 1.0.1")
    void utcid01() {
        assertEquals("1.0.1", nextVersion(List.of("1.0.0"), ChangeClass.PATCH));
    }

    @Test
    @DisplayName("UTCID02 N [1.0.0] MAJOR -> 2.0.0")
    void utcid02() {
        assertEquals("2.0.0", nextVersion(List.of("1.0.0"), ChangeClass.MAJOR));
    }

    @Test
    @DisplayName("UTCID03 N [1.0.0, 1.9.0, 1.10.0] MAJOR -> 2.0.0")
    void utcid03() {
        assertEquals("2.0.0", nextVersion(List.of("1.0.0", "1.9.0", "1.10.0"), ChangeClass.MAJOR));
    }

    @Test
    @DisplayName("UTCID04 B [] PATCH -> 1.0.0 (first release)")
    void utcid04() {
        assertEquals("1.0.0", nextVersion(List.of(), ChangeClass.PATCH));
    }

    @Test
    @DisplayName("UTCID05 B [] MAJOR -> 1.0.0 (first release)")
    void utcid05() {
        assertEquals("1.0.0", nextVersion(List.of(), ChangeClass.MAJOR));
    }

    @Test
    @DisplayName("UTCID06 B [1.9.0] MINOR -> 1.10.0 (9 to 10)")
    void utcid06() {
        assertEquals("1.10.0", nextVersion(List.of("1.9.0"), ChangeClass.MINOR));
    }

    @Test
    @DisplayName("UTCID07 B [1.9.5] MINOR -> 1.10.0 (patch reset to 0)")
    void utcid07() {
        assertEquals("1.10.0", nextVersion(List.of("1.9.5"), ChangeClass.MINOR));
    }

    @Test
    @DisplayName("UTCID08 B [1.0.0, 1.9.0, 1.10.0] PATCH -> 1.10.1 (numeric max)")
    void utcid08() {
        assertEquals("1.10.1", nextVersion(List.of("1.0.0", "1.9.0", "1.10.0"), ChangeClass.PATCH));
    }

    @Test
    @DisplayName("UTCID09 B [1.10.0, 1.9.0] PATCH -> 1.10.1 (recalled release still counts)")
    void utcid09() {
        assertEquals("1.10.1", nextVersion(List.of("1.10.0", "1.9.0"), ChangeClass.PATCH));
    }
}
