// Adapted from snap24/RecorderX 9219b072 (Apache-2.0), snap24 and contributors.
// MoPulse changes: hardware tiers, playback-only audio, clock, storage and shutdown.
// See assets/opensource/RecorderX-{LICENSE,NOTICE}.txt.
package com.moqiu.monex.pulse.recording;

import android.content.ContentValues;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.projection.MediaProjection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.util.Range;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class RecordingSession {
    private static final String TAG = "RecorderX_Session";
    private static final int PCM_BYTES_PER_FRAME = 4; // 16-bit stereo PCM
    private static final long MAX_PENDING_VIDEO_BYTES = 16L * 1024L * 1024L;
    private static final long MAX_PENDING_AUDIO_BYTES = 2L * 1024L * 1024L;
    private static final long MAX_MUXER_QUEUE_BYTES = 24L * 1024L * 1024L;
    private static final int MAX_MUXER_QUEUE_ITEMS = 600;
    private static final long MUXER_AUDIO_WAIT_TIMEOUT_MS = 2000L;
    private static final long EOS_DRAIN_TIMEOUT_MS = 2000L;
    private static final long MUXER_WRITER_JOIN_TIMEOUT_MS = 3000L;
    private static final long MAX_LEADING_SILENCE_US = 1_500_000L;
    private static final long MAX_MID_GAP_SILENCE_US = 1_000_000L;
    private static final long ENCODER_MONOTONIC_TOLERANCE_US = 5_000_000L;
    private static final long AUDIO_TIMESTAMP_SANITY_US = 500_000L;
    private static final long AUDIO_JITTER_WINDOW_US = 40_000L;
    private static final int MAX_CONSECUTIVE_AUDIO_READ_ERRORS = 10;

    static final class PauseInterval {
        final long startUs;
        final long endUs;

        PauseInterval(long startUs, long endUs) {
            this.startUs = startUs;
            this.endUs = endUs;
        }

        long durationUs() {
            return Math.max(0L, endUs - startUs);
        }
    }

    private final SampleBuffers buffers = new SampleBuffers();

    private final class EncodedSample {
        final boolean isVideo;
        final ByteBuffer data;
        final MediaCodec.BufferInfo info;

        EncodedSample(ByteBuffer src, MediaCodec.BufferInfo srcInfo, boolean isVideo) {
            this.isVideo = isVideo;
            this.data = buffers.copy(src, srcInfo.offset, srcInfo.size);
            this.info = new MediaCodec.BufferInfo();
            this.info.set(0, srcInfo.size, srcInfo.presentationTimeUs, srcInfo.flags);
        }
    }

    private final Context context;
    private final MediaProjection mediaProjection;
    private EncoderSettings settings;

    private MediaCodec videoEncoder;
    private MediaCodec audioEncoder;
    private volatile ReplayOutput replay;
    private volatile MediaFormat videoFormat, audioFormat;
    private TrackClock movieClock = new TrackClock(), replayClock = new TrackClock();
    private boolean movieStarted;
    private int movieVideo, movieAudio;
    private FrameLimiter limiter;
    private boolean limiterUnavailable;
    private int appliedBitrate;
    private final Handler control = new Handler(Looper.myLooper());
    private Runnable onReplayFailure;
    private java.util.function.Consumer<Boolean> visibility;
    public void setVisibilityListener(java.util.function.Consumer<Boolean> listener) {
        visibility = listener;
    }
    private Runnable onMovieFailure;
    private volatile MediaMuxer muxer;
    private AudioRecord audioRecord;
    private final Object audioRecordLock = new Object();
    private MediaFormat pendingAudioFormat = null;
    private VirtualDisplay virtualDisplay;
    private Surface inputSurface;
    private ParcelFileDescriptor pfd;

    private final Object muxerLock = new Object();
    private final Object muxerIoLock = new Object();
    private volatile int videoTrackIndex = -1;
    private volatile int audioTrackIndex = -1;
    private volatile boolean muxerStarted = false;
    private volatile boolean audioTrackAbandoned = false;
    private volatile boolean audioDrainCompleted = false;
    private volatile boolean writerStopRequested = false;
    private volatile boolean writerAbortRequested = false;
    private volatile boolean writerFailed = false;
    private final AtomicBoolean isRecording = new AtomicBoolean(false);
    private final AtomicBoolean isStopping = new AtomicBoolean(false);
    private final AtomicBoolean isPaused = new AtomicBoolean(false);
    private final AtomicBoolean released = new AtomicBoolean(false);
    private final AtomicBoolean audioFailureNotified = new AtomicBoolean(false);
    private volatile long eosDeadlineMs = 0L;
    private volatile boolean videoEosRequestedOrFailed = false;

    private final Object pauseLock = new Object();
    private volatile long firstVideoMonoUs = -1L;
    private long videoClockOffsetUs = 0L;
    private boolean videoClockOffsetResolved = false;
    private final AudioStartup audioStartup = new AudioStartup();
    private final ArrayDeque<EncodedSample> pendingVideoSamples = new ArrayDeque<>();
    private final ArrayDeque<EncodedSample> pendingAudioSamples = new ArrayDeque<>();
    private final ArrayDeque<EncodedSample> muxerWriteQueue = new ArrayDeque<>();
    private long pendingVideoBytes = 0L;
    private long pendingAudioBytes = 0L;
    private long muxerWriteQueueBytes = 0L;

    private Thread audioThread;
    private Thread videoThread;
    private Thread muxerWriterThread;
    private volatile int writerGeneration;

    private Uri outputUri;

    private volatile int activeWidth;
    private volatile int activeHeight;
    private volatile int activeFps;
    private volatile int activeBitrate;
    private volatile int activeBitrateMode;
    private volatile String activeMime;
    private volatile String activeCodecName;
    private volatile boolean activeIsSoftware;
    private volatile boolean activeBitrateClampedLow;
    private int requestedWidth;
    private int requestedHeight;
    private int requestedFps;
    private int requestedBitrate;
    private int requestedBitrateMode;
    private MediaProjection.Callback projectionCallback;

    private volatile int videoFrameCount = 0;
    private volatile long writtenVideoFrames = 0L;
    private volatile int sessionGeneration = 0;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object sessionLifecycleLock = new Object();
    private ByteBuffer cachedZeroAudioBuffer;
    private Runnable watchdogRunnable;
    private Runnable watchdogFollowupRunnable;

    public interface SessionListener {
        void onSystemStop();
    }
    private SessionListener listener;

    public void setListener(SessionListener listener) {
        this.listener = listener;
    }

    public Uri getOutputUri() { return outputUri; }

    public boolean isPaused() { return isPaused.get(); }

    public void pause() {
        if (isRecording.get() && isPaused.compareAndSet(false, true)) {
            synchronized (muxerLock) { audioStartup.pauseReplay(); }
            if (virtualDisplay != null) virtualDisplay.setSurface(null);
            if (videoEncoder != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                try {
                    Bundle params = new Bundle();
                    params.putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 1);
                    videoEncoder.setParameters(params);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to suspend video encoder", e);
                }
            }
            Log.i(TAG, "Session paused");
        }
    }

    public void resume() {
        if (isRecording.get() && isPaused.compareAndSet(true, false)) {
            synchronized (pauseLock) { pauseLock.notifyAll(); }
            if (videoEncoder != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    try {
                        Bundle params = new Bundle();
                        params.putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 0);
                        videoEncoder.setParameters(params);
                    } catch (Exception e) {
                        Log.w(TAG, "Failed to resume video encoder", e);
                    }
                }
                requestVideoSyncFrame();
            }
            virtualDisplay.setSurface(limiter == null ? inputSurface : limiter.getSurface());
            Log.i(TAG, "Session resumed");
        }
    }

    private void awaitCapture() throws InterruptedException {
        synchronized (pauseLock) {
            while (isPaused.get() && isRecording.get()) pauseLock.wait();
        }
    }

    static long adjustedTime(long sampleMonoUs, List<PauseInterval> intervals, long activeStart) {
        long offset = 0L;
        for (PauseInterval interval : intervals) {
            if (sampleMonoUs <= interval.startUs) break;
            offset += Math.min(interval.durationUs(), sampleMonoUs - interval.startUs);
        }
        if (activeStart >= 0 && sampleMonoUs > activeStart) offset += sampleMonoUs - activeStart;
        return sampleMonoUs - offset;
    }

    public RecordingSession(Context context, MediaProjection mediaProjection, EncoderSettings settings, ReplayOutput replay) {
        this.replay = replay;
        this.context = context != null ? context.getApplicationContext() : null;
        this.mediaProjection = mediaProjection;
        this.settings = settings;
    }

    public void start() throws IOException {
        synchronized (sessionLifecycleLock) {
            if (released.get()) {
                throw new IOException("Recording session already stopped");
            }
            Log.i(TAG, "start() called. Initializing session components...");
            resetMuxerAndTimingState();

            try {
                if (replay == null) startMovie();

                setupVideoEncoder();
                if (replay != null) replay.configure(activeBitrate, 1);
                reportNegotiatedVideoConfig(settings.getVideoMimeType());

                if (settings.getAudioSource() != 0) {
                    try {
                        setupAudioEncoder();
                        if (audioEncoder != null) {
                            audioEncoder.start();
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Audio setup failed, falling back to video-only", e);
                        releaseAudioResources();
                        audioTrackAbandoned = true;
                        notifyAudioFallbackToast();
                    }
                } else {
                    audioTrackAbandoned = true;
                }

                isRecording.set(true);
                Log.d(TAG, "Starting encoders...");

                int density = context.getResources().getConfiguration().densityDpi;
                if (virtualDisplay == null) {
                    Log.d(TAG, "Registering MediaProjection callback...");
                    if (projectionCallback != null) {
                        mediaProjection.unregisterCallback(projectionCallback);
                    }
                    projectionCallback = new MediaProjection.Callback() {
                        @Override
                        public void onCapturedContentVisibilityChanged(boolean visible) {
                            if (!released.get()) control.post(() -> visibility.accept(visible));
                        }

                        @Override
                        public void onStop() {
                            if (released.get()) {
                                Log.i(TAG, "Ignoring onStop() for an already-released session");
                                return;
                            }
                            Log.i(TAG, "MediaProjection onStop() triggered by system");
                            if (listener != null) {
                                listener.onSystemStop();
                            } else {
                                stop();
                            }
                        }
                    };
                    mediaProjection.registerCallback(projectionCallback, mainHandler);

                    Log.d(TAG, "Creating VirtualDisplay (" + activeWidth + "x" + activeHeight + "@" + activeFps + "fps)...");
                    virtualDisplay = mediaProjection.createVirtualDisplay("MoPulse",
                            activeWidth, activeHeight, density,
                            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                            null, null, null);

                    if (virtualDisplay == null) {
                        throw new IOException("Failed to create virtual display");
                    }
                } else {
                    // Android 14+ grants exactly one display. A format change only resizes it.
                    virtualDisplay.resize(activeWidth, activeHeight, density);
                }
                if (replay != null) pause();
                else virtualDisplay.setSurface(inputSurface);
                startEncodingThreads();
                Log.i(TAG, "Recording session started successfully");
            } catch (Exception e) {
                Log.e(TAG, "CRITICAL: Failed to start recording session", e);
                stop();
                throw e;
            }
        }
    }

    private List<MediaCodecInfo> selectCandidateEncoders(String mime, boolean requireHardware) {
        List<MediaCodecInfo> hwCandidates = new ArrayList<>();
        List<MediaCodecInfo> swCandidates = new ArrayList<>();
        boolean isAv1 = MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime);
        MediaCodecInfo[] infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();

        for (MediaCodecInfo info : infos) {
            if (!info.isEncoder()) continue;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias()) continue;
            boolean supportsMime = false;
            for (String type : info.getSupportedTypes()) {
                if (type.equalsIgnoreCase(mime)) {
                    supportsMime = true;
                    break;
                }
            }
            if (!supportsMime) continue;

            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                if (caps == null || !supportsSurfaceInput(caps)) continue;
                if (info.isHardwareAccelerated()) {
                    hwCandidates.add(info);
                } else if (!requireHardware || isAv1) {
                    swCandidates.add(info);
                }
            } catch (Exception ignored) {}
        }

        List<MediaCodecInfo> ordered = new ArrayList<>(hwCandidates.size() + swCandidates.size());
        ordered.addAll(hwCandidates);
        ordered.addAll(swCandidates);
        return ordered;
    }

    private boolean supportsSurfaceInput(MediaCodecInfo.CodecCapabilities caps) {
        if (caps.colorFormats == null) return false;
        for (int colorFormat : caps.colorFormats) {
            if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) {
                return true;
            }
        }
        return false;
    }

    static int alignDimensionDown(int value, int alignment) {
        if (alignment <= 1) return value;
        int aligned = (value / alignment) * alignment;
        return aligned > 0 ? aligned : value;
    }

    private int selectBestProfileLevel(
            MediaCodecInfo.CodecCapabilities caps,
            int targetProfile,
            int width,
            int height,
            int fps,
            String mime) {
        if (caps == null || caps.profileLevels == null) return -1;

        long macroblocksPerSec = (long) ((width + 15) / 16) * ((height + 15) / 16) * fps;
        int requiredLevel;
        if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)) {
            if (macroblocksPerSec <= 108_000L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel31;
            else if (macroblocksPerSec <= 245_760L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel41;
            else if (macroblocksPerSec <= 522_240L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel42;
            else if (macroblocksPerSec <= 589_824L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel5;
            else if (macroblocksPerSec <= 983_040L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel51;
            else if (macroblocksPerSec <= 2_073_600L) requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel52;
            else requiredLevel = MediaCodecInfo.CodecProfileLevel.AVCLevel6;
        } else if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)) {
            long lumaSamplesPerSec = (long) width * height * fps;
            if (lumaSamplesPerSec <= 33_423_360L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel31;
            else if (lumaSamplesPerSec <= 66_846_720L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4;
            else if (lumaSamplesPerSec <= 133_693_440L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41;
            else if (lumaSamplesPerSec <= 267_386_880L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5;
            else if (lumaSamplesPerSec <= 534_773_760L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51;
            else if (lumaSamplesPerSec <= 1_069_547_520L) requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel52;
            else requiredLevel = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel6;
        } else {
            return -1;
        }

        int bestMeetingLevel = -1;
        int maxSupportedLevel = -1;
        for (MediaCodecInfo.CodecProfileLevel pl : caps.profileLevels) {
            if (pl.profile != targetProfile) continue;
            if (pl.level > maxSupportedLevel) {
                maxSupportedLevel = pl.level;
            }
            if (pl.level >= requiredLevel && (bestMeetingLevel == -1 || pl.level < bestMeetingLevel)) {
                bestMeetingLevel = pl.level;
            }
        }
        return bestMeetingLevel != -1 ? bestMeetingLevel : maxSupportedLevel;
    }

    private MediaFormat buildVideoFormat(
            String mime,
            int width,
            int height,
            int fps,
            int bitrate,
            int bitrateMode,
            int profile,
            int level,
            boolean includeRealTimePriority,
            boolean includeOperatingRate,
            boolean includeLatency) {
        MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, (float) fps);
        }

        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, replay == null ? 2 : 1);
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000L);
        format.setInteger(MediaFormat.KEY_BITRATE_MODE, bitrateMode);

        if (includeRealTimePriority) {
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        }
        if (includeOperatingRate) {
            format.setFloat(MediaFormat.KEY_OPERATING_RATE, (float) fps);
        }
        if (includeLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LATENCY, 1);
        }
        if (profile != -1) {
            format.setInteger(MediaFormat.KEY_PROFILE, profile);
            if (level != -1) {
                format.setInteger(MediaFormat.KEY_LEVEL, level);
            }
        }
        return format;
    }

    private static final class StartedVideoCodec {
        final MediaCodec codec;
        final Surface surface;

        StartedVideoCodec(MediaCodec codec, Surface surface) {
            this.codec = codec;
            this.surface = surface;
        }
    }

    private void safeReleaseCodec(MediaCodec codec) {
        if (codec != null) {
            try { codec.stop(); } catch (Exception ignored) {}
            try { codec.release(); } catch (Exception ignored) {}
        }
    }

    private void safeStopAudioRecord(AudioRecord record) {
        if (record != null) {
            try { record.stop(); } catch (Exception ignored) {}
        }
    }

    private void safeReleaseAudioRecord(AudioRecord record) {
        if (record != null) {
            safeStopAudioRecord(record);
            try { record.release(); } catch (Exception ignored) {}
        }
    }

    private void stopAudioCaptureRecords() {
        synchronized (audioRecordLock) { safeStopAudioRecord(audioRecord); }
    }

    private void releaseCaptureAudioRecords() {
        synchronized (audioRecordLock) {
            safeStopAudioRecord(audioRecord);
            safeReleaseAudioRecord(audioRecord);
            audioRecord = null;
        }
    }
    private void releaseEncoderAndSurface(MediaCodec codec, Surface surface) {
        safeReleaseCodec(codec);
        if (surface != null) {
            try { surface.release(); } catch (Exception ignored) {}
        }
    }

    private StartedVideoCodec configureAndStartCodecWithHints(
            String codecName,
            String mime,
            int width,
            int height,
            int fps,
            int bitrate,
            int bitrateMode,
            int profile,
            int level,
            boolean isSwEncoder) {
        boolean[][] hintConfigs = isSwEncoder
                ? new boolean[][]{{true, false, false}, {false, false, false}}
                : new boolean[][]{
                        {true, true, Build.VERSION.SDK_INT >= Build.VERSION_CODES.R},
                        {true, true, false},
                        {true, false, false},
                        {false, false, false}
                };

        for (boolean[] hints : hintConfigs) {
            MediaCodec candidate = null;
            Surface surface = null;
            try {
                candidate = MediaCodec.createByCodecName(codecName);
                MediaFormat format = buildVideoFormat(
                        mime, width, height, fps, bitrate, bitrateMode,
                        profile, level, hints[0], hints[1], hints[2]);
                candidate.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                surface = candidate.createInputSurface();
                candidate.start();
                return new StartedVideoCodec(candidate, surface);
            } catch (Exception e) {
                Log.w(TAG, "Codec " + codecName + " configure/start failed (priority=" + hints[0]
                        + ", opRate=" + hints[1] + ", latency=" + hints[2] + "): " + e.getMessage());
                releaseEncoderAndSurface(candidate, surface);
            }
        }
        return null;
    }

    private boolean isHighResRateSupported(
            MediaCodecInfo.VideoCapabilities videoCaps,
            int width,
            int height,
            int fps,
            boolean isSwEncoder) {
        return videoCaps.areSizeAndRateSupported(width, height, fps)
                || (!isSwEncoder && videoCaps.areSizeAndRateSupported(height, width, fps));
    }

    /** Computes a balanced bitrate in bps for dynamic bitrate mode based on final dimensions, FPS, and codec. */
    static int computeDynamicBitrate(int width, int height, int fps, String mime) {
        long pixels = Math.max(1L, (long) width * height);
        int safeFps = Math.max(1, fps);
        double resScale = Math.pow(pixels / 2_073_600.0d, 0.85d);
        double fpsScale = Math.pow(safeFps / 30.0d, 0.65d);
        double codecFactor = MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime)
                ? 0.70d
                : (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime) ? 0.78d : 1.0d);
        long rawBps = Math.round(5_000_000.0d * resScale * fpsScale * codecFactor);
        long roundedBps = ((rawBps + 500_000L) / 1_000_000L) * 1_000_000L;
        return (int) Math.max(2_000_000L, Math.min(32_000_000L, roundedBps));
    }

    private boolean tryConfigureVideoEncoder(
            String mime,
            int width,
            int height,
            int requestedTargetFps,
            int userBaseBitrate,
            int bitrateMode,
            boolean useHighProfile,
            boolean requireHardware) {
        List<MediaCodecInfo> candidates = selectCandidateEncoders(mime, requireHardware);
        for (MediaCodecInfo info : candidates) {
            StartedVideoCodec started = null;
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                if (caps == null) continue;
                MediaCodecInfo.VideoCapabilities videoCaps = caps.getVideoCapabilities();
                if (videoCaps == null) continue;

                MediaCodecInfo.EncoderCapabilities encCaps = caps.getEncoderCapabilities();
                if (encCaps != null && !encCaps.isBitrateModeSupported(bitrateMode)) {
                    Log.w(TAG, "Encoder " + info.getName() + " does not support bitrateMode=" + bitrateMode);
                    continue;
                }

                boolean isSwEncoder = !info.isHardwareAccelerated();
                int alignedWidth = alignDimensionDown(width, videoCaps.getWidthAlignment());
                int alignedHeight = alignDimensionDown(height, videoCaps.getHeightAlignment());
                boolean sizeSupported = videoCaps.isSizeSupported(alignedWidth, alignedHeight)
                        || (!isSwEncoder && videoCaps.isSizeSupported(alignedHeight, alignedWidth));
                if (!sizeSupported) {
                    Log.w(TAG, "Encoder " + info.getName() + " does not support size "
                            + alignedWidth + "x" + alignedHeight);
                    continue;
                }

                int effectiveFps = requestedTargetFps;
                if (!isHighResRateSupported(videoCaps, alignedWidth, alignedHeight, effectiveFps, isSwEncoder)) {
                    Log.w(TAG, "Encoder " + info.getName() + " rate ceiling exceeded for "
                            + alignedWidth + "x" + alignedHeight + "@" + effectiveFps + "fps");
                    continue;
                }

                int targetBitrate = (userBaseBitrate > 0)
                        ? userBaseBitrate
                        : computeDynamicBitrate(alignedWidth, alignedHeight, effectiveFps, mime);

                Range<Integer> bitrateRange = videoCaps.getBitrateRange();
                int effectiveBitrate = targetBitrate;
                boolean clampedLow = false;
                if (bitrateRange != null && !bitrateRange.contains(effectiveBitrate)) {
                    effectiveBitrate = Math.max(bitrateRange.getLower(), Math.min(effectiveBitrate, bitrateRange.getUpper()));
                    clampedLow = (userBaseBitrate > 0) && (effectiveBitrate < targetBitrate);
                    Log.w(TAG, "Bitrate " + targetBitrate + " clamped to hardware range ["
                            + bitrateRange.getLower() + ".." + bitrateRange.getUpper() + "] -> " + effectiveBitrate);
                }

                int profile = -1;
                int level = -1;
                if (useHighProfile) {
                    int desiredProfile = MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)
                            ? MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
                            : (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)
                                    ? MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
                                    : -1);
                    if (desiredProfile != -1) {
                        int matchedLevel = selectBestProfileLevel(caps, desiredProfile, alignedWidth, alignedHeight, effectiveFps, mime);
                        if (matchedLevel != -1) {
                            profile = desiredProfile;
                            level = matchedLevel;
                        }
                    }
                }

                started = configureAndStartCodecWithHints(
                        info.getName(), mime, alignedWidth, alignedHeight, effectiveFps,
                        effectiveBitrate, bitrateMode, profile, level, isSwEncoder);
                if (started == null) {
                    continue;
                }

                this.videoEncoder = started.codec;
                this.inputSurface = started.surface;
                this.activeWidth = alignedWidth;
                this.activeHeight = alignedHeight;
                this.activeFps = effectiveFps;
                this.activeBitrate = effectiveBitrate;
                this.activeBitrateMode = bitrateMode;
                this.activeMime = mime;
                this.activeCodecName = info.getName();
                this.activeIsSoftware = isSwEncoder;
                this.activeBitrateClampedLow = clampedLow;
                return true;
            } catch (Exception e) {
                Log.w(TAG, "Encoder fallback: Rejected " + width + "x" + height + "@" + requestedTargetFps
                        + "fps (" + info.getName() + "): " + e.getMessage());
                if (started != null) {
                    releaseEncoderAndSurface(started.codec, started.surface);
                }
            }
        }
        return false;
    }

    private String codecLabel(String mime) {
        if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)) return "H.265";
        if (MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime)) return "AV1";
        return "H.264";
    }

    private String bitrateModeLabel(int mode) {
        return mode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR ? "CBR" : "VBR";
    }

    // Report actual negotiated encoder parameters so fallbacks are never silent
    private void reportNegotiatedVideoConfig(String requestedMime) {
        if (activeBitrate != requestedBitrate || !activeMime.equals(requestedMime) || activeFps != requestedFps
                || activeWidth != requestedWidth || activeHeight != requestedHeight) {
            String message = "编码已调整为 " + codecLabel(activeMime) + " · " + activeWidth
                    + "×" + activeHeight + " · 上限 " + activeFps + " FPS · 目标 " + (activeBitrate / 1_000_000f) + " Mbps";
            mainHandler.post(() -> android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show());
        }
    }
    private boolean tryConfigureWithModeFallback(
            String mime,
            int width,
            int height,
            int fps,
            int userBitrate,
            int preferredMode,
            boolean allowHighProfile,
            boolean requireHardware) {
        if (allowHighProfile && tryConfigureVideoEncoder(mime, width, height, fps, userBitrate, preferredMode, true, requireHardware)) {
            return true;
        }
        if (tryConfigureVideoEncoder(mime, width, height, fps, userBitrate, preferredMode, false, requireHardware)) {
            return true;
        }
        if (preferredMode != MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) {
            return tryConfigureVideoEncoder(
                    mime, width, height, fps, userBitrate,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, false, requireHardware);
        }
        return false;
    }

    private int[] getPrimaryEncoderAlignments(String mime) {
        String queryMime = mime;
        List<MediaCodecInfo> candidates = selectCandidateEncoders(queryMime, true);
        if (candidates.isEmpty()) {
            queryMime = MediaFormat.MIMETYPE_VIDEO_AVC;
            candidates = selectCandidateEncoders(queryMime, true);
        }
        for (MediaCodecInfo info : candidates) {
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(queryMime);
                if (caps != null && caps.getVideoCapabilities() != null) {
                    MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
                    return new int[]{Math.max(2, vc.getWidthAlignment()), Math.max(2, vc.getHeightAlignment())};
                }
            } catch (Exception ignored) {}
        }
        return new int[]{2, 2};
    }

    private void setupVideoEncoder() throws IOException {
        String originalMime = settings.getVideoMimeType();
        int effectiveResIndex = settings.getResolution();
        int[] alignments = getPrimaryEncoderAlignments(originalMime);
        int[] originalDims = settings.getResolutionDimensions(effectiveResIndex, alignments[0], alignments[1]);
        int originalWidth = originalDims[0];
        int originalHeight = originalDims[1];

        int requestedUserFps = settings.getFpsValue();
        int targetFps = requestedUserFps;

        boolean dynamicBitrate = settings.targetBps == 0;
        int userBitrate = settings.targetBps;
        int originalBitrateMode = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR;

        this.requestedWidth = originalWidth;
        this.requestedHeight = originalHeight;
        this.requestedFps = requestedUserFps;
        this.requestedBitrate = dynamicBitrate
                ? computeDynamicBitrate(originalWidth, originalHeight, targetFps, originalMime)
                : userBitrate;
        this.requestedBitrateMode = originalBitrateMode;

        String safeMime = MediaFormat.MIMETYPE_VIDEO_AVC;
        String[] mimesToTry = originalMime.equals(safeMime)
                ? new String[]{originalMime}
                : new String[]{originalMime, safeMime};

        int[] dims1440 = settings.getResolutionDimensions(2, alignments[0], alignments[1]);
        int[] dims1080 = settings.getResolutionDimensions(3, alignments[0], alignments[1]);
        int[] dims720 = settings.getResolutionDimensions(4, alignments[0], alignments[1]);
        long requestedPixels = (long) originalWidth * originalHeight;
        List<int[]> fallbackTiers = buildFallbackResolutionTiers(
                mimesToTry, originalWidth, originalHeight, requestedPixels, dims1440, dims1080, dims720);

        // Step 1: Try user's exact resolution and FPS across candidate codecs (HW)
        if (tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, originalWidth, originalHeight,
                targetFps, userBitrate, originalBitrateMode, true, true)) {
            return;
        }

        // Step 2: If configure()/start()/rate rejected requested FPS at requested resolution, step FPS down first
        int[] fpsFallbacks = {165, 144, 120, 90, 60, 30, 24};
        for (int fallbackFps : fpsFallbacks) {
            if (fallbackFps < targetFps
                    && tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, originalWidth, originalHeight,
                            fallbackFps, userBitrate, originalBitrateMode, false, true)) {
                return;
            }
        }

        // Step 3: Step down through aspect-fitted hardware max bounds and lower resolution tiers (HW)
        for (int[] tier : fallbackTiers) {
            if (tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, tier[0], tier[1],
                    targetFps, userBitrate, originalBitrateMode, false, true)) {
                return;
            }
        }

        // Step 4: Explicit lower-FPS hardware fallback on lower resolution tiers if high-FPS tiers failed
        int[] lowerTierFps = {60, 30};
        for (int lowerFps : lowerTierFps) {
            if (targetFps > lowerFps) {
                for (int[] tier : fallbackTiers) {
                    if (tryConfigureDimensionAcrossMimes(mimesToTry, originalMime, tier[0], tier[1],
                            lowerFps, userBitrate, originalBitrateMode, false, true)) {
                        return;
                    }
                }
            }
        }

        throw new IOException("Failed to configure video encoder. Your device does not support screen recording.");
    }

    private void addAspectFittedTierIfSmaller(
            List<int[]> tiers,
            int baseW,
            int baseH,
            int maxW,
            int maxH,
            int alignW,
            int alignH,
            long maxPixels,
            long minPixels) {
        if (maxW <= 0 || maxH <= 0) return;
        double scale = Math.min((double) maxW / baseW, (double) maxH / baseH);
        if (scale >= 1.0d) return;
        int fitW = alignDimensionDown(Math.min(maxW, (int) Math.floor(baseW * scale + 1e-6d)), alignW);
        int fitH = alignDimensionDown(Math.min(maxH, (int) Math.floor(baseH * scale + 1e-6d)), alignH);
        if (fitW < 160 || fitH < 128) return;
        long pixels = (long) fitW * fitH;
        if (pixels >= maxPixels || pixels < minPixels) return;
        addUniqueResolutionTier(tiers, fitW, fitH);
    }

    private void addUniqueResolutionTier(List<int[]> tiers, int width, int height) {
        for (int[] existing : tiers) {
            if (existing[0] == width && existing[1] == height) {
                return;
            }
        }
        tiers.add(new int[]{width, height});
    }

    private List<int[]> buildFallbackResolutionTiers(
            String[] mimesToTry,
            int origW,
            int origH,
            long requestedPixels,
            int[] dims1440,
            int[] dims1080,
            int[] dims720) {
        List<int[]> tiers = new ArrayList<>();
        long minUsefulPixels = Math.min(requestedPixels, (long) dims720[0] * dims720[1]);

        for (String mime : mimesToTry) {
            for (MediaCodecInfo info : selectCandidateEncoders(mime, true)) {
                try {
                    MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                    if (caps == null || caps.getVideoCapabilities() == null) continue;
                    MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
                    Range<Integer> wRange = vc.getSupportedWidths();
                    Range<Integer> hRange = vc.getSupportedHeights();
                    if (wRange == null || hRange == null) continue;
                    int maxW = wRange.getUpper();
                    int maxH = hRange.getUpper();
                    int alignW = Math.max(2, vc.getWidthAlignment());
                    int alignH = Math.max(2, vc.getHeightAlignment());

                    // Swapped-allowed fit (e.g. tall 4K fitting within 3840 long side) and strict unswapped fit (e.g. height <= 2176)
                    int swappedMaxW = (origW >= origH) ? Math.max(maxW, maxH) : Math.min(maxW, maxH);
                    int swappedMaxH = (origW >= origH) ? Math.min(maxW, maxH) : Math.max(maxW, maxH);
                    addAspectFittedTierIfSmaller(tiers, origW, origH, swappedMaxW, swappedMaxH, alignW, alignH, requestedPixels, minUsefulPixels);
                    addAspectFittedTierIfSmaller(tiers, origW, origH, maxW, maxH, alignW, alignH, requestedPixels, minUsefulPixels);
                } catch (Exception ignored) {}
            }
        }

        int[][] presetTiers = {dims1440, dims1080, dims720};
        for (int[] preset : presetTiers) {
            if ((long) preset[0] * preset[1] < requestedPixels) {
                addUniqueResolutionTier(tiers, preset[0], preset[1]);
            }
        }

        tiers.sort((a, b) -> Long.compare((long) b[0] * b[1], (long) a[0] * a[1]));
        return tiers;
    }

    private boolean tryConfigureDimensionAcrossMimes(
            String[] mimesToTry,
            String originalMime,
            int width,
            int height,
            int fps,
            int userBitrate,
            int preferredMode,
            boolean allowHighProfileForOriginal,
            boolean requireHardware) {
        for (String mime : mimesToTry) {
            boolean useHighProfile = allowHighProfileForOriginal && mime.equals(originalMime);
            if (tryConfigureWithModeFallback(mime, width, height, fps, userBitrate, preferredMode, useHighProfile, requireHardware)) {
                return true;
            }
        }
        return false;
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void setupAudioEncoder() throws IOException {
        int requestedSampleRate = 48000;
        int bitRate = 128000;

        int channelConfig = AudioFormat.CHANNEL_IN_STEREO;
        int audioFormat = AudioFormat.ENCODING_PCM_16BIT;
        int[] candidateRates = {48000, 44100};
        int activeSampleRate = -1;
        for (int rate : candidateRates) {
            if (tryInitAudioRecords(rate, channelConfig, audioFormat)) {
                activeSampleRate = rate;
                break;
            }
            Log.w(TAG, "AudioRecord unsupported/failed at " + rate + "Hz, trying fallback rate");
        }

        if (activeSampleRate == -1) {
            throw new IOException("Failed to initialize AudioRecord at any supported sample rate");
        }
        if (activeSampleRate != requestedSampleRate) {
            Log.i(TAG, "Audio sample rate adjusted from " + requestedSampleRate + "Hz to " + activeSampleRate + "Hz");
        }

        MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, activeSampleRate, 2);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);

        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        audioEncoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
    }

    @android.annotation.SuppressLint("MissingPermission")
    private boolean tryInitAudioRecords(int sampleRate, int channelConfig, int audioFormat) {
        int minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat);
        if (minBuf <= 0) {
            return false;
        }
        int bufferSize = Math.max(minBuf * 4, 8192);
        AudioRecord primary = null;
        try {
            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            primary = new AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(audioFormat)
                            .setSampleRate(sampleRate)
                            .setChannelMask(channelConfig)
                            .build())
                    .setBufferSizeInBytes(bufferSize)
                    .build();
            if (primary.getState() != AudioRecord.STATE_INITIALIZED) {
                primary.release();
                return false;
            }

            synchronized (audioRecordLock) {
                audioRecord = primary;
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Exception initializing AudioRecord at " + sampleRate + "Hz", e);
            safeReleaseAudioRecord(primary);
            return false;
        }
    }

    private void releaseAudioResources() {
        MediaCodec encoderToRelease;
        synchronized (muxerLock) {
            encoderToRelease = audioEncoder;
            audioEncoder = null;
        }
        safeReleaseCodec(encoderToRelease);
        releaseCaptureAudioRecords();
    }

    private void notifyAudioFallbackToast() {
        if (released.get() || settings.getAudioSource() == 0) return;
        if (!audioFailureNotified.compareAndSet(false, true)) return;
        mainHandler.post(() ->
                android.widget.Toast.makeText(context, "内录不可用，仅录制画面", android.widget.Toast.LENGTH_LONG).show());
    }

    private void cancelWatchdogTimers() {
        if (watchdogRunnable != null) {
            mainHandler.removeCallbacks(watchdogRunnable);
            watchdogRunnable = null;
        }
        if (watchdogFollowupRunnable != null) {
            mainHandler.removeCallbacks(watchdogFollowupRunnable);
            watchdogFollowupRunnable = null;
        }
    }

    private void startEncodingThreads() {
        videoFrameCount = 0;
        writtenVideoFrames = 0L;
        synchronized (muxerLock) {
            audioStartup.reset(replay != null, SystemClock.elapsedRealtime());
        }

        final int expectedGen = sessionGeneration;
        writerGeneration = expectedGen;
        muxerWriterThread = new Thread(() -> runMuxerWriterLoop(expectedGen), "MuxerWriterThread");
        muxerWriterThread.start();

        videoThread = new Thread(() -> drainVideoEncoder(expectedGen), "VideoEncoderThread");
        videoThread.start();

        // WATCHDOG TIMER (ignores paused/stopped sessions and nudges static screens before stopping capture)
        cancelWatchdogTimers();
        watchdogRunnable = () -> {
            if (expectedGen != sessionGeneration || released.get() || isStopping.get()) {
                return;
            }
            if (isRecording.get() && !isPaused.get() && videoFrameCount == 0) {
                if (videoTrackIndex != -1) {
                    Log.w(TAG, "WATCHDOG: 0 frames produced in 2.5s (videoTrack ready). Requesting sync nudge for static screen...");
                    requestVideoSyncFrame();
                    watchdogFollowupRunnable = () -> {
                        if (expectedGen == sessionGeneration
                                && !released.get() && !isStopping.get()
                                && isRecording.get() && !isPaused.get()
                                && videoFrameCount == 0) {
                            Log.e(TAG, "WATCHDOG: Still 0 frames after sync nudge. Hardware choked!");
                            stopStalledSession();
                        }
                    };
                    mainHandler.postDelayed(watchdogFollowupRunnable, 1500L);
                } else {
                    Log.e(TAG, "WATCHDOG: 0 frames produced in 2.5s. Hardware choked!");
                    stopStalledSession();
                }
            }
        };
        mainHandler.postDelayed(watchdogRunnable, 2500L);

        if (audioEncoder != null) {
            audioThread = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
                } catch (Throwable ignored) {}
                try {
                    AudioRecord primaryRecord;
                    synchronized (audioRecordLock) {
                        primaryRecord = audioRecord;
                    }
                    if (audioEncoder != null && primaryRecord != null && expectedGen == sessionGeneration) {
                        if (primaryRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                            throw new IOException("AudioRecord failed to initialize");
                        }

                        // Standby has no capture consumer. Start once the first route is active.
                        awaitCapture();
                        if (!isRecording.get() || expectedGen != sessionGeneration) return;
                        primaryRecord.startRecording();

                        if (primaryRecord.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                            throw new IOException("AudioRecord failed to start");
                        }
                        drainAudio(expectedGen);
                    } else if (expectedGen == sessionGeneration) {
                        notifyAudioFallbackToast();
                        markAudioAbandonedAndTryStartMuxer(expectedGen);
                    }
                } catch (Exception e) {
                    if (expectedGen == sessionGeneration) {
                        Log.e(TAG, "Fatal audio thread error", e);
                        notifyAudioFallbackToast();
                        markAudioAbandonedAndTryStartMuxer(expectedGen);
                    }
                }
            }, "AudioEncoderThread");
            audioThread.start();
        }
    }

    private void drainBuffers(ArrayDeque<EncodedSample> queue) {
        while (!queue.isEmpty()) buffers.recycle(queue.removeFirst().data);
    }

    private void clearPendingSamplesLocked() {
        drainBuffers(pendingVideoSamples);
        drainBuffers(pendingAudioSamples);
        drainBuffers(muxerWriteQueue);
        pendingVideoBytes = 0L;
        pendingAudioBytes = 0L;
        muxerWriteQueueBytes = 0L;
    }

    private void openOutputMuxer(String fileName) throws IOException {
        // Remove only our own unpublished row after process death. A completed
        // item must survive even if the process died just after publication.
        android.content.SharedPreferences pending = context.getSharedPreferences("video_pending", 0);
        String previous = pending.getString("uri", null);
        if (previous != null) {
            try {
                context.getContentResolver().delete(Uri.parse(previous),
                        MediaStore.Video.Media.IS_PENDING + "=1 AND " +
                        MediaStore.Video.Media.OWNER_PACKAGE_NAME + "=?", new String[]{context.getPackageName()});
            } catch (Exception e) {
                Log.w(TAG, "Could not clear interrupted recording", e);
            }
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MoPulse");
        values.put(MediaStore.Video.Media.IS_PENDING, 1);
        outputUri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (outputUri == null) throw new IOException("Failed to create MediaStore entry");
        pending.edit().putString("uri", outputUri.toString()).apply();
        pfd = context.getContentResolver().openFileDescriptor(outputUri, "rw");
        if (pfd == null) throw new IOException("Failed to open FileDescriptor");
        muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }
    private void resetMuxerAndTimingState() {
        synchronized (muxerLock) {
            videoTrackIndex = -1;
            audioTrackIndex = -1;
            pendingAudioFormat = null;
            muxerStarted = false;
            audioTrackAbandoned = false;
            audioDrainCompleted = false;
            writerStopRequested = false;
            writerAbortRequested = false;
            writerFailed = false;
            firstVideoMonoUs = -1L;
            videoClockOffsetUs = 0L;
            videoClockOffsetResolved = false;
            clearPendingSamplesLocked();
        }
        isStopping.set(false);
        eosDeadlineMs = 0L;
        videoEosRequestedOrFailed = false;
        audioFailureNotified.set(false);
        activeFps = 0;
        activeBitrate = 0;
        activeBitrateMode = 0;
        activeMime = null;
        activeCodecName = null;
        activeIsSoftware = false;
        activeBitrateClampedLow = false;
        videoFrameCount = 0;
        writtenVideoFrames = 0L;
        isPaused.set(false);
        sessionGeneration++;
    }

    private void markAudioAbandonedAndTryStartMuxer(int expectedGen) {
        if (expectedGen != sessionGeneration) {
            return;
        }
        MediaCodec encoderToRelease = null;
        boolean needSync = false;
        synchronized (muxerLock) {
            if (expectedGen != sessionGeneration) {
                return;
            }
            encoderToRelease = audioEncoder;
            audioEncoder = null;
            pendingAudioFormat = null;
            audioTrackAbandoned = true;
            audioDrainCompleted = true;
            drainBuffers(pendingAudioSamples);
            pendingAudioBytes = 0L;
            needSync = maybeStartMuxerLocked();
        }
        safeReleaseCodec(encoderToRelease);
        releaseCaptureAudioRecords();
        if (needSync) {
            requestVideoSyncFrame();
        }
    }

    private long normalizeVideoToMonotonicUs(long rawVideoPtsUs) {
        if (!videoClockOffsetResolved) {
            long nowMonoUs = System.nanoTime() / 1000L;
            long deltaUs = nowMonoUs - rawVideoPtsUs;
            if (Math.abs(deltaUs) > ENCODER_MONOTONIC_TOLERANCE_US) {
                videoClockOffsetUs = deltaUs;
                Log.w(TAG, "Video PTS not on CLOCK_MONOTONIC (delta=" + (deltaUs / 1000L)
                        + "ms). Applying monotonic offset.");
            } else {
                videoClockOffsetUs = 0L;
            }
            videoClockOffsetResolved = true;
        }
        return rawVideoPtsUs + videoClockOffsetUs;
    }

    private void enqueuePendingVideoLocked(EncodedSample sample) {
        while (pendingVideoBytes + sample.info.size > MAX_MUXER_QUEUE_BYTES && !pendingVideoSamples.isEmpty()) {
            EncodedSample dropped = pendingVideoSamples.pollFirst();
            if (dropped != null) {
                buffers.recycle(dropped.data);
                pendingVideoBytes = Math.max(0L, pendingVideoBytes - dropped.info.size);
            }
        }
        pendingVideoSamples.addLast(sample);
        pendingVideoBytes += sample.info.size;
    }

    private void enqueuePendingAudioLocked(EncodedSample sample) {
        while (pendingAudioBytes + sample.info.size > MAX_PENDING_AUDIO_BYTES && !pendingAudioSamples.isEmpty()) {
            EncodedSample dropped = pendingAudioSamples.pollFirst();
            if (dropped != null) {
                buffers.recycle(dropped.data);
                pendingAudioBytes = Math.max(0L, pendingAudioBytes - dropped.info.size);
            }
        }
        pendingAudioSamples.addLast(sample);
        pendingAudioBytes += sample.info.size;
    }

    private boolean maybeStartMuxerLocked() {
        if (muxerStarted || (muxer == null && replay == null) || videoTrackIndex == -1) {
            return false;
        }

        boolean expectAudio = (audioEncoder != null) && !audioTrackAbandoned;
        boolean videoHasSample = !pendingVideoSamples.isEmpty();
        boolean audioReady = !expectAudio
                || (audioTrackIndex != -1 && (!pendingAudioSamples.isEmpty() || audioDrainCompleted))
                || (audioTrackIndex == -1 && audioDrainCompleted);

        long waitedMs = audioStartup.waitedMs(videoHasSample && !isPaused.get(), SystemClock.elapsedRealtime());
        boolean timedOutWaitingForAudio = expectAudio && !audioReady
                && (waitedMs >= MUXER_AUDIO_WAIT_TIMEOUT_MS || pendingVideoBytes >= MAX_PENDING_VIDEO_BYTES);

        if (!videoHasSample || (!audioReady && !timedOutWaitingForAudio)) {
            return false;
        }

        if (timedOutWaitingForAudio || (expectAudio && audioDrainCompleted && audioTrackIndex == -1)) {
            Log.w(TAG, "Audio not ready after " + waitedMs + "ms (audioTrack=" + audioTrackIndex
                    + ", pendingAudio=" + pendingAudioSamples.size()
                    + ", audioDrainCompleted=" + audioDrainCompleted
                    + "). Starting muxer without waiting further.");
            if (audioTrackIndex == -1 && (audioDrainCompleted || !audioStartup.acceptsLateAudio())) {
                audioTrackAbandoned = true;
                pendingAudioFormat = null;
                drainBuffers(pendingAudioSamples);
                pendingAudioBytes = 0L;
            }
        }

        trimLeadingNonKeyFramesLocked();
        if (pendingVideoSamples.isEmpty()) {
            return false;
        }

        // The stream is ready. The movie muxer starts lazily at its own first sync frame.
        muxerStarted = true;
        boolean firstVideoIsKeyFrame = flushPendingSamplesLocked();
        return !firstVideoIsKeyFrame;
    }

    private void trimLeadingNonKeyFramesLocked() {
        if (pendingVideoSamples.isEmpty()) return;
        if ((pendingVideoSamples.peekFirst().info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
            return;
        }
        boolean hasLaterKeyFrame = false;
        for (EncodedSample sample : pendingVideoSamples) {
            if ((sample.info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                hasLaterKeyFrame = true;
                break;
            }
        }
        if (!hasLaterKeyFrame) return;

        while (!pendingVideoSamples.isEmpty()
                && (pendingVideoSamples.peekFirst().info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) {
            EncodedSample dropped = pendingVideoSamples.pollFirst();
            if (dropped != null) {
                buffers.recycle(dropped.data);
                pendingVideoBytes = Math.max(0L, pendingVideoBytes - dropped.info.size);
            }
        }
    }

    private boolean flushPendingSamplesLocked() {
        boolean firstVideoIsKeyFrame = !pendingVideoSamples.isEmpty()
                && (pendingVideoSamples.peekFirst().info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;

        if (audioTrackIndex == -1) {
            drainBuffers(pendingAudioSamples);
            pendingAudioBytes = 0L;
        }

        while (!pendingVideoSamples.isEmpty() || !pendingAudioSamples.isEmpty()) {
            boolean takeVideo;
            if (pendingAudioSamples.isEmpty()) {
                takeVideo = true;
            } else if (pendingVideoSamples.isEmpty()) {
                takeVideo = false;
            } else {
                takeVideo = pendingVideoSamples.peekFirst().info.presentationTimeUs
                        <= pendingAudioSamples.peekFirst().info.presentationTimeUs;
            }

            if (takeVideo) {
                EncodedSample sample = pendingVideoSamples.pollFirst();
                if (sample != null) {
                    pendingVideoBytes = Math.max(0L, pendingVideoBytes - sample.info.size);
                    enqueueToWriterLocked(sample);
                }
            } else {
                EncodedSample sample = pendingAudioSamples.pollFirst();
                if (sample != null) {
                    pendingAudioBytes = Math.max(0L, pendingAudioBytes - sample.info.size);
                    enqueueToWriterLocked(sample);
                }
            }
        }
        return firstVideoIsKeyFrame;
    }

    private void enqueueToWriterLocked(EncodedSample sample) {
        int trackIndex = sample.isVideo ? videoTrackIndex : audioTrackIndex;
        if (!muxerStarted || (muxer == null && replay == null) || trackIndex == -1 || sample.info.size <= 0) {
            buffers.recycle(sample.data);
            return;
        }
        // Keep monotonic capture time until both independent output clocks have consumed it.
        muxerWriteQueue.addLast(sample);
        muxerWriteQueueBytes += sample.info.size;
        muxerLock.notifyAll();
    }

    private void postStopOnFatalError() {
        mainHandler.post(() -> {
            if (released.get() || isStopping.get()) {
                return;
            }
            if (listener != null) {
                listener.onSystemStop();
            } else {
                stop();
            }
        });
    }

    private void handleEncodedSample(int expectedGen, EncodedSample sample) {
        boolean needSync = false;
        synchronized (muxerLock) {
            if (expectedGen != sessionGeneration || writerAbortRequested || writerFailed || (muxer == null && replay == null)) {
                buffers.recycle(sample.data);
                return;
            }
            // The writer may already be caching video when the first real AAC packet arrives.
            if (!sample.isVideo && !audioTrackAbandoned && audioTrackIndex == -1 && pendingAudioFormat != null) {
                audioFormat = pendingAudioFormat;
                audioTrackIndex = 1;
                pendingAudioFormat = null;
            }
            if (muxerStarted) {
                int trackIndex = sample.isVideo ? videoTrackIndex : audioTrackIndex;
                if (trackIndex == -1) {
                    buffers.recycle(sample.data);
                    return;
                }
                while (((!muxerWriteQueue.isEmpty() && muxerWriteQueueBytes + sample.info.size > MAX_MUXER_QUEUE_BYTES)
                        || muxerWriteQueue.size() >= MAX_MUXER_QUEUE_ITEMS)
                        && !writerAbortRequested && !writerFailed
                        && expectedGen == sessionGeneration
                        && (isRecording.get() || isStopping.get())) {
                    try {
                        muxerLock.wait(20L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        buffers.recycle(sample.data);
                        return;
                    }
                }
                if (expectedGen != sessionGeneration || writerAbortRequested || writerFailed || !muxerStarted) {
                    buffers.recycle(sample.data);
                    return;
                }
                enqueueToWriterLocked(sample);
            } else if (sample.isVideo) {
                enqueuePendingVideoLocked(sample);
                needSync = maybeStartMuxerLocked();
            } else if (!audioTrackAbandoned) {
                if (!audioTrackAbandoned && audioTrackIndex != -1) {
                    enqueuePendingAudioLocked(sample);
                    needSync = maybeStartMuxerLocked();
                } else buffers.recycle(sample.data);
            } else buffers.recycle(sample.data);
        }
        if (needSync) {
            requestVideoSyncFrame();
        }
    }

    private void runMuxerWriterLoop(int generation) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE);
        } catch (Throwable ignored) {}


        while (true) {
            EncodedSample sample;
            synchronized (muxerLock) {
                while (generation == writerGeneration && !writerAbortRequested && !writerFailed
                        && (muxerWriteQueue.isEmpty() || !muxerStarted)) {
                    if (writerStopRequested && (muxerWriteQueue.isEmpty() || !muxerStarted)) {
                        return;
                    }
                    try {
                        muxerLock.wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (generation != writerGeneration || writerAbortRequested || writerFailed) {
                    return;
                }
                sample = muxerWriteQueue.pollFirst();
                if (sample != null) {
                    muxerWriteQueueBytes = Math.max(0L, muxerWriteQueueBytes - sample.info.size);
                    muxerLock.notifyAll();
                }
            }

            if (sample == null) continue;
            try {
                writeSample(sample, generation);
            } catch (RuntimeException e) {
                synchronized (muxerLock) {
                    if (generation != writerGeneration) return;
                    writerFailed = true;
                    muxerLock.notifyAll();
                }
                Log.e(TAG, "Sample writer stopped", e);
                postStopOnFatalError();
                return;
            } finally {
                buffers.recycle(sample.data);
            }
        }
    }

    private void writeSample(EncodedSample sample, int generation) {
        int trackIndex = sample.isVideo ? videoTrackIndex : audioTrackIndex;
        if (trackIndex == -1) return;

        synchronized (muxerIoLock) {
            if (generation != writerGeneration || !muxerStarted || writerAbortRequested) return;
            long raw = sample.info.presentationTimeUs;
            boolean key = sample.isVideo && (sample.info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
            // An already-started movie cannot acquire a new track, but replay still can.
            if (muxer != null && (sample.isVideo || !movieStarted || movieAudio >= 0)) {
                long pts = movieClock.timestamp(raw, sample.isVideo, key);
                if (pts >= 0) try {
                    if (!movieStarted) {
                        movieVideo = muxer.addTrack(videoFormat);
                        movieAudio = audioFormat == null ? -1 : muxer.addTrack(audioFormat);
                        muxer.start();
                        movieStarted = true;
                    }
                    sample.info.presentationTimeUs = pts;
                    muxer.writeSampleData(sample.isVideo ? movieVideo : movieAudio, sample.data, sample.info);
                    if (sample.isVideo) writtenVideoFrames++;
                } catch (RuntimeException e) {
                    Log.e(TAG, "Movie write failed", e);
                    movieClock.disable();
                    control.post(onMovieFailure);
                }
            }
            if (replay != null && !replay.getFailed()) {
                long pts = replayClock.timestamp(raw, sample.isVideo, key);
                if (pts >= 0) try {
                    replay.setVideoFormat(videoFormat);
                    replay.setAudioFormat(audioFormat);
                    sample.info.presentationTimeUs = pts;
                    sample.data.rewind();
                    replay.write(sample.isVideo, sample.data, sample.info);
                } catch (Exception e) {
                    Log.e(TAG, "Replay cache failed", e);
                    replay.setFailed(true);
                    replayClock.disable();
                    control.post(onReplayFailure);
                }
            }
        }
    }

    public void setFailureHandlers(Runnable movie, Runnable cache) {
        onMovieFailure = movie;
        onReplayFailure = cache;
    }

    public void startMovie() throws IOException {
        synchronized (muxerIoLock) {
            outputUri = null;
            writtenVideoFrames = 0;
            movieClock = new TrackClock();
            try {
                openOutputMuxer("MoPulse_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                        .format(new Date()) + ".mp4");
            } catch (IOException | RuntimeException e) {
                finishMovie(true);
                throw e;
            }
        }
    }

    public void setReplay(ReplayOutput output) {
        synchronized (muxerIoLock) {
            if (replay != null) replay.close();
            if (output != null) output.configure(activeBitrate, 2);
            replay = output;
            replayClock = new TrackClock();
        }
    }

    private boolean sendingMovie, sendingReplay;

    public void confirmGame(long observedNs) {
        synchronized (muxerIoLock) {
            if (sendingReplay && replay != null) replay.focus(true, observedNs);
        }
    }

    public void route(boolean movie, boolean game) {
        synchronized (muxerIoLock) {
            long now = System.nanoTime() / 1000L;
            if (movie) movieClock.enable(now); else movieClock.disable();
            if (game) replayClock.enable(now);
            else if (sendingReplay && replay != null) replayClock.rewindTo(replay.focus(false));
            else replayClock.disable();
        }
        if (!movie && !game) pause();
        else if (isPaused()) resume();
        else if ((movie && !sendingMovie) || (game && !sendingReplay)) requestVideoSyncFrame();
        sendingMovie = movie;
        sendingReplay = game;
    }

    public void adapt(int level, int replayFps) {
        int fps = replayFps > 0 ? Math.min(activeFps, replayFps) : activeFps;
        int rate = activeBitrate;
        if (level > 0) {
            fps = level == 2 ? Math.min(24, fps / 2) : Math.min(45, fps * 3 / 4);
            rate = level == 2 ? rate / 2 : rate * 3 / 4;
        }
        if (appliedBitrate == 0) appliedBitrate = activeBitrate;
        if (rate != appliedBitrate && videoEncoder != null) {
            try {
                Bundle params = new Bundle();
                params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate);
                videoEncoder.setParameters(params);
                appliedBitrate = rate;
            } catch (RuntimeException e) { Log.w(TAG, "Dynamic bitrate unavailable", e); }
        }
        if (limiterUnavailable || virtualDisplay == null) return;
        if (fps >= activeFps && limiter == null) return;
        if (limiter != null && fps < activeFps) {
            limiter.setFps(Math.max(1, fps));
            return;
        }
        try {
            virtualDisplay.setSurface(null);
            closeLimiter();
            if (fps < activeFps) limiter = new FrameLimiter(activeWidth, activeHeight,
                    inputSurface, control, Math.max(1, fps), this::fallbackSurface);
            if (!isPaused()) virtualDisplay.setSurface(limiter == null ? inputSurface : limiter.getSurface());
            requestVideoSyncFrame();
        } catch (RuntimeException e) {
            Log.w(TAG, "Frame limiter unavailable", e);
            fallbackSurface();
        }
    }

    private void fallbackSurface() {
        limiterUnavailable = true;
        closeLimiter();
        try {
            if (virtualDisplay != null && !isPaused()) virtualDisplay.setSurface(inputSurface);
        } catch (RuntimeException e) { postStopOnFatalError(); }
        requestVideoSyncFrame();
    }

    private void closeLimiter() {
        if (limiter != null) limiter.close();
        limiter = null;
    }

    private void requestVideoSyncFrame() {
        MediaCodec encoder = videoEncoder;
        if (encoder == null || !isRecording.get()) return;
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(params);
            Log.d(TAG, "Requested immediate video sync frame");
        } catch (Exception e) {
            Log.w(TAG, "Failed to request sync frame", e);
        }
    }

    private void drainVideoEncoder(int expectedGen) {
        long lastSyncUs = -1L;
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
        } catch (Throwable ignored) {}
        MediaCodec encoder = videoEncoder;
        if (encoder == null) return;
        MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
        try {
            while (expectedGen == sessionGeneration && (isRecording.get()
                    || (isStopping.get() && !videoEosRequestedOrFailed && SystemClock.elapsedRealtime() < eosDeadlineMs))) {
                if (isPaused.get() && isRecording.get()) {
                    awaitCapture();
                    continue;
                }
                int outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    boolean needSync = false;
                    synchronized (muxerLock) {
                        if (expectedGen == sessionGeneration && (muxer != null || replay != null) && !muxerStarted && videoTrackIndex == -1) {
                            MediaFormat newFormat = encoder.getOutputFormat();
                            Log.d(TAG, "Video format changed: " + newFormat);
                            videoFormat = newFormat;
                            videoTrackIndex = 0;
                            needSync = maybeStartMuxerLocked();
                        }
                    }
                    if (needSync) requestVideoSyncFrame();
                } else if (outputIndex >= 0) {
                    boolean isEos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    try {
                        ByteBuffer outputBuffer = encoder.getOutputBuffer(outputIndex);

                        if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0;
                        }

                        if (!isPaused.get() && expectedGen == sessionGeneration && outputBuffer != null && bufferInfo.size > 0) {
                            long monoPtsUs = normalizeVideoToMonotonicUs(bufferInfo.presentationTimeUs);
                            if (replay != null) {
                                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) lastSyncUs = monoPtsUs;
                                else if (monoPtsUs - lastSyncUs > 1_250_000L) {
                                    requestVideoSyncFrame();
                                    lastSyncUs = monoPtsUs;
                                }
                            }
                            bufferInfo.presentationTimeUs = monoPtsUs;
                            EncodedSample sample = new EncodedSample(outputBuffer, bufferInfo, true);
                            if (firstVideoMonoUs == -1L) {
                                firstVideoMonoUs = monoPtsUs;
                            }
                            handleEncodedSample(expectedGen, sample);
                            videoFrameCount++;
                        }
                    } finally {
                        encoder.releaseOutputBuffer(outputIndex, false);
                    }
                    if (isEos) {
                        Log.d(TAG, "Video encoder EOS reached");
                        break;
                    }
                } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!muxerStarted) {
                        boolean needSync;
                        synchronized (muxerLock) {
                            needSync = (expectedGen == sessionGeneration) && maybeStartMuxerLocked();
                        }
                        if (needSync) requestVideoSyncFrame();
                    }
                }
            }
        } catch (Exception e) {
            if (expectedGen != sessionGeneration) {
                return;
            }
            Log.e(TAG, "Drain video error", e);
            videoEosRequestedOrFailed = true;
            if (!released.get() && isRecording.get() && !isStopping.get()) {
                handleFatalVideoEncoderFailure(expectedGen);
            }
        }
    }

    private void handleFatalVideoEncoderFailure(int expectedGen) {
        mainHandler.post(() -> {
            if (expectedGen != sessionGeneration || released.get() || isStopping.get()) {
                return;
            }
            if (videoFrameCount == 0) {
                Log.e(TAG, "Video encoder failed before producing frames; stopping capture");
                stopStalledSession();
            } else if (listener != null) {
                Log.e(TAG, "Video encoder failed mid-recording; stopping session cleanly");
                listener.onSystemStop();
            } else {
                stop();
            }
        });
    }

    private long computeAudioChunkPtsUs(
            AudioRecord record,
            AudioTimestamp timestamp,
            long framesBeforeRead,
            int chunkFrames,
            int sampleRate,
            long expectedNextAudioPtsUs,
            long lastQueuedAudioInputPtsUs) {
        long nowMonoUs = System.nanoTime() / 1000L;
        long chunkDurationUs = (chunkFrames * 1_000_000L) / sampleRate;
        long fallbackStartUs = nowMonoUs - chunkDurationUs;
        long measuredStartUs = fallbackStartUs;

        if (record != null) {
            try {
                int status = record.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC);
                if (status == AudioRecord.SUCCESS && timestamp.nanoTime > 0L && timestamp.framePosition >= 0L) {
                    long tsStartUs = (timestamp.nanoTime / 1000L)
                            + ((framesBeforeRead - timestamp.framePosition) * 1_000_000L) / sampleRate;
                    if (Math.abs(tsStartUs - fallbackStartUs) <= AUDIO_TIMESTAMP_SANITY_US) {
                        measuredStartUs = tsStartUs;
                    }
                }
            } catch (Exception ignored) {}
        }

        long ptsUs;
        if (expectedNextAudioPtsUs < 0L) {
            ptsUs = measuredStartUs;
        } else {
            long diffUs = measuredStartUs - expectedNextAudioPtsUs;
            if (Math.abs(diffUs) <= AUDIO_JITTER_WINDOW_US) {
                // Smoothly track monotonic hardware clock without introducing frame-to-frame jitter
                ptsUs = expectedNextAudioPtsUs + (diffUs / 8L);
            } else if (diffUs > AUDIO_JITTER_WINDOW_US) {
                ptsUs = measuredStartUs;
            } else {
                ptsUs = expectedNextAudioPtsUs;
            }
        }

        if (lastQueuedAudioInputPtsUs >= 0L && ptsUs <= lastQueuedAudioInputPtsUs) {
            ptsUs = lastQueuedAudioInputPtsUs + 1L;
        }
        return ptsUs;
    }

    private int queuePcmToEncoder(
            MediaCodec encoder,
            ByteBuffer pcmBuffer,
            int totalBytes,
            long startPtsUs,
            int sampleRate,
            int expectedGen) {
        int offset = 0;
        long ptsUs = startPtsUs;
        int consecutiveBusy = 0;

        while (offset < totalBytes && expectedGen == sessionGeneration && !audioTrackAbandoned && !isPaused.get()) {
            if (!isRecording.get() && !isStopping.get()) {
                break;
            }
            int inputIndex = encoder.dequeueInputBuffer(10000);
            if (inputIndex < 0) {
                drainAudioOutput(false, expectedGen);
                if (++consecutiveBusy > 200) {
                    Log.w(TAG, "Audio encoder input stalled; dropping remaining " + (totalBytes - offset) + " PCM bytes");
                    break;
                }
                continue;
            }
            consecutiveBusy = 0;
            ByteBuffer inputBuffer = encoder.getInputBuffer(inputIndex);
            if (inputBuffer == null) {
                encoder.queueInputBuffer(inputIndex, 0, 0, ptsUs, 0);
                break;
            }
            inputBuffer.clear();
            int bytesToCopy = Math.min(totalBytes - offset, inputBuffer.remaining());
            bytesToCopy = (bytesToCopy / PCM_BYTES_PER_FRAME) * PCM_BYTES_PER_FRAME;
            if (bytesToCopy <= 0) {
                encoder.queueInputBuffer(inputIndex, 0, 0, ptsUs, 0);
                break;
            }
            pcmBuffer.position(offset);
            pcmBuffer.limit(offset + bytesToCopy);
            inputBuffer.put(pcmBuffer);

            long queuedFrames = bytesToCopy / PCM_BYTES_PER_FRAME;
            long queuedDurationUs = (queuedFrames * 1_000_000L) / sampleRate;
            encoder.queueInputBuffer(inputIndex, 0, bytesToCopy, ptsUs, 0);
            offset += bytesToCopy;
            ptsUs += queuedDurationUs;
            drainAudioOutput(false, expectedGen);
        }
        return offset;
    }

    private long queueSilenceDuration(
            MediaCodec encoder,
            long startPtsUs,
            long gapUs,
            int sampleRate,
            int maxChunkBytes,
            String reason,
            int expectedGen) {
        long remainingFrames = (gapUs * sampleRate) / 1_000_000L;
        if (remainingFrames <= 0L) return startPtsUs;

        if (cachedZeroAudioBuffer == null || cachedZeroAudioBuffer.capacity() < maxChunkBytes) {
            cachedZeroAudioBuffer = ByteBuffer.allocateDirect(maxChunkBytes);
        }
        ByteBuffer zeroBuffer = cachedZeroAudioBuffer;
        long silencePtsUs = startPtsUs;
        Log.d(TAG, "Injecting " + (gapUs / 1000L) + "ms audio silence (" + reason + ")");

        while (remainingFrames > 0L && expectedGen == sessionGeneration && !audioTrackAbandoned && !isPaused.get()) {
            if (!isRecording.get() && !isStopping.get()) {
                break;
            }
            int framesToWrite = (int) Math.min(remainingFrames, maxChunkBytes / PCM_BYTES_PER_FRAME);
            int bytesToWrite = framesToWrite * PCM_BYTES_PER_FRAME;
            if (bytesToWrite <= 0) break;

            zeroBuffer.clear();
            zeroBuffer.limit(bytesToWrite);
            int queuedBytes = queuePcmToEncoder(encoder, zeroBuffer, bytesToWrite, silencePtsUs, sampleRate, expectedGen);
            if (queuedBytes <= 0) {
                break;
            }
            int queuedFrames = queuedBytes / PCM_BYTES_PER_FRAME;
            remainingFrames -= queuedFrames;
            silencePtsUs += (queuedFrames * 1_000_000L) / sampleRate;
        }
        return silencePtsUs;
    }

    static boolean isFatalAudioReadError(int readResult, int consecutiveErrors) {
        if (readResult == AudioRecord.ERROR_DEAD_OBJECT || readResult == AudioRecord.ERROR_INVALID_OPERATION) {
            return consecutiveErrors >= 3;
        }
        return consecutiveErrors >= MAX_CONSECUTIVE_AUDIO_READ_ERRORS;
    }

    private void drainAudio(int expectedGen) {
        MediaCodec encoder = audioEncoder;
        AudioRecord primaryRecord;
        synchronized (audioRecordLock) {
            primaryRecord = audioRecord;
        }
        if (encoder == null || primaryRecord == null) return;
        int sampleRate = primaryRecord.getSampleRate();
        int bufferSize = 4096;
        ByteBuffer pcmBuffer = ByteBuffer.allocateDirect(bufferSize);
        AudioTimestamp primaryTimestamp = new AudioTimestamp();

        long totalPrimaryFramesRead = 0L;
        long expectedNextAudioPtsUs = -1L;
        long lastQueuedAudioInputPtsUs = -1L;
        boolean firstAudioChunkHandled = false;
        boolean wasPaused = false;
        int consecutiveReadErrors = 0;

        try {
            while (expectedGen == sessionGeneration && isRecording.get() && !audioTrackAbandoned) {
                if (isPaused.get()) {
                    primaryRecord.stop();
                    awaitCapture();
                    if (!isRecording.get()) break;
                    primaryRecord.startRecording();
                    if (primaryRecord.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                        throw new IOException("AudioRecord failed to resume");
                    }
                    consecutiveReadErrors = 0;
                    totalPrimaryFramesRead = 0;
                    wasPaused = true;
                }
                pcmBuffer.clear();
                long primaryFramesBefore = totalPrimaryFramesRead;
                int read = primaryRecord.read(pcmBuffer, bufferSize);
                if (read > 0) {
                    totalPrimaryFramesRead += (read / PCM_BYTES_PER_FRAME);
                }

                if (isPaused.get()) {
                    wasPaused = true;
                    drainAudioOutput(false, expectedGen);
                    if (read <= 0) {
                        if (isFatalAudioReadError(read, ++consecutiveReadErrors)) {
                            throw new IOException("AudioRecord failed while paused (read=" + read + ")");
                        }
                        SystemClock.sleep(10);
                    } else {
                        consecutiveReadErrors = 0;
                    }
                    continue;
                }

                long chunkMonoStartUs = -1L;
                int alignedBytes = 0;
                int chunkFrames = 0;
                long chunkDurationUs = 0L;

                if (read <= 0) {
                    if (isFatalAudioReadError(read, ++consecutiveReadErrors)) {
                        throw new IOException("AudioRecord read failed (read=" + read + ")");
                    }
                    drainAudioOutput(false, expectedGen);
                    SystemClock.sleep(10);
                    continue;
                }
                consecutiveReadErrors = 0;
                alignedBytes = (read / PCM_BYTES_PER_FRAME) * PCM_BYTES_PER_FRAME;
                if (alignedBytes > 0) {
                    chunkFrames = alignedBytes / PCM_BYTES_PER_FRAME;
                    chunkDurationUs = (chunkFrames * 1_000_000L) / sampleRate;
                    if (wasPaused) {
                        wasPaused = false;
                        // Reset continuous expectation so paused gaps are not filled with silence
                        expectedNextAudioPtsUs = -1L;
                    }
                    chunkMonoStartUs = computeAudioChunkPtsUs(
                            primaryRecord, primaryTimestamp, primaryFramesBefore,
                            chunkFrames, sampleRate, expectedNextAudioPtsUs, lastQueuedAudioInputPtsUs);
                }

                if (alignedBytes > 0) {
                    if (!firstAudioChunkHandled) {
                        firstAudioChunkHandled = true;
                        long vFirst = firstVideoMonoUs;
                        if (replay == null && !audioTrackAbandoned && vFirst != -1L && chunkMonoStartUs > vFirst + chunkDurationUs) {
                            long gapUs = Math.min(chunkMonoStartUs - vFirst, MAX_LEADING_SILENCE_US);
                            long silenceEndUs = queueSilenceDuration(
                                    encoder, chunkMonoStartUs - gapUs, gapUs, sampleRate, bufferSize, "leading startup alignment", expectedGen);
                            if (silenceEndUs > chunkMonoStartUs) {
                                chunkMonoStartUs = silenceEndUs;
                            }
                        }
                    } else if (replay == null && expectedNextAudioPtsUs >= 0L
                            && chunkMonoStartUs - expectedNextAudioPtsUs > AUDIO_JITTER_WINDOW_US
                            && !audioTrackAbandoned) {
                        long gapUs = Math.min(chunkMonoStartUs - expectedNextAudioPtsUs, MAX_MID_GAP_SILENCE_US);
                        long silenceEndUs = queueSilenceDuration(
                                encoder, expectedNextAudioPtsUs, gapUs, sampleRate, bufferSize, "capture gap fill", expectedGen);
                        if (silenceEndUs > chunkMonoStartUs) {
                            chunkMonoStartUs = silenceEndUs;
                        }
                    }

                    if (!audioTrackAbandoned) {
                        int queuedBytes = queuePcmToEncoder(encoder, pcmBuffer, alignedBytes, chunkMonoStartUs, sampleRate, expectedGen);
                        if (queuedBytes > 0) {
                            long queuedFrames = queuedBytes / PCM_BYTES_PER_FRAME;
                            long queuedDurationUs = (queuedFrames * 1_000_000L) / sampleRate;
                            lastQueuedAudioInputPtsUs = chunkMonoStartUs
                                    + ((Math.max(0L, queuedFrames - 1L) * 1_000_000L) / sampleRate);
                            expectedNextAudioPtsUs = chunkMonoStartUs + queuedDurationUs;
                        }
                    }
                }
                drainAudioOutput(false, expectedGen);
            }

            if (expectedGen == sessionGeneration && isStopping.get() && !audioTrackAbandoned) {
                long eosPtsUs = expectedNextAudioPtsUs >= 0L
                        ? expectedNextAudioPtsUs
                        : Math.max(0L, lastQueuedAudioInputPtsUs + 1L);
                flushAudioEos(encoder, eosPtsUs, expectedGen);
            }
        } catch (Exception e) {
            if (expectedGen == sessionGeneration) {
                Log.e(TAG, "Audio capture error", e);
                notifyAudioFallbackToast();
                markAudioAbandonedAndTryStartMuxer(expectedGen);
            }
        } finally {
            if (expectedGen == sessionGeneration) {
                audioDrainCompleted = true;
                boolean needSync;
                synchronized (muxerLock) {
                    needSync = (expectedGen == sessionGeneration) && maybeStartMuxerLocked();
                }
                if (needSync) {
                    requestVideoSyncFrame();
                }
            }
        }
    }

    private void flushAudioEos(MediaCodec encoder, long eosPtsUs, int expectedGen) {
        if (encoder == null || audioTrackAbandoned || expectedGen != sessionGeneration) return;
        boolean eosQueued = false;
        long deadlineMs = eosDeadlineMs > 0L ? eosDeadlineMs : (SystemClock.elapsedRealtime() + EOS_DRAIN_TIMEOUT_MS);

        while (SystemClock.elapsedRealtime() < deadlineMs && expectedGen == sessionGeneration && !audioTrackAbandoned) {
            int inputIndex = encoder.dequeueInputBuffer(10000);
            if (inputIndex >= 0) {
                encoder.queueInputBuffer(inputIndex, 0, 0, eosPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                eosQueued = true;
                break;
            }
            drainAudioOutput(false, expectedGen);
        }

        if (eosQueued) {
            drainAudioOutput(true, expectedGen);
        } else {
            Log.w(TAG, "Timed out queuing audio EOS; draining available output");
            drainAudioOutput(false, expectedGen);
        }
    }

    private void drainAudioOutput(boolean waitForEos, int expectedGen) {
        MediaCodec encoder = audioEncoder;
        if (encoder == null || expectedGen != sessionGeneration) return;
        MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
        long timeoutUs = waitForEos ? 10000L : 0L;

        while (expectedGen == sessionGeneration) {
            if (waitForEos && SystemClock.elapsedRealtime() >= eosDeadlineMs) {
                Log.w(TAG, "Timed out waiting for audio encoder EOS");
                break;
            }
            int outputIndex = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs);
            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    if (expectedGen == sessionGeneration && (muxer != null || replay != null) && (!muxerStarted || audioStartup.acceptsLateAudio())
                            && !audioTrackAbandoned && audioTrackIndex == -1) {
                        pendingAudioFormat = encoder.getOutputFormat();
                        Log.d(TAG, "Audio format changed (deferred track add until first frame): " + pendingAudioFormat);
                    }
                }
            } else if (outputIndex >= 0) {
                boolean isEos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                try {
                    ByteBuffer outputBuffer = encoder.getOutputBuffer(outputIndex);
                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        bufferInfo.size = 0;
                    }
                    if (!isPaused.get() && expectedGen == sessionGeneration && outputBuffer != null && bufferInfo.size > 0) {
                        EncodedSample sample = new EncodedSample(outputBuffer, bufferInfo, false);
                        handleEncodedSample(expectedGen, sample);
                    }
                } finally {
                    encoder.releaseOutputBuffer(outputIndex, false);
                }
                if (isEos) {
                    if (waitForEos) {
                        Log.d(TAG, "Audio encoder EOS reached");
                    }
                    break;
                }
            } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!waitForEos) {
                    break;
                }
            }
        }
    }

    // Only change encoder format when an ordinary recording joins a conflicting preset.
    // Never rebuild on pause, stop or thermal transitions.
    public void preferMovie(EncoderSettings normal) throws IOException {
        synchronized (sessionLifecycleLock) {
            if (settings.getResolution() == normal.getResolution()
                    && settings.getFpsValue() == normal.getFpsValue()
                    && settings.targetBps == normal.targetBps) return;
            route(false, false);
            shutdownEncoders(true);
            settings = normal;
            appliedBitrate = 0;
            audioFormat = videoFormat = null;
            replayClock = new TrackClock();
            replay.changeFormat();
            start();
        }
    }

    public void stop() {
        synchronized (sessionLifecycleLock) {
            if (!released.compareAndSet(false, true)) return;
            try {
                shutdownEncoders(false);
            } finally {
                if (replay != null) replay.close();
                buffers.clear();
                finishMovie(false);
                try { mediaProjection.stop(); } catch (Exception ignored) {}
            }
        }
    }

    private void shutdownEncoders(boolean keepDisplay) {
        cancelWatchdogTimers();
        eosDeadlineMs = SystemClock.elapsedRealtime() + EOS_DRAIN_TIMEOUT_MS;
        isStopping.set(true);
        isRecording.set(false);

        if (!keepDisplay && projectionCallback != null) {
            try { mediaProjection.unregisterCallback(projectionCallback); } catch (Exception ignored) {}
            projectionCallback = null;
        }

        if (isPaused.getAndSet(false)) {
            synchronized (pauseLock) { pauseLock.notifyAll(); }
            if (videoEncoder != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                try {
                    Bundle params = new Bundle();
                    params.putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 0);
                    videoEncoder.setParameters(params);
                } catch (Exception ignored) {}
            }
        }

        if (!keepDisplay && virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Exception ignored) {}
            virtualDisplay = null;
        }

        closeLimiter();
        boolean videoEosSignaled = false;
        if (videoEncoder != null && videoThread != null) {
            try {
                videoEncoder.signalEndOfInputStream();
                videoEosSignaled = true;
            } catch (Exception e) {
                Log.w(TAG, "signalEndOfInputStream failed", e);
            }
        }
        if (!videoEosSignaled) {
            videoEosRequestedOrFailed = true;
        }

        stopAudioCaptureRecords();
        try {
            if (videoThread != null) videoThread.join(EOS_DRAIN_TIMEOUT_MS + 500L);
            if (audioThread != null) audioThread.join(EOS_DRAIN_TIMEOUT_MS + 500L);
        } catch (InterruptedException ignored) {}
        sessionGeneration++;
        videoThread = null;
        audioThread = null;
        isStopping.set(false);
        synchronized (muxerLock) {
            muxerLock.notifyAll();
        }

        releaseEncoderAndSurface(videoEncoder, inputSurface);
        videoEncoder = null;
        inputSurface = null;
        releaseAudioResources();

        shutdownMuxerWriterAndMuxer(false, MUXER_WRITER_JOIN_TIMEOUT_MS);
    }

    public boolean finishMovie(boolean discard) {
        synchronized (muxerIoLock) {
            boolean hadStartedMuxer = false;
            if (muxer != null) {
                try {
                    if (movieStarted) {
                        muxer.stop();
                        hadStartedMuxer = !discard && writtenVideoFrames > 0 && !writerFailed;
                    }
                } catch (Exception e) { Log.e(TAG, "Muxer stop failed", e); }
                try { muxer.release(); } catch (Exception ignored) {}
                muxer = null;
                movieStarted = false;
            }
            try { if (pfd != null) pfd.close(); } catch (Exception ignored) {}
            pfd = null;
            if (outputUri != null) {
                boolean published = false;
                try {
                    if (hadStartedMuxer) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Video.Media.IS_PENDING, 0);
                        published = context.getContentResolver().update(outputUri, values, null, null) == 1;
                    }
                    if (!published) context.getContentResolver().delete(outputUri, null, null);
                    context.getSharedPreferences("video_pending", 0).edit().remove("uri").apply();
                } catch (Exception e) {
                    Log.e(TAG, "MediaStore finalization failed", e);
                }
                if (!published) outputUri = null;
            }
            return outputUri != null;
        }
    }

    private void shutdownMuxerWriterAndMuxer(boolean abortWriter, long joinTimeoutMs) {
        synchronized (muxerLock) {
            if (abortWriter) {
                writerAbortRequested = true;
            } else {
                writerStopRequested = true;
            }
            muxerLock.notifyAll();
        }

        Thread writer = muxerWriterThread;
        if (writer != null) {
            try {
                writer.join(joinTimeoutMs);
            } catch (InterruptedException ignored) {}
            if (writer.isAlive()) {
                Log.w(TAG, "MuxerWriterThread did not finish within " + joinTimeoutMs + "ms; aborting queue");
                synchronized (muxerLock) {
                    writerGeneration = -1;
                    writerAbortRequested = true;
                    muxerLock.notifyAll();
                }
            }
            muxerWriterThread = null;
        }

        synchronized (muxerIoLock) {
            synchronized (muxerLock) {
                muxerStarted = false;
                pendingAudioFormat = null;
                clearPendingSamplesLocked();
            }
        }

    }

    // A projection grant is single-use. Never retry a failed display with the same token.
    private void stopStalledSession() {
        postStopOnFatalError();
    }


}
