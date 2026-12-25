package net.wsdjeg.nova;

/**
 * 语音识别文本归一化工具
 *
 * Vosk 中文模型输出的是「词 + 空格」序列，例如 "今天 天气 怎么样"，
 * 而且小模型不产生任何标点符号。识别结果在进入输入框之前先做两步清洗：
 *
 *   1. normalize()      —— 合并连续空白，删除相邻 CJK 字符之间的空格
 *                          （CJK / CJK 标点 之间不留空格，
 *                            CJK 与 ASCII 之间保留一个空格）
 *   2. normalizeFinal() —— 在 normalize() 之上补齐句末标点
 *
 * partial（实时）结果只做 normalize()，避免句末标点在说话过程中来回闪；
 * final（一句话结束）结果做 normalizeFinal()，这样多句话连续识别时
 * 句与句之间不会粘在一起（"今天天气" + "你好" -> "今天天气。你好。"）。
 */
public class VoiceTextNormalizer {

    /** 句末终止标点（中英文都算，已有则不重复补） */
    private static final String TERMINAL_PUNCT = "。！？!?.…；;";

    /** 中文标点集合（与 CJK 汉字一样左右不留空格） */
    private static final String CJK_PUNCT = "，。！？；：、（）《》〈〉“”‘’…—－『』【】·";

    private VoiceTextNormalizer() {
    }

    /**
     * 清洗语音识别文本：合并空白 + 去掉 CJK 之间的空格
     *
     * "今天 天气 怎么样 , 我 用 gpt 问 了 一下"
     *   -> "今天天气怎么样，我用 gpt 问了一下"
     *
     * @param raw 识别器返回的原始文本
     * @return 归一化后的文本（永不返回 null）
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder(raw.length());
        boolean pendingSpace = false;

        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);

            if (Character.isWhitespace(c) || c == '\u3000') {
                pendingSpace = true;
                continue;
            }

            if (pendingSpace) {
                if (sb.length() > 0) {
                    char prev = sb.charAt(sb.length() - 1);
                    // 两侧都是 CJK（汉字或中文标点）时丢掉这个空格，否则保留一个
                    if (!(isCjkLike(prev) && isCjkLike(c))) {
                        sb.append(' ');
                    }
                }
                pendingSpace = false;
            }

            sb.append(c);
        }

        return sb.toString();
    }

    /**
     * 清洗一句话的最终识别结果：normalize() + 补齐句末标点
     *
     * 只有含 CJK 汉字的文本才补 "。"；纯英文 / 纯数字保持原样，
     * 以免给用户自己写的英文句子乱加中文句号。
     *
     * @param raw 识别器返回的最终文本
     * @return 归一化且带句末标点的文本（永不返回 null）
     */
    public static String normalizeFinal(String raw) {
        String text = normalize(raw);
        if (text.isEmpty()) {
            return text;
        }

        char last = text.charAt(text.length() - 1);
        if (TERMINAL_PUNCT.indexOf(last) >= 0) {
            return text;
        }
        if (!containsCjk(text)) {
            return text;
        }
        return text + "。";
    }

    /**
     * 把新识别出来的一段接到已有文本后面，按两侧字符决定是否补一个空格
     *
     * 中文之间不插空格（"你好" + "世界" -> "你好世界"），
     * 英文 / 数字之间保留一个空格（"hello" + "world" -> "hello world"），
     * 已有分隔符（末尾句号、末尾空格）时不再重复添加。
     *
     * @param base 已有的输入框文本（可为 null / 空）
     * @param part 新识别出的文本（可为 null / 空）
     * @return 拼接后的文本（永不返回 null）
     */
    public static String join(String base, String part) {
        String left = base == null ? "" : base;
        String right = part == null ? "" : part;
        if (left.isEmpty()) {
            return right;
        }
        if (right.isEmpty()) {
            return left;
        }

        char a = left.charAt(left.length() - 1);
        char b = right.charAt(0);

        if (Character.isWhitespace(a) || Character.isWhitespace(b)) {
            return left + right;
        }
        if (isCjkLike(a) && isCjkLike(b)) {
            return left + right;
        }
        return left + " " + right;
    }

    /**
     * 是否为 CJK 汉字（含扩展 A 区与兼容区）
     */
    private static boolean isCjk(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)     // 基本区
                || (c >= 0x3400 && c <= 0x4DBF) // 扩展 A
                || (c >= 0xF900 && c <= 0xFAFF); // 兼容汉字
    }

    /**
     * 是否为 CJK 汉字或中文标点（这两类字符之间不留空格）
     */
    private static boolean isCjkLike(char c) {
        return isCjk(c) || CJK_PUNCT.indexOf(c) >= 0;
    }

    /**
     * 文本中是否含有 CJK 汉字
     */
    private static boolean containsCjk(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (isCjk(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}

