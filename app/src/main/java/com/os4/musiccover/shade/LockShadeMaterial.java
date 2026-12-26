package com.os4.musiccover.shade;

import android.app.Notification;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.RenderEffect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;
import com.os4.musiccover.material.HyperLightSfgBridge;
import com.os4.musiccover.material.HyperLightSoftGlassClient;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates HyperOS 3 notification container blur and per-row glass/blur materials while the
 * built-in unlocked LockShade is active.
 *
 * <p>Mirrors HyperLight's separation between parent {@code notificationContainer} blur (kept alive
 * after {@code BlurProvider} passes) and child row backgrounds ({@code MiViewBlurMode} +
 * keyguard {@code MiGlass} parameters and blend colors).
 */
public final class LockShadeMaterial {
    public static final int STYLE_NONE = 0;
    public static final int STYLE_BLUR = 1;
    public static final int STYLE_GLASS = 2;
    public static final String HYPERLIGHT_LOCKSCREEN_GLASS_TAG = "hyperlight_lockscreen_blur_background";

    static final int KIND_ROW = 0;
    static final int KIND_MEDIA = 1;
    static final int KIND_FOCUS = 2;
    static final int KIND_COLLAPSE = 3;
    static final int KIND_FOCUS_CUSTOM_BG = 4;

    private static final long SYNC_THROTTLE_MS = 48L;
    private static final float[] FALLBACK_GLASS_PARAMS = {
            0.0f, 2.0f, 0.3f, 0.4f, 0.15f, 1.4f, 0.08f, 0.2f, 0.6f, 1.0f, 0.03f,
            1.0f, 1.0f, 1.0f, 0.15f, 0.15f, 0.4f, 1.2f, 1.0f, 72.0f, 3.8f, 80.0f,
            1000.0f, 1.0f, 0.8f, -0.4f, 0.6f, -0.8f, 1.3f, 0.6f, 0.8f, 1.15f,
            3.0f, 2.4f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f
    };
    private static final float[] FALLBACK_NORMAL_GLASS_PARAMS = {
            0.67f, 0.16f, 0.09f, 0.0f, 0.24f, 1.4f, -0.02f, 0.30f, 0.6f, 1.0f, 0.03f,
            1.0f, 1.0f, 1.0f, 0.10f, 0.2f, 0.3f, 1.0f, 1.0f, 72.0f, 3.8f, 80.0f,
            800.0f, 1.2f, 1.0f, -0.4f, 0.6f, -0.8f, 1.4f, 0.7f, 0.8f, 1.15f,
            4.0f, 2.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f
    };
    private static final float[] FALLBACK_FOCUS_NORMAL_GLASS_PARAMS = {
            0.6f, 0.22f, 0.24f, 0.0f, 0.2f, 1.8f, 0.1f, 0.3f, 0.6f, 1.0f, 0.02f,
            0.06f, 0.06f, 0.06f, 0.70f, 0.2f, 0.3f, 1.0f, 1.0f, 72.0f, 3.8f, 80.0f,
            1200.0f, 1.4f, 1.2f, -0.4f, 0.6f, -0.8f, 1.3f, 0.9f, 1.4f, 1.15f,
            3.0f, 4.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f
    };
    private static final int[] FALLBACK_BLEND_COLORS = {-8289919, 107, -4980992, 106};
    private static final int[] FALLBACK_KEYGUARD_BLENDS = {-7237231, 107, -4326912, 106};
    private static final int[] FALLBACK_UNLOCKED_ROW_BLENDS = {0xff737373, 107, 0xff128f00, 106};
    private static final int[] FALLBACK_UNLOCKED_MEDIA_BLENDS = {
            0xff7a7a7a, 100, 0xff127300, 106, 0x7a000000, 3
    };
    private static final int[] FALLBACK_UNLOCKED_FOCUS_BLENDS = {
            0xff7a7a7a, 107, 0xff127300, 106, 0x7a000000, 3
    };
    private static final int[] FALLBACK_UNLOCKED_COLLAPSE_BLENDS = {0xff818181, 100, 0xff40e000, 106};

    private static final class PendingViewGlass {
        final View view;
        final float[] inParams;
        final PendingViewGlass prev;

        PendingViewGlass(View view, float[] inParams, PendingViewGlass prev) {
            this.view = view;
            this.inParams = inParams;
            this.prev = prev;
        }
    }

    private static final class CachedHlGlass {
        final long sessionGen;
        final float[] params;

        CachedHlGlass(long sessionGen, float[] params) {
            this.sessionGen = sessionGen;
            this.params = params;
        }
    }

    private static final class CachedSfgGlass {
        final long sessionGen;
        final long sfgRev;
        final float[] params;

        CachedSfgGlass(long sessionGen, long sfgRev, float[] params) {
            this.sessionGen = sessionGen;
            this.sfgRev = sfgRev;
            this.params = params;
        }
    }

    public static final int VIEW_GLASS_ALLOW = 0;
    public static final int VIEW_GLASS_RECORD_HL_MODIFIED = 1;
    public static final int VIEW_GLASS_BLOCK_STALE_BYPASS = 2;

    public static final int SFG_VIEW_GLASS_ALLOW = 0;
    public static final int SFG_VIEW_GLASS_BLOCK_STALE = 1;
    public static final int SFG_VIEW_GLASS_TUNE_DIRECT = 2;

    private static final ThreadLocal<Integer> sOwnMaterialDepth = new ThreadLocal<>();
    private static final ThreadLocal<PendingViewGlass> sPendingViewGlass = new ThreadLocal<>();
    private static final WeakHashMap<View, Integer> DRESSED_ROWS = new WeakHashMap<>();
    private static final WeakHashMap<View, Long> LIVE_DRESSED_ROWS = new WeakHashMap<>();
    private static final WeakHashMap<View, CachedHlGlass> HL_LOCKSCREEN_GLASS = new WeakHashMap<>();
    private static final WeakHashMap<View, CachedSfgGlass> SFG_LOCKSCREEN_GLASS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> SFG_MANAGED_ROWS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> PENDING_RESTORE_ROWS = new WeakHashMap<>();
    private static final WeakHashMap<View, String> LAST_EFFECT_NAMES = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> VIEW_IS_NC_CACHE = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> VIEW_IS_TARGET_CACHE = new WeakHashMap<>();
    private static final WeakHashMap<Object, Boolean> BP_IS_NC_CACHE = new WeakHashMap<>();
    private static final ConcurrentHashMap<Integer, String> ID_NAME_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> RES_ID_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Object> LIVE_GLASS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Object> LIVE_BLENDS_CACHE = new ConcurrentHashMap<>();
    private static final Object MISSING_RES_SENTINEL = new Object();
    private static volatile Class<?> sInteractorStyleClass;
    private static volatile Field sInteractorStyleField;
    private static final java.util.Map<String, String[]> KEYGUARD_EFFECT_MAP = buildKeyguardEffectMap();

    private static java.util.Map<String, String[]> buildKeyguardEffectMap() {
        java.util.Map<String, String[]> m = new java.util.HashMap<>();
        m.put("NotificationRowGlassEffect", new String[]{
                "NotificationRowGlassOnKeyguardEffect",
                "NotificationRowGlassOnKeyguardLightWallPaperEffect"});
        m.put("NotificationRowBlurEffect", new String[]{
                "NotificationRowBlurOnKeyguardEffect",
                "NotificationRowBlurOnKeyguardEffect"});
        m.put("HeadsUpNotificationGlassEffect", new String[]{
                "NotificationRowGlassOnKeyguardEffect",
                "NotificationRowGlassOnKeyguardLightWallPaperEffect"});
        m.put("HeadsUpNotificationGlassDarkEffect", new String[]{
                "NotificationRowGlassOnKeyguardEffect",
                "NotificationRowGlassOnKeyguardLightWallPaperEffect"});
        m.put("HeadsUpNotificationBlurEffect", new String[]{
                "NotificationRowBlurOnKeyguardEffect",
                "NotificationRowBlurOnKeyguardEffect"});
        m.put("FocusNotificationGlassEffect", new String[]{
                "FocusNotificationGlassOnKeyguardEffect",
                "FocusNotificationGlassOnKeyguardLightWallPaperEffect"});
        m.put("FocusNotificationBlurEffect", new String[]{
                "FocusNotificationBlurOnKeyguardEffect",
                "FocusNotificationBlurOnKeyguardEffect"});
        m.put("MediaViewGlassEffect", new String[]{
                "MediaViewGlassOnKeyguardEffect",
                "MediaViewGlassOnKeyguardLightWallPaperEffect"});
        m.put("MediaViewBlurEffect", new String[]{
                "MediaViewBlurOnKeyguardEffect",
                "MediaViewBlurOnKeyguardEffect"});
        m.put("GroupCollapseButtonGlassEffect", new String[]{
                "GroupCollapseButtonGlassOnKeyguardEffect",
                "GroupCollapseButtonGlassOnKeyguardLightWallPaperEffect"});
        return java.util.Collections.unmodifiableMap(m);
    }

    private static WeakReference<Object> sMatInteractor;
    private static WeakReference<View> sBlurContainerView;
    private static WeakReference<View> sLastBlurAppliedView;
    private static boolean sHasLastContainerBlurSig;
    private static int sLastBlurEffRadius;
    private static int sLastBlurEffSmall;
    private static int sLastBlurEffBig;
    private static boolean sLastBlurHasNotifUtil;
    private static boolean sLastBlurUseSfg;
    private static long sLastBlurSfgRev;
    private static long sLastContainerBlurVerifiedMs;
    private static final long CONTAINER_BLUR_VERIFY_TTL_MS = 250L;
    private static boolean sHasSavedContainerForceSDFT;
    private static boolean sSavedContainerForceSDFT;
    private static boolean sContainerBlurDirty;

    private static volatile int sObservedViewBlurMode = 1;
    private static volatile int sInferredMaterialStyle = -1;
    private static volatile int sObservedContainerMaxRadius = -1;
    private static volatile boolean sObservedContainerMaxFromNc;
    private static volatile int sObservedSmallBlurMax = -1;
    private static volatile int sObservedBigBlurMax = -1;
    private static volatile long sLastSyncMs;

    private static Class<?> sBpFieldsClass;
    private static Field sBpViewField;
    private static Field sBpMaxRadiusField;
    private static Field sBpSmallMaxField;
    private static Field sBpBigMaxField;
    private static volatile int sDarkGlassCorrections;
    private static volatile int sHlGlassModCount;
    private static volatile int sHlBypassBlocks;
    private static volatile int sSfgBypassBlocks;
    private static volatile int sLastFixCtxNight = -1;
    private static volatile String sLastRowEffect = "";
    private static volatile float sLastCompatGlass0 = Float.NaN;
    private static volatile float sLastCompatGlass1 = Float.NaN;
    private static volatile float sLastViewGlass0 = Float.NaN;
    private static volatile float sLastViewGlass1 = Float.NaN;
    private static volatile float sLastViewGlass34 = Float.NaN;

    private static boolean sCompatResolved;
    private static Method sMiGlassSetCompat;
    private static Method sMiGlassSetRadius;
    private static Method sMiGlassSetMatType;
    private static Method sMiBlurSetViewMode;
    private static Method sMiBlurSetBgMode;
    private static Method sMiBlurSetBgRadius;
    private static Method sMiBlurSetBlends;
    private static Method sNotifUtilApplyContainerBlur;
    private static Method sNotifUtilApplyElementBlend;
    private static Method sMiuiBlurSetWinType;
    private static Field sInteractorViewStateField;
    private static Method sInteractorFixCtxMethod;

    private static boolean sViewMethodsResolved;
    private static Method sSetMiViewBlurMode;
    private static Method sSetMiBgBlurMode;
    private static Method sSetMiBgBlurRadius;
    private static Method sAddMiBgBlendColor;
    private static Method sSetMiBgBlendColors;
    private static Method sClearMiBgBlendColor;
    private static Method sDisableContainBelow;
    private static Method sSetPassWindowBlur;
    private static Method sGetPassWindowBlur;
    private static Method sGetMiBgBlurMode;
    private static Method sGetMiBgBlurRadius;
    private static Method sSetMiGlass;
    private static Method sSetMiGlassBlurRadius;
    private static Method sSetMiGlassSdfMaxSize;
    private static Method sSetMiViewMaterialType;
    private static Method sSetForceSDFT;
    private static Method sGetForceSDFT;

    private static int sResourceUiMode = -1;
    private static float[] sSysGlassParams;
    private static float[] sSysNormalGlassParams;
    private static float[] sSysFocusNormalGlassParams;
    private static int[] sSysShadeBlends;
    private static int[] sSysKeyguardBlends;
    private static int[] sSysUnlockedRowBlends;
    private static int[] sSysUnlockedMediaBlends;
    private static int[] sSysUnlockedFocusBlends;
    private static int[] sSysUnlockedCollapseBlends;
    private static int sSysContainerBlurRadius = -1;
    private static int sSmallGlassBlurMax = -1;
    private static int sBigGlassBlurMax = -1;
    private static int sTransparentBgResId = -1;
    private static int sNormalItemBgResId = -1;

    private LockShadeMaterial() {}

