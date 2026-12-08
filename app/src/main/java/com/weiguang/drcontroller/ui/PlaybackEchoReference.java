package com.weiguang.drcontroller.ui;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Conservative block echo subtraction using the exact PCM sent to playback. */
final class PlaybackEchoReference {
    private final short[] samples;
    private final int rate;
    private volatile long startedNanos;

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

    void alignToPlayback(android.media.MediaTimestamp timestamp) {
        if (timestamp == null || timestamp.getMediaClockRate() != 1f) return;
        long clockOffset = android.os.SystemClock.elapsedRealtimeNanos() - System.nanoTime();
        startedNanos = timestamp.getAnchorSytemNanoTime() + clockOffset
                - timestamp.getAnchorMediaTimeUs() * 1000L;
    }

    void readFrame(float[] frame, long frameStartNanos) {
        double first = (frameStartNanos - startedNanos) * (rate / 1e9);
        for (int i = 0; i < frame.length; i++) {
            int index = (int) Math.floor(first + i * rate / 16000.0);
            frame[i] = index >= 0 && index < samples.length ? samples[index] / 32768f : 0f;
        }
    }

    /**
     * Fits a short acoustic filter to the aligned loudspeaker signal. The residual
     * contains microphone audio that cannot be explained by the reference.
     */
    float[] subtractAlignedEcho(short[] mic, int count, long endNanos) {
        if (rate != 16000 || count < 320) return null;
        int expected = (int) ((endNanos - startedNanos) * (rate / 1e9)) - count;
        int from = Math.max(128, expected - 8000);
        int to = Math.min(samples.length - count - 128, expected + 8000);
        if (from > to) return null;

        int length = to - from + count;
        int fftSize = Integer.highestOneBit(length + count - 2) << 1;
        double[] renderReal = new double[fftSize];
        double[] renderImag = new double[fftSize];
        double[] micReal = new double[fftSize];
        double[] micImag = new double[fftSize];
        double[] energy = new double[length + 1];
        for (int i = 0; i < length; i++) {
            double value = samples[from + i];
            renderReal[i] = value;
            energy[i + 1] = energy[i] + value * value;
        }
        double micEnergy = 1;
        for (int i = 0; i < count; i++) {
            double value = mic[i];
            micReal[count - 1 - i] = value;
            micEnergy += value * value;
        }
        transform(renderReal, renderImag, false);
        transform(micReal, micImag, false);
        for (int i = 0; i < fftSize; i++) {
            double real = renderReal[i] * micReal[i] - renderImag[i] * micImag[i];
            renderImag[i] = renderReal[i] * micImag[i] + renderImag[i] * micReal[i];
            renderReal[i] = real;
        }
        transform(renderReal, renderImag, true);
        int best = from;
        double bestScore = 0;
        for (int i = 0; i <= to - from; i++) {
            double cross = renderReal[i + count - 1];
            double score = cross * cross / ((1 + energy[i + count] - energy[i]) * micEnergy);
            if (score > bestScore) {
                best = from + i;
                bestScore = score;
            }
        }
        if (bestScore < 0.01) return null;

        // Start at the dominant path and fit the nearby reflections as well.
        int taps = 256;
        int first = best - 128;
        double[] weights = new double[taps];
        double[] gradient = new double[taps];
        for (int i = 0; i < count; i += 5) {
            for (int tap = 0; tap < taps; tap++) {
                gradient[tap] += (double) mic[i] * samples[first + i + tap];
            }
        }
        double[] direction = gradient.clone();
        double[] product = new double[taps];
        double norm = dot(gradient, gradient);
        for (int iteration = 0; iteration < 56 && norm > 1; iteration++) {
            for (int tap = 0; tap < taps; tap++) product[tap] = 1e8 * direction[tap];
            for (int i = 0; i < count; i += 5) {
                double projected = 0;
                for (int tap = 0; tap < taps; tap++) projected += direction[tap] * samples[first + i + tap];
                for (int tap = 0; tap < taps; tap++) product[tap] += projected * samples[first + i + tap];
            }
            double advance = norm / dot(direction, product);
            for (int tap = 0; tap < taps; tap++) {
                weights[tap] += advance * direction[tap];
                gradient[tap] -= advance * product[tap];
            }
            double nextNorm = dot(gradient, gradient);
            for (int tap = 0; tap < taps; tap++) direction[tap] = gradient[tap] + nextNorm / norm * direction[tap];
            norm = nextNorm;
        }
        float[] residual = new float[count];
        for (int i = 0; i < count; i++) {
            double predicted = 0;
            for (int tap = 0; tap < taps; tap++) predicted += weights[tap] * samples[first + i + tap];
            residual[i] = (float) Math.max(-1f, Math.min(1f, (mic[i] - predicted) / 32768f));
        }
        return residual;
    }

    private static void transform(double[] real, double[] imag, boolean inverse) {
        int n = real.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >>> 1;
            while ((j & bit) != 0) {
                j ^= bit;
                bit >>>= 1;
            }
            j ^= bit;
            if (i < j) {
                double swap = real[i];
                real[i] = real[j];
                real[j] = swap;
                swap = imag[i];
                imag[i] = imag[j];
                imag[j] = swap;
            }
        }
        for (int width = 2; width <= n; width <<= 1) {
            double angle = (inverse ? 2 : -2) * Math.PI / width;
            double stepReal = Math.cos(angle);
            double stepImag = Math.sin(angle);
            for (int start = 0; start < n; start += width) {
                double wr = 1;
                double wi = 0;
                for (int i = start; i < start + width / 2; i++) {
                    int j = i + width / 2;
                    double r = wr * real[j] - wi * imag[j];
                    double q = wr * imag[j] + wi * real[j];
                    real[j] = real[i] - r;
                    imag[j] = imag[i] - q;
                    real[i] += r;
                    imag[i] += q;
                    double next = wr * stepReal - wi * stepImag;
                    wi = wr * stepImag + wi * stepReal;
                    wr = next;
                }
            }
        }
        if (inverse) {
            for (int i = 0; i < n; i++) {
                real[i] /= n;
                imag[i] /= n;
            }
        }
    }

    private static double dot(double[] left, double[] right) {
        double sum = 0;
        for (int i = 0; i < left.length; i++) sum += left[i] * right[i];
        return sum;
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
