package com.doan.game.service.impl;

import com.doan.game.DTO.response.GameWalletResponse;
import com.doan.game.DTO.response.LearnerReportResponse.CoinDay;
import com.doan.game.DTO.response.LearnerReportResponse.Coins;
import com.doan.game.DTO.response.GameRunResponse;
import com.doan.game.DTO.response.GameRunResponse.OptionView;
import com.doan.game.DTO.response.GameRunResponse.Picture;
import com.doan.game.DTO.response.GameRunResponse.PlayItem;
import com.doan.game.DTO.response.GameRunResponse.PromiseView;
import com.doan.game.DTO.response.GameRunResponse.Question;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.service.impl.GameEngine.Entry;
import com.doan.game.service.impl.GameEngine.State;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bộ chơi game 14 ngày: từ nội dung đã ghim + các lựa chọn đã nhận, tính lại cả lượt từ ngày 1.
 * Chỉ các lựa chọn là dữ liệu thật; xu, nhánh, khoản treo không lưu ở đâu cả nên không thể lệch nhau.
 * Không có gì ngẫu nhiên: cùng đầu vào luôn ra cùng kết quả.
 */
final class GamePlayer {

    private static final Logger log = LoggerFactory.getLogger(GamePlayer.class);
    private static final Pattern SLOT = Pattern.compile("\\{(\\w+)}");
    private static final Pattern WORK = Pattern.compile("D\\d\\d_WORK");

    private record Scene(String id, String chapter, JsonNode assets, JsonNode json) {
    }

    /** Nội dung một bản phát hành, đã xếp theo ngày + thứ tự. Không đổi nên dùng chung được giữa các lượt. */
    static final class Content {
        private final List<Scene> scenes = new ArrayList<>();
        private final List<String> workScenes;
        private final JsonNode rules;

        Content(Iterable<JsonNode> chapters, JsonNode rules) {
            this.rules = rules;
            for (JsonNode c : chapters) {
                for (JsonNode s : c.path("scenes")) {
                    scenes.add(new Scene(s.path("id").asText(), c.path("id").asText(), c.path("assets"), s));
                }
            }
            scenes.sort(Comparator.<Scene>comparingInt(s -> s.json.path("day").asInt()).thenComparingInt(s -> s.json.path("order").asInt()));
            workScenes = workScenes();
        }

        private Content(List<Scene> scenes, JsonNode rules) {
            this.scenes.addAll(scenes);
            this.rules = rules;
            workScenes = workScenes();
        }

        private List<String> workScenes() {
            return scenes.stream().map(Scene::id).filter(id -> WORK.matcher(id).matches()).toList();
        }

        /** Câu mẹ hỏi khi bé chọn lại tấm hình của cảnh này, dùng cho báo cáo. */
        String recallAsk(String sceneId) {
            return scenes.stream().filter(s -> s.id.equals(sceneId)).findFirst().map(s -> text(s.json.path("recall"), "ask")).orElse(null);
        }

        JsonNode rules() {
            return rules;
        }

        /** Chỉ ngày 1, cho khách chơi thử. */
        Content firstDay() {
            return new Content(scenes.stream().filter(s -> s.json.path("day").asInt() == 1).toList(), rules);
        }
    }

    /** Một lựa chọn đã nhận. {@code coinsAfter} chỉ để phát hiện tính lệch; {@code thinkMs} null là không đo được. */
    record Choice(String sceneId, String optionId, Integer coinsAfter, Integer thinkMs) {
    }

    /** Chỗ đang đứng: khối trả cho bé, chưa có tên món mục tiêu. */
    record Snapshot(int step, int day, String chapter, int coinsBefore, int coins, int daysLeft, List<PlayItem> play,
                    List<PromiseView> promises, boolean finished, Question question, List<String> preload) {

        GameRunResponse toResponse(String goalName) {
            return new GameRunResponse(goalName, step, day, chapter, finished, coinsBefore, coins, daysLeft, promises, play, question,
                    preload);
        }
    }

    record OptionText(String id, String text) {
    }

    record Measure(String key, JsonNode occurrence, String context, String signal, String fact, boolean forced) {
    }

    /** Bằng chứng cho báo cáo người lớn, mỗi lựa chọn một dòng. Không bao giờ trả cho bé. */
    record Evidence(int step, int day, String period, String kind, String sceneId, String question, String optionId, String chosen,
                    boolean deep, String reading, Boolean refutes, String series, boolean amountChosen, String notScored,
                    int coinsBefore, int coinsAfter, int paid, Integer thinkMs, Picture picture, List<String> story,
                    List<String> after, List<OptionText> options, List<String> notEnoughCoins, Measure measure) {
    }

