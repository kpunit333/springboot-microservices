package com.orion.otp_service.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import lombok.Getter;

@Getter
@Configuration
public class OtpProperties {

    @Value("${upstash.redis.rest.url:}")
    private String upstashRedisRestUrl;

    @Value("${upstash.redis.rest.token:}")
    private String upstashRedisRestToken;

    @Value("${otp.ttl.seconds:300}")
    private long ttlSeconds;

    @Value("${otp.validation.project-purpose.enabled:true}")
    private boolean validationEnabled;

    @Value("${otp.validation.strict:false}")
    private boolean validationStrict;
}
