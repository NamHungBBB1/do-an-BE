package com.doan.game.service.impl;

import com.doan.game.service.impl.ReportRules.Card;
import com.doan.game.service.impl.ReportRules.ClassFacts;
import com.doan.game.service.impl.ReportRules.Facts;
import com.doan.game.service.impl.ReportRules.Item;
import com.doan.game.service.impl.ReportRules.Side;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Lời của báo cáo (hợp đồng báo cáo 30/12, mục 5): gói gửi AI, lời dặn, khuôn trả về và bộ kiểm trước khi lưu. Hàm thuần.
 * AI chỉ viết lời cho các mục {@link ReportRules} đã xếp; câu chung hỏng thì cả bài phải viết lại, mục nào hỏng thì bỏ mục đó.
 */
final class ReportAiOutput {

    static final String PROMPT_VERSION = "days-1";
    static final int MAX_OVERALL = 45;
    static final int MAX_TITLE = 14;
    static final int MAX_TEXT = 60;
    static final int MAX_CLASS = 60;

    static final List<String> FORBIDDEN = List.of(
            "kém", "lười", "lười biếng", "dốt", "ngu", "ngốc", "chậm hiểu", "hư hỏng", "bất cẩn", "cẩu thả",
            "vô trách nhiệm", "tiêu hoang", "hoang phí", "phung phí", "keo kiệt", "bủn xỉn", "tham lam",
            "ham chơi", "nghèo", "nhà nghèo", "khó khăn về tiền",
            "cổ phiếu", "chứng khoán", "trái phiếu", "tiền ảo", "tiền điện tử", "bitcoin", "crypto", "thẻ tín dụng",
            "vay tiêu dùng", "vay nóng", "quỹ đầu tư");
    /** Nhãn về con người thêm cho game 14 ngày. */
    private static final List<String> LABELS = List.of(
            "tham", "ham tiền", "hám tiền", "thực dụng", "ỷ lại", "nhút nhát", "con hư", "em hư", "ăn gian", "lừa bạn", "xấu tính",
            "tệ với", "tâm lý", "đua đòi", "ích kỷ", "ích kỉ", "hà tiện", "ki bo", "gian dối", "nói dối", "dối", "thiếu trung thực",
            "không trung thực", "ăn cắp", "nên phạt", "phạt");
    /** Bài của lớp nói về cả lớp nên được dùng các từ này. */
    private static final List<String> CLASS_OK = List.of("trong lớp", "cùng lớp", "trung bình", "hầu hết", "đa số");
    /** So với bé khác, đoán tương lai. */
    private static final List<String> COMPARE = List.of(
            "so với các bạn", "so với bạn", "so với trẻ", "mai này", "đứa trẻ khác", "những đứa trẻ", "trẻ khác", "hơn bạn",
            "hơn các bạn", "thua các bạn", "bé khác", "lớn lên", "trưởng thành", "sau này", "tương lai", "nguy cơ", "dấu hiệu",
            "rối loạn", "nghiện", "bẩm sinh", "bản chất");
    private static final List<String> BANNED = Stream.of(FORBIDDEN, LABELS, CLASS_OK, COMPARE).flatMap(List::stream).toList();
    static final List<String> NUMBER_WORDS = List.of("mười", "mươi", "trăm", "nghìn", "ngàn", "triệu");
    private static final List<String> DIGITS = List.of("một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín");

    /** Cụm vô hại có chứa từ cấm: bỏ ra ở cả lời lẫn chuyện, nếu không "tham gia" trong chuyện sẽ mở đường cho "Con tham". */
    private static final Pattern SAFE = pattern("(?<!\\p{L})(tham (gia|quan|khảo)|kém vui|không (hề )?nói dối|hầu hết số|"
            + "(các|mấy) bạn trong lớp)(?!\\p{L})");
    private static final Pattern TOKEN = Pattern.compile("\\p{L}+|\\d+|[.,;:!?“”\"|]");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern RAW_CODE = Pattern.compile("[A-Z0-9]+_[A-Z0-9_]+|(?<!\\p{L})[A-Z]{4,}(?!\\p{L})");
    private static final Map<String, Pattern> WORDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final ObjectMapper JSON = new ObjectMapper();

    private ReportAiOutput() {
    }