    /** {@code drifted}: số xu tính lại khác số đã ghi ở ít nhất một bước (bé vẫn chơi tiếp theo số tính lại). */
    record Replay(Snapshot snapshot, List<Evidence> evidence, boolean drifted) {
    }

    /** {@code saved} là dòng cần ghi thêm; null khi đây là lần gửi lại của dòng vừa ghi. */
    record Posted(Snapshot snapshot, Choice saved) {
    }

    private final Content content;
    private final JsonNode rules;
    private final int goal;

    private State run;
    private int step;
    private int coinsBefore;
    private List<PlayItem> play = new ArrayList<>();
    private final List<GameWalletResponse.Line> ledger = new ArrayList<>();
    /** Chữ chèn vào lời ngoài coins / missing: daysLeft, ask, otherwise. */
    private Map<String, String> words = new HashMap<>();

    private GamePlayer(Content content) {
        this.content = content;
        this.rules = content.rules;
        this.goal = rules.path("goalCoins").asInt();
        this.run = new State(rules.path("startCoins").asInt());
        this.coinsBefore = run.coins;
    }

    static Replay replay(Content content, List<Choice> choices) {
        return new GamePlayer(content).replay(choices, at -> null);
    }

    /**
     * Chơi tiếp từ {@code choices}, mỗi câu hỏi bấm nút {@code picker} trả về, cho tới khi nó trả null hoặc hết game. Các nút đã bấm
     * được ghi thêm vào {@code choices}. Một lượt tính duy nhất, không tính lại từ đầu sau mỗi nút.
     */
    static Snapshot autoplay(Content content, List<Choice> choices, Function<Snapshot, String> picker) {
        return new GamePlayer(content).replay(choices, picker).snapshot;
    }

    /** Nhận một lựa chọn. Không sửa {@code choices}; người gọi ghi {@link Posted#saved()} trong cùng transaction. */
    static Posted choose(Content content, List<Choice> choices, int step, String sceneId, String optionId, Integer thinkMs) {
        Snapshot now = replay(content, choices).snapshot;
        if (!choices.isEmpty() && step == choices.size() - 1) {
            Choice last = choices.get(step);
            if (last.sceneId.equals(sceneId) && last.optionId.equals(optionId)) return new Posted(now, null);
        }
        if (now.finished || step != choices.size() || !now.question.sceneId().equals(sceneId)) throw new AppException(ErrorCode.PLAY_OUT_OF_SYNC);
        if (now.question.options().stream().noneMatch(o -> o.id().equals(optionId))) throw new AppException(ErrorCode.PLAY_OPTION_UNAVAILABLE);
        Integer ms = thinkMs != null && thinkMs >= 0 ? thinkMs : null; // số âm là đồng hồ máy bé sai
        List<Choice> next = new ArrayList<>(choices);
        next.add(new Choice(sceneId, optionId, null, ms));
        Replay after = replay(content, next);
        return new Posted(after.snapshot, new Choice(sceneId, optionId, after.evidence.get(step).coinsAfter, ms));
    }

    /** Ví của bé: mọi lần xu đổi từ ngày 1 tới chỗ đang đứng, cũ trước. */
    static GameWalletResponse wallet(Content content, List<Choice> choices, String goalName) {
        GamePlayer player = new GamePlayer(content);
        Snapshot at = player.replay(choices, x -> null).snapshot;
        return new GameWalletResponse(goalName, player.goal, at.day, at.finished, at.coins, at.daysLeft, at.promises, player.ledger);
    }

    /** Xu theo từng ngày, từ ngày 1 tới ngày đang đứng. */
    static Coins coins(Content content, List<Choice> choices) {
        GameWalletResponse wallet = wallet(content, choices, null);
        List<CoinDay> days = new ArrayList<>();
        int end = 0;
        for (int day = 1; day <= wallet.day(); day++) {
            int today = day;
            List<GameWalletResponse.Line> lines = wallet.lines().stream().filter(l -> l.day() == today).toList();
            int in = lines.stream().mapToInt(l -> Math.max(l.amount(), 0)).sum();
            int out = lines.stream().mapToInt(l -> Math.max(-l.amount(), 0)).sum();
            end += in - out;
            days.add(new CoinDay(day, in, out, end, lines));
        }
        return new Coins(wallet.goalCoins(), days);
    }

