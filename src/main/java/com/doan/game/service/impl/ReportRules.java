package com.doan.game.service.impl;

import com.doan.game.DTO.response.GameRunResponse.Picture;
import com.doan.game.service.impl.GamePlayer.Evidence;
import com.doan.game.service.impl.GamePlayer.Measure;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Luật kết luận của báo cáo game 14 ngày (hợp đồng báo cáo 30/12, mục 3 và 4). Hàm thuần, không đụng DB, không gọi AI.
 * Bản mẫu là {@code report.js}; {@code ReportRulesGoldenTest} bắt mọi chỗ lệch.
 */
final class ReportRules {

    static final String TRAITS = "TRAITS";
    static final String STRENGTHS = "STRENGTHS";
    static final String WATCH = "WATCH";
    static final String DEPENDS = "DEPENDS";
    static final String UNSURE = "UNSURE";
    static final List<String> SECTIONS = List.of(TRAITS, STRENGTHS, WATCH, DEPENDS, UNSURE);
    static final int CLASS_MIN = 5;
    private static final int SHIFT_MIN = 3;
    private static final String SHOWS = "SHOWS";
    private static final String EXTRA = "EXTRA";

    private ReportRules() {
    }

    /** Một lần chọn làm bằng chứng. {@code skipped}: FORCED (thiếu xu) hoặc FAST (bấm quá nhanh) thì không tính vào kết luận. */
    record Card(int step, int day, String period, String question, String chosen, List<String> others, List<String> notEnoughCoins,
                int coinsBefore, int coinsAfter, String extent, String skipped, Picture picture, List<String> story,
                List<String> after, Measure measure) {
    }

    record Item(String measure, String section, String verdict, String label, String ask, String reading, String reason,
                List<Integer> cards) {
    }

    /** {@code ask} là câu mẹ hỏi về tấm hình bé chọn tối ngày 14. */
    record Remembered(int card, String again, String ask) {
    }

    /** Kết quả chụp một lần lúc bé chơi xong, lưu ở {@code learner_report.facts}. Không có tên bé hay tên món mục tiêu. */
    record Facts(List<Item> items, List<Card> cards, Remembered remembered) {
    }

    record Overall(String text, List<Integer> cards) {
    }

    record MeasureCount(String measure, String label, boolean trait, boolean style, int both, int mixed, int neither, int unsure) {
    }

    /** Một trong hai cảnh của cùng thước đo; {@code showsText} / {@code notText} null khi không em nào chọn phía đó. */
    record Side(int day, String question, Picture picture, int shows, String showsText, String notText) {
    }

    record Shift(String measure, String label, String ask, int total, Side first, Side second) {
        int moved() {
            return Math.abs(first.shows - second.shows);
        }
    }

    record ClassFacts(int finished, List<MeasureCount> measures, List<Shift> shifts) {
    }

    // ------------------------------------------------------------------ một em

    static Facts build(List<Evidence> evidence, JsonNode rules, Function<String, String> recallAsk) {
        int fastMs = rules.path("report").path("fastMs").asInt();
        List<Card> all = evidence.stream().map(e -> card(e, evidence, fastMs)).toList();
        List<Item> items = new ArrayList<>();
        Map<String, Integer> rank = new HashMap<>();
        for (JsonNode m : rules.path("measures")) {
            String key = m.path("key").asText();
            Evidence deep = null;
            for (int i = 0; i < all.size() && deep == null; i++) {
                if (evidence.get(i).deep() && measures(all.get(i), key) && all.get(i).skipped == null) deep = evidence.get(i);
            }
            rank.put(key, deep != null ? deep.day() : 100 + items.size());
            items.add(item(m, key, all, evidence, deep));
        }
        items.sort(Comparator.<Item>comparingInt(i -> SECTIONS.indexOf(i.section))
                .thenComparingInt(i -> TRAITS.equals(i.section) ? rank.get(i.measure) : 0));

        Remembered remembered = remembered(evidence, recallAsk);
        Set<Integer> keep = new HashSet<>();
        items.forEach(i -> keep.addAll(i.cards));
        if (remembered != null) keep.add(remembered.card);
        return new Facts(items, all.stream().filter(c -> keep.contains(c.step)).toList(), remembered);
    }

