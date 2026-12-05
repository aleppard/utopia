package com.utopia;

import java.util.List;
import java.util.Random;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access avatar images and metadata. */
@RequiredArgsConstructor
@Service
public class AvatarService {
    private final JdbcClient jdbc;
    private final Random random = new Random();

    public long getRandomUserAvatarId() {
        List<Long> ids = jdbc.sql("SELECT id FROM avatars WHERE avatar_type = 'user'")
            .query(Long.class).list();
        if (ids.isEmpty()) throw new IllegalStateException("No user avatars have been configured");
        return ids.get(random.nextInt(ids.size()));
    }

    @Transactional
    public void add(List<Avatar> avatars) {
        for (Avatar avatar : avatars) {
            jdbc.sql("INSERT INTO avatars (description, avatar_type) VALUES (?, CAST(? AS avatar_type))")
                .param(avatar.description)
                .param("user")
                .update();
        }
    }

    public byte[] getImage(long id) {
        return jdbc.sql("SELECT image FROM avatars WHERE id = ?")
            .param(id).query(byte[].class).optional()
            .orElseThrow(() -> new IllegalArgumentException("Avatar image not found: " + id));
    }

    public void setImage(long id, byte[] image) {
        jdbc.sql("UPDATE avatars SET image = ? WHERE id = ?")
            .param(image).param(id).update();
    }
}
