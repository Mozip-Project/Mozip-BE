package com.mozip.worker.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebpEncoderTest {

	@TempDir Path directory;

	private static String executable(String name) {
		String bin = System.getenv("WEBP_TEST_BIN");
		String suffix = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
		return bin == null ? name : Path.of(bin, name + suffix).toString();
	}

	@ParameterizedTest
	@ValueSource(strings = {"png", "jpg"})
	@DisplayName("실제 인코더가 JPEG와 투명 PNG를 같은 크기의 WebP로 변환한다")
	void convertsWithNativeEncoder(String format) throws Exception {
		byte[] source = image(format);
		byte[] encoded = new WebpEncoder(executable("cwebp")).encode(source);
		Path webp = directory.resolve("encoded.webp");
		Path png = directory.resolve("decoded.png");
		Files.write(webp, encoded);
		Process decoder = new ProcessBuilder(executable("dwebp"), webp.toString(), "-o", png.toString())
			.redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
		try {
			assertThat(decoder.waitFor(10, TimeUnit.SECONDS)).isTrue();
			assertThat(decoder.exitValue()).isZero();
			BufferedImage decoded = ImageIO.read(png.toFile());
			assertThat(decoded.getWidth()).isEqualTo(40);
			assertThat(decoded.getHeight()).isEqualTo(20);
			if (format.equals("png")) assertThat(decoded.getRGB(10, 10) >>> 24).isEqualTo(128);
		} finally {
			decoder.destroyForcibly();
		}
	}

	@Test
	@DisplayName("용량 초과, 비이미지, 과도한 해상도와 움직이는 PNG는 원본 유지 대상으로 거부한다")
	void rejectsUnsafeOrAnimatedInput() throws Exception {
		assertThatThrownBy(() -> WebpEncoder.validate(new byte[WebpEncoder.MAX_BYTES + 1])).isInstanceOf(IOException.class);
		assertThatThrownBy(() -> WebpEncoder.validate("<svg/>".getBytes())).isInstanceOf(IOException.class);
		byte[] oversized = image("png");
		ByteBuffer.wrap(oversized, 16, 4).putInt(20000);
		assertThatThrownBy(() -> WebpEncoder.validate(oversized)).isInstanceOf(IOException.class);
		byte[] source = image("png");
		ByteBuffer animated = ByteBuffer.allocate(source.length + 20);
		animated.put(source, 0, 33).putInt(8).put(new byte[] {'a', 'c', 'T', 'L'}).putLong(0).putInt(0);
		animated.put(source, 33, source.length - 33);
		assertThatThrownBy(() -> WebpEncoder.validate(animated.array())).isInstanceOf(IOException.class)
			.hasMessageContaining("Animated");
	}

	@Test
	@DisplayName("네이티브 인코더가 없으면 성공으로 처리하지 않는다")
	void failsWithoutEncoder() throws Exception {
		assertThatThrownBy(() -> new WebpEncoder(directory.resolve("missing-executable").toString()).encode(image("png")))
			.isInstanceOf(IOException.class);
	}

	static byte[] image(String format) throws IOException {
		BufferedImage image = new BufferedImage(40, 20,
			format.equals("png") ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
		for (int x = 0; x < 40; x++) {
			for (int y = 0; y < 20; y++) image.setRGB(x, y, 0x800088ff);
		}
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		ImageIO.write(image, format, output);
		return output.toByteArray();
	}
}
