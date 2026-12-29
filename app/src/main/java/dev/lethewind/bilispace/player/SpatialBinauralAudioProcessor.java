package dev.lethewind.bilispace.player;

import static dev.lethewind.bilispace.state.DiagnosticsKt.diagnostic;
import static dev.lethewind.vibewindow.audio.PicoBridge.BLOCK;
import static dev.lethewind.vibewindow.audio.PicoBridge.RATE;

import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;
import dev.lethewind.vibewindow.audio.PicoBridge;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

/**
 * Media3 PCM processor. One queueInput consumes at most the rest of one block.
 * Drain getOutput before retrying the unconsumed input, as AudioProcessingPipeline
 * does. The renderer owns JNI. The stage publishes a single latest pose, so
 * pausing playback cannot fill the native pose queue. Closing is serialized
 * with rendering even if ExoPlayer times out during release.
 */
@UnstableApi
public final class SpatialBinauralAudioProcessor extends BaseAudioProcessor implements AutoCloseable {
    private static final int FADE_FRAMES = 256;
    private static final int SURROUND_CHANNELS = 6;
    private final int route;
    private final float wet;
    private final boolean enabled;
    private final BooleanSupplier tablesReady;
    private final String logPrefix;
    private final ByteBuffer staging = direct(SURROUND_CHANNELS * PicoBridge.MONO_BYTES);
    private final ByteBuffer planar = direct(SURROUND_CHANNELS * PicoBridge.MONO_BYTES);
    private final ByteBuffer speakers = direct(SURROUND_CHANNELS * PicoBridge.SOURCE_BYTES);
    private final ByteBuffer stereo = direct(PicoBridge.STEREO_BYTES);
    private final ByteBuffer pose = direct(PicoBridge.POSE_BYTES);
    private boolean posePending;
    private volatile boolean selected;
    private boolean closed;
    private PicoBridge engine;
    private PicoBridge pendingEngine;
    private int channels;
    private int kernelLatency;
    private boolean floating;
    private boolean started;
    private boolean eosQueued;
    private boolean clockSet;
    private float speed = 1f;
    private boolean finalStream = true;
    private long timeNs;
    private long timeRemainder;
    private int drainFrames;
    private ByteBuffer handed = EMPTY_BUFFER;
    private float lastLeft, lastRight, fadeLeft, fadeRight;
    private int fadeRemaining;

    public SpatialBinauralAudioProcessor() {
        this(PicoBridge.ROUTE_B, 0f);
    }

    public SpatialBinauralAudioProcessor(int route, float wet) {
        this(route, wet, true, () -> true);
    }

    SpatialBinauralAudioProcessor(int route, float wet, boolean enabled, BooleanSupplier tablesReady) {
        this.route = route;
        this.wet = wet;
        this.enabled = enabled;
        this.tablesReady = tablesReady;
        this.logPrefix = "acoustics processor=" + System.identityHashCode(this)
                + " route=" + (route == PicoBridge.ROUTE_A ? "A" : "B") + " wet=" + wet
                + (wet > 0f ? " room=reverb " : " room=dry_by_design ");
        pose.limit(0);
    }

    private static ByteBuffer direct(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    @Override
    protected synchronized AudioFormat onConfigure(AudioFormat input) {
        // configure can precede the old stream's EOS. Only flush commits this format.
        discardPending();
        String format = logPrefix + "event=configure rate=" + input.sampleRate
                + " channels=" + input.channelCount + " encoding=" + input.encoding;
        String reason;
        try {
            reason = prepare(input);
        } catch (LinkageError | RuntimeException failure) {
            discardPending();
            diagnostic(format + " active=false reason=native_init", failure);
            diagnostic(logPrefix + "event=bypass reason=native_init", failure);
            return AudioFormat.NOT_SET;
        }
        if (reason != null) {
            diagnostic(format + " active=false reason=" + reason, null);
            diagnostic(logPrefix + "event=bypass reason=" + reason, null);
            return AudioFormat.NOT_SET;
        }
        diagnostic(format + " active=true", null);
        return new AudioFormat(RATE, 2, input.encoding);
    }

    private String prepare(AudioFormat input) {
        if (closed || !enabled) return "disabled";
        if (input.sampleRate != RATE) return "sample_rate";
        if (input.channelCount != 2 && input.channelCount != SURROUND_CHANNELS) return "channels";
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            return "encoding";
        }
        if (!PicoBridge.isAvailable()) return "library";
        if (!tablesReady.getAsBoolean()) return "tables";
        if (engine == null || channels != input.channelCount) {
            pendingEngine = new PicoBridge(route, input.channelCount, wet);
            diagnostic(logPrefix + "event=open rate=" + RATE + " channels=" + input.channelCount, null);
            pendingEngine.clear();
            pendingEngine.latencyFrames();
        }
        return null;
    }

