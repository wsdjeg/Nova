package net.wsdjeg.nova.desktop;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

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
 * **采集格式不是「要么 16k 单声道、要么没麦克风」。**
 * 桌面麦克风由系统混音器提供，Windows 的共享模式往往只开 44.1k / 48k，
 * 立体声也很常见；直接问 16k/mono 拿不到 line（或拿到后立刻失败）就会被判成
 * 「没有麦克风」，现象正是「按了之后没有录音」。所以这里按候选格式逐个尝试
 * （16k mono 优先，其次 48k / 44.1k，再退到立体声），实际拿到的格式记在
 * {@link #captureFormat} 里，{@link #stop()} 时统一降混 + 重采样到 16k 单声道
 * —— 服务端按 WAV 头解析格式，但 Vosk / whisper 都要 16k。
 *
 * 另一个坑：**不要先用 {@code AudioSystem.isLineSupported} 把格式筛掉**。
 * 它在不少 ALSA / 独占模式的环境下返回 false，而 {@code getLine()} + {@code open()}
 * 反而能成功（反之亦然）。所以直接尝试打开，只把抛异常的格式当成不支持。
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

    /** 目标采样率：Vosk / whisper 通吃（服务端按 WAV 头解析，不写死） */
    static final int SAMPLE_RATE = WavEncoder.SAMPLE_RATE;

    /** 单条语音最长时长：超过就自动停止并交给上层上传 */
    private static final long MAX_DURATION_MS = 60_000L;

    /**
     * 候选采集格式（按优先级）
     *
     * 16k/mono 是理想情况（服务端与本地模型都要 16k）；后面几项是为了「有麦克风
     * 但系统只给 48k / 立体声」的机器 —— 拿不到 16k 时先采集再重采样，
     * 而不是直接报「没有麦克风」。
     */
    private static final AudioFormat[] CANDIDATE_FORMATS = {
            pcm(16000, 1),
            pcm(48000, 1),
            pcm(44100, 1),
            pcm(32000, 1),
            pcm(22050, 1),
            pcm(48000, 2),
            pcm(44100, 2),
            pcm(16000, 2),
    };

    private static AudioFormat pcm(int rate, int channels) {
        // 16bit / 有符号 / little-endian：WAV 与各平台声卡的原生布局
        return new AudioFormat(rate, 16, channels, true, false);
    }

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
    /** 实际打开的采集格式（stop() 据此降混 / 重采样到 16k 单声道） */
    private AudioFormat captureFormat;

    /** 是否正在录音 */
    boolean isRecording() {
        return recording;
    }

    /** 当前采集格式的采样率（测试 / 日志用；没在录音时为 0） */
    int captureSampleRate() {
        AudioFormat f = captureFormat;
        return f != null ? (int) f.getSampleRate() : 0;
    }

    /**
     * 开始录音
     *
     * @param listener 时长上限 / 错误回调，可为 null
     * @return true 已开始；false 没有任何可用麦克风（原因已打日志）
     */
    boolean start(Listener listener) {
        if (recording) {
            return true;
        }
        this.listener = listener;

        List<String> failures = new ArrayList<>();
        for (AudioFormat candidate : CANDIDATE_FORMATS) {
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, candidate);
            TargetDataLine newLine = null;
            try {
                newLine = (TargetDataLine) AudioSystem.getLine(info);
                // 显式给缓冲区大小：open(format) 的默认缓冲在 48k / 立体声下太小，
                // 采集线程来不及取就会丢帧（听起来像「录到的是静音」）
                newLine.open(candidate, bufferBytesFor(candidate));
                newLine.start();
                line = newLine;
                // 以 line 回报的格式为准：open() 允许驱动改采样率 / 声道数
                AudioFormat actual = newLine.getFormat();
                captureFormat = actual != null ? actual : candidate;
                pcmBuffer = new ByteArrayOutputStream();
                startedAtMs = System.currentTimeMillis();
                recording = true;
                readThread = new Thread(this::readLoop, "DesktopVoiceRecorder");
                readThread.setDaemon(true);
                readThread.start();
                Log.i(TAG, "recording started at "
                        + captureFormat.getSampleRate() + "Hz "
                        + captureFormat.getChannels() + "ch "
                        + captureFormat.getSampleSizeInBits() + "bit");
                return true;
            } catch (Exception e) {
                // 该格式拿不到 line 或打不开：记下原因，继续试下一个
                failures.add((int) candidate.getSampleRate() + "Hz/"
                        + candidate.getChannels() + "ch: " + e.getMessage());
                Log.w(TAG, "cannot open " + candidate.getSampleRate() + "Hz/"
                        + candidate.getChannels() + "ch: " + e);
                recording = false;
                // line 还没赋值到字段上：这一条得自己关，否则漏一个 line
                closeQuietly(newLine);
                releaseLine();
            }
        }
        // 一个格式都开不了：把每个格式的失败原因打出来（排查麦克风问题靠它）
        Log.e(TAG, "no usable microphone. tried: " + failures);
        captureFormat = null;
        return false;
    }

    /**
     * 采集 line 的缓冲区字节数
     *
     * 约 0.5 秒：太小会在高采样率 / 立体声下丢帧（听起来像录到静音），
     * 太大则 stop() 时要多等一次读取返回才收得到最后的样本。
     */
    private static int bufferBytesFor(AudioFormat format) {
        int frameSize = Math.max(2, format.getFrameSize());
        int frames = Math.max(1, (int) format.getSampleRate() / 2);
        return Math.max(frameSize * frames, 4096);
    }

    /**
     * 停止录音并返回 WAV（44 字节 RIFF 头 + 16bit PCM，16k 单声道）
     *
     * 先让读线程退出再关 line，最后把缓冲区的原始 PCM 降混 + 重采样到 16k；
     * 没录到样本时返回只含头的数据。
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
        byte[] raw;
        synchronized (this) {
            raw = pcmBuffer != null ? pcmBuffer.toByteArray() : new byte[0];
            pcmBuffer = null;
        }
        AudioFormat fmt = captureFormat;
        captureFormat = null;
        listener = null;
        byte[] pcm = toMono16k(raw, fmt);
        Log.i(TAG, "recorded " + raw.length + " raw bytes -> " + pcm.length
                + " bytes at 16k mono");
        return WavEncoder.toWav(pcm);
    }

    /** 取消录音并丢弃已录数据（离开页面 / 出错时用，不上传） */
    void cancel() {
        recording = false;
        releaseLine();
        synchronized (this) {
            pcmBuffer = null;
        }
        captureFormat = null;
        listener = null;
        readThread = null;
    }

    private void readLoop() {
        // 局部引用：主线程 stop()/cancel() 会把 line 置空并关掉，
        // 循环里再读字段会拿到 null（NPE）或已关闭的对象
        TargetDataLine rec = line;
        AudioFormat fmt = captureFormat;
        int frameSize = 4;
        int bufferSize = 3200;
        if (fmt != null) {
            frameSize = Math.max(2, fmt.getFrameSize());
            // 约 100ms 一帧：采样率越高字节越多，读得太平会空转
            int frames = Math.max(1, (int) fmt.getSampleRate() / 10);
            bufferSize = frames * frameSize;
        }
        byte[] buffer = new byte[Math.max(2, bufferSize)];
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
        closeQuietly(rec);
    }

    /**
     * 停止并关闭一条采集 line（null 安全，异常只记日志）
     *
     * start() 里 open() 失败时 line 字段还没赋值，那条得单独关掉，
     * 否则每次尝试都漏一个 line（麦克风被占住，下一次整个设备都打不开）。
     */
    private static void closeQuietly(TargetDataLine rec) {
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

    // ==================== 降混 + 重采样 ====================

    /**
     * 把采集格式的原始 PCM 转成 16k 单声道 16bit LE（服务端 / Vosk 的要求）
     *
     * - 已经是 16k 单声道：原样返回（绝大多数安卓路径与部分桌面麦克风）
     * - 立体声：逐帧取平均降混（只取左声道会丢一只麦克风上的声音）
     * - 采样率不同：线性插值重采样（语音 16k 足够，不需要 sinc）
     *
     * 线性插值的开销是 O(n)，一次录音只在 stop() 跑一次，不会卡界面。
     */
    private static byte[] toMono16k(byte[] raw, AudioFormat fmt) {
        if (raw == null || raw.length == 0 || fmt == null) {
            return new byte[0];
        }
        int channels = Math.max(1, fmt.getChannels());
        int bits = fmt.getSampleSizeInBits();
        float rate = fmt.getSampleRate();
        boolean bigEndian = fmt.isBigEndian();
        if (bits != 16) {
            // 目前只请求 16bit；真拿到别的位深宁可少录也不猜（上层会提示空录音）
            Log.w(TAG, "unsupported sample size " + bits + "bit, dropping " + raw.length + " bytes");
            return new byte[0];
        }
        boolean sameRate = Math.abs(rate - SAMPLE_RATE) < 1.0f;
        if (channels == 1 && sameRate && !bigEndian) {
            return raw;
        }

        int frameBytes = channels * 2;
        int frames = raw.length / frameBytes;
        if (frames <= 0) {
            return new byte[0];
        }
        short[] mono = new short[frames];
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            for (int c = 0; c < channels; c++) {
                int off = i * frameBytes + c * 2;
                int lo = raw[off] & 0xFF;
                int hi = raw[off + 1] & 0xFF;
                int value = bigEndian ? ((lo << 8) | hi) : ((hi << 8) | lo);
                sum += (short) value;
            }
            mono[i] = (short) (sum / channels);
        }

        short[] resampled;
        if (sameRate) {
            resampled = mono;
        } else {
            int outLen = (int) Math.max(1, Math.round(frames * (double) SAMPLE_RATE / rate));
            resampled = new short[outLen];
            double step = rate / (double) SAMPLE_RATE;
            for (int i = 0; i < outLen; i++) {
                double pos = i * step;
                int i0 = (int) pos;
                if (i0 >= frames) {
                    i0 = frames - 1;
                }
                int i1 = Math.min(i0 + 1, frames - 1);
                double frac = pos - i0;
                resampled[i] = (short) Math.round(
                        mono[i0] * (1 - frac) + mono[i1] * frac);
            }
        }

        byte[] out = new byte[resampled.length * 2];
        for (int i = 0; i < resampled.length; i++) {
            out[i * 2] = (byte) (resampled[i] & 0xFF);
            out[i * 2 + 1] = (byte) ((resampled[i] >> 8) & 0xFF);
        }
        return out;
    }
}

