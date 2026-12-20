package com.orion.eureka_server.service;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.netflix.appinfo.InstanceInfo;
import com.netflix.discovery.shared.Application;
import com.netflix.eureka.EurekaServerContext;
import com.netflix.eureka.EurekaServerContextHolder;
import com.netflix.eureka.registry.PeerAwareInstanceRegistry;

/**
 * Periodically pings the Eureka server's own public URL, registered client instances,
 * and configured target URLs in staging/prod so cloud containers remain active.
 */
@Component
@ConditionalOnProperty(name = "keepalive.enabled", havingValue = "true")
public class KeepAliveScheduler {

    private static final Logger log = LoggerFactory.getLogger(KeepAliveScheduler.class);

    private final RestClient restClient;
    private final String selfUrl;
    private final String eurekaHostname;
    private final String extraTargets;

    @Autowired
    public KeepAliveScheduler(
            @Value("${keepalive.self-url:}") String selfUrl,
            @Value("${eureka.instance.hostname:localhost}") String eurekaHostname,
            @Value("${keepalive.targets:}") String extraTargets) {
        this(buildDefaultRestClient(), selfUrl, eurekaHostname, extraTargets);
    }

    KeepAliveScheduler(
            RestClient restClient,
            String selfUrl,
            String eurekaHostname,
            String extraTargets) {
        this.restClient = restClient;
        this.selfUrl = selfUrl;
        this.eurekaHostname = eurekaHostname;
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
        Set<String> targets = collectTargetUrls();
        if (targets.isEmpty()) {
            log.debug("Keep-alive tick: no external targets configured");
            return;
        }
        for (String url : targets) {
            pingUrl(url);
        }
    }

    Set<String> collectTargetUrls() {
        Set<String> urls = new LinkedHashSet<>();

        String resolvedSelf = normalizeHealthUrl(selfUrl, "/health");
        if (resolvedSelf != null) {
            urls.add(resolvedSelf);
        } else if (eurekaHostname != null && !eurekaHostname.isBlank()
                && !"localhost".equalsIgnoreCase(eurekaHostname.trim())
                && !"127.0.0.1".equals(eurekaHostname.trim())) {
            String hostUrl = normalizeHealthUrl(eurekaHostname, "/health");
            if (hostUrl != null) {
                urls.add(hostUrl);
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

        collectRegisteredInstanceHealthUrls(urls);
        return urls;
    }

    void collectRegisteredInstanceHealthUrls(Set<String> urls) {
        try {
            EurekaServerContext serverContext = EurekaServerContextHolder.getInstance().getServerContext();
            if (serverContext == null) {
                return;
            }
            PeerAwareInstanceRegistry registry = serverContext.getRegistry();
            if (registry == null || registry.getApplications() == null) {
                return;
            }
            for (Application app : registry.getApplications().getRegisteredApplications()) {
                for (InstanceInfo instance : app.getInstances()) {
                    String healthUrl = instance.getHealthCheckUrl();
                    if (healthUrl == null || healthUrl.isBlank()) {
                        healthUrl = instance.getHomePageUrl();
                    }
                    if (healthUrl != null && !healthUrl.isBlank() && !isLocalAddress(healthUrl)) {
                        String normalized = normalizeHealthUrl(healthUrl, "/actuator/health");
                        if (normalized != null) {
                            urls.add(normalized);
                        }
                    }
                }
            }
        } catch (Exception ex) {
            log.debug("Could not collect registered instance URLs during keep-alive: {}", ex.getMessage());
        }
    }

    void pingUrl(String url) {
        try {
            restClient.get().uri(url).retrieve().toBodilessEntity();
            log.debug("Keep-alive ping succeeded: {}", url);
        } catch (Exception ex) {
            log.warn("Keep-alive ping failed for {}: {}", url, ex.getMessage());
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

    private static boolean isLocalAddress(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null || "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
        } catch (Exception ex) {
            return true;
        }
    }
}
