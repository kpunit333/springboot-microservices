package com.orion.api_gateway.service;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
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
 * Keeps API Gateway, Eureka Server, and downstream microservices active in cloud staging/prod
 * environments by periodically pinging health endpoints and healing Eureka registration if lost.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "keepalive.enabled", havingValue = "true")
public class KeepAliveScheduler {

    private final RestClient restClient;
    private final DiscoveryClient discoveryClient;
    private final EurekaClient eurekaClient;
    private final String applicationName;
    private final String selfUrl;
    private final String eurekaServerUrl;
    private final String eurekaUsername;
    private final String eurekaPassword;
    private final String extraTargets;
    private final List<String> configuredServiceUris;

    @Autowired
    public KeepAliveScheduler(
            ObjectProvider<DiscoveryClient> discoveryClientProvider,
            ObjectProvider<EurekaClient> eurekaClientProvider,
            @Value("${spring.application.name:api-gateway}") String applicationName,
            @Value("${keepalive.self-url:}") String selfUrl,
            @Value("${eureka.client.service-url.defaultZone:http://localhost:8000/eureka/}") String eurekaServerUrl,
            @Value("${eureka.security.username:${EUREKA_USERNAME:}}") String eurekaUsername,
            @Value("${eureka.security.password:${EUREKA_PASSWORD:}}") String eurekaPassword,
            @Value("${keepalive.targets:}") String extraTargets,
            @Value("${USER_SERVICE_URI:}") String userServiceUri,
            @Value("${ORGANIZATION_SERVICE_URI:}") String organizationServiceUri,
            @Value("${OTP_SERVICE_URI:}") String otpServiceUri,
            @Value("${NOTIFICATION_SERVICE_URI:}") String notificationServiceUri,
            @Value("${USER_SERVICE_FALLBACK_URL:}") String userFallbackUrl,
            @Value("${ORGANIZATION_SERVICE_FALLBACK_URL:}") String orgFallbackUrl,
            @Value("${OTP_SERVICE_FALLBACK_URL:}") String otpFallbackUrl,
            @Value("${NOTIFICATION_SERVICE_FALLBACK_URL:}") String notificationFallbackUrl) {
        this(
                buildDefaultRestClient(),
                discoveryClientProvider.getIfAvailable(),
                eurekaClientProvider.getIfAvailable(),
                applicationName,
                selfUrl,
                eurekaServerUrl,
                eurekaUsername,
                eurekaPassword,
                extraTargets,
                List.of(
                        userServiceUri, organizationServiceUri, otpServiceUri, notificationServiceUri,
                        userFallbackUrl, orgFallbackUrl, otpFallbackUrl, notificationFallbackUrl));
    }

    KeepAliveScheduler(
            RestClient restClient,
            DiscoveryClient discoveryClient,
            EurekaClient eurekaClient,
            String applicationName,
            String selfUrl,
            String eurekaServerUrl,
            String eurekaUsername,
            String eurekaPassword,
            String extraTargets,
            List<String> configuredServiceUris) {
        this.restClient = restClient;
        this.discoveryClient = discoveryClient;
        this.eurekaClient = eurekaClient;
        this.applicationName = applicationName;
        this.selfUrl = selfUrl;
        this.eurekaServerUrl = eurekaServerUrl;
        this.eurekaUsername = eurekaUsername;
        this.eurekaPassword = eurekaPassword;
        this.extraTargets = extraTargets;
        this.configuredServiceUris = configuredServiceUris != null ? configuredServiceUris : List.of();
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

        Set<String> targets = collectTargetUrls();
        for (String url : targets) {
            pingUrl(url, null);
        }

        verifyAndHealEurekaRegistration();
    }

    Set<String> collectTargetUrls() {
        Set<String> urls = new LinkedHashSet<>();

        String resolvedSelf = normalizeHealthUrl(selfUrl, "/health");
        if (resolvedSelf != null) {
            urls.add(resolvedSelf);
        }

        for (String serviceUri : configuredServiceUris) {
            String normalized = normalizeHealthUrl(serviceUri, "/actuator/health");
            if (normalized != null) {
                urls.add(normalized);
            }
        }

        if (extraTargets != null && !extraTargets.isBlank()) {
            for (String raw : extraTargets.split(",")) {
                String normalized = normalizeHealthUrl(raw, "/actuator/health");
                if (normalized != null) {
                    urls.add(normalized);
                }
            }
        }

        if (discoveryClient != null) {
            try {
                for (String serviceId : discoveryClient.getServices()) {
                    List<ServiceInstance> instances = discoveryClient.getInstances(serviceId);
                    if (instances == null) {
                        continue;
                    }
                    for (ServiceInstance instance : instances) {
                        if (instance.getUri() != null && !isLocalHost(instance.getHost())) {
                            String base = instance.getUri().toString();
                            String normalized = normalizeHealthUrl(base, "/actuator/health");
                            if (normalized != null) {
                                urls.add(normalized);
                            }
                        }
                    }
                }
            } catch (Exception ex) {
                log.debug("Could not enumerate DiscoveryClient instances for keep-alive: {}", ex.getMessage());
            }
        }

        return urls;
    }

    void pingEurekaHealth() {
        EurekaTarget target = parseEurekaHealthTarget(eurekaServerUrl, eurekaUsername, eurekaPassword);
        if (target == null || isLocalHost(target.host())) {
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

    static EurekaTarget parseEurekaHealthTarget(String rawUrl, String username, String password) {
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
            if (username != null && !username.isBlank() && password != null && !password.isBlank()) {
                String raw = username.trim() + ":" + password;
                authHeader = "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
            } else if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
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

    private static boolean isLocalHost(String host) {
        return host == null || "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
    }

    record EurekaTarget(String host, String healthUrl, String authHeader) {
    }
}
