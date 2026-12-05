package com.utopia;

import java.io.InputStream;
import java.io.IOException;

import java.util.Properties;

import java.util.logging.Level;
import java.util.logging.Logger;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

/**
 * Check authorisation of a call. Currently only calls to modify the
 * game assets (e.g. map, tiles, etc) require authorisation.
 */
@RequiredArgsConstructor
@Service
public class AuthorisationService
{
    private static final Logger LOGGER =
        Logger.getLogger(AuthorisationService.class.getName());

    private final ConfigurationService configurationService;

    private void checkBearerToken(final String bearerToken) {
        String configuredToken = configurationService.getAuthorisationToken();
        if (configuredToken.isBlank() || !bearerToken.equals(configuredToken)) {
            throw new UnauthorisedException();
        }
    }

    /**
     * Check that the request is authorised. Currently to authorise
     * a request the caller passes UTOPIA_AUTHORISATION_TOKEN
     * as the bearer value in the Authorization header, i.e.
     *
     * Authorization: Bearer <configured token>
     */
    public void checkAuthorised(HttpServletRequest request) {
        final String authorisationHeader = request.getHeader("Authorization");
        if (authorisationHeader == null ||
            !authorisationHeader.toUpperCase().startsWith("BEARER ")) {
            throw new UnauthorisedException();
        }

        final String bearerToken =
            authorisationHeader.substring(new String("BEARER ").length());
        checkBearerToken(bearerToken);
    }
}
