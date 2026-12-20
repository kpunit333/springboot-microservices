package com.orion.organization_service.service;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.netflix.appinfo.ApplicationInfoManager;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.discovery.EurekaClient;
import com.netflix.discovery.shared.Application;

import lombok.extern.slf4j.Slf4j;

/**
 * Periodically pings this service's external health endpoint, Eureka Server, and configured targets
 * in cloud staging/prod environments, and re-triggers Eureka UP registration if missing.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "keepalive.enabled", havingValue = "true")
public class KeepAliveScheduler {

    private final RestClient restClient;
    private final EurekaClient eurekaClient;
    private final String applicationName;
    private final String selfUrl;
    private final String selfHealthPath;
    private final String eurekaServerUrl;
    private final String extraTargets;

    @Autowired
    public KeepAliveScheduler(
            ObjectProvider<EurekaClient> eurekaClientProvider,
            @Value("${spring.application.name:organization-service}") String applicationName,
            @Value("${keepalive.self-url:}") String selfUrl,
            @Value("${keepalive.self-health-path:/api/organizations/health}") String selfHealthPath,
            @Value("${eureka.client.service-url.defaultZone:http://localhost:8000/eureka/}") String eurekaServerUrl,
            @Value("${keepalive.targets:}") String extraTargets) {
        this(buildDefaultRestClient(), eurekaClientProvider.getIfAvailable(),
                applicationName, selfUrl, selfHealthPath, eurekaServerUrl, extraTargets);
    }

    KeepAliveScheduler(
            RestClient restClient,
            EurekaClient eurekaClient,
            String applicationName,
            String selfUrl,
            String selfHealthPath,
            String eurekaServerUrl,
            String extraTargets) {
        this.restClient = restClient;
        this.eurekaClient = eurekaClient;
        this.applicationName = applicationName;
        this.selfUrl = selfUrl;
        this.selfHealthPath = selfHealthPath;
        this.eurekaServerUrl = eurekaServerUrl;
        this.extraTargets = extraTargets;
    }

    private static RestClient buildDefaultRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(15).toMillis());
        return RestClient.builder().requestFactory(factory).build();
    }

    @Scheduled(
            fixedDelayString = "${keepalive.interval-ms:240000}",
            initialDelayString = "${keepalive.initial-delay-ms:60000}")
    public void keepAlive() {
        pingEurekaHealth();

        for (String url : collectTargetUrls()) {
            pingUrl(url, null);
        }

        verifyAndHealEurekaRegistration();
    }

    Set<String> collectTargetUrls() {
        Set<String> urls = new LinkedHashSet<>();
        String resolvedSelf = normalizeHealthUrl(selfUrl, selfHealthPath);
        if (resolvedSelf != null) {
            urls.add(resolvedSelf);
        }
        if (extraTargets != null && !extraTargets.isBlank()) {
            for (String raw : extraTargets.split(",")) {
                String normalized = normalizeHealthUrl(raw, "/actuator/health");
                if (normalized != null) {
                    urls.add(normalized);
                }
            }
        }
        return urls;
    }

    void pingEurekaHealth() {
        EurekaTarget target = parseEurekaHealthTarget(eurekaServerUrl);
        if (target == null || "localhost".equalsIgnoreCase(target.host()) || "127.0.0.1".equals(target.host())) {
            return;
        }
        pingUrl(target.healthUrl(), target.authHeader());
    }

    void verifyAndHealEurekaRegistration() {
        if (eurekaClient == null) {
            return;
        }
        try {
            ApplicationInfoManager infoManager = eurekaClient.getApplicationInfoManager();
            if (infoManager == null || infoManager.getInfo() == null) {
                return;
            }
            InstanceInfo localInfo = infoManager.getInfo();
            String appName = applicationName != null ? applicationName.toUpperCase() : localInfo.getAppName();
            Application registeredApp = eurekaClient.getApplication(appName);
            boolean registered = registeredApp != null && registeredApp.getInstances().stream()
                    .anyMatch(inst -> localInfo.getInstanceId().equals(inst.getInstanceId()));
            if (!registered) {
                log.warn("Service '{}' instance '{}' not found in Eureka registry; refreshing UP status",
                        appName, localInfo.getInstanceId());
                infoManager.setInstanceStatus(InstanceInfo.InstanceStatus.STARTING);
                infoManager.setInstanceStatus(InstanceInfo.InstanceStatus.UP);
            }
        } catch (Exception ex) {
            log.debug("Could not verify/heal Eureka registration: {}", ex.getMessage());
        }
    }

    void pingUrl(String url, String authHeader) {
        try {
            RestClient.RequestHeadersSpec<?> spec = restClient.get().uri(url);
            if (authHeader != null && !authHeader.isBlank()) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, authHeader);
            }
            spec.retrieve().toBodilessEntity();
            log.debug("Keep-alive ping succeeded: {}", url);
        } catch (Exception ex) {
            log.warn("Keep-alive ping failed for {}: {}", url, ex.getMessage());
        }
    }

    static EurekaTarget parseEurekaHealthTarget(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            String path = uri.getPath() != null ? uri.getPath() : "";
            if (path.endsWith("/eureka/")) {
                path = path.substring(0, path.length() - "/eureka/".length());
            } else if (path.endsWith("/eureka")) {
                path = path.substring(0, path.length() - "/eureka".length());
            }
            if (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            StringBuilder healthUrl = new StringBuilder();
            healthUrl.append(uri.getScheme()).append("://").append(uri.getHost());
            if (uri.getPort() > 0) {
                healthUrl.append(":").append(uri.getPort());
            }
            healthUrl.append(path).append("/health");

            String authHeader = null;
            if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
                authHeader = "Basic " + Base64.getEncoder().encodeToString(uri.getUserInfo().getBytes(StandardCharsets.UTF_8));
            }
            return new EurekaTarget(uri.getHost(), healthUrl.toString(), authHeader);
        } catch (Exception ex) {
            return null;
        }
    }

    static String normalizeHealthUrl(String rawUrl, String defaultHealthPath) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String candidate = rawUrl.trim();
        if (candidate.startsWith("lb://")) {
            return null;
        }
        if (!candidate.startsWith("http://") && !candidate.startsWith("https://")) {
            candidate = "https://" + candidate;
        }
        try {
            URI uri = URI.create(candidate);
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            String path = uri.getPath();
            if (path == null || path.isBlank() || "/".equals(path)) {
                String base = candidate.endsWith("/") ? candidate.substring(0, candidate.length() - 1) : candidate;
                return base + defaultHealthPath;
            }
            return candidate;
        } catch (Exception ex) {
            return null;
        }
    }

    record EurekaTarget(String host, String healthUrl, String authHeader) {
    }
}
