package com.orion.eureka_server.controller;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/health")
public class HealthController {

    private final Environment environment;

    public HealthController() {
        this(null);
    }

    @Autowired
    public HealthController(Environment environment) {
        this.environment = environment;
    }

    @GetMapping
    @ResponseStatus(HttpStatus.OK)
    public Map<String, Object> health() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("service", "eureka-server");
        status.put("status", "UP");
        status.put("port", resolvePort("8000"));
        status.put("timestamp", OffsetDateTime.now().toString());
        return status;
    }

    private Object resolvePort(String defaultPort) {
        if (environment == null) {
            return Integer.parseInt(defaultPort);
        }
        String portValue = environment.getProperty("local.server.port",
                environment.getProperty("server.port", defaultPort));
        try {
            return Integer.parseInt(portValue);
        } catch (NumberFormatException e) {
            return portValue;
        }
    }
}
