package net.wsdjeg.nova.desktop;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import net.wsdjeg.nova.ImageCacheStore;
import net.wsdjeg.nova.api.FileApi;
import net.wsdjeg.nova.core.Log;

/**
 * 桌面端的会话图片加载器（气泡缩略图 / 点击大图）
 *
 * 与 Android 端 SessionImageLoader 同一条链路，缓存规则完全共用 core 的
 * {@link ImageCacheStore}（磁盘布局 / ETag 账本 / 失败记忆 / 键的组成），
 * 这里只保留桌面特有的部分：
 *
 * - 解码器换成 javax.imageio（ImageReader + 源降采样，避免整张 4K 图进内存）
 * - 内存缓存是 LRU 的 Image（JavaFX），键与磁盘键一致（含 maxPx）
 * - 回调统一回到 JavaFX 主线程（ImageView 只能在 FX 线程操作）
 * - 2 线程固定池 + inFlight 合并：同一 path + 同一尺寸只下载一次
 *
 * 数据来源两条，优先级与 Android 一致：
 * 1. 本地文件（刚选图 / 刚发出）：{@link #putLocalFile} 登记的 File 先本地解码，
 *    不必等一次网络往返
 * 2. 服务端端点 GET /session/:id/file?path=（历史消息）——带 If-None-Match 条件请求，
 *    304 时用磁盘副本
 *
 * 失败（404 / 403 / 网络）不抛异常：回调 onFailure，调用方保留文件名标签，
 * 气泡永远不会变成空白框。
 */
final class DesktopImageLoader {
    private static final String TAG = "DesktopImageLoader";

    /** 气泡缩略图的最大边长（px） */
    static final int THUMB_MAX_PX = 320;

    /** 内存缓存上限（张）：桌面端图片数量有限，按条数控制就够 */
    private static final int MEMORY_MAX_ENTRIES = 96;

    interface Callback {
        void onSuccess(Image image);
        void onFailure(int httpCode);
    }

