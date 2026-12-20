package com.orion.api_gateway.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.mock.env.MockEnvironment;

import reactor.core.publisher.Flux;

class ResilientServiceInstanceListSupplierTest {

    @Test
    void returnsFallbackUrlWhenEurekaReturnsEmptyAndFallbackConfigured() {
        ServiceInstanceListSupplier delegate = mock(ServiceInstanceListSupplier.class);
        when(delegate.getServiceId()).thenReturn("organization-service");
        when(delegate.get()).thenReturn(Flux.just(List.of()));

        MockEnvironment env = new MockEnvironment()
                .withProperty("ORGANIZATION_SERVICE_FALLBACK_URL", "orion-organization-service.onrender.com");

        ResilientServiceInstanceListSupplier supplier = new ResilientServiceInstanceListSupplier(delegate, env);
        List<ServiceInstance> result = supplier.get().blockFirst();

        assertEquals(1, result.size());
        assertEquals("orion-organization-service.onrender.com", result.get(0).getHost());
        assertEquals(443, result.get(0).getPort());
        assertTrue(result.get(0).isSecure());
    }

    @Test
    void fallsBackToLastKnownCachedInstancesWhenEurekaDropsRegistry() {
        ServiceInstanceListSupplier delegate = mock(ServiceInstanceListSupplier.class);
        ServiceInstance liveInstance = new DefaultServiceInstance(
                "org-1", "organization-service", "10.0.0.12", 5502, false);

        when(delegate.getServiceId()).thenReturn("organization-service");
        when(delegate.get())
                .thenReturn(Flux.just(List.of(liveInstance)))
                .thenReturn(Flux.just(List.of()));

        ResilientServiceInstanceListSupplier supplier =
                new ResilientServiceInstanceListSupplier(delegate, new MockEnvironment());

        List<ServiceInstance> firstCall = supplier.get().blockFirst();
        assertEquals(1, firstCall.size());
        assertEquals("10.0.0.12", firstCall.get(0).getHost());

        List<ServiceInstance> secondCall = supplier.get().blockFirst();
        assertEquals(1, secondCall.size());
        assertEquals("10.0.0.12", secondCall.get(0).getHost());
    }
}