    // ------------------------------------------------------------------ gói gửi đi

    /**
     * Gói một em: chỉ các mục đủ dữ liệu và các lần chọn được tính. Không có tên bé, mã slot, tên nhóm, món mục tiêu hay ý nghĩ viết
     * sẵn dưới nút. Bộ kiểm cũng chỉ dựa vào gói này: thứ không gửi thì lời không được dẫn.
     */
    static ObjectNode learnerPackage(Facts f, String you) {
        ObjectNode pkg = JSON.createObjectNode().put("kind", AiJobQueue.LEARNER_REPORT).put("you", you);
        Map<Integer, Card> byStep = new HashMap<>();
        f.cards().stream().filter(c -> c.measure() != null && c.skipped() == null).forEach(c -> byStep.put(c.step(), c));
        ArrayNode items = pkg.putArray("items");
        Set<Integer> used = new LinkedHashSet<>();
        for (Item i : f.items()) {
            if (ReportRules.UNSURE.equals(i.section())) continue;
            ObjectNode o = items.addObject().put("measure", i.measure()).put("section", i.section()).put("label", i.label());
            if (i.reading() != null) o.put("reading", i.reading());
            ArrayNode cards = o.putArray("cards");
            i.cards().stream().filter(byStep::containsKey).forEach(s -> {
                cards.add(s);
                used.add(s);
            });
        }
        ArrayNode cards = pkg.putArray("cards");
        used.stream().sorted().map(byStep::get).forEach(c -> {
            ObjectNode o = cards.addObject().put("id", c.step()).put("measure", c.measure().key()).put("day", c.day())
                    .put("when", c.measure().context()).put("did", c.measure().fact()).put("extent", c.extent())
                    .put("coinsBefore", c.coinsBefore()).put("coinsAfter", c.coinsAfter());
            o.set("story", JSON.valueToTree(c.story()));
            o.set("after", JSON.valueToTree(c.after()));
        });
        return pkg;
    }

    /** Gói lớp: chỉ số đã cộng, không có dòng nào của từng em. */
    static ObjectNode classPackage(ClassFacts c) {
        ObjectNode pkg = JSON.createObjectNode().put("kind", AiJobQueue.CLASS_REPORT).put("finished", c.finished());
        pkg.set("measures", JSON.valueToTree(c.measures()));
        ArrayNode shifts = pkg.putArray("shifts");
        c.shifts().forEach(s -> {
            ObjectNode o = shifts.addObject().put("measure", s.measure()).put("label", s.label()).put("total", s.total());
            o.set("first", side(s.first(), s.total()));
            o.set("second", side(s.second(), s.total()));
        });
        return pkg;
    }

    private static ObjectNode side(Side s, int total) {
        ObjectNode o = JSON.createObjectNode().put("day", s.day()).put("question", s.question());
        ArrayNode picks = o.putArray("picks");
        picks.addObject().put("text", s.showsText()).put("count", s.shows());
        picks.addObject().put("text", s.notText()).put("count", total - s.shows());
        return o;
    }

    // ------------------------------------------------------------------ lời dặn, khuôn trả về

    static boolean isClass(JsonNode pkg) {
        return AiJobQueue.CLASS_REPORT.equals(pkg.path("kind").asText());
    }

