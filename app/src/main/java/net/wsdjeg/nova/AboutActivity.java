package net.wsdjeg.nova;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.noties.markwon.Markwon;
import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.core.MarkwonTheme;
import io.noties.markwon.MarkwonConfiguration;
import io.noties.markwon.MarkwonSpansFactory;
import org.commonmark.node.Code;
import io.noties.markwon.ext.tables.TablePlugin;
import io.noties.markwon.ext.tasklist.TaskListPlugin;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.html.HtmlPlugin;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class AboutActivity extends AppCompatActivity {

    private static final String TAG = "AboutActivity";

    // GitHub API：获取所有 releases（含 prerelease）
    private static final String GITHUB_API_RELEASES =
            "https://api.github.com/repos/wsdjeg/Nova/releases?per_page=10";
    // GitHub API：直接通过 tag 获取 prerelease（fallback，当 /releases 列表未返回 prerelease 时使用）
    private static final String GITHUB_API_PRERELEASE_TAG =
            "https://api.github.com/repos/wsdjeg/Nova/releases/tags/prerelease";
    // GitHub 仓库
    private static final String GITHUB_URL = "https://github.com/wsdjeg/Nova";
    // chat.nvim 官网
    private static final String CHAT_NVIM_URL = "https://nvim.chat";
    // 更新日志
    private static final String CHANGELOG_URL =
            "https://github.com/wsdjeg/Nova/blob/master/CHANGELOG.md";
    // 问题反馈（GitHub Issues）
    private static final String ISSUES_URL = "https://github.com/wsdjeg/Nova/issues";
    // SharedPreferences 用于 ETag 缓存，减少 API 调用次数（避免 403 速率限制）
    private static final String PREFS_NAME = "nova_update_cache";
    private static final String KEY_ETAG_RELEASES = "etag_releases";
    private static final String KEY_CACHED_RELEASES = "cached_releases";
    private static final String KEY_ETAG_PRERELEASE = "etag_prerelease";
    private static final String KEY_CACHED_PRERELEASE = "cached_prerelease";

    private OkHttpClient httpClient;
    private Markwon markwon;
    private AlertDialog downloadDialog;
    private ProgressBar downloadProgressBar;
    private TextView downloadProgressText;
    private Call downloadCall;
    private String buildInfoText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);

        // 设置 Toolbar
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setTitle(R.string.title_about);

        // 设置返回箭头颜色为白色
        Drawable navigationIcon = toolbar.getNavigationIcon();
        if (navigationIcon != null) {
            navigationIcon.setColorFilter(
                    ContextCompat.getColor(this, android.R.color.white),
                    PorterDuff.Mode.SRC_IN);
            toolbar.setNavigationIcon(navigationIcon);
        }

        setVersionText();
        setupLinks();
        setupCheckUpdate();

        httpClient = new OkHttpClient();

        // 初始化 Markwon，用于渲染 Markdown 格式的更新日志
        markwon = Markwon.builder(this)
            .usePlugin(new AbstractMarkwonPlugin() {
                @Override
                public void configureTheme(@NonNull MarkwonTheme.Builder builder) {
                    builder.headingTextSizeMultipliers(new float[]{
                        1.28f, // H1 -> 18sp
                        1.14f, // H2 -> 16sp
                        1.07f, // H3 -> 15sp
                        1.00f, // H4 -> 14sp
                        0.93f, // H5 -> 13sp
                        0.86f  // H6 -> 12sp
                    });
                }
                @Override
                public void configureSpansFactory(@NonNull MarkwonSpansFactory.Builder builder) {
                    builder.setFactory(Code.class, (configuration, renderProps) ->
                        new InlineCodeSpan(0, getResources().getDisplayMetrics().density));
                }

                @Override
                public void configureConfiguration(@NonNull MarkwonConfiguration.Builder builder) {
                    // 代码块语法高亮：与消息气泡共用同一实现
                    builder.syntaxHighlight(NovaSyntaxHighlight.create(AboutActivity.this, false));
                }
            })
            // 表格预排版，避免首帧按"零宽 + 单行高"测量造成一次塌陷
            .usePlugin(new TablePremeasurePlugin())
            .usePlugin(TablePlugin.create(this))
            .usePlugin(TaskListPlugin.create(this))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(HtmlPlugin.create())
            .build();
    }

    // ── 版本信息 ──────────────────────────────────────────────────

    private void setVersionText() {
        TextView tvVersion = findViewById(R.id.tv_version);
        TextView tvBuild = findViewById(R.id.tv_build);

        String version;
        String buildLabel;

        try {
            PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            version = (pInfo.versionName != null) ? pInfo.versionName : "unknown";

            // APK 文件修改时间近似为构建时间
            long buildTime = new File(pInfo.applicationInfo.sourceDir).lastModified();
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
            String buildDate = sdf.format(new Date(buildTime));

            // 开发版版本号形如 3.3.0-dev-300ee6d：
            // Version 行只显示 3.3.0-dev，commit hash 归入 Build 行
            String commit = extractDevCommitHash(version);
            if (commit != null) {
                int idx = version.indexOf("-dev-");
                if (idx >= 0) {
                    version = version.substring(0, idx + 4);
                }
                buildLabel = getString(R.string.about_build_format, commit, buildDate);
            } else {
                // 稳定版或本地未注入 hash 的开发版：只展示构建日期
                buildLabel = getString(R.string.about_build_date_only, buildDate);
            }
        } catch (PackageManager.NameNotFoundException e) {
            version = "1.0.0";
            buildLabel = getString(R.string.about_build_date_only,
                    getString(R.string.about_build_date_unknown));
        }

        tvVersion.setText(getString(R.string.about_version_format, version));
        tvBuild.setText(buildLabel);

        buildInfoText = getString(R.string.about_copy_info, version, buildLabel);

        View versionInfo = findViewById(R.id.version_info);
        versionInfo.setOnClickListener(v -> copyBuildInfo());
        versionInfo.setOnLongClickListener(v -> {
            copyBuildInfo();
            return true;
        });
    }

    /**
     * 复制完整构建信息到剪贴板。
     */
    private void copyBuildInfo() {
        if (buildInfoText == null) return;
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(
                ClipData.newPlainText(getString(R.string.app_name), buildInfoText));
        Toast.makeText(this, getString(R.string.about_build_info_copied),
                Toast.LENGTH_SHORT).show();
    }

    private String getCurrentVersion() {
        try {
            PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pInfo.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "unknown";
        }
    }

    // ── 链接 ──────────────────────────────────────────────────────

    private void setupLinks() {
        addLinkRow(R.string.github_repo, R.string.about_link_github_subtitle,
                R.drawable.ic_about_github, () -> openUrl(GITHUB_URL));
        addLinkRow(R.string.chat_nvim_site, R.string.about_link_chat_nvim_subtitle,
                R.drawable.ic_about_globe, () -> openUrl(CHAT_NVIM_URL));
        addLinkRow(R.string.about_link_changelog_title, R.string.about_link_changelog_subtitle,
                R.drawable.ic_about_history, () -> openUrl(CHANGELOG_URL));
        addLinkRow(R.string.about_link_issues_title, R.string.about_link_issues_subtitle,
                R.drawable.ic_about_bug, () -> openUrl(ISSUES_URL));
    }

    /**
     * 往项目链接卡片中追加一个设置样式的列表项。
     * 每一项都是整行可点击，并自动处理首行分隔线。
     */
    private void addLinkRow(int titleRes, int subtitleRes, int iconRes, Runnable action) {
        LinearLayout container = findViewById(R.id.layout_links);
        View row = LayoutInflater.from(this)
                .inflate(R.layout.item_about_link, container, false);

        TextView tvTitle = row.findViewById(R.id.tv_link_title);
        TextView tvSubtitle = row.findViewById(R.id.tv_link_subtitle);
        ImageView ivIcon = row.findViewById(R.id.iv_link_icon);

        tvTitle.setText(titleRes);
        tvSubtitle.setText(subtitleRes);
        ivIcon.setImageResource(iconRes);
        row.findViewById(R.id.link_divider).setVisibility(
                container.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        row.setOnClickListener(v -> action.run());
        container.addView(row);
    }

    private void openUrl(String url) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        startActivity(intent);
    }

    // ── 检查更新 ──────────────────────────────────────────────────

    private void setupCheckUpdate() {
        addLinkRow(R.string.check_update, R.string.about_link_check_update_subtitle,
                R.drawable.ic_about_refresh, this::checkForUpdates);
    }

    /**
     * 从 GitHub API 获取 releases，检查是否有新版本。
     *
     * 开发版（versionName 含 -dev）：
     *   CI 构建时会在版本号中注入 commit hash（如 3.0-dev-abc1234）。
     *   先检查是否有更新的正式版（如当前 3.1.0-dev 对应的 v3.1.0 已发布），
     *   有则优先提示升级到正式版；否则比较唯一 prerelease 的 commit hash。
     *   hash 相同 -> 已是最新；hash 不同 -> 有新开发版可更新。
     *
     * 稳定版（versionName 不含 -dev）：
     *   遍历所有 release，分别找到最新稳定版和最新预发布版，
     *   通过版本号比较选出真正最新的，再与当前版本比较决定是否提示更新。
     */
    private void checkForUpdates() {
        ProgressDialog loading = new ProgressDialog(this);
        loading.setMessage(getString(R.string.checking_update));
        loading.setCancelable(false);
        loading.show();

        // 读取缓存的 ETag，发送 If-None-Match 头以减少 API 调用
        // GitHub 返回 304 时不消耗速率限制配额
        String etag = getPrefs().getString(KEY_ETAG_RELEASES, null);
        Request.Builder reqBuilder = new Request.Builder()
                .url(GITHUB_API_RELEASES)
                .header("Accept", "application/vnd.github.v3+json")
                .header("User-Agent", "Nova-Android");
        if (etag != null) {
            reqBuilder.header("If-None-Match", etag);
        }
        Request request = reqBuilder.build();

        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                runOnUiThread(() -> {
                    loading.dismiss();
                    Toast.makeText(AboutActivity.this,
                            getString(R.string.check_update_failed, e.getMessage()),
                            Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                runOnUiThread(() -> loading.dismiss());

                // 304 Not Modified: 使用缓存的响应（不消耗速率限制配额）
                if (response.code() == 304) {
                    String cachedBody = getPrefs().getString(KEY_CACHED_RELEASES, null);
                    if (cachedBody != null) {
                        try {
                            String currentVersion = getCurrentVersion();
                            JSONArray releases = new JSONArray(cachedBody);
                            processReleases(releases, currentVersion);
                        } catch (Exception e) {
                            Log.e(TAG, "解析缓存 releases 失败", e);
                            runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                                    getString(R.string.check_update_failed_cache),
                                    Toast.LENGTH_SHORT).show());
                        }
                    } else {
                        runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                                getString(R.string.check_update_failed_no_cache),
                                Toast.LENGTH_SHORT).show());
                    }
                    return;
                }

                if (!response.isSuccessful()) {
                    final int code = response.code();
                    if (code == 403) {
                        // GitHub API 速率限制（未认证 60 次/小时）
                        String resetEpoch = response.header("X-RateLimit-Reset");
                        runOnUiThread(() -> showRateLimitError(resetEpoch));
                    } else {
                        runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                                getString(R.string.check_update_failed_http, code),
                                Toast.LENGTH_SHORT).show());
                    }
                    return;
                }

                try {
                    String bodyStr = response.body().string();
                    // 缓存 ETag 和响应体，下次请求可发送 If-None-Match
                    String newEtag = response.header("ETag");
                    if (newEtag != null) {
                        saveCachedString(KEY_ETAG_RELEASES, newEtag);
                        saveCachedString(KEY_CACHED_RELEASES, bodyStr);
                    }
                    JSONArray releases = new JSONArray(bodyStr);

                    processReleases(releases, getCurrentVersion());

                } catch (Exception e) {
                    Log.e(TAG, "解析 release JSON 失败", e);
                    runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                            getString(R.string.parse_update_failed), Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    /**
     * 处理 releases 列表，判断是否有新版本。
     * 被 checkForUpdates() 的 200 和 304 响应共用。
     */
    private void processReleases(JSONArray releases, String currentVersion) {
        try {
            if (releases.length() == 0) {
                runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                        getString(R.string.no_versions_available), Toast.LENGTH_SHORT).show());
                return;
            }

            boolean isDev = currentVersion.contains("-dev");

            if (isDev) {
                // 开发版：先检查是否有更新的正式版（如同号正式版已发布）
                JSONObject latestStable = null;
                for (int i = 0; i < releases.length(); i++) {
                    JSONObject release = releases.getJSONObject(i);
                    if (!release.optBoolean("prerelease", false)) {
                        latestStable = release;
                        break;
                    }
                }
                if (latestStable != null) {
                    String stableVer = extractVersion(latestStable);
                    // compareVersions 中 -dev 视为低于同号正式版：
                    // 本地 3.1.0-dev-xxx < 正式版 3.1.0 时，提示升级到正式版
                    if (compareVersions(stableVer, currentVersion) > 0) {
                        showReleaseUpdate(latestStable, false);
                        return;
                    }
                }

                // 开发版：找到 prerelease，比较 commit hash
                JSONObject prerelease = null;
                for (int i = 0; i < releases.length(); i++) {
                    JSONObject release = releases.getJSONObject(i);
                    if (release.optBoolean("prerelease", false)) {
                        prerelease = release;
                        break;
                    }
                }

                if (prerelease == null) {
                    // GitHub /releases 列表 API 有时不返回 prerelease
                    // （CI 使用 delete + recreate 方式更新 prerelease 时可能出现此问题）
                    // Fallback: 直接通过 tag 获取 prerelease
                    fetchPrereleaseByTag(currentVersion);
                    return;
                }

                String remoteHash = extractDevCommitHash(extractVersion(prerelease));
                String localHash = extractDevCommitHash(currentVersion);

                // commit hash 相同 -> 已是最新
                if (remoteHash != null && remoteHash.equals(localHash)) {
                    final String curVer = currentVersion;
                    runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                            getString(R.string.latest_dev_version, curVer),
                            Toast.LENGTH_SHORT).show());
                    return;
                }

                // 有新开发版，展示更新对话框
                showReleaseUpdate(prerelease, true);
                return;
            }

            // 稳定版：遍历 releases 找到最新版本进行比较
            JSONObject latestStable = null;
            JSONObject latestPrerelease = null;

            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.getJSONObject(i);
                boolean isPre = release.optBoolean("prerelease", false);
                if (isPre) {
                    if (latestPrerelease == null) {
                        latestPrerelease = release;
                    }
                } else {
                    if (latestStable == null) {
                        latestStable = release;
                    }
                }
                // 两者都找到后提前退出
                if (latestStable != null && latestPrerelease != null) break;
            }

            // 选择要展示的 release：
            // 优先稳定版；仅当预发布版本号严格大于稳定版时才选预发布
            JSONObject latest;
            if (latestStable != null && latestPrerelease != null) {
                String stableVer = extractVersion(latestStable);
                String preVer = extractVersion(latestPrerelease);
                latest = (compareVersions(preVer, stableVer) > 0)
                        ? latestPrerelease : latestStable;
            } else {
                latest = (latestStable != null) ? latestStable : latestPrerelease;
            }

            if (latest == null) {
                runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                        getString(R.string.no_versions_available), Toast.LENGTH_SHORT).show());
                return;
            }

            // 版本比较：获取到的版本不比当前版本新时，提示已最新
            String latestVer = extractVersion(latest);
            if (compareVersions(latestVer, currentVersion) <= 0) {
                final String curVer = currentVersion;
                runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                        getString(R.string.latest_version, curVer),
                        Toast.LENGTH_SHORT).show());
                return;
            }

            showReleaseUpdate(latest, latest.optBoolean("prerelease", false));

        } catch (Exception e) {
            Log.e(TAG, "解析 release JSON 失败", e);
            runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                    getString(R.string.parse_update_failed), Toast.LENGTH_SHORT).show());
        }
    }

    /**
     * 显示 GitHub API 速率限制错误对话框。
     * @param resetEpoch 速率限制重置时间（Unix 时间戳秒数），可能为 null
     */
    private void showRateLimitError(String resetEpoch) {
        String message = getString(R.string.github_rate_limit);
        if (resetEpoch != null) {
            try {
                long resetTime = Long.parseLong(resetEpoch) * 1000;
                SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
                message += getString(R.string.rate_limit_reset, sdf.format(new Date(resetTime)));
            } catch (NumberFormatException ignored) {
                message += getString(R.string.try_again_later);
            }
        } else {
            message += getString(R.string.try_again_later);
        }

        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.check_update_failed_title))
                .setMessage(message)
                .setPositiveButton(getString(R.string.open_in_browser), (d, w) ->
                        openUrl("https://github.com/wsdjeg/Nova/releases"))
                .setNegativeButton(getString(R.string.close), null)
                .show();
    }

    // ── ETag 缓存工具方法 ──────────────────────────────────────────

    private SharedPreferences getPrefs() {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
    }

    private void saveCachedString(String key, String value) {
        try {
            getPrefs().edit().putString(key, value).apply();
        } catch (Exception e) {
            Log.w(TAG, "缓存写入失败: " + key, e);
        }
    }

    /**
     * Fallback: 直接通过 tag 获取 prerelease。
     * 当 /releases 列表 API 未返回 prerelease 时调用。
     * GitHub 的 /releases 列表端点在某些情况下（如 CI 使用 delete + recreate
     * 方式更新 prerelease）可能不返回 prerelease，但 /releases/tags/prerelease
     * 可以正常获取。
     */
    private void fetchPrereleaseByTag(String currentVersion) {
        // 读取缓存的 ETag
        String etag = getPrefs().getString(KEY_ETAG_PRERELEASE, null);
        Request.Builder reqBuilder = new Request.Builder()
                .url(GITHUB_API_PRERELEASE_TAG)
                .header("Accept", "application/vnd.github.v3+json")
                .header("User-Agent", "Nova-Android");
        if (etag != null) {
            reqBuilder.header("If-None-Match", etag);
        }
        Request request = reqBuilder.build();

        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                        getString(R.string.no_dev_version),
                        Toast.LENGTH_SHORT).show());
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                // 304 Not Modified: 使用缓存的响应
                if (response.code() == 304) {
                    String cachedBody = getPrefs().getString(KEY_CACHED_PRERELEASE, null);
                    if (cachedBody != null) {
                        try {
                            JSONObject prerelease = new JSONObject(cachedBody);
                            compareAndShowPrerelease(prerelease, currentVersion);
                        } catch (Exception e) {
                            Log.e(TAG, "解析缓存 prerelease 失败", e);
                            runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                                    getString(R.string.no_dev_version), Toast.LENGTH_SHORT).show());
                        }
                    } else {
                        runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                                getString(R.string.no_dev_version), Toast.LENGTH_SHORT).show());
                    }
                    return;
                }

                if (!response.isSuccessful()) {
                    final int code = response.code();
                    if (code == 403) {
                        String resetEpoch = response.header("X-RateLimit-Reset");
                        runOnUiThread(() -> showRateLimitError(resetEpoch));
                    } else {
                        runOnUiThread(() -> {
                            if (code == 404) {
                                Toast.makeText(AboutActivity.this,
                                        getString(R.string.no_dev_version),
                                        Toast.LENGTH_SHORT).show();
                            } else {
                                Toast.makeText(AboutActivity.this,
                                        getString(R.string.check_update_failed_http, code),
                                        Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                    return;
                }

                try {
                    String bodyStr = response.body().string();
                    // 缓存 ETag 和响应体
                    String newEtag = response.header("ETag");
                    if (newEtag != null) {
                        saveCachedString(KEY_ETAG_PRERELEASE, newEtag);
                        saveCachedString(KEY_CACHED_PRERELEASE, bodyStr);
                    }
                    JSONObject prerelease = new JSONObject(bodyStr);
                    compareAndShowPrerelease(prerelease, currentVersion);

                } catch (Exception e) {
                    Log.e(TAG, "解析 prerelease JSON 失败", e);
                    runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                            getString(R.string.no_dev_version),
                            Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    /**
     * 比较 prerelease 的 commit hash，决定是否展示更新对话框。
     * 被 fetchPrereleaseByTag() 的 200 和 304 响应共用。
     */
    private void compareAndShowPrerelease(JSONObject prerelease, String currentVersion) {
        String remoteHash = extractDevCommitHash(extractVersion(prerelease));
        String localHash = extractDevCommitHash(currentVersion);

        // commit hash 相同 -> 已是最新
        if (remoteHash != null && remoteHash.equals(localHash)) {
            final String curVer = currentVersion;
            runOnUiThread(() -> Toast.makeText(AboutActivity.this,
                    getString(R.string.latest_dev_version, curVer),
                    Toast.LENGTH_SHORT).show());
            return;
        }

        // 有新开发版，展示更新对话框
        showReleaseUpdate(prerelease, true);
    }

    /**
     * 稳定版 tag_name: "v3.0.0" -> "3.0.0"
     * 预发布 tag_name: "prerelease"（无法提取版本号，改用 name）
     * name: "Release v3.0.0" / "PreRelease v3.0-dev-abc1234" -> "3.0.0" / "3.0-dev-abc1234"
     */
    private String extractVersion(JSONObject release) {
        // 稳定版优先从 tag_name 提取
        String tagName = release.optString("tag_name", "");
        if (tagName.startsWith("v") && !tagName.equals("prerelease")) {
            return tagName.substring(1);
        }
        // 预发布从 name 中提取版本号
        String name = release.optString("name", "");
        Matcher m = Pattern.compile("v(\\d[\\d.]*[-\\w]*)").matcher(name);
        if (m.find()) {
            return m.group(1);
        }
        return "";
    }

    /**
     * 比较两个版本号字符串。
     * 支持 "3.0.0"、"3.1"、"3.1-dev" 等格式。
     * -dev 后缀视为同版本的预发布（低于正式版）。
     *
     * @return >0 表示 v1 > v2，0 表示相等，<0 表示 v1 < v2
     */
    private int compareVersions(String v1, String v2) {
        if (v1 == null || v1.isEmpty()) return -1;
        if (v2 == null || v2.isEmpty()) return 1;

        // 处理 -dev 后缀
        boolean isDev1 = v1.contains("-dev");
        boolean isDev2 = v2.contains("-dev");

        // 去掉 -dev 及之后的 commit hash，得到基础版本号
        String base1 = v1.replaceAll("-dev.*$", "").replaceAll("\\.$", "");
        String base2 = v2.replaceAll("-dev.*$", "").replaceAll("\\.$", "");

        String[] parts1 = base1.split("\\.");
        String[] parts2 = base2.split("\\.");

        int maxLen = Math.max(parts1.length, parts2.length);
        for (int i = 0; i < maxLen; i++) {
            int p1 = 0, p2 = 0;
            try {
                p1 = i < parts1.length ? Integer.parseInt(parts1[i]) : 0;
            } catch (NumberFormatException ignored) {}
            try {
                p2 = i < parts2.length ? Integer.parseInt(parts2[i]) : 0;
            } catch (NumberFormatException ignored) {}
            if (p1 != p2) return p1 - p2;
        }

        // 基础版本号相同，-dev 版本低于正式版
        if (isDev1 && !isDev2) return -1;
        if (!isDev1 && isDev2) return 1;
        return 0;
    }

    /**
     * 从版本号中提取 dev 后的 commit hash。
     * 例如 "3.0-dev-abc1234" -> "abc1234"
     * 如果没有 commit hash（例如 "3.0-dev"），返回 null。
     */
    private String extractDevCommitHash(String version) {
        if (version == null) return null;
        int idx = version.indexOf("-dev-");
        if (idx >= 0) {
            return version.substring(idx + 5);
        }
        return null;
    }

    /**
     * 从 release JSON 对象中提取信息并展示更新对话框。
     */
    private void showReleaseUpdate(JSONObject release, boolean isPrerelease) {
        String releaseName = release.optString("name", "");
        String releaseBody = release.optString("body", "");
        String publishedAt = release.optString("published_at", "");

        // 查找 APK 下载链接
        String apkUrl = null;
        String apkName = null;
        long apkSize = 0;
        JSONArray assets = release.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                try {
                    JSONObject asset = assets.getJSONObject(i);
                    String name = asset.optString("name", "");
                    if (name.endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url", "");
                        apkName = name;
                        apkSize = asset.optLong("size", 0);
                        break;
                    }
                } catch (Exception ignored) {}
            }
        }

        final String finalApkUrl = apkUrl;
        final String finalApkName = apkName;
        final long finalApkSize = apkSize;

        runOnUiThread(() -> showUpdateDialog(
                releaseName, releaseBody, publishedAt,
                isPrerelease, finalApkUrl, finalApkName, finalApkSize));
    }

    /**
     * 展示更新信息对话框，用户可选择下载安装或浏览器打开。
     * 更新内容使用 Markwon 渲染 Markdown 格式。
     */
    private void showUpdateDialog(String releaseName, String releaseBody,
                                  String publishedAt, boolean isPrerelease,
                                  String apkUrl, String apkName, long apkSize) {

        String currentVersion = getCurrentVersion();

        // 格式化发布时间
        String dateStr;
        try {
            SimpleDateFormat input = new SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.getDefault());
            input.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date date = input.parse(publishedAt);
            SimpleDateFormat output = new SimpleDateFormat(
                    "yyyy-MM-dd HH:mm", Locale.getDefault());
            dateStr = output.format(date);
        } catch (Exception e) {
            dateStr = publishedAt;
        }

        // 构建信息部分（纯文本）
        StringBuilder info = new StringBuilder();
        info.append(getString(R.string.current_version_label, currentVersion));
        info.append(getString(R.string.latest_version_label, releaseName));
        if (isPrerelease) {
            info.append(getString(R.string.type_prerelease));
        }
        info.append(getString(R.string.release_time, dateStr));
        if (apkSize > 0) {
            info.append(getString(R.string.apk_size, formatFileSize(apkSize)));
        }

        // 加载自定义布局
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_update_info, null);
        TextView tvInfo = dialogView.findViewById(R.id.tv_update_info);
        TextView tvBody = dialogView.findViewById(R.id.tv_update_body);

        tvInfo.setText(info.toString());

        // 使用 Markwon 渲染 Markdown 更新内容
        String bodyContent = (releaseBody != null && !releaseBody.isEmpty())
                ? releaseBody
                : getString(R.string.no_release_notes);
        markwon.setMarkdown(tvBody, MarkdownUtils.preprocessMarkdown(bodyContent));

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.new_version_found));
        builder.setView(dialogView);

        if (apkUrl != null) {
            builder.setPositiveButton(getString(R.string.download_install), (dialog, which) ->
                    downloadAndInstallApk(apkUrl, apkName));
            builder.setNegativeButton(getString(R.string.later), null);
        } else {
            builder.setPositiveButton(getString(R.string.ok), null);
        }

        builder.setNeutralButton(getString(R.string.open_in_browser), (dialog, which) ->
                openUrl("https://github.com/wsdjeg/Nova/releases"));

        builder.show();
    }

    // ── 下载 APK ──────────────────────────────────────────────────

    /**
     * 下载 APK 文件并自动触发安装界面。
     * 使用 OkHttp 异步下载，通过进度对话框显示下载进度。
     */
    private void downloadAndInstallApk(String apkUrl, String apkName) {
        // 清理旧的 APK 文件
        cleanOldApkFiles();

        // 创建下载进度对话框
        View dialogView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_download_progress, null);
        downloadProgressBar = dialogView.findViewById(R.id.progress_bar);
        downloadProgressText = dialogView.findViewById(R.id.progress_text);
        downloadProgressBar.setMax(100);
        downloadProgressBar.setProgress(0);
        downloadProgressText.setText(getString(R.string.preparing_download));

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.downloading_update));
        builder.setView(dialogView);
        builder.setCancelable(false);
        builder.setNegativeButton(getString(R.string.cancel), (dialog, which) -> {
            if (downloadCall != null && !downloadCall.isCanceled()) {
                downloadCall.cancel();
            }
        });
        downloadDialog = builder.show();

        // 发起下载请求
        Request request = new Request.Builder().url(apkUrl).build();
        downloadCall = httpClient.newCall(request);

        downloadCall.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                runOnUiThread(() -> {
                    if (downloadDialog != null && downloadDialog.isShowing()) {
                        downloadDialog.dismiss();
                    }
                    Toast.makeText(AboutActivity.this,
                            getString(R.string.download_failed, e.getMessage()),
                            Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                if (!response.isSuccessful()) {
                    final int code = response.code();
                    runOnUiThread(() -> {
                        if (downloadDialog != null && downloadDialog.isShowing()) {
                            downloadDialog.dismiss();
                        }
                        Toast.makeText(AboutActivity.this,
                                getString(R.string.download_failed_http, code),
                                Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                // 保存到应用专属目录（无需存储权限）
                File downloadDir = getExternalFilesDir(null);
                if (downloadDir == null) {
                    downloadDir = getFilesDir();
                }
                String fileName = (apkName != null) ? apkName : "nova-update.apk";
                File apkFile = new File(downloadDir, fileName);

                InputStream inputStream = null;
                FileOutputStream outputStream = null;
                try {
                    inputStream = response.body().byteStream();
                    outputStream = new FileOutputStream(apkFile);

                    long contentLength = response.body().contentLength();
                    byte[] buffer = new byte[8192];
                    int bytesRead;
                    long totalRead = 0;
                    int lastProgress = -1;

                    while ((bytesRead = inputStream.read(buffer)) != -1) {
                        // 检查是否已取消
                        if (call.isCanceled()) {
                            apkFile.delete();
                            return;
                        }
                        outputStream.write(buffer, 0, bytesRead);
                        totalRead += bytesRead;

                        if (contentLength > 0) {
                            int progress = (int) (totalRead * 100 / contentLength);
                            if (progress != lastProgress) {
                                lastProgress = progress;
                                final int fp = progress;
                                final long ft = totalRead;
                                final long fc = contentLength;
                                runOnUiThread(() -> {
                                    downloadProgressBar.setProgress(fp);
                                    downloadProgressText.setText(
                                            fp + "%  (" + formatFileSize(ft)
                                                    + " / " + formatFileSize(fc) + ")");
                                });
                            }
                        }
                    }

                    outputStream.flush();

                    runOnUiThread(() -> {
                        if (downloadDialog != null && downloadDialog.isShowing()) {
                            downloadDialog.dismiss();
                        }
                        Toast.makeText(AboutActivity.this,
                                getString(R.string.download_complete_installing),
                                Toast.LENGTH_SHORT).show();
                        installApk(apkFile);
                    });

                } catch (Exception e) {
                    Log.e(TAG, "下载文件失败", e);
                    // 清理不完整的文件
                    if (apkFile.exists()) {
                        apkFile.delete();
                    }
                    runOnUiThread(() -> {
                        if (downloadDialog != null && downloadDialog.isShowing()) {
                            downloadDialog.dismiss();
                        }
                        Toast.makeText(AboutActivity.this,
                                getString(R.string.download_failed, e.getMessage()),
                                Toast.LENGTH_SHORT).show();
                    });
                } finally {
                    if (inputStream != null) inputStream.close();
                    if (outputStream != null) outputStream.close();
                }
            }
        });
    }

    // ── 安装 APK ──────────────────────────────────────────────────

    /**
     * 通过 FileProvider 共享 APK 文件，触发系统安装界面。
     */
    private void installApk(File apkFile) {
        try {
            Uri apkUri = FileProvider.getUriForFile(
                    this, getPackageName() + ".fileprovider", apkFile);

            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "启动安装失败", e);
            Toast.makeText(this,
                    getString(R.string.install_failed, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    // ── 工具方法 ──────────────────────────────────────────────────

    /**
     * 清理下载目录中的旧 APK 文件。
     */
    private void cleanOldApkFiles() {
        try {
            File downloadDir = getExternalFilesDir(null);
            if (downloadDir == null) return;
            File[] files = downloadDir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f.getName().endsWith(".apk")) {
                    f.delete();
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "清理旧 APK 失败", e);
        }
    }

    /**
     * 格式化文件大小。
     */
    private String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024));
        return String.format(Locale.getDefault(), "%.2f GB",
                bytes / (1024.0 * 1024 * 1024));
    }

    // ── 菜单 ──────────────────────────────────────────────────────

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}

