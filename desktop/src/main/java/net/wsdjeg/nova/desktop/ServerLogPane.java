package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.util.Duration;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.LogsPage;

/**
 * 桌面端服务端运行时日志（对应 Android 的 ServerLogActivity）
 *
 * GET /logs 是**游标**接口：`after` / `before` 都是原始日志缓冲区里的**行号**，
 * 不是时间戳也不是内容哈希（日志行只有 [ HH:MM:SS:mmm ] 没有日期，重复内容又
 * 多，靠内容比对必然歧义）。两个方向：
 *
 * - `after` 正向增量轮询：响应里的 `next` 恒等于 `total`，即下一次该带的 after。
 * - `before` 反向翻页：首屏 `tail=100` 同时拿到 `prev`（本次第一行的原始行号）；
 *   滚到顶部时用 `before=prev&tail=100` 往前再取一页并**前置**到列表头部。
 *   `prev == 0` 表示已经到顶，必须停止请求。
 *
 * 关键规则（见 AGENTS.md 的 "Server Log Incremental Polling"）：
 * - 只有「上一次响应给的 next」才是有效游标；绝不从时间戳或内容推导
 * - 过滤条件（level / name / tail）不移动游标：被过滤的查询照样推进
 *   —— 这正是「换级别过滤器必须 requestFullReload()」的原因，列表里还是旧过滤的行
 * - `requestFullReload()` 自增 requestSeq 并释放请求锁：换过滤器那刻在途的
 *   旧参数响应绝不能覆盖列表、也不能把旧游标写回
 * - `DELETE /logs` 在客户端也要清列表、丢游标、重载：不能只依赖 reset ——
 *   清空后日志若又长过旧游标，服务端只会把它当有效游标，那样只拿到半截内容
 * - 追加内容有上限（MAX_ITEMS = 2000），只在这页开着时增长；超限从**离视口
 *   最远的那头**裁（append 裁头部 / prepend 裁尾部）
 * - 响应没有 next（旧版服务端）→ cursorSupported=false，每轮退化为全量拉取；
 *   旧版也没有 prev，向上翻页能力一并不存在
 */
final class ServerLogPane extends BorderPane {

    /** 列表条目上限：只在这页开着时增长，防止内存无限膨胀 */
    private static final int MAX_ITEMS = 2000;

    /** 自动刷新间隔（与 Android 端一致：3 秒） */
    private static final long AUTO_REFRESH_MS = 3000L;

    /** 向上翻页的节流间隔（与 Android 端一致） */
    private static final long MIN_LOAD_OLDER_MS = 300L;

    /** 向上翻页后「内容不足一屏就自动再补一页」的延迟 */
    private static final long AUTO_CONTINUE_MS = 200L;

    /** ScrollBar 的 lookup 重试上限（皮肤未装配时下一帧重试，不要无限自旋） */
    private static final int SCROLL_WATCH_RETRIES = 30;

    /**
     * 页大小：首次 / 全量请求的行数上限，同时也是向上翻页时 `tail` 的取值
     *
     * 服务端日志缓冲区可以长得很大（几万行），全量拉回来会让列表卡住；
     * 游标对齐之后的增量轮询不带 tail —— 否则一次涌出超过该行数时
     * 中间部分会被无声丢掉。next 恒等于原始总行数，所以带 tail 的首屏
     * 照样把游标对齐到缓冲区末尾。
     */
    private static final int INITIAL_TAIL_LINES = 100;

    private final DesktopApp app;

    /**
     * 级别下拉框的展示文案（下标 0 = 全部，其余是**协议值** error/warn/info/debug）
     *
     * 只有第 0 项是给人看的字，要翻译；后面四项是发给服务端 ?level= 的取值，
     * 绝不能进文案表。判「是否全部」也只用下标 0，不去比字符串。
     */
    private final String[] levelLabels = {
            t("全部"), "error", "warn", "info", "debug"
    };

    private final ComboBox<String> levelBox = new ComboBox<>();
    private final Button refreshButton = new Button(t("刷新"));
    private final Button clearButton = new Button(t("清空日志"));
    private final Label statsLabel = new Label();
    private final ListView<String> list = new ListView<>();