    static String systemPrompt(JsonNode pkg) {
        return isClass(pkg) ? """
                Bạn viết 1–2 câu tiếng Việt cho giáo viên đọc về cách cả lớp chọn trong một game kể chuyện về tiền, dài 14 ngày. \
                Mỗi điều được hỏi hai lần ở hai hoàn cảnh khác nhau. Dữ liệu duy nhất được dùng là gói JSON ở tin nhắn người dùng: \
                measures đếm số em (both: cả hai lần đều vậy, mixed: hai lần chọn khác nhau, neither: không lần nào, unsure: chưa \
                đủ để biết), shifts là những chỗ lớp đổi ý nhiều nhất giữa hai hoàn cảnh.
                Trả về JSON {"text": "...", "measures": ["MÃ", "MÃ"]}. text tối đa %d chữ, nối ít nhất hai điều; measures là mã của \
                những điều đã nhắc tới.
                Luật bắt buộc:
                1. Không ghi con số nào, kể cả số viết bằng chữ. Nói "nhiều em", "phần lớn lớp".
                2. Gọi học sinh là "em". Không viết mã trong text.
                3. Không dán nhãn con người (tham, kém, keo kiệt, nói dối…), không so với lớp khác, không đoán tương lai.
                4. Chỉ nói điều số liệu cho thấy, không đoán vì sao các em chọn vậy.""".formatted(MAX_CLASS) : """
                Bạn viết lời cho báo cáo về một bé vừa chơi xong một game kể chuyện về tiền, dài 14 ngày. Hệ thống đã xếp sẵn các mục; \
                bạn chỉ viết lời, không đổi mục. Dữ liệu duy nhất được dùng là gói JSON ở tin nhắn người dùng: items là các mục \
                (TRAITS nét thấy cả hai lần, STRENGTHS điểm mạnh, WATCH nên để ý thêm, DEPENDS hai lần chọn khác nhau tuỳ hoàn cảnh), \
                cards là các lần bé chọn: when là hoàn cảnh, did là việc bé làm, story và after là chuyện trước và sau lúc chọn.
                Gọi bé đúng bằng chữ ở trường "you" của gói ("con" hoặc "em"). Viết tiếng Việt đời thường, câu ngắn, cụ thể.
                Trả về JSON:
                - overall: {text, cards}. 1–3 câu, tối đa %d chữ, chỉ nói điều có ít nhất hai lần chọn làm chứng. cards là id của 2 \
                đến 5 lần chọn làm chứng, thuộc ít nhất hai mục khác nhau.
                - items: mỗi mục trong gói tối đa một phần tử {measure, title, text, cards}. title tối đa %d chữ, nói đúng ý của mục \
                đó; text tối đa %d chữ, kể hoàn cảnh nào thì bé làm gì; cards chỉ lấy id trong cards của chính mục đó.
                Luật bắt buộc:
                1. Con số phải có trong các lần chọn được dẫn, kể cả số xu trước và sau. Đếm số lần thì viết bằng chữ.
                2. Không dán nhãn con người (tham, kém, keo kiệt, nói dối…), không so với bé khác, không đoán tương lai.
                3. Không đoán bé nghĩ gì hay sợ gì; chỉ kể hoàn cảnh và việc bé làm.
                4. Không viết ngược với mục: mục là "Sĩ diện" thì không viết bé không sĩ diện.
                5. Không viết mã trong text và title. Không nói về điểm số, xếp hạng hay đúng sai.""".formatted(MAX_OVERALL, MAX_TITLE, MAX_TEXT);
    }

    static String batchSystemPrompt(JsonNode pkg) {
        return systemPrompt(pkg) + """

                Tin nhắn người dùng có NHIỀU gói trong packages, mỗi gói một id và không liên quan nhau. Viết riêng từng gói, chỉ dùng dữ \
                liệu của đúng gói đó. Trả về JSON {"reports": [...]}, mỗi phần tử có đủ các trường ở trên và thêm "id" chép nguyên id của gói.""";
    }

    static JsonNode responseSchema(JsonNode pkg) {
        String cards = "\"cards\":{\"type\":\"ARRAY\",\"items\":{\"type\":\"INTEGER\"}}";
        return read(isClass(pkg)
                ? "{\"type\":\"OBJECT\",\"required\":[\"text\",\"measures\"],\"properties\":{\"text\":{\"type\":\"STRING\"},"
                + "\"measures\":{\"type\":\"ARRAY\",\"items\":{\"type\":\"STRING\"}}}}"
                : "{\"type\":\"OBJECT\",\"required\":[\"overall\",\"items\"],\"properties\":{\"overall\":{\"type\":\"OBJECT\","
                + "\"required\":[\"text\",\"cards\"],\"properties\":{\"text\":{\"type\":\"STRING\"}," + cards + "}},"
                + "\"items\":{\"type\":\"ARRAY\",\"items\":{\"type\":\"OBJECT\",\"required\":[\"measure\",\"title\",\"text\",\"cards\"],"
                + "\"properties\":{\"measure\":{\"type\":\"STRING\"},\"title\":{\"type\":\"STRING\"},\"text\":{\"type\":\"STRING\"},"
                + cards + "}}}}}");
    }

