package com.os4.musiccover.shade;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.os4.musiccover.Gen;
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
    private static WeakReference<ImageView> sWallpaperView;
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
    private static volatile String sLastMaterialSig = "";
    private static volatile String sLastUnderBlurSig = "";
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
    private static boolean sCurtainGlassOk;
    private static int sLastCurtainScaleQ = Integer.MIN_VALUE;
    private static int sLastCurtainBlurPx = -1;
    private static boolean sUnderBlurBaseApplied;
    private static int sLastUnderBlurRadiusPx = -1;
    private static int sLastUnderBlurScaleQ = Integer.MIN_VALUE;
    private static boolean sClassicCurtainStaticApplied;
    private static final Rect sClassicClipRect = new Rect();
    private static boolean sClassicClipApplied;
    private static float sLastWallpaperBlurPx = -1f;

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

    /** True when the in-window wallpaper stage is mounted above the curtain with a loaded drawable. */
    public static boolean hasOpaqueWallpaperAboveCurtain() {
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        return stage != null && stage.isAttachedToWindow() && wp != null && wp.getDrawable() != null;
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

    public static boolean shouldHideUnderBlur(boolean coverScaleEnabled, int bgBlurRadius, int underRadiusPx) {
        return !coverScaleEnabled || bgBlurRadius <= 0 || underRadiusPx <= 0;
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
        prewarm(ctx, cfg, false);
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
            if (stage.getVisibility() != View.GONE) {
                stage.setVisibility(View.GONE);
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
        if (host == null || !host.isAttachedToWindow()) {
            host = createOverlayWindow(appCtx);
        }
        if (host == null) return;
        host.setVisibility(View.VISIBLE);

        sLastMaterialSig = "";
        sLastUnderBlurSig = "";
        sCurtainStaticApplied = false;
        sClassicCurtainStaticApplied = false;
        sAppliedCoverMaterial = -1;
        sCurtainGlassOk = false;
        sLastCurtainScaleQ = Integer.MIN_VALUE;
        sLastCurtainBlurPx = -1;
        sUnderBlurBaseApplied = false;
        sLastUnderBlurRadiusPx = -1;
        sLastUnderBlurScaleQ = Integer.MIN_VALUE;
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

        final ImageView wpView = sWallpaperView != null ? sWallpaperView.get() : null;
        Drawable d = LockShadeWallpaper.request(appCtx, cfg, landscape, (key, loaded) -> {
            ImageView iv = sWallpaperView != null ? sWallpaperView.get() : null;
            if (iv != null && loaded != null) {
                iv.setImageDrawable(loaded);
                if (sLastFade > 0.001f && iv.getAlpha() < sLastFade) {
                    iv.setAlpha(sLastFade);
                }
                syncWallpaperStageVisibility(sLastFade);
            }
        });
        if (wpView != null && d != null && wpView.getDrawable() != d) {
            wpView.setImageDrawable(d);
            if (sLastFade > 0.001f && wpView.getAlpha() < sLastFade) {
                wpView.setAlpha(sLastFade);
            }
            syncWallpaperStageVisibility(sLastFade);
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
        float curtainTy = -(1f - clampedP) * Math.max(1, rootHeight);
        float cornerPx = resolveCornerPx(ctx, deviceRadiusPx);

        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under != null) {
            int underRadiusPx = (c.coverScaleEnabled && c.bgBlurRadius > 0 && clampedP > 0.01f && sf > 0.01f)
                    ? Math.round((c.bgBlurRadius * clampedP * sf) / 2f) * 2
                    : 0;
            updateUnderBlurFrame(c, under, underRadiusPx, underBlurScale);
        }

        View dim = sDimView != null ? sDimView.get() : null;
        if (dim != null && Math.abs(dim.getAlpha() - dimA) > 0.001f) {
            dim.setAlpha(dimA);
        }

        View curtain = sCurtainView != null ? sCurtainView.get() : null;

        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        if (wp != null) {
            float targetWpA = wp.getDrawable() != null ? fade : 0f;
            if (Math.abs(wp.getAlpha() - targetWpA) > 0.001f) {
                wp.setAlpha(targetWpA);
            }
            syncWallpaperStageVisibility(targetWpA);
        }
        if (curtain != null) {
            if (shouldHideCurtain(curtainA)) {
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
            if (Math.abs(curtain.getTranslationY() - curtainTy) > 0.25f) {
                curtain.setTranslationY(curtainTy);
            }
            if (Math.abs(curtain.getAlpha() - curtainA) > 0.001f) {
                curtain.setAlpha(curtainA);
            }
            if (Math.abs(sCurtainCornerPx - cornerPx) > 0.5f) {
                sCurtainCornerPx = cornerPx;
                updateCurtainCorners(curtain, cornerPx);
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

        View dim = sDimView != null ? sDimView.get() : null;
        if (dim != null && Math.abs(dim.getAlpha() - dimA) > 0.001f) {
            dim.setAlpha(dimA);
        }

        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        if (wp != null) {
            float targetWpA = wp.getDrawable() != null ? fade : 0f;
            if (Math.abs(wp.getAlpha() - targetWpA) > 0.001f) {
                wp.setAlpha(targetWpA);
            }
            syncWallpaperStageVisibility(targetWpA);
        }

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
        sLastMaterialSig = "";
        sLastUnderBlurSig = "";
        sCurtainStaticApplied = false;
        sClassicCurtainStaticApplied = false;
        sAppliedCoverMaterial = -1;
        sCurtainGlassOk = false;
        sLastCurtainScaleQ = Integer.MIN_VALUE;
        sLastCurtainBlurPx = -1;
        sUnderBlurBaseApplied = false;
        sLastUnderBlurRadiusPx = -1;
        sLastUnderBlurScaleQ = Integer.MIN_VALUE;
        sLastFade = 0f;
        sLastCurtainAlpha = 0f;
        sLastUnderBlurScale = 0f;
        sLastCfg = null;

        View under = sUnderBlurView != null ? sUnderBlurView.get() : null;
        if (under != null) {
            under.setAlpha(1f);
            if (destroyWindow) {
                under.setVisibility(View.GONE);
                clearViewEffects(under);
            } else {
                resetUnderBlurIdle(under);
            }
        }

        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        if (wp != null) {
            wp.setAlpha(0f);
        }

        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage != null) {
            clearClassicStageEffects(stage);
            stage.setVisibility(View.GONE);
            if (destroyWindow) {
                removeWallpaperStage(stage);
            }
        }

        View dim = sDimView != null ? sDimView.get() : null;
        if (dim != null) dim.setAlpha(0f);

        View curtain = sCurtainView != null ? sCurtainView.get() : null;
        if (curtain != null) {
            curtain.setAlpha(0f);
            curtain.setTranslationY(0f);
            curtain.setVisibility(View.GONE);
            if (destroyWindow) {
                clearViewEffects(curtain);
                removeCurtainView(curtain);
            } else {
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
        sLastUnderBlurSig = "off";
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
        sLastMaterialSig = "idle";
        sCurtainStaticApplied = false;
        sClassicCurtainStaticApplied = false;
        sAppliedCoverMaterial = -1;
        sCurtainGlassOk = false;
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
        sLastUnderBlurSig = "";
        sUnderBlurBaseApplied = false;
        sLastUnderBlurRadiusPx = -1;
        sLastUnderBlurScaleQ = Integer.MIN_VALUE;
        under.setAlpha(1f);
        if (cfg == null || cfg.usesClassicBlurStyle()
                || shouldHideUnderBlur(cfg.coverScaleEnabled, cfg.bgBlurRadius, 1)) {
            resetUnderBlurIdle(under);
            return;
        }
        under.setVisibility(View.VISIBLE);
        initBaseBlur(under, cfg.coverScaleEnabled);
        sUnderBlurBaseApplied = true;
    }

    private static void updateUnderBlurFrame(
            LockShadeConfig cfg,
            View under,
            int radiusPx,
            float blurScale
    ) {
        if (shouldHideUnderBlur(cfg.coverScaleEnabled, cfg.bgBlurRadius, radiusPx)) {
            if (!"off".equals(sLastUnderBlurSig) || under.getVisibility() != View.GONE) {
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
        if (sUnderBlurBaseApplied && radiusPx == sLastUnderBlurRadiusPx && scaleQ == sLastUnderBlurScaleQ) {
            return;
        }
        sLastUnderBlurSig = radiusPx + ":" + cfg.coverScaleEnabled + ":" + scaleQ;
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
        boolean staticMatch = sCurtainStaticApplied
                && sAppliedCoverMaterial == cfg.coverMaterial
                && sAppliedBaseBlurPx == baseBlurPx
                && sAppliedGlassBlurPx == glassBlurPx
                && sAppliedCoverScale == cfg.coverScaleEnabled
                && sAppliedRefractionQ == refractionQ;

        if (!staticMatch) {
            // Static material setup (including 42-float MiGlassCompat params) runs once per session/config change.
            sCurtainStaticApplied = true;
            sAppliedCoverMaterial = cfg.coverMaterial;
            sAppliedBaseBlurPx = baseBlurPx;
            sAppliedGlassBlurPx = glassBlurPx;
            sAppliedCoverScale = cfg.coverScaleEnabled;
            sAppliedRefractionQ = refractionQ;
            sLastMaterialSig = "active";
            LockShadeMaterial.enterOwnMaterial();
            try {
                invoke(sSetPassWindowBlur, curtain, Boolean.TRUE);
                applyBlurMode(curtain, 1);
                invoke(sClearMiBgBlendColor, curtain);
                boolean glassOk = false;
                if (cfg.usesSoftGlass()) {
                    invoke(sSetMiBgBlurRadius, curtain, 0);
                    boolean useSfg = HyperLightSfgBridge.isApiMaterialActive();
                    if (useSfg) {
                        HyperLightSfgBridge.markManaged(curtain);
                    } else {
                        HyperLightSfgBridge.clearManaged(curtain);
                    }
                    try {
                        applyMaterialType(curtain, 1, 1);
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
                                    LockShadeMaterial.isLightWallpaperFromInteractor(),
                                    true);
                        }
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

        boolean needBlur = (!cfg.usesSoftGlass() || !sCurtainGlassOk) && scaledBlurPx != sLastCurtainBlurPx;
        boolean needScale = cfg.coverScaleEnabled && scaleQ != sLastCurtainScaleQ;
        if (!needBlur && !needScale) return;

        LockShadeMaterial.enterOwnMaterial();
        try {
            if (needBlur) {
                int r = cfg.usesSoftGlass()
                        ? (scaledBlurPx > 0 ? scaledBlurPx : Math.max(1, glassBlurPx))
                        : scaledBlurPx;
                applyBlurRadius(curtain, r);
                sLastCurtainBlurPx = scaledBlurPx;
            }
            if (needScale) {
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

            FrameLayout host = new FrameLayout(appCtx);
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
            dim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            host.addView(dim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            float cornerPx = resolveCornerPx(appCtx, sDeviceCornerPx);
            sCurtainCornerPx = cornerPx;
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
            curtain.setClipToOutline(true);
            curtain.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w <= 0 || h <= 0) return;
                    outline.setRoundRect(0, 0, w, h, sCurtainCornerPx);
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
            wallpaperStage.setVisibility(View.GONE);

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
            initBaseBlur(underBlur, false);
            initBaseBlur(curtain, false);
            sRootHost = new WeakReference<>(host);
            sUnderBlurView = new WeakReference<>(underBlur);
            sDimView = new WeakReference<>(dim);
            sCurtainView = new WeakReference<>(curtain);
            sCurtainParent = new WeakReference<>(host);
            sWallpaperStage = new WeakReference<>(wallpaperStage);
            sWallpaperView = new WeakReference<>(wpView);
            sFooterSlot = new WeakReference<>(footer);
            return host;
        } catch (Throwable t) {
            Xp.w(TAG + "createOverlayWindow failed: " + t);
            return null;
        }
    }

    private static void syncWallpaperStageVisibility(float wpAlpha) {
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage == null) return;
        boolean show = wpAlpha > 0.001f || stage.getChildCount() > 1;
        int want = show ? View.VISIBLE : View.GONE;
        if (stage.getVisibility() != want) {
            stage.setVisibility(want);
        }
    }

    private static void removeWallpaperStage(FrameLayout stage) {
        sWallpaperStage = null;
        sWallpaperView = null;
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
        if (under != null && (!"off".equals(sLastUnderBlurSig) || under.getVisibility() != View.GONE)) {
            resetUnderBlurIdle(under);
        }
        View dim = sDimView != null ? sDimView.get() : null;
        if (dim != null && dim.getAlpha() != 0f) {
            dim.setAlpha(0f);
        }

        // Clipped stationary wallpaper stage aligned to revealY with optional transitional blur.
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        boolean hasWp = wp != null && wp.getDrawable() != null;
        if (wp != null) {
            float targetWpA = hasWp ? fade : 0f;
            if (Math.abs(wp.getAlpha() - targetWpA) > 0.001f) {
                wp.setAlpha(targetWpA);
            }
            syncWallpaperStageVisibility(targetWpA);
        }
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
            sClassicClipRect.set(0, 0, clipW, revealY);
            stage.setClipBounds(sClassicClipRect);
            sClassicClipApplied = true;
            float wpBlurPx = LockShadeState.classicWallpaperBlurRadius(
                    clampedP, cfg.classicWallpaperBlurRadius, sf);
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
        if (under != null && (!"off".equals(sLastUnderBlurSig) || under.getVisibility() != View.GONE)) {
            resetUnderBlurIdle(under);
        }
        View dim = sDimView != null ? sDimView.get() : null;
        if (dim != null && dim.getAlpha() != 0f) {
            dim.setAlpha(0f);
        }

        ImageView wp = sWallpaperView != null ? sWallpaperView.get() : null;
        boolean hasWp = wp != null && wp.getDrawable() != null;
        if (wp != null) {
            float targetWpA = hasWp ? fade : 0f;
            if (Math.abs(wp.getAlpha() - targetWpA) > 0.001f) {
                wp.setAlpha(targetWpA);
            }
            syncWallpaperStageVisibility(targetWpA);
        }
        FrameLayout stage = sWallpaperStage != null ? sWallpaperStage.get() : null;
        if (stage != null) {
            float wpBlurPx = LockShadeState.classicWallpaperBlurRadius(
                    clampedP, cfg.classicWallpaperBlurRadius, sf);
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
        if (blurPx != sLastCurtainBlurPx) {
            LockShadeMaterial.enterOwnMaterial();
            try {
                applyBlurRadius(curtain, blurPx);
                sLastCurtainBlurPx = blurPx;
            } finally {
                LockShadeMaterial.exitOwnMaterial();
            }
        }
    }

    private static void applyWallpaperBlur(View stage, float blurPx) {
        if (stage == null || Build.VERSION.SDK_INT < 31) return;
        float clamped = blurPx < 0.5f ? 0f : blurPx;
        if (Math.abs(sLastWallpaperBlurPx - clamped) < 0.25f) return;
        sLastWallpaperBlurPx = clamped;
        try {
            if (clamped <= 0f) {
                stage.setRenderEffect(null);
            } else {
                stage.setRenderEffect(RenderEffect.createBlurEffect(
                        clamped, clamped, Shader.TileMode.CLAMP));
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
        if (sLastWallpaperBlurPx > 0f) {
            sLastWallpaperBlurPx = 0f;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    stage.setRenderEffect(null);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void updateCurtainCorners(View curtain, float cornerPx) {
        Drawable bg = curtain.getBackground();
        if (bg instanceof GradientDrawable) {
            ((GradientDrawable) bg).setCornerRadii(new float[]{
                    cornerPx, cornerPx, cornerPx, cornerPx,
                    cornerPx, cornerPx, cornerPx, cornerPx
            });
        }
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
        sWallpaperView = null;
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