    private Replay replay(List<Choice> choices, Function<Snapshot, String> picker) {
        List<Evidence> evidence = new ArrayList<>();
        boolean drifted = false;
        Map<String, int[]> tally = new HashMap<>(); // thước đo → { số lần nghiêng, số lần đo }
        Map<String, String> deep = new HashMap<>(); // nhóm hỏi sâu → cảnh đã mở
        Set<String> asked = new HashSet<>();
        Map<String, Picture> pictures = new HashMap<>();

        for (Scene scene : content.scenes) {
            JsonNode s = scene.json;
            if (!test(s.get("when"), null)) continue;
            if (s.hasNonNull("pick")) { // mỗi nhóm hỏi sâu quyết một lần rồi giữ; nét đã hỏi thì nhóm sau không hỏi lại
                String group = s.get("pick").path("group").asText();
                if (!deep.containsKey(group)) {
                    Scene win = pickDeep(group, tally, asked);
                    if (win == null) continue;
                    deep.put(group, win.id);
                    asked.add(win.json.get("pick").path("trait").asText());
                }
                if (!deep.get(group).equals(scene.id)) continue;
            }
            boolean recall = "RECALL".equals(s.path("kind").asText());
            List<JsonNode> options = recall ? recallOptions() : list(s.path("options"));

            List<Entry> entries = GameEngine.enter(s, run, rules);
            List<JsonNode> offered = options.stream().filter(o -> GameEngine.canPick(o, run)).toList();
            words.put("daysLeft", String.valueOf(daysLeft(run.coins)));
            List<PlayItem> told = resolve(s.path("beats"), scene, run, null);
            addCoins(scene, entries);
            play.addAll(told);
            if (!told.isEmpty()) {
                PlayItem last = told.get(told.size() - 1);
                pictures.put(scene.id, new Picture(last.art(), last.cast()));
            }
            if (options.isEmpty()) continue;

            if (step == choices.size()) {
                int now = daysLeft(run.coins);
                List<OptionView> buttons = offered.stream().map(o -> {
                    int price = GameEngine.realPrice(o, run.coins);
                    String id = o.path("id").asText();
                    return new OptionView(id, text(o, "text"), text(o, "think"), recall ? pictures.get(id) : null,
                            price, daysLeft(run.coins - price) - now);
                }).toList();
                Snapshot here = snapshot(scene, new Question(scene.id, text(s, "question"), buttons));
                String pick = picker.apply(here);
                if (pick == null) return new Replay(here, evidence, drifted);
                choices.add(new Choice(scene.id, pick, null, null));
            }

            Choice row = choices.get(step);
            JsonNode option = offered.stream().filter(o -> o.path("id").asText().equals(row.optionId)).findFirst().orElse(null);
            if (option == null || !row.sceneId.equals(scene.id)) {
                log.error("Lượt chơi không khớp nội dung: bước {} đã ghi {}/{}, tính ra {}", step, row.sceneId, row.optionId, scene.id);
                throw new AppException(ErrorCode.PLAY_PAUSED);
            }
            State before = run.copy();
            entries = new ArrayList<>();
            int paid = GameEngine.choose(scene.id, option, run, rules, entries);
            words.put("daysLeft", String.valueOf(daysLeft(run.coins)));
            if (row.coinsAfter != null && row.coinsAfter != run.coins) {
                drifted = true;
                log.error("Xu tính lệch: bước {} đã ghi {}, tính ra {}", step, row.coinsAfter, run.coins);
            }

            Measure measure = measure(s, option, offered, before, paid);
            // bị ép vì thiếu xu, bấm quá nhanh để kịp đọc, hoặc lần đo thêm: ghi lại nhưng không tính vào nét
            if (measure != null && !measure.forced && !tooFast(row.thinkMs) && !"EXTRA".equals(measure.occurrence.asText())) {
                int[] t = tally.computeIfAbsent(measure.key, k -> new int[2]);
                if ("SHOWS".equals(measure.signal)) t[0]++;
                t[1]++;
            }
            List<String> after = texts(resolve(option.path("result"), scene, run, paid));
            evidence.add(new Evidence(step, s.path("day").asInt(), text(s, "period"), text(s, "kind"), scene.id, text(s, "question"),
                    row.optionId, text(option, "text"), s.hasNonNull("pick"), text(option, "reading"),
                    option.hasNonNull("refutes") ? option.get("refutes").asBoolean() : null, text(s, "series"),
                    paid > 0 && options.stream().mapToInt(o -> o.path("price").asInt()).filter(p -> p != 0).distinct().count() > 1,
                    measure == null && s.hasNonNull("measure") ? s.get("measure").path("key").asText() : null,
                    before.coins, run.coins, paid, row.thinkMs, pictures.get(scene.id), texts(told), after,
                    options.stream().map(o -> new OptionText(o.path("id").asText(), text(o, "text"))).toList(),
                    options.stream().filter(o -> !offered.contains(o)).map(o -> text(o, "text")).toList(), measure));
            step++;

            if (recall) rememberRecall(row.optionId);
            coinsBefore = before.coins;
            play = new ArrayList<>();
            addCoins(scene, entries);
            play.addAll(resolve(option.path("result"), scene, run, paid));
        }
        if (step < choices.size()) {
            log.error("Lượt chơi không khớp nội dung: hết cảnh ở bước {} mà đã ghi {} lựa chọn", step, choices.size());
            throw new AppException(ErrorCode.PLAY_PAUSED);
        }
        return new Replay(snapshot(content.scenes.get(content.scenes.size() - 1), null), evidence, drifted);
    }