    synchronized void select(boolean active) {
        if (closed) return;
        clockSet = false;
        if (active && !started) {
            // Warm preparation may have already flushed the new sink off-route.
            fadeRemaining = FADE_FRAMES;
        } else if (!active) {
            posePending = false;
            pose.limit(0);
        }
        selected = active;
        diagnostic(logPrefix + "event=pose_route active=" + active, null);
    }

    boolean isSelected() {
        return selected;
    }

    synchronized void offerPose(ByteBuffer sample) {
        if (closed) return;
        pose.clear();
        pose.put(sample).flip();
        sample.rewind();
        posePending = true;
    }

    synchronized void anchorNextInput(float playbackSpeed) {
        speed = Float.isFinite(playbackSpeed) && playbackSpeed > 0f ? playbackSpeed : 1f;
        clockSet = false;
    }

    // DefaultAudioSink also drains the pipeline on speed changes and discontinuities.
    void setFinalStream(boolean value) {
        finalStream = value;
    }

    /** Anchor the first output frame after flush to the monotonic playback clock.
     * Without a sink timestamp, use the arrival time of the first input byte. */
    public synchronized void setPlaybackStartTimeNs(long firstFrameNs) {
        if (engine == null || started) throw new IllegalStateException("Set clock after flush, before input");
        anchor(firstFrameNs);
    }

    private void anchor(long firstFrameNs) {
        timeNs = firstFrameNs;
        timeRemainder = 0;
        clockSet = true;
        diagnostic(logPrefix + "event=anchor monotonicNs=" + timeNs + " speed=" + speed, null);
    }

    public synchronized boolean pushPose(ByteBuffer pose) {
        return engine != null && engine.pushPose(pose);
    }

    /** Design delay from the C ABI, excluding the Media3 input staging block. */
    public int getKernelLatencyFrames() {
        return kernelLatency;
    }

    /** Extra complete frames currently awaiting a block. No leading silence is inserted. */
    public int getBufferedInputFrames() {
        return engine == null ? 0 : staging.position() / inputAudioFormat.bytesPerFrame;
    }

    public int getLatencyFrames() {
        return kernelLatency + getBufferedInputFrames();
    }

    public int getMaxLatencyFrames() {
        return engine == null ? 0 : kernelLatency + BLOCK - 1;
    }

    /** Fixed EOS budget: the 128-tap decoder has a 127-frame tail. Route A gets
     * four blocks for HRIR, ITD and all-pass decay. A wet room gets two more RT60s. */
    public int getTailFrames() {
        int dry = route == PicoBridge.ROUTE_A ? 4 * BLOCK : BLOCK - 1;
        return wet > 0f ? dry + RATE * 8 / 5 : dry;
    }

    @Override
    public long getDurationAfterProcessorApplied(long durationUs) {
        if (durationUs <= 0 || !isActive()) return durationUs;
        return durationUs + (getTailFrames() * 1_000_000L + RATE / 2) / RATE;
    }

    @Override
    protected synchronized void onFlush() {
        // BaseAudioProcessor.reset calls flush first and then discards its output.
        // Preserve only the last consumed stereo pair across reset/reconfigure.
        rememberConsumed();
        fadeLeft = lastLeft;
        fadeRight = lastRight;
        fadeRemaining = selected || lastLeft != 0f || lastRight != 0f ? FADE_FRAMES : 0;
        started = false;
        eosQueued = false;
        clockSet = false;
        timeRemainder = 0;
        drainFrames = 0;
        staging.clear();
        posePending = pose.hasRemaining();
        if (closed || outputAudioFormat == AudioFormat.NOT_SET) {
            releaseEngine();
            lastLeft = lastRight = 0f;
            return;
        }

        if (pendingEngine != null) {
            releaseEngine();
            engine = pendingEngine;
            pendingEngine = null;
        } else {
            engine.clear();
        }
        channels = inputAudioFormat.channelCount;
        kernelLatency = engine.latencyFrames();
        floating = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT;
        staging.limit(BLOCK * inputAudioFormat.bytesPerFrame);
        // Front L/R at +/-30 degrees, centre, LFE, surrounds at +/-110 degrees.
        // Fixed world-space unit vectors in Android 5.1 channel order.
        speakers.clear();
        float gain = channels == 2 ? 0.5f : 0.25f;
        speaker(-0.5f, -0.8660254f, gain);
        speaker(0.5f, -0.8660254f, gain);
        if (channels == SURROUND_CHANNELS) {
            speaker(0, -1, gain);
            speaker(0, -1, gain * 0.5f);
            speaker(-0.9396926f, 0.34202015f, gain);
            speaker(0.9396926f, 0.34202015f, gain);
        }
        speakers.flip();
        // Reserve the largest output on this lifecycle thread before any callback.
        replaceOutputBuffer(PicoBridge.STEREO_BYTES).limit(0);
        super.getOutput();
    }

    private void speaker(float x, float z, float gain) {
        speakers.putFloat(x).putFloat(0).putFloat(z).putFloat(gain);
    }

    @Override
    protected synchronized void onReset() {
        discardPending();
        releaseEngine();
    }

