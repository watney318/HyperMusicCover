package com.os4.musiccover.shade;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Pair;
import android.view.Choreographer;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.os4.musiccover.Gen;
import com.os4.musiccover.HyperLightCompat;
import com.os4.musiccover.HyperPosterCompat;
import com.os4.musiccover.Main;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Core coordinator and state machine for the built-in unlocked lockscreen-integrated
 * notification centre.
 *
 * <p>Manages pull-down capture from the top status bar, damped-spring settling, temporary
 * SystemUI keyguard/NSSL state spoofing while unlocked, full exit/retirement restoration,
 * runtime external HyperLight collision detection, and downstream state updates to
 * {@link HyperLightCompat}.
 */
public final class LockShadeController {
    private static final String TAG = "[MCLockShade] ";
    private static final String EXTERNAL_HL_TITLE = "HyperLightLockScreenBackdrop";
    public static final long SYSUI_FLAG_LOCK_SHADE = 1L << 61;

    private static volatile boolean sInstalled;
    private static volatile boolean sHooksOk;
    private static volatile LockShadeConfig sConfig = LockShadeConfig.DEFAULT;

    private static volatile int sState = LockShadeState.IDLE;
    private static volatile float sProgress = 0f;
    private static volatile float sTarget = 0f;
    private static volatile float sWallpaperFade = 0f;
    private static volatile float sWallpaperFadeStart = 0f;
    private static volatile float sCatchWallpaperFade = 0f;
    private static volatile float sCatchWallpaperProgress = 0f;
    private static volatile float sCloseFadeStartProgress = 0f;
    private static volatile float sSettleFadeElapsedSec = 0f;
    private static volatile float sSettleFadeDurationSec = 0f;
    private static volatile float sCurtainAlpha = 0f;
    private static volatile boolean sCurtainFadeOutActive = false;
    private static volatile float sCurtainFadeOutStart = 0f;
    private static volatile float sCurtainFadeOutElapsedSec = 0f;
    private static volatile boolean sSpoofingKeyguard = false;
    private static volatile boolean sExternalConflictLogged = false;
    private static volatile Boolean sSystemTabletFlag;
    private static volatile int sStartOrientation = Configuration.ORIENTATION_UNDEFINED;
    private static volatile long sSessionGen;

    private static final LockShadeSpring sSpring = new LockShadeSpring();
    private static final LockShadeSpring sOffsetSpring = new LockShadeSpring();
    private static volatile boolean sOffsetActive;
    private static volatile float sDragTargetProgress;
    private static volatile long sAnimGen;
    private static long sLastFrameNs;
    private static boolean sFrameScheduled;
    private static int sOemExpandedDriftCount;

    // Host SystemUI references (WeakReference / host objects only — never pin unloaded loaders).
    private static WeakReference<Object> sPanel;
    private static WeakReference<View> sRootView;
    private static WeakReference<View> sNssl;
    private static WeakReference<Object> sNsslController;
    private static WeakReference<Object> sAmbientState;
    private static WeakReference<Object> sWindowController;
    private static WeakReference<Object> sControlCenter;
    private static WeakReference<Object> sCcExpandController;
    private static Method sCcGetAppearanceMethod;
    private static boolean sCcGetAppearanceMissing;
    private static WeakReference<Object> sCcAppearFlow;
    private static Method sCcFlowGetValueMethod;
    private static WeakReference<Object> sExpandController;
    private static WeakReference<Object> sKeyguardRepo;
    private static WeakReference<Object> sRepoShowingFlow;
    private static WeakReference<Object> sTouchHandler;
    private static WeakReference<Object> sSysUiState;
    private static WeakReference<Object> sGestureObserver;
    private static WeakReference<Object> sSwitchController;
    private static WeakReference<Object> sShadeWrapper;
    private static WeakReference<ViewGroup> sShadeWindowView;
    private static WeakReference<Object> sSwitchNotifHandler;
    private static WeakReference<Object> sSwitchProgressAnimator;
    private static WeakReference<Object> sSwitchVelocityTracker;
    private static WeakReference<Object> sSwitchShadeTouchHandler;
    private static WeakReference<Object> sCcEventHandler;
    private static Method sCcHandleExpandMethod;
    private static WeakReference<Object> sDismissViewController;
    private static WeakReference<Object> sModalController;
    private static WeakReference<View> sPendingGutsFallbackRow;
    private static WeakReference<Object> sPendingGutsFallbackModalCtrl;
    private static final long MODAL_FALLBACK_CHECK_MS = 160L;
    private static final Runnable MODAL_GUTS_FALLBACK_RUNNABLE = LockShadeController::runModalGutsFallback;
    private static WeakReference<Object> sNsslControllerInjector;
    private static WeakReference<Object> sFaceMaskInteractor;
    private static java.lang.reflect.Constructor<?> sMaskStateCtor;
    private static Field sFaceMaskStateField;
    private static Field sFaceMaskNoFaceFadeEndYField;
    private static Field sFaceMaskFaceFadeEndYField;
    private static Field sFaceMaskClockInteractorField;
    private static Field sClockTopPushedFlowField;
    private static boolean sLastTopMaskVisible;
    private static int sLastTopMaskFadeEndY = Integer.MIN_VALUE;
    private static boolean sRealLockCoverMaskApplied;
    private static WeakReference<Object> sNumStateTouchHandler;
    private static Field sNumTouchVmField;
    private static Field sNumTouchRegionField;
    private static Field sNumTouchAffordanceField;
    private static Field sNumTouchIsDownField;
    private static Field sNumTouchHandledField;
    private static Method sNumTouchInterceptMethod;
    private static Method sNumTouchEventMethod;
    private static WeakReference<Object> sTaskStackListenersObj;
    private static volatile Object sTaskStackListenerProxy;
    private static volatile boolean sSysUiFlagSet;
    private static volatile boolean sSwitchingToCc;
    private static volatile boolean sHasCachedNativeSwitching;
    private static volatile boolean sCachedNativeSwitching;
    private static volatile float sCcLiveExpansion;
    private static final long CC_STATE_CACHE_TTL_MS = 32L;
    private static long sCcVisibleCachedAtMs;
    private static boolean sCcVisibleCachedVal;
    private static long sCcAppearingCachedAtMs;
    private static boolean sCcAppearingCachedVal;
    private static volatile boolean sTopRightCcPulling;
    private static long sTopRightCcPullDownTime;
    private static long sLastCcPullEventTime = -1L;
    private static int sLastCcPullEventAction = -1;
    private static volatile boolean sRestoringHost;
    private static volatile boolean sNativeSwitchDragging;
    private static volatile boolean sNativeSwitchCandidate;
    private static volatile boolean sSwitchBlockedByTouch;
    private static volatile boolean sExitingViaSwitchHide;
    private static volatile boolean sSwitchShadeHandling;
    private static float sNativeSwitchDownX;
    private static float sNativeSwitchDownY;
    private static long sNativeSwitchDownTime;
    private static long sIgnoredSwitchDownTime;
    private static Pair<Float, Float> sCachedPanelBorder;
    private static int sCachedBorderWidth;
    private static volatile float sSwitchNotifAlpha = 1f;
    private static volatile float sSwitchFade = 1f;
    private static volatile float sSwitchTransX = 0f;
    private static int sPostSwitchSyncRemaining;
    private static long sLastConflictCheckMs;
    private static boolean sCachedExternalConflict;
    private static long sLastUseCcCheckMs;
    private static boolean sCachedUseCc = true;
    private static float sCachedDeviceCornerPx = -1f;
    private static long sLastPreDrawMaintenanceMs;
    private static boolean sPrewarmScheduled;
    private static final long HOST_VIEWS_CACHE_TTL_MS = 30_000L;
    private static long sHostViewsCollectedAtMs;
    private static WeakReference<Object> sHostViewsPanelRef;
    private static WeakReference<View> sHostViewsNsslRef;
    private static long sPreparedTouchSessionGen = -1L;
    private static Field sNsslFieldScrollingEnabled;
    private static Field sNsslFieldIsExpanded;
    private static Field sNsslFieldDisallowScroll;
    private static Field sNsslFieldDisallowDismiss;
    private static Field sInjFieldStackingBottom;
    private static Field sPanelFieldNotifContainer;
    private static final Runnable POST_SWITCH_SYNC_RUNNABLE = LockShadeController::runPostSwitchIndexSync;
    private static Field sSwFieldSwitching;
    private static Field sSwFieldDragging;
    private static Field sSwFieldSwitchIntercepted;
    private static Field sSwFieldInitX;
    private static Field sSwFieldInitY;
    private static Field sSwFieldTouchSlop;
    private static Field sSwFieldSlopMultiplier;
    private static Field sSwFieldSwitchDistance;
    private static Field sSwFieldFromCtrl;
    private static Field sSwFieldToCtrl;
    private static Field sSwFieldProgressAnimating;
    private static Method sSwMethodIsSwitchable;
    private static Method sSwMethodGetHandlingEventTarget;
    private static Method sSwMethodUpdateResources;
    private static Field sPaFieldProgress;
    private static Field sNhFieldTriggerAlpha;
    private static Field sNhFieldTriggerProgress;
    private static Field sNhFieldSlideAnimating;
    private static Method sNhMethodUpdateTransX;
    private static Method sVtMethodAddMovement;
    private static final List<WeakReference<Object>> sBarTransitions = new ArrayList<>();
    private static final List<View> sTranslateTargets = new ArrayList<>();
    private static final List<Float> sTranslateBaseTx = new ArrayList<>();
    private static final List<View> sRevealTargets = new ArrayList<>();
    private static final List<Boolean> sRevealHasTranslateAncestor = new ArrayList<>();
    private static final List<View> sScrimViews = new ArrayList<>();
    private static WeakReference<View> sCachedNotifContainer;
    private static WeakReference<View> sCachedDismissView;
    private static boolean sNsslHasTranslateAncestor;
    private static boolean sNcHasTranslateAncestor;

    private static final Object FORCE_PLUGIN_TOKEN = new Object();
    private static boolean sForcePluginOpenApplied;
    private static volatile boolean sTouchableReleasedForDismiss;
    private static WeakReference<View> sInsetsWindowRef;
    private static volatile Object sInsetsListenerProxy;
    private static volatile Object sReusableInsetsProxy;
    private static ClassLoader sInsetsProxyClassLoader;
    private static Class<?> sInsetsListenerClass;
    private static Method sVtoAddInsetsMethod;
    private static Method sVtoRemoveInsetsMethod;
    private static boolean sInsetsOverrideActive;
    private static Method sInsetsSetMethod;
    private static Field sInsetsRegionField;
    private static int sInsetsFrameVal = -1;
    private static int sInsetsRegionVal = -1;

    // Pull-down gesture state.
    private static int sPullPointerId = MotionEvent.INVALID_POINTER_ID;
    private static float sPullStartX;
    private static float sPullStartY;
    private static float sPullLastY;
    private static long sPullDownTime;
    private static float sTouchSlopPx = 24f;
    private static long sLastPullEventTime = -1L;
    private static int sLastPullEventAction = -1;
    private static boolean sPullCapturing;
    private static float sPullAnchorProgress;
    private static final LockShadeState.VelocityEstimator sPullVel =
            new LockShadeState.VelocityEstimator();
    private static VelocityTracker sVelocityTracker;

    private static final class SavedViewEntry {
        final WeakReference<View> view;
        final int visibility;
        final float alpha;
        final float transitionAlpha;
        final float scaleX;
        final float scaleY;
        final float tx;
        final float ty;

        SavedViewEntry(View v) {
            this.view = new WeakReference<>(v);
            this.visibility = v.getVisibility();
            this.alpha = v.getAlpha();
            this.transitionAlpha = Build.VERSION.SDK_INT >= 29 ? v.getTransitionAlpha() : 1f;
            this.scaleX = v.getScaleX();
            this.scaleY = v.getScaleY();
            this.tx = v.getTranslationX();
            this.ty = v.getTranslationY();
        }
    }

    // Snapshot of host values mutated while LockShade is active.
    private static final class SavedHostState {
        boolean valid;
        boolean interceptInvisible;
        int rootVisibility = View.GONE;
        float rootAlpha = 1f;
        float rootTransX = 0f;
        float rootTransY = 0f;
        float rootScaleX = 1f;
        float rootScaleY = 1f;
        final List<SavedViewEntry> views = new ArrayList<>();
        android.graphics.drawable.Drawable shadeWindowBg;
        boolean hasShadeWindowBg;
        boolean nsslScrollingEnabled;
        boolean nsslExpanded;
        boolean nsslExpandingEnabled = true;
        boolean hasNsslExpandingEnabled;
        int nsslVisibility = View.GONE;
        float nsslAlpha = 1f;
        int nsslCtrlBarState = -1;
        int injLastBarState = -1;
        int injBarState = -1;
        boolean injChangeToKeyguard;
        boolean hasExpandVis;
        boolean expandVisible;
        boolean expandAppearance;
        float ambientHideAmount;
        float ambientExpansionFraction;
        float ambientAppearFraction;
        float ambientStackTranslation;
        float ambientStackY;
        float ambientOverScrollBottom;
        boolean ambientIsFlinging;
        boolean ambientFlingRequired;
        boolean ambientPanelAppeared;
        boolean hasRepoVal;
        Boolean repoShowingNotifs;
    }

    private static final SavedHostState sSaved = new SavedHostState();

    private static final Choreographer.FrameCallback FRAME_CB = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            sFrameScheduled = false;
            if (!Gen.live()) {
                sLastFrameNs = 0L;
                return;
            }
            float rawDt = sLastFrameNs == 0L
                    ? (1f / 60f)
                    : ((frameTimeNanos - sLastFrameNs) / 1_000_000_000f);
            sLastFrameNs = frameTimeNanos;
            float clampedDt = LockShadeSpring.clampFrameDt(rawDt);
            int subTicks = LockShadeSpring.computeFrameSubTicks(clampedDt);
            float subDt = clampedDt / subTicks;

            if (LockShadeState.isSettling(sState)) {
                for (int i = 0; i < subTicks; i++) {
                    boolean done = sSpring.step(subDt);
                    if (done) {
                        sLastFrameNs = 0L;
                        if (sSpring.target >= 0.5f) {
                            sWallpaperFade = 1f;
                            sCurtainAlpha = sConfig.usesClassicBlurStyle() ? 0f : 1f;
                            enterOpen();
                        } else {
                            sWallpaperFade = 0f;
                            sCurtainAlpha = 0f;
                            applyProgress(0f);
                            scheduleDeferredClose();
                        }
                        return;
                    }
                }
                sSettleFadeElapsedSec += clampedDt;
                if (sConfig.usesClassicBlurStyle()) {
                    sWallpaperFade = LockShadeState.classicWallpaperAlpha(
                            sSpring.value, sConfig.classicFadeEndPercent);
                } else if (sSpring.target >= 0.5f) {
                    sWallpaperFade = LockShadeState.settleRevealAlpha(
                            sWallpaperFadeStart, sSettleFadeElapsedSec, sSettleFadeDurationSec);
                } else {
                    float timeFade = LockShadeState.settleCloseFadeAlpha(
                            sWallpaperFadeStart, sSettleFadeElapsedSec, sSettleFadeDurationSec);
                    float posFade = LockShadeState.catchReverseFadeAlpha(
                            sSpring.value, sCloseFadeStartProgress, sWallpaperFadeStart);
                    sWallpaperFade = Math.min(timeFade, posFade);
                }
                applyProgress(sSpring.value);
                scheduleFrame();
                return;
            }

            if (sOffsetActive && (sState == LockShadeState.PULLING || sState == LockShadeState.DISMISSING)) {
                boolean done = false;
                for (int i = 0; i < subTicks; i++) {
                    if (sOffsetSpring.step(subDt)) {
                        done = true;
                        break;
                    }
                }
                if (done) {
                    sOffsetActive = false;
                    sLastFrameNs = 0L;
                }
                applyProgress(LockShadeState.clamp01(sDragTargetProgress + sOffsetSpring.value));
                if (!done) {
                    scheduleFrame();
                }
                return;
            }

            if (sCurtainFadeOutActive && sState == LockShadeState.OPEN) {
                sCurtainFadeOutElapsedSec += clampedDt;
                float nextCurtain = LockShadeState.openCurtainFadeOutAlpha(
                        sCurtainFadeOutStart, sCurtainFadeOutElapsedSec);
                sCurtainAlpha = nextCurtain;
                if (nextCurtain <= 0.001f
                        || sCurtainFadeOutElapsedSec >= LockShadeState.OPEN_CURTAIN_FADE_OUT_SEC) {
                    sCurtainAlpha = 0f;
                    sCurtainFadeOutActive = false;
                    sCurtainFadeOutStart = 0f;
                    sCurtainFadeOutElapsedSec = 0f;
                    sLastFrameNs = 0L;
                    LockShadeBackdrop.updateCurtainAlphaOnly(sConfig, 0f);
                    return;
                }
                LockShadeBackdrop.updateCurtainAlphaOnly(sConfig, nextCurtain);
                scheduleFrame();
                return;
            }

