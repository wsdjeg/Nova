package net.wsdjeg.nova.desktop;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import net.wsdjeg.nova.core.SettingsStore;

/**
 * 桌面端界面文案（中文 / 英文，就一个 Java 文件）
 *
 * 为什么不是 Android 那套 XML：:desktop 没有资源处理步骤（见 AGENTS.md 的
 * "Desktop UI conventions"）—— 那边既没有 AAPT 也没有 R 类，res/values/strings.xml
 * + values-en/ 根本不会被编译进产物（jpackage 出来的 app-image 里同样没有）。
 * 所以桌面端的「strings.xml」就是本类：**中文原文当 key，英文是值**。
 *
 * 用法（静态导入最省事）：
 *
 *     import static net.wsdjeg.nova.desktop.DesktopStrings.t;
 *     new Button(t("发送"));
 *     setStatus(t("已加载 {0} 个会话", sessions.size()));
 *
 * 规则：
 * - **key 就是中文原文**。中文模式下 t() 原样返回参数，不查表、不做任何替换；
 *   英文模式下才查 EN 表，表里没有的条目回落中文原文 —— 漏翻一条既不会显示空串，
 *   也不会抛异常，所以新增文案可以先只写中文，回头再补英文。
 * - **带动态值就写占位符**（{0} {1} ...），不要在外面拼字符串：
 *   t("共 {0} 个会话，已筛选 {1} 个", total, shown)。英文语序常与中文相反，
 *   只有整句交给表，翻译才能决定顺序。
 * - **只翻译给人看的字**。协议字段（role / reasoning_effort / 引擎名 /
 *   provider 的模块名 / 语言代码）是发给服务端的值，绝不能进这张表；模型名、
 *   引擎展示名、provider display_name 来自服务端，本来就不该翻。
 * - 语言取自 SettingsStore#getLanguage()（与 Android 端同一个 key）：
 *   LANGUAGE_ENGLISH -> 英文，LANGUAGE_CHINESE -> 中文，
 *   LANGUAGE_SYSTEM（默认）-> 跟系统 Locale，非 zh 开头就用英文。
 * - 语言是**进程级**设置：改了之后已经建好的控件不会变（JavaFX 的 Label 文本
 *   是创建时的快照），所以设置页保存后提示「重启后生效」，与主题同一套口径。
 *   语言在 DesktopApp#start 里算一次（建任何控件之前）。
 * - 表按页面分组，加一条翻译只改这一个文件；某个页面迁移时会连带补齐它用到的条目。
 */
final class DesktopStrings {

    private DesktopStrings() {
    }

    /** 英文表：中文原文 -> 英文译文。缺条目 = 回落中文原文 */
    private static final Map<String, String> EN = new HashMap<>();