    private void discardPending() {
        if (pendingEngine != null) {
            pendingEngine.close();
            pendingEngine = null;
            diagnostic(logPrefix + "event=close pending=true", null);
        }
    }

    private void releaseEngine() {
        if (engine != null) {
            engine.close();
            engine = null;
            diagnostic(logPrefix + "event=close pending=false", null);
        }
        kernelLatency = 0;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        selected = false;
        drainFrames = 0;
        discardPending();
        releaseEngine();
        diagnostic(logPrefix + "event=release", null);
    }

    @Override
    public synchronized void queueInput(ByteBuffer input) {
        if (!input.hasRemaining() || hasPendingOutput() || eosQueued) return;
        if (engine == null) {
            // Media3 omits inactive processors. Direct callers still get their PCM back.
            replaceOutputBuffer(input.remaining()).put(input).flip();
            return;
        }
        if (!clockSet) anchor(System.nanoTime());
        started = true;
        int limit = input.limit();
        int count = Math.min(input.remaining(), staging.remaining());
        input.limit(input.position() + count);
        staging.put(input);
        input.limit(limit);
        if (!staging.hasRemaining()) render(BLOCK);
    }

    @Override
    protected synchronized void onQueueEndOfStream() {
        if (eosQueued) return;
        eosQueued = true;
        if (!started || engine == null) {
            diagnostic(logPrefix + "event=eos state=empty", null);
            return;
        }
        int frameBytes = inputAudioFormat.bytesPerFrame;
        // Preserve even a byte-fragmented final frame by completing it with zeros.
        while (staging.position() % frameBytes != 0) staging.put((byte) 0);
        int tail = finalStream ? getTailFrames() : 0;
        drainFrames = getBufferedInputFrames() + tail;
        started = false;
        diagnostic(logPrefix + "event=eos final=" + finalStream + " tailFrames=" + tail
                + " pendingFrames=" + drainFrames, null);
    }

    @Override
    public boolean isEnded() {
        return drainFrames == 0 && super.isEnded();
    }

    @Override
    public synchronized ByteBuffer getOutput() {
        if (!hasPendingOutput() && drainFrames > 0) {
            int frames = Math.min(BLOCK, drainFrames);
            render(frames);
            drainFrames -= frames;
            if (drainFrames == 0) diagnostic(logPrefix + "event=eos state=drained", null);
        }
        ByteBuffer out = super.getOutput();
        if (engine != null && out.hasRemaining()) handed = out;
        return out;
    }

    private void rememberConsumed() {
        if (handed == EMPTY_BUFFER) return;
        int frameBytes = floating ? 8 : 4;
        int end = handed.position() / frameBytes * frameBytes;
        if (end > 0) {
            lastLeft = read(handed, end - frameBytes);
            lastRight = read(handed, end - frameBytes / 2);
        }
        handed = EMPTY_BUFFER;
    }

    private float read(ByteBuffer buffer, int offset) {
        if (!floating) return buffer.getShort(offset) / 32768f;
        float sample = buffer.getFloat(offset);
        return Float.isFinite(sample) ? sample : 0f;
    }

    private void write(ByteBuffer out, float sample) {
        if (floating) out.putFloat(sample);
        else out.putShort((short) Math.min(32767, Math.round(sample * 32768f)));
    }

    private void render(int frames) {
        rememberConsumed();
        int valid = getBufferedInputFrames();
        int sampleBytes = floating ? 4 : 2;
        for (int ch = 0; ch < channels; ch++) {
            for (int i = 0; i < BLOCK; i++) {
                float x = i < valid ? read(staging, (i * channels + ch) * sampleBytes) : 0f;
                planar.putFloat((ch * BLOCK + i) * Float.BYTES, x);
            }
        }
        staging.rewind();
        // This processor runs before Media3's Sonic. Pose time is wall time, not media PTS.
        long scaled = timeRemainder + Math.round(BLOCK * 1_000_000_000.0 / speed);
        timeNs += scaled / RATE;
        timeRemainder = scaled % RATE;
        if (posePending) {
            // Catch up after buffering, so the native queue cannot fill with future poses.
            timeNs = Math.max(timeNs, pose.getLong(0));
            engine.pushPose(pose);
            posePending = false;
        }
        boolean rendered = engine.render(timeNs, speakers, planar, stereo);
        ByteBuffer out = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame);
        for (int i = 0; i < frames; i++) {
            float l = rendered ? stereo.getFloat(i * 8) : planar.getFloat(i * 4);
            float r = rendered ? stereo.getFloat(i * 8 + 4) : planar.getFloat((BLOCK + i) * 4);
            l = Math.max(-1f, Math.min(1f, l));
            r = Math.max(-1f, Math.min(1f, r));
            if (fadeRemaining > 0) {
                float old = --fadeRemaining / (float) FADE_FRAMES;
                l = old * fadeLeft + (1f - old) * l;
                r = old * fadeRight + (1f - old) * r;
            }
            write(out, l);
            write(out, r);
        }
        out.flip();
    }
}
