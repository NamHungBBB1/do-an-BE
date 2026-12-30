package com.doan.game.service.impl;

import com.doan.game.DTO.response.SceneLinksResponse;
import com.doan.game.DTO.response.SceneLinksResponse.SceneRef;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Mối nối giữa các cảnh, đọc ra từ điều kiện và hiệu ứng trong JSON (không lưu ở đâu). Bộ đếm {@code count:} và số xu là cộng dồn
 * của nhiều cảnh nên không tính là nối với cảnh nào. Cảnh chọn lại hình tối ngày 14 cũng không tính: nó lấy mọi cảnh có hình.
 */
final class SceneLinks {

    /** {@code writes} / {@code reads}: khoá {@code choice:<cảnh>}, {@code promise:<khoản>}, {@code tag:<nhãn>}, {@code trait:<thước đo>}. */
    private record Scene(SceneRef ref, int order, String measure, Set<String> writes, Set<String> reads) {
    }

    private SceneLinks() {
    }

    /** Mối nối của các cảnh trong {@code chapter}, tính trên cả game. */
    static Map<String, SceneLinksResponse> of(Map<String, JsonNode> game, String chapter) {
        List<Scene> scenes = new ArrayList<>();
        game.forEach((code, c) -> {
            if (ContentSchema.isDays(c)) c.path("scenes").forEach(s -> scenes.add(scene(code, s)));
        });
        scenes.sort(Comparator.<Scene>comparingInt(s -> s.ref.day()).thenComparingInt(Scene::order));
        Map<String, SceneLinksResponse> out = new LinkedHashMap<>();
        for (int i = 0; i < scenes.size(); i++) {
            Scene s = scenes.get(i);
            if (!s.ref.chapter().equals(chapter)) continue;
            out.put(s.ref.id(), new SceneLinksResponse(
                    refs(scenes.subList(0, i), x -> meet(x.writes, s.reads)),
                    refs(scenes.subList(i + 1, scenes.size()), x -> meet(s.writes, x.reads)),
                    refs(scenes, x -> x != s && !s.measure.isEmpty() && s.measure.equals(x.measure))));
        }
        return out;
    }

    private static List<SceneRef> refs(List<Scene> scenes, Predicate<Scene> linked) {
        return scenes.stream().filter(linked).map(Scene::ref).toList();
    }

    private static boolean meet(Set<String> writes, Set<String> reads) {
        return reads.stream().anyMatch(writes::contains);
    }

    private static Scene scene(String chapter, JsonNode s) {
        String id = s.path("id").asText();
        Set<String> writes = new HashSet<>(Set.of("choice:" + id));
        Set<String> reads = new HashSet<>();
        collect(s, writes, reads);
        add(writes, "trait:", s.path("measure").path("key"));
        add(reads, "trait:", s.path("pick").path("trait")); // cảnh hỏi sâu mở theo nét đã lộ ở các cảnh đo trước
        return new Scene(new SceneRef(id, chapter, s.path("day").asInt(), s.path("title").asText()), s.path("order").asInt(),
                s.path("measure").path("key").asText(), writes, reads);
    }

    private static void collect(JsonNode node, Set<String> writes, Set<String> reads) {
        if (node.isObject()) {
            add(writes, "promise:", node.path("open").path("key"));
            add(writes, "promise:", node.path("oweKey"));
            add(writes, "tag:", node.path("tag"));
            add(reads, "", node.path("var"));
            // Trả xong là đưa khoản đó về 0: vừa hỏi cảnh trước, vừa đổi cảnh sau.
            for (Set<String> both : List.of(reads, writes)) {
                add(both, "tag:", node.path("returnTag"));
                node.path("settle").forEach(key -> add(both, "promise:", key));
            }
        }
        node.forEach(child -> collect(child, writes, reads));
    }

    private static void add(Set<String> keys, String prefix, JsonNode value) {
        if (value.isTextual()) keys.add(prefix + value.asText());
    }
}
