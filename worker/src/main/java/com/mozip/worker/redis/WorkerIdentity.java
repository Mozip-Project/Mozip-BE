package com.mozip.worker.redis;

import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class WorkerIdentity {
	private final String name = System.getenv().getOrDefault("HOSTNAME", "worker") + "-" + UUID.randomUUID();

	public String name() {
		return name;
	}
}