            sLastFrameNs = 0L;
        }
    };

    private static void scheduleFrame() {
        if (sFrameScheduled) return;
        sFrameScheduled = true;
        Gen.frame(FRAME_CB);
    }

    private static void cancelFrame() {
        sFrameScheduled = false;
        sLastFrameNs = 0L;
        Gen.unframe(FRAME_CB);
    }

    private static void scheduleDeferredClose() {
        cancelFrame();
        sOffsetActive = false;
        sOffsetSpring.stop();
        final long animGen = sAnimGen;
        Main.main().postAtFrontOfQueue(() -> {
            if (!Gen.live()) return;
            if (sAnimGen == animGen && sState == LockShadeState.SETTLING_CLOSE) {
                endSession(true, "spring-close");
            }
        });
    }

    private static final ViewTreeObserver.OnPreDrawListener PRE_DRAW_GUARD = () -> {
        if (!Gen.live() || sState == LockShadeState.IDLE) {
            stopPreDrawGuard();
            return true;
        }
        onPreDrawCheck();
        return true;
    };

    private LockShadeController() {}

    /** Wires reactive settings observers (called from {@link Main#bindSettings()}). */
    public static void bindSettings() {
        sConfig = LockShadeConfig.parse(Settings.LOCK_SHADE_CONFIG.get());
        Settings.LOCK_SHADE.apply((c, v) -> {
            Settings.LOCK_SHADE.set(v);
            setEnabled(v);
            return true;
        });
        Settings.LOCK_SHADE_CONFIG.apply((c, v) -> {
            LockShadeConfig parsed = LockShadeConfig.parse(v);
            sConfig = parsed;
            Settings.LOCK_SHADE_CONFIG.set(parsed.toJson());
            onConfigUpdated();
            return true;
        });
    }

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        sConfig = LockShadeConfig.parse(Settings.LOCK_SHADE_CONFIG.get());
        sHooksOk = LockShadeHooks.install(cl);
        Xp.log(TAG + "installed hooksOk=" + sHooksOk + " enabled=" + enabled());
    }

    public static boolean enabled() {
        return sHooksOk && Settings.LOCK_SHADE.on();
    }

    public static void setEnabled(boolean on) {
        if (!on && sState != LockShadeState.IDLE) {
            endSession(true, "setting-off");
        }
        if (on) {
            sExternalConflictLogged = false;
            if (!sHooksOk) {
                Xp.log(TAG + "enabled at runtime; restart SystemUI to install LockShade hooks");
            }
        }
    }

    public static LockShadeConfig config() {
        return sConfig;
    }

    public static int state() {
        return sState;
    }

    public static long sessionGen() {
        return sSessionGen;
    }

    public static float progress() {
        return sProgress;
    }

    public static float target() {
        return sTarget;
    }

    public static boolean isActive() {
        return LockShadeState.isActive(sState);
    }

    public static boolean isPullCapturing() {
        return sPullCapturing;
    }

    public static boolean isPullOrArmed() {
        return sState == LockShadeState.ARMED || sState == LockShadeState.PULLING;
    }

    public static boolean isTouchableReleasedForDismiss() {
        return sTouchableReleasedForDismiss;
    }

    public static boolean isRestoringHost() {
        return sRestoringHost;
    }

    public static boolean isSpoofingKeyguard() {
        return sSpoofingKeyguard && LockShadeState.isActive(sState);
    }

    /** True while stock unlocked NC expand/appear/stretch/blur animators must be suppressed. */
    public static boolean shouldSuppressStockPanelAnim() {
        return LockShadeState.shouldSuppressStockPanelAnim(
                sRestoringHost,
                isSpoofingKeyguard(),
                Main.realKeyguardLocked(),
                Main.bouncerShown(),
                isControlCenterAppearing(),
                isControlCenterSwitching());
    }

    /** True while stock NSSL entry animations (topPadding, Folme scroll-to-default, numState fade) must snap. */
    public static boolean isSuppressingStackEntryAnim() {
        return LockShadeState.shouldSuppressStockStackEntryAnim(
                sState,
                isSpoofingKeyguard(),
                Main.realKeyguardLocked(),
                Main.bouncerShown());
    }

    public static boolean isSettledOpen() {
        return sState == LockShadeState.OPEN;
    }

    /** True only in OPEN or DISMISSING (mirrors HyperLight 1.2.5 {@code n91.b()}). */
    public static boolean isOpenOrDismissing() {
        int st = sState;
        return st == LockShadeState.OPEN || st == LockShadeState.DISMISSING;
    }

    public static boolean isControlCenterSwitching() {
        if (sSwitchingToCc) return true;
        if (sHasCachedNativeSwitching) return sCachedNativeSwitching;
        Object sw = currentSwitchController();
        return sw != null && readSwitchBool(sw, sSwFieldSwitching, "switching", false);
    }

    /** Called reactively from {@link ShadeLayer} on every Control Center expansion tick. */
    public static void onControlCenterExpansion(float expansion) {
        float clamped = LockShadeState.clamp01(expansion);
        float prev = sCcLiveExpansion;
        sCcLiveExpansion = clamped;
        boolean wasActive = prev > 0.005f;
        boolean nowActive = clamped > 0.005f;
        if (wasActive != nowActive) {
            invalidateCcStateCache();
        }
    }

    /** Invalidates short-TTL reflected Control Center visibility/appearance caches. */
    public static void invalidateCcStateCache() {
        sCcVisibleCachedAtMs = 0L;
        sCcAppearingCachedAtMs = 0L;
    }

    /** True when the user enabled lockscreen-style top-right Control Center pull-down. */
    public static boolean isTopRightCcPullMode() {
        return sConfig != null && sConfig.topRightCcPull;
    }

    /** True while an active top-right touch stream is pulling Control Center down over LockShade. */
    public static boolean isTopRightCcPulling() {
        return sTopRightCcPulling;
    }

    /**
     * True when Control Center is actively being pulled down, visible, expanding, or animating
     * closed on top of LockShade in lockscreen-like top-right pull mode.
     *
     * <p>Unlike {@link #isControlCenterAppearing()} (which drops to {@code false} as soon as an
     * upward close gesture begins), this stays {@code true} until Control Center has completely
     * finished closing so dismiss gestures are never hijacked mid-flight.
     */
    public static boolean isOverlayControlCenterActive() {
        return isTopRightCcPullMode()
                && LockShadeState.isActive(sState)
                && (sTopRightCcPulling || isControlCenterVisibleOrAnimating());
    }

    /**
     * Pure policy check: whether Control Center is still visible or animating on screen
     * (used to keep overlay touches routed to Control Center until fully collapsed).
     */
    public static boolean resolveControlCenterVisibleOrAnimating(
            Boolean visible,
            Boolean appearance,
            Float expansion,
            Float blurRatio,
            boolean expanded) {
        if (Boolean.TRUE.equals(visible)) return true;
        if (Boolean.TRUE.equals(appearance)) return true;
        if (expansion != null && Float.isFinite(expansion) && expansion > 0.005f) return true;
        if (blurRatio != null && Float.isFinite(blurRatio) && blurRatio > 0.005f) return true;
        if (visible == null && appearance == null) return expanded;
        return expanded;
    }

    /** True if Control Center is still visible, expanding, or animating closed. */
    public static boolean isControlCenterVisibleOrAnimating() {
        if (sCcLiveExpansion > 0.005f) {
            return true;
        }
        long now = SystemClock.uptimeMillis();
        long cachedAt = sCcVisibleCachedAtMs;
        if (cachedAt != 0L && (now - cachedAt) < CC_STATE_CACHE_TTL_MS) {
            return sCcVisibleCachedVal;
        }
        Object ec = resolveControlCenterExpandController();
        Boolean visible = null;
        Boolean appearance = readControlCenterAppearance();
        Float expansion = null;
        Float blurRatio = null;
        if (ec != null) {
            Object v = LockShadeReflection.callOrNull(ec, "getVisible");
            if (v instanceof Boolean) visible = (Boolean) v;
            Object exp = LockShadeReflection.callOrNull(ec, "getExpansion");
            if (exp instanceof Number) expansion = ((Number) exp).floatValue();
            Object br = LockShadeReflection.callOrNull(ec, "getBlurRatio");
            if (br instanceof Number) blurRatio = ((Number) br).floatValue();
        }
        boolean res = resolveControlCenterVisibleOrAnimating(
                visible, appearance, expansion, blurRatio, isControlCenterExpanded());
        sCcVisibleCachedVal = res;
        sCcVisibleCachedAtMs = now;
        return res;
    }

    public static boolean isNativeSwitchDragging() {
        return sNativeSwitchDragging;
    }

    public static boolean isPostSwitchSyncing() {
        return sPostSwitchSyncRemaining > 0;
    }

    public static boolean hasNativeSwitchController() {
        return currentSwitchController() != null;
    }

    /** True if {@code candidate} is {@code nssl} or lives inside {@code nssl}. */
    public static boolean isNsslOrAncestor(View candidate) {
        View nssl = currentNssl();
        if (candidate == null || nssl == null) return false;
        if (candidate == nssl) return true;
        View cur = candidate;
        for (int i = 0; i < 32; i++) {
            android.view.ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            if (p == nssl) return true;
            cur = (View) p;
        }
        return false;
    }

    /** True when LockShade is unlocked and currently visible (pulling, settling, open, dismissing). */
    public static boolean canAcceptPullGesture() {
        if (!enabled() || sState != LockShadeState.IDLE) return false;
        if (!Main.screenOn() || Main.realKeyguardLocked() || Main.bouncerShown()) return false;
        if (isBlockedByPhoneLandscape()) return false;
        if (isControlCenterAppearing() || isControlCenterSwitching()) return false;
        if (hasExternalHyperLightConflict()) {
            if (!sExternalConflictLogged) {
                sExternalConflictLogged = true;
                Xp.w(TAG + "external HyperLight backdrop detected; built-in LockShade yielding");
            }
            return false;
        }
        return currentPanel() != null && currentRootView() != null && currentNssl() != null;
    }

    /**
     * Handles {@code MiuiStatusBarTouchHandler#onTouchEvent(MotionEvent)}.
     *
     * @return {@code true} if LockShade captured and consumed the status-bar touch stream.
     */
    public static boolean onStatusBarTouchEvent(Object touchHandler, MotionEvent ev) {
        if (ev == null) return false;
        noteTouchHandler(touchHandler);
        if (Main.realKeyguardLocked()) {
            if (hasResidualLockShadeState()) {
                onRealKeyguardShown("sb-touch-guard");
            }
            return false;
        }
        int action = ev.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN) {
            invalidateCcStateCache();
            if (sPullCapturing && ev.getDownTime() != sPullDownTime) {
                clearPullCapture();
            }
            if (sState == LockShadeState.IDLE && !sPullCapturing) {
                return tryArmPullFromDown(ev);
            }
        }

        if (sPullCapturing) {
            return handlePullStreamEvent(ev);
        }
        if (sTopRightCcPulling) {
            return dispatchTopRightCcPullEvent(ev);
        }
        // When Control Center is overlaid above LockShade in top-right pull mode, let native
        // status bar / Control Center touch handling own touches untouched.
        if (isOverlayControlCenterActive()) {
            return false;
        }
        // Once active, never leak status-bar touches into OEM MiuiStatusBarTouchHandler.
        if (LockShadeState.isActive(sState)) {
            LockShadeTouch.onActiveOrOpenExternalTouch(ev);
            return true;
        }
        return false;
    }

    /** Handles {@code NotificationPanelViewControllerInjector#handleExternalTouch(MotionEvent)}. */
    public static boolean onExternalTouchEvent(MotionEvent ev) {
        if (ev == null) return false;
        if (Main.realKeyguardLocked()) {
            if (hasResidualLockShadeState()) {
                onRealKeyguardShown("ext-touch-guard");
            }
            return false;
        }
        if (!enabled()) {
            if (LockShadeState.isActive(sState) || sState == LockShadeState.ARMED) {
                endSession(true, "setting-off");
            }
            return false;
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            invalidateCcStateCache();
        }
        if ((sState == LockShadeState.ARMED || sState == LockShadeState.PULLING) && sPullCapturing) {
            return handlePullStreamEvent(ev);
        }
        if (sTopRightCcPulling) {
            return dispatchTopRightCcPullEvent(ev);
        }
        if (isOverlayControlCenterActive()) {
            return false;
        }
        if (LockShadeState.isActive(sState)) {
            LockShadeTouch.onActiveOrOpenExternalTouch(ev);
            return true;
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            return tryArmPullFromDown(ev);
        }
        return false;
    }

    /** Handles {@code ShadeExpansionInteractor#animateExpandNotificationsPanel()}. */
    public static boolean onAnimateExpandNotificationsPanel() {
        if (!enabled()) {
            if (LockShadeState.isActive(sState) || sState == LockShadeState.ARMED) {
                endSession(true, "setting-off");
            }
            return false;
        }
        invalidateCcStateCache();
        if (!canAcceptPullGesture() || isHeadsUpPinned() || isOemShadeAlreadyExpanded()) {
            return false;
        }
        clearPullCapture();
        beginSession(0f);
        if (sState != LockShadeState.PULLING) {
            return false;
        }
        settleTo(1f, 0.85f);
        return true;
    }

    private static boolean isStatusBarCaptureCoordinate(float rawX) {
        View root = currentRootView();
        if (root == null) return false;
        int w = effectiveScreenWidthPx(root);
        boolean isRtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int[] safe = readHorizontalCutoutInsets(root);
        boolean splitCc = readUseControlCenter(root.getContext());
        return LockShadeState.shouldCaptureStatusBarDown(
                rawX, w, safe[0], safe[1], isRtl, isHeadsUpPinned(), splitCc);
    }

    /** True if {@code (rawX, rawY)} falls in the top-right Control Center pull-down zone. */
    public static boolean isTopRightCcPullCoordinate(float rawX, float rawY) {
        if (!isTopRightCcPullMode() || sState != LockShadeState.OPEN) return false;
        View root = currentRootView();
        if (root == null) return false;
        int w = effectiveScreenWidthPx(root);
        boolean isRtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int[] safe = readHorizontalCutoutInsets(root);
        boolean splitCc = readUseControlCenter(root.getContext());
        int topZonePx = readTopRightPullZoneHeightPx(root);
        return LockShadeTouch.isPointInTopRightCcPullZone(
                rawX, rawY, w, topZonePx, safe[0], safe[1], isRtl, splitCc);
    }

    private static int readTopRightPullZoneHeightPx(View root) {
        Context ctx = root != null ? root.getContext() : Main.sAppCtx;
        int sbHeight = 0;
        if (ctx != null) {
            try {
                int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
                if (id > 0) {
                    sbHeight = ctx.getResources().getDimensionPixelSize(id);
                }
            } catch (Throwable ignored) {
            }
            float minPx = 44f * ctx.getResources().getDisplayMetrics().density;
            return Math.max(sbHeight, Math.round(minPx));
        }
        return Math.max(sbHeight, 120);
    }

    private static Object resolveCcEventHandler() {
        Object cached = sCcEventHandler != null ? sCcEventHandler.get() : null;
        if (cached != null) return cached;
        Object th = resolveShadeTouchHandler(null);
        Object handler = th != null ? LockShadeReflection.getObj(th, "controlCenterEventHandlerImpl") : null;
        if (handler == null) {
            Object sbTh = sTouchHandler != null ? sTouchHandler.get() : null;
            Object innerTh = sbTh != null ? LockShadeReflection.getObj(sbTh, "shadeTouchHandler") : null;
            if (innerTh != null) {
                handler = LockShadeReflection.getObj(innerTh, "controlCenterEventHandlerImpl");
            }
        }
        if (handler != null) {
            sCcEventHandler = new WeakReference<>(handler);
        }
        return handler;
    }

    private static boolean invokeCcHandleExpandEvent(Object handler, MotionEvent ev) {
        if (handler == null || ev == null) return false;
        try {
            Method m = sCcHandleExpandMethod;
            if (m == null || !m.getDeclaringClass().isInstance(handler)) {
                m = LockShadeReflection.findMethod(
                        handler.getClass(), "handleExpandEvent", MotionEvent.class, String.class);
                sCcHandleExpandMethod = m;
            }
            if (m != null) {
                Object res = m.invoke(handler, ev, "status_bar");
                return Boolean.TRUE.equals(res);
            }
        } catch (Throwable t) {
            Xp.w(TAG + "ControlCenterEventHandlerImpl.handleExpandEvent failed: " + t);
        }
        Object fallback = LockShadeReflection.callOrNull(handler, "handleExpandEvent", ev, "status_bar");
        return Boolean.TRUE.equals(fallback);
    }

    /**
     * Hands a top-right {@code ACTION_DOWN} directly to {@code ControlCenterEventHandlerImpl}
     * so native Control Center pulls down interactively over LockShade like on the real lock screen.
     */
    public static boolean beginTopRightCcPull(MotionEvent downEvent) {
        if (downEvent == null || !isTopRightCcPullMode() || sState != LockShadeState.OPEN) {
            return false;
        }
        Object handler = resolveCcEventHandler();
        if (handler == null) return false;
        boolean accepted = invokeCcHandleExpandEvent(handler, downEvent);
        if (accepted) {
            sTopRightCcPulling = true;
            sTopRightCcPullDownTime = downEvent.getDownTime();
            sLastCcPullEventTime = downEvent.getEventTime();
            sLastCcPullEventAction = downEvent.getActionMasked();
            invalidateCcStateCache();
        }
        return accepted;
    }

    /** Forwards subsequent MOVE/UP/CANCEL events of an active top-right Control Center pull. */
    public static boolean dispatchTopRightCcPullEvent(MotionEvent ev) {
        if (!sTopRightCcPulling || ev == null) return false;
        int action = ev.getActionMasked();
        long evTime = ev.getEventTime();
        if (evTime == sLastCcPullEventTime && action == sLastCcPullEventAction) {
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN && ev.getDownTime() != sTopRightCcPullDownTime) {
            clearTopRightCcPull();
            return false;
        }
        sLastCcPullEventTime = evTime;
        sLastCcPullEventAction = action;
        Object handler = resolveCcEventHandler();
        if (handler != null) {
            invokeCcHandleExpandEvent(handler, ev);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            clearTopRightCcPull();
        }
        return true;
    }

    private static void clearTopRightCcPull() {
        sTopRightCcPulling = false;
        sTopRightCcPullDownTime = 0L;
        sLastCcPullEventTime = -1L;
        sLastCcPullEventAction = -1;
        invalidateCcStateCache();
    }

    private static boolean tryArmPullFromDown(MotionEvent ev) {
        if (ev == null || !canAcceptPullGesture()) return false;
        View root = currentRootView();
        if (root == null || !isStatusBarCaptureCoordinate(ev.getRawX())) return false;
        if (isOemShadeAlreadyExpanded()) return false;

        clearPullCapture();
        // Pre-attach hidden curtain & resolve host targets on ACTION_DOWN so Frame 0 beyond slop has zero creation hitch.
        Object panel = currentPanel();
        View nssl = currentNssl();
        if (panel != null && nssl != null) {
            ensureHostViewsCollected(panel, root, nssl);
            resolveNsslControllerInjector(panel, resolveNsslController(nssl));
        }
        currentRepoShowingFlow();
        LockShadeMaterial.prewarm(root.getContext());
        LockShadeBackdrop.prewarmCurtain(
                root.getContext(), sConfig, currentShadeWindowView(root), root, readDeviceCornerRadius(panel));
        LockShadeLayout.prewarmBottomBar(root);
        sLastPreDrawMaintenanceMs = 0L;
        sState = LockShadeState.ARMED;
        sPullCapturing = true;
        sPullAnchorProgress = 0f;
        sPullDownTime = ev.getDownTime();
        sPullPointerId = ev.getPointerId(0);
        sPullStartX = ev.getRawX();
        sPullStartY = ev.getRawY();
        sPullLastY = sPullStartY;
        sTouchSlopPx = readTouchSlopPx(root);
        sLastPullEventTime = ev.getEventTime();
        sLastPullEventAction = MotionEvent.ACTION_DOWN;
        sPullVel.reset(sPullStartY, ev.getEventTime());
        sVelocityTracker = VelocityTracker.obtain();
        sVelocityTracker.addMovement(ev);
        return true;
    }

    /**
     * Unified handler for {@link LockShadeState#ARMED} and {@link LockShadeState#PULLING}
     * events arriving via status bar, {@code handleExternalTouch}, or window dispatch.
     */
    public static boolean handlePullStreamEvent(MotionEvent ev) {
        if (ev == null) return false;
        int action = ev.getActionMasked();
        if (!sPullCapturing) {
            if (sState == LockShadeState.ARMED) sState = LockShadeState.IDLE;
            return false;
        }
        long evTime = ev.getEventTime();
        if (evTime == sLastPullEventTime && action == sLastPullEventAction) {
            return sPullCapturing || sState == LockShadeState.PULLING;
        }
        sLastPullEventTime = evTime;
        sLastPullEventAction = action;

        if (sVelocityTracker != null) {
            sVelocityTracker.addMovement(ev);
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                if (ev.getDownTime() != sPullDownTime) {
                    clearPullCapture();
                    if (sState == LockShadeState.ARMED) {
                        sState = LockShadeState.IDLE;
                        return false;
                    }
                    if (sState == LockShadeState.PULLING) {
                        // Never leave PULLING stranded without an active gesture or settle spring.
                        float target = LockShadeState.decideReleaseTargetProjected(
                                sProgress, 0f, LockShadeState.ORIGIN_PULL, false);
                        settleTo(target, 0f);
                        return true;
                    }
                    return false;
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float x = readPointerRawX(ev, sPullPointerId);
                float y = readPointerRawY(ev, sPullPointerId);
                sPullLastY = y;
                addMotionSamples(sPullVel, ev, sPullPointerId);
                if (sState == LockShadeState.ARMED) {
                    if (ev.getPointerCount() > 1) {
                        clearPullCapture();
                        sState = LockShadeState.IDLE;
                        return false;
                    }
                    int decision = LockShadeState.evaluateArmedMove(
                            x - sPullStartX, y - sPullStartY, sTouchSlopPx);
                    if (decision < 0) {
                        clearPullCapture();
                        sState = LockShadeState.IDLE;
                        return false;
                    }
                    if (decision == 0) {
                        return true;
                    }
                    sPullAnchorProgress = 0f;
                    // beginDragWithOffset immediately below drives the first applyProgress frame.
                    beginSession(0f, false, false);
                    if (sState != LockShadeState.PULLING) {
                        clearPullCapture();
                        sState = LockShadeState.IDLE;
                        return false;
                    }
                    // Smoothly spring from 0 to meet the finger across touchSlop (no jump, no lost travel).
                    float rawP = (y - sPullStartY) / pullTravelPx();
                    beginDragWithOffset(LockShadeState.PULLING, rawP, -rawP, 0f, false);
                    return true;
                }
                float travel = pullTravelPx();
                float rawP = sPullAnchorProgress + ((y - sPullStartY) / travel);
                updateDragTarget(rawP);
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = ev.getActionIndex();
                if (ev.getPointerId(idx) == sPullPointerId && ev.getPointerCount() > 1) {
                    int nextIdx = idx == 0 ? 1 : 0;
                    float oldX = readPointerRawX(ev, sPullPointerId);
                    float oldY = sPullLastY;
                    sPullPointerId = ev.getPointerId(nextIdx);
                    float nextRawX = ev.getRawX(nextIdx);
                    float nextRawY = ev.getRawY(nextIdx);
                    sPullStartX += (nextRawX - oldX);
                    sPullStartY += (nextRawY - oldY);
                    sPullLastY = nextRawY;
                    sPullVel.reset(nextRawY, ev.getEventTime());
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                int curState = sState;
                float travel = pullTravelPx();
                float velNorm = sPullVel.computeNormalizedVelocity(SystemClock.uptimeMillis(), travel);
                if (velNorm == 0f && action == MotionEvent.ACTION_UP && sVelocityTracker != null && travel > 1f) {
                    sVelocityTracker.computeCurrentVelocity(1000, 12000f);
                    velNorm = sVelocityTracker.getYVelocity(sPullPointerId) / travel;
                }
                clearPullCapture();
                if (curState == LockShadeState.ARMED) {
                    sState = LockShadeState.IDLE;
                    return true;
                }
                if (curState == LockShadeState.PULLING) {
                    boolean committed = action == MotionEvent.ACTION_UP;
                    float target = LockShadeState.decideReleaseTargetProjected(
                            sProgress, velNorm, LockShadeState.ORIGIN_PULL, committed);
                    settleTo(target, committed ? velNorm : 0f);
                }
                return true;
            }
            default:
                return true;
        }
    }

    private static void clearPullCapture() {
        resetVelocityTracker();
        sPullVel.clear();
        sPullCapturing = false;
        sPullAnchorProgress = 0f;
        sPullPointerId = MotionEvent.INVALID_POINTER_ID;
        sPullDownTime = 0L;
        sLastPullEventTime = -1L;
        sLastPullEventAction = -1;
    }

    public static void onNativeSwitchDown(MotionEvent ev, boolean blockedByChild) {
        if (ev == null) return;
        if (isTopRightCcPullMode()) {
            sSwitchBlockedByTouch = true;
            sNativeSwitchCandidate = false;
            sNativeSwitchDragging = false;
            return;
        }
        cleanupStuckSwitchIfNeeded();
        if (sIgnoredSwitchDownTime != 0L && ev.getDownTime() != sIgnoredSwitchDownTime) {
            sIgnoredSwitchDownTime = 0L;
        }
        sNativeSwitchDownTime = ev.getDownTime();
        sNativeSwitchDownX = ev.getRawX();
        sNativeSwitchDownY = ev.getRawY();
        sSwitchBlockedByTouch = blockedByChild || ev.getPointerCount() > 1;
        sNativeSwitchCandidate = !sSwitchBlockedByTouch;
        sNativeSwitchDragging = false;
        Object sw = currentSwitchController();
        if (sw != null) {
            Float slop = readSwitchFloat(sw, sSwFieldTouchSlop, "touchSlop");
            Float dist = readSwitchFloat(sw, sSwFieldSwitchDistance, "switchDistance");
            if (slop == null || slop <= 0f || dist == null || dist == 0f) {
                callSwitchMethod(sw, sSwMethodUpdateResources, "updateResources$12");
            }
            writeSwitchFloat(sw, sSwFieldInitX, "initX", sNativeSwitchDownX);
            writeSwitchFloat(sw, sSwFieldInitY, "initY", sNativeSwitchDownY);
            writeSwitchBool(sw, sSwFieldDragging, "dragging", false);
            writeSwitchBool(sw, sSwFieldSwitchIntercepted, "switchIntercepted", false);
        }
        Object vt = sSwitchVelocityTracker != null ? sSwitchVelocityTracker.get() : null;
        if (vt != null) {
            LockShadeReflection.callOrNull(vt, "clear");
            if (!sSwitchBlockedByTouch) {
                addSwitchVelocityMovement(vt, ev);
            }
        }
    }

    /** Disarms horizontal shade switching for the current pointer stream once NSSL owns scroll/swipe. */
    public static void cancelNativeSwitchCandidate() {
        sNativeSwitchCandidate = false;
        sSwitchBlockedByTouch = true;
    }

    /** True if the remaining MOVE/UP/CANCEL belongs to an aborted/cancelled switch gesture. */
    public static boolean isIgnoredSwitchGesture(MotionEvent ev) {
        if (ev == null || sIgnoredSwitchDownTime == 0L) return false;
        if (ev.getDownTime() != sIgnoredSwitchDownTime) {
            sIgnoredSwitchDownTime = 0L;
            return false;
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            sIgnoredSwitchDownTime = 0L;
        }
        return true;
    }

    public static boolean canAllowNativeSwitchIntercept() {
        return !isTopRightCcPullMode() && sState == LockShadeState.OPEN && !sSwitchBlockedByTouch;
    }

    public static Pair<Float, Float> nativeSwitchPanelBorder() {
        View root = currentRootView();
        int w = effectiveScreenWidthPx(root);
        if (root != null && root.getWidth() > 0) w = root.getWidth();
        if (w <= 0) return null;
        if (sCachedPanelBorder == null || sCachedBorderWidth != w) {
            sCachedPanelBorder = new Pair<>(0f, (float) w);
            sCachedBorderWidth = w;
        }
        return sCachedPanelBorder;
    }

    public static float nativeSwitchProgress() {
        if (!isControlCenterSwitching()) return 1f;
        Object pa = sSwitchProgressAnimator != null ? sSwitchProgressAnimator.get() : null;
        Float p = pa != null ? readSwitchFloat(pa, sPaFieldProgress, "_progress") : null;
        return p != null ? LockShadeState.clamp01(p) : 1f;
    }

    public static void onNativeSwitchSetSwitching(Object sw, boolean switching) {
        noteSwitchController(sw);
        sHasCachedNativeSwitching = true;
        sCachedNativeSwitching = switching;
        invalidateCcStateCache();
        if (switching && LockShadeState.isActive(sState)) {
            sSwitchingToCc = true;
            LockShadeHooks.requestFlowIndexSyncOnce();
            boolean fromCtrl = readSwitchBool(sw, sSwFieldFromCtrl, "fromCtrl", false);
            Object pa = sSwitchProgressAnimator != null ? sSwitchProgressAnimator.get() : null;
            if (!fromCtrl) {
                if (pa != null) {
                    writeSwitchFloat(pa, sPaFieldProgress, "_progress", 1f);
                }
                sSwitchFade = 1f;
            } else {
                Float p = pa != null ? readSwitchFloat(pa, sPaFieldProgress, "_progress") : null;
                sSwitchFade = p != null ? LockShadeState.clamp01(p) : 0f;
            }
        } else if (!switching) {
            sSwitchingToCc = false;
            sNativeSwitchDragging = false;
            sNativeSwitchCandidate = false;
            sSwitchFade = 1f;
            sSwitchNotifAlpha = 1f;
            sSwitchTransX = 0f;
            markShadeHandling(null, false);
            if (LockShadeState.isActive(sState) && !sPullCapturing) {
                applyProgress(sProgress);
                schedulePostSwitchIndexSync();
            }
        }
    }

    public static void onNativeSwitchTransXUpdated(Object notifHandler) {
        if (notifHandler == null || !LockShadeState.isActive(sState)) return;
        Object expected = sSwitchNotifHandler != null ? sSwitchNotifHandler.get() : null;
        if (expected != null && expected != notifHandler) return;
        View root = currentRootView();
        if (root == null) return;

        float tx = root.getTranslationX();
        Float alphaObj = readSwitchFloat(notifHandler, sNhFieldTriggerAlpha, "triggerAlpha");
        float notifAlpha = LockShadeState.clamp01(alphaObj != null ? alphaObj : 1f);
        float fade = nativeSwitchProgress();
        sSwitchTransX = tx;
        sSwitchNotifAlpha = notifAlpha;
        sSwitchFade = fade;

        for (int i = 0; i < sTranslateTargets.size(); i++) {
            View v = sTranslateTargets.get(i);
            if (v == null) continue;
            float baseTx = i < sTranslateBaseTx.size() ? sTranslateBaseTx.get(i) : 0f;
            float targetTx = (v == root) ? tx : (baseTx + tx);
            if (v.getTranslationX() != targetTx) v.setTranslationX(targetTx);
            if (v.getAlpha() != notifAlpha) v.setAlpha(notifAlpha);
        }
        for (int i = 0; i < sRevealTargets.size(); i++) {
            View v = sRevealTargets.get(i);
            if (v == null) continue;
            boolean hasAncestor = i < sRevealHasTranslateAncestor.size()
                    && Boolean.TRUE.equals(sRevealHasTranslateAncestor.get(i));
            float targetA = hasAncestor ? 1f : notifAlpha;
            if (v.getAlpha() != targetA) {
                v.setAlpha(targetA);
            }
        }
        int rootH = root.getHeight() > 0 ? root.getHeight() : Main.sScreenH;
        float ty = -(1f - sProgress) * rootH;
        float wpAlpha = LockShadeState.clamp01(sWallpaperFade);
        LockShadeBackdrop.updateSwitchFrame(
                sConfig, sProgress, fade, wpAlpha, LockShadeState.clamp01(sCurtainAlpha));
        notifyCompatFrame(tx, ty, notifAlpha, rootH, wpAlpha * fade);
    }

    public static boolean tryForwardNativeSwitchEvent(
            MotionEvent ev, io.github.libxposed.api.XposedInterface.Chain chain) {
        if (ev == null || sState != LockShadeState.OPEN || isTopRightCcPullMode()) return false;
        if (sNativeSwitchDragging) {
            return handleActiveNativeSwitchEvent(ev);
        }
        if (!sNativeSwitchCandidate) return false;
        Object sw = currentSwitchController();
        View root = currentRootView();
        ViewGroup shadeWin = currentShadeWindowView(root);
        if (sw == null || root == null || shadeWin == null) return false;

        int action = ev.getActionMasked();
        if (action != MotionEvent.ACTION_MOVE || ev.getPointerCount() > 1) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                sNativeSwitchCandidate = false;
            }
            return false;
        }

        float dx = ev.getRawX() - sNativeSwitchDownX;
        float dy = ev.getRawY() - sNativeSwitchDownY;
        float absDx = Math.abs(dx);
        float absDy = Math.abs(dy);
        Float slopObj = readSwitchFloat(sw, sSwFieldTouchSlop, "touchSlop");
        float slop = (slopObj != null && slopObj > 0f) ? slopObj : readTouchSlopPx(shadeWin);
        if (ev.getClassification() == MotionEvent.CLASSIFICATION_AMBIGUOUS_GESTURE) {
            Float mult = readSwitchFloat(sw, sSwFieldSlopMultiplier, "slopMultiplier");
            if (mult != null && mult > 0f) slop *= mult;
        }
        if (absDy > slop && absDy >= absDx) {
            sNativeSwitchCandidate = false;
            sSwitchBlockedByTouch = true;
            return false;
        }
        if (absDx <= slop || absDx <= absDy) {
            Object vt = sSwitchVelocityTracker != null ? sSwitchVelocityTracker.get() : null;
            if (vt != null) {
                addSwitchVelocityMovement(vt, ev);
            }
            return false;
        }
        if (!canAllowNativeSwitchIntercept()) {
            sNativeSwitchCandidate = false;
            return false;
        }
        Object switchable = callSwitchMethod(sw, sSwMethodIsSwitchable, "isSwitchable");
        if (!Boolean.TRUE.equals(switchable)) {
            return false;
        }
        Object handlingTarget = callSwitchMethod(sw, sSwMethodGetHandlingEventTarget, "getHandlingEventTarget");
        Object allowParent = handlingTarget != null
                ? LockShadeReflection.callOrNull(handlingTarget, "getAllowParentInterceptSwitchEvent")
                : null;
        if (Boolean.FALSE.equals(allowParent)) {
            sNativeSwitchCandidate = false;
            return false;
        }

        writeSwitchBool(sw, sSwFieldSwitchIntercepted, "switchIntercepted", true);
        LockShadeTouch.cancelDirectTarget(ev);
        markShadeHandling(shadeWin, true);
        try {
            shadeWin.onTouchEvent(ev);
        } catch (Throwable ignored) {
        }
        boolean latched = readSwitchBool(sw, sSwFieldDragging, "dragging", false) || isControlCenterSwitching();
        sNativeSwitchDragging = latched;
        if (!latched) {
            writeSwitchBool(sw, sSwFieldSwitchIntercepted, "switchIntercepted", false);
            markShadeHandling(shadeWin, false);
            sNativeSwitchCandidate = false;
            return false;
        }
        sNativeSwitchCandidate = false;
        return true;
    }

    public static boolean handleActiveNativeSwitchEvent(MotionEvent ev) {
        if (!sNativeSwitchDragging || ev == null) return false;
        Object sw = currentSwitchController();
        ViewGroup shadeWin = currentShadeWindowView(currentRootView());
        if (sw == null || shadeWin == null) {
            sNativeSwitchDragging = false;
            markShadeHandling(null, false);
            return false;
        }
        if (!Boolean.TRUE.equals(callSwitchMethod(sw, sSwMethodIsSwitchable, "isSwitchable"))) {
            abortNativeSwitch(ev);
            return true;
        }
        if (sNativeSwitchDownTime == 0L) {
            sNativeSwitchDownTime = ev.getDownTime();
        }
        int action = ev.getActionMasked();
        markShadeHandling(shadeWin, true);
        try {
            shadeWin.onTouchEvent(ev);
        } catch (Throwable ignored) {
        }
        boolean stillDragging = readSwitchBool(sw, sSwFieldDragging, "dragging", false);
        if (action == MotionEvent.ACTION_MOVE && !stillDragging) {
            if (isControlCenterSwitching()) {
                return true;
            }
            writeSwitchBool(sw, sSwFieldSwitchIntercepted, "switchIntercepted", false);
            markShadeHandling(null, false);
            sNativeSwitchDragging = false;
            sNativeSwitchCandidate = false;
            sIgnoredSwitchDownTime = ev.getDownTime();
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            markShadeHandling(null, false);
            sNativeSwitchDownTime = 0L;
            if (stillDragging) {
                abortNativeSwitch(ev);
            } else {
                sNativeSwitchDragging = false;
                sNativeSwitchCandidate = false;
                schedulePostSwitchIndexSync();
            }
            return true;
        }
        sNativeSwitchDragging = stillDragging;
        return true;
    }

    public static void onNativeSwitchSlideComplete() {
        Object sw = currentSwitchController();
        if (sw != null) {
            LockShadeReflection.callOrNull(sw, "onNotificationSlideAnimComplete");
        }
    }

    public static boolean onNativeSwitchShow() {
        if (!enabled() || LockShadeState.isActive(sState) || isTopRightCcPullMode()) return false;
        if (!Main.screenOn() || Main.realKeyguardLocked() || Main.bouncerShown() || isHeadsUpPinned()) {
            return false;
        }
        if (isBlockedByPhoneLandscape()) {
            return false;
        }
        if (currentPanel() == null || currentRootView() == null || currentNssl() == null) {
            return false;
        }
        clearPullCapture();
        beginSession(1f, true);
        if (sState != LockShadeState.PULLING) return false;
        Object sw = currentSwitchController();
        boolean swActive = isControlCenterSwitching();
        float initialFade = swActive ? nativeSwitchProgress() : 0f;
        sSwitchingToCc = true;
        Object nh = sSwitchNotifHandler != null ? sSwitchNotifHandler.get() : null;
        if (nh == null && sw != null) nh = LockShadeReflection.getObj(sw, "notification");
        Float trigA = nh != null ? readSwitchFloat(nh, sNhFieldTriggerAlpha, "triggerAlpha") : null;
        float clampedTrigA = trigA != null ? LockShadeState.clamp01(trigA) : 0f;
        sSwitchNotifAlpha = initialFade < 0.02f ? Math.min(clampedTrigA, initialFade) : clampedTrigA;
        sSwitchFade = initialFade;
        View root = currentRootView();
        sSwitchTransX = root != null ? root.getTranslationX() : 0f;
        LockShadeHooks.requestFlowIndexSyncOnce();
        enterOpen(true);
        boolean dragging = sw != null && readSwitchBool(sw, sSwFieldDragging, "dragging", false);
        sNativeSwitchDragging = dragging;
        sNativeSwitchCandidate = false;
        sSwitchBlockedByTouch = false;
        if (dragging) {
            markShadeHandling(currentShadeWindowView(currentRootView()), true);
        }
        sSwitchingToCc = isControlCenterSwitching();
        if (nh != null) {
            callSwitchMethod(nh, sNhMethodUpdateTransX, "updateTransX");
        }
        return LockShadeState.isActive(sState);
    }

    public static void exitToControlCenterSwitch() {
        if (!LockShadeState.isActive(sState) && sState != LockShadeState.ARMED) return;
        sExitingViaSwitchHide = true;
        try {
            endSession(true, "switch-hide-to-cc");
        } finally {
            sExitingViaSwitchHide = false;
        }
    }

    private static void abortNativeSwitch(MotionEvent ev) {
        sNativeSwitchCandidate = false;
        sNativeSwitchDragging = false;
        if (ev != null) {
            int act = ev.getActionMasked();
            sIgnoredSwitchDownTime = (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL)
                    ? 0L : ev.getDownTime();
        }
        markShadeHandling(null, false);
        Object sw = currentSwitchController();
        if (sw == null) return;
        boolean toCtrl = readSwitchBool(sw, sSwFieldFromCtrl, "fromCtrl", false);
        writeSwitchBool(sw, sSwFieldDragging, "dragging", false);
        writeSwitchBool(sw, sSwFieldSwitchIntercepted, "switchIntercepted", false);
        writeSwitchBool(sw, sSwFieldToCtrl, "toCtrl", toCtrl);
        Object pa = sSwitchProgressAnimator != null ? sSwitchProgressAnimator.get() : null;
        if (pa != null) {
            invokeSwitchSetProgress(pa, toCtrl ? 0f : 1f, false);
        }
        Object nh = sSwitchNotifHandler != null ? sSwitchNotifHandler.get() : null;
        if (nh != null) {
            LockShadeReflection.callOrNull(nh, "setTriggerAppeared", Boolean.valueOf(!toCtrl), Boolean.TRUE);
        }
        Object ccHandler = LockShadeReflection.getObj(sw, "controlCenter");
        if (ccHandler != null) {
            LockShadeReflection.callOrNull(ccHandler, "setTriggerAppeared", Boolean.valueOf(toCtrl), Boolean.TRUE);
        }
        resetSwitchVisuals();
    }

    private static void invokeSwitchSetProgress(Object pa, float value, boolean tryTwoArg) {
        if (pa == null) return;
        if (tryTwoArg) {
            try {
                Xp.callMethod(pa, "setProgress", Float.valueOf(value), Boolean.FALSE);
                return;
            } catch (Throwable ignored) {
            }
            try {
                Xp.callMethod(pa, "setProgress", Float.valueOf(value));
            } catch (Throwable ignored) {
            }
        } else {
            try {
                Xp.callMethod(pa, "setProgress", Float.valueOf(value));
                return;
            } catch (Throwable ignored) {
            }
            try {
                Xp.callMethod(pa, "setProgress", Float.valueOf(value), Boolean.FALSE);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void cleanupStuckSwitchIfNeeded() {
        Object sw = currentSwitchController();
        if (sw == null || !LockShadeState.isActive(sState) || sNativeSwitchDragging) return;
        if (readSwitchBool(sw, sSwFieldSwitching, "switching", false)
                && !readSwitchBool(sw, sSwFieldDragging, "dragging", false)
                && readSwitchBool(sw, sSwFieldToCtrl, "toCtrl", false)
                && isControlCenterExpanded()) {
            exitToControlCenterSwitch();
        }
    }

    private static void resetSwitchVisuals() {
        sSwitchingToCc = false;
        sSwitchFade = 1f;
        sSwitchNotifAlpha = 1f;
        sSwitchTransX = 0f;
        sNativeSwitchDragging = false;
        sNativeSwitchCandidate = false;
        sSwitchBlockedByTouch = false;
        if (LockShadeState.isActive(sState)) {
            applyProgress(sProgress);
        }
    }

    private static float smoothstep01(float x) {
        float c = LockShadeState.clamp01(x);
        return c * c * (3f - 2f * c);
    }

    private static void markShadeHandling(ViewGroup shadeWin, boolean active) {
        if (active) {
            if (sSwitchShadeHandling) return;
            Object th = resolveShadeTouchHandler(shadeWin);
            if (th != null) {
                sSwitchShadeHandling = true;
            }
        } else {
            sSwitchShadeHandling = false;
            Object th = resolveShadeTouchHandler(shadeWin);
            if (th != null) {
                LockShadeReflection.setBool(th, "shadeHandling", false);
            }
        }
    }

    private static Object resolveShadeTouchHandler(ViewGroup shadeWin) {
        Object th = sSwitchShadeTouchHandler != null ? sSwitchShadeTouchHandler.get() : null;
        if (th != null) return th;
        ViewGroup win = shadeWin != null ? shadeWin : currentShadeWindowView(currentRootView());
        if (win == null) return null;
        Object ih = LockShadeReflection.getObj(win, "mInteractionEventHandler");
        Object owner = ih != null ? LockShadeReflection.getObj(ih, "this$0") : null;
        th = owner != null ? LockShadeReflection.getObj(owner, "mShadeTouchHandler") : null;
        if (th != null) sSwitchShadeTouchHandler = new WeakReference<>(th);
        return th;
    }

    static View currentNotificationContainer() {
        return currentNotificationContainer(currentPanel());
    }

    private static View currentNotificationContainer(Object panel) {
        View cached = sCachedNotifContainer != null ? sCachedNotifContainer.get() : null;
        if (cached != null && cached.isAttachedToWindow()) {
            return cached;
        }
        if (panel == null) return cached;
        Object ncObj = null;
        if (sPanelFieldNotifContainer == null) {
            sPanelFieldNotifContainer = LockShadeReflection.findField(panel.getClass(), "notificationContainer");
        }
        if (sPanelFieldNotifContainer != null && sPanelFieldNotifContainer.getDeclaringClass().isInstance(panel)) {
            try {
                ncObj = sPanelFieldNotifContainer.get(panel);
            } catch (Throwable ignored) {
            }
        } else {
            ncObj = LockShadeReflection.getObj(panel, "notificationContainer");
        }
        if (ncObj instanceof View) {
            View v = (View) ncObj;
            sCachedNotifContainer = new WeakReference<>(v);
            return v;
        }
        return cached;
    }

    private static void resetSwitchHandler(Object handler) {
        if (handler == null) return;
        Object anim = LockShadeReflection.callOrNull(handler, "getAnim");
        if (anim == null) anim = LockShadeReflection.getObj(handler, "anim");
        if (anim != null) LockShadeReflection.callOrNull(anim, "cancel");
        writeSwitchBool(handler, sNhFieldSlideAnimating, "slideAnimating", false);
        LockShadeReflection.callOrNull(handler, "setTriggerAppeared", Boolean.TRUE, Boolean.FALSE);
        writeSwitchFloat(handler, sNhFieldTriggerProgress, "triggerProgress", 0f);
        writeSwitchFloat(handler, sNhFieldTriggerAlpha, "triggerAlpha", 1f);
        callSwitchMethod(handler, sNhMethodUpdateTransX, "updateTransX");
        Object shade = LockShadeReflection.getObj(handler, "shade");
        if (shade == null) shade = LockShadeReflection.callOrNull(handler, "getShade");
        Object container = shade != null ? LockShadeReflection.callOrNull(shade, "getContainer") : null;
        if (container instanceof View) {
            ((View) container).setAlpha(1f);
        }
    }

    private static void schedulePostSwitchIndexSync() {
        LockShadeHooks.invalidateLayoutIndexSyncCache();
        View nssl = currentNssl();
        if (nssl == null || !LockShadeState.isActive(sState)) return;
        sPostSwitchSyncRemaining = 2;
        Gen.removeCallbacksOn(nssl, POST_SWITCH_SYNC_RUNNABLE);
        Gen.postOnAnimation(nssl, POST_SWITCH_SYNC_RUNNABLE);
    }

    private static void runPostSwitchIndexSync() {
        if (!Gen.live() || !LockShadeState.isActive(sState)) {
            sPostSwitchSyncRemaining = 0;
            return;
        }
        View nssl = currentNssl();
        if (nssl == null || !nssl.isAttachedToWindow()) {
            sPostSwitchSyncRemaining = 0;
            return;
        }
        LockShadeReflection.callOrNull(nssl, "updateStackPosition", Boolean.FALSE);
        LockShadeReflection.callOrNull(nssl, "requestChildrenUpdate");
        if (--sPostSwitchSyncRemaining > 0) {
            Gen.postOnAnimation(nssl, POST_SWITCH_SYNC_RUNNABLE);
        }
    }

    private static void notifySwitchExpandChanged(boolean expanded) {
        if (expanded && isTopRightCcPullMode()) return;
        Object sw = currentSwitchController();
        if (expanded && sw != null && !isControlCenterSwitching()) {
            Object pa = sSwitchProgressAnimator != null ? sSwitchProgressAnimator.get() : null;
            if (pa != null) {
                writeSwitchFloat(pa, sPaFieldProgress, "_progress", 1f);
            }
            LockShadeReflection.callOrNull(sw, "performProgressChanged");
        }
        Object nh = sSwitchNotifHandler != null ? sSwitchNotifHandler.get() : null;
        if (nh == null && sw != null) nh = LockShadeReflection.getObj(sw, "notification");
        if (nh != null) {
            LockShadeReflection.callOrNull(nh, "onExpandChanged", Boolean.valueOf(expanded));
        }
    }

    private static Object currentSwitchController() {
        Object sw = sSwitchController != null ? sSwitchController.get() : null;
        if (sw != null) return sw;
        Object th = resolveShadeTouchHandler(null);
        if (th != null) {
            Object impl = LockShadeReflection.getObj(th, "shadeSwitchControllerImpl");
            if (impl != null) {
                noteSwitchController(impl);
                return impl;
            }
        }
        return null;
    }

    private static void resetNativeSwitchOnExit() {
        if (!sExitingViaSwitchHide && sNativeSwitchDragging && sNativeSwitchDownTime != 0L) {
            sIgnoredSwitchDownTime = sNativeSwitchDownTime;
        }
        sNativeSwitchDownTime = 0L;
        Object sw = currentSwitchController();
        if (sw != null) {
            callSwitchMethod(sw, sSwMethodUpdateResources, "updateResources$12");
        }
        if (!sExitingViaSwitchHide && sw != null && readSwitchBool(sw, sSwFieldSwitching, "switching", false)) {
            boolean ccUp = isControlCenterExpanded();
            Object pa = sSwitchProgressAnimator != null ? sSwitchProgressAnimator.get() : null;
            Object nh = sSwitchNotifHandler != null ? sSwitchNotifHandler.get() : null;
            if (nh == null) nh = LockShadeReflection.getObj(sw, "notification");
            writeSwitchBool(sw, sSwFieldToCtrl, "toCtrl", ccUp);
            // Mark dragging=true before cancelling anim so onCancel -> tryFinishSwitching does not re-enter early.
            writeSwitchBool(sw, sSwFieldDragging, "dragging", true);
            Object anim = pa != null ? LockShadeReflection.getObj(pa, "anim") : null;
            if (anim != null) LockShadeReflection.callOrNull(anim, "cancel");
            writeSwitchBool(sw, sSwFieldDragging, "dragging", false);
            writeSwitchBool(sw, sSwFieldSwitchIntercepted, "switchIntercepted", false);
            writeSwitchBool(sw, sSwFieldProgressAnimating, "progressAnimating", false);
            if (nh != null) writeSwitchBool(nh, sNhFieldSlideAnimating, "slideAnimating", false);
            if (pa != null) {
                invokeSwitchSetProgress(pa, ccUp ? 0f : 1f, true);
            }
            LockShadeReflection.callOrNull(sw, "setSwitching", Boolean.FALSE);
            resetSwitchHandler(nh);
            resetSwitchHandler(LockShadeReflection.getObj(sw, "controlCenter"));
        } else if (sw != null) {
            writeSwitchBool(sw, sSwFieldDragging, "dragging", false);
            writeSwitchBool(sw, sSwFieldSwitchIntercepted, "switchIntercepted", false);
        }
        Object vt = sSwitchVelocityTracker != null ? sSwitchVelocityTracker.get() : null;
        if (vt != null) LockShadeReflection.callOrNull(vt, "clear");
        markShadeHandling(null, false);
        sNativeSwitchCandidate = false;
        sNativeSwitchDragging = false;
        sSwitchBlockedByTouch = false;
        sSwitchFade = 1f;
        sSwitchNotifAlpha = 1f;
        sSwitchTransX = 0f;
        notifySwitchExpandChanged(false);
    }

    static void prepareHostForOpenTouch() {
        Object panel = currentPanel();
        View nc = currentNotificationContainer(panel);
        if (nc != null) {
            if (nc.getVisibility() != View.VISIBLE) nc.setVisibility(View.VISIBLE);
            if (nc.getAlpha() < 0.99f) nc.setAlpha(1f);
            if (Build.VERSION.SDK_INT >= 29 && nc.getTransitionAlpha() < 0.99f) {
                nc.setTransitionAlpha(1f);
            }
        }
        View nssl = currentNssl();
        if (nssl == null) return;
        if (nssl.getVisibility() != View.VISIBLE) nssl.setVisibility(View.VISIBLE);
        if (nssl.getAlpha() < 0.99f) nssl.setAlpha(1f);
        if (Build.VERSION.SDK_INT >= 29 && nssl.getTransitionAlpha() < 0.99f) {
            nssl.setTransitionAlpha(1f);
        }
        if (!getCachedBool(nssl, resolveNsslField(nssl, 0), "mScrollingEnabled", true)) {
            LockShadeReflection.callOrNull(nssl, "setScrollingEnabled", Boolean.TRUE);
        }
        if (!getCachedBool(nssl, resolveNsslField(nssl, 1), "mIsExpanded", true)) {
            LockShadeReflection.callOrNull(nssl, "setIsExpanded", Boolean.TRUE);
        }
        syncExpandControllerFields();
        setCachedBool(nssl, resolveNsslField(nssl, 2), "mDisallowScrollingInThisMotion", false);
        setCachedBool(nssl, resolveNsslField(nssl, 3), "mDisallowDismissInThisMotion", false);

        if (sPreparedTouchSessionGen != sSessionGen) {
            sPreparedTouchSessionGen = sSessionGen;
            Object inj = resolveNsslControllerInjector(panel, resolveNsslController(nssl));
            if (inj != null) {
                Object vm = resolveLazyOrProvider(LockShadeReflection.getObj(inj, "notifContainerViewModel"));
                if (vm != null) {
                    LockShadeLayout.noteNotifViewModel(vm);
                }
                int h = nssl.getHeight();
                if (h > 0) {
                    if (sInjFieldStackingBottom == null || !sInjFieldStackingBottom.getDeclaringClass().isInstance(inj)) {
                        sInjFieldStackingBottom = LockShadeReflection.findField(inj.getClass(), "stackingBottom");
                    }
                    Float sb = null;
                    if (sInjFieldStackingBottom != null) {
                        try {
                            sb = sInjFieldStackingBottom.getFloat(inj);
                        } catch (Throwable ignored) {
                        }
                    } else {
                        sb = LockShadeReflection.getFloat(inj, "stackingBottom");
                    }
                    if (sb != null && sb > 0f && sb < h * 0.75f) {
                        LockShadeReflection.callOrNull(inj, "updateStackingBottomForMiui", Float.valueOf((float) h));
                    }
                }
            }
        }
    }

    private static Field resolveNsslField(View nssl, int slot) {
        Class<?> cls = nssl.getClass();
        switch (slot) {
            case 0:
                if (sNsslFieldScrollingEnabled == null || !sNsslFieldScrollingEnabled.getDeclaringClass().isInstance(nssl)) {
                    sNsslFieldScrollingEnabled = LockShadeReflection.findField(cls, "mScrollingEnabled");
                }
                return sNsslFieldScrollingEnabled;
            case 1:
                if (sNsslFieldIsExpanded == null || !sNsslFieldIsExpanded.getDeclaringClass().isInstance(nssl)) {
                    sNsslFieldIsExpanded = LockShadeReflection.findField(cls, "mIsExpanded");
                }
                return sNsslFieldIsExpanded;
            case 2:
                if (sNsslFieldDisallowScroll == null || !sNsslFieldDisallowScroll.getDeclaringClass().isInstance(nssl)) {
                    sNsslFieldDisallowScroll = LockShadeReflection.findField(cls, "mDisallowScrollingInThisMotion");
                }
                return sNsslFieldDisallowScroll;
            case 3:
                if (sNsslFieldDisallowDismiss == null || !sNsslFieldDisallowDismiss.getDeclaringClass().isInstance(nssl)) {
                    sNsslFieldDisallowDismiss = LockShadeReflection.findField(cls, "mDisallowDismissInThisMotion");
                }
                return sNsslFieldDisallowDismiss;
            default:
                return null;
        }
    }

    private static boolean getCachedBool(Object obj, Field f, String fallback, boolean defVal) {
        if (f != null && f.getDeclaringClass().isInstance(obj)) {
            try {
                return f.getBoolean(obj);
            } catch (Throwable ignored) {
            }
        }
        return LockShadeReflection.getBoolOr(obj, fallback, defVal);
    }

    private static void setCachedBool(Object obj, Field f, String fallback, boolean val) {
        if (f != null && f.getDeclaringClass().isInstance(obj)) {
            try {
                f.setBoolean(obj, val);
                return;
            } catch (Throwable ignored) {
            }
        }
        LockShadeReflection.setBool(obj, fallback, val);
    }

    /**
     * Retries an {@code ACTION_DOWN} previously rejected by OEM {@code NSSL} bounds/numState guards
     * after LockShade already confirmed the pointer landed inside a visibly drawn notification row.
     */
    static boolean recoverAndDispatchNsslDown(View nssl, MotionEvent localDown) {
        if (nssl == null || localDown == null) return false;
        boolean beyondBottom = LockShadeReflection.getBoolOr(nssl, "mTouchBeyondStackingBottom", false);
        boolean discardedNum = LockShadeReflection.getBoolOr(nssl, "mTouchDiscardedByNumState", false);
        if (!beyondBottom && !discardedNum) return false;

        Object inj = resolveNsslControllerInjector(currentPanel(), resolveNsslController(nssl));
        if (beyondBottom) {
            LockShadeReflection.setBool(nssl, "mTouchBeyondStackingBottom", false);
            if (inj != null && nssl.getHeight() > 0) {
                LockShadeReflection.setFloat(inj, "stackingBottom", (float) nssl.getHeight());
            }
        }
        if (!discardedNum) {
            if (nssl.dispatchTouchEvent(localDown)) return true;
            discardedNum = LockShadeReflection.getBoolOr(nssl, "mTouchDiscardedByNumState", false);
            if (!discardedNum) return false;
        }
        if (inj == null) return false;

        LockShadeReflection.setBool(nssl, "mTouchDiscardedByNumState", false);
        Integer prevState = LockShadeReflection.getInt(inj, "statusBarState");
        int restoreState = prevState != null ? prevState : 1;
        LockShadeReflection.setInt(inj, "statusBarState", 0);
        try {
            return nssl.dispatchTouchEvent(localDown);
        } finally {
            LockShadeReflection.setInt(inj, "statusBarState", restoreState);
        }
    }

    /** Starts a LockShade pull/reveal session from {@link LockShadeState#IDLE}. */
    public static void beginSession(float initialProgress) {
        beginSession(initialProgress, false, true);
    }

    private static void beginSession(float initialProgress, boolean fromNativeSwitch) {
        beginSession(initialProgress, fromNativeSwitch, !fromNativeSwitch);
    }

    private static void beginSession(
            float initialProgress, boolean fromNativeSwitch, boolean applyInitial) {
        if (Main.realKeyguardLocked() || !Main.screenOn() || isBlockedByPhoneLandscape()) return;
        View root = currentRootView();
        Object panel = currentPanel();
        View nssl = currentNssl();
        if (root == null || panel == null || nssl == null) return;

        ensureHostViewsCollected(panel, root, nssl);
        snapshotHostState(panel, root, nssl);
        sStartOrientation = root.getResources().getConfiguration().orientation;
        sSessionGen++;
        sAnimGen++;
        sOemExpandedDriftCount = 0;
        sOffsetActive = false;
        sOffsetSpring.stop();
        sPreparedTouchSessionGen = -1L;
        LockShadeHooks.invalidateLayoutIndexSyncCache();
        sState = LockShadeState.PULLING;
        sTarget = 1f;
        sWallpaperFade = fromNativeSwitch ? 1f : 0f;
        sWallpaperFadeStart = sWallpaperFade;
        sCatchWallpaperFade = 0f;
        sCatchWallpaperProgress = 0f;
        sCloseFadeStartProgress = 0f;
        sSettleFadeElapsedSec = 0f;
        sSettleFadeDurationSec = 0f;
        sCurtainAlpha = fromNativeSwitch ? 0f : 1f;
        sCurtainFadeOutActive = false;
        sCurtainFadeOutStart = 0f;
        sCurtainFadeOutElapsedSec = 0f;
        sSpoofingKeyguard = true;
        sTouchableReleasedForDismiss = false;
        boolean swActive = fromNativeSwitch && isControlCenterSwitching();
        sSwitchingToCc = fromNativeSwitch;
        if (fromNativeSwitch) {
            sSwitchFade = swActive ? nativeSwitchProgress() : 0f;
            sSwitchNotifAlpha = sSwitchFade;
            sSwitchTransX = root.getTranslationX();
        } else {
            sSwitchNotifAlpha = 1f;
            sSwitchFade = 1f;
            sSwitchTransX = 0f;
        }

        applySpoofedHostState(panel, root, nssl);
        for (int i = 0; i < sRevealTargets.size(); i++) {
            View v = sRevealTargets.get(i);
            if (v == null) continue;
            if (v.getScaleX() != 1f) v.setScaleX(1f);
            if (v.getScaleY() != 1f) v.setScaleY(1f);
        }
        ViewGroup shadeWin = currentShadeWindowView(root);
        clearNativeScrims(shadeWin);
        startTouchableInsetsOverride(shadeWin, true);
        boolean landscape = root.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        LockShadeBackdrop.show(
                root.getContext(), sConfig, landscape, readDeviceCornerRadius(panel),
                shadeWin, root);
        LockShadeBackdrop.hideDepthForeground(panel);
        final View ncNow = currentNotificationContainer(panel);
        if (ncNow != null) {
            LockShadeMaterial.applyNotificationContainerBlur(ncNow);
        }
        startPreDrawGuard(root);
        LockShadeLayout.keepOemNumStateHidden();
        notifyCompatState(true, root, nssl, panel);
        LockShadeNoSink.onBeginSession();
        if (applyInitial) {
            applyProgress(LockShadeState.clamp01(initialProgress));
        }
        final long gen = sSessionGen;
        Gen.post(() -> {
            if (!Gen.live() || !isActive() || sSessionGen != gen) return;
            syncSysUiStateFlag(true);
            applyTransparentBarTransitions(true);
            LockShadeMaterial.syncAll(currentNotificationContainer(), currentNssl(), true);
            com.os4.musiccover.island.MiniPlayerRuntime.onBuiltInShadeMaterialChanged();
        });
        Xp.log(TAG + "beginSession reveal=" + sRevealTargets.size()
                + " translate=" + sTranslateTargets.size()
                + " scrims=" + sScrimViews.size());
    }

    /** Unified cover slot ({wallpaperStage, wallpaperView}) inside LockShadeBackdrop. */
    public static View[] builtInCoverSlot() {
        return LockShadeBackdrop.builtInCoverSlot();
    }

    /**
     * Immediately catches an active settle spring on {@code ACTION_DOWN}, cancelling any pending
     * close teardown, restoring touchable insets if released, and injecting 22% of live spring
     * momentum into the recoil offset spring so fast mid-flight catches feel weighted.
     */
    public static float interruptSettleImmediate() {
        float caught = sProgress;
        if (sState == LockShadeState.IDLE) return caught;
        float prevVel = sSpring.isRunning() ? sSpring.velocity : 0f;
        beginDragWithOffset(
                LockShadeState.PULLING,
                caught,
                0f,
                prevVel * LockShadeSpring.CATCH_MOMENTUM_RATIO,
                true);
        return caught;
    }

    /** Halts any running settle spring cleanly without resetting progress or releasing touchable window. */
    public static void interruptSettleToPull(float caughtProgress) {
        if (sState == LockShadeState.IDLE) return;
        float clamped = LockShadeState.clamp01(caughtProgress);
        beginDragWithOffset(LockShadeState.PULLING, clamped, 0f, 0f, false);
    }

    /** Starts an interactive upward dismiss from {@code OPEN} with smooth entry catch-up from 1.0. */
    public static void beginInteractiveDismissWithOffset(float initialFingerProgress) {
        if (sState == LockShadeState.IDLE) return;
        float raw = LockShadeState.clamp01(initialFingerProgress);
        beginDragWithOffset(LockShadeState.DISMISSING, raw, 1f - raw, 0f, false);
    }

    public static void beginInteractiveDismiss(float downY) {
        if (sState == LockShadeState.IDLE) return;
        beginDragWithOffset(LockShadeState.DISMISSING, sProgress, 0f, 0f, false);
    }

    /**
     * Transitions into an active drag state ({@code PULLING} or {@code DISMISSING}) driven by
     * {@code clamp01(fingerTarget + offsetSpring.value)} so entry across touchSlop and mid-flight
     * catches never jump or dead-stop.
     */
    public static void beginDragWithOffset(
            int dragState,
            float fingerTarget,
            float initialOffset,
            float initialOffsetVel,
            boolean isCatch) {
        if (sState == LockShadeState.IDLE) return;
        sSpring.stop();
        sAnimGen++;
        float interruptedCurtainFloor = (dragState == LockShadeState.DISMISSING && sCurtainFadeOutActive)
                ? LockShadeState.clamp01(sCurtainAlpha)
                : 0f;
        sCurtainFadeOutActive = false;
        sCurtainFadeOutElapsedSec = 0f;
        sCurtainFadeOutStart = interruptedCurtainFloor;
        if (dragState == LockShadeState.PULLING) {
            sCurtainAlpha = 1f;
            float currentFade = LockShadeState.clamp01(sWallpaperFade);
            if (currentFade > 0.001f) {
                sCatchWallpaperFade = currentFade;
                sCatchWallpaperProgress = LockShadeState.clamp01(fingerTarget);
            } else {
                sCatchWallpaperFade = 0f;
                sCatchWallpaperProgress = 0f;
            }
        } else {
            sCatchWallpaperFade = 0f;
            sCatchWallpaperProgress = 0f;
        }
        sState = dragState;
        if (dragState != LockShadeState.OPEN) {
            HyperLightCompat.onBuiltInOpenPhaseChanged();
        }
        sTarget = dragState == LockShadeState.DISMISSING ? 0f : 1f;
        restoreTouchableIfReleased();
        sDragTargetProgress = fingerTarget;
        if (initialOffset != 0f || initialOffsetVel != 0f) {
            sOffsetActive = true;
            sOffsetSpring.startOffsetDecay(initialOffset, initialOffsetVel, isCatch);
        } else {
            sOffsetActive = false;
            sOffsetSpring.snapRaw(0f);
        }
        applyProgress(LockShadeState.clamp01(fingerTarget + (sOffsetActive ? sOffsetSpring.value : 0f)));
        if (sOffsetActive && sOffsetSpring.isRunning()) {
            sLastFrameNs = 0L;
            scheduleFrame();
        } else {
            sOffsetActive = false;
            cancelFrame();
        }
    }

    /**
     * Pure policy check: while the entry/catch offset spring is actively decaying and a
     * Choreographer animation frame is already queued for this vsync, defer {@code applyProgress}
     * from {@code ACTION_MOVE} to {@code FRAME_CB} (which runs in the same vsync right after
     * input) so the full view tree and backdrop aren't updated twice per frame.
     */
    public static boolean shouldDeferDragApplyToFrame(
            boolean offsetActive, boolean offsetRunning, boolean frameScheduled) {
        return offsetActive && offsetRunning && frameScheduled;
    }

    /** Updates the raw finger target progress while the offset spring decays toward 0. */
    public static void updateDragTarget(float fingerTarget) {
        if (sState == LockShadeState.IDLE) return;
        sDragTargetProgress = fingerTarget;
        boolean offsetRunning = sOffsetActive && sOffsetSpring.isRunning();
        if (shouldDeferDragApplyToFrame(sOffsetActive, offsetRunning, sFrameScheduled)) {
            return;
        }
        float displayed = LockShadeState.clamp01(
                fingerTarget + (sOffsetActive ? sOffsetSpring.value : 0f));
        applyProgress(displayed);
        if (offsetRunning) {
            scheduleFrame();
        }
    }

    public static void updateInteractiveProgress(float p) {
        if (sState == LockShadeState.IDLE) return;
        sOffsetActive = false;
        sOffsetSpring.stop();
        applyProgress(LockShadeState.clamp01(p));
    }

    private static void restoreTouchableIfReleased() {
        if (!sTouchableReleasedForDismiss) return;
        sTouchableReleasedForDismiss = false;
        Object wc = currentWindowController();
        if (wc != null) {
            LockShadeReflection.callOrNull(wc, "applyWindowLayoutParams");
        }
    }

    public static boolean canSwitchToControlCenter() {
        return currentSwitchController() != null
                || (sControlCenter != null && sControlCenter.get() != null);
    }

    public static void beginControlCenterSwitch() {
        if (sState == LockShadeState.IDLE) return;
        sSwitchingToCc = true;
    }

    public static void updateControlCenterSwitchDrag(float tx, float alpha) {
        View root = currentRootView();
        if (root == null || sState == LockShadeState.IDLE) return;
        int rootH = root.getHeight() > 0 ? root.getHeight() : Main.sScreenH;
        float clampedA = LockShadeState.clamp01(alpha);
        root.setTranslationX(tx);
        root.setAlpha(clampedA);
        notifyCompatFrame(tx, 0f, clampedA, rootH, clampedA);
    }

    public static void completeControlCenterSwitch() {
        sSwitchingToCc = false;
        Object cc = sControlCenter != null ? sControlCenter.get() : null;
        Object sw = sSwitchController != null ? sSwitchController.get() : null;
        endSession(true, "switch-to-cc");
        if (sw != null) {
            LockShadeReflection.setBool(sw, "toCtrl", true);
            LockShadeReflection.callOrNull(sw, "performProgressChanged");
        }
        if (cc != null) {
            Object inner = LockShadeReflection.getObj(cc, "controlCenter");
            if (inner != null) {
                if (LockShadeReflection.callOrNull(inner, "openPanel") == null) {
                    LockShadeReflection.callOrNull(inner, "expand");
                }
            }
            LockShadeReflection.callOrNull(cc, "animateExpandSettingsPanel", (String) null);
        }
    }

    public static void cancelControlCenterSwitch() {
        sSwitchingToCc = false;
        View root = currentRootView();
        if (root != null && sState != LockShadeState.IDLE) {
            int rootH = root.getHeight() > 0 ? root.getHeight() : Main.sScreenH;
            root.setTranslationX(0f);
            root.setAlpha(1f);
            notifyCompatFrame(0f, 0f, 1f, rootH, 1f);
        }
    }

    public static void settleTo(float target, float normalizedVelocity) {
        if (sState == LockShadeState.IDLE) return;
        boolean fromSettling = LockShadeState.isSettling(sState) && sSpring.isRunning();
        float fingerVel = Float.isFinite(normalizedVelocity) ? normalizedVelocity : 0f;
        float combinedVel;
        if (fromSettling) {
            combinedVel = sSpring.velocity;
        } else {
            combinedVel = fingerVel + (sOffsetActive ? sOffsetSpring.velocity : 0f);
        }
        sOffsetActive = false;
        sOffsetSpring.stop();

        float clampedTarget = LockShadeState.clamp01(target);
        if (clampedTarget >= 0.5f) {
            restoreTouchableIfReleased();
        }
        sTarget = clampedTarget;
        sState = clampedTarget >= 0.5f ? LockShadeState.SETTLING_OPEN : LockShadeState.SETTLING_CLOSE;
        HyperLightCompat.onBuiltInOpenPhaseChanged();
        sAnimGen++;
        sSpring.value = sProgress;
        sSpring.retarget(clampedTarget, combinedVel, fromSettling);
        sWallpaperFadeStart = LockShadeState.clamp01(sWallpaperFade);
        sCatchWallpaperFade = 0f;
        sCatchWallpaperProgress = 0f;
        sCloseFadeStartProgress = LockShadeState.clamp01(sProgress);
        sSettleFadeElapsedSec = 0f;
        float estDuration = sSpring.estimateSettleDurationSeconds();
        sSettleFadeDurationSec = clampedTarget >= 0.5f
                ? estDuration
                : LockShadeState.settleCloseWallpaperDuration(estDuration);
        sCurtainFadeOutActive = false;
        sCurtainFadeOutStart = 0f;
        sCurtainFadeOutElapsedSec = 0f;
        sCurtainAlpha = 1f;
        if (sSpring.isSettled()) {
            cancelFrame();
            if (clampedTarget >= 0.5f) {
                sWallpaperFade = 1f;
                sCurtainAlpha = sConfig.usesClassicBlurStyle() ? 0f : 1f;
                enterOpen();
            } else {
                sWallpaperFade = 0f;
                sCurtainAlpha = 0f;
                applyProgress(0f);
                scheduleDeferredClose();
            }
            return;
        }
        sLastFrameNs = 0L;
        scheduleFrame();
    }

    public static void dismissByTap() {
        if (sState == LockShadeState.IDLE || sState == LockShadeState.SETTLING_CLOSE) return;
        settleTo(0f, -1.8f);
    }

    public static void enterOpen() {
        enterOpen(false);
    }

    private static void enterOpen(boolean fromNativeSwitch) {
        if (sState == LockShadeState.IDLE) return;
        cancelFrame();
        sOffsetActive = false;
        sOffsetSpring.stop();
        sSpring.snap(1f);
        sAnimGen++;
        sState = LockShadeState.OPEN;
        sTarget = 1f;
        sWallpaperFade = 1f;
        sWallpaperFadeStart = 1f;
        sCatchWallpaperFade = 0f;
        sCatchWallpaperProgress = 0f;
        sCloseFadeStartProgress = 0f;
        sSettleFadeElapsedSec = 0f;
        sSettleFadeDurationSec = 0f;
        if (!fromNativeSwitch && sCurtainAlpha > 0.001f
                && !LockShadeBackdrop.hasOpaqueWallpaperAboveCurtain()) {
            sCurtainFadeOutStart = LockShadeState.clamp01(sCurtainAlpha);
            sCurtainFadeOutElapsedSec = 0f;
            sCurtainFadeOutActive = true;
            sLastFrameNs = 0L;
        } else {
            sCurtainAlpha = 0f;
            sCurtainFadeOutActive = false;
            sCurtainFadeOutStart = 0f;
            sCurtainFadeOutElapsedSec = 0f;
        }
        boolean needApplyInsets = sTouchableReleasedForDismiss;
        sTouchableReleasedForDismiss = false;
        syncExpandControllerFields();
        if (!fromNativeSwitch) {
            startTouchableInsetsOverride(currentShadeWindowView(currentRootView()), needApplyInsets);
        }
        applyProgress(1f);
        HyperLightCompat.onBuiltInOpenPhaseChanged();
        if (sCurtainFadeOutActive) {
            scheduleFrame();
        }
        View nssl = currentNssl();
        if (!fromNativeSwitch) {
            LockShadeLayout.onOpen();
            LockShadeNoSink.onOpen();
            LockShadeMaterial.applyNotificationContainerBlur(currentNotificationContainer(), false);
            if (nssl != null) {
                LockShadeReflection.callOrNull(nssl, "requestChildrenUpdate");
                LockShadeReflection.callOrNull(nssl, "updateStackPosition", Boolean.FALSE);
                final long gen = sSessionGen;
                Gen.post(() -> {
                    if (Gen.live() && isActive() && sSessionGen == gen) {
                        LockShadeMaterial.syncAll(currentNotificationContainer(), currentNssl(), false);
                    }
                });
            }
            com.os4.musiccover.clock.ClockRoom.reassertClockRoomImmediate();
        } else {
            // CC -> NC Frame 0 already applied container blur in beginSession() and primed noSink
            // in applyProgress(1f); defer bottom-bar layout and clock-room reassert to Frame +1
            // while the incoming panel is still near-transparent so the swipe start stays inside 8.3ms.
            if (nssl != null) {
                LockShadeReflection.callOrNull(nssl, "requestChildrenUpdate");
                LockShadeReflection.callOrNull(nssl, "updateStackPosition", Boolean.FALSE);
            }
            final long gen = sSessionGen;
            Gen.post(() -> {
                if (!Gen.live() || !isActive() || sSessionGen != gen) return;
                LockShadeLayout.onOpen();
                LockShadeNoSink.onOpen();
                com.os4.musiccover.clock.ClockRoom.reassertClockRoomImmediate();
            });
        }
        notifySwitchExpandChanged(true);
        Xp.log(TAG + "entered OPEN" + (fromNativeSwitch ? " (switch)" : ""));
    }

    public static void endSession(boolean restoreInstant, String reason) {
        endSession(restoreInstant, reason, false);
    }

    public static void endSession(boolean restoreInstant, String reason, boolean enteringKeyguard) {
        final boolean toKeyguard = enteringKeyguard
                || Main.realKeyguardLocked()
                || !Main.screenOn()
                || Main.bouncerShown();
        cancelFrame();
        sOffsetActive = false;
        sOffsetSpring.stop();
        sAnimGen++;
        sOemExpandedDriftCount = 0;
        sPostSwitchSyncRemaining = 0;
        View syncNssl = currentNssl();
        if (syncNssl != null) {
            Gen.removeCallbacksOn(syncNssl, POST_SWITCH_SYNC_RUNNABLE);
        }
        stopPreDrawGuard();
        // Coalesce WindowManager layout IPC with setForcePluginOpen(false, true) below;
        // early-return branches still flush once if insets override was actually active.
        boolean hadInsetsOverride = stopTouchableInsetsOverride(false);
        LockShadeHooks.invalidateLayoutIndexSyncCache();
        sTouchableReleasedForDismiss = false;
        clearPullCapture();
        LockShadeTouch.resetTracking();
        dismissActiveModalOnExit();
        sSwitchingToCc = false;
        sNativeSwitchDragging = false;
        clearTopRightCcPull();
        resetTopFadeMaskOnExit();

        if (sState == LockShadeState.ARMED) {
            sState = LockShadeState.IDLE;
            if (hadInsetsOverride) applyWindowLayoutParamsOnce();
            syncSysUiStateFlag(false);
            LockShadeBackdrop.hide(false);
            return;
        }
        if (sState == LockShadeState.IDLE && !sSpoofingKeyguard && !sSaved.valid) {
            if (hadInsetsOverride) applyWindowLayoutParamsOnce();
            syncSysUiStateFlag(false);
            LockShadeBackdrop.hide(false);
            return;
        }

        final long endedGen = ++sSessionGen;
        sProgress = 0f;
        sTarget = 0f;
        sWallpaperFade = 0f;
        sWallpaperFadeStart = 0f;
        sCatchWallpaperFade = 0f;
        sCatchWallpaperProgress = 0f;
        sCloseFadeStartProgress = 0f;
        sSettleFadeElapsedSec = 0f;
        sSettleFadeDurationSec = 0f;
        sCurtainAlpha = 0f;
        sCurtainFadeOutActive = false;
        sCurtainFadeOutStart = 0f;
        sCurtainFadeOutElapsedSec = 0f;
        sSpring.snap(0f);
        sSpoofingKeyguard = false;
        sState = LockShadeState.IDLE;

        syncSysUiStateFlag(false);
        // Preserve LOCKED pose on keyguard/screen-off exit so HyperPoster does not snap back to
        // UNLOCK if LockShade tears down before KeyguardService.onStartedGoingToSleep arrives.
        HyperPosterCompat.onLockShadeProgress(false, 0f, toKeyguard);
        notifyCompatFrame(0f, -Main.sScreenH, 0f, Main.sScreenH, 0f);
        notifyCompatState(false, currentRootView(), currentNssl(), currentPanel(), toKeyguard);

        // Release 0x484C5347 external-managed isolation BEFORE host teardown so SystemUI's
        // immediate unlocked/keyguard rebind passes are not skipped by HyperLight.
        LockShadeMaterial.releaseSfgIsolationOnExit();
        sRestoringHost = true;
        try {
            LockShadeBackdrop.restoreDepthForeground(currentPanel());
            LockShadeNoSink.restoreOnExit(toKeyguard);
            LockShadeLayout.onExit(toKeyguard);
            restoreHostState(restoreInstant, toKeyguard);
        } finally {
            sRestoringHost = false;
        }
        resetNativeSwitchOnExit();
        setForcePluginOpen(false, true);
        LockShadeBackdrop.hide(false);
        com.os4.musiccover.clock.ClockRoom.clearTransientEase();
        if (toKeyguard) {
            LockShadeMaterial.clearDressedRows();
            com.os4.musiccover.clock.ClockRoom.reassertClockRoom();
        } else {
            LockShadeMaterial.scheduleRestoreRowMaterials(endedGen);
        }
        Xp.log(TAG + "ended (" + reason + ", toKeyguard=" + toKeyguard + ")");
    }

    private static void applyProgress(float progress) {
        sProgress = LockShadeState.clamp01(progress);
        View root = currentRootView();
        if (root == null) return;
        int rootH = root.getHeight() > 0 ? root.getHeight() : Main.sScreenH;
        float ty = -(1f - sProgress) * rootH;
        boolean switching = isControlCenterSwitching() || sSwitchingToCc;
        float notifAlpha = switching ? sSwitchNotifAlpha : 1f;
        float switchFade = switching ? sSwitchFade : 1f;
        float tx = switching ? sSwitchTransX : 0f;
        if (sConfig.usesClassicBlurStyle()) {
            if (sState == LockShadeState.OPEN) {
                sWallpaperFade = 1f;
                sCurtainAlpha = 0f;
            } else {
                sWallpaperFade = LockShadeState.classicWallpaperAlpha(
                        sProgress, sConfig.classicFadeEndPercent);
                sCurtainAlpha = (sState == LockShadeState.SETTLING_CLOSE && sProgress <= 0.001f)
                        ? 0f : 1f;
            }
        } else if (sState == LockShadeState.OPEN) {
            sWallpaperFade = 1f;
            if (!sCurtainFadeOutActive) {
                sCurtainAlpha = 0f;
            }
        } else if (sState == LockShadeState.DISMISSING) {
            sWallpaperFade = LockShadeState.dismissWallpaperFadeAlpha(sProgress);
            sCurtainAlpha = Math.max(
                    sCurtainFadeOutStart, LockShadeState.dismissCurtainAlpha(sProgress));
        } else if (sState == LockShadeState.PULLING || LockShadeState.isSettling(sState)) {
            if (sState == LockShadeState.PULLING && sCatchWallpaperFade > 0.001f) {
                sWallpaperFade = LockShadeState.catchReverseFadeAlpha(
                        sProgress, sCatchWallpaperProgress, sCatchWallpaperFade);
            }
            if (sState == LockShadeState.SETTLING_CLOSE && sProgress <= 0.001f) {
                sCurtainAlpha = 0f;
            } else {
                sCurtainAlpha = 1f;
            }
        }
        float wpAlpha = LockShadeState.clamp01(sWallpaperFade);
        float curtainAlpha = LockShadeState.clamp01(sCurtainAlpha);
        float compatBackdropAlpha = wpAlpha * switchFade;

        for (int i = 0; i < sTranslateTargets.size(); i++) {
            View t = sTranslateTargets.get(i);
            if (t == null) continue;
            t.setTranslationY(ty);
            float baseTx = i < sTranslateBaseTx.size() ? sTranslateBaseTx.get(i) : 0f;
            float targetTx = switching ? ((t == root) ? tx : (baseTx + tx)) : ((t == root) ? 0f : baseTx);
            if (t.getTranslationX() != targetTx) {
                t.setTranslationX(targetTx);
            }
            if (t.getAlpha() != notifAlpha) {
                t.setAlpha(notifAlpha);
            }
        }
        for (int i = 0; i < sRevealTargets.size(); i++) {
            View v = sRevealTargets.get(i);
            if (v == null) continue;
            if (v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
            if (v.getScaleX() != 1f) v.setScaleX(1f);
            if (v.getScaleY() != 1f) v.setScaleY(1f);
            boolean hasAncestor = i < sRevealHasTranslateAncestor.size()
                    && Boolean.TRUE.equals(sRevealHasTranslateAncestor.get(i));
            float targetA = hasAncestor ? 1f : notifAlpha;
            if (v.getAlpha() != targetA) v.setAlpha(targetA);
        }

        View nssl = currentNssl();
        if (nssl != null) {
            if (nssl.getVisibility() != View.VISIBLE) nssl.setVisibility(View.VISIBLE);
            float targetNsslA = sNsslHasTranslateAncestor ? 1f : notifAlpha;
            if (nssl.getAlpha() != targetNsslA) nssl.setAlpha(targetNsslA);
            if (Build.VERSION.SDK_INT >= 29 && nssl.getTransitionAlpha() < 0.99f) {
                nssl.setTransitionAlpha(1f);
            }
        }
        Object panel = currentPanel();
        View nc = sCachedNotifContainer != null ? sCachedNotifContainer.get() : null;
        if (nc == null) nc = currentNotificationContainer(panel);
        if (nc != null) {
            if (nc.getVisibility() != View.VISIBLE) nc.setVisibility(View.VISIBLE);
            float targetNcA = sNcHasTranslateAncestor ? 1f : notifAlpha;
            if (nc.getAlpha() != targetNcA) nc.setAlpha(targetNcA);
            if (Build.VERSION.SDK_INT >= 29 && nc.getTransitionAlpha() < 0.99f) {
                nc.setTransitionAlpha(1f);
            }
        }

        ViewGroup shadeWin = currentShadeWindowView(root);
        LockShadeBackdrop.updateFrame(
                root.getContext(),
                sConfig,
                sState,
                sProgress,
                rootH,
                readDeviceCornerRadius(panel),
                shadeWin,
                root,
                switchFade,
                wpAlpha,
                curtainAlpha
        );
        if (LockShadeBackdrop.isSuperWallpaperActive()) {
            HyperPosterCompat.onLockShadeProgress(true, sProgress, sState == LockShadeState.OPEN);
        }
        LockShadeLayout.onProgress(sProgress);
        notifyCompatFrame(tx, ty, notifAlpha, rootH, compatBackdropAlpha);

        boolean releaseTouchable = LockShadeState.shouldReleaseTouchableOnDismiss(sState, sProgress, sTarget);
        if (releaseTouchable != sTouchableReleasedForDismiss) {
            sTouchableReleasedForDismiss = releaseTouchable;
            Object wc = currentWindowController();
            if (wc != null) {
                LockShadeReflection.callOrNull(wc, "applyWindowLayoutParams");
            }
        }
    }

    /** Pure pre-draw snap guard: only snap translationY back to 0 when truly settled OPEN. */
    public static boolean shouldSnapOpenInPreDraw(
            int state, boolean pullCapturing, boolean switching) {
        return state == LockShadeState.OPEN && !pullCapturing && !switching;
    }

    private static void onPreDrawCheck() {
        if (!LockShadeState.isActive(sState)) return;
        if (!Main.screenOn() || Main.realKeyguardLocked() || Main.bouncerShown()) {
            endSession(true, "auto-exit-keyguard", true);
            return;
        }
        // Fast-path skip all LockShade snap/maintenance/bottom-bar polling while Control Center
        // is actively pulling down or overlaid on top of LockShade (60/120Hz CC animation path).
        if (isOverlayControlCenterActive()) {
            return;
        }
        boolean switching = isControlCenterSwitching() || sSwitchingToCc;
        boolean openMaintenance = LockShadeState.shouldRunHeavyPreDrawMaintenance(sState);
        long now = openMaintenance ? SystemClock.uptimeMillis() : 0L;
        boolean runHeavy = openMaintenance && (now - sLastPreDrawMaintenanceMs) >= 120L;
        if (runHeavy) {
            sLastPreDrawMaintenanceMs = now;
            if (LockShadeState.shouldExitLockShadeOnControlCenter(
                    isTopRightCcPullMode(), switching, isControlCenterAppearing())) {
                endSession(true, "auto-exit-cc", false);
                return;
            }
            if (!switching && isOemShadeAlreadyExpanded()) {
                if (++sOemExpandedDriftCount >= 2) {
                    endSession(true, "auto-exit-oem-panel", false);
                    return;
                }
            } else {
                sOemExpandedDriftCount = 0;
            }
        }
        View root = currentRootView();
        if (root != null) {
            if (runHeavy) {
                Configuration cfg = root.getResources().getConfiguration();
                int orient = cfg.orientation;
                if (sStartOrientation != Configuration.ORIENTATION_UNDEFINED && orient != sStartOrientation) {
                    onHostConfigurationChanged(cfg);
                }
            }
            if (shouldSnapOpenInPreDraw(sState, sPullCapturing, switching)) {
                for (int i = 0; i < sTranslateTargets.size(); i++) {
                    View t = sTranslateTargets.get(i);
                    if (t != null && Math.abs(t.getTranslationY()) > 0.5f) {
                        t.setTranslationY(0f);
                    }
                }
                for (int i = 0; i < sRevealTargets.size(); i++) {
                    View v = sRevealTargets.get(i);
                    if (v == null) continue;
                    if (v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
                    if (v.getAlpha() < 0.99f) v.setAlpha(1f);
                }
            }
            if (runHeavy) {
                clearNativeScrims(currentShadeWindowView(root));
            }
        }
        if (runHeavy) {
            Object panel = currentPanel();
            if (panel != null && sSpoofingKeyguard
                    && !LockShadeReflection.getBoolOr(panel, "interceptInvisible", false)) {
                LockShadeReflection.setBool(panel, "interceptInvisible", true);
            }
        }
        View nssl = currentNssl();
        if (nssl != null && sSpoofingKeyguard && !switching) {
            if (nssl.getVisibility() != View.VISIBLE) nssl.setVisibility(View.VISIBLE);
            if (sState == LockShadeState.OPEN) {
                if (nssl.getAlpha() < 0.99f) nssl.setAlpha(1f);
                if (Build.VERSION.SDK_INT >= 29 && nssl.getTransitionAlpha() < 0.99f) {
                    nssl.setTransitionAlpha(1f);
                }
            }
        }
        if (runHeavy) {
            if (sSpoofingKeyguard) {
                suppressOemDismissView(null);
            }
            LockShadeLayout.keepOemNumStateHidden();
        }
        if (openMaintenance) {
            LockShadeLayout.onPreDrawTick();
            if (!switching) {
                syncLockShadeTopFadeMask();
            }
        }
    }

    /** Records the host's {@code MiuiFaceMaskInteractor} singleton for top transparency mask sync. */
    static void noteFaceMaskInteractor(Object interactor) {
        if (interactor != null) {
            sFaceMaskInteractor = new WeakReference<>(interactor);
        }
    }

    /**
     * Pure visibility policy for the native top transparency mask
     * ({@code KeyguardMaskFadeEffectController}).
     */
    public static boolean shouldShowTopFadeMask(
            boolean shadeOpen,
            boolean coverActive,
            float coverPushedBlockTop,
            Integer oemPushedClockTop) {
        if (!shadeOpen) return false;
        if (coverActive) {
            return Float.isFinite(coverPushedBlockTop);
        }
        return oemPushedClockTop != null;
    }

    /** Syncs the native top transparency mask while unlocked LockShade is settled OPEN. */
    private static void syncLockShadeTopFadeMask() {
        Object fmi = sFaceMaskInteractor != null ? sFaceMaskInteractor.get() : null;
        if (fmi == null) return;
        boolean coverActive = com.os4.musiccover.clock.ClockCollapse.active();
        float coverPushedTop = coverActive
                ? com.os4.musiccover.clock.ClockCollapse.pushedTopForMask()
                : Float.NaN;
        Integer oemPushedTop = coverActive ? null : readOemPushedClockTop(fmi);
        boolean wantVisible = shouldShowTopFadeMask(
                sState == LockShadeState.OPEN, coverActive, coverPushedTop, oemPushedTop);
        int fadeEndY = readFaceMaskInt(fmi, false);
        applyFaceMaskStateIfChanged(fmi, fadeEndY, wantVisible);
    }

    /**
     * Syncs the native top transparency mask on the real lockscreen when expanded cover mode
     * pushes the cover clock upward (the OEM flow checks OEM {@code minClockBottom}, which may
     * sit lower than the configured cover clock).
     */
    public static void syncRealLockscreenCoverMask(float coverPushedBlockTop) {
        Object fmi = sFaceMaskInteractor != null ? sFaceMaskInteractor.get() : null;
        if (fmi == null) {
            sRealLockCoverMaskApplied = false;
            return;
        }
        if (Float.isFinite(coverPushedBlockTop)) {
            int fadeEndY = readFaceMaskInt(fmi, isFaceAuthEnabled(fmi));
            sRealLockCoverMaskApplied = true;
            applyFaceMaskStateIfChanged(fmi, fadeEndY, true);
        } else if (sRealLockCoverMaskApplied) {
            sRealLockCoverMaskApplied = false;
            if (readOemPushedClockTop(fmi) == null) {
                int fadeEndY = readFaceMaskInt(fmi, isFaceAuthEnabled(fmi));
                applyFaceMaskStateIfChanged(fmi, fadeEndY, false);
            }
        }
    }

    private static void resetTopFadeMaskOnExit() {
        if (!sLastTopMaskVisible && !sRealLockCoverMaskApplied) return;
        sRealLockCoverMaskApplied = false;
        Object fmi = sFaceMaskInteractor != null ? sFaceMaskInteractor.get() : null;
        if (fmi != null) {
            int fadeEndY = readFaceMaskInt(fmi, false);
            applyFaceMaskStateIfChanged(fmi, fadeEndY, false);
        } else {
            sLastTopMaskVisible = false;
            sLastTopMaskFadeEndY = Integer.MIN_VALUE;
        }
    }

    private static Integer readOemPushedClockTop(Object fmi) {
        try {
            if (sFaceMaskClockInteractorField == null) {
                sFaceMaskClockInteractorField =
                        LockShadeReflection.findField(fmi.getClass(), "keyguardClockNotifInteractor");
            }
            Object clockIt = sFaceMaskClockInteractorField != null
                    ? sFaceMaskClockInteractorField.get(fmi)
                    : null;
            if (clockIt == null) return null;
            if (sClockTopPushedFlowField == null) {
                sClockTopPushedFlowField =
                        LockShadeReflection.findField(clockIt.getClass(), "clockTopPushedByNotifFlow");
            }
            Object flow = sClockTopPushedFlowField != null
                    ? sClockTopPushedFlowField.get(clockIt)
                    : null;
            if (flow == null) return null;
            Object val = LockShadeReflection.callOrNull(flow, "getValue");
            return val instanceof Integer ? (Integer) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isFaceAuthEnabled(Object fmi) {
        try {
            Object lazy = LockShadeReflection.getObj(fmi, "faceUnlockManagerLazy");
            Object mgr = lazy != null ? LockShadeReflection.callOrNull(lazy, "get") : null;
            Object res = mgr != null ? LockShadeReflection.callOrNull(mgr, "isFaceAuthEnabled") : null;
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readFaceMaskInt(Object fmi, boolean withFace) {
        try {
            if (withFace) {
                if (sFaceMaskFaceFadeEndYField == null) {
                    sFaceMaskFaceFadeEndYField =
                            LockShadeReflection.findField(fmi.getClass(), "faceFadeEndY");
                }
                if (sFaceMaskFaceFadeEndYField != null) {
                    return sFaceMaskFaceFadeEndYField.getInt(fmi);
                }
            }
            if (sFaceMaskNoFaceFadeEndYField == null) {
                sFaceMaskNoFaceFadeEndYField =
                        LockShadeReflection.findField(fmi.getClass(), "noFaceFadeEndY");
            }
            if (sFaceMaskNoFaceFadeEndYField != null) {
                return sFaceMaskNoFaceFadeEndYField.getInt(fmi);
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static void applyFaceMaskStateIfChanged(Object fmi, int fadeEndY, boolean visible) {
        if (visible == sLastTopMaskVisible && fadeEndY == sLastTopMaskFadeEndY) return;
        try {
            if (sFaceMaskStateField == null) {
                sFaceMaskStateField = LockShadeReflection.findField(fmi.getClass(), "_maskState");
            }
            Object stateFlow = sFaceMaskStateField != null ? sFaceMaskStateField.get(fmi) : null;
            if (stateFlow == null) return;
            if (sMaskStateCtor == null) {
                Class<?> stateCls = Class.forName(
                        "com.miui.interfaces.keyguard.IFaceMaskInteractor$MaskState",
                        false,
                        fmi.getClass().getClassLoader());
                sMaskStateCtor = stateCls.getDeclaredConstructor(int.class, boolean.class);
                sMaskStateCtor.setAccessible(true);
            }
            Object maskState = sMaskStateCtor.newInstance(fadeEndY, visible);
            LockShadeReflection.callOrNull(stateFlow, "setValue", maskState);
            sLastTopMaskVisible = visible;
            sLastTopMaskFadeEndY = fadeEndY;
        } catch (Throwable ignored) {
        }
    }

    private static void snapshotHostState(Object panel, View root, View nssl) {
        if (sSaved.valid) return;
        sSaved.valid = true;
        sSaved.interceptInvisible = LockShadeReflection.getBoolOr(panel, "interceptInvisible", false);
        sSaved.rootVisibility = root.getVisibility();
        sSaved.rootAlpha = root.getAlpha();
        sSaved.rootTransX = root.getTranslationX();
        sSaved.rootTransY = root.getTranslationY();
        sSaved.rootScaleX = root.getScaleX();
        sSaved.rootScaleY = root.getScaleY();

        sSaved.views.clear();
        for (int i = 0; i < sRevealTargets.size(); i++) {
            View v = sRevealTargets.get(i);
            if (v != null) sSaved.views.add(new SavedViewEntry(v));
        }
        ViewGroup shadeWin = currentShadeWindowView(root);
        if (shadeWin != null) {
            sSaved.hasShadeWindowBg = true;
            sSaved.shadeWindowBg = shadeWin.getBackground();
        } else {
            sSaved.hasShadeWindowBg = false;
            sSaved.shadeWindowBg = null;
        }

        sSaved.nsslScrollingEnabled = LockShadeReflection.getBoolOr(nssl, "mScrollingEnabled", false);
        sSaved.nsslExpanded = LockShadeReflection.getBoolOr(nssl, "mIsExpanded", false);
        Boolean expEn = LockShadeReflection.getBool(nssl, "mExpandingEnabled");
        if (expEn != null) {
            sSaved.hasNsslExpandingEnabled = true;
            sSaved.nsslExpandingEnabled = expEn;
        } else {
            sSaved.hasNsslExpandingEnabled = false;
            sSaved.nsslExpandingEnabled = !Main.realKeyguardLocked();
        }
        sSaved.nsslVisibility = nssl.getVisibility();
        sSaved.nsslAlpha = nssl.getAlpha();

        Object nsslCtrl = resolveNsslController(nssl);
        if (nsslCtrl != null) {
            Integer bar = LockShadeReflection.getInt(nsslCtrl, "mBarState");
            sSaved.nsslCtrlBarState = bar != null ? bar : -1;
        }
        Object inj = resolveNsslControllerInjector(panel, nsslCtrl);
        if (inj != null) {
            Integer lastBar = LockShadeReflection.getInt(inj, "lastStatusBarState");
            Integer stBar = LockShadeReflection.getInt(inj, "statusBarState");
            sSaved.injLastBarState = lastBar != null ? lastBar : -1;
            sSaved.injBarState = stBar != null ? stBar : -1;
            sSaved.injChangeToKeyguard = LockShadeReflection.getBoolOr(inj, "statusBarChangeToKeyguard", false);
        }

        Object expandCtrl = currentExpandController();
        if (expandCtrl != null) {
            Boolean vis = LockShadeReflection.getBool(expandCtrl, "visible");
            Boolean app = LockShadeReflection.getBool(expandCtrl, "appearance");
            if (vis != null && app != null) {
                sSaved.hasExpandVis = true;
                sSaved.expandVisible = vis;
                sSaved.expandAppearance = app;
            } else {
                sSaved.hasExpandVis = false;
            }
        }

        Object amb = currentAmbientState();
        if (amb != null) {
            Float hide = LockShadeReflection.getFloat(amb, "mHideAmount");
            Float exp = LockShadeReflection.getFloat(amb, "mExpansionFraction");
            Float app = LockShadeReflection.getFloat(amb, "mAppearFraction");
            Float trans = LockShadeReflection.getFloat(amb, "mStackTranslation");
            Float stackY = LockShadeReflection.getFloat(amb, "mStackY");
            Float overB = LockShadeReflection.getFloat(amb, "mOverScrollBottomAmount");
            sSaved.ambientHideAmount = hide != null ? hide : 0f;
            sSaved.ambientExpansionFraction = exp != null ? exp : 0f;
            sSaved.ambientAppearFraction = app != null ? app : 0f;
            sSaved.ambientStackTranslation = trans != null ? trans : 0f;
            sSaved.ambientStackY = stackY != null ? stackY : 0f;
            sSaved.ambientOverScrollBottom = overB != null ? overB : 0f;
            sSaved.ambientIsFlinging = LockShadeReflection.getBoolOr(amb, "mIsFlinging", false);
            sSaved.ambientFlingRequired = LockShadeReflection.getBoolOr(
                    amb, "mIsFlingRequiredAfterLockScreenSwipeUp", false);
            sSaved.ambientPanelAppeared = LockShadeReflection.getBoolOr(amb, "panelAppeared", false);
        }

        Object flow = resolveRepoShowingFlow(panel, nssl);
        if (flow != null) {
            Object val = LockShadeReflection.callOrNull(flow, "getValue");
            if (val instanceof Boolean) {
                sSaved.hasRepoVal = true;
                sSaved.repoShowingNotifs = (Boolean) val;
            }
        }
    }

    private static void applySpoofedHostState(Object panel, View root, View nssl) {
        LockShadeReflection.setBool(panel, "interceptInvisible", true);
        nudgeRemoteViewY(panel);

        Object flow = resolveRepoShowingFlow(panel, nssl);
        if (flow != null) {
            LockShadeReflection.callOrNull(flow, "setValue", Boolean.TRUE);
        }

        Object nsslCtrl = resolveNsslController(nssl);
        if (nsslCtrl != null) {
            LockShadeReflection.setInt(nsslCtrl, "mBarState", 1);
        }
        Object inj = resolveNsslControllerInjector(panel, nsslCtrl);
        if (inj != null) {
            LockShadeReflection.setInt(inj, "lastStatusBarState", 1);
            LockShadeReflection.setInt(inj, "statusBarState", 1);
            LockShadeReflection.setBool(inj, "statusBarChangeToKeyguard", true);
        }

        LockShadeReflection.callOrNull(nssl, "setExpandingEnabled", Boolean.FALSE);
        LockShadeReflection.callOrNull(nssl, "setStatusBarState", 1);
        LockShadeReflection.callOrNull(nssl, "setScrollingEnabled", Boolean.TRUE);
        LockShadeReflection.callOrNull(nssl, "setIsExpanded", Boolean.TRUE);

        Object amb = currentAmbientState();
        if (amb != null) {
            LockShadeReflection.setFloat(amb, "mHideAmount", 0f);
            LockShadeReflection.setFloat(amb, "mExpansionFraction", 1f);
            LockShadeReflection.setFloat(amb, "mAppearFraction", 1f);
            LockShadeReflection.setFloat(amb, "mStackTranslation", 0f);
            LockShadeReflection.setFloat(amb, "mOverScrollBottomAmount", 0f);
            LockShadeReflection.setBool(amb, "mIsFlinging", false);
            LockShadeReflection.setBool(amb, "mIsFlingRequiredAfterLockScreenSwipeUp", false);
            LockShadeReflection.setBool(amb, "panelAppeared", true);
            Float topPad = LockShadeReflection.getFloat(amb, "mTopPadding");
            if (topPad != null && topPad > 0f) {
                LockShadeReflection.setFloat(amb, "mStackY", topPad);
            }
        }
        clearPendingNsslEntryAnimations(nssl);
        clearResidualPanelAnimState(nssl);

        // Do NOT invoke expandCtrl.setVisible$2(true) / setAppearance(true) during beginSession:
        // calling those methods at progress=0 triggers OEM's unlocked panel appearance/empty-shade
        // text. Instead, write the backing fields quietly in enterOpen() / prepareHostForOpenTouch().

        for (int i = 0; i < sRevealTargets.size(); i++) {
            View v = sRevealTargets.get(i);
            if (v == null) continue;
            v.setVisibility(View.VISIBLE);
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setAlpha(1f);
            if (Build.VERSION.SDK_INT >= 29) {
                v.setTransitionAlpha(1f);
            }
        }
        nssl.setVisibility(View.VISIBLE);
        nssl.setAlpha(1f);
        if (Build.VERSION.SDK_INT >= 29) {
            nssl.setTransitionAlpha(1f);
        }

        clearNativeScrims(currentShadeWindowView(root));
        suppressOemDismissView(null);
        // Defer WindowManager layout IPC to startTouchableInsetsOverride immediately following in beginSession;
        // applyTransparentBarTransitions(true) runs asynchronously on the next frame.
        setForcePluginOpen(true, false, false);
    }

    private static void restoreHostState(boolean forceReset, boolean enteringKeyguard) {
        applyTransparentBarTransitions(false);

        if (!sSaved.valid) {
            sTranslateTargets.clear();
            sTranslateBaseTx.clear();
            sRevealTargets.clear();
            sRevealHasTranslateAncestor.clear();
            sScrimViews.clear();
            sCachedNotifContainer = null;
            sCachedDismissView = null;
            sNsslHasTranslateAncestor = false;
            sNcHasTranslateAncestor = false;
            return;
        }
        final boolean locked = enteringKeyguard || Main.realKeyguardLocked();
        Object panel = currentPanel();
        View root = currentRootView();
        View nssl = currentNssl();
        Object amb = currentAmbientState();

        if (panel != null) {
            LockShadeReflection.setBool(panel, "interceptInvisible", !locked && sSaved.interceptInvisible);
            nudgeRemoteViewY(panel);
        }

        Object flow = currentRepoShowingFlow();
        if (flow != null) {
            Boolean restoreShowing = locked
                    ? Boolean.TRUE
                    : (sSaved.hasRepoVal && sSaved.repoShowingNotifs != null
                            ? sSaved.repoShowingNotifs : Boolean.FALSE);
            if (!locked && restoreShowing) restoreShowing = Boolean.FALSE;
            LockShadeReflection.callOrNull(flow, "setValue", restoreShowing);
        }

        int restoreBarState = locked ? 1 : 0;
        Object nsslCtrl = resolveNsslController(nssl);
        if (nsslCtrl != null) {
            LockShadeReflection.setInt(nsslCtrl, "mBarState",
                    locked ? (sSaved.nsslCtrlBarState > 0 ? sSaved.nsslCtrlBarState : 1) : restoreBarState);
        }
        Object inj = resolveNsslControllerInjector(panel, nsslCtrl);
        if (inj != null) {
            if (locked || sSaved.injLastBarState >= 0) {
                LockShadeReflection.setInt(inj, "lastStatusBarState",
                        locked ? 1 : sSaved.injLastBarState);
            }
            LockShadeReflection.setInt(inj, "statusBarState", restoreBarState);
            LockShadeReflection.setBool(inj, "statusBarChangeToKeyguard", false);
        }

        Object expandCtrl = currentExpandController();
        if (expandCtrl != null) {
            if (!locked) {
                boolean vis = sSaved.hasExpandVis && sSaved.expandVisible;
                boolean app = sSaved.hasExpandVis && sSaved.expandAppearance;
                LockShadeReflection.callOrNull(expandCtrl, "setVisible$2", Boolean.valueOf(vis));
                LockShadeReflection.callOrNull(expandCtrl, "setAppearance", Boolean.valueOf(app));
            } else {
                // Quietly clear spoofed unlocked-panel flags so real keyguard never wakes with
                // NotificationPanelExpandController stuck visible/appearing.
                LockShadeReflection.setBool(expandCtrl, "visible", false);
                LockShadeReflection.setBool(expandCtrl, "appearance", false);
            }
        }

        if (nssl != null) {
            try {
                Object scroller = LockShadeReflection.getObj(nssl, "mScroller");
                if (scroller != null) {
                    LockShadeReflection.callOrNull(scroller, "abortAnimation");
                }
            } catch (Throwable ignored) {
            }
            if (inj != null) {
                try {
                    Object job = LockShadeReflection.getObj(inj, "scrollAnimationJob");
                    if (job != null) {
                        java.lang.reflect.Method cancel = LockShadeReflection.findMethod(
                                job.getClass(), "cancel", java.util.concurrent.CancellationException.class);
                        if (cancel != null) cancel.invoke(job, (Object) null);
                    }
                    LockShadeReflection.callOrNull(inj, "setIsAnimatingScroll", Boolean.FALSE);
                    LockShadeReflection.callOrNull(inj, "setIsBeingDragged", Boolean.FALSE);
                } catch (Throwable ignored) {
                }
            }
            if (!locked) {
                resetNotifContainerViewModelOnExit(inj);
            } else {
                cancelNotifContainerViewModelAnimationsOnKeyguard(inj);
            }
            LockShadeReflection.callOrNull(nssl, "setStatusBarState", restoreBarState);
            if (locked) {
                LockShadeReflection.callOrNull(nssl, "setExpandingEnabled", Boolean.FALSE);
                nssl.setAlpha(1f);
                if (Build.VERSION.SDK_INT >= 29) {
                    nssl.setTransitionAlpha(1f);
                }
            } else {
                LockShadeReflection.callOrNull(nssl, "setExpandingEnabled", sSaved.nsslExpandingEnabled);
                LockShadeReflection.callOrNull(nssl, "setScrollingEnabled", sSaved.nsslScrollingEnabled);
                LockShadeReflection.callOrNull(nssl, "setIsExpanded", sSaved.nsslExpanded);
                LockShadeReflection.callOrNull(nssl, "setOwnScrollY", 0);
                if (forceReset) {
                    nssl.setVisibility(sSaved.nsslVisibility);
                    nssl.setAlpha(sSaved.nsslAlpha);
                }
            }
        }

        if (amb != null) {
            if (locked) {
                // Keep keyguard AmbientState clean so real keyguard notifications never sink into the island row.
                LockShadeReflection.setFloat(amb, "mHideAmount", 0f);
                LockShadeReflection.setFloat(amb, "mExpansionFraction", 1f);
                LockShadeReflection.setFloat(amb, "mAppearFraction", 1f);
                LockShadeReflection.setFloat(amb, "mStackTranslation", 0f);
                LockShadeReflection.setFloat(amb, "mOverScrollBottomAmount", 0f);
                LockShadeReflection.setBool(amb, "mIsFlinging", false);
                LockShadeReflection.setBool(amb, "mIsFlingRequiredAfterLockScreenSwipeUp", false);
                LockShadeReflection.setFloat(amb, "mExpandingVelocity", 0f);
                LockShadeReflection.setBool(amb, "panelAppeared", true);
            } else {
                LockShadeReflection.setFloat(amb, "mHideAmount", sSaved.ambientHideAmount);
                LockShadeReflection.setFloat(amb, "mExpansionFraction", sSaved.ambientExpansionFraction);
                LockShadeReflection.setFloat(amb, "mAppearFraction", sSaved.ambientAppearFraction);
                LockShadeReflection.setFloat(amb, "mStackTranslation", sSaved.ambientStackTranslation);
                LockShadeReflection.setFloat(amb, "mStackY", sSaved.ambientStackY);
                LockShadeReflection.setFloat(amb, "mOverScrollBottomAmount", sSaved.ambientOverScrollBottom);
                LockShadeReflection.setFloat(amb, "mOverScrollTopAmount", 0f);
                LockShadeReflection.setFloat(amb, "mExpandingVelocity", 0f);
                LockShadeReflection.setBool(amb, "mIsFlinging", sSaved.ambientIsFlinging);
                LockShadeReflection.setBool(amb, "mIsFlingRequiredAfterLockScreenSwipeUp", sSaved.ambientFlingRequired);
                LockShadeReflection.setBool(amb, "panelAppeared", sSaved.ambientPanelAppeared);
            }
        }

        if (nssl != null) {
            LockShadeReflection.callOrNull(nssl, "requestChildrenUpdate");
            LockShadeReflection.callOrNull(nssl, "updateStackPosition", Boolean.FALSE);
        }

        if (!locked) {
            View notifContainer = currentNotificationContainer(panel);
            if (notifContainer != null) {
                LockShadeMaterial.restoreNotificationContainerBlur(notifContainer);
            }
        }

        if (!locked) {
            for (int i = 0; i < sSaved.views.size(); i++) {
                SavedViewEntry entry = sSaved.views.get(i);
                View v = entry.view.get();
                if (v == null) continue;
                v.setVisibility(entry.visibility);
                v.setAlpha(entry.alpha);
                if (Build.VERSION.SDK_INT >= 29) {
                    v.setTransitionAlpha(entry.transitionAlpha);
                }
                v.setScaleX(entry.scaleX);
                v.setScaleY(entry.scaleY);
                v.setTranslationX(entry.tx);
                v.setTranslationY(entry.ty);
            }
        } else {
            // Restore all clock/panel targets revealed or translated by LockShade so keyguard/AOD stays visible.
            for (int i = 0; i < sTranslateTargets.size(); i++) {
                View t = sTranslateTargets.get(i);
                if (t == null) continue;
                t.setTranslationX(0f);
                t.setTranslationY(0f);
                t.setScaleX(1f);
                t.setScaleY(1f);
                t.setAlpha(1f);
                if (Build.VERSION.SDK_INT >= 29) t.setTransitionAlpha(1f);
            }
            for (int i = 0; i < sRevealTargets.size(); i++) {
                View v = sRevealTargets.get(i);
                if (v == null) continue;
                v.setTranslationX(0f);
                v.setTranslationY(0f);
                v.setScaleX(1f);
                v.setScaleY(1f);
                v.setAlpha(1f);
                if (Build.VERSION.SDK_INT >= 29) v.setTransitionAlpha(1f);
            }
        }

        ViewGroup shadeWin = currentShadeWindowView(root);
        if (shadeWin != null && sSaved.hasShadeWindowBg) {
            shadeWin.setBackground(sSaved.shadeWindowBg);
        }
        sSaved.views.clear();
        sSaved.shadeWindowBg = null;
        sSaved.hasShadeWindowBg = false;

        if (root != null) {
            if (!locked) {
                root.setVisibility(sSaved.rootVisibility);
                root.setAlpha(sSaved.rootAlpha);
                root.setTranslationX(sSaved.rootTransX);
                root.setTranslationY(sSaved.rootTransY);
                root.setScaleX(sSaved.rootScaleX);
                root.setScaleY(sSaved.rootScaleY);
            } else {
                root.setTranslationX(0f);
                root.setTranslationY(0f);
                root.setScaleX(1f);
                root.setScaleY(1f);
                root.setAlpha(1f);
                if (Build.VERSION.SDK_INT >= 29) root.setTransitionAlpha(1f);
            }
        }

        if (panel != null) {
            LockShadeReflection.callOrNull(panel, "updateVisibility");
            LockShadeReflection.callOrNull(panel, "updateKeyguardElementsVisibility");
        }
        if (!locked) {
            Object dismissCtrl = sDismissViewController != null ? sDismissViewController.get() : null;
            if (dismissCtrl != null) {
                LockShadeReflection.callOrNull(dismissCtrl, "updateShow");
            }
        }
        if (shadeWin != null) {
            shadeWin.requestLayout();
            shadeWin.invalidate();
        }

        sSaved.valid = false;
    }

    private static void setForcePluginOpen(boolean open) {
        setForcePluginOpen(open, false);
    }

    private static void setForcePluginOpen(boolean open, boolean forceApply) {
        setForcePluginOpen(open, forceApply, true);
    }

    private static void setForcePluginOpen(boolean open, boolean forceApply, boolean applyLayout) {
        if (!forceApply && sForcePluginOpenApplied == open) return;
        sForcePluginOpenApplied = open;
        Object wc = currentWindowController();
        if (wc == null) return;
        LockShadeReflection.callOrNull(wc, "setForcePluginOpen", FORCE_PLUGIN_TOKEN, open);
        if (applyLayout) {
            LockShadeReflection.callOrNull(wc, "applyWindowLayoutParams");
        }
    }

    private static void applyTransparentBarTransitions(boolean transparent) {
        List<Object> copy;
        synchronized (sBarTransitions) {
            copy = new ArrayList<>(sBarTransitions.size());
            for (int i = sBarTransitions.size() - 1; i >= 0; i--) {
                Object bt = sBarTransitions.get(i).get();
                if (bt == null) sBarTransitions.remove(i);
                else copy.add(bt);
            }
        }
        for (Object bt : copy) {
            Object drawable = LockShadeReflection.getObj(bt, "mBarBackground");
            if (drawable != null && transparent) {
                LockShadeReflection.setFloat(drawable, "mOverrideAlpha", 1f);
                LockShadeReflection.setFloat(drawable, "mGradientAlpha", 0f);
            }
            LockShadeReflection.callOrNull(bt, "applyModeBackground", -1, 0, false);
        }
    }

    // ------------------------------------------------------------------ Host observers

    public static void noteKeyguardPanel(Object panel) {
        if (panel == null) return;
        WeakReference<Object> prev = sPanel;
        if (prev == null || prev.get() != panel) {
            sPanel = new WeakReference<>(panel);
        }
        Object rv = LockShadeReflection.getObj(panel, "keyguardRootView");
        if (rv instanceof View) sRootView = new WeakReference<>((View) rv);
        Object nssl = LockShadeReflection.getObj(panel, "notificationStackScrollLayout");
        if (nssl instanceof View) sNssl = new WeakReference<>((View) nssl);
        Object amb = LockShadeReflection.getObj(panel, "ambientState");
        if (amb != null) sAmbientState = new WeakReference<>(amb);
        Object wc = LockShadeReflection.getObj(panel, "notificationShadeWindowController");
        if (wc != null) sWindowController = new WeakReference<>(wc);
        Object cc = LockShadeReflection.getObj(panel, "controlCenterControllerImpl");
        if (cc != null) sControlCenter = new WeakReference<>(cc);
        if (!sPrewarmScheduled && enabled() && rv instanceof View) {
            sPrewarmScheduled = true;
            Gen.postDelayed(() -> {
                if (!Gen.live() || !enabled() || sState != LockShadeState.IDLE) return;
                View root = currentRootView();
                if (root != null && root.getContext() != null) {
                    LockShadeBackdrop.prewarmCurtain(
                            root.getContext(), sConfig, currentShadeWindowView(root), root,
                            readDeviceCornerRadius(currentPanel()));
                    LockShadeLayout.prewarmBottomBar(root);
                }
            }, 1500L);
        }
    }

    public static void noteNssl(Object nssl) {
        if (nssl instanceof View) sNssl = new WeakReference<>((View) nssl);
    }

    public static void noteNsslController(Object controller) {
        if (controller == null) return;
        sNsslController = new WeakReference<>(controller);
        Object view = LockShadeReflection.getObj(controller, "mView");
        if (view instanceof View) sNssl = new WeakReference<>((View) view);
        Object inj = LockShadeReflection.getObj(controller, "mNsslControllerInjector");
        if (inj != null) {
            Object expand = LockShadeReflection.getObj(inj, "notificationExpandController");
            Object resolved = resolveLazyOrProvider(expand);
            if (resolved != null) sExpandController = new WeakReference<>(resolved);
        }
    }

    public static void noteWindowController(Object wc) {
        if (wc != null) sWindowController = new WeakReference<>(wc);
    }

    public static void noteExpandController(Object ec) {
        if (ec != null) sExpandController = new WeakReference<>(ec);
    }

    public static void noteKeyguardRepository(Object repo) {
        if (repo == null) return;
        sKeyguardRepo = new WeakReference<>(repo);
        Object flow = extractShowingFlowFromRepo(repo);
        if (flow != null) sRepoShowingFlow = new WeakReference<>(flow);
    }

    private static Object extractShowingFlowFromRepo(Object repo) {
        if (repo == null) return null;
        Object stateFlow = LockShadeReflection.callOrNull(repo, "isShowingKeyguardNotification");
        if (stateFlow != null) {
            Object impl = LockShadeReflection.getObj(stateFlow, "$$delegate_0");
            if (impl != null) return impl;
            if (LockShadeReflection.callOrNull(stateFlow, "getValue") != null) return stateFlow;
        }
        Object prop = LockShadeReflection.getObj(repo, "isShowingKeyguardNotification");
        Object flow = prop != null ? LockShadeReflection.getObj(prop, "$$delegate_0") : null;
        if (flow == null) {
            flow = LockShadeReflection.getObj(repo, "isShowingKeyguardNotification$delegate");
        }
        return flow;
    }

    private static Object resolveRepoShowingFlow(Object panel, View nssl) {
        Object cached = currentRepoShowingFlow();
        if (cached != null) return cached;
        Object nsslCtrl = resolveNsslController(nssl);
        Object inj = resolveNsslControllerInjector(panel, nsslCtrl);
        if (inj != null) {
            Object vm = resolveLazyOrProvider(LockShadeReflection.getObj(inj, "notifContainerViewModel"));
            if (vm != null) {
                Object repo = resolveLazyOrProvider(LockShadeReflection.getObj(vm, "keyguardRepository"));
                if (repo != null) {
                    noteKeyguardRepository(repo);
                    return currentRepoShowingFlow();
                }
            }
        }
        return currentRepoShowingFlow();
    }

    private static Object resolveNsslController(View nssl) {
        Object ctrl = sNsslController != null ? sNsslController.get() : null;
        if (ctrl == null && nssl != null) {
            ctrl = LockShadeReflection.getObj(nssl, "mController");
            if (ctrl != null) noteNsslController(ctrl);
        }
        return ctrl;
    }

    private static Object resolveNsslControllerInjector(Object panel, Object nsslCtrl) {
        Object inj = sNsslControllerInjector != null ? sNsslControllerInjector.get() : null;
        if (inj == null && panel != null) {
            inj = LockShadeReflection.getObj(panel, "notificationStackScrollLayoutControllerInjector");
            if (inj != null) sNsslControllerInjector = new WeakReference<>(inj);
        }
        if (inj == null && nsslCtrl != null) {
            inj = LockShadeReflection.getObj(nsslCtrl, "mNsslControllerInjector");
            if (inj != null) sNsslControllerInjector = new WeakReference<>(inj);
        }
        return inj;
    }

    private static ViewGroup currentShadeWindowView(View root) {
        ViewGroup cached = sShadeWindowView != null ? sShadeWindowView.get() : null;
        if (cached != null && cached.isAttachedToWindow()) return cached;
        if (root != null && root.getParent() instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root.getParent();
            sShadeWindowView = new WeakReference<>(vg);
            return vg;
        }
        return cached;
    }

    private static boolean hasValidHostViewsCache(Object panel, View root, View nssl, long now) {
        if (sHostViewsCollectedAtMs <= 0L || (now - sHostViewsCollectedAtMs) > HOST_VIEWS_CACHE_TTL_MS) {
            return false;
        }
        if (sTranslateTargets.isEmpty() || sTranslateTargets.get(0) != root) {
            return false;
        }
        Object cachedPanel = sHostViewsPanelRef != null ? sHostViewsPanelRef.get() : null;
        View cachedNssl = sHostViewsNsslRef != null ? sHostViewsNsslRef.get() : null;
        if (cachedPanel != panel || cachedNssl != nssl) {
            return false;
        }
        for (int i = 0; i < sTranslateTargets.size(); i++) {
            View v = sTranslateTargets.get(i);
            if (v == null || !v.isAttachedToWindow()) return false;
        }
        return true;
    }

    private static void ensureHostViewsCollected(Object panel, View root, View nssl) {
        long now = SystemClock.uptimeMillis();
        if (hasValidHostViewsCache(panel, root, nssl, now)) {
            refreshTranslateBaseTx();
            return;
        }
        collectHostViews(panel, root, nssl);
    }

    private static void collectHostViews(Object panel, View root, View nssl) {
        sTranslateTargets.clear();
        sTranslateBaseTx.clear();
        sRevealTargets.clear();
        sRevealHasTranslateAncestor.clear();
        sScrimViews.clear();
        sCachedDismissView = null;

        ViewGroup shadeWin = currentShadeWindowView(root);
        Object kgPanelObj = LockShadeReflection.getObj(panel, "keyguardPanelView");
        View kgPanel = kgPanelObj instanceof View ? (View) kgPanelObj : null;

        Object clockInj = LockShadeReflection.getObj(panel, "keyguardClockInjector");
        View clockView = null;
        View clockChild0 = null;
        View secClock = null;
        if (clockInj != null) {
            Object cv = LockShadeReflection.getObj(clockInj, "keyguardClockView");
            if (cv instanceof View) clockView = (View) cv;
            Object sec = LockShadeReflection.callOrNull(clockInj, "getSecondaryClockLayerView");
            if (sec instanceof View) secClock = (View) sec;
        }
        if (clockView == null && root.getResources() != null) {
            try {
                int id = root.getResources().getIdentifier("miui_keyguard_clock_container", "id", "com.android.systemui");
                if (id != 0) clockView = root.findViewById(id);
            } catch (Throwable ignored) {
            }
        }
        if (clockView instanceof ViewGroup && ((ViewGroup) clockView).getChildCount() > 0) {
            clockChild0 = ((ViewGroup) clockView).getChildAt(0);
        }

        Object bottomInj = LockShadeReflection.getObj(panel, "keyguardBottomAreaInjector");
        View bottomArea = null;
        if (bottomInj != null) {
            Object ba = LockShadeReflection.getObj(bottomInj, "mKeyguardBottomAreaView");
            if (ba instanceof View) bottomArea = (View) ba;
        }
        Object infoObj = LockShadeReflection.getObj(panel, "keyguardInfoLayer");
        View infoLayer = infoObj instanceof View ? (View) infoObj : null;
        Object sigObj = LockShadeReflection.getObj(panel, "keyguardSignatureLayer");
        View sigLayer = sigObj instanceof View ? (View) sigObj : null;
        Object transObj = LockShadeReflection.getObj(panel, "keyguardTranslationInfo");
        View transInfo = transObj instanceof View ? (View) transObj : null;
        Object ncObj = LockShadeReflection.getObj(panel, "notificationContainer");
        View notifContainer = ncObj instanceof View ? (View) ncObj : null;

        addTranslateTarget(root);
        if (bottomArea != null && bottomArea != root && !isDescendantOf(bottomArea, root)) {
            addTranslateTarget(bottomArea);
        }
        if (notifContainer != null && notifContainer != root && !isDescendantOf(notifContainer, root)) {
            addTranslateTarget(notifContainer);
        }
        if (nssl != null && nssl != root && !isDescendantOf(nssl, root)
                && (notifContainer == null || (nssl != notifContainer && !isDescendantOf(nssl, notifContainer)))) {
            addTranslateTarget(nssl);
        }

        addUniqueUnderTree(sRevealTargets, root, root);
        addUniqueUnderTree(sRevealTargets, kgPanel, root);
        addUniqueUnderTree(sRevealTargets, clockView, root);
        addUniqueUnderTree(sRevealTargets, clockChild0, root);
        addUniqueUnderTree(sRevealTargets, secClock, root);
        addUniqueUnderTree(sRevealTargets, bottomArea, root);
        addUniqueUnderTree(sRevealTargets, infoLayer, root);
        addUniqueUnderTree(sRevealTargets, sigLayer, root);
        addUniqueUnderTree(sRevealTargets, transInfo, root);
        addUniqueUnderTree(sRevealTargets, notifContainer, root);
        addUniqueUnderTree(sRevealTargets, nssl, root);

        sCachedNotifContainer = notifContainer != null ? new WeakReference<>(notifContainer) : null;
        for (int i = 0; i < sRevealTargets.size(); i++) {
            sRevealHasTranslateAncestor.add(Boolean.valueOf(hasTranslateAncestor(sRevealTargets.get(i))));
        }
        sNsslHasTranslateAncestor = hasTranslateAncestor(nssl);
        sNcHasTranslateAncestor = hasTranslateAncestor(notifContainer);

        if (shadeWin != null) {
            scanScrimViews(shadeWin, 0, root);
        }
        sHostViewsPanelRef = new WeakReference<>(panel);
        sHostViewsNsslRef = new WeakReference<>(nssl);
        sHostViewsCollectedAtMs = SystemClock.uptimeMillis();
    }

    private static void addTranslateTarget(View v) {
        if (v == null || sTranslateTargets.contains(v)) return;
        sTranslateTargets.add(v);
        View root = currentRootView();
        sTranslateBaseTx.add(v == root ? 0f : v.getTranslationX());
    }

    private static void refreshTranslateBaseTx() {
        View root = currentRootView();
        sTranslateBaseTx.clear();
        boolean switching = isControlCenterSwitching() || sSwitchingToCc;
        float switchOffset = switching ? sSwitchTransX : 0f;
        for (int i = 0; i < sTranslateTargets.size(); i++) {
            View v = sTranslateTargets.get(i);
            if (v == null || v == root) {
                sTranslateBaseTx.add(0f);
            } else {
                sTranslateBaseTx.add(v.getTranslationX() - switchOffset);
            }
        }
    }

    private static void addUniqueUnderTree(List<View> dst, View candidate, View root) {
        if (candidate == null || dst.contains(candidate)) return;
        dst.add(candidate);
    }

    private static boolean isDescendantOf(View child, View ancestor) {
        if (child == null || ancestor == null) return false;
        View cur = child;
        for (int i = 0; i < 32; i++) {
            android.view.ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            if (p == ancestor) return true;
            cur = (View) p;
        }
        return false;
    }

    private static void scanScrimViews(ViewGroup vg, int depth, View keyguardRoot) {
        if (vg == null || depth > 4) return;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child == keyguardRoot) continue;
            if (child.getClass().getName().contains("Scrim") && !sScrimViews.contains(child)) {
                sScrimViews.add(child);
            }
            if (child instanceof ViewGroup) {
                scanScrimViews((ViewGroup) child, depth + 1, keyguardRoot);
            }
        }
    }

    private static void clearNativeScrims(ViewGroup shadeWin) {
        if (shadeWin == null) return;
        if (shadeWin.getBackground() != null) {
            shadeWin.setBackground(null);
        }
        boolean rescan = sScrimViews.isEmpty();
        if (!rescan) {
            for (int i = 0; i < sScrimViews.size(); i++) {
                if (!sScrimViews.get(i).isAttachedToWindow()) {
                    rescan = true;
                    break;
                }
            }
        }
        if (rescan) {
            sScrimViews.clear();
            scanScrimViews(shadeWin, 0, currentRootView());
        }
        for (int i = 0; i < sScrimViews.size(); i++) {
            View scrim = sScrimViews.get(i);
            if (scrim != null && scrim.getAlpha() != 0f) {
                scrim.setAlpha(0f);
            }
        }
    }

    private static void nudgeRemoteViewY(Object panel) {
        if (panel == null) return;
        try {
            Object flow = LockShadeReflection.getObj(panel, "_remoteViewY");
            if (flow == null) return;
            Object cur = LockShadeReflection.callOrNull(flow, "getValue");
            int val = cur instanceof Number ? ((Number) cur).intValue() : 0;
            LockShadeReflection.callOrNull(flow, "setValue", val + 1);
            LockShadeReflection.callOrNull(flow, "setValue", val);
        } catch (Throwable ignored) {
        }
    }

    public static void noteBarTransitions(Object bt) {
        if (bt == null) return;
        synchronized (sBarTransitions) {
            for (int i = sBarTransitions.size() - 1; i >= 0; i--) {
                Object existing = sBarTransitions.get(i).get();
                if (existing == null) sBarTransitions.remove(i);
                else if (existing == bt) return;
            }
            sBarTransitions.add(new WeakReference<>(bt));
        }
    }

    public static void noteTouchHandler(Object th) {
        if (th != null) sTouchHandler = new WeakReference<>(th);
    }

    public static void noteGestureObserver(Object observer) {
        if (observer == null) return;
        sGestureObserver = new WeakReference<>(observer);
        Object su = LockShadeReflection.getObj(observer, "mSysUiState");
        if (su != null) sSysUiState = new WeakReference<>(su);
    }

    public static void noteSysUiState(Object su) {
        if (su != null) sSysUiState = new WeakReference<>(su);
    }

    public static void noteSwitchController(Object sc) {
        if (sc == null) return;
        sSwitchController = new WeakReference<>(sc);
        if (sSwFieldSwitching == null) {
            Class<?> scCls = sc.getClass();
            sSwFieldSwitching = LockShadeReflection.findField(scCls, "switching");
            sSwFieldDragging = LockShadeReflection.findField(scCls, "dragging");
            sSwFieldSwitchIntercepted = LockShadeReflection.findField(scCls, "switchIntercepted");
            sSwFieldInitX = LockShadeReflection.findField(scCls, "initX");
            sSwFieldInitY = LockShadeReflection.findField(scCls, "initY");
            sSwFieldTouchSlop = LockShadeReflection.findField(scCls, "touchSlop");
            sSwFieldSlopMultiplier = LockShadeReflection.findField(scCls, "slopMultiplier");
            sSwFieldSwitchDistance = LockShadeReflection.findField(scCls, "switchDistance");
            sSwFieldFromCtrl = LockShadeReflection.findField(scCls, "fromCtrl");
            sSwFieldToCtrl = LockShadeReflection.findField(scCls, "toCtrl");
            sSwFieldProgressAnimating = LockShadeReflection.findField(scCls, "progressAnimating");
            sSwMethodIsSwitchable = LockShadeReflection.findMethod(scCls, "isSwitchable");
            sSwMethodGetHandlingEventTarget = LockShadeReflection.findMethod(scCls, "getHandlingEventTarget");
            sSwMethodUpdateResources = LockShadeReflection.findMethod(scCls, "updateResources$12");
        }
        Object nh = LockShadeReflection.getObj(sc, "notification");
        if (nh != null) {
            sSwitchNotifHandler = new WeakReference<>(nh);
            if (sNhFieldTriggerAlpha == null) {
                Class<?> nhCls = nh.getClass();
                sNhFieldTriggerAlpha = LockShadeReflection.findField(nhCls, "triggerAlpha");
                sNhFieldTriggerProgress = LockShadeReflection.findField(nhCls, "triggerProgress");
                sNhFieldSlideAnimating = LockShadeReflection.findField(nhCls, "slideAnimating");
                sNhMethodUpdateTransX = LockShadeReflection.findMethod(nhCls, "updateTransX");
            }
        }
        Object pa = LockShadeReflection.getObj(sc, "progressAnimator");
        if (pa != null) {
            sSwitchProgressAnimator = new WeakReference<>(pa);
            if (sPaFieldProgress == null) {
                sPaFieldProgress = LockShadeReflection.findField(pa.getClass(), "_progress");
            }
        }
        Object vtDel = LockShadeReflection.getObj(sc, "velocityTracker$delegate");
        if (vtDel != null) {
            Object vt = LockShadeReflection.callOrNull(vtDel, "getValue");
            if (vt != null) {
                sSwitchVelocityTracker = new WeakReference<>(vt);
                if (sVtMethodAddMovement == null) {
                    sVtMethodAddMovement = LockShadeReflection.findMethod(
                            vt.getClass(), "addMovement", MotionEvent.class);
                }
            }
        }
    }

    private static boolean readSwitchBool(Object obj, Field cached, String fallback, boolean defVal) {
        if (obj == null) return defVal;
        if (cached != null && cached.getDeclaringClass().isInstance(obj)) {
            try {
                return cached.getBoolean(obj);
            } catch (Throwable ignored) {
            }
        }
        return LockShadeReflection.getBoolOr(obj, fallback, defVal);
    }

    private static void writeSwitchBool(Object obj, Field cached, String fallback, boolean val) {
        if (obj == null) return;
        if (cached != null && cached.getDeclaringClass().isInstance(obj)) {
            try {
                cached.setBoolean(obj, val);
                return;
            } catch (Throwable ignored) {
            }
        }
        LockShadeReflection.setBool(obj, fallback, val);
    }

    private static Float readSwitchFloat(Object obj, Field cached, String fallback) {
        if (obj == null) return null;
        if (cached != null && cached.getDeclaringClass().isInstance(obj)) {
            try {
                return Float.valueOf(cached.getFloat(obj));
            } catch (Throwable ignored) {
            }
        }
        return LockShadeReflection.getFloat(obj, fallback);
    }

    private static void writeSwitchFloat(Object obj, Field cached, String fallback, float val) {
        if (obj == null) return;
        if (cached != null && cached.getDeclaringClass().isInstance(obj)) {
            try {
                cached.setFloat(obj, val);
                return;
            } catch (Throwable ignored) {
            }
        }
        LockShadeReflection.setFloat(obj, fallback, val);
    }

    private static Object callSwitchMethod(Object obj, Method cached, String fallback) {
        if (obj == null) return null;
        if (cached != null && cached.getDeclaringClass().isInstance(obj)) {
            try {
                return cached.invoke(obj);
            } catch (Throwable ignored) {
            }
        }
        return LockShadeReflection.callOrNull(obj, fallback);
    }

    private static void addSwitchVelocityMovement(Object vt, MotionEvent ev) {
        if (vt == null || ev == null) return;
        if (vt instanceof VelocityTracker) {
            ((VelocityTracker) vt).addMovement(ev);
            return;
        }
        if (sVtMethodAddMovement != null && sVtMethodAddMovement.getDeclaringClass().isInstance(vt)) {
            try {
                sVtMethodAddMovement.invoke(vt, ev);
                return;
            } catch (Throwable ignored) {
            }
        }
        LockShadeReflection.callOrNull(vt, "addMovement", ev);
    }

    public static void noteShadeWrapper(Object sw) {
        if (sw != null) sShadeWrapper = new WeakReference<>(sw);
    }

    public static void noteModalController(Object mc) {
        if (mc != null) sModalController = new WeakReference<>(mc);
    }

    public static void noteDismissViewController(Object ctrl) {
        if (ctrl == null) return;
        sDismissViewController = new WeakReference<>(ctrl);
        Object sw = LockShadeReflection.getObj(ctrl, "shadeSwitchController");
        if (sw != null && (sSwitchController == null || sSwitchController.get() == null)) {
            noteSwitchController(sw);
        }
    }

    public static void noteNumStateTouchHandler(Object handler) {
        if (handler == null) return;
        sNumStateTouchHandler = new WeakReference<>(handler);
        if (sNumTouchInterceptMethod == null) {
            Class<?> cls = handler.getClass();
            sNumTouchVmField = LockShadeReflection.findField(cls, "numStateViewModel");
            sNumTouchIsDownField = LockShadeReflection.findField(cls, "isDownInNumStateArea");
            sNumTouchHandledField = LockShadeReflection.findField(cls, "handledByNumState");
            sNumTouchInterceptMethod = LockShadeReflection.findMethod(cls, "onInterceptTouchEvent", MotionEvent.class);
            sNumTouchEventMethod = LockShadeReflection.findMethod(cls, "onTouchEvent", MotionEvent.class);
        }
    }

    public static Object currentNumStateTouchHandler() {
        return sNumStateTouchHandler != null ? sNumStateTouchHandler.get() : null;
    }

    /** Reads OEM NotificationNumStateViewModel's touchableRegion & affordanceWidth if bound. */
    static boolean readNumStateSwipeRegion(Rect outRect, int[] outAffordanceW) {
        if (outRect != null) outRect.setEmpty();
        if (outAffordanceW != null && outAffordanceW.length > 0) outAffordanceW[0] = 0;
        Object handler = currentNumStateTouchHandler();
        if (handler == null) return false;
        try {
            Object vm = sNumTouchVmField != null ? sNumTouchVmField.get(handler) : null;
            if (vm == null) return false;
            if (sNumTouchRegionField == null) {
                sNumTouchRegionField = LockShadeReflection.findField(vm.getClass(), "touchableRegion");
                sNumTouchAffordanceField = LockShadeReflection.findField(vm.getClass(), "affordanceWidth");
            }
            if (outAffordanceW != null && outAffordanceW.length > 0 && sNumTouchAffordanceField != null) {
                Object flow = sNumTouchAffordanceField.get(vm);
                Object val = flow != null ? LockShadeReflection.callOrNull(flow, "getValue") : null;
                if (val instanceof Number) outAffordanceW[0] = Math.max(0, ((Number) val).intValue());
            }
            if (outRect != null && sNumTouchRegionField != null) {
                Object flow = sNumTouchRegionField.get(vm);
                Object val = flow != null ? LockShadeReflection.callOrNull(flow, "getValue") : null;
                if (val instanceof Rect && !((Rect) val).isEmpty()) {
                    outRect.set((Rect) val);
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Forwards an event to OEM NotificationNumStateAreaTouchHandler#onInterceptTouchEvent. */
    static Boolean dispatchNumStateIntercept(MotionEvent ev) {
        Object handler = currentNumStateTouchHandler();
        if (handler == null || ev == null || sNumTouchInterceptMethod == null) return null;
        try {
            Object res = sNumTouchInterceptMethod.invoke(handler, ev);
            return res instanceof Boolean ? (Boolean) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Forwards an event to OEM NotificationNumStateAreaTouchHandler#onTouchEvent. */
    static Boolean dispatchNumStateTouch(MotionEvent ev) {
        Object handler = currentNumStateTouchHandler();
        if (handler == null || ev == null || sNumTouchEventMethod == null) return null;
        try {
            Object res = sNumTouchEventMethod.invoke(handler, ev);
            return res instanceof Boolean ? (Boolean) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isNumStateDownInArea() {
        Object handler = currentNumStateTouchHandler();
        if (handler == null || sNumTouchIsDownField == null) return false;
        try {
            return sNumTouchIsDownField.getBoolean(handler);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Boolean readNumStateHandled() {
        Object handler = currentNumStateTouchHandler();
        if (handler == null || sNumTouchHandledField == null) return null;
        try {
            Object v = sNumTouchHandledField.get(handler);
            return v instanceof Boolean ? (Boolean) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void suppressOemDismissView(Object ctrl) {
        Object target = ctrl != null
                ? ctrl
                : (sDismissViewController != null ? sDismissViewController.get() : null);
        if (target == null) return;
        if (ctrl == null) {
            View cachedDv = sCachedDismissView != null ? sCachedDismissView.get() : null;
            if (cachedDv != null
                    && cachedDv.getVisibility() == View.GONE
                    && cachedDv.getAlpha() == 0f
                    && !LockShadeReflection.getBoolOr(target, "show", false)) {
                return;
            }
        }
        LockShadeReflection.setBool(target, "show", false);
        LockShadeReflection.setBool(target, "appearance", false);
        Object anim = LockShadeReflection.getObj(target, "animator");
        if (anim != null) {
            LockShadeReflection.callOrNull(anim, "cancel");
        }
        Object dv = LockShadeReflection.getObj(target, "dismissView");
        if (dv instanceof View) {
            View v = (View) dv;
            sCachedDismissView = new WeakReference<>(v);
            if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
            if (v.getAlpha() != 0f) v.setAlpha(0f);
            v.setClickable(false);
        }
        Object mv = LockShadeReflection.getObj(target, "mView");
        if (mv instanceof View && mv != dv) {
            View v = (View) mv;
            if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
            if (v.getAlpha() != 0f) v.setAlpha(0f);
        }
    }

    private static boolean hasTranslateAncestor(View v) {
        if (v == null) return false;
        for (int i = 0; i < sTranslateTargets.size(); i++) {
            View t = sTranslateTargets.get(i);
            if (t != null && t != v && isDescendantOf(v, t)) return true;
        }
        return false;
    }

    public static View currentBottomShortcutsView() {
        Object panel = currentPanel();
        if (panel == null) return null;
        Object inj = LockShadeReflection.getObj(panel, "keyguardBottomAreaInjector");
        Object v = inj != null ? LockShadeReflection.getObj(inj, "mKeyguardBottomAreaView") : null;
        return v instanceof View ? (View) v : null;
    }

    public static void handleRowLongClick(View row) {
        triggerRowLongPress(row);
    }

    /**
     * Triggers HyperOS Modal long-press menu on a notification row while LockShade is OPEN.
     * Matches HyperLight 1.2.5: unwraps/expands group parents, temporarily spoofs
     * {@code statusBarStateController.mIsExpanded = true} around {@code tryAnimEnterModal},
     * and only falls back to {@code openGuts} after 160ms if {@code isModal} is still false.
     */
    public static void triggerRowLongPress(View row) {
        if (row == null || !isActive() || !row.isAttachedToWindow()) return;
        if (Boolean.TRUE.equals(LockShadeReflection.callOrNull(row, "isGroupParent"))) {
            View singleChild = null;
            if (Boolean.TRUE.equals(LockShadeReflection.getObj(row, "mChildrenExpanded"))) {
                Object children = LockShadeReflection.callOrNull(row, "getAttachedChildren");
                if (children instanceof List<?>) {
                    List<?> list = (List<?>) children;
                    if (list.size() == 1 && list.get(0) instanceof View) {
                        singleChild = (View) list.get(0);
                    }
                }
            }
            if (singleChild != null) {
                row = singleChild;
            } else {
                Object expandClick = LockShadeReflection.getObj(row, "mExpandClickListener");
                if (expandClick != null) {
                    LockShadeReflection.callOrNull(expandClick, "onClick", row);
                } else {
                    LockShadeReflection.callOrNull(row, "setUserExpanded", Boolean.TRUE);
                }
                return;
            }
        }
        Object entry = LockShadeReflection.callOrNull(row, "getEntry");
        Object rowCtrl = entry != null ? LockShadeReflection.getObj(entry, "mRowController") : null;
        Object rowInj = rowCtrl != null ? LockShadeReflection.getObj(rowCtrl, "mInjector") : null;
        if (rowInj == null) return;

        Object mc = LockShadeReflection.getObj(rowInj, "modalController");
        if (mc == null && sModalController != null) {
            mc = sModalController.get();
        }
        if (mc == null) {
            openGutsFallback(row, rowInj);
            return;
        }
        sModalController = new WeakReference<>(mc);

        Object sbsc = LockShadeReflection.getObj(mc, "statusBarStateController");
        Field expandedField = sbsc != null ? LockShadeReflection.findField(sbsc.getClass(), "mIsExpanded") : null;
        boolean flippedExpanded = false;
        if (expandedField != null) {
            try {
                if (!expandedField.getBoolean(sbsc)) {
                    expandedField.setBoolean(sbsc, true);
                    flippedExpanded = true;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            LockShadeReflection.callOrNull(mc, "tryAnimEnterModal", row);
        } finally {
            if (flippedExpanded) {
                try {
                    expandedField.setBoolean(sbsc, false);
                } catch (Throwable ignored) {
                }
            }
        }
        sPendingGutsFallbackRow = new WeakReference<>(row);
        sPendingGutsFallbackModalCtrl = new WeakReference<>(mc);
        Gen.removeCallbacks(MODAL_GUTS_FALLBACK_RUNNABLE);
        Gen.postDelayed(MODAL_GUTS_FALLBACK_RUNNABLE, MODAL_FALLBACK_CHECK_MS);
    }

    private static void runModalGutsFallback() {
        View row = sPendingGutsFallbackRow != null ? sPendingGutsFallbackRow.get() : null;
        Object mc = sPendingGutsFallbackModalCtrl != null ? sPendingGutsFallbackModalCtrl.get() : null;
        sPendingGutsFallbackRow = null;
        sPendingGutsFallbackModalCtrl = null;
        if (!Gen.live() || row == null || !isActive() || !row.isAttachedToWindow()) {
            return;
        }
        if (mc != null && LockShadeReflection.getBoolOr(mc, "isModal", false)) {
            return;
        }
        Object entry = LockShadeReflection.callOrNull(row, "getEntry");
        Object rowCtrl = entry != null ? LockShadeReflection.getObj(entry, "mRowController") : null;
        Object rowInj = rowCtrl != null ? LockShadeReflection.getObj(rowCtrl, "mInjector") : null;
        if (rowInj != null) {
            openGutsFallback(row, rowInj);
        }
    }

    private static void openGutsFallback(View row, Object rowInj) {
        Object gutsMgr = LockShadeReflection.getObj(rowInj, "notificationGutsManager");
        if (gutsMgr == null) {
            Object panel = currentPanel();
            if (panel != null) gutsMgr = LockShadeReflection.getObj(panel, "notificationGutsManager");
        }
        if (gutsMgr == null) {
            Object nsslc = sNsslController != null ? sNsslController.get() : null;
            if (nsslc != null) gutsMgr = LockShadeReflection.getObj(nsslc, "mNotificationGutsManager");
        }
        Object provider = LockShadeReflection.callOrNull(row, "getProvider");
        Object menuItem = provider != null
                ? LockShadeReflection.callOrNull(provider, "getLongpressMenuItem", row.getContext())
                : null;
        if (gutsMgr != null && menuItem != null) {
            LockShadeReflection.callOrNull(gutsMgr, "openGuts", row, 0, 0, menuItem);
        }
    }

    private static void dismissActiveModalOnExit() {
        Gen.removeCallbacks(MODAL_GUTS_FALLBACK_RUNNABLE);
        sPendingGutsFallbackRow = null;
        sPendingGutsFallbackModalCtrl = null;
        WeakReference<Object> ref = sModalController;
        Object mc = ref != null ? ref.get() : null;
        if (mc != null && LockShadeReflection.getBoolOr(mc, "isModal", false)) {
            LockShadeReflection.callOrNull(mc, "exitModalImmediately", "LockShade");
        }
    }

    public static void syncSysUiStateFlag(boolean active) {
        if (active && sSysUiFlagSet) return;
        Object su = sSysUiState != null ? sSysUiState.get() : null;
        if (su == null) return;
        LockShadeReflection.callOrNull(su, "setFlag", SYSUI_FLAG_LOCK_SHADE, active);
        try {
            Xp.callMethod(su, "commitUpdate", 0);
        } catch (Throwable ignored) {
            try {
                Xp.callMethod(su, "commitUpdate");
            } catch (Throwable ignored2) {
            }
        }
        sSysUiFlagSet = active;
    }

    public static void registerTaskStackListener(ClassLoader cl) {
        if (sTaskStackListenerProxy != null || cl == null) return;
        try {
            Class<?> listenerCls = LockShadeReflection.sysui(cl, "shared.system.TaskStackChangeListener");
            Class<?> listenersCls = LockShadeReflection.sysui(cl, "shared.system.TaskStackChangeListeners");
            if (listenerCls == null || listenersCls == null) return;
            Object inst = LockShadeReflection.getStaticObj(listenersCls, "INSTANCE");
            if (inst == null) return;
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{listenerCls}, (p, method, args) -> {
                if (Gen.live() && isActive()) {
                    String name = method.getName();
                    if ("onTaskMovedToFront".equals(name) || "onActivityPinned".equals(name)) {
                        Gen.post(() -> {
                            if (Gen.live() && isActive()) {
                                endSession(true, "task-changed");
                            }
                        });
                    }
                }
                Class<?> ret = method.getReturnType();
                if (ret == boolean.class) return Boolean.FALSE;
                if (ret == int.class) return 0;
                return null;
            });
            LockShadeReflection.callOrNull(inst, "registerTaskStackListener", proxy);
            sTaskStackListenersObj = new WeakReference<>(inst);
            sTaskStackListenerProxy = proxy;
        } catch (Throwable t) {
            Xp.w(TAG + "TaskStackChangeListener register failed: " + t);
        }
    }

    private static void unregisterTaskStackListener() {
        Object proxy = sTaskStackListenerProxy;
        sTaskStackListenerProxy = null;
        Object inst = sTaskStackListenersObj != null ? sTaskStackListenersObj.get() : null;
        sTaskStackListenersObj = null;
        if (inst != null && proxy != null) {
            LockShadeReflection.callOrNull(inst, "unregisterTaskStackListener", proxy);
        }
    }

    // ------------------------------------------------------------------ Guards & Compat

    public static boolean hasResidualLockShadeState() {
        return LockShadeState.needsKeyguardCleanup(
                sState,
                sSpoofingKeyguard,
                sSaved.valid,
                sPullCapturing,
                sTopRightCcPulling,
                sNativeSwitchDragging,
                sInsetsOverrideActive,
                sForcePluginOpenApplied);
    }

    public static void onRealKeyguardShown(String reason) {
        // Immediately invalidate cached keyguard state and stop spoofing even if called from a
        // non-main thread (e.g. KeyguardViewMediator#showKeyguard) so LockShadeHooks cannot
        // intercept keyguard setup during the main-thread post window.
        Main.forgetSysReads();
        sSpoofingKeyguard = false;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Gen.post(() -> onRealKeyguardShown(reason));
            return;
        }
        Main.forgetSysReads();
        if (sState != LockShadeState.IDLE || sSpoofingKeyguard || sSaved.valid) {
            endSession(true, reason, true);
        } else if (hasResidualLockShadeState()) {
            clearResidualStateForKeyguard(reason);
        }
    }

    /** Called immediately on screen-off / AOD entry so LockShade never restores unlocked snapshots over AOD. */
    public static void onScreenOff() {
        Main.forgetSysReads();
        sSpoofingKeyguard = false;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Gen.post(LockShadeController::onScreenOff);
            return;
        }
        Main.forgetSysReads();
        if (sState != LockShadeState.IDLE || sSpoofingKeyguard || sSaved.valid) {
            endSession(true, "screen-off", true);
        } else if (hasResidualLockShadeState()) {
            clearResidualStateForKeyguard("screen-off");
        }
    }

    /** Called on wake onto the real keyguard to guarantee no residual touch/insets override survives sleep. */
    public static void onWakeToKeyguard() {
        Main.forgetSysReads();
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Gen.post(LockShadeController::onWakeToKeyguard);
            return;
        }
        if (!Main.realKeyguardLocked()) return;
        if (hasResidualLockShadeState()) {
            onRealKeyguardShown("wake-keyguard");
        }
    }

    private static void clearResidualStateForKeyguard(String reason) {
        sSpoofingKeyguard = false;
        boolean hadInsetsOverride = stopTouchableInsetsOverride(false);
        sTouchableReleasedForDismiss = false;
        clearPullCapture();
        clearTopRightCcPull();
        sSwitchingToCc = false;
        sNativeSwitchDragging = false;
        sNativeSwitchCandidate = false;
        LockShadeTouch.resetTracking();
        if (sForcePluginOpenApplied) {
            setForcePluginOpen(false, true);
        } else if (hadInsetsOverride) {
            applyWindowLayoutParamsOnce();
        }
        syncSysUiStateFlag(false);
        HyperPosterCompat.onLockShadeProgress(false, 0f, true);
        LockShadeBackdrop.hide(false);
        ViewGroup shadeWin = currentShadeWindowView(currentRootView());
        if (shadeWin != null && hadInsetsOverride) {
            shadeWin.requestLayout();
            shadeWin.invalidate();
        }
        Xp.log(TAG + "cleared residual lockshade state for keyguard (" + reason + ")");
    }

    public static void onOemPanelExpansionAttempt(float expandedHeightOrFraction) {
        if (expandedHeightOrFraction > 0.02f && sState != LockShadeState.IDLE
                && LockShadeState.shouldExitLockShadeOnControlCenter(
                        isTopRightCcPullMode(),
                        isControlCenterSwitching() || sSwitchingToCc || sNativeSwitchDragging,
                        isControlCenterAppearing())) {
            endSession(true, "control-center");
        }
    }

    private static void onConfigUpdated() {
        LockShadeWallpaper.onConfigChanged();
        sLastConflictCheckMs = 0L;
        sLastUseCcCheckMs = 0L;
        if (sState != LockShadeState.IDLE) {
            if (isBlockedByPhoneLandscape()) {
                endSession(true, "phone-landscape-config");
                return;
            }
            View root = currentRootView();
            if (root != null) {
                boolean landscape = root.getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE;
                int rootH = root.getHeight() > 0 ? root.getHeight() : Main.sScreenH;
                float corner = readDeviceCornerRadius(currentPanel());
                LockShadeBackdrop.show(root.getContext(), sConfig, landscape, corner,
                        currentShadeWindowView(root), root);
                float wpAlpha = LockShadeState.clamp01(sWallpaperFade);
                LockShadeBackdrop.updateFrame(root.getContext(), sConfig, sState, sProgress, rootH, corner,
                        currentShadeWindowView(root), root, sSwitchFade,
                        wpAlpha, LockShadeState.clamp01(sCurtainAlpha));
                if (LockShadeBackdrop.isSuperWallpaperActive()) {
                    HyperPosterCompat.onLockShadeProgress(true, sProgress, sState == LockShadeState.OPEN);
                }
                LockShadeMaterial.syncAll(currentNotificationContainer(), currentNssl(), true);
            }
        }
    }

    private static float readDeviceCornerRadius(Object panel) {
        if (sCachedDeviceCornerPx >= 0f) return sCachedDeviceCornerPx;
        Float r = LockShadeReflection.getFloat(panel, "deviceRadius");
        if (r != null && r >= 0f) {
            sCachedDeviceCornerPx = r;
            return r;
        }
        return -1f;
    }

    private static void notifyCompatState(boolean active, View root, View nssl, Object panel) {
        notifyCompatState(active, root, nssl, panel, false);
    }

    private static void notifyCompatState(
            boolean active, View root, View nssl, Object panel, boolean enteringKeyguard) {
        boolean landscape = root != null && root.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        HyperLightCompat.onBuiltInState(active, root, nssl, landscape, panel, enteringKeyguard);
    }

    private static void notifyCompatFrame(float tx, float ty, float alpha, int height, float backdropAlpha) {
        HyperLightCompat.onBuiltInFrame(tx, ty, alpha, height, backdropAlpha);
    }

    private static boolean hasExternalHyperLightConflict() {
        return hasExternalHyperLightConflict(false);
    }

    private static boolean hasExternalHyperLightConflict(boolean forceFresh) {
        long now = SystemClock.uptimeMillis();
        if (!forceFresh && sLastConflictCheckMs != 0L && (now - sLastConflictCheckMs) < 10_000L) {
            return sCachedExternalConflict;
        }
        boolean found = false;
        try {
            Class<?> wmgCls = LockShadeReflection.androidView("WindowManagerGlobal");
            if (wmgCls == null) return false;
            Method getInstance = LockShadeReflection.findZeroArgMethod(wmgCls, "getInstance");
            Object wmg = getInstance != null ? getInstance.invoke(null) : null;
            if (wmg == null) return false;
            Object rawViews = LockShadeReflection.getObj(wmg, "mViews");
            if (!(rawViews instanceof List<?>)) return false;
            List<?> snapshot;
            synchronized (rawViews) {
                snapshot = new ArrayList<>((List<?>) rawViews);
            }
            for (Object item : snapshot) {
                if (!(item instanceof View)) continue;
                ViewGroup.LayoutParams lp = ((View) item).getLayoutParams();
                if (lp instanceof WindowManager.LayoutParams) {
                    CharSequence title = ((WindowManager.LayoutParams) lp).getTitle();
                    if (title != null && EXTERNAL_HL_TITLE.equals(title.toString())) {
                        found = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        sLastConflictCheckMs = now;
        sCachedExternalConflict = found;
        return found;
    }

    /**
     * Pure decision rule for whether Control Center should block LockShade pull/suppression.
     *
     * <p>Matches HyperOS {@code MiuiShadeTouchHandlerImpl}: when {@code appearance} from
     * {@code ControlCenterImpl#getExpandController()#getAppearance()} is available, it is
     * authoritative so a closing Control Center (still animating/visible until {@code COLLAPSED})
     * does not block an immediate left-side Notification Center pull-down.
     */
    public static boolean resolveControlCenterAppearing(
            Boolean appearance, boolean viewShown, boolean expanded) {
        if (appearance != null) {
            return appearance;
        }
        return viewShown || expanded;
    }

    /**
     * True when Control Center is actively appearing (open or expanding), matching the exact
     * {@code getAppearance()} signal HyperOS's {@code MiuiShadeTouchHandlerImpl} checks before
     * forwarding left-side status-bar pulls to the notification shade.
     */
    public static boolean isControlCenterAppearing() {
        long now = SystemClock.uptimeMillis();
        long cachedAt = sCcAppearingCachedAtMs;
        if (cachedAt != 0L && (now - cachedAt) < CC_STATE_CACHE_TTL_MS) {
            return sCcAppearingCachedVal;
        }
        Boolean appearance = readControlCenterAppearance();
        boolean res = appearance != null ? appearance : isControlCenterExpanded();
        sCcAppearingCachedVal = res;
        sCcAppearingCachedAtMs = now;
        return res;
    }

    private static Boolean readControlCenterAppearance() {
        Object ec = resolveControlCenterExpandController();
        if (ec == null) return null;
        if (!sCcGetAppearanceMissing) {
            try {
                Method m = sCcGetAppearanceMethod;
                if (m == null || !m.getDeclaringClass().isInstance(ec)) {
                    m = ec.getClass().getMethod("getAppearance");
                    m.setAccessible(true);
                    sCcGetAppearanceMethod = m;
                }
                Object res = m.invoke(ec);
                if (res instanceof Boolean) return (Boolean) res;
            } catch (NoSuchMethodException e) {
                sCcGetAppearanceMissing = true;
            } catch (Throwable ignored) {
            }
        }
        try {
            Object flow = sCcAppearFlow != null ? sCcAppearFlow.get() : null;
            if (flow == null) {
                flow = LockShadeReflection.getObj(ec, "appearState");
                if (flow == null) {
                    flow = LockShadeReflection.callOrNull(ec, "getAppearState");
                }
                if (flow != null) {
                    sCcAppearFlow = new WeakReference<>(flow);
                }
            }
            if (flow != null) {
                Method getVal = sCcFlowGetValueMethod;
                if (getVal == null || !getVal.getDeclaringClass().isInstance(flow)) {
                    getVal = flow.getClass().getMethod("getValue");
                    getVal.setAccessible(true);
                    sCcFlowGetValueMethod = getVal;
                }
                Object res = getVal.invoke(flow);
                if (res instanceof Boolean) return (Boolean) res;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object resolveControlCenterExpandController() {
        Object cached = sCcExpandController != null ? sCcExpandController.get() : null;
        if (cached != null) return cached;
        Object inner = null;
        Object cc = sControlCenter != null ? sControlCenter.get() : null;
        if (cc != null) {
            inner = LockShadeReflection.getObj(cc, "controlCenter");
        }
        if (inner == null) {
            Object th = resolveShadeTouchHandler(null);
            Object startable = th != null ? LockShadeReflection.getObj(th, "startable") : null;
            if (startable != null) {
                inner = LockShadeReflection.getObj(startable, "controlCenter");
            }
        }
        if (inner == null) return null;
        Object ec = LockShadeReflection.callOrNull(inner, "getExpandController");
        if (ec == null) {
            ec = LockShadeReflection.callOrNull(inner, "getExpandControllerDelegate");
        }
        if (ec != null) {
            sCcExpandController = new WeakReference<>(ec);
        }
        return ec;
    }

    private static boolean isControlCenterExpanded() {
        if (Main.controlCenterShown()) return true;
        Object cc = sControlCenter != null ? sControlCenter.get() : null;
        if (cc == null) return false;
        Object inner = LockShadeReflection.getObj(cc, "controlCenter");
        if (inner != null) {
            Object expanded = LockShadeReflection.callOrNull(inner, "getExpanded");
            if (expanded instanceof Boolean) return (Boolean) expanded;
        }
        return false;
    }

    private static boolean isHeadsUpPinned() {
        Object panel = currentPanel();
        if (panel == null) return false;
        Object inj = LockShadeReflection.getObj(panel, "keyguardPanelViewInjector");
        Object npvc = inj != null ? LockShadeReflection.callOrNull(inj, "getNotificationPanelViewController") : null;
        if (npvc == null) return false;
        if (LockShadeReflection.getBoolOr(npvc, "mHeadsUpPinnedMode", false)) return true;
        Object hm = LockShadeReflection.getObj(npvc, "mHeadsUpManager");
        return hm != null && LockShadeReflection.getBoolOr(hm, "mHasPinnedNotification", false);
    }

    private static boolean isOemShadeAlreadyExpanded() {
        Object panel = currentPanel();
        if (panel == null) return false;
        Object inj = LockShadeReflection.getObj(panel, "keyguardPanelViewInjector");
        Object npvc = inj != null ? LockShadeReflection.callOrNull(inj, "getNotificationPanelViewController") : null;
        if (npvc == null) return false;
        Object collapsed = LockShadeReflection.callOrNull(npvc, "isFullyCollapsed");
        if (collapsed instanceof Boolean) {
            return !((Boolean) collapsed);
        }
        Float frac = LockShadeReflection.getFloat(npvc, "mExpandedFraction");
        return frac != null && frac > 0.01f;
    }

    private static int effectiveScreenWidthPx(View root) {
        if (root != null) {
            try {
                int dmW = root.getResources().getDisplayMetrics().widthPixels;
                if (dmW > 0) return dmW;
            } catch (Throwable ignored) {
            }
            if (root.getWidth() > 0) return root.getWidth();
        }
        return Main.sScreenW;
    }

    private static float readTouchSlopPx(View root) {
        try {
            if (root != null && root.getContext() != null) {
                int s = android.view.ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
                if (s > 0) return s;
            }
        } catch (Throwable ignored) {
        }
        return 24f;
    }

    private static boolean readUseControlCenter(Context ctx) {
        if (ctx == null) return true;
        long now = SystemClock.uptimeMillis();
        if (sLastUseCcCheckMs != 0L && (now - sLastUseCcCheckMs) < 5_000L) {
            return sCachedUseCc;
        }
        boolean res = true;
        try {
            res = android.provider.Settings.System.getInt(
                    ctx.getContentResolver(), "use_control_panel", 1) != 0;
        } catch (Throwable ignored) {
        }
        sLastUseCcCheckMs = now;
        sCachedUseCc = res;
        return res;
    }

    private static float readPointerRawX(MotionEvent ev, int pointerId) {
        int idx = pointerId == MotionEvent.INVALID_POINTER_ID ? 0 : ev.findPointerIndex(pointerId);
        if (idx < 0 || idx >= ev.getPointerCount()) return ev.getRawX();
        return ev.getRawX(idx);
    }

    private static int[] readHorizontalCutoutInsets(View root) {
        int left = 0;
        int right = 0;
        try {
            WindowInsets insets = root.getRootWindowInsets();
            if (insets != null) {
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null) {
                    left = Math.max(0, cutout.getSafeInsetLeft());
                    right = Math.max(0, cutout.getSafeInsetRight());
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[]{left, right};
    }

    /** Full-height 1:1 travel distance matching visual translation -(1 - p) * rootHeight. */
    public static float pullTravelPx() {
        View root = currentRootView();
        int h = (root != null && root.getHeight() > 0) ? root.getHeight() : Main.sScreenH;
        return Math.max(360f, h);
    }

    /** Ingests historical + current raw Y samples for the active pointer into a VelocityEstimator. */
    public static void addMotionSamples(
            LockShadeState.VelocityEstimator est, MotionEvent ev, int pointerId) {
        if (est == null || ev == null) return;
        int idx = pointerId == MotionEvent.INVALID_POINTER_ID ? 0 : ev.findPointerIndex(pointerId);
        if (idx < 0 || idx >= ev.getPointerCount()) idx = 0;
        float rawOffsetY = ev.getRawY() - ev.getY();
        int hist = ev.getHistorySize();
        for (int i = 0; i < hist; i++) {
            float hy = ev.getHistoricalY(idx, i) + rawOffsetY;
            est.addSample(hy, ev.getHistoricalEventTime(i));
        }
        float curY = idx == 0 ? ev.getRawY() : (ev.getY(idx) + rawOffsetY);
        est.addSample(curY, ev.getEventTime());
    }

    private static void clearPendingNsslEntryAnimations(View nssl) {
        if (nssl == null) return;
        try {
            Object scroller = LockShadeReflection.getObj(nssl, "mScroller");
            if (scroller != null) {
                LockShadeReflection.callOrNull(scroller, "abortAnimation");
            }
        } catch (Throwable ignored) {
        }
        suppressNsslChildrenAnimation(nssl);
    }

    /**
     * Suppresses {@code NotificationStackScrollLayout#updateChildren()} row animations while
     * LockShade is sliding in/out so notifications land directly in their final flat-list pose
     * without playing the OEM {@code notifCountChange} expand animation.
     */
    static void suppressNsslChildrenAnimation(Object nsslObj) {
        if (nsslObj == null) return;
        LockShadeReflection.setBool(nsslObj, "mTopPaddingNeedsAnimation", false);
        LockShadeReflection.setBool(nsslObj, "mAnimateNextTopPaddingChange", false);
        LockShadeReflection.setBool(nsslObj, "mGoToFullShadeNeedsAnimation", false);
        LockShadeReflection.setBool(nsslObj, "mHideSensitiveNeedsAnimation", false);
        LockShadeReflection.setBool(nsslObj, "mNeedsAnimation", false);
        try {
            Object stateAnim = LockShadeReflection.getObj(nsslObj, "mStateAnimator");
            if (stateAnim != null
                    && Boolean.TRUE.equals(LockShadeReflection.callOrNull(stateAnim, "isRunning"))) {
                LockShadeReflection.callOrNull(stateAnim, "cancelAllAnimations");
            }
        } catch (Throwable ignored) {
        }
    }

    private static volatile boolean sPanelAnimStatesResolved;
    private static Object sPanelAnimStateExpandInit;
    private static Object sPanelAnimStateSlideIn;
    private static Object sPanelAnimStateAppeared;

    /**
     * Pure neutrality check for OEM {@code MiuiPanelAnimValueObjectImpl}:
     * {@code STATE_PANEL_APPEARED} uses {@code 1f} for scale/alpha/expandTransX/expandTransY,
     * while {@code STATE_EXPAND_INIT} and {@code STATE_SLIDE_IN} use {@code 0f} for
     * bigTransY/smallTransY/slideTransX.
     */
    public static boolean isPanelAnimNonNeutral(
            boolean visRunning,
            boolean expRunning,
            float scale,
            float alpha,
            float expandTransX,
            float expandTransY,
            float bigTransY,
            float smallTransY,
            float slideTransX) {
        return visRunning || expRunning
                || Math.abs(scale - 1f) > 0.001f
                || Math.abs(alpha - 1f) > 0.001f
                || Math.abs(expandTransX - 1f) > 0.001f
                || Math.abs(expandTransY - 1f) > 0.001f
                || Math.abs(bigTransY) > 0.5f
                || Math.abs(smallTransY) > 0.5f
                || Math.abs(slideTransX) > 0.5f;
    }

    private static void ensurePanelAnimStatesResolved(Class<?> animCls) {
        if (sPanelAnimStatesResolved || animCls == null) return;
        sPanelAnimStatesResolved = true;
        try {
            sPanelAnimStateExpandInit = LockShadeReflection.getStaticObj(animCls, "STATE_EXPAND_INIT");
            sPanelAnimStateSlideIn = LockShadeReflection.getStaticObj(animCls, "STATE_SLIDE_IN");
            sPanelAnimStateAppeared = LockShadeReflection.getStaticObj(animCls, "STATE_PANEL_APPEARED");
        } catch (Throwable ignored) {
        }
    }

    /**
     * Strips residual stock NC {@code MiuiPanelAnimValueObjectImpl} (Folme type {@code 11018})
     * scale/alpha/translation offsets from visible NSSL rows before LockShade reveals them so no
     * half-hidden/scaled-down frame or staggered expand spring ever flashes on pull-down.
     */
    private static void clearResidualPanelAnimState(View nssl) {
        if (!(nssl instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) nssl;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() == View.GONE) continue;
            boolean dirty = false;
            try {
                Object evInj = LockShadeReflection.callOrNull(child, "getInjector");
                Object animObj = evInj != null ? LockShadeReflection.getObj(evInj, "animator") : null;
                if (animObj != null) {
                    boolean visRunning = LockShadeReflection.getBoolOr(animObj, "isVisibleAnimRunning", false);
                    boolean expRunning = LockShadeReflection.getBoolOr(animObj, "isExpandAnimRunning", false);
                    Float sc = LockShadeReflection.getFloat(animObj, "expandScale");
                    Float al = LockShadeReflection.getFloat(animObj, "expandAlpha");
                    Float tx = LockShadeReflection.getFloat(animObj, "expandTransX");
                    Float ty = LockShadeReflection.getFloat(animObj, "expandTransY");
                    Float bigTy = LockShadeReflection.getFloat(animObj, "bigTransY");
                    Float smallTy = LockShadeReflection.getFloat(animObj, "smallTransY");
                    Float sl = LockShadeReflection.getFloat(animObj, "slideTransX");
                    boolean nonNeutral = isPanelAnimNonNeutral(
                            visRunning,
                            expRunning,
                            sc != null ? sc : 1f,
                            al != null ? al : 1f,
                            tx != null ? tx : 1f,
                            ty != null ? ty : 1f,
                            bigTy != null ? bigTy : 0f,
                            smallTy != null ? smallTy : 0f,
                            sl != null ? sl : 0f);
                    if (nonNeutral) {
                        ensurePanelAnimStatesResolved(animObj.getClass());
                        Object folme = LockShadeReflection.getObj(animObj, "folme");
                        if (folme != null) {
                            LockShadeReflection.callOrNull(folme, "cancel");
                            if (sPanelAnimStateExpandInit != null) {
                                LockShadeReflection.callOrNull(folme, "setTo", sPanelAnimStateExpandInit);
                            }
                            if (sPanelAnimStateSlideIn != null) {
                                LockShadeReflection.callOrNull(folme, "setTo", sPanelAnimStateSlideIn);
                            }
                            if (sPanelAnimStateAppeared != null) {
                                LockShadeReflection.callOrNull(folme, "setTo", sPanelAnimStateAppeared);
                            }
                        }
                        LockShadeReflection.setBool(animObj, "isVisibleAnimRunning", false);
                        LockShadeReflection.setBool(animObj, "isExpandAnimRunning", false);
                        LockShadeReflection.setFloat(animObj, "expandScale", 1f);
                        LockShadeReflection.setFloat(animObj, "expandAlpha", 1f);
                        LockShadeReflection.setFloat(animObj, "expandTransX", 1f);
                        LockShadeReflection.setFloat(animObj, "expandTransY", 1f);
                        LockShadeReflection.setFloat(animObj, "bigTransY", 0f);
                        LockShadeReflection.setFloat(animObj, "smallTransY", 0f);
                        LockShadeReflection.setFloat(animObj, "slideTransX", 0f);
                        LockShadeReflection.callOrNull(animObj, "scheduleUpdate");
                        dirty = true;
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Object vs = LockShadeReflection.callOrNull(child, "getViewState");
                Object vsInj = vs != null ? LockShadeReflection.getObj(vs, "mInjector") : null;
                Object mapObj = vsInj != null ? LockShadeReflection.getObj(vsInj, "folmeValueMap") : null;
                if (mapObj instanceof android.util.SparseArray<?>) {
                    android.util.SparseArray<?> sa = (android.util.SparseArray<?>) mapObj;
                    int idx = sa.indexOfKey(11018);
                    if (idx >= 0) {
                        sa.removeAt(idx);
                        dirty = true;
                    }
                }
                if (dirty && vs != null) {
                    LockShadeReflection.callOrNull(vs, "applyToView", child);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void syncExpandControllerFields() {
        Object expandCtrl = currentExpandController();
        if (expandCtrl == null) return;
        LockShadeReflection.setBool(expandCtrl, "visible", true);
        LockShadeReflection.setBool(expandCtrl, "appearance", true);
    }

    /**
     * Cancels transient drag/animation flags on {@code NotificationContainerViewModel} when exiting
     * LockShade directly into the real keyguard, without clearing keyguard notification visibility.
     */
    private static void cancelNotifContainerViewModelAnimationsOnKeyguard(Object nsslCtrlInj) {
        if (nsslCtrlInj == null) return;
        Object vm = resolveLazyOrProvider(LockShadeReflection.getObj(nsslCtrlInj, "notifContainerViewModel"));
        if (vm == null) return;
        try {
            Object del1 = LockShadeReflection.getObj(vm, "$$delegate_1");
            if (del1 != null) {
                Object folme = LockShadeReflection.callOrNull(del1, "folme");
                if (folme != null) LockShadeReflection.callOrNull(folme, "cancel");
                Object animFlow = LockShadeReflection.getObj(del1, "_isNumStateAnimating");
                if (animFlow != null) LockShadeReflection.callOrNull(animFlow, "setValue", Boolean.FALSE);
                Object alphaFlow = LockShadeReflection.getObj(del1, "_numStateAlpha");
                if (alphaFlow != null) LockShadeReflection.callOrNull(alphaFlow, "setValue", 1.0f);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object over = LockShadeReflection.getObj(vm, "_overScrollAmount");
            if (over != null) LockShadeReflection.callOrNull(over, "setValue", 0f);
            Object dragged = LockShadeReflection.getObj(vm, "_isBeingDraggedOrAnimating");
            if (dragged != null) LockShadeReflection.callOrNull(dragged, "setValue", Boolean.FALSE);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Resets OEM {@code NotificationContainerViewModel} Folme animations and StateFlows on exit
     * (mirroring HyperLight 1.2.5 {@code ux0.k}) so a rapid open->close cannot leave unlocked NSSL
     * stuck in a half-keyguard state.
     */
    private static void resetNotifContainerViewModelOnExit(Object nsslCtrlInj) {
        if (nsslCtrlInj == null) return;
        Object vm = resolveLazyOrProvider(LockShadeReflection.getObj(nsslCtrlInj, "notifContainerViewModel"));
        if (vm == null) return;
        try {
            Object showing = LockShadeReflection.callOrNull(vm, "isShowingKeyguardNotification");
            if (showing != null) {
                Object inner = LockShadeReflection.getObj(showing, "flow");
                LockShadeReflection.callOrNull(inner != null ? inner : showing, "setValue", Boolean.FALSE);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object del1 = LockShadeReflection.getObj(vm, "$$delegate_1");
            if (del1 != null) {
                Object folme = LockShadeReflection.callOrNull(del1, "folme");
                if (folme != null) LockShadeReflection.callOrNull(folme, "cancel");
                Object animFlow = LockShadeReflection.getObj(del1, "_isNumStateAnimating");
                if (animFlow != null) LockShadeReflection.callOrNull(animFlow, "setValue", Boolean.FALSE);
                Object alphaFlow = LockShadeReflection.getObj(del1, "_numStateAlpha");
                if (alphaFlow != null) LockShadeReflection.callOrNull(alphaFlow, "setValue", 1.0f);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object over = LockShadeReflection.getObj(vm, "_overScrollAmount");
            if (over != null) LockShadeReflection.callOrNull(over, "setValue", 0f);
            Object dragged = LockShadeReflection.getObj(vm, "_isBeingDraggedOrAnimating");
            if (dragged != null) LockShadeReflection.callOrNull(dragged, "setValue", Boolean.FALSE);
            LockShadeReflection.setBool(vm, "_lastHasVisibleOnKeyguard", false);
        } catch (Throwable ignored) {
        }
        try {
            Object settingsRepo = LockShadeReflection.getObj(vm, "settingsRepository");
            Object defStateFlow = settingsRepo != null ? LockShadeReflection.getObj(settingsRepo, "defaultState") : null;
            Object defState = defStateFlow != null ? LockShadeReflection.callOrNull(defStateFlow, "getValue") : null;
            if (defState != null) {
                setLazyFlowValue(vm, "currentsStackState$delegate", defState);
            }
        } catch (Throwable ignored) {
        }
        try {
            ClassLoader cl = vm.getClass().getClassLoader();
            Object initInfo = createInitStackStatusInfo(cl);
            if (initInfo != null) {
                LockShadeReflection.setObj(vm, "oldInfo", initInfo);
            }
            Class<?> layoutInfoCls = LockShadeReflection.miuiSysui(cl, "notification.view.NotificationLayoutStackInfo");
            if (layoutInfoCls != null) {
                java.lang.reflect.Constructor<?> ctor = layoutInfoCls.getDeclaredConstructor();
                ctor.setAccessible(true);
                Object emptyLayout = ctor.newInstance();
                Object stackInfoFlow = LockShadeReflection.getObj(vm, "_stackInfo");
                if (stackInfoFlow != null) LockShadeReflection.callOrNull(stackInfoFlow, "setValue", emptyLayout);
                setLazyFlowValue(vm, "onUpdateChildSampleStackInfo$delegate", emptyLayout);
            }
        } catch (Throwable ignored) {
        }
        try {
            setLazyFlowValue(vm, "minScrollRangeOnKeyguard$delegate", 0f);
            setLazyFlowValue(vm, "notifScrollY$delegate", 0);
        } catch (Throwable ignored) {
        }
    }

    private static void setLazyFlowValue(Object owner, String delegateField, Object value) {
        Object del = LockShadeReflection.getObj(owner, delegateField);
        if (del == null || !Boolean.TRUE.equals(LockShadeReflection.callOrNull(del, "isInitialized"))) {
            return;
        }
        Object flow = LockShadeReflection.callOrNull(del, "getValue");
        if (flow == null) return;
        Object inner = LockShadeReflection.getObj(flow, "flow");
        LockShadeReflection.callOrNull(inner != null ? inner : flow, "setValue", value);
    }

    private static Object createInitStackStatusInfo(ClassLoader cl) {
        if (cl == null) return null;
        try {
            Class<?> infoCls = LockShadeReflection.miuiSysui(cl, "notification.view.KeyguardNotifStackStatusInfo");
            Class<?> eventCls = LockShadeReflection.miuiSysui(cl, "notification.view.strategy.KeyguardStackStateChangeEvent");
            if (infoCls == null || eventCls == null || !eventCls.isEnum()) return null;
            Object initEvent = null;
            Object[] constants = eventCls.getEnumConstants();
            if (constants != null) {
                for (Object c : constants) {
                    if (c != null && "INIT".equals(c.toString())) {
                        initEvent = c;
                        break;
                    }
                }
            }
            if (initEvent == null) return null;
            java.lang.reflect.Constructor<?> ctor = infoCls.getDeclaredConstructor(
                    eventCls, float.class, int.class, float.class, float.class, float.class,
                    int.class, int.class, float.class, float.class, float.class,
                    float.class, float.class, float.class);
            ctor.setAccessible(true);
            return ctor.newInstance(
                    initEvent, 0f, 0, 0f, 0f, 0f, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static float readPointerRawY(MotionEvent ev, int pointerId) {
        int idx = pointerId == MotionEvent.INVALID_POINTER_ID ? 0 : ev.findPointerIndex(pointerId);
        if (idx < 0 || idx >= ev.getPointerCount()) return ev.getRawY();
        return ev.getRawY(idx);
    }

    private static void resetVelocityTracker() {
        if (sVelocityTracker != null) {
            try {
                sVelocityTracker.recycle();
            } catch (Throwable ignored) {
            }
            sVelocityTracker = null;
        }
    }

    private static Object resolveLazyOrProvider(Object candidate) {
        if (candidate == null) return null;
        Object got = LockShadeReflection.callOrNull(candidate, "get");
        return got != null ? got : candidate;
    }

    private static Object currentPanel() {
        return sPanel != null ? sPanel.get() : null;
    }

    static Object currentPanelObj() {
        return currentPanel();
    }

    static Object currentAmbientStateObj() {
        return currentAmbientState();
    }

    static Object currentNsslControllerInjectorObj() {
        return sNsslControllerInjector != null ? sNsslControllerInjector.get() : null;
    }

    public static View currentRootView() {
        return sRootView != null ? sRootView.get() : null;
    }

    public static View currentNssl() {
        return sNssl != null ? sNssl.get() : null;
    }

    public static View currentPanelView() {
        Object panel = currentPanel();
        return panel instanceof View ? (View) panel : null;
    }

    static FrameLayout backdropFooterSlot() {
        return LockShadeBackdrop.footerSlot();
    }

    private static boolean readSystemTabletFlag() {
        Boolean cached = sSystemTabletFlag;
        if (cached != null) return cached;
        boolean tablet = false;
        try {
            Class<?> miuiBuild = Class.forName("miui.os.Build");
            Field f = miuiBuild.getDeclaredField("IS_TABLET");
            f.setAccessible(true);
            tablet = f.getBoolean(null);
        } catch (Throwable ignored) {
        }
        if (!tablet) {
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                Method get = sp.getMethod("get", String.class, String.class);
                Object raw = get.invoke(null, "ro.build.characteristics", "");
                if (raw instanceof String && LockShadeState.hasTabletCharacteristic((String) raw)) {
                    tablet = true;
                }
            } catch (Throwable ignored) {
            }
        }
        sSystemTabletFlag = tablet;
        return tablet;
    }

    private static boolean isLandscapeByDimensions(View root) {
        if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
            return root.getWidth() > root.getHeight();
        }
        return Main.sScreenW > 0 && Main.sScreenH > 0 && Main.sScreenW > Main.sScreenH;
    }

    /**
     * True when the device is a phone currently in landscape orientation and the reserved
     * {@link LockShadeConfig#phoneLandscapeEnabled} switch is off.
     */
    public static boolean isBlockedByPhoneLandscape() {
        return isBlockedByPhoneLandscape(null);
    }

    private static boolean isBlockedByPhoneLandscape(Configuration overrideCfg) {
        LockShadeConfig cfg = sConfig;
        if (cfg != null && cfg.phoneLandscapeEnabled) return false;
        View root = currentRootView();
        Configuration config = overrideCfg;
        if (config == null && root != null && root.getResources() != null) {
            config = root.getResources().getConfiguration();
        }
        if (config == null && Main.sAppCtx != null && Main.sAppCtx.getResources() != null) {
            config = Main.sAppCtx.getResources().getConfiguration();
        }
        boolean landscape = false;
        int smallestWidthDp = 0;
        if (config != null) {
            if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                landscape = true;
            } else if (config.orientation == Configuration.ORIENTATION_UNDEFINED) {
                landscape = isLandscapeByDimensions(root);
            }
            smallestWidthDp = config.smallestScreenWidthDp;
        } else {
            landscape = isLandscapeByDimensions(root);
        }
        if (!landscape) return false;
        boolean isTablet = LockShadeState.isTabletFormFactor(readSystemTabletFlag(), smallestWidthDp);
        return LockShadeState.shouldBlockForPhoneLandscape(false, true, isTablet);
    }

    public static boolean isScreenLandscape() {
        View root = currentRootView();
        return root != null && root.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    public static void onHostConfigurationChanged(Configuration newConfig) {
        sHostViewsCollectedAtMs = 0L;
        sHostViewsPanelRef = null;
        sHostViewsNsslRef = null;
        if (isBlockedByPhoneLandscape(newConfig)) {
            if (sState != LockShadeState.IDLE) {
                endSession(true, "phone-landscape");
            }
            return;
        }
        if (!LockShadeState.isActive(sState)) return;
        sCachedPanelBorder = null;
        sCachedBorderWidth = 0;
        LockShadeHooks.invalidateLayoutIndexSyncCache();
        View root = currentRootView();
        if (root == null) return;
        int orient = newConfig != null
                ? newConfig.orientation
                : root.getResources().getConfiguration().orientation;
        sStartOrientation = orient;
        boolean landscape = orient == Configuration.ORIENTATION_LANDSCAPE;
        LockShadeBackdrop.show(root.getContext(), sConfig, landscape, readDeviceCornerRadius(currentPanel()),
                currentShadeWindowView(root), root);
        notifyCompatState(true, root, currentNssl(), currentPanel());
        LockShadeNoSink.onConfigurationChanged();
        LockShadeLayout.onConfigurationChanged(newConfig);
        refreshTranslateBaseTx();
        applyProgress(sProgress);
    }

    private static Object currentAmbientState() {
        return sAmbientState != null ? sAmbientState.get() : null;
    }

    private static Object currentWindowController() {
        return sWindowController != null ? sWindowController.get() : null;
    }

    private static Object currentExpandController() {
        return sExpandController != null ? sExpandController.get() : null;
    }

    private static Object currentRepoShowingFlow() {
        if (sRepoShowingFlow != null) {
            Object f = sRepoShowingFlow.get();
            if (f != null) return f;
        }
        Object repo = sKeyguardRepo != null ? sKeyguardRepo.get() : null;
        if (repo != null) {
            noteKeyguardRepository(repo);
            return sRepoShowingFlow != null ? sRepoShowingFlow.get() : null;
        }
        return null;
    }

    private static void startPreDrawGuard(View root) {
        if (root == null) return;
        Gen.unpreDraw(root, PRE_DRAW_GUARD);
        Gen.preDraw(root, PRE_DRAW_GUARD);
    }

    private static void stopPreDrawGuard() {
        View root = currentRootView();
        if (root != null) {
            Gen.unpreDraw(root, PRE_DRAW_GUARD);
        }
    }

    private static boolean resolveInsetsReflection(ClassLoader cl) {
        if (sInsetsSetMethod != null && sInsetsFrameVal >= 0 && sInsetsRegionVal >= 0) {
            return true;
        }
        try {
            Class<?> infoCls = Class.forName(
                    "android.view.ViewTreeObserver$InternalInsetsInfo", false, cl);
            sInsetsSetMethod = infoCls.getMethod("setTouchableInsets", int.class);
            sInsetsRegionField = infoCls.getField("touchableRegion");
            sInsetsFrameVal = infoCls.getField("TOUCHABLE_INSETS_FRAME").getInt(null);
            sInsetsRegionVal = infoCls.getField("TOUCHABLE_INSETS_REGION").getInt(null);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void applyWindowLayoutParamsOnce() {
        Object wc = currentWindowController();
        if (wc != null) LockShadeReflection.callOrNull(wc, "applyWindowLayoutParams");
    }

    private static Object obtainInsetsListenerProxy(ClassLoader cl) throws Throwable {
        if (sReusableInsetsProxy != null
                && sInsetsProxyClassLoader == cl
                && sInsetsListenerClass != null
                && sVtoAddInsetsMethod != null
                && sVtoRemoveInsetsMethod != null) {
            return sReusableInsetsProxy;
        }
        Class<?> listenerCls = Class.forName(
                "android.view.ViewTreeObserver$OnComputeInternalInsetsListener", false, cl);
        Method addMethod = ViewTreeObserver.class.getMethod("addOnComputeInternalInsetsListener", listenerCls);
        Method removeMethod = ViewTreeObserver.class.getMethod("removeOnComputeInternalInsetsListener", listenerCls);
        Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{listenerCls}, (p, method, args) -> {
            String name = method.getName();
            if ("onComputeInternalInsets".equals(name) && args != null && args.length == 1) {
                if (Gen.live()) {
                    Object info = args[0];
                    if (Main.realKeyguardLocked()) {
                        // Never write an empty touchable region onto the real lockscreen window.
                        if (info != null && sInsetsSetMethod != null) {
                            try {
                                sInsetsSetMethod.invoke(info, sInsetsFrameVal);
                            } catch (Throwable ignored) {
                            }
                        }
                        if (hasResidualLockShadeState()) {
                            Gen.post(() -> onRealKeyguardShown("insets-guard"));
                        }
                    } else if (LockShadeState.isActive(sState)) {
                        boolean release = LockShadeState.shouldReleaseTouchableOnDismiss(
                                sState, sProgress, sTarget, false);
                        if (info != null && sInsetsSetMethod != null) {
                            try {
                                if (!release) {
                                    sInsetsSetMethod.invoke(info, sInsetsFrameVal);
                                } else {
                                    Region r = sInsetsRegionField != null
                                            ? (Region) sInsetsRegionField.get(info) : null;
                                    if (r != null) r.setEmpty();
                                    sInsetsSetMethod.invoke(info, sInsetsRegionVal);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                return null;
            }
            if ("hashCode".equals(name)) return System.identityHashCode(p);
            if ("equals".equals(name)) return args != null && args.length == 1 && args[0] == p;
            if ("toString".equals(name)) return "MCLockShadeInternalInsets";
            return null;
        });
        sInsetsProxyClassLoader = cl;
        sInsetsListenerClass = listenerCls;
        sVtoAddInsetsMethod = addMethod;
        sVtoRemoveInsetsMethod = removeMethod;
        sReusableInsetsProxy = proxy;
        return proxy;
    }

    private static void startTouchableInsetsOverride(ViewGroup shadeWin, boolean applyNow) {
        if (shadeWin == null || !shadeWin.isAttachedToWindow()) return;
        View existing = sInsetsWindowRef != null ? sInsetsWindowRef.get() : null;
        if (sInsetsOverrideActive && existing == shadeWin) {
            if (applyNow) {
                applyWindowLayoutParamsOnce();
            }
            return;
        }
        stopTouchableInsetsOverride(false);
        ClassLoader cl = shadeWin.getClass().getClassLoader();
        if (!resolveInsetsReflection(cl)) return;
        try {
            Object proxy = obtainInsetsListenerProxy(cl);
            ViewTreeObserver vto = shadeWin.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                sVtoAddInsetsMethod.invoke(vto, proxy);
                sInsetsWindowRef = new WeakReference<>(shadeWin);
                sInsetsListenerProxy = proxy;
                sInsetsOverrideActive = true;
                applyWindowLayoutParamsOnce();
            }
        } catch (Throwable ignored) {
            sInsetsOverrideActive = false;
        }
    }

    private static void stopTouchableInsetsOverride() {
        stopTouchableInsetsOverride(true);
    }

    private static boolean stopTouchableInsetsOverride(boolean applyLayout) {
        View v = sInsetsWindowRef != null ? sInsetsWindowRef.get() : null;
        Object proxy = sInsetsListenerProxy;
        boolean wasActive = sInsetsOverrideActive;
        sInsetsWindowRef = null;
        sInsetsListenerProxy = null;
        sInsetsOverrideActive = false;
        if (wasActive && v != null && proxy != null) {
            try {
                ViewTreeObserver vto = v.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    Method removeMethod = sVtoRemoveInsetsMethod;
                    if (removeMethod == null) {
                        Class<?> listenerCls = Class.forName(
                                "android.view.ViewTreeObserver$OnComputeInternalInsetsListener",
                                false, v.getClass().getClassLoader());
                        removeMethod = ViewTreeObserver.class.getMethod(
                                "removeOnComputeInternalInsetsListener", listenerCls);
                    }
                    removeMethod.invoke(vto, proxy);
                }
            } catch (Throwable ignored) {
            }
        }
        if (wasActive && applyLayout) {
            applyWindowLayoutParamsOnce();
        }
        return wasActive;
    }

    // ------------------------------------------------------------------ HotReload lifecycle

    public static String busyReason() {
        if (sState != LockShadeState.IDLE) {
            return "built-in lock shade is " + LockShadeState.stateName(sState);
        }
        return null;
    }

    public static Object[] save() {
        return new Object[]{
                currentPanel(),
                currentRootView(),
                currentNssl(),
                sNsslController != null ? sNsslController.get() : null,
                currentAmbientState(),
                currentWindowController(),
                currentExpandController(),
                sKeyguardRepo != null ? sKeyguardRepo.get() : null,
                sTouchHandler != null ? sTouchHandler.get() : null,
                currentSwitchController(),
                sShadeWrapper != null ? sShadeWrapper.get() : null,
                sDismissViewController != null ? sDismissViewController.get() : null,
                LockShadeMaterial.currentMaterialInteractor()
        };
    }

    public static void adopt(Object[] saved) {
        if (saved == null) return;
        if (saved.length > 0 && saved[0] != null) noteKeyguardPanel(saved[0]);
        if (saved.length > 1 && saved[1] instanceof View) sRootView = new WeakReference<>((View) saved[1]);
        if (saved.length > 2 && saved[2] != null) noteNssl(saved[2]);
        if (saved.length > 3 && saved[3] != null) noteNsslController(saved[3]);
        if (saved.length > 4 && saved[4] != null) sAmbientState = new WeakReference<>(saved[4]);
        if (saved.length > 5 && saved[5] != null) noteWindowController(saved[5]);
        if (saved.length > 6 && saved[6] != null) noteExpandController(saved[6]);
        if (saved.length > 7 && saved[7] != null) noteKeyguardRepository(saved[7]);
        if (saved.length > 8 && saved[8] != null) noteTouchHandler(saved[8]);
        if (saved.length > 9 && saved[9] != null) noteSwitchController(saved[9]);
        if (saved.length > 10 && saved[10] != null) noteShadeWrapper(saved[10]);
        if (saved.length > 11 && saved[11] != null) noteDismissViewController(saved[11]);
        if (saved.length > 12 && saved[12] != null) LockShadeMaterial.noteMaterialInteractor(saved[12]);
    }

    public static void retire() {
        cancelFrame();
        sOffsetActive = false;
        sOffsetSpring.stop();
        sAnimGen++;
        sOemExpandedDriftCount = 0;
        sPostSwitchSyncRemaining = 0;
        View syncNssl = currentNssl();
        if (syncNssl != null) {
            Gen.removeCallbacksOn(syncNssl, POST_SWITCH_SYNC_RUNNABLE);
        }
        stopTouchableInsetsOverride();
        endSession(true, "retire");
        unregisterTaskStackListener();
        LockShadeTouch.resetTracking();
        LockShadeNoSink.retire();
        LockShadeLayout.retire();
        LockShadeMaterial.retire();
        LockShadeBackdrop.retire();
        synchronized (sBarTransitions) {
            sBarTransitions.clear();
        }
        sPanel = null;
        sRootView = null;
        sNssl = null;
        sNsslController = null;
        sFaceMaskInteractor = null;
        sLastTopMaskVisible = false;
        sLastTopMaskFadeEndY = Integer.MIN_VALUE;
        sRealLockCoverMaskApplied = false;
        sAmbientState = null;
        sWindowController = null;
        sControlCenter = null;
        sCcExpandController = null;
        sCcGetAppearanceMethod = null;
        sCcGetAppearanceMissing = false;
        sCcAppearFlow = null;
        sCcFlowGetValueMethod = null;
        sExpandController = null;
        sKeyguardRepo = null;
        sRepoShowingFlow = null;
        sTouchHandler = null;
        sSysUiState = null;
        sGestureObserver = null;
        resetNativeSwitchOnExit();
        sSwitchController = null;
        sShadeWrapper = null;
        sShadeWindowView = null;
        sSwitchNotifHandler = null;
        sSwitchProgressAnimator = null;
        sSwitchVelocityTracker = null;
        sSwitchShadeTouchHandler = null;
        sCcEventHandler = null;
        sCcHandleExpandMethod = null;
        sHasCachedNativeSwitching = false;
        sCachedNativeSwitching = false;
        sCcLiveExpansion = 0f;
        invalidateCcStateCache();
        clearTopRightCcPull();
        sDismissViewController = null;
        sPanelAnimStatesResolved = false;
        sPanelAnimStateExpandInit = null;
        sPanelAnimStateSlideIn = null;
        sPanelAnimStateAppeared = null;
        sNativeSwitchDownTime = 0L;
        sIgnoredSwitchDownTime = 0L;
        sSwFieldSwitching = null;
        sSwFieldDragging = null;
        sSwFieldSwitchIntercepted = null;
        sSwFieldInitX = null;
        sSwFieldInitY = null;
        sSwFieldTouchSlop = null;
        sSwFieldSlopMultiplier = null;
        sSwFieldSwitchDistance = null;
        sSwFieldFromCtrl = null;
        sSwFieldToCtrl = null;
        sSwFieldProgressAnimating = null;
        sSwMethodIsSwitchable = null;
        sSwMethodGetHandlingEventTarget = null;
        sSwMethodUpdateResources = null;
        sPaFieldProgress = null;
        sNhFieldTriggerAlpha = null;
        sNhFieldTriggerProgress = null;
        sNhFieldSlideAnimating = null;
        sNhMethodUpdateTransX = null;
        sVtMethodAddMovement = null;
        sModalController = null;
        sPendingGutsFallbackRow = null;
        sPendingGutsFallbackModalCtrl = null;
        sNsslControllerInjector = null;
        sTranslateTargets.clear();
        sTranslateBaseTx.clear();
        sRevealTargets.clear();
        sRevealHasTranslateAncestor.clear();
        sScrimViews.clear();
        sCachedNotifContainer = null;
        sPanelFieldNotifContainer = null;
        sCachedDismissView = null;
        sNsslHasTranslateAncestor = false;
        sNcHasTranslateAncestor = false;
        sLastConflictCheckMs = 0L;
        sLastUseCcCheckMs = 0L;
        sCachedDeviceCornerPx = -1f;
        sLastPreDrawMaintenanceMs = 0L;
        sPrewarmScheduled = false;
        sHostViewsCollectedAtMs = 0L;
        sHostViewsPanelRef = null;
        sHostViewsNsslRef = null;
        sReusableInsetsProxy = null;
        sInsetsProxyClassLoader = null;
        sInsetsListenerClass = null;
        sVtoAddInsetsMethod = null;
        sVtoRemoveInsetsMethod = null;
        LockShadeReflection.clearCache();
    }

    public static String describe() {
        return "enabled=" + enabled()
                + " hooksOk=" + sHooksOk
                + " phoneLandBlocked=" + isBlockedByPhoneLandscape()
                + " state=" + LockShadeState.stateName(sState)
                + " progress=" + Math.round(sProgress * 1000f) / 1000f
                + " target=" + Math.round(sTarget * 1000f) / 1000f
                + " pullCapturing=" + sPullCapturing
                + " spoofing=" + sSpoofingKeyguard
                + " switchingCc=" + isControlCenterSwitching()
                + " hasPanel=" + (currentPanel() != null)
                + " hasRoot=" + (currentRootView() != null)
                + " hasNssl=" + (currentNssl() != null)
                + " hasShadeWindow=" + (currentShadeWindowView(currentRootView()) != null)
                + " hasSwitchCtrl=" + (currentSwitchController() != null)
                + " hasShadeWrapper=" + (sShadeWrapper != null && sShadeWrapper.get() != null)
                + " hasRepoFlow=" + (currentRepoShowingFlow() != null)
                + " revealCount=" + sRevealTargets.size()
                + " translateCount=" + sTranslateTargets.size()
                + " scrimCount=" + sScrimViews.size()
                + " curtainAttached=" + LockShadeBackdrop.isCurtainAttached()
                + " externalHL=" + hasExternalHyperLightConflict(true)
                + " mat=" + LockShadeMaterial.describe()
                + " cfg=" + sConfig.toJson();
    }
}
