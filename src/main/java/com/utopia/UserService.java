package com.utopia;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

/** Access user records. */
@RequiredArgsConstructor
@Service
public class UserService {
    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    public User createNewUser(String name, int x, int y, String direction, long avatarId) {
        OffsetDateTime now = OffsetDateTime.now();
        Timestamp timestamp = Timestamp.valueOf(now.atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
        MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("createdTime", timestamp)
            .addValue("lastSeenTime", timestamp)
            .addValue("x", x)
            .addValue("y", y)
            .addValue("direction", direction)
            .addValue("name", name)
            .addValue("avatarId", avatarId);
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        namedJdbc.update("INSERT INTO users (created_time, last_seen_time, last_x, last_y, last_direction, avatar_name, avatar_id) "
                + "VALUES (:createdTime, :lastSeenTime, :x, :y, CAST(:direction AS direction_type), :name, :avatarId)",
            params, keys, new String[]{"id"});

        User user = new User();
        user.id = keys.getKey().longValue();
        user.avatarId = avatarId;
        user.createdTime = now;
        user.lastSeenTime = now;
        user.lastX = x;
        user.lastY = y;
        user.lastDirection = direction;
        user.name = name;
        return user;
    }

    public User getUser(long userId) {
        return jdbc.sql("SELECT created_time, last_seen_time, last_x, last_y, last_direction, avatar_name, avatar_id "
                + "FROM users WHERE id = ?")
            .param(userId)
            .query((rs, rowNum) -> {
                User user = new User();
                user.id = userId;
                user.lastX = rs.getInt("last_x");
                user.lastY = rs.getInt("last_y");
                user.lastDirection = rs.getString("last_direction");
                user.name = rs.getString("avatar_name");
                user.avatarId = rs.getLong("avatar_id");
                return user;
            }).optional().orElse(null);
    }

    public void updateUserLastLocation(long userId, int x, int y, String direction) {
        jdbc.sql("UPDATE users SET last_x = ?, last_y = ?, last_direction = CAST(? AS direction_type) WHERE id = ?")
            .param(x).param(y).param(direction).param(userId).update();
    }
}
