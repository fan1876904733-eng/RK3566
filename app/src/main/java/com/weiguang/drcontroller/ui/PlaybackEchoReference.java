package com.weiguang.drcontroller.ui;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Conservative block echo subtraction using the exact PCM sent to playback. */
final class PlaybackEchoReference {
    private final short[] samples;
    private final int rate;
    private final long startedNanos;

    private PlaybackEchoReference(short[] samples, int rate, long startedNanos) {
        this.samples = samples;
        this.rate = rate;
        this.startedNanos = startedNanos;
    }

    static PlaybackEchoReference fromWav(byte[] wav, long startedNanos) {
        if (wav.length < 44) return null;
        ByteBuffer data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        if (data.getInt(0) != 0x46464952 || data.getInt(8) != 0x45564157) return null;
        int rate = 0;
        for (int offset = 12; offset <= wav.length - 8;) {
            int tag = data.getInt(offset);
            int length = data.getInt(offset + 4);
            int body = offset + 8;
            if (length < 0 || length > wav.length - body) return null;
            if (tag == 0x20746d66 && length >= 16) {
                if (data.getShort(body) != 1 || data.getShort(body + 2) != 1
                        || data.getShort(body + 14) != 16) return null;
                rate = data.getInt(body + 4);
            } else if (tag == 0x61746164 && rate >= 8000 && rate <= 48000) {
                short[] samples = new short[length / 2];
                data.position(body);
                data.asShortBuffer().get(samples);
                return new PlaybackEchoReference(samples, rate, startedNanos);
            }
            offset = body + length + (length & 1);
        }
        return null;
    }

    void suppress(short[] mic, int count, int micRate, long endNanos) {
        if (count < 80 || micRate <= 0) return;
        double step = (double) rate / micRate;
        int expected = (int) ((endNanos - startedNanos) * (rate / 1e9) - count * step);
        int from = Math.max(0, expected - rate * 350 / 1000);
        int to = Math.min(samples.length - 1 - (int) ((count - 1) * step),
                expected + rate * 50 / 1000);
        if (from > to) return;
        double micEnergy = 1;
        for (int i = 0; i < count; i += 6) micEnergy += (double) mic[i] * mic[i];
        int best = from;
        double bestScore = 0;
        double gain = 0;
        for (int pass = 0; pass < 2; pass++) {
            int lo = pass == 0 ? from : Math.max(from, best - 5);
            int hi = pass == 0 ? to : Math.min(to, best + 5);
            for (int offset = lo; offset <= hi; offset += pass == 0 ? 5 : 1) {
                double cross = 0, refEnergy = 1;
                for (int i = 0; i < count; i += 6) {
                    int ref = samples[offset + (int) (i * step)];
                    cross += (double) mic[i] * ref;
                    refEnergy += (double) ref * ref;
                }
                double score = Math.abs(cross) / Math.sqrt(micEnergy * refEnergy);
                if (score > bestScore) {
                    bestScore = score;
                    best = offset;
                    gain = cross / refEnergy;
                }
            }
        }
        if (bestScore < 0.48 || Math.abs(gain) > 4) return;
        for (int i = 0; i < count; i++) {
            int clean = (int) (mic[i] - gain * samples[best + (int) (i * step)]);
            mic[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, clean));
        }
    }
}
