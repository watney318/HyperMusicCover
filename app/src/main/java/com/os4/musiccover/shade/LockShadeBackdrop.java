package com.os4.musiccover.shade;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.os4.musiccover.Gen;
import com.os4.musiccover.HyperPosterCompat;
import com.os4.musiccover.LockHold;
import com.os4.musiccover.Xp;
import com.os4.musiccover.material.HyperLightSfgBridge;
import com.os4.musiccover.material.HyperLightSoftGlassClient;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/**
 * Unified {@code setTrustedOverlay()} LockShade backdrop + native HyperOS curtain window.
 *
 * <p>Layer stack (back to front):
 * <ol>
 *   <li>Optional MiBlur background-blur underlayer
 *   <li>Wallpaper stage (system/custom wallpaper {@link ImageView} + integrated {@code CompatCoverView} slot)
 *   <li>Dim scrim
 *   <li>Rounded-corner sliding curtain driven directly by HyperOS {@code MiBlurCompat} or
 *       native soft-glass {@code MiGlassCompat}
 * </ol>
 *
 * <p>Also hides/restores keyguard depth foreground layers while LockShade is unlocked and keeps
 * visible NSSL row & {@code media_bg} materials coherent with the active lockscreen style.
 */
public final class LockShadeBackdrop {
    private static final String TAG = "[MCLockShade] ";
    private static final String OVERLAY_TITLE = "MCLockShadeBackdrop";

    private static WeakReference<FrameLayout> sRootHost;
    private static WeakReference<View> sUnderBlurView;
    private static WeakReference<FrameLayout> sWallpaperStage;
    private static WeakReference<TextureView> sSuperWallpaperView;
    private static WeakReference<ImageView> sWallpaperView;
    private static volatile Surface sSuperWallpaperSurface;
    private static volatile boolean sSuperWallpaperActive;
    private static volatile boolean sSuperWallpaperReady;
    private static WeakReference<View> sDimView;
    private static WeakReference<View> sCurtainView;
    private static WeakReference<ViewGroup> sCurtainParent;
    private static WeakReference<FrameLayout> sFooterSlot;
    private static View.OnLayoutChangeListener sCurtainLayoutListener;
    private static Context sLastCurtainCtx;
    private static LockShadeConfig sLastCfg;
    private static float sLastFade;
    private static float sLastCurtainAlpha;
    private static float sLastUnderBlurScale;

    private static boolean sDepthHidden;
    private static int sSavedFgVisibility = View.VISIBLE;
    private static float sSavedFgAlpha = 1f;
    private static int sSavedDeductedVisibility = View.VISIBLE;
    private static float sSavedDeductedAlpha = 1f;

    private static volatile float sCurtainCornerPx;
    private static volatile float sCurtainOutlineCornerPx = -1f;
    private static volatile int sCurtainManagedBottom = -1;
    private static final float[] sCurtainRadii = new float[8];
    private static volatile String sLastMaterialSig = "";
    private static volatile boolean sUnderBlurIdle = true;
    private static volatile float sDeviceCornerPx = -1f;
    private static float sCachedResolvedCornerDevice = -1f;
    private static float sCachedResolvedCornerPx = -1f;

    // Split static curtain glass/blur initialization from per-frame scalar updates.
    private static boolean sCurtainStaticApplied;
    private static int sAppliedCoverMaterial = -1;
    private static int sAppliedBaseBlurPx = -1;
    private static int sAppliedGlassBlurPx = -1;
    private static boolean sAppliedCoverScale;
    private static int sAppliedRefractionQ = Integer.MIN_VALUE;
    private static boolean sAppliedUseSfg;
    private static long sAppliedSfgRev = Long.MIN_VALUE;
    private static boolean sAppliedLightWallpaper;
    private static int sAppliedCurtainW = -1;
    private static int sAppliedCurtainH = -1;
    private static boolean sCurtainGlassOk;
    private static int sLastCurtainScaleQ = Integer.MIN_VALUE;
    private static int sLastCurtainBlurPx = -1;
    private static boolean sUnderBlurBaseApplied;
    private static int sLastUnderBlurRadiusPx = -1;
    private static int sLastUnderBlurScaleQ = Integer.MIN_VALUE;
    private static boolean sClassicCurtainStaticApplied;
    private static final Rect sClassicClipRect = new Rect();
    private static boolean sClassicClipApplied;
    private static int sLastWallpaperBlurPx = 0;
    private static final int WALLPAPER_BLUR_CACHE_MAX = 64;
    private static final SparseArray<RenderEffect> sWallpaperBlurCache = new SparseArray<>();
    private static final long LIGHT_WP_CACHE_TTL_MS = 250L;
    private static long sCachedLightWpAtMs;
    private static boolean sCachedLightWpVal;

    // Official HyperOS SystemUI material bridges (preferred when present on SystemUI's ClassLoader).
    private static boolean sCompatMethodsResolved;
    private static Method sMiBlurSetMode;
    private static Method sMiBlurSetRadius;
    private static Method sMiGlassSetCompat;
    private static Method sMiGlassSetRadius;
    private static Method sMiGlassSetMatType;

    // Reflected framework blur/glass methods on android.view.View
    private static boolean sViewMethodsResolved;
    private static Method sSetMiViewBlurMode;
    private static Method sSetMiBgBlurMode;
    private static Method sSetMiBgBlurRadius;
    private static Method sClearMiBgBlendColor;
    private static Method sDisableContainBelow;
    private static Method sSetPassWindowBlur;
    private static Method sSetBlurScaleRatio;
    private static Method sSetMiGlass;
    private static Method sSetMiGlassBlurRadius;
    private static Method sSetMiGlassSdfMaxSize;
    private static Method sSetMiViewMaterialType;

    private LockShadeBackdrop() {}

    public static void initCompat(ClassLoader cl) {
        if (sCompatMethodsResolved || cl == null) return;
        sCompatMethodsResolved = true;
        Class<?> miBlur = LockShadeReflection.miuiSysui(cl, "util.MiBlurCompat");
        if (miBlur != null) {
            sMiBlurSetMode = findStaticMethod(miBlur, "setMiViewBlurModeCompat", int.class, View.class);
            sMiBlurSetRadius = findStaticMethod(miBlur, "setMiBackgroundBlurRadiusCompat", int.class, View.class);
        }
        Class<?> miGlass = LockShadeReflection.miuiSysui(cl, "util.MiGlassCompat");
        if (miGlass != null) {
            sMiGlassSetCompat = findStaticMethod(miGlass, "setMiGlassCompat", View.class, float[].class);
            sMiGlassSetRadius = findStaticMethod(miGlass, "setMiGlassBlurRadius", View.class, int.class, int.class);
            sMiGlassSetMatType = findStaticMethod(miGlass, "setMiViewMaterialTypeCompat", int.class, View.class);
        }
    }

    public static View[] builtInCoverSlot() {
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        if (stage != null && wp != null) {
            return new View[]{stage, wp};
        }
        FrameLayout host = sRootHost != null ? sRootHost.get() : null;
        if (host == null || wp == null) return null;
        return new View[]{host, wp};
    }

