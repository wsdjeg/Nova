package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 代码块词法扫描（纯 Java，平台无关）
 *
 * 从 :app 的 NovaSyntaxHighlight 里抽出来的部分：只负责把代码切成
 * 「注释 / 字符串 / 数字 / 关键字 / 函数名 / 键名 / 标签名」这些 token 区间，
 * 不关心颜色，也不关心怎么渲染。各端自己把 token 映射成高亮：
 * - Android：NovaSyntaxHighlight 把每个 token 变成 ForegroundColorSpan
 * - 桌面端：自己的文本组件按区间上色
 *
 * 语言定义来自 {@link SyntaxLanguages}（同在 :core，同一个包名，因此可以直接
 * 使用它的 package-private 字段）。info 为空或未登记的语言返回空列表 ——
 * 不做「猜语言」，调用方原样输出代码，与 Markwon 的默认行为一致。
 *
 * 扫描是严格 O(n) 的单趟流程：每个分支都会推进下标，没有回溯。它会在流式
 * 回复里每 80ms 跑一次，因此不得引入正则扫描或任何可能退化成平方级的东西。
 *
 * 分支顺序是语义的一部分（顺序写错就会解析错）：
 * 块注释 -> 行注释 -> 字符串 -> 数字 -> 标识符。
 * Lua 的 --[[ 和 HTML 的 &lt;!-- 必须先落到块注释分支，否则 -- 会把整行吞掉。
 * 长定界符（""" / ''' / [[ ]]）在 {@link SyntaxLanguages} 里排在单字符定界符
 * 之前，由那边的定义顺序保证。
 */
public final class CodeTokenizer {

    /** 注释 */
    public static final int TOKEN_COMMENT = 1;
    /** 字符串字面量（键名场景除外） */
    public static final int TOKEN_STRING = 2;
    /** 数字，以及真值/空值常量（true / false / null） */
    public static final int TOKEN_NUMBER = 3;
    /** 关键字 */
    public static final int TOKEN_KEYWORD = 4;
    /** 函数名 / 类型名（首字母大写） */
    public static final int TOKEN_FUNCTION = 5;
    /** key: value 的键名、@注解、标签属性名 */
    public static final int TOKEN_KEY = 6;
    /** 标记语言的标签名 */
    public static final int TOKEN_TAG = 7;

    /** 一个 token 的区间与类别 */
    public static final class Token {
        public final int start;
        public final int end;
        public final int kind;

        public Token(int start, int end, int kind) {
            this.start = start;
            this.end = end;
            this.kind = kind;
        }
    }

    private CodeTokenizer() {
    }

    /**
     * 按 info（``` 后面的内容）解析语言并扫描代码
     *
     * @return token 列表；语言未知、info 为空、代码为空时返回空列表
     */
    public static List<Token> tokenize(String info, String code) {
        List<Token> out = new ArrayList<>();
        if (code == null || code.isEmpty()) {
            return out;
        }
        SyntaxLanguages.Language language = SyntaxLanguages.resolve(info);
        if (language == null) {
            return out;
        }
        tokenize(code, language, out);
        return out;
    }

    private static void tokenize(String code, SyntaxLanguages.Language language,
                                 List<Token> out) {
        final int n = code.length();
        int i = 0;
        // 标记类语言（HTML / XML）状态：是否在 <...> 内、下一个标识符是否是标签名
        boolean inTag = false;
        boolean expectTagName = false;

        while (i < n) {
            final char c = code.charAt(i);

            // 1. 块注释
            if (language.blockOpen != null && code.startsWith(language.blockOpen, i)) {
                int end = code.indexOf(language.blockClose, i + language.blockOpen.length());
                end = end < 0 ? n : end + language.blockClose.length();
                out.add(new Token(i, end, TOKEN_COMMENT));
                i = end;
                continue;
            }

            // 2. 行注释（到行尾，不含换行符）
            if (matchLineComment(code, i, language)) {
                int end = code.indexOf('\n', i);
                if (end < 0) end = n;
                out.add(new Token(i, end, TOKEN_COMMENT));
                i = end;
                continue;
            }

            // 3. 字符串
            final SyntaxLanguages.Delimiter delimiter = matchStringDelimiter(code, i, language);
            if (delimiter != null) {
                final int end = scanString(code, i, delimiter, language.backslashEscape);
                // JSON / YAML / CSS：后面跟冒号的字符串是键名，不是普通字符串
                final int kind = language.keyColon && nextNonSpaceSameLine(code, end) == ':'
                        ? TOKEN_KEY : TOKEN_STRING;
                out.add(new Token(i, end, kind));
                i = end;
                continue;
            }

            // 4. 标记语言的标签边界
            if (language.markupTags) {
                if (c == '<') {
                    inTag = true;
                    expectTagName = true;
                    i++;
                    continue;
                }
                if (c == '>') {
                    inTag = false;
                    expectTagName = false;
                    i++;
                    continue;
                }
            }

            // 5. 数字（含 .5 这种前导小数点写法）
            if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(code.charAt(i + 1)))) {
                final int end = scanNumber(code, i);
                out.add(new Token(i, end, TOKEN_NUMBER));
                i = end;
                continue;
            }

            // 6. @ 注解 / 装饰器（Java / Kotlin / TypeScript / Python）
            if (language.annotations && c == '@') {
                int end = i + 1;
                while (end < n && isIdentifierPart(code.charAt(end))) end++;
                if (end > i + 1) {
                    out.add(new Token(i + 1, end, TOKEN_KEY));
                    i = end;
                    continue;
                }
            }

            // 7. 标识符：关键字 / 常量 / 函数 / 键名 / 类型名 / 标签名
            if (isIdentifierStart(c)) {
                int end = i + 1;
                while (end < n && isIdentifierPart(code.charAt(end))) end++;
                final String word = code.substring(i, end);

                final int kind = classify(word, code, end, language, inTag && expectTagName, inTag);
                if (inTag && expectTagName) {
                    expectTagName = false;
                }
                if (kind != 0) {
                    out.add(new Token(i, end, kind));
                }
                i = end;
                continue;
            }

            i++;
        }
    }

    /**
     * 给一个标识符定性。返回 0 表示「不涂色」（保持正文色）。
     */
    private static int classify(String word,
                                String code,
                                int wordEnd,
                                SyntaxLanguages.Language language,
                                boolean tagName,
                                boolean inTag) {
        if (language.markupTags && inTag) {
            if (tagName) return TOKEN_TAG;
            // 标签内：后面跟 = 的是属性名，其余（布尔属性）保持默认
            return nextNonSpaceSameLine(code, wordEnd) == '=' ? TOKEN_KEY : 0;
        }

        if (!language.keywords.isEmpty() || !language.constants.isEmpty()) {
            final String key = language.caseInsensitive
                    ? word.toLowerCase(Locale.ROOT) : word;

            if (language.keywords.contains(key)) return TOKEN_KEYWORD;
            // 常量（true / false / null …）沿用 Prism 默认主题的做法，与数字同色
            if (language.constants.contains(key)) return TOKEN_NUMBER;

            final char next = nextNonSpaceSameLine(code, wordEnd);
            if (next == '(') return TOKEN_FUNCTION;
            if (next == ':' && language.keyColon) return TOKEN_KEY;
            // 首字母大写的标识符按类型名（class-name）处理
            if (Character.isUpperCase(word.charAt(0))) return TOKEN_FUNCTION;
            return 0;
        }

        // 没有关键字表的语言（CSS 等）只剩「键名」这一条规则
        if (language.keyColon && nextNonSpaceSameLine(code, wordEnd) == ':') {
            return TOKEN_KEY;
        }
        return 0;
    }

    private static boolean matchLineComment(String code, int index,
                                            SyntaxLanguages.Language language) {
        for (String prefix : language.lineComments) {
            if (code.startsWith(prefix, index)) return true;
        }
        return false;
    }

    private static SyntaxLanguages.Delimiter matchStringDelimiter(
            String code, int index, SyntaxLanguages.Language language) {
        for (SyntaxLanguages.Delimiter delimiter : language.strings) {
            if (code.startsWith(delimiter.open, index)) return delimiter;
        }
        return null;
    }

    /**
     * 扫描一个字符串字面量，返回其结束下标（不含）。
     *
     * 单行字符串遇到换行即中止，避免一个没闭合的引号把后面整段代码
     * 都染成字符串色（模型输出里这种情况很常见）。
     */
    private static int scanString(String code, int start,
                                  SyntaxLanguages.Delimiter delimiter,
                                  boolean backslashEscape) {
        final int n = code.length();
        int i = start + delimiter.open.length();

        while (i < n) {
            final char c = code.charAt(i);
            if (backslashEscape && c == '\\' && i + 1 < n) {
                i += 2;
                continue;
            }
            if (code.startsWith(delimiter.close, i)) {
                return i + delimiter.close.length();
            }
            if (!delimiter.multiline && (c == '\n' || c == '\r')) {
                return i;
            }
            i++;
        }
        return n;
    }

    /**
     * 扫描数字字面量：十进制 / 十六进制 / 小数 / 指数 / 常见类型后缀。
     */
    private static int scanNumber(String code, int start) {
        final int n = code.length();
        int i = start;

        if (code.charAt(i) == '0' && i + 1 < n
                && (code.charAt(i + 1) == 'x' || code.charAt(i + 1) == 'X')) {
            i += 2;
            while (i < n && (isHexDigit(code.charAt(i)) || code.charAt(i) == '_')) i++;
            return i;
        }

        while (i < n && (isDigit(code.charAt(i)) || code.charAt(i) == '_')) i++;

        if (i < n && code.charAt(i) == '.' && i + 1 < n && isDigit(code.charAt(i + 1))) {
            i++;
            while (i < n && (isDigit(code.charAt(i)) || code.charAt(i) == '_')) i++;
        }

        if (i < n && (code.charAt(i) == 'e' || code.charAt(i) == 'E')) {
            int j = i + 1;
            if (j < n && (code.charAt(j) == '+' || code.charAt(j) == '-')) j++;
            if (j < n && isDigit(code.charAt(j))) {
                i = j;
                while (i < n && isDigit(code.charAt(i))) i++;
            }
        }

        // 类型后缀（1.0f / 10L / 0xFFu），最多两个字符
        for (int k = 0; k < 2 && i < n; k++) {
            if ("fFdDlLuUn".indexOf(code.charAt(i)) < 0) break;
            i++;
        }

        return i;
    }

    /** 当前位置之后、同一行内第一个非空白字符；到达换行或结尾返回 '\0' */
    private static char nextNonSpaceSameLine(String code, int index) {
        final int n = code.length();
        for (int i = index; i < n; i++) {
            final char c = code.charAt(i);
            if (c == ' ' || c == '\t') continue;
            if (c == '\n' || c == '\r') return '\0';
            return c;
        }
        return '\0';
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isIdentifierStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}

