package com.orion.api_gateway.filter;

import java.io.IOException;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.orion.api_gateway.config.JwtProperties;
import com.orion.api_gateway.exception.InvalidTokenException;
import com.orion.api_gateway.service.JwtService;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Validates JWT access token from Cookie (or Authorization header) for all
 * incoming requests,
 * except for:
 * - Login (/api/auth/login, /api/auth/o/login)
 * - Create User (POST /api/users/v1/user, POST /api/users)
 * - Create Organization (POST /api/organizations/v1/organization, POST
 * /api/organizations)
 * - Refresh Token (/api/auth/refresh)
 * - Any of API in the OTP services (/api/otp/**)
 * - Infrastructure endpoints (OPTIONS preflight, /actuator/**, /health)
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final boolean eurekaRestricted;

    public JwtAuthenticationFilter(JwtService jwtService, JwtProperties jwtProperties) {
        this(jwtService, jwtProperties, false);
    }

    @Autowired
    public JwtAuthenticationFilter(
            JwtService jwtService,
            JwtProperties jwtProperties,
            @Value("${eureka.security.enabled:false}") boolean eurekaRestricted) {
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.eurekaRestricted = eurekaRestricted;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        if (isExcluded(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = extractToken(request);

        if (token == null || token.isBlank()) {
            log.warn("Access Denied: Missing JWT access token for path='{}', method='{}'",
                    request.getRequestURI(), request.getMethod());
            writeUnauthorizedResponse(response, request.getRequestURI(),
                    "Access token is missing. Please provide a valid JWT access token via cookie or Authorization header.");
            return;
        }

        try {
            Claims claims = jwtService.parseAndValidate(token);

            // Verify that this is an ACCESS token
            String tokenType = claims.get(JwtService.CLAIM_TOKEN_TYPE, String.class);
            if (tokenType != null && !JwtService.TYPE_ACCESS.equalsIgnoreCase(tokenType)) {
                log.warn("Access Denied: Token for path='{}' is not an ACCESS token (type='{}')",
                        request.getRequestURI(), tokenType);
                writeUnauthorizedResponse(response, request.getRequestURI(),
                        "Invalid token type. An ACCESS token is required.");
                return;
            }

            // Wrap request to ensure downstream services receive Authorization header and
            // identity headers
            HeaderMapRequestWrapper wrappedRequest = new HeaderMapRequestWrapper(request);
            String existingAuth = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (existingAuth == null || existingAuth.isBlank()) {
                wrappedRequest.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            }
            if (claims.getSubject() != null) {
                wrappedRequest.addHeader("X-User-Id", claims.getSubject());
            }
            Object role = claims.get(JwtService.CLAIM_ROLE);
            if (role != null) {
                wrappedRequest.addHeader("X-User-Role", role.toString());
            }
            Object userType = claims.get(JwtService.CLAIM_USER_TYPE);
            if (userType != null) {
                wrappedRequest.addHeader("X-User-Type", userType.toString());
            }
            Object username = claims.get("username");
            if (username != null) {
                wrappedRequest.addHeader("X-Username", username.toString());
            }

            filterChain.doFilter(wrappedRequest, response);

        } catch (InvalidTokenException e) {
            log.warn("Access Denied: Invalid JWT access token for path='{}': {}", request.getRequestURI(),
                    e.getMessage());
            writeUnauthorizedResponse(response, request.getRequestURI(), e.getMessage());
        } catch (Exception e) {
            log.warn("Access Denied: Error validating token for path='{}': {}", request.getRequestURI(),
                    e.getMessage());
            writeUnauthorizedResponse(response, request.getRequestURI(), "Invalid access token: " + e.getMessage());
        }
    }

    /**
     * Extracts token first from the Authorization header (Bearer token), then falls
     * back
     * to Cookie (e.g. accessToken).
     */
    public String extractToken(HttpServletRequest request) {
        // 1. Check Authorization header (browser sends token back in Authorization
        // header)
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String bearerToken = authHeader.substring(7).trim();
            if (!bearerToken.isEmpty()) {
                return bearerToken;
            }
        }

        // 2. Fallback to cookies
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            String targetCookieName = jwtProperties != null ? jwtProperties.getCookieName() : "accessToken";
            for (Cookie cookie : cookies) {
                if (cookie != null && cookie.getName() != null) {
                    if (cookie.getName().equalsIgnoreCase(targetCookieName)
                            || "accessToken".equalsIgnoreCase(cookie.getName())
                            || "token".equalsIgnoreCase(cookie.getName())
                            || "jwt".equalsIgnoreCase(cookie.getName())) {
                        if (cookie.getValue() != null && !cookie.getValue().isBlank()) {
                            return cookie.getValue().trim();
                        }
                    }
                }
            }
        }

        return null;
    }

    /**
     * Determines whether the given request is excluded from JWT access token
     * validation.
     * Excluded:
     * - Login (individual /api/auth/login and organization /api/auth/o/login)
     * - Create User (POST /api/users/v1/user, POST /api/users)
     * - Create Organization (POST /api/organizations/v1/organization, POST
     * /api/organizations)
     * - Refresh Token (POST /api/auth/refresh)
     * - Any of API in the OTP services (/api/otp/**, /test/**)
     * - Infrastructure endpoints (OPTIONS preflight, /actuator/**, /health, /error)
     */
    public boolean isExcluded(HttpServletRequest request) {
        String method = request.getMethod();
        String path = request.getRequestURI();

        // 1. CORS Preflight requests
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }

        // 2. Actuator & Health endpoints
        if (path.startsWith("/actuator") || path.contains("/health") || path.equals("/error")) {
            return true;
        }

        // 2b. Eureka endpoints: unrestricted in local/dev/staging, restricted in prod
        if (!eurekaRestricted && (path.equals("/eureka") || path.startsWith("/eureka/")
                || path.equals("/web/eureka") || path.startsWith("/web/eureka/"))) {
            return true;
        }

        // 3. Login endpoints (individual & organization)
        if ("POST".equalsIgnoreCase(method) &&
                (path.equals("/api/auth/login") || path.equals("/api/auth/o/login")
                        || path.startsWith("/api/auth/login/") || path.startsWith("/api/auth/o/login/"))) {
            return true;
        }

        // 4. Refresh token endpoint
        if ("POST".equalsIgnoreCase(method) &&
                (path.equals("/api/auth/refresh") || path.startsWith("/api/auth/refresh/"))) {
            return true;
        }

        // 5. Create user endpoint (POST /api/users/v1/user or POST /api/users)
        if ("POST".equalsIgnoreCase(method) &&
                (path.equals("/api/users/v1/user") || path.equals("/api/users/v1/user/")
                        || path.equals("/api/users") || path.equals("/api/users/"))) {
            return true;
        }

        // 6. Create organization endpoint (POST /api/organizations/v1/organization or
        // POST /api/organizations)
        if ("POST".equalsIgnoreCase(method) &&
                (path.equals("/api/organizations/v1/organization") || path.equals("/api/organizations/v1/organization/")
                        || path.equals("/api/organizations") || path.equals("/api/organizations/"))) {
            return true;
        }

        // 7. Any of API in the OTP services (/api/otp/**, /test/**)
        if (path.startsWith("/api/otp") || path.startsWith("/test/")) {
            return true;
        }

        return false;
    }

    private void writeUnauthorizedResponse(HttpServletResponse response, String path, String message)
            throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        String safeMessage = message != null ? message.replace("\"", "\\\"") : "Unauthorized";
        response.getWriter().write(String.format(
                "{\"timestamp\":\"%s\",\"status\":401,\"error\":\"Unauthorized\",\"message\":\"%s\",\"path\":\"%s\"}",
                Instant.now(),
                safeMessage,
                path));
    }
}
