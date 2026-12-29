package net.wsdjeg.nova.desktop;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

/**
 * 构建期把 {@link NovaLogo} 渲染成 jpackage 需要的图标文件
 *
 * jpackage 的 {@code --icon} 只认各平台自己的容器格式（Windows ico /
 * macOS icns / Linux png），而 Android 端的 logo 是 vector drawable ——
 * 这里用同一份几何在构建期现场画，仓库里不用提二进制图片，也就不会出现
 * 「png 是旧的、vector 改了」这种不一致。
 *
 * 由 :desktop 的 {@code desktopIcon} 任务调用：
 *
 * <pre>
 *   java -Djava.awt.headless=true -cp <:desktop 运行时 classpath> \
 *        net.wsdjeg.nova.desktop.NovaLogoWriter <output-dir>
 * </pre>
 *
 * 产物：{@code nova.png}（512）/ {@code nova.ico}（16..256）/ {@code nova.icns}。
 * 只依赖 JDK 自带的 java.desktop（ImageIO + Java2D），全平台 CI 都能跑。
 */
public final class NovaLogoWriter {

    /** Linux 图标（jpackage --icon 在 Linux 上要一张 png） */
    private static final int PNG_SIZE = 512;
    /** Windows .ico 里逐档写入的尺寸；256 走 PNG 压缩，其余走 BMP 条目 */
    private static final int[] ICO_SIZES = {16, 24, 32, 48, 64, 128, 256};

