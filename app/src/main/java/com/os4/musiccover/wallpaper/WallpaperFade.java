package com.os4.musiccover.wallpaper;

import com.os4.musiccover.Gen;
import com.os4.musiccover.WallpaperProbe;
import com.os4.musiccover.Xp;
import com.os4.musiccover.cover.CoverCompose;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import io.github.libxposed.api.XposedInterface;

/**
 * The cross-fade between two lock pictures: the GPU fade drawn in the OEM's own GL pass, the CPU
 * fallback that blends into a buffer, the thread priority raised while either runs, and the
 * darkening that belongs to the picture in the texture (the OEM's own, read where it hands it
 * over, and applied on the GL thread every frame).
 *
 * Moved out of WallpaperProbe as it was (2026-11-04): every member whole with its comments,
 * references across the line prefixed with WallpaperProbe. or WallpaperFade., private dropped
 * where the other side needs it. Nothing else changed.
 */
public final class WallpaperFade {

    private WallpaperFade() {
    }

    public static final float ENTER_EXIT_BLUR_DP = 10f;
    public static final float TRACK_SWAP_BLUR_DP = 6f;
    public static volatile boolean sBlurGlBroken;

    public static float midpointBlurRadiusPx(float t, float peakDp, float density) {
        if (peakDp <= 0f || density <= 0f || t <= 0f || t >= 1f) return 0f;
        float r = (float) (peakDp * density * Math.sin(Math.PI * t));
        return r < 0.5f ? 0f : r;
    }

    public static float midpointBlurMix(float t) {
        if (t <= 0f || t >= 1f) return 0f;
        float s = Math.min(1f, (float) (Math.sin(Math.PI * t) * 2.5));
        return s * s * (3f - 2f * s);
    }

    /** The darkening the lock screen's real wallpaper is drawn with: the desktop's, once known. */
    public static boolean origDarken() {
        return WallpaperProbe.sHomeDarkenKnown ? WallpaperProbe.sHomeDarken : WallpaperProbe.sOemDarken;
    }
    private static volatile long sFadeSentAt;
    /**
     * How long to wait for that acknowledgement before composing anyway. A reload that never
     * reaches the upload path - coalesced, or the engine simply not asking for a frame - must
     * cost a dropped frame, not a fade that stops half way.
     */
    private static final long FADE_ACK_MS = 48L;
    private static final Paint sFadePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    /** Which fade is the current one, so a track change mid-flight cancels the old one. */
    private static volatile int sFadeGen;
    private static final long FADE_STEP_MS = 16L;

    // ------------------------------------------------------------------ the GPU crossfade

    /**
     * The crossfade done on the GPU instead of by re-uploading the texture every frame.
     *
     * The CPU fade above is capped by what one frame of it costs, and that turned out not to be
     * the blend: measured on OS4.0.0.35 over a day of track changes, 9-17 frames per ~385ms fade
     * with the blend at 4-6ms and the rest spent waiting 17-89 times for the GL thread. Read off
     * the dex, every reloadTexture() is ImageEngineImpl.L(): U() re-runs onSurfaceCreated() -
     * glCreateProgram + glProgramBinary, glGenTextures, a full texImage2D, glGenerateMipmap, and
     * the frosting - and then, because the request was T(false), finishRendering() tears the EGL
     * context down so the next frame has to rebuild it first. The previous texture is never
     * deleted either; it only goes when that context does.
     *
     * So this uploads each end exactly once. The picture being faded TO goes through one normal
     * reload, which is the OEM's own upload, frosting included, and is the steady state the fade
     * lands on. The picture being faded FROM goes into a texture of ours on the first frame after.
     * Every frame of the fade is then just a redraw - T(true), with the surface-created flag left
     * alone - and after the OEM has drawn its texture, the draw hook below issues the OEM's own
     * draw() once more with our texture bound and constant-alpha blending. Same program, same
     * uniforms, so darken, dark mode, the wake zoom and the reveal apply to both pictures alike.
     *
     * Only for AnimImageGLProgram itself: the glass/gradient/blur programs override commonDraw()
     * with passes of their own, and redrawing their last one would be wrong. Those fall back to
     * the CPU fade, and so does anything this finds it cannot do mid-flight.
     */
    public static final class GpuFade {
        /** The picture in our texture, drawn over the OEM's at the fade's alpha. */
        final Bitmap from;
        /** The picture in the OEM's texture, underneath. */
        final Bitmap to;
        /** The overlay's alpha at the start and at the end. A fresh fade goes 1 -> 0. */
        final float a0, a1;
        /**
         * What the screen shows when this lands. `to` for a fade that ends with the overlay gone;
         * for one that ends with the overlay at full strength, the picture the OEM texture has
         * to be swapped to before the overlay can be let go - see drawGpuFade().
         */
        public final Bitmap dest;
        final long durMs;
        public final float peakBlurDp;
        final Runnable done;
        /** The fade this one reversed, whose texture of `from` it takes over. GL thread clears it. */
        volatile GpuFade inherit;
        final long startedAt = SystemClock.uptimeMillis();
        /** Set on the GL thread once the upload of the far end has gone through. */
        public volatile boolean armed;
        volatile boolean finished;
        volatile long t0;
        volatile int frames;
        volatile long uploadMs;
        volatile int contexts;
        /** The end-of-fade swap of the OEM texture to `dest`: asked for, and landed. */
        public volatile boolean swapRequested;
        public volatile boolean swapUploaded;
        /** GL thread only: the swap has been posted to the main thread. */
        boolean swapPosted;

        GpuFade(Bitmap from, Bitmap to, float a0, float a1, Bitmap dest, long durMs,
                float peakBlurDp, Runnable done) {
            this.from = from;
            this.to = to;
            this.a0 = a0;
            this.a1 = a1;
            this.dest = dest;
            this.durMs = durMs;
            this.peakBlurDp = peakBlurDp;
            this.done = done;
        }

        /** The overlay's alpha at `now`, as the GL thread will draw it. */
        float alphaAt(long now) {
            long s = t0;
            if (!armed || s == 0L) return a0;
            float t = Math.min(1f, (now - s) / (float) durMs);
            // The CPU fade's curve, so switching between the two changes the cost, not the feel.
            float e = 1f - (1f - t) * (1f - t) * (1f - t);
            return a0 + (a1 - a0) * e;
        }

        /** The picture this fade started from. */
        Bitmap start() {
            return a1 >= 0.5f ? to : from;
        }
    }
    private static GpuFade sGlTexFor;
    private static android.opengl.EGLContext sGlTexCtx;
    private static final int[] sGlInts = new int[4];
    private static final float[] sGlColor = new float[4];
    /** A fade that has not seen its last frame this long after it should have is ended here. */
    private static final long GPU_FADE_GRACE_MS = 1500L;