    private static Item item(JsonNode m, String key, List<Card> all, List<Evidence> evidence, Evidence deep) {
        boolean trait = m.path("trait").asBoolean();
        boolean style = m.path("style").asBoolean();
        List<Card> own = all.stream().filter(c -> measures(c, key)).toList();
        List<Card> main = own.stream().filter(c -> !extra(c) && c.skipped == null).toList();
        long shows = main.stream().filter(ReportRules::shows).count();
        String verdict = main.size() < 2 ? UNSURE : shows == 1 ? "MIXED" : shows > 0 ? "BOTH" : "NEITHER";
        // Lần đo thêm trái chiều thì không còn là "lần nào cũng vậy". Nét 2/2 thì câu đọc của cảnh hỏi sâu lo việc này;
        // nét 0/2 mà cảnh hỏi sâu lại nghiêng thì không được khen là "không có nét đó".
        if ((!trait || "NEITHER".equals(verdict)) && List.of("BOTH", "NEITHER").contains(verdict)
                && own.stream().anyMatch(c -> extra(c) && c.skipped == null && shows(c) != shows(main.get(0)))) {
            verdict = "MIXED";
        }
        // Cảnh hỏi sâu bác luôn nét này ("Thích thì mua, không hẳn vì bạn").
        boolean refuted = trait && "BOTH".equals(verdict) && deep != null && Boolean.TRUE.equals(deep.refutes());
        if (refuted) verdict = "MIXED";
        // style: hai chiều đều là nét, không khen không chê.
        String section = switch (verdict) {
            case "MIXED" -> DEPENDS;
            case "BOTH" -> trait || style ? TRAITS : STRENGTHS;
            case "NEITHER" -> style ? TRAITS : trait ? STRENGTHS : WATCH;
            default -> UNSURE;
        };
        String label = STRENGTHS.equals(section) || style && "BOTH".equals(verdict) ? "strong"
                : WATCH.equals(section) || style && "NEITHER".equals(verdict) ? "watch" : "label";
        List<Integer> missed = evidence.stream().filter(e -> key.equals(e.notScored())).map(Evidence::step).toList();
        boolean unsure = UNSURE.equals(verdict);
        String reason = !unsure ? null : own.stream().filter(c -> c.skipped != null && !extra(c)).map(Card::skipped).findFirst()
                .orElse(missed.isEmpty() ? "NOT_MET" : "NOT_SCORED");
        List<Integer> cards = Stream.concat(own.stream().map(Card::step), unsure ? missed.stream() : Stream.empty()).sorted().toList();
        return new Item(key, section, verdict, m.path(label).asText(), m.path("ask").asText(),
                (TRAITS.equals(section) || refuted) && deep != null ? deep.reading() : null, reason, cards);
    }

    private static Card card(Evidence e, List<Evidence> evidence, int fastMs) {
        String skipped = e.measure() == null ? null : e.measure().forced() ? "FORCED"
                : e.thinkMs() != null && e.thinkMs() >= 0 && e.thinkMs() < fastMs ? "FAST" : null;
        List<String> others = e.options() == null ? List.of()
                : e.options().stream().filter(o -> !o.id().equals(e.optionId())).map(GamePlayer.OptionText::text).toList();
        return new Card(e.step(), e.day(), e.period(), e.question(), e.chosen(), others, e.notEnoughCoins(), e.coinsBefore(),
                e.coinsAfter(), extent(e, evidence), skipped, e.picture(), e.story(), e.after(), e.measure());
    }

