package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * GET /logs 的一次响应（增量游标模型）
 *
 * 服务端响应:
 * {
 *   "logs": ["[ 21:18:43:123 ] [ Info  ] [ chat.nvim ] ..."],
 *   "count": 2,
 *   "total": 120,
 *   "next": 120,
 *   "reset": true        // 仅在 after 越过缓冲区末尾时出现
 * }
 *
 * 游标语义（与服务端 handler 一致）:
 * - `after` 是原始日志缓冲区里的**行号**，不是时间戳也不是内容哈希：日志行
 *   只有 `[ HH:MM:SS:mmm ]` 没有日期，重复内容又多，靠内容比对必然歧义。
 * - `total` 是缓冲区当前原始总行数；`next` 恒等于它，即下一次请求该带的
 *   `after` —— level / name / tail 只影响返回哪些行，绝不移动游标，所以
 *   客户端即使开着过滤器也能一直推进。
 * - `reset=true` 表示游标失效（缓冲区被 DELETE /logs 清空，或被截断）：
 *   本次返回的就是从头开始的新积压，客户端要按全量替换处理。
 *
 * `cursorSupported=false` 表示服务端是旧版本（响应里没有 `next` / `total`），
 * 此时客户端必须退化为每轮全量拉取，否则游标会永远停在原地、重复返回同样的行。
 */
public class LogsPage {

    private final List<String> logs;
    private final int count;
    private final int total;
    private final int next;
    private final boolean reset;
    private final boolean cursorSupported;

    public LogsPage(List<String> logs, int count, int total, int next,
                    boolean reset, boolean cursorSupported) {
        this.logs = logs != null
                ? Collections.unmodifiableList(new ArrayList<>(logs))
                : Collections.emptyList();
        this.count = count;
        this.total = total;
        this.next = next;
        this.reset = reset;
        this.cursorSupported = cursorSupported;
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

    /** 下一次请求应携带的 after 游标 */
    public int getNext() {
        return next;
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