    private final List<String> lines = new ArrayList<>();

    private ApiClient apiClient;
    /** 正向游标：上一次响应给的 next；-1 表示尚未对齐（下次全量） */
    private int logCursor = -1;
    /**
     * 反向游标：下一次向上翻页该带的 before。
     * <= 0 表示没有更早的日志可翻（-1 = 尚未拿到 / 旧版服务端，0 = 已到顶）
     */
    private int prevCursor = -1;
    /** 服务端缓冲区总行数（响应里的 total），用于统计栏显示 */
    private int serverTotal = -1;
    /** 服务端是否支持 after 游标（响应里有没有 next） */
    private boolean cursorSupported = true;
    /** 本次请求的序号：换过滤器 / 重载时自增，用来丢弃在途的旧响应 */
    private int requestSeq;
    private boolean loading;
    /** 是否正在拉取更早的一页（before 方向） */
    private boolean loadingOlder;
    /** 上一次触发向上翻页的时间（节流用） */
    private long lastLoadOlderTime;
    /** 程序性滚动进行中：不要把它当成「用户滚到顶」再触发一次补页 */
    private boolean programmaticScroll;
    private String levelFilter;
    private Timeline autoRefreshTimeline;
    /** 内容不足一屏时自动再补一页（在节流窗口之后） */
    private final PauseTransition autoContinue = new PauseTransition(
            Duration.millis(AUTO_CONTINUE_MS));

    /** 竖向滚动条（皮肤的 lookup 要等首次布局，所以懒取 + 有上限地重试） */
    private ScrollBar topScrollBar;
    private ChangeListener<Number> topScrollListener;
    private int scrollWatchRetries;

    ServerLogPane(DesktopApp app) {
        this.app = app;
        setPadding(new Insets(8));

        levelBox.getItems().setAll(levelLabels);
        levelBox.getSelectionModel().select(0);
        levelBox.setOnAction(e -> {
            String selected = levelBox.getValue();
            String next = levelLabels[0].equals(selected) ? null : selected;
            if (next == null ? levelFilter == null : next.equals(levelFilter)) {
                return;
            }
            levelFilter = next;
            // 换过滤器：列表里还是旧过滤的行，必须整表重载（游标也一起丢）
            requestFullReload(currentSeqIsStale());
        });

        refreshButton.setOnAction(e -> requestFullReload(false));
        clearButton.setOnAction(e -> confirmClear());

        statsLabel.setStyle("-fx-text-fill: #666666;");

        HBox top = new HBox(8, new Label(t("级别")), levelBox, refreshButton, clearButton, statsLabel);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(0, 0, 6, 0));
        setTop(top);