    static JsonNode batchResponseSchema(JsonNode pkg) {
        ObjectNode one = (ObjectNode) responseSchema(pkg);
        ((ArrayNode) one.path("required")).insert(0, "id");
        ((ObjectNode) one.path("properties")).putObject("id").put("type", "STRING");
        ObjectNode out = JSON.createObjectNode().put("type", "OBJECT");
        out.putArray("required").add("reports");
        out.putObject("properties").putObject("reports").put("type", "ARRAY").set("items", one);
        return out;
    }

    // ------------------------------------------------------------------ kiểm lời trước khi lưu

    /** {@code words}: phần được giữ, null khi cả bài phải viết lại; {@code errors}: lý do, lỗi của câu chung đứng đầu. */
    record Checked(ObjectNode words, List<String> errors) {
    }

    /** Kiểm lời thô của AI theo đúng loại gói. */
    static Checked check(JsonNode pkg, String raw) {
        JsonNode words;
        try {
            words = JSON.readTree(raw == null ? "" : raw);
        } catch (JsonProcessingException e) {
            return new Checked(null, List.of("SHAPE"));
        }
        if (!isClass(pkg)) return checkWords(pkg, words);
        String error = checkClassWords(pkg, words);
        if (error != null) return new Checked(null, List.of(error));
        ObjectNode kept = JSON.createObjectNode().put("text", words.path("text").asText());
        kept.set("measures", words.path("measures"));
        return new Checked(kept, List.of());
    }

    /**
     * Máy không bắt được lời nói ngược mục ("Con không hề sĩ diện" ở mục Sĩ diện), nên API luôn trả {@code label} cạnh
     * {@code title}.
     */
    static Checked checkWords(JsonNode pkg, JsonNode words) {
        Map<Integer, JsonNode> cards = new HashMap<>();
        pkg.path("cards").forEach(c -> cards.put(c.path("id").asInt(), c));
        Map<String, Set<Integer>> allowed = new HashMap<>();
        pkg.path("items").forEach(i -> allowed.put(i.path("measure").asText(), steps(i.path("cards"))));

        List<String> errors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        ArrayNode items = JSON.createArrayNode();
        for (JsonNode w : words.path("items")) {
            String measure = w.path("measure").asText();
            Set<Integer> cited = steps(w.path("cards"));
            String e = !allowed.containsKey(measure) || seen.contains(measure) ? "MEASURE"
                    : cited == null || cited.isEmpty() || !allowed.get(measure).containsAll(cited) ? "CARDS"
                    : badText(w.path("title"), MAX_TITLE, source(cited, cards), List.of());
            if (e == null) e = badText(w.path("text"), MAX_TEXT, source(cited, cards), List.of());
            if (e != null) {
                errors.add(measure + ": " + e);
                continue;
            }
            seen.add(measure);
            items.addObject().put("measure", measure).put("title", w.path("title").asText()).put("text", w.path("text").asText())
                    .set("cards", JSON.valueToTree(cited));
        }

        JsonNode o = words.path("overall");
        Set<Integer> cited = steps(o.path("cards"));
        String e = cited == null || cited.size() < 2 || cited.size() > 5 || !cards.keySet().containsAll(cited) ? "CARDS"
                : cited.stream().map(c -> cards.get(c).path("measure").asText()).distinct().count() < 2 ? "ONE_MEASURE"
                : badText(o.path("text"), MAX_OVERALL, source(cited, cards), List.of());
        if (e != null) {
            errors.add(0, "overall: " + e);
            return new Checked(null, errors);
        }
        ObjectNode kept = JSON.createObjectNode();
        kept.putObject("overall").put("text", o.path("text").asText()).set("cards", JSON.valueToTree(cited));
        kept.set("items", items);
        return new Checked(kept, errors);
    }

    /** Số của lớp đổi mỗi khi có em chơi xong, nên lời của lớp không ghi số. Null là đạt. */
    static String checkClassWords(JsonNode pkg, JsonNode words) {
        if (!words.path("text").isTextual()) return "SHAPE";
        Set<String> known = new HashSet<>();
        pkg.path("measures").forEach(m -> known.add(m.path("measure").asText()));
        Set<String> cited = new HashSet<>();
        words.path("measures").forEach(m -> cited.add(m.asText()));
        if (!words.path("measures").isArray() || cited.size() < 2 || !known.containsAll(cited)) return "MEASURES";
        String text = nfc(words.path("text").asText());
        if (NUMBER.matcher(text).find() || DIGITS.stream().anyMatch(d -> has(text, d + " em"))) return "NUMBER";
        return badText(words.path("text"), MAX_CLASS, "", CLASS_OK);
    }

