package com.utopia;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.UUID;

import javax.imageio.ImageIO;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

public class InitialWorldLoaderTest {
    @Test
    public void anyWaterTerrainIsBlocked() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        assertTrue(InitialWorldLoader.containsWaterTerrain(mapper.readTree("\"water\"")));
        assertTrue(InitialWorldLoader.containsWaterTerrain(mapper.readTree("[\"water\",\"grass\"]")));
        assertTrue(InitialWorldLoader.containsWaterTerrain(mapper.readTree("[\"grass\",\"water\"]")));
        assertFalse(InitialWorldLoader.containsWaterTerrain(mapper.readTree("\"grass\"")));
    }

    @Test
    public void rejectsExistingMapThatIsNotDivisibleByQuadSize() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "utopia", "");
        new ResourceDatabasePopulator(new ClassPathResource("database/h2-schema.sql")).execute(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO tiles (tile_type, is_traverseable, code) "
                + "VALUES (CAST(? AS tile_type), ?, ?)", "land", true, "existing-tile");
        long tileId = jdbc.queryForObject("SELECT id FROM tiles", Long.class);
        jdbc.update("INSERT INTO game_map (x, y, base_tile_id, is_traverseable) VALUES (?, ?, ?, ?)",
                0, 0, tileId, true);
        JdbcClient client = JdbcClient.create(dataSource);
        MapService mapService = new MapService(client, jdbc, new TileService(client, new TileConnectorService(client)));
        mapService.load();
        InitialWorldLoader loader = new InitialWorldLoader(jdbc, new ObjectMapper(),
                new ConfigurationService(32, 8, ""), mapService);

        try {
            loader.run(null);
            fail("Expected map size validation to fail");
        } catch (IllegalStateException exception) {
            assertEquals("Map size 1x1 must be a multiple of quad size 8", exception.getMessage());
        }
        assertEquals(0, (int) jdbc.queryForObject("SELECT COUNT(*) FROM avatars", Integer.class));
    }

    @Test
    public void loadsAvatarIntoExistingWorldOnlyOnce() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "utopia", "");
        new ResourceDatabasePopulator(new ClassPathResource("database/h2-schema.sql")).execute(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO tiles (tile_type, is_traverseable, code) "
                + "VALUES (CAST(? AS tile_type), ?, ?)", "land", true, "existing-tile");

        JdbcClient client = JdbcClient.create(dataSource);
        MapService mapService = new MapService(client, jdbc, new TileService(client, new TileConnectorService(client)));
        InitialWorldLoader loader = new InitialWorldLoader(jdbc, new ObjectMapper(),
                new ConfigurationService(32, 10, ""), mapService);

        loader.run(null);
        byte[] expected;
        try (InputStream stream = new ClassPathResource("assets/avatar.png").getInputStream()) {
            expected = stream.readAllBytes();
        }
        byte[] actual = jdbc.queryForObject("SELECT image FROM avatars", byte[].class);
        assertArrayEquals(expected, actual);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(actual));
        assertEquals(128, image.getWidth());
        assertEquals(128, image.getHeight());
        assertEquals(1, (int) jdbc.queryForObject("SELECT COUNT(*) FROM avatars", Integer.class));

        loader.run(null);
        assertEquals(1, (int) jdbc.queryForObject("SELECT COUNT(*) FROM avatars", Integer.class));
    }
}