    /** Nét có tỉ lệ nghiêng cao nhất; hoà thì theo thứ tự cảnh; không nét nào nổi thì cảnh dự phòng. */
    private Scene pickDeep(String group, Map<String, int[]> tally, Set<String> asked) {
        Scene best = null;
        Scene fallback = null;
        Scene first = null;
        double top = 0;
        for (Scene s : content.scenes) {
            JsonNode pick = s.json.path("pick");
            String trait = pick.path("trait").asText();
            if (!group.equals(pick.path("group").asText()) || asked.contains(trait) || !test(s.json.get("when"), null)) continue;
            if (first == null) first = s;
            if (fallback == null && pick.path("fallback").asBoolean()) fallback = s;
            int[] t = tally.get(trait);
            double score = t == null ? 0 : (double) t[0] / t[1];
            if (score > top) {
                top = score;
                best = s;
            }
        }
        return best != null ? best : fallback != null ? fallback : first;
    }

    private Measure measure(JsonNode scene, JsonNode option, List<JsonNode> offered, State before, int paid) {
        JsonNode m = scene.path("measure");
        String signal = text(option, "signal");
        if (!m.isObject() || signal == null || !GameEngine.test(m.get("if"), before, rules, null)) return null;
        boolean forced = offered.stream().map(o -> text(o, "signal")).filter(x -> x != null).distinct().count() < 2;
        return new Measure(m.path("key").asText(), m.path("occurrence"), say(m.path("context"), before, null), signal,
                say(option.path("fact"), before, paid), forced);
    }

    private boolean tooFast(Integer ms) {
        return ms != null && ms < rules.path("report").path("fastMs").asInt();
    }

    /** Cảnh nhìn lại: nút là hình của những cảnh bé đã gặp. */
    private List<JsonNode> recallOptions() {
        List<JsonNode> out = new ArrayList<>();
        for (Scene s : content.scenes) {
            if (!s.json.hasNonNull("recall") || !run.choice.containsKey(s.id)) continue;
            ObjectNode o = JsonNodeFactory.instance.objectNode();
            out.add(o.put("id", s.id).put("text", s.json.get("recall").path("caption").asText()));
        }
        return out;
    }

    private void rememberRecall(String sceneId) {
        JsonNode recall = content.scenes.stream().filter(s -> s.id.equals(sceneId)).findFirst().orElseThrow().json.get("recall");
        words = new HashMap<>(Map.of("daysLeft", words.get("daysLeft"), "ask", recall.path("ask").asText()));
        String otherwise = text(recall.path("otherwise"), run.choice.get(sceneId));
        if (otherwise != null) words.put("otherwise", otherwise);
    }

    private Snapshot snapshot(Scene at, Question question) {
        List<PromiseView> promises = new ArrayList<>();
        for (JsonNode p : rules.path("promises")) {
            int amount = run.promise.getOrDefault(p.path("key").asText(), 0);
            if (amount != 0) promises.add(new PromiseView(text(p, "label"), text(p, "direction"), amount));
        }
        return new Snapshot(step, at.json.path("day").asInt(), at.chapter, coinsBefore, run.coins, daysLeft(run.coins), play, promises,
                question == null, question, preload(at.json.path("day").asInt()));
    }

    /** Ảnh của cả ngày đang đứng, đủ mọi nhánh nên không lộ nhánh nào sẽ xảy ra. */
    private List<String> preload(int day) {
        Set<String> urls = new LinkedHashSet<>();
        List<String> looks = looks();
        for (Scene s : content.scenes) {
            if (s.json.path("day").asInt() != day) continue;
            List<JsonNode> beats = list(s.json.path("beats"));
            s.json.path("options").forEach(o -> beats.addAll(list(o.path("result"))));
            for (JsonNode beat : beats) {
                for (JsonNode c : beat.path("cases")) {
                    if (c.hasNonNull("art")) urls.add(url(s, c.get("art").asText(), looks));
                    c.path("cast").forEach(a -> urls.add(url(s, a.path("asset").asText(), looks)));
                }
            }
        }
        urls.remove(null);
        return List.copyOf(urls);
    }

