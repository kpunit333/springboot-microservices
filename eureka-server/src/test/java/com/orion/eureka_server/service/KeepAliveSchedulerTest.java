package com.orion.eureka_server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class KeepAliveSchedulerTest {

    @Test
    void collectTargetUrls_normalizesHostnameAndExtraTargets() {
        KeepAliveScheduler scheduler = new KeepAliveScheduler(
                RestClient.builder().build(),
                "",
                "eureka-azure.vercel.app",
                "https://api-gateway.onrender.com,organization-service.onrender.com");

        Set<String> urls = scheduler.collectTargetUrls();

        assertTrue(urls.contains("https://eureka-azure.vercel.app/health"));
        assertTrue(urls.contains("https://api-gateway.onrender.com/actuator/health"));
        assertTrue(urls.contains("https://organization-service.onrender.com/actuator/health"));
        assertNull(KeepAliveScheduler.normalizeHealthUrl("lb://user-service", "/actuator/health"));
    }

    @Test
    void keepAlive_pingsAllCollectedTargets() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://eureka.onrender.com/health"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess());
        server.expect(requestTo("https://gateway.onrender.com/actuator/health"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess());

        KeepAliveScheduler scheduler = new KeepAliveScheduler(
                builder.build(),
                "https://eureka.onrender.com",
                "localhost",
                "https://gateway.onrender.com");

        assertEquals(2, scheduler.collectTargetUrls().size());
        scheduler.keepAlive();
        server.verify();
    }
}
