package net.wsdjeg.nova;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.materialswitch.MaterialSwitch;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 账号列表适配器
 * 用于 AccountManagerActivity 显示账号列表
 *
 * 每一张账号卡片结构统一（当前账号与其它账号完全一致，不再单独排布）：
 *   左侧 4dp 色条：账号标签颜色（账号自定义颜色 > 全局设置，见 AccountManager#getAccountColor）
 *   第一行：账号名称 + 徽标组（当前账号 / 连接状态）+ 启用开关
 *   第二行：服务器地址
 *   第三行：最后使用时间 + 右侧三个操作按钮（设为当前账号 / 编辑 / 删除）
 *
 * 启用 / 禁用（{@link #bindEnabled}）：
 * - 开关状态来自 {@link Account#isEnabled()}，切换时回调 listener 由 Activity 落盘
 * - 禁用账号：连接探测不再发起（不请求离线服务器），状态徽标改显示「已禁用」，
 *   星标按钮禁用（禁用账号不能当当前账号），卡片内容整体变淡
 *
 * 连接状态由 Activity 通过 ServerApi#testConnection 主动探测，本适配器只负责
 * 保存每个账号的状态（按账号 id 索引）并渲染对应的徽标配色。
 */
public class AccountAdapter extends RecyclerView.Adapter<AccountAdapter.ViewHolder> {

    /** 连接状态：尚未探测（徽标隐藏） */
    public static final int STATUS_UNKNOWN = 0;
    /** 连接状态：探测在途 */
    public static final int STATUS_CHECKING = 1;
    /** 连接状态：已连接 */
    public static final int STATUS_CONNECTED = 2;
    /** 连接状态：连接异常 */
    public static final int STATUS_ERROR = 3;

    private Context context;
    private List<Account> accounts;
    private OnAccountClickListener listener;
    private SettingsManager settingsManager;
    /** 账号 id -> 连接状态（STATUS_*） */
    private final Map<String, Integer> connectionStatus = new HashMap<>();
    /** 正在绑定开关状态：避免 setChecked 触发监听器回调 */
    private boolean bindingSwitch;

    public interface OnAccountClickListener {
        void onAccountClick(Account account);
        void onAccountLongClick(Account account);
        /** 点击星标按钮：设为当前账号 */
        void onDefaultClick(Account account);
        void onEditClick(Account account);
        void onDeleteClick(Account account);
        /** 切换启用开关：enabled 为目标状态 */
        void onEnabledChanged(Account account, boolean enabled);
    }

    public AccountAdapter(Context context) {
        this.context = context;
        this.accounts = new ArrayList<>();
    }

    public void setAccounts(List<Account> accounts) {
        if (accounts == null) {
            this.accounts = new ArrayList<>();
        } else {
            this.accounts = accounts;
        }
        notifyDataSetChanged();
    }

    public void setOnAccountClickListener(OnAccountClickListener listener) {
        this.listener = listener;
    }

    /** 读取某账号的连接状态（STATUS_UNKNOWN 表示尚未探测） */
    public int getConnectionStatus(String accountId) {
        Integer status = connectionStatus.get(accountId);
        return status == null ? STATUS_UNKNOWN : status;
    }

    /**
     * 更新某账号的连接状态并局部刷新
     * 账号列表里找不到该 id 时只记录状态，不刷新
     */
    public void setConnectionStatus(String accountId, int status) {
        if (accountId == null) {
            return;
        }
        connectionStatus.put(accountId, status);
        for (int i = 0; i < accounts.size(); i++) {
            Account account = accounts.get(i);
            if (account != null && accountId.equals(account.getId())) {
                notifyItemChanged(i);
                break;
            }
        }
    }

    /** 该账号的连接状态是否尚未探测 */
    public boolean isStatusUnknown(String accountId) {
        return getConnectionStatus(accountId) == STATUS_UNKNOWN;
    }

    /** 清掉某账号的连接状态（禁用后不再探测，也不该留着旧结果） */
    public void clearConnectionStatus(String accountId) {
        if (accountId != null) {
            connectionStatus.remove(accountId);
        }
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_account, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        if (accounts == null || position < 0 || position >= accounts.size()) {
            return;
        }

        Account account = accounts.get(position);
        if (account == null) {
            return;
        }

        boolean enabled = account.isEnabled();

        // 显示名称和URL（安全获取，避免 null）
        String displayName = account.getDisplayName();
        holder.textName.setText(displayName != null ? displayName : "");

        String url = account.getUrl();
        holder.textUrl.setText(url != null ? url : "");

        // 左侧色条：账号标签颜色（与会话列表 / 回收站的账号标签取色逻辑一致）
        bindColorBar(holder.colorBar, account);

        // 第一行徽标：当前账号
        boolean isCurrent = account.isDefault();
        if (isCurrent) {
            holder.badgeCurrent.setVisibility(View.VISIBLE);
            holder.badgeCurrent.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.ai_status_checking_bg)));
            holder.badgeCurrent.setTextColor(
                    ContextCompat.getColor(context, R.color.ai_status_checking_text));
        } else {
            holder.badgeCurrent.setVisibility(View.GONE);
        }

        // 第一行徽标：连接状态（禁用时改显示「已禁用」）
        boolean statusVisible = bindStatusBadge(holder.badgeStatus, account, enabled);

        // 徽标组容器：任一徽标可见才显示，否则整组 GONE，让名称铺满
        holder.badges.setVisibility(
                (isCurrent || statusVisible) ? View.VISIBLE : View.GONE);

        // 启用开关
        bindEnabled(holder.enabledSwitch, account, enabled);

        // 第三行：最后使用时间（所有账号都显示）
        holder.textLastUsed.setText(formatLastUsed(account.getLastUsedAt()));

        // 右侧按钮：设为当前账号（已是当前账号或账号已禁用时不可用）
        if (isCurrent) {
            holder.btnDefault.setImageResource(R.drawable.ic_account_star);
            holder.btnDefault.setImageTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.primary)));
            holder.btnDefault.setEnabled(false);
            holder.btnDefault.setAlpha(0.5f);
        } else {
            holder.btnDefault.setImageResource(R.drawable.ic_account_star_border);
            holder.btnDefault.setImageTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.text_secondary)));
            holder.btnDefault.setEnabled(enabled);
            holder.btnDefault.setAlpha(enabled ? 1f : 0.3f);
        }

        // 禁用态：整块内容变淡（色条 / 徽标 / 开关保持不变，它们本身就在表达
        // 状态：色条是账号标识，徽标写着「已禁用」，开关是用户要点的那个控件）
        float contentAlpha = enabled ? 1f : 0.45f;
        holder.textName.setAlpha(contentAlpha);
        holder.textUrl.setAlpha(contentAlpha);
        holder.textLastUsed.setAlpha(contentAlpha);
        holder.btnEdit.setAlpha(contentAlpha);
        holder.btnDelete.setAlpha(contentAlpha);

        // 点击事件
        holder.itemView.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (listener != null && pos >= 0 && pos < accounts.size()) {
                listener.onAccountClick(accounts.get(pos));
            }
        });

        // 长按事件
        holder.itemView.setOnLongClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (listener != null && pos >= 0 && pos < accounts.size()) {
                listener.onAccountLongClick(accounts.get(pos));
                return true;
            }
            return false;
        });

        // 设为当前账号按钮
        holder.btnDefault.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (listener != null && pos >= 0 && pos < accounts.size()) {
                listener.onDefaultClick(accounts.get(pos));
            }
        });

        // 编辑按钮
        holder.btnEdit.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (listener != null && pos >= 0 && pos < accounts.size()) {
                listener.onEditClick(accounts.get(pos));
            }
        });

        // 删除按钮
        holder.btnDelete.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (listener != null && pos >= 0 && pos < accounts.size()) {
                listener.onDeleteClick(accounts.get(pos));
            }
        });
    }

    /**
     * 启用开关的绑定与回调
     *
     * 绑定期间的 setChecked 会触发 OnCheckedChangeListener，用 bindingSwitch
     * 挡住：否则滚动的每一次重绑都会回调一次「切换启用」，把状态改回去。
     */
    private void bindEnabled(MaterialSwitch switchView, Account account, boolean enabled) {
        bindingSwitch = true;
        switchView.setChecked(enabled);
        bindingSwitch = false;
        switchView.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindingSwitch) {
                return;
            }
            if (listener != null) {
                listener.onEnabledChanged(account, isChecked);
            }
        });
    }

    /**
     * 最后使用时间：1 分钟内 / 小时内 / 24 小时内用相对时间，更早用日期
     */
    private String formatLastUsed(long lastUsed) {
        if (lastUsed <= 0) {
            return "";
        }
        long now = System.currentTimeMillis();
        long diff = now - lastUsed;

        if (diff < 60000) {
            return context.getString(R.string.just_used);
        }
        if (diff < 3600000) {
            return context.getString(R.string.minutes_ago, (int) (diff / 60000));
        }
        if (diff < 86400000) {
            return context.getString(R.string.hours_ago, (int) (diff / 3600000));
        }
        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd", Locale.getDefault());
        return context.getString(R.string.last_used, sdf.format(new Date(lastUsed)));
    }

    /**
     * 连接状态徽标：文案与配色由状态决定
     *
     * 禁用账号不显示连接状态（禁用后不再探测，旧结果也已被清掉），
     * 改为显示「已禁用」徽标，让卡片一眼能看出为什么没有连接状态。
     *
     * @return 徽标是否可见
     */
    private boolean bindStatusBadge(TextView badge, Account account, boolean enabled) {
        if (!enabled) {
            badge.setText(context.getString(R.string.account_disabled_badge));
            badge.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.ai_status_disconnected_bg)));
            badge.setTextColor(ContextCompat.getColor(
                    context, R.color.ai_status_disconnected_text));
            badge.setVisibility(View.VISIBLE);
            return true;
        }

        int status = getConnectionStatus(account.getId());
        int textRes;
        int bgColorRes;
        int textColorRes;

        switch (status) {
            case STATUS_CHECKING:
                textRes = R.string.ai_status_checking;
                bgColorRes = R.color.ai_status_checking_bg;
                textColorRes = R.color.ai_status_checking_text;
                break;
            case STATUS_CONNECTED:
                textRes = R.string.ai_status_connected;
                bgColorRes = R.color.ai_status_connected_bg;
                textColorRes = R.color.ai_status_connected_text;
                break;
            case STATUS_ERROR:
                textRes = R.string.ai_status_error;
                bgColorRes = R.color.ai_status_error_bg;
                textColorRes = R.color.ai_status_error_text;
                break;
            default:
                badge.setVisibility(View.GONE);
                return false;
        }

        badge.setText(context.getString(textRes));
        badge.setBackgroundTintList(ColorStateList.valueOf(
                ContextCompat.getColor(context, bgColorRes)));
        badge.setTextColor(ContextCompat.getColor(context, textColorRes));
        badge.setVisibility(View.VISIBLE);
        return true;
    }

    /**
     * 左侧色条：设置账号标签颜色
     * 优先级：账号自定义颜色 > 全局设置（与 SessionAdapter / TrashAdapter 一致）
     */
    private void bindColorBar(View colorBar, Account account) {
        if (settingsManager == null) {
            settingsManager = new SettingsManager(colorBar.getContext());
        }
        int color;
        try {
            color = Color.parseColor(
                    AccountManager.getAccountColor(account, settingsManager));
        } catch (Exception e) {
            color = ContextCompat.getColor(context, R.color.primary);
        }
        colorBar.setBackgroundColor(color);
    }

    @Override
    public int getItemCount() {
        return accounts == null ? 0 : accounts.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        View colorBar;
        View badges;
        TextView textName;
        TextView textUrl;
        TextView textLastUsed;
        TextView badgeCurrent;
        TextView badgeStatus;
        MaterialSwitch enabledSwitch;
        ImageButton btnDefault;
        ImageButton btnEdit;
        ImageButton btnDelete;

        ViewHolder(View itemView) {
            super(itemView);
            colorBar = itemView.findViewById(R.id.account_color_bar);
            badges = itemView.findViewById(R.id.account_badges);
            textName = itemView.findViewById(R.id.account_name);
            textUrl = itemView.findViewById(R.id.account_url);
            textLastUsed = itemView.findViewById(R.id.account_last_used);
            badgeCurrent = itemView.findViewById(R.id.account_badge_current);
            badgeStatus = itemView.findViewById(R.id.account_badge_status);
            enabledSwitch = itemView.findViewById(R.id.account_enabled_switch);
            btnDefault = itemView.findViewById(R.id.account_default_button);
            btnEdit = itemView.findViewById(R.id.account_edit_button);
            btnDelete = itemView.findViewById(R.id.account_delete_button);
        }
    }
}

