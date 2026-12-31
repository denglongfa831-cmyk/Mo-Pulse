package com.moqiu.monex.pulse.recording;

/** Guarded by muxerLock. A replay snapshot only creates its MP4 at export time. */
final class AudioStartup {
    private long startMs;
    private boolean replay;

    void reset(boolean replay, long nowMs) {
        this.replay = replay;
        startMs = replay ? -1 : nowMs;
    }

    void pauseReplay() {
        if (replay) startMs = -1;
    }

    long waitedMs(boolean hasVideo, long nowMs) {
        if (startMs < 0 && hasVideo) startMs = nowMs;
        return startMs < 0 ? 0 : nowMs - startMs;
    }

    boolean acceptsLateAudio() {
        return replay;
    }
}
