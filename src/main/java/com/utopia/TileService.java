package com.utopia;

import java.util.HashMap;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access tile images and metadata. */
@RequiredArgsConstructor
@Service
public class TileService {
    private final JdbcClient jdbc;
    private final TileConnectorService tileConnectorService;

    public HashMap<String, Long> getCodeToIdMap() {
        HashMap<String, Long> map = new HashMap<>();
        jdbc.sql("SELECT id, code FROM tiles")
            .query((rs, rowNum) -> {
                map.put(rs.getString("code"), rs.getLong("id"));
                return 0;
            }).list();
        return map;
    }

    public Long getTileId(String code) {
        return jdbc.sql("SELECT id FROM tiles WHERE code = ? LIMIT 1")
            .param(code).query(Long.class).optional().orElse(null);
    }

    public HashMap<Long, Boolean> getTraverseability() {
        HashMap<Long, Boolean> map = new HashMap<>();
        jdbc.sql("SELECT id, is_traverseable FROM tiles")
            .query((rs, rowNum) -> {
                map.put(rs.getLong("id"), rs.getBoolean("is_traverseable"));
                return 0;
            }).list();
        return map;
    }

    @Transactional
    public void add(List<Tile> tiles) {
        HashMap<String, Long> connectors = tileConnectorService.getCodeToIdMap();
        for (Tile tile : tiles) {
            jdbc.sql("INSERT INTO tiles (tile_type, is_traverseable, north_connector_id, east_connector_id, "
                    + "south_connector_id, west_connector_id, code, description) "
                    + "VALUES (CAST(? AS tile_type), ?, ?, ?, ?, ?, ?, ?)")
                .param("land")
                .param(tile.isTraverseable)
                .param(connectors.get(tile.northConnectorCode))
                .param(connectors.get(tile.eastConnectorCode))
                .param(connectors.get(tile.southConnectorCode))
                .param(connectors.get(tile.westConnectorCode))
                .param(tile.code)
                .param(tile.description)
                .update();
        }
    }

    public byte[] getImage(long id) {
        return jdbc.sql("SELECT image FROM tiles WHERE id = ?")
            .param(id).query(byte[].class).optional().orElse(null);
    }

    public void setImage(long id, byte[] image) {
        jdbc.sql("UPDATE tiles SET image = ? WHERE id = ?")
            .param(image).param(id).update();
    }
}
