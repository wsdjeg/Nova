package net.wsdjeg.nova.desktop;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import net.wsdjeg.nova.core.KeyValueStore;

/**
 * 桌面端的 KeyValueStore 实现（Properties 文件）
 *
 * 与 Android 的 SharedPrefsStore 语义对齐：
 * - get / put / remove 走内存中的 Properties，任何线程可调用
 * - 落盘异步（对应 SharedPreferences#apply），延迟合并后写到磁盘，
 *   调用方不得假设「写完马上断电也在」
 *
 * 一个 store 对应一个文件，与 Android 的三个 prefs 文件一一对应：
 * nova_accounts.properties / ChatAppSessions.properties / ChatAppSettings.properties
 */
public final class PropertiesStore implements KeyValueStore {

    /** 落盘合并延迟：连续多次 put 只写一次文件 */
    private static final long FLUSH_DELAY_MS = 300L;

    private static final ScheduledExecutorService WRITER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "nova-desktop-store-writer");
                t.setDaemon(true);
                return t;
            });

    private final Path file;
    private final Properties props = new Properties();
    private boolean dirty;
    private boolean flushScheduled;

    public PropertiesStore(Path file) {
        this.file = file;
        load();
    }

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
        } catch (IOException e) {
            System.err.println("[Nova] failed to read " + file + ": " + e);
        }
    }

    private synchronized void markDirty() {
        dirty = true;
        if (flushScheduled) {
            return;
        }
        flushScheduled = true;
        WRITER.schedule(this::flush, FLUSH_DELAY_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private synchronized void flush() {
        flushScheduled = false;
        if (!dirty) {
            return;
        }
        dirty = false;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "Nova desktop settings - do not edit while the app runs");
            }
        } catch (IOException e) {
            System.err.println("[Nova] failed to write " + file + ": " + e);
        }
    }

    /**
     * 立即落盘（退出时调用，避免最后一次设置丢失）
     *
     * 即使当前不脏也写一次：内存里的 Properties 与磁盘一致时重写是幂等的，
     * 但绝不强制造脏标记，否则退出时会写出一份没必要的文件。
     */
    public synchronized void flushNow() {
        flushScheduled = false;
        if (!dirty) {
            return;
        }
        flush();
    }

    @Override
    public synchronized String getString(String key, String defValue) {
        String v = props.getProperty(key);
        return v != null ? v : defValue;
    }

    @Override
    public synchronized int getInt(String key, int defValue) {
        String v = props.getProperty(key);
        if (v == null) {
            return defValue;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return defValue;
        }
    }

    @Override
    public synchronized long getLong(String key, long defValue) {
        String v = props.getProperty(key);
        if (v == null) {
            return defValue;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return defValue;
        }
    }

    @Override
    public synchronized boolean getBoolean(String key, boolean defValue) {
        String v = props.getProperty(key);
        if (v == null) {
            return defValue;
        }
        return Boolean.parseBoolean(v);
    }

    @Override
    public synchronized void putString(String key, String value) {
        if (value == null) {
            props.remove(key);
        } else {
            props.setProperty(key, value);
        }
        markDirty();
    }

    @Override
    public synchronized void putInt(String key, int value) {
        props.setProperty(key, Integer.toString(value));
        markDirty();
    }

    @Override
    public synchronized void putLong(String key, long value) {
        props.setProperty(key, Long.toString(value));
        markDirty();
    }

    @Override
    public synchronized void putBoolean(String key, boolean value) {
        props.setProperty(key, Boolean.toString(value));
        markDirty();
    }

    @Override
    public synchronized void remove(String key) {
        props.remove(key);
        markDirty();
    }
}

