package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Report 5 Unit Test UT-10: {@code MiniGameGrader#grade(scene, inputs)} against BR-30 / FR-46 (each item graded on the
 * server from the rule in the chapter document, on the learner's first value; a missing or wrongly typed value makes
 * only that item wrong; a cell no item uses is ignored — spec 24/10 sections 2 and 4.3).
 * The scene has one graded item {@code q}. One method per UTCID of sheet "UT-10"; expected values come from the
 * requirement, not from the implementation.
 */
class MiniGameGraderUnitTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Grades a one-item scene with the given rule and returns {@code correct} of that single item. */
    private static boolean grade(String rule, String inputs) throws Exception {
        JsonNode scene = JSON.readTree("{\"game\":{\"items\":[{\"id\":\"q\",\"grade\":{\"rule\":" + rule + "}}]}}");
        Map<String, JsonNode> values = new LinkedHashMap<>();
        JSON.readTree(inputs).fields().forEachRemaining(e -> values.put(e.getKey(), e.getValue()));
        List<MiniGameGrader.Graded> out = MiniGameGrader.grade(scene, values);
        assertEquals(1, out.size());
        return out.get(0).correct();
    }

    @Test
    @DisplayName("UTCID01 N eq NEEDS, q=NEEDS -> correct=true")
    void utcid01() throws Exception {
        assertEquals(true, grade("{\"eq\":\"NEEDS\"}", "{\"q\":\"NEEDS\"}"));
    }

    @Test
    @DisplayName("UTCID02 N eq NEEDS, q=WANTS -> correct=false")
    void utcid02() throws Exception {
        assertEquals(false, grade("{\"eq\":\"NEEDS\"}", "{\"q\":\"WANTS\"}"));
    }

    @Test
    @DisplayName("UTCID03 N eq 5, q=\"5\" -> correct=true (numeric compare)")
    void utcid03() throws Exception {
        assertEquals(true, grade("{\"eq\":5}", "{\"q\":\"5\"}"));
    }

    @Test
    @DisplayName("UTCID04 A eq 5, q=\"\" -> correct=false (not a number)")
    void utcid04() throws Exception {
        assertEquals(false, grade("{\"eq\":5}", "{\"q\":\"\"}"));
    }

    @Test
    @DisplayName("UTCID05 B min 5, q=4 -> correct=false (just under)")
    void utcid05() throws Exception {
        assertEquals(false, grade("{\"min\":5}", "{\"q\":4}"));
    }

    @Test
    @DisplayName("UTCID06 B min 5, q=5 -> correct=true (exactly min)")
    void utcid06() throws Exception {
        assertEquals(true, grade("{\"min\":5}", "{\"q\":5}"));
    }

    @Test
    @DisplayName("UTCID07 B min 5, q=6 -> correct=true (just over)")
    void utcid07() throws Exception {
        assertEquals(true, grade("{\"min\":5}", "{\"q\":6}"));
    }

    @Test
    @DisplayName("UTCID08 B count min 2, q=[A] -> correct=false")
    void utcid08() throws Exception {
        assertEquals(false, grade("{\"count\":{\"min\":2}}", "{\"q\":[\"A\"]}"));
    }

    @Test
    @DisplayName("UTCID09 B count min 2, q=[A,B] -> correct=true")
    void utcid09() throws Exception {
        assertEquals(true, grade("{\"count\":{\"min\":2}}", "{\"q\":[\"A\",\"B\"]}"));
    }

    @Test
    @DisplayName("UTCID10 B count min 2, q=[A,B,C] -> correct=true")
    void utcid10() throws Exception {
        assertEquals(true, grade("{\"count\":{\"min\":2}}", "{\"q\":[\"A\",\"B\",\"C\"]}"));
    }

    @Test
    @DisplayName("UTCID11 A eq NEEDS, no value for q -> correct=false")
    void utcid11() throws Exception {
        assertEquals(false, grade("{\"eq\":\"NEEDS\"}", "{}"));
    }

    @Test
    @DisplayName("UTCID12 A eq 5, q is an object -> correct=false")
    void utcid12() throws Exception {
        assertEquals(false, grade("{\"eq\":5}", "{\"q\":{\"oops\":1}}"));
    }

    @Test
    @DisplayName("UTCID13 A eq NEEDS, q=NEEDS plus unused cell x -> correct=true")
    void utcid13() throws Exception {
        assertEquals(true, grade("{\"eq\":\"NEEDS\"}", "{\"q\":\"NEEDS\",\"x\":\"WANTS\"}"));
    }
}
