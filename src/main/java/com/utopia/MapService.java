package com.utopia;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access the game map stored in the database. */
@RequiredArgsConstructor
@Service
public class MapService {
    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final TileService tileService;

    private int minX;
    private int minY;
    private int maxX;
    private int maxY;

    @PostConstruct
    public void load() {
        findMinMax();
    }

    private void findMinMax() {
        jdbc.sql("SELECT MIN(x), MAX(x), MIN(y), MAX(y) FROM game_map")
            .query((rs, rowNum) -> {
                minX = rs.getInt(1);
                maxX = rs.getInt(2);
                minY = rs.getInt(3);
                maxY = rs.getInt(4);
                return 0;
            }).single();
    }

    public int getStartX() { return minX; }
    public int getStartY() { return minY; }
    public int getWidth() { return maxX - minX + 1; }
    public int getHeight() { return maxY - minY + 1; }
    public Region getBounds() { return new Region(minX, minY, getWidth(), getHeight()); }

    public boolean isTraverseable(int x, int y) {
        return jdbc.sql("SELECT is_traverseable FROM game_map WHERE x = ? AND y = ?")
            .param(x).param(y).query(Boolean.class).optional().orElse(false);
    }

    /** Find a traversable road cell near the center, or fall back to any traversable cell. */
    public int[] findSpawnLocation() {
        int centerX = minX + getWidth() / 2;
        int centerY = minY + getHeight() / 2;
        int[] road = jdbc.sql("SELECT m.x, m.y FROM game_map m "
                + "JOIN tiles t ON t.id = m.base_tile_id "
                + "WHERE m.is_traverseable = TRUE AND LOWER(t.description) LIKE '%road%' "
                + "ORDER BY ABS(m.x - ?) + ABS(m.y - ?), m.y, m.x LIMIT 1")
            .param(centerX).param(centerY)
            .query((rs, rowNum) -> new int[]{rs.getInt("x"), rs.getInt("y")})
            .optional().orElse(null);
        if (road != null) return road;
        if (isTraverseable(centerX, centerY)) {
            return new int[]{centerX, centerY};
        }
        int[] fallback = jdbc.sql("SELECT x, y FROM game_map WHERE is_traverseable = TRUE "
                + "ORDER BY ABS(x - ?) + ABS(y - ?), y, x LIMIT 1")
            .param(centerX).param(centerY)
            .query((rs, rowNum) -> new int[]{rs.getInt("x"), rs.getInt("y")})
            .optional().orElse(null);
        if (fallback != null) return fallback;
        boolean empty = jdbc.sql("SELECT NOT EXISTS (SELECT 1 FROM game_map)")
            .query(Boolean.class).single();
        throw new IllegalStateException(empty ? "The game map is empty" :
            "The game map has no traversable spawn tile");
    }

    public Map getMap() {
        Map map = new Map(minX, minY, getWidth(), getHeight());
        jdbcTemplate.query("SELECT * FROM game_map ORDER BY y, x", (RowCallbackHandler) rs -> addCell(map, rs));
        return map;
    }

    public Map getMap(int startX, int startY, int width, int height) {
        startX = Math.max(startX, minX);
        startY = Math.max(startY, minY);
        width = Math.min(width, maxX - startX + 1);
        height = Math.min(height, maxY - startY + 1);
        Map map = new Map(startX, startY, width, height);
        jdbcTemplate.query("SELECT * FROM game_map WHERE x >= ? AND y >= ? AND x < ? AND y < ? ORDER BY y, x",
            (RowCallbackHandler) rs -> addCell(map, rs), startX, startY, startX + width, startY + height);
        return map;
    }

    private static void addCell(Map map, ResultSet rs) throws SQLException {
        int x = rs.getInt("x") - map.startX;
        int y = rs.getInt("y") - map.startY;
        List<Long> ids = new ArrayList<>();
        ids.add(rs.getLong("base_tile_id"));
        for (String column : new String[]{"overlay_tile1_id", "overlay_tile2_id",
                                   "overlay_tile3_id", "overlay_tile4_id"}) {
            long id = rs.getLong(column);
            if (!rs.wasNull()) ids.add(id);
        }
        map.tiles[y][x] = ids;
        if (rs.getBoolean("is_traverseable")) map.isTraverseable[y][x] = 1;
    }

    @Transactional
    public void setMap(InputMap map) {
        HashMap<Long, Boolean> traverseability = tileService.getTraverseability();
        HashMap<String, Long> codes = tileService.getCodeToIdMap();
        jdbcTemplate.batchUpdate(
            "INSERT INTO game_map (x, y, base_tile_id, overlay_tile1_id, overlay_tile2_id, overlay_tile3_id, "
                + "overlay_tile4_id, is_traverseable) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            new BatchPreparedStatementSetter() {
                @Override
                public int getBatchSize() { return map.width * map.height; }

                @Override
                public void setValues(java.sql.PreparedStatement ps, int index) throws SQLException {
                    int row = index / map.width;
                    int column = index % map.width;
                    List<Long> ids = tileStringsToIds(codes, map.tiles[row][column]);
                    ps.setInt(1, map.startX + column);
                    ps.setInt(2, map.startY + row);
                    ps.setLong(3, ids.get(0));
                    if (ids.size() > 5) throw new IllegalArgumentException("A map location supports at most four overlays");
                    for (int overlay = 1; overlay <= 4; overlay++) {
                        if (ids.size() > overlay) ps.setLong(3 + overlay, ids.get(overlay));
                        else ps.setNull(3 + overlay, Types.INTEGER);
                    }
                    ps.setBoolean(8, ids.stream().allMatch(id -> Boolean.TRUE.equals(traverseability.get(id))));
                }
            });
        findMinMax();
    }

    private static List<Long> tileStringsToIds(HashMap<String, Long> codes, List<String> tileStrings) {
        List<Long> ids = new ArrayList<>();
        for (String tileString : tileStrings) {
            try {
                ids.add(Long.parseLong(tileString));
            } catch (NumberFormatException exception) {
                Long id = codes.get(tileString);
                Assert.assertNotNull("Unknown tile code " + tileString + ".", id);
                ids.add(id);
            }
        }
        return ids;
    }
}