    static {
        // ── 通用 ──────────────────────────────────────────────
        EN.put("未配置账号", "No account configured");
        EN.put("未配置账号（服务器地址 + API Key）", "No account configured (server URL + API key)");
        EN.put("请先配置账号（服务器地址 + API Key）", "Configure an account first (server URL + API key)");
        EN.put("请先选择一个会话", "Select a session first");
        EN.put("跟随系统", "Follow system");
        EN.put("自动", "Auto");
        EN.put("刷新", "Refresh");
        EN.put("复制", "Copy");
        EN.put("删除", "Delete");
        EN.put("保存", "Save");
        EN.put("已复制到剪贴板", "Copied to clipboard");

        // ── 主窗口（DesktopApp）───────────────────────────────
        EN.put("刷新会话", "Refresh");
        EN.put("新建会话", "New session");
        EN.put("账号", "Accounts");
        EN.put("回收站", "Trash");
        EN.put("用量统计", "Usage stats");
        EN.put("服务端日志", "Server logs");
        EN.put("设置", "Settings");
        EN.put("关于", "About");
        EN.put("会话设置…", "Session settings…");
        EN.put("重命名…", "Rename…");
        EN.put("切换置顶", "Toggle pin");
        EN.put("删除…", "Delete…");
        EN.put("会话设置 · {0}", "Session settings · {0}");
        EN.put("关于 Nova", "About Nova");
        EN.put("服务端运行日志", "Server runtime logs");
        EN.put("会话回收站", "Session trash");
        EN.put("账号管理", "Accounts");
        EN.put("搜索会话标题…", "Search session titles…");
        EN.put("已从本地缓存载入 {0} 个会话", "Loaded {0} sessions from local cache");
        EN.put("请先在账号管理里配置服务器地址与 API Key",
                "Configure a server URL and API key in Accounts first");
        EN.put("加载会话列表…", "Loading sessions…");
        EN.put("已加载 {0} 个会话", "Loaded {0} sessions");
        EN.put("共 {0} 个会话，已筛选 {1} 个", "{0} sessions, {1} shown");
        EN.put("会话列表加载失败：{0}", "Failed to load sessions: {0}");

        // ── 应用设置（AppSettingsPane）────────────────────────
        EN.put("浅色", "Light");
        EN.put("深色", "Dark");
        EN.put("自动（服务端优先）", "Auto (server first)");
        EN.put("仅服务端", "Server only");
        EN.put("仅本地", "Local only");
        EN.put("（服务端默认）", "(server default)");
        EN.put("主题", "Theme");
        EN.put("语言", "Language");
        EN.put("语音识别方式", "Voice input");
        EN.put("麦克风", "Microphone");
        EN.put("系统默认设备", "System default device");
        EN.put("麦克风已保存，立即生效", "Microphone saved (applies immediately)");
        EN.put("麦克风决定桌面端录音从哪条输入线采集；选错设备会录到一片静音。",
                "The microphone picks which input line desktop recording captures from; "
                        + "a wrong device records plain silence.");
        EN.put("账号标签颜色", "Account tag color");
        EN.put("默认 Provider", "Default provider");
        EN.put("默认 Model", "Default model");
        EN.put("主题已保存（桌面端重启后生效）", "Theme saved (takes effect after restart)");
        EN.put("语言已保存（重启后生效）", "Language saved (takes effect after restart)");
        EN.put("语音识别方式已保存，立即生效", "Voice input mode saved (applies immediately)");
        EN.put("默认 Provider 已保存", "Default provider saved");
        EN.put("默认 Model 已保存", "Default model saved");
        EN.put("标签颜色已保存", "Tag color saved");
        EN.put("默认 Provider / Model 用于新建会话；留空表示由服务端决定。",
                "Default provider / model are used for new sessions; leave empty to let the server decide.");

        // ── 关于（AboutPane）──────────────────────────────────
        EN.put("检查更新", "Check for updates");
        EN.put("桌面端（JavaFX）", "Desktop (JavaFX)");
        EN.put("版本 {0}", "Version {0}");
        EN.put("复制版本信息", "Copy version info");
        EN.put("版本信息已复制到剪贴板", "Version info copied to clipboard");
        EN.put("Nova 与 Neovim 的 chat.nvim 配合使用；"
                        + "所有会话数据保存在服务端，本机只缓存列表与图片。",
                "Nova works with chat.nvim in Neovim; all session data lives on the server, "
                        + "only the list and images are cached locally.");
        EN.put("正在检查更新…", "Checking for updates…");
        EN.put("检查更新失败：{0}", "Update check failed: {0}");
        EN.put("检查更新失败：HTTP {0}", "Update check failed: HTTP {0}");
        EN.put("检查更新失败：响应为空", "Update check failed: empty response");
        EN.put("检查更新失败：响应里没有版本号", "Update check failed: no version in response");
        EN.put("该仓库还没有发布任何版本", "This repository has no releases yet");
        EN.put("已是最新版本（{0}）", "Already up to date ({0})");
        EN.put("发现新版本：{0}（当前 {1}）", "New version available: {0} (current {1})");

        // ── 会话操作（SessionActions）─────────────────────────
        EN.put("重命名会话", "Rename session");
        EN.put("标题：", "Title:");
        EN.put("已重命名（仅本地）", "Renamed (local only)");
        EN.put("已重命名", "Renamed");
        EN.put("重命名失败：{0}", "Rename failed: {0}");
        EN.put("已置顶（仅本地）", "Pinned (local only)");
        EN.put("已取消置顶（仅本地）", "Unpinned (local only)");
        EN.put("已置顶", "Pinned");
        EN.put("已取消置顶", "Unpinned");
        EN.put("置顶操作失败：{0}", "Pin toggle failed: {0}");
        EN.put("删除会话「{0}」？", "Delete session \"{0}\"?");
        EN.put("删除会话", "Delete session");
        EN.put("已删除本地会话", "Local session deleted");
        EN.put("正在删除会话…", "Deleting session…");
        EN.put("会话已删除", "Session deleted");
        EN.put("会话已删除（服务端已不存在）", "Session deleted (already gone on the server)");
        EN.put("删除失败：{0}", "Delete failed: {0}");

        // ── 会话列表（SessionListCell）────────────────────────
        EN.put("生成中", "generating");

        // ── 账户计量（QuotaCard）──────────────────────────────
        EN.put("配额拉取失败", "Failed to fetch quota");
        EN.put("配额加载中…", "Loading quota…");
        EN.put("上一次拉取失败，显示的是缓存数值", "Last fetch failed; showing cached values");
        EN.put("更新于 {0} 分钟前", "Updated {0} min ago");
        EN.put("更新于 {0} 秒前", "Updated {0} s ago");
        EN.put("账户余额", "Account balance");
        EN.put("不可用（调用会被拒绝）", "Unavailable (calls will be refused)");
        EN.put("赠送 {0}", "Granted {0}");
        EN.put("充值 {0}", "Topped up {0}");

        // ── skill 补全（SkillCompleter）───────────────────────
        EN.put("正在加载 skills…", "Loading skills…");
        EN.put("加载失败：{0}", "Load failed: {0}");
        EN.put("服务端没有可用的 skill", "No skills available on the server");
        EN.put("没有匹配的 skill", "No matching skill");
        EN.put("内置", "built-in");

        // ── 语音输入（DesktopVoiceHelper）─────────────────────
        EN.put("桌面端暂不支持离线识别，请在设置里改用服务端识别",
                "Offline recognition is not available on desktop; switch to server recognition in Settings");
        EN.put("当前账号未配置服务器地址或 API Key",
                "The current account has no server URL or API key");
        EN.put("该服务端没有语音识别接口（旧版服务端），无法识别",
                "This server has no speech recognition endpoint (older server)");
        EN.put("该服务端没有语音识别接口（旧版服务端）",
                "This server has no speech recognition endpoint (older server)");
        EN.put("该服务端没有语音识别接口，请在设置里改用其它方式",
                "This server has no speech recognition endpoint; pick another mode in Settings");
        EN.put("录音失败：{0}", "Recording failed: {0}");
        EN.put("无法启动录音：未找到可用的麦克风",
                "Cannot start recording: no microphone found");
        EN.put("正在录音…再点一次结束", "Recording… click again to finish");
        EN.put("没有听到声音，请再说一次", "No speech detected, please try again");
        EN.put("正在识别…", "Recognizing…");
        EN.put("识别中…", "Recognizing…");
        EN.put("没有识别到内容，请再说一次", "Nothing recognized, please try again");
        EN.put("识别完成", "Recognition done");
        EN.put("识别失败：{0}", "Recognition failed: {0}");
        EN.put("引擎 {0} 不可用，改用服务端默认引擎重试",
                "Engine {0} is unavailable, retrying with the server default");
        EN.put("录到的音量过低，请检查麦克风",
                "Recorded volume is too low; check your microphone");
        EN.put("录到的音量过低，请检查麦克风或在设置里换个输入设备",
                "Recorded volume is too low; check the microphone or pick another input device in Settings");

        // ── 会话回收站（TrashPane）────────────────────────────
        EN.put("没有配置账号", "No account configured");
        EN.put("正在加载回收站…", "Loading trash…");
        EN.put("回收站加载失败（{0}）：{1}", "Failed to load trash ({0}): {1}");
        EN.put("回收站共 {0} 条", "{0} snapshots in trash");
        EN.put("找不到该条目所属的账号", "Could not find the account this snapshot belongs to");
        EN.put("恢复", "Restore");
        EN.put("正在恢复…", "Restoring…");
        EN.put("已恢复会话：{0}", "Session restored: {0}");
        EN.put("已恢复会话", "Session restored");
        EN.put("永久删除", "Delete permanently");
        EN.put("永久删除「{0}」的这份快照？此操作不可撤销。",
                "Permanently delete this snapshot of \"{0}\"? This cannot be undone.");
        EN.put("正在删除…", "Deleting…");
        EN.put("快照已永久删除", "Snapshot deleted permanently");
        EN.put("回收站里已经没有这条快照", "This snapshot is no longer in the trash");
        EN.put("同名会话已存在，服务端拒绝覆盖；请先处理那个会话再恢复",
                "A session with the same name already exists and the server refused to overwrite it; "
                        + "handle that session first, then restore");
        EN.put("快照文件存在但内容不可用", "The snapshot file exists but its content is unusable");
        EN.put("恢复失败：{0}", "Restore failed: {0}");
        // 「删除失败：{0}」已由 SessionActions 一节提供（同值）
        EN.put("未知账号", "Unknown account");
        EN.put("网络异常", "Network error");
        EN.put("{0} 条消息", "{0} messages");

        // ── 用量统计（UsageStatsPane）─────────────────────────
        EN.put("最近 24 小时", "Last 24 hours");
        EN.put("最近 7 天", "Last 7 days");
        EN.put("最近 30 天", "Last 30 days");
        EN.put("全部", "All");
        EN.put("窗口", "Window");
        EN.put("清空统计", "Clear stats");
        EN.put("该窗口内没有用量记录", "No usage records in this window");
        EN.put("正在加载用量统计…", "Loading usage stats…");
        EN.put("{0}：没有用量记录", "{0}: no usage data");
        EN.put("{0} 条记录", "{0} records");
        EN.put("（输入 {0} / 输出 {1}）", " (prompt {0} / completion {1})");
        EN.put("{0} 次请求", "{0} requests");
        EN.put("{0} tokens（输入 {1} / 输出 {2}）",
                "{0} tokens (prompt {1} / completion {2})");
        // 缓存命中段的文案：闪电图标本身是 SVG（NovaIcons.BOLT），不进文案表
        EN.put("缓存命中 {0}%", "cache hit {0}%");
        EN.put("清空用量统计", "Clear usage stats");
        EN.put("清空服务端的全部用量统计（total / hourly / daily 三层都会被删掉）？",
                "Clear all usage statistics on the server (total / hourly / daily will all be wiped)?");
        EN.put("用量统计已清空", "Usage statistics cleared");
        EN.put("清空失败：{0}", "Clear failed: {0}");

        // ── 服务端日志（ServerLogPane）────────────────────────
        EN.put("级别", "Level");
        EN.put("清空日志", "Clear logs");
        EN.put("加载中…", "Loading…");
        EN.put("共 {0} 行", "{0} lines");
        EN.put("已加载 {0} 行 / 服务端共 {1} 行", "{0} loaded / {1} lines on server");
        EN.put("已到最顶部", "Reached the top of the log");
        EN.put("读取日志失败：{0}", "Failed to read logs: {0}");
        EN.put("清空服务端日志", "Clear server logs");
        EN.put("清空服务端的运行时日志缓冲区？",
                "Clear the server's runtime log buffer?");
        EN.put("日志已清空", "Logs cleared");
        EN.put("日志详情", "Log detail");

        // ── 账号管理（AccountManagerPane）─────────────────────
        EN.put("新建", "New");
        EN.put("设为当前", "Set current");
        EN.put("请先选择一个账号", "Select an account first");
        EN.put("账号已添加", "Account added");
        EN.put("账号已更新", "Account updated");
        EN.put("账号已删除", "Account deleted");
        EN.put("已设为当前账号", "Set as current account");
        EN.put("删除账号", "Delete account");
        EN.put("删除账号「{0}」？该账号的本地会话也会一起删除。",
                "Delete account \"{0}\"? Its local sessions will be deleted too.");
        EN.put("导出 JSON", "Export JSON");
        EN.put("导入 JSON", "Import JSON");
        EN.put("导出账号", "Export accounts");
        EN.put("导出成功", "Export succeeded");
        EN.put("导出失败：没有可导出的账号数据", "Export failed: no account data to export");
        EN.put("导出失败：{0}", "Export failed: {0}");
        EN.put("已导出 {0} 个账号到：\n{1}\n\n注意：文件里包含 API Key，请勿随意分享。",
                "Exported {0} accounts to:\n{1}\n\nNote: the file contains API keys - do not share it.");
        EN.put("已导出账号到 {0}", "Accounts exported to {0}");
        EN.put("导入账号", "Import accounts");
        EN.put("读取文件失败：{0}", "Failed to read file: {0}");
        EN.put("导入失败：{0}", "Import failed: {0}");
        EN.put("没有导入任何账号（可能 host 已存在）",
                "No account imported (the host may already exist)");
        EN.put("已导入 {0} 个账号", "Imported {0} accounts");
        EN.put("当前", "Current");
        EN.put("连接中", "Connecting");
        EN.put("已连接", "Connected");
        EN.put("连接失败", "Failed");
        EN.put("当前账号", "Current account");
        EN.put("设为当前账号", "Set as current account");
        EN.put("编辑这个账号", "Edit this account");
        EN.put("删除这个账号", "Delete this account");
        EN.put("启用", "Enable");
        EN.put("启用 / 禁用该账号", "Enable / disable this account");
        EN.put("已禁用", "Disabled");
        EN.put("已启用账号：{0}", "Account enabled: {0}");
        EN.put("已禁用账号：{0}", "Account disabled: {0}");
        EN.put("至少需要保留一个启用的账号", "At least one account must stay enabled");
        EN.put("请先启用该账号，再设为当前账号",
                "Enable this account before setting it as current");
        EN.put("从未使用", "Never used");
        EN.put("刚刚使用", "Used just now");
        EN.put("{0} 分钟前", "{0} min ago");
        EN.put("{0} 小时前", "{0} h ago");

        // ── 账号编辑（AccountEditorPane）──────────────────────
        EN.put("例如：192.168.1.10、chat.example.com 或 https://chat.example.com",
                "e.g. 192.168.1.10, chat.example.com or https://chat.example.com");
        EN.put("留空按协议默认", "Empty = default for scheme");

        // ── 微信扫码登录（WeChatLoginPane）────────────────────
        EN.put("微信登录", "WeChat login");
        EN.put("微信登录 · {0}", "WeChat login · {0}");
        EN.put("已保存的凭证", "Saved credentials");
        EN.put("未配置", "Not configured");
        EN.put("请先保存账号（服务器地址 + API Key）",
                "Save the account first (server URL + API key)");
        EN.put("轮询中…", "Polling…");
        EN.put("开始登录", "Start login");
        EN.put("重新登录", "Log in again");
        EN.put("停止轮询", "Stop polling");
        EN.put("启动中", "Starting");
        EN.put("等待扫码", "Waiting for scan");
        EN.put("已扫码", "Scanned");
        EN.put("刷新中", "Refreshing");
        EN.put("刷新中…", "Refreshing…");
        EN.put("失败", "Failed");
        EN.put("未知", "Unknown");
        EN.put("正在启动微信登录流程…", "Starting the WeChat login flow…");
        EN.put("正在获取二维码…", "Fetching QR code…");
        EN.put("清除中", "Clearing");
        EN.put("清除凭证中…", "Clearing credentials…");
        EN.put("正在清除已保存的微信凭证…", "Clearing the saved WeChat credentials…");
        EN.put("清除凭证失败", "Failed to clear credentials");
        EN.put("轮询超时，请重新开始", "Polling timed out, please start again");
        EN.put("轮询出错", "Polling error");
        EN.put("该账号已经登录过微信", "This account is already logged in to WeChat");
        EN.put("凭证已保存在服务端，无需重新扫码",
                "Credentials are saved on the server; no need to scan again");
        EN.put("登录流程已启动，正在获取二维码",
                "Login flow started; fetching the QR code");
        EN.put("请用手机微信扫描二维码", "Scan the QR code with WeChat on your phone");
        EN.put("扫码后在手机上确认登录", "Confirm the login on your phone after scanning");
        EN.put("已扫码，请在手机上确认登录",
                "Scanned; confirm the login on your phone");
        EN.put("确认后本页会自动刷新", "This page refreshes automatically after confirming");
        EN.put("等待确认…", "Waiting for confirmation…");
        EN.put("微信登录成功", "WeChat login succeeded");
        EN.put("凭证已保存到服务端", "Credentials saved on the server");
        EN.put("二维码已过期，正在换新码", "QR code expired; fetching a new one");
        EN.put("稍等片刻会看到新的二维码", "A new QR code will appear in a moment");
        EN.put("二维码已过期，正在换新码…", "QR code expired; fetching a new one…");
        EN.put("未识别的状态：{0}", "Unknown status: {0}");
        EN.put("二维码生成失败，稍后会自动重试",
                "Failed to generate the QR code; will retry shortly");

        // ── 飞书用户授权（LarkLoginPane）──────────────────────
        EN.put("飞书用户授权", "Lark user authorization");
        EN.put("飞书用户授权 · {0}", "Lark user authorization · {0}");
        EN.put("打开授权链接", "Open authorization link");
        EN.put("复制链接", "Copy link");
        EN.put("提交授权码", "Submit code");
        EN.put("开始授权", "Start authorization");
        EN.put("重新授权", "Re-authorize");
        EN.put("授权链接", "Authorization link");
        EN.put("授权码", "Authorization code");
        EN.put("（尚未获取到授权链接）", "(no authorization link yet)");
        EN.put("（正在获取授权链接）", "(fetching the authorization link)");
        EN.put("（授权链接已过期，正在等待换发新的链接…）",
                "(authorization link expired; waiting for a new one…)");
        EN.put("粘贴重定向 URL 里的 code（或整条 URL）",
                "Paste the code from the redirect URL (or the whole URL)");
        EN.put("在飞书里同意授权后，浏览器会跳到回调地址；把地址里的 code 参数（或整条地址）粘回来。",
                "After you approve in Lark, the browser jumps to the redirect URL; "
                        + "paste the code parameter (or the whole URL) back here.");
        EN.put("正在启动飞书授权流程…", "Starting the Lark authorization flow…");
        EN.put("清除授权中…", "Clearing authorization…");
        EN.put("正在清除已保存的飞书用户授权…",
                "Clearing the saved Lark user authorization…");
        EN.put("清除授权失败", "Failed to clear authorization");
        EN.put("轮询超时", "Polling timed out");
        EN.put("授权链接可能已经过期，请重新开始",
                "The authorization link may have expired; please start again");
        EN.put("轮询出错：{0}", "Polling error: {0}");
        EN.put("已授权", "Authorized");
        EN.put("等待授权", "Waiting for authorization");
        EN.put("换取中", "Exchanging");
        EN.put("换取中…", "Exchanging…");
        EN.put("提交中…", "Submitting…");
        EN.put("该账号已完成过飞书用户授权",
                "This account has completed Lark user authorization");
        EN.put("服务端已保存 token，无需重新走授权流程",
                "The server already holds a token; no need to redo the flow");
        EN.put("请在浏览器里打开授权链接并同意授权",
                "Open the authorization link in a browser and approve it");
        EN.put("授权链接 5 分钟内有效；过期后会自动换发新的",
                "The authorization link is valid for 5 minutes; an expired one is reissued");
        EN.put("已提交授权码，服务端正在换取 token…",
                "Code submitted; the server is exchanging it for a token…");
        EN.put("稍等片刻，本页会自动更新结果",
                "Please wait a moment; this page updates automatically");
        EN.put("飞书用户授权成功", "Lark user authorization succeeded");
        EN.put("token 已保存到服务端", "Token saved on the server");
        EN.put("授权失败", "Authorization failed");
        EN.put("配置错误", "Configuration error");
        EN.put("服务端缺少飞书应用配置（app_id / app_secret）",
                "The server is missing the Lark app configuration (app_id / app_secret)");
        EN.put("access_token 剩余 {0} 秒", "access_token valid for {0} more seconds");
        EN.put("服务端文件: {0}", "Server file: {0}");
        EN.put("回调地址: {0}", "Redirect URI: {0}");
        EN.put("该地址必须在飞书后台「安全设置 → 重定向 URL」里登记，否则授权页会报 20029",
                "This URL must be registered in the Lark console under "
                        + "\"Security Settings -> Redirect URLs\", otherwise the consent page "
                        + "fails with 20029");
        EN.put("请先粘贴授权码或重定向 URL",
                "Paste the authorization code or the redirect URL first");
        EN.put("正在提交授权码…", "Submitting the authorization code…");
        EN.put("提交授权码失败", "Failed to submit the authorization code");
        EN.put("当前没有可用的授权链接（可能已过期，等待换发新的）",
                "No usable authorization link right now (it may have expired; waiting for a new one)");
        EN.put("打开浏览器失败：{0}", "Failed to open the browser: {0}");
        EN.put("当前没有可复制的授权链接", "There is no authorization link to copy");
        EN.put("授权链接已复制到剪贴板", "Authorization link copied to clipboard");

        // ── 图片上传（DesktopUploadHelper）────────────────────
        EN.put("选择图片", "Choose images");
        EN.put("图片", "Images");

        // ── 会话设置（SessionSettingsPane）────────────────────
        EN.put("会话 ID", "Session ID");
        EN.put("复制会话 ID", "Copy session ID");
        EN.put("会话 ID 为空", "Session ID is empty");
        EN.put("已复制会话 ID", "Session ID copied");
        EN.put("会话标题", "Session title");
        EN.put("标题", "Title");
        EN.put("工作目录（cwd）", "Working directory (cwd)");
        EN.put("上传路径", "Upload path");
        EN.put("例如：images/", "e.g. images/");
        EN.put("思考强度", "Reasoning effort");
        EN.put("默认", "Default");
        EN.put("低", "Low");
        EN.put("中", "Medium");
        EN.put("高", "High");
        EN.put("ASR 引擎", "ASR engine");
        EN.put("跟随服务端默认", "Follow server default");
        EN.put("（不可用）", " (unavailable)");
        EN.put("模型加载中…", "Loading models…");
        EN.put("未配置账号或会话为空", "No account configured, or the session is empty");
        EN.put("加载会话信息…", "Loading session info…");
        EN.put("会话信息加载失败：{0}", "Failed to load session info: {0}");
        EN.put("Token 用量：{0}（输入 {1} / 输出 {2}）",
                "Token usage: {0} (prompt {1} / completion {2})");
        EN.put("加载 provider 列表…", "Loading provider list…");
        EN.put("provider 列表加载失败：{0}", "Failed to load provider list: {0}");
        EN.put("账户计量", "Account meters");
        EN.put("配额加载中…（服务端正在刷新）",
                "Loading quota… (the server is refreshing)");
        EN.put("集成桥接", "Integration bridge");
        EN.put("绑定", "Bind");
        EN.put("解绑", "Unbind");
        EN.put("解绑全部", "Unbind all");
        EN.put("（尚无绑定）", "(nothing bound yet)");
        EN.put("该平台已绑定：{0}", "Already bound to this platform: {0}");
        EN.put("已绑定：{0}", "Bound: {0}");
        EN.put("绑定失败：{0}", "Bind failed: {0}");
        EN.put("已解绑：{0}", "Unbound: {0}");
        EN.put("解绑失败：{0}", "Unbind failed: {0}");
        EN.put("已解绑全部集成", "All integrations unbound");
        EN.put("数据尚未加载完成", "Data has not finished loading");
        EN.put("请选择 provider", "Select a provider");
        EN.put("请选择 model", "Select a model");
        EN.put("保存中…", "Saving…");
        EN.put("设置已保存", "Settings saved");
        EN.put("保存失败", "Save failed");

        // ── 聊天页（ChatPane）─────────────────────────────────
        EN.put("发送", "Send");
        EN.put("停止", "Stop");
        EN.put("语音", "Voice");
        EN.put("停止录音", "Stop recording");
        EN.put("重试", "Retry");
        EN.put("清空", "Clear");
        EN.put("预览", "Preview");
        EN.put("会话设置", "Session settings");
        EN.put("输入消息，Ctrl+Enter 发送；输入 / 触发 skill 补全",
                "Type a message, Ctrl+Enter to send; type / for skill completion");
        EN.put("已上传 {0} 张，失败 {1} 张", "Uploaded {0}, failed {1}");
        EN.put("已上传 {0} 张图片", "Uploaded {0} images");
        EN.put("创建会话…", "Creating session…");
        EN.put("已创建会话 {0}", "Session created: {0}");
        EN.put("创建会话失败：{0}", "Failed to create session: {0}");
        EN.put("移除这张图片", "Remove this image");
        EN.put("消息加载失败：{0}", "Failed to load messages: {0}");
        EN.put("已到第一条消息", "Reached the first message");
        EN.put("加载更早的消息…", "Loading older messages…");
        EN.put("已加载 {0} 条更早的消息", "Loaded {0} older messages");
        EN.put("加载更早消息失败：{0}", "Failed to load older messages: {0}");
        EN.put("SSE 不可用：{0}", "SSE unavailable: {0}");
        EN.put("图片还在上传，请稍候…", "Images are still uploading, please wait…");
        EN.put("已发送", "Sent");
        EN.put("已停止", "Stopped");
        EN.put("生成中…", "Generating…");
        EN.put("停止失败：{0}", "Stop failed: {0}");
        EN.put("重试中…", "Retrying…");
        EN.put("已重试", "Retried");
        EN.put("重试失败：{0}", "Retry failed: {0}");
        EN.put("清空这个会话的全部消息？", "Clear all messages in this session?");
        EN.put("清空会话", "Clear session");
        EN.put("正在清空会话…", "Clearing the session…");
        EN.put("会话已清空", "Session cleared");
        EN.put("生成预览…", "Generating preview…");
        EN.put("预览已生成", "Preview generated");
        EN.put("会话预览", "Session preview");
        EN.put("预览失败：{0}", "Preview failed: {0}");
        EN.put("这条消息还不能删除（缺少服务端索引）",
                "This message cannot be deleted yet (no server index)");
        EN.put("消息已删除", "Message deleted");
        EN.put("从会话历史里删除这条消息？",
                "Delete this message from the session history?");
        EN.put("删除消息", "Delete message");
        // 桌面端的图标都是 SVG（NovaIcons），文案里不再内嵌 emoji / 几何符号 ——
        // JavaFX 没有 emoji 字体，那些字符要么缺字、要么掉成黑白字形
        EN.put("思考中…", "Thinking…");
        EN.put("思考过程", "Reasoning");
        EN.put("收起", "Collapse");
        EN.put("展开", "Expand");
    }

