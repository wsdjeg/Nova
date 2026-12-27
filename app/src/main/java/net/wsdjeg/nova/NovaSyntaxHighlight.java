package net.wsdjeg.nova;

import android.content.Context;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.Locale;

import io.noties.markwon.syntax.SyntaxHighlight;

/**
 * 代码块语法高亮（Markwon {@link SyntaxHighlight} 实现）。
 *
 * 为什么自己写而不是用 Markwon 的 syntax-highlight 插件？
 *
 * 那个插件需要 Prism4j 的语法定义，而 Prism4j 不自带任何语言（只带 API），
 * 语言要靠 `prism4j-bundler` 注解处理器在编译期生成。bundler 停在 2019 年
 * （prism4j 2.0.0），依赖 google-java-format 1.6，在 JDK 17 上跑注解处理
 * 并不可靠；把 20 多个语言文法文件（几千行正则）vendor 进仓库，代价也远超
 * 收益。
 *
 * 聊天里的代码块不需要完整语法树：单趟扫描把「注释 / 字符串 / 数字 / 关键字 /
 * 函数与类型名 / 键名 / 标签」区分开，可读性就够了。扫描是严格 O(n) 的：
 * 每个分支都会推进下标，没有回溯，适用于流式回复里每 80ms 一次的重排。
 *
 * 语言词法规则见 {@link SyntaxLanguages}：` ``` ` 后面没写语言、或者写了
 * 未登记的语言时返回原文（不做「猜语言」，和 Markwon 的默认行为一致）。
 */
public class NovaSyntaxHighlight implements SyntaxHighlight {

    /** 一套高亮配色（亮色 / 夜间 / 用户气泡 三套，见 colors.xml） */
    static final class Palette {
        final int comment;
        final int string;
        final int number;
        final int keyword;
        final int function;
        final int key;
        final int tag;

        Palette(@ColorInt int comment, @ColorInt int string, @ColorInt int number,
                @ColorInt int keyword, @ColorInt int function, @ColorInt int key, @ColorInt int tag) {
            this.comment = comment;
            this.string = string;
            this.number = number;
            this.keyword = keyword;
            this.function = function;
            this.key = key;
            this.tag = tag;
        }
    }

    private final Palette palette;

    NovaSyntaxHighlight(@NonNull Palette palette) {
        this.palette = palette;
    }

    /**
     * 按使用场景构造高亮器。
     *
     * @param context    取色用 Context
     * @param userBubble true = 用户气泡（蓝底白字，需要一套浅色调色板），
     *                   false = AI 气泡 / 卡片（跟随亮色 / 夜间主题）
     */
    @NonNull
    static NovaSyntaxHighlight create(@NonNull Context context, boolean userBubble) {
        if (userBubble) {
            return new NovaSyntaxHighlight(new Palette(
                ContextCompat.getColor(context, R.color.syntax_user_comment),
                ContextCompat.getColor(context, R.color.syntax_user_string),
                ContextCompat.getColor(context, R.color.syntax_user_number),
                ContextCompat.getColor(context, R.color.syntax_user_keyword),
                ContextCompat.getColor(context, R.color.syntax_user_function),
                ContextCompat.getColor(context, R.color.syntax_user_key),
                ContextCompat.getColor(context, R.color.syntax_user_tag)));
        }
        return new NovaSyntaxHighlight(new Palette(
            ContextCompat.getColor(context, R.color.syntax_comment),
            ContextCompat.getColor(context, R.color.syntax_string),
            ContextCompat.getColor(context, R.color.syntax_number),
            ContextCompat.getColor(context, R.color.syntax_keyword),
            ContextCompat.getColor(context, R.color.syntax_function),
            ContextCompat.getColor(context, R.color.syntax_key),
            ContextCompat.getColor(context, R.color.syntax_tag)));
    }

    @NonNull
    @Override
    public CharSequence highlight(@Nullable String info, @NonNull String code) {
        // info 为空 = 没写语言；未登记的语言同理：原样输出
        final SyntaxLanguages.Language language = SyntaxLanguages.resolve(info);
        if (language == null || code.isEmpty()) {
            return code;
        }
        return tokenize(code, language, palette);
    }