    /** Mức độ, chỉ để kể ra, không dùng xếp mục: góp mấy ván, thua rồi có góp tiếp không; hoặc góp bao nhiêu trên số xu đang có. */
    private static String extent(Evidence e, List<Evidence> evidence) {
        if (e.measure() == null) return null;
        if (e.series() != null) {
            List<Integer> net = evidence.stream().filter(x -> e.series().equals(x.series()) && x.paid() > 0)
                    .map(x -> x.coinsAfter() - x.coinsBefore()).toList();
            if (net.isEmpty()) return null;
            int sum = net.stream().mapToInt(Integer::intValue).sum();
            boolean again = net.subList(0, net.size() - 1).stream().anyMatch(n -> n < 0);
            return "góp " + net.size() + " ván" + (again ? ", thua rồi vẫn góp tiếp" : "") + ", "
                    + (sum > 0 ? "lời " + sum + " xu" : sum < 0 ? "lỗ " + -sum + " xu" : "không lời không lỗ");
        }
        return e.amountChosen() ? "góp " + e.paid() + " trong " + e.coinsBefore() + " xu đang có" : null;
    }

    private static Remembered remembered(List<Evidence> evidence, Function<String, String> recallAsk) {
        for (int i = 0; i < evidence.size(); i++) {
            if (!"RECALL".equals(evidence.get(i).kind())) continue;
            String scene = evidence.get(i).optionId();
            String again = i + 1 < evidence.size() ? evidence.get(i + 1).optionId() : null;
            return evidence.stream().filter(e -> e.sceneId().equals(scene)).findFirst()
                    .map(e -> new Remembered(e.step(), again, recallAsk.apply(scene))).orElse(null);
        }
        return null;
    }

    /** Câu chung theo luật: hiện ngay khi chơi xong, và hiện mãi nếu không viết được lời. Chỉ ghép tên mục và câu soạn sẵn. */
    static Overall ruleOverall(Facts f, String you) {
        List<Item> traits = of(f, TRAITS);
        List<Item> strengths = of(f, STRENGTHS);
        List<Item> watch = of(f, WATCH);
        List<Item> depends = of(f, DEPENDS);
        List<String> parts = new ArrayList<>();
        if (!traits.isEmpty()) {
            Item t = traits.get(0);
            parts.add(t.reading != null ? t.reading + "."
                    : "Hai lần gặp chuyện giống nhau, " + you + " đều nghiêng về một kiểu: " + low(t.label) + ".");
        }
        if (!strengths.isEmpty()) parts.add("Điểm mạnh: " + labels(strengths, 3) + ".");
        if (!watch.isEmpty()) parts.add("Nên để ý thêm: " + labels(watch, 2) + ".");
        boolean clear = !parts.isEmpty();
        if (!clear) {
            parts.add(depends.isEmpty() ? "Lượt chơi này chưa đủ dữ liệu để kết luận."
                    : up(you) + " chọn khác nhau tuỳ hoàn cảnh, chưa có nét nào nổi hẳn.");
        }
        Set<Integer> skipped = f.cards.stream().filter(c -> c.skipped != null).map(Card::step).collect(Collectors.toSet());
        List<Integer> cards = (clear ? Stream.of(traits, watch, strengths).flatMap(l -> l.stream().limit(1)) : depends.stream())
                .limit(2).flatMap(i -> i.cards.stream().filter(s -> !skipped.contains(s)).limit(2)).toList();
        return new Overall(String.join(" ", parts), cards);
    }

    /** Câu chung phải nối ít nhất hai thước đủ dữ liệu; không có thì khỏi nhờ viết lời, bản theo luật là bản cuối. */
    static boolean worthWriting(Facts f) {
        return f.items.stream().filter(i -> !UNSURE.equals(i.section)).count() >= 2;
    }

    // ------------------------------------------------------------------ cả lớp: chỉ cộng báo cáo từng em

