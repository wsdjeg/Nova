package net.wsdjeg.nova;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * 语音输入录音器（服务端 ASR 的音频来源）
 *
 * AudioRecord 采集 16kHz / mono / 16bit PCM，停止时封成 WAV（44 字节 RIFF 头），
 * 交给 POST /asr 上传。Vosk 的 SpeechService 自己独占麦克风、也不暴露原始
 * PCM，所以「识别交给服务端」这条路必须自己录。
 *
 * 规则：
 * - 最长录音 MAX_DURATION_MS，到上限只通知 {@link Listener#onRecordingCapReached()}
 *   （回调线程是录音线程，上层自己切主线程调 stop() 并上传）
 * - stop()/cancel() 之后 AudioRecord 一定 release；重复 start() 视同已在录音
 * - 没录到样本时 stop() 返回只含 44 字节头的 WAV，上层据此判断「空录音」
 */
public class ChatVoiceRecorder {

    private static final String TAG = "ChatVoiceRecorder";

    /** WAV 头长度：stop() 返回只含头的字节说明没录到样本，不应上传 */
    public static final int WAV_HEADER_SIZE = 44;

    /** 采样率：Vosk / whisper 通吃（服务端按 WAV 头信息解析，不写死） */
    public static final int SAMPLE_RATE = 16000;

    /** 单条语音最长时长：超过就自动停止并交给上层上传 */
    private static final int MAX_DURATION_MS = 60_000;

    public interface Listener {
        /** 已录到时长上限，上层应调用 stop() 并上传（回调线程：录音线程） */
        void onRecordingCapReached();

        /** 采集过程出错（回调线程：录音线程） */
        void onRecordingError(String error);
    }

    private AudioRecord audioRecord;
    private Thread readThread;
    private volatile boolean recording = false;
    private ByteArrayOutputStream pcmBuffer;
    private Listener listener;
    private long startedAtMs = 0L;

    /** 是否正在录音 */
    public boolean isRecording() {
        return recording;
    }

    /**
     * 开始录音
     *
     * @param listener 时长上限 / 错误回调，可为 null
     * @return true 已开始；false 麦克风不可用（原因已打日志，文案由上层给）
     */
    @SuppressLint("MissingPermission")
    public boolean start(Listener listener) {
        if (recording) {
            return true;
        }
        this.listener = listener;

        int minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            Log.e(TAG, "AudioRecord unsupported (minBufferSize=" + minBuffer + ")");
            return false;
        }
        int bufferSize = Math.max(minBuffer * 2, SAMPLE_RATE);   // 至少约 0.5s

        try {
            audioRecord = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufferSize);
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord not initialized");
                releaseRecord();
                return false;
            }
            pcmBuffer = new ByteArrayOutputStream();
            startedAtMs = SystemClock.elapsedRealtime();
            recording = true;
            audioRecord.startRecording();
            readThread = new Thread(this::readLoop, "VoiceRecorder");
            readThread.start();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to start recording", e);
            recording = false;
            releaseRecord();
            return false;
        }
    }

    /**
     * 停止录音并返回 WAV（44 字节 RIFF 头 + 16bit PCM）
     *
     * 顺序：先让读线程退出（join，最多 500ms），再 release AudioRecord，
     * 最后取缓冲区 —— 先 release 再 join 会让读线程在已释放的对象上阻塞。
     * 没录到任何样本时返回只含头的数据，上层用 44 字节阈值判断空录音。
     */
    public byte[] stop() {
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
        releaseRecord();
        byte[] pcm;
        synchronized (this) {
            pcm = pcmBuffer != null ? pcmBuffer.toByteArray() : new byte[0];
            pcmBuffer = null;
        }
        listener = null;
        return toWav(pcm);
    }

    /** 取消录音并丢弃已录数据（销毁页面 / 出错时用，不上传） */
    public void cancel() {
        recording = false;
        releaseRecord();
        synchronized (this) {
            pcmBuffer = null;
        }
        listener = null;
        readThread = null;
    }

    private void readLoop() {
        // 持有局部引用：主线程 stop() 会把 audioRecord 置 null 并 release，
        // 循环里再读字段会拿到 null（NPE）或读到已释放的对象
        AudioRecord rec = audioRecord;
        byte[] buffer = new byte[3200];   // 100ms @ 16kHz mono 16bit
        while (recording && rec != null) {
            int read;
            try {
                read = rec.read(buffer, 0, buffer.length);
            } catch (Exception e) {
                // 主线程 cancel()/stop() 可能已 release 该对象：读失败即退出循环，
                // 不能再让异常把采集线程崩掉（否则进程一起挂）
                Log.w(TAG, "AudioRecord.read threw", e);
                break;
            }
            if (read > 0) {
                synchronized (this) {
                    if (pcmBuffer != null) {
                        pcmBuffer.write(buffer, 0, read);
                    }
                }
                if (SystemClock.elapsedRealtime() - startedAtMs >= MAX_DURATION_MS) {
                    recording = false;
                    Listener l = listener;
                    if (l != null) {
                        l.onRecordingCapReached();
                    }
                    break;
                }
            } else if (read < 0) {
                Log.e(TAG, "AudioRecord.read error: " + read);
                recording = false;
                Listener l = listener;
                if (l != null) {
                    l.onRecordingError("AudioRecord read failed: " + read);
                }
                break;
            }
        }
    }

    /** 停止并释放 AudioRecord（可重复调用） */
    private void releaseRecord() {
        AudioRecord rec = audioRecord;
        audioRecord = null;
        if (rec == null) {
            return;
        }
        try {
            if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop();
            }
        } catch (Exception e) {
            Log.w(TAG, "AudioRecord.stop failed", e);
        }
        try {
            rec.release();
        } catch (Exception e) {
            Log.w(TAG, "AudioRecord.release failed", e);
        }
    }

    /**
     * 把 16bit 单声道 PCM 封成 WAV（RIFF / fmt / data 三段）
     *
     * 服务端按 WAV 头判别格式（415 只给不认识的容器），所以头里的采样率 /
     * 声道 / 位深必须如实填写，否则识别出来是噪音。
     */
    public static byte[] toWav(byte[] pcm) {
        int dataLength = pcm == null ? 0 : pcm.length;
        int blockAlign = 2;                 // 单声道 * 16bit/8
        int byteRate = SAMPLE_RATE * blockAlign;
        ByteBuffer buf = ByteBuffer.allocate(44 + dataLength).order(ByteOrder.LITTLE_ENDIAN);

        buf.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(36 + dataLength);        // 后续字节数
        buf.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buf.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(16);                     // PCM 子块大小
        buf.putShort((short) 1);            // 1 = PCM
        buf.putShort((short) 1);            // 声道数
        buf.putInt(SAMPLE_RATE);
        buf.putInt(byteRate);
        buf.putShort((short) blockAlign);
        buf.putShort((short) 16);           // 位深
        buf.put("data".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(dataLength);
        if (dataLength > 0) {
            buf.put(pcm);
        }
        return buf.array();
    }
}

