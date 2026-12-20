package com.orion.api_gateway.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

class HeaderMapRequestWrapperTest {

    @Test
    void getHeaderNames_deduplicatesHeadersCaseInsensitively() {
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        servletRequest.addHeader("authorization", "Bearer old");

        HeaderMapRequestWrapper wrapper = new HeaderMapRequestWrapper(servletRequest);
        wrapper.addHeader(HttpHeaders.AUTHORIZATION, "Bearer new-token");
        wrapper.addHeader("X-User-Id", "42");

        List<String> names = Collections.list(wrapper.getHeaderNames());
        long authCount = names.stream().filter(n -> n.equalsIgnoreCase(HttpHeaders.AUTHORIZATION)).count();

        assertEquals(1, authCount);
        assertEquals("Bearer new-token", wrapper.getHeader(HttpHeaders.AUTHORIZATION));
        assertEquals("42", wrapper.getHeader("x-user-id"));
    }
}