    /**
     * 单趟扫描，给代码打上颜色 span。
     *
     * 判定顺序很重要：块注释（含 Lua 的 --[[ 与 HTML 的 &lt;!--）必须先于行注释，
     * 否则 --[[ 会被当成 -- 行注释吞到行尾；长字符串（""" / ''' / [[ ]]）
     * 必须排在单字符定界符之前（由 {@link SyntaxLanguages} 的定义顺序保证）。
     */
    private static CharSequence tokenize(@NonNull String code,
                                         @NonNull SyntaxLanguages.Language language,
                                         @NonNull Palette palette) {
        final int n = code.length();
        final SpannableStringBuilder out = new SpannableStringBuilder(code);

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
                mark(out, i, end, palette.comment);
                i = end;
                continue;
            }

            // 2. 行注释（到行尾，不含换行符）
            if (matchLineComment(code, i, language)) {
                int end = code.indexOf('\n', i);
                if (end < 0) end = n;
                mark(out, i, end, palette.comment);
                i = end;
                continue;
            }

            // 3. 字符串
            final SyntaxLanguages.Delimiter delimiter = matchStringDelimiter(code, i, language);
            if (delimiter != null) {
                final int end = scanString(code, i, delimiter, language.backslashEscape);
                // JSON / YAML / CSS：后面跟冒号的字符串是键名，不是普通字符串
                final int color = language.keyColon && nextNonSpaceSameLine(code, end) == ':'
                        ? palette.key : palette.string;
                mark(out, i, end, color);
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
                mark(out, i, end, palette.number);
                i = end;
                continue;
            }

            // 6. @ 注解 / 装饰器（Java / Kotlin / TypeScript / Python）
            if (language.annotations && c == '@') {
                int end = i + 1;
                while (end < n && isIdentifierPart(code.charAt(end))) end++;
                if (end > i + 1) {
                    mark(out, i + 1, end, palette.key);
                    i = end;
                    continue;
                }
            }

            // 7. 标识符：关键字 / 常量 / 函数 / 键名 / 类型名 / 标签名
            if (isIdentifierStart(c)) {
                int end = i + 1;
                while (end < n && isIdentifierPart(code.charAt(end))) end++;
                final String word = code.substring(i, end);

                final int color = classify(word, code, end, language, palette, inTag && expectTagName, inTag);
                if (inTag && expectTagName) {
                    expectTagName = false;
                }
                if (color != 0) {
                    mark(out, i, end, color);
                }
                i = end;
                continue;
            }

            i++;
        }

        return out;
    }

    /**
     * 给一个标识符配色。返回 0 表示「不涂色」（保持气泡正文色）。
     */
    private static int classify(@NonNull String word,
                                @NonNull String code,
                                int wordEnd,
                                @NonNull SyntaxLanguages.Language language,
                                @NonNull Palette palette,
                                boolean tagName,
                                boolean inTag) {
        if (language.markupTags && inTag) {
            if (tagName) return palette.tag;
            // 标签内：后面跟 = 的是属性名，其余（布尔属性）保持默认
            return nextNonSpaceSameLine(code, wordEnd) == '=' ? palette.key : 0;
        }

        if (!language.keywords.isEmpty() || !language.constants.isEmpty()) {
            final String key = language.caseInsensitive
                    ? word.toLowerCase(Locale.ROOT) : word;

            if (language.keywords.contains(key)) return palette.keyword;
            // 常量（true / false / null …）沿用 Prism 默认主题的做法，与数字同色
            if (language.constants.contains(key)) return palette.number;

            final char next = nextNonSpaceSameLine(code, wordEnd);
            if (next == '(') return palette.function;
            if (next == ':' && language.keyColon) return palette.key;
            // 首字母大写的标识符按类型名（class-name）处理
            if (Character.isUpperCase(word.charAt(0))) return palette.function;
            return 0;
        }

        // 没有关键字表的语言（CSS 等）只剩「键名」这一条规则
        if (language.keyColon && nextNonSpaceSameLine(code, wordEnd) == ':') {
            return palette.key;
        }
        return 0;
    }

    private static void mark(@NonNull SpannableStringBuilder out, int start, int end, int color) {
        if (color == 0 || end <= start) return;
        out.setSpan(new ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static boolean matchLineComment(@NonNull String code, int index,
                                            @NonNull SyntaxLanguages.Language language) {
        for (String prefix : language.lineComments) {
            if (code.startsWith(prefix, index)) return true;
        }
        return false;
    }

    @Nullable
    private static SyntaxLanguages.Delimiter matchStringDelimiter(
            @NonNull String code, int index,
            @NonNull SyntaxLanguages.Language language) {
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
    private static int scanString(@NonNull String code, int start,
                                  @NonNull SyntaxLanguages.Delimiter delimiter,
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
    private static int scanNumber(@NonNull String code, int start) {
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
    private static char nextNonSpaceSameLine(@NonNull String code, int index) {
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

