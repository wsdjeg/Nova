package net.wsdjeg.nova;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * 图片引用模型（服务端只保存 / 转发路径引用，不含 base64 数据）
 *
 * 与 chat.nvim HTTP API 的 images 字段对应：
 * - 请求：POST / 的 images 数组，每项 { "path": "相对或绝对路径" }
 * - 响应：GET /messages 的消息 images 字段，每项 { "path": ..., "media_type": ... }
 *
 * path 是**本地文件路径**（服务端只读本地文件，远程 URL 会被拒绝），
 * 因此必须先 POST /session/{id}/upload 上传，再用服务器返回的 path 引用。
 * 路径必须在服务端 allowed_path 内，否则 POST / 返回 403；
 * 超过 image.max_bytes 返回 413。
 */
public class ImageRef {
    private final String path;   // 相对路径（如 images/photo.png），即上传返回的 path
    private String mediaType;    // 可选 MIME（如 image/png），服务端可能不回传

    public ImageRef(String path) {
        this.path = path;
    }

    public ImageRef(String path, String mediaType) {
        this.path = path;
        this.mediaType = mediaType;
    }

    public String getPath() {
        return path;
    }

    public String getMediaType() {
        return mediaType;
    }

    public void setMediaType(String mediaType) {
        this.mediaType = mediaType;
    }

    /**
     * 取文件名（路径最后一段），用于气泡里紧凑显示
     */
    public String getFileName() {
        if (path == null || path.isEmpty()) return "";
        int idx = path.lastIndexOf('/');
        return idx >= 0 && idx + 1 < path.length() ? path.substring(idx + 1) : path;
    }

    /**
     * 发送用 JSON：服务端接受 { "path": "..." } 或裸路径字符串，这里统一用对象形式
     */
    public JSONObject toJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("path", path != null ? path : "");
            if (mediaType != null && !mediaType.isEmpty()) {
                obj.put("media_type", mediaType);
            }
        } catch (Exception ignored) {
        }
        return obj;
    }

    /**
     * 解析 images 数组（每项是对象 {path, media_type} 或裸路径字符串）
     *
     * @return 解析出的引用列表；无有效项时返回空列表（不返回 null）
     */
    public static List<ImageRef> fromJsonArray(JSONArray array) {
        List<ImageRef> result = new ArrayList<>();
        if (array == null) return result;
        for (int i = 0; i < array.length(); i++) {
            Object raw = array.opt(i);
            if (raw == null) continue;
            if (raw instanceof JSONObject) {
                JSONObject obj = (JSONObject) raw;
                String path = obj.optString("path", "");
                if (path.isEmpty()) continue;
                String mediaType = obj.optString("media_type", "");
                result.add(new ImageRef(path, mediaType.isEmpty() ? null : mediaType));
            } else if (raw instanceof String) {
                String path = (String) raw;
                if (!path.isEmpty()) {
                    result.add(new ImageRef(path));
                }
            }
        }
        return result;
    }

    /**
     * 转成请求体用的 JSONArray
     */
    public static JSONArray toJsonArray(List<ImageRef> images) {
        JSONArray array = new JSONArray();
        if (images == null) return array;
        for (ImageRef ref : images) {
            if (ref != null && ref.getPath() != null && !ref.getPath().isEmpty()) {
                array.put(ref.toJson());
            }
        }
        return array;
    }

    /**
     * 拼成一行可读文本（气泡 / 复制用），例："images/a.png, images/b.png"
     */
    public static String joinPaths(List<ImageRef> images) {
        if (images == null || images.isEmpty()) return "";
        List<String> paths = new ArrayList<>();
        for (ImageRef ref : images) {
            if (ref != null && ref.getPath() != null && !ref.getPath().isEmpty()) {
                paths.add(ref.getPath());
            }
        }
        return join(paths);
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    /**
     * 内容是否相同（DiffUtil 比较与指纹去重用）
     */
    public boolean sameAs(ImageRef other) {
        if (other == null) return false;
        boolean pathEq = path == null ? other.path == null : path.equals(other.path);
        boolean typeEq = mediaType == null ? other.mediaType == null : mediaType.equals(other.mediaType);
        return pathEq && typeEq;
    }

    /**
     * 比较两个图片引用列表是否相同（顺序敏感）
     */
    public static boolean listEquals(List<ImageRef> a, List<ImageRef> b) {
        int sizeA = a == null ? 0 : a.size();
        int sizeB = b == null ? 0 : b.size();
        if (sizeA != sizeB) return false;
        for (int i = 0; i < sizeA; i++) {
            ImageRef ra = a.get(i);
            ImageRef rb = b.get(i);
            if (ra == null || rb == null) {
                if (ra != rb) return false;
                continue;
            }
            if (!ra.sameAs(rb)) return false;
        }
        return true;
    }

    /**
     * 只按路径比较两个引用列表（顺序敏感）
     *
     * 用于"本地待确认气泡 ↔ 服务端回传消息"的匹配：路径是双方都有的权威值，
     * media_type 服务端可以省略或归一化，拿它判等会让匹配失败。
     */
    public static boolean pathsEqual(List<ImageRef> a, List<ImageRef> b) {
        String pa = joinPaths(a);
        String pb = joinPaths(b);
        return pa.equals(pb);
    }
}

