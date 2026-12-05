package com.utopia;

import java.io.IOException;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;

import com.fasterxml.jackson.core.type.TypeReference;

import com.fasterxml.jackson.databind.DeserializationConfig;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Servlet to add new tiles.
 */
@RequiredArgsConstructor
@RestController
public class TileServlet
{
    private final TileService service;
    private final AuthorisationService authorisationService;
    
    /**
     * Add new tiles.
     */
    @PostMapping({"/api/v0/tile.json"})
    public void doPost(HttpServletRequest request,
                       HttpServletResponse response)
        throws IOException {

        authorisationService.checkAuthorised(request);
        
        response.setContentType("application/json; charset=utf-8");

        final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY);
        final List<Tile> tiles =
            mapper.readValue(request.getReader(),
                             new TypeReference<List<Tile>>() {
                             });
        service.add(tiles);
    }
}
