package mdg.mijery.media.service;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Exercises the real libvips command lines rather than mocking them: every stored
 * variant is produced by these calls, so a single wrong flag turns every upload into a
 * 500 (as happened with {@code --size 99999} and the non-existent {@code -o} option).
 *
 * <p>Skipped, not failed, when libvips is not installed, so the suite still runs on a
 * machine without {@code libvips-tools}.
 */
class ImageProcessingServiceTest {

    private static ImageProcessingService service;
    private static boolean vips;

    @TempDir
    Path dir;

    @BeforeAll
    static void setUp() {
        service = new ImageProcessingService("vips", "320,640");
        vips = service.isAvailable();
    }

    @Test
    void reencodingKeepsTheOriginalDimensions() throws Exception {
        assumeTrue(vips, "vips is not installed");
        Path input = jpeg(1200, 800, "photo.jpg");

        Path cleaned = Files.write(dir.resolve("clean.webp"), service.reencodeOriginal(input));

        assertThat(service.imageSize(cleaned)).containsExactly(1200, 800);
    }

    @Test
    void reencodingDoesNotUpscaleASmallerImage() throws Exception {
        assumeTrue(vips, "vips is not installed");
        Path input = jpeg(200, 120, "small.jpg");

        Path cleaned = Files.write(dir.resolve("small-clean.webp"), service.reencodeOriginal(input));

        assertThat(service.imageSize(cleaned)).containsExactly(200, 120);
    }

    @Test
    void aVariantIsScaledDownToTheRequestedWidth() throws Exception {
        assumeTrue(vips, "vips is not installed");
        Path input = jpeg(1000, 500, "wide.jpg");

        Path variant = Files.write(dir.resolve("wide-320.webp"), service.generateVariant(input, 320));

        assertThat(service.imageSize(variant)).containsExactly(320, 160);
    }

    @Test
    void aVariantLargerThanTheOriginalIsNotUpscaled() throws Exception {
        assumeTrue(vips, "vips is not installed");
        Path input = jpeg(300, 200, "tiny.jpg");

        Path variant = Files.write(dir.resolve("tiny-1600.webp"), service.generateVariant(input, 1600));

        assertThat(service.imageSize(variant)).containsExactly(300, 200);
    }

    @Test
    void theWatermarkOverlayKeepsAnAlphaBandWhenTheFloorIsScaled() throws Exception {
        assumeTrue(service.isWatermarkingAvailable(), "vips or vipsheader is not installed");
        Path logo = png(true, 400, 400, "logo.png");
        Path watermark = dir.resolve("watermark.webp");

        assertThat(service.renderWatermarkOverlay(logo, watermark, 35)).isTrue();

        assertThat(bands(watermark)).isEqualTo(4);
        assertThat(service.imageSize(watermark)).containsExactly(400, 400);
    }

    @Test
    void theWatermarkOverlayGivesAnOpaqueLogoAnAlphaBand() throws Exception {
        assumeTrue(service.isWatermarkingAvailable(), "vips or vipsheader is not installed");
        Path logo = png(false, 300, 300, "opaque-logo.png");
        Path watermark = dir.resolve("opaque-watermark.webp");

        assertThat(service.renderWatermarkOverlay(logo, watermark, 50)).isTrue();

        assertThat(bands(watermark)).isEqualTo(4);
    }

    @Test
    void aWatermarkedVariantIsCompositedAtTheRequestedWidth() throws Exception {
        assumeTrue(service.isWatermarkingAvailable(), "vips or vipsheader is not installed");
        Path input = jpeg(1200, 900, "photo.jpg");
        Path logo = png(true, 512, 512, "logo.png");
        Path watermark = dir.resolve("watermark.webp");
        assumeTrue(service.renderWatermarkOverlay(logo, watermark, 35), "no watermark overlay");

        byte[] watermarked = service.generateWatermarkedVariant(input, 640, watermark);

        assertThat(watermarked).isNotNull();
        Path written = Files.write(dir.resolve("photo-640-wm.webp"), watermarked);
        assertThat(service.imageSize(written)).containsExactly(640, 480);
    }

    private Path jpeg(int width, int height, String name) throws IOException {
        return write(BufferedImage.TYPE_INT_RGB, width, height, "jpg", name);
    }

    private Path png(boolean alpha, int width, int height, String name) throws IOException {
        return write(alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB,
                width, height, "png", name);
    }

    private Path write(int type, int width, int height, String format, String name) throws IOException {
        BufferedImage image = new BufferedImage(width, height, type);
        java.awt.Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(java.awt.Color.ORANGE);
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(java.awt.Color.BLUE);
            graphics.fillRect(width / 4, height / 4, width / 2, height / 2);
        } finally {
            graphics.dispose();
        }
        Path file = dir.resolve(name);
        assertThat(ImageIO.write(image, format, file.toFile())).isTrue();
        return file;
    }

    private static int bands(Path image) throws Exception {
        ProcessBuilder pb = new ProcessBuilder("vipsheader", "-f", "bands", image.toString());
        pb.redirectErrorStream(true);
        Process process = pb.start();
        String output;
        try (InputStream is = process.getInputStream()) {
            output = new String(is.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
        assertThat(process.waitFor()).isZero();
        return Integer.parseInt(output.split("\\R")[0].trim());
    }
}
