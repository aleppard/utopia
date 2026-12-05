package com.utopia;

import static org.junit.Assert.fail;

import java.lang.reflect.Proxy;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.Test;

public class AuthorisationServiceTest {
    @Test
    public void configuredTokenAuthorisesRequests() {
        AuthorisationService service = new AuthorisationService(
            new ConfigurationService(32, 10, "secret"));
        service.checkAuthorised(request("Bearer secret"));
        expectUnauthorised(service, "Bearer wrong");
    }

    @Test
    public void missingTokenRejectsRequests() {
        AuthorisationService service = new AuthorisationService(
            new ConfigurationService(32, 10, ""));
        expectUnauthorised(service, "Bearer ");
    }

    private static void expectUnauthorised(AuthorisationService service, String header) {
        try {
            service.checkAuthorised(request(header));
            fail("Expected an unauthorised request");
        } catch (UnauthorisedException expected) {
            // A missing or incorrect token must never authorize a request.
        }
    }

    private static HttpServletRequest request(String header) {
        return (HttpServletRequest) Proxy.newProxyInstance(
            HttpServletRequest.class.getClassLoader(),
            new Class<?>[]{HttpServletRequest.class},
            (proxy, method, args) -> "getHeader".equals(method.getName()) ? header : null);
    }
}
