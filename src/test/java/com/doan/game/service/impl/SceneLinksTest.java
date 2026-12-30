package com.doan.game.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.doan.game.DTO.response.SceneLinksResponse;
import com.doan.game.DTO.response.SceneLinksResponse.SceneRef;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Mối nối cảnh trên chính 4 chương mẫu. */
class SceneLinksTest {

    private static Map<String, JsonNode> seed() throws IOException {
        Map<String, JsonNode> game = new LinkedHashMap<>();
        new ObjectMapper().readTree(SceneLinksTest.class.getResourceAsStream("/game/games.json")).path("seed")
                .forEach(c -> game.put(c.path("id").asText(), c));
        return game;
    }

    private static List<String> ids(List<SceneRef> refs) {
        return refs.stream().map(SceneRef::id).toList();
    }

    @Test
    void linksChoicesPromisesAndMeasuresAcrossChapters() throws IOException {
        Map<String, JsonNode> game = seed();
        Map<String, SceneLinksResponse> links = SceneLinks.of(game, "CH02");
        assertThat(links).hasSize(game.get("CH02").path("scenes").size());

        SceneLinksResponse lend = links.get("D05_LEND");
        assertThat(ids(lend.dependsOn())).containsExactly("D04_TREAT");
        assertThat(ids(lend.affects())).containsExactly("D05_SAY", "D06_PAPER", "D07_CLAIM", "D11_SPLIT"); // D11 ở chương sau, chỉ nối qua khoản nợ
        assertThat(lend.affects().get(3)).isEqualTo(new SceneRef("D11_SPLIT", "CH03", 11, "Chia tiền bán thử"));
        assertThat(lend.measuredWith()).isEmpty();

        assertThat(ids(links.get("D05_WORK").dependsOn())).containsExactly("D04_WAGE");
        assertThat(ids(links.get("D04_HAT").measuredWith())).containsExactly("D08_BRACELET", "D11_DEEP_SHOW", "D14_DEEP_SHOW");
    }

    /** Đòi được nợ ở ngày 7 thì ngày 11 không còn khoản đó để chia. */
    @Test
    void settlingAPromiseAffectsLaterScenesThatAskForIt() throws IOException {
        assertThat(ids(SceneLinks.of(seed(), "CH02").get("D07_CLAIM").affects())).contains("D11_SPLIT");
    }

    /** Cảnh hỏi sâu mở theo nét đã lộ, nên phụ thuộc mọi cảnh đo nét đó trước nó. */
    @Test
    void deepSceneDependsOnEarlierScenesOfItsTrait() throws IOException {
        Map<String, JsonNode> game = seed();
        assertThat(ids(SceneLinks.of(game, "CH03").get("D11_DEEP_SHOW").dependsOn())).contains("D04_HAT", "D08_BRACELET");
        assertThat(ids(SceneLinks.of(game, "CH02").get("D04_HAT").affects())).contains("D11_DEEP_SHOW", "D14_DEEP_SHOW")
                .doesNotContain("D08_BRACELET");
    }

    /** Cảnh A ghi "ảnh hưởng B" thì B phải ghi "phụ thuộc A", và ngược lại. */
    @Test
    void bothDirectionsAgree() throws IOException {
        Map<String, JsonNode> game = seed();
        Map<String, SceneLinksResponse> all = new HashMap<>();
        game.keySet().forEach(code -> all.putAll(SceneLinks.of(game, code)));
        List<String> forward = all.entrySet().stream().flatMap(e -> ids(e.getValue().affects()).stream().map(x -> e.getKey() + ">" + x)).sorted().toList();
        List<String> backward = all.entrySet().stream().flatMap(e -> ids(e.getValue().dependsOn()).stream().map(x -> x + ">" + e.getKey())).sorted().toList();
        assertThat(forward).isNotEmpty().isEqualTo(backward);
    }

    @Test
    void ignoresBrokenOrOldChapters() throws IOException {
        ObjectMapper json = new ObjectMapper();
        Map<String, JsonNode> game = Map.of("CH01", json.readTree("{\"format\":\"days-1\",\"scenes\":[{\"id\":\"A\",\"options\":null}]}"),
                "CH02", json.readTree("{\"scenes\":[{\"id\":\"B\"}]}"));
        assertThat(SceneLinks.of(game, "CH01")).containsOnlyKeys("A");
        assertThat(SceneLinks.of(game, "CH02")).isEmpty();
    }
}
