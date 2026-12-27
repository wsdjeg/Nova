package net.wsdjeg.nova;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 代码块语法高亮使用的语言词法定义表。
 *
 * 聊天里的代码块不需要完整解析器：把「注释 / 字符串 / 数字 / 关键字 / 函数名 /
 * 类型名 / 键名」这几类 token 区分开，可读性就足够了。所以每种语言只描述：
 *
 * - 行注释前缀与块注释定界符
 * - 字符串定界符（open / close 可以不同：Python 三引号、HTML 属性引号单双、
 *   Lua 的 [[ ]] 长字符串）
 * - 关键字与常量（true / false / null …）词表
 * - 少量开关：@ 注解（Java / Kotlin / Python 装饰器）、key: value 的键名
 *   （JSON / YAML / CSS）、&lt;tag&gt; 标签名（HTML / XML）
 *
 * 未登记的 info（``` 后面没写语言，或者写了不认识的）由 {@link #resolve}
 * 返回 null，调用方原样输出——不做「猜语言」，和 Markwon 默认行为一致。
 *
 * 词表顺序与 Prism4j 的 token 顺序无关：高亮器只按「注释 → 字符串 → 数字 →
 * 标识符」的单趟扫描逐个 token 分类，词表本身是集合而非有序列表。
 */
public final class SyntaxLanguages {

    /** 字符串定界符：open / close 可以不同 */
    static final class Delimiter {
        final String open;
        final String close;
        final boolean multiline;

        Delimiter(String open, String close, boolean multiline) {
            this.open = open;
            this.close = close;
            this.multiline = multiline;
        }
    }

    /** 一种语言的词法规则 */
    static final class Language {
        final String name;
        String[] lineComments = new String[0];
        String blockOpen;
        String blockClose;
        Delimiter[] strings = new Delimiter[0];
        boolean backslashEscape = true;
        boolean caseInsensitive = false;
        boolean annotations = false;
        boolean keyColon = false;
        boolean markupTags = false;
        Set<String> keywords = Collections.emptySet();
        Set<String> constants = Collections.emptySet();

        Language(String name) {
            this.name = name;
        }
    }

    private static final Map<String, Language> REGISTRY = buildRegistry();

    private SyntaxLanguages() {
    }

    /**
     * 把 markdown 代码块的 info 字符串解析成语言定义。
     *
     * @param info ``` 后面的内容，例如 "java"、"python title=foo"、"{.json}"
     * @return 语言定义；空、未登记或未写语言时返回 null
     */
    @Nullable
    static Language resolve(@Nullable String info) {
        if (info == null) return null;

        String text = info.trim();
        if (text.isEmpty()) return null;

        // info 可以带额外参数（```java title="X"），只取第一个词
        int end = 0;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        text = text.substring(0, end).toLowerCase(Locale.ROOT);

        // 兼容 ```{.java} / ```{java} / ```language-java 三种写法
        if (text.startsWith("{")) text = text.substring(1);
        if (text.endsWith("}")) text = text.substring(0, text.length() - 1);
        if (text.startsWith(".")) text = text.substring(1);
        if (text.startsWith("language-")) text = text.substring("language-".length());

        return REGISTRY.get(text);
    }

    // ── 定义辅助 ─────────────────────────────────────────────────

    private static Delimiter d(String open, String close, boolean multiline) {
        return new Delimiter(open, close, multiline);
    }

    private static Delimiter[] strings(Delimiter... delimiters) {
        return delimiters;
    }

    private static Language language(String name, String keywords, String constants, String... lineComments) {
        final Language lang = new Language(name);
        lang.keywords = wordSet(keywords);
        lang.constants = wordSet(constants);
        lang.lineComments = lineComments;
        return lang;
    }

    private static Set<String> wordSet(String words) {
        if (words == null || words.isEmpty()) return Collections.emptySet();
        final Set<String> set = new HashSet<>();
        for (String word : words.trim().split("\\s+")) {
            if (!word.isEmpty()) set.add(word);
        }
        return Collections.unmodifiableSet(set);
    }

    /** C 系语言共用的 // 行注释 + 块注释 */
    private static void clike(Language lang) {
        lang.lineComments = new String[]{"//"};
        lang.blockOpen = "/*";
        lang.blockClose = "*/";
    }

    private static void register(Map<String, Language> map, Language lang, String... names) {
        for (String name : names) {
            map.put(name, lang);
        }
    }

    // ── 语言表 ──────────────────────────────────────────────────

    private static Map<String, Language> buildRegistry() {
        final Map<String, Language> map = new HashMap<>();

        // ── Java ────────────────────────────────────────────────
        Language java = language("java",
            "abstract assert boolean break byte case catch char class const continue default do double else enum "
                + "extends final finally float for goto if implements import instanceof int interface long native "
                + "new package private protected public return short static strictfp super switch synchronized "
                + "this throw throws transient try void volatile while var record sealed permits yield",
            "true false null", "//");
        clike(java);
        java.strings = strings(d("\"\"\"", "\"\"\"", true), d("\"", "\"", false), d("'", "'", false));
        java.annotations = true;
        register(map, java, "java");

        // ── Kotlin ──────────────────────────────────────────────
        Language kotlin = language("kotlin",
            "abstract actual annotation as break by catch class companion const constructor continue crossinline "
                + "data delegate do dynamic else enum expect external final finally for fun get if import in infix "
                + "init inline inner interface internal is lateinit noinline object open operator out override "
                + "package private protected public reified return sealed set super suspend tailrec this throw try "
                + "typealias typeof val var vararg when where while",
            "true false null", "//");
        clike(kotlin);
        kotlin.strings = strings(d("\"\"\"", "\"\"\"", true), d("\"", "\"", false), d("'", "'", false));
        kotlin.annotations = true;
        register(map, kotlin, "kotlin", "kt", "kts");

        // ── C ───────────────────────────────────────────────────
        Language c = language("c",
            "auto break case char const continue default do double else enum extern float for goto if inline int "
                + "long register restrict return short signed sizeof static struct switch typedef union unsigned "
                + "void volatile while",
            "NULL true false", "//");
        clike(c);
        c.strings = strings(d("\"", "\"", false), d("'", "'", false));
        register(map, c, "c", "h");

        // ── C++ ─────────────────────────────────────────────────
        Language cpp = language("cpp",
            "alignas alignof and and_eq asm auto bitand bitor bool break case catch char class compl concept const "
                + "const_cast consteval constexpr constinit continue co_await co_return co_yield decltype default "
                + "delete do double dynamic_cast else enum explicit export extern false float for friend goto if "
                + "inline int long mutable namespace new noexcept not not_eq nullptr operator or or_eq private "
                + "protected public reinterpret_cast requires return short signed sizeof static static_assert "
                + "static_cast struct switch template this thread_local throw true try typedef typeid typename "
                + "union unsigned using virtual void volatile wchar_t while xor xor_eq",
            "true false nullptr NULL", "//");
        clike(cpp);
        cpp.strings = strings(d("\"", "\"", false), d("'", "'", false));
        register(map, cpp, "cpp", "c++", "cc", "cxx", "hpp", "hxx", "hh");

        // ── C# ──────────────────────────────────────────────────
        Language csharp = language("csharp",
            "abstract as base bool break byte case catch char checked class const continue decimal default delegate "
                + "do double else enum event explicit extern fixed float for foreach goto if implicit in int "
                + "interface internal is lock long namespace new object operator out override params private "
                + "protected public readonly ref return sbyte sealed short sizeof stackalloc static string struct "
                + "switch this throw try typeof uint ulong unchecked unsafe ushort using var virtual void volatile "
                + "while async await record init with yield nameof",
            "true false null", "//");
        clike(csharp);
        csharp.strings = strings(d("\"\"\"", "\"\"\"", true), d("\"", "\"", false), d("'", "'", false));
        register(map, csharp, "csharp", "cs", "c#");

        // ── Go ──────────────────────────────────────────────────
        Language go = language("go",
            "break case chan const continue default defer else fallthrough for func go goto if import interface "
                + "map package range return select struct switch type var",
            "true false nil iota", "//");
        clike(go);
        go.strings = strings(d("`", "`", true), d("\"", "\"", false), d("'", "'", false));
        register(map, go, "go", "golang");

        // ── Rust ────────────────────────────────────────────────
        Language rust = language("rust",
            "as async await break const continue crate dyn else enum extern fn for if impl in let loop match mod "
                + "move mut pub ref return self Self static struct super trait type unsafe use where while",
            "true false None Some Ok Err", "//");
        clike(rust);
        // 不把 ' 当字符串定界符：Rust 的生命周期标注（'a）会被误判成未闭合字符字面量
        rust.strings = strings(d("\"", "\"", false));
        register(map, rust, "rust", "rs");

        // ── Swift ───────────────────────────────────────────────
        Language swift = language("swift",
            "associatedtype class deinit enum extension fileprivate func import init inout internal let open "
                + "operator private protocol public static struct subscript typealias var break case continue "
                + "default defer do else fallthrough for guard if in repeat return switch where while as catch "
                + "is nil rethrows super self Self throw throws try",
            "true false nil", "//");
        clike(swift);
        swift.strings = strings(d("\"\"\"", "\"\"\"", true), d("\"", "\"", false));
        register(map, swift, "swift");

        // ── Dart ────────────────────────────────────────────────
        Language dart = language("dart",
            "abstract as assert async await break case catch class const continue covariant default deferred do "
                + "dynamic else enum export extends extension external factory final finally for get hide if "
                + "implements import in interface is late library mixin new on operator part required rethrow "
                + "return set show static super switch sync this throw try typedef var void while with yield",
            "true false null", "//");
        clike(dart);
        dart.strings = strings(d("\"\"\"", "\"\"\"", true), d("'''", "'''", true),
            d("\"", "\"", false), d("'", "'", false));
        dart.annotations = true;
        register(map, dart, "dart");

        // ── Python ──────────────────────────────────────────────
        Language python = language("python",
            "and as assert async await break class continue def del elif else except finally for from global if "
                + "import in is lambda nonlocal not or pass raise return try while with yield match case",
            "True False None NotImplemented Ellipsis", "#");
        python.strings = strings(d("\"\"\"", "\"\"\"", true), d("'''", "'''", true),
            d("\"", "\"", false), d("'", "'", false));
        python.annotations = true;
        register(map, python, "python", "py", "python3", "py3");

        // ── JavaScript ──────────────────────────────────────────
        Language javascript = language("javascript",
            "async await break case catch class const continue debugger default delete do else export extends "
                + "finally for function get if import in instanceof let new of return set static super switch this "
                + "throw try typeof var void while with yield",
            "true false null undefined NaN Infinity", "//");
        clike(javascript);
        javascript.strings = strings(d("`", "`", true), d("\"", "\"", false), d("'", "'", false));
        javascript.keyColon = true;
        register(map, javascript, "javascript", "js", "jsx", "node", "mjs", "cjs");

        // ── TypeScript ──────────────────────────────────────────
        Language typescript = language("typescript",
            "abstract any as asserts async await boolean break case catch class const constructor continue "
                + "debugger declare default delete do else enum export extends finally for from function get if "
                + "implements import in infer instanceof interface is keyof let module namespace never new number "
                + "object of private protected public readonly return satisfies set static string super switch "
                + "symbol this throw try type typeof undefined unique unknown var void while yield",
            "true false null undefined NaN Infinity", "//");
        clike(typescript);
        typescript.strings = strings(d("`", "`", true), d("\"", "\"", false), d("'", "'", false));
        typescript.keyColon = true;
        typescript.annotations = true;
        register(map, typescript, "typescript", "ts", "tsx");

        // ── JSON ────────────────────────────────────────────────
        Language json = language("json", "", "true false null", "//");
        clike(json);
        json.strings = strings(d("\"", "\"", false));
        json.keyColon = true;
        register(map, json, "json", "jsonc", "json5");

        // ── Lua ─────────────────────────────────────────────────
        Language lua = language("lua",
            "and break do else elseif end for function goto if in local not or repeat return then until while",
            "true false nil", "--");
        // 块注释必须先于 -- 行注释被匹配（--[[ 以 -- 开头）
        lua.blockOpen = "--[[";
        lua.blockClose = "]]";
        lua.strings = strings(d("[[", "]]", true), d("\"", "\"", false), d("'", "'", false));
        register(map, lua, "lua");

        // ── Shell ───────────────────────────────────────────────
        Language shell = language("shell",
            "if then else elif fi for while until do done case esac function in select time return exit local "
                + "export readonly declare typeset source alias unset shift trap set eval exec",
            "true false", "#");
        shell.strings = strings(d("\"", "\"", false), d("'", "'", false));
        register(map, shell, "shell", "sh", "bash", "zsh", "console", "shellscript");

        // ── SQL ─────────────────────────────────────────────────
        Language sql = language("sql",
            "add all alter and as asc begin between by case check column commit constraint create database default "
                + "delete desc distinct drop else end exists foreign from full group having in index inner insert "
                + "into is join key left like limit not null offset on or order outer primary references rollback "
                + "select set table then transaction union unique update values view when where",
            "true false null", "--");
        sql.blockOpen = "/*";
        sql.blockClose = "*/";
        sql.strings = strings(d("'", "'", false), d("\"", "\"", false));
        // SQL 关键字不区分大小写：词表按小写存，比对前把 token 也转小写
        sql.caseInsensitive = true;
        register(map, sql, "sql", "mysql", "postgres", "postgresql", "psql", "sqlite");

        // ── YAML ────────────────────────────────────────────────
        Language yaml = language("yaml", "", "true false null yes no on off", "#");
        yaml.strings = strings(d("\"", "\"", false), d("'", "'", false));
        yaml.keyColon = true;
        register(map, yaml, "yaml", "yml");

        // ── HTML / XML ──────────────────────────────────────────
        Language markup = language("markup", "", "");
        markup.blockOpen = "<!--";
        markup.blockClose = "-->";
        markup.strings = strings(d("\"", "\"", false), d("'", "'", false));
        markup.markupTags = true;
        register(map, markup, "html", "htm", "xml", "svg", "xhtml", "vue");

        // ── CSS ─────────────────────────────────────────────────
        Language css = language("css", "", "");
        css.blockOpen = "/*";
        css.blockClose = "*/";
        css.strings = strings(d("\"", "\"", false), d("'", "'", false));
        css.keyColon = true;
        register(map, css, "css", "scss", "less", "sass");

        // ── Ruby ────────────────────────────────────────────────
        Language ruby = language("ruby",
            "alias and begin break case class def defined do else elsif end ensure for if in module next not or "
                + "redo rescue retry return self super then undef unless until when while yield require "
                + "require_relative attr_accessor attr_reader attr_writer",
            "true false nil", "#");
        ruby.strings = strings(d("\"", "\"", false), d("'", "'", false));
        register(map, ruby, "ruby", "rb");

        return Collections.unmodifiableMap(map);
    }
}

