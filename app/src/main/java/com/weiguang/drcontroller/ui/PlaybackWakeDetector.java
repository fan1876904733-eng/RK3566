package com.weiguang.drcontroller.ui;

import android.content.res.AssetManager;
import cn.enaium.webrtc.aec3.*;
import com.k2fsa.sherpa.onnx.*;

final class PlaybackWakeDetector implements AutoCloseable {
    static final boolean AUDIO_PREPROCESSING_ENABLED = false;
    private static final int RATE = 16000;
    private static final int FRAME = RATE / 100;
    private static final int HOP = RATE / 5;

    private final KeywordSpotter spotter;
    private final OnlineStream stream;
    private final Aec3Environment environment = Aec3_jvmKt.createAec3Environment();
    private final Aec3Factory factory = Aec3_jvmKt.createAec3Factory();
    private final Aec3EchoControl control =
            AUDIO_PREPROCESSING_ENABLED ? Aec3_jvmKt.createAec3EchoControl(factory, environment, RATE, 1, 1) : null;
    private final Aec3AudioBuffer render = AUDIO_PREPROCESSING_ENABLED ? Aec3_jvmKt.createAec3AudioBuffer(RATE, 1) : null;
    private final Aec3AudioBuffer capture = AUDIO_PREPROCESSING_ENABLED ? Aec3_jvmKt.createAec3AudioBuffer(RATE, 1) : null;
    private final float[] renderFrame = new float[FRAME];
    private final float[] micFrame = new float[FRAME];
    private final short[] micWindow = new short[3 * HOP];
    private final float[] aecWindow = new float[3 * HOP];
    private PlaybackEchoReference currentReference;
    private int buffered;
    private int history;

    PlaybackWakeDetector(AssetManager assets) {
        KeywordSpotterConfig config = new KeywordSpotterConfig();
        config.setModelConfig(KeywordSpotterKt.getKwsModelConfig(0));
        config.setKeywordsFile("playback-wake-keywords.txt");
        spotter = new KeywordSpotter(assets, config);
        stream = spotter.createStream("");
    }

    boolean accept(PlaybackEchoReference reference, short[] samples, int count, long endNanos, PlaybackAudioTrace trace) {
        if (!AUDIO_PREPROCESSING_ENABLED) {
            float[] raw = new float[count];
            for (int i = 0; i < count; i++) raw[i] = samples[i] / 32768f;
            if (trace != null) {
                try {
                    trace.append(samples, 0, raw);
                } catch (java.io.IOException error) {
                    android.util.Log.w("WAKE", "Cannot write raw playback audio trace", error);
                }
            }
            return detect(raw);
        }
        if (reference != currentReference) {
            reset();
            currentReference = reference;
        }
        for (int offset = 0; offset + FRAME <= count; offset += FRAME) {
            long frameStart = endNanos - (count - offset) * 1_000_000_000L / RATE;
            reference.readFrame(renderFrame, frameStart);
            for (int i = 0; i < FRAME; i++) {
                micFrame[i] = samples[offset + i] / 32768f;
            }
            render.writeChannel(0, renderFrame);
            control.analyzeRender(render);
            capture.writeChannel(0, micFrame);
            control.analyzeCapture(capture);
            control.processCapture(capture, false);
            float[] aec = capture.readChannel(0);
            System.arraycopy(samples, offset, micWindow, buffered, FRAME);
            System.arraycopy(aec, 0, aecWindow, buffered, FRAME);
            buffered += FRAME;
            if (buffered < history + 2 * HOP) continue;

            float[] residual = reference.subtractAlignedEcho(micWindow, buffered,
                    frameStart + 10_000_000L);
            float[] options = residual == null ? aecWindow : residual;
            float[] clean = java.util.Arrays.copyOfRange(options, history, history + HOP);
            if (trace != null) {
                try {
                    trace.append(micWindow, history, clean);
                } catch (java.io.IOException error) {
                    android.util.Log.w("WAKE", "Cannot write playback audio trace", error);
                    trace.close();
                    trace = null;
                }
            }
            int retained = buffered - history;
            System.arraycopy(micWindow, history, micWindow, 0, retained);
            System.arraycopy(aecWindow, history, aecWindow, 0, retained);
            buffered = retained;
            history = HOP;

            if (detect(clean)) return true;
        }
        return false;
    }

    private boolean detect(float[] audio) {
        stream.acceptWaveform(audio, RATE);
        while (spotter.isReady(stream)) {
            spotter.decode(stream);
            if (!spotter.getResult(stream).getKeyword().isEmpty()) {
                reset();
                return true;
            }
        }
        return false;
    }

    void reset() {
        buffered = 0;
        history = 0;
        currentReference = null;
        spotter.reset(stream);
    }

    @Override public void close() {
        stream.release();
        spotter.release();
        closeNative(capture);
        closeNative(render);
        closeNative(control);
        closeNative(factory);
        closeNative(environment);
    }
    private static void closeNative(AutoCloseable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (Exception e) {
            android.util.Log.w("WAKE", "Unable to release AEC3 resource", e);
        }
    }
}