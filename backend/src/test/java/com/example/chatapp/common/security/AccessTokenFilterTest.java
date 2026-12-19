package com.example.chatapp.common.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.core.AuthenticationException;

import tools.jackson.databind.json.JsonMapper;

class AccessTokenFilterTest {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final RestAuthenticationEntryPoint entryPoint = new RestAuthenticationEntryPoint(
            new SecurityErrorWriter(mapper));

    @Test
    void expiredTokenReturnsTokenExpired() throws Exception {
        assertRejected(
                new CredentialsExpiredException("internal-detail"),"TOKEN_EXPIRED");
    }

    @Test
    void invalidTokenReturnsUnauthorized() throws Exception {
        assertRejected( new BadCredentialsException("internal-detail"),"UNAUTHORIZED");
    }

    private void assertRejected(
            AuthenticationException failure,
            String code) throws Exception {
        var filter = new AccessTokenFilter(token -> {
            throw failure;
        }, entryPoint);
        var request = new MockHttpServletRequest("GET", "/api/v1/files/1/content");

        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer test-token");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> fail("Request bị từ chối vẫn đi tiếp"));
        assertEquals(401, response.getStatus());
        var body = response.getContentAsString();
        var error = mapper.readTree(body).path("error");
        assertEquals(code, error.path("code").asString());
        assertFalse(error.path("message").asString("").isBlank());
        assertFalse(body.contains("internal-detail"));
    }
}