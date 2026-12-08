package com.weiguang.drcontroller.ui;

import android.util.Log;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

final class PlaybackAudioTrace implements AutoCloseable {
    private final BufferedOutputStream output;
    private final byte[] pair = new byte[4];

    private PlaybackAudioTrace(File file) throws IOException {
        output = new BufferedOutputStream(new FileOutputStream(file));
    }

    static PlaybackAudioTrace startIfArmed(File cache) {
        if (!new File(cache, "arm-playback-trace").delete()) {
            return null;
        }
        try {
            PlaybackAudioTrace trace = new PlaybackAudioTrace(new File(cache, "playback-trace.pcm"));
            Log.i("WAKE", "Playback audio trace started");
            return trace;
        } catch (IOException error) {
            Log.w("WAKE", "Cannot open playback audio trace", error);
            return null;
        }
    }

    void append(short[] raw, int offset, float[] clean) throws IOException {
        for (int i = 0; i < clean.length; i++) {
            int before = raw[offset + i];
            int after = Math.max(-32768, Math.min(32767, Math.round(clean[i] * 32768f)));
            pair[0] = (byte) before;
            pair[1] = (byte) (before >> 8);
            pair[2] = (byte) after;
            pair[3] = (byte) (after >> 8);
            output.write(pair);
        }
    }

    @Override public void close() {
        try {
            output.close();
            Log.i("WAKE", "Playback audio trace finished");
        } catch (IOException error) {
            Log.w("WAKE", "Cannot finish playback audio trace", error);
        }
    }
}
