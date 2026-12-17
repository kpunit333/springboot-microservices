package com.orion.api_gateway.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

class EurekaWebControllerTest {

    @Test
    void parseTargetStripsEurekaSuffixAndBuildsBasicAuth() {
        EurekaWebController.ParsedTarget local = EurekaWebController.parseTarget(
                "http://localhost:8000/eureka/", "", "");
        assertEquals("http://localhost:8000", local.baseUrl());
        assertNull(local.basicAuthHeader());

        EurekaWebController.ParsedTarget prod = EurekaWebController.parseTarget(
                "https://orion-services.vercel.app/eureka/", "orion-eureka", "secret123");
        assertEquals("https://orion-services.vercel.app", prod.baseUrl());
        assertNotNull(prod.basicAuthHeader());
        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("orion-eureka:secret123".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, prod.basicAuthHeader());
    }

    @Test
    void proxyEurekaWebRewritesHtmlAndForwardsBasicAuth() throws Exception {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        String eurekaHtml = "<html><head><base href=\"/\"></head><body>"
                + "<a href=\"/\">Home</a><a href=\"/lastn\">Last N</a></body></html>";
        String expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString("admin:pass".getBytes(StandardCharsets.UTF_8));

        server.expect(requestTo("http://localhost:8000/"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, expectedAuth))
                .andRespond(withSuccess(eurekaHtml, MediaType.TEXT_HTML));

        EurekaWebController controller = new EurekaWebController(
                builder, "", "http://localhost:8000/eureka/", "admin", "pass");
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        String responseBody = mockMvc.perform(get("/web/eureka"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertTrue(responseBody.contains("<base href=\"/web/eureka/\">"));
        assertTrue(responseBody.contains("href=\"/web/eureka\""));
        assertTrue(responseBody.contains("href=\"/web/eureka/lastn\""));
        server.verify();
    }
}
