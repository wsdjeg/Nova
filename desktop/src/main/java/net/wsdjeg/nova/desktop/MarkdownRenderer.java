package net.wsdjeg.nova.desktop;

import java.util.ArrayList;
import java.util.List;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;

import net.wsdjeg.nova.CodeTokenizer;

/**
 * 桌面端 Markdown 渲染（消息气泡与思考卡片的正文）
 *
 * 只做「Markdown 字符串 -> JavaFX 节点树」，不含任何业务规则 —— 业务在
 * :core，这里和 Android 的 Markwon 一样只是呈现层。渲染是逐行单趟扫描，
 * 没有回溯、没有正则回溯风险：流式期间每 80ms 会重建一次整个会话的控件树
 * （ChatPane 的签名比对），渲染器必须能承受那个节奏。
 *
 * 支持块级：标题 / 围栏代码块（语法高亮词法来自 :core 的 CodeTokenizer）/
 * 无序·有序·任务列表 / 引用 / 表格 / 分隔线 / 段落；
 * 行内：粗体·斜体·删除线·行内代码·链接。
 *
 * 未闭合的标记（流式输出的常态）一律按字面渲染 —— 不抛异常、不吞字符，
 * 因此写了一半的回复和写完之后渲染出来的前缀是一致的。
 */
final class MarkdownRenderer {

    /** 等宽族：JavaFX 的逻辑字族名，各平台都由运行时映射到真实字体 */
    private static final String MONO_FAMILY = "Monospaced";

    /** 链接色（与桌面端其它可点击文本一致） */
    private static final String LINK_COLOR = "#1565C0";

    private static final String CODE_BG = "#F6F8FA";
    private static final String CODE_BORDER = "#D0D7DE";
    private static final String RULE_COLOR = "#DDDDDD";

    // 用户气泡是蓝底白字（Android 的 user_message_bg + user_message_text），
    // 代码块 / 边框 / 链接 / 列表标号都要换成浅色墨 —— 深色墨在蓝底上看不清。
    // 配色取自 Android colors.xml 的 syntax_user_* 那组「蓝底上的浅色墨」。
    private static final String LINK_COLOR_ACCENT = "#E3F2FD";
    private static final String CODE_BG_ACCENT = "#1976D2";
    private static final String CODE_BORDER_ACCENT = "#64B5F6";
    private static final String RULE_COLOR_ACCENT = "#64B5F6";
    private static final String LIST_MARKER_COLOR = "#666666";
    private static final String LIST_MARKER_COLOR_ACCENT = "#E3F2FD";
    private static final String CODE_INK = "#24292E";
    private static final String CODE_INK_ACCENT = "#FFFFFF";

    /** 缓存一次默认字族：每次造 Font 都去问会多一次查表 */
    private static final String BASE_FAMILY = Font.getDefault().getFamily();

    /**
     * 表格单元格的兜底宽度（调用方没给可用宽度时用）
     *
     * 这是自适应宽度之前的固定值：宽度未知（第一帧还没布局）时退回它，
     * 而不是拿屏幕尺寸去猜一个。
     */
    private static final double TABLE_CELL_DEFAULT_WIDTH = 200;

    private MarkdownRenderer() {
    }

    /**
     * 渲染一段 Markdown（气泡 / 思考卡片用 AI 侧的浅色底调色板）
     *
     * @param markdown 原始 Markdown（可为 null / 空）
     * @param color    正文字色（错误消息用红色，其余用默认墨色）
     * @param size     正文字号
     * @return 渲染结果；markdown 为空或没有任何可见内容时返回 null（调用方跳过）
     */
    static Node render(String markdown, String color, double size) {
        return render(markdown, color, size, false, 0);
    }

    /**
     * 渲染一段 Markdown
     *
     * @param accent true 表示渲染目标是用户气泡（蓝底白字）—— 代码块底色、
     *               边框、分隔线、列表标号、链接色都要换成浅色墨，否则深色墨
     *               在蓝底上看不清。与 Android 端两套 Markwon（userMarkwon 用
     *               user_code_block_bg + syntax_user_* 调色板）同一条规则。
     */
    static Node render(String markdown, String color, double size, boolean accent) {
        return render(markdown, color, size, accent, 0);
    }

