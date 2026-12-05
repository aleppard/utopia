package com.utopia;

import java.sql.Connection;
import java.sql.SQLException;

import java.util.logging.Level;
import java.util.logging.Logger;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

/**
 *
 */
@RequiredArgsConstructor
@Service
public class DatabaseService
{
    private static final Logger LOGGER =
        Logger.getLogger(DatabaseService.class.getName());

    private final ConnectionPool connectionPool;
    
    public Connection getConnection() {
        try {
            return connectionPool.getConnection();
        }
        catch (SQLException exception) {
            LOGGER.log(Level.SEVERE,
                       "SQL State: " + exception.getSQLState(),
                       exception);
            return null;
        }
    }
}
