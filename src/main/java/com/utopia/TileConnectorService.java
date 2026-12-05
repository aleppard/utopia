package com.utopia;

import java.util.HashMap;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access tile connector definitions. */
@RequiredArgsConstructor
@Service
public class TileConnectorService {
    private final JdbcClient jdbc;

    public HashMap<String, Long> getCodeToIdMap() {
        HashMap<String, Long> map = new HashMap<>();
        jdbc.sql("SELECT id, code FROM tile_connectors")
            .query((rs, rowNum) -> {
                map.put(rs.getString("code"), rs.getLong("id"));
                return 0;
            }).list();
        return map;
    }

    @Transactional
    public void add(List<TileConnector> tileConnectors) {
        for (TileConnector connector : tileConnectors) {
            jdbc.sql("INSERT INTO tile_connectors (code, description) VALUES (?, ?)")
                .param(connector.code)
                .param(connector.description)
                .update();
        }
    }
}
