package net.wsdjeg.nova.desktop;

import java.io.ByteArrayOutputStream;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.TargetDataLine;

import net.wsdjeg.nova.WavEncoder;
import net.wsdjeg.nova.core.Log;

/**
 * 桌面端语音录音器（服务端 ASR 的音频来源）
 *
 * 对应 Android 的 ChatVoiceRecorder：采集 16kHz / mono / 16bit PCM，
 * 停止时封成 WAV（44 字节 RIFF 头）交给 POST /asr。
 * 平台差异只在采集 API：Android 是 AudioRecord，桌面是 Java Sound 的
 * {@link TargetDataLine}；WAV 封装规则共用 core 的 {@link WavEncoder}。
 *
 * 规则（与 Android 端逐条对齐）：
 * - 最长录音 MAX_DURATION_MS，到上限只通知
 *   {@link Listener#onRecordingCapReached()}（回调线程是采集线程，上层自己切主线程）
 * - stop() 先让采集线程退出（join）再 close 掉 line —— 顺序反了会让
 *   采集线程在已关闭的对象上阻塞
 * - 没录到样本时 stop() 返回只含 44 字节头的 WAV，上层据此判断「空录音」
 *   并提示，绝不上传一段空音频
 * - 重复 start() 视同已在录音（返回 true）；cancel() 丢弃已录数据
 */
final class DesktopVoiceRecorder {

    private static final String TAG = "DesktopVoiceRecorder";

    /** WAV 头长度：stop() 只返回头说明没录到样本，不应上传 */
    static final int WAV_HEADER_SIZE = WavEncoder.WAV_HEADER_SIZE;

    /** 采样率：Vosk / whisper 通吃（服务端按 WAV 头解析，不写死） */
    static final int SAMPLE_RATE = WavEncoder.SAMPLE_RATE;

    /** 单条语音最长时长：超过就自动停止并交给上层上传 */
    private static final long MAX_DURATION_MS = 60_000L;

    interface Listener {
        /** 已录到时长上限，上层应调用 stop() 并上传（回调线程：采集线程） */
        void onRecordingCapReached();

        /** 采集过程出错（回调线程：采集线程） */
        void onRecordingError(String error);
    }

    private TargetDataLine line;
    private Thread readThread;
    private volatile boolean recording;
    private ByteArrayOutputStream pcmBuffer;
    private Listener listener;
    private long startedAtMs;

    /** 是否正在录音 */
    boolean isRecording() {
        return recording;
    }

    /**
     * 开始录音
     *
     * @param listener 时长上限 / 错误回调，可为 null
     * @return true 已开始；false 麦克风不可用（原因已打日志）
     */
    boolean start(Listener listener) {
        if (recording) {
            return true;
        }
        this.listener = listener;

        AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
        if (!AudioSystem.isLineSupported(info)) {
            Log.e(TAG, "no microphone / line unsupported for 16kHz mono 16bit");
            return false;
        }
        try {
            TargetDataLine newLine = (TargetDataLine) AudioSystem.getLine(info);
            newLine.open(format);
            newLine.start();
            line = newLine;
            pcmBuffer = new ByteArrayOutputStream();
            startedAtMs = System.currentTimeMillis();
            recording = true;
            readThread = new Thread(this::readLoop, "DesktopVoiceRecorder");
            readThread.setDaemon(true);
            readThread.start();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "failed to start recording", e);
            recording = false;
            releaseLine();
            return false;
        }
    }

    /**
     * 停止录音并返回 WAV（44 字节 RIFF 头 + 16bit PCM）
     *
     * 先让读线程退出再关 line，最后取缓冲区；没录到样本时返回只含头的数据。
     */
    byte[] stop() {
        recording = false;
        Thread t = readThread;
        readThread = null;
        if (t != null) {
            try {
                t.join(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        releaseLine();
        byte[] pcm;
        synchronized (this) {
            pcm = pcmBuffer != null ? pcmBuffer.toByteArray() : new byte[0];
            pcmBuffer = null;
        }
        listener = null;
        return WavEncoder.toWav(pcm);
    }

    /** 取消录音并丢弃已录数据（离开页面 / 出错时用，不上传） */
    void cancel() {
        recording = false;
        releaseLine();
        synchronized (this) {
            pcmBuffer = null;
        }
        listener = null;
        readThread = null;
    }

    private void readLoop() {
        // 局部引用：主线程 stop()/cancel() 会把 line 置空并关掉，
        // 循环里再读字段会拿到 null（NPE）或已关闭的对象
        TargetDataLine rec = line;
        byte[] buffer = new byte[3200];   // 100ms @ 16kHz mono 16bit
        while (recording && rec != null) {
            int read;
            try {
                read = rec.read(buffer, 0, buffer.length);
            } catch (Exception e) {
                Log.w(TAG, "TargetDataLine.read threw", e);
                break;
            }
            if (read > 0) {
                synchronized (this) {
                    if (pcmBuffer != null) {
                        pcmBuffer.write(buffer, 0, read);
                    }
                }
                if (System.currentTimeMillis() - startedAtMs >= MAX_DURATION_MS) {
                    recording = false;
                    Listener l = listener;
                    if (l != null) {
                        l.onRecordingCapReached();
                    }
                    break;
                }
            } else if (read < 0) {
                Log.e(TAG, "TargetDataLine.read error: " + read);
                recording = false;
                Listener l = listener;
                if (l != null) {
                    l.onRecordingError("TargetDataLine read failed: " + read);
                }
                break;
            }
        }
    }

    /** 停止并关闭采集 line（可重复调用） */
    private void releaseLine() {
        TargetDataLine rec = line;
        line = null;
        if (rec == null) {
            return;
        }
        try {
            rec.stop();
        } catch (Exception e) {
            Log.w(TAG, "line.stop failed", e);
        }
        try {
            rec.close();
        } catch (Exception e) {
            Log.w(TAG, "line.close failed", e);
        }
    }
}