    public static void initCompat(ClassLoader cl) {
        if (cl == null || sCompatResolved) return;
        sCompatResolved = true;
        try {
            Class<?> glassCls = LockShadeReflection.miuiSysui(cl, "util.MiGlassCompat");
            if (glassCls != null) {
                sMiGlassSetCompat = findStaticMethod(glassCls, "setMiGlassCompat", View.class, float[].class);
                sMiGlassSetRadius = findStaticMethod(glassCls, "setMiGlassBlurRadius", View.class, int.class, int.class);
                sMiGlassSetMatType = findStaticMethod(glassCls, "setMiViewMaterialTypeCompat", int.class, View.class);
            }
            Class<?> blurCls = LockShadeReflection.miuiSysui(cl, "util.MiBlurCompat");
            if (blurCls != null) {
                sMiBlurSetViewMode = findStaticMethod(blurCls, "setMiViewBlurModeCompat", int.class, View.class);
                sMiBlurSetBgMode = findStaticMethod(blurCls, "setMiBackgroundBlurModeCompat", int.class, View.class);
                sMiBlurSetBgRadius = findStaticMethod(blurCls, "setMiBackgroundBlurRadiusCompat", int.class, View.class);
                sMiBlurSetBlends = findStaticMethod(blurCls, "setMiBackgroundBlendColors", View.class, int[].class, float.class);
            }
            Class<?> notifUtil = LockShadeReflection.sysui(cl, "statusbar.notification.utils.NotificationUtil");
            if (notifUtil != null) {
                sNotifUtilApplyContainerBlur = findStaticMethod(notifUtil, "applyContainerViewBlur",
                        Context.class, View.class, int.class, int.class, boolean.class);
                sNotifUtilApplyElementBlend = findStaticMethod(notifUtil, "applyElementViewBlend",
                        Context.class, View.class, boolean.class, int.class, int.class, int.class, int.class, boolean.class);
            }
            try {
                Class<?> miuiBlurUtils = Class.forName(
                        String.join(".", "miuix", "core", "util", "MiuiBlurUtils"), false, cl);
                sMiuiBlurSetWinType = findStaticMethod(miuiBlurUtils, "setMiBlurWinType", View.class);
            } catch (Throwable ignored) {
            }
            Class<?> matInt = LockShadeReflection.sysui(
                    cl, "statusbar.notification.style.domain.NotificationMaterialStateInteractor");
            if (matInt != null) {
                try {
                    Field f = matInt.getDeclaredField("materialViewState$delegate");
                    f.setAccessible(true);
                    sInteractorViewStateField = f;
                } catch (Throwable ignored) {
                }
                for (Method m : matInt.getDeclaredMethods()) {
                    if ("getFixUiModeContext".equals(m.getName()) && m.getParameterTypes().length == 2) {
                        m.setAccessible(true);
                        sInteractorFixCtxMethod = m;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Prewarms reflected View material methods and cached SystemUI resources on ACTION_DOWN. */
    public static void prewarm(Context ctx) {
        resolveViewMethods();
        if (ctx != null) {
            loadSystemResources(ctx);
        }
    }

    public static boolean isApplyingOwnMaterial() {
        Integer depth = sOwnMaterialDepth.get();
        return depth != null && depth > 0;
    }

    static void enterOwnMaterial() {
        Integer depth = sOwnMaterialDepth.get();
        sOwnMaterialDepth.set(depth == null ? 1 : depth + 1);
    }

    static void exitOwnMaterial() {
        Integer depth = sOwnMaterialDepth.get();
        if (depth == null || depth <= 1) {
            sOwnMaterialDepth.remove();
        } else {
            sOwnMaterialDepth.set(depth - 1);
        }
    }

    public static void noteMaterialInteractor(Object interactor) {
        sMatInteractor = interactor != null ? new WeakReference<>(interactor) : null;
    }

    public static Object currentMaterialInteractor() {
        return sMatInteractor != null ? sMatInteractor.get() : null;
    }

    /** Pure keyguard-effect target lookup for unlocked OEM ViewEffect names. */
    public static String keyguardEffectForUnlocked(String unlockedSimpleName, boolean lightWallpaper) {
        if (unlockedSimpleName == null) return null;
        String[] pair = KEYGUARD_EFFECT_MAP.get(unlockedSimpleName);
        if (pair == null) return null;
        return lightWallpaper ? pair[1] : pair[0];
    }

    /** Pure policy check: whether to redirect an unlocked OEM ViewEffect to its keyguard variant. */
    public static boolean shouldRedirectUnlockedViewEffect(
            boolean shadeActive,
            boolean realKeyguardLocked,
            boolean lockGlassUnlocked,
            boolean applyingOwnMaterial,
            int redirectDepth,
            String effectSimpleName) {
        return shadeActive
                && !realKeyguardLocked
                && !lockGlassUnlocked
                && !applyingOwnMaterial
                && redirectDepth <= 0
                && keyguardEffectForUnlocked(effectSimpleName, false) != null;
    }

    /** Pure policy check: light-wallpaper lockscreen effects require light uiMode context even when OEM resolved dark. */
    public static boolean shouldUseLightEffectContext(boolean lightWallpaper, boolean ctxIsNight) {
        return lightWallpaper && ctxIsNight;
    }

    /** Resolves an appropriate UiMode Context when redirecting unlocked ViewEffects to keyguard effects. */
    public static Context resolveKeyguardEffectContext(Context ctx, boolean lightWallpaper) {
        if (ctx == null) return null;
        if (sMatInteractor != null && sMatInteractor.get() != null) {
            Context fixed = resolveStyleFixContext(ctx, STYLE_GLASS);
            if (fixed != null) {
                return fixed;
            }
        }
        int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (shouldUseLightEffectContext(lightWallpaper, uiMode == Configuration.UI_MODE_NIGHT_YES)) {
            sLastFixCtxNight = 0;
            return resolveLightColorContext(ctx);
        }
        sLastFixCtxNight = (uiMode == Configuration.UI_MODE_NIGHT_YES) ? 1 : 0;
        return ctx;
    }

    /** Pure policy check: only force dark uiMode fallback when unlocked glass style explicitly asks for it. */
    public static boolean shouldForceDarkFallbackContext(boolean lockGlassUnlocked, int style) {
        return lockGlassUnlocked && style == STYLE_GLASS;
    }

    public static boolean isLightWallpaperFromInteractor() {
        Object mi = sMatInteractor != null ? sMatInteractor.get() : null;
        if (mi == null || sInteractorViewStateField == null) return false;
        try {
            Object lazy = sInteractorViewStateField.get(mi);
            Object flow = lazy != null ? LockShadeReflection.callOrNull(lazy, "getValue") : null;
            Object vs = flow != null ? LockShadeReflection.callOrNull(flow, "getValue") : null;
            return vs != null && LockShadeReflection.getBoolOr(vs, "isLightWallPaper", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void onSystemBlurViewModeObserved(int mode) {
        if (mode == 1) {
            sObservedViewBlurMode = mode;
        }
    }

    public static float[] resolveKeyguardGlassParams(View v) {
        if (v != null) {
            loadSystemResources(v.getContext());
        }
        int kind = v != null ? detectTargetKind(v) : KIND_ROW;
        return resolveGlassParams(kind, false);
    }

    /** Pure glass-param selector exposed for JVM unit tests and runtime callers. */
    public static float[] selectGlassParams(boolean unlocked, int kind,
                                            float[] keyguardParams,
                                            float[] normalParams,
                                            float[] focusNormalParams) {
        if (unlocked) {
            if (kind == KIND_FOCUS) {
                return (focusNormalParams != null
                        ? focusNormalParams : FALLBACK_FOCUS_NORMAL_GLASS_PARAMS).clone();
            }
            return (normalParams != null
                    ? normalParams : FALLBACK_NORMAL_GLASS_PARAMS).clone();
        }
        return (keyguardParams != null ? keyguardParams : FALLBACK_GLASS_PARAMS).clone();
    }

    /** Pure blend-layer selector exposed for JVM unit tests and runtime callers. */
    public static int[] selectBlendColors(boolean unlocked, int style, int kind,
                                          int[] shadeBlends, int[] keyguardBlends,
                                          int[] unlockedRowBlends, int[] unlockedMediaBlends,
                                          int[] unlockedFocusBlends, int[] unlockedCollapseBlends) {
        if (unlocked) {
            if (kind == KIND_MEDIA) {
                return unlockedMediaBlends != null
                        ? unlockedMediaBlends : FALLBACK_UNLOCKED_MEDIA_BLENDS;
            }
            if (kind == KIND_FOCUS) {
                return unlockedFocusBlends != null
                        ? unlockedFocusBlends : FALLBACK_UNLOCKED_FOCUS_BLENDS;
            }
            if (kind == KIND_COLLAPSE) {
                return unlockedCollapseBlends != null
                        ? unlockedCollapseBlends : FALLBACK_UNLOCKED_COLLAPSE_BLENDS;
            }
            return unlockedRowBlends != null
                    ? unlockedRowBlends : FALLBACK_UNLOCKED_ROW_BLENDS;
        }
        if (style == STYLE_BLUR) {
            return keyguardBlends != null
                    ? keyguardBlends
                    : (shadeBlends != null ? shadeBlends : FALLBACK_KEYGUARD_BLENDS);
        }
        return shadeBlends != null ? shadeBlends : FALLBACK_BLEND_COLORS;
    }

    private static float[] resolveGlassParams(int kind, boolean unlocked) {
        return selectGlassParams(
                unlocked, kind, sSysGlassParams, sSysNormalGlassParams, sSysFocusNormalGlassParams);
    }

    private static int[] resolveBlends(int kind, int style, boolean unlocked) {
        return selectBlendColors(
                unlocked, style, kind,
                sSysShadeBlends, sSysKeyguardBlends,
                sSysUnlockedRowBlends, sSysUnlockedMediaBlends,
                sSysUnlockedFocusBlends, sSysUnlockedCollapseBlends);
    }

    public static boolean isNotificationBackgroundView(View v) {
        if (v == null) return false;
        if (v.getClass().getName().contains("IslandNotificationBackgroundView")) return false;
        for (Class<?> c = v.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (c.getName().contains("NotificationBackgroundView")) return true;
        }
        return false;
    }

    public static boolean isIslandBackgroundView(View v) {
        return v != null && v.getClass().getName().contains("IslandNotificationBackgroundView");
    }

    /** Pure policy check: whether HyperLight should treat this target as lockscreen glass during active LockShade. */
    public static boolean shouldTagForHyperLightLockscreenGlass(
            boolean shadeActive, boolean realKeyguardLocked, boolean isMaterialOrIslandTarget) {
        return shouldTagForHyperLightLockscreenGlass(
                shadeActive, realKeyguardLocked, false, isMaterialOrIslandTarget);
    }

    /** Pure policy check respecting the unlocked-glass user preference. */
    public static boolean shouldTagForHyperLightLockscreenGlass(
            boolean shadeActive, boolean realKeyguardLocked, boolean lockGlassUnlocked,
            boolean isMaterialOrIslandTarget) {
        return shadeActive && !realKeyguardLocked && !lockGlassUnlocked && isMaterialOrIslandTarget;
    }

    public static boolean shouldTagForHyperLightLockscreenGlass(View v) {
        if (v == null || !HyperLightSfgBridge.isLegacyCompatActive()) return false;
        boolean active = LockShadeController.isActive();
        boolean locked = Main.realKeyguardLocked();
        return shouldTagForHyperLightLockscreenGlass(
                active, locked, false, isIslandBackgroundView(v) || isNotificationMaterialTarget(v));
    }

    public static boolean shouldCheckMiGlassCompatOverride(View v) {
        return v != null && isNotificationMaterialTarget(v);
    }

    public static boolean isNotificationMaterialTarget(View v) {
        if (v == null) return false;
        Boolean cached = VIEW_IS_TARGET_CACHE.get(v);
        if (cached != null) return cached.booleanValue();
        boolean result = computeIsNotificationMaterialTarget(v);
        if (result || v.isAttachedToWindow()) {
            VIEW_IS_TARGET_CACHE.put(v, Boolean.valueOf(result));
        }
        return result;
    }

    private static boolean computeIsNotificationMaterialTarget(View v) {
        String clsName = v.getClass().getName();
        if (clsName.contains("IslandNotificationBackgroundView")) return false;
        if (isNotificationBackgroundView(v)) return true;
        if (clsName.contains("GroupCollapseButton") || clsName.contains("NotificationBackground")) {
            return true;
        }
        String idName = viewIdName(v);
        if ("collapse_button".equals(idName) || "media_bg".equals(idName)) {
            return true;
        }
        ViewParent p = v.getParent();
        for (int depth = 0; p instanceof View && depth < 4; depth++, p = p.getParent()) {
            String pCls = p.getClass().getName();
            if (pCls.contains("ExpandableNotificationRow")
                    || pCls.contains("MediaHeaderView")
                    || pCls.contains("MediaCarousel")) {
                return true;
            }
        }
        return false;
    }

    public static int currentMaterialStyle() {
        Object mi = sMatInteractor != null ? sMatInteractor.get() : null;
        if (mi != null) {
            int fromInteractor = readMaterialStyleFromInteractor(mi);
            if (fromInteractor >= 0) return fromInteractor;
        }
        if (sInferredMaterialStyle >= 0) {
            return sInferredMaterialStyle;
        }
        return STYLE_GLASS;
    }

    /** Pure policy check: only override MiGlassCompat when unlocked-glass redirect is enabled. */
    public static boolean shouldOverrideMiGlassCompat(boolean lockGlassUnlocked, int targetKind) {
        return lockGlassUnlocked && targetKind != KIND_FOCUS_CUSTOM_BG;
    }

    /** Pure detector for OEM unlocked dark glass arrays (normal 0.67/0.16, focus normal 0.60/0.22). */
    public static boolean looksLikeUnlockedDarkGlassParams(float[] params) {
        return params != null && params.length >= 2 && params[0] >= 0.45f && params[1] <= 0.45f;
    }

    /** Pure policy check: whether dark unlocked glass must be corrected back to bright keyguard glass. */
    public static boolean shouldCorrectDarkGlassToKeyguard(
            boolean lockGlassUnlocked, int targetKind, float[] params) {
        return !lockGlassUnlocked
                && targetKind != KIND_FOCUS_CUSTOM_BG
                && looksLikeUnlockedDarkGlassParams(params);
    }

    /**
     * Pure policy check: only correct OEM unlocked dark glass (0.67/0.16) to keyguard glass before
     * HyperLight runs when the live keyguard resource itself is NOT unified to 0.67/0.16.
     */
    public static boolean shouldCorrectDarkGlassToKeyguard(
            boolean lockGlassUnlocked, int targetKind, float[] inParams, float[] liveKeyguardParams) {
        return shouldCorrectDarkGlassToKeyguard(lockGlassUnlocked, targetKind, inParams)
                && liveKeyguardParams != null
                && !looksLikeUnlockedDarkGlassParams(liveKeyguardParams);
    }

    /** Pure policy check: whether {@code getFixUiModeContext} should treat LockShade as keyguard. */
    public static boolean shouldForceKeyguardFixContext(
            boolean shadeActive, boolean realKeyguardLocked, boolean lockGlassUnlocked,
            Object isShowingKeyguardArg) {
        return shadeActive
                && !realKeyguardLocked
                && !lockGlassUnlocked
                && Boolean.FALSE.equals(isShowingKeyguardArg);
    }

    /**
     * Pure classifier for post-HyperLight {@code View.setMiGlass} invocations during LockShade.
     *
     * <p>When HyperLight transforms an array under our lockscreen tag, it allocates a tuned clone
     * ({@code outParams != inParams}); keep and record it. If HyperLight later replays a cached
     * unlocked-dark array via its re-entry bypass flag ({@code outParams == inParams} and
     * different from the session's recorded HyperLight lockscreen array), block the stale write.
     */
    public static int classifyPostHyperLightViewGlass(
            float[] inParams, float[] outParams,
            long currentSessionGen, long cachedSessionGen, float[] cachedHlParams) {
        if (outParams == null) {
            return VIEW_GLASS_ALLOW;
        }
        if (inParams != null && outParams != inParams) {
            return VIEW_GLASS_RECORD_HL_MODIFIED;
        }
        if (cachedHlParams != null
                && cachedSessionGen == currentSessionGen
                && !java.util.Arrays.equals(outParams, cachedHlParams)) {
            return VIEW_GLASS_BLOCK_STALE_BYPASS;
        }
        return VIEW_GLASS_ALLOW;
    }

    /**
     * Pure classifier for {@code View.setMiGlass} calls during LockShade while SFG API mode is
     * active. HyperLight's SoftGlassMaterialHook replay loops ({@code Lyo2.A}/{@code Lyo2.C}) do
     * not check tag {@code 0x484C5347} on pre-tracked SystemUI notification views and replay
     * unlocked-dark glass via their bypass flag; block any mismatching write once our SFG-tuned
     * array is cached for the current session + revision, and direct-tune any first-time bypass.
     */
    public static int classifySfgViewSetMiGlass(
            float[] inParams,
            long currentSessionGen, long currentSfgRev,
            long cachedSessionGen, long cachedSfgRev, float[] cachedSfgParams) {
        if (inParams == null) {
            return SFG_VIEW_GLASS_ALLOW;
        }
        if (cachedSfgParams != null
                && cachedSessionGen == currentSessionGen
                && cachedSfgRev == currentSfgRev) {
            return java.util.Arrays.equals(inParams, cachedSfgParams)
                    ? SFG_VIEW_GLASS_ALLOW
                    : SFG_VIEW_GLASS_BLOCK_STALE;
        }
        return SFG_VIEW_GLASS_TUNE_DIRECT;
    }

    /**
     * Pure base-parameter selector for SFG API mode: when HyperLight's unify mode is OFF,
     * unlocked dark arrays (0.67/0.16) must be corrected back to bright keyguard params before
     * SFG tuning so {@code Scene.LOCKSCREEN} without the +0.48 unify offset does not turn dark.
     */
    public static float[] selectSfgBaseGlassParams(
            boolean unifyEnabled, int targetKind, float[] inParams, float[] liveKeyguardParams) {
        if (!unifyEnabled
                && shouldCorrectDarkGlassToKeyguard(false, targetKind, inParams, liveKeyguardParams)) {
            return liveKeyguardParams;
        }
        return inParams;
    }

    /** Pure policy check: preserve a row already live-dressed by a keyguard ViewEffect in this session. */
    public static boolean shouldPreserveLiveDressedRow(
            boolean isClear, String effectSimpleName, boolean alreadyLiveDressedThisSession) {
        return !isClear && effectSimpleName == null && alreadyLiveDressedThisSession;
    }

    /** Pure policy check: accept only valid asymmetric glass blur radii (e.g. 44/545), not default 100/100. */
    public static boolean shouldAcceptBlurProviderGlassRadii(int smallMax, int bigMax) {
        return smallMax > 0 && bigMax > 0 && bigMax > smallMax;
    }

    /** Pure policy check: avoid letting full-panel/CC 300px BlurProviders clobber 120px container radius. */
    public static boolean shouldAcceptBlurProviderContainerRadius(
            boolean isNotifContainerView, int maxRadius, int currentObserved) {
        if (maxRadius <= 0) return false;
        if (isNotifContainerView) return true;
        return currentObserved <= 0 || maxRadius < currentObserved;
    }

    public static boolean onMiGlassCompatBefore(View v, Object[] args) {
        if (!LockShadeController.isActive() || isApplyingOwnMaterial() || v == null || args == null) {
            return false;
        }
        if (!isNotificationMaterialTarget(v)) {
            return false;
        }
        int floatIdx = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof float[]) {
                floatIdx = i;
                break;
            }
        }
        if (floatIdx < 0) return false;
        float[] inParams = (float[]) args[floatIdx];
        boolean isBg = isNotificationBackgroundView(v);
        if (isBg && inParams != null && inParams.length >= 2) {
            sLastCompatGlass0 = inParams[0];
            sLastCompatGlass1 = inParams[1];
        }
        int kind = detectTargetKind(v);
        if (HyperLightSfgBridge.isApiMaterialActive()) {
            HyperLightSoftGlassClient.Snapshot snap = HyperLightSfgBridge.snapshot();
            float[] baseParams = resolveSfgBaseGlassParams(v, kind, inParams, snap.unifyEnabled);
            markSfgManagedRow(v);
            float[] tuned = HyperLightSfgBridge.tuneGlassParams(
                    baseParams,
                    HyperLightSoftGlassClient.Scene.LOCKSCREEN,
                    HyperLightSoftGlassClient.Tint.NOTIFICATION,
                    0f,
                    isLightWallpaperFromInteractor(),
                    true);
            SFG_LOCKSCREEN_GLASS.put(
                    v, new CachedSfgGlass(LockShadeController.sessionGen(), snap.revision, tuned.clone()));
            args[floatIdx] = tuned;
            if (isBg && tuned != null && tuned.length >= 2) {
                sLastCompatGlass0 = tuned[0];
                sLastCompatGlass1 = tuned[1];
            }
            return true;
        }
        if (shouldCorrectDarkGlassToKeyguard(false, kind, inParams)) {
            Context fixCtx = resolveStyleFixContext(v.getContext(), currentMaterialStyle());
            float[] live = loadLiveGlassParams(fixCtx, kind, false);
            if (live == null) {
                loadSystemResources(v.getContext());
                live = resolveGlassParams(kind, false);
            }
            if (!shouldCorrectDarkGlassToKeyguard(false, kind, inParams, live)) {
                return false;
            }
            args[floatIdx] = live;
            sDarkGlassCorrections++;
            if (isBg && live != null && live.length >= 2) {
                sLastCompatGlass0 = live[0];
                sLastCompatGlass1 = live[1];
            }
            return true;
        }
        return false;
    }

    private static float[] resolveSfgBaseGlassParams(
            View v, int kind, float[] inParams, boolean unifyEnabled) {
        if (unifyEnabled || !shouldCorrectDarkGlassToKeyguard(false, kind, inParams)) {
            return inParams;
        }
        Context fixCtx = resolveStyleFixContext(v.getContext(), currentMaterialStyle());
        float[] live = loadLiveGlassParams(fixCtx, kind, false);
        if (live == null) {
            loadSystemResources(v.getContext());
            live = resolveGlassParams(kind, false);
        }
        float[] selected = selectSfgBaseGlassParams(false, kind, inParams, live);
        if (selected != inParams) {
            sDarkGlassCorrections++;
        }
        return selected;
    }

    /**
     * Handles {@code View.setMiGlass} at {@code PRIORITY_HIGHEST} during active LockShade in SFG
     * API mode: blocks stale unlocked-dark replays from HyperLight's pre-tracked view maps and
     * tunes any direct {@code View.setMiGlass} calls that bypassed {@code MiGlassCompat}.
     */
    public static int onSfgViewSetMiGlassBefore(View v, Object[] args) {
        if (!HyperLightSfgBridge.isApiMaterialActive()
                || !LockShadeController.isActive()
                || Main.realKeyguardLocked()
                || isApplyingOwnMaterial()
                || v == null
                || args == null
                || !isNotificationMaterialTarget(v)) {
            return SFG_VIEW_GLASS_ALLOW;
        }
        int floatIdx = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof float[]) {
                floatIdx = i;
                break;
            }
        }
        if (floatIdx < 0) {
            SFG_LOCKSCREEN_GLASS.remove(v);
            return SFG_VIEW_GLASS_ALLOW;
        }
        float[] inParams = (float[]) args[floatIdx];
        HyperLightSoftGlassClient.Snapshot snap = HyperLightSfgBridge.snapshot();
        long gen = LockShadeController.sessionGen();
        CachedSfgGlass cached = SFG_LOCKSCREEN_GLASS.get(v);
        int action = classifySfgViewSetMiGlass(
                inParams,
                gen,
                snap.revision,
                cached != null ? cached.sessionGen : -1L,
                cached != null ? cached.sfgRev : Long.MIN_VALUE,
                cached != null ? cached.params : null);
        if (action == SFG_VIEW_GLASS_BLOCK_STALE) {
            sSfgBypassBlocks++;
            return SFG_VIEW_GLASS_BLOCK_STALE;
        }
        if (action == SFG_VIEW_GLASS_TUNE_DIRECT) {
            int kind = detectTargetKind(v);
            float[] baseParams = resolveSfgBaseGlassParams(v, kind, inParams, snap.unifyEnabled);
            markSfgManagedRow(v);
            float[] tuned = HyperLightSfgBridge.tuneGlassParams(
                    baseParams,
                    HyperLightSoftGlassClient.Scene.LOCKSCREEN,
                    HyperLightSoftGlassClient.Tint.NOTIFICATION,
                    0f,
                    isLightWallpaperFromInteractor(),
                    true);
            SFG_LOCKSCREEN_GLASS.put(v, new CachedSfgGlass(gen, snap.revision, tuned.clone()));
            args[floatIdx] = tuned;
            return SFG_VIEW_GLASS_TUNE_DIRECT;
        }
        return SFG_VIEW_GLASS_ALLOW;
    }

    /**
     * Post-hook guard at {@code PRIORITY_LOWEST} for SFG API mode: blocks any unexpected mutation
     * between HIGHEST and LOWEST and records final {@code viewG}/{@code viewG34} telemetry.
     */
    public static boolean shouldBlockPostSfgViewSetMiGlass(View v, List<Object> args) {
        if (!HyperLightSfgBridge.isApiMaterialActive()
                || !LockShadeController.isActive()
                || Main.realKeyguardLocked()
                || v == null
                || !isNotificationMaterialTarget(v)) {
            return false;
        }
        float[] outParams = null;
        if (args != null) {
            for (int i = 0, n = args.size(); i < n; i++) {
                Object a = args.get(i);
                if (a instanceof float[]) {
                    outParams = (float[]) a;
                    break;
                }
            }
        }
        if (outParams == null) {
            SFG_LOCKSCREEN_GLASS.remove(v);
            return false;
        }
        if (!isApplyingOwnMaterial()) {
            HyperLightSoftGlassClient.Snapshot snap = HyperLightSfgBridge.snapshot();
            long gen = LockShadeController.sessionGen();
            CachedSfgGlass cached = SFG_LOCKSCREEN_GLASS.get(v);
            if (cached != null
                    && cached.sessionGen == gen
                    && cached.sfgRev == snap.revision
                    && !java.util.Arrays.equals(outParams, cached.params)) {
                sSfgBypassBlocks++;
                return true;
            }
        }
        recordViewGlassTelemetry(v, outParams);
        return false;
    }

    /**
     * Intercepts {@code NotificationUtil.applyElementViewBlend} during LockShade in SFG API mode
     * so live {@code ViewEffect.apply} passes still receive SFG notification tinting on blend
     * layers after {@code 0x484C5347} isolation causes HyperLight's tint hook to skip the row.
     */
    public static boolean onApplyElementViewBlendBefore(Object[] args) {
        if (!HyperLightSfgBridge.isApiMaterialActive()
                || !LockShadeController.isActive()
                || Main.realKeyguardLocked()
                || isApplyingOwnMaterial()
                || args == null
                || args.length < 4
                || !(args[1] instanceof View)) {
            return false;
        }
        View v = (View) args[1];
        if (!isNotificationMaterialTarget(v)) {
            return false;
        }
        markSfgManagedRow(v);
        HyperLightSoftGlassClient.Snapshot snap = HyperLightSfgBridge.snapshot();
        if (!snap.notificationTint.active) {
            return false;
        }
        if (args.length >= 7 && args[3] instanceof Integer && args[5] instanceof Integer) {
            int raw1 = (Integer) args[3];
            int raw2 = (Integer) args[5];
            int t1 = HyperLightSfgBridge.tuneBlendColor(raw1, HyperLightSoftGlassClient.Tint.NOTIFICATION);
            int t2 = HyperLightSfgBridge.tuneBlendColor(raw2, HyperLightSoftGlassClient.Tint.NOTIFICATION);
            if (t1 != raw1 || t2 != raw2) {
                args[3] = t1;
                args[5] = t2;
                return true;
            }
            return false;
        }
        if (args[3] instanceof int[]) {
            int[] raw = (int[]) args[3];
            int[] tuned = HyperLightSfgBridge.tuneInterleavedBlends(
                    raw, HyperLightSoftGlassClient.Tint.NOTIFICATION);
            if (tuned != raw) {
                args[3] = tuned;
                return true;
            }
        }
        return false;
    }

    public static void beginViewSetMiGlass(View v, float[] inParams) {
        sPendingViewGlass.set(new PendingViewGlass(v, inParams, sPendingViewGlass.get()));
    }

    public static void endViewSetMiGlass() {
        PendingViewGlass cur = sPendingViewGlass.get();
        if (cur == null || cur.prev == null) {
            sPendingViewGlass.remove();
        } else {
            sPendingViewGlass.set(cur.prev);
        }
    }

    public static boolean shouldBlockPostHyperLightViewSetMiGlass(View v, List<Object> args) {
        if (!HyperLightSfgBridge.isLegacyCompatActive()
                || !LockShadeController.isActive()
                || Main.realKeyguardLocked()
                || v == null
                || !isNotificationMaterialTarget(v)) {
            return false;
        }
        float[] outParams = null;
        if (args != null) {
            for (int i = 0, n = args.size(); i < n; i++) {
                Object arg = args.get(i);
                if (arg instanceof float[]) {
                    outParams = (float[]) arg;
                    break;
                }
            }
        }
        return shouldBlockPostHyperLightViewSetMiGlassParams(v, outParams);
    }

    public static boolean shouldBlockPostHyperLightViewSetMiGlass(View v, Object[] args) {
        if (!HyperLightSfgBridge.isLegacyCompatActive()
                || !LockShadeController.isActive()
                || Main.realKeyguardLocked()
                || v == null
                || !isNotificationMaterialTarget(v)) {
            return false;
        }
        float[] outParams = null;
        if (args != null) {
            for (Object arg : args) {
                if (arg instanceof float[]) {
                    outParams = (float[]) arg;
                    break;
                }
            }
        }
        return shouldBlockPostHyperLightViewSetMiGlassParams(v, outParams);
    }

    private static boolean shouldBlockPostHyperLightViewSetMiGlassParams(View v, float[] outParams) {
        if (outParams == null) {
            HL_LOCKSCREEN_GLASS.remove(v);
            return false;
        }
        PendingViewGlass pending = sPendingViewGlass.get();
        float[] inParams = (pending != null && pending.view == v) ? pending.inParams : null;
        long gen = LockShadeController.sessionGen();
        CachedHlGlass cached = HL_LOCKSCREEN_GLASS.get(v);
        int action = classifyPostHyperLightViewGlass(
                inParams,
                outParams,
                gen,
                cached != null ? cached.sessionGen : -1L,
                cached != null ? cached.params : null);
        if (action == VIEW_GLASS_RECORD_HL_MODIFIED) {
            HL_LOCKSCREEN_GLASS.put(v, new CachedHlGlass(gen, outParams.clone()));
            sHlGlassModCount++;
            recordViewGlassTelemetry(v, outParams);
            return false;
        }
        if (action == VIEW_GLASS_BLOCK_STALE_BYPASS) {
            sHlBypassBlocks++;
            return true;
        }
        recordViewGlassTelemetry(v, outParams);
        return false;
    }

    private static void recordViewGlassTelemetry(View v, float[] params) {
        if (!isNotificationBackgroundView(v) || params == null) return;
        if (params.length >= 2) {
            sLastViewGlass0 = params[0];
            sLastViewGlass1 = params[1];
        }
        if (params.length > 34) {
            sLastViewGlass34 = params[34];
        }
    }

    public static void onUnlockedGlassChanged() {
        DRESSED_ROWS.clear();
        LIVE_DRESSED_ROWS.clear();
        HL_LOCKSCREEN_GLASS.clear();
        SFG_LOCKSCREEN_GLASS.clear();
        LIVE_GLASS_CACHE.clear();
        LIVE_BLENDS_CACHE.clear();
        sLastSyncMs = 0L;
        if (!LockShadeController.isActive()) return;
        syncAll(LockShadeController.currentNotificationContainer(),
                LockShadeController.currentNssl(), true);
    }

    /** Re-applies LockShade container and row materials live when SFG API mode or sliders change. */
    public static void onSfgMaterialChanged() {
        if (!HyperLightSfgBridge.isApiMaterialActive()) {
            clearAllSfgManagedRows();
            View nc = sBlurContainerView != null ? sBlurContainerView.get() : null;
            if (nc != null) {
                HyperLightSfgBridge.clearManaged(nc);
            }
        }
        DRESSED_ROWS.clear();
        LIVE_DRESSED_ROWS.clear();
        HL_LOCKSCREEN_GLASS.clear();
        SFG_LOCKSCREEN_GLASS.clear();
        LIVE_GLASS_CACHE.clear();
        LIVE_BLENDS_CACHE.clear();
        sHasLastContainerBlurSig = false;
        sLastContainerBlurVerifiedMs = 0L;
        sLastSyncMs = 0L;
        if (!LockShadeController.isActive()) return;
        syncAll(LockShadeController.currentNotificationContainer(),
                LockShadeController.currentNssl(), true);
    }

    private static void markSfgManagedRow(View v) {
        if (v == null) return;
        HyperLightSfgBridge.markManaged(v);
        SFG_MANAGED_ROWS.put(v, Boolean.TRUE);
    }

    private static void clearSfgManagedRow(View v) {
        if (v == null) return;
        HyperLightSfgBridge.clearManaged(v);
        SFG_MANAGED_ROWS.remove(v);
    }

    private static void clearAllSfgManagedRows() {
        if (!SFG_MANAGED_ROWS.isEmpty()) {
            for (View v : SFG_MANAGED_ROWS.keySet().toArray(new View[0])) {
                HyperLightSfgBridge.clearManaged(v);
            }
            SFG_MANAGED_ROWS.clear();
        }
        if (!DRESSED_ROWS.isEmpty()) {
            for (View v : DRESSED_ROWS.keySet().toArray(new View[0])) {
                HyperLightSfgBridge.clearManaged(v);
            }
        }
    }

    /** Pure policy check: clear pending exit-restore entry once SystemUI natively rebinds an unlocked effect. */
    public static boolean shouldClearPendingRestoreOnNativeEffect(
            boolean shadeActive, boolean applyingOwnMaterial, boolean isClear, String effectSimpleName) {
        return !shadeActive
                && !applyingOwnMaterial
                && !isClear
                && effectSimpleName != null
                && !effectSimpleName.contains("OnKeyguard");
    }

    /** Pure policy check: unlocked shade restore uses normal non-heads-up fix context (false). */
    public static boolean shouldUseKeyguardFixContextMode(boolean forKeyguard) {
        return forKeyguard;
    }

    /** Pure policy check: whether native unlocked shade entry needs an immediate material/blur flush. */
    public static boolean shouldFlushNativeUnlockedShade(
            boolean shadeActive,
            boolean realKeyguardLocked,
            boolean containerBlurDirty,
            int dressedCount,
            int pendingRestoreCount,
            int sfgManagedCount) {
        return !shadeActive
                && !realKeyguardLocked
                && (containerBlurDirty
                        || shouldScheduleRowRestore(dressedCount, pendingRestoreCount, sfgManagedCount));
    }

    public static void onViewEffectMutated(View target, String effectSimpleName, boolean isClear) {
        if (effectSimpleName != null && !isClear) {
            sLastRowEffect = effectSimpleName;
        }
        if (effectSimpleName != null && effectSimpleName.startsWith("NotificationRow")) {
            if (effectSimpleName.contains("Glass")) {
                sInferredMaterialStyle = STYLE_GLASS;
            } else if (effectSimpleName.contains("Blur")) {
                sInferredMaterialStyle = STYLE_BLUR;
            } else if (effectSimpleName.contains("Normal")) {
                sInferredMaterialStyle = STYLE_NONE;
            }
        }
        View matTarget = target != null ? resolveMaterialTarget(target) : null;
        if (target != null && !isClear && effectSimpleName != null) {
            LAST_EFFECT_NAMES.put(target, effectSimpleName);
            if (matTarget != null) {
                LAST_EFFECT_NAMES.put(matTarget, effectSimpleName);
            }
        }
        if (shouldClearPendingRestoreOnNativeEffect(
                LockShadeController.isActive(), isApplyingOwnMaterial(), isClear, effectSimpleName)) {
            if (matTarget != null) {
                DRESSED_ROWS.remove(matTarget);
                PENDING_RESTORE_ROWS.remove(matTarget);
                LIVE_DRESSED_ROWS.remove(matTarget);
                HL_LOCKSCREEN_GLASS.remove(matTarget);
                SFG_LOCKSCREEN_GLASS.remove(matTarget);
            }
            return;
        }
        if (!LockShadeController.isActive() || isApplyingOwnMaterial() || target == null) {
            return;
        }
        long gen = LockShadeController.sessionGen();
        boolean alreadyLiveDressed = matTarget != null
                && Long.valueOf(gen).equals(LIVE_DRESSED_ROWS.get(matTarget));
        if (shouldPreserveLiveDressedRow(isClear, effectSimpleName, alreadyLiveDressed)) {
            View nc = sBlurContainerView != null ? sBlurContainerView.get() : null;
            if (nc == null) nc = LockShadeController.currentNotificationContainer();
            if (nc != null && nc.isAttachedToWindow()) {
                applyNotificationContainerBlur(nc);
            }
            return;
        }
        // SystemUI's ViewEffect (+ HyperLight hooks) already dressed this row live.
        // Only treat it as live-dressed for this session if it was bound on keyguard style.
        boolean keyguardEffect = effectSimpleName != null && effectSimpleName.contains("OnKeyguard");
        if (matTarget != null) {
            DRESSED_ROWS.remove(matTarget);
        }
        if (!isClear && matTarget != null && keyguardEffect) {
            LIVE_DRESSED_ROWS.put(matTarget, gen);
        } else if (matTarget != null) {
            LIVE_DRESSED_ROWS.remove(matTarget);
            if (!isClear && !isApplyingOwnMaterial()) {
                applyRowMaterial(matTarget, true);
            }
        }
        View nc = sBlurContainerView != null ? sBlurContainerView.get() : null;
        if (nc == null) nc = LockShadeController.currentNotificationContainer();
        if (nc != null && nc.isAttachedToWindow()) {
            applyNotificationContainerBlur(nc);
        }
    }

    private static void ensureBlurProviderFields(Object bp) {
        Class<?> cls = bp.getClass();
        if (sBpFieldsClass == cls) return;
        sBpFieldsClass = cls;
        sBpViewField = LockShadeReflection.findField(cls, "view");
        sBpMaxRadiusField = LockShadeReflection.findField(cls, "maxRadius");
        sBpSmallMaxField = LockShadeReflection.findField(cls, "maxGlassSmallBlurRadius");
        sBpBigMaxField = LockShadeReflection.findField(cls, "maxGlassBigBlurRadius");
    }

    /** Fast cached field read for {@code BlurProvider.view} on 120Hz horizontal switch callbacks. */
    public static View getBlurProviderView(Object bp) {
        if (bp == null) return null;
        ensureBlurProviderFields(bp);
        Object viewObj = null;
        Field vf = sBpViewField;
        if (vf != null && vf.getDeclaringClass().isInstance(bp)) {
            try {
                viewObj = vf.get(bp);
            } catch (Throwable ignored) {
            }
        } else {
            viewObj = LockShadeReflection.getObj(bp, "view");
        }
        return viewObj instanceof View ? (View) viewObj : null;
    }

    /** Cached check for whether a resolved {@code BlurProvider} view is {@code notificationContainer}. */
    public static boolean isNotificationContainerView(View v) {
        return isNotificationContainer(v);
    }

    /**
     * Pure policy check: skip re-reflecting {@code BlurProvider} max-radius fields on every 120Hz
     * {@code setBlurRatio} call once valid container/glass radii have been observed, unless
     * {@code updateMaxRadius} explicitly fired or an NC provider hasn't overridden a fallback yet.
     */
    public static boolean shouldSampleBlurProviderRadii(
            String methodName,
            boolean isNotifContainerView,
            int observedContainerMax,
            boolean observedFromNc,
            int observedSmallMax,
            int observedBigMax) {
        if ("updateMaxRadius".equals(methodName)) return true;
        if (observedContainerMax <= 0 || observedSmallMax <= 0 || observedBigMax <= 0) return true;
        return isNotifContainerView && !observedFromNc;
    }

    private static Integer readBpIntField(Object bp, Field f, String fallbackName) {
        if (f != null && f.getDeclaringClass().isInstance(bp)) {
            try {
                return Integer.valueOf(f.getInt(bp));
            } catch (Throwable ignored) {
                try {
                    Object o = f.get(bp);
                    if (o instanceof Number) return Integer.valueOf(((Number) o).intValue());
                } catch (Throwable ignored2) {
                }
            }
        }
        return LockShadeReflection.getInt(bp, fallbackName);
    }

    /** Records BlurProvider max radii even before LockShade opens (e.g. on the real lockscreen). */
    public static void recordBlurProviderRadii(Object bp) {
        if (bp == null) return;
        View v = getBlurProviderView(bp);
        recordBlurProviderRadii(bp, v != null && isNotificationContainer(v), "updateMaxRadius");
    }

    /** Single-pass BlurProvider radii sampler avoiding redundant {@code bp.view} lookups. */
    public static void recordBlurProviderRadii(Object bp, boolean isNcView, String methodName) {
        if (bp == null) return;
        if (!shouldSampleBlurProviderRadii(
                methodName,
                isNcView,
                sObservedContainerMaxRadius,
                sObservedContainerMaxFromNc,
                sObservedSmallBlurMax,
                sObservedBigBlurMax)) {
            return;
        }
        ensureBlurProviderFields(bp);
        Integer maxRad = readBpIntField(bp, sBpMaxRadiusField, "maxRadius");
        if (maxRad != null
                && shouldAcceptBlurProviderContainerRadius(isNcView, maxRad, sObservedContainerMaxRadius)) {
            sObservedContainerMaxRadius = maxRad;
            if (isNcView) sObservedContainerMaxFromNc = true;
        }
        Integer sMax = readBpIntField(bp, sBpSmallMaxField, "maxGlassSmallBlurRadius");
        Integer bMax = readBpIntField(bp, sBpBigMaxField, "maxGlassBigBlurRadius");
        if (sMax != null && bMax != null && shouldAcceptBlurProviderGlassRadii(sMax, bMax)) {
            sObservedSmallBlurMax = sMax;
            sObservedBigBlurMax = bMax;
        }
    }

    public static boolean isBlurProviderForNotificationContainer(Object bp) {
        if (bp == null) return false;
        Boolean cached = BP_IS_NC_CACHE.get(bp);
        if (cached != null) return cached.booleanValue();
        View v = getBlurProviderView(bp);
        if (v == null) return false;
        boolean isNc = isNotificationContainer(v);
        BP_IS_NC_CACHE.put(bp, Boolean.valueOf(isNc));
        return isNc;
    }

    /** Fast check for whether {@code BlurProvider} radii still need to be sampled on this tick. */
    public static boolean needsBlurProviderRadiiSample(boolean isNcView, String methodName) {
        return shouldSampleBlurProviderRadii(
                methodName,
                isNcView,
                sObservedContainerMaxRadius,
                sObservedContainerMaxFromNc,
                sObservedSmallBlurMax,
                sObservedBigBlurMax);
    }

    /** Pure policy check: whether a BlurProvider mutation would zero out notificationContainer blur. */
    public static boolean shouldBlockBlurProviderZeroing(
            boolean shadeActive, boolean isNotifContainer, String methodName, Object firstArg) {
        if (!shadeActive || !isNotifContainer || methodName == null) return false;
        if ("setEnabled".equals(methodName)) {
            return Boolean.FALSE.equals(firstArg);
        }
        if ("setPassBlur".equals(methodName)) {
            return Boolean.FALSE.equals(firstArg);
        }
        if ("setBlurRatio".equals(methodName)) {
            return firstArg instanceof Number && ((Number) firstArg).floatValue() < 0.99f;
        }
        return "applyGlassBlurBlurRatio".equals(methodName);
    }

    /** Pure policy check: verifies live view blur state before allowing cache early-return. */
    public static boolean isContainerBlurLive(int liveRadius, int liveMode, boolean livePassBlur) {
        return liveRadius > 0 && liveMode != 0 && livePassBlur;
    }

    /** Pure policy check: prefers real-lockscreen observed maxRadius over larger shade dimens. */
    public static int selectContainerBlurRadius(int observedMaxRadius, int sysDimenRadius, float density) {
        if (observedMaxRadius > 0) return observedMaxRadius;
        if (sysDimenRadius > 0) return sysDimenRadius;
        return Math.max(40, Math.round(density * 34f));
    }

    public static void onBlurProviderCalled(Object bp) {
        if (bp == null || isApplyingOwnMaterial() || !LockShadeController.isActive()) {
            return;
        }
        View v = getBlurProviderView(bp);
        if (v == null) return;
        boolean isNc = isNotificationContainer(v);
        recordBlurProviderRadii(bp, isNc, null);
        if (isNc) {
            applyNotificationContainerBlur(v, false, true);
        }
    }

    public static void applyNotificationContainerBlur(View nc) {
        applyNotificationContainerBlur(nc, false, true);
    }

    public static void applyNotificationContainerBlur(View nc, boolean force) {
        applyNotificationContainerBlur(nc, force, true);
    }

    public static void applyNotificationContainerBlur(View nc, boolean force, boolean verifyLive) {
        if (nc == null || !nc.isAttachedToWindow()) return;
        sBlurContainerView = new WeakReference<>(nc);
        resolveViewMethods();
        Context ctx = nc.getContext();
        loadSystemResources(ctx);

        float density = 3f;
        try {
            density = nc.getResources().getDisplayMetrics().density;
        } catch (Throwable ignored) {
        }
        // Prefer observed live lockscreen BlurProvider maxRadius (~120px) over 300px fallback dimen.
        int rawRadius = selectContainerBlurRadius(sObservedContainerMaxRadius, sSysContainerBlurRadius, density);
        int smallMax = sObservedSmallBlurMax > 0
                ? sObservedSmallBlurMax
                : (sSmallGlassBlurMax > 0 ? sSmallGlassBlurMax : rawRadius);
        int bigMax = sObservedBigBlurMax > 0
                ? sObservedBigBlurMax
                : (sBigGlassBlurMax > 0 ? sBigGlassBlurMax : Math.max(rawRadius, smallMax));
        boolean useSfg = HyperLightSfgBridge.isApiMaterialActive();
        long sfgRev = useSfg ? HyperLightSfgBridge.snapshot().revision : -1L;
        int effRadius = useSfg ? HyperLightSfgBridge.tuneBackgroundBlurRadius(rawRadius) : rawRadius;
        int effSmall = smallMax;
        int effBig = bigMax;
        if (useSfg) {
            int[] tuned = HyperLightSfgBridge.tuneGlassBlurRadius(smallMax, bigMax);
            effSmall = tuned[0];
            effBig = tuned[1];
        }
        boolean hasNotifUtil = sNotifUtilApplyContainerBlur != null;
        boolean sigMatches = sHasLastContainerBlurSig
                && sLastBlurAppliedView != null
                && sLastBlurAppliedView.get() == nc
                && sLastBlurEffRadius == effRadius
                && sLastBlurEffSmall == effSmall
                && sLastBlurEffBig == effBig
                && sLastBlurHasNotifUtil == hasNotifUtil
                && sLastBlurUseSfg == useSfg
                && sLastBlurSfgRev == sfgRev;
        if (!force && sigMatches) {
            long now = SystemClock.uptimeMillis();
            if (!verifyLive
                    && sLastContainerBlurVerifiedMs != 0L
                    && (now - sLastContainerBlurVerifiedMs) < CONTAINER_BLUR_VERIFY_TTL_MS) {
                return;
            }
            if (isViewContainerBlurLive(nc)) {
                sLastContainerBlurVerifiedMs = now;
                return;
            }
        }
        sLastBlurAppliedView = new WeakReference<>(nc);
        sHasLastContainerBlurSig = true;
        sLastBlurEffRadius = effRadius;
        sLastBlurEffSmall = effSmall;
        sLastBlurEffBig = effBig;
        sLastBlurHasNotifUtil = hasNotifUtil;
        sLastBlurUseSfg = useSfg;
        sLastBlurSfgRev = sfgRev;
        sLastContainerBlurVerifiedMs = SystemClock.uptimeMillis();

        if (!sHasSavedContainerForceSDFT && sGetForceSDFT != null) {
            try {
                Object saved = sGetForceSDFT.invoke(nc);
                if (saved instanceof Boolean) {
                    sSavedContainerForceSDFT = (Boolean) saved;
                    sHasSavedContainerForceSDFT = true;
                }
            } catch (Throwable ignored) {
            }
        }

        sContainerBlurDirty = true;
        enterOwnMaterial();
        try {
            if (useSfg) {
                HyperLightSfgBridge.markManaged(nc);
            } else {
                HyperLightSfgBridge.clearManaged(nc);
            }
            if (!invokeStatic(sNotifUtilApplyContainerBlur, ctx, nc, effRadius, 0, Boolean.FALSE)) {
                if (!invokeStatic(sMiBlurSetBgMode, 1, nc)) {
                    invoke(sSetMiBgBlurMode, nc, 1);
                }
                if (!invokeStatic(sMiBlurSetBgRadius, effRadius, nc)) {
                    invoke(sSetMiBgBlurRadius, nc, effRadius);
                }
            }
            invoke(sSetPassWindowBlur, nc, Boolean.TRUE);
            invoke(sDisableContainBelow, nc, Boolean.FALSE);
            applyGlassBlurRadius(nc, effSmall, effBig);
            invokeStatic(sMiuiBlurSetWinType, nc);
            invoke(sSetForceSDFT, nc, Boolean.TRUE);
        } finally {
            exitOwnMaterial();
        }
    }

    private static boolean isViewContainerBlurLive(View nc) {
        if (nc == null) return false;
        int liveRadius = 1;
        int liveMode = 1;
        boolean livePass = true;
        try {
            if (sGetMiBgBlurRadius != null) {
                Object r = sGetMiBgBlurRadius.invoke(nc);
                if (r instanceof Number) liveRadius = ((Number) r).intValue();
            }
            if (sGetMiBgBlurMode != null) {
                Object m = sGetMiBgBlurMode.invoke(nc);
                if (m instanceof Number) liveMode = ((Number) m).intValue();
            }
            if (sGetPassWindowBlur != null) {
                Object p = sGetPassWindowBlur.invoke(nc);
                if (p instanceof Boolean) livePass = (Boolean) p;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return isContainerBlurLive(liveRadius, liveMode, livePass);
    }

    public static void restoreNotificationContainerBlur(View nc) {
        View target = nc != null ? nc : (sBlurContainerView != null ? sBlurContainerView.get() : null);
        sBlurContainerView = null;
        sLastBlurAppliedView = null;
        sHasLastContainerBlurSig = false;
        sLastContainerBlurVerifiedMs = 0L;
        sContainerBlurDirty = false;
        boolean hadSdft = sHasSavedContainerForceSDFT;
        boolean savedSdft = sSavedContainerForceSDFT;
        sHasSavedContainerForceSDFT = false;
        sSavedContainerForceSDFT = false;
        if (target == null) return;
        resolveViewMethods();
        enterOwnMaterial();
        try {
            HyperLightSfgBridge.clearManaged(target);
            if (hadSdft) {
                invoke(sSetForceSDFT, target, Boolean.valueOf(savedSdft));
            }
            invoke(sDisableContainBelow, target, Boolean.FALSE);
            applyGlassBlurRadius(target, 0, 0);
            if (!invokeStatic(sMiBlurSetBgRadius, 0, target)) {
                invoke(sSetMiBgBlurRadius, target, 0);
            }
            invoke(sSetPassWindowBlur, target, Boolean.FALSE);
            if (!invokeStatic(sMiBlurSetBgMode, 0, target)) {
                invoke(sSetMiBgBlurMode, target, 0);
            }
        } finally {
            exitOwnMaterial();
        }
    }

    public static void syncAll(View notifContainer, View nssl, boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && (now - sLastSyncMs) < SYNC_THROTTLE_MS) {
            return;
        }
        sLastSyncMs = now;
        if (notifContainer != null) {
            applyNotificationContainerBlur(notifContainer, false);
        }
        if (!(nssl instanceof ViewGroup)) return;
        walkAndApplyRows((ViewGroup) nssl, force, 0);
    }

    /** Pure policy check: schedule unlocked restore whenever any row was dressed or SFG-isolated. */
    public static boolean shouldScheduleRowRestore(
            int dressedCount, int pendingRestoreCount, int sfgManagedCount) {
        return dressedCount > 0 || pendingRestoreCount > 0 || sfgManagedCount > 0;
    }

    /**
     * Immediately releases {@code 0x484C5347} external-managed isolation on all touched SystemUI
     * notification rows and container before host teardown runs, so HyperLight resumes native
     * ownership on real lockscreen or unlocked shade without a 32ms blind window or tag leak.
     */
    public static void releaseSfgIsolationOnExit() {
        if (!SFG_MANAGED_ROWS.isEmpty()) {
            for (View v : SFG_MANAGED_ROWS.keySet().toArray(new View[0])) {
                if (v != null) {
                    PENDING_RESTORE_ROWS.put(v, Boolean.TRUE);
                    HyperLightSfgBridge.clearManaged(v);
                }
            }
            SFG_MANAGED_ROWS.clear();
        }
        if (!DRESSED_ROWS.isEmpty()) {
            for (View v : DRESSED_ROWS.keySet().toArray(new View[0])) {
                if (v != null) {
                    HyperLightSfgBridge.clearManaged(v);
                }
            }
        }
        if (!LIVE_DRESSED_ROWS.isEmpty()) {
            for (View v : LIVE_DRESSED_ROWS.keySet().toArray(new View[0])) {
                if (v != null) {
                    PENDING_RESTORE_ROWS.put(v, Boolean.TRUE);
                    HyperLightSfgBridge.clearManaged(v);
                }
            }
        }
        View nc = sBlurContainerView != null ? sBlurContainerView.get() : null;
        if (nc != null) {
            HyperLightSfgBridge.clearManaged(nc);
        }
        SFG_LOCKSCREEN_GLASS.clear();
    }

    /**
     * Safety flush right before SystemUI expands the native unlocked Notification Center (e.g.
     * swiping left from Control Center while {@code topRightCcPull} is enabled). Ensures no
     * stale container blur mode or pending LockShade row material/isolation tag survives into
     * the native shade.
     */
    public static void onNativeUnlockedShadeShow(View notifContainer, View nssl) {
        if (!shouldFlushNativeUnlockedShade(
                LockShadeController.isActive(),
                Main.realKeyguardLocked(),
                sContainerBlurDirty,
                DRESSED_ROWS.size(),
                PENDING_RESTORE_ROWS.size(),
                SFG_MANAGED_ROWS.size())) {
            return;
        }
        if (sContainerBlurDirty) {
            restoreNotificationContainerBlur(notifContainer);
        }
        if (shouldScheduleRowRestore(
                DRESSED_ROWS.size(), PENDING_RESTORE_ROWS.size(), SFG_MANAGED_ROWS.size())) {
            restoreDressedRowsNow();
        }
        if (nssl instanceof ViewGroup) {
            clearStrayExternalManagedTags((ViewGroup) nssl, 0);
        }
    }

    private static void clearStrayExternalManagedTags(ViewGroup vg, int depth) {
        if (vg == null || depth > 8) return;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null) continue;
            if (HyperLightSoftGlassClient.isExternalManaged(child)
                    && isNotificationMaterialTarget(child)) {
                HyperLightSfgBridge.clearManaged(child);
            }
            if (child instanceof ViewGroup) {
                clearStrayExternalManagedTags((ViewGroup) child, depth + 1);
            }
        }
    }

    public static void clearDressedRows() {
        releaseSfgIsolationOnExit();
        DRESSED_ROWS.clear();
        LIVE_DRESSED_ROWS.clear();
        HL_LOCKSCREEN_GLASS.clear();
        SFG_LOCKSCREEN_GLASS.clear();
        PENDING_RESTORE_ROWS.clear();
    }

    public static void scheduleRestoreRowMaterials(long expectedSessionGen) {
        if (!shouldScheduleRowRestore(
                DRESSED_ROWS.size(), PENDING_RESTORE_ROWS.size(), SFG_MANAGED_ROWS.size())) {
            return;
        }
        Gen.postDelayed(() -> {
            if (!Gen.live()
                    || LockShadeController.sessionGen() != expectedSessionGen
                    || LockShadeController.isActive()) {
                return;
            }
            if (Main.realKeyguardLocked() || !Main.sScreenOn) {
                clearDressedRows();
                return;
            }
            restoreDressedRowsNow();
        }, 32L);
    }

    public static void retire() {
        clearAllSfgManagedRows();
        View nc = sBlurContainerView != null ? sBlurContainerView.get() : null;
        if (nc != null) {
            HyperLightSfgBridge.clearManaged(nc);
        }
        DRESSED_ROWS.clear();
        LIVE_DRESSED_ROWS.clear();
        HL_LOCKSCREEN_GLASS.clear();
        SFG_LOCKSCREEN_GLASS.clear();
        PENDING_RESTORE_ROWS.clear();
        VIEW_IS_NC_CACHE.clear();
        VIEW_IS_TARGET_CACHE.clear();
        BP_IS_NC_CACHE.clear();
        ID_NAME_CACHE.clear();
        RES_ID_CACHE.clear();
        LIVE_GLASS_CACHE.clear();
        LIVE_BLENDS_CACHE.clear();
        sInteractorStyleClass = null;
        sInteractorStyleField = null;
        sMatInteractor = null;
        sBlurContainerView = null;
        sLastBlurAppliedView = null;
        sHasLastContainerBlurSig = false;
        sLastContainerBlurVerifiedMs = 0L;
        sObservedContainerMaxFromNc = false;
        sBpFieldsClass = null;
        sBpViewField = null;
        sBpMaxRadiusField = null;
        sBpSmallMaxField = null;
        sBpBigMaxField = null;
        sHasSavedContainerForceSDFT = false;
        sSavedContainerForceSDFT = false;
        sContainerBlurDirty = false;
        sLastSyncMs = 0L;
        sDarkGlassCorrections = 0;
        sHlGlassModCount = 0;
        sHlBypassBlocks = 0;
        sSfgBypassBlocks = 0;
        sLastFixCtxNight = -1;
        sLastRowEffect = "";
        sLastCompatGlass0 = Float.NaN;
        sLastCompatGlass1 = Float.NaN;
        sLastViewGlass0 = Float.NaN;
        sLastViewGlass1 = Float.NaN;
        sLastViewGlass34 = Float.NaN;
    }

    private static void walkAndApplyRows(ViewGroup vg, boolean force, int depth) {
        if (vg == null || depth > 8) return;
        long gen = LockShadeController.sessionGen();
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() == View.GONE) continue;
            if (isNotificationRow(child) || isMediaContainer(child)) {
                View bg = findRowBackground(child);
                if (bg != null) {
                    if (!Long.valueOf(gen).equals(LIVE_DRESSED_ROWS.get(bg))) {
                        applyRowMaterial(bg, force);
                    }
                }
                if (child instanceof ViewGroup) {
                    walkAndApplyRows((ViewGroup) child, force, depth + 1);
                }
                continue;
            }
            String idName = viewIdName(child);
            if ("collapse_button".equals(idName) || "media_bg".equals(idName)) {
                if (!Long.valueOf(gen).equals(LIVE_DRESSED_ROWS.get(child))) {
                    applyRowMaterial(child, force);
                }
                continue;
            }
            if (child instanceof ViewGroup) {
                walkAndApplyRows((ViewGroup) child, force, depth + 1);
            }
        }
    }

    /** Packs row material configuration into a collision-free integer signature (zero String allocs). */
    public static int packRowMaterialSig(int style, int viewMode, int fixUiMode, int kind, int flags) {
        return ((style & 0xF) << 24)
                | ((viewMode & 0xF) << 20)
                | ((fixUiMode & 0xFF) << 12)
                | ((kind & 0xF) << 8)
                | (flags & 0xFF);
    }

    static int packLiveGlassCacheKey(int uiMode, int kind, boolean unlocked) {
        return ((uiMode & 0xFF) << 8) | ((kind & 0xF) << 1) | (unlocked ? 1 : 0);
    }

    static int packLiveBlendsCacheKey(int uiMode, int kind, int style, boolean unlocked) {
        return ((uiMode & 0xFF) << 12) | ((style & 0xF) << 8) | ((kind & 0xF) << 1) | (unlocked ? 1 : 0);
    }

    public static void applyRowMaterial(View bg, boolean force) {
        if (bg == null || !bg.isAttachedToWindow() || bg.getWidth() <= 0 || bg.getHeight() <= 0) {
            return;
        }
        resolveViewMethods();
        loadSystemResources(bg.getContext());

        int style = currentMaterialStyle();
        int viewMode = 1;
        int kind = detectTargetKind(bg);
        Context fixCtx = resolveStyleFixContext(bg.getContext(), style);
        int fixUiMode = fixCtx != null
                ? (fixCtx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                : sResourceUiMode;
        boolean useSfg = LockShadeController.isActive() && HyperLightSfgBridge.isApiMaterialActive();
        int flags = (useSfg ? 1 : 0)
                | (isLightWallpaperFromInteractor() ? 2 : 0)
                | (useSfg ? (((int) (HyperLightSfgBridge.snapshot().revision & 0x3FL)) << 2) : 0);
        int sig = packRowMaterialSig(style, viewMode, fixUiMode, kind, flags);
        Integer prevSig = DRESSED_ROWS.get(bg);
        if (!force && prevSig != null && prevSig.intValue() == sig) {
            return;
        }
        DRESSED_ROWS.put(bg, sig);

        enterOwnMaterial();
        try {
            applyTargetMaterialLocked(bg, kind, style, viewMode, false, fixCtx);
        } finally {
            exitOwnMaterial();
        }
    }

    private static void restoreDressedRowsNow() {
        clearAllSfgManagedRows();
        java.util.LinkedHashSet<View> toRestore = new java.util.LinkedHashSet<>();
        if (!DRESSED_ROWS.isEmpty()) {
            toRestore.addAll(DRESSED_ROWS.keySet());
            DRESSED_ROWS.clear();
        }
        if (!PENDING_RESTORE_ROWS.isEmpty()) {
            toRestore.addAll(PENDING_RESTORE_ROWS.keySet());
            PENDING_RESTORE_ROWS.clear();
        }
        LIVE_DRESSED_ROWS.clear();
        SFG_LOCKSCREEN_GLASS.clear();
        if (toRestore.isEmpty()) return;
        resolveViewMethods();
        int style = currentMaterialStyle();
        int viewMode = 1;
        boolean unlocked = !Main.realKeyguardLocked();
        enterOwnMaterial();
        try {
            for (View bg : toRestore) {
                if (bg == null || !bg.isAttachedToWindow()) continue;
                HyperLightSfgBridge.clearManaged(bg);
                loadSystemResources(bg.getContext());
                Context fixCtx = resolveStyleFixContext(bg.getContext(), style, !unlocked);
                applyTargetMaterialLocked(bg, detectTargetKind(bg), style, viewMode, unlocked, fixCtx);
            }
        } finally {
            exitOwnMaterial();
        }
    }

    private static void applyTargetMaterialLocked(View bg, int kind, int style, int viewMode,
                                                  boolean unlocked, Context fixCtx) {
        if (unlocked && kind == KIND_FOCUS_CUSTOM_BG) {
            return;
        }
        Context effCtx = fixCtx != null ? fixCtx : resolveStyleFixContext(bg.getContext(), style, !unlocked);
        if (style == STYLE_GLASS) {
            int[] liveBlends = loadLiveBlends(effCtx, kind, style, unlocked);
            if (liveBlends == null) liveBlends = resolveBlends(kind, style, unlocked);
            float[] liveGlass = loadLiveGlassParams(effCtx, kind, unlocked);
            if (liveGlass == null) liveGlass = resolveGlassParams(kind, unlocked);

            boolean useSfg = !unlocked && LockShadeController.isActive()
                    && HyperLightSfgBridge.isApiMaterialActive();
            if (useSfg) {
                HyperLightSoftGlassClient.Snapshot snap = HyperLightSfgBridge.snapshot();
                markSfgManagedRow(bg);
                liveBlends = HyperLightSfgBridge.tuneInterleavedBlends(
                        liveBlends, HyperLightSoftGlassClient.Tint.NOTIFICATION);
                liveGlass = HyperLightSfgBridge.tuneGlassParams(
                        liveGlass,
                        HyperLightSoftGlassClient.Scene.LOCKSCREEN,
                        HyperLightSoftGlassClient.Tint.NOTIFICATION,
                        0f,
                        isLightWallpaperFromInteractor(),
                        true);
                SFG_LOCKSCREEN_GLASS.put(
                        bg, new CachedSfgGlass(LockShadeController.sessionGen(), snap.revision, liveGlass.clone()));
            } else {
                clearSfgManagedRow(bg);
                SFG_LOCKSCREEN_GLASS.remove(bg);
            }

            applyMaterialType(bg, 0, 0);
            if (isNotificationBackgroundView(bg)) {
                applyTransparentRowBackground(bg, effCtx);
            }
            if (!applyElementBlendCompat(effCtx, bg, liveBlends)) {
                applyViewBlurModeOnly(bg, viewMode);
            }
            if (useSfg && bg.getWidth() > 0 && bg.getHeight() > 0) {
                invoke(sSetMiGlassSdfMaxSize, bg, (float) bg.getWidth(), (float) bg.getHeight());
            }
            applyGlassParams(bg, liveGlass);
            applyMaterialType(bg, 1, 1);
            invoke(sDisableContainBelow, bg, Boolean.FALSE);
        } else if (style == STYLE_BLUR) {
            int[] liveBlends = loadLiveBlends(effCtx, kind, style, unlocked);
            if (liveBlends == null) liveBlends = resolveBlends(kind, style, unlocked);

            applyMaterialType(bg, 0, 0);
            applyGlassParams(bg, null);
            if (isNotificationBackgroundView(bg)) {
                applyTransparentRowBackground(bg, effCtx);
            }
            if (!applyElementBlendCompat(effCtx, bg, liveBlends)) {
                applyViewBlurModeOnly(bg, viewMode);
            }
            invoke(sDisableContainBelow, bg, Boolean.FALSE);
        } else {
            clearRowViewEffects(bg);
            if (isNotificationBackgroundView(bg)) {
                applyNormalRowBackground(bg);
            }
        }
        bg.invalidate();
    }

    private static void clearRowViewEffects(View v) {
        invoke(sClearMiBgBlendColor, v);
        invoke(sSetMiViewBlurMode, v, 0);
        invoke(sSetMiViewMaterialType, v, 0);
        invoke(sSetMiGlass, v, (Object) null);
        invoke(sDisableContainBelow, v, Boolean.FALSE);
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                v.setRenderEffect((RenderEffect) null);
            } catch (Throwable ignored) {
            }
        }
    }

