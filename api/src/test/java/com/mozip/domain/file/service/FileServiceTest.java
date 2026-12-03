package com.mozip.domain.file.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.mozip.domain.file.dto.FilePurpose;
import com.mozip.domain.file.dto.PresignedUrlRequest;
import com.mozip.domain.file.dto.PresignedUrlResponse;
import com.mozip.domain.file.exception.FileErrorCode;
import com.mozip.global.config.S3Properties;
import com.mozip.global.exception.BusinessException;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

class FileServiceTest {

	private final S3Client s3Client = mock(S3Client.class);
	private final S3Presigner s3Presigner = mock(S3Presigner.class);
	private final S3Properties s3Properties = new S3Properties("mozip-test", "ap-northeast-2", Duration.ofMinutes(10),
		Duration.ofMinutes(10), Duration.ofHours(24), Duration.ofHours(23));
	@SuppressWarnings("unchecked")
	private final ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
	private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
	private final FileService fileService = new FileService(s3Client, s3Presigner, s3Properties, redisTemplate);

	{
		when(redisTemplate.opsForValue()).thenReturn(valueOperations);
	}

	@Test
	@DisplayName("purpose가 허용하지 않는 contentType이면 FILE_415를 던진다")
	void unsupportedContentType() {
		PresignedUrlRequest request = new PresignedUrlRequest(FilePurpose.ORG_LOGO, "logo.gif", "image/gif", 1000L);

		assertThatThrownBy(() -> fileService.issuePresignedUrl(request))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(FileErrorCode.UNSUPPORTED_FILE_TYPE);
	}

	@ParameterizedTest
	@CsvSource({
		"ORG_LOGO, image/png, 10",
		"POSTING_IMAGE, image/png, 10",
		"APPLICATION_ATTACHMENT, application/pdf, 20",
		"APPLICATION_ATTACHMENT, video/mp4, 20",
		"APPLICATION_ATTACHMENT, application/zip, 20",
		"APPLICATION_ATTACHMENT, application/x-zip-compressed, 20",
		"PROFILE_IMAGE, image/png, 10",
		"ORG_PROOF, application/pdf, 10"
	})
	@DisplayName("업로드 용도별 허용 용량을 1바이트 초과하면 FILE_413을 던진다")
	void fileTooLarge(FilePurpose purpose, String contentType, int maxSizeMb) {
		PresignedUrlRequest request = new PresignedUrlRequest(purpose, "upload", contentType,
			maxSizeMb * 1024 * 1024L + 1);

		assertThatThrownBy(() -> fileService.issuePresignedUrl(request))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(FileErrorCode.FILE_TOO_LARGE);
	}

	@Test
	@DisplayName("정상 요청이면 purpose의 keyPrefix로 시작하는 fileKey와 GET presigned fileUrl을 반환한다")
	void issuesPresignedUrl() throws Exception {
		stubPresignPut("https://s3.example.com/presigned");
		stubPresignGet("https://s3.example.com/preview");

		PresignedUrlRequest request = new PresignedUrlRequest(FilePurpose.POSTING_IMAGE, "poster.png", "image/png",
			1000L);

		PresignedUrlResponse response = fileService.issuePresignedUrl(request);

		assertThat(response.uploadUrl()).isEqualTo("https://s3.example.com/presigned");
		assertThat(response.fileKey()).startsWith("posting-image/").endsWith(".png");
		assertThat(response.fileUrl()).isEqualTo("https://s3.example.com/preview");
	}

	@ParameterizedTest
	@CsvSource({
		"ORG_LOGO, image/png, 10",
		"POSTING_IMAGE, image/png, 10",
		"APPLICATION_ATTACHMENT, application/pdf, 20",
		"APPLICATION_ATTACHMENT, video/mp4, 20",
		"PROFILE_IMAGE, image/png, 10",
		"ORG_PROOF, application/pdf, 10"
	})
	@DisplayName("업로드 용도별 최대 용량을 허용하고 신고한 size를 서명의 contentLength에 넣는다")
	void signsWithReportedContentLength(FilePurpose purpose, String contentType, int maxSizeMb) throws Exception {
		ArgumentCaptor<PutObjectPresignRequest> captor = ArgumentCaptor.forClass(PutObjectPresignRequest.class);
		PresignedPutObjectRequest presigned = mock(PresignedPutObjectRequest.class);
		when(presigned.url()).thenReturn(URI.create("https://s3.example.com/presigned").toURL());
		when(s3Presigner.presignPutObject(captor.capture())).thenReturn(presigned);
		stubPresignGet("https://s3.example.com/preview");

		long size = maxSizeMb * 1024 * 1024L;
		PresignedUrlRequest request = new PresignedUrlRequest(purpose, "upload", contentType, size);

		fileService.issuePresignedUrl(request);

		verify(s3Presigner).presignPutObject(any(PutObjectPresignRequest.class));
		assertThat(captor.getValue().putObjectRequest().contentLength()).isEqualTo(size);
	}

