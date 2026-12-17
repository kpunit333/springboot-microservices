package com.orion.api_gateway.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.orion.api_gateway.dto.request.IndividualLoginRequest;
import com.orion.api_gateway.dto.request.LogoutRequest;
import com.orion.api_gateway.dto.request.OrganizationLoginRequest;
import com.orion.api_gateway.dto.request.RefreshTokenRequest;
import com.orion.api_gateway.dto.response.ApiResponse;
import com.orion.api_gateway.dto.response.AuthResponse;
import com.orion.api_gateway.dto.response.TokenRefreshResponse;
import com.orion.api_gateway.exception.InvalidTokenException;
import com.orion.api_gateway.service.AuthService;
import com.orion.api_gateway.service.JwtService;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;

@RestController
@RequestMapping("/api/auth")
@Slf4j
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;

    @Autowired
    public AuthController(AuthService authService, @Autowired(required = false) JwtService jwtService) {
        this.authService = authService;
        this.jwtService = jwtService;
    }

    public AuthController(AuthService authService) {
        this(authService, null);
    }

    /**
     * Individual / User login.
     * Receives user credentials, validates with user-service, returns access &
     * refresh tokens, and sets JWT access token in cookie and Authorization header.
     */
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthResponse>> loginIndividual(
            @Valid @RequestBody IndividualLoginRequest request) {
        log.info("Received login request for user: {}", request.getUsername());
        AuthResponse response = authService.loginIndividual(request);

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        addAccessTokenHeaders(builder, response.getAccessToken());
        return builder.body(ApiResponse.ok("Login successful", response));
    }

    /**
     * Organization login.
     * Receives org credentials, validates with organization-service, returns
     * access & refresh tokens, and sets JWT access token in cookie and Authorization header.
     */
    @PostMapping("/o/login")
    public ResponseEntity<ApiResponse<AuthResponse>> loginOrganization(
            @Valid @RequestBody OrganizationLoginRequest request) {
        log.info("Received login request for organization code: {}", request.getCode());
        AuthResponse response = authService.loginOrganization(request);

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        addAccessTokenHeaders(builder, response.getAccessToken());
        return builder.body(ApiResponse.ok("Organization login successful", response));
    }

    /**
     * Refresh access and refresh tokens using an existing refresh token.
     * Sets the new JWT access token in the response cookie and Authorization header (omitted from JSON data).
     * Clears the access token cookie if the refresh token is invalid.
     */
    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<TokenRefreshResponse>> refreshToken(
            @Valid @RequestBody RefreshTokenRequest request) {
        log.info("Received token refresh request");
        try {
            TokenRefreshResponse response = authService.refreshToken(request);

            ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
            addAccessTokenHeaders(builder, response.getAccessToken());

            TokenRefreshResponse responseBody = TokenRefreshResponse.builder()
                    .refreshToken(response.getRefreshToken())
                    .tokenType(response.getTokenType())
                    .expiresIn(response.getExpiresIn())
                    .build();
            return builder.body(ApiResponse.ok("Token refreshed successfully", responseBody));
        } catch (InvalidTokenException ex) {
            log.warn("Invalid refresh token: {}", ex.getMessage());
            ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.UNAUTHORIZED);
            if (jwtService != null) {
                ResponseCookie clearCookie = jwtService.createClearAccessTokenCookie();
                builder.header(HttpHeaders.SET_COOKIE, clearCookie.toString());
            }
            return builder.body(ApiResponse.error(ex.getMessage()));
        }
    }

    private void addAccessTokenHeaders(ResponseEntity.BodyBuilder builder, String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            return;
        }
        builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
        if (jwtService != null) {
            ResponseCookie cookie = jwtService.createAccessTokenCookie(accessToken);
            builder.header(HttpHeaders.SET_COOKIE, cookie.toString());
        }
    }

    /**
     * Logout, invalidates current tokens, and clears the JWT access token cookie.
     */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.OK)
    public ResponseEntity<ApiResponse<Void>> logout(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authHeader,
            @RequestBody(required = false) LogoutRequest request,
            HttpServletRequest servletRequest) {
        log.info("Received logout request");

        String effectiveAuthHeader = authHeader;
        if ((effectiveAuthHeader == null || effectiveAuthHeader.isBlank()) && servletRequest != null && servletRequest.getCookies() != null) {
            String cookieName = jwtService != null ? jwtService.getCookieName() : "accessToken";
            for (Cookie c : servletRequest.getCookies()) {
                if (cookieName.equalsIgnoreCase(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
                    effectiveAuthHeader = "Bearer " + c.getValue();
                    break;
                }
            }
        }

        authService.logout(effectiveAuthHeader, request);

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        if (jwtService != null) {
            ResponseCookie clearCookie = jwtService.createClearAccessTokenCookie();
            builder.header(HttpHeaders.SET_COOKIE, clearCookie.toString());
        }
        return builder.body(ApiResponse.ok("Successfully logged out", null));
    }
}