    private NovaLogoWriter() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("usage: NovaLogoWriter <output-dir>");
            System.exit(1);
        }
        File dir = new File(args[0]);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create output directory: " + dir);
        }
        writePng(new File(dir, "nova.png"));
        writeIco(new File(dir, "nova.ico"));
        writeIcns(new File(dir, "nova.icns"));
    }

    // ==================== PNG ====================

    private static void writePng(File file) throws IOException {
        ImageIO.write(NovaLogo.render(PNG_SIZE), "png", file);
    }

    private static byte[] pngBytes(int size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(NovaLogo.render(size), "png", out);
        return out.toByteArray();
    }

    // ==================== ICO ====================

    /**
     * 写一个 Vista+ 的 .ico
     *
     * 小尺寸条目用 BMP（DIB）—— 资源管理器、任务栏、控制台窗口都认这一种；
     * 256 用内嵌 PNG（Windows 从 Vista 起支持，BMP 版 256 会让 ico 变成 300KB+）。
     *
     * 每个 DIB 条目的 biHeight 是 XOR 掩码 + AND 掩码两倍高，且像素数据自下而上；
     * AND 掩码虽然被 32 位 alpha 忽略，但仍必须写入（每行 4 字节对齐），
     * 少了它资源管理器会按损坏的图标处理。
     */
    private static void writeIco(File file) throws IOException {
        List<byte[]> entries = new ArrayList<>();
        List<Integer> entrySizes = new ArrayList<>();
        for (int size : ICO_SIZES) {
            BufferedImage image = NovaLogo.render(size);
            entries.add(size >= 256 ? pngBytes(256) : dibBytes(image));
            entrySizes.add(size);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // ICONDIR
        out.write(le16(0));                 // reserved
        out.write(le16(1));                 // type = icon
        out.write(le16(entries.size()));

        int offset = 6 + 16 * entries.size();
        for (int i = 0; i < entries.size(); i++) {
            int size = entrySizes.get(i);
            byte[] data = entries.get(i);
            out.write(size >= 256 ? 0 : size);   // 0 表示 256
            out.write(size >= 256 ? 0 : size);
            out.write(0);                        // 调色板颜色数（真彩为 0）
            out.write(0);                        // reserved
            out.write(le16(1));                  // planes
            out.write(le16(32));                 // 位深
            out.write(le32(data.length));
            out.write(le32(offset));
            offset += data.length;
        }
        for (byte[] data : entries) {
            out.write(data);
        }
        Files.write(file.toPath(), out.toByteArray());
    }

    /**
     * 单条 DIB 条目：BITMAPINFOHEADER + 自下而上的 BGRA 像素 + AND 掩码
     *
     * 注意这里必须声明 throws IOException：{@code write(byte[])} 来自
     * OutputStream（声明的，ByteArrayOutputStream 只额外提供了不抛异常的
     * writeBytes），方法自己吞不掉这个检查异常。
     */
    private static byte[] dibBytes(BufferedImage image) throws IOException {
        int width = image.getWidth();
        int height = image.getHeight();
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        // BITMAPINFOHEADER (40 字节)
        out.write(le32(40));
        out.write(le32(width));
        out.write(le32(height * 2));        // XOR + AND
        out.write(le16(1));                 // planes
        out.write(le16(32));                // 32bpp
        out.write(le32(0));                 // BI_RGB
        out.write(le32(width * height * 4));// 图像大小（不含 AND 掩码）
        out.write(le32(0));                 // 水平分辨率
        out.write(le32(0));                 // 垂直分辨率
        out.write(le32(0));                 // 调色板
        out.write(le32(0));                 // 重要颜色数

        // XOR 掩码：自下而上，每像素 B G R A
        for (int y = height - 1; y >= 0; y--) {
            for (int x = 0; x < width; x++) {
                int argb = image.getRGB(x, y);
                out.write((argb) & 0xFF);          // blue
                out.write((argb >> 8) & 0xFF);     // green
                out.write((argb >> 16) & 0xFF);    // red
                out.write((argb >>> 24) & 0xFF);   // alpha
            }
        }

        // AND 掩码：1bpp，每行补齐到 4 字节，自下而上
        int maskRowBytes = ((width + 31) / 32) * 4;
        byte[] mask = new byte[maskRowBytes];
        for (int y = height - 1; y >= 0; y--) {
            java.util.Arrays.fill(mask, (byte) 0);
            for (int x = 0; x < width; x++) {
                if ((image.getRGB(x, y) >>> 24) == 0) {
                    mask[x / 8] |= (byte) (0x80 >>> (x % 8));
                }
            }
            out.write(mask, 0, maskRowBytes);
        }
        return out.toByteArray();
    }

    // ==================== ICNS ====================

    /**
     * 写一个 PNG 型 .icns
     *
     * macOS 从 10.7 起接受 PNG 负载的 icns（icp4..ic10 这一族），不必写老的
     * RLE 格式。这里覆盖 16 / 32 / 64 / 128 / 256 / 512 / 1024 七档，
     * Finder、Dock、Spotlight 各自挑自己要的那张，不会靠放大凑数。
     */
    private static void writeIcns(File file) throws IOException {
        int[] sizes = {16, 32, 64, 128, 256, 512, 1024};
        String[] types = {"icp4", "icp5", "icp6", "ic07", "ic08", "ic09", "ic10"};

        List<byte[]> chunks = new ArrayList<>();
        int total = 8;
        for (int i = 0; i < sizes.length; i++) {
            byte[] png = pngBytes(sizes[i]);
            ByteArrayOutputStream chunk = new ByteArrayOutputStream();
            chunk.write(types[i].getBytes("US-ASCII"));
            chunk.write(be32(png.length + 8));
            chunk.write(png);
            byte[] body = chunk.toByteArray();
            chunks.add(body);
            total += body.length;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("icns".getBytes("US-ASCII"));
        out.write(be32(total));
        for (byte[] chunk : chunks) {
            out.write(chunk);
        }
        Files.write(file.toPath(), out.toByteArray());
    }

    // ==================== 字节序辅助 ====================

    private static byte[] le16(int value) {
        return new byte[]{(byte) (value & 0xFF), (byte) ((value >> 8) & 0xFF)};
    }

    private static byte[] le32(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }

    private static byte[] be32(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array();
    }
}

