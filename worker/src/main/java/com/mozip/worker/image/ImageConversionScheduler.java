package com.mozip.worker.image;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.mozip.domain.file.repository.ImageReferenceRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "images.webp.enabled", havingValue = "true")
public class ImageConversionScheduler {

	private static final String LOCK = "images:webp:scan-lock";
	private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
		"if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end", Long.class);
	private final ImageReferenceRepository references;
	private final ImageConversionService conversion;
	private final StringRedisTemplate redis;
	private String cursor = "";

	@Scheduled(fixedDelayString = "${images.webp.scan-delay:PT1M}", initialDelayString = "${images.webp.initial-delay:PT2M}",
		scheduler = "imageTaskScheduler")
	public void scan() {
		String token = UUID.randomUUID().toString();
		if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK, token, Duration.ofMinutes(10)))) return;
		try {
			List<String> keys = references.findOriginalKeysAfter(cursor, 5);
			for (String key : keys) {
				if (Thread.currentThread().isInterrupted()) return;
				cursor = key;
				String retryKey = "images:webp:retry:" + ImageConversionService.digest(key.getBytes(StandardCharsets.UTF_8));
				if (Boolean.TRUE.equals(redis.hasKey(retryKey))) continue;
				try {
					int updated = conversion.convert(key);
					log.info("[image] WebP 참조 {}건 전환", updated);
				} catch (InterruptedException error) {
					Thread.currentThread().interrupt();
					return;
				} catch (Exception error) {
					redis.opsForValue().set(retryKey, "failed", Duration.ofHours(6));
					// S3 예외의 원문에는 계정 정보가 들어갈 수 있어 오류 종류만 기록
					log.warn("[image] WebP 변환 실패, 원본 유지: {}", error.getClass().getSimpleName());
				}
			}
			if (keys.size() < 5) cursor = "";
		} finally {
			redis.execute(RELEASE, List.of(LOCK), token);
		}
	}
}