    private static int readMaterialStyleFromInteractor(Object mi) {
        Object val = null;
        Class<?> cls = mi.getClass();
        Field cachedF = (sInteractorStyleClass == cls) ? sInteractorStyleField : null;
        if (cachedF != null) {
            try {
                val = cachedF.get(mi);
            } catch (Throwable ignored) {
            }
        } else {
            Field f = LockShadeReflection.findField(cls, "materialType");
            if (f == null) f = LockShadeReflection.findField(cls, "mMaterialType");
            if (f == null) f = LockShadeReflection.findField(cls, "materialState");
            sInteractorStyleClass = cls;
            sInteractorStyleField = f;
            if (f != null) {
                try {
                    val = f.get(mi);
                } catch (Throwable ignored) {
                }
            }
        }
        if (val != null) {
            Object flowVal = LockShadeReflection.callOrNull(val, "getValue");
            if (flowVal != null) val = flowVal;
        }
        if (val instanceof Number) {
            int n = ((Number) val).intValue();
            if (n >= 0 && n <= 2) return n;
        }
        if (val != null) {
            String s = val.toString().toUpperCase();
            if (s.contains("GLASS")) return STYLE_GLASS;
            if (s.contains("BLUR")) return STYLE_BLUR;
            if (s.contains("NORMAL") || s.contains("NONE")) return STYLE_NONE;
        }
        return -1;
    }

