package com.orion.eureka_server.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableWebSecurity
public class EurekaSecurityConfig {

    @Value("${eureka.security.enabled:false}")
    private boolean securityEnabled;

    @Value("${eureka.security.username:}")
    private String username;

    @Value("${eureka.security.password:}")
    private String password;

    @Bean
    public SecurityFilterChain eurekaSecurityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(csrf -> csrf.disable());

        if (securityEnabled) {
            http.authorizeHttpRequests(auth -> auth
                    .requestMatchers("/health", "/actuator/health", "/actuator/info").permitAll()
                    .anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults());
        } else {
            http.authorizeHttpRequests(auth -> auth
                    .anyRequest().permitAll());
        }

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(PasswordEncoder passwordEncoder) {
        if (securityEnabled) {
            if (username == null || username.isBlank() || password == null || password.isBlank()) {
                throw new IllegalStateException(
                        "EUREKA_USERNAME and EUREKA_PASSWORD must be configured when eureka.security.enabled=true");
            }
            return new InMemoryUserDetailsManager(
                    User.withUsername(username.trim())
                            .password(passwordEncoder.encode(password))
                            .roles("EUREKA_ADMIN")
                            .build());
        }

        if (username != null && !username.isBlank() && password != null && !password.isBlank()) {
            return new InMemoryUserDetailsManager(
                    User.withUsername(username.trim())
                            .password(passwordEncoder.encode(password))
                            .roles("EUREKA_ADMIN")
                            .build());
        }

        return new InMemoryUserDetailsManager();
    }
}
