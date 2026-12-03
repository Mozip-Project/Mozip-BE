package com.mozip.worker.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.mozip.domain.file.repository.ImageReferenceRepository;
import com.mozip.global.config.S3Properties;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

class ImageConversionServiceTest {

	private final S3Client s3 = mock(S3Client.class);
	private final WebpEncoder encoder = mock(WebpEncoder.class);
	private final ImageReferenceRepository references = mock(ImageReferenceRepository.class);
	private final ImageConversionService service = new ImageConversionService(s3,
		new S3Properties("test", "ap-northeast-2", Duration.ofMinutes(10), Duration.ofMinutes(10),
			Duration.ofHours(24), Duration.ofHours(23)), encoder, references);
	private final String original = "org-logo/2026/12/a.png";
	private final byte[] source = {1, 2, 3};
	private final byte[] encoded = {4, 5, 6};

	@BeforeEach
	void setUp() throws Exception {
		when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(invocation -> new ResponseInputStream<>(
			GetObjectResponse.builder().contentLength(3L).eTag("etag").build(), new ByteArrayInputStream(source)));
		when(encoder.encode(source)).thenReturn(encoded);
		when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().eTag("etag").build());
	}

	@Test
	@DisplayName("불변 WebP 업로드 성공 뒤에만 참조를 교체하며 재실행은 같은 객체 키를 사용한다")
	void publishesBeforeReplacing() throws Exception {
		service.convert(original);
		service.convert(original);
		ArgumentCaptor<PutObjectRequest> put = ArgumentCaptor.forClass(PutObjectRequest.class);
		var order = inOrder(s3, references);
		order.verify(s3).getObject(any(GetObjectRequest.class));
		order.verify(s3).putObject(put.capture(), any(RequestBody.class));
		order.verify(s3).headObject(any(HeadObjectRequest.class));
		String target = put.getValue().key();
		order.verify(references).replace(original, target);
		order.verify(s3).getObject(any(GetObjectRequest.class));
		order.verify(s3).putObject(put.capture(), any(RequestBody.class));
		assertThat(put.getValue().key()).isEqualTo(target).startsWith("org-logo/webp-v1/").endsWith(".webp");
		assertThat(put.getValue().contentType()).isEqualTo("image/webp");
		assertThat(put.getValue().ifNoneMatch()).isEqualTo("*");
	}

	@ParameterizedTest
	@ValueSource(ints = {403, 500, 409})
	@DisplayName("S3 쓰기가 실패하면 원본 참조를 유지한다")
	void uploadFailureKeepsOriginal(int status) {
		when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
			.thenThrow(S3Exception.builder().statusCode(status).build());
		assertThatThrownBy(() -> service.convert(original)).isInstanceOf(S3Exception.class);
		verifyNoInteractions(references);
	}

	@Test
	@DisplayName("이미 생성된 불변 객체는 재사용하지만 변환 도중 바뀐 원본은 교체하지 않는다")
	void conditionalUploadAndChangedSource() throws Exception {
		when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
			.thenThrow(S3Exception.builder().statusCode(412).build());
		service.convert(original);
		verify(references).replace(eq(original), any(String.class));
		when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().eTag("changed").build());
		assertThatThrownBy(() -> service.convert(original)).isInstanceOf(IOException.class);
		verify(references).replace(eq(original), any(String.class));
	}

	@Test
	@DisplayName("변환 실패와 첨부 파일 요청은 참조를 바꾸지 않는다")
	void conversionFailureAndWrongPurposeKeepOriginal() throws Exception {
		when(encoder.encode(source)).thenThrow(new IOException("invalid image"));
		assertThatThrownBy(() -> service.convert(original)).isInstanceOf(IOException.class);
		assertThatThrownBy(() -> service.convert("application-attachment/test.png")).isInstanceOf(IOException.class);
		verifyNoInteractions(references);
	}
}