    /** {@code source}: chữ trong các lần chọn được dẫn; từ và số có sẵn trong đó thì được nhắc lại. Null là đạt. */
    private static String badText(JsonNode node, int maxWords, String source, List<String> allowed) {
        if (!node.isTextual() || node.asText().isBlank()) return "SHAPE";
        String text = SAFE.matcher(nfc(node.asText())).replaceAll(" … ");
        String from = SAFE.matcher(nfc(source)).replaceAll(" … ");
        if (text.strip().split("\\s+").length > maxWords || text.length() > maxWords * 8) return "TOO_LONG";
        if (RAW_CODE.matcher(text).find()) return "RAW_CODE";
        for (String w : BANNED) {
            if (!allowed.contains(w) && has(text, w) && !quoted(text, from, w)) return "BANNED: " + w;
        }
        Set<String> known = new HashSet<>(all(NUMBER, from));
        for (String n : all(NUMBER, text)) if (!known.contains(n)) return "NUMBER: " + n;
        for (String w : NUMBER_WORDS) if (has(text, w) && !has(from, w)) return "NUMBER: " + w;
        for (int i = 0; i < DIGITS.size(); i++) {
            String xu = DIGITS.get(i) + " xu";
            if (has(text, xu) && !known.contains(String.valueOf(i + 1)) && !has(from, xu)) return "NUMBER: " + DIGITS.get(i);
        }
        return null;
    }

    /** Từ cấm chỉ được nhắc lại khi đi cùng một từ đứng cạnh, y như trong chuyện. */
    private static boolean quoted(String text, String from, String word) {
        List<String> a = all(TOKEN, text.toLowerCase(Locale.ROOT));
        String b = " " + String.join(" ", all(TOKEN, from.toLowerCase(Locale.ROOT))) + " ";
        int k = word.split(" ").length;
        for (int i = 0; i + k <= a.size(); i++) {
            if (!String.join(" ", a.subList(i, i + k)).equals(word)) continue;
            if (!inStory(a, i - 1, i + k, b) && !inStory(a, i, i + k + 1, b)) return false;
        }
        return true;
    }

    private static boolean inStory(List<String> tokens, int from, int to, String story) {
        return from >= 0 && to <= tokens.size()
                && tokens.subList(from, to).stream().allMatch(t -> Character.isLetterOrDigit(t.codePointAt(0)))
                && story.contains(" " + String.join(" ", tokens.subList(from, to)) + " ");
    }

    private static String source(Set<Integer> cited, Map<Integer, JsonNode> cards) {
        List<String> out = new ArrayList<>();
        for (Integer step : cited) {
            JsonNode c = cards.get(step);
            out.add(c.path("day").asText());
            for (String field : List.of("when", "did", "extent")) out.add(c.hasNonNull(field) ? c.path(field).asText() : "");
            c.path("story").forEach(s -> out.add(s.asText()));
            c.path("after").forEach(s -> out.add(s.asText()));
            int before = c.path("coinsBefore").asInt();
            int after = c.path("coinsAfter").asInt();
            Stream.of(before, after, Math.abs(after - before)).map(String::valueOf).forEach(out::add);
        }
        return String.join(" | ", out);
    }

    /** Null khi không phải mảng số nguyên. */
    private static Set<Integer> steps(JsonNode array) {
        if (!array.isArray()) return null;
        Set<Integer> out = new LinkedHashSet<>();
        for (JsonNode n : array) {
            if (!n.isInt()) return null;
            out.add(n.asInt());
        }
        return out;
    }

    private static boolean has(String text, String word) {
        return WORDS.computeIfAbsent(word, w -> pattern("(?<!\\p{L})" + Pattern.quote(w) + "(?!\\p{L})")).matcher(text).find();
    }

    private static List<String> all(Pattern p, String text) {
        return p.matcher(text).results().map(java.util.regex.MatchResult::group).toList();
    }

    private static Pattern pattern(String regex) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static String nfc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    private static JsonNode read(String json) {
        try {
            return JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
