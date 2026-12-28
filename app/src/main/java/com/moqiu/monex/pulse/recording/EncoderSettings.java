package com.moqiu.monex.pulse.recording;

import android.media.MediaFormat;

/** Immutable input snapshot. Resolution indices follow RecorderX's fallback tiers. */
final class EncoderSettings {
    private final int width, height, resolution, fps;
    private final boolean playback;
    final int targetBps;

    EncoderSettings(int width, int height, int resolution, int fps, boolean playback) {
        this(width, height, resolution, fps, playback, 0);
    }

    EncoderSettings(int width, int height, int resolution, int fps, boolean playback, int targetBps) {
        this.targetBps = targetBps;
        this.width = width;
        this.height = height;
        this.resolution = resolution;
        this.fps = fps;
        this.playback = playback;
    }

    int estimatedBps() {
        int[] dims = getResolutionDimensions(resolution, 2, 2);
        return targetBps > 0 ? targetBps :
            RecordingSession.computeDynamicBitrate(dims[0], dims[1], fps, getVideoMimeType());
    }

    String getVideoMimeType() { return MediaFormat.MIMETYPE_VIDEO_HEVC; }
    int getAudioSource() { return playback ? 2 : 0; }
    int getResolution() { return resolution; }
    int getFpsValue() { return fps; }

    int[] getResolutionDimensions(int tier, int alignX, int alignY) {
        int shortSide = Math.min(width, height);
        int target = switch (tier) {
            case 2 -> 1440;
            case 3 -> 1080;
            case 4 -> 720;
            default -> shortSide;
        };
        double scale = Math.min(1d, (double) target / shortSide);
        return new int[]{
            RecordingSession.alignDimensionDown((int) Math.round(width * scale), alignX),
            RecordingSession.alignDimensionDown((int) Math.round(height * scale), alignY)
        };
    }
}
