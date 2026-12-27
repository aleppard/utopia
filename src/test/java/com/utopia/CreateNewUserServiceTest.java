package com.utopia;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.UUID;

import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

public class CreateNewUserServiceTest {
    @Test
    public void prefersNearestTraversableRoadOverWalkableCenter() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "utopia", "");
        new ResourceDatabasePopulator(new ClassPathResource("database/h2-schema.sql")).execute(dataSource);
        JdbcTemplate template = new JdbcTemplate(dataSource);
        JdbcClient jdbc = JdbcClient.create(dataSource);
        template.update("INSERT INTO tiles (tile_type, is_traverseable, code, description) "
                + "VALUES (CAST(? AS tile_type), ?, ?, ?)", "land", true, "grass", "grass solid");
        template.update("INSERT INTO tiles (tile_type, is_traverseable, code, description) "
                + "VALUES (CAST(? AS tile_type), ?, ?, ?)", "land", true, "road", "road solid");
        long grass = template.queryForObject("SELECT id FROM tiles WHERE code = 'grass'", Long.class);
        long road = template.queryForObject("SELECT id FROM tiles WHERE code = 'road'", Long.class);
        for (int y = 0; y < 5; y++) for (int x = 0; x < 5; x++) {
            template.update("INSERT INTO game_map (x, y, base_tile_id, is_traverseable) VALUES (?, ?, ?, ?)",
                    x, y, (x == 1 && y == 2) || (x == 4 && y == 2) ? road : grass,
                    !(x == 1 && y == 2));
        }
        TileService tiles = new TileService(jdbc, new TileConnectorService(jdbc));
        MapService map = new MapService(jdbc, template, tiles);
        map.load();
        assertTrue(map.isTraverseable(2, 2));
        assertEquals(4, map.findSpawnLocation()[0]);
        assertEquals(2, map.findSpawnLocation()[1]);
    }

    @Test
    public void placesNewUserOnTraversableTileNearMapCenter() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "utopia", "");
        new ResourceDatabasePopulator(new ClassPathResource("database/h2-schema.sql")).execute(dataSource);
        JdbcTemplate template = new JdbcTemplate(dataSource);
        JdbcClient jdbc = JdbcClient.create(dataSource);
        template.update("INSERT INTO tiles (tile_type, is_traverseable, code) "
                + "VALUES (CAST(? AS tile_type), ?, ?)", "land", true, "land");
        long tileId = template.queryForObject("SELECT id FROM tiles", Long.class);
        for (int y = 0; y < 3; y++) {
            for (int x = 0; x < 3; x++) {
                template.update("INSERT INTO game_map (x, y, base_tile_id, is_traverseable) VALUES (?, ?, ?, ?)",
                        x, y, tileId, x == 2 && y == 1);
            }
        }

        TileService tiles = new TileService(jdbc, new TileConnectorService(jdbc));
        MapService map = new MapService(jdbc, template, tiles);
        map.load();
        assertFalse(map.isTraverseable(1, 1));
        assertTrue(map.isTraverseable(2, 1));

        AvatarService avatars = new AvatarService(jdbc);
        avatars.add(Collections.singletonList(new Avatar()));
        UserService users = new UserService(jdbc, new NamedParameterJdbcTemplate(dataSource));
        User user = new CreateNewUserService(users, avatars, map).create();
        assertEquals(2, user.lastX);
        assertEquals(1, user.lastY);
        assertTrue(map.isTraverseable(user.lastX, user.lastY));
    }
}
