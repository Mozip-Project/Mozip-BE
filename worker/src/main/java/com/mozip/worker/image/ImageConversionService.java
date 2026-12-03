package com.mozip.worker.image;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import com.mozip.domain.file.repository.ImageReferenceRepository;
import com.mozip.global.config.S3Properties;

import lombok.RequiredArgsConstructor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "images.webp.enabled", havingValue = "true")
public class ImageConversionService {

	private final S3Client s3;
	private final S3Properties properties;
	private final WebpEncoder encoder;
	private final ImageReferenceRepository references;

	public int convert(String original) throws IOException, InterruptedException {
		if (!original.matches("(org-logo|profile-image|posting-image)/.+\\.(?i:jpg|jpeg|png)")) {
			throw new IOException("Unexpected image key");
		}
		byte[] input;
		String etag;
		try (var response = s3.getObject(GetObjectRequest.builder().bucket(properties.bucket()).key(original)
			.overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(30))).build())) {
			if (response.response().contentLength() > WebpEncoder.MAX_BYTES) {
				response.abort();
				throw new IOException("Image exceeds upload limit");
			}
			etag = response.response().eTag();
			input = response.readNBytes(WebpEncoder.MAX_BYTES + 1);
			if (input.length > WebpEncoder.MAX_BYTES) {
				response.abort();
				throw new IOException("Image exceeds upload limit");
			}
		}
		byte[] webp = encoder.encode(input);
		String converted = original.substring(0, original.indexOf('/')) + "/webp-v1/" + digest(input) + ".webp";
		try {
			s3.putObject(PutObjectRequest.builder().bucket(properties.bucket()).key(converted)
				.contentType("image/webp").ifNoneMatch("*")
				.overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(30))).build(), RequestBody.fromBytes(webp));
		} catch (S3Exception error) {
			// 같은 원본의 재시도와 여러 worker가 동일한 불변 객체를 생성할 수 있다
			if (error.statusCode() != 412) throw error;
		}
		var current = s3.headObject(HeadObjectRequest.builder().bucket(properties.bucket()).key(original)
			.overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))).build());
		if (etag == null || !etag.equals(current.eTag())) throw new IOException("Original changed during conversion");
		return references.replace(original, converted);
	}

	static String digest(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException error) {
			throw new IllegalStateException(error);
		}
	}
}
