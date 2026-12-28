package net.wsdjeg.nova;

import android.content.Context;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.List;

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
 * 扫描逻辑本身已经抽到 :core 的 {@link CodeTokenizer}（平台无关，桌面端复用
 * 同一份语言规则与单趟扫描）。这里只剩「把 token 变成颜色 span」这一步，
 * 因此配色完全由本端决定：亮色 / 夜间跟随主题，用户气泡用浅墨水色
 * （蓝底上深色墨水看不清）。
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

        /** token 类别 -> 颜色；0 表示「不涂色」（保持气泡正文色） */
        int colorFor(int kind) {
            switch (kind) {
                case CodeTokenizer.TOKEN_COMMENT:
                    return comment;
                case CodeTokenizer.TOKEN_STRING:
                    return string;
                case CodeTokenizer.TOKEN_NUMBER:
                    return number;
                case CodeTokenizer.TOKEN_KEYWORD:
                    return keyword;
                case CodeTokenizer.TOKEN_FUNCTION:
                    return function;
                case CodeTokenizer.TOKEN_KEY:
                    return key;
                case CodeTokenizer.TOKEN_TAG:
                    return tag;
                default:
                    return 0;
            }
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
        // 切词在 :core 完成（语言解析 + 单趟 O(n) 扫描）；
        // 语言未知或未写语言时 token 列表为空，下面原样返回 code
        final List<CodeTokenizer.Token> tokens = CodeTokenizer.tokenize(info, code);
        if (tokens.isEmpty()) {
            return code;
        }

        final SpannableStringBuilder out = new SpannableStringBuilder(code);
        for (CodeTokenizer.Token token : tokens) {
            final int color = palette.colorFor(token.kind);
            // 颜色解析为 0 的 token 类不涂色，让气泡正文色透出来
            if (color == 0 || token.end <= token.start) {
                continue;
            }
            out.setSpan(new ForegroundColorSpan(color), token.start, token.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }
}