    private static boolean isNotificationContainer(View v) {
        if (v == null) return false;
        View known = sBlurContainerView != null ? sBlurContainerView.get() : null;
        if (v == known) return true;
        View ctrlContainer = LockShadeController.currentNotificationContainer();
        if (v == ctrlContainer) return true;
        Boolean cached = VIEW_IS_NC_CACHE.get(v);
        if (cached != null) return cached.booleanValue();
        String id = viewIdName(v);
        if (id.contains("notification_container") || id.contains("notification_stack")) {
            VIEW_IS_NC_CACHE.put(v, Boolean.TRUE);
            return true;
        }
        View nssl = LockShadeController.currentNssl();
        boolean isParent = nssl != null && nssl.getParent() == v;
        if (isParent || nssl != null) {
            VIEW_IS_NC_CACHE.put(v, Boolean.valueOf(isParent));
        }
        return isParent;
    }

    private static View resolveMaterialTarget(View target) {
        if (target == null) return null;
        if (isNotificationBackgroundView(target)) return target;
        String id = viewIdName(target);
        if ("collapse_button".equals(id) || "media_bg".equals(id)) {
            return target;
        }
        if (isNotificationRow(target) || isMediaContainer(target)) {
            View bg = findRowBackground(target);
            if (bg != null) return bg;
        }
        return null;
    }

