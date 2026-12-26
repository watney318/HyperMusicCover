package com.os4.musiccover.cover;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Xp;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Full-screen motion cover renderer for unlocked lockscreen notification centres
 * ({@code LockShade} / {@code HyperLightCompat}).
 *
 * <p>Uses the same zero-copy SystemUI pipeline as {@link com.os4.musiccover.card.CardVideo}
 * ({@code MediaPlayer -> SurfaceTexture(OES) -> GLES2 -> ImageReader(RGBA_8888 HardwareBuffer)
 * -> Bitmap.wrapHardwareBuffer}) combined with {@link com.os4.musiccover.wallpaper.WallpaperVideo}'s
 * 3-pass full-screen composition shaders (mirrored backdrop -> box blur -> feathered band +
 * live lyrics frosting).
 *
 * <p>Resources are allocated strictly on demand when LockShade/compat is active in full-screen
 * cover mode, paused immediately on shade close or screen-off, and released after {@link #PARK_MS}
 * of inactivity.
 */
public final class CompatVideo {

    private CompatVideo() {}

    private static final String TAG = "[MCCompatVideo] ";

    /** Buffers in the reader: 2 held by UI/RenderThread, 1 being drawn into, 1 spare. */
    private static final int MAX_IMAGES = 4;
    /** Cap output long side to balance crispness with GPU fillrate and memory (~18 MB for 4 buffers). */
    public static final int MAX_LONG_SIDE = 1600;
    /** How long a paused player stays parked after LockShade closes before releasing resources. */
    static final long PARK_MS = 30_000L;
    private static final float FROST_FADE_MS = 350f;
    private static final float LAYOUT_ANIM_MS = 280f;
    private static final long ANIM_TICK_MS = 16L;

    // ---------------------------------------------------------------- main-thread state

    private static Context sAppCtx;
    private static String sSourcePath;
    private static String sLoadedPath;
    private static boolean sWanted;
    private static boolean sShadeWanted;
    private static boolean sLockscreenWanted;
    private static volatile boolean sRun;
    private static volatile float sBias = 0.25f;
    private static volatile boolean sFrostWant;
    private static volatile int sViewportW;
    private static volatile int sViewportH;
    private static Runnable sOnFrame;
    private static Runnable sOnLockscreenFrame;
    private static Runnable sOnDirectReady;
    private static Runnable sOnSourceChanged;
    private static Runnable sOnLockscreenSourceChanged;
    private static volatile Surface sDirectSurface;
    private static volatile int sDirectW;
    private static volatile int sDirectH;
    private static volatile boolean sDirectMode;
    private static volatile boolean sDirectHasFrame;

    private static HandlerThread sThread;
    private static Handler sGl;
    private static ImageReader sReader;
    private static Image sShown, sBefore;
    private static Bitmap sFrame;
    private static BroadcastReceiver sScreen;
    private static volatile int sSession;
    private static int sParkGen;

    // ---------------------------------------------------------------- GL-thread state

    private static volatile MediaPlayer sPlayer;
    private static boolean sPrepared;
    private static volatile String sPlayerState = "none";
    private static ImageReader sGlReader;
    private static EGLDisplay sDisplay;
    private static EGLConfig sEglConfig;
    private static EGLContext sContext;
    private static EGLSurface sSurface;
    private static Surface sBoundSurface;
    private static SurfaceTexture sTexture;
    private static int sOes;
    private static int sProgMirror, sProgBlur, sProgCompose;
    private static int sMirrorVideoLoc, sMirrorStLoc, sMirrorSizeLoc, sMirrorFullLoc, sMirrorBandLoc;
    private static int sBlurTexLoc, sBlurSizeLoc, sBlurDirLoc;
    private static int sCompBackLoc, sCompVideoLoc, sCompStLoc, sCompFullLoc, sCompBandLoc, sCompFeatherLoc, sCompFrostLoc;
    private static int sSmallW, sSmallH;
    private static final int[] sSmallTex = new int[2];
    private static final int[] sSmallFbo = new int[2];
    private static int sOutW, sOutH;
    private static int sVideoW, sVideoH;
    private static boolean sHasFrame;
    private static float sFrost;
    private static long sFrostAt;
    private static boolean sHasLayout;
    private static long sLayoutAnimAt;
    private static float sCurLeft, sCurTop, sCurW, sCurH, sCurFx, sCurFy;
    private static float sFromLeft, sFromTop, sFromW, sFromH, sFromFx, sFromFy;
    private static float sToLeft, sToTop, sToW, sToH, sToFx, sToFy;
    private static FloatBuffer sQuad;
    private static final float[] sStMatrix = new float[16];
    private static boolean sAnimTickScheduled;
    private static final Runnable GL_ANIM_TICK = () -> {
        sAnimTickScheduled = false;
        glRender(false);
    };

    // ---------------------------------------------------------------- stats

    private static volatile int sRendered, sDelivered;
    private static volatile long sGlNs, sGlMaxNs;
    private static long sSince;

    // ================================================================ pure testable helpers

    /** Computes an even output size matching {@code (viewW, viewH)} aspect ratio within {@code maxLongSide}. */
    public static int[] computeOutputSize(int viewW, int viewH, int maxLongSide) {
        int vw = Math.max(2, viewW);
        int vh = Math.max(2, viewH);
        int cap = Math.max(64, maxLongSide);
        int longSide = Math.max(vw, vh);
        float scale = longSide > cap ? (cap / (float) longSide) : 1f;
        int ow = Math.max(2, (Math.round(vw * scale) / 2) * 2);
        int oh = Math.max(2, (Math.round(vh * scale) / 2) * 2);
        return new int[]{ow, oh};
    }

    /** Whether LockShade/compat UI currently wants full-screen motion playback. */
    public static boolean shouldPlayFullMotion(
            boolean compatActive,
            boolean coverMode,
            boolean motionEnabled,
            boolean isFullStyle,
            boolean screenOn,
            float hostAlpha
    ) {
        return compatActive
                && coverMode
                && motionEnabled
                && isFullStyle
                && screenOn
                && hostAlpha > 0.05f;
    }

    /** Computes the small offscreen blur-target size (48w portrait, 224h landscape — matching CoverCompose & WallpaperVideo). */
    public static int[] computeSmallBlurSize(int outW, int outH) {
        int w = Math.max(2, outW);
        int h = Math.max(2, outH);
        if (w <= h) {
            return new int[]{48, Math.max(1, Math.round(48f * h / (float) w))};
        }
        return new int[]{Math.max(1, Math.round(224f * w / (float) h)), 224};
    }

    /** Advances a linear 0..1 transition toward {@code target} over {@code durationMs}. */
    public static float stepLinear(float current, float target, float dtMs, float durationMs) {
        if (current == target || durationMs <= 0f) return target;
        float step = Math.max(0f, dtMs) / durationMs;
        return target > current
                ? Math.min(target, current + step)
                : Math.max(target, current - step);
    }

    // ================================================================ control (main thread)

    public static void setOnFrameListener(Runnable listener) {
        sOnFrame = listener;
    }

    public static void setLockscreenFrameListener(Runnable listener) {
        sOnLockscreenFrame = listener;
    }

    public static void setOnDirectReadyListener(Runnable listener) {
        sOnDirectReady = listener;
    }

    public static void setOnSourceChangedListener(Runnable listener) {
        sOnSourceChanged = listener;
    }

    public static void setLockscreenSourceListener(Runnable listener) {
        sOnLockscreenSourceChanged = listener;
    }

    private static void notifySourceChanged() {
        Runnable cb = sOnSourceChanged;
        if (cb != null) cb.run();
        Runnable ls = sOnLockscreenSourceChanged;
        if (ls != null) ls.run();
    }

    public static boolean isDirectMode() {
        return sDirectMode;
    }

    public static boolean hasDirectFrame() {
        return sDirectMode && sDirectHasFrame;
    }

    /**
     * Binds or unbinds an external {@link Surface} (from a {@code SurfaceView}) so the GL thread
     * swaps directly to SurfaceFlinger without waking SystemUI's main thread or RenderThread.
     */
    public static void setOutputSurface(Surface surface, int w, int h) {
        Surface valid = (surface != null && surface.isValid()) ? surface : null;
        sDirectSurface = valid;
        if (valid != null && w > 0 && h > 0) {
            sDirectW = w;
            sDirectH = h;
        } else if (valid == null) {
            sDirectW = 0;
            sDirectH = 0;
            sDirectHasFrame = false;
        }
        Handler gl = sGl;
        final int session = sSession;
        if (gl == null || sLoadedPath == null) {
            if (valid == null) sDirectMode = false;
            return;
        }
        if (valid == null) {
            CountDownLatch latch = new CountDownLatch(1);
            gl.post(() -> glUpdateOutputSurface(null, 0, 0, session, latch));
            try {
                latch.await(250L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        } else {
            gl.post(() -> glUpdateOutputSurface(valid, w, h, session, null));
        }
    }

    public static boolean hasSource() {
        return sSourcePath != null;
    }

    public static boolean loaded() {
        return sLoadedPath != null;
    }

    /** Newest composed HardwareBuffer bitmap, or null before the first frame. Main thread only. */
    public static Bitmap frame() {
        return sFrame;
    }

    /**
     * Called by {@link MotionCover} when the current full-screen track's shared motion video
     * becomes ready (non-null path) or is cleared (null path). Main thread.
     */
    public static void setSource(Context ctx, String path, float bias) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            sAppCtx = app != null ? app : ctx;
        }
        sBias = bias;
        if (path == null || path.isEmpty()) {
            sSourcePath = null;
            sParkGen++;
            unload("source cleared");
            notifySourceChanged();
            return;
        }
        boolean changed = !Objects.equals(sSourcePath, path);
        sSourcePath = path;
        if (changed && sLoadedPath != null && !Objects.equals(sLoadedPath, path)) {
            unload("track changed");
        }
        notifySourceChanged();
        if (sWanted) {
            sParkGen++;
            if (sLoadedPath == null) {
                load(sAppCtx, path);
            } else {
                apply();
                postRecompose();
            }
        }
    }

    public static void setBias(float bias) {
        if (sBias == bias) return;
        sBias = bias;
        postRecompose();
    }

    public static void setFrost(boolean frosted) {
        if (sFrostWant == frosted) return;
        sFrostWant = frosted;
        postRecompose();
    }

    public static void setViewport(int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (w == sViewportW && h == sViewportH) return;
        sViewportW = w;
        sViewportH = h;
        final int session = sSession;
        Handler gl = sGl;
        if (gl != null && sLoadedPath != null) {
            gl.post(() -> glResizeIfNeeded(w, h, session));
        }
    }

    /**
     * Tells the player whether LockShade/compat currently wants motion playback.
     * Loads on demand when turning on; pauses immediately and parks for {@link #PARK_MS} when off.
     */
    public static void want(boolean on) {
        sShadeWanted = on;
        syncWanted();
    }

    /**
     * Tells the player whether the real lockscreen (under HyperPoster super wallpaper compat)
     * currently wants full-screen motion playback. Shares the decoder cleanly with {@link #want}.
     */
    public static void wantLockscreen(boolean on) {
        sLockscreenWanted = on;
        syncWanted();
    }

    private static void syncWanted() {
        boolean on = sShadeWanted || sLockscreenWanted;
        if (sWanted == on) {
            if (on && sSourcePath != null && sLoadedPath == null && sAppCtx != null) {
                sParkGen++;
                load(sAppCtx, sSourcePath);
            }
            return;
        }
        sWanted = on;
        sParkGen++;
        if (on) {
            if (sSourcePath != null && sLoadedPath == null && sAppCtx != null) {
                load(sAppCtx, sSourcePath);
            }
            apply();
        } else {
            apply();
            if (sLoadedPath != null) {
                final int park = sParkGen;
                Gen.postDelayed(() -> {
                    if (park == sParkGen && !sWanted) {
                        unload("parked " + (PARK_MS / 1000L) + "s");
                    }
                }, PARK_MS);
            }
        }
    }

    public static void unload(String why) {
        if (sLoadedPath == null) return;
        sSession++;
        sLoadedPath = null;
        final Handler gl = sGl;
        final HandlerThread th = sThread;
        sGl = null;
        sThread = null;
        final Image a = sShown;
        final Image b = sBefore;
        sShown = null;
        sBefore = null;
        sFrame = null;
        sReader = null;
        sDirectMode = false;
        sDirectHasFrame = false;
        Xp.log(TAG + "unloaded (" + why + ") " + stats());
        if (gl != null) {
            gl.removeCallbacks(GL_ANIM_TICK);
            gl.post(() -> {
                sAnimTickScheduled = false;
                glReleasePlayer();
                glRelease();
                final ImageReader reader = sGlReader;
                sGlReader = null;
                Main.main().postDelayed(() -> {
                    closeQuietly(a);
                    closeQuietly(b);
                    closeQuietly(reader);
                }, 100L);
            });
            gl.post(th::quitSafely);
        }
        notifyFrame();
    }

    public static void retire() {
        sParkGen++;
        sShadeWanted = false;
        sLockscreenWanted = false;
        sWanted = false;
        sRun = false;
        sSourcePath = null;
        unload("hot reload");
        sScreen = null;
        sOnFrame = null;
        sOnLockscreenFrame = null;
        sOnDirectReady = null;
        sOnSourceChanged = null;
        sOnLockscreenSourceChanged = null;
        sDirectSurface = null;
        sDirectW = 0;
        sDirectH = 0;
        sDirectMode = false;
        sDirectHasFrame = false;
        sAppCtx = null;
        sViewportW = 0;
        sViewportH = 0;
    }

    private static void load(Context ctx, String path) {
        if (ctx == null || path == null) return;
        unload("reload");
        sLoadedPath = path;
        final int session = ++sSession;
        resetStats();
        int vw = sViewportW > 0 ? sViewportW : Main.sScreenW;
        int vh = sViewportH > 0 ? sViewportH : Main.sScreenH;
        if (vw <= 0 || vh <= 0) {
            vw = 1080;
            vh = 2400;
        }
        final int initW = vw;
        final int initH = vh;
        sThread = Gen.handlerThread("mc-compat-video");
        sGl = new Handler(sThread.getLooper());
        sRun = sWanted && Main.screenOn();
        sGl.post(() -> glLoad(path, initW, initH, session));
        registerScreen(ctx);
    }

    private static void apply() {
        sRun = sWanted && Main.screenOn();
        Handler gl = sGl;
        if (gl != null) gl.post(CompatVideo::glApply);
    }

    private static void postRecompose() {
        Handler gl = sGl;
        if (gl != null && sLoadedPath != null) {
            gl.post(() -> glRender(false));
        }
    }

    private static void registerScreen(Context ctx) {
        if (sScreen != null || ctx == null) return;
        sScreen = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                apply();
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        Gen.receiver(ctx, sScreen, f);
    }

    private static void onImage(ImageReader r, int session) {
        if (session != sSession || r != sReader) return;
        Image img;
        try {
            img = r.acquireLatestImage();
        } catch (Throwable t) {
            return;
        }
        if (img == null) return;
        HardwareBuffer hb = img.getHardwareBuffer();
        Bitmap b = hb == null ? null : Bitmap.wrapHardwareBuffer(
                hb, ColorSpace.get(ColorSpace.Named.SRGB));
        if (hb != null) hb.close();
        if (b == null) {
            img.close();
            return;
        }
        closeQuietly(sBefore);
        sBefore = sShown;
        sShown = img;
        sFrame = b;
        sDelivered++;
        notifyFrame();
    }

    private static void notifyFrame() {
        Runnable cb = sOnFrame;
        if (cb != null) cb.run();
        Runnable ls = sOnLockscreenFrame;
        if (ls != null) ls.run();
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }

    // ================================================================ GL thread

    private static void glLoad(String path, int viewW, int viewH, int session) {
        if (session != sSession) return;
        int vw, vh;
        try {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(path);
                vw = Integer.parseInt(r.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                vh = Integer.parseInt(r.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            } finally {
                r.release();
            }
        } catch (Throwable t) {
            Xp.w(TAG + "cannot read " + path + ": " + t);
            Main.main().post(() -> {
                if (session == sSession) unload("unreadable");
            });
            return;
        }
        sVideoW = Math.max(1, vw);
        sVideoH = Math.max(1, vh);

        int[] out = computeOutputSize(
                sDirectW > 0 ? sDirectW : viewW,
                sDirectH > 0 ? sDirectH : viewH,
                MAX_LONG_SIDE);
        sOutW = out[0];
        sOutH = out[1];

        Surface direct = sDirectSurface;
        Surface targetSurface;
        if (direct != null && direct.isValid()) {
            sDirectMode = true;
            sDirectHasFrame = false;
            targetSurface = direct;
            Xp.log(TAG + "loaded (direct) " + path + " video=" + sVideoW + "x" + sVideoH
                    + " out=" + sOutW + "x" + sOutH);
        } else {
            sDirectMode = false;
            sDirectHasFrame = false;
            ImageReader reader = createReader(sOutW, sOutH, session);
            sGlReader = reader;
            Main.main().post(() -> {
                if (session == sSession) sReader = reader;
            });
            targetSurface = reader.getSurface();
            Xp.log(TAG + "loaded (reader) " + path + " video=" + sVideoW + "x" + sVideoH
                    + " out=" + sOutW + "x" + sOutH);
        }
        glSetUp(targetSurface, path, session);
    }

    private static ImageReader createReader(int w, int h, int session) {
        ImageReader reader = ImageReader.newInstance(
                w, h, PixelFormat.RGBA_8888, MAX_IMAGES,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);
        reader.setOnImageAvailableListener(r -> onImage(r, session), Main.main());
        return reader;
    }

    private static void glSetUp(Surface out, String path, int session) {
        try {
            sDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            EGL14.eglInitialize(sDisplay, ver, 0, ver, 1);
            int[] attrs = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_NONE
            };
            EGLConfig[] cfg = new EGLConfig[1];
            int[] n = new int[1];
            if (!EGL14.eglChooseConfig(sDisplay, attrs, 0, cfg, 0, 1, n, 0) || n[0] < 1) {
                throw new IllegalStateException("no EGL config");
            }
            sEglConfig = cfg[0];
            sContext = EGL14.eglCreateContext(sDisplay, sEglConfig, EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            sSurface = EGL14.eglCreateWindowSurface(sDisplay, sEglConfig, out,
                    new int[]{EGL14.EGL_NONE}, 0);
            if (sContext == EGL14.EGL_NO_CONTEXT || sSurface == EGL14.EGL_NO_SURFACE) {
                throw new IllegalStateException("EGL 0x" + Integer.toHexString(EGL14.eglGetError()));
            }
            sBoundSurface = sDirectMode ? out : null;
            EGL14.eglMakeCurrent(sDisplay, sSurface, sSurface, sContext);

            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0);
            sOes = id[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, sOes);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE);

            sProgMirror = program(VS, FS_MIRROR);
            sProgBlur = program(VS, FS_BLUR);
            sProgCompose = program(VS, FS_COMPOSE);
            cacheUniformLocations();
            sQuad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            sQuad.put(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f}).position(0);

            makeSmallTargets(sOutW, sOutH);
            sHasFrame = false;
            sHasLayout = false;
            sLayoutAnimAt = 0L;
            sFrost = sFrostWant ? 1f : 0f;
            sFrostAt = 0L;

            final SurfaceTexture st = new SurfaceTexture(sOes);
            sTexture = st;
            st.setOnFrameAvailableListener(s -> {
                if (s != sTexture) return;
                glRender(true);
            }, sGl);
            glPlayer(st, path, session);
        } catch (Throwable t) {
            Xp.w(TAG + "GL set-up failed: " + android.util.Log.getStackTraceString(t));
            glRelease();
            Main.main().post(() -> {
                if (session == sSession) unload("GL failure");
            });
        }
    }

    private static void glUpdateOutputSurface(
            Surface surface, int w, int h, int session, CountDownLatch done) {
        try {
            if (session != sSession || sDisplay == null || sDisplay == EGL14.EGL_NO_DISPLAY
                    || sContext == null || sContext == EGL14.EGL_NO_CONTEXT || sEglConfig == null) {
                return;
            }
            if (surface != null && surface.isValid() && surface == sBoundSurface
                    && sSurface != null && sSurface != EGL14.EGL_NO_SURFACE && sDirectMode) {
                if (w > 0 && h > 0) {
                    int[] out = computeOutputSize(w, h, MAX_LONG_SIDE);
                    if (out[0] != sOutW || out[1] != sOutH) {
                        sOutW = out[0];
                        sOutH = out[1];
                        makeSmallTargets(sOutW, sOutH);
                        sHasLayout = false;
                        sLayoutAnimAt = 0L;
                    }
                }
                if (sHasFrame) {
                    glRender(false);
                }
                return;
            }
            EGL14.eglMakeCurrent(sDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT);
            if (sSurface != null && sSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(sDisplay, sSurface);
                sSurface = EGL14.EGL_NO_SURFACE;
            }
            sBoundSurface = null;
            if (surface == null || !surface.isValid()) {
                sDirectMode = false;
                sDirectHasFrame = false;
                return;
            }
            EGLSurface next = EGL14.eglCreateWindowSurface(sDisplay, sEglConfig, surface,
                    new int[]{EGL14.EGL_NONE}, 0);
            if (next == null || next == EGL14.EGL_NO_SURFACE) {
                Xp.w(TAG + "direct surface failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
                sDirectMode = false;
                sDirectHasFrame = false;
                return;
            }
            sSurface = next;
            sBoundSurface = surface;
            EGL14.eglMakeCurrent(sDisplay, sSurface, sSurface, sContext);
            sDirectMode = true;
            sDirectHasFrame = false;
            if (sGlReader != null) {
                ImageReader oldReader = sGlReader;
                sGlReader = null;
                Main.main().post(() -> {
                    if (session == sSession) {
                        sReader = null;
                        sFrame = null;
                    }
                    Main.main().postDelayed(() -> closeQuietly(oldReader), 120L);
                });
            }
            if (w > 0 && h > 0) {
                int[] out = computeOutputSize(w, h, MAX_LONG_SIDE);
                if (out[0] != sOutW || out[1] != sOutH) {
                    sOutW = out[0];
                    sOutH = out[1];
                    makeSmallTargets(sOutW, sOutH);
                    sHasLayout = false;
                    sLayoutAnimAt = 0L;
                }
            }
            if (sHasFrame) {
                glRender(false);
            }
        } catch (Throwable t) {
            Xp.w(TAG + "updateOutputSurface: " + t);
        } finally {
            if (done != null) done.countDown();
        }
    }

    private static void glResizeIfNeeded(int viewW, int viewH, int session) {
        if (sDirectMode) return;
        if (session != sSession || sDisplay == null || sDisplay == EGL14.EGL_NO_DISPLAY
                || sContext == null || sContext == EGL14.EGL_NO_CONTEXT || sEglConfig == null) {
            return;
        }
        int[] out = computeOutputSize(viewW, viewH, MAX_LONG_SIDE);
        if (out[0] == sOutW && out[1] == sOutH) return;
        sOutW = out[0];
        sOutH = out[1];

        ImageReader oldReader = sGlReader;
        ImageReader newReader = createReader(sOutW, sOutH, session);
        sGlReader = newReader;
        Main.main().post(() -> {
            if (session == sSession) sReader = newReader;
        });

        EGL14.eglMakeCurrent(sDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT);
        if (sSurface != null && sSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(sDisplay, sSurface);
        }
        sSurface = EGL14.eglCreateWindowSurface(sDisplay, sEglConfig, newReader.getSurface(),
                new int[]{EGL14.EGL_NONE}, 0);
        if (sSurface == EGL14.EGL_NO_SURFACE) {
            Xp.w(TAG + "resize surface failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
            Main.main().post(() -> {
                if (session == sSession) unload("resize failure");
            });
            return;
        }
        EGL14.eglMakeCurrent(sDisplay, sSurface, sSurface, sContext);
        makeSmallTargets(sOutW, sOutH);
        sHasLayout = false;
        sLayoutAnimAt = 0L;

        Main.main().postDelayed(() -> closeQuietly(oldReader), 120L);
        if (sHasFrame) {
            glRender(false);
        }
    }

    private static void makeSmallTargets(int w, int h) {
        deleteSmallTargets();
        int[] small = computeSmallBlurSize(w, h);
        sSmallW = small[0];
        sSmallH = small[1];
        for (int i = 0; i < 2; i++) {
            sSmallTex[i] = texture2d(sSmallW, sSmallH);
            sSmallFbo[i] = fbo(sSmallTex[i]);
        }
    }

    private static void cacheUniformLocations() {
        sMirrorVideoLoc = loc(sProgMirror, "uVideo");
        sMirrorStLoc = loc(sProgMirror, "uSt");
        sMirrorSizeLoc = loc(sProgMirror, "uSize");
        sMirrorFullLoc = loc(sProgMirror, "uFull");
        sMirrorBandLoc = loc(sProgMirror, "uBand");
        sBlurTexLoc = loc(sProgBlur, "uTex");
        sBlurSizeLoc = loc(sProgBlur, "uSize");
        sBlurDirLoc = loc(sProgBlur, "uDir");
        sCompBackLoc = loc(sProgCompose, "uBack");
        sCompVideoLoc = loc(sProgCompose, "uVideo");
        sCompStLoc = loc(sProgCompose, "uSt");
        sCompFullLoc = loc(sProgCompose, "uFull");
        sCompBandLoc = loc(sProgCompose, "uBand");
        sCompFeatherLoc = loc(sProgCompose, "uFeather");
        sCompFrostLoc = loc(sProgCompose, "uFrost");
    }

    private static void deleteSmallTargets() {
        if (sSmallTex[0] != 0 || sSmallTex[1] != 0) {
            GLES20.glDeleteFramebuffers(2, sSmallFbo, 0);
            GLES20.glDeleteTextures(2, sSmallTex, 0);
        }
        sSmallTex[0] = sSmallTex[1] = 0;
        sSmallFbo[0] = sSmallFbo[1] = 0;
    }

    private static void glPlayer(SurfaceTexture st, String path, int session) {
        if (session != sSession) return;
        Surface surface = new Surface(st);
        try {
            final MediaPlayer p = new MediaPlayer();
            sPlayer = p;
            sPlayerState = "preparing";
            p.setDataSource(path);
            p.setSurface(surface);
            p.setLooping(true);
            p.setVolume(0f, 0f);
            p.setOnErrorListener((mp, what, extra) -> {
                Xp.w(TAG + "player error " + what + "/" + extra);
                Main.main().post(() -> {
                    if (session == sSession) unload("player error");
                });
                return true;
            });
            p.setOnPreparedListener(mp -> {
                if (sPlayer != mp) return;
                sPrepared = true;
                mp.seekTo(0);
                glApply();
            });
            p.prepareAsync();
        } catch (Throwable t) {
            Xp.w(TAG + "player: " + t);
            Main.main().post(() -> {
                if (session == sSession) unload("player failed");
            });
        } finally {
            surface.release();
        }
    }

    private static void glApply() {
        MediaPlayer p = sPlayer;
        if (p == null || !sPrepared) return;
        try {
            boolean run = sRun;
            if (run && !p.isPlaying()) p.start();
            else if (!run && p.isPlaying()) p.pause();
            sPlayerState = run ? "playing" : "paused";
        } catch (Throwable t) {
            Xp.w(TAG + "play/pause: " + t);
        }
    }

    private static void glReleasePlayer() {
        MediaPlayer p = sPlayer;
        sPlayer = null;
        sPrepared = false;
        sPlayerState = "none";
        if (p == null) return;
        try {
            p.release();
        } catch (Throwable ignored) {
        }
    }

    private static void glRender(boolean newVideoFrame) {
        if (sTexture == null) return;
        if (sSurface == null || sSurface == EGL14.EGL_NO_SURFACE) {
            if (newVideoFrame) {
                try {
                    sTexture.updateTexImage();
                    sTexture.getTransformMatrix(sStMatrix);
                    sHasFrame = true;
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        long t0 = System.nanoTime();
        try {
            if (newVideoFrame) {
                sTexture.updateTexImage();
                sTexture.getTransformMatrix(sStMatrix);
                sHasFrame = true;
            }
            if (!sHasFrame) return;

            long now = SystemClock.uptimeMillis();
            float frostTarget = sFrostWant ? 1f : 0f;
            float frostDt = sFrostAt == 0L ? 16f : Math.min(50f, Math.max(1f, now - sFrostAt));
            sFrost = stepLinear(sFrost, frostTarget, frostDt, FROST_FADE_MS);
            sFrostAt = now;

            boolean layoutMoving = stepLayout(now);

            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_CULL_FACE);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, sQuad);
            GLES20.glEnableVertexAttribArray(0);

            // Pass 1: Mirrored backdrop at small resolution (top-down row y=0 at top of picture).
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sSmallFbo[0]);
            GLES20.glViewport(0, 0, sSmallW, sSmallH);
            GLES20.glUseProgram(sProgMirror);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, sOes);
            GLES20.glUniform1i(sMirrorVideoLoc, 0);
            GLES20.glUniformMatrix4fv(sMirrorStLoc, 1, false, sStMatrix, 0);
            GLES20.glUniform2f(sMirrorSizeLoc, sSmallW, sSmallH);
            GLES20.glUniform2f(sMirrorFullLoc, sOutW, sOutH);
            GLES20.glUniform4f(sMirrorBandLoc, sCurLeft, sCurTop, sCurW, sCurH);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            // Pass 2: Separable box blur ping-pong (3 passes portrait, 2 passes landscape).
            GLES20.glUseProgram(sProgBlur);
            GLES20.glUniform1i(sBlurTexLoc, 0);
            GLES20.glUniform2f(sBlurSizeLoc, sSmallW, sSmallH);
            int blurSteps = sCurFx >= sCurFy ? 4 : 6;
            for (int pass = 0; pass < blurSteps; pass++) {
                int src = pass % 2;
                int dst = 1 - src;
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sSmallFbo[dst]);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sSmallTex[src]);
                if (pass % 2 == 0) GLES20.glUniform2f(sBlurDirLoc, 1f / sSmallW, 0f);
                else GLES20.glUniform2f(sBlurDirLoc, 0f, 1f / sSmallH);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            }

            // Pass 3: Compose into EGL window surface (direct SurfaceView or fallback ImageReader).
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, sOutW, sOutH);
            GLES20.glUseProgram(sProgCompose);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sSmallTex[0]);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, sOes);
            GLES20.glUniform1i(sCompBackLoc, 0);
            GLES20.glUniform1i(sCompVideoLoc, 1);
            GLES20.glUniformMatrix4fv(sCompStLoc, 1, false, sStMatrix, 0);
            GLES20.glUniform2f(sCompFullLoc, sOutW, sOutH);
            GLES20.glUniform4f(sCompBandLoc, sCurLeft, sCurTop, sCurW, sCurH);
            GLES20.glUniform2f(sCompFeatherLoc, sCurFx, sCurFy);
            GLES20.glUniform1f(sCompFrostLoc, sFrost);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            EGL14.eglSwapBuffers(sDisplay, sSurface);
            sRendered++;
            if (sDirectMode && !sDirectHasFrame) {
                sDirectHasFrame = true;
                sDelivered++;
                Runnable cb = sOnDirectReady;
                if (cb != null) Main.main().post(cb);
            }

            if ((sFrost != frostTarget || layoutMoving) && !sAnimTickScheduled && sGl != null) {
                sAnimTickScheduled = true;
                sGl.postDelayed(GL_ANIM_TICK, ANIM_TICK_MS);
            }
        } catch (Throwable t) {
            Xp.w(TAG + "frame: " + t);
        }
        long ns = System.nanoTime() - t0;
        sGlNs += ns;
        if (ns > sGlMaxNs) sGlMaxNs = ns;
    }

    private static boolean stepLayout(long now) {
        CoverCompose.BandLayout target = CoverCompose.bandLayout(
                Math.max(1, sVideoW), Math.max(1, sVideoH), sOutW, sOutH, sBias);
        if (!sHasLayout) {
            sCurLeft = sToLeft = target.left;
            sCurTop = sToTop = target.top;
            sCurW = sToW = target.width;
            sCurH = sToH = target.height;
            sCurFx = sToFx = target.featherX;
            sCurFy = sToFy = target.featherY;
            sHasLayout = true;
            sLayoutAnimAt = 0L;
            return false;
        }
        boolean changed = Math.abs(target.left - sToLeft) > 0.5f
                || Math.abs(target.top - sToTop) > 0.5f
                || Math.abs(target.width - sToW) > 0.5f
                || Math.abs(target.height - sToH) > 0.5f
                || Math.abs(target.featherX - sToFx) > 0.5f
                || Math.abs(target.featherY - sToFy) > 0.5f;
        if (changed) {
            sFromLeft = sCurLeft;
            sFromTop = sCurTop;
            sFromW = sCurW;
            sFromH = sCurH;
            sFromFx = sCurFx;
            sFromFy = sCurFy;
            sToLeft = target.left;
            sToTop = target.top;
            sToW = target.width;
            sToH = target.height;
            sToFx = target.featherX;
            sToFy = target.featherY;
            sLayoutAnimAt = now;
        }
        if (sLayoutAnimAt == 0L) return false;
        float t = Math.min(1f, Math.max(0f, (now - sLayoutAnimAt) / LAYOUT_ANIM_MS));
        float inv = 1f - t;
        float e = 1f - inv * inv * inv;
        sCurLeft = sFromLeft + (sToLeft - sFromLeft) * e;
        sCurTop = sFromTop + (sToTop - sFromTop) * e;
        sCurW = sFromW + (sToW - sFromW) * e;
        sCurH = sFromH + (sToH - sFromH) * e;
        sCurFx = sFromFx + (sToFx - sFromFx) * e;
        sCurFy = sFromFy + (sToFy - sFromFy) * e;
        if (t >= 1f) sLayoutAnimAt = 0L;
        return true;
    }

    private static void glRelease() {
        SurfaceTexture st = sTexture;
        sTexture = null;
        if (st != null) {
            st.setOnFrameAvailableListener(null);
            st.release();
        }
        if (sDisplay != null && sDisplay != EGL14.EGL_NO_DISPLAY) {
            if (sContext != null && sContext != EGL14.EGL_NO_CONTEXT
                    && sSurface != null && sSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(sDisplay, sSurface, sSurface, sContext);
                deleteSmallTargets();
                if (sOes != 0) GLES20.glDeleteTextures(1, new int[]{sOes}, 0);
                if (sProgMirror != 0) GLES20.glDeleteProgram(sProgMirror);
                if (sProgBlur != 0) GLES20.glDeleteProgram(sProgBlur);
                if (sProgCompose != 0) GLES20.glDeleteProgram(sProgCompose);
            }
            EGL14.eglMakeCurrent(sDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT);
            if (sSurface != null && sSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(sDisplay, sSurface);
            if (sContext != null && sContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(sDisplay, sContext);
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(sDisplay);
        }
        sDisplay = null;
        sEglConfig = null;
        sContext = null;
        sSurface = null;
        sBoundSurface = null;
        sOes = 0;
        sProgMirror = sProgBlur = sProgCompose = 0;
        sHasFrame = false;
        sHasLayout = false;
        sLayoutAnimAt = 0L;
    }

    // ================================================================ GL helpers

    private static int texture2d(int w, int h) {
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

    private static int fbo(int tex) {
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
            throw new IllegalStateException("framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
        return id[0];
    }

    private static int program(String vs, String fs) {
        int v = shader(GLES20.GL_VERTEX_SHADER, vs);
        int f = shader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glBindAttribLocation(p, 0, "aPos");
        GLES20.glLinkProgram(p);
        GLES20.glDeleteShader(v);
        GLES20.glDeleteShader(f);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(p);
            GLES20.glDeleteProgram(p);
            throw new IllegalStateException("link: " + log);
        }
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(s);
            GLES20.glDeleteShader(s);
            throw new IllegalStateException("compile: " + log);
        }
        return s;
    }

    private static int loc(int prog, String name) {
        return GLES20.glGetUniformLocation(prog, name);
    }

    // ================================================================ shaders

    private static final String VS = ""
            + "attribute vec2 aPos;\n"
            + "void main() { gl_Position = vec4(aPos, 0.0, 1.0); }\n";

    private static final String VIDEO = ""
            + "uniform samplerExternalOES uVideo;\n"
            + "uniform mat4 uSt;\n"
            + "vec4 video(vec2 uv) {\n"
            + "  vec2 t = (uSt * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;\n"
            + "  return texture2D(uVideo, t);\n"
            + "}\n";

    private static final String FS_MIRROR = ""
            + "#extension GL_OES_EGL_image_external : require\n"
            + "precision highp float;\n"
            + VIDEO
            + "uniform vec2 uSize;\n"
            + "uniform vec2 uFull;\n"
            + "uniform vec4 uBand;\n"
            + "vec4 mirrored(vec2 full) {\n"
            + "  float u = mod((full.x - uBand.x) / uBand.z, 2.0);\n"
            + "  if (u > 1.0) u = 2.0 - u;\n"
            + "  float v = mod((full.y - uBand.y) / uBand.w, 2.0);\n"
            + "  if (v > 1.0) v = 2.0 - v;\n"
            + "  return video(vec2(clamp(u, 0.0, 1.0), clamp(v, 0.0, 1.0)));\n"
            + "}\n"
            + "void main() {\n"
            + "  vec2 cell = uFull / uSize;\n"
            + "  vec2 base = floor(gl_FragCoord.xy) * cell;\n"
            + "  vec4 sum = vec4(0.0);\n"
            + "  for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++)\n"
            + "    sum += mirrored(base + (vec2(float(x), float(y)) + 0.5) * cell * 0.25);\n"
            + "  gl_FragColor = sum / 16.0;\n"
            + "}\n";

    private static final String FS_BLUR = ""
            + "precision mediump float;\n"
            + "uniform sampler2D uTex;\n"
            + "uniform vec2 uSize;\n"
            + "uniform vec2 uDir;\n"
            + "void main() {\n"
            + "  vec2 uv = gl_FragCoord.xy / uSize;\n"
            + "  vec4 sum = vec4(0.0);\n"
            + "  for (int i = -4; i <= 4; i++) sum += texture2D(uTex, uv + uDir * float(i));\n"
            + "  gl_FragColor = sum / 9.0;\n"
            + "}\n";

    /**
     * Renders directly into the EGL window surface (ImageReader HardwareBuffer) where
     * {@code gl_FragCoord.y = uFull.y} is the top of the resulting Android Bitmap.
     * Flips Y into top-down pixel coordinates {@code p} so {@code uBack}, {@code uBand},
     * and {@code video(uv)} align identically with {@link CoverCompose#composeWallpaper}.
     */
    private static final String FS_COMPOSE = ""
            + "#extension GL_OES_EGL_image_external : require\n"
            + "precision highp float;\n"
            + VIDEO
            + "uniform sampler2D uBack;\n"
            + "uniform float uFrost;\n"
            + "uniform vec2 uFull;\n"
            + "uniform vec4 uBand;\n"
            + "uniform vec2 uFeather;\n"
            + "void main() {\n"
            + "  vec2 p = vec2(gl_FragCoord.x, uFull.y - gl_FragCoord.y);\n"
            + "  vec3 c = texture2D(uBack, p / uFull).rgb * (1.0 - 20.0 / 255.0);\n"
            + "  float x = p.x - uBand.x;\n"
            + "  float y = p.y - uBand.y;\n"
            + "  if (x >= 0.0 && x <= uBand.z && y >= 0.0 && y <= uBand.w) {\n"
            + "    float ax = uFeather.x > 0.0\n"
            + "        ? clamp(min(x, uBand.z - x) / uFeather.x, 0.0, 1.0) : 1.0;\n"
            + "    float ay = uFeather.y > 0.0\n"
            + "        ? clamp(min(y, uBand.w - y) / uFeather.y, 0.0, 1.0) : 1.0;\n"
            + "    c = mix(c, video(vec2(x / uBand.z, y / uBand.w)).rgb, ax * ay);\n"
            + "  }\n"
            + "  if (uFrost > 0.0) {\n"
            + "    vec3 b = texture2D(uBack, p / uFull).rgb;\n"
            + "    float l = dot(b, vec3(0.213, 0.715, 0.072));\n"
            + "    vec3 f = clamp(mix(vec3(l), b, 1.3), 0.0, 1.0)\n"
            + "        * (1.0 - 20.0 / 255.0) * (1.0 - 97.0 / 255.0);\n"
            + "    c = mix(c, f, uFrost);\n"
            + "  }\n"
            + "  gl_FragColor = vec4(c, 1.0);\n"
            + "}\n";

    // ================================================================ stats

    private static void resetStats() {
        sRendered = sDelivered = 0;
        sGlNs = sGlMaxNs = 0L;
        sSince = SystemClock.uptimeMillis();
    }

    public static String stats() {
        long el = Math.max(1L, SystemClock.uptimeMillis() - sSince);
        int r = sRendered;
        return "src=" + (sSourcePath != null)
                + " loaded=" + (sLoadedPath != null)
                + " wanted=" + sWanted
                + " player=" + sPlayerState
                + " rendered=" + r
                + " delivered=" + sDelivered
                + " avgUs=" + (r == 0 ? 0 : Math.round(sGlNs / (double) r / 1000.0))
                + " out=" + sOutW + "x" + sOutH
                + " el=" + el + "ms";
    }
}
