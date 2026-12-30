package com.doan.game.service.impl;

import com.doan.game.DTO.request.GamePreviewRequest;
import com.doan.game.DTO.response.GamePreviewResponse;
import com.doan.game.DTO.response.GameRunResponse.PlayItem;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.service.impl.GamePlayer.Choice;
import com.doan.game.service.impl.GamePlayer.Content;
import com.doan.game.service.impl.GamePlayer.Snapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/** Chơi thử nội dung chưa phát hành: người soạn bấm ở Studio, và máy bấm bừa trước khi phát hành. Không đụng DB. */
final class GameTrial {

    static final int MACHINE_RUNS = 2_000;

    private GameTrial() {
    }

    /** Bấm lại các nút đã chọn, rồi (nếu có {@code autoTo}) tự bấm nút đầu tiên cho tới khi gặp cảnh đó. */
    static GamePreviewResponse preview(Content content, GamePreviewRequest req, String goalName) {
        List<GamePreviewRequest.Pick> picks = req.choices();
        List<Choice> done = new ArrayList<>();
        Snapshot at = GamePlayer.autoplay(content, done, here -> {
            if (here.step() == picks.size()) return null;
            GamePreviewRequest.Pick p = picks.get(here.step());
            if (!here.question().sceneId().equals(p.sceneId())) throw new AppException(ErrorCode.PLAY_OUT_OF_SYNC);
            if (here.question().options().stream().noneMatch(o -> o.id().equals(p.optionId()))) {
                throw new AppException(ErrorCode.PLAY_OPTION_UNAVAILABLE);
            }
            return p.optionId();
        });
        if (done.size() < picks.size()) throw new AppException(ErrorCode.PLAY_OUT_OF_SYNC); // game ngắn lại, còn nút thừa
        if (req.autoTo() == null) return new GamePreviewResponse(at.toResponse(goalName), null, null);

        List<Choice> further = new ArrayList<>(done);
        Snapshot end = GamePlayer.autoplay(content, further, here ->
                meets(here, req.autoTo()) || here.question().options().isEmpty() ? null : here.question().options().get(0).id());
        boolean reached = meets(end, req.autoTo());
        return new GamePreviewResponse((reached ? end : at).toResponse(goalName), reached,
                (reached ? further : done).stream().map(c -> new GamePreviewRequest.Pick(c.sceneId(), c.optionId())).toList());
    }

    /** Cảnh chỉ có lời thì nằm trong đoạn phát, không phải ở câu hỏi. */
    private static boolean meets(Snapshot at, String sceneId) {
        return at.question() != null && at.question().sceneId().equals(sceneId)
                || at.play().stream().anyMatch(p -> sceneId.equals(p.sceneId()));
    }

    /** Lỗi đầu tiên máy gặp khi bấm bừa {@link #MACHINE_RUNS} lượt, null khi lượt nào cũng ổn. Hạt giống cố định nên chạy lại ra y hệt. */
    static String machineProblem(Content content) {
        return IntStream.range(0, MACHINE_RUNS).parallel().mapToObj(i -> {
            String problem = playOnce(content, new Random(i));
            return problem == null ? null : "chơi máy lượt " + i + ": " + problem;
        }).filter(p -> p != null).findFirst().orElse(null);
    }

    private static String playOnce(Content content, Random random) {
        String[] problem = new String[1];
        Snapshot end = GamePlayer.autoplay(content, new ArrayList<>(), here -> {
            problem[0] = coinProblem(here);
            if (problem[0] == null && here.question().options().isEmpty()) problem[0] = "không bấm được nút nào ở " + here.question().sceneId();
            return problem[0] != null ? null : here.question().options().get(random.nextInt(here.question().options().size())).id();
        });
        if (problem[0] != null) return problem[0];
        String last = coinProblem(end);
        if (last != null) return last;
        return end.promises().isEmpty() ? null : "hết ngày 14 còn khoản treo \"" + end.promises().get(0).label() + "\"";
    }

    private static String coinProblem(Snapshot at) {
        String where = "ngày " + at.day() + (at.question() == null ? "" : ", trước " + at.question().sceneId());
        if (at.coins() < 0) return where + " xu âm (" + at.coins() + ")";
        int sum = at.coinsBefore() + at.play().stream().filter(p -> p.amount() != null).mapToInt(PlayItem::amount).sum();
        return sum == at.coins() ? null : where + " xu lệch sổ (" + sum + " khác " + at.coins() + ")";
    }
}
