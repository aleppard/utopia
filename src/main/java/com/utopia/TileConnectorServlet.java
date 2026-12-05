package com.utopia;

import java.io.IOException;

import java.util.List;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationConfig;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Servlet to add new tile connectors.
 */
@RequiredArgsConstructor
@RestController
public class TileConnectorServlet
{
    private final TileConnectorService service;
    private final AuthorisationService authorisationService;
    
    /**
     * Add new tile connections.
     *
     * POST /tile_connection.json
     */
    @PostMapping({"/api/v0/tile_connector.json"})
    public void doPost(HttpServletRequest request,
                       HttpServletResponse response)
        throws IOException {

        authorisationService.checkAuthorised(request);

        response.setContentType("application/json; charset=utf-8");
        
        final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY);
        final List<TileConnector> tileConnectors =
            mapper.readValue(request.getReader(),
                             new TypeReference<List<TileConnector>>() {
                             });
        service.add(tileConnectors);
    }
}
