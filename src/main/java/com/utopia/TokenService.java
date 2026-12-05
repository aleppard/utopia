package com.utopia;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Access tokens stored in the database. */
@RequiredArgsConstructor
@Service
public class TokenService {
    private static final int TOKEN_LENGTH = 64;
    private final JdbcClient jdbc;

    public String generateTokenString() {
        StringBuilder token = new StringBuilder();
        SecureRandom random = new SecureRandom();
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            token.append(String.format("%01X", random.nextInt(16)));
        }
        return token.toString();
    }

    public String createToken(long userId) {
        OffsetDateTime now = OffsetDateTime.now();
        String token = generateTokenString();
        jdbc.sql("INSERT INTO tokens (created_time, token, user_id) VALUES (?, ?, ?)")
            .param(Timestamp.valueOf(now.atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()))
            .param(token)
            .param(userId)
            .update();
        return token;
    }

    public Token findToken(String tokenString) {
        return jdbc.sql("SELECT id, created_time, user_id FROM tokens WHERE token = ?")
            .param(tokenString)
            .query((rs, rowNum) -> {
                Token token = new Token();
                token.userId = rs.getLong("user_id");
                return token;
            })
            .optional()
            .orElse(null);
    }
}
