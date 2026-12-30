package com.doan.game.DTO.response;

import java.util.List;

/**
 * Cảnh này dính tới cảnh nào, kể cả cảnh ở chương khác; mỗi danh sách theo thứ tự chơi, không có thì rỗng.
 * dependsOn: cảnh trước mà cảnh này hỏi lại (lựa chọn, khoản còn treo, tiền đánh dấu, nét đã lộ để mở
 * cảnh hỏi sâu). affects: chiều ngược lại. Rỗng vẫn có thể ảnh hưởng qua số xu hoặc bộ đếm.
 * measuredWith: cảnh khác cùng chấm một thước đo, báo cáo so chúng với nhau.
 */
public record SceneLinksResponse(List<SceneRef> dependsOn, List<SceneRef> affects, List<SceneRef> measuredWith) {

    public record SceneRef(String id, String chapter, int day, String title) {
    }
}
