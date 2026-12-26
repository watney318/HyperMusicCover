package com.os4.musiccover;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.ImageView;

import com.os4.musiccover.cover.CompatVideo;
import com.os4.musiccover.cover.CoverCardStyle;
import com.os4.musiccover.lyrics.LockLyrics;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Independent backdrop layer and transition controller for {@link HyperLightCompat}.
 *
 * <p>Mounts inside HyperLight's stationary {@code "HyperLightLockScreenBackdrop"} overlay window
 * (below {@code NotificationShadeWindowView}), directly above HyperLight's original wallpaper
 * {@link ImageView}, or falls back to a standalone stationary {@code TYPE_APPLICATION_OVERLAY}
 * window if HyperLight's backdrop window has not been created.
 *
 * <p>Because it sits below {@code NotificationShadeWindowView} and never inherits
 * {@code keyguardRootView} translations, SystemUI's {@code PassBlur}/{@code MiGlass} and
 * HyperLight's {@code LiquidGlass} sample the music cover natively (Bug 1), vertical pulls show
 * HyperLight's rounded-corner curtain cleanly (Bug 4), and horizontal Control Center switches
 * fade in place via host alpha (Bug 5). Entering, exiting, and swapping covers animate with a
 * cubic ease-out crossfade and midpoint Gaussian blur synced to {@link Main#fadeMsFor(float)}
 * (Bug 2).
 */
final class HyperLightBackdrop {

    private HyperLightBackdrop() {}

    private static final String TAG = "[MCHLBackdrop] ";
    private static final String HL_BACKDROP_TITLE = "HyperLightLockScreenBackdrop";
    private static final String FALLBACK_WINDOW_TITLE = "MusicCoverHyperLightBackdrop";

    static final float ENTER_EXIT_BLUR_DP = 10f;
    static final float TRACK_SWAP_BLUR_DP = 6f;
    private static final float EPS = 0.002f;
    private static final float HOST_VISIBLE_THRESHOLD = 0.05f;

    private enum Mode { IDLE, ENTER, EXIT, SWAP }

    private static final class HostMatch {
        final ViewGroup container;
        final ImageView origIv;

        HostMatch(ViewGroup container, ImageView origIv) {
            this.container = container;
            this.origIv = origIv;
        }
    }

    private static volatile CompatCoverView sView;
    private static volatile SurfaceView sVideoSurfaceView;
    private static SurfaceHolder.Callback sVideoSurfaceCb;
    private static WeakReference<ViewGroup> sHostContainer;
    private static WeakReference<ImageView> sOrigIv;
    private static WeakReference<View> sBlurredOrigIv;
    private static WindowManager sFallbackWm;
    private static boolean sUsingFallbackWindow;
    private static boolean sFallbackFailed;

    private static Mode sMode = Mode.IDLE;
    private static float sCoverAlpha;
    private static float sAnimFromAlpha;
    private static float sAnimToAlpha;
    private static long sAnimStartMs;
    private static long sAnimDurationMs;
    private static float sAnimMaxBlurDp;
    private static boolean sBlurOrigDuringAnim;
    private static float sAppliedBlurPx = -1f;
    private static boolean sAnimScheduled;

    private static int sShownArtPrint;
    private static boolean sShownFrosted;

    private static final float VIDEO_FADE_MS = 280f;
    private static float sVideoAlpha;
    private static long sVideoFadeAt;
    private static boolean sVideoFadeScheduled;

    private static Method sWmgGetInstance;
    private static Field sWmgViewsField;
    private static boolean sWmgResolved;

    private static final Choreographer.FrameCallback ANIM_FRAME = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            sAnimScheduled = false;
            stepAnim();
        }
    };

    private static final Choreographer.FrameCallback VIDEO_FADE_FRAME = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            sVideoFadeScheduled = false;
            stepVideoFade();
        }
    };

    // ------------------------------------------------------------------ pure testable math

    static float clamp01(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    static float easeOutCubic(float t) {
        float c = clamp01(t);
        float inv = 1f - c;
        return 1f - inv * inv * inv;
    }

    static float midpointBlurRadiusPx(float t, float maxDp, float density) {
        if (maxDp <= 0f || density <= 0f || t <= 0f || t >= 1f) return 0f;
        float r = (float) (maxDp * density * Math.sin(Math.PI * t));
        return r < 0.5f ? 0f : r;
    }

    static float blurDpFor(boolean blurEnabled, boolean isTrackSwap) {
        if (!blurEnabled) return 0f;
        return isTrackSwap ? TRACK_SWAP_BLUR_DP : ENTER_EXIT_BLUR_DP;
    }

    static float combinedAlpha(float hostAlpha, float coverAlpha) {
        return clamp01(hostAlpha) * clamp01(coverAlpha);
    }

    static float fallbackHostAlpha(float translationY, int rootHeight, float rootAlpha) {
        return HyperLightCompat.pullFadeAlpha(translationY, rootHeight) * clamp01(rootAlpha);
    }

    /**
     * Pure policy check: hide the underlying wallpaper ImageView in built-in LockShade once
     * CompatCoverView is completely opaque and stationary, eliminating a full-screen overdraw pass.
     */
    static boolean shouldHideOrigWallpaperUnderCover(
            boolean builtInActive,
            boolean coverVisible,
            float finalAlpha,
            boolean isAnimating,
            boolean hasCoverBitmap) {
        return builtInActive
                && coverVisible
                && finalAlpha >= 0.999f
                && !isAnimating
                && hasCoverBitmap;
    }

    /** Pure policy check: skip drawing static fallback cover beneath a fully opaque live video frame. */
    static boolean shouldSkipStaticUnderVideo(boolean hasVideoFrame, float videoAlpha, boolean isSwapMode) {
        return hasVideoFrame && videoAlpha >= 0.999f && !isSwapMode;
    }

    /**
     * Pure policy check: whether the independent {@code SurfaceView} direct video path is allowed
     * to be visible. Deferred until {@code OPEN} (full-screen settled) across both Soft Glass and
     * Classic Blur styles so adding/showing an opaque Z-order-on-top {@code SurfaceView} never
     * triggers mid-pull {@code relayoutWindow()} or backdrop layout churn.
     */
    static boolean canShowDirectVideoSurface(
            boolean builtInActive,
            boolean usingFallbackWindow,
            boolean classicBlurStyle,
            boolean settledOpen) {
        if (!builtInActive || usingFallbackWindow) return false;
        return settledOpen;
    }

    private static boolean isDirectVideoSurfaceAllowed() {
        return canShowDirectVideoSurface(
                HyperLightCompat.isBuiltInActive(),
                sUsingFallbackWindow,
                com.os4.musiccover.shade.LockShadeController.config().usesClassicBlurStyle(),
                com.os4.musiccover.shade.LockShadeController.isSettledOpen());
    }

    // ------------------------------------------------------------------ public / package API

    static void show(Bitmap target, int artPrint, boolean frosted, boolean animate) {
        if (target == null || target.isRecycled()) return;
        if (!ensureMounted()) return;
        CompatCoverView v = sView;
        if (v == null) return;

        boolean shouldAnimate = animate && Settings.FADE_WALLPAPER.on() && Main.screenOn();
        long dur = transitionDurationMs();
        float hostA = readHostAlpha();

        boolean wasHidden = v.getVisibility() != View.VISIBLE
                || sCoverAlpha <= EPS
                || v.currBitmap == null
                || sMode == Mode.EXIT;

        if (wasHidden) {
            if (shouldAnimate && hostA > HOST_VISIBLE_THRESHOLD) {
                stopAnim();
                clearBlur();
                v.prevBitmap = null;
                v.currBitmap = target;
                v.swapAlpha = 1f;
                sAnimFromAlpha = sCoverAlpha;
                sAnimToAlpha = 1f;
                float blurDp = blurDpFor(Settings.WALLPAPER_TRANSITION_BLUR.on(), false);
                sAnimMaxBlurDp = blurDp;
                sBlurOrigDuringAnim = blurDp > 0f;
                sMode = Mode.ENTER;
                startAnim(dur);
            } else {
                snapTo(target);
            }
        } else if (v.currBitmap != target) {
            if (sMode == Mode.ENTER) {
                v.currBitmap = target;
                v.invalidate();
            } else {
                boolean isBlurToggle = artPrint != 0 && artPrint == sShownArtPrint && frosted != sShownFrosted;
                if (isBlurToggle && (CompatVideo.hasDirectFrame() || CompatVideo.frame() != null) && sVideoAlpha > 0.5f) {
                    // Live motion cover frosts itself smoothly in GL; update the fallback still
                    // without interrupting playback with a static crossfade.
                    v.prevBitmap = null;
                    v.currBitmap = target;
                    v.swapAlpha = 1f;
                    CompatVideo.setFrost(frosted);
                    applyVisuals();
                    v.invalidate();
                } else if (shouldAnimate && hostA > HOST_VISIBLE_THRESHOLD) {
                    stopAnim();
                    clearBlur();
                    if (!isBlurToggle) {
                        stopVideoFade();
                        sVideoAlpha = 0f;
                    }
                    Bitmap previous = v.currBitmap;
                    v.prevBitmap = (previous != null && !previous.isRecycled()) ? previous : null;
                    v.currBitmap = target;
                    v.swapAlpha = v.prevBitmap == null ? 1f : 0f;
                    sCoverAlpha = 1f;
                    sAnimMaxBlurDp = isBlurToggle
                            ? 0f : blurDpFor(Settings.WALLPAPER_TRANSITION_BLUR.on(), true);
                    sBlurOrigDuringAnim = false;
                    sMode = Mode.SWAP;
                    startAnim(dur);
                } else {
                    snapTo(target);
                }
            }
        } else {
            applyVisuals();
        }

        sShownArtPrint = artPrint;
        sShownFrosted = frosted;
        syncVideoState();
    }

    static void hide(boolean animate) {
        CompatVideo.want(false);
        CompatCoverView v = sView;
        if (v == null) {
            clearOrigBlur();
            stopVideoFade();
            sVideoAlpha = 0f;
            sCoverAlpha = 0f;
            sMode = Mode.IDLE;
            return;
        }
        if (sCoverAlpha <= EPS && sMode == Mode.IDLE && v.getVisibility() != View.VISIBLE) {
            clearBlur();
            return;
        }

        boolean shouldAnimate = animate
                && Settings.FADE_WALLPAPER.on()
                && Main.screenOn()
                && readHostAlpha() > HOST_VISIBLE_THRESHOLD
                && HyperLightCompat.active();

        if (shouldAnimate) {
            if (sMode == Mode.EXIT) return;
            stopAnim();
            clearBlur();
            // If we were crossfading between two bitmaps, commit to currBitmap cleanly before exit.
            v.prevBitmap = null;
            v.swapAlpha = 1f;
            if (v.currBitmap == null || v.currBitmap.isRecycled()) {
                snapHidden();
                return;
            }
            sAnimFromAlpha = sCoverAlpha > EPS ? sCoverAlpha : 1f;
            sAnimToAlpha = 0f;
            float blurDp = blurDpFor(Settings.WALLPAPER_TRANSITION_BLUR.on(), false);
            sAnimMaxBlurDp = blurDp;
            sBlurOrigDuringAnim = blurDp > 0f;
            sMode = Mode.EXIT;
            startAnim(transitionDurationMs());
            return;
        }

        snapHidden();
    }

    static boolean isUsingFallbackWindow() {
        return sUsingFallbackWindow;
    }

    static void syncHostAlpha() {
        CompatCoverView v = sView;
        if (v == null || (sMode == Mode.IDLE && sCoverAlpha <= EPS && v.getVisibility() != View.VISIBLE)) {
            return;
        }
        if (sUsingFallbackWindow) {
            HostMatch hl = findHyperLightHost();
            if (hl != null) {
                migrateFallbackToHost(hl);
                v = sView;
                if (v == null) return;
            }
        }
        applyVisuals();
        syncVideoState();
    }

    static boolean holdsBitmap(Bitmap b) {
        if (b == null) return false;
        CompatCoverView v = sView;
        return v != null && (v.currBitmap == b || v.prevBitmap == b);
    }

    static void detach() {
        stopAnim();
        stopVideoFade();
        detachVideoSurfaceView();
        CompatVideo.want(false);
        sVideoAlpha = 0f;
        clearBlur();
        CompatCoverView v = sView;
        sView = null;
        sMode = Mode.IDLE;
        sCoverAlpha = 0f;
        sShownArtPrint = 0;
        sShownFrosted = false;
        if (v != null) {
            v.prevBitmap = null;
            v.currBitmap = null;
            v.swapAlpha = 1f;
            if (sUsingFallbackWindow && sFallbackWm != null) {
                try {
                    sFallbackWm.removeViewImmediate(v);
                } catch (Throwable ignored) {
                }
            } else {
                ViewParent p = v.getParent();
                if (p instanceof ViewGroup) {
                    try {
                        ((ViewGroup) p).removeView(v);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        sFallbackWm = null;
        sUsingFallbackWindow = false;
        restoreOrigWallpaperVisibility();
        sHostContainer = null;
        sOrigIv = null;
    }

    static void retire() {
        CompatVideo.setOnFrameListener(null);
        CompatVideo.setOnDirectReadyListener(null);
        CompatVideo.setOnSourceChangedListener(null);
        detach();
        sFallbackFailed = false;
    }

    static String describe() {
        CompatCoverView v = sView;
        String host = v == null ? "none" : sUsingFallbackWindow ? "fallback" : "hl";
        String vis = v == null ? "none" : Main.visName(v.getVisibility());
        return "host=" + host
                + " mode=" + sMode.name().toLowerCase()
                + " covA=" + Main.r2(sCoverAlpha)
                + " vidA=" + Main.r2(sVideoAlpha)
                + " hostA=" + Main.r2(readHostAlpha())
                + " vis=" + vis
                + " video={" + CompatVideo.stats() + "}";
    }

    // ------------------------------------------------------------------ animation engine

    private static long transitionDurationMs() {
        return Math.max(120L, Main.fadeMsFor(Settings.SPRING.get()));
    }

    private static void snapTo(Bitmap target) {
        stopAnim();
        clearBlur();
        CompatCoverView v = sView;
        if (v == null) return;
        v.prevBitmap = null;
        v.currBitmap = target;
        v.swapAlpha = 1f;
        sCoverAlpha = 1f;
        sMode = Mode.IDLE;
        applyVisuals();
        v.invalidate();
        triggerGlassRefresh();
    }

    private static void snapHidden() {
        stopAnim();
        stopVideoFade();
        hideVideoSurfaceView();
        CompatVideo.want(false);
        sVideoAlpha = 0f;
        clearBlur();
        CompatCoverView v = sView;
        sMode = Mode.IDLE;
        sCoverAlpha = 0f;
        if (v != null) {
            v.prevBitmap = null;
            v.currBitmap = null;
            v.swapAlpha = 1f;
            v.setAlpha(0f);
            if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
        }
        restoreOrigWallpaperVisibility();
    }

    private static void startAnim(long durationMs) {
        sAnimStartMs = SystemClock.uptimeMillis();
        sAnimDurationMs = Math.max(1L, durationMs);
        stepAnim();
    }

    private static void stopAnim() {
        if (sAnimScheduled) {
            Gen.unframe(ANIM_FRAME);
            sAnimScheduled = false;
        }
    }

    private static void stepAnim() {
        CompatCoverView v = sView;
        if (v == null || sMode == Mode.IDLE) {
            clearBlur();
            sMode = Mode.IDLE;
            return;
        }
        long elapsed = Math.max(0L, SystemClock.uptimeMillis() - sAnimStartMs);
        float t = clamp01(elapsed / (float) sAnimDurationMs);
        float e = easeOutCubic(t);
        float density = v.getResources().getDisplayMetrics().density;
        float blurPx = midpointBlurRadiusPx(t, sAnimMaxBlurDp, density);

        applyBlur(v, blurPx, sBlurOrigDuringAnim);

        if (sMode == Mode.SWAP) {
            v.swapAlpha = e;
            sCoverAlpha = 1f;
        } else {
            sCoverAlpha = sAnimFromAlpha + (sAnimToAlpha - sAnimFromAlpha) * e;
        }

        if (sMode == Mode.EXIT && t >= 1f) {
            snapHidden();
            triggerGlassRefresh();
            return;
        }

        applyVisuals();
        v.invalidate();
        triggerGlassRefresh();

        if (t >= 1f) {
            clearBlur();
            Mode finished = sMode;
            sMode = Mode.IDLE;
            if (finished == Mode.SWAP) {
                v.prevBitmap = null;
                v.swapAlpha = 1f;
                applyVisuals();
                v.invalidate();
            } else if (finished == Mode.ENTER) {
                sCoverAlpha = 1f;
                applyVisuals();
            }
            syncVideoState();
            triggerGlassRefresh();
            return;
        }

        if (!sAnimScheduled) {
            sAnimScheduled = true;
            Gen.frame(ANIM_FRAME);
        }
    }

    private static void applyVisuals() {
        CompatCoverView v = sView;
        if (v == null) return;
        float hostA = readHostAlpha();
        float finalA = combinedAlpha(hostA, sCoverAlpha);
        boolean wantVisible = sCoverAlpha > EPS && v.currBitmap != null && !v.currBitmap.isRecycled();
        if (!wantVisible) {
            if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
            if (v.getAlpha() != 0f) v.setAlpha(0f);
            hideVideoSurfaceView();
            restoreOrigWallpaperVisibility();
            return;
        }
        int wantVis = (!sUsingFallbackWindow || finalA > EPS) ? View.VISIBLE : View.GONE;
        if (v.getVisibility() != wantVis) v.setVisibility(wantVis);
        if (Math.abs(v.getAlpha() - finalA) > 0.003f) {
            v.setAlpha(finalA);
        }
        syncVideoSurfaceAlpha(wantVis == View.VISIBLE, finalA);
        syncOrigWallpaperOcclusion(wantVis == View.VISIBLE, finalA, v.currBitmap != null && !v.currBitmap.isRecycled());
    }

    private static void syncVideoSurfaceAlpha(boolean coverVisible, float finalAlpha) {
        SurfaceView sv = sVideoSurfaceView;
        if (sv == null) return;
        if (!coverVisible || sMode == Mode.EXIT || sMode == Mode.SWAP || !isDirectVideoSurfaceAllowed()) {
            hideVideoSurfaceView();
            return;
        }
        float targetA = CompatVideo.hasDirectFrame() ? clamp01(finalAlpha * sVideoAlpha) : 0f;
        if (Math.abs(sv.getAlpha() - targetA) > 0.003f) {
            sv.setAlpha(targetA);
        }
    }

    private static void hideVideoSurfaceView() {
        SurfaceView sv = sVideoSurfaceView;
        if (sv == null) return;
        if (sv.getAlpha() != 0f) sv.setAlpha(0f);
        if (sv.getVisibility() != View.GONE) sv.setVisibility(View.GONE);
    }

    private static void detachVideoSurfaceView() {
        SurfaceView sv = sVideoSurfaceView;
        SurfaceHolder.Callback cb = sVideoSurfaceCb;
        sVideoSurfaceView = null;
        sVideoSurfaceCb = null;
        CompatVideo.setOutputSurface(null, 0, 0);
        if (sv != null) {
            if (cb != null) {
                try {
                    sv.getHolder().removeCallback(cb);
                } catch (Throwable ignored) {
                }
            }
            ViewParent p = sv.getParent();
            if (p instanceof ViewGroup) {
                try {
                    ((ViewGroup) p).removeView(sv);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void ensureVideoSurfaceMounted(ViewGroup container) {
        if (!HyperLightCompat.isBuiltInActive() || container == null) return;
        SurfaceView sv = sVideoSurfaceView;
        if (sv != null && sv.getParent() == container) return;
        detachVideoSurfaceView();
        sv = new SurfaceView(container.getContext());
        sv.setZOrderOnTop(true);
        sv.setClickable(false);
        sv.setFocusable(false);
        sv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sv.getHolder().setFormat(PixelFormat.OPAQUE);
        sv.setAlpha(0f);
        sv.setVisibility(View.GONE);
        final SurfaceView targetSv = sv;
        SurfaceHolder.Callback cb = new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                Rect frame = holder.getSurfaceFrame();
                int fw = frame != null ? frame.width() : 0;
                int fh = frame != null ? frame.height() : 0;
                applyDirectSurfaceSize(targetSv, holder, fw, fh);
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                applyDirectSurfaceSize(targetSv, holder, width, height);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                CompatVideo.setOutputSurface(null, 0, 0);
            }
        };
        sv.getHolder().addCallback(cb);
        sVideoSurfaceView = sv;
        sVideoSurfaceCb = cb;
        container.addView(sv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        Gen.ownView(container, sv);
    }

    private static void applyDirectSurfaceSize(SurfaceView sv, SurfaceHolder holder, int curW, int curH) {
        int vw = sv.getWidth() > 0 ? sv.getWidth() : (curW > 0 ? curW : Main.sScreenW);
        int vh = sv.getHeight() > 0 ? sv.getHeight() : (curH > 0 ? curH : Main.sScreenH);
        if (vw <= 0 || vh <= 0) return;
        int[] out = CompatVideo.computeOutputSize(vw, vh, CompatVideo.MAX_LONG_SIDE);
        if (curW != out[0] || curH != out[1]) {
            holder.setFixedSize(out[0], out[1]);
            return;
        }
        CompatVideo.setOutputSurface(holder.getSurface(), out[0], out[1]);
    }

    private static void syncOrigWallpaperOcclusion(boolean coverVisible, float finalAlpha, boolean hasBitmap) {
        ImageView orig = currentOrigIv();
        if (orig == null) return;
        boolean hideOrig = shouldHideOrigWallpaperUnderCover(
                HyperLightCompat.isBuiltInActive(),
                coverVisible,
                finalAlpha,
                sMode != Mode.IDLE,
                hasBitmap);
        int wantOrigVis = hideOrig ? View.INVISIBLE : View.VISIBLE;
        if (orig.getVisibility() != wantOrigVis) {
            orig.setVisibility(wantOrigVis);
        }
    }

    private static void restoreOrigWallpaperVisibility() {
        ImageView orig = sOrigIv == null ? null : sOrigIv.get();
        if (orig != null && orig.getVisibility() != View.VISIBLE) {
            orig.setVisibility(View.VISIBLE);
        }
    }

    private static void applyBlur(CompatCoverView v, float blurPx, boolean alsoOrig) {
        if (Math.abs(blurPx - sAppliedBlurPx) < 0.25f && (blurPx == 0f) == (sAppliedBlurPx == 0f)) {
            return;
        }
        sAppliedBlurPx = blurPx;
        RenderEffect effect = blurPx >= 0.5f
                ? RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
                : null;
        try {
            v.setRenderEffect(effect);
        } catch (Throwable ignored) {
        }
        if (alsoOrig) {
            ImageView orig = currentOrigIv();
            if (orig != null) {
                try {
                    orig.setRenderEffect(effect);
                    sBlurredOrigIv = effect != null ? new WeakReference<>(orig) : null;
                } catch (Throwable ignored) {
                }
            }
        } else {
            clearOrigBlur();
        }
    }

    private static void clearBlur() {
        sAppliedBlurPx = -1f;
        CompatCoverView v = sView;
        if (v != null) {
            try {
                v.setRenderEffect(null);
            } catch (Throwable ignored) {
            }
        }
        clearOrigBlur();
    }

    private static void clearOrigBlur() {
        WeakReference<View> ref = sBlurredOrigIv;
        sBlurredOrigIv = null;
        if (ref != null) {
            View orig = ref.get();
            if (orig != null) {
                try {
                    orig.setRenderEffect(null);
                } catch (Throwable ignored) {
                }
            }
        }
        ImageView curOrig = sOrigIv == null ? null : sOrigIv.get();
        if (curOrig != null) {
            try {
                curOrig.setRenderEffect(null);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void triggerGlassRefresh() {
        // Built-in LockShade owns its local backdrop window in SystemUI (no cross-process
        // wallpaper player rebuild), so a short 48ms resample pulse suffices without 1.4s redraw churn.
        if (HyperLightCompat.isBuiltInActive()) {
            Main.startBlurSync("hyperlight-cover", 48L);
        } else {
            Main.startBlurSync("hyperlight-cover");
        }
        View c = Main.sContainer;
        if (c != null) {
            View root = c.getRootView();
            if (root != null) root.invalidate();
        }
    }

    static void syncVideoState() {
        boolean isFull = Settings.COVER_STYLE.get().mode == CoverCardStyle.FULL;
        boolean deferUntilOpen = HyperLightCompat.isBuiltInActive()
                && !com.os4.musiccover.shade.LockShadeController.isSettledOpen();
        boolean want = sMode != Mode.EXIT
                && sMode != Mode.SWAP
                && !deferUntilOpen
                && CompatVideo.shouldPlayFullMotion(
                        HyperLightCompat.active(),
                        Main.sCoverMode,
                        Settings.MOTION_SHADE.on(),
                        isFull,
                        Main.screenOnCached(),
                        readHostAlpha());
        CompatVideo.setFrost(LockLyrics.blurWanted());
        CompatVideo.want(want);
        if (!CompatVideo.hasSource()
                && !CompatVideo.loaded()
                && !CompatVideo.hasDirectFrame()
                && CompatVideo.frame() == null
                && sVideoAlpha <= 0f) {
            hideVideoSurfaceView();
            return;
        }
        if (want && isDirectVideoSurfaceAllowed()) {
            ViewGroup host = sHostContainer != null ? sHostContainer.get() : null;
            if (sVideoSurfaceView == null && host != null) {
                ensureVideoSurfaceMounted(host);
            }
            SurfaceView sv = sVideoSurfaceView;
            if (sv != null) {
                if (sv.getVisibility() != View.VISIBLE) {
                    sv.setAlpha(CompatVideo.hasDirectFrame()
                            ? clamp01(combinedAlpha(readHostAlpha(), sCoverAlpha) * sVideoAlpha)
                            : 0f);
                    sv.setVisibility(View.VISIBLE);
                }
                if (CompatVideo.hasDirectFrame()) {
                    onDirectVideoReady();
                }
            }
        } else {
            hideVideoSurfaceView();
        }
        if (!want && !CompatVideo.hasDirectFrame() && CompatVideo.frame() == null) {
            stopVideoFade();
            sVideoAlpha = 0f;
        }
    }

    static void onDirectVideoReady() {
        SurfaceView sv = sVideoSurfaceView;
        if (sv == null || sv.getVisibility() != View.VISIBLE
                || !CompatVideo.hasDirectFrame() || !isDirectVideoSurfaceAllowed()) {
            return;
        }
        if (sMode != Mode.SWAP && sMode != Mode.EXIT) {
            if (sVideoAlpha < 1f) {
                if (!sVideoFadeScheduled) {
                    sVideoFadeAt = SystemClock.uptimeMillis();
                    sVideoFadeScheduled = true;
                    Gen.frame(VIDEO_FADE_FRAME);
                }
            } else {
                syncVideoSurfaceAlpha(true, combinedAlpha(readHostAlpha(), sCoverAlpha));
            }
        }
    }

    static void onVideoFrame() {
        if (CompatVideo.isDirectMode()) return;
        CompatCoverView v = sView;
        if (v == null) return;
        Bitmap frame = CompatVideo.frame();
        if (frame == null || frame.isRecycled()) {
            stopVideoFade();
            if (sVideoAlpha > 0f) {
                sVideoAlpha = 0f;
                v.invalidate();
            }
            return;
        }
        if (v.getVisibility() != View.VISIBLE) return;
        if (sMode != Mode.SWAP && sVideoAlpha < 1f) {
            if (!sVideoFadeScheduled) {
                sVideoFadeAt = SystemClock.uptimeMillis();
                sVideoFadeScheduled = true;
                Gen.frame(VIDEO_FADE_FRAME);
            }
        }
        v.invalidate();
    }

    private static void stepVideoFade() {
        boolean direct = CompatVideo.hasDirectFrame();
        CompatCoverView v = sView;
        SurfaceView sv = sVideoSurfaceView;
        Bitmap frame = direct ? null : CompatVideo.frame();
        if (sMode == Mode.SWAP || sMode == Mode.EXIT) {
            sVideoFadeAt = 0L;
            return;
        }
        if (direct) {
            if (sv == null || sv.getVisibility() != View.VISIBLE) {
                sVideoFadeAt = 0L;
                return;
            }
        } else if (v == null || v.getVisibility() != View.VISIBLE || frame == null || frame.isRecycled()) {
            sVideoFadeAt = 0L;
            return;
        }
        long now = SystemClock.uptimeMillis();
        float dt = sVideoFadeAt == 0L ? 16f : Math.min(50f, Math.max(1f, now - sVideoFadeAt));
        sVideoFadeAt = now;
        sVideoAlpha = CompatVideo.stepLinear(sVideoAlpha, 1f, dt, VIDEO_FADE_MS);
        if (direct) {
            syncVideoSurfaceAlpha(true, combinedAlpha(readHostAlpha(), sCoverAlpha));
        } else {
            v.invalidate();
        }
        if (sVideoAlpha < 1f && !sVideoFadeScheduled) {
            sVideoFadeScheduled = true;
            Gen.frame(VIDEO_FADE_FRAME);
        }
    }

    private static void stopVideoFade() {
        if (sVideoFadeScheduled) {
            Gen.unframe(VIDEO_FADE_FRAME);
            sVideoFadeScheduled = false;
        }
        sVideoFadeAt = 0L;
    }

    // ------------------------------------------------------------------ host mounting

    private static boolean ensureMounted() {
        HostMatch hl = findHyperLightHost();
        if (hl != null) {
            if (sUsingFallbackWindow && sView != null) {
                migrateFallbackToHost(hl);
                return sView != null;
            }
            mountIntoPrimaryHost(hl);
            return sView != null;
        }

        CompatCoverView existing = sView;
        if (sUsingFallbackWindow && existing != null && existing.isAttachedToWindow()) {
            return true;
        }
        return mountFallbackWindow();
    }

    private static void mountIntoPrimaryHost(HostMatch hl) {
        CompatCoverView v = sView;
        if (v == null || v.getContext() != hl.container.getContext()) {
            if (v != null && v.getParent() instanceof ViewGroup) {
                try {
                    ((ViewGroup) v.getParent()).removeView(v);
                } catch (Throwable ignored) {
                }
            }
            v = new CompatCoverView(hl.container.getContext());
            sView = v;
            CompatVideo.setOnFrameListener(HyperLightBackdrop::onVideoFrame);
            CompatVideo.setOnDirectReadyListener(HyperLightBackdrop::onDirectVideoReady);
            CompatVideo.setOnSourceChangedListener(HyperLightBackdrop::syncVideoState);
        } else if (v.getParent() instanceof ViewGroup && v.getParent() != hl.container) {
            try {
                ((ViewGroup) v.getParent()).removeView(v);
            } catch (Throwable ignored) {
            }
        }
        if (v.getParent() != hl.container) {
            int insertIdx = -1;
            if (HyperLightCompat.isBuiltInActive()
                    && hl.origIv != null
                    && hl.origIv.getParent() == hl.container) {
                int origIdx = hl.container.indexOfChild(hl.origIv);
                if (origIdx >= 0) {
                    insertIdx = Math.min(origIdx + 1, hl.container.getChildCount());
                }
            }
            hl.container.addView(v, insertIdx, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            Gen.ownView(hl.container, v);
            Xp.log(TAG + "mounted in " + HL_BACKDROP_TITLE);
        } else if (HyperLightCompat.isBuiltInActive()
                && hl.origIv != null
                && hl.origIv.getParent() == hl.container) {
            int origIdx = hl.container.indexOfChild(hl.origIv);
            int curIdx = hl.container.indexOfChild(v);
            int wantIdx = origIdx >= 0 ? origIdx + 1 : -1;
            if (wantIdx >= 0 && curIdx != wantIdx && curIdx != wantIdx - 1) {
                try {
                    hl.container.removeView(v);
                    int clampedIdx = Math.min(
                            Math.max(0, hl.container.indexOfChild(hl.origIv) + 1),
                            hl.container.getChildCount());
                    hl.container.addView(v, clampedIdx, new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    Gen.ownView(hl.container, v);
                } catch (Throwable ignored) {
                }
            }
        } else if (hl.container.getChildCount() > 0
                && hl.container.getChildAt(hl.container.getChildCount() - 1) != v) {
            v.bringToFront();
        }
        sUsingFallbackWindow = false;
        sFallbackWm = null;
        sHostContainer = new WeakReference<>(hl.container);
        sOrigIv = hl.origIv == null ? null : new WeakReference<>(hl.origIv);
        if (sVideoSurfaceView != null && sVideoSurfaceView.getParent() != hl.container) {
            detachVideoSurfaceView();
        }
    }

    private static void migrateFallbackToHost(HostMatch hl) {
        CompatCoverView old = sView;
        Bitmap keptPrev = old == null ? null : old.prevBitmap;
        Bitmap keptCurr = old == null ? null : old.currBitmap;
        float keptSwap = old == null ? 1f : old.swapAlpha;
        removeFallbackWindowOnly();
        mountIntoPrimaryHost(hl);
        CompatCoverView nowView = sView;
        if (nowView != null) {
            nowView.prevBitmap = keptPrev;
            nowView.currBitmap = keptCurr;
            nowView.swapAlpha = keptSwap;
            applyVisuals();
            nowView.invalidate();
        }
    }

    private static void removeFallbackWindowOnly() {
        CompatCoverView v = sView;
        WindowManager wm = sFallbackWm;
        sView = null;
        sFallbackWm = null;
        sUsingFallbackWindow = false;
        if (v != null) {
            try {
                v.setRenderEffect(null);
            } catch (Throwable ignored) {
            }
            if (wm != null) {
                try {
                    wm.removeViewImmediate(v);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean mountFallbackWindow() {
        if (sFallbackFailed) return false;
        Context ctx = Main.sAppCtx;
        if (ctx == null) {
            View root = HyperLightCompat.keyguardRootView();
            if (root != null) ctx = root.getContext().getApplicationContext();
        }
        if (ctx == null) return false;
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return false;
            CompatCoverView v = sView;
            if (v != null && !sUsingFallbackWindow && v.getParent() instanceof ViewGroup) {
                try {
                    ((ViewGroup) v.getParent()).removeView(v);
                } catch (Throwable ignored) {
                }
                v = null;
            }
            if (v == null || v.getContext() != ctx) {
                v = new CompatCoverView(ctx);
            }
            v.setVisibility(View.GONE);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            lp.setFitInsetsTypes(0);
            lp.setTitle(FALLBACK_WINDOW_TITLE);
            try {
                WindowManager.LayoutParams.class.getMethod("setTrustedOverlay").invoke(lp);
            } catch (Throwable ignored) {
            }
            wm.addView(v, lp);
            Gen.ownWindow(wm, v);
            sView = v;
            CompatVideo.setOnFrameListener(HyperLightBackdrop::onVideoFrame);
            CompatVideo.setOnDirectReadyListener(HyperLightBackdrop::onDirectVideoReady);
            CompatVideo.setOnSourceChangedListener(HyperLightBackdrop::syncVideoState);
            sFallbackWm = wm;
            sUsingFallbackWindow = true;
            sHostContainer = null;
            sOrigIv = null;
            Xp.log(TAG + "mounted in fallback window " + FALLBACK_WINDOW_TITLE);
            return true;
        } catch (Throwable t) {
            sFallbackFailed = true;
            Xp.w(TAG + "fallback window unavailable: " + t);
            return false;
        }
    }

    private static HostMatch findHyperLightHost() {
        if (HyperLightCompat.isBuiltInActive()) {
            View[] slot = com.os4.musiccover.shade.LockShadeController.builtInCoverSlot();
            if (slot != null && slot.length >= 2 && slot[0] instanceof ViewGroup) {
                return new HostMatch((ViewGroup) slot[0],
                        slot[1] instanceof ImageView ? (ImageView) slot[1] : null);
            }
        }
        Object viewsObj = readWindowManagerViews();
        if (viewsObj == null) return null;
        if (viewsObj instanceof List) {
            List<?> list = (List<?>) viewsObj;
            int n = list.size();
            for (int i = n - 1; i >= 0; i--) {
                Object entry;
                try {
                    entry = list.get(i);
                } catch (IndexOutOfBoundsException e) {
                    continue;
                }
                HostMatch m = checkHostCandidate(entry);
                if (m != null) return m;
            }
        } else if (viewsObj instanceof View[]) {
            View[] arr = (View[]) viewsObj;
            for (int i = arr.length - 1; i >= 0; i--) {
                HostMatch m = checkHostCandidate(arr[i]);
                if (m != null) return m;
            }
        }
        return null;
    }

    private static HostMatch checkHostCandidate(Object candidate) {
        if (!(candidate instanceof ViewGroup)) return null;
        ViewGroup vg = (ViewGroup) candidate;
        if (!vg.isAttachedToWindow()) return null;
        ViewGroup.LayoutParams rawLp = vg.getLayoutParams();
        if (!(rawLp instanceof WindowManager.LayoutParams)) return null;
        CharSequence title = ((WindowManager.LayoutParams) rawLp).getTitle();
        if (title == null || !HL_BACKDROP_TITLE.equals(title.toString())) return null;
        return new HostMatch(vg, findOrigIv(vg));
    }

    private static ImageView findOrigIv(ViewGroup host) {
        if (host == null) return null;
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            View child = host.getChildAt(i);
            if (child instanceof ImageView && !(child instanceof CompatCoverView)) {
                return (ImageView) child;
            }
        }
        return null;
    }

    private static ImageView currentOrigIv() {
        if (sUsingFallbackWindow) return null;
        ViewGroup host = sHostContainer == null ? null : sHostContainer.get();
        if (host == null || !host.isAttachedToWindow()) return null;
        ImageView orig = sOrigIv == null ? null : sOrigIv.get();
        if (orig == null || orig.getParent() != host) {
            orig = findOrigIv(host);
            sOrigIv = orig == null ? null : new WeakReference<>(orig);
        }
        return orig;
    }

    static float readHostAlpha() {
        if (HyperLightCompat.isBuiltInActive()) {
            return clamp01(HyperLightCompat.backdropAlpha());
        }
        if (!sUsingFallbackWindow) {
            ImageView orig = currentOrigIv();
            if (orig != null && orig.getDrawable() != null) {
                if (orig.getVisibility() != View.VISIBLE) return 0f;
                return clamp01(orig.getAlpha());
            }
        }
        return fallbackHostAlpha(
                HyperLightCompat.rootTranslationY(),
                HyperLightCompat.rootHeight(),
                HyperLightCompat.rootAlpha());
    }

    private static Object readWindowManagerViews() {
        try {
            if (!sWmgResolved) {
                sWmgResolved = true;
                Class<?> cls = Class.forName("android.view.WindowManagerGlobal");
                Method getInst = cls.getDeclaredMethod("getInstance");
                getInst.setAccessible(true);
                Field viewsField = cls.getDeclaredField("mViews");
                viewsField.setAccessible(true);
                sWmgGetInstance = getInst;
                sWmgViewsField = viewsField;
            }
            if (sWmgGetInstance == null || sWmgViewsField == null) return null;
            Object wmg = sWmgGetInstance.invoke(null);
            return wmg == null ? null : sWmgViewsField.get(wmg);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ custom view

    private static final class CompatCoverView extends View {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Matrix drawMatrix = new Matrix();
        Bitmap prevBitmap;
        Bitmap currBitmap;
        float swapAlpha = 1f;

        CompatCoverView(Context context) {
            super(context);
            setClickable(false);
            setFocusable(false);
            setWillNotDraw(false);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0 && h > 0) {
                CompatVideo.setViewport(w, h);
            }
        }

        @Override
        public boolean isOpaque() {
            return getVisibility() == View.VISIBLE
                    && getAlpha() >= 0.999f
                    && currBitmap != null
                    && !currBitmap.isRecycled();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Bitmap vf = CompatVideo.frame();
            boolean hasLiveVideo = vf != null && !vf.isRecycled() && sVideoAlpha > EPS && sMode != Mode.SWAP;
            if (!shouldSkipStaticUnderVideo(hasLiveVideo, sVideoAlpha, sMode == Mode.SWAP)) {
                if (prevBitmap != null && !prevBitmap.isRecycled() && swapAlpha < 0.999f) {
                    drawCenterCrop(canvas, prevBitmap, 255);
                    drawCenterCrop(canvas, currBitmap, Math.round(clamp01(swapAlpha) * 255f));
                } else {
                    drawCenterCrop(canvas, currBitmap, 255);
                }
            }
            if (hasLiveVideo) {
                drawCenterCrop(canvas, vf, Math.round(clamp01(sVideoAlpha) * 255f));
            }
        }

        private void drawCenterCrop(Canvas canvas, Bitmap b, int alphaInt) {
            if (b == null || b.isRecycled() || alphaInt <= 0) return;
            int bw = b.getWidth();
            int bh = b.getHeight();
            int vw = getWidth();
            int vh = getHeight();
            if (bw <= 0 || bh <= 0 || vw <= 0 || vh <= 0) return;

            float scale;
            float dx = 0f;
            float dy = 0f;
            if (bw * vh > vw * bh) {
                scale = (float) vh / (float) bh;
                dx = (vw - bw * scale) * 0.5f;
            } else {
                scale = (float) vw / (float) bw;
                dy = (vh - bh * scale) * 0.5f;
            }
            drawMatrix.setScale(scale, scale);
            drawMatrix.postTranslate(dx, dy);
            paint.setAlpha(alphaInt);
            canvas.drawBitmap(b, drawMatrix, paint);
        }
    }
}
