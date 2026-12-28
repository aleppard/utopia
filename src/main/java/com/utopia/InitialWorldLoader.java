package com.utopia;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

import javax.imageio.ImageIO;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.tukaani.xz.XZInputStream;

/** Loads the bundled world into an empty tile database on startup. */
@Component
@RequiredArgsConstructor
public class InitialWorldLoader implements SmartInitializingSingleton {
    private static final int BATCH_SIZE = 1000;
    private static final Logger log = LoggerFactory.getLogger(InitialWorldLoader.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final ConfigurationService configuration;
    private final MapService mapService;
    private final PlatformTransactionManager transactionManager;

    @Override
    public void afterSingletonsInstantiated() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            try {
                initialise();
            } catch (IOException | SQLException exception) {
                throw new IllegalStateException("Could not initialise the bundled world", exception);
            }
        });
    }

    private void initialise() throws IOException, SQLException {
        boolean hasTiles = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM tiles)", Boolean.class));
        boolean hasMap = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM game_map)", Boolean.class));
        if (!hasTiles) {
            loadWorld();
        } else if (!hasMap && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM tiles WHERE code = 'tile-0')", Boolean.class))) {
            loadBundledMapFromExistingTiles();
        }
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM game_map)", Boolean.class))) {
            validateMapSize(mapService.getWidth(), mapService.getHeight(), configuration.getQuadSize());
        }
        loadAvatar();
    }

    private void loadBundledMapFromExistingTiles() throws IOException, SQLException {
        HashMap<Integer, Long> tileIds = new HashMap<>();
        Set<Integer> blockedIndexes = new HashSet<>();
        jdbc.query("SELECT id, code, is_traverseable FROM tiles WHERE code LIKE 'tile-%'", rs -> {
            String suffix = rs.getString("code").substring("tile-".length());
            try {
                int index = Integer.parseInt(suffix);
                tileIds.put(index, rs.getLong("id"));
                if (!rs.getBoolean("is_traverseable")) blockedIndexes.add(index);
            } catch (NumberFormatException ignored) {
                // Other tile codes do not refer to bundled sprite indices.
            }
        });
        log.info("Bundled tiles exist but the map is empty. Loading the bundled map");
        int cells = loadMap(tileIds, blockedIndexes);
        mapService.load();
        log.info("Loaded {} map cells", cells);
    }

    private void loadWorld() throws IOException, SQLException {
        log.info("No world found. Initialising...");

        int tileSize = configuration.getTileSize();
        BufferedImage spriteSheet;
        try (InputStream stream = new ClassPathResource("assets/tiles.png").getInputStream()) {
            spriteSheet = ImageIO.read(stream);
        }
        if (spriteSheet == null || spriteSheet.getWidth() % tileSize != 0
                || spriteSheet.getHeight() % tileSize != 0) {
            throw new IllegalStateException("Invalid bundled tile sprite sheet");
        }
        int columns = spriteSheet.getWidth() / tileSize;
        int spriteCount = columns * (spriteSheet.getHeight() / tileSize);

        JsonNode definitions;
        try (InputStream stream = new ClassPathResource("assets/tiles.json").getInputStream()) {
            definitions = objectMapper.readTree(stream);
        }
        if (!definitions.isArray()) {
            throw new IllegalStateException("Bundled tiles must be an array");
        }

        HashMap<String, Long> connectorIds = new HashMap<>();
        Set<Integer> indexes = new HashSet<>();
        for (JsonNode definition : definitions) {
            int index = definition.path("index").asInt(-1);
            if (index < 0 || index >= spriteCount || !indexes.add(index)) {
                throw new IllegalStateException("Invalid or duplicate tile index " + index);
            }
            JsonNode connectors = definition.path("connectors");
            if (connectors.isTextual()) {
                addConnector(connectors.asText(), connectorIds);
            } else if (connectors.isArray() && connectors.size() == 4) {
                for (JsonNode connector : connectors) {
                    addConnector(connector.asText(), connectorIds);
                }
            } else {
                throw new IllegalStateException("Invalid connectors for tile " + index);
            }
        }

        HashMap<Integer, Long> tileIds = new HashMap<>();
        Set<Integer> blockedIndexes = new HashSet<>();
        for (JsonNode definition : definitions) {
            int index = definition.get("index").asInt();
            JsonNode terrain = definition.path("terrain");
            boolean water = containsWaterTerrain(terrain);
            boolean tree = !definition.path("is_background").asBoolean(true)
                    && definition.path("object").asText().startsWith("tree-");
            if (water || tree) blockedIndexes.add(index);
            String code = "tile-" + index;
            String description = terrain.toString() + " " + definition.path("shape").asText();
            JsonNode connectors = definition.get("connectors");
            int x = index % columns * tileSize;
            int y = index / columns * tileSize;
            ByteArrayOutputStream image = new ByteArrayOutputStream();
            if (!ImageIO.write(spriteSheet.getSubimage(x, y, tileSize, tileSize), "png", image)) {
                throw new IOException("Cannot encode tile image " + index);
            }
            jdbc.update("INSERT INTO tiles (tile_type, is_traverseable, north_connector_id, east_connector_id, "
                    + "south_connector_id, west_connector_id, code, image, description) "
                    + "VALUES (CAST(? AS tile_type), ?, ?, ?, ?, ?, ?, ?, ?)",
                    water ? "water" : "land", !water && !tree,
                    connectorIds.get(connectorCode(connectors, 0)),
                    connectorIds.get(connectorCode(connectors, 1)),
                    connectorIds.get(connectorCode(connectors, 2)),
                    connectorIds.get(connectorCode(connectors, 3)),
                    code, image.toByteArray(), description);
            tileIds.put(index, jdbc.queryForObject("SELECT id FROM tiles WHERE code = ?", Long.class, code));
        }
        log.info("Loaded {} tiles and their images", tileIds.size());

        if (Boolean.FALSE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM game_map)", Boolean.class))) {
            log.info("Loading the bundled map");
            int cells = loadMap(tileIds, blockedIndexes);
            mapService.load();
            log.info("Loaded {} map cells", cells);
        }
    }

    private void loadAvatar() throws IOException {
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM avatars)", Boolean.class))) {
            return;
        }

        byte[] image;
        try (InputStream stream = new ClassPathResource("assets/avatar.png").getInputStream()) {
            image = stream.readAllBytes();
        }
        BufferedImage avatar = ImageIO.read(new ByteArrayInputStream(image));
        int tileSize = configuration.getTileSize();
        if (avatar == null || avatar.getWidth() != 4 * tileSize || avatar.getHeight() != 8 * tileSize) {
            throw new IllegalStateException("Bundled avatar must have four frames in each of eight direction rows");
        }

        jdbc.update("INSERT INTO avatars (avatar_type, image, description) "
                + "VALUES (CAST(? AS avatar_type), ?, ?)", "user", image, "Default avatar");
        log.info("Loaded bundled avatar");
    }

    private void addConnector(String code, HashMap<String, Long> connectorIds) {
        if (!connectorIds.containsKey(code)) {
            Long id = jdbc.query("SELECT id FROM tile_connectors WHERE code = ?",
                    rs -> rs.next() ? rs.getLong(1) : null, code);
            if (id == null) {
                jdbc.update("INSERT INTO tile_connectors (code) VALUES (?)", code);
                id = jdbc.queryForObject("SELECT id FROM tile_connectors WHERE code = ?", Long.class, code);
            }
            connectorIds.put(code, id);
        }
    }

    private static String connectorCode(JsonNode connectors, int direction) {
        return connectors.isTextual() ? connectors.asText() : connectors.get(direction).asText();
    }

    static boolean containsWaterTerrain(JsonNode terrain) {
        if (terrain.isTextual()) return "water".equals(terrain.asText());
        if (terrain.isArray()) {
            for (JsonNode value : terrain) {
                if ("water".equals(value.asText())) return true;
            }
        }
        return false;
    }

    static void validateMapSize(int width, int height, int quadSize) {
        if (quadSize <= 0 || width <= 0 || height <= 0
                || width % quadSize != 0 || height % quadSize != 0) {
            throw new IllegalStateException("Map size " + width + "x" + height
                    + " must be a multiple of quad size " + quadSize);
        }
    }

    private int loadMap(HashMap<Integer, Long> tileIds, Set<Integer> blockedIndexes) throws IOException, SQLException {
        try (InputStream stream = openMapResource(
                new ClassPathResource("assets/map.json.xz"),
                new ClassPathResource("assets/map.json"))) {
            return loadMap(stream, tileIds, blockedIndexes);
        }
    }

    static InputStream openMapResource(Resource compressed, Resource plain) throws IOException {
        if (!compressed.exists()) return plain.getInputStream();
        InputStream raw = compressed.getInputStream();
        try {
            return new XZInputStream(raw);
        } catch (IOException | RuntimeException exception) {
            raw.close();
            throw exception;
        }
    }

    int loadMap(InputStream stream, HashMap<Integer, Long> tileIds, Set<Integer> blockedIndexes)
            throws IOException, SQLException {
        java.sql.Connection connection = DataSourceUtils.getConnection(
                java.util.Objects.requireNonNull(jdbc.getDataSource()));
        try (JsonParser parser = objectMapper.getFactory().createParser(stream);
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO game_map (x, y, base_tile_id, overlay_tile1_id, overlay_tile2_id, "
                     + "overlay_tile3_id, overlay_tile4_id, is_traverseable) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            if (parser.nextToken() != JsonToken.START_ARRAY) {
                throw new IllegalStateException("Bundled map must be an array of rows");
            }
            int y = 0;
            int width = -1;
            int pending = 0;
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_ARRAY) {
                    throw new IllegalStateException("Invalid bundled map row " + y);
                }
                int x = 0;
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    int[] indexes = readCellIndexes(parser, x, y);
                    statement.setInt(1, x);
                    statement.setInt(2, y);
                    for (int layer = 0; layer < 5; layer++) {
                        if (layer < indexes.length) {
                            Long tileId = tileIds.get(indexes[layer]);
                            if (tileId == null) throw new IllegalStateException(
                                    "Unknown tile index " + indexes[layer] + " at " + x + ", " + y);
                            statement.setLong(3 + layer, tileId);
                        } else {
                            statement.setNull(3 + layer, java.sql.Types.BIGINT);
                        }
                    }
                    statement.setBoolean(8, isCellTraverseable(indexes, blockedIndexes));
                    statement.addBatch();
                    if (++pending == BATCH_SIZE) {
                        statement.executeBatch();
                        pending = 0;
                    }
                    x++;
                }
                if (width == -1) width = x;
                if (x != width) throw new IllegalStateException("Inconsistent bundled map width at row " + y);
                y++;
            }
            if (y == 0 || width == 0) throw new IllegalStateException("Bundled map is empty");
            validateMapSize(width, y, configuration.getQuadSize());
            if (pending > 0) statement.executeBatch();
            return y * width;
        } finally {
            DataSourceUtils.releaseConnection(connection, jdbc.getDataSource());
        }
    }

    static int[] readCellIndexes(JsonParser parser, int x, int y) throws IOException {
        if (parser.currentToken() == JsonToken.VALUE_NUMBER_INT) {
            return new int[] {parser.getIntValue()};
        }
        if (parser.currentToken() != JsonToken.START_ARRAY)
            throw new IllegalStateException("Invalid tile index at " + x + ", " + y);
        java.util.ArrayList<Integer> indexes = new java.util.ArrayList<>(5);
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT || indexes.size() == 5)
                throw new IllegalStateException("Invalid tile layers at " + x + ", " + y);
            indexes.add(parser.getIntValue());
        }
        if (indexes.isEmpty()) throw new IllegalStateException("Empty tile layers at " + x + ", " + y);
        return indexes.stream().mapToInt(Integer::intValue).toArray();
    }

    static boolean isCellTraverseable(int[] indexes, Set<Integer> blockedIndexes) {
        return java.util.Arrays.stream(indexes).noneMatch(blockedIndexes::contains);
    }
}
