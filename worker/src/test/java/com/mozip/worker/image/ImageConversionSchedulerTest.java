package com.mozip.worker.image;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import com.mozip.domain.file.repository.ImageReferenceRepository;

class ImageConversionSchedulerTest {

	private final ImageReferenceRepository references = mock(ImageReferenceRepository.class);
	private final ImageConversionService conversion = mock(ImageConversionService.class);
	private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
	@SuppressWarnings("unchecked")
	private final ValueOperations<String, String> values = mock(ValueOperations.class);
	private final ImageConversionScheduler scheduler = new ImageConversionScheduler(references, conversion, redis);

	@BeforeEach
	void setUp() {
		when(redis.opsForValue()).thenReturn(values);
		when(values.setIfAbsent(eq("images:webp:scan-lock"), anyString(), any(Duration.class))).thenReturn(true);
	}

	@Test
	@DisplayName("다른 worker가 배치 잠금을 보유하면 변환을 실행하지 않는다")
	void skipsLockedBatch() {
		when(values.setIfAbsent(eq("images:webp:scan-lock"), anyString(), any(Duration.class))).thenReturn(false);
		scheduler.scan();
		verifyNoInteractions(references, conversion);
	}

	@Test
	@DisplayName("한 파일이 실패해도 다음 파일을 처리하고 재시도 간격을 기록한 뒤 잠금을 반납한다")
	void continuesAfterFailure() throws Exception {
		when(references.findOriginalKeysAfter("", 5)).thenReturn(List.of("org-logo/a.png", "org-logo/b.png"));
		when(conversion.convert("org-logo/a.png")).thenThrow(new IOException("malformed"));
		scheduler.scan();
		verify(conversion).convert("org-logo/b.png");
		verify(values).set(startsWith("images:webp:retry:"), eq("failed"), eq(Duration.ofHours(6)));
		verify(redis).execute(any(RedisScript.class), anyList(), anyString());
	}

	@Test
	@DisplayName("실패 파일만으로 한 쪽이 채워져도 다음 쪽으로 진행하고 끝에서 처음으로 돌아간다")
	void advancesCursorPastCoolingDownFiles() {
		List<String> first = List.of("a", "b", "c", "d", "e");
		when(references.findOriginalKeysAfter("", 5)).thenReturn(first);
		when(references.findOriginalKeysAfter("e", 5)).thenReturn(List.of());
		when(redis.hasKey(anyString())).thenReturn(true);
		scheduler.scan();
		scheduler.scan();
		scheduler.scan();
		var order = inOrder(references);
		order.verify(references).findOriginalKeysAfter("", 5);
		order.verify(references).findOriginalKeysAfter("e", 5);
		order.verify(references).findOriginalKeysAfter("", 5);
		verifyNoInteractions(conversion);
	}
}
