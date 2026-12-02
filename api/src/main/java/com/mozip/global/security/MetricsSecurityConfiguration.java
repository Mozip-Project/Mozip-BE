package com.mozip.global.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

// 별도 관리 포트에만 스크레이프를 허용한다. 이 포트는 Ingress/NodePort로 노출하지 않는다.
@Configuration
public class MetricsSecurityConfiguration {
	@Bean
	@Order(-100)
	SecurityFilterChain metricsSecurity(HttpSecurity http,
		@Value("${management.server.port:-1}") int port) throws Exception {
		return http.securityMatcher(request -> port > 0 && request.getLocalPort() == port)
			.csrf(AbstractHttpConfigurer::disable)
			.authorizeHttpRequests(auth -> auth.requestMatchers("/actuator/health/**", "/actuator/prometheus")
				.permitAll().anyRequest().denyAll()).build();
	}
}
