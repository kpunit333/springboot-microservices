package com.orion.api_gateway.controller;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.orion.api_gateway.dto.response.ApiResponse;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

/**
 * Proxies Eureka Server web UI and assets via /web/eureka and /web/eureka/**.
 * Access is controlled by JwtAuthenticationFilter (open in local/dev/staging, restricted in prod).
 */
@RestController
@RequestMapping("/web/eureka")
@Slf4j
public class EurekaWebController {

    private static final String BASE_PATH = "/web/eureka";

    private final RestClient restClient;
    private final String basicAuthHeader;

    @Autowired
    public EurekaWebController(
            RestClient.Builder restClientBuilder,
            @Value("${eureka.web.uri:}") String eurekaWebUri,
            @Value("${eureka.client.service-url.defaultZone:http://localhost:8000/eureka/}") String eurekaServerUrl,
            @Value("${eureka.security.username:${EUREKA_USERNAME:}}") String eurekaUsername,
            @Value("${eureka.security.password:${EUREKA_PASSWORD:}}") String eurekaPassword) {
        String rawTarget = (eurekaWebUri != null && !eurekaWebUri.isBlank()) ? eurekaWebUri.trim() : eurekaServerUrl;
        ParsedTarget target = parseTarget(rawTarget, eurekaUsername, eurekaPassword);
        this.restClient = restClientBuilder.baseUrl(target.baseUrl()).build();
        this.basicAuthHeader = target.basicAuthHeader();
    }

    @GetMapping({ "", "/", "/**" })
    public ResponseEntity<?> proxyEurekaWeb(HttpServletRequest request) {
        String upstreamPath = buildUpstreamPath(request);
        log.debug("Proxying {} to Eureka upstream path: {}", request.getRequestURI(), upstreamPath);

        try {
            RestClient.RequestHeadersSpec<?> spec = restClient.get().uri(upstreamPath);
            String accept = request.getHeader(HttpHeaders.ACCEPT);
            if (accept != null && !accept.isBlank()) {
                spec = spec.header(HttpHeaders.ACCEPT, accept);
            }
            if (basicAuthHeader != null) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, basicAuthHeader);
            }

            ResponseEntity<byte[]> upstreamResponse = spec.retrieve().toEntity(byte[].class);
            HttpHeaders responseHeaders = new HttpHeaders();
            MediaType contentType = upstreamResponse.getHeaders().getContentType();
            if (contentType != null) {
                responseHeaders.setContentType(contentType);
            }

            byte[] body = upstreamResponse.getBody();
            if (body != null && contentType != null && MediaType.TEXT_HTML.isCompatibleWith(contentType)) {
                String html = new String(body, StandardCharsets.UTF_8);
                html = rewriteHtmlPaths(html);
                body = html.getBytes(StandardCharsets.UTF_8);
            }

            return ResponseEntity.status(upstreamResponse.getStatusCode())
                    .headers(responseHeaders)
                    .body(body);
        } catch (RestClientResponseException ex) {
            log.warn("Eureka server returned status {} for {}", ex.getStatusCode(), upstreamPath);
            HttpHeaders errorHeaders = new HttpHeaders();
            if (ex.getResponseHeaders() != null && ex.getResponseHeaders().getContentType() != null) {
                errorHeaders.setContentType(ex.getResponseHeaders().getContentType());
            }
            return ResponseEntity.status(ex.getStatusCode())
                    .headers(errorHeaders)
                    .body(ex.getResponseBodyAsByteArray());
        } catch (Exception ex) {
            log.error("Failed to reach Eureka server at upstream path '{}': {}", upstreamPath, ex.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ApiResponse.error("Eureka server is currently unavailable"));
        }
    }

    String buildUpstreamPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String suffix = uri.startsWith(BASE_PATH) ? uri.substring(BASE_PATH.length()) : uri;
        if (suffix.isEmpty()) {
            suffix = "/";
        }
        String query = request.getQueryString();
        return (query != null && !query.isBlank()) ? suffix + "?" + query : suffix;
    }

    String rewriteHtmlPaths(String html) {
        return html
                .replace("<base href=\"/\">", "<base href=\"/web/eureka/\">")
                .replace("href=\"/lastn", "href=\"/web/eureka/lastn")
                .replace("href=\"/\"", "href=\"/web/eureka\"");
    }

    static ParsedTarget parseTarget(String rawUrl, String username, String password) {
        String candidate = (rawUrl == null || rawUrl.isBlank()) ? "http://localhost:8000" : rawUrl.trim();
        URI uri = URI.create(candidate);

        String path = uri.getPath() != null ? uri.getPath() : "";
        if (path.endsWith("/eureka/")) {
            path = path.substring(0, path.length() - "/eureka/".length());
        } else if (path.endsWith("/eureka")) {
            path = path.substring(0, path.length() - "/eureka".length());
        }
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }

        StringBuilder baseUrl = new StringBuilder();
        baseUrl.append(uri.getScheme()).append("://").append(uri.getHost());
        if (uri.getPort() > 0) {
            baseUrl.append(":").append(uri.getPort());
        }
        baseUrl.append(path);

        String authHeader = null;
        if (username != null && !username.isBlank() && password != null && !password.isBlank()) {
            String rawCreds = username.trim() + ":" + password;
            authHeader = "Basic " + Base64.getEncoder().encodeToString(rawCreds.getBytes(StandardCharsets.UTF_8));
        } else if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            authHeader = "Basic " + Base64.getEncoder().encodeToString(uri.getUserInfo().getBytes(StandardCharsets.UTF_8));
        }

        return new ParsedTarget(baseUrl.toString(), authHeader);
    }

    record ParsedTarget(String baseUrl, String basicAuthHeader) {
    }
}
