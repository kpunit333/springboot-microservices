package com.orion.api_gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClients;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.orion.api_gateway.config.ResilientLoadBalancerConfig;

@SpringBootApplication
@EnableDiscoveryClient
@EnableScheduling
@LoadBalancerClients(defaultConfiguration = ResilientLoadBalancerConfig.class)
public class ApiGatewayApplication {

	public static void main(String[] args) {
		SpringApplication.run(ApiGatewayApplication.class, args);
	}

}