    /** Một ngày kiếm được 4 xu mẹ cho + công buổi gần nhất (mẹ 3, quán 6, quán lúc mất chỗ 4); chưa làm buổi nào thì lấy công phụ mẹ. */
    private int daysLeft(int coins) {
        String last = null;
        for (String id : content.workScenes) last = run.choice.getOrDefault(id, last);
        int wage = 3;
        if ("SHOP".equals(last)) wage = GameEngine.counter(GameEngine.byKey(rules.path("counters"), "shop-replaced"), run) > 0 ? 4 : 6;
        return Math.max(0, -Math.floorDiv(coins - goal, 4 + wage));
    }

    /** Chọn nhánh, thay ảnh đúng nón / túi, điền số thật vào lời. */
    private List<PlayItem> resolve(JsonNode beats, Scene scene, State run, Integer paid) {
        List<PlayItem> out = new ArrayList<>();
        List<String> looks = looks();
        for (JsonNode beat : beats) {
            JsonNode c = firstCase(beat.path("cases"), run, paid);
            if (c == null) continue;
            List<JsonNode> cast = new ArrayList<>();
            for (JsonNode actor : c.path("cast")) {
                if (!GameEngine.test(actor.get("if"), run, rules, paid)) continue;
                ObjectNode a = actor.deepCopy();
                a.remove(List.of("if", "asset"));
                cast.add(a.put("url", url(scene, actor.path("asset").asText(), looks)));
            }
            String art = text(c, "art");
            out.add(new PlayItem("BEAT", scene.id, null, null, null, scene.json.path("day").asInt(), text(scene.json, "period"),
                    art == null ? null : url(scene, art, looks), text(c, "speaker"), fill(c.path("text").asText()), cast));
        }
        return out;
    }

    private JsonNode firstCase(JsonNode cases, State run, Integer paid) {
        for (JsonNode c : cases) if (GameEngine.test(c.get("if"), run, rules, paid)) return c;
        return null;
    }

    /** Đuôi ảnh cần thử theo thứ tự. Có nón và túi: NT, N, T. */
    private List<String> looks() {
        StringBuilder all = new StringBuilder();
        List<String> tries = new ArrayList<>();
        for (JsonNode look : rules.path("looks")) {
            if (!test(look.get("if"), null)) continue;
            all.append(look.path("key").asText());
            tries.add(look.path("key").asText());
        }
        tries.add(0, all.toString());
        return tries;
    }

    /** Thử ảnh theo từng đuôi, không có thì ảnh gốc. */
    private static String url(Scene scene, String asset, List<String> looks) {
        for (String look : looks) {
            String url = text(scene.assets, asset + "_" + look);
            if (url != null) return url;
        }
        return text(scene.assets, asset);
    }

    private String fill(String s) {
        return SLOT.matcher(s).replaceAll(m -> Matcher.quoteReplacement(switch (m.group(1)) {
            case "coins" -> String.valueOf(run.coins);
            case "missing" -> String.valueOf(Math.max(0, goal - run.coins));
            default -> words.getOrDefault(m.group(1), m.group());
        }));
    }

    /** Chữ cho báo cáo: một câu, hoặc danh sách trường hợp như beats. */
    private String say(JsonNode x, State run, Integer paid) {
        JsonNode c = x.isArray() ? firstCase(x, run, paid) : null;
        return x.isArray() ? c == null ? null : text(c, "text") : x.isTextual() ? x.asText() : null;
    }

    private boolean test(JsonNode cond, Integer paid) {
        return GameEngine.test(cond, run, rules, paid);
    }

    private void addCoins(Scene scene, List<Entry> entries) {
        for (Entry e : entries) {
            play.add(new PlayItem("COINS", scene.id, e.amount(), e.balanceAfter(), e.label(), null, null, null, null, null, null));
            ledger.add(new GameWalletResponse.Line(scene.json.path("day").asInt(), text(scene.json, "title"), e.amount(), e.balanceAfter(), e.label()));
        }
    }

    private static List<String> texts(List<PlayItem> items) {
        return items.stream().map(PlayItem::text).toList();
    }

    private static List<JsonNode> list(JsonNode array) {
        List<JsonNode> out = new ArrayList<>();
        array.forEach(out::add);
        return out;
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }
}
