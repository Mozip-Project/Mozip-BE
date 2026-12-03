package com.mozip.domain.file.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.file.dto.FilePurpose;
import com.mozip.domain.file.dto.PresignedUrlRequest;
import com.mozip.domain.file.dto.PresignedUrlResponse;
import com.mozip.global.config.S3Properties;

import lombok.RequiredArgsConstructor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FileService {

	private static final DateTimeFormatter DATE_PATH = DateTimeFormatter.ofPattern("yyyy/MM");
	// 공개 이미지(ORG_LOGO/POSTING_IMAGE/PROFILE_IMAGE) presigned GET URL 캐시 키. fileKey가 안 바뀌면 같은 URL을
	// 내려줘서 브라우저 캐시가 맞게 함
	private static final String PUBLIC_GET_CACHE_KEY_PREFIX = "presigned:get:";

	private final S3Client s3Client;
	private final S3Presigner s3Presigner;
	private final S3Properties s3Properties;
	private final StringRedisTemplate redisTemplate;

	public PresignedUrlResponse issuePresignedUrl(PresignedUrlRequest request) {
		request.purpose().validate(request.contentType(), request.size());

		String fileKey = buildFileKey(request.purpose(), request.contentType());
		String uploadUrl = presignPut(fileKey, request.contentType(), request.size());
		String fileUrl = presignGet(fileKey);

		return new PresignedUrlResponse(uploadUrl, fileKey, fileUrl);
	}

	// 서명은 자격 증명으로 로컬에서 계산하므로(HMAC) S3 호출이 없어, 목록 조회에서 여러 번 불러도 괜찮음
	public String presignGet(String fileKey) {
		return presignGet(fileKey, null);
	}

	// fileName을 주면 브라우저가 바로 열지 않고 그 이름으로 다운로드하게 함(지원서 첨부). 로고/공고 이미지/프로필 사진처럼
	// 바로 보여주는 용도는 fileName 없이 불러 지금처럼 inline으로 둠
	public String presignGet(String fileKey, String fileName) {
		GetObjectRequest.Builder requestBuilder = GetObjectRequest.builder()
			.bucket(s3Properties.bucket())
			.key(fileKey);
		if (fileName != null) {
			requestBuilder.responseContentDisposition(attachmentDisposition(fileName));
		}

		GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
			.signatureDuration(s3Properties.presignedGetExpiration())
			.getObjectRequest(requestBuilder.build())
			.build();

		return s3Presigner.presignGetObject(presignRequest).url().toString();
	}

	// 한글 등 비아스키 파일명은 RFC 5987(filename*)로 인코딩. URLEncoder는 공백을 +로 바꿔서 %20으로 다시 바꿔 줌
	private static String attachmentDisposition(String fileName) {
		String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
		return "attachment; filename*=UTF-8''" + encoded;
	}

	// 공개 이미지(ORG_LOGO/POSTING_IMAGE/PROFILE_IMAGE)용. Redis에 없으면 새로 서명해서 넣음
	public String presignPublicGet(String fileKey) {
		return presignPublicGet(List.of(fileKey)).get(fileKey);
	}

	// 공고 목록 썸네일처럼 여러 장을 한 번에 보여줄 때 Redis를 한 번만 묻도록 묶어 조회
	public Map<String, String> presignPublicGet(Collection<String> fileKeys) {
		List<String> distinctFileKeys = fileKeys.stream().distinct().toList();
		if (distinctFileKeys.isEmpty()) {
			return Map.of();
		}

		List<String> cacheKeys = distinctFileKeys.stream().map(this::publicGetCacheKey).toList();
		List<String> cachedUrls = redisTemplate.opsForValue().multiGet(cacheKeys);

		Map<String, String> result = new HashMap<>();
		List<String> missingFileKeys = new ArrayList<>();
		for (int i = 0; i < distinctFileKeys.size(); i++) {
			String cachedUrl = cachedUrls == null ? null : cachedUrls.get(i);
			if (cachedUrl == null) {
				missingFileKeys.add(distinctFileKeys.get(i));
			} else {
				result.put(distinctFileKeys.get(i), cachedUrl);
			}
		}

		for (String fileKey : missingFileKeys) {
			String url = signPublicGet(fileKey);
			result.put(fileKey, url);
			redisTemplate.opsForValue().set(publicGetCacheKey(fileKey), url, s3Properties.publicGetCacheTtl());
		}

		return result;
	}

	// responseCacheControl은 객체 메타데이터를 바꾸지 않고 응답 헤더에만 붙으므로 이미 올라간 파일에도 적용됨.
	// max-age는 Redis TTL(publicGetCacheTtl)과 같게 둬서, 캐시가 같이 끝나고 브라우저가 그때 새 URL로 다시 받게 함
	private String signPublicGet(String fileKey) {
		GetObjectRequest getObjectRequest = GetObjectRequest.builder()
			.bucket(s3Properties.bucket())
			.key(fileKey)
			.responseCacheControl("public, max-age=" + s3Properties.publicGetCacheTtl().toSeconds())
			.build();

		GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
			.signatureDuration(s3Properties.publicGetExpiration())
			.getObjectRequest(getObjectRequest)
			.build();

		return s3Presigner.presignGetObject(presignRequest).url().toString();
	}

	private String publicGetCacheKey(String fileKey) {
		return PUBLIC_GET_CACHE_KEY_PREFIX + fileKey;
	}

	// 업로드가 실제로 끝났는지, 바이트 크기가 얼마인지는 클라이언트가 신고한 값을 믿지 않고 S3에 직접 물어봄.
	// object가 없으면 S3Exception(NoSuchKey)이 그대로 올라가니 호출하는 쪽에서 잡아 BusinessException으로 바꿔야 함
	public long headObjectSize(String fileKey) {
		HeadObjectRequest headObjectRequest = HeadObjectRequest.builder()
			.bucket(s3Properties.bucket())
			.key(fileKey)
			.build();

		return s3Client.headObject(headObjectRequest).contentLength();
	}

	private String presignPut(String fileKey, String contentType, long contentLength) {
		PutObjectRequest putObjectRequest = PutObjectRequest.builder()
			.bucket(s3Properties.bucket())
			.key(fileKey)
			.contentType(contentType)
			.contentLength(contentLength)
			.build();

		PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
			.signatureDuration(s3Properties.presignedUrlExpiration())
			.putObjectRequest(putObjectRequest)
			.build();

		return s3Presigner.presignPutObject(presignRequest).url().toString();
	}

	private String buildFileKey(FilePurpose purpose, String contentType) {
		String datePath = LocalDate.now().format(DATE_PATH);
		return "%s/%s/%s%s".formatted(purpose.keyPrefix(), datePath, UUID.randomUUID(),
			purpose.extensionFor(contentType));
	}

}
