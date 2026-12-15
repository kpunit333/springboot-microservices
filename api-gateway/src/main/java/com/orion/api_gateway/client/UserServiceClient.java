package com.orion.api_gateway.client;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.orion.api_gateway.client.dto.UserInternalDto;

import lombok.extern.slf4j.Slf4j;

@Component
@Slf4j
public class UserServiceClient {

    private final RestClient restClient;

    public UserServiceClient(RestClient.Builder loadBalancedBuilder) {
        this(loadBalancedBuilder, RestClient.builder(), "lb://user-service");
    }

    @Autowired
    public UserServiceClient(
            @Qualifier("loadBalanced") RestClient.Builder loadBalancedBuilder,
            RestClient.Builder directBuilder,
            @Value("${USER_SERVICE_URI:lb://user-service}") String userServiceUri) {
        boolean useLoadBalancer = userServiceUri == null || userServiceUri.isBlank() || userServiceUri.startsWith("lb://");
        String baseUrl = useLoadBalancer ? "http://user-service" : userServiceUri.trim();
        RestClient.Builder selectedBuilder = useLoadBalancer ? loadBalancedBuilder : directBuilder;
        this.restClient = selectedBuilder.baseUrl(baseUrl).build();
    }

    public Optional<UserInternalDto> getUserByUsername(String username) {
        try {
            UserInternalDto user = restClient.get()
                    .uri("/api/users/internal/v1/user/{username}", username)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (request, response) -> {
                        log.warn("User service returned {} for username: {}", response.getStatusCode(), username);
                    })
                    .body(UserInternalDto.class);

            return Optional.ofNullable(user);
        } catch (Exception e) {
            log.error("Error communicating with user-service for username '{}': {}", username, e.getMessage());
            return Optional.empty();
        }
    }
}