    /**
     * Crossfades the keyguard texture from one picture to another.
     *
     * Both ends are already at texture size and both live in this process, so a frame costs one
     * blend and one re-upload and nothing crosses a process boundary - which is the only reason
     * this is affordable at all.
     *
     * The OEM's own reveal animator was the obvious thing to drive and is the wrong shape. Its
     * shader says so itself: "Reveal is the animation value that goes from 1 (the image is
     * hidden) to 0 (the image is visible)", and the branch behind it is
     * blendSrcOver(vec4(0.,0.,0.,uReveal), ori) - one texture fading to black. It can dissolve a
     * picture; it cannot dissolve between two, which is what Apple's transition is.
     *
     * Time-based rather than step-based: a frame that overruns costs a frame, not a longer
     * transition. The clock is springing to its own curve over in SystemUI and cannot wait.
     */
    public static void startFade(final Bitmap from, final Bitmap to, final Runnable done) {
        startFade(from, to, done, WallpaperProbe.sFadeMs, 0f);
    }

    public static void startFade(final Bitmap from, final Bitmap to, final Runnable done,
                                  final long durMs) {
        startFade(from, to, done, durMs, 0f);
    }

    public static void startFade(final Bitmap from, final Bitmap to, final Runnable done,
                                  final long durMs, final float peakBlurDp) {
        final Context ctx = WallpaperProbe.sCtx;
        if (ctx == null || from == null || to == null || from.isRecycled() || to.isRecycled()
                || from.getWidth() != to.getWidth() || from.getHeight() != to.getHeight()) {
            cancelAll();
            Xp.log(WallpaperProbe.TAG + "no fade: " + WallpaperProbe.describe(from) + " -> " + WallpaperProbe.describe(to));
            if (done != null) done.run();
            WallpaperEngines.reloadTexture();
            return;
        }
        if (WallpaperProbe.sSharedLock && WallpaperEngines.lockEngine() == null) {
            cancelAll();
            // The desktop is on screen and the lock screen's picture is not on it: nothing to
            // fade. The cover is put on when the lock screen comes back - syncSharedLock().
            if (done != null) done.run();
            return;
        }
        if (gpuFadeUsable()) {
            startGpuFade(from, to, done, durMs, peakBlurDp);
            return;
        }
        cancelAll();
        if (fadeTooExpensive(from)) {
            if (done != null) done.run();
            WallpaperEngines.reloadTexture();
            return;
        }
        // Both ends agree with each other by the check above; whether they agree with the
        // TEXTURE is the thing that decides how this looks on screen, and it is the one number
        // that is not in either of them. Logged once per fade so a report of a bad transition
        // can be read off the log instead of guessed at.
        if (from.getWidth() != WallpaperProbe.sReportedW || from.getHeight() != WallpaperProbe.sReportedH) {
            Xp.log(WallpaperProbe.TAG + "fade " + WallpaperProbe.describe(from) + " -> " + WallpaperProbe.describe(to)
                    + " does NOT match the texture " + WallpaperProbe.sReportedW + "x" + WallpaperProbe.sReportedH);
        }
        final int fw = from.getWidth(), fh = from.getHeight();
        final int gen = ++sFadeGen;
        final long t0 = SystemClock.uptimeMillis();
        final long[] spent = {0L, 0L, 0L};  // blend ms, frames, frames waited out
        WallpaperProbe.sFrostSkipping = WallpaperProbe.sSkipFrost;
        WallpaperProbe.sFadeInFlight = false;
        final Runnable step = new Runnable() {
            @Override
            public void run() {
                // A newer fade has taken over - a track changed while this one was in the air.
                // It owns sFade and the buffer now, so this one simply stops.
                if (gen != sFadeGen) return;
                long now = SystemClock.uptimeMillis();
                // The GL thread has not finished with the buffer yet. Come back rather than
                // compose over the top of it - see sFadeInFlight.
                if (WallpaperProbe.sFadeInFlight && now - sFadeSentAt < FADE_ACK_MS) {
                    spent[2]++;
                    Gen.postDelayed(this, 2L);
                    return;
                }
                long el = now - t0;
                if (el >= durMs) {
                    WallpaperProbe.sFade = null;
                    WallpaperProbe.sFadeInFlight = false;
                    WallpaperProbe.sFrostSkipping = false;
                    if (done != null) done.run();
                    // The last upload is a normal one: the real bitmap, and the frosted copy
                    // regenerated from it.
                    WallpaperEngines.reloadTexture();
                    Xp.log(WallpaperProbe.TAG + "fade done in " + el + "ms over " + spent[1] + " frames, blend "
                            + (spent[1] == 0 ? 0 : spent[0] / spent[1]) + "ms/frame, waited "
                            + spent[2] + "x for the upload"
                            + (WallpaperProbe.sSkipFrost ? ", frosting skipped" : ""));
                    return;
                }
                float t = el / (float) durMs;
                // Ease OUT, not smoothstep. The clock it has to keep company with is a spring,
                // and a spring is all front-loaded: most of the movement is over in the first
                // third. A symmetric curve spends that third barely changing, which is exactly
                // when the eye is looking, and then finishes after the clock has stopped.
                float e = 1f - (1f - t) * (1f - t) * (1f - t);
                // A buffer nobody can be reading. With both taken - one published and not yet
                // picked up, the other still being uploaded - this frame is skipped rather than
                // composed over one of them, which is what tore the texture on slower phones.
                Bitmap dst = pickFadeBuf(fw, fh);
                if (dst == null) {
                    spent[2]++;
                    Gen.postDelayed(this, 2L);
                    return;
                }
                long b0 = SystemClock.uptimeMillis();
                blendInto(dst, from, to, e, Math.min(1f, Math.max(0f, t)), peakBlurDp);
                spent[0] += SystemClock.uptimeMillis() - b0;
                spent[1]++;
                synchronized (WallpaperProbe.FADE_LOCK) {
                    WallpaperProbe.sFade = dst;
                }
                WallpaperProbe.sFadeInFlight = true;
                sFadeSentAt = SystemClock.uptimeMillis();
                // Kept alive between frames: T(false) finishes rendering after every frame,
                // which throws the EGL context away for the next one to rebuild.
                WallpaperEngines.reloadEngine(WallpaperEngines.lockEngine(), true);
                Gen.postDelayed(this, FADE_STEP_MS);
            }
        };
        Gen.post(step);
    }

    /**
     * Ends a fade in flight without running its completion. For a fade that has become invalid
     * rather than one that has finished - the buffer it was composing into no longer matches
     * the texture, so nothing it produces from here is worth uploading.
     */
    public static void cancelFade() {
        sFadeGen++;
        WallpaperProbe.sFade = null;
        WallpaperProbe.sFadeInFlight = false;
        WallpaperProbe.sFrostSkipping = false;
    }