    /** 当前是否英文（进程级；设置页改了立刻重算，已建好的控件要重启才会变） */
    private static volatile boolean english = false;

    /** 按设置里的语言偏好算一次本次运行的语言（DesktopApp#start 里调） */
    static void applySettings(SettingsStore settings) {
        setLanguage(settings != null ? settings.getLanguage() : SettingsStore.LANGUAGE_SYSTEM);
    }

    /**
     * 按 SettingsStore.LANGUAGE_* 切换语言
     *
     * LANGUAGE_SYSTEM 跟系统 Locale：以 zh 开头算中文，其余算英文 —— 与 Android 端
     * 「跟随系统」的观感一致（那边由系统的 values / values-en 选择决定）。
     */
    static void setLanguage(int language) {
        if (language == SettingsStore.LANGUAGE_ENGLISH) {
            english = true;
        } else if (language == SettingsStore.LANGUAGE_CHINESE) {
            english = false;
        } else {
            english = !Locale.getDefault().getLanguage()
                    .toLowerCase(Locale.ROOT).startsWith("zh");
        }
    }

    static boolean isEnglish() {
        return english;
    }

    /** 当前语言下的文案：参数是中文原文，也是查英文表的 key */
    static String t(String zh) {
        if (zh == null || !english) {
            return zh;
        }
        String en = EN.get(zh);
        return en != null ? en : zh;
    }

    /**
     * 带占位符的文案
     *
     * {0} / {1} 按参数顺序替换（不走 String.format：中文串里常有 % 和「」这类
     * 字符，套格式串只会给自己找麻烦）。
     */
    static String t(String zh, Object... args) {
        String text = t(zh);
        if (text == null || args == null || args.length == 0) {
            return text;
        }
        for (int i = 0; i < args.length; i++) {
            text = text.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return text;
    }
}

