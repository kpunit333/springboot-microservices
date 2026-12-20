package com.orion.api_gateway.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.netflix.appinfo.ApplicationInfoManager;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.discovery.EurekaClient;
import com.netflix.discovery.shared.Application;

class KeepAliveSchedulerTest {

    @Test
    void parseEurekaHealthTarget_stripsEurekaPathAndBuildsBasicAuth() {
        KeepAliveScheduler.EurekaTarget target = KeepAliveScheduler.parseEurekaHealthTarget(
                "https://orion-services.vercel.app/eureka/", "admin", "secret");

        assertNotNull(target);
        assertEquals("orion-services.vercel.app", target.host());
        assertEquals("https://orion-services.vercel.app/health", target.healthUrl());
        assertNotNull(target.authHeader());
        assertTrue(target.authHeader().startsWith("Basic "));
    }

    @Test
    void normalizeHealthUrl_ignoresLbAndPrependsHttpsForBareHosts() {
        assertNull(KeepAliveScheduler.normalizeHealthUrl("lb://organization-service", "/actuator/health"));
        assertEquals("https://my-app.onrender.com/actuator/health",
                KeepAliveScheduler.normalizeHealthUrl("my-app.onrender.com", "/actuator/health"));
        assertEquals("https://gateway.vercel.app/health",
                KeepAliveScheduler.normalizeHealthUrl("https://gateway.vercel.app/", "/health"));
    }

    @Test
    void keepAlive_pingsEurekaSelfTargetsAndDiscoveryInstances() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        DiscoveryClient discoveryClient = mock(DiscoveryClient.class);
        when(discoveryClient.getServices()).thenReturn(List.of("organization-service"));
        when(discoveryClient.getInstances("organization-service")).thenReturn(List.of(
                new DefaultServiceInstance("org-1", "organization-service", "org.onrender.com", 443, true)));

        server.expect(requestTo("https://eureka.example.com/health"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz"))
                .andRespond(withSuccess());
        server.expect(requestTo("https://gateway.example.com/health"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess());
        server.expect(requestTo("https://user.example.com/actuator/health"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess());
        server.expect(requestTo("https://org.onrender.com:443/actuator/health"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess());

        KeepAliveScheduler scheduler = new KeepAliveScheduler(
                builder.build(),
                discoveryClient,
                null,
                "api-gateway",
                "gateway.example.com",
                "https://eureka.example.com/eureka/",
                "user",
                "pass",
                "",
                List.of("lb://organization-service", "https://user.example.com"));

        Set<String> targets = scheduler.collectTargetUrls();
        assertTrue(targets.contains("https://gateway.example.com/health"));
        assertTrue(targets.contains("https://user.example.com/actuator/health"));
        assertTrue(targets.contains("https://org.onrender.com:443/actuator/health"));

        scheduler.keepAlive();
        server.verify();
    }

    @Test
    void verifyAndHealEurekaRegistration_refreshesStatusWhenMissing() {
        EurekaClient eurekaClient = mock(EurekaClient.class);
        ApplicationInfoManager infoManager = mock(ApplicationInfoManager.class);
        InstanceInfo localInfo = InstanceInfo.Builder.newBuilder()
                .setAppName("API-GATEWAY")
                .setInstanceId("api-gateway:5000:abc")
                .build();

        when(eurekaClient.getApplicationInfoManager()).thenReturn(infoManager);
        when(infoManager.getInfo()).thenReturn(localInfo);
        when(eurekaClient.getApplication("API-GATEWAY")).thenReturn(new Application("API-GATEWAY"));

        KeepAliveScheduler scheduler = new KeepAliveScheduler(
                RestClient.builder().build(),
                null,
                eurekaClient,
                "api-gateway",
                "",
                "http://localhost:8000/eureka/",
                "",
                "",
                "",
                List.of());

        scheduler.verifyAndHealEurekaRegistration();

        verify(infoManager).setInstanceStatus(InstanceInfo.InstanceStatus.STARTING);
        verify(infoManager).setInstanceStatus(InstanceInfo.InstanceStatus.UP);
    }

    @Test
    void verifyAndHealEurekaRegistration_noOpWhenAlreadyRegistered() {
        EurekaClient eurekaClient = mock(EurekaClient.class);
        ApplicationInfoManager infoManager = mock(ApplicationInfoManager.class);
        InstanceInfo localInfo = InstanceInfo.Builder.newBuilder()
                .setAppName("API-GATEWAY")
                .setInstanceId("api-gateway:5000:abc")
                .build();
        Application app = new Application("API-GATEWAY");
        app.addInstance(localInfo);

        when(eurekaClient.getApplicationInfoManager()).thenReturn(infoManager);
        when(infoManager.getInfo()).thenReturn(localInfo);
        when(eurekaClient.getApplication("API-GATEWAY")).thenReturn(app);

        KeepAliveScheduler scheduler = new KeepAliveScheduler(
                RestClient.builder().build(),
                null,
                eurekaClient,
                "api-gateway",
                "",
                "http://localhost:8000/eureka/",
                "",
                "",
                "",
                List.of());

        scheduler.verifyAndHealEurekaRegistration();

        verify(infoManager, never()).setInstanceStatus(InstanceInfo.InstanceStatus.UP);
    }
}
