package com.utopia;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

public class JdbcServicesTest {
    @Test
    public void servicesWorkWithH2() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "utopia", "");
        new ResourceDatabasePopulator(new ClassPathResource("database/h2-schema.sql")).execute(dataSource);
        JdbcTemplate template = new JdbcTemplate(dataSource);
        JdbcClient jdbc = JdbcClient.create(dataSource);

        TileConnectorService connectors = new TileConnectorService(jdbc);
        TileConnector connector = new TileConnector();
        connector.code = "plain";
        connectors.add(Collections.singletonList(connector));
        assertNotNull(connectors.getCodeToIdMap().get("plain"));

        TileService tiles = new TileService(jdbc, connectors);
        Tile tile = new Tile();
        tile.code = "grass";
        tile.isTraverseable = true;
        tile.northConnectorCode = "plain";
        tiles.add(Collections.singletonList(tile));
        long tileId = tiles.getTileId("grass");
        byte[] image = new byte[]{1, 2, 3};
        tiles.setImage(tileId, image);
        assertArrayEquals(image, tiles.getImage(tileId));

        AvatarService avatars = new AvatarService(jdbc);
        Avatar avatar = new Avatar();
        avatar.description = "hero";
        avatars.add(Collections.singletonList(avatar));
        long avatarId = avatars.getRandomUserAvatarId();
        avatars.setImage(avatarId, image);
        assertArrayEquals(image, avatars.getImage(avatarId));

        UserService users = new UserService(jdbc, new NamedParameterJdbcTemplate(dataSource));
        User user = users.createNewUser("tester", 6, 6, "east", avatarId);
        assertTrue(user.id > 0);
        assertEquals("tester", users.getUser(user.id).name);
        users.updateUserLastLocation(user.id, 7, 8, "north");
        assertEquals(7, users.getUser(user.id).lastX);

        TokenService tokens = new TokenService(jdbc);
        String token = tokens.createToken(user.id);
        assertEquals(user.id, tokens.findToken(token).userId);

        MapService mapService = new MapService(jdbc, template, tiles);
        mapService.load();
        InputMap input = new InputMap(0, 0, 1, 1);
        input.tiles[0][0] = new ArrayList<>(Arrays.asList("grass", "grass", "grass", "grass", "grass"));
        mapService.setMap(input);
        assertEquals(tileId, (long) mapService.getMap().tiles[0][0].get(0));
        assertEquals(5, mapService.getMap().tiles[0][0].size());
        assertEquals(1, mapService.getMap(0, 0, 1, 1).isTraverseable[0][0]);

        TraversalService traversals = new TraversalService(jdbc);
        Integer[][] coordinates = {{0, 0}};
        traversals.updateUserSeen(user.id, coordinates);
        traversals.updateUserSeen(user.id, coordinates);
        assertEquals(1, traversals.getUserSeen(user.id, 0, 0, 1, 1).hasSeen[0][0]);
    }
}
