package com.orion.api_gateway.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.orion.api_gateway.config.JwtProperties;
import com.orion.api_gateway.exception.InvalidTokenException;
import com.orion.api_gateway.service.JwtService;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.impl.DefaultClaims;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;

class JwtAuthenticationFilterTest {

    private JwtService jwtService;
    private JwtProperties jwtProperties;
    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        jwtService = mock(JwtService.class);
        jwtProperties = new JwtProperties();
        filter = new JwtAuthenticationFilter(jwtService, jwtProperties);
    }

    @Test
    void testIsExcluded_loginEndpoints() {
        MockHttpServletRequest req1 = new MockHttpServletRequest("POST", "/api/auth/login");
        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", "/api/auth/o/login");
        MockHttpServletRequest getLogin = new MockHttpServletRequest("GET", "/api/auth/login");

        assertTrue(filter.isExcluded(req1));
        assertTrue(filter.isExcluded(req2));
        assertFalse(filter.isExcluded(getLogin));
    }

    @Test
    void testIsExcluded_refreshTokenEndpoint() {
        MockHttpServletRequest postRefresh = new MockHttpServletRequest("POST", "/api/auth/refresh");
        MockHttpServletRequest getRefresh = new MockHttpServletRequest("GET", "/api/auth/refresh");

        assertTrue(filter.isExcluded(postRefresh));
        assertFalse(filter.isExcluded(getRefresh));
    }

    @Test
    void testIsExcluded_createUserEndpoint() {
        MockHttpServletRequest postUser1 = new MockHttpServletRequest("POST", "/api/users/v1/user");
        MockHttpServletRequest postUser2 = new MockHttpServletRequest("POST", "/api/users");
        MockHttpServletRequest getUser = new MockHttpServletRequest("GET", "/api/users/v1/user");
        MockHttpServletRequest putUser = new MockHttpServletRequest("PUT", "/api/users/v1/user/1");
        MockHttpServletRequest deleteUser = new MockHttpServletRequest("DELETE", "/api/users/v1/user/1");

        assertTrue(filter.isExcluded(postUser1));
        assertTrue(filter.isExcluded(postUser2));
        assertFalse(filter.isExcluded(getUser));
        assertFalse(filter.isExcluded(putUser));
        assertFalse(filter.isExcluded(deleteUser));
    }

    @Test
    void testIsExcluded_createOrganizationEndpoint() {
        MockHttpServletRequest postOrg1 = new MockHttpServletRequest("POST", "/api/organizations/v1/organization");
        MockHttpServletRequest postOrg2 = new MockHttpServletRequest("POST", "/api/organizations");
        MockHttpServletRequest getOrg = new MockHttpServletRequest("GET", "/api/organizations/v1/organization/1");
        MockHttpServletRequest patchOrg = new MockHttpServletRequest("PATCH", "/api/organizations/v1/organization");
        MockHttpServletRequest postProject = new MockHttpServletRequest("POST", "/api/organizations/v1/project");
        MockHttpServletRequest postPurpose = new MockHttpServletRequest("POST", "/api/organizations/v1/purpose");

        assertTrue(filter.isExcluded(postOrg1));
        assertTrue(filter.isExcluded(postOrg2));
        assertFalse(filter.isExcluded(getOrg));
        assertFalse(filter.isExcluded(patchOrg));
        assertFalse(filter.isExcluded(postProject));
        assertFalse(filter.isExcluded(postPurpose));
    }

    @Test
    void testIsExcluded_otpServiceApis() {
        MockHttpServletRequest otpGen = new MockHttpServletRequest("POST", "/api/otp/v1/generate");
        MockHttpServletRequest otpVerify = new MockHttpServletRequest("POST", "/api/otp/v1/verify");
        MockHttpServletRequest otpTest = new MockHttpServletRequest("POST", "/api/otp/v1/test/generate");
        MockHttpServletRequest testGen = new MockHttpServletRequest("POST", "/test/generate");

        assertTrue(filter.isExcluded(otpGen));
        assertTrue(filter.isExcluded(otpVerify));
        assertTrue(filter.isExcluded(otpTest));
        assertTrue(filter.isExcluded(testGen));
    }

    @Test
    void testIsExcluded_optionsAndActuator() {
        MockHttpServletRequest options = new MockHttpServletRequest("OPTIONS", "/api/users/v1/user/1");
        MockHttpServletRequest actuator = new MockHttpServletRequest("GET", "/actuator/health");
        MockHttpServletRequest health = new MockHttpServletRequest("GET", "/health");

        assertTrue(filter.isExcluded(options));
        assertTrue(filter.isExcluded(actuator));
        assertTrue(filter.isExcluded(health));
    }

    @Test
    void testFilter_excludedEndpointPassesThroughWithoutToken() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(jwtService, never()).parseAndValidate(any());
    }

    @Test
    void testFilter_protectedEndpointWithoutToken_returns401() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users/v1/user/123");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("Access token is missing"));
        verify(jwtService, never()).parseAndValidate(any());
    }

    @Test
    void testFilter_protectedEndpointWithValidCookie_succeedsAndAddsHeaders() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users/v1/user/123");
        request.setCookies(new Cookie("accessToken", "valid.jwt.token"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        Claims claims = new DefaultClaims(Map.of(
                "sub", "101",
                JwtService.CLAIM_TOKEN_TYPE, "ACCESS",
                JwtService.CLAIM_ROLE, "USER",
                JwtService.CLAIM_USER_TYPE, "INDIVIDUAL",
                "username", "john_doe"
        ));
        when(jwtService.parseAndValidate("valid.jwt.token")).thenReturn(claims);

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(jwtService).parseAndValidate("valid.jwt.token");
    }

    @Test
    void testFilter_protectedEndpointWithValidAuthHeader_succeeds() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/organizations/v1/organization/1");
        request.addHeader("Authorization", "Bearer valid.jwt.header.token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        Claims claims = new DefaultClaims(Map.of(
                "sub", "202",
                JwtService.CLAIM_TOKEN_TYPE, "ACCESS",
                JwtService.CLAIM_ROLE, "ROLE_ORGANIZATION",
                JwtService.CLAIM_USER_TYPE, "ORGANIZATION"
        ));
        when(jwtService.parseAndValidate("valid.jwt.header.token")).thenReturn(claims);

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(jwtService).parseAndValidate("valid.jwt.header.token");
    }

    @Test
    void testFilter_tokenNotAccessToken_returns401() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users/v1/user");
        request.setCookies(new Cookie("accessToken", "refresh.jwt.token"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        Claims claims = new DefaultClaims(Map.of(
                "sub", "101",
                JwtService.CLAIM_TOKEN_TYPE, "REFRESH"
        ));
        when(jwtService.parseAndValidate("refresh.jwt.token")).thenReturn(claims);

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("An ACCESS token is required"));
    }

    @Test
    void testFilter_invalidOrExpiredToken_returns401() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users/v1/user");
        request.setCookies(new Cookie("accessToken", "expired.jwt.token"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        when(jwtService.parseAndValidate("expired.jwt.token"))
                .thenThrow(new InvalidTokenException("Token has expired"));

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("Token has expired"));
    }

    @Test
    void testFilter_authorizationHeaderTakesPrecedenceOverCookie() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users/v1/user/123");
        request.setCookies(new Cookie("accessToken", "stale.cookie.token"));
        request.addHeader("Authorization", "Bearer fresh.header.token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        Claims claims = new DefaultClaims(Map.of(
                "sub", "101",
                JwtService.CLAIM_TOKEN_TYPE, "ACCESS",
                JwtService.CLAIM_ROLE, "USER",
                JwtService.CLAIM_USER_TYPE, "INDIVIDUAL",
                "username", "john_doe"
        ));
        when(jwtService.parseAndValidate("fresh.header.token")).thenReturn(claims);

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(jwtService).parseAndValidate("fresh.header.token");
        verify(jwtService, never()).parseAndValidate("stale.cookie.token");
    }

    @Test
    void testIsExcluded_eurekaEndpointsDependOnRestrictionFlag() {
        MockHttpServletRequest eurekaReq = new MockHttpServletRequest("GET", "/eureka/apps");
        MockHttpServletRequest webEurekaReq = new MockHttpServletRequest("GET", "/web/eureka");
        MockHttpServletRequest webEurekaSubReq = new MockHttpServletRequest("GET", "/web/eureka/lastn");

        JwtAuthenticationFilter unrestrictedFilter = new JwtAuthenticationFilter(jwtService, jwtProperties, false);
        assertTrue(unrestrictedFilter.isExcluded(eurekaReq));
        assertTrue(unrestrictedFilter.isExcluded(webEurekaReq));
        assertTrue(unrestrictedFilter.isExcluded(webEurekaSubReq));

        JwtAuthenticationFilter restrictedFilter = new JwtAuthenticationFilter(jwtService, jwtProperties, true);
        assertFalse(restrictedFilter.isExcluded(eurekaReq));
        assertFalse(restrictedFilter.isExcluded(webEurekaReq));
        assertFalse(restrictedFilter.isExcluded(webEurekaSubReq));
    }

    @Test
    void testIsExcluded_serviceHealthEndpointsAreExcluded() {
        assertTrue(filter.isExcluded(new MockHttpServletRequest("GET", "/api/users/health")));
        assertTrue(filter.isExcluded(new MockHttpServletRequest("GET", "/api/organizations/health")));
        assertTrue(filter.isExcluded(new MockHttpServletRequest("GET", "/api/otp/health")));
        assertTrue(filter.isExcluded(new MockHttpServletRequest("GET", "/api/notifications/health")));
    }
}

