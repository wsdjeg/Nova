package net.wsdjeg.nova.desktop;

import java.util.HashMap;
import java.util.Map;

import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import net.wsdjeg.nova.core.Log;

/**
 * 桌面端的二维码生成工具（对应 Android 的 QRCodeUtils）
 *
 * 微信扫码登录需要把服务端返回的 qrcode_url 画成二维码图片 —— 本地生成，
 * 不下载图片，所以断网也能显示已拿到的链接。
 *
 * 实现与 Android 端一致：ZXing QRCodeWriter，UTF-8 编码、margin 1，
 * 先用纠错级别 M，失败再降级到 L（更长的 URL 在低纠错级别下更容易装得下）。
 * 像素直接写进 JavaFX 的 WritableImage，不经 BufferedImage。
 */
final class DesktopQrCode {

    private static final String TAG = "DesktopQrCode";

    private DesktopQrCode() {
    }

    /**
     * 把字符串生成二维码图片
     *
     * @param content 要编码的字符串（如微信登录 URL）
     * @param size    二维码边长（像素）
     * @return 生成的图片，失败返回 null（调用方显示占位文字）
     */
    static Image generate(String content, int size) {
        if (content == null || content.trim().isEmpty()) {
            Log.w(TAG, "content is null or empty");
            return null;
        }
        Image image = tryGenerate(content, size, ErrorCorrectionLevel.M);
        if (image == null) {
            Log.w(TAG, "QR generation failed with ECC M, retrying with L");
            image = tryGenerate(content, size, ErrorCorrectionLevel.L);
        }
        return image;
    }

    private static Image tryGenerate(String content, int size, ErrorCorrectionLevel eccLevel) {
        try {
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.ERROR_CORRECTION, eccLevel);
            hints.put(EncodeHintType.MARGIN, 1);

            BitMatrix matrix = new QRCodeWriter()
                    .encode(content, BarcodeFormat.QR_CODE, size, size, hints);
            int width = matrix.getWidth();
            int height = matrix.getHeight();
            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                int offset = y * width;
                for (int x = 0; x < width; x++) {
                    // 黑模块 / 白底：不随主题变化，深色主题下二维码也要可扫
                    pixels[offset + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                }
            }
            WritableImage image = new WritableImage(width, height);
            image.getPixelWriter().setPixels(0, 0, width, height,
                    PixelFormat.getIntArgbInstance(), pixels, 0, width);
            return image;
        } catch (WriterException e) {
            Log.e(TAG, "WriterException with ECC " + eccLevel + ": " + e.getMessage(), e);
        } catch (Exception e) {
            Log.e(TAG, "Unexpected error with ECC " + eccLevel + ": " + e.getMessage(), e);
        }
        return null;
    }
}