    /**
     * Cancels both CPU and GPU fades in flight and clears the upload override so a subsequent
     * non-fade reload cannot re-upload the old fade target.
     */
    public static void cancelAll() {
        cancelFade();
        GpuFade gf = WallpaperProbe.sGpuFade;
        if (gf != null) {
            gf.finished = true;
            WallpaperProbe.sGpuFade = null;
        }
        WallpaperProbe.sUploadOverride = null;
        boostForFade(false);
    }

    /**
     * A fade buffer of this size that the GL thread cannot be reading, or null if both are busy.
     *
     * The choice is made under FADE_LOCK, and the lambda takes sFade and marks it as uploading
     * under the same lock, so a buffer picked here is neither published (the lambda cannot pick
     * it up while it is being composed) nor mid-upload. Main thread only.
     */
    private static Bitmap pickFadeBuf(int w, int h) {
        synchronized (WallpaperProbe.FADE_LOCK) {
            if (usableFadeBuf(WallpaperProbe.sFadeBuf, w, h)) return WallpaperProbe.sFadeBuf;
            if (usableFadeBuf(WallpaperProbe.sFadeBuf2, w, h)) return WallpaperProbe.sFadeBuf2;
            // Allocate into a slot that is free - never over a buffer that is still in use,
            // or the upload reading it would be reading a recycled or replaced bitmap.
            if (!fadeBufBusy(WallpaperProbe.sFadeBuf)) {
                WallpaperProbe.sFadeBuf = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                return WallpaperProbe.sFadeBuf;
            }
            if (!fadeBufBusy(WallpaperProbe.sFadeBuf2)) {
                WallpaperProbe.sFadeBuf2 = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                return WallpaperProbe.sFadeBuf2;
            }
            return null;
        }
    }

    private static boolean fadeBufBusy(Bitmap b) {
        return b != null && (b == WallpaperProbe.sFade || b == WallpaperProbe.sUploading);
    }

    private static boolean usableFadeBuf(Bitmap b, int w, int h) {
        return b != null && !b.isRecycled() && b.getWidth() == w && b.getHeight() == h
                && !fadeBufBusy(b);
    }

    /** Whether the GPU fade can be trusted with the keyguard as it is right now. */
    public static boolean gpuFadeUsable() {
        if (!WallpaperProbe.sGpuFadeOn || WallpaperProbe.sGpuFadeBroken || !WallpaperProbe.sDrawHooked || WallpaperProbe.sPlainProgram == null) return false;
        // On a shared still the desktop renderer stands in for the keyguard's, and it is known
        // before its first upload as the lock screen's - which is the upload the fade starts.
        Object renderer = WallpaperProbe.sSharedLock ? WallpaperProbe.sDesktopRenderer : WallpaperProbe.sKeyguardRenderer;
        if (renderer == null || WallpaperEngines.lockEngine() == null) return false;
        try {
            Object prog = Xp.getObjectField(Xp.getObjectField(renderer, "mAnimator"), "mProgram");
            if (prog != null && prog.getClass() == WallpaperProbe.sPlainProgram) return true;
            Xp.log(WallpaperProbe.TAG + "gpu fade not used: the keyguard program is "
                    + (prog == null ? "null" : prog.getClass().getSimpleName()));
        } catch (Throwable t) {
            Xp.log(WallpaperProbe.TAG + "gpu fade not used: " + t);
        }
        return false;
    }
    /** What boostForFade raised, and from what. Main thread. */
    private static int sBoostedMainFrom = Integer.MIN_VALUE;
    private static int sBoostedGlTid;
    private static int sBoostedGlFrom;
    private static boolean sBoostLogged;

    /**
     * The fade's two threads at display priority while it runs, and back after. Main thread.
     *
     * With four cores up and all four full - SystemUI's frames, its GC, WeChat in the background -
     * the fade's main thread and GL thread sat runnable for 400-800ms of a 1.1s entry (trace
     * 2026-10-20): the cover came up late and stalled half way, though each of its frames is a
     * millisecond or two. Raised only as far as URGENT_DISPLAY, still below SystemUI's render
     * thread, and never lowered from where it already was.
     */
    private static void boostForFade(boolean on) {
        final int want = android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY;
        try {
            if (on) {
                if (sBoostedMainFrom == Integer.MIN_VALUE) {
                    int now = android.os.Process.getThreadPriority(android.os.Process.myTid());
                    if (now > want) {
                        android.os.Process.setThreadPriority(want);
                        sBoostedMainFrom = now;
                    }
                }
                int gl = WallpaperProbe.sKeyguardGlTid;
                if (gl != 0 && sBoostedGlTid == 0) {
                    int now = android.os.Process.getThreadPriority(gl);
                    if (now > want) {
                        android.os.Process.setThreadPriority(gl, want);
                        sBoostedGlTid = gl;
                        sBoostedGlFrom = now;
                        if (!sBoostLogged) {
                            sBoostLogged = true;
                            Xp.log(WallpaperProbe.TAG + "fade threads raised to " + want + " (GL " + gl + " from "
                                    + now + ", main from " + sBoostedMainFrom + ")");
                        }
                    }
                }
                return;
            }
            if (sBoostedMainFrom != Integer.MIN_VALUE) {
                android.os.Process.setThreadPriority(sBoostedMainFrom);
                sBoostedMainFrom = Integer.MIN_VALUE;
            }
            if (sBoostedGlTid != 0) {
                int gl = sBoostedGlTid;
                sBoostedGlTid = 0;
                android.os.Process.setThreadPriority(gl, sBoostedGlFrom);
            }
        } catch (Throwable t) {
            // Not allowed, or the GL thread is gone: the fade runs as it always did.
            sBoostedMainFrom = Integer.MIN_VALUE;
            sBoostedGlTid = 0;
            Xp.d(WallpaperProbe.TAG + "fade priority: " + t);
        }
    }