        list.setCellFactory(view -> new LogCell());
        // 点一行看完整内容 / 复制（对应 Android 的详情弹窗）
        list.setOnMouseClicked(e -> {
            String line = list.getSelectionModel().getSelectedItem();
            if (line != null && e.getClickCount() == 2) {
                showDetail(line);
            }
        });
        setCenter(list);
    }

    /** 换过滤器时用的 silent 标记：已有数据时静默重载（不求提示） */
    private boolean currentSeqIsStale() {
        return !lines.isEmpty();
    }

    // ==================== 生命周期 ====================

    /** 打开窗口时调用：加载一次并开启自动刷新 */
    void start() {
        apiClient = app.apiClient();
        requestFullReload(false);
        startAutoRefresh();
        installTopScrollWatcher();
        autoContinue.setOnFinished(e -> {
            if (isAtTop()) {
                lastLoadOlderTime = 0L;
                maybeLoadOlderLogs();
            }
        });
    }

    /** 关闭窗口时调用：停掉自动刷新，别让关了窗口还在打服务端 */
    void stop() {
        if (autoRefreshTimeline != null) {
            autoRefreshTimeline.stop();
            autoRefreshTimeline = null;
        }
        autoContinue.stop();
        if (topScrollBar != null && topScrollListener != null) {
            topScrollBar.valueProperty().removeListener(topScrollListener);
        }
        topScrollBar = null;
        topScrollListener = null;
        // 自增序号：在途响应回来后直接丢弃
        requestSeq++;
    }

    private void startAutoRefresh() {
        if (autoRefreshTimeline == null) {
            autoRefreshTimeline = new Timeline(new KeyFrame(
                    Duration.millis(AUTO_REFRESH_MS), e -> {
                        // 静默轮询：不显示加载提示，也不重置游标
                        refreshLogs(true);
                    }));
            autoRefreshTimeline.setCycleCount(Timeline.INDEFINITE);
        }
        autoRefreshTimeline.play();
    }

    // ==================== 反向翻页（向上翻） ====================

    /**
     * 监听竖向滚动条：滚到顶（值归零）就向上翻一页
     *
     * JavaFX 的 ListView 没有 Android 那样的 OnScrollListener，能拿到「滚到顶」
     * 的地方只有 VirtualFlow 的 ScrollBar（皮肤里的竖 `scroll-bar`）。
     * 皮肤在首次布局时才装配，所以这里取不到就下一帧重试（有上限，别自旋）。
     */
    private void installTopScrollWatcher() {
        ScrollBar bar = findVerticalScrollBar();
        if (bar == null) {
            if (scrollWatchRetries++ < SCROLL_WATCH_RETRIES) {
                Platform.runLater(this::installTopScrollWatcher);
            }
            return;
        }
        if (bar == topScrollBar) {
            return;
        }
        if (topScrollBar != null && topScrollListener != null) {
            topScrollBar.valueProperty().removeListener(topScrollListener);
        }
        topScrollBar = bar;
        topScrollListener = (obs, oldValue, newValue) -> {
            // 只在「从非 0 掉到 0」时算滚到顶：程序性滚动（补页后的锚点补偿、
            // 首次贴底）不会命中，也就不会自己把自己再触发一次
            if (programmaticScroll) {
                return;
            }
            if (newValue.doubleValue() <= 0.0 && oldValue.doubleValue() > 0.0) {
                maybeLoadOlderLogs();
            }
        };
        bar.valueProperty().addListener(topScrollListener);
        maybeLoadOlderLogs();
    }

    /** 取竖向滚动条；皮肤未装配时返回 null */
    private ScrollBar findVerticalScrollBar() {
        for (Node node : list.lookupAll(".scroll-bar")) {
            if (node instanceof ScrollBar
                    && ((ScrollBar) node).getOrientation() == Orientation.VERTICAL) {
                return (ScrollBar) node;
            }
        }
        return null;
    }

    /** 当前滚动位置（0 = 顶, 1 = 底）；没有滚动条时视为在顶部 */
    private double currentFraction() {
        ScrollBar bar = topScrollBar != null ? topScrollBar : findVerticalScrollBar();
        if (bar == null) {
            return 0.0;
        }
        double range = bar.getMax() - bar.getMin();
        if (range <= 0) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, (bar.getValue() - bar.getMin()) / range));
    }

    /** 视口是否停在顶部 */
    private boolean isAtTop() {
        return currentFraction() <= 0.0;
    }

    /**
     * 判断是否该向上翻页：还有更早的游标、未在请求中、且视口确实在顶部
     *
     * 滚动监听每帧都来，所以带 MIN_LOAD_OLDER_MS 节流。
     * 注意不检查 `loading` —— 自动轮询是 after 方向（追加到尾部），与这里的
     * before 方向（前置到头部）互不干扰，两个请求可以并存。
     */
    private void maybeLoadOlderLogs() {
        if (apiClient == null || loadingOlder) {
            return;
        }
        // -1 = 还没有游标（首屏未回来 / 旧版服务端），0 = 已经到顶
        if (prevCursor <= 0) {
            return;
        }
        if (lines.isEmpty()) {
            return;
        }
        if (!isAtTop()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastLoadOlderTime < MIN_LOAD_OLDER_MS) {
            return;
        }
        lastLoadOlderTime = now;
        loadOlderLogs();
    }

    /**
     * 向上翻一页：before=prevCursor & tail=页大小，结果前置到列表头部
     *
     * 判定顺序（与服务端 handler 一致）:
     * 1. reset=true → 服务端缓冲区被清空 / 截断，两个游标全部失效：
     *    清空已显示内容，用本次返回的内容重新开始；
     * 2. prev == 0 → 到顶，提示并停止继续请求；
     * 3. 否则继续用新的 prev 作为下一次的 before。
     */
    private void loadOlderLogs() {
        if (apiClient == null || loadingOlder) {
            return;
        }
        loadingOlder = true;
        final int seq = requestSeq;
        final int before = prevCursor;
        // 前置插入前记住当前顶部的行号：插入后按「插入了多少行」把它顶回去，
        // 用户正在看的那一行才不会跳（列表行高一致，按行数换算就够）。
        final int oldCount = lines.size();
        final int anchorRow = (int) Math.round(currentFraction() * oldCount);

        // 向上翻页绝不带 after（那是向新的增量轮询）
        apiClient.getLogs(levelFilter, null, INITIAL_TAIL_LINES, -1, before,
                new ApiClient.LogsCallback() {
            @Override
            public void onSuccess(LogsPage page) {
                if (seq != requestSeq) {
                    // 已换过过滤器 / 已发起重载：丢弃这次迟到的响应
                    return;
                }
                loadingOlder = false;
                serverTotal = page.getTotal();

                if (page.isReset()) {
                    // 3-1. 游标失效：服务端缓冲区被清空 / 截断。本次返回的是
                    // 最新的一段，本地旧内容已无法与之拼接，只能整体替换。
                    resetCursors();
                    replaceAll(page.getLogs());
                    cursorSupported = page.isCursorSupported();
                    logCursor = page.isCursorSupported() ? page.getNext() : -1;
                    prevCursor = page.getPrev();
                    updateStats(null);
                    return;
                }

                int inserted = prependAll(page.getLogs());
                prevCursor = page.getPrev();
                updateStats(null);

                if (inserted > 0) {
                    // 锚点补偿：原来的第 anchorRow 行现在是 anchorRow + inserted，
                    // 让视口重新对回它（行高一致，直接把那一行滚到顶即可）
                    int target = Math.min(anchorRow + inserted, lines.size() - 1);
                    programmaticScroll = true;
                    Platform.runLater(() -> {
                        try {
                            list.scrollTo(target);
                        } finally {
                            programmaticScroll = false;
                        }
                    });
                }

                if (page.getPrev() <= 0) {
                    // 3-2. 到顶（空 logs + prev == 0 也算）：提示并停止继续请求
                    app.setStatus(t("已到最顶部"));
                } else if (isAtTop()) {
                    // 3-3. 还有更早的日志，而列表仍然贴在顶部（内容不足一屏，
                    // 或这一页被过滤得几乎没有行 —— count < 页大小时 prev 仍
                    // 然有效，继续翻即可）：稍后自动接着补。prev 单调递减，
                    // 所以这个循环必然终止
                    autoContinue.playFromStart();
                }
            }

            @Override
            public void onError(String error) {
                if (seq != requestSeq) {
                    return;
                }
                loadingOlder = false;
                updateStats(t("读取日志失败：{0}", error));
            }
        });
    }

    // ==================== 数据加载 ====================

    /**
     * 请求一次全量重载（丢弃游标）
     *
     * 在途响应一并作废（requestSeq 自增 + 释放请求锁），否则那一轮用旧参数
     * 发出的结果会在重载之后才到达，把列表盖回旧内容、并把游标写回非 -1。
     */
    private void requestFullReload(boolean silent) {
        logCursor = -1;
        prevCursor = -1;
        requestSeq++;
        loading = false;
        loadingOlder = false;
        autoContinue.stop();
        refreshLogs(silent);
    }

    /** 丢弃两个方向的游标与统计信息（换过滤器 / 清空之后） */
    private void resetCursors() {
        logCursor = -1;
        prevCursor = -1;
        serverTotal = -1;
    }

    /**
     * 刷新日志（after 方向：追新）
     *
     * @param silent true 时不显示加载提示（用于自动轮询）
     */
    private void refreshLogs(boolean silent) {
        if (apiClient == null) {
            apiClient = app.apiClient();
        }
        if (apiClient == null) {
            statsLabel.setText(t("未配置账号（服务器地址 + API Key）"));
            return;
        }
        if (loading) {
            return;
        }
        loading = true;
        final int seq = requestSeq;
        if (!silent) {
            statsLabel.setText(t("加载中…"));
        }
        // 游标可用且已对齐时只取新增行；首次加载 / 旧版服务端退化为全量
        final int after = cursorSupported ? logCursor : -1;
        // 全量请求（after < 0）只取末尾 INITIAL_TAIL_LINES 行；增量请求不带 tail
        final int tail = after < 0 ? INITIAL_TAIL_LINES : 0;
        apiClient.getLogs(levelFilter, null, tail, after, new ApiClient.LogsCallback() {
            @Override
            public void onSuccess(LogsPage page) {
                if (seq != requestSeq) {
                    // 已换过过滤器 / 已发起重载：丢弃这次迟到的响应
                    return;
                }
                loading = false;
                applyPage(page);
                updateStats(null);
            }

            @Override
            public void onError(String error) {
                if (seq != requestSeq) {
                    return;
                }
                loading = false;
                updateStats(t("读取日志失败：{0}", error));
            }
        });
    }

    /**
     * 把一次响应并入列表（正向：追加新行 / 全量替换）
     *
     * 全量替换的三种情况：首次加载 / 游标被服务端判定失效（reset）/
     * 服务端不支持游标。其余情况是增量追加，只插入新增的行。
     *
     * 反向游标只在这三种「首屏 / 全量」情况下被写入：增量追加的响应里 prev
     * 只是本次新增窗口的起点，跟已加载的历史头部毫无关系，写进去会把向上
     * 翻页的游标指错位置。
     */
    private void applyPage(LogsPage page) {
        cursorSupported = page.isCursorSupported();
        boolean fullReplace = !cursorSupported || page.isReset() || logCursor < 0;

        if (fullReplace) {
            replaceAll(page.getLogs());
        } else {
            appendAll(page.getLogs());
        }

        // 游标始终对齐到服务端缓冲区末尾（next 恒等于原始总行数），
        // 与本次是否过滤、是否真的新增了行无关
        logCursor = cursorSupported ? page.getNext() : -1;
        serverTotal = page.getTotal();

        if (fullReplace) {
            prevCursor = page.getPrev();
        }
    }

    private void replaceAll(List<String> newLines) {
        List<String> incoming = newLines != null ? newLines : new ArrayList<>();
        if (sameContent(incoming)) {
            // 内容没变（旧版服务端每轮都全量拿回同一份）：不要重设 items，
            // 否则每 3 秒就会把滚动位置弹回底部、也会丢选中行
            return;
        }
        lines.clear();
        lines.addAll(incoming);
        // 全量替换拿到的是服务端的**最新**一段（首屏 tail=100 / reset 后的新积压），
        // 超限时要保住末尾这些行，从头部裁掉最旧的
        trimFromHead();
        list.getItems().setAll(lines);
        scrollToBottom();
    }

    private void appendAll(List<String> newLines) {
        if (newLines == null || newLines.isEmpty()) {
            return;
        }
        if (sameContent(newLines)) {
            // 服务端不支持游标时每轮都会拿回同一份内容：不重复追加
            return;
        }
        lines.addAll(newLines);
        boolean trimmed = trimFromHead();
        if (trimmed) {
            // 从头部裁过：索引全变了，只能整表刷新
            list.getItems().setAll(lines);
        } else {
            list.getItems().addAll(newLines);
        }
        scrollToBottom();
    }

    /**
     * 反向翻页：把更早的行插到列表头部（before 方向）
     *
     * 触到上限时从**尾部**裁（appendAll 是从头部裁）：向上翻页时头部刚插进来的
     * 正是用户正在看的内容，从头部裁等于什么都没翻到。
     *
     * @return 实际插入的行数（空输入返回 0）
     */
    private int prependAll(List<String> olderLines) {
        if (olderLines == null || olderLines.isEmpty()) {
            return 0;
        }
        int added = olderLines.size();
        lines.addAll(0, olderLines);
        if (trimFromTail()) {
            list.getItems().setAll(lines);
        } else {
            list.getItems().addAll(0, olderLines);
        }
        return added;
    }

    /**
     * 内容是否与本地列表完全一致（逐行比较）
     *
     * 只比首尾两行是不够的：两份不同的过滤结果可能条数、首行、末行都相同。
     */
    private boolean sameContent(List<String> incoming) {
        if (incoming.size() != lines.size()) {
            return false;
        }
        for (int i = 0; i < incoming.size(); i++) {
            String a = lines.get(i);
            String b = incoming.get(i);
            if (a == null ? b != null : !a.equals(b)) {
                return false;
            }
        }
        return true;
    }

    /** 超过上限时从头部裁掉；返回是否真的裁过（裁过需要整表刷新） */
    private boolean trimFromHead() {
        int overflow = lines.size() - MAX_ITEMS;
        if (overflow <= 0) {
            return false;
        }
        lines.subList(0, overflow).clear();
        return true;
    }

    /** 超过上限时从尾部裁掉；返回是否真的裁过（裁过需要整表刷新） */
    private boolean trimFromTail() {
        int overflow = lines.size() - MAX_ITEMS;
        if (overflow <= 0) {
            return false;
        }
        lines.subList(lines.size() - overflow, lines.size()).clear();
        return true;
    }

    private void scrollToBottom() {
        if (!lines.isEmpty()) {
            list.scrollTo(lines.size() - 1);
        }
    }

    /** 更新统计栏：本地已加载行数 + 服务端缓冲区总行数 */
    private void updateStats(String error) {
        if (error != null) {
            statsLabel.setText(error);
            return;
        }
        statsLabel.setText(serverTotal >= 0
                ? t("已加载 {0} 行 / 服务端共 {1} 行", lines.size(), serverTotal)
                : t("共 {0} 行", lines.size()));
    }

    // ==================== 清空 ====================

    private void confirmClear() {
        if (apiClient == null) {
            apiClient = app.apiClient();
        }
        if (apiClient == null) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                t("清空服务端的运行时日志缓冲区？"), ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle(t("清空服务端日志"));
        alert.setHeaderText(null);
        if (app.mainWindow() != null) {
            alert.initOwner(app.mainWindow());
        }
        Optional<ButtonType> result = alert.showAndWait();
        if (result.isPresent() && result.get() == ButtonType.OK) {
            clearLogs();
        }
    }

    private void clearLogs() {
        apiClient.clearLogs(new ApiClient.ClearLogsCallback() {
            @Override
            public void onSuccess() {
                // 清空后旧游标必然失效：直接丢游标并清屏，下一轮从零开始。
                // 不依赖 reset 标记 —— 若清空后日志又长过旧游标，服务端只会
                // 当它是有效游标，那样就只拿到半截内容。
                lines.clear();
                list.getItems().clear();
                resetCursors();
                requestFullReload(true);
                statsLabel.setText(t("日志已清空"));
            }

            @Override
            public void onError(String error) {
                statsLabel.setText(t("清空失败：{0}", error));
            }
        });
    }

    // ==================== 详情 / 复制 ====================

    private void showDetail(String line) {
        TextArea area = new TextArea(line != null ? line : "");
        area.setEditable(false);
        area.setWrapText(true);
        area.setPrefColumnCount(110);
        area.setPrefRowCount(12);
        area.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");

        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(t("日志详情"));
        alert.setHeaderText(null);
        alert.getDialogPane().setContent(area);
        if (app.mainWindow() != null) {
            alert.initOwner(app.mainWindow());
        }
        ButtonType copy = new ButtonType(t("复制"));
        alert.getButtonTypes().setAll(copy, ButtonType.CLOSE);
        alert.showAndWait().ifPresent(btn -> {
            if (btn == copy) {
                copyToClipboard(line);
            }
        });
    }

    private void copyToClipboard(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        statsLabel.setText(t("已复制到剪贴板"));
    }

    /** 一行日志：等宽字体，过长时尾部省略（双击看全文） */
    private static final class LogCell extends ListCell<String> {

        @Override
        protected void updateItem(String line, boolean empty) {
            super.updateItem(line, empty);
            if (empty || line == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            Label label = new Label(line);
            label.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;"
                    + " -fx-text-fill: #333333;");
            label.setMaxWidth(Double.MAX_VALUE);
            setText(null);
            setGraphic(label);
        }
    }
}

