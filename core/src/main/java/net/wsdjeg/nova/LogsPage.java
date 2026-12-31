package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * GET /logs 的一次响应（正向 + 反向双游标模型）
 *
 * 服务端响应:
 * {
 *   "logs": ["[ 21:18:43:123 ] [ Info  ] [ chat.nvim ] ..."],
 *   "count": 2,
 *   "total": 120,
 *   "next": 120,
 *   "prev": 21,
 *   "reset": true        // 仅在游标落到被清空/截断的缓冲区之外时出现
 * }
 *
 * 游标语义（与服务端 handler 一致）:
 * - `after` / `before` 都是原始日志缓冲区里的**行号**，不是时间戳也不是内容
 *   哈希：日志行只有 `[ HH:MM:SS:mmm ]` 没有日期，重复内容又多，靠内容比对
 *   必然歧义。
 * - `total` 是缓冲区当前原始总行数；`next` 恒等于它，即下一次增量轮询该带的
 *   `after` —— level / name / tail 只影响返回哪些行，绝不移动游标，所以客户端
 *   即使开着过滤器也能一直推进。
 * - `prev` 是**反向**游标：本次返回的第一行在原始缓冲区中的行号，下一次
 *   「向上翻页」该带的 `before`。`prev == 0` 表示本次答案已经包含第 1 行，
 *   也就是到顶了，没有更早的日志——调用方必须停止继续请求，否则会死循环。
 * - `reset=true` 表示游标失效（缓冲区被 DELETE /logs 清空，或被截断）：
 *   本次返回的就是从头开始的新积压，客户端要按全量替换处理。
 *
 * `cursorSupported=false` 表示服务端是旧版本（响应里没有 `next` / `total`），
 * 此时客户端必须退化为每轮全量拉取，否则游标会永远停在原地、重复返回同样的行；
 * 旧版服务端也没有 `prev`，向上翻页能力一并不存在。
 */
public class LogsPage {

    private final List<String> logs;
    private final int count;
    private final int total;
    private final int next;
    private final int prev;
    private final boolean reset;
    private final boolean cursorSupported;

    public LogsPage(List<String> logs, int count, int total, int next, int prev,
                    boolean reset, boolean cursorSupported) {
        this.logs = logs != null
                ? Collections.unmodifiableList(new ArrayList<>(logs))
                : Collections.emptyList();
        this.count = count;
        this.total = total;
        this.next = next;
        this.prev = prev;
        this.reset = reset;
        this.cursorSupported = cursorSupported;
    }

    /** 兼容调用点：不带反向游标的响应（prev 未知 = -1） */
    public LogsPage(List<String> logs, int count, int total, int next,
                    boolean reset, boolean cursorSupported) {
        this(logs, count, total, next, -1, reset, cursorSupported);
    }

    /** 本次返回的日志行（已过滤） */
    public List<String> getLogs() {
        return logs;
    }

    /** 本次返回的行数（过滤之后） */
    public int getCount() {
        return count;
    }

    /** 原始日志缓冲区的总行数 */
    public int getTotal() {
        return total;
    }

    /** 下一次请求应携带的 after 游标（正向增量轮询） */
    public int getNext() {
        return next;
    }

    /**
     * 下一次向上翻页应携带的 before 游标
     *
     * 0 表示已经到顶（本次答案已经包含第 1 行），-1 表示服务端未提供该字段
     * （旧版服务端）。能不能继续向上翻用 {@link #hasOlder()} 判断。
     */
    public int getPrev() {
        return prev;
    }

    /** 是否还有更早的日志可以向上翻（prev > 0） */
    public boolean hasOlder() {
        return prev > 0;
    }

    /** 游标失效，本次内容应作为新的全量积压替换本地列表 */
    public boolean isReset() {
        return reset;
    }

    /** 服务端是否支持 after 增量（旧版服务端不返回 next/total） */
    public boolean isCursorSupported() {
        return cursorSupported;
    }

    /** 本次没有任何新行（增量轮询的空响应） */
    public boolean isEmpty() {
        return logs.isEmpty();
    }
}