    /**
     * 渲染一段 Markdown（表格单元格宽度跟随气泡可用宽度）
     *
     * @param contentWidth 气泡里留给正文的可用宽度（px）。0 表示未知（还没布局），
     *                     退回默认的 200px 单元格。Android 端没有对应入口 —— 那边
     *                     靠 MarkdownUtils 给长词插 ZWSP 让 TextView 自己折行，
     *                     桌面端没有这个环节，所以单元格宽度只能由调用方按当前
     *                     窗口宽度算好再传进来（见 ChatPane 的自适应上限）。
     */
    static Node render(String markdown, String color, double size, boolean accent,
                       double contentWidth) {
        if (markdown == null || markdown.isEmpty()) {
            return null;
        }

        List<String> lines = splitLines(markdown);
        Style base = new Style(size, false, false, false, false, color, accent);

        VBox root = new VBox(6);
        int i = 0;
        final int n = lines.size();
        while (i < n) {
            String line = lines.get(i);
            String trimmed = line.trim();

            if (trimmed.isEmpty()) {
                i++;
                continue;
            }

            // ── 围栏代码块（含流式中未闭合的情况：直接渲染到结尾）
            if (isFence(trimmed)) {
                String info = trimmed.substring(3).trim();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < n && !isFence(lines.get(i).trim())) {
                    if (code.length() > 0) {
                        code.append('\n');
                    }
                    code.append(lines.get(i));
                    i++;
                }
                if (i < n) {
                    i++; // 跳过收尾围栏
                }
                root.getChildren().add(codeBlock(info, code.toString(), size, accent));
                continue;
            }

            // ── 标题
            int level = headingLevel(trimmed);
            if (level > 0) {
                String text = trimmed.substring(level).trim();
                double hSize = Math.min(size + (6 - level) * 1.5, size + 6);
                root.getChildren().add(paragraph(text, base.withSize(hSize).withBold(), 0));
                i++;
                continue;
            }

            // ── 分隔线
            if (isRule(trimmed)) {
                root.getChildren().add(rule(accent));
                i++;
                continue;
            }

            // ── 表格：当前行是表格行，且下一行是分隔行
            if (i + 1 < n && isTableRow(line) && isTableSeparator(lines.get(i + 1))) {
                List<String> rows = new ArrayList<>();
                rows.add(line);
                int j = i + 2;
                while (j < n && isTableRow(lines.get(j))) {
                    rows.add(lines.get(j));
                    j++;
                }
                root.getChildren().add(table(rows, base, contentWidth));
                i = j;
                continue;
            }

            // ── 引用：连续的 > 行合成一段
            if (trimmed.startsWith(">")) {
                List<String> quoted = new ArrayList<>();
                while (i < n && lines.get(i).trim().startsWith(">")) {
                    String q = lines.get(i).trim().substring(1);
                    if (q.startsWith(" ")) {
                        q = q.substring(1);
                    }
                    quoted.add(q);
                    i++;
                }
                root.getChildren().add(quote(joinSoft(quoted), base));
                continue;
            }

            // ── 列表：连续列表项合成一个紧凑的块
            ListItem first = parseListItem(line);
            if (first != null) {
                VBox list = new VBox(2);
                ListItem item = first;
                while (item != null) {
                    list.getChildren().add(listRow(item, base));
                    i++;
                    item = i < n ? parseListItem(lines.get(i)) : null;
                }
                root.getChildren().add(list);
                continue;
            }

            // ── 段落：合并到下一个块起始行为止
            StringBuilder para = new StringBuilder();
            while (i < n) {
                String cur = lines.get(i);
                if (cur.trim().isEmpty()) {
                    break;
                }
                if (para.length() > 0 && isBlockStart(lines, i)) {
                    break;
                }
                if (para.length() > 0) {
                    para.append('\n');
                }
                para.append(cur.trim());
                i++;
            }
            root.getChildren().add(paragraph(para.toString(), base, 0));
        }

