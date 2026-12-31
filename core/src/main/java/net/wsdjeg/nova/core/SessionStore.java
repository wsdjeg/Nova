package net.wsdjeg.nova.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.wsdjeg.nova.Account;
import net.wsdjeg.nova.Session;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 会话管理器（纯 Java，基于 {@link KeyValueStore}）
 *
 * 原本是 :app 的 SessionManager，逻辑与 Android 无关，只依赖 SharedPreferences
 * 的键值读写与「当前账号是谁」这一问，因此搬到 core；Android 端的
 * SessionManager 继承它，只保留 Context 接线。
 *
 * 存储的 JSON 字段名、默认值、排序规则全部保持原样，老用户升级后数据不变。
 *
 * 注意各端口径一致的两处：
 * - loadSessions(accountId) 在 accountId 为空时回落到「当前默认账号」；
 *   没有账号时返回空列表而不是抛异常
 * - 删除会话 / 删除账号会话 / 清理孤儿会话时，同时清掉该会话的初始化标记与草稿
 *
 * 性能约定（会话列表每 5 秒刷新一次，读路径不能做 O(N²) 的 JSON 操作）：
 * - 解析结果按「存储里的原始字符串」做内存缓存，字符串没变就不重复解析
 * - 缓存里存的是「母版」，对外返回的是逐条复制出的副本，调用方可以随手修改
 * - 服务器列表同步走 {@link #syncSessionsFromServer}：读一次 → 内存改 N 条 → 写一次
 */
public class SessionStore {

    private static final String KEY_SESSIONS = "sessions";
    private static final String KEY_CURRENT_SESSION = "current_session";
    private static final String KEY_INITIALIZED_SESSIONS = "initialized_sessions";
    private static final String KEY_READ_MESSAGE_COUNTS = "read_message_counts";
    private static final String KEY_DRAFTS = "drafts";

    private final KeyValueStore store;
    private final AccountStore accountStore;

    /**
     * 解析结果的内存缓存，key 是「存储里那份原始字符串」。
     *
     * loadSessions / getSession / loadAllSessions 一次点击会被调用好几次，每次
     * 都重新解析整份 sessions JSON（每个会话 21 个字段）是点击卡顿的主要来源。
     * KeyValueStore#getString 本身只是一次内存映射查找，所以只要原始字符串没变
     * 就直接复用上次的解析结果。
     *
     * 缓存的是一份「母版」：对外返回的永远是逐条复制出的副本。调用方历来可以
     * 随手修改拿到的 Session（改完才 updateSession），共享母版会把这种未落盘的
     * 修改带进下一次读取，也会让 loadAllSessions() 的排序改掉 loadSessions()
     * 的顺序。
     */
    private String cachedSessionsJson;
    private String cachedDraftsJson;
    private List<Session> cachedSessions;

    public SessionStore(KeyValueStore store, AccountStore accountStore) {
        this.store = store;
        this.accountStore = accountStore;
    }

    /**
     * 保存会话列表
     */
    public void saveSessions(List<Session> sessions) {
        JSONArray jsonArray = new JSONArray();
        for (Session session : sessions) {
            JSONObject json = new JSONObject();
            try {
                json.put("sessionId", session.getSessionId());
                json.put("accountId", session.getAccountId());
                json.put("title", session.getRawTitle());
                json.put("firstMessage", session.getFirstMessage());
                json.put("lastMessage", session.getLastMessage());
                json.put("lastMessageTime", session.getLastMessageTime());
                json.put("messageCount", session.getMessageCount());
                json.put("unreadCount", session.getUnreadCount());
                json.put("provider", session.getProvider());
                json.put("model", session.getModel());
                json.put("reasoning_effort", session.getReasoningEffort());
                json.put("asr_engine", session.getAsrEngine());
                json.put("cwd", session.getCwd());
                json.put("in_progress", session.isInProgress());
                json.put("firstMessageIndex", session.getFirstMessageIndex());
                json.put("pinned", session.isPinned());
                json.put("clearedAt", session.getClearedAt());
                json.put("usageTotalTokens", session.getUsageTotalTokens());
                json.put("usagePromptTokens", session.getUsagePromptTokens());
                json.put("usageCompletionTokens", session.getUsageCompletionTokens());
                json.put("usageCachedTokens", session.getUsageCachedTokens());
                jsonArray.put(json);
            } catch (JSONException e) {
                e.printStackTrace();
            }
        }
        store.putString(KEY_SESSIONS, jsonArray.toString());
    }

    /**
     * 加载会话列表，按 sessionId 排序
     */
    public List<Session> loadSessions() {
        List<Session> master = masterSessions();
        List<Session> sessions = new ArrayList<>(master.size());
        for (Session session : master) {
            sessions.add(copyOf(session));
        }
        return sessions;
    }

    /**
     * 取「母版」会话列表（缓存命中时零解析，返回的对象只读，不要改也不要排序）
     */
    private synchronized List<Session> masterSessions() {
        String raw = store.getString(KEY_SESSIONS, "");
        String draftsRaw = store.getString(KEY_DRAFTS, "");
        if (raw == null) {
            raw = "";
        }
        if (draftsRaw == null) {
            draftsRaw = "";
        }
        if (cachedSessions != null
                && raw.equals(cachedSessionsJson)
                && draftsRaw.equals(cachedDraftsJson)) {
            return cachedSessions;
        }
        List<Session> parsed = parseSessions(raw, draftsRaw);
        cachedSessions = parsed;
        cachedSessionsJson = raw;
        cachedDraftsJson = draftsRaw;
        return parsed;
    }

    /**
     * 解析 sessions JSON（草稿映射只解析一次：放在循环里等于每个会话都重新解析
     * 一整份草稿 JSON，会话越多越慢）
     */
    private static List<Session> parseSessions(String jsonStr, String draftsJson) {
        List<Session> sessions = new ArrayList<>();
        if (jsonStr == null || jsonStr.isEmpty()) {
            return sessions;
        }
        try {
            JSONArray jsonArray = new JSONArray(jsonStr);
            Map<String, String> drafts = parseDrafts(draftsJson);
            for (int i = 0; i < jsonArray.length(); i++) {
                JSONObject json = jsonArray.getJSONObject(i);
                Session session = new Session(
                    json.getString("sessionId"),
                    json.optString("firstMessage", ""),
                    json.optString("lastMessage", ""),
                    json.optLong("lastMessageTime", System.currentTimeMillis()),
                    json.optInt("messageCount", 0)
                );
                session.setAccountId(json.optString("accountId", ""));
                session.setTitle(json.optString("title", ""));
                session.setUnreadCount(json.optInt("unreadCount", 0));
                session.setProvider(json.optString("provider", ""));
                session.setModel(json.optString("model", ""));
                session.setReasoningEffort(json.optString("reasoning_effort", ""));
                session.setAsrEngine(json.optString("asr_engine", ""));
                session.setCwd(json.optString("cwd", ""));
                session.setInProgress(json.optBoolean("in_progress", false));
                session.setFirstMessageIndex(json.optInt("firstMessageIndex", 0));
                session.setPinned(json.optBoolean("pinned", false));
                session.setClearedAt(json.optLong("clearedAt", 0));
                session.setUsageTotalTokens(json.optLong("usageTotalTokens", 0));
                session.setUsagePromptTokens(json.optLong("usagePromptTokens", 0));
                session.setUsageCompletionTokens(json.optLong("usageCompletionTokens", 0));
                session.setUsageCachedTokens(json.optLong("usageCachedTokens", 0));
                // 加载草稿（复用上面那一次解析结果，不要再调 getDraft）
                String draft = drafts.get(json.getString("sessionId"));
                session.setDraft(draft != null ? draft : "");
                sessions.add(session);
            }
        } catch (JSONException e) {
            e.printStackTrace();
        }

        Collections.sort(sessions, (s1, s2) ->
            s1.getSessionId().compareTo(s2.getSessionId()));

        return sessions;
    }

    /**
     * 复制一个会话（纯内存拷贝，不做任何 JSON 操作）
     */
    private static Session copyOf(Session src) {
        Session dst = new Session(src.getSessionId());
        dst.setAccountId(src.getAccountId());
        dst.setTitle(src.getRawTitle());
        dst.setFirstMessage(src.getFirstMessage());
        dst.setLastMessage(src.getLastMessage());
        dst.setLastMessageRole(src.getLastMessageRole());
        dst.setLastMessageTime(src.getLastMessageTime());
        dst.setMessageCount(src.getMessageCount());
        dst.setUnreadCount(src.getUnreadCount());
        dst.setProvider(src.getProvider());
        dst.setModel(src.getModel());
        dst.setReasoningEffort(src.getReasoningEffort());
        dst.setAsrEngine(src.getAsrEngine());
        dst.setCwd(src.getCwd());
        dst.setInProgress(src.isInProgress());
        dst.setPinned(src.isPinned());
        dst.setClearedAt(src.getClearedAt());
        dst.setUsageTotalTokens(src.getUsageTotalTokens());
        dst.setUsagePromptTokens(src.getUsagePromptTokens());
        dst.setUsageCompletionTokens(src.getUsageCompletionTokens());
        dst.setUsageCachedTokens(src.getUsageCachedTokens());
        dst.setFirstMessageIndex(src.getFirstMessageIndex());
        dst.setDraft(src.getDraft());
        return dst;
    }

    /**
     * 加载指定账号的会话列表
     * @param accountId 账号ID，null 或空字符串表示当前账号
     */
    public List<Session> loadSessions(String accountId) {
        String targetAccountId = resolveAccountId(accountId);
        if (targetAccountId.isEmpty()) {
            return new ArrayList<>();
        }

        List<Session> master = masterSessions();
        List<Session> accountSessions = new ArrayList<>();

        for (Session session : master) {
            if (targetAccountId.equals(session.getAccountId())) {
                accountSessions.add(copyOf(session));
            }
        }

        return accountSessions;
    }

    /**
     * 加载所有账号的会话列表（聚合视图）
     * 排序规则：置顶会话优先，然后按最后消息时间降序
     */
    public List<Session> loadAllSessions() {
        List<Session> sessions = loadSessions();
        // 先按 pinned 排序（置顶优先），再按最后消息时间降序
        Collections.sort(sessions, (s1, s2) -> {
            // 置顶会话优先
            if (s1.isPinned() != s2.isPinned()) {
                return s1.isPinned() ? -1 : 1;
            }
            // 相同置顶状态下，按最后消息时间降序
            return Long.compare(s2.getLastMessageTime(), s1.getLastMessageTime());
        });
        return sessions;
    }

    /**
     * 用服务器返回的会话列表批量同步某个账号的本地缓存
     *
     * 旧路径对每个会话各调一次 getSession + addOrUpdateSession（两者内部都是
     * 「解析整份 sessions JSON + 序列化整份 JSON」），N 个会话即 O(N²) 次 JSON
     * 操作；而会话列表每 5 秒刷新一次，这段循环几乎把主线程钉住。这里改成
     * 「读一次 → 内存里改 N 条 → 写一次」，并且只有真的改动了才落盘。
     *
     * 同步的字段集合与旧实现保持一致：title / lastMessage / lastMessageTime /
     * messageCount / provider / model / cwd / inProgress / pinned / usage。
     * 本地专有状态（草稿、未读数、firstMessageIndex、reasoningEffort、
     * asrEngine）一律保持不动，不能因为一次列表刷新被覆盖。
     *
     * @param accountId      账号 ID（只删除该账号的会话），null/空表示当前账号
     * @param serverSessions 服务器返回的会话列表
     * @return 本地缓存发生变化的会话数（0 表示列表无需重载）
     */
    public int syncSessionsFromServer(String accountId, List<Session> serverSessions) {
        if (serverSessions == null) {
            return 0;
        }
        String targetAccountId = resolveAccountId(accountId);

        List<Session> sessions = loadSessions();
        Map<String, Session> localById = new HashMap<>();
        for (Session session : sessions) {
            localById.put(session.getSessionId(), session);
        }

        Set<String> serverIds = new HashSet<>();
        int changed = 0;

        // 同步：添加或更新本地会话
        for (Session serverSession : serverSessions) {
            String sessionId = serverSession.getSessionId();
            if (sessionId == null || sessionId.isEmpty()) {
                continue;
            }
            serverIds.add(sessionId);

            Session localSession = localById.get(sessionId);
            if (localSession == null) {
                // 新会话，直接添加（包括 pinned 状态）
                serverSession.setAccountId(targetAccountId);
                sessions.add(serverSession);
                localById.put(sessionId, serverSession);
                changed++;
                continue;
            }
            if (applyServerFields(localSession, serverSession)) {
                changed++;
            }
        }

        // 同步：删除服务器没有的本地会话（只删除本次同步的账号）
        List<String> removedIds = new ArrayList<>();
        for (Iterator<Session> it = sessions.iterator(); it.hasNext(); ) {
            Session localSession = it.next();
            if (targetAccountId.equals(localSession.getAccountId())
                    && !serverIds.contains(localSession.getSessionId())) {
                removedIds.add(localSession.getSessionId());
                it.remove();
                changed++;
            }
        }

        if (changed == 0) {
            return 0;
        }

        saveSessions(sessions);
        if (!removedIds.isEmpty()) {
            removeInitializedSessions(removedIds);
            clearDrafts(removedIds);
        }
        return changed;
    }

    /**
     * 把服务器返回的字段写进本地会话，返回是否真的发生了变化
     *
     * 比较用原始标题（getRawTitle）：getTitle() 会截断并回落到首条消息/占位标题，
     * 拿它比较会让「两边都是空标题」的会话每轮都被判成有变化，白写一次盘。
     */
    private static boolean applyServerFields(Session localSession, Session serverSession) {
        boolean changed = false;

        String title = serverSession.getRawTitle();
        if (!Objects.equals(localSession.getRawTitle(), title)) {
            localSession.setTitle(title);
            changed = true;
        }
        String lastMessage = serverSession.getLastMessage();
        if (!Objects.equals(localSession.getLastMessage(), lastMessage)) {
            localSession.setLastMessage(lastMessage);
            changed = true;
        }
        if (localSession.getLastMessageTime() != serverSession.getLastMessageTime()) {
            localSession.setLastMessageTime(serverSession.getLastMessageTime());
            changed = true;
        }
        if (localSession.getMessageCount() != serverSession.getMessageCount()) {
            localSession.setMessageCount(serverSession.getMessageCount());
            changed = true;
        }
        if (!Objects.equals(localSession.getProvider(), serverSession.getProvider())) {
            localSession.setProvider(serverSession.getProvider());
            changed = true;
        }
        if (!Objects.equals(localSession.getModel(), serverSession.getModel())) {
            localSession.setModel(serverSession.getModel());
            changed = true;
        }
        if (!Objects.equals(localSession.getCwd(), serverSession.getCwd())) {
            localSession.setCwd(serverSession.getCwd());
            changed = true;
        }
        if (localSession.isInProgress() != serverSession.isInProgress()) {
            localSession.setInProgress(serverSession.isInProgress());
            changed = true;
        }
        // 同步 pinned 状态
        if (localSession.isPinned() != serverSession.isPinned()) {
            localSession.setPinned(serverSession.isPinned());
            changed = true;
        }
        // 同步 usage 统计（tokens 消耗）
        if (localSession.getUsageTotalTokens() != serverSession.getUsageTotalTokens()) {
            localSession.setUsageTotalTokens(serverSession.getUsageTotalTokens());
            changed = true;
        }
        if (localSession.getUsagePromptTokens() != serverSession.getUsagePromptTokens()) {
            localSession.setUsagePromptTokens(serverSession.getUsagePromptTokens());
            changed = true;
        }
        if (localSession.getUsageCompletionTokens() != serverSession.getUsageCompletionTokens()) {
            localSession.setUsageCompletionTokens(serverSession.getUsageCompletionTokens());
            changed = true;
        }
        return changed;
    }

    /**
     * 把 null/空账号 ID 落回「当前账号」（与 loadSessions(accountId) 的口径一致）
     */
    private String resolveAccountId(String accountId) {
        if (accountId != null && !accountId.isEmpty()) {
            return accountId;
        }
        if (accountStore == null) {
            return accountId != null ? accountId : "";
        }
        Account currentAccount = accountStore.getCurrentAccount();
        if (currentAccount != null && currentAccount.getId() != null) {
            return currentAccount.getId();
        }
        return accountId != null ? accountId : "";
    }

    /**
     * 添加或更新会话
     */
    public void addOrUpdateSession(Session newSession) {
        List<Session> sessions = loadSessions();
        boolean found = false;

        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).getSessionId().equals(newSession.getSessionId())) {
                sessions.set(i, newSession);
                found = true;
                break;
            }
        }

        if (!found) {
            sessions.add(newSession);
        }

        saveSessions(sessions);
    }

    /**
     * 添加或更新会话（指定账号）
     */
    public void addOrUpdateSession(Session session, String accountId) {
        session.setAccountId(accountId);
        addOrUpdateSession(session);
    }

    /**
     * 更新会话信息（来自服务器）
     */
    public void updateSession(Session updatedSession) {
        addOrUpdateSession(updatedSession);
    }

    /**
     * 更新会话的消息信息
     */
    public void updateMessages(String sessionId, String firstMessage, String lastMessage, int messageCount, long lastMessageTime) {
        List<Session> sessions = loadSessions();

        for (Session session : sessions) {
            if (session.getSessionId().equals(sessionId)) {
                if (firstMessage != null && !firstMessage.isEmpty()) {
                    session.setFirstMessage(firstMessage);
                }
                session.setLastMessage(lastMessage);
                session.setLastMessageTime(lastMessageTime);
                session.setMessageCount(messageCount);
                break;
            }
        }

        saveSessions(sessions);
    }

    /**
     * 更新会话的 firstMessageIndex
     */
    public void updateFirstMessageIndex(String sessionId, int firstMessageIndex) {
        List<Session> sessions = loadSessions();

        for (Session session : sessions) {
            if (session.getSessionId().equals(sessionId)) {
                session.setFirstMessageIndex(firstMessageIndex);
                break;
            }
        }

        saveSessions(sessions);
    }

    /**
     * 增加会话的未读消息数
     */
    public void incrementUnreadCount(String sessionId) {
        List<Session> sessions = loadSessions();

        for (Session session : sessions) {
            if (session.getSessionId().equals(sessionId)) {
                session.setUnreadCount(session.getUnreadCount() + 1);
                break;
            }
        }

        saveSessions(sessions);
    }

    /**
     * 清除会话的未读消息数
     *
     * 未读数本来就是 0 时不写盘：点击会话每次都会调这里，白写一次整份 sessions
     * JSON 只会把点击路径拖慢，列表却什么都不会变。
     */
    public void clearUnreadCount(String sessionId) {
        List<Session> sessions = loadSessions();
        boolean changed = false;

        for (Session session : sessions) {
            if (session.getSessionId().equals(sessionId)) {
                if (session.getUnreadCount() != 0) {
                    session.setUnreadCount(0);
                    changed = true;
                }
                break;
            }
        }

        if (changed) {
            saveSessions(sessions);
        }
    }

    /**
     * 删除会话
     */
    public void deleteSession(String sessionId) {
        List<Session> sessions = loadSessions();
        List<Session> toRemove = new ArrayList<>();

        for (Session session : sessions) {
            if (session.getSessionId().equals(sessionId)) {
                toRemove.add(session);
            }
        }

        sessions.removeAll(toRemove);
        saveSessions(sessions);
        removeInitializedSession(sessionId);
        clearDraft(sessionId);
    }

    /**
     * 删除指定账号的所有会话
     */
    public void deleteAccountSessions(String accountId) {
        List<Session> sessions = loadSessions();
        List<Session> toRemove = new ArrayList<>();

        for (Session session : sessions) {
            if (accountId.equals(session.getAccountId())) {
                toRemove.add(session);
                removeInitializedSession(session.getSessionId());
                clearDraft(session.getSessionId());
            }
        }

        sessions.removeAll(toRemove);
        saveSessions(sessions);
    }

    /**
     * 清除指定账号的所有本地会话（保留草稿）
     * 用于连接失败或服务器不可用时清除无效会话，
     * 服务器恢复后，会话会随刷新自动重新同步
     * @return 清除的会话数量
     */
    public int purgeAccountSessions(String accountId) {
        List<Session> sessions = loadSessions();
        List<Session> toRemove = new ArrayList<>();

        for (Session session : sessions) {
            if (accountId.equals(session.getAccountId())) {
                toRemove.add(session);
                removeInitializedSession(session.getSessionId());
            }
        }

        if (!toRemove.isEmpty()) {
            sessions.removeAll(toRemove);
            saveSessions(sessions);
        }
        return toRemove.size();
    }

    /**
     * 删除所有不属于有效账号集合的会话（账号已删除时残留的无效会话）
     * accountId 为空的旧数据不处理（由会话列表归入当前账号）
     * @param validAccountIds 现存账号 ID 集合
     * @return 删除的会话数量
     */
    public int deleteOrphanSessions(Set<String> validAccountIds) {
        List<Session> sessions = loadSessions();
        List<Session> toRemove = new ArrayList<>();

        for (Session session : sessions) {
            String accountId = session.getAccountId();
            if (accountId != null && !accountId.isEmpty() && !validAccountIds.contains(accountId)) {
                toRemove.add(session);
                removeInitializedSession(session.getSessionId());
                clearDraft(session.getSessionId());
            }
        }

        if (!toRemove.isEmpty()) {
            sessions.removeAll(toRemove);
            saveSessions(sessions);
        }
        return toRemove.size();
    }

    /**
     * 更新会话的 in_progress 状态
     */
    public void setSessionInProgress(String sessionId, boolean inProgress) {
        List<Session> sessions = loadSessions();

        for (Session session : sessions) {
            if (session.getSessionId().equals(sessionId)) {
                session.setInProgress(inProgress);
                break;
            }
        }

        saveSessions(sessions);
    }

    /**
     * 更新会话的置顶状态
     */
    public void setSessionPinned(String sessionId, boolean pinned) {
        List<Session> sessions = loadSessions();

        for (Session session : sessions) {
            if (session.getSessionId().equals(sessionId)) {
                session.setPinned(pinned);
                break;
            }
        }

        saveSessions(sessions);
    }

    /**
     * 保存当前会话 ID
     */
    public void saveCurrentSession(String sessionId) {
        store.putString(KEY_CURRENT_SESSION, sessionId);
    }

    /**
     * 获取当前会话 ID
     */
    public String getCurrentSession() {
        return store.getString(KEY_CURRENT_SESSION, "");
    }

    /**
     * 检查是否存在会话
     */
    public boolean hasCurrentSession() {
        String session = getCurrentSession();
        return session != null && !session.isEmpty();
    }

    /**
     * 清除当前会话
     */
    public void clearCurrentSession() {
        store.remove(KEY_CURRENT_SESSION);
    }

    /**
     * 获取会话数量
     */
    public int getSessionCount() {
        return masterSessions().size();
    }

    /**
     * 根据 ID 获取会话
     */
    public Session getSession(String sessionId) {
        List<Session> master = masterSessions();
        for (Session session : master) {
            if (session.getSessionId().equals(sessionId)) {
                return copyOf(session);
            }
        }
        return null;
    }

    /**
     * 获取会话在列表中的索引
     */
    public int getSessionIndex(String sessionId, List<Session> sessions) {
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).getSessionId().equals(sessionId)) {
                return i;
            }
        }
        return -1;
    }

    // ========== 已初始化会话状态管理 ==========

    /**
     * 保存已初始化的会话列表
     */
    public void saveInitializedSessions(Set<String> initializedSessions) {
        JSONArray jsonArray = new JSONArray();
        for (String sessionId : initializedSessions) {
            jsonArray.put(sessionId);
        }
        store.putString(KEY_INITIALIZED_SESSIONS, jsonArray.toString());
    }

    /**
     * 加载已初始化的会话列表
     */
    public Set<String> loadInitializedSessions() {
        Set<String> initializedSessions = new HashSet<>();
        String jsonStr = store.getString(KEY_INITIALIZED_SESSIONS, "");

        if (jsonStr.isEmpty()) {
            return initializedSessions;
        }

        try {
            JSONArray jsonArray = new JSONArray(jsonStr);
            for (int i = 0; i < jsonArray.length(); i++) {
                initializedSessions.add(jsonArray.getString(i));
            }
        } catch (JSONException e) {
            e.printStackTrace();
        }

        return initializedSessions;
    }

    /**
     * 添加已初始化的会话
     */
    public void addInitializedSession(String sessionId) {
        Set<String> initializedSessions = loadInitializedSessions();
        initializedSessions.add(sessionId);
        saveInitializedSessions(initializedSessions);
    }

    /**
     * 批量添加已初始化的会话（一次读写代替 N 次）
     */
    public void addInitializedSessions(Collection<String> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return;
        }
        Set<String> initializedSessions = loadInitializedSessions();
        boolean changed = false;
        for (String sessionId : sessionIds) {
            if (sessionId != null && !sessionId.isEmpty() && initializedSessions.add(sessionId)) {
                changed = true;
            }
        }
        if (changed) {
            saveInitializedSessions(initializedSessions);
        }
    }

    /**
     * 移除已初始化的会话
     */
    public void removeInitializedSession(String sessionId) {
        Set<String> initializedSessions = loadInitializedSessions();
        initializedSessions.remove(sessionId);
        saveInitializedSessions(initializedSessions);
    }

    /**
     * 批量移除已初始化的会话（一次读写代替 N 次）
     */
    private void removeInitializedSessions(Collection<String> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return;
        }
        Set<String> initializedSessions = loadInitializedSessions();
        boolean changed = false;
        for (String sessionId : sessionIds) {
            if (initializedSessions.remove(sessionId)) {
                changed = true;
            }
        }
        if (changed) {
            saveInitializedSessions(initializedSessions);
        }
    }

    /**
     * 检查会话是否已初始化
     */
    public boolean isSessionInitialized(String sessionId) {
        return loadInitializedSessions().contains(sessionId);
    }

    /**
     * 清除所有已初始化状态
     */
    public void clearInitializedSessions() {
        store.remove(KEY_INITIALIZED_SESSIONS);
    }

    // ========== 已读消息数管理 ==========

    /**
     * 保存已读消息数映射
     */
    public void saveReadMessageCounts(Map<String, Integer> readCounts) {
        JSONObject json = new JSONObject();
        for (Map.Entry<String, Integer> entry : readCounts.entrySet()) {
            try {
                json.put(entry.getKey(), entry.getValue());
            } catch (JSONException e) {
                e.printStackTrace();
            }
        }
        store.putString(KEY_READ_MESSAGE_COUNTS, json.toString());
    }

    /**
     * 加载已读消息数映射
     */
    public Map<String, Integer> loadReadMessageCounts() {
        Map<String, Integer> readCounts = new HashMap<>();
        String jsonStr = store.getString(KEY_READ_MESSAGE_COUNTS, "");

        if (jsonStr.isEmpty()) {
            return readCounts;
        }

        try {
            JSONObject json = new JSONObject(jsonStr);
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                readCounts.put(key, json.getInt(key));
            }
        } catch (JSONException e) {
            e.printStackTrace();
        }

        return readCounts;
    }

    /**
     * 保存单个会话的已读消息数
     *
     * 记的数和已存的一样时直接返回：点击会话每次都会调这里，重复序列化整份
     * read_message_counts JSON 换不来任何变化。
     */
    public void saveReadMessageCount(String sessionId, int count) {
        Map<String, Integer> readCounts = loadReadMessageCounts();
        Integer current = readCounts.get(sessionId);
        if (current != null && current.intValue() == count) {
            return;
        }
        readCounts.put(sessionId, count);
        saveReadMessageCounts(readCounts);
    }

    /**
     * 获取单个会话的已读消息数
     */
    public int getReadMessageCount(String sessionId) {
        Map<String, Integer> readCounts = loadReadMessageCounts();
        return readCounts.getOrDefault(sessionId, 0);
    }

    /**
     * 清除所有已读消息数记录
     */
    public void clearReadMessageCounts() {
        store.remove(KEY_READ_MESSAGE_COUNTS);
    }

    // ========== 草稿消息管理 ==========

    /**
     * 保存草稿消息
     * @param sessionId 会话ID
     * @param draft 草稿内容
     */
    public void saveDraft(String sessionId, String draft) {
        Map<String, String> drafts = loadDrafts();
        if (draft != null && !draft.isEmpty()) {
            drafts.put(sessionId, draft);
        } else {
            drafts.remove(sessionId);
        }
        saveDrafts(drafts);
    }

    /**
     * 获取草稿消息
     * @param sessionId 会话ID
     * @return 草稿内容，如果没有则返回空字符串
     */
    public String getDraft(String sessionId) {
        Map<String, String> drafts = loadDrafts();
        return drafts.getOrDefault(sessionId, "");
    }

    /**
     * 清除草稿消息
     * @param sessionId 会话ID
     */
    public void clearDraft(String sessionId) {
        saveDraft(sessionId, null);
    }

    /**
     * 批量清除草稿（一次读写代替 N 次）
     */
    private void clearDrafts(Collection<String> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return;
        }
        Map<String, String> drafts = loadDrafts();
        boolean changed = false;
        for (String sessionId : sessionIds) {
            if (drafts.remove(sessionId) != null) {
                changed = true;
            }
        }
        if (changed) {
            saveDrafts(drafts);
        }
    }

    /**
     * 保存草稿映射
     */
    private void saveDrafts(Map<String, String> drafts) {
        JSONObject json = new JSONObject();
        for (Map.Entry<String, String> entry : drafts.entrySet()) {
            try {
                json.put(entry.getKey(), entry.getValue());
            } catch (JSONException e) {
                e.printStackTrace();
            }
        }
        store.putString(KEY_DRAFTS, json.toString());
    }

    /**
     * 加载草稿映射
     */
    private Map<String, String> loadDrafts() {
        return parseDrafts(store.getString(KEY_DRAFTS, ""));
    }

    /**
     * 解析草稿 JSON
     */
    private static Map<String, String> parseDrafts(String jsonStr) {
        Map<String, String> drafts = new HashMap<>();
        if (jsonStr == null || jsonStr.isEmpty()) {
            return drafts;
        }
        try {
            JSONObject json = new JSONObject(jsonStr);
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                drafts.put(key, json.getString(key));
            }
        } catch (JSONException e) {
            e.printStackTrace();
        }
        return drafts;
    }

    /**
     * 清除所有草稿
     */
    public void clearAllDrafts() {
        store.remove(KEY_DRAFTS);
    }
}