    private static void startGpuFade(Bitmap from, Bitmap to, Runnable done,
                                     long durMs, float peakBlurDp) {
        boostForFade(true);
        // A CPU fade still running owns sFade; stop it before the texture changes hands. A GPU
        // fade overtaken by this one simply stops too, without running its completion - the
        // same rule the CPU fade's generation check follows, and for the same reason: the one
        // that matters here is the exit's, which clears the art this new fade has just set.
        cancelFade();
        final GpuFade old = WallpaperProbe.sGpuFade;
        final GpuFade f;
        if (old != null && !old.finished) {
            float a = old.alphaAt(SystemClock.uptimeMillis());
            // Not once the old fade has started swapping its underneath picture: the OEM texture
            // may already be its far end, which this reversal would otherwise take for its start.
            // That fade is visually over by then, so a fresh fade from it is the right thing.
            if (!old.swapRequested && sameImage(to, old.start())) {
                // Going back to where the running fade came from - the big and small clock
                // toggled again before the last toggle had finished. Starting over from `from`
                // would jump the wallpaper to that fade's far end and fade back from there.
                // Both pictures are already on the GPU, so this runs the same pair backwards
                // from the alpha on screen right now, and uploads nothing to do it.
                float target = old.a1 >= 0.5f ? 0f : 1f;
                f = new GpuFade(old.from, old.to, a, target, to, durMs,
                        Math.max(peakBlurDp, old.peakBlurDp), done);
                f.inherit = old;
                f.armed = old.armed;
                f.t0 = old.armed ? SystemClock.uptimeMillis() : 0L;
                WallpaperProbe.sUploadOverride = old.to;
                WallpaperProbe.sGpuFade = f;
                if (!old.armed) {
                    WallpaperEngines.reloadEngine(WallpaperEngines.lockEngine(), true);
                }
                Xp.log(WallpaperProbe.TAG + "gpu fade reversed at alpha " + Math.round(a * 100f) / 100f
                        + " -> " + target);
            } else {
                // A third picture - a skip while the last one was still fading. Only two
                // pictures can be on screen, so start from whichever of the two dominates it
                // now: the jump is at most half a fade instead of all of one.
                Bitmap near = a >= 0.5f ? old.from : old.to;
                if (near != null && !near.isRecycled() && near.getWidth() == to.getWidth()
                        && near.getHeight() == to.getHeight()) {
                    from = near;
                }
                f = startFreshGpuFade(from, to, done, durMs, peakBlurDp);
            }
        } else {
            f = startFreshGpuFade(from, to, done, durMs, peakBlurDp);
        }
        android.view.Choreographer.FrameCallback loop =
                new android.view.Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (WallpaperProbe.sGpuFade != f) return;
                if (SystemClock.uptimeMillis() - f.startedAt > f.durMs + GPU_FADE_GRACE_MS) {
                    // The GL thread stopped drawing - the screen went off, or the cached frame
                    // request did not reach preRender on this build. Fail over if 0 frames ran,
                    // then land with a real reload.
                    WallpaperProbe.sLastFade = "TIMED OUT after " + f.frames + " frames (armed=" + f.armed
                            + ", swap=" + f.swapRequested + "/" + f.swapUploaded + ")";
                    Xp.log(WallpaperProbe.TAG + "gpu fade timed out after " + f.frames + " frames (armed="
                            + f.armed + ", swap=" + f.swapRequested + "/" + f.swapUploaded + ")");
                    if (f.frames == 0 && !f.armed) {
                        WallpaperEngines.onFadeTimedOutWithoutDraw(WallpaperEngines.lockEngine());
                    }
                    finishGpuFade(f);
                    WallpaperEngines.reloadTexture();
                    return;
                }
                WallpaperEngines.requestFrame(true);
                Gen.frame(this);
            }
        };
        Gen.frame(loop);
    }

    /** A fade from `from` to `to` from the start: one reload uploads `to` underneath. */
    private static GpuFade startFreshGpuFade(Bitmap from, Bitmap to, Runnable done,
                                             long durMs, float peakBlurDp) {
        GpuFade f = new GpuFade(from, to, 1f, 0f, to, durMs, peakBlurDp, done);
        WallpaperProbe.sUploadOverride = to;
        WallpaperProbe.sGpuFade = f;
        WallpaperEngines.reloadEngine(WallpaperEngines.lockEngine(), true);
        return f;
    }

    /**
     * Whether two pictures are the same picture. Identity first; otherwise the same size and the
     * same coarse print, because a cover re-composed for the same track is a new Bitmap with the
     * same pixels, and that is exactly the case a toggle back into cover mode produces.
     */
    private static boolean sameImage(Bitmap a, Bitmap b) {
        if (a == b) return true;
        if (a == null || b == null || a.isRecycled() || b.isRecycled()) return false;
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return false;
        return WallpaperDiag.print8(a) == WallpaperDiag.print8(b);
    }

    /** Main thread. Lands a fade: its completion runs and the override goes. */
    private static void finishGpuFade(GpuFade f) {
        if (WallpaperProbe.sGpuFade != f) return;
        WallpaperProbe.sGpuFade = null;
        WallpaperProbe.sUploadOverride = null;
        boostForFade(false);
        if (f.done != null) f.done.run();
        // A cover that has just faded out leaves the desktop holding the lock screen's cut of
        // its own picture. Put back now, under the lock screen where it looks the same, rather
        // than as the user unlocks.
        if (WallpaperProbe.sSharedLock) WallpaperEngines.syncSharedLock();
        // A video held back by the fade is drawn from the next frame; ask for it rather than
        // wait on the player's next one, which a paused player would never send.
        if (WallpaperVideo.on()) WallpaperEngines.videoFrame();
    }

    /** Any thread. Ends a fade that cannot continue, with a plain reload so nothing is stranded. */
    public static void abortGpuFade(final GpuFade f) {
        f.finished = true;
        Gen.post(new Runnable() {
            @Override
            public void run() {
                if (WallpaperProbe.sGpuFade != f) return;
                finishGpuFade(f);
                WallpaperEngines.reloadTexture();
            }
        });
    }

    /**
     * GL thread, before the OEM draws: the darkening that belongs to the picture in its texture.
     * Every frame rather than once, because the texture changes hands under reloads the OEM's
     * own updateMaskLayerStatus() does not follow.
     */
    public static void applyDarken(Object renderer) {
        try {
            Object prog = Xp.getObjectField(Xp.getObjectField(renderer, "mAnimator"), "mProgram");
            if (prog == null) return;
            int want = origDarken() && !WallpaperProbe.sTexShowsCover ? 1 : 0;
            if (((Integer) Xp.getObjectField(prog, "mDarken")).intValue() != want) {
                Xp.setObjectField(prog, "mDarken", want);
            }
        } catch (Throwable t) {
            WallpaperProbe.sDarkenBroken = true;
            Xp.log(WallpaperProbe.TAG + "cannot set the darkening, leaving it to the OEM: " + t);
        }
    }

    /**
     * One frame of the GPU fade, on the GL thread, after the OEM has drawn the far end.
     *
     * Also where our texture is let go of - when its fade has ended or been replaced, and only
     * in the context that made it. A texture of a context that has since been destroyed went
     * with that context and is not ours to delete any more.
     */
    public static void drawGpuFade(Object renderer, final GpuFade f) {
        android.opengl.EGLContext ctx = android.opengl.EGL14.eglGetCurrentContext();
        // A reversed fade takes over the texture of the fade it reversed - same picture, so
        // there is nothing to upload again. The chain is walked because a toggle can reverse a
        // reversal before the GL thread has drawn the first one.
        if (f != null && WallpaperProbe.sGlTex != 0 && sGlTexFor != f && f.inherit != null) {
            int depth = 0;
            for (GpuFade p = f.inherit; p != null && depth < 16; p = p.inherit, depth++) {
                if (p == sGlTexFor && p.from == f.from) {
                    sGlTexFor = f;
                    break;
                }
            }
        }
        if (f != null) f.inherit = null;
        if (WallpaperProbe.sGlTex != 0 && (sGlTexFor != f || f.finished || !ctx.equals(sGlTexCtx))) {
            if (ctx.equals(sGlTexCtx)) {
                GLES20.glDeleteTextures(1, new int[]{WallpaperProbe.sGlTex}, 0);
            }
            WallpaperProbe.sGlTex = 0;
            sGlTexFor = null;
            sGlTexCtx = null;
        }
        if (f == null || f.finished) return;

        long now = SystemClock.uptimeMillis();
        // The clock starts with the first frame that shows the far end underneath, so a reload
        // that lands late shortens nothing: until then the near end is drawn at full strength
        // over whatever the texture still is, which is the near end anyway.
        if (f.armed && f.t0 == 0L) f.t0 = now;
        long el = f.t0 == 0L ? 0L : now - f.t0;
        boolean holding = false;
        if (el >= f.durMs && f.a1 >= 0.5f && !f.swapUploaded) {
            // Landing with the overlay at full strength: the screen already shows `dest`, but
            // from OUR texture. The OEM's has to become it before the overlay can go, or letting
            // go would cut back to the picture underneath. So one reload, and the overlay is
            // held at full strength until the upload hook says it has landed.
            holding = true;
            if (!f.swapPosted) {
                f.swapPosted = true;
                Gen.post(new Runnable() {
                    @Override
                    public void run() {
                        if (WallpaperProbe.sGpuFade != f) return;
                        f.swapRequested = true;
                        WallpaperProbe.sUploadOverride = f.dest;
                        WallpaperEngines.reloadEngine(WallpaperEngines.lockEngine(), true);
                    }
                });
            }
        }
        if (el >= f.durMs && !holding) {
            f.finished = true;
            if (WallpaperProbe.sGlTex != 0) {
                GLES20.glDeleteTextures(1, new int[]{WallpaperProbe.sGlTex}, 0);
                WallpaperProbe.sGlTex = 0;
                sGlTexFor = null;
                sGlTexCtx = null;
            }
            Gen.post(new Runnable() {
                @Override
                public void run() {
                    WallpaperProbe.sLastFade = "done in " + (SystemClock.uptimeMillis() - f.startedAt) + "ms, "
                            + f.frames + " frames, armed=" + f.armed;
                    Xp.log(WallpaperProbe.TAG + "gpu fade done in " + (SystemClock.uptimeMillis() - f.startedAt)
                            + "ms from the request, alpha " + Math.round(f.a0 * 100f) / 100f
                            + " -> " + f.a1 + ", " + f.frames + " frames over " + f.durMs
                            + "ms, first upload after " + (f.t0 - f.startedAt) + "ms, near end "
                            + "uploaded in " + f.uploadMs + "ms" + (f.contexts > 1
                            ? ", GL context rebuilt " + (f.contexts - 1) + "x mid-fade" : ""));
                    finishGpuFade(f);
                }
            });
            return;
        }

        Object prog = Xp.getObjectField(Xp.getObjectField(renderer, "mAnimator"), "mProgram");
        if (prog == null || prog.getClass() != WallpaperProbe.sPlainProgram) {
            Xp.log(WallpaperProbe.TAG + "gpu fade dropped: the program became "
                    + (prog == null ? "null" : prog.getClass().getSimpleName()));
            abortGpuFade(f);
            return;
        }
        Object wp = Xp.getObjectField(prog, "mAnimImageGLWallpaper");
        int oemTex = ((Integer) Xp.getObjectField(wp, "mTextureId")).intValue();

        if (WallpaperProbe.sGlTex == 0) {
            if (f.from.isRecycled()) {
                abortGpuFade(f);
                return;
            }
            long u0 = SystemClock.uptimeMillis();
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE);
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, f.from, 0);
            WallpaperProbe.sGlTex = ids[0];
            sGlTexFor = f;
            sGlTexCtx = ctx;
            f.contexts++;
            f.uploadMs += SystemClock.uptimeMillis() - u0;
        }

        float alpha = f.alphaAt(now);

        boolean blend = GLES20.glIsEnabled(GLES20.GL_BLEND);
        int[] fn = sGlInts;
        int[] one = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_SRC_RGB, one, 0);
        fn[0] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_DST_RGB, one, 0);
        fn[1] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_SRC_ALPHA, one, 0);
        fn[2] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_DST_ALPHA, one, 0);
        fn[3] = one[0];
        GLES20.glGetFloatv(GLES20.GL_BLEND_COLOR, sGlColor, 0);

        // draw() is a bare glDrawArrays, so the overlay inherits the uniforms commonDraw() set
        // for the picture underneath - uDarken included. When only one of the two is the
        // original, the overlay gets its own value, and it is put back after.
        boolean darkUnder = false, darkOver = false;
        int uDarken = -1;
        if (WallpaperProbe.sOemDarkenKnown && origDarken() && !WallpaperProbe.sDarkenBroken) {
            darkUnder = !WallpaperProbe.sTexShowsCover;
            darkOver = f.from == WallpaperProbe.sOrig;
            if (darkOver != darkUnder) {
                uDarken = ((Integer) Xp.getObjectField(wp, "uDarken")).intValue();
                GLES20.glUniform1i(uDarken, darkOver ? 1 : 0);
            }
        }

        try {
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_CONSTANT_ALPHA, GLES20.GL_ONE_MINUS_CONSTANT_ALPHA);
            GLES20.glBlendColor(0f, 0f, 0f, alpha);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            // A fresh fade (overlay 1 -> 0) over a motion cover fades the video's last frame out,
            // not the old still - see WallpaperVideo.fadeOverlay.
            int video = f.a0 >= 0.5f && f.a1 < 0.5f ? WallpaperVideo.fadeOverlay() : 0;
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, video != 0 ? video : WallpaperProbe.sGlTex);
            Xp.callMethod(wp, "draw");
            f.frames++;
        } finally {
            if (uDarken != -1) GLES20.glUniform1i(uDarken, darkUnder ? 1 : 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, oemTex);
            GLES20.glBlendFuncSeparate(fn[0], fn[1], fn[2], fn[3]);
            GLES20.glBlendColor(sGlColor[0], sGlColor[1], sGlColor[2], sGlColor[3]);
            if (!blend) GLES20.glDisable(GLES20.GL_BLEND);
        }
    }

    /**
     * Whether a crossfade at this texture size is affordable, measured rather than assumed.
     *
     * Every frame of the fade goes through reloadTexture(), and that is not a cheap poke: it
     * re-runs the OEM's onSurfaceCreated(), which clears the surface, rebuilds the GL program
     * and re-uploads the WHOLE texture. So the cost of a fade is the texture size times the
     * frame count, and it is paid on the GL thread while the clock is springing next to it.
     *
     * Measured on the device, same phone, same 240ms fade, the only difference being the lock
     * wallpaper's own dimensions:
     *
     *   1200x2608 (= the screen)  12.5MB/frame  8 frames  waited 16x for the upload   fine
     *   1579x3432                 21MB/frame    7 frames  waited 51x                  breaks
     *
     * Breaks how: the GL thread falls far enough behind that the compositor picks up a frame
     * from the middle of onSurfaceCreated() - after glClearColor, before updateMVPMatrix - and
     * that frame is the cover drawn small on black, in a corner. Reported from the device as
     * "a small album cover in the top right, then it switches over", in both directions.
     *
     * So the gate is the ratio to the screen, which is the number the frame budget actually
     * scales with. A lock wallpaper the size of the screen is what ensureLockWallpaper() writes
     * and what this was built for; 1.7x the screen is not, and a hard cut is better than a
     * transition that flashes. Unknown surface size fades, as before - never make the OEM's own
     * behaviour worse over a number we have not read yet.
     */
    private static boolean fadeTooExpensive(Bitmap from) {
        long screen = (long) WallpaperProbe.sSurfaceW * WallpaperProbe.sSurfaceH;
        if (screen <= 0) return false;
        long texture = (long) from.getWidth() * from.getHeight();
        if (texture * 2 <= screen * 3) return false;           // <= 1.5x the screen
        Xp.log(WallpaperProbe.TAG + "no fade: " + WallpaperProbe.describe(from) + " is "
                + (Math.round(texture * 10.0 / screen) / 10.0) + "x the screen ("
                + WallpaperProbe.sSurfaceW + "x" + WallpaperProbe.sSurfaceH + ") - one upload of it is "
                + (texture * 4 / (1024 * 1024)) + "MB and the fade needs one per frame."
                + " Swapping in one frame instead.");
        return true;
    }

    /** One frame of the crossfade with optional soft Gaussian midpoint blur. */
    private static void blendInto(Bitmap dst, Bitmap from, Bitmap to, float t,
                                  float rawT, float peakBlurDp) {
        Canvas cv = new Canvas(dst);
        cv.drawBitmap(from, 0f, 0f, null);
        sFadePaint.setAlpha(Math.round(255f * (t < 0f ? 0f : t > 1f ? 1f : t)));
        cv.drawBitmap(to, 0f, 0f, sFadePaint);
        if (peakBlurDp <= 0f) return;
        float density = WallpaperProbe.sCtx == null ? 3f
                : WallpaperProbe.sCtx.getResources().getDisplayMetrics().density;
        float blurPx = midpointBlurRadiusPx(rawT, peakBlurDp, density);
        float blurMix = midpointBlurMix(rawT);
        if (blurPx < 1f || blurMix <= 0.01f) return;
        try {
            float div = Math.max(2f, Math.min(8f, blurPx / 3f));
            int smallW = Math.max(64, Math.min(dst.getWidth() / 4, Math.round(dst.getWidth() / div)));
            Bitmap blurred = CoverCompose.blur(dst, smallW, 2, 1);
            if (blurred != null && !blurred.isRecycled()) {
                sFadePaint.setAlpha(Math.round(255f * blurMix));
                cv.drawBitmap(blurred, null,
                        new android.graphics.Rect(0, 0, dst.getWidth(), dst.getHeight()), sFadePaint);
                if (blurred != dst) blurred.recycle();
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ GPU blurred transition

    private static final int BLUR_ATTR = 7;
    private static EGLContext sBlurCtx;
    private static int sBlurProgMix, sBlurProgGauss, sBlurProgFinal;
    private static int sBlurFromTex, sBlurToTex;
    private static Bitmap sBlurFromBmp, sBlurToBmp;
    private static int sBlurFullW, sBlurFullH, sBlurSmallW, sBlurSmallH;
    private static int sBlurFullTex, sBlurFullFbo;
    private static final int[] sBlurSmallTex = new int[2], sBlurSmallFbo = new int[2];
    private static FloatBuffer sBlurQuad;
    private static boolean sBlurBuffersLive;

    /** Releases GPU blur buffers on the GL thread once no blurred fade is running. */
    public static void releaseBlurIfIdle() {
        if (!sBlurBuffersLive) return;
        EGLContext ctx = EGL14.eglGetCurrentContext();
        releaseBlurGl(ctx);
    }

    /** Clears GL blur state on generation retirement without touching foreign GL contexts. */
    public static void retireGl() {
        EGLContext ctx = EGL14.eglGetCurrentContext();
        if (sBlurCtx != null && sBlurCtx.equals(ctx)) {
            releaseBlurGl(ctx);
        } else {
            forgetBlurGl();
        }
    }

    public static Object drawBlurredGpuFadeFrame(XposedInterface.Chain chain, GpuFade f)
            throws Throwable {
        Object renderer = chain.getThisObject();
        EGLContext ctx = EGL14.eglGetCurrentContext();
        long now = SystemClock.uptimeMillis();
        if (f.armed && f.t0 == 0L) f.t0 = now;
        long el = f.t0 == 0L ? 0L : now - f.t0;
        float t = !f.armed || f.t0 == 0L ? 0f : Math.min(1f, el / (float) Math.max(1L, f.durMs));
        float density = WallpaperProbe.sCtx == null ? 3f
                : WallpaperProbe.sCtx.getResources().getDisplayMetrics().density;
        float blurPx = midpointBlurRadiusPx(t, f.peakBlurDp, density);
        float blurMix = midpointBlurMix(t);

        if (!f.armed || el >= f.durMs || blurPx < 0.5f || blurMix <= 0.001f
                || f.from.isRecycled() || f.to.isRecycled()
                || (f.a0 >= 0.5f && f.a1 < 0.5f && WallpaperVideo.fadeOverlay() != 0)) {
            Object r = chain.proceed();
            drawGpuFade(renderer, f);
            if (f.finished) releaseBlurGl(ctx);
            return r;
        }

        Object prog;
        Object wp;
        int oemTex;
        boolean darkUnder = false, darkOver = false;
        int origDarken = 0;
        boolean darkenChanged = false;
        try {
            prog = Xp.getObjectField(Xp.getObjectField(renderer, "mAnimator"), "mProgram");
            if (prog == null || prog.getClass() != WallpaperProbe.sPlainProgram) {
                Xp.log(WallpaperProbe.TAG + "blur gpu fade dropped: program is "
                        + (prog == null ? "null" : prog.getClass().getSimpleName()));
                abortGpuFade(f);
                releaseBlurGl(ctx);
                return chain.proceed();
            }
            wp = Xp.getObjectField(prog, "mAnimImageGLWallpaper");
            oemTex = ((Integer) Xp.getObjectField(wp, "mTextureId")).intValue();

            if (WallpaperProbe.sOemDarkenKnown && origDarken() && !WallpaperProbe.sDarkenBroken) {
                darkUnder = !WallpaperProbe.sTexShowsCover;
                darkOver = f.from == WallpaperProbe.sOrig;
                origDarken = ((Integer) Xp.getObjectField(prog, "mDarken")).intValue();
            }
            float fromMul = darkOver ? 0.9f : 1f;
            float toMul = darkUnder ? 0.9f : 1f;
            float alpha = f.alphaAt(now);

            renderBlurComposite(ctx, f.from, f.to, alpha, fromMul, toMul, blurPx, blurMix);

            if (origDarken != 0) {
                Xp.setObjectField(prog, "mDarken", 0);
                darkenChanged = true;
            }
            Xp.setObjectField(wp, "mTextureId", sBlurFullTex);
        } catch (Throwable tErr) {
            sBlurGlBroken = true;
            Xp.w(WallpaperProbe.TAG + "blur gpu fade failed, falling back to plain fade: " + tErr);
            releaseBlurGl(ctx);
            Object r = chain.proceed();
            drawGpuFade(renderer, f);
            return r;
        }

        try {
            Object r = chain.proceed();
            f.frames++;
            return r;
        } finally {
            try {
                Xp.setObjectField(wp, "mTextureId", oemTex);
            } catch (Throwable ignored) {
            }
            if (darkenChanged) {
                try {
                    Xp.setObjectField(prog, "mDarken", origDarken);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void renderBlurComposite(EGLContext ctx, Bitmap from, Bitmap to, float alpha,
                                            float fromMul, float toMul,
                                            float blurPx, float blurMix) {
        if (!ctx.equals(sBlurCtx)) {
            forgetBlurGl();
            sBlurCtx = ctx;
            sBlurProgMix = blurProgram(BLUR_VS, FS_BLUR_MIX);
            sBlurProgGauss = blurProgram(BLUR_VS, FS_BLUR_GAUSS);
            sBlurProgFinal = blurProgram(BLUR_VS, FS_BLUR_FINAL);
            if (sBlurQuad == null) {
                sBlurQuad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder())
                        .asFloatBuffer();
                sBlurQuad.put(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f}).position(0);
            }
        }
        int fullW = Math.max(1, to.getWidth());
        int fullH = Math.max(1, to.getHeight());
        if (fullW != sBlurFullW || fullH != sBlurFullH || sBlurFullTex == 0) {
            makeBlurTargets(fullW, fullH);
        }
        if (sBlurFromTex == 0 || sBlurFromBmp != from) {
            sBlurFromTex = uploadBitmapTexture(sBlurFromTex, from);
            sBlurFromBmp = from;
        }
        if (sBlurToTex == 0 || sBlurToBmp != to) {
            sBlurToTex = uploadBitmapTexture(sBlurToTex, to);
            sBlurToBmp = to;
        }
        sBlurBuffersLive = true;

        int[] i1 = new int[1];
        int[] vp = new int[4];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, i1, 0);
        int oldFbo = i1[0];
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, i1, 0);
        int oldProg = i1[0];
        GLES20.glGetIntegerv(GLES20.GL_ARRAY_BUFFER_BINDING, i1, 0);
        int oldBuf = i1[0];
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, i1, 0);
        int oldUnit = i1[0];
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0);
        boolean blend = GLES20.glIsEnabled(GLES20.GL_BLEND);
        boolean scissor = GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST);
        boolean depth = GLES20.glIsEnabled(GLES20.GL_DEPTH_TEST);
        boolean cull = GLES20.glIsEnabled(GLES20.GL_CULL_FACE);

        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glVertexAttribPointer(BLUR_ATTR, 2, GLES20.GL_FLOAT, false, 0, sBlurQuad);
        GLES20.glEnableVertexAttribArray(BLUR_ATTR);

        try {
            // 1. Blended transition frame downsampled to 1/4 res into small[0].
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sBlurSmallFbo[0]);
            GLES20.glViewport(0, 0, sBlurSmallW, sBlurSmallH);
            GLES20.glUseProgram(sBlurProgMix);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sBlurFromTex);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(sBlurProgMix, "uFrom"), 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sBlurToTex);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(sBlurProgMix, "uTo"), 1);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(sBlurProgMix, "uAlpha"), alpha);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(sBlurProgMix, "uFromMul"), fromMul);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(sBlurProgMix, "uToMul"), toMul);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            // 2. Separable 9-tap Gaussian blur H -> small[1], V -> small[0].
            float stepSmall = Math.max(0.25f, blurPx * 0.25f / 4.0f);
            GLES20.glUseProgram(sBlurProgGauss);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(sBlurProgGauss, "uTex"), 0);
            int stepLoc = GLES20.glGetUniformLocation(sBlurProgGauss, "uStep");

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sBlurSmallFbo[1]);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sBlurSmallTex[0]);
            GLES20.glUniform2f(stepLoc, stepSmall / sBlurSmallW, 0f);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sBlurSmallFbo[0]);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sBlurSmallTex[1]);
            GLES20.glUniform2f(stepLoc, 0f, stepSmall / sBlurSmallH);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            // 3. Full-res sharp mix blended smoothly with blurred small[0] into fullFbo.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sBlurFullFbo);
            GLES20.glViewport(0, 0, sBlurFullW, sBlurFullH);
            GLES20.glUseProgram(sBlurProgFinal);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sBlurFromTex);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(sBlurProgFinal, "uFrom"), 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sBlurToTex);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(sBlurProgFinal, "uTo"), 1);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sBlurSmallTex[0]);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(sBlurProgFinal, "uBlur"), 2);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(sBlurProgFinal, "uAlpha"), alpha);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(sBlurProgFinal, "uFromMul"), fromMul);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(sBlurProgFinal, "uToMul"), toMul);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(sBlurProgFinal, "uBlurMix"), blurMix);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        } finally {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            GLES20.glDisableVertexAttribArray(BLUR_ATTR);
            GLES20.glActiveTexture(oldUnit);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, oldBuf);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFbo);
            GLES20.glViewport(vp[0], vp[1], vp[2], vp[3]);
            GLES20.glUseProgram(oldProg);
            if (blend) GLES20.glEnable(GLES20.GL_BLEND);
            if (scissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            if (depth) GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            if (cull) GLES20.glEnable(GLES20.GL_CULL_FACE);
        }
    }

    private static void makeBlurTargets(int w, int h) {
        deleteBlurTargets();
        sBlurFullW = w;
        sBlurFullH = h;
        sBlurSmallW = Math.max(1, w / 4);
        sBlurSmallH = Math.max(1, h / 4);
        sBlurFullTex = blurTexture2d(w, h);
        sBlurFullFbo = blurFbo(sBlurFullTex);
        for (int i = 0; i < 2; i++) {
            sBlurSmallTex[i] = blurTexture2d(sBlurSmallW, sBlurSmallH);
            sBlurSmallFbo[i] = blurFbo(sBlurSmallTex[i]);
        }
    }

    private static int uploadBitmapTexture(int texId, Bitmap bmp) {
        if (texId == 0) {
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            texId = ids[0];
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
        return texId;
    }

    private static int blurTexture2d(int w, int h) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE, null);
        return id[0];
    }

    private static int blurFbo(int tex) {
        int[] old = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, old, 0);
        int[] id = new int[1];
        GLES20.glGenFramebuffers(1, id, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, id[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, tex, 0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, old[0]);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("blur framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
        return id[0];
    }

    private static int blurProgram(String vs, String fs) {
        int v = blurShader(GLES20.GL_VERTEX_SHADER, vs);
        int f = blurShader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glBindAttribLocation(p, BLUR_ATTR, "aPos");
        GLES20.glLinkProgram(p);
        GLES20.glDeleteShader(v);
        GLES20.glDeleteShader(f);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(p);
            GLES20.glDeleteProgram(p);
            throw new IllegalStateException("blur shader link: " + log);
        }
        return p;
    }

    private static int blurShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(s);
            GLES20.glDeleteShader(s);
            throw new IllegalStateException("blur shader compile: " + log);
        }
        return s;
    }

    private static void deleteBlurTargets() {
        if (sBlurFullTex != 0) {
            GLES20.glDeleteFramebuffers(3,
                    new int[]{sBlurFullFbo, sBlurSmallFbo[0], sBlurSmallFbo[1]}, 0);
            GLES20.glDeleteTextures(3,
                    new int[]{sBlurFullTex, sBlurSmallTex[0], sBlurSmallTex[1]}, 0);
        }
        sBlurFullTex = sBlurFullFbo = 0;
        sBlurSmallTex[0] = sBlurSmallTex[1] = sBlurSmallFbo[0] = sBlurSmallFbo[1] = 0;
        sBlurFullW = sBlurFullH = sBlurSmallW = sBlurSmallH = 0;
    }

    private static void releaseBlurBuffers(EGLContext ctx) {
        if (ctx != null && ctx.equals(sBlurCtx)) {
            deleteBlurTargets();
            if (sBlurFromTex != 0 || sBlurToTex != 0) {
                GLES20.glDeleteTextures(2, new int[]{sBlurFromTex, sBlurToTex}, 0);
            }
        }
        sBlurFromTex = sBlurToTex = 0;
        sBlurFromBmp = sBlurToBmp = null;
        sBlurFullTex = sBlurFullFbo = 0;
        sBlurSmallTex[0] = sBlurSmallTex[1] = sBlurSmallFbo[0] = sBlurSmallFbo[1] = 0;
        sBlurFullW = sBlurFullH = sBlurSmallW = sBlurSmallH = 0;
        sBlurBuffersLive = false;
    }

    private static void releaseBlurGl(EGLContext ctx) {
        boolean ours = sBlurCtx != null && sBlurCtx.equals(ctx);
        releaseBlurBuffers(ctx);
        if (ours) {
            if (sBlurProgMix != 0) GLES20.glDeleteProgram(sBlurProgMix);
            if (sBlurProgGauss != 0) GLES20.glDeleteProgram(sBlurProgGauss);
            if (sBlurProgFinal != 0) GLES20.glDeleteProgram(sBlurProgFinal);
        }
        forgetBlurGl();
    }

    private static void forgetBlurGl() {
        sBlurCtx = null;
        sBlurProgMix = sBlurProgGauss = sBlurProgFinal = 0;
        sBlurFromTex = sBlurToTex = 0;
        sBlurFromBmp = sBlurToBmp = null;
        sBlurFullTex = sBlurFullFbo = 0;
        sBlurSmallTex[0] = sBlurSmallTex[1] = sBlurSmallFbo[0] = sBlurSmallFbo[1] = 0;
        sBlurFullW = sBlurFullH = sBlurSmallW = sBlurSmallH = 0;
        sBlurBuffersLive = false;
    }

    private static final String BLUR_VS = ""
            + "attribute vec2 aPos;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "  vUv = (aPos + 1.0) * 0.5;\n"
            + "  gl_Position = vec4(aPos, 0.0, 1.0);\n"
            + "}\n";

    private static final String FS_BLUR_MIX = ""
            + "precision mediump float;\n"
            + "varying vec2 vUv;\n"
            + "uniform sampler2D uFrom;\n"
            + "uniform sampler2D uTo;\n"
            + "uniform float uAlpha;\n"
            + "uniform float uFromMul;\n"
            + "uniform float uToMul;\n"
            + "void main() {\n"
            + "  vec3 a = texture2D(uFrom, vUv).rgb * uFromMul;\n"
            + "  vec3 b = texture2D(uTo, vUv).rgb * uToMul;\n"
            + "  gl_FragColor = vec4(mix(b, a, uAlpha), 1.0);\n"
            + "}\n";

    private static final String FS_BLUR_GAUSS = ""
            + "precision mediump float;\n"
            + "varying vec2 vUv;\n"
            + "uniform sampler2D uTex;\n"
            + "uniform vec2 uStep;\n"
            + "void main() {\n"
            + "  vec3 c = texture2D(uTex, vUv).rgb * 0.20416369;\n"
            + "  c += (texture2D(uTex, vUv + uStep).rgb + texture2D(uTex, vUv - uStep).rgb) * 0.18017382;\n"
            + "  c += (texture2D(uTex, vUv + uStep * 2.0).rgb + texture2D(uTex, vUv - uStep * 2.0).rgb) * 0.12383154;\n"
            + "  c += (texture2D(uTex, vUv + uStep * 3.0).rgb + texture2D(uTex, vUv - uStep * 3.0).rgb) * 0.06628225;\n"
            + "  c += (texture2D(uTex, vUv + uStep * 4.0).rgb + texture2D(uTex, vUv - uStep * 4.0).rgb) * 0.02763055;\n"
            + "  gl_FragColor = vec4(c, 1.0);\n"
            + "}\n";

    private static final String FS_BLUR_FINAL = ""
            + "precision mediump float;\n"
            + "varying vec2 vUv;\n"
            + "uniform sampler2D uFrom;\n"
            + "uniform sampler2D uTo;\n"
            + "uniform sampler2D uBlur;\n"
            + "uniform float uAlpha;\n"
            + "uniform float uFromMul;\n"
            + "uniform float uToMul;\n"
            + "uniform float uBlurMix;\n"
            + "void main() {\n"
            + "  vec3 a = texture2D(uFrom, vUv).rgb * uFromMul;\n"
            + "  vec3 b = texture2D(uTo, vUv).rgb * uToMul;\n"
            + "  vec3 sharp = mix(b, a, uAlpha);\n"
            + "  vec3 soft = texture2D(uBlur, vUv).rgb;\n"
            + "  gl_FragColor = vec4(mix(sharp, soft, uBlurMix), 1.0);\n"
            + "}\n";
}
