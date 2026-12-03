package com.mozip.worker.image;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "images.webp.enabled", havingValue = "true")
public class WebpEncoder {

	public static final int MAX_BYTES = 10 * 1024 * 1024;
	private final String executable;

	public WebpEncoder(@Value("${images.webp.executable:cwebp}") String executable) {
		this.executable = executable;
	}

	public byte[] encode(byte[] input) throws IOException, InterruptedException {
		validate(input);
		Path directory = Files.createTempDirectory("mozip-webp-");
		Path source = directory.resolve("source");
		Path target = directory.resolve("result.webp");
		Process process = null;
		try {
			Files.write(source, input);
			// EXIF 방향과 색상 프로필을 유지하고 알파 채널은 손실 없이 압축한다
			process = new ProcessBuilder(executable, "-quiet", "-q", "85", "-alpha_q", "100",
				"-metadata", "exif,icc", source.toString(), "-o", target.toString())
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(ProcessBuilder.Redirect.DISCARD).start();
			if (!process.waitFor(30, TimeUnit.SECONDS)) {
				throw new IOException("WebP conversion timed out");
			}
			if (process.exitValue() != 0 || !Files.exists(target) || Files.size(target) > MAX_BYTES) {
				throw new IOException("WebP conversion failed or output is too large");
			}
			byte[] output = Files.readAllBytes(target);
			if (output.length < 12 || !ascii(output, 0, 4).equals("RIFF") || !ascii(output, 8, 4).equals("WEBP")) {
				throw new IOException("Invalid WebP output");
			}
			return output;
		} finally {
			if (process != null && process.isAlive()) {
				process.destroyForcibly();
				process.onExit().join();
			}
			Files.deleteIfExists(source);
			Files.deleteIfExists(target);
			Files.deleteIfExists(directory);
		}
	}

	// 확장자와 Content-Type을 믿지 않고 디코딩 전 크기와 형식을 확인한다
	static void validate(byte[] input) throws IOException {
		if (input.length == 0 || input.length > MAX_BYTES) throw new IOException("Invalid image size");
		try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(input))) {
			var readers = ImageIO.getImageReaders(stream);
			if (!readers.hasNext()) throw new IOException("Unsupported image");
			ImageReader reader = readers.next();
			try {
				String format = reader.getFormatName();
				if (!format.equalsIgnoreCase("jpeg") && !format.equalsIgnoreCase("png")) {
					throw new IOException("Only JPEG and PNG can be converted");
				}
				reader.setInput(stream);
				int width = reader.getWidth(0);
				int height = reader.getHeight(0);
				if (width <= 0 || height <= 0 || width > 16383 || height > 16383 || (long)width * height > 16_000_000) {
					throw new IOException("Image dimensions exceed conversion limit");
				}
				if (format.equalsIgnoreCase("png")) rejectAnimation(input);
			} finally {
				reader.dispose();
			}
		}
	}

	private static void rejectAnimation(byte[] input) throws IOException {
		for (int offset = 8; offset + 12 <= input.length;) {
			long length = Integer.toUnsignedLong(ByteBuffer.wrap(input, offset, 4).getInt());
			if (length > input.length - offset - 12) throw new IOException("Invalid PNG chunk");
			if (ascii(input, offset + 4, 4).equals("acTL")) throw new IOException("Animated PNG keeps original");
			offset += (int)length + 12;
		}
	}

	private static String ascii(byte[] bytes, int offset, int length) {
		return new String(bytes, offset, length, StandardCharsets.US_ASCII);
	}
}