    private final FileApi fileApi;
    private final String sessionId;
    private final ImageCacheStore cacheStore;

    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    /** 内存 LRU：memKey -> Image（synchronized 访问） */
    private final LinkedHashMap<String, Image> memoryCache =
            new LinkedHashMap<String, Image>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
                    return size() > MEMORY_MAX_ENTRIES;
                }
            };

    /** 本地文件覆盖：path -> 本地文件（pending 气泡即时预览） */
    private final Map<String, File> localFiles = new HashMap<>();

    /** 并发请求合并：memKey -> 等待中的回调 */
    private final Map<String, List<Callback>> inFlight = new HashMap<>();

    /**
     * @param fileApi   ApiClient 的 FileApi（阻塞下载）
     * @param sessionId 会话 ID，参与缓存键
     * @param baseUrl   账号的服务器地址，参与缓存键
     * @param cacheDir  磁盘缓存根目录（cacheDir/img_cache）
     */
    DesktopImageLoader(FileApi fileApi, String sessionId, String baseUrl, File cacheDir) {
        this.fileApi = fileApi;
        this.sessionId = sessionId;
        this.cacheStore = new ImageCacheStore(cacheDir, baseUrl, sessionId);
    }

    /** 登记本地文件：同一 path 优先本地解码出图 */
    void putLocalFile(String path, File file) {
        if (path == null || path.isEmpty() || file == null || !file.exists()) {
            return;
        }
        synchronized (localFiles) {
            localFiles.put(path, file);
        }
    }

    /** 加载气泡缩略图 */
    void load(String path, Callback callback) {
        load(path, THUMB_MAX_PX, callback);
    }

    /**
     * 按指定最大边长加载（缩略图 / 大图共用，内存缓存按键分开）
     *
     * 命中内存缓存时回调同步触发（bind 期间直接设上图片，不出占位）。
     */
    void load(final String path, final int maxPx, final Callback callback) {
        if (path == null || path.isEmpty() || callback == null) {
            return;
        }
        final String memKey = cacheStore.memoryKey(path, maxPx);

        Image cached;
        synchronized (memoryCache) {
            cached = memoryCache.get(memKey);
        }
        if (cached != null) {
            callback.onSuccess(cached);
            return;
        }

        if (cacheStore.isRecentlyFailed(path)) {
            callback.onFailure(404);
            return;
        }

        final File localFile;
        synchronized (localFiles) {
            localFile = localFiles.get(path);
        }

        synchronized (inFlight) {
            List<Callback> waiting = inFlight.get(memKey);
            if (waiting != null) {
                waiting.add(callback);
                return;
            }
            waiting = new ArrayList<>();
            waiting.add(callback);
            inFlight.put(memKey, waiting);
        }

        executor.execute(() -> {
            Image image = null;
            int httpCode = 0;
            try {
                int decodePx = Math.max(64, maxPx);
                if (localFile != null && localFile.exists()) {
                    image = decodeFile(localFile, decodePx);
                }
                if (image == null) {
                    LoadResult res = loadFromServer(path, decodePx);
                    image = res.image;
                    httpCode = res.httpCode;
                }
            } catch (Exception e) {
                Log.w(TAG, "load failed: " + path, e);
                httpCode = -1;
            }

            final Image result = image;
            final int resultCode = httpCode;
            if (result != null) {
                synchronized (memoryCache) {
                    memoryCache.put(memKey, result);
                }
                cacheStore.clearFailure(path);
            } else {
                cacheStore.rememberFailure(path);
            }

            List<Callback> waiting;
            synchronized (inFlight) {
                waiting = inFlight.remove(memKey);
            }
            if (waiting == null) {
                return;
            }
            Platform.runLater(() -> {
                for (Callback cb : waiting) {
                    if (result != null) {
                        cb.onSuccess(result);
                    } else {
                        cb.onFailure(resultCode);
                    }
                }
            });
        });
    }

    private static final class LoadResult {
        final Image image;
        final int httpCode;

        LoadResult(Image image, int httpCode) {
            this.image = image;
            this.httpCode = httpCode;
        }
    }

    /**
     * 磁盘缓存 + 服务端端点（阻塞，调用方已在工作线程）
     *
     * 带 If-None-Match 条件请求：304 直接用磁盘副本；失败（404 等）时磁盘若有
     * 旧副本仍可用，老服务端也能显示缓存过的图。
     */
    private LoadResult loadFromServer(String path, int maxPx) {
        String etag = cacheStore.readEtag(path);
        FileApi.FileResult res = fileApi.download(sessionId, path, etag);
        if (res.notModified) {
            byte[] data = cacheStore.readBytes(path);
            if (data != null && data.length > 0) {
                Image img = decodeBytes(data, maxPx);
                if (img != null) {
                    return new LoadResult(img, 304);
                }
            }
            // 磁盘副本丢了：重发一次不带 ETag 的请求
            res = fileApi.download(sessionId, path, null);
        }

        if (res.httpCode != 200 || res.data == null || res.data.length == 0) {
            byte[] data = cacheStore.readBytes(path);
            if (data != null && data.length > 0) {
                Image img = decodeBytes(data, maxPx);
                if (img != null) {
                    return new LoadResult(img, res.httpCode);
                }
            }
            return new LoadResult(null, res.httpCode == 0 ? 404 : res.httpCode);
        }

        cacheStore.writeEntry(path, res.data, res.etag);
        return new LoadResult(decodeBytes(res.data, maxPx), 200);
    }

    // ── 解码 ────────────────────────────────────────────────────

    private Image decodeFile(File file, int maxPx) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(file)) {
            return decodeStream(iis, maxPx);
        } catch (Exception e) {
            Log.w(TAG, "decodeFile failed: " + file, e);
            return null;
        }
    }

    private Image decodeBytes(byte[] data, int maxPx) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(
                new ByteArrayInputStream(data))) {
            return decodeStream(iis, maxPx);
        } catch (Exception e) {
            Log.w(TAG, "decodeBytes failed", e);
            return null;
        }
    }

    /**
     * 用 ImageReader 做源降采样再解码
     *
     * setSourceSubsampling 让解码器跳着读像素，不必先把整张图展开成
     * BufferedImage（手机拍的 4K 图整张解出来是几十 MB）。
     */
    private Image decodeStream(ImageInputStream iis, int maxPx) throws Exception {
        if (iis == null) {
            return null;
        }
        Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
        if (readers == null || !readers.hasNext()) {
            return null;
        }
        ImageReader reader = readers.next();
        try {
            reader.setInput(iis, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width <= 0 || height <= 0) {
                return null;
            }
            int step = 1;
            while (width / (step * 2) >= maxPx && height / (step * 2) >= maxPx) {
                step *= 2;
            }
            ImageReadParam param = reader.getDefaultReadParam();
            if (step > 1) {
                param.setSourceSubsampling(step, step, 0, 0);
            }
            BufferedImage buffered = reader.read(0, param);
            return toFxImage(buffered);
        } finally {
            reader.dispose();
        }
    }

    /**
     * BufferedImage -> JavaFX Image
     *
     * 手动拷像素而不是用 SwingFXUtils：那个类在 javafx-swing 模块里，
     * 桌面端只引了 base / graphics / controls，为一张缩略图多拉一个模块不划算。
     */
    private static Image toFxImage(BufferedImage src) {
        if (src == null) {
            return null;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }
        int[] pixels = src.getRGB(0, 0, w, h, null, 0, w);
        WritableImage fx = new WritableImage(w, h);
        fx.getPixelWriter().setPixels(0, 0, w, h,
                PixelFormat.getIntArgbInstance(), pixels, 0, w);
        return fx;
    }

    /**
     * 页面销毁时释放线程池与内存缓存
     *
     * 磁盘缓存保留（下次进入页面仍可命中）——与 Android 端一致。
     */
    void shutdown() {
        executor.shutdownNow();
        synchronized (memoryCache) {
            memoryCache.clear();
        }
        synchronized (inFlight) {
            inFlight.clear();
        }
    }
}

