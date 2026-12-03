package com.mozip.global.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsProperties;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.yaml.snakeyaml.Yaml;

class DeploymentMetricsPropertiesTest {

	@Test
	@DisplayName("배포 환경변수의 HTTP 히스토그램 설정이 Spring 메트릭 속성에 바인딩된다")
	@SuppressWarnings("unchecked")
	void deploymentHistogramBinds() throws Exception {
		Map<String, Object> deployment;
		try (var input = Files.newInputStream(Path.of("../k8s/base/api/deployment.yaml"))) {
			deployment = new Yaml().load(input);
		}
		var spec = (Map<String, Object>) deployment.get("spec");
		var template = (Map<String, Object>) spec.get("template");
		var pod = (Map<String, Object>) template.get("spec");
		var containers = (List<Map<String, Object>>) pod.get("containers");
		var env = (List<Map<String, Object>>) containers.getFirst().get("env");
		Map<String, Object> variables = new LinkedHashMap<>();
		env.stream().filter(entry -> entry.containsKey("value"))
			.forEach(entry -> variables.put((String) entry.get("name"), entry.get("value")));
		var source = new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables);
		var properties = new Binder(ConfigurationPropertySources.from(source))
			.bind("management.metrics", Bindable.of(MetricsProperties.class)).get();
		assertThat(properties.getDistribution().getPercentilesHistogram())
			.containsEntry("http.server.requests", true);
	}
}
