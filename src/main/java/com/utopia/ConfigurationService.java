package com.utopia;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Application settings supplied when the application starts. */
@Service
public class ConfigurationService {
    private final int tileSize;
    private final int quadSize;
    private final String authorisationToken;

    public ConfigurationService(@Value("${utopia.tile-size}") int tileSize,
                                @Value("${utopia.quad-size}") int quadSize,
                                @Value("${utopia.authorisation-token:}") String authorisationToken) {
        this.tileSize = tileSize;
        this.quadSize = quadSize;
        this.authorisationToken = authorisationToken;
    }

    public int getTileSize() {
        return tileSize;
    }

    public int getQuadSize() {
        return quadSize;
    }

    public String getAuthorisationToken() {
        return authorisationToken;
    }
}