    /** True when the in-window wallpaper stage is mounted above the curtain with a loaded drawable or live super wallpaper. */
    public static boolean hasOpaqueWallpaperAboveCurtain() {
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage == null || !stage.isAttachedToWindow()) return false;
        if (sSuperWallpaperActive && sSuperWallpaperReady) return true;
        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        return wp != null && wp.getDrawable() != null;
    }

    /** Pure policy check: keep the static wallpaper preview visible until live super wallpaper renders its first frame. */
    public static boolean shouldShowStaticFallbackUnderSuperWallpaper(
            boolean superActive, boolean superReady) {
        return !superActive || !superReady;
    }

    /** True when the live HyperPoster super wallpaper mode is active for LockShade. */
    public static boolean isSuperWallpaperActive() {
        return sSuperWallpaperActive;
    }

    /** Called when HyperPoster compat switch toggles at runtime so LockShade updates cleanly. */
    public static void onHyperPosterCompatChanged() {
        LockShadeConfig cfg = sLastCfg;
        boolean wantSuper = cfg != null && HyperPosterCompat.shouldUseForLockShade(cfg);
        syncSuperWallpaperMode(wantSuper);
        if (!wantSuper) {
            updateWallpaperLayerAlphas(sLastFade);
        }
    }

    static FrameLayout footerSlot() {
        return sFooterSlot != null ? sFooterSlot.get() : null;
    }

    public static void show(Context ctx, LockShadeConfig cfg, boolean landscape, float deviceRadiusPx) {
        show(ctx, cfg, landscape, deviceRadiusPx, null, null);
    }

    public static boolean shouldHideCurtain(float curtainAlpha) {
        return curtainAlpha <= 0.001f;
    }

    /** Computes the in-screen soft-glass curtain height [0, fullH] so the view never shifts to negative Y. */
    public static int computeSoftGlassCurtainHeightPx(float progress, float rootHeight) {
        int fullH = Math.max(1, Math.round(rootHeight));
        float clampedP = LockShadeState.clamp01(progress);
        return Math.max(0, Math.min(fullH, Math.round(clampedP * fullH)));
    }

    /** Clamps curtain corner radius to half the shortest visible side to prevent outline/SDF distortion. */
    public static float clampCurtainCornerPx(float cornerPx, int widthPx, int heightPx) {
        if (!Float.isFinite(cornerPx) || cornerPx <= 0f || widthPx <= 0 || heightPx <= 0) {
            return 0f;
        }
        float maxRadius = Math.min(widthPx, heightPx) * 0.5f;
        return Math.min(cornerPx, maxRadius);
    }

    /**
     * Resolves the layout-time bottom coordinate for the soft-glass curtain inside
     * {@code BackdropHostLayout#onLayout}: returns the clamped height when actively managed
     * ({@code managedBottomPx >= 0}), or {@code -1} to preserve {@code MATCH_PARENT} height.
     */
    public static int resolveCurtainLayoutBottomPx(int managedBottomPx, int hostHeightPx) {
        if (managedBottomPx < 0) return -1;
        return Math.min(managedBottomPx, Math.max(0, hostHeightPx));
    }

    /**
     * Resolves the static MiGlass SDF max dimension from the overlay host size (constant during
     * pull-down) so resizing the curtain's own bottom does not re-upload 42-float MiGlass params
     * every frame.
     */
    public static int resolveCurtainSdfMaxSizePx(int hostSizePx, int curtainSizePx) {
        if (hostSizePx > 0) return hostSizePx;
        return Math.max(0, curtainSizePx);
    }

    /**
     * Scales the 42-slot MiGlass refraction/reflection offset slots using {@code refractionRatio}:
     * 0.0x disables optical refraction and reflection shift completely (IOR=1.0, thickness=0,
     * reflectOffset=0); 1.0x preserves base values; >1.0x scales linearly up to 4.0x.
     */
    public static float[] applyCurtainRefractionParams(float[] params, float refractionRatio) {
        if (params == null) return null;
        float[] out = params.clone();
        float scale = Float.isFinite(refractionRatio)
                ? Math.max(0f, Math.min(4.0f, refractionRatio))
                : 0f;
        if (out.length > 21) {
            out[21] = scale <= 0.001f ? 0f : Math.max(0f, out[21]) * scale;
        }
        if (out.length > 22) {
            out[22] = scale <= 0.001f ? 0f : Math.max(0f, out[22]) * scale;
        }
        if (out.length > 24) {
            out[24] = scale <= 0.001f ? 0f : Math.max(0f, out[24]) * scale;
        }
        if (out.length > 32) {
            float baseIor = Math.max(1.0f, out[32]);
            out[32] = scale <= 0.001f ? 1.0f : (1.0f + (baseIor - 1.0f) * scale);
        }
        return out;
    }

    public static boolean shouldHideUnderBlur(boolean coverScaleEnabled, int bgBlurRadius, int underRadiusPx) {
        return !coverScaleEnabled || bgBlurRadius <= 0 || underRadiusPx <= 0;
    }

    /** Pure policy check: hide full-screen dim underlayer once an opaque wallpaper completely covers it. */
    public static boolean shouldHideDimUnderOpaqueWallpaper(boolean hasWallpaperDrawable, float wallpaperAlpha) {
        return hasWallpaperDrawable && wallpaperAlpha >= 0.999f;
    }

    /** Pre-creates the overlay window (hidden) and warms the wallpaper cache before pull starts. */
    public static void prewarm(Context ctx, LockShadeConfig cfg, boolean landscape) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        FrameLayout host = sRootHost != null ? sRootHost.get() : null;
        if (host == null || !host.isAttachedToWindow()) {
            host = createOverlayWindow(appCtx);
            if (host != null) {
                host.setVisibility(View.GONE);
            }
        }
        if (cfg != null) {
            LockShadeWallpaper.request(appCtx, cfg, landscape, null);
        }
    }

    /** Pre-attaches the overlay backdrop, curtain, and wallpaper stage (kept GONE until pull begins). */
    public static void prewarmCurtain(
            Context ctx,
            LockShadeConfig cfg,
            ViewGroup shadeWindowView,
            View keyguardRootView,
            float deviceRadiusPx
    ) {
        sDeviceCornerPx = deviceRadiusPx;
        prewarm(ctx, cfg, LockShadeWallpaper.isLandscape(ctx));
        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            float cornerPx = (cfg != null && cfg.usesClassicBlurStyle())
                    ? 0f : resolveCornerPx(ctx, deviceRadiusPx);
            if (Math.abs(sCurtainCornerPx - cornerPx) > 0.5f) {
                sCurtainCornerPx = cornerPx;
                updateCurtainCorners(curtain, cornerPx);
            }
            if (curtain.getVisibility() != View.GONE) {
                curtain.setVisibility(View.GONE);
            }
        }
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage != null) {
            clearClassicStageEffects(stage);
            if (stage.getVisibility() != View.INVISIBLE) {
                stage.setVisibility(View.INVISIBLE);
            }
        }
    }

    public static void show(
            Context ctx,
            LockShadeConfig cfg,
            boolean landscape,
            float deviceRadiusPx,
            ViewGroup shadeWindowView,
            View keyguardRootView
    ) {
        if (ctx == null) return;
        sDeviceCornerPx = deviceRadiusPx;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        FrameLayout host = sRootHost != null ? sRootHost.get() : null;
        boolean recreated = false;
        if (host == null || !host.isAttachedToWindow()) {
            host = createOverlayWindow(appCtx);
            recreated = true;
        }
        if (host == null) return;
        host.setVisibility(View.VISIBLE);
        sCachedLightWpAtMs = 0L;

        if (recreated) {
            sLastMaterialSig = "";
            sUnderBlurIdle = false;
            sCurtainStaticApplied = false;
            sClassicCurtainStaticApplied = false;
            sAppliedCoverMaterial = -1;
            sAppliedUseSfg = false;
            sAppliedSfgRev = Long.MIN_VALUE;
            sAppliedLightWallpaper = false;
            sAppliedCurtainW = -1;
            sAppliedCurtainH = -1;
            sCurtainGlassOk = false;
            sLastCurtainScaleQ = Integer.MIN_VALUE;
            sLastCurtainBlurPx = -1;
            sUnderBlurBaseApplied = false;
            sLastUnderBlurRadiusPx = -1;
            sLastUnderBlurScaleQ = Integer.MIN_VALUE;
        }
        applyUnderBlurMaterial(appCtx, cfg);
        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            float cornerPx = (cfg != null && cfg.usesClassicBlurStyle())
                    ? 0f : resolveCornerPx(ctx, deviceRadiusPx);
            if (Math.abs(sCurtainCornerPx - cornerPx) > 0.5f) {
                sCurtainCornerPx = cornerPx;
                updateCurtainCorners(curtain, cornerPx);
            }
        }

        final boolean useSuper = HyperPosterCompat.shouldUseForLockShade(cfg);
        syncSuperWallpaperMode(useSuper);

        final ImageView wpView = sWallpaperView != null ? sWallpaperView.get() : null;
        Drawable d = LockShadeWallpaper.request(appCtx, cfg, landscape, (key, loaded) -> {
            ImageView iv = sWallpaperView != null ? sWallpaperView.get() : null;
            if (iv != null && loaded != null) {
                iv.setImageDrawable(loaded);
                updateWallpaperLayerAlphas(sLastFade);
                if (shouldHideDimUnderOpaqueWallpaper(true, sLastFade)) {
                    syncDimView(sDimView != null ? sDimView.get() : null, 0f);
                }
            }
        });
        if (wpView != null && d != null && wpView.getDrawable() != d) {
            wpView.setImageDrawable(d);
            updateWallpaperLayerAlphas(sLastFade);
            if (shouldHideDimUnderOpaqueWallpaper(true, sLastFade)) {
                syncDimView(sDimView != null ? sDimView.get() : null, 0f);
            }
        }
    }

    public static void updateFrame(
            Context ctx,
            LockShadeConfig cfg,
            int state,
            float progress,
            int rootHeight,
            float deviceRadiusPx
    ) {
        updateFrame(ctx, cfg, state, progress, rootHeight, deviceRadiusPx, null, null, 1f);
    }

    public static void updateFrame(
            Context ctx,
            LockShadeConfig cfg,
            int state,
            float progress,
            int rootHeight,
            float deviceRadiusPx,
            ViewGroup shadeWindowView,
            View keyguardRootView,
            float switchFade
    ) {
        float clampedP = LockShadeState.clamp01(progress);
        updateFrame(
                ctx, cfg, state, clampedP, rootHeight, deviceRadiusPx,
                shadeWindowView, keyguardRootView, switchFade,
                LockShadeState.backdropFadeAlpha(clampedP),
                LockShadeState.curtainAlpha(clampedP)
        );
    }

    public static void updateFrame(
            Context ctx,
            LockShadeConfig cfg,
            int state,
            float progress,
            int rootHeight,
            float deviceRadiusPx,
            ViewGroup shadeWindowView,
            View keyguardRootView,
            float switchFade,
            float wallpaperAlpha,
            float curtainBaseAlpha
    ) {
        sDeviceCornerPx = deviceRadiusPx;
        LockShadeConfig c = cfg != null ? cfg : LockShadeConfig.DEFAULT;
        float clampedP = LockShadeState.clamp01(progress);
        float sf = LockShadeState.clamp01(switchFade);
        if (c.usesClassicBlurStyle()) {
            updateClassicBlurFrame(ctx, c, clampedP, rootHeight, sf, wallpaperAlpha);
            return;
        }
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage != null) {
            clearClassicStageEffects(stage);
        }
        float fade = LockShadeState.clamp01(wallpaperAlpha) * sf;
        sLastFade = fade;
        float underBlurScale = LockShadeState.blurScaleRatio(clampedP, c) * sf;
        float dimA = LockShadeState.dimAlpha(clampedP) * sf;
        float curtainA = LockShadeState.clamp01(curtainBaseAlpha) * sf;
        int revealY = computeSoftGlassCurtainHeightPx(clampedP, rootHeight);
        float cornerPx = resolveCornerPx(ctx, deviceRadiusPx);

        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under != null) {
            int underRadiusPx = (c.coverScaleEnabled && c.bgBlurRadius > 0 && clampedP > 0.01f && sf > 0.01f)
                    ? Math.round((c.bgBlurRadius * clampedP * sf) / 2f) * 2
                    : 0;
            updateUnderBlurFrame(c, under, underRadiusPx, underBlurScale);
        }

        boolean hasWp = updateWallpaperLayerAlphas(fade);
        float effectiveDimA = shouldHideDimUnderOpaqueWallpaper(hasWp, fade) ? 0f : dimA;
        syncDimView(sDimView != null ? sDimView.get() : null, effectiveDimA);

        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            if (shouldHideCurtain(curtainA) || revealY <= 0) {
                sCurtainManagedBottom = -1;
                sCurtainOutlineCornerPx = -1f;
                if (curtain.getAlpha() != 0f) curtain.setAlpha(0f);
                if (!"idle".equals(sLastMaterialSig)) {
                    resetCurtainIdle(curtain);
                }
                if (curtain.getVisibility() != View.GONE) {
                    curtain.setVisibility(View.GONE);
                }
                return;
            }
            if (curtain.getVisibility() != View.VISIBLE) {
                curtain.setVisibility(View.VISIBLE);
            }
            if (curtain.getTranslationY() != 0f) {
                curtain.setTranslationY(0f);
            }
            updateCurtainBounds(curtain, revealY, cornerPx);
            if (Math.abs(curtain.getAlpha() - curtainA) > 0.001f) {
                curtain.setAlpha(curtainA);
            }
            if (ctx != null) {
                Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                sLastCurtainCtx = appCtx;
                sLastCfg = cfg;
                sLastCurtainAlpha = curtainA;
                sLastUnderBlurScale = underBlurScale;
                if (curtain.getWidth() > 0) {
                    applyCurtainMaterial(appCtx, cfg, curtainA, underBlurScale);
                } else {
                    scheduleCurtainMaterialOnLayout(curtain);
                }
            }
        }
    }

    /**
     * Fast path for the post-open glass curtain fade-out in {@link LockShadeState#OPEN}:
     * updates only the curtain's alpha (and hides/idles it once transparent) without touching
     * wallpaper, dim, under-blur, corner outlines, or host view transforms.
     */
    public static void updateCurtainAlphaOnly(LockShadeConfig cfg, float curtainBaseAlpha) {
        LockShadeConfig c = cfg != null ? cfg : LockShadeConfig.DEFAULT;
        if (c.usesClassicBlurStyle()) return;
        float curtainA = LockShadeState.clamp01(curtainBaseAlpha);
        sLastCurtainAlpha = curtainA;
        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain == null) return;
        if (shouldHideCurtain(curtainA)) {
            sCurtainManagedBottom = -1;
            sCurtainOutlineCornerPx = -1f;
            if (curtain.getAlpha() != 0f) curtain.setAlpha(0f);
            if (!"idle".equals(sLastMaterialSig)) {
                resetCurtainIdle(curtain);
            }
            if (curtain.getVisibility() != View.GONE) {
                curtain.setVisibility(View.GONE);
            }
            return;
        }
        if (curtain.getVisibility() != View.VISIBLE) {
            curtain.setVisibility(View.VISIBLE);
        }
        if (Math.abs(curtain.getAlpha() - curtainA) > 0.001f) {
            curtain.setAlpha(curtainA);
        }
        if ((!c.usesSoftGlass() || !sCurtainGlassOk)
                && sLastCurtainCtx != null && curtain.getWidth() > 0) {
            applyCurtainMaterial(sLastCurtainCtx, c, curtainA, sLastUnderBlurScale);
        }
    }

    /**
     * Lightweight per-frame backdrop update during horizontal NC <-> CC switching.
     * Only updates alpha/blur scale/radius of existing views without re-attaching windows,
     * recomputing corner outlines, or re-applying heavy curtain shaders every 120Hz tick.
     */
    public static void updateSwitchFrame(LockShadeConfig cfg, float progress, float switchFade) {
        float clampedP = LockShadeState.clamp01(progress);
        updateSwitchFrame(
                cfg, clampedP, switchFade,
                LockShadeState.backdropFadeAlpha(clampedP),
                LockShadeState.curtainAlpha(clampedP)
        );
    }

    public static void updateSwitchFrame(
            LockShadeConfig cfg,
            float progress,
            float switchFade,
            float wallpaperAlpha,
            float curtainBaseAlpha
    ) {
        LockShadeConfig c = cfg != null ? cfg : LockShadeConfig.DEFAULT;
        float clampedP = LockShadeState.clamp01(progress);
        float sf = LockShadeState.clamp01(switchFade);
        if (c.usesClassicBlurStyle()) {
            updateClassicSwitchFrame(c, clampedP, sf, wallpaperAlpha);
            return;
        }
        float fade = LockShadeState.clamp01(wallpaperAlpha) * sf;
        sLastFade = fade;
        float underBlurScale = LockShadeState.blurScaleRatio(clampedP, c) * sf;
        float dimA = LockShadeState.dimAlpha(clampedP) * sf;
        float curtainA = LockShadeState.clamp01(curtainBaseAlpha) * sf;
        sLastCurtainAlpha = curtainA;
        sLastUnderBlurScale = underBlurScale;

        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under != null) {
            int underRadiusPx = (c.coverScaleEnabled && c.bgBlurRadius > 0 && clampedP > 0.01f && sf > 0.01f)
                    ? Math.round((c.bgBlurRadius * clampedP * sf) / 2f) * 2
                    : 0;
            updateUnderBlurFrame(c, under, underRadiusPx, underBlurScale);
        }

        boolean hasWp = updateWallpaperLayerAlphas(fade);
        float effectiveDimA = shouldHideDimUnderOpaqueWallpaper(hasWp, fade) ? 0f : dimA;
        syncDimView(sDimView != null ? sDimView.get() : null, effectiveDimA);

        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            if (shouldHideCurtain(curtainA)) {
                if (curtain.getAlpha() != 0f) curtain.setAlpha(0f);
                if (curtain.getVisibility() != View.GONE) {
                    curtain.setVisibility(View.GONE);
                }
            } else {
                if (curtain.getVisibility() != View.VISIBLE) {
                    curtain.setVisibility(View.VISIBLE);
                }
                if (Math.abs(curtain.getAlpha() - curtainA) > 0.001f) {
                    curtain.setAlpha(curtainA);
                }
            }
        }
    }

    public static boolean isCurtainAttached() {
        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        return curtain != null && curtain.isAttachedToWindow();
    }

    public static void hide(boolean destroyWindow) {
        sLastFade = 0f;
        sLastCurtainAlpha = 0f;
        sLastUnderBlurScale = 0f;
        sLastCfg = null;
        sCachedLightWpAtMs = 0L;
        if (destroyWindow) {
            sLastMaterialSig = "";
            sUnderBlurIdle = true;
            sCurtainStaticApplied = false;
            sClassicCurtainStaticApplied = false;
            sAppliedCoverMaterial = -1;
            sAppliedUseSfg = false;
            sAppliedSfgRev = Long.MIN_VALUE;
            sAppliedLightWallpaper = false;
            sAppliedCurtainW = -1;
            sAppliedCurtainH = -1;
            sCurtainGlassOk = false;
            sLastCurtainScaleQ = Integer.MIN_VALUE;
            sLastCurtainBlurPx = -1;
            sUnderBlurBaseApplied = false;
            sLastUnderBlurRadiusPx = -1;
            sLastUnderBlurScaleQ = Integer.MIN_VALUE;
        }

        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under != null) {
            under.setAlpha(1f);
            if (destroyWindow) {
                under.setVisibility(View.GONE);
                clearViewEffects(under);
            } else if (!sUnderBlurIdle || under.getVisibility() != View.GONE) {
                resetUnderBlurIdle(under);
            }
        }

        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        if (wp != null) {
            wp.setAlpha(0f);
        }

        HyperPosterCompat.onLockShadeProgress(false, 0f, false);
        TextureView superWp = sSuperWallpaperView != null ? sSuperWallpaperView.get() : null;
        if (superWp != null) {
            superWp.setAlpha(0f);
            if (destroyWindow) {
                superWp.setVisibility(View.GONE);
            }
        }
        if (destroyWindow) {
            sSuperWallpaperActive = false;
            sSuperWallpaperReady = false;
            HyperPosterCompat.setLockShadeSurface(null, 0, 0);
            releaseSuperWallpaperSurface();
        }

        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage != null) {
            clearClassicStageEffects(stage);
            stage.setVisibility(destroyWindow ? View.GONE : View.INVISIBLE);
            if (destroyWindow) {
                removeWallpaperStage(stage);
            }
        }

        syncDimView(sDimView != null ? sDimView.get() : null, 0f);

        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            sCurtainManagedBottom = -1;
            sCurtainOutlineCornerPx = -1f;
            curtain.setAlpha(0f);
            curtain.setTranslationY(0f);
            curtain.setVisibility(View.GONE);
            if (destroyWindow) {
                clearViewEffects(curtain);
                removeCurtainView(curtain);
            } else if (!"idle".equals(sLastMaterialSig)) {
                resetCurtainIdle(curtain);
            }
        }

        FrameLayout host = sRootHost != null ? sRootHost.get() : null;
        if (host != null) {
            if (destroyWindow) {
                removeHostWindow(host);
            } else {
                host.setVisibility(View.GONE);
            }
        }
    }

    public static void hideDepthForeground(Object panel) {
        if (panel == null || sDepthHidden) return;
        sDepthHidden = true;
        Object fg = LockShadeReflection.getObj(panel, "keyguardForegroundLayer");
        if (fg instanceof View) {
            View fgView = (View) fg;
            sSavedFgVisibility = fgView.getVisibility();
            sSavedFgAlpha = fgView.getAlpha();
            fgView.setAlpha(0f);
            fgView.setVisibility(View.INVISIBLE);
        }
        if (LockHold.depthFree()) {
            Object depth = LockShadeReflection.getObj(panel, "keyguardDepthInteractor");
            Object ded = depth != null ? LockShadeReflection.getObj(depth, "deductedImageView") : null;
            if (ded instanceof View) {
                View dedView = (View) ded;
                sSavedDeductedVisibility = dedView.getVisibility();
                sSavedDeductedAlpha = dedView.getAlpha();
                dedView.setAlpha(0f);
                dedView.setVisibility(View.INVISIBLE);
            }
        }
    }

    public static void restoreDepthForeground(Object panel) {
        if (!sDepthHidden) return;
        sDepthHidden = false;
        if (panel == null) return;
        Object fg = LockShadeReflection.getObj(panel, "keyguardForegroundLayer");
        if (fg instanceof View) {
            View fgView = (View) fg;
            fgView.setVisibility(sSavedFgVisibility);
            fgView.setAlpha(sSavedFgAlpha);
        }
        if (LockHold.depthFree()) {
            Object depth = LockShadeReflection.getObj(panel, "keyguardDepthInteractor");
            Object ded = depth != null ? LockShadeReflection.getObj(depth, "deductedImageView") : null;
            if (ded instanceof View) {
                View dedView = (View) ded;
                dedView.setVisibility(sSavedDeductedVisibility);
                dedView.setAlpha(sSavedDeductedAlpha);
            }
        }
    }

    private static void initBaseBlur(View v, boolean containBelow) {
        if (v == null) return;
        resolveViewBlurMethods();
        LockShadeMaterial.enterOwnMaterial();
        try {
            invoke(sSetPassWindowBlur, v, Boolean.TRUE);
            invoke(sSetMiViewBlurMode, v, 1);
            invoke(sSetMiBgBlurMode, v, 1);
            invoke(sSetMiBgBlurRadius, v, 0);
            invoke(sDisableContainBelow, v, Boolean.valueOf(!containBelow));
            invoke(sSetBlurScaleRatio, v, 0f);
        } finally {
            LockShadeMaterial.exitOwnMaterial();
        }
    }

    private static void resetUnderBlurIdle(View under) {
        if (under == null) return;
        sUnderBlurIdle = true;
        sLastUnderBlurRadiusPx = 0;
        sLastUnderBlurScaleQ = 0;
        sUnderBlurBaseApplied = false;
        if (under.getVisibility() != View.GONE) {
            under.setVisibility(View.GONE);
        }
        resolveViewBlurMethods();
        LockShadeMaterial.enterOwnMaterial();
        try {
            invoke(sSetPassWindowBlur, under, Boolean.FALSE);
            invoke(sSetMiViewBlurMode, under, 0);
            invoke(sSetMiBgBlurMode, under, 0);
            invoke(sDisableContainBelow, under, Boolean.TRUE);
            invoke(sSetMiBgBlurRadius, under, 0);
            invoke(sSetBlurScaleRatio, under, 0f);
        } finally {
            LockShadeMaterial.exitOwnMaterial();
        }
    }

    private static void resetCurtainIdle(View curtain) {
        if (curtain == null) return;
        // Zero only dynamic blur/scale scalars while preserving static MiGlass / Classic setup on
        // the hidden View so Frame 0 of the next pull skips re-uploading 42-float glass parameters.
        sLastMaterialSig = "idle";
        sLastCurtainScaleQ = 0;
        sLastCurtainBlurPx = 0;
        resolveViewBlurMethods();
        LockShadeMaterial.enterOwnMaterial();
        try {
            invoke(sSetPassWindowBlur, curtain, Boolean.TRUE);
            applyBlurMode(curtain, 1);
            invoke(sSetMiBgBlurRadius, curtain, 0);
            invoke(sDisableContainBelow, curtain, Boolean.TRUE);
            invoke(sSetBlurScaleRatio, curtain, 0f);
        } finally {
            LockShadeMaterial.exitOwnMaterial();
        }
    }

    private static void applyUnderBlurMaterial(Context ctx, LockShadeConfig cfg) {
        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under == null) return;
        under.setAlpha(1f);
        if (cfg == null || cfg.usesClassicBlurStyle()
                || shouldHideUnderBlur(cfg.coverScaleEnabled, cfg.bgBlurRadius, 1)) {
            if (!sUnderBlurIdle || under.getVisibility() != View.GONE) {
                resetUnderBlurIdle(under);
            }
            return;
        }
        if (under.getVisibility() != View.VISIBLE) {
            under.setVisibility(View.VISIBLE);
        }
        if (!sUnderBlurBaseApplied) {
            sUnderBlurIdle = false;
            sLastUnderBlurRadiusPx = -1;
            sLastUnderBlurScaleQ = Integer.MIN_VALUE;
            initBaseBlur(under, cfg.coverScaleEnabled);
            sUnderBlurBaseApplied = true;
        }
    }

    private static void updateUnderBlurFrame(
            LockShadeConfig cfg,
            View under,
            int radiusPx,
            float blurScale
    ) {
        if (shouldHideUnderBlur(cfg.coverScaleEnabled, cfg.bgBlurRadius, radiusPx)) {
            if (!sUnderBlurIdle || under.getVisibility() != View.GONE) {
                resetUnderBlurIdle(under);
            }
            return;
        }
        if (under.getVisibility() != View.VISIBLE) {
            under.setVisibility(View.VISIBLE);
        }
        if (under.getAlpha() != 1f) {
            under.setAlpha(1f);
        }
        int scaleQ = quantizeBlurScale(blurScale);
        if (!sUnderBlurIdle && sUnderBlurBaseApplied
                && radiusPx == sLastUnderBlurRadiusPx && scaleQ == sLastUnderBlurScaleQ) {
            return;
        }
        sUnderBlurIdle = false;
        resolveViewBlurMethods();
        LockShadeMaterial.enterOwnMaterial();
        try {
            if (!sUnderBlurBaseApplied) {
                invoke(sSetPassWindowBlur, under, Boolean.TRUE);
                invoke(sSetMiViewBlurMode, under, 1);
                invoke(sSetMiBgBlurMode, under, 1);
                invoke(sDisableContainBelow, under, Boolean.FALSE);
                sUnderBlurBaseApplied = true;
            }
            if (radiusPx != sLastUnderBlurRadiusPx) {
                invoke(sSetMiBgBlurRadius, under, radiusPx);
                sLastUnderBlurRadiusPx = radiusPx;
            }
            if (scaleQ != sLastUnderBlurScaleQ) {
                invoke(sSetBlurScaleRatio, under, blurScale);
                sLastUnderBlurScaleQ = scaleQ;
            }
        } finally {
            LockShadeMaterial.exitOwnMaterial();
        }
    }

    private static void scheduleCurtainMaterialOnLayout(View curtain) {
        if (curtain == null || sCurtainLayoutListener != null) return;
        View.OnLayoutChangeListener l = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(
                    View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom
            ) {
                if (v.getWidth() <= 0) return;
                Gen.unlayoutChange(v, this);
                if (sCurtainLayoutListener == this) {
                    sCurtainLayoutListener = null;
                }
                if (v.isAttachedToWindow() && sLastCurtainCtx != null && sLastCfg != null) {
                    if (sCurtainManagedBottom > 0) {
                        updateCurtainBounds(v, sCurtainManagedBottom, sCurtainCornerPx);
                    }
                    applyCurtainMaterial(sLastCurtainCtx, sLastCfg, sLastCurtainAlpha, sLastUnderBlurScale);
                }
            }
        };
        sCurtainLayoutListener = l;
        Gen.layoutChange(curtain, l);
    }

    private static float[] resolveKeyguardGlassParamsForCurtain(View curtain) {
        return LockShadeMaterial.resolveKeyguardGlassParams(curtain);
    }

    /** Pure static material signature excluding dynamic per-frame pull scale and alpha. */
    public static String buildCurtainStaticSig(LockShadeConfig cfg, int baseBlurPx, int glassBlurPx) {
        LockShadeConfig c = cfg != null ? cfg : LockShadeConfig.DEFAULT;
        return c.coverMaterial
                + ":" + baseBlurPx
                + ":" + glassBlurPx
                + ":" + c.coverScaleEnabled
                + ":" + Math.round(c.coverRefractionRatio * 100f);
    }

    /** Quantizes dynamic blur scale ratio so tiny sub-threshold deltas skip RenderNode updates. */
    public static int quantizeBlurScale(float scale) {
        return Math.round(scale * 48f);
    }

    /** Re-applies curtain material live when HyperLight SFG API mode or slider snapshot changes. */
    public static void onSfgMaterialChanged() {
        sCurtainStaticApplied = false;
        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain == null || !curtain.isAttachedToWindow()) return;
        if (!HyperLightSfgBridge.isApiMaterialActive()) {
            HyperLightSfgBridge.clearManaged(curtain);
        }
        if (curtain.getVisibility() == View.VISIBLE && sLastCurtainCtx != null && sLastCfg != null) {
            applyCurtainMaterial(sLastCurtainCtx, sLastCfg, sLastCurtainAlpha, sLastUnderBlurScale);
        }
    }

    private static void applyCurtainMaterial(
            Context ctx,
            LockShadeConfig cfg,
            float alphaFactor,
            float underBlurScale
    ) {
        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain == null) return;
        resolveViewBlurMethods();

        int baseBlurPx = cfg.effectiveCurtainBlurRadius();
        float gain = LockShadeState.clamp01(alphaFactor);
        int scaledBlurPx = Math.max(0, Math.round((baseBlurPx * gain) / 6f) * 6);
        int glassBlurPx = Math.max(0, cfg.coverGlassBlurRadius);
        if (gain <= 0.01f || baseBlurPx <= 0 || (!cfg.usesSoftGlass() && scaledBlurPx <= 0)) {
            if (!"idle".equals(sLastMaterialSig)) {
                resetCurtainIdle(curtain);
            }
            return;
        }
        float curtainScale = cfg.coverScaleEnabled ? (underBlurScale + cfg.coverRefractionRatio * 0.02f) : 0f;
        int scaleQ = quantizeBlurScale(curtainScale);
        int refractionQ = Math.round(cfg.coverRefractionRatio * 100f);
        boolean useSfg = cfg.usesSoftGlass() && HyperLightSfgBridge.isApiMaterialActive();
        long sfgRev = useSfg ? HyperLightSfgBridge.snapshot().revision : Long.MIN_VALUE;
        boolean lightWallpaper = useSfg && readLightWallpaperCached();
        FrameLayout host = sRootHost != null ? sRootHost.get() : null;
        int curtainW = resolveCurtainSdfMaxSizePx(
                host != null ? host.getWidth() : 0, curtain.getWidth());
        int curtainH = resolveCurtainSdfMaxSizePx(
                host != null ? host.getHeight() : 0, curtain.getHeight());
        boolean staticMatch = sCurtainStaticApplied
                && sAppliedCoverMaterial == cfg.coverMaterial
                && sAppliedBaseBlurPx == baseBlurPx
                && sAppliedGlassBlurPx == glassBlurPx
                && sAppliedCoverScale == cfg.coverScaleEnabled
                && sAppliedRefractionQ == refractionQ
                && sAppliedUseSfg == useSfg
                && sAppliedSfgRev == sfgRev
                && sAppliedLightWallpaper == lightWallpaper
                && sAppliedCurtainW == curtainW
                && sAppliedCurtainH == curtainH;

        if (!staticMatch) {
            // Static material setup (including 42-float MiGlassCompat params) runs once per config/SFG revision.
            sCurtainStaticApplied = true;
            sClassicCurtainStaticApplied = false;
            sAppliedCoverMaterial = cfg.coverMaterial;
            sAppliedBaseBlurPx = baseBlurPx;
            sAppliedGlassBlurPx = glassBlurPx;
            sAppliedCoverScale = cfg.coverScaleEnabled;
            sAppliedRefractionQ = refractionQ;
            sAppliedUseSfg = useSfg;
            sAppliedSfgRev = sfgRev;
            sAppliedLightWallpaper = lightWallpaper;
            sAppliedCurtainW = curtainW;
            sAppliedCurtainH = curtainH;
            sLastMaterialSig = "active";
            LockShadeMaterial.enterOwnMaterial();
            try {
                invoke(sSetPassWindowBlur, curtain, Boolean.TRUE);
                applyBlurMode(curtain, 1);
                invoke(sClearMiBgBlendColor, curtain);
                boolean glassOk = false;
                if (cfg.usesSoftGlass()) {
                    invoke(sSetMiBgBlurRadius, curtain, 0);
                    // Always mark the curtain as externally managed so HyperLight's legacy
                    // View.setMiGlass hook cannot overwrite our curtain refraction/reflection slots.
                    HyperLightSfgBridge.markManaged(curtain);
                    try {
                        applyMaterialType(curtain, 1, 1);
                        if (curtainW > 0 && curtainH > 0) {
                            invoke(sSetMiGlassSdfMaxSize, curtain, (float) curtainW, (float) curtainH);
                        }
                        int[] radii = useSfg
                                ? HyperLightSfgBridge.tuneGlassBlurRadius(glassBlurPx, glassBlurPx)
                                : new int[]{glassBlurPx, glassBlurPx};
                        applyGlassBlurRadius(curtain, radii[0], radii[1]);
                        float[] params = resolveKeyguardGlassParamsForCurtain(curtain);
                        if (useSfg) {
                            params = HyperLightSfgBridge.tuneGlassParams(
                                    params,
                                    HyperLightSoftGlassClient.Scene.LOCKSCREEN,
                                    HyperLightSoftGlassClient.Tint.NONE,
                                    0f,
                                    lightWallpaper,
                                    true);
                        }
                        params = applyCurtainRefractionParams(params, cfg.coverRefractionRatio);
                        glassOk = applyGlassParamsChecked(curtain, params);
                    } catch (Throwable ignored) {
                        glassOk = false;
                    }
                    if (!glassOk) {
                        HyperLightSfgBridge.clearManaged(curtain);
                        applyMaterialType(curtain, 0, 0);
                        applyBlurMode(curtain, 1);
                        applyBlurRadius(curtain, scaledBlurPx > 0 ? scaledBlurPx : Math.max(1, glassBlurPx));
                    }
                } else {
                    HyperLightSfgBridge.clearManaged(curtain);
                    applyMaterialType(curtain, 0, 0);
                    applyGlassParams(curtain, null);
                    applyBlurRadius(curtain, scaledBlurPx);
                }
                sCurtainGlassOk = glassOk;
                sLastCurtainBlurPx = scaledBlurPx;
                invoke(sDisableContainBelow, curtain, Boolean.valueOf(!cfg.coverScaleEnabled));
                invoke(sSetBlurScaleRatio, curtain, curtainScale);
                sLastCurtainScaleQ = scaleQ;
            } finally {
                LockShadeMaterial.exitOwnMaterial();
            }
            return;
        }

        boolean resumingFromIdle = "idle".equals(sLastMaterialSig);
        boolean needBlur = (!cfg.usesSoftGlass() || !sCurtainGlassOk) && scaledBlurPx != sLastCurtainBlurPx;
        boolean needScale = cfg.coverScaleEnabled && scaleQ != sLastCurtainScaleQ;
        if (!resumingFromIdle && !needBlur && !needScale) return;

        sLastMaterialSig = "active";
        LockShadeMaterial.enterOwnMaterial();
        try {
            if (resumingFromIdle) {
                invoke(sDisableContainBelow, curtain, Boolean.valueOf(!cfg.coverScaleEnabled));
            }
            if (needBlur) {
                int r = cfg.usesSoftGlass()
                        ? (scaledBlurPx > 0 ? scaledBlurPx : Math.max(1, glassBlurPx))
                        : scaledBlurPx;
                applyBlurRadius(curtain, r);
                sLastCurtainBlurPx = scaledBlurPx;
            }
            if (needScale || resumingFromIdle) {
                invoke(sSetBlurScaleRatio, curtain, curtainScale);
                sLastCurtainScaleQ = scaleQ;
            }
        } finally {
            LockShadeMaterial.exitOwnMaterial();
        }
    }

    private static boolean applyGlassParamsChecked(View v, float[] params) {
        if (params != null && invokeStatic(sMiGlassSetCompat, v, params)) return true;
        if (sSetMiGlass == null || v == null) return false;
        try {
            sSetMiGlass.invoke(v, (Object) params);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void applyBlurMode(View v, int mode) {
        if (!invokeStatic(sMiBlurSetMode, mode, v)) {
            invoke(sSetMiViewBlurMode, v, mode);
        }
        invoke(sSetMiBgBlurMode, v, mode);
    }

    private static void applyBlurRadius(View v, int radiusPx) {
        if (!invokeStatic(sMiBlurSetRadius, radiusPx, v)) {
            invoke(sSetMiBgBlurRadius, v, radiusPx);
        }
    }

    private static void applyMaterialType(View v, int compatType, int frameworkType) {
        if (!invokeStatic(sMiGlassSetMatType, compatType, v)) {
            invoke(sSetMiViewMaterialType, v, frameworkType);
        }
    }

    private static void applyGlassBlurRadius(View v, int smallMax, int bigMax) {
        if (!invokeStatic(sMiGlassSetRadius, v, smallMax, bigMax)) {
            invoke(sSetMiGlassBlurRadius, v, smallMax, bigMax);
        }
    }

    private static void applyGlassParams(View v, float[] params) {
        if (params != null && invokeStatic(sMiGlassSetCompat, v, params)) return;
        invoke(sSetMiGlass, v, (Object) params);
    }

    private static Method findStaticMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            Method m = cls.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean invokeStatic(Method m, Object... args) {
        if (m == null) return false;
        try {
            m.invoke(null, args);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static FrameLayout createOverlayWindow(Context appCtx) {
        try {
            WindowManager wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return null;

            FrameLayout host = new BackdropHostLayout(appCtx);
            host.setBackgroundColor(Color.TRANSPARENT);
            host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

            View underBlur = new View(appCtx);
            underBlur.setBackgroundColor(Color.TRANSPARENT);
            underBlur.setAlpha(1f);
            underBlur.setVisibility(View.GONE);
            underBlur.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            host.addView(underBlur, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View dim = new View(appCtx);
            dim.setBackgroundColor(Color.BLACK);
            dim.setAlpha(0f);
            dim.setVisibility(View.INVISIBLE);
            dim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            host.addView(dim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            float cornerPx = resolveCornerPx(appCtx, sDeviceCornerPx);
            sCurtainCornerPx = cornerPx;
            // Resize the MiGlass curtain's own bottom [0, 0, W, revealY] at translationY=0 so the
            // native MiGlass SDF shader renders its liquid-glass refraction rim right along the
            // moving bottom edge while keeping the view in-screen (no negative Y shift).
            View curtain = new View(appCtx);
            GradientDrawable curtainBg = new GradientDrawable();
            curtainBg.setColor(Color.TRANSPARENT);
            curtainBg.setCornerRadii(new float[]{
                    cornerPx, cornerPx, cornerPx, cornerPx,
                    cornerPx, cornerPx, cornerPx, cornerPx
            });
            curtain.setBackground(curtainBg);
            curtain.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            curtain.setClickable(false);
            curtain.setFocusable(false);
            curtain.setAlpha(0f);
            curtain.setVisibility(View.GONE);
            curtain.setClipToOutline(cornerPx > 0.5f);
            curtain.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w <= 0 || h <= 0) {
                        outline.setEmpty();
                        return;
                    }
                    float r = clampCurtainCornerPx(sCurtainCornerPx, w, h);
                    if (r > 0.5f) {
                        outline.setRoundRect(0, 0, w, h, r);
                    } else {
                        outline.setRect(0, 0, w, h);
                    }
                }
            });
            host.addView(curtain, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Wallpaper stage sits ABOVE the glass curtain inside MCLockShadeBackdrop (layer 111000)
            // and BELOW NotificationShade (layer 171000): never blurred by the curtain underneath,
            // while keyguard glass clocks/notifications in NotificationShade sample it cleanly.
            FrameLayout wallpaperStage = new FrameLayout(appCtx);
            wallpaperStage.setBackgroundColor(Color.TRANSPARENT);
            wallpaperStage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            wallpaperStage.setClickable(false);
            wallpaperStage.setFocusable(false);
            wallpaperStage.setVisibility(View.INVISIBLE);

            // Live HyperPoster super wallpaper layer (index 0, beneath static fallback ImageView
            // so SurfaceTexture attaches immediately while static preview covers frame 0).
            // The wallpaper canvas is opaque (black-cleared), so setOpaque(true) lets HWUI skip
            // full-screen alpha blending when settled at alpha=1 while View.setAlpha still fades.
            TextureView superWpView = new TextureView(appCtx);
            superWpView.setOpaque(true);
            superWpView.setAlpha(0f);
            superWpView.setVisibility(View.GONE);
            superWpView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            superWpView.setClickable(false);
            superWpView.setFocusable(false);
            superWpView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                    releaseSuperWallpaperSurface();
                    Surface s = new Surface(st);
                    sSuperWallpaperSurface = s;
                    sSuperWallpaperReady = false;
                    if (sSuperWallpaperActive) {
                        HyperPosterCompat.setLockShadeSurface(s, width, height);
                    }
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                    Surface s = sSuperWallpaperSurface;
                    if (sSuperWallpaperActive && s != null && s.isValid()) {
                        HyperPosterCompat.setLockShadeSurface(s, width, height);
                    }
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    sSuperWallpaperReady = false;
                    HyperPosterCompat.setLockShadeSurface(null, 0, 0);
                    releaseSuperWallpaperSurface();
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {
                    if (!sSuperWallpaperReady && sSuperWallpaperActive) {
                        sSuperWallpaperReady = true;
                        updateWallpaperLayerAlphas(sLastFade);
                        if (shouldHideDimUnderOpaqueWallpaper(true, sLastFade)) {
                            syncDimView(sDimView != null ? sDimView.get() : null, 0f);
                        }
                    }
                }
            });
            wallpaperStage.addView(superWpView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView wpView = new ImageView(appCtx);
            wpView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            wpView.setBackgroundColor(Color.TRANSPARENT);
            wpView.setAlpha(0f);
            wpView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            wpView.setClickable(false);
            wpView.setFocusable(false);
            wallpaperStage.addView(wpView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            host.addView(wallpaperStage, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            FrameLayout footer = new FrameLayout(appCtx);
            footer.setClipChildren(false);
            footer.setClipToPadding(false);
            footer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            host.addView(footer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            lp.setFitInsetsTypes(0);
            lp.setTitle(OVERLAY_TITLE);
            try {
                WindowManager.LayoutParams.class.getMethod("setTrustedOverlay").invoke(lp);
            } catch (Throwable ignored) {
            }

            wm.addView(host, lp);
            Gen.ownWindow(wm, host);
            initBaseBlur(curtain, false);
            sRootHost = new WeakReference<>(host);
            sUnderBlurView = new WeakReference<>(underBlur);
            sDimView = new WeakReference<>(dim);
            sCurtainView = new WeakReference<>(curtain);
            sCurtainParent = new WeakReference<>(host);
            sWallpaperStage = new WeakReference<>(wallpaperStage);
            sSuperWallpaperView = new WeakReference<>(superWpView);
            sWallpaperView = new WeakReference<>(wpView);
            sFooterSlot = new WeakReference<>(footer);
            return host;
        } catch (Throwable t) {
            Xp.w(TAG + "createOverlayWindow failed: " + t);
            return null;
        }
    }

    private static void syncSuperWallpaperMode(boolean useSuper) {
        TextureView superWp = sSuperWallpaperView != null ? sSuperWallpaperView.get() : null;
        if (useSuper) {
            sSuperWallpaperActive = true;
            if (superWp != null) {
                if (superWp.getVisibility() != View.VISIBLE) {
                    superWp.setVisibility(View.VISIBLE);
                }
                if (!sSuperWallpaperReady && superWp.getAlpha() < 0.01f) {
                    // Keep alpha > 0 while awaiting first frame so HWUI creates SurfaceTexture immediately.
                    superWp.setAlpha(0.01f);
                }
                Surface s = sSuperWallpaperSurface;
                if (s != null && s.isValid() && superWp.getWidth() > 0 && superWp.getHeight() > 0) {
                    HyperPosterCompat.setLockShadeSurface(s, superWp.getWidth(), superWp.getHeight());
                }
            }
            syncWallpaperStageVisibility(sLastFade);
        } else {
            boolean wasActive = sSuperWallpaperActive;
            sSuperWallpaperActive = false;
            sSuperWallpaperReady = false;
            if (wasActive) {
                HyperPosterCompat.onLockShadeProgress(false, 0f, false);
                HyperPosterCompat.setLockShadeSurface(null, 0, 0);
            }
            if (superWp != null) {
                if (superWp.getAlpha() != 0f) superWp.setAlpha(0f);
                if (superWp.getVisibility() != View.GONE) superWp.setVisibility(View.GONE);
            }
        }
    }

    private static boolean updateWallpaperLayerAlphas(float fade) {
        TextureView superWp = sSuperWallpaperView != null ? sSuperWallpaperView.get() : null;
        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        boolean superActive = sSuperWallpaperActive && superWp != null;
        boolean superReady = superActive && sSuperWallpaperReady;
        boolean hasStaticWp = wp != null && wp.getDrawable() != null;
        boolean showStatic = shouldShowStaticFallbackUnderSuperWallpaper(superActive, superReady) && hasStaticWp;

        if (superWp != null) {
            if (superActive) {
                if (superWp.getVisibility() != View.VISIBLE) {
                    superWp.setVisibility(View.VISIBLE);
                }
                // Keep a tiny non-zero alpha before first frame so HWUI attaches SurfaceTexture on Frame 0.
                float targetSuperA = superReady ? fade : Math.max(0.01f, fade);
                if (Math.abs(superWp.getAlpha() - targetSuperA) > 0.001f) {
                    superWp.setAlpha(targetSuperA);
                }
                HyperPosterCompat.onLockShadeSurfaceVisibility(
                        HyperPosterCompat.resolveLockShadeSurfaceVisibility(true, superReady, fade));
            } else {
                if (superWp.getAlpha() != 0f) superWp.setAlpha(0f);
                if (superWp.getVisibility() != View.GONE) superWp.setVisibility(View.GONE);
            }
        }

        if (wp != null) {
            float targetWpA = showStatic ? fade : 0f;
            if (Math.abs(wp.getAlpha() - targetWpA) > 0.001f) {
                wp.setAlpha(targetWpA);
            }
        }

        boolean hasWp = superReady || hasStaticWp;
        syncWallpaperStageVisibility(hasWp ? fade : 0f);
        return hasWp;
    }

    private static void releaseSuperWallpaperSurface() {
        Surface s = sSuperWallpaperSurface;
        sSuperWallpaperSurface = null;
        if (s != null) {
            try {
                s.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void syncWallpaperStageVisibility(float wpAlpha) {
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage == null) return;
        // wallpaperStage permanently holds [superWpView, wpView]; any childCount > 2 is CompatCoverView.
        // Keep stage VISIBLE before the first super-wallpaper frame so HWUI attaches SurfaceTexture,
        // then allow INVISIBLE while alpha==0 so HWUI skips display-list recording of hidden TextureView.
        boolean needsSuperPrime = sSuperWallpaperActive && !sSuperWallpaperReady;
        boolean show = wpAlpha > 0.001f || needsSuperPrime || stage.getChildCount() > 2;
        int want = show ? View.VISIBLE : View.INVISIBLE;
        if (stage.getVisibility() != want) {
            stage.setVisibility(want);
        }
    }

    private static void removeWallpaperStage(FrameLayout stage) {
        sWallpaperStage = null;
        sSuperWallpaperView = null;
        sWallpaperView = null;
        sSuperWallpaperActive = false;
        sSuperWallpaperReady = false;
        releaseSuperWallpaperSurface();
        if (stage == null) return;
        try {
            ViewParent p = stage.getParent();
            if (p instanceof ViewGroup) {
                ((ViewGroup) p).removeView(stage);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateClassicBlurFrame(
            Context ctx,
            LockShadeConfig cfg,
            float clampedP,
            float rootHeight,
            float sf,
            float wallpaperAlpha
    ) {
        int h = Math.max(1, Math.round(rootHeight));
        int revealY = LockShadeState.classicRevealBottomPx(clampedP, h);
        float fade = LockShadeState.clamp01(wallpaperAlpha) * sf;
        sLastFade = fade;
        sLastCurtainAlpha = sf;
        sLastUnderBlurScale = 0f;

        // Classic style never blurs or dims the desktop outside [0, revealY].
        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under != null && (!sUnderBlurIdle || under.getVisibility() != View.GONE)) {
            resetUnderBlurIdle(under);
        }
        syncDimView(sDimView != null ? sDimView.get() : null, 0f);

        // Clipped stationary wallpaper stage aligned to revealY with optional transitional blur.
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        boolean hasWp = updateWallpaperLayerAlphas(fade);
        if (stage != null) {
            if (stage.getTranslationY() != 0f) {
                stage.setTranslationY(0f);
            }
            int clipW = stage.getWidth();
            if (clipW <= 0 && ctx != null) {
                try {
                    clipW = ctx.getResources().getDisplayMetrics().widthPixels;
                } catch (Throwable ignored) {
                }
            }
            if (clipW <= 0) clipW = 4096;
            if (!sClassicClipApplied
                    || sClassicClipRect.right != clipW
                    || sClassicClipRect.bottom != revealY) {
                sClassicClipRect.set(0, 0, clipW, revealY);
                stage.setClipBounds(sClassicClipRect);
                sClassicClipApplied = true;
            }
            float wpBlurPx = stage.getVisibility() == View.VISIBLE
                    ? LockShadeState.classicWallpaperBlurRadius(
                            clampedP, cfg.classicWallpaperBlurRadius, sf)
                    : 0f;
            applyWallpaperBlur(stage, wpBlurPx);
        }

        // Unrounded HyperOS native MiBlurCompat curtain covering [0, revealY].
        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            int blurPx = LockShadeState.classicDesktopBlurRadius(
                    clampedP, cfg.classicDesktopBlurRadius, sf);
            boolean occludedByWallpaper = hasWp && fade >= 0.999f;
            if (revealY <= 0 || blurPx <= 0 || occludedByWallpaper) {
                if (curtain.getAlpha() != 0f) curtain.setAlpha(0f);
                if (!"idle".equals(sLastMaterialSig)) {
                    resetCurtainIdle(curtain);
                }
                if (curtain.getVisibility() != View.GONE) {
                    curtain.setVisibility(View.GONE);
                }
                return;
            }
            if (curtain.getVisibility() != View.VISIBLE) {
                curtain.setVisibility(View.VISIBLE);
            }
            if (sCurtainManagedBottom >= 0) {
                sCurtainManagedBottom = -1;
                sCurtainOutlineCornerPx = -1f;
                restoreCurtainFullHeight(curtain);
            }
            float curtainTy = (float) (revealY - h);
            if (Math.abs(curtain.getTranslationY() - curtainTy) > 0.25f) {
                curtain.setTranslationY(curtainTy);
            }
            if (Math.abs(curtain.getAlpha() - sf) > 0.001f) {
                curtain.setAlpha(sf);
            }
            if (Math.abs(sCurtainCornerPx) > 0.5f) {
                sCurtainCornerPx = 0f;
                updateCurtainCorners(curtain, 0f);
            }
            applyClassicCurtainBlur(curtain, blurPx);
        }
    }

    private static void updateClassicSwitchFrame(
            LockShadeConfig cfg,
            float clampedP,
            float sf,
            float wallpaperAlpha
    ) {
        float fade = LockShadeState.clamp01(wallpaperAlpha) * sf;
        sLastFade = fade;
        sLastCurtainAlpha = sf;
        sLastUnderBlurScale = 0f;

        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under != null && (!sUnderBlurIdle || under.getVisibility() != View.GONE)) {
            resetUnderBlurIdle(under);
        }
        syncDimView(sDimView != null ? sDimView.get() : null, 0f);

        boolean hasWp = updateWallpaperLayerAlphas(fade);
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage != null) {
            float wpBlurPx = stage.getVisibility() == View.VISIBLE
                    ? LockShadeState.classicWallpaperBlurRadius(
                            clampedP, cfg.classicWallpaperBlurRadius, sf)
                    : 0f;
            applyWallpaperBlur(stage, wpBlurPx);
        }

        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            int blurPx = LockShadeState.classicDesktopBlurRadius(
                    clampedP, cfg.classicDesktopBlurRadius, sf);
            if (blurPx <= 0 || (hasWp && fade >= 0.999f)) {
                if (curtain.getAlpha() != 0f) curtain.setAlpha(0f);
                if (curtain.getVisibility() != View.GONE) {
                    curtain.setVisibility(View.GONE);
                }
            } else {
                if (curtain.getVisibility() != View.VISIBLE) {
                    curtain.setVisibility(View.VISIBLE);
                }
                if (Math.abs(curtain.getAlpha() - sf) > 0.001f) {
                    curtain.setAlpha(sf);
                }
                applyClassicCurtainBlur(curtain, blurPx);
            }
        }
    }

    private static void applyClassicCurtainBlur(View curtain, int blurPx) {
        if (curtain == null) return;
        resolveViewBlurMethods();
        if (!sClassicCurtainStaticApplied) {
            sClassicCurtainStaticApplied = true;
            sCurtainStaticApplied = false;
            sCurtainGlassOk = false;
            sLastMaterialSig = "classic";
            LockShadeMaterial.enterOwnMaterial();
            try {
                HyperLightSfgBridge.clearManaged(curtain);
                invoke(sSetPassWindowBlur, curtain, Boolean.TRUE);
                applyBlurMode(curtain, 1);
                invoke(sClearMiBgBlendColor, curtain);
                applyMaterialType(curtain, 0, 0);
                applyGlassParams(curtain, null);
                invoke(sDisableContainBelow, curtain, Boolean.TRUE);
                invoke(sSetBlurScaleRatio, curtain, 0f);
                applyBlurRadius(curtain, blurPx);
                sLastCurtainBlurPx = blurPx;
                sLastCurtainScaleQ = 0;
            } finally {
                LockShadeMaterial.exitOwnMaterial();
            }
            return;
        }
        if (blurPx != sLastCurtainBlurPx || !"classic".equals(sLastMaterialSig)) {
            sLastMaterialSig = "classic";
            LockShadeMaterial.enterOwnMaterial();
            try {
                applyBlurRadius(curtain, blurPx);
                sLastCurtainBlurPx = blurPx;
            } finally {
                LockShadeMaterial.exitOwnMaterial();
            }
        }
    }

    private static void syncDimView(View dim, float alpha) {
        if (dim == null) return;
        if (alpha <= 0.001f) {
            if (dim.getAlpha() != 0f) dim.setAlpha(0f);
            if (dim.getVisibility() != View.INVISIBLE) dim.setVisibility(View.INVISIBLE);
        } else {
            if (dim.getVisibility() != View.VISIBLE) dim.setVisibility(View.VISIBLE);
            if (Math.abs(dim.getAlpha() - alpha) > 0.001f) dim.setAlpha(alpha);
        }
    }

    /** Quantizes Classic-mode wallpaper blur to 2px steps (0 when < 0.5px) for RenderEffect reuse. */
    public static int quantizeWallpaperBlurPx(float blurPx) {
        if (!Float.isFinite(blurPx) || blurPx < 0.5f) return 0;
        return Math.max(2, Math.round(blurPx / 2f) * 2);
    }

    private static void applyWallpaperBlur(View stage, float blurPx) {
        if (stage == null || Build.VERSION.SDK_INT < 31) return;
        int quantized = stage.getVisibility() == View.VISIBLE ? quantizeWallpaperBlurPx(blurPx) : 0;
        if (sSuperWallpaperActive && quantized > 0) {
            // Coarser 4px quantization on live 120Hz TextureView halves RenderEffect re-uploads.
            quantized = Math.max(4, Math.round(quantized / 4f) * 4);
        }
        if (sLastWallpaperBlurPx == quantized) return;
        sLastWallpaperBlurPx = quantized;
        try {
            if (quantized <= 0) {
                stage.setRenderEffect(null);
            } else {
                RenderEffect effect = sWallpaperBlurCache.get(quantized);
                if (effect == null) {
                    effect = RenderEffect.createBlurEffect(
                            quantized, quantized, Shader.TileMode.CLAMP);
                    if (sWallpaperBlurCache.size() < WALLPAPER_BLUR_CACHE_MAX) {
                        sWallpaperBlurCache.put(quantized, effect);
                    }
                }
                stage.setRenderEffect(effect);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void clearClassicStageEffects(View stage) {
        if (stage == null) return;
        if (sClassicClipApplied) {
            sClassicClipApplied = false;
            try {
                stage.setClipBounds(null);
            } catch (Throwable ignored) {
            }
        }
        if (sLastWallpaperBlurPx > 0) {
            sLastWallpaperBlurPx = 0;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    stage.setRenderEffect(null);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Preserves {@link #sCurtainManagedBottom} across host relayouts in Soft Glass mode. */
    private static final class BackdropHostLayout extends FrameLayout {
        BackdropHostLayout(Context context) {
            super(context);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            View curtain = sCurtainView != null ? sCurtainView.get() : null;
            if (curtain == null || curtain.getParent() != this) return;
            int managed = resolveCurtainLayoutBottomPx(sCurtainManagedBottom, bottom - top);
            if (managed < 0) return;
            if (curtain.getTop() != 0) curtain.setTop(0);
            if (curtain.getBottom() != managed) curtain.setBottom(managed);
        }
    }

    private static void restoreCurtainFullHeight(View curtain) {
        if (curtain == null) return;
        FrameLayout host = sRootHost != null ? sRootHost.get() : null;
        int hostH = host != null ? host.getHeight() : 0;
        if (hostH > 0) {
            if (curtain.getTop() != 0) curtain.setTop(0);
            if (curtain.getBottom() != hostH) curtain.setBottom(hostH);
        }
        curtain.invalidateOutline();
    }

    private static void updateCurtainBounds(View curtain, int targetBottomPx, float cornerPx) {
        if (curtain == null) return;
        int clampedBottom = Math.max(0, targetBottomPx);
        FrameLayout host = sRootHost != null ? sRootHost.get() : null;
        int hostH = host != null ? host.getHeight() : 0;
        int effH = hostH > 0 ? resolveCurtainLayoutBottomPx(clampedBottom, hostH) : clampedBottom;
        boolean bottomChanged = sCurtainManagedBottom != clampedBottom || curtain.getBottom() != effH;
        boolean cornerChanged = Math.abs(sCurtainCornerPx - cornerPx) > 0.5f;
        sCurtainManagedBottom = clampedBottom;
        sCurtainCornerPx = cornerPx;
        if (curtain.getTop() != 0) {
            curtain.setTop(0);
        }
        if (curtain.getBottom() != effH) {
            curtain.setBottom(effH);
        }
        int w = curtain.getWidth();
        if (w <= 0 && host != null) {
            w = host.getWidth();
        }
        float effCorner = w > 0 && effH > 0 ? clampCurtainCornerPx(cornerPx, w, effH) : cornerPx;
        boolean outlineCornerChanged = Math.abs(sCurtainOutlineCornerPx - effCorner) > 0.5f;
        if (outlineCornerChanged) {
            sCurtainOutlineCornerPx = effCorner;
            applyCurtainDrawableCorners(curtain, effCorner);
            curtain.setClipToOutline(effCorner > 0.5f);
        }
        if (bottomChanged || cornerChanged || outlineCornerChanged) {
            curtain.invalidateOutline();
        }
    }

    private static void applyCurtainDrawableCorners(View curtain, float cornerPx) {
        Drawable bg = curtain.getBackground();
        if (bg instanceof GradientDrawable) {
            for (int i = 0; i < 8; i++) {
                sCurtainRadii[i] = cornerPx;
            }
            ((GradientDrawable) bg).setCornerRadii(sCurtainRadii);
        }
    }

    private static void updateCurtainCorners(View curtain, float cornerPx) {
        applyCurtainDrawableCorners(curtain, cornerPx);
        curtain.setClipToOutline(cornerPx > 0.5f);
        curtain.invalidateOutline();
    }

    private static void removeCurtainView(View curtain) {
        if (curtain != null && sCurtainLayoutListener != null) {
            Gen.unlayoutChange(curtain, sCurtainLayoutListener);
            sCurtainLayoutListener = null;
        }
        sCurtainView = null;
        sCurtainParent = null;
        if (curtain == null) return;
        try {
            clearViewEffects(curtain);
            ViewParent p = curtain.getParent();
            if (p instanceof ViewGroup) {
                ((ViewGroup) p).removeView(curtain);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void removeHostWindow(FrameLayout host) {
        sRootHost = null;
        sUnderBlurView = null;
        sDimView = null;
        sCurtainView = null;
        sCurtainParent = null;
        sWallpaperStage = null;
        sSuperWallpaperView = null;
        sWallpaperView = null;
        sSuperWallpaperActive = false;
        sSuperWallpaperReady = false;
        releaseSuperWallpaperSurface();
        sFooterSlot = null;
        try {
            WindowManager wm = (WindowManager) host.getContext().getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && host.isAttachedToWindow()) {
                wm.removeViewImmediate(host);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void retire() {
        hide(true);
        sWallpaperBlurCache.clear();
        LockShadeWallpaper.retire();
        sDepthHidden = false;
    }

    private static void clearViewEffects(View v) {
        if (v == null) return;
        resolveViewBlurMethods();
        LockShadeMaterial.enterOwnMaterial();
        try {
            HyperLightSfgBridge.clearManaged(v);
            invoke(sClearMiBgBlendColor, v);
            invoke(sSetMiViewBlurMode, v, 0);
            invoke(sSetMiBgBlurMode, v, 0);
            invoke(sSetMiBgBlurRadius, v, 0);
            invoke(sSetMiViewMaterialType, v, 0);
            invoke(sSetMiGlass, v, (Object) null);
            invoke(sSetBlurScaleRatio, v, 0f);
            invoke(sSetPassWindowBlur, v, Boolean.FALSE);
            invoke(sDisableContainBelow, v, Boolean.FALSE);
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    v.setRenderEffect((RenderEffect) null);
                } catch (Throwable ignored) {
                }
            }
        } finally {
            LockShadeMaterial.exitOwnMaterial();
        }
    }

    private static void resolveViewBlurMethods() {
        if (sViewMethodsResolved) return;
        sViewMethodsResolved = true;
        sSetMiViewBlurMode = findViewMethod("setMiViewBlurMode", int.class);
        sSetMiBgBlurMode = findViewMethod("setMiBackgroundBlurMode", int.class);
        sSetMiBgBlurRadius = findViewMethod("setMiBackgroundBlurRadius", int.class);
        sClearMiBgBlendColor = findViewMethod("clearMiBackgroundBlendColor");
        sDisableContainBelow = findViewMethod("disableMiBackgroundContainBelow", boolean.class);
        sSetPassWindowBlur = findViewMethod("setPassWindowBlurEnabled", boolean.class);
        sSetBlurScaleRatio = findViewMethod("setMiBackgroundBlurScaleRatio", float.class);
        sSetMiGlass = findViewMethod("setMiGlass", float[].class);
        sSetMiGlassBlurRadius = findViewMethod("setMiGlassBlurRadius", int.class, int.class);
        sSetMiGlassSdfMaxSize = findViewMethod("setMiGlassSdfMaxSize", float.class, float.class);
        sSetMiViewMaterialType = findViewMethod("setMiViewMaterialType", int.class);
    }

    private static Method findViewMethod(String name, Class<?>... params) {
        try {
            Method m = View.class.getMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void invoke(Method m, View target, Object... args) {
        if (m == null || target == null) return;
        try {
            m.invoke(target, args);
        } catch (Throwable ignored) {
        }
    }

    private static boolean readLightWallpaperCached() {
        long now = SystemClock.uptimeMillis();
        if (sCachedLightWpAtMs != 0L && (now - sCachedLightWpAtMs) < LIGHT_WP_CACHE_TTL_MS) {
            return sCachedLightWpVal;
        }
        boolean val = LockShadeMaterial.isLightWallpaperFromInteractor();
        sCachedLightWpVal = val;
        sCachedLightWpAtMs = now;
        return val;
    }

    private static float resolveCornerPx(Context ctx, float panelDeviceRadius) {
        if (panelDeviceRadius > 1f) return panelDeviceRadius;
        if (sDeviceCornerPx > 1f) return sDeviceCornerPx;
        if (sCachedResolvedCornerPx > 0f && sCachedResolvedCornerDevice == panelDeviceRadius) {
            return sCachedResolvedCornerPx;
        }
        float resolved = dpToPx(ctx, 28);
        sCachedResolvedCornerDevice = panelDeviceRadius;
        sCachedResolvedCornerPx = resolved;
        return resolved;
    }

    private static int dpToPx(Context ctx, int dp) {
        float density = 3f;
        try {
            if (ctx != null) density = ctx.getResources().getDisplayMetrics().density;
        } catch (Throwable ignored) {
        }
        return Math.max(0, Math.round(dp * density));
    }
}