    private static void applyViewBlurModeOnly(View v, int mode) {
        if (!invokeStatic(sMiBlurSetViewMode, mode, v)) {
            invoke(sSetMiViewBlurMode, v, mode);
        }
    }

    private static boolean applyElementBlendCompat(Context fixCtx, View v, int[] blends) {
        if (v == null || blends == null) {
            invoke(sClearMiBgBlendColor, v);
            return false;
        }
        if (blends.length == 4 && fixCtx != null
                && invokeStatic(sNotifUtilApplyElementBlend,
                        fixCtx, v, Boolean.TRUE, blends[0], blends[1], blends[2], blends[3], Boolean.FALSE)) {
            return true;
        }
        if (invokeStatic(sMiBlurSetBlends, v, blends, 1.0f)) {
            return false;
        }
        if (sSetMiBgBlendColors != null) {
            try {
                sSetMiBgBlendColors.invoke(v, blends, 1.0f);
                return false;
            } catch (Throwable ignored) {
            }
        }
        applyBlendColorsDirect(v, blends);
        return false;
    }

    private static Context resolveStyleFixContext(Context fallback, int style) {
        return resolveStyleFixContext(fallback, style, true);
    }

    private static Context resolveStyleFixContext(Context fallback, int style, boolean forKeyguard) {
        Object mi = sMatInteractor != null ? sMatInteractor.get() : null;
        if (mi != null && sInteractorViewStateField != null && sInteractorFixCtxMethod != null) {
            try {
                Object lazy = sInteractorViewStateField.get(mi);
                Object flow = lazy != null ? LockShadeReflection.callOrNull(lazy, "getValue") : null;
                Object vs = flow != null ? LockShadeReflection.callOrNull(flow, "getValue") : null;
                Object notifStyle = vs != null ? LockShadeReflection.getObj(vs, "notifStyle") : null;
                boolean lightWall = forKeyguard && vs != null
                        && LockShadeReflection.getBoolOr(vs, "isLightWallPaper", false);
                if (notifStyle != null) {
                    Object ctxObj = sInteractorFixCtxMethod.invoke(
                            mi, notifStyle, Boolean.valueOf(shouldUseKeyguardFixContextMode(forKeyguard)));
                    if (ctxObj instanceof Context) {
                        Context ctx = (Context) ctxObj;
                        int uiMode = ctx.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK;
                        if (lightWall && uiMode == Configuration.UI_MODE_NIGHT_YES) {
                            sLastFixCtxNight = 0;
                            return resolveLightColorContext(fallback);
                        }
                        sLastFixCtxNight = (uiMode == Configuration.UI_MODE_NIGHT_YES) ? 1 : 0;
                        return ctx;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private static float[] loadLiveGlassParams(Context fixCtx, int kind, boolean unlocked) {
        if (fixCtx == null) return null;
        try {
            Resources res = fixCtx.getResources();
            int uiMode = res.getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            int key = packLiveGlassCacheKey(uiMode, kind, unlocked);
            Object cached = LIVE_GLASS_CACHE.get(key);
            if (cached != null) {
                return cached == MISSING_RES_SENTINEL ? null : ((float[]) cached).clone();
            }
            String arrayName;
            if (unlocked) {
                arrayName = kind == KIND_FOCUS
                        ? "focus_notification_glass_params_normal"
                        : "notification_glass_params_normal";
            } else {
                arrayName = kind == KIND_FOCUS
                        ? "focus_notification_glass_params_on_keyguard"
                        : "notification_glass_params_on_keyguard";
            }
            float[] arr = loadFloatArray(res, "com.android.systemui", arrayName);
            if (arr == null && kind == KIND_FOCUS) {
                arr = loadFloatArray(res, "com.android.systemui",
                        unlocked ? "notification_glass_params_normal" : "notification_glass_params_on_keyguard");
            }
            LIVE_GLASS_CACHE.put(key, arr != null ? arr : MISSING_RES_SENTINEL);
            return arr != null ? arr.clone() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int[] loadLiveBlends(Context fixCtx, int kind, int style, boolean unlocked) {
        if (fixCtx == null) return null;
        try {
            Resources res = fixCtx.getResources();
            int uiMode = res.getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            int key = packLiveBlendsCacheKey(uiMode, kind, style, unlocked);
            Object cached = LIVE_BLENDS_CACHE.get(key);
            if (cached != null) {
                return cached == MISSING_RES_SENTINEL ? null : (int[]) cached;
            }
            Resources.Theme theme = fixCtx.getTheme();
            String pkg = "com.android.systemui";
            int[] resolved;
            if (kind == KIND_MEDIA) {
                resolved = loadThreeBlend(res, theme, pkg,
                        "media_notification_element_blend_shade_color_1", "media_notification_blend_mode_linear_light",
                        "media_notification_element_blend_shade_color_2", "media_notification_blend_mode_lab",
                        "media_notification_element_blend_shade_color_3", "media_notification_blend_mode_pure");
            } else if (kind == KIND_FOCUS) {
                resolved = loadThreeBlend(res, theme, pkg,
                        "focus_notification_element_blend_shade_color_1", "blur_mode_linear_light",
                        "focus_notification_element_blend_shade_color_2", "blur_mode_lab",
                        "focus_notification_element_blend_shade_color_3", "blur_mode_pure");
            } else if (kind == KIND_COLLAPSE) {
                resolved = loadTwoBlend(res, theme, pkg,
                        "collapse_group_notification_button_notification_center_color_1", "collapse_group_notification_button_mode_1",
                        "collapse_group_notification_button_notification_center_color_2", "collapse_group_notification_button_mode_2");
            } else if (!unlocked && style == STYLE_BLUR) {
                int[] kg = loadTwoBlend(res, theme, pkg,
                        "notification_element_blend_keyguard_color_1", "notification_element_blend_keyguard_mode_1",
                        "notification_element_blend_keyguard_color_2", "notification_element_blend_keyguard_mode_2");
                resolved = kg != null ? kg : loadTwoBlend(res, theme, pkg,
                        "notification_element_blend_shade_color_1", "notification_element_blend_shade_mode_1",
                        "notification_element_blend_shade_color_2", "notification_element_blend_shade_mode_2");
            } else {
                resolved = loadTwoBlend(res, theme, pkg,
                        "notification_element_blend_shade_color_1", "notification_element_blend_shade_mode_1",
                        "notification_element_blend_shade_color_2", "notification_element_blend_shade_mode_2");
            }
            LIVE_BLENDS_CACHE.put(key, resolved != null ? resolved : MISSING_RES_SENTINEL);
            return resolved;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyBlendColorsDirect(View v, int[] blends) {
        invoke(sClearMiBgBlendColor, v);
        if (blends == null) return;
        for (int i = 1; i < blends.length; i += 2) {
            invoke(sAddMiBgBlendColor, v, blends[i - 1], blends[i]);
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
        if (v == null) return;
        boolean tagForHyperLight = params != null && shouldTagForHyperLightLockscreenGlass(v);
        Object prevTag = tagForHyperLight ? v.getTag() : null;
        if (tagForHyperLight) {
            v.setTag(HYPERLIGHT_LOCKSCREEN_GLASS_TAG);
        }
        try {
            if (params != null && invokeStatic(sMiGlassSetCompat, v, params)) return;
            invoke(sSetMiGlass, v, (Object) params);
        } finally {
            if (tagForHyperLight) {
                v.setTag(prevTag);
            }
        }
    }

    private static void applyTransparentRowBackground(View bg, Context fixCtx) {
        int resId = resolveDrawableResId(bg, "notification_heads_up_transparent_bg", true);
        if (resId == 0) return;
        try {
            Context src = fixCtx != null ? fixCtx : bg.getContext();
            Drawable d = src.getResources().getDrawable(resId, src.getTheme());
            if (d != null) {
                LockShadeReflection.callOrNull(bg, "setCustomBackground", d);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void applyNormalRowBackground(View bg) {
        int resId = resolveDrawableResId(bg, "notification_item_bg", false);
        if (resId == 0) return;
        try {
            Drawable d = bg.getResources().getDrawable(resId, bg.getContext().getTheme());
            if (d != null) {
                LockShadeReflection.callOrNull(bg, "setCustomBackground", d);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int resolveDrawableResId(View v, String name, boolean transparentSlot) {
        int cached = transparentSlot ? sTransparentBgResId : sNormalItemBgResId;
        if (cached >= 0) return cached;
        int resolved = 0;
        try {
            resolved = v.getResources().getIdentifier(name, "drawable", "com.android.systemui");
        } catch (Throwable ignored) {
        }
        if (transparentSlot) sTransparentBgResId = resolved;
        else sNormalItemBgResId = resolved;
        return resolved;
    }

    private static void loadSystemResources(Context ctx) {
        if (ctx == null) return;
        int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (sResourceUiMode == uiMode) return;
        sResourceUiMode = uiMode;
        LIVE_GLASS_CACHE.clear();
        LIVE_BLENDS_CACHE.clear();
        try {
            Resources res = ctx.getResources();
            Resources.Theme theme = ctx.getTheme();
            String pkg = "com.android.systemui";
            sSysGlassParams = loadFloatArray(res, pkg, "notification_glass_params_on_keyguard");
            sSysNormalGlassParams = loadFloatArray(res, pkg, "notification_glass_params_normal");
            sSysFocusNormalGlassParams = loadFloatArray(res, pkg, "focus_notification_glass_params_normal");

            int c1 = resolveSystemUiResId(res, "notification_element_blend_shade_color_1", "color", pkg);
            int c2 = resolveSystemUiResId(res, "notification_element_blend_shade_color_2", "color", pkg);
            int m1 = resolveSystemUiResId(res, "notification_element_blend_shade_mode_1", "integer", pkg);
            int m2 = resolveSystemUiResId(res, "notification_element_blend_shade_mode_2", "integer", pkg);
            if (c1 != 0 && c2 != 0 && m1 != 0 && m2 != 0) {
                sSysShadeBlends = new int[]{
                        res.getColor(c1, theme), res.getInteger(m1),
                        res.getColor(c2, theme), res.getInteger(m2)
                };
            }
            int kc1 = resolveSystemUiResId(res, "notification_element_blend_keyguard_color_1", "color", pkg);
            int kc2 = resolveSystemUiResId(res, "notification_element_blend_keyguard_color_2", "color", pkg);
            int km1 = resolveSystemUiResId(res, "notification_element_blend_keyguard_mode_1", "integer", pkg);
            int km2 = resolveSystemUiResId(res, "notification_element_blend_keyguard_mode_2", "integer", pkg);
            if (kc1 != 0 && kc2 != 0 && km1 != 0 && km2 != 0) {
                sSysKeyguardBlends = new int[]{
                        res.getColor(kc1, theme), res.getInteger(km1),
                        res.getColor(kc2, theme), res.getInteger(km2)
                };
            }
            Context unlockedCtx = resolveUnlockedColorContext(ctx);
            Resources unlockedRes = unlockedCtx.getResources();
            Resources.Theme unlockedTheme = unlockedCtx.getTheme();
            sSysUnlockedRowBlends = loadTwoBlend(
                    unlockedRes, unlockedTheme, pkg,
                    "notification_element_blend_shade_color_1", "notification_element_blend_shade_mode_1",
                    "notification_element_blend_shade_color_2", "notification_element_blend_shade_mode_2");
            sSysUnlockedMediaBlends = loadThreeBlend(
                    unlockedRes, unlockedTheme, pkg,
                    "media_notification_element_blend_shade_color_1", "media_notification_blend_mode_linear_light",
                    "media_notification_element_blend_shade_color_2", "media_notification_blend_mode_lab",
                    "media_notification_element_blend_shade_color_3", "media_notification_blend_mode_pure");
            sSysUnlockedFocusBlends = loadThreeBlend(
                    unlockedRes, unlockedTheme, pkg,
                    "focus_notification_element_blend_shade_color_1", "blur_mode_linear_light",
                    "focus_notification_element_blend_shade_color_2", "blur_mode_lab",
                    "focus_notification_element_blend_shade_color_3", "blur_mode_pure");
            sSysUnlockedCollapseBlends = loadTwoBlend(
                    unlockedRes, unlockedTheme, pkg,
                    "collapse_group_notification_button_notification_center_color_1", "collapse_group_notification_button_mode_1",
                    "collapse_group_notification_button_notification_center_color_2", "collapse_group_notification_button_mode_2");
            int contId = resolveSystemUiResId(res, "notification_container_blur_radius", "dimen", pkg);
            int smallId = resolveSystemUiResId(res, "notification_glass_small_blur_max_radius", "dimen", pkg);
            int bigId = resolveSystemUiResId(res, "notification_glass_big_blur_max_radius", "dimen", pkg);
            if (contId != 0) sSysContainerBlurRadius = res.getDimensionPixelSize(contId);
            if (smallId != 0) sSmallGlassBlurMax = res.getDimensionPixelSize(smallId);
            if (bigId != 0) sBigGlassBlurMax = res.getDimensionPixelSize(bigId);
        } catch (Throwable ignored) {
        }
    }

    private static void resolveViewMethods() {
        if (sViewMethodsResolved) return;
        sViewMethodsResolved = true;
        sSetMiViewBlurMode = findViewMethod("setMiViewBlurMode", int.class);
        sSetMiBgBlurMode = findViewMethod("setMiBackgroundBlurMode", int.class);
        sSetMiBgBlurRadius = findViewMethod("setMiBackgroundBlurRadius", int.class);
        sAddMiBgBlendColor = findViewMethod("addMiBackgroundBlendColor", int.class, int.class);
        sSetMiBgBlendColors = findViewMethod("setMiBackgroundBlendColors", int[].class, float.class);
        sClearMiBgBlendColor = findViewMethod("clearMiBackgroundBlendColor");
        sDisableContainBelow = findViewMethod("disableMiBackgroundContainBelow", boolean.class);
        sSetPassWindowBlur = findViewMethod("setPassWindowBlurEnabled", boolean.class);
        sGetPassWindowBlur = findViewMethod("getPassWindowBlurEnabled");
        sGetMiBgBlurMode = findViewMethod("getMiBackgroundBlurMode");
        sGetMiBgBlurRadius = findViewMethod("getMiBackgroundBlurRadius");
        sSetMiGlass = findViewMethod("setMiGlass", float[].class);
        sSetMiGlassBlurRadius = findViewMethod("setMiGlassBlurRadius", int.class, int.class);
        sSetMiGlassSdfMaxSize = findViewMethod("setMiGlassSdfMaxSize", float.class, float.class);
        sSetMiViewMaterialType = findViewMethod("setMiViewMaterialType", int.class);
        sSetForceSDFT = findViewMethod("setForceSDFT", boolean.class);
        sGetForceSDFT = findViewMethod("getForceSDFT");
    }

    private static Method findStaticMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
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

    private static boolean isNotificationRow(View v) {
        return v.getClass().getName().contains("ExpandableNotificationRow");
    }

    private static boolean isMediaContainer(View v) {
        if (v == null) return false;
        if ("media_bg".equals(viewIdName(v))) return true;
        String name = v.getClass().getName();
        return name.contains("MediaHeaderView")
                || name.contains("MediaCarousel")
                || name.contains("mediacontrol.");
    }

    private static View findRowBackground(View rowOrCard) {
        if (rowOrCard == null) return null;
        if (isNotificationBackgroundView(rowOrCard)) return rowOrCard;
        String id = viewIdName(rowOrCard);
        if ("media_bg".equals(id) || "collapse_button".equals(id)) return rowOrCard;
        Object inj = LockShadeReflection.callOrNull(rowOrCard, "getInjector");
        Object injBg = inj != null ? LockShadeReflection.callOrNull(inj, "getBackgroundNormal") : null;
        if (injBg instanceof View) return (View) injBg;
        if (!(rowOrCard instanceof ViewGroup)) return null;
        ViewGroup vg = (ViewGroup) rowOrCard;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null) continue;
            if (isNotificationBackgroundView(child)) return child;
            String cid = viewIdName(child);
            if ("backgroundNormal".equals(cid) || "media_bg".equals(cid)) return child;
        }
        return null;
    }

    private static int resolveSystemUiResId(Resources res, String name, String defType, String pkg) {
        String key = defType + ":" + name;
        Integer cached = RES_ID_CACHE.get(key);
        if (cached != null) return cached.intValue();
        int id = res.getIdentifier(name, defType, pkg);
        RES_ID_CACHE.putIfAbsent(key, id);
        return id;
    }

    private static float[] loadFloatArray(Resources res, String pkg, String name) {
        int id = resolveSystemUiResId(res, name, "array", pkg);
        if (id == 0) return null;
        String[] arr = res.getStringArray(id);
        if (arr == null || arr.length < 42) return null;
        float[] parsed = new float[42];
        for (int i = 0; i < 42; i++) parsed[i] = Float.parseFloat(arr[i]);
        return parsed;
    }

    private static int[] loadTwoBlend(Resources res, Resources.Theme theme, String pkg,
                                      String c1Name, String m1Name,
                                      String c2Name, String m2Name) {
        int c1 = resolveSystemUiResId(res, c1Name, "color", pkg);
        int c2 = resolveSystemUiResId(res, c2Name, "color", pkg);
        int m1 = resolveSystemUiResId(res, m1Name, "integer", pkg);
        int m2 = resolveSystemUiResId(res, m2Name, "integer", pkg);
        if (c1 == 0 || c2 == 0 || m1 == 0 || m2 == 0) return null;
        return new int[]{
                res.getColor(c1, theme), res.getInteger(m1),
                res.getColor(c2, theme), res.getInteger(m2)
        };
    }

    private static int[] loadThreeBlend(Resources res, Resources.Theme theme, String pkg,
                                        String c1Name, String m1Name,
                                        String c2Name, String m2Name,
                                        String c3Name, String m3Name) {
        int c1 = resolveSystemUiResId(res, c1Name, "color", pkg);
        int c2 = resolveSystemUiResId(res, c2Name, "color", pkg);
        int c3 = resolveSystemUiResId(res, c3Name, "color", pkg);
        int m1 = resolveSystemUiResId(res, m1Name, "integer", pkg);
        int m2 = resolveSystemUiResId(res, m2Name, "integer", pkg);
        int m3 = resolveSystemUiResId(res, m3Name, "integer", pkg);
        if (c1 == 0 || c2 == 0 || c3 == 0 || m1 == 0 || m2 == 0 || m3 == 0) return null;
        return new int[]{
                res.getColor(c1, theme), res.getInteger(m1),
                res.getColor(c2, theme), res.getInteger(m2),
                res.getColor(c3, theme), res.getInteger(m3)
        };
    }

    private static Context resolveLightColorContext(Context fallback) {
        try {
            Configuration cfg = fallback.getResources().getConfiguration();
            if ((cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_NO) {
                return fallback;
            }
            Configuration lightCfg = new Configuration(cfg);
            lightCfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                    | Configuration.UI_MODE_NIGHT_NO;
            Context light = fallback.createConfigurationContext(lightCfg);
            if (light != null) return light;
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static Context resolveUnlockedColorContext(Context fallback) {
        try {
            Configuration cfg = fallback.getResources().getConfiguration();
            if ((cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) {
                return fallback;
            }
            Configuration darkCfg = new Configuration(cfg);
            darkCfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                    | Configuration.UI_MODE_NIGHT_YES;
            Context dark = fallback.createConfigurationContext(darkCfg);
            if (dark != null) return dark;
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static int detectTargetKind(View bg) {
        if (bg == null) return KIND_ROW;
        String id = viewIdName(bg);
        if ("media_bg".equals(id)) return KIND_MEDIA;
        if ("collapse_button".equals(id) || bg.getClass().getName().contains("GroupCollapseButton")) {
            return KIND_COLLAPSE;
        }
        String lastEff = LAST_EFFECT_NAMES.get(bg);
        ViewParent p = bg.getParent();
        for (int depth = 0; p instanceof View && depth < 4; depth++, p = p.getParent()) {
            View pv = (View) p;
            if (isMediaContainer(pv)) return KIND_MEDIA;
            if (isNotificationRow(pv)) {
                if (lastEff == null) lastEff = LAST_EFFECT_NAMES.get(pv);
                if (lastEff != null && lastEff.startsWith("FocusNotification")) {
                    return lastEff.contains("CustomBg") ? KIND_FOCUS_CUSTOM_BG : KIND_FOCUS;
                }
                return classifyRowFocus(pv);
            }
        }
        if (lastEff != null && lastEff.startsWith("FocusNotification")) {
            return lastEff.contains("CustomBg") ? KIND_FOCUS_CUSTOM_BG : KIND_FOCUS;
        }
        return KIND_ROW;
    }

    private static int classifyRowFocus(View row) {
        try {
            Object entry = LockShadeReflection.callOrNull(row, "getEntry");
            if (entry == null) return KIND_ROW;
            Object sbn = LockShadeReflection.getObj(entry, "mSbn");
            if (sbn == null) return KIND_ROW;
            if (!LockShadeReflection.getBoolOr(sbn, "mIsFocusNotification", false)) return KIND_ROW;
            Object notifObj = LockShadeReflection.callOrNull(sbn, "getNotification");
            if (notifObj instanceof Notification) {
                Bundle extras = ((Notification) notifObj).extras;
                if (extras != null && extras.getBoolean("miui.focus.hasCustomBg", false)) {
                    return KIND_FOCUS_CUSTOM_BG;
                }
            }
            return KIND_FOCUS;
        } catch (Throwable ignored) {
            return KIND_ROW;
        }
    }

    private static String viewIdName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) return "";
        String cached = ID_NAME_CACHE.get(id);
        if (cached != null) return cached;
        String name;
        try {
            name = v.getResources().getResourceEntryName(id);
            if (name == null) name = "";
        } catch (Throwable ignored) {
            name = "";
        }
        ID_NAME_CACHE.putIfAbsent(id, name);
        return name;
    }

    public static String describe() {
        View nc = sBlurContainerView != null ? sBlurContainerView.get() : null;
        if (nc == null) nc = LockShadeController.currentNotificationContainer();
        String ncSig = sHasLastContainerBlurSig
                ? (sLastBlurEffRadius + ":" + sLastBlurEffSmall + ":" + sLastBlurEffBig + ":"
                        + sLastBlurHasNotifUtil + ":" + sLastBlurUseSfg + ":" + sLastBlurSfgRev)
                : "";
        return "style=" + currentMaterialStyle()
                + ",obsRad=" + sObservedContainerMaxRadius + "/" + sObservedSmallBlurMax + "/" + sObservedBigBlurMax
                + ",ncSig=" + ncSig
                + ",ncLive=" + isViewContainerBlurLive(nc)
                + ",dressed=" + DRESSED_ROWS.size()
                + ",liveDressed=" + LIVE_DRESSED_ROWS.size()
                + ",sfgManaged=" + SFG_MANAGED_ROWS.size()
                + ",darkFix=" + sDarkGlassCorrections
                + ",hlMod=" + sHlGlassModCount
                + ",hlBlk=" + sHlBypassBlocks
                + ",sfgBlk=" + sSfgBypassBlocks
                + ",ctxNight=" + sLastFixCtxNight
                + ",lastEff=" + sLastRowEffect
                + ",compatG=" + fmtGlassPair(sLastCompatGlass0, sLastCompatGlass1)
                + ",viewG=" + fmtGlassPair(sLastViewGlass0, sLastViewGlass1)
                + ",viewG34=" + (Float.isNaN(sLastViewGlass34)
                        ? "none" : String.format(java.util.Locale.US, "%.2f", sLastViewGlass34))
                + ",sfg=" + HyperLightSfgBridge.describe();
    }

    private static String fmtGlassPair(float a, float b) {
        return Float.isNaN(a) ? "none" : String.format(java.util.Locale.US, "%.2f/%.2f", a, b);
    }
}