	@Test
	@DisplayName("fileName의 확장자가 contentType과 달라도 fileKey는 contentType이 정한 확장자로 끝난다")
	void fileKeyExtensionComesFromContentTypeNotFileName() throws Exception {
		stubPresignPut("https://s3.example.com/presigned");
		stubPresignGet("https://s3.example.com/preview");

		PresignedUrlRequest request = new PresignedUrlRequest(FilePurpose.POSTING_IMAGE,
			"malicious.html/../../etc", "image/png", 1000L);

		PresignedUrlResponse response = fileService.issuePresignedUrl(request);

		assertThat(response.fileKey()).startsWith("posting-image/").endsWith(".png");
		assertThat(response.fileKey()).doesNotContain("..", "etc", "html");
	}

	@Test
	@DisplayName("presignGet은 S3를 호출하지 않고 로컬 서명만으로 GET presigned URL을 만든다")
	void presignsGetWithoutCallingS3() throws Exception {
		stubPresignGet("https://s3.example.com/read");

		String url = fileService.presignGet("posting-image/2026/01/a.png");

		assertThat(url).isEqualTo("https://s3.example.com/read");
	}

	@Test
	@DisplayName("presignGet(지원서 첨부/단체 증빙용)은 Redis를 전혀 건드리지 않고 부를 때마다 새로 서명한다")
	void presignGetNeverTouchesRedis() throws Exception {
		stubPresignGet("https://s3.example.com/read");

		fileService.presignGet("application-attachment/2026/01/a.pdf");
		fileService.presignGet("org-proof/2026/01/a.pdf");

		verify(valueOperations, never()).multiGet(any());
		verify(valueOperations, never()).set(any(), any());
		verify(s3Presigner, org.mockito.Mockito.times(2)).presignGetObject(any(GetObjectPresignRequest.class));
	}

	@Test
	@DisplayName("presignPublicGet은 Redis에 캐싱된 URL이 있으면 새로 서명하지 않고 그대로 돌려준다")
	void presignPublicGetReturnsCachedUrlWithoutResigning() {
		String fileKey = "posting-image/2026/01/a.png";
		when(valueOperations.multiGet(List.of("presigned:get:" + fileKey)))
			.thenReturn(List.of("https://s3.example.com/cached"));

		String url = fileService.presignPublicGet(fileKey);

		assertThat(url).isEqualTo("https://s3.example.com/cached");
		verify(s3Presigner, never()).presignGetObject(any(GetObjectPresignRequest.class));
		verify(valueOperations, never()).set(any(), any(), any(Duration.class));
	}

	@Test
	@DisplayName("presignPublicGet은 Redis 캐시 미스면 새로 서명하고 publicGetCacheTtl로 Redis에 저장한다")
	void presignPublicGetSignsAndCachesOnMiss() throws Exception {
		String fileKey = "posting-image/2026/01/a.png";
		when(valueOperations.multiGet(List.of("presigned:get:" + fileKey)))
			.thenReturn(Arrays.asList((String)null));
		stubPresignGet("https://s3.example.com/fresh");

		String url = fileService.presignPublicGet(fileKey);

		assertThat(url).isEqualTo("https://s3.example.com/fresh");
		verify(valueOperations).set("presigned:get:" + fileKey, "https://s3.example.com/fresh",
			s3Properties.publicGetCacheTtl());
	}

	@Test
	@DisplayName("presignPublicGet은 S3 서명 요청에 publicGetCacheTtl 기준 Cache-Control max-age를 담는다")
	void presignPublicGetSetsCacheControl() throws Exception {
		String fileKey = "posting-image/2026/01/a.png";
		when(valueOperations.multiGet(List.of("presigned:get:" + fileKey))).thenReturn(Arrays.asList((String)null));
		ArgumentCaptor<GetObjectPresignRequest> captor = ArgumentCaptor.forClass(GetObjectPresignRequest.class);
		PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
		when(presigned.url()).thenReturn(URI.create("https://s3.example.com/fresh").toURL());
		when(s3Presigner.presignGetObject(captor.capture())).thenReturn(presigned);

		fileService.presignPublicGet(fileKey);

		GetObjectRequest getObjectRequest = captor.getValue().getObjectRequest();
		assertThat(getObjectRequest.responseCacheControl()).isEqualTo("public, max-age=82800");
		assertThat(captor.getValue().signatureDuration()).isEqualTo(s3Properties.publicGetExpiration());
	}