    static ClassFacts buildClass(List<Facts> reports, JsonNode rules) {
        if (reports.size() < CLASS_MIN) return new ClassFacts(reports.size(), List.of(), List.of());
        List<MeasureCount> measures = new ArrayList<>();
        List<Shift> shifts = new ArrayList<>();
        for (JsonNode m : rules.path("measures")) {
            String key = m.path("key").asText();
            boolean style = m.path("style").asBoolean();
            Map<String, Long> n = reports.stream().flatMap(r -> r.items.stream()).filter(i -> i.measure.equals(key))
                    .collect(Collectors.groupingBy(Item::verdict, Collectors.counting()));
            measures.add(new MeasureCount(key, m.path(style ? "strong" : "label").asText(), m.path("trait").asBoolean(), style,
                    count(n, "BOTH"), count(n, "MIXED"), count(n, "NEITHER"), count(n, UNSURE)));
            // Chỉ so các em có đủ hai lần, nên hai tỉ lệ cùng một nhóm em.
            List<Card> first = new ArrayList<>();
            List<Card> second = new ArrayList<>();
            for (Facts r : reports) {
                Card a = occurrence(r, key, 1);
                Card b = occurrence(r, key, 2);
                if (a == null || b == null) continue;
                first.add(a);
                second.add(b);
            }
            if (first.size() < CLASS_MIN) continue;
            Shift s = new Shift(key, m.path("label").asText(), m.path("ask").asText().replace("{you}", "em"), first.size(),
                    side(first), side(second));
            if (s.moved() >= SHIFT_MIN && (double) s.moved() / s.total >= 0.2) shifts.add(s);
        }
        shifts.sort(Comparator.comparingDouble((Shift s) -> (double) s.moved() / s.total).reversed());
        return new ClassFacts(reports.size(), measures, shifts.stream().limit(3).toList());
    }

    private static Card occurrence(Facts r, String key, int n) {
        return r.cards.stream().filter(c -> measures(c, key) && c.measure.occurrence().isInt() && c.measure.occurrence().asInt() == n
                && c.skipped == null).findFirst().orElse(null);
    }

    /** Câu hỏi và chữ trên nút giống nhau ở mọi nhánh, nên lớp dùng hai thứ này, không dùng context / fact. */
    private static Side side(List<Card> cards) {
        Card any = cards.get(0);
        List<Card> shows = cards.stream().filter(ReportRules::shows).toList();
        return new Side(any.day, any.question, any.picture, shows.size(), most(shows),
                most(cards.stream().filter(c -> !shows(c)).toList()));
    }

    private static String most(List<Card> cards) {
        Map<String, Long> n = cards.stream().collect(Collectors.groupingBy(Card::chosen, Collectors.counting()));
        return n.keySet().stream().min(Comparator.<String>comparingLong(k -> -n.get(k)).thenComparing(Comparator.naturalOrder()))
                .orElse(null);
    }

    /** Câu chung của lớp khi chưa có lời viết. Không ghi số vì số đổi mỗi khi có thêm em chơi xong. */
    static String ruleClassOverall(ClassFacts c) {
        if (!c.shifts.isEmpty()) {
            return "Chỗ lớp đổi ý nhiều nhất: " + c.shifts.stream().map(s -> s.label.toLowerCase(Locale.ROOT)).collect(Collectors.joining(", "))
                    + ". Cùng một chuyện, đổi hoàn cảnh là nhiều em chọn khác.";
        }
        MeasureCount top = c.measures.stream().reduce((a, b) -> b.both > a.both ? b : a).orElseThrow();
        return top.both >= SHIFT_MIN ? "Điều thấy ở nhiều em nhất trong cả hai lần: " + top.label.toLowerCase(Locale.ROOT) + "."
                : "Mỗi em chọn một kiểu, lớp chưa có điểm chung nào rõ.";
    }

    // ------------------------------------------------------------------ phụ trợ

    private static boolean measures(Card c, String key) {
        return c.measure != null && key.equals(c.measure.key());
    }

    private static boolean extra(Card c) {
        return EXTRA.equals(c.measure.occurrence().asText());
    }

    private static boolean shows(Card c) {
        return SHOWS.equals(c.measure.signal());
    }

    private static List<Item> of(Facts f, String section) {
        return f.items.stream().filter(i -> section.equals(i.section)).toList();
    }

    private static int count(Map<String, Long> n, String verdict) {
        return Objects.requireNonNullElse(n.get(verdict), 0L).intValue();
    }

    private static String labels(List<Item> items, int max) {
        return items.stream().limit(max).map(i -> low(i.label)).collect(Collectors.joining(", "));
    }

    private static String low(String s) {
        return s.substring(0, 1).toLowerCase(Locale.ROOT) + s.substring(1);
    }

    static String up(String s) {
        return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }
}
