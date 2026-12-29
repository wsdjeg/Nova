package net.wsdjeg.nova.desktop;

/**
 * 桌面端版本信息
 *
 * 版本号与 :app 的 {@code app/build.gradle#versionName} 保持一致（发布时一起改）。
 * 桌面端没有 Android 的 BuildConfig / PackageManager 可读，也不为此引入 resources
 * 过滤 —— 一个常量足够，改发布版本时两处一起改即可。
 */
final class NovaVersion {

    /** 与 app/build.gradle 的 versionName 一致（发布时同步修改） */
    static final String VERSION = "3.3.0-dev";

    /** 项目主页（关于页链接 / 更新检查共用） */
    static final String REPO_URL = "https://github.com/wsdjeg/Nova";

    /** GitHub Release API（与 Android 端 AboutActivity 同一个仓库） */
    static final String RELEASES_API =
            "https://api.github.com/repos/wsdjeg/Nova/releases?per_page=10";

    private NovaVersion() {
    }
}

