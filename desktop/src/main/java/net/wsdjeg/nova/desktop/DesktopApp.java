package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

import net.wsdjeg.nova.Account;
import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.Provider;
import net.wsdjeg.nova.Session;
import net.wsdjeg.nova.core.Labels;
import net.wsdjeg.nova.core.Platforms;
import net.wsdjeg.nova.core.SessionStore;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * 桌面端主窗口（JavaFX）
 *
 * 最小闭环：
 *   - 注册 Platform / Labels / KeyValueStore 接缝（与 Android 端一一对应）
 *   - 左侧会话列表（GET /sessions），右侧聊天面板（GET /messages + SSE + POST /）
 *   - 会话右键菜单：重命名 / 置顶 / 删除（SessionActions）
 *   - 「账号」按钮打开账号管理面板（AccountManagerPane），改完重建 ApiClient
 *
 * 数据层全部复用 :core：AccountStore / SessionStore / SettingsStore / ApiClient /
 * ChatStreamHelper，两端只有 UI 层不同。
 *
 * 注意：JavaFX 控件只能在 FX 线程创建，因此 ListView / Label 等在 {@link #start}
 * 里 new，而不是做成字段初始化器（字段初始化发生在主线程，早于 FX 线程就绪）。
 *
 * 界面文案走 {@link DesktopStrings}（中文原文当 key，英译在表里）——
 * 语言在 {@link #start} 里算一次，必须早于任何控件创建。
 */
public final class DesktopApp extends Application {

    private DesktopStores stores;
    private DesktopAccountManager accountManager;
    private SessionStore sessionStore;
    private SettingsStore settings;
    private SessionActions sessionActions;

    private ApiClient apiClient;
    private Account activeAccount;

    private ListView<Session> sessionList;
    private Label statusLabel;
    private Label accountLabel;
    private ChatPane chatPane;
    private SplitPane splitPane;
    private Stage accountWindow;
    private Stage settingsWindow;
    private Stage trashWindow;
    private Stage usageWindow;
    private Stage serverLogWindow;
    private Stage appSettingsWindow;
    private Stage aboutWindow;

    /** 数据目录（init 里解析一次；图片缓存目录由它派生） */
    private Path dataDir;

    /**
     * 服务端返回的全量会话（未过滤）
     *
     * 搜索与排序都在 {@link #applySessionFilter()} 里对这份快照做，
     * 因此输入搜索词时不需要重新请求服务端。
     */
    private final List<Session> allSessions = new ArrayList<>();
    /** 会话列表搜索框（匹配标题，不区分大小写，与 Android 一致） */
    private TextField sessionSearch;
    private String searchQuery = "";
    /**
     * 聊天面板当前打开的会话 ID
     *
     * 列表自动刷新会重建 items 并把同一会话选回来；没有这个字段时
     * selectedItemProperty 会再次触发 openSession，每轮刷新都会重连一次 SSE。
     */
    private String openChatSessionId;
    /** 会话列表自动刷新（与 Android 的定时刷新对齐，只是桌面端间隔更长） */
    private static final long SESSION_AUTO_REFRESH_MS = 10_000L;
    private Timeline sessionRefreshTimeline;

    /**
     * 左侧会话列表的宽度比例：窗口宽度的 0.30（落在 1/4 ~ 1/3 之间）
     *
     * 直接用 setDividerPositions(0.28) 只在建场景那一刻有效：SplitPane 的
     * 分隔条位置是「像素」账，最大化 / 全屏后 SplitPane 把多出来的宽度按比例
     * 摊给两个面板，左右会各占一半 —— 会话列表撑到屏幕一半宽很难看。
     * 所以在 {@link #applySidebarWidth()} 里按当前宽度重算（见那里的 clamp）。
     */
    private static final double SIDEBAR_RATIO = 0.30;
    /** 会话列表下限（窄窗口 / 小屏）：不让标题挤成一两个字符 */
    private static final double SIDEBAR_MIN_WIDTH = 240;
    /**
     * 会话列表上限（宽屏 / 全屏）：比例算下来再大也只给这么多
     *
     * 2560px 的全屏 * 0.30 = 768px，列表用不到那么宽，剩下的应该留给聊天区。
     */
    private static final double SIDEBAR_MAX_WIDTH = 420;
    /** 宽度档位（px）：拖窗口边框时 width 每帧都在变，跨档才重算分隔条 */
    private static final int SIDEBAR_WIDTH_BUCKET_PX = 8;
    /** 上一帧的宽度档位（-1 = 还没算过） */
    private int sidebarWidthBucket = -1;

    @Override
    public void init() {
        // 数据目录：~/.local/share/Nova（Linux）/ ~/Library/Application Support/Nova（macOS）
        // Windows 用 %APPDATA%\Nova；JavaFX 没有跨平台的应用数据 API，这里自己判定
        dataDir = dataDir();
        stores = new DesktopStores(dataDir);

        accountManager = new DesktopAccountManager(stores.accounts);
        sessionStore = new SessionStore(stores.sessions, accountManager);
        accountManager.setSessionHook(sessionStore::deleteAccountSessions);
        settings = new SettingsStore(stores.settings);
        sessionActions = new SessionActions(this);
    }

    private static Path dataDir() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String home = System.getProperty("user.home", ".");
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            Path base = Paths.get(appData != null ? appData : home);
            return base.resolve("Nova");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return Paths.get(home, "Library", "Application Support", "Nova");
        }
        return Paths.get(home, ".local", "share", "Nova");
    }

    @Override
    public void start(Stage stage) {
        // 平台接缝必须在任何 ApiClient 调用之前注册（此时 Toolkit 已就绪）
        Platforms.set(new JavaFxPlatform());
        Labels.Holder.set(() -> "New Session");

        // 界面语言要在建第一个控件之前定下来：Label 的文本是创建时的快照，
        // 之后改设置不会回写到已经建好的控件上（设置页因此提示「重启后生效」）。
        DesktopStrings.applySettings(settings);

        rebuildApiClient();

        sessionList = new ListView<>();
        statusLabel = new Label();
        chatPane = new ChatPane(this);

        BorderPane root = new BorderPane();
        root.setTop(buildToolBar());
        root.setCenter(buildSplitPane());
        root.setBottom(statusLabel);
        BorderPane.setMargin(statusLabel, new Insets(4, 8, 4, 8));

        sessionList.setCellFactory(list -> {
            SessionListCell cell = new SessionListCell(accountManager, settings);
            // 右键菜单挂在单元格上：菜单操作的是这一格自己的会话，
            // 不依赖「右键有没有先选中这一行」这种 ListView 自身不保证的行为
            cell.setContextMenu(buildSessionMenu(cell));
            return cell;
        });
        sessionList.getSelectionModel().selectedItemProperty().addListener((obs, old, sel) -> {
            if (sel == null) {
                return;
            }
            // 列表自动刷新会把同一会话重新选中：已经打开的会话不再重开
            // （否则每轮刷新都会重建 SSE 订阅、清空已加载的消息）
            if (sel.getSessionId().equals(openChatSessionId)) {
                return;
            }
            openChatSessionId = sel.getSessionId();
            chatPane.openSession(sel);
        });

        Scene scene = new Scene(root, 1080, 720);
        stage.setTitle("Nova");
        // 与 Android 端同一个 logo：窗口标题栏 / 任务栏 / Dock 都用它
        NovaLogo.applyTo(stage);
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> shutdown());
        stage.show();

        // 首帧的真正宽度要等 stage.show() 之后的布局才有，这里补算一次
        applySidebarWidth();

        // 先渲染本地缓存（秒开），随后再向服务端拉一次最新列表
        loadCachedSessions();
        refreshSessions();
        startAutoRefresh();
    }

    /**
     * 新建一扇归属于主窗口的二级窗口（带标题 + 同一个 Nova logo）
     *
     * 标题与图标都在这里统一设置，各 open*() 方法不再重复写；
     * 少了图标的话任务栏 / Dock 上会显示一堆 Java 默认图标。
     */
    private Stage newOwnedWindow(String title) {
        Stage window = new Stage();
        window.setTitle(title);
        window.initOwner(sessionList.getScene().getWindow());
        NovaLogo.applyTo(window);
        return window;
    }

    /**
     * 载入本地缓存的会话列表（App 启动时先出内容，不等网络）
     *
     * 缓存来自 SessionStore（与 Android 端同一个 JSON 结构），因此离线启动
     * 也能看到上次的会话列表。
     */
    private void loadCachedSessions() {
        if (sessionStore == null) {
            return;
        }
        String accountId = activeAccount != null ? activeAccount.getId() : null;
        List<Session> cached = sessionStore.loadSessions(accountId);
        if (cached == null || cached.isEmpty()) {
            return;
        }
        allSessions.clear();
        allSessions.addAll(cached);
        applySessionFilter();
        setStatus(t("已从本地缓存载入 {0} 个会话", cached.size()));
    }

    /**
     * 开启会话列表定时刷新（对应 Android 端会话列表的自动刷新）
     *
     * 只在「没有窗口处于输入状态」时静默刷新 —— 刷新不会动搜索框与选中的会话，
     * 因此用户正在操作时也不会被打断。
     */
    private void startAutoRefresh() {
        if (sessionRefreshTimeline != null) {
            return;
        }
        sessionRefreshTimeline = new Timeline(new KeyFrame(
                Duration.millis(SESSION_AUTO_REFRESH_MS), e -> {
                    if (apiClient != null) {
                        refreshSessions();
                    }
                }));
        sessionRefreshTimeline.setCycleCount(Timeline.INDEFINITE);
        sessionRefreshTimeline.play();
    }

    private void stopAutoRefresh() {
        if (sessionRefreshTimeline != null) {
            sessionRefreshTimeline.stop();
            sessionRefreshTimeline = null;
        }
    }

    /**
     * 依据当前默认账号重建 ApiClient
     *
     * 账号在管理面板里被改动（改地址 / 换默认 / 删除）后必须重跑这里：
     * ApiClient 持有 baseUrl + apiKey，不重建就会继续打旧服务器。
     */
    private void rebuildApiClient() {
        activeAccount = accountManager.getActiveAccount();
        if (activeAccount != null
                && activeAccount.getUrl() != null && !activeAccount.getUrl().isEmpty()
                && activeAccount.getApiKey() != null && !activeAccount.getApiKey().isEmpty()) {
            apiClient = new ApiClient(activeAccount.getUrl(), activeAccount.getApiKey());
        } else {
            apiClient = null;
        }
        if (accountLabel != null) {
            accountLabel.setText(t("账号：{0}", activeAccount != null
                    ? activeAccount.getDisplayName()
                    : t("未配置账号")));
        }
    }

    /** 会话右键菜单：设置 / 重命名 / 置顶 / 删除 */
    private ContextMenu buildSessionMenu(SessionListCell cell) {
        MenuItem settings = new MenuItem(t("会话设置…"));
        settings.setOnAction(e -> openSessionSettings(cell.getItem()));

        MenuItem rename = new MenuItem(t("重命名…"));
        rename.setOnAction(e -> sessionActions.rename(cell.getItem()));

        MenuItem pin = new MenuItem(t("切换置顶"));
        pin.setOnAction(e -> sessionActions.togglePin(cell.getItem()));

        MenuItem delete = new MenuItem(t("删除…"));
        delete.setOnAction(e -> sessionActions.delete(cell.getItem()));

        return new ContextMenu(settings, rename, pin, delete);
    }

    /**
     * 打开会话设置（供聊天面板的「会话设置」按钮调用）
     *
     * 与列表右键菜单走同一个窗口：同一时间只有一扇，重复点只是前置它。
     */
    void openSessionSettingsFor(Session session) {
        openSessionSettings(session);
    }

    /**
     * 打开会话设置窗口（对应 Android 端 SessionSettingsActivity）
     *
     * 单实例：重复点击只前置已有窗口；窗口里改的是同一个 session，
     * 所以换会话时直接复用这扇窗（load 重新拉数据）。
     */
    private void openSessionSettings(Session session) {
        if (session == null) {
            return;
        }
        if (settingsWindow != null && settingsWindow.isShowing()) {
            settingsWindow.toFront();
            return;
        }
        SessionSettingsPane pane = new SessionSettingsPane(this, session,
                saved -> refreshSessions());
        settingsWindow = newOwnedWindow(t("会话设置 · {0}", session.getTitle()));
        settingsWindow.setScene(new Scene(pane, 620, 620));
        settingsWindow.setOnCloseRequest(e -> settingsWindow = null);
        settingsWindow.show();
        pane.load();
    }

    private ToolBar buildToolBar() {
        Button refresh = new Button(t("刷新会话"));
        refresh.setOnAction(e -> refreshSessions());

        Button newSession = new Button(t("新建会话"));
        newSession.setOnAction(e -> chatPane.createSession());

        Button accounts = new Button(t("账号"));
        accounts.setOnAction(e -> openAccountManager());

        Button trash = new Button(t("回收站"));
        trash.setOnAction(e -> openTrash());

        Button usage = new Button(t("用量统计"));
        usage.setOnAction(e -> openUsageStats());

        Button serverLogs = new Button(t("服务端日志"));
        serverLogs.setOnAction(e -> openServerLogs());

        Button appSettings = new Button(t("设置"));
        appSettings.setOnAction(e -> openAppSettings());

        Button about = new Button(t("关于"));
        about.setOnAction(e -> openAbout());

        accountLabel = new Label(t("账号：{0}", activeAccount != null
                ? activeAccount.getDisplayName()
                : t("未配置账号")));

        return new ToolBar(refresh, newSession, accounts, trash, usage, serverLogs,
                appSettings, about, accountLabel);
    }

    /** 打开应用设置窗口（单实例；主题 / 语言 / 语音识别方式 / 标签色 / 默认 provider·model） */
    private void openAppSettings() {
        if (appSettingsWindow != null && appSettingsWindow.isShowing()) {
            appSettingsWindow.toFront();
            return;
        }
        AppSettingsPane pane = new AppSettingsPane(this);
        appSettingsWindow = newOwnedWindow(t("设置"));
        appSettingsWindow.setScene(new Scene(pane, 560, 460));
        appSettingsWindow.setOnCloseRequest(e -> appSettingsWindow = null);
        appSettingsWindow.show();
    }

    /** 打开关于窗口（单实例；版本 / 项目地址 / 手动检查更新） */
    private void openAbout() {
        if (aboutWindow != null && aboutWindow.isShowing()) {
            aboutWindow.toFront();
            return;
        }
        AboutPane pane = new AboutPane(this);
        aboutWindow = newOwnedWindow(t("关于 Nova"));
        // 比原来高一点：关于页顶部加了 logo（与 Android 端 AboutActivity 一致）
        aboutWindow.setScene(new Scene(pane, 460, 420));
        aboutWindow.setOnCloseRequest(e -> aboutWindow = null);
        aboutWindow.show();
    }

    /**
     * 打开服务端运行日志窗口（单实例；GET /logs 游标增量轮询）
     *
     * 关窗时必须 stop() 掉自动刷新 —— 否则关了窗口还在每 3 秒打服务端。
     */
    private void openServerLogs() {
        if (serverLogWindow != null && serverLogWindow.isShowing()) {
            serverLogWindow.toFront();
            return;
        }
        ServerLogPane pane = new ServerLogPane(this);
        serverLogWindow = newOwnedWindow(t("服务端运行日志"));
        serverLogWindow.setScene(new Scene(pane, 900, 540));
        serverLogWindow.setOnCloseRequest(e -> {
            pane.stop();
            serverLogWindow = null;
        });
        serverLogWindow.show();
        pane.start();
    }

    /** 打开用量统计窗口（单实例；GET /usage-stats 按窗口 + provider/model 筛选） */
    private void openUsageStats() {
        if (usageWindow != null && usageWindow.isShowing()) {
            usageWindow.toFront();
            return;
        }
        UsageStatsPane pane = new UsageStatsPane(this);
        usageWindow = newOwnedWindow(t("用量统计"));
        usageWindow.setScene(new Scene(pane, 760, 520));
        usageWindow.setOnCloseRequest(e -> usageWindow = null);
        usageWindow.show();
        pane.load();
    }

    /** 打开会话回收站窗口（单实例；跨账号聚合，恢复 / 永久清除） */
    private void openTrash() {
        if (trashWindow != null && trashWindow.isShowing()) {
            trashWindow.toFront();
            return;
        }
        TrashPane pane = new TrashPane(this);
        trashWindow = newOwnedWindow(t("会话回收站"));
        trashWindow.setScene(new Scene(pane, 720, 520));
        trashWindow.setOnCloseRequest(e -> trashWindow = null);
        trashWindow.show();
        pane.load();
    }

    /** 打开账号管理窗口（单实例，重复点击只前置已有窗口） */
    private void openAccountManager() {
        if (accountWindow != null && accountWindow.isShowing()) {
            accountWindow.toFront();
            return;
        }
        AccountManagerPane pane = new AccountManagerPane(accountManager, settings,
                this::onAccountsChanged);
        accountWindow = newOwnedWindow(t("账号管理"));
        accountWindow.setScene(new Scene(pane, 720, 460));
        accountWindow.setOnCloseRequest(e -> accountWindow = null);
        accountWindow.show();
    }

    /**
     * 账号被改动后：重建 ApiClient、清空旧会话列表、重新拉取
     *
     * 旧列表属于改动前的账号（换了默认账号 / 改了地址 / 删了账号），
     * 必须清掉再拉，否则会把上一个服务器的会话留在界面上。
     */
    private void onAccountsChanged() {
        rebuildApiClient();
        allSessions.clear();
        sessionList.getItems().clear();
        // 列表被清空了，签名缓存也要作废：否则新账号的列表若恰好与旧签名相同，
        // applySessionFilter 会认为「没变化」而跳过 setAll，界面一直是空的
        lastListSignature = null;
        // 换账号后旧的「当前聊天会话」不再有效：不清掉的话，
        // 新账号里若恰好有同名 sessionId，选中它会被误判成「已经打开」而跳过
        openChatSessionId = null;
        refreshSessions();
    }

    private SplitPane buildSplitPane() {
        // 搜索框在列表上方（对应 Android 会话列表的搜索栏）
        sessionSearch = new TextField();
        sessionSearch.setPromptText(t("搜索会话标题…"));
        sessionSearch.textProperty().addListener((obs, old, now) -> {
            searchQuery = now != null ? now.trim() : "";
            applySessionFilter();
        });

        VBox left = new VBox(4, sessionSearch, sessionList);
        VBox.setVgrow(sessionList, Priority.ALWAYS);

        splitPane = new SplitPane(left, chatPane);
        splitPane.setOrientation(Orientation.HORIZONTAL);
        // 建场景这一刻还没有真实宽度，先按比例给一个初值；
        // 之后的每次宽度变化（最大化 / 全屏 / 拖边框）由监听重算
        splitPane.setDividerPositions(SIDEBAR_RATIO);
        splitPane.widthProperty().addListener((obs, old, now) -> applySidebarWidth());
        return splitPane;
    }

    /**
     * 按窗口当前宽度重算左侧会话列表的分隔条位置
     *
     * 只在「宽度档位」跨档时动分隔条：拖动窗口边框时 width 每帧都在变，
     * 每帧 setDividerPositions 会和用户拖动分隔条打架。
     * 宽度还 <= 0 说明控件尚未布局，此时什么都不做（保留 SIDEBAR_RATIO 的初值）。
     *
     * 手动拖动分隔条的结果会保留到下一次窗口尺寸变化为止 ——
     * 那时按新宽度重新自动分配，符合「跟着窗口走」的语义。
     */
    private void applySidebarWidth() {
        if (splitPane == null) {
            return;
        }
        double total = splitPane.getWidth();
        if (total <= 0) {
            return;
        }
        int bucket = (int) (total / SIDEBAR_WIDTH_BUCKET_PX);
        if (bucket == sidebarWidthBucket) {
            return;
        }
        sidebarWidthBucket = bucket;
        splitPane.setDividerPositions(sidebarWidth(total) / total);
    }

    /**
     * 左侧会话列表的目标宽度（px）
     *
     * 窗口宽的 {@link #SIDEBAR_RATIO}（1/4 ~ 1/3 之间），再夹进
     * {@link #SIDEBAR_MIN_WIDTH} ~ {@link #SIDEBAR_MAX_WIDTH}；
     * 上下限本身也不允许越过窗口宽的 1/3，否则窄窗口里列表会占掉半屏。
     */
    private static double sidebarWidth(double totalWidth) {
        double third = totalWidth / 3;
        double min = Math.min(SIDEBAR_MIN_WIDTH, third);
        double max = Math.min(SIDEBAR_MAX_WIDTH, third);
        double wanted = totalWidth * SIDEBAR_RATIO;
        if (wanted < min) {
            return min;
        }
        return Math.min(wanted, max);
    }

    /**
     * 按搜索词过滤 + 置顶优先排序，再推给 ListView
     *
     * 规则与 Android 端 SessionListActivity#applyFilter 一致：
     * - 只匹配标题（不区分大小写）；搜索词为空就是全量
     * - 置顶会话排前面，同为置顶 / 同为非置顶时按最后消息时间降序
     *
     * 过滤在本地快照上做，因此输入搜索词不产生任何网络请求。
     */
    private void applySessionFilter() {
        List<Session> shown = new ArrayList<>();
        if (searchQuery.isEmpty()) {
            shown.addAll(allSessions);
        } else {
            String queryLower = searchQuery.toLowerCase(Locale.getDefault());
            for (Session session : allSessions) {
                String title = session.getTitle();
                if (title != null && title.toLowerCase(Locale.getDefault()).contains(queryLower)) {
                    shown.add(session);
                }
            }
        }
        shown.sort((s1, s2) -> {
            if (s1.isPinned() != s2.isPinned()) {
                return s1.isPinned() ? -1 : 1;
            }
            return Long.compare(s2.getLastMessageTime(), s1.getLastMessageTime());
        });

        // 记住当前选中的会话，重建列表后把它选回来（否则定时刷新会丢选中）
        Session selected = sessionList.getSelectionModel().getSelectedItem();
        String selectedId = selected != null ? selected.getSessionId() : null;

        // 内容与顺序都没变就直接返回：setAll 会把每个 ListCell 拆掉重建
        // （每格都要重新解析 provider 展示名 JSON），而自动刷新每 10 秒跑一次。
        // Session 没有 equals()，setAll 永远认为「全变了」，所以这里自己比签名。
        String signature = listSignature(shown);
        if (signature.equals(lastListSignature)) {
            return;
        }
        lastListSignature = signature;

        sessionList.getItems().setAll(shown);
        if (selectedId != null) {
            for (Session s : shown) {
                if (selectedId.equals(s.getSessionId())) {
                    sessionList.getSelectionModel().select(s);
                    break;
                }
            }
        }
    }

    /**
     * 上一帧会话列表的内容签名（顺序 + 每行的可见字段）
     *
     * null 表示「还没画过」：首帧即使是空列表也要走一次 setAll，
     * 否则「启动时无缓存会话」这一帧会被误判成「没变化」而跳过。
     */
    private String lastListSignature = null;

    /**
     * 会话列表的内容签名：顺序 + 每行的可见字段
     *
     * SessionListCell 只渲染标题 / 置顶 / provider·model / 时间 / 用量 / 生成中，
     * 因此签名只覆盖这些字段 —— 覆盖不到的差异本来就不会改变界面。
     */
    private static String listSignature(List<Session> shown) {
        StringBuilder sb = new StringBuilder(shown.size() * 32);
        for (Session s : shown) {
            sb.append(s.getSessionId()).append('|')
                    .append(s.isPinned() ? 'P' : '-')
                    .append(s.isInProgress() ? 'G' : '-')
                    .append('|').append(s.getTitle())
                    .append('|').append(s.getProvider())
                    .append('|').append(s.getModel())
                    .append('|').append(s.getLastMessageTime())
                    .append('|').append(s.getUsageTotalTokens())
                    .append('\n');
        }
        return sb.toString();
    }

    /** 拉取当前账号的会话列表 */
    void refreshSessions() {
        if (apiClient == null) {
            setStatus(t("请先在账号管理里配置服务器地址与 API Key"));
            return;
        }
        String accountId = activeAccount != null ? activeAccount.getId() : null;
        refreshProviderNames(accountId);
        setStatus(t("加载会话列表…"));
        apiClient.getSessions(accountId, new ApiClient.SessionsCallback() {
            @Override
            public void onSuccess(java.util.List<Session> sessions) {
                allSessions.clear();
                allSessions.addAll(sessions);
                // 写回本地缓存：下次启动可以秒开，也能离线查看。
                // 必须按账号合并，不能整份覆盖 —— GET /sessions 只返回当前账号的会话，
                // 直接 saveSessions 会把其它账号的缓存冲掉。
                if (sessionStore != null) {
                    mergeIntoSessionCache(accountId, sessions);
                }
                applySessionFilter();
                setStatus(searchQuery.isEmpty()
                        ? t("已加载 {0} 个会话", sessions.size())
                        : t("共 {0} 个会话，已筛选 {1} 个",
                                sessions.size(), sessionList.getItems().size()));
            }

            @Override
            public void onError(String error) {
                setStatus(t("会话列表加载失败：{0}", error));
            }
        });
    }

    /**
     * 把一次会话列表结果合并进本地缓存（按账号替换，其它账号原样保留）
     */
    private void mergeIntoSessionCache(String accountId, List<Session> fresh) {
        List<Session> merged = new ArrayList<>();
        for (Session s : sessionStore.loadSessions()) {
            if (accountId != null && accountId.equals(s.getAccountId())) {
                continue;   // 该账号用本次结果整体替换
            }
            merged.add(s);
        }
        for (Session s : fresh) {
            if (s.getAccountId() == null || s.getAccountId().isEmpty()) {
                s.setAccountId(accountId != null ? accountId : "");
            }
            merged.add(s);
        }
        sessionStore.saveSessions(merged);
    }

    /**
     * 刷新 provider 展示名缓存（display_name）
     *
     * SessionListCell 用 getProviderDisplayName 渲染 provider，缓存为空时只会
     * 显示模块名。Android 端在会话设置页拉 provider 列表时顺手落盘，桌面端没
     * 有这个页面入口，所以在拉会话列表时一并刷新。
     *
     * 缓存 10 分钟内不重复拉（SettingsStore 的 TTL），失败静默降级 ——
     * 展示名只是渲染优化，绝不能挡住会话列表。
     */
    private void refreshProviderNames(String accountId) {
        if (settings == null || !ProviderCache.isStale(settings, accountId)) {
            return;
        }
        ProviderCache.load(apiClient, settings, accountId, new ProviderCache.Callback() {
            @Override
            public void onSuccess(List<Provider> providers) {
                // 缓存已写入；重新渲染一次列表让展示名生效
                if (sessionList != null) {
                    sessionList.refresh();
                }
            }

            @Override
            public void onError(String error) {
                // 静默降级：列表仍然显示模块名
            }
        });
    }

    void setStatus(String text) {
        if (statusLabel != null) {
            statusLabel.setText(text);
        }
    }

    ApiClient apiClient() {
        return apiClient;
    }

    Account activeAccount() {
        return activeAccount;
    }

    DesktopAccountManager accountManager() {
        return accountManager;
    }

    SessionStore sessionStore() {
        return sessionStore;
    }

    SettingsStore settings() {
        return settings;
    }

    /**
     * 图片磁盘缓存目录（cache/img_cache）
     *
     * 与 core 的 ImageCacheStore 约定一致：键里已经带 baseUrl + sessionId，
     * 所以不同账号 / 不同会话的同名图片（images/a.png）不会互相覆盖。
     */
    File imageCacheDir() {
        File dir = dataDir.resolve("cache").resolve("img_cache").toFile();
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /** 主窗口（FileChooser / Alert 的 owner，避免对话框跑到窗口后面） */
    javafx.stage.Window mainWindow() {
        return sessionList != null && sessionList.getScene() != null
                ? sessionList.getScene().getWindow() : null;
    }

    private void shutdown() {
        stopAutoRefresh();
        if (chatPane != null) {
            chatPane.shutdown();
        }
        if (stores != null) {
            stores.flushAll();
        }
    }
}