	@Test
	@DisplayName("presignPublicGet(Collection)은 여러 fileKey를 Redis에 한 번만 묻고, 캐시 미스만 새로 서명한다")
	void presignPublicGetBatchQueriesRedisOnce() throws Exception {
		String cachedFileKey = "org-logo/2026/01/a.png";
		String missingFileKey = "org-logo/2026/01/b.png";
		when(valueOperations.multiGet(List.of("presigned:get:" + cachedFileKey, "presigned:get:" + missingFileKey)))
			.thenReturn(Arrays.asList("https://s3.example.com/cached", null));
		stubPresignGet("https://s3.example.com/fresh");

		Map<String, String> urls = fileService.presignPublicGet(List.of(cachedFileKey, missingFileKey));

		assertThat(urls).containsEntry(cachedFileKey, "https://s3.example.com/cached")
			.containsEntry(missingFileKey, "https://s3.example.com/fresh");
		verify(valueOperations, org.mockito.Mockito.times(1)).multiGet(any());
		verify(s3Presigner, org.mockito.Mockito.times(1)).presignGetObject(any(GetObjectPresignRequest.class));
	}

	@Test
	@DisplayName("APPLICATION_ATTACHMENT는 application/zip, application/x-zip-compressed도 .zip으로 받는다")
	void applicationAttachmentAllowsZip() throws Exception {
		stubPresignPut("https://s3.example.com/presigned");
		stubPresignGet("https://s3.example.com/preview");

		PresignedUrlResponse zip = fileService.issuePresignedUrl(
			new PresignedUrlRequest(FilePurpose.APPLICATION_ATTACHMENT, "portfolio.zip", "application/zip", 1000L));
		PresignedUrlResponse xZip = fileService.issuePresignedUrl(new PresignedUrlRequest(
			FilePurpose.APPLICATION_ATTACHMENT, "portfolio.zip", "application/x-zip-compressed", 1000L));

		assertThat(zip.fileKey()).startsWith("application-attachment/").endsWith(".zip");
		assertThat(xZip.fileKey()).startsWith("application-attachment/").endsWith(".zip");
	}

	@Test
	@DisplayName("fileName을 주면 Content-Disposition에 RFC 5987(filename*)로 인코딩해 담는다")
	void presignGetWithFileNameSetsContentDisposition() throws Exception {
		ArgumentCaptor<GetObjectPresignRequest> captor = ArgumentCaptor.forClass(GetObjectPresignRequest.class);
		PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
		when(presigned.url()).thenReturn(URI.create("https://s3.example.com/read").toURL());
		when(s3Presigner.presignGetObject(captor.capture())).thenReturn(presigned);

		fileService.presignGet("application-attachment/2026/02/a.pdf", "결과 보고서.pdf");

		String disposition = captor.getValue().getObjectRequest().responseContentDisposition();
		assertThat(disposition).startsWith("attachment; filename*=UTF-8''");
		String encoded = disposition.substring("attachment; filename*=UTF-8''".length());
		assertThat(encoded).doesNotContain(" ", "+");
		assertThat(URLDecoder.decode(encoded, StandardCharsets.UTF_8)).isEqualTo("결과 보고서.pdf");
	}

	@Test
	@DisplayName("fileName 없이 부르면 Content-Disposition을 지정하지 않는다(로고/프로필처럼 바로 열림)")
	void presignGetWithoutFileNameLeavesDispositionUnset() throws Exception {
		ArgumentCaptor<GetObjectPresignRequest> captor = ArgumentCaptor.forClass(GetObjectPresignRequest.class);
		PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
		when(presigned.url()).thenReturn(URI.create("https://s3.example.com/read").toURL());
		when(s3Presigner.presignGetObject(captor.capture())).thenReturn(presigned);

		fileService.presignGet("posting-image/2026/01/a.png");

		assertThat(captor.getValue().getObjectRequest().responseContentDisposition()).isNull();
	}

	@Test
	@DisplayName("headObjectSize는 S3에 HeadObject를 보내 contentLength를 그대로 반환한다")
	void headObjectSizeReturnsContentLength() {
		HeadObjectResponse response = mock(HeadObjectResponse.class);
		when(response.contentLength()).thenReturn(204800L);
		when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(response);

		long size = fileService.headObjectSize("application-attachment/2026/02/a.pdf");

		assertThat(size).isEqualTo(204800L);
	}

	private void stubPresignPut(String url) throws Exception {
		PresignedPutObjectRequest presigned = mock(PresignedPutObjectRequest.class);
		when(presigned.url()).thenReturn(URI.create(url).toURL());
		when(s3Presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(presigned);
	}

	private void stubPresignGet(String url) throws Exception {
		PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
		when(presigned.url()).thenReturn(URI.create(url).toURL());
		when(s3Presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presigned);
	}

}