        if (root.getChildren().isEmpty()) {
            return null;
        }
        return root;
    }

    // ==================== 块级元素 ====================

    /** 一个段落 / 标题 / 列表项正文：单个 TextFlow，行内标记在内部展开 */
    private static Node paragraph(String text, Style st, double indent) {
        TextFlow flow = new TextFlow();
        flow.setLineSpacing(2);
        if (indent > 0) {
            flow.setPadding(new Insets(0, 0, 0, indent));
        }
        appendInline(flow, text, st);
        return flow;
    }

    /** 围栏代码块：底色 + 内边距 + 逐 token 上色 */
    private static Node codeBlock(String info, String code, double size, boolean accent) {
        TextFlow flow = new TextFlow();
        flow.setLineSpacing(2);

        double monoSize = Math.max(size - 1, 10);
        // 蓝底气泡上的代码块不能再叠一层深墨：整块改用白色等宽字（不再逐 token
        // 上色），否则 syntax_* 那套深色墨在蓝底上一个字都看不清。
        // 与 Android 端 userMarkwon 用 syntax_user_* 浅色调色板是同一条规则。
        String ink = accent ? CODE_INK_ACCENT : CODE_INK;
        List<CodeTokenizer.Token> tokens =
                accent ? java.util.Collections.emptyList() : CodeTokenizer.tokenize(info, code);
        if (tokens.isEmpty()) {
            // 无 info 或未登记的语言：原样输出（不猜语言，与 Markwon 的默认行为一致）
            flow.getChildren().add(mono(code, monoSize, ink));
        } else {
            int pos = 0;
            for (CodeTokenizer.Token token : tokens) {
                if (token.start > pos) {
                    flow.getChildren().add(
                            mono(code.substring(pos, token.start), monoSize, ink));
                }
                String color = tokenColor(token.kind);
                flow.getChildren().add(mono(code.substring(token.start, token.end), monoSize,
                        color != null ? color : ink));
                pos = token.end;
            }
            if (pos < code.length()) {
                flow.getChildren().add(mono(code.substring(pos), monoSize, ink));
            }
        }

        VBox box = new VBox(flow);
        box.setStyle("-fx-background-color: " + (accent ? CODE_BG_ACCENT : CODE_BG)
                + "; -fx-background-radius: 4;"
                + " -fx-border-color: " + (accent ? CODE_BORDER_ACCENT : CODE_BORDER)
                + "; -fx-border-radius: 4;"
                + " -fx-padding: 8 10 8 10;");
        return box;
    }

    /** 引用块：左侧竖条 + 斜体正文 */
    private static Node quote(String text, Style st) {
        Region bar = new Region();
        bar.setStyle("-fx-background-color: "
                + (st.accent ? RULE_COLOR_ACCENT : RULE_COLOR) + ";");
        bar.setMinWidth(3);
        bar.setPrefWidth(3);
        bar.setMaxWidth(3);
        bar.setMaxHeight(Double.MAX_VALUE);

        TextFlow flow = new TextFlow();
        flow.setLineSpacing(2);
        appendInline(flow, text, st.withItalic());
        HBox.setHgrow(flow, Priority.ALWAYS);

        HBox row = new HBox(8, bar, flow);
        row.setAlignment(Pos.TOP_LEFT);
        return row;
    }

    private static Node rule(boolean accent) {
        Region line = new Region();
        line.setStyle("-fx-background-color: "
                + (accent ? RULE_COLOR_ACCENT : RULE_COLOR) + ";");
        line.setMinHeight(1);
        line.setPrefHeight(1);
        line.setMaxHeight(1);
        line.setMaxWidth(Double.MAX_VALUE);
        VBox box = new VBox(line);
        box.setPadding(new Insets(4, 0, 4, 0));
        return box;
    }

    /** 列表项一行：标记 + 正文，层级用左内边距表示 */
    private static Node listRow(ListItem item, Style st) {
        Text marker = makeText(item.marker, st);
        marker.setFill(Color.web(st.accent ? LIST_MARKER_COLOR_ACCENT : LIST_MARKER_COLOR));

        TextFlow flow = new TextFlow();
        flow.setLineSpacing(2);
        appendInline(flow, item.text, st);
        HBox.setHgrow(flow, Priority.ALWAYS);

        HBox row = new HBox(6, marker, flow);
        row.setAlignment(Pos.TOP_LEFT);
        row.setPadding(new Insets(0, 0, 0, 8 + item.indent * 14));
        return row;
    }

    /**
     * GFM 表格：GridPane + 每格一个 TextFlow
     *
     * 每格宽度固定（按气泡可用宽度均分），长单元格靠 TextFlow 自己换行 ——
     * 与 Android 端 MarkdownUtils#preprocessMarkdown 里给长词插 ZWSP 是同一条
     * 思路：宁可换行，也不要把整条消息撑成一条横向滚动条。
     *
     * 宽度来自 {@code contentWidth}（调用方按当前窗口算好传进来），不再是写死的
     * 200：气泡随窗口变宽之后还按 200 一列，表格会挤在左半边一小块里。宽度未知
     * （0，第一帧还没布局）时退回原来的 200 —— 不要自己拿屏幕尺寸去猜。
     */
    private static Node table(List<String> rows, Style st, double contentWidth) {
        GridPane grid = new GridPane();
        grid.setHgap(0);
        grid.setVgap(0);

        List<List<String>> cells = new ArrayList<>();
        int colCount = 0;
        for (int r = 0; r < rows.size(); r++) {
            if (r == 1) {
                continue; // 分隔行不渲染
            }
            List<String> cs = splitCells(rows.get(r));
            cells.add(cs);
            colCount = Math.max(colCount, cs.size());
        }

        // 均分气泡可用宽度；列数越多每列越窄（宁可窄也要保证整张表不超宽）
        final double cellWidth = contentWidth > 0
                ? contentWidth / Math.max(1, colCount)
                : TABLE_CELL_DEFAULT_WIDTH;

        String border = st.accent ? CODE_BORDER_ACCENT : CODE_BORDER;
        String headerBg = st.accent ? CODE_BG_ACCENT : "#F6F8FA";
        for (int r = 0; r < cells.size(); r++) {
            boolean header = r == 0;
            List<String> cs = cells.get(r);
            for (int c = 0; c < colCount; c++) {
                String cell = c < cs.size() ? cs.get(c) : "";
                TextFlow flow = new TextFlow();
                flow.setLineSpacing(2);
                flow.setPrefWidth(cellWidth);
                flow.setMaxWidth(cellWidth);
                flow.setPadding(new Insets(4, 8, 4, 8));
                flow.setStyle("-fx-border-color: " + border
                        + "; -fx-border-width: 0 1 1 0;"
                        + (header ? " -fx-background-color: " + headerBg + ";" : ""));
                appendInline(flow, cell, header ? st.withBold() : st);
                grid.add(flow, c, r);
            }
        }
        return grid;
    }

    // ==================== 行内解析 ====================

    /**
     * 行内标记展开：粗体 / 斜体 / 删除线 / 行内代码 / 链接
     *
     * 单趟扫描，每认出一个标记就递归渲染标记内部再继续。找不到配对标记时
     * 当前字符按字面吐出去（继续往后走），所以流式输出里写了一半的 `**`
     * 只是显示成 `**`，不会吞掉后面的字。
     */
    private static void appendInline(TextFlow flow, String s, Style st) {
        if (s == null || s.isEmpty()) {
            return;
        }
        StringBuilder lit = new StringBuilder();
        final int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);

            // 行内代码 `code`
            if (c == '`') {
                int end = s.indexOf('`', i + 1);
                if (end > i) {
                    flush(flow, lit, st);
                    Text code = new Text(s.substring(i + 1, end));
                    code.setFont(Font.font(MONO_FAMILY, Math.max(st.size - 1, 10)));
                    code.setFill(Color.web(st.color));
                    flow.getChildren().add(code);
                    i = end + 1;
                    continue;
                }
            }

            // 双字符标记：**粗体** / __粗体__ / ~~删除线~~
            if (i + 1 < n) {
                String two = s.substring(i, i + 2);
                if ("**".equals(two) || "__".equals(two)) {
                    int end = s.indexOf(two, i + 2);
                    if (end > i + 1 && boundaryOk(s, i, end + 2, c)) {
                        flush(flow, lit, st);
                        appendInline(flow, s.substring(i + 2, end), st.withBold());
                        i = end + 2;
                        continue;
                    }
                }
                if ("~~".equals(two)) {
                    int end = s.indexOf(two, i + 2);
                    if (end > i + 1) {
                        flush(flow, lit, st);
                        appendInline(flow, s.substring(i + 2, end), st.withStrike());
                        i = end + 2;
                        continue;
                    }
                }
            }

            // 单字符斜体：*斜体* / _斜体_
            if (c == '*' || c == '_') {
                int end = s.indexOf(c, i + 1);
                if (end > i && boundaryOk(s, i, end + 1, c)) {
                    flush(flow, lit, st);
                    appendInline(flow, s.substring(i + 1, end), st.withItalic());
                    i = end + 1;
                    continue;
                }
            }

            // 链接 [text](url)：只上色 + 下划线，不接管点击
            if (c == '[') {
                int close = s.indexOf("](", i + 1);
                if (close > i) {
                    int end = s.indexOf(')', close + 2);
                    if (end > close) {
                        flush(flow, lit, st);
                        appendInline(flow, s.substring(i + 1, close), st.withLink());
                        i = end + 1;
                        continue;
                    }
                }
            }

            lit.append(c);
            i++;
        }
        flush(flow, lit, st);
    }

    /**
     * `_` 的边界检查：避免 snake_case 标识符被当成斜体
     *
     * `*` 不做检查（`2*3*4` 被当斜体是可以接受的 Markdown 行为）。
     */
    private static boolean boundaryOk(String s, int open, int afterClose, char marker) {
        if (marker != '_') {
            return true;
        }
        if (open > 0 && Character.isLetterOrDigit(s.charAt(open - 1))) {
            return false;
        }
        return afterClose >= s.length() || !Character.isLetterOrDigit(s.charAt(afterClose));
    }

    private static void flush(TextFlow flow, StringBuilder lit, Style st) {
        if (lit.length() == 0) {
            return;
        }
        flow.getChildren().add(makeText(lit.toString(), st));
        lit.setLength(0);
    }

    private static Text makeText(String s, Style st) {
        Text t = new Text(s);
        FontWeight weight = st.bold ? FontWeight.BOLD : FontWeight.NORMAL;
        FontPosture posture = st.italic ? FontPosture.ITALIC : FontPosture.REGULAR;
        t.setFont(Font.font(BASE_FAMILY, weight, posture, st.size));
        t.setFill(Color.web(st.color));
        if (st.strike) {
            t.setStrikethrough(true);
        }
        if (st.underline) {
            t.setUnderline(true);
        }
        return t;
    }

    private static Text mono(String s, double size, String color) {
        Text t = new Text(s);
        t.setFont(Font.font(MONO_FAMILY, size));
        t.setFill(Color.web(color));
        return t;
    }

    /** token 类别 -> 颜色；返回 null 表示保持正文色 */
    private static String tokenColor(int kind) {
        switch (kind) {
            case CodeTokenizer.TOKEN_COMMENT:
                return "#6A737D";
            case CodeTokenizer.TOKEN_STRING:
                return "#032F62";
            case CodeTokenizer.TOKEN_NUMBER:
                return "#005CC5";
            case CodeTokenizer.TOKEN_KEYWORD:
                return "#D73A49";
            case CodeTokenizer.TOKEN_FUNCTION:
                return "#6F42C1";
            case CodeTokenizer.TOKEN_KEY:
            case CodeTokenizer.TOKEN_TAG:
                return "#22863A";
            default:
                return null;
        }
    }

    // ==================== 行分类 ====================

    private static List<String> splitLines(String markdown) {
        String[] raw = markdown.split("\n", -1);
        List<String> lines = new ArrayList<>(raw.length);
        for (String line : raw) {
            lines.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
        }
        return lines;
    }

    /**
     * 软换行合并：段内的相邻行合成一段
     *
     * 两侧都是 ASCII 时补一个空格（英文句子被折行后不该黏在一起），
     * 只要有一侧是 CJK 就直接接上 —— 中文里凭空多一个空格很难看。
     */
    private static String joinSoft(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (sb.length() > 0) {
                char prev = sb.charAt(sb.length() - 1);
                char next = line.isEmpty() ? ' ' : line.charAt(0);
                if (prev < 128 && next < 128 && prev != ' ' && next != ' ') {
                    sb.append(' ');
                }
            }
            sb.append(line);
        }
        return sb.toString();
    }

    private static boolean isFence(String trimmed) {
        return trimmed.startsWith("```");
    }

    /** 标题级数（# 的数量），不是标题返回 0 */
    private static int headingLevel(String trimmed) {
        int hashes = 0;
        while (hashes < trimmed.length() && hashes < 7 && trimmed.charAt(hashes) == '#') {
            hashes++;
        }
        if (hashes == 0 || hashes > 6) {
            return 0;
        }
        // ATX 标题要求 # 后面有空格（"#tag" 不是标题）
        if (hashes < trimmed.length() && trimmed.charAt(hashes) != ' ') {
            return 0;
        }
        return hashes;
    }

    /** 分隔线：三个以上的 - / * / _，中间允许空格 */
    private static boolean isRule(String trimmed) {
        if (trimmed.length() < 3) {
            return false;
        }
        char first = trimmed.charAt(0);
        if (first != '-' && first != '*' && first != '_') {
            return false;
        }
        int count = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == first) {
                count++;
            } else if (c != ' ') {
                return false;
            }
        }
        return count >= 3;
    }

    private static boolean isTableRow(String line) {
        return line != null && line.trim().startsWith("|");
    }

    private static boolean isTableSeparator(String line) {
        if (line == null) {
            return false;
        }
        String trimmed = line.trim();
        if (!trimmed.startsWith("|")) {
            return false;
        }
        boolean hasSeparator = false;
        for (String part : trimmed.split("\\|")) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            if (!p.matches(":?-+:?")) {
                return false;
            }
            hasSeparator = true;
        }
        return hasSeparator;
    }

    private static List<String> splitCells(String row) {
        String t = row.trim();
        if (t.startsWith("|")) {
            t = t.substring(1);
        }
        if (t.endsWith("|")) {
            t = t.substring(0, t.length() - 1);
        }
        List<String> out = new ArrayList<>();
        for (String part : t.split("\\|", -1)) {
            out.add(part.trim());
        }
        return out;
    }

    /** 当前行是否开启一个新块（段落合并时用来断句） */
    private static boolean isBlockStart(List<String> lines, int i) {
        String line = lines.get(i);
        String trimmed = line.trim();
        if (isFence(trimmed) || headingLevel(trimmed) > 0 || isRule(trimmed)) {
            return true;
        }
        if (trimmed.startsWith(">") || parseListItem(line) != null) {
            return true;
        }
        return i + 1 < lines.size() && isTableRow(line)
                && isTableSeparator(lines.get(i + 1));
    }

    /** 列表项：无序 / 有序 / 任务列表 */
    private static ListItem parseListItem(String line) {
        if (line == null) {
            return null;
        }
        int indent = 0;
        int pos = 0;
        while (pos < line.length() && (line.charAt(pos) == ' ' || line.charAt(pos) == '\t')) {
            indent += line.charAt(pos) == '\t' ? 4 : 1;
            pos++;
        }
        if (pos >= line.length()) {
            return null;
        }

        char c = line.charAt(pos);
        String marker;
        int textStart;

        if (c == '-' || c == '*' || c == '+') {
            if (pos + 1 >= line.length() || line.charAt(pos + 1) != ' ') {
                return null;
            }
            marker = "\u2022";
            textStart = pos + 2;
        } else if (Character.isDigit(c)) {
            int j = pos;
            while (j < line.length() && Character.isDigit(line.charAt(j))) {
                j++;
            }
            if (j >= line.length() || (line.charAt(j) != '.' && line.charAt(j) != ')')
                    || j + 1 >= line.length() || line.charAt(j + 1) != ' ') {
                return null;
            }
            marker = line.substring(pos, j) + ".";
            textStart = j + 2;
        } else {
            return null;
        }

        String text = line.substring(textStart);
        // 任务列表：[ ] / [x] / [X]
        if (text.startsWith("[") && text.length() > 3 && text.charAt(2) == ']'
                && text.charAt(3) == ' ') {
            char box = text.charAt(1);
            if (box == ' ') {
                marker = "\u2610";
            } else if (box == 'x' || box == 'X') {
                marker = "\u2611";
            } else {
                return null;
            }
            text = text.substring(4);
        }

        return new ListItem(indent / 2, marker, text);
    }

    // ==================== 内部类型 ====================

    private static final class ListItem {
        final int indent;
        final String marker;
        final String text;

        ListItem(int indent, String marker, String text) {
            this.indent = indent;
            this.marker = marker;
            this.text = text;
        }
    }

    /** 行内样式：递归渲染时逐层叠加，不做原地修改 */
    private static final class Style {
        final double size;
        final boolean bold;
        final boolean italic;
        final boolean strike;
        final boolean underline;
        final String color;
        /** 渲染目标是用户气泡（蓝底白字）：代码块 / 边框 / 链接色用浅色墨 */
        final boolean accent;

        Style(double size, boolean bold, boolean italic, boolean strike, boolean underline,
              String color, boolean accent) {
            this.size = size;
            this.bold = bold;
            this.italic = italic;
            this.strike = strike;
            this.underline = underline;
            this.color = color;
            this.accent = accent;
        }

        Style withBold() {
            return new Style(size, true, italic, strike, underline, color, accent);
        }

        Style withItalic() {
            return new Style(size, bold, true, strike, underline, color, accent);
        }

        Style withStrike() {
            return new Style(size, bold, italic, true, underline, color, accent);
        }

        Style withLink() {
            return new Style(size, bold, italic, strike, true,
                    accent ? LINK_COLOR_ACCENT : LINK_COLOR, accent);
        }

        Style withSize(double newSize) {
            return new Style(newSize, bold, italic, strike, underline, color, accent);
        }
    }
}

