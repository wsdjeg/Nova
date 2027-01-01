package net.wsdjeg.nova.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.wsdjeg.nova.Account;
import net.wsdjeg.nova.ServerAddress;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 账号存储（纯 Java，基于 {@link KeyValueStore}）
 *
 * 原本是 :app 的 AccountManager，逻辑与 Android 无关，只依赖
 * SharedPreferences 的键值读写，因此搬到 core；Android 端的 AccountManager
 * 继承它，只保留 Context / 单例 / 会话清理钩子。
 *
 * 默认账号规则（与旧实现一致）：
 * 1. 无账号时添加：第一个账号自动设为默认，后续添加为非默认
 * 2. 无账号时导入：检查导入数据是否有 isDefault，有则使用，无则第一个为默认
 * 3. 有账号时导入：导入的全部为非默认（保持现有默认账号）
 * 4. 删除默认账号：自动将第一个剩余账号设为默认
 *
 * 启用 / 禁用规则（{@link Account#isEnabled()}）：
 * 1. 禁用只是「不参与会话列表聚合、不被自动刷新请求」，本地会话不删
 * 2. 禁用默认账号：默认身份交给第一个仍启用的账号（不能悬空，否则各页
 *    取不到 ApiClient）
 * 3. 至少保留一个启用账号：最后一个启用账号不允许禁用（{@link #setAccountEnabled}
 *    返回 false，由界面提示）
 * 4. 存储里缺 enabled 字段的老数据一律按启用处理
 *
 * 数据格式（JSON 字段名、colorIndex / enabled 语义）保持向前兼容，
 * 老用户升级不丢配置。
 */
public class AccountStore {

    private static final String KEY_ACCOUNTS = "accounts";
    private static final String KEY_CURRENT_ACCOUNT_ID = "current_account_id";
    private static final String KEY_COLOR_INDEX_MIGRATED = "color_index_migrated_v1";

    private final KeyValueStore store;
    private List<Account> accounts;
    private Account currentAccount;

    public AccountStore(KeyValueStore store) {
        this.store = store;
        loadAccounts();
    }

    /**
     * 账号被删除之后的清理钩子
     *
     * :app 的 AccountManager 覆盖它来删除该账号的本地会话（旧实现里是直接
     * new SessionManager(appContext).deleteAccountSessions(accountId)）——
     * core 不能引用各端的 SessionManager，所以留成钩子。
     */
    protected void onAccountDeleted(String accountId) {
    }

    /**
     * 从存储加载账号列表
     */
    private void loadAccounts() {
        accounts = new ArrayList<>();
        String accountsJson = store.getString(KEY_ACCOUNTS, "[]");

        boolean parseOk = true;
        try {
            JSONArray jsonArray = new JSONArray(accountsJson);
            for (int i = 0; i < jsonArray.length(); i++) {
                JSONObject json = jsonArray.getJSONObject(i);
                Account account = new Account();
                account.setId(json.getString("id"));
                account.setName(json.optString("name", ""));

                // 兼容旧数据：优先读取 host/port，如果没有则读取 url
                if (json.has("host")) {
                    account.setHost(json.getString("host"));
                    account.setPort(json.optInt("port", 8080));
                    account.setScheme(json.optString("scheme", ""));
                    // 老版本把用户输入的 scheme 原样存进了 host，拼出来就是
                    // https://https://host：这里剥掉并落回 scheme / 端口
                    repairLegacyAddress(account);
                } else {
                    // 更早的数据只有一个 url 字段：解析出 host / port / scheme
                    account.setUrl(json.optString("url", ""));
                    String savedScheme = json.optString("scheme", "");
                    // 只有真的写了协议才覆盖 —— 空串会把 url 里解析出的协议抹掉
                    if (!savedScheme.isEmpty()) {
                        account.setScheme(savedScheme);
                    }
                }

                account.setApiKey(json.optString("apiKey", ""));
                account.setActive(json.optBoolean("isDefault", false));
                account.setCreatedAt(json.optLong("createdAt", System.currentTimeMillis()));
                account.setLastUsedAt(json.optLong("lastUsedAt", System.currentTimeMillis()));
                account.setColorIndex(json.optInt("colorIndex", -1));  // 默认使用全局设置
                // 缺 enabled 字段的老数据按「启用」处理（optBoolean 的默认值给 true）
                account.setEnabled(json.optBoolean("enabled", true));
                accounts.add(account);
            }
        } catch (JSONException e) {
            parseOk = false;
            e.printStackTrace();
        }

        // 加载当前默认账号
        String currentId = store.getString(KEY_CURRENT_ACCOUNT_ID, null);
        if (currentId != null) {
            currentAccount = getAccountById(currentId);
        }

        // 如果没有默认账号但有账号列表，优先把第一个**启用**账号设为默认
        // （默认账号不能是禁用状态；全都禁用时退回第一个，至少不悬空）
        if (currentAccount == null && !accounts.isEmpty()) {
            Account pick = firstEnabledAccount();
            currentAccount = pick != null ? pick : accounts.get(0);
            currentAccount.setActive(true);
            saveAccounts();
        } else if (currentAccount != null && !currentAccount.isEnabled()) {
            // 存储里的当前账号被标成禁用了（旧数据 / 手工改过 JSON）：
            // 默认账号必须是启用状态，换到第一个仍启用的账号上。
            Account next = firstEnabledAccount();
            if (next != null) {
                for (Account account : accounts) {
                    account.setActive(false);
                }
                currentAccount = next;
                currentAccount.setActive(true);
                saveAccounts();
            }
        }

        // 一次性迁移：旧版账号颜色索引（1-8）归一化为当前调色板索引（0-4）
        // 放在默认账号逻辑之后，避免迁移时的回写丢失 current_account_id
        if (parseOk) {
            migrateLegacyColorIndex();
        }
    }

    /**
     * 一次性迁移旧版账号颜色索引
     *
     * 旧版账号编辑页将自定义颜色存为 1-8（对应旧 8 色调色板），而渲染端按
     * ACCOUNT_TAG_COLORS 下标取色（索引错位，且 8 会被视为未设置颜色）。
     * 新版统一存储 -1（跟随全局）或 0..length-1（length 为当前调色板颜色数），
     * 此处将旧数据 1..length 平移为 0..length-1，使颜色与用户当初选中的
     * 选项一致；指向已移除颜色的旧值（超出当前调色板范围）重置为 -1。
     */
    private void migrateLegacyColorIndex() {
        if (store.getBoolean(KEY_COLOR_INDEX_MIGRATED, false)) {
            return;
        }
        boolean changed = false;
        for (Account account : accounts) {
            int legacy = account.getColorIndex();
            if (legacy >= 1 && legacy <= SettingsStore.ACCOUNT_TAG_COLORS.length) {
                account.setColorIndex(legacy - 1);
                changed = true;
            } else if (legacy > SettingsStore.ACCOUNT_TAG_COLORS.length) {
                // 异常值（不可能来自旧版取色器），重置为跟随全局
                account.setColorIndex(SettingsStore.AUTO_COLOR_INDEX);
                changed = true;
            }
        }
        if (changed) {
            saveAccounts();
        }
        store.putBoolean(KEY_COLOR_INDEX_MIGRATED, true);
    }

    /**
     * 修复旧数据里「host 带着 scheme / 端口」的地址
     *
     * 老版本保存时把用户在地址栏里写的内容原样存进了 host 字段：
     * - {@code https://chat.example.com} -> 拼 URL 又补一次协议，得到
     *   {@code https://https://host}，一直连不上；
     * - {@code chat.example.com:8443} -> 拼 URL 得到一个多了一段端口的地址
     *   （{@code http://chat.example.com:8443:8080}）。
     *
     * 加载时一次性剥干净并落回 scheme / port 字段 —— 用户不必重新编辑账号。
     * 对干净的 host 是幂等的（不改变任何值），所以无条件调用即可。
     */
    private void repairLegacyAddress(Account account) {
        ServerAddress address = ServerAddress.repairSaved(
                account.getHost(), account.getPort(), account.getScheme());
        account.setHost(address.getHost());
        account.setPort(address.getPort());
        account.setScheme(address.getScheme());
    }

    /**
     * 保存账号列表
     */
    private void saveAccounts() {
        try {
            JSONArray jsonArray = new JSONArray();
            for (Account account : accounts) {
                JSONObject json = new JSONObject();
                json.put("id", account.getId());
                json.put("name", account.getName());
                json.put("host", account.getHost());
                json.put("port", account.getPort());
                // 显式协议只在用户真的写过时落盘（空串 = 按端口反推）
                json.put("scheme", account.getScheme() != null ? account.getScheme() : "");
                json.put("url", account.getUrl());  // 兼容旧版本
                json.put("apiKey", account.getApiKey() != null ? account.getApiKey() : "");
                json.put("isDefault", account.isActive());
                json.put("createdAt", account.getCreatedAt());
                json.put("lastUsedAt", account.getLastUsedAt());
                json.put("colorIndex", account.getColorIndex());
                json.put("enabled", account.isEnabled());
                jsonArray.put(json);
            }
            store.putString(KEY_ACCOUNTS, jsonArray.toString());
            store.putString(KEY_CURRENT_ACCOUNT_ID,
                    currentAccount != null ? currentAccount.getId() : "");
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    /**
     * 获取所有账号
     */
    public List<Account> getAccounts() {
        return new ArrayList<>(accounts);
    }

    /**
     * 获取当前默认账号
     */
    public Account getCurrentAccount() {
        return currentAccount;
    }

    /**
     * 获取当前默认账号（兼容性别名）
     */
    public Account getDefaultAccount() {
        return getCurrentAccount();
    }

    /**
     * 获取当前激活的账号（兼容旧名称）
     */
    public Account getActiveAccount() {
        return getCurrentAccount();
    }

    /**
     * 根据 ID 获取账号
     */
    public Account getAccountById(String id) {
        for (Account account : accounts) {
            if (account.getId().equals(id)) {
                return account;
            }
        }
        return null;
    }

    /**
     * 根据 ID 获取账号（兼容性别名）
     */
    public Account getAccount(String id) {
        return getAccountById(id);
    }

    /**
     * 添加账号
     * 规则：第一个账号自动设为默认，后续添加为非默认
     */
    public void addAccount(Account account) {
        // 如果是第一个账号，自动设为默认
        if (accounts.isEmpty()) {
            account.setActive(true);
            currentAccount = account;
        } else {
            // 已有账号时，新添加的账号为非默认
            account.setActive(false);
        }
        accounts.add(account);
        saveAccounts();
    }

    /**
     * 更新账号
     */
    public void updateAccount(Account account) {
        for (int i = 0; i < accounts.size(); i++) {
            if (accounts.get(i).getId().equals(account.getId())) {
                accounts.set(i, account);
                if (account.isActive()) {
                    currentAccount = account;
                }
                break;
            }
        }
        saveAccounts();
    }

    /**
     * 删除账号
     * 规则：如果删除的是默认账号，自动将第一个剩余账号设为默认
     */
    public void deleteAccount(String accountId) {
        Account toDelete = null;
        for (Account account : accounts) {
            if (account.getId().equals(accountId)) {
                toDelete = account;
                break;
            }
        }

        if (toDelete != null) {
            accounts.remove(toDelete);

            // 如果删除的是当前默认账号，接手的必须是启用账号（默认账号不能是
            // 禁用状态）；全都被禁用时退回第一个剩余的，至少不悬空。
            if (toDelete == currentAccount && !accounts.isEmpty()) {
                Account next = firstEnabledAccount();
                setDefaultAccount((next != null ? next : accounts.get(0)).getId());
            } else if (accounts.isEmpty()) {
                currentAccount = null;
            }
            saveAccounts();

            // 删除该账号关联的所有本地会话（含草稿、初始化标记），
            // 避免会话列表残留无效会话
            onAccountDeleted(accountId);
        }
    }

    /**
     * 设置默认账号
     *
     * 禁用账号不能被设为默认：默认账号必须是启用状态，否则各页面拿它组
     * ApiClient 时又打向一台被用户明确停用的服务器。
     */
    public void setDefaultAccount(String accountId) {
        Account account = getAccountById(accountId);
        if (account != null && !account.isEnabled()) {
            return;
        }

        // 取消所有账号的默认状态
        for (Account item : accounts) {
            item.setActive(false);
        }

        // 设置指定账号为默认
        if (account != null) {
            account.setActive(true);
            account.updateLastUsed();
            currentAccount = account;
        }
        saveAccounts();
    }

    /**
     * 切换到指定账号（兼容旧方法名）
     */
    public void switchToAccount(String accountId) {
        setDefaultAccount(accountId);
    }

    /**
     * 启用 / 禁用账号
     *
     * 规则：
     * - 禁用当前默认账号：默认身份交给第一个仍启用的账号（默认账号不能是禁用的）
     * - 最后一个启用账号不允许禁用（返回 false），否则所有页面都取不到 ApiClient
     * - 禁用不做任何删除：本地会话 / 回收站 / 用量统计都保留，重新启用即恢复
     * - 启用一个账号不需要交接默认身份，只有它是唯一启用账号时才自动成为默认
     *   （由既有「当前默认账号缺失」逻辑覆盖）
     *
     * @return 是否应用了这次切换（false = 拒绝，参数或规则不允许）
     */
    public boolean setAccountEnabled(String accountId, boolean enabled) {
        Account account = getAccountById(accountId);
        if (account == null) {
            return false;
        }
        if (account.isEnabled() == enabled) {
            return true;
        }
        if (!enabled) {
            // 至少要留一个启用账号
            int enabledCount = 0;
            for (Account item : accounts) {
                if (item.isEnabled()) {
                    enabledCount++;
                }
            }
            if (enabledCount <= 1) {
                return false;
            }
        }
        account.setEnabled(enabled);

        if (!enabled && currentAccount != null && accountId.equals(currentAccount.getId())) {
            // 默认账号被禁用：把默认身份交给第一个仍启用的账号
            Account nextDefault = firstEnabledAccount();
            if (nextDefault != null) {
                for (Account item : accounts) {
                    item.setActive(false);
                }
                nextDefault.setActive(true);
                nextDefault.updateLastUsed();
                currentAccount = nextDefault;
            }
        } else if (enabled && currentAccount == null) {
            account.setActive(true);
            currentAccount = account;
        }

        saveAccounts();
        return true;
    }

    /**
     * 可用（启用）的账号列表
     *
     * 会话聚合与后台自动刷新只看这一份：禁用账号不会再被请求，
     * 也不会把会话混进列表。
     */
    public List<Account> getEnabledAccounts() {
        List<Account> enabled = new ArrayList<>();
        for (Account account : accounts) {
            if (account.isEnabled()) {
                enabled.add(account);
            }
        }
        return enabled;
    }

    /**
     * 第一个启用账号（默认账号的候选）
     *
     * 默认账号必须是启用状态，而「默认账号缺失 / 被禁用 / 被删除」三种情况都要
     * 重新挑一个接手者，所以把查找收在这里，不要在各处再写一遍同样的循环。
     *
     * @return 第一个启用账号；全部禁用时返回 null（调用方再退回 accounts.get(0)）
     */
    private Account firstEnabledAccount() {
        for (Account account : accounts) {
            if (account.isEnabled()) {
                return account;
            }
        }
        return null;
    }

    /**
     * 检查是否有账号
     */
    public boolean hasAccounts() {
        return !accounts.isEmpty();
    }

    /**
     * 获取账号数量
     */
    public int getAccountCount() {
        return accounts.size();
    }

    /**
     * 检查 Host 是否已存在
     */
    public boolean isHostExists(String host) {
        for (Account account : accounts) {
            if (account.getHost().equals(host)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 检查 URL 是否已存在（兼容旧方法）
     */
    public boolean isUrlExists(String url) {
        for (Account account : accounts) {
            if (account.getUrl().equals(url)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 检查名称是否已存在
     */
    public boolean isNameExists(String name) {
        for (Account account : accounts) {
            if (account.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 创建默认账号（首次使用）
     */
    public void createDefaultAccount(String name, String url) {
        if (accounts.isEmpty()) {
            Account account = new Account(name, url);
            account.setActive(true);
            accounts.add(account);
            currentAccount = account;
            saveAccounts();
        }
    }

    /**
     * 获取所有账号（别名方法）
     */
    public List<Account> getAllAccounts() {
        return getAccounts();
    }

    /**
     * 移除账号（别名方法）
     */
    public void removeAccount(String accountId) {
        deleteAccount(accountId);
    }

    /**
     * 切换账号（别名方法）
     */
    public void switchAccount(String accountId) {
        setDefaultAccount(accountId);
    }

    /**
     * 获取账号的颜色
     * 优先级：账号自己的颜色 > 全局设置
     * @param account 账号
     * @param settingsManager 设置管理器（core 的 SettingsStore 或各端子类）
     * @return 颜色字符串
     */
    public static String getAccountColor(Account account, SettingsStore settingsManager) {
        // 如果账号设置了自定义颜色，优先使用
        if (account.hasCustomColor()) {
            return SettingsStore.ACCOUNT_TAG_COLORS[account.getColorIndex()];
        }

        // 检查全局设置是否为自动模式
        if (settingsManager.isAutoColorMode()) {
            // 自动分配颜色
            return SettingsStore.getAutoAssignedColor(account.getId());
        }

        // 使用全局默认颜色
        return settingsManager.getAccountTagColor();
    }

    /**
     * 归一化导入数据中的颜色索引
     *
     * @param colorIndex 导入文件中的颜色索引
     * @param legacy     true 表示 version < 2 的旧导出格式（自定义颜色存为 1-8）
     * @return -1（跟随全局）或 0-4
     */
    private static int normalizeImportedColorIndex(int colorIndex, boolean legacy) {
        if (legacy && colorIndex >= 1 && colorIndex <= SettingsStore.ACCOUNT_TAG_COLORS.length) {
            return colorIndex - 1;
        }
        if (colorIndex >= 0 && colorIndex < SettingsStore.ACCOUNT_TAG_COLORS.length) {
            return colorIndex;
        }
        return SettingsStore.AUTO_COLOR_INDEX;
    }

    /**
     * 导出所有账号为 JSON 字符串
     * @return JSON 字符串
     */
    public String toJson() {
        try {
            JSONObject root = new JSONObject();
            // version 2：colorIndex 语义统一为 -1（跟随全局）或 0-4（固定颜色），
            // version 1 的旧导出文件中自定义颜色为 1-8，导入时会做归一化
            root.put("version", 2);
            root.put("exportTime", System.currentTimeMillis());
            root.put("appName", "Nova");

            JSONArray accountsArray = new JSONArray();
            for (Account account : accounts) {
                JSONObject json = new JSONObject();
                json.put("id", account.getId());
                json.put("name", account.getName());
                json.put("host", account.getHost());
                json.put("port", account.getPort());
                json.put("scheme", account.getScheme() != null ? account.getScheme() : "");
                json.put("apiKey", account.getApiKey() != null ? account.getApiKey() : "");
                json.put("isDefault", account.isActive());
                json.put("createdAt", account.getCreatedAt());
                json.put("lastUsedAt", account.getLastUsedAt());
                json.put("colorIndex", account.getColorIndex());
                json.put("enabled", account.isEnabled());
                accountsArray.put(json);
            }
            root.put("accounts", accountsArray);

            return root.toString(2);  // 格式化输出
        } catch (JSONException e) {
            e.printStackTrace();
            return null;
        }
    }

    /**
     * 从 JSON 字符串导入账号（追加模式）
     * 规则：
     * - 无账号时导入：检查导入数据是否有 isDefault，有则使用，无则第一个为默认
     * - 有账号时导入：导入的全部为非默认（保持现有默认账号）
     *
     * @param jsonString JSON 字符串
     * @return 导入的账号数量
     * @throws JSONException 解析错误时抛出
     */
    public int importFromJson(String jsonString) throws JSONException {
        JSONObject root = new JSONObject(jsonString);

        // 检查版本（version < 2 的导出文件中 colorIndex 为旧语义 1-8）
        int version = root.optInt("version", 1);
        boolean legacyColorIndex = version < 2;

        JSONArray accountsArray = root.getJSONArray("accounts");
        Account firstImportedAccount = null;
        Account markedDefaultAccount = null;  // 导入数据中标记为默认的账号
        int importedCount = 0;

        // 是否已有账号（决定默认账号逻辑）
        boolean hadExistingAccounts = !accounts.isEmpty();

        for (int i = 0; i < accountsArray.length(); i++) {
            JSONObject json = accountsArray.getJSONObject(i);

            // 检查是否已存在相同 host 的账号
            // 先剥掉旧导出文件里带的 scheme，否则 https://host 与已存在的
            // host 判不出重复，同一台服务器会被导进来两次
            String host = ServerAddress.normalizeHost(json.optString("host", ""));
            if (!host.isEmpty() && isHostExists(host)) {
                // 跳过已存在的账号
                continue;
            }

            Account account = new Account();
            // 生成新的 ID，避免 ID 冲突
            account.setId(UUID.randomUUID().toString());
            account.setName(json.optString("name", ""));
            account.setHost(host);
            account.setPort(json.optInt("port", 8080));
            account.setScheme(json.optString("scheme", ""));
            // 旧导出文件里 host 可能带着 scheme（https://https://host 的成因）
            repairLegacyAddress(account);
            account.setApiKey(json.optString("apiKey", ""));
            account.setCreatedAt(json.optLong("createdAt", System.currentTimeMillis()));
            account.setLastUsedAt(json.optLong("lastUsedAt", System.currentTimeMillis()));
            account.setColorIndex(
                    normalizeImportedColorIndex(json.optInt("colorIndex", -1), legacyColorIndex));
            // 缺字段的旧导出文件按启用处理
            account.setEnabled(json.optBoolean("enabled", true));

            // 默认账号逻辑：
            // - 有账号时：导入的全部为非默认
            // - 无账号时：检查导入数据的 isDefault 标记
            if (hadExistingAccounts) {
                account.setActive(false);
            } else {
                // 无账号时，检查导入数据是否有 isDefault 标记
                boolean isMarkedDefault = json.optBoolean("isDefault", false);
                if (isMarkedDefault && markedDefaultAccount == null) {
                    // 第一个标记为默认的账号设为默认
                    account.setActive(true);
                    markedDefaultAccount = account;
                } else {
                    account.setActive(false);
                }
            }

            accounts.add(account);

            // 记录第一个成功导入的账号（用于无默认账号时的后备）
            if (firstImportedAccount == null) {
                firstImportedAccount = account;
            }

            importedCount++;
        }

        // 如果导入成功且当前没有默认账号，设置默认账号
        if (importedCount > 0 && currentAccount == null) {
            if (markedDefaultAccount != null) {
                // 使用导入数据中标记为默认的账号
                currentAccount = markedDefaultAccount;
            } else if (firstImportedAccount != null) {
                // 后备：使用第一个导入的账号
                firstImportedAccount.setActive(true);
                currentAccount = firstImportedAccount;
            }
        }

        if (importedCount > 0) {
            saveAccounts();
        }

        return importedCount;
    }

    /**
     * 清空所有账号并从 JSON 导入（覆盖模式）
     * 规则：检查导入数据是否有 isDefault，有则使用，无则第一个为默认
     *
     * @param jsonString JSON 字符串
     * @return 导入的账号数量
     * @throws JSONException 解析错误时抛出
     */
    public int importFromJsonOverride(String jsonString) throws JSONException {
        JSONObject root = new JSONObject(jsonString);

        // 检查版本（version < 2 的导出文件中 colorIndex 为旧语义 1-8）
        int version = root.optInt("version", 1);
        boolean legacyColorIndex = version < 2;

        JSONArray accountsArray = root.getJSONArray("accounts");
        Account markedDefaultAccount = null;  // 导入数据中标记为默认的账号
        Account firstImportedAccount = null;
        int importedCount = 0;

        // 清空现有账号
        accounts.clear();
        currentAccount = null;

        for (int i = 0; i < accountsArray.length(); i++) {
            JSONObject json = accountsArray.getJSONObject(i);

            Account account = new Account();
            account.setId(UUID.randomUUID().toString());  // 生成新 ID
            account.setName(json.optString("name", ""));
            account.setHost(json.optString("host", ""));
            account.setPort(json.optInt("port", 8080));
            account.setScheme(json.optString("scheme", ""));
            // 旧导出文件里 host 可能带着 scheme（https://https://host 的成因）
            repairLegacyAddress(account);
            account.setApiKey(json.optString("apiKey", ""));
            account.setCreatedAt(json.optLong("createdAt", System.currentTimeMillis()));
            account.setLastUsedAt(json.optLong("lastUsedAt", System.currentTimeMillis()));
            account.setColorIndex(
                    normalizeImportedColorIndex(json.optInt("colorIndex", -1), legacyColorIndex));
            // 缺字段的旧导出文件按启用处理
            account.setEnabled(json.optBoolean("enabled", true));

            // 检查导入数据是否有 isDefault 标记
            boolean isMarkedDefault = json.optBoolean("isDefault", false);
            if (isMarkedDefault && markedDefaultAccount == null) {
                // 第一个标记为默认的账号设为默认
                account.setActive(true);
                markedDefaultAccount = account;
            } else {
                account.setActive(false);
            }

            // 记录第一个导入的账号（后备）
            if (firstImportedAccount == null) {
                firstImportedAccount = account;
            }

            accounts.add(account);
            importedCount++;
        }

        // 设置默认账号
        if (importedCount > 0) {
            if (markedDefaultAccount != null) {
                currentAccount = markedDefaultAccount;
            } else if (firstImportedAccount != null) {
                // 没有标记为默认的账号，使用第一个
                firstImportedAccount.setActive(true);
                currentAccount = firstImportedAccount;
            }
        }

        saveAccounts();

        return importedCount;
    }
}

