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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Media3 PCM processor. One queueInput consumes at most the rest of one block.
 * Drain getOutput before retrying the unconsumed input, as AudioProcessingPipeline
 * does. Nothing here takes a monitor: other threads publish through atomics, and
 * a busy/closed word defers destruction while the playback thread is inside, so
 * a release that times out in ExoPlayer cannot free an engine under a render.
 *
 * <p>Switchable playback keeps stereo output even when starting with the effect off.
 * The dry path passes stereo through or downmixes 5.1, delayed by the kernel latency.
 * Both paths can then crossfade without reconfiguring Media3.
 */
@UnstableApi
public final class SpatialBinauralAudioProcessor extends BaseAudioProcessor implements AutoCloseable {
    private static final int FADE_FRAMES = 256;
    private static final int SURROUND_CHANNELS = 6;
    /** 20 ms. */
    static final int SWITCH_FRAMES = 960;
    private static final int BUSY = 1;
    private static final int CLOSED = 2;
    private static final int DELAY = 64;
    private final int route;
    private final float wet;
    private final BooleanSupplier tablesReady;
    private final String logPrefix;
    private final ByteBuffer staging = direct(SURROUND_CHANNELS * PicoBridge.MONO_BYTES);
    private final ByteBuffer planar = direct(SURROUND_CHANNELS * PicoBridge.MONO_BYTES);
    private final ByteBuffer speakers = direct(SURROUND_CHANNELS * PicoBridge.SOURCE_BYTES);
    private final ByteBuffer stereo = direct(PicoBridge.STEREO_BYTES);
    private final ByteBuffer pose = direct(PicoBridge.POSE_BYTES);
    private boolean posePending;
    private volatile boolean selected;
    private final AtomicInteger use = new AtomicInteger();
    private final AtomicReference<ByteBuffer> poseMail = new AtomicReference<>();
    private final AtomicReference<float[]> screenMail = new AtomicReference<>();
    private final AtomicReference<Spare> offered = new AtomicReference<>();
    /** A surplus engine waiting for a control or lifecycle thread to free it. */
    private final AtomicReference<Spare> surplus = new AtomicReference<>();
    private volatile boolean holding;
    private volatile int configuredChannels;
    private boolean carryDelay;
    private final AtomicInteger selection = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();
    private final boolean switchable;
    private volatile boolean wanted;
    private volatile int liveChannels;
    private int selectionSeen;
    private PicoBridge engine;
    private PicoBridge pendingEngine;
    private boolean running;
    private int delayFrames;
    private float mix;
    private float azimuth;
    private float spread = 1f;
    private final float[] delayLeft = new float[DELAY];
    private final float[] delayRight = new float[DELAY];
    private int delayCursor;
    private float wetLeft, wetRight;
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
        this(route, wet, enabled, false, tablesReady);
    }

    SpatialBinauralAudioProcessor(int route, float wet, boolean enabled, boolean switchable,
            BooleanSupplier tablesReady) {
        this.route = route;
        this.wet = wet;
        this.wanted = enabled;
        this.switchable = switchable;
        this.tablesReady = tablesReady;
        this.logPrefix = "acoustics processor=" + System.identityHashCode(this)
                + " route=" + (route == PicoBridge.ROUTE_A ? "A" : "B") + " wet=" + wet
                + (wet > 0f ? " room=reverb " : " room=dry_by_design ");
        pose.limit(0);
    }

    private static final class Spare {
        final PicoBridge bridge;
        final int channels;

        Spare(PicoBridge bridge, int channels) {
            this.bridge = bridge;
            this.channels = channels;
        }
    }

    private static void free(Spare spare) {
        if (spare != null) spare.bridge.close();
    }

    private static ByteBuffer direct(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    @Override
    protected AudioFormat onConfigure(AudioFormat input) {
        if (!enter()) return AudioFormat.NOT_SET;
        try {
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
        } finally {
            exit();
        }
    }

    private String prepare(AudioFormat input) {
        boolean on = wanted;
        // Media3 drops inactive processors until the next format change.
        if (!on && !switchable) return "disabled";
        if (input.sampleRate != RATE) return "sample_rate";
        if (input.channelCount != 2 && input.channelCount != SURROUND_CHANNELS) return "channels";
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            return "encoding";
        }
        configuredChannels = input.channelCount;
        if (!on) return null;
        if (!PicoBridge.isAvailable()) return "library";
        if (!tablesReady.getAsBoolean()) return "tables";
        if (engine == null || liveChannels != input.channelCount) {
            pendingEngine = open(input.channelCount);
        }
        return null;
    }

    private PicoBridge open(int count) {
        PicoBridge bridge = new PicoBridge(route, count, wet);
        bridge.setLimiter(true);
        diagnostic(logPrefix + "event=open rate=" + RATE + " channels=" + count, null);
        bridge.clear();
        bridge.latencyFrames();
        return bridge;
    }

    /** Control thread. The playback thread crossfades toward the new state. */
    void setEnabled(boolean value) {
        wanted = value;
        free(surplus.getAndSet(null));
        int count = configuredChannels;
        // An engine that is already held is simply faded back in.
        if (value && count != 0 && !holding && (use.get() & CLOSED) == 0) {
            try {
                if (PicoBridge.isAvailable() && tablesReady.getAsBoolean()) {
                    free(offered.getAndSet(new Spare(open(count), count)));
                }
            } catch (LinkageError | RuntimeException failure) {
                diagnostic(logPrefix + "event=bypass reason=native_init", failure);
            }
            if ((use.get() & CLOSED) != 0) closeOffered();
        }
    }

    /** Render failures since the last call. Read and reported off the playback thread. */
    int takeFailures() {
        return failures.getAndSet(0);
    }

    void select(boolean active) {
        if ((use.get() & CLOSED) != 0) return;
        if (!active) poseMail.set(null);
        selected = active;
        selection.incrementAndGet();
        int failed = takeFailures();
        diagnostic(logPrefix + "event=pose_route active=" + active
                + (failed > 0 ? " renderFailures=" + failed : ""), null);
    }

    /** Any thread. For diagnostics only: the crossfade to this state may still be running. */
    AudioPath audioPath() {
        if (!wanted) return AudioPath.DRY;
        return holding ? AudioPath.BINAURAL : AudioPath.BINAURAL_UNAVAILABLE;
    }

    boolean isSelected() {
        return selected;
    }

    void offerPose(ByteBuffer sample) {
        if ((use.get() & CLOSED) != 0) return;
        // A fresh copy per publication: allocated by the producer, never by playback.
        ByteBuffer copy = direct(PicoBridge.POSE_BYTES);
        copy.put(sample).flip();
        sample.rewind();
        poseMail.set(copy);
    }

    /** Screen direction (radians, positive right) and width relative to the default. */
    void offerScreen(float azimuthRadians, float widthScale) {
        screenMail.set(new float[] {azimuthRadians, widthScale});
    }

    void anchorNextInput(float playbackSpeed) {
        speed = Float.isFinite(playbackSpeed) && playbackSpeed > 0f ? playbackSpeed : 1f;
        clockSet = false;
    }

    // DefaultAudioSink also drains the pipeline on speed changes and discontinuities.
    void setFinalStream(boolean value) {
        finalStream = value;
    }

    /** Anchor the first output frame after flush to the monotonic playback clock.
     * Without a sink timestamp, use the arrival time of the first input byte. */
    public void setPlaybackStartTimeNs(long firstFrameNs) {
        if (!running || started) throw new IllegalStateException("Set clock after flush, before input");
        anchor(firstFrameNs);
    }

    private void anchor(long firstFrameNs) {
        timeNs = firstFrameNs;
        timeRemainder = 0;
        clockSet = true;
    }

    public boolean pushPose(ByteBuffer pose) {
        if (!enter()) return false;
        try {
            return engine != null && engine.pushPose(pose);
        } finally {
            exit();
        }
    }

    /** Design delay from the C ABI, excluding the Media3 input staging block. */
    public int getKernelLatencyFrames() {
        return kernelLatency;
    }

    /** Extra complete frames currently awaiting a block. No leading silence is inserted. */
    public int getBufferedInputFrames() {
        return running ? staging.position() / inputAudioFormat.bytesPerFrame : 0;
    }

    public int getLatencyFrames() {
        return kernelLatency + getBufferedInputFrames();
    }

    public int getMaxLatencyFrames() {
        return running ? kernelLatency + BLOCK - 1 : 0;
    }

    /** Fixed EOS budget: the 128-tap decoder has a 127-frame tail. Route A gets
     * four blocks for HRIR, ITD and all-pass decay. A wet room gets two more RT60s. */
    public int getTailFrames() {
        if (running && engine == null) return delayFrames;
        int dry = route == PicoBridge.ROUTE_A ? 4 * BLOCK : BLOCK - 1;
        return wet > 0f ? dry + RATE * 8 / 5 : dry;
    }

    @Override
    public long getDurationAfterProcessorApplied(long durationUs) {
        if (durationUs <= 0 || !isActive()) return durationUs;
        return durationUs + (getTailFrames() * 1_000_000L + RATE / 2) / RATE;
    }

    @Override
    protected void onFlush() {
        if (!enter()) return;
        try {
            flushOwned();
        } finally {
            exit();
        }
    }

    private void flushOwned() {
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
        if (outputAudioFormat == AudioFormat.NOT_SET) {
            releaseEngine();
            running = false;
            liveChannels = 0;
            kernelLatency = 0;
            lastLeft = lastRight = 0f;
            return;
        }

        channels = inputAudioFormat.channelCount;
        Spare spare = offered.getAndSet(null);
        free(surplus.getAndSet(null));
        if (pendingEngine == null && wanted && (engine == null || liveChannels != channels)) {
            // Switched on since configure. Flush is a lifecycle call, so building is allowed here.
            if (spare != null && spare.channels == channels) {
                pendingEngine = spare.bridge;
                spare = null;
            } else {
                try {
                    if (PicoBridge.isAvailable() && tablesReady.getAsBoolean()) pendingEngine = open(channels);
                } catch (LinkageError | RuntimeException failure) {
                    diagnostic(logPrefix + "event=bypass reason=native_init", failure);
                }
            }
        }
        free(spare);
        if (pendingEngine != null) {
            releaseEngine();
            engine = pendingEngine;
            pendingEngine = null;
        } else if (engine != null && liveChannels != channels) {
            releaseEngine();
        } else if (engine != null) {
            engine.clear();
        }
        holding = engine != null;
        running = true;
        boolean sameLayout = liveChannels == channels;
        liveChannels = channels;
        // The C ABI's design latencies: 3 frames for route A, 48 for the HOA routes.
        delayFrames = engine != null ? engine.latencyFrames()
                : route == PicoBridge.ROUTE_A ? 3 : 48;
        kernelLatency = delayFrames;
        // A non-final drain (speed or format change) continues the same audio: keep the
        // frames still inside the delay line. A seek or a new layout drops them.
        if (!carryDelay || !sameLayout) {
            java.util.Arrays.fill(delayLeft, 0f);
            java.util.Arrays.fill(delayRight, 0f);
            delayCursor = 0;
        }
        carryDelay = false;
        wetLeft = wetRight = 0f;
        // A new stream starts in its final state; only changes during playback are ramped.
        mix = wanted && engine != null ? 1f : 0f;
        floating = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT;
        staging.limit(BLOCK * inputAudioFormat.bytesPerFrame);
        writeSpeakers();
        // Reserve the largest output on this lifecycle thread before any callback.
        replaceOutputBuffer(PicoBridge.STEREO_BYTES).limit(0);
        super.getOutput();
    }

    // Front L/R at +/-30 degrees, centre, LFE, surrounds at +/-110 degrees, in
    // Android 5.1 channel order. The front stage follows the screen.
    private void writeSpeakers() {
        speakers.clear();
        float gain = channels == 2 ? 0.5f : 0.25f;
        float half = (float) (Math.PI / 6) * spread;
        speaker(azimuth - half, gain);
        speaker(azimuth + half, gain);
        if (channels == SURROUND_CHANNELS) {
            speaker(azimuth, gain);
            speaker(azimuth, gain * 0.5f);
            speaker((float) Math.toRadians(-110), gain);
            speaker((float) Math.toRadians(110), gain);
        }
        speakers.flip();
    }

    private void speaker(float angle, float gain) {
        speakers.putFloat((float) Math.sin(angle)).putFloat(0)
                .putFloat((float) -Math.cos(angle)).putFloat(gain);
    }

    @Override
    protected void onReset() {
        if (!enter()) return;
        try {
            discardPending();
            closeOffered();
            releaseEngine();
            running = false;
            liveChannels = 0;
            configuredChannels = 0;
            carryDelay = false;
            kernelLatency = 0;
        } finally {
            exit();
        }
    }

    private boolean enter() {
        return use.compareAndSet(0, BUSY);
    }

    private void exit() {
        // close() arrived while inside: it is this thread's job to destroy.
        if (!use.compareAndSet(BUSY, 0)) {
            destroy();
            use.set(CLOSED);
        }
    }

    private void destroy() {
        drainFrames = 0;
        running = false;
        kernelLatency = 0;
        discardPending();
        closeOffered();
        releaseEngine();
        diagnostic(logPrefix + "event=release", null);
    }

    private void discardPending() {
        if (pendingEngine != null) {
            pendingEngine.close();
            pendingEngine = null;
            diagnostic(logPrefix + "event=close pending=true", null);
        }
    }

    private void closeOffered() {
        free(offered.getAndSet(null));
        free(surplus.getAndSet(null));
    }

    private void releaseEngine() {
        if (engine != null) {
            engine.close();
            engine = null;
            holding = false;
            diagnostic(logPrefix + "event=close pending=false", null);
        }
    }

    @Override
    public void close() {
        while (true) {
            int state = use.get();
            if ((state & CLOSED) != 0) return;
            if (use.compareAndSet(state, state | CLOSED)) {
                selected = false;
                if (state == 0) destroy();
                return;
            }
        }
    }

    @Override
    public void queueInput(ByteBuffer input) {
        if (!enter()) return;
        try {
            if (!input.hasRemaining() || hasPendingOutput() || eosQueued) return;
            if (!running) {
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
        } finally {
            exit();
        }
    }

    @Override
    protected void onQueueEndOfStream() {
        if (!enter()) return;
        try {
            if (eosQueued) return;
            eosQueued = true;
            if (!started || !running) return;
            carryDelay = !finalStream;
            int frameBytes = inputAudioFormat.bytesPerFrame;
            // Preserve even a byte-fragmented final frame by completing it with zeros.
            while (staging.position() % frameBytes != 0) staging.put((byte) 0);
            drainFrames = getBufferedInputFrames() + (finalStream ? getTailFrames() : 0);
            started = false;
        } finally {
            exit();
        }
    }

    @Override
    public boolean isEnded() {
        return drainFrames == 0 && super.isEnded();
    }

    @Override
    public ByteBuffer getOutput() {
        if (!enter()) return EMPTY_BUFFER;
        try {
            if (!hasPendingOutput() && drainFrames > 0) {
                int frames = Math.min(BLOCK, drainFrames);
                render(frames);
                drainFrames -= frames;
            }
            ByteBuffer out = super.getOutput();
            if (running && out.hasRemaining()) handed = out;
            return out;
        } finally {
            exit();
        }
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

    // Dry downmix for the off state, fallback and crossfades, in Android 5.1 order.
    private float dry(int frame, boolean right) {
        float front = planar.getFloat(((right ? BLOCK : 0) + frame) * 4);
        if (channels == 2) return front;
        float centre = planar.getFloat((2 * BLOCK + frame) * 4);
        float back = planar.getFloat(((right ? 5 : 4) * BLOCK + frame) * 4);
        return (front + 0.7071f * (centre + back)) * 0.4142f;
    }

    private void render(int frames) {
        rememberConsumed();
        int picked = selection.get();
        if (picked != selectionSeen) {
            selectionSeen = picked;
            clockSet = false;
            if (selected && !started) fadeRemaining = FADE_FRAMES;
            if (!selected) {
                pose.limit(0);
                posePending = false;
            }
        }
        // Never free on this thread. A surplus engine is parked for another thread.
        if (surplus.get() == null) {
            Spare arrived = offered.getAndSet(null);
            if (arrived != null) {
                if (engine == null && arrived.channels == channels) {
                    engine = arrived.bridge;
                    holding = true;
                } else {
                    surplus.set(arrived);
                }
            }
        }
        float[] screen = screenMail.getAndSet(null);
        if (screen != null) {
            azimuth = screen[0];
            spread = screen[1];
            writeSpeakers();
        }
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
        ByteBuffer mail = poseMail.getAndSet(null);
        if (mail != null) {
            pose.clear();
            pose.put(mail).flip();
            posePending = true;
        }

        float target = wanted && engine != null ? 1f : 0f;
        boolean rendered = false;
        if (engine != null && (target > 0f || mix > 0f)) {
            if (mix == 0f) {
                engine.clear();
                engine.setWet(wet);
            } else if (target == 0f) {
                engine.setWet(0f);
            }
            if (posePending) {
                // Catch up after buffering, so the native queue cannot fill with future poses.
                timeNs = Math.max(timeNs, pose.getLong(0));
                engine.pushPose(pose);
                posePending = false;
            }
            rendered = engine.render(timeNs, speakers, planar, stereo);
            if (!rendered) {
                failures.incrementAndGet();
                target = 0f;
            }
        }
        ByteBuffer out = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame);
        for (int i = 0; i < frames; i++) {
            delayLeft[delayCursor] = dry(i, false);
            delayRight[delayCursor] = dry(i, true);
            int read = (delayCursor - delayFrames) & (DELAY - 1);
            float l = delayLeft[read];
            float r = delayRight[read];
            delayCursor = (delayCursor + 1) & (DELAY - 1);
            if (mix != target) {
                mix = target > mix ? Math.min(target, mix + 1f / SWITCH_FRAMES)
                        : Math.max(target, mix - 1f / SWITCH_FRAMES);
            }
            if (mix > 0f) {
                // A failed block has no new wet signal: hold the last pair while it fades.
                if (rendered) {
                    wetLeft = stereo.getFloat(i * 8);
                    wetRight = stereo.getFloat(i * 8 + 4);
                }
                l += mix * (wetLeft - l);
                r += mix * (wetRight - r);
            }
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
