package com.yadanar.burmesekeyboard;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Prepares captured 16 kHz mono speech PCM for cloud transcription:
 *  1. Normalizes quiet microphone speech (VOICE_RECOGNITION disables hardware AGC on many phones)
 *     up to a clean -3 dBFS target without over-boosting room noise or clipping plosives.
 *  2. Compresses 16-bit PCM (~32 KB/s) into hardware MPEG-4 ADTS AAC-LC (~3-4 KB/s, ~10x smaller)
 *     in <25 ms via Android MediaCodec, falling back cleanly to RIFF/WAV if unavailable.
 */
final class AudioConditioner {
    static final class EncodedAudio {
        final String mimeType;
        final byte[] bytes;

        EncodedAudio(String mimeType, byte[] bytes) {
            this.mimeType = mimeType;
            this.bytes = bytes;
        }
    }

    private static final int TARGET_PEAK = 23_000; // ~ -3 dBFS
    private static final int MIN_SIGNAL_PEAK = 350; // ignore pure silence/hiss
    private static final float MAX_GAIN = 5.5f;
    private static final int AAC_BITRATE = 28_000; // 28 kbps mono 16 kHz AAC-LC: transparent speech

    private AudioConditioner() {}

    /** Boosts quiet speech smoothly so soft Burmese consonants/tones and English endings are clear. */
    static short[] normalizeSpeech(short[] pcm) {
        if (pcm == null || pcm.length == 0) {
            return pcm;
        }
        int peak = 0;
        for (short s : pcm) {
            int abs = s == Short.MIN_VALUE ? 32767 : Math.abs(s);
            if (abs > peak) {
                peak = abs;
            }
        }
        if (peak < MIN_SIGNAL_PEAK || peak >= TARGET_PEAK) {
            return pcm;
        }
        float gain = Math.min(MAX_GAIN, TARGET_PEAK / (float) peak);
        if (gain <= 1.12f) {
            return pcm;
        }
        short[] out = new short[pcm.length];
        for (int i = 0; i < pcm.length; i++) {
            int scaled = Math.round(pcm[i] * gain);
            if (scaled > 32767) {
                scaled = 32767;
            } else if (scaled < -32768) {
                scaled = -32768;
            }
            out[i] = (short) scaled;
        }
        return out;
    }

    /** Encodes 16 kHz mono PCM to ADTS AAC ("audio/aac"), falling back to WAV ("audio/wav"). */
    static EncodedAudio encodeForCloud(short[] rawPcm, int sampleRate) {
        short[] pcm = normalizeSpeech(rawPcm);
        if (sampleRate == 16_000) {
            try {
                byte[] aac = encodeAdtsAac16kMono(pcm);
                if (aac != null && aac.length > 14) {
                    return new EncodedAudio("audio/aac", aac);
                }
            } catch (Throwable ignored) {
                // Fall back to WAV on JVM tests or devices without hardware/software AAC encoder.
            }
        }
        return new EncodedAudio("audio/wav", GeminiCorrector.encodeWav(pcm, sampleRate));
    }

    static void writeAdtsHeader(byte[] header, int payloadLength, int freqIdx, int chanCfg) {
        int profile = 2; // AAC-LC
        int fullLen = payloadLength + 7;
        header[0] = (byte) 0xFF;
        header[1] = (byte) 0xF1; // MPEG-4, Layer 0, no CRC
        header[2] = (byte) (((profile - 1) << 6) | (freqIdx << 2) | (chanCfg >> 2));
        header[3] = (byte) (((chanCfg & 3) << 6) | (fullLen >> 11));
        header[4] = (byte) ((fullLen & 0x7FF) >> 3);
        header[5] = (byte) (((fullLen & 7) << 5) | 0x1F);
        header[6] = (byte) 0xFC;
    }

    private static byte[] encodeAdtsAac16kMono(short[] pcm) throws Exception {
        MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16_000, 1);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384);

        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, pcm.length / 4));
        byte[] adts = new byte[7];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();

            int sampleOffset = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            int safetyLoops = 0;
            final int maxLoops = (pcm.length / 256) + 400;

            while (!outputDone && safetyLoops++ < maxLoops) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(5_000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            inBuf.clear();
                            int maxShorts = inBuf.remaining() / 2;
                            int count = Math.min(maxShorts, pcm.length - sampleOffset);
                            if (count <= 0) {
                                long ptsUs = (sampleOffset * 1_000_000L) / 16_000L;
                                codec.queueInputBuffer(inIdx, 0, 0, ptsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                for (int i = 0; i < count; i++) {
                                    short s = pcm[sampleOffset + i];
                                    inBuf.put((byte) (s & 0xff));
                                    inBuf.put((byte) ((s >>> 8) & 0xff));
                                }
                                long ptsUs = (sampleOffset * 1_000_000L) / 16_000L;
                                sampleOffset += count;
                                codec.queueInputBuffer(inIdx, 0, count * 2, ptsUs, 0);
                            }
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, 5_000);
                if (outIdx >= 0) {
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                        ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                        if (outBuf != null) {
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            writeAdtsHeader(adts, info.size, 8 /* 16000 Hz */, 1 /* mono */);
                            out.write(adts, 0, 7);
                            byte[] payload = new byte[info.size];
                            outBuf.get(payload);
                            out.write(payload, 0, info.size);
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            return outputDone ? out.toByteArray() : null;
        } finally {
            try {
                codec.stop();
            } catch (RuntimeException ignored) {}
            try {
                codec.release();
            } catch (RuntimeException ignored) {}
        }
    }
}
