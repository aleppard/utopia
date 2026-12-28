package com.utopia;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Set;
import java.util.HashMap;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import javax.imageio.ImageIO;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZOutputStream;

public class InitialWorldLoaderTest {
    @Test
    public void acceptsAllDiagonalFacingDirections() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "utopia", "");
        new ResourceDatabasePopulator(new ClassPathResource("database/h2-schema.sql")).execute(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        for (String direction : new String[] {"northwest", "northeast", "southwest", "southeast"}) {
            assertEquals(direction, jdbc.queryForObject("SELECT CAST(? AS direction_type)", String.class, direction));
        }
    }

    @Test
    public void readsCompressedMapAndFallsBackToPlainJson() throws Exception {
        byte[] plain = "[[1]]".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (XZOutputStream compressed = new XZOutputStream(bytes, new LZMA2Options())) {
            compressed.write("[[2]]".getBytes(StandardCharsets.UTF_8));
        }
        try (InputStream stream = InitialWorldLoader.openMapResource(
                new ByteArrayResource(bytes.toByteArray()), new ByteArrayResource(plain))) {
            assertEquals("[[2]]", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
        try (InputStream stream = InitialWorldLoader.openMapResource(
                new ClassPathResource("assets/does-not-exist.json.xz"), new ByteArrayResource(plain))) {
            assertEquals("[[1]]", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void importsTreeLayersAsOverlaysAndBlocksThoseCells() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "utopia", "");
        new ResourceDatabasePopulator(new ClassPathResource("database/h2-schema.sql")).execute(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO tiles (tile_type, is_traverseable, code) VALUES (CAST(? AS tile_type), ?, ?)",
                "land", true, "tile-0");
        jdbc.update("INSERT INTO tiles (tile_type, is_traverseable, code) VALUES (CAST(? AS tile_type), ?, ?)",
                "land", false, "tile-57");
        for (int index = 58; index <= 60; index++) {
            jdbc.update("INSERT INTO tiles (tile_type, is_traverseable, code) VALUES (CAST(? AS tile_type), ?, ?)",
                    "land", false, "tile-" + index);
        }
        long grass = jdbc.queryForObject("SELECT id FROM tiles WHERE code = 'tile-0'", Long.class);
        long tree = jdbc.queryForObject("SELECT id FROM tiles WHERE code = 'tile-57'", Long.class);
        JdbcClient client = JdbcClient.create(dataSource);
        MapService mapService = new MapService(client, jdbc, new TileService(client, new TileConnectorService(client)));
        InitialWorldLoader loader = new InitialWorldLoader(jdbc, new ObjectMapper(),
                new ConfigurationService(32, 8, ""), mapService,
                new DataSourceTransactionManager(dataSource));
        StringBuilder map = new StringBuilder("[");
        for (int y = 0; y < 8; y++) {
            if (y > 0) map.append(',');
            map.append('[');
            for (int x = 0; x < 8; x++) {
                if (x > 0) map.append(',');
                map.append(y == 0 && x == 0 ? "[0,57,58,59,60]" : "0");
            }
            map.append(']');
        }
        map.append(']');
        HashMap<Integer, Long> tileIds = new HashMap<>(java.util.Map.of(0, grass, 57, tree));
        for (int index = 58; index <= 60; index++) {
            tileIds.put(index, jdbc.queryForObject("SELECT id FROM tiles WHERE code = ?", Long.class,
                    "tile-" + index));
        }
        assertEquals(64, loader.loadMap(new ByteArrayInputStream(map.toString().getBytes()),
                tileIds, Set.of(57, 58, 59, 60)));
        assertEquals(grass, (long) jdbc.queryForObject(
                "SELECT base_tile_id FROM game_map WHERE x=0 AND y=0", Long.class));
        assertEquals(tree, (long) jdbc.queryForObject(
                "SELECT overlay_tile1_id FROM game_map WHERE x=0 AND y=0", Long.class));
        assertEquals(tileIds.get(60), jdbc.queryForObject(
                "SELECT overlay_tile4_id FROM game_map WHERE x=0 AND y=0", Long.class));
        assertEquals(java.util.List.of(grass, tree, tileIds.get(58), tileIds.get(59), tileIds.get(60)),
                mapService.getMap(0, 0, 1, 1).tiles[0][0]);
        assertFalse(jdbc.queryForObject("SELECT is_traverseable FROM game_map WHERE x=0 AND y=0", Boolean.class));
        assertTrue(jdbc.queryForObject("SELECT is_traverseable FROM game_map WHERE x=1 AND y=0", Boolean.class));
    }

    @Test
    public void readsLegacyAndLayeredMapCells() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (JsonParser parser = mapper.getFactory().createParser("[1, [2, 57]]")) {
            assertEquals(JsonToken.START_ARRAY, parser.nextToken());
            assertEquals(JsonToken.VALUE_NUMBER_INT, parser.nextToken());
            assertArrayEquals(new int[] {1}, InitialWorldLoader.readCellIndexes(parser, 0, 0));
            assertEquals(JsonToken.START_ARRAY, parser.nextToken());
            assertArrayEquals(new int[] {2, 57}, InitialWorldLoader.readCellIndexes(parser, 1, 0));
        }
        assertTrue(InitialWorldLoader.isCellTraverseable(new int[] {0}, Set.of(57)));
        assertFalse(InitialWorldLoader.isCellTraverseable(new int[] {0, 57}, Set.of(57)));
        assertFalse(InitialWorldLoader.isCellTraverseable(new int[] {1}, Set.of(1, 57)));
    }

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
                new ConfigurationService(32, 8, ""), mapService,
                new DataSourceTransactionManager(dataSource));

        try {
            loader.afterSingletonsInstantiated();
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
                new ConfigurationService(32, 10, ""), mapService,
                new DataSourceTransactionManager(dataSource));

        loader.afterSingletonsInstantiated();
        byte[] expected;
        try (InputStream stream = new ClassPathResource("assets/avatar.png").getInputStream()) {
            expected = stream.readAllBytes();
        }
        byte[] actual = jdbc.queryForObject("SELECT image FROM avatars", byte[].class);
        assertArrayEquals(expected, actual);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(actual));
        assertEquals(128, image.getWidth());
        assertEquals(256, image.getHeight());
        assertEquals(1, (int) jdbc.queryForObject("SELECT COUNT(*) FROM avatars", Integer.class));

        loader.afterSingletonsInstantiated();
        assertEquals(1, (int) jdbc.queryForObject("SELECT COUNT(*) FROM avatars", Integer.class));
    }
}
