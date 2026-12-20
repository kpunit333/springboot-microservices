package com.orion.api_gateway.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * LoadBalancer child-context configuration (intentionally NOT annotated with @Configuration
 * so it is only loaded per service client by @LoadBalancerClients).
 */
public class ResilientLoadBalancerConfig {

    @Bean
    @ConditionalOnBean(DiscoveryClient.class)
    public ServiceInstanceListSupplier discoveryClientServiceInstanceListSupplier(
            ConfigurableApplicationContext context) {
        ServiceInstanceListSupplier delegate = ServiceInstanceListSupplier.builder()
                .withBlockingDiscoveryClient()
                .build(context);
        return new ResilientServiceInstanceListSupplier(delegate, context.getEnvironment());
    }
}
