package com.utopia;

import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access map traversal records. */
@RequiredArgsConstructor
@Service
public class TraversalService {
    private final JdbcClient jdbc;

    public Traversal getUserSeen(long userId, int startX, int startY, int width, int height) {
        Traversal traversal = new Traversal(startX, startY, width, height);
        jdbc.sql("SELECT x, y, has_seen FROM traversals WHERE user_id = ? AND x >= ? AND y >= ? AND x < ? AND y < ?")
            .param(userId).param(startX).param(startY).param(startX + width).param(startY + height)
            .query((rs, rowNum) -> {
                if (rs.getBoolean("has_seen")) {
                    int x = rs.getInt("x");
                    int y = rs.getInt("y");
                    Assert.assertTrue(x >= startX && x < startX + width);
                    Assert.assertTrue(y >= startY && y < startY + height);
                    traversal.hasSeen[y - startY][x - startX] = 1;
                }
                return 0;
            }).list();
        return traversal;
    }

    public static Integer[][] calculateSeen(int startX, int startY, int width, int height,
                                            int avatarX, int avatarY) {
        List<Integer[]> seen = new ArrayList<>();
        final int RADIUS = 6;
        for (int x = avatarX - RADIUS; x <= avatarX + RADIUS; x++) {
            for (int y = avatarY - RADIUS; y <= avatarY + RADIUS; y++) {
                if (x >= startX && y >= startY && x < width && y < height
                    && Math.hypot(avatarX - x, avatarY - y) < RADIUS) {
                    seen.add(new Integer[]{x, y});
                }
            }
        }
        return seen.toArray(new Integer[0][2]);
    }

    @Transactional
    public void updateUserSeen(long userId, Integer[][] coordinates) {
        for (Integer[] coordinate : coordinates) {
            int updated = jdbc.sql("UPDATE traversals SET has_seen = true WHERE user_id = ? AND x = ? AND y = ?")
                .param(userId).param(coordinate[0]).param(coordinate[1]).update();
            if (updated == 0) {
                jdbc.sql("INSERT INTO traversals (user_id, x, y, has_seen, has_visited) VALUES (?, ?, ?, true, false)")
                    .param(userId).param(coordinate[0]).param(coordinate[1]).update();
            }
        }
    }
}
