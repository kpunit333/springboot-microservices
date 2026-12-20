package com.orion.api_gateway.config;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.Request;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.core.env.Environment;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

/**
 * Wraps the Eureka-backed {@link ServiceInstanceListSupplier} so that if Eureka temporarily
 * returns an empty instance list (e.g. after a registry restart), LoadBalancer falls back to
 * configured service fallback URLs or recently observed instances rather than failing immediately.
 */
@Slf4j
public class ResilientServiceInstanceListSupplier implements ServiceInstanceListSupplier {

    private static final Duration CACHE_TTL = Duration.ofMinutes(15);

    private static final Map<String, String> FALLBACK_ENV_KEYS = Map.of(
            "user-service", "USER_SERVICE_FALLBACK_URL",
            "organization-service", "ORGANIZATION_SERVICE_FALLBACK_URL",
            "otp-service", "OTP_SERVICE_FALLBACK_URL",
            "notification-service", "NOTIFICATION_SERVICE_FALLBACK_URL");

    private final ServiceInstanceListSupplier delegate;
    private final Environment environment;
    private final Map<String, CachedEntry> lastKnownCache = new ConcurrentHashMap<>();

    public ResilientServiceInstanceListSupplier(ServiceInstanceListSupplier delegate, Environment environment) {
        this.delegate = delegate;
        this.environment = environment;
    }

    @Override
    public String getServiceId() {
        return delegate.getServiceId();
    }

    @Override
    public Flux<List<ServiceInstance>> get() {
        return delegate.get().map(this::resolveWithFallback);
    }

    @Override
    public Flux<List<ServiceInstance>> get(Request request) {
        return delegate.get(request).map(this::resolveWithFallback);
    }

    List<ServiceInstance> resolveWithFallback(List<ServiceInstance> liveInstances) {
        String serviceId = getServiceId();
        if (liveInstances != null && !liveInstances.isEmpty()) {
            lastKnownCache.put(serviceId, new CachedEntry(List.copyOf(liveInstances), Instant.now()));
            return liveInstances;
        }

        ServiceInstance configuredFallback = resolveConfiguredFallbackInstance(serviceId);
        if (configuredFallback != null) {
            log.warn("No live Eureka instances for '{}'; using configured fallback URI {}",
                    serviceId, configuredFallback.getUri());
            return List.of(configuredFallback);
        }

        CachedEntry cached = lastKnownCache.get(serviceId);
        if (cached != null && cached.recordedAt().plus(CACHE_TTL).isAfter(Instant.now())) {
            log.warn("No live Eureka instances for '{}'; falling back to {} cached instance(s)",
                    serviceId, cached.instances().size());
            return cached.instances();
        }

        return List.of();
    }

    ServiceInstance resolveConfiguredFallbackInstance(String serviceId) {
        if (environment == null || serviceId == null) {
            return null;
        }
        String key = FALLBACK_ENV_KEYS.get(serviceId.toLowerCase(Locale.ROOT));
        if (key == null) {
            return null;
        }
        String rawUrl = environment.getProperty(key);
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.startsWith("lb://")) {
            return null;
        }
        String normalized = rawUrl.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "https://" + normalized;
        }
        try {
            URI uri = URI.create(normalized);
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            boolean secure = "https".equalsIgnoreCase(uri.getScheme());
            int port = uri.getPort() > 0 ? uri.getPort() : (secure ? 443 : 80);
            return new DefaultServiceInstance(
                    serviceId + "-fallback",
                    serviceId,
                    uri.getHost(),
                    port,
                    secure);
        } catch (Exception ex) {
            log.warn("Invalid fallback URL '{}' for {}: {}", rawUrl, serviceId, ex.getMessage());
            return null;
        }
    }

    static void clearSharedStateForTest() {
        // Instance-scoped cache; helper placeholder if needed later
    }

    record CachedEntry(List<ServiceInstance> instances, Instant recordedAt) {
    }
}
