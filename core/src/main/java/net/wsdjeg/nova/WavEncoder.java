package net.wsdjeg.nova;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * WAV 封装（服务端 ASR 的音频容器）
 *
 * POST /asr 要的是 WAV（Content-Type: audio/wav），而不管是 Android 的
 * AudioRecord 还是桌面的 TargetDataLine，抓到的都是裸 PCM：
 * 16kHz / 单声道 / 16bit。封装规则与平台无关，所以放在 core 里两端共用。
 *
 * 服务端按 WAV 头判别格式（415 只给不认识的容器），所以头里的采样率 /
 * 声道 / 位深必须如实填写，否则识别出来是噪音。
 */
public final class WavEncoder {

    /** 采样率：Vosk / whisper 通吃（服务端按 WAV 头解析，不写死） */
    public static final int SAMPLE_RATE = 16000;

    /** 单声道 16bit：每帧 2 字节 */
    public static final int BLOCK_ALIGN = 2;

    /** 位深 */
    public static final int BITS_PER_SAMPLE = 16;

    /**
     * WAV 头长度（44 字节）
     *
     * stop() 返回只含头的数据说明没录到样本，上层据此判断空录音、不上传。
     */
    public static final int WAV_HEADER_SIZE = 44;

    private WavEncoder() {
    }

    /** 把 16bit 单声道 PCM 封成 16kHz 的 WAV */
    public static byte[] toWav(byte[] pcm) {
        return toWav(pcm, SAMPLE_RATE);
    }

    /**
     * 把 16bit 单声道 PCM 封成 WAV（RIFF / fmt / data 三段）
     *
     * @param pcm        裸 PCM 数据，可为 null（等价于空）
     * @param sampleRate 采样率，写进 fmt 块
     */
    public static byte[] toWav(byte[] pcm, int sampleRate) {
        int dataLength = pcm == null ? 0 : pcm.length;
        int byteRate = sampleRate * BLOCK_ALIGN;
        ByteBuffer buf = ByteBuffer.allocate(WAV_HEADER_SIZE + dataLength)
                .order(ByteOrder.LITTLE_ENDIAN);

        buf.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(36 + dataLength);        // 后续字节数
        buf.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buf.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(16);                     // PCM 子块大小
        buf.putShort((short) 1);            // 1 = PCM
        buf.putShort((short) 1);            // 声道数
        buf.putInt(sampleRate);
        buf.putInt(byteRate);
        buf.putShort((short) BLOCK_ALIGN);
        buf.putShort((short) BITS_PER_SAMPLE);
        buf.put("data".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(dataLength);
        if (dataLength > 0) {
            buf.put(pcm);
        }
        return buf.array();
    }

    /**
     * 是否只有头、没有任何样本
     *
     * 空录音永远不该发到服务端：上层看到 true 就提示「没听清」而不是上传。
     */
    public static boolean isEmpty(byte[] wav) {
        return wav == null || wav.length <= WAV_HEADER_SIZE;
    }
}

