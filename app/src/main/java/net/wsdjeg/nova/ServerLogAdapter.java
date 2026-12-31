package net.wsdjeg.nova;

import android.graphics.Color;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 服务端日志列表适配器
 *
 * 服务端日志行格式（logger.nvim）:
 * [ HH:MM:SS:mmm ] [ Level ] [ name ] message
 *
 * - 解析行内级别字段并着色（Error 红 / Warn 橙 / Info 绿 / Debug 蓝）
 * - 点击条目弹出详情（由 Activity 处理）
 * - 支持三种写入方式:
 *   setData()     全量替换（首次拉取 / 游标 reset / 旧版服务端）
 *   appendData()  增量追加（after 游标轮询，新行加在尾部）
 *   prependData() 反向翻页（before 游标，旧行加在头部）
 *
 * 列表有上限 {@link #MAX_ITEMS}：无论从哪一头加，超出后都只保留一个
 * 2000 行的窗口，并且**从另一头裁**（append 裁头部、prepend 裁尾部），
 * 否则刚翻出来的内容会立刻被裁掉。
 */
public class ServerLogAdapter extends RecyclerView.Adapter<ServerLogAdapter.ViewHolder> {

    public interface OnLogClickListener {
        void onLogClick(String line);
    }

    /** 列表最多保留的行数，超出后裁掉离视口最远的那头 */
    public static final int MAX_ITEMS = 2000;

    private static final int COLOR_DEBUG = Color.parseColor("#64B5F6");
    private static final int COLOR_INFO = Color.parseColor("#81C784");
    private static final int COLOR_WARN = Color.parseColor("#FFB74D");
    private static final int COLOR_ERROR = Color.parseColor("#E57373");
    private static final int COLOR_DEFAULT = Color.parseColor("#D0D0D0");

    /** 匹配 "[ Info  ]" / "[ Error ]" 等级别字段 */
    private static final Pattern LEVEL_PATTERN =
            Pattern.compile("\\[\\s*(Trace|Debug|Info|Warn|Error|Fatal)\\s*\\]");

    private final List<String> items = new ArrayList<>();
    private final OnLogClickListener clickListener;

    public ServerLogAdapter(OnLogClickListener clickListener) {
        this.clickListener = clickListener;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_server_log, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        final String line = items.get(position);
        holder.tvLine.setText(line);
        holder.tvLine.setTextColor(levelColor(line));

        holder.itemView.setOnClickListener(v -> {
            if (clickListener != null) {
                clickListener.onLogClick(line);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    /**
     * 全量替换并刷新
     *
     * @return 内容是否发生变化
     */
    public boolean setData(List<String> data) {
        if (sameContent(data)) {
            return false;
        }
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        // 全量替换拿到的是服务端的**最新**一段（首屏 tail=100 / reset 后的新积压），
        // 超限时要保住末尾这些行，从头部裁
        trimFromHead();
        notifyDataSetChanged();
        return true;
    }

    /**
     * 增量追加（after 游标轮询的新行，加在尾部）
     *
     * 只通知新增区间，避免每次轮询都整表重排（原来每 3 秒一次
     * notifyDataSetChanged 会把可见行全部重新绑定一遍）。
     *
     * @return 是否有新行加入
     */
    public boolean appendData(List<String> data) {
        if (data == null || data.isEmpty()) {
            return false;
        }
        int start = items.size();
        int added = data.size();
        items.addAll(data);

        if (items.size() > MAX_ITEMS) {
            // 触到上限：裁掉最旧的行，所有位置都变了，只能整表刷新
            trimFromHead();
            notifyDataSetChanged();
            return true;
        }
        notifyItemRangeInserted(start, added);
        return true;
    }

    /**
     * 反向翻页：把更早的行插到列表头部（before 游标）
     *
     * 触到上限时从**尾部**裁（append 是从头部裁）：向上翻页时头部刚插进来的
     * 正是用户正在看的内容，从头部裁等于什么都没翻到。
     *
     * @return 是否有内容插入
     */
    public boolean prependData(List<String> data) {
        if (data == null || data.isEmpty()) {
            return false;
        }
        int added = data.size();
        items.addAll(0, data);

        if (items.size() > MAX_ITEMS) {
            trimFromTail();
            notifyDataSetChanged();
            return true;
        }
        notifyItemRangeInserted(0, added);
        return true;
    }

    /** 拼接全部日志行（用于复制） */
    public String getAllText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    /** 超出上限时从头裁掉最旧的行 */
    private void trimFromHead() {
        int overflow = items.size() - MAX_ITEMS;
        if (overflow > 0) {
            items.subList(0, overflow).clear();
        }
    }

    /** 超出上限时从尾裁掉最新的行（正向轮询的相反方向） */
    private void trimFromTail() {
        int overflow = items.size() - MAX_ITEMS;
        if (overflow > 0) {
            items.subList(items.size() - overflow, items.size()).clear();
        }
    }

    /**
     * 全量逐行比较，避免无谓的整表刷新。
     *
     * 不能只比首尾行与数量：切换级别过滤器后行数可能恰好相同、首尾也可能
     * 撞上同一条，中间的差异会被漏掉，列表就会停留在旧过滤结果上。
     * 逐行比较是 O(n) 的字符串 equals，n 上限 {@link #MAX_ITEMS}，可接受。
     */
    private boolean sameContent(List<String> data) {
        int n = data == null ? 0 : data.size();
        if (n != items.size()) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (!items.get(i).equals(data.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** 根据行内级别字段着色 */
    private static int levelColor(String line) {
        if (line == null) {
            return COLOR_DEFAULT;
        }
        Matcher m = LEVEL_PATTERN.matcher(line);
        if (m.find()) {
            String level = m.group(1);
            if ("Error".equals(level) || "Fatal".equals(level)) {
                return COLOR_ERROR;
            }
            if ("Warn".equals(level)) {
                return COLOR_WARN;
            }
            if ("Info".equals(level)) {
                return COLOR_INFO;
            }
            if ("Debug".equals(level) || "Trace".equals(level)) {
                return COLOR_DEBUG;
            }
        }
        return COLOR_DEFAULT;
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView tvLine;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            tvLine = itemView.findViewById(R.id.tv_server_log_line);
        }
    }
}

