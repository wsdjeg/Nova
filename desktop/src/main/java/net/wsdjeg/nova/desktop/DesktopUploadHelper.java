package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javafx.stage.FileChooser;
import javafx.stage.Window;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.core.Log;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * 桌面端图片上传辅助（对应 Android 的 ChatUploadHelper）
 *
 * 图片发送链路两端一致（见 AGENTS.md 的 "Image Attachments"）：
 * 1. 选图 -> POST /session/:id/upload?path=images/xxx.png 上传二进制
 * 2. 上传成功返回相对 path -> {@link Listener#onImageUploaded} 交给聊天面板
 *    累积成「待发送附件」
 * 3. 发送时 POST / 带 images: [{ "path": "..." }]
 *
 * 关键规则：**上传返回的 path 必须交出去**。历史上 Android 端只弹 toast 把 path
 * 丢掉，导致图片上传了却永远发不出去。
 *
 * 另外把「本地文件」一起交给上层：气泡用它在本地直接解码缩略图，
 * 不必等 GET /session/:id/file 往返（Android 端对应 sourceUri）。
 */
final class DesktopUploadHelper {

    private static final String TAG = "DesktopUploadHelper";

    interface Listener {
        /**
         * 单张图片上传成功
         *
         * @param relativePath 服务端返回的相对路径（POST / 的 images[].path 要用的值）
         * @param mediaType    上传时声明的 MIME（如 image/png）
         * @param sourceFile   这张图在本机的源文件（本地预览缩略图用，可能为 null）
         */
        void onImageUploaded(String relativePath, String mediaType, File sourceFile);

        /** 全部上传结束（成功 / 失败计数；上传期间禁止发送） */
        void onUploadFinished(int success, int failed);
    }

    private final ApiClient apiClient;
    private final SettingsStore settings;
    private String sessionId;
    private Listener listener;

    /** 是否仍有上传在途（发送前必须检查：path 还没回来，此刻发送等于丢图） */
    private volatile boolean uploading;

    DesktopUploadHelper(ApiClient apiClient, SettingsStore settings) {
        this.apiClient = apiClient;
        this.settings = settings;
    }

    void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    boolean isUploading() {
        return uploading;
    }

    /**
     * 打开系统文件选择器（支持多选图片）并上传
     *
     * @param owner 父窗口（FileChooser 需要）
     */
    void pickAndUpload(Window owner) {
        if (apiClient == null || sessionId == null || sessionId.isEmpty()) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(t("选择图片"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(t("图片"),
                        "*.png", "*.jpg", "*.jpeg", "*.gif", "*.webp", "*.bmp"));
        List<File> files = chooser.showOpenMultipleDialog(owner);
        if (files == null || files.isEmpty()) {
            return;
        }
        uploadAll(files);
    }

    /** 直接上传一组文件（Share 等入口复用，不弹选择器） */
    void uploadAll(List<File> files) {
        if (apiClient == null || sessionId == null || sessionId.isEmpty()
                || files == null || files.isEmpty()) {
            return;
        }
        String uploadDir = settings != null
                ? settings.getDefaultUploadPath(sessionId) : "";
        if (uploadDir == null || uploadDir.isEmpty()) {
            uploadDir = "images/";
        }
        if (!uploadDir.endsWith("/")) {
            uploadDir = uploadDir + "/";
        }

        final int total = files.size();
        final AtomicInteger completed = new AtomicInteger(0);
        final AtomicInteger success = new AtomicInteger(0);
        final AtomicInteger failed = new AtomicInteger(0);
        uploading = true;

        for (File file : files) {
            String name = file.getName();
            if (name == null || name.isEmpty()) {
                name = "image_" + System.currentTimeMillis() + ".png";
            }
            final String relativePath = uploadDir + name;
            final String mediaType = mimeTypeOf(file);

            final byte[] data;
            try {
                data = Files.readAllBytes(file.toPath());
            } catch (IOException e) {
                Log.w(TAG, "read file failed: " + file, e);
                failed.incrementAndGet();
                if (completed.incrementAndGet() >= total) {
                    finish(success.get(), failed.get());
                }
                continue;
            }

            apiClient.uploadFile(sessionId, data, relativePath, mediaType,
                    new ApiClient.UploadCallback() {
                        @Override
                        public void onSuccess(String path, String fullPath, long size) {
                            success.incrementAndGet();
                            if (listener != null && path != null && !path.isEmpty()) {
                                listener.onImageUploaded(path, mediaType, file);
                            }
                            if (completed.incrementAndGet() >= total) {
                                finish(success.get(), failed.get());
                            }
                        }

                        @Override
                        public void onError(String error) {
                            Log.w(TAG, "upload failed: " + relativePath + " : " + error);
                            failed.incrementAndGet();
                            if (completed.incrementAndGet() >= total) {
                                finish(success.get(), failed.get());
                            }
                        }
                    });
        }
    }

    private void finish(int success, int failed) {
        uploading = false;
        if (listener != null) {
            listener.onUploadFinished(success, failed);
        }
    }

    /** 从扩展名推断 MIME（上传时声明；服务端可能归一化，所以不参与任何匹配） */
    private static String mimeTypeOf(File file) {
        String name = file.getName() != null ? file.getName().toLowerCase() : "";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (name.endsWith(".gif")) {
            return "image/gif";
        }
        if (name.endsWith(".webp")) {
            return "image/webp";
        }
        if (name.endsWith(".bmp")) {
            return "image/bmp";
        }
        return "image/png";
    }

}

