package com.doan.game.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.doan.game.DTO.response.GameRunResponse.OptionView;
import com.doan.game.DTO.response.GameRunResponse.PlayItem;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.service.impl.GamePlayer.Choice;
import com.doan.game.service.impl.GamePlayer.Content;
import com.doan.game.service.impl.GamePlayer.Posted;
import com.doan.game.service.impl.GamePlayer.Snapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Bộ tính Java phải ra đúng từng số, từng chữ như bộ mẫu {@code play.js}. Test này đỏ nghĩa là xu của bé đang chơi sẽ đổi:
 * chỉ sinh lại {@code runs.jsonl.gz} (bằng {@code lam-mau-java.js}) khi cố ý đổi luật chơi.
 */
class GamePlayerGoldenTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Content> GAMES = new HashMap<>();

    @BeforeAll
    static void load() throws IOException {
        JsonNode rules = JSON.readTree(open("/game/rules.json"));
        JSON.readTree(open("/game/games.json")).fields().forEachRemaining(g -> GAMES.put(g.getKey(), new Content(g.getValue(), rules)));
    }

    @Test
    void matchesReferenceRuns() throws IOException {
        int runs = 0;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new GZIPInputStream(open("/game/runs.jsonl.gz")), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; runs++) {
                JsonNode want = JSON.readTree(line);
                Content game = GAMES.get(want.path("game").asText());
                List<Choice> choices = new ArrayList<>();
                assertSame("lượt " + runs + " mở đầu", GamePlayer.replay(game, choices).snapshot(), want.path("views").get(0));
                for (JsonNode c : want.path("log")) {
                    int step = choices.size();
                    Posted p = GamePlayer.choose(game, choices, step, c.path("sceneId").asText(), c.path("optionId").asText(),
                            c.path("thinkMs").isNull() ? Integer.valueOf(-1) : (Integer) c.path("thinkMs").asInt());
                    assertSame("lượt " + runs + " bước " + step, p.snapshot(), want.path("views").get(step + 1));
                    assertSame("lượt " + runs + " dòng ghi " + step, p.saved(), c);
                    choices.add(p.saved());
                }
                GamePlayer.Replay end = GamePlayer.replay(game, choices);
                assertThat(end.drifted()).isFalse();
                assertSame("lượt " + runs + " bằng chứng", end.evidence(), want.path("evidence"));
            }
        }
        assertThat(runs).isEqualTo(160);
    }

    /** Chơi bừa: không kẹt, xu không âm, xu nhảy trên màn cộng lại đúng số cuối. Đổi số lượt: -Dgame.runs, đổi hạt giống: -Dgame.seed. */
    @Test
    void randomPlayAlwaysReachesTheLastNight() {
        Content game = GAMES.get("seed");
        int from = Integer.getInteger("game.seed", 0);
        for (int i = from; i < from + Integer.getInteger("game.runs", 50); i++) {
            Random random = new Random(i);
            List<Choice> choices = new ArrayList<>();
            Snapshot v = GamePlayer.replay(game, choices).snapshot();
            while (!v.finished()) {
                assertThat(v.question().options()).as("lượt %d kẹt ở %s", i, v.question().sceneId()).isNotEmpty();
                OptionView o = v.question().options().get(random.nextInt(v.question().options().size()));
                Posted p = GamePlayer.choose(game, choices, v.step(), v.question().sceneId(), o.id(), 4000);
                choices.add(p.saved());
                v = p.snapshot();
                assertThat(v.coins()).isNotNegative();
                assertThat(v.coinsBefore() + v.play().stream().filter(x -> x.amount() != null).mapToInt(PlayItem::amount).sum()).isEqualTo(v.coins());
            }
            assertThat(v.day()).isEqualTo(14);
            assertThat(v.promises()).isEmpty();
        }
    }

    @Test
    void resendIsIgnoredAndOutOfOrderIsRefused() {
        Content game = GAMES.get("seed");
        Snapshot start = GamePlayer.replay(game, List.of()).snapshot();
        String scene = start.question().sceneId();
        List<OptionView> options = start.question().options();
        Posted first = GamePlayer.choose(game, List.of(), 0, scene, options.get(0).id(), 4000);
        List<Choice> one = List.of(first.saved());

        Posted again = GamePlayer.choose(game, one, 0, scene, options.get(0).id(), 4000);
        assertThat(again.saved()).isNull();
        assertThat(again.snapshot()).isEqualTo(first.snapshot());

        assertRefused(() -> GamePlayer.choose(game, one, 0, scene, options.get(1).id(), 4000), ErrorCode.PLAY_OUT_OF_SYNC); // đổi ý
        assertRefused(() -> GamePlayer.choose(game, one, 5, scene, options.get(0).id(), 4000), ErrorCode.PLAY_OUT_OF_SYNC); // nhảy bước
        assertRefused(() -> GamePlayer.choose(game, List.of(), 0, scene, "NOPE", 4000), ErrorCode.PLAY_OPTION_UNAVAILABLE);
    }

    @Test
    void savedChoicesThatNoLongerFitPauseTheRunButCoinDriftDoesNot() {
        Content game = GAMES.get("seed");
        Snapshot start = GamePlayer.replay(game, List.of()).snapshot();
        Choice ok = GamePlayer.choose(game, List.of(), 0, start.question().sceneId(), start.question().options().get(0).id(), 4000).saved();

        assertRefused(() -> GamePlayer.replay(game, List.of(new Choice(ok.sceneId(), "NOPE", 0, null))), ErrorCode.PLAY_PAUSED);
        assertRefused(() -> GamePlayer.replay(game, List.of(new Choice("NOPE", ok.optionId(), 0, null))), ErrorCode.PLAY_PAUSED);

        GamePlayer.Replay drift = GamePlayer.replay(game, List.of(new Choice(ok.sceneId(), ok.optionId(), ok.coinsAfter() + 1, null)));
        assertThat(drift.drifted()).isTrue();
        assertThat(drift.snapshot().coins()).isEqualTo(GamePlayer.replay(game, List.of(ok)).snapshot().coins());
    }

    private static void assertRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AppException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    /** JS bỏ trường undefined, Java ghi null: bỏ hết null ở cả hai bên rồi so. */
    private static void assertSame(String at, Object actual, JsonNode want) throws IOException {
        JsonNode got = noNulls(JSON.readTree(JSON.writeValueAsString(actual)));
        if (actual instanceof Snapshot) ((ObjectNode) got).remove("preload"); // bộ mẫu JS không có preload
        assertThat(got).as(at).isEqualTo(noNulls(want.deepCopy()));
    }

    private static JsonNode noNulls(JsonNode n) {
        if (n.isObject()) n.properties().removeIf(e -> e.getValue().isNull());
        n.forEach(GamePlayerGoldenTest::noNulls);
        return n;
    }

    private static InputStream open(String path) {
        return GamePlayerGoldenTest.class.getResourceAsStream(path);
    }
}
