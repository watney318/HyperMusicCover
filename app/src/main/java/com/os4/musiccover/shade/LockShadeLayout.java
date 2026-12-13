package com.os4.musiccover.shade;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.os4.musiccover.Gen;
import com.os4.musiccover.LockHold;
import com.os4.musiccover.Main;
import com.os4.musiccover.Xp;
import com.os4.musiccover.island.DateStatus;
import com.os4.musiccover.island.NumState;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * Coordinates LockShade layout policies:
 * 1) {@code no_sink} vertical top anchoring (yielding to {@link LockHold} whenever clock-held),
 * 2) landscape dual-column split (clock on start/left, notifications/modal on end/right), and
 * 3) mirrored bottom {@code num_state_view} + Clear-All bar inside the overlay curtain.
 */
public final class LockShadeLayout {
    private LockShadeLayout() {}

    /** Pure layout column bounds in window/screen coordinates. */
    public static final class ColumnBounds {
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public ColumnBounds(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = Math.max(0, top);
            this.right = Math.max(left, right);
            this.bottom = Math.max(this.top, bottom);
        }

        public int width() {
            return Math.max(0, right - left);
        }

        public int height() {
            return Math.max(0, bottom - top);
        }
    }

    /** Dual-column split geometry for landscape LockShade. */
    public static final class LandscapeColumns {
        public final ColumnBounds clockColumn;
        public final ColumnBounds notifColumn;

        public LandscapeColumns(ColumnBounds clockColumn, ColumnBounds notifColumn) {
            this.clockColumn = clockColumn;
            this.notifColumn = notifColumn;
        }
    }

    private static final ThreadLocal<Integer> sSuppressSinkFolme = new ThreadLocal<>();

    private static volatile boolean sLandscapeActive;
    private static volatile float sAnchorY = Float.NaN;

    private static WeakReference<View> sModalViewRef = new WeakReference<>(null);
    private static WeakReference<Object> sClockInjectorRef = new WeakReference<>(null);
    private static WeakReference<View> sOemNumStateRef = new WeakReference<>(null);
    private static WeakReference<Object> sHapticRef = new WeakReference<>(null);
    private static WeakReference<Object> sNotifVmRef = new WeakReference<>(null);
    private static WeakReference<ViewGroup> sNsslChangedMinScrollRef = new WeakReference<>(null);

    private static boolean sHasSavedMinScrollRange;
    private static int sSavedMinScrollRange;

    private static boolean sHasSavedOemNumAlpha;
    private static float sSavedOemNumAlpha = 1f;
    private static final WeakHashMap<View, Float> sSavedOemNumChildTrans = new WeakHashMap<>();

    private static boolean sShortcutsAlphaSaved;
    private static float sSavedShortcutsAlpha = 1f;

    private static final class BottomBarHolder {
        final FrameLayout wrapper;
        final LinearLayout container;
        final LinearLayout mirroredBar;
        final ImageView zenIcon;
        final TextView zenText;
        final TextView divider;
        final TextView count;
        final TextView clearAll;

        BottomBarHolder(
                FrameLayout wrapper,
                LinearLayout container,
                LinearLayout mirroredBar,
                ImageView zenIcon,
                TextView zenText,
                TextView divider,
                TextView count,
                TextView clearAll) {
            this.wrapper = wrapper;
            this.container = container;
            this.mirroredBar = mirroredBar;
            this.zenIcon = zenIcon;
            this.zenText = zenText;
            this.divider = divider;
            this.count = count;
            this.clearAll = clearAll;
        }
    }

    private static WeakReference<BottomBarHolder> sBottomBarRef = new WeakReference<>(null);

    private static final Rect sClearAllScreenRect = new Rect();
    private static final Rect sCountBarScreenRect = new Rect();
    private static final int[] sTmpLoc = new int[2];
    private static final int[] sTmpRootLoc = new int[2];
    private static final int[] sTmpTouchLtrb = new int[4];
    private static final float NUM_PRESS_ALPHA = 0.5f;
    private static final long NUM_PRESS_DURATION_MS = 250L;
    private static final float NUM_RELEASE_SPRING_RESPONSE = 0.38f;
    private static final float NUM_RELEASE_SPRING_OMEGA =
            (float) (2.0 * Math.PI / NUM_RELEASE_SPRING_RESPONSE);
    private static final float NUM_RELEASE_SPRING_STIFFNESS =
            NUM_RELEASE_SPRING_OMEGA * NUM_RELEASE_SPRING_OMEGA;
    private static final float NUM_RELEASE_SPRING_DAMPING =
            2.0f * NUM_RELEASE_SPRING_OMEGA;
    private static final float NUM_RELEASE_MAX_SPEED_PX_PER_SEC = 5000f;
    private static final PathInterpolator sNumPressInterpolator =
            new PathInterpolator(0.2f, 0.0f, 0.2f, 1.0f);
    private static boolean sNumBarPressedTarget = false;
    private static boolean sNumBarSpringRunning = false;
    private static float sNumBarSpringPos = 0f;
    private static float sNumBarSpringVel = 0f;
    private static long sNumBarSpringLastNs = 0L;
    private static final Choreographer.FrameCallback sNumBarSpringCallback =
            LockShadeLayout::stepNumBarReleaseSpring;

    private static float sLastMirroredTextSize = -1f;
    private static int sLastMirroredTextColor = 0;
    private static int sLastDividerColor = 0;
    private static Drawable sLastZenDrawable;
    private static String sLastClearAllText;
    private static boolean sLastClearAllDark = false;

    // Performance caches to prevent 120Hz ConstraintLayout relayouts and repeated lookups.
    private static int sNumStateViewId = -1;
    private static int sAffordanceDimenId = -1;
    private static int sDragRangeDimenId = -1;
    private static int sNotifNumberPluralId = -1;
    private static int sLastBarBottomMargin = Integer.MIN_VALUE;
    private static android.graphics.Typeface sLastMirroredTypeface;
    private static WeakReference<View> sCachedOemSubOwner = new WeakReference<>(null);
    private static WeakReference<TextView> sCachedCountTv = new WeakReference<>(null);
    private static WeakReference<TextView> sCachedZenTv = new WeakReference<>(null);
    private static WeakReference<TextView> sCachedDivTv = new WeakReference<>(null);
    private static WeakReference<View> sCachedZenIconRaw = new WeakReference<>(null);
    private static WeakReference<View> sCachedZenContainer = new WeakReference<>(null);
    private static Field sOemNumCountField;
    private static Field sOemNumCountVisField;
    private static Class<?> sOemNumFieldsClass;
    private static long sLastNotifCountMs = 0L;
    private static int sCachedNotifTotal = 0;
    private static int sCachedNotifClearable = 0;
    private static ViewGroup sCachedNotifCountNssl;
    private static long sLastNormalNotifCountMs = 0L;
    private static int sCachedNormalNotifCount = 0;
    private static ViewGroup sCachedNormalNotifNssl;
    private static Method sRowGetEntryMethod;
    private static Field sRowEntryField;
    private static Field sEntrySbnField;
    private static Method sEntryGetSbnMethod;
    private static Field sSbnIsFocusField;
    private static Method sSbnIsFocusMethod;
    private static Method sRowIsGroupParentMethod;
    private static Method sRowGetChildrenContainerMethod;
    private static Method sChildrenGetCountMethod;
    private static long sLayoutSyncedForSessionGen = -1L;
    private static boolean sBottomBarActive = false;
    private static volatile boolean sMirroredHasCount = false;
    private static boolean sNumStateListenerRegistered = false;
    private static int sLastTickInNumState = -1;
    private static int sLastTickNormalCount = Integer.MIN_VALUE;
    private static int sLastTickOemCount = Integer.MIN_VALUE;
    private static int sLastTickOemCountVis = -1;
    private static int sLastTickOemTop = Integer.MIN_VALUE;
    private static final Runnable sDeferredBottomBarSync = LockShadeLayout::refreshBottomBarNow;

    /**
     * Adjusts the notification Y fed into SystemUI's clock interactor when {@code no_sink} or
     * landscape dual-column mode is active, yielding unconditionally when {@link LockHold} holds.
     */
    public static float adjustNotifY(float requestedY) {
        return adjustNotifY(
                requestedY,
                LockHold.clockHeld(),
                LockShadeController.isActive(),
                LockShadeController.config().noSink,
                sLandscapeActive,
                sAnchorY);
    }

    /** Pure policy decision for adjusting clock notification Y. */
    public static float adjustNotifY(
            float requestedY,
            boolean clockHeld,
            boolean lockShadeActive,
            boolean noSink,
            boolean landscapeDualColumn,
            float anchorY) {
        if (clockHeld || !lockShadeActive) return requestedY;
        if (landscapeDualColumn) return Float.MAX_VALUE;
        if (!noSink) return requestedY;
        if (Float.isNaN(requestedY) || requestedY >= Float.MAX_VALUE / 2f) return requestedY;
        if (Float.isFinite(anchorY) && anchorY > 0f) {
            return Math.min(requestedY, anchorY);
        }
        return requestedY;
    }

    /** Pure dual-column calculation for landscape layout, handling display cutouts and RTL. */
    public static LandscapeColumns computeLandscapeColumns(
            int widthPx,
            int heightPx,
            int safeLeft,
            int safeTop,
            int safeRight,
            int safeBottom,
            int gutterPx,
            boolean isRtl) {
        int clampedW = Math.max(0, widthPx);
        int clampedH = Math.max(0, heightPx);
        int sLeft = Math.max(0, Math.min(safeLeft, clampedW));
        int sRight = Math.max(0, Math.min(safeRight, clampedW - sLeft));
        int sTop = Math.max(0, Math.min(safeTop, clampedH));
        int sBottom = Math.max(0, Math.min(safeBottom, clampedH - sTop));

        int usableLeft = sLeft;
        int usableRight = Math.max(usableLeft, clampedW - sRight);
        int usableWidth = Math.max(0, usableRight - usableLeft);
        int gutter = Math.max(0, Math.min(gutterPx, usableWidth / 4));
        int colWidth = Math.max(0, (usableWidth - gutter) / 2);

        int colTop = sTop;
        int colBottom = Math.max(colTop, clampedH - sBottom);

        ColumnBounds leftCol = new ColumnBounds(usableLeft, colTop, usableLeft + colWidth, colBottom);
        ColumnBounds rightCol = new ColumnBounds(
                usableLeft + colWidth + gutter,
                colTop,
                Math.min(usableRight, usableLeft + colWidth * 2 + gutter),
                colBottom);
        return isRtl
                ? new LandscapeColumns(rightCol, leftCol)
                : new LandscapeColumns(leftCol, rightCol);
    }

    /** Pure visibility gate for the Clear-All pill button. */
    public static boolean shouldShowClearAll(
            boolean clearAllEnabled,
            boolean lockShadeOpen,
            float progress,
            int notifCount,
            boolean hasClearable) {
        return clearAllEnabled && lockShadeOpen && progress > 0.35f && notifCount > 0 && hasClearable;
    }

    /** Pure visibility gate for the mirrored {@code num_state_view} count pill. */
    public static boolean shouldShowCountBar(boolean lockShadeOpen, float progress, boolean hasContent) {
        return lockShadeOpen && progress > 0.35f && hasContent;
    }

    /** Pure hit-test helper for screen-space touch dispatch. */
    public static boolean isPointInBottomControl(float x, float y, int left, int top, int right, int bottom) {
        return right > left && bottom > top && x >= left && x <= right && y >= top && y <= bottom;
    }

    /**
     * Exact OEM {@code NotificationNumStateViewBinder#updateBound} {@code touchableRegion}
     * expansion: {@code Rect.inset(-width / 4, -height / 2)} (1.5x width x 2.0x height centered
     * on the text view), optionally clamped inside {@code [affordanceW, screenW - affordanceW]}.
     */
    public static boolean computeNumStateTouchableBounds(
            int left,
            int top,
            int right,
            int bottom,
            int screenW,
            int affordanceW,
            boolean excludeAffordance,
            int[] outLtrb) {
        if (outLtrb == null || outLtrb.length < 4 || right <= left || bottom <= top) {
            return false;
        }
        int w = right - left;
        int h = bottom - top;
        int padX = w / 4;
        int padY = h / 2;
        int l = left - padX;
        int t = top - padY;
        int r = right + padX;
        int b = bottom + padY;
        if (excludeAffordance && screenW > 0) {
            int safeAff = Math.max(0, affordanceW);
            l = Math.max(l, safeAff);
            r = Math.min(r, screenW - safeAff);
        }
        if (r <= l || b <= t) {
            return false;
        }
        outLtrb[0] = l;
        outLtrb[1] = t;
        outLtrb[2] = r;
        outLtrb[3] = b;
        return true;
    }

    /** Exact OEM {@code NotificationNumStateAreaAnimator$Companion.friction} cubic rubber-band curve. */
    public static float computeNumStateDragFriction(float deltaPx, float rangePx) {
        if (rangePx <= 0f || deltaPx <= 0f) return 0f;
        float t = Math.min(1f, deltaPx / rangePx);
        return (t * t * t / 3f - t * t + t) * rangePx;
    }

    /**
     * Exact OEM {@code NotificationNumStateAreaTouchHandler} -> {@code NotificationNumStateAreaAnimator}
     * drag offset: normalizes upward travel by {@code SWIPE_DISTANCE_THRESHOLD (300px)} before
     * scaling into {@code dragRange} and applying {@link #computeNumStateDragFriction}.
     */
    public static float computeNumStateSwipeOffset(
            float upDeltaPx, float swipeThreshPx, float dragRangePx) {
        if (upDeltaPx <= 0f || swipeThreshPx <= 0f || dragRangePx <= 0f) return 0f;
        float progress = Math.min(1f, upDeltaPx / swipeThreshPx);
        return computeNumStateDragFriction(progress * dragRangePx, dragRangePx);
    }

    /**
     * Exact OEM {@code NotificationNumStateViewBinder} release initial speed clamp:
     * {@code (-vy).coerceIn(0f, 5000f)} in positive upward px/s.
     */
    public static float clampNumStateReleaseSpeed(float velocityYPxPerSec) {
        if (!Float.isFinite(velocityYPxPerSec)) return 0f;
        float upward = -velocityYPxPerSec;
        if (upward <= 0f) return 0f;
        return Math.min(NUM_RELEASE_MAX_SPEED_PX_PER_SEC, upward);
    }

    /** Pure gate matching OEM visibility: show mirrored count only while folded in NUMBER state and not claimed by islands. */
    public static boolean shouldShowMirroredCount(
            boolean inNumberState, boolean islandFolding, boolean hasText) {
        return !islandFolding && hasText && inNumberState;
    }

    /** Resolves folded-state notification count: prefers live NSSL count when unlocked OEM count is zeroed. */
    public static int resolveEffectiveNumStateCount(
            int liveNormalCount, int oemNotifCount, boolean oemCountVisible) {
        if (liveNormalCount > 0) return liveNormalCount;
        if (oemCountVisible && oemNotifCount > 0) return oemNotifCount;
        return 0;
    }

    public static boolean isLandscapeDualColumn() {
        return sLandscapeActive;
    }

    public static boolean isPortraitNoSinkActive() {
        return LockShadeController.enabled()
                && LockShadeController.isActive()
                && !sLandscapeActive
                && LockShadeController.config().noSink
                && !LockHold.clockHeld();
    }

    static void enterFolmeSuppression() {
        Integer prev = sSuppressSinkFolme.get();
        sSuppressSinkFolme.set(prev == null ? 1 : prev + 1);
    }

    static void exitFolmeSuppression() {
        Integer prev = sSuppressSinkFolme.get();
        if (prev == null || prev <= 1) {
            sSuppressSinkFolme.remove();
        } else {
            sSuppressSinkFolme.set(prev - 1);
        }
    }

    static boolean isFolmeSuppressed() {
        Integer v = sSuppressSinkFolme.get();
        return v != null && v > 0;
    }

    static View currentModalView() {
        return sModalViewRef.get();
    }

    static float portraitNoSinkAnchorPx() {
        return Float.isFinite(sAnchorY) && sAnchorY > 0f ? sAnchorY : 0f;
    }

    static void noteClockInjector(Object injector) {
        if (injector != null) sClockInjectorRef = new WeakReference<>(injector);
    }

    static void noteModalWindowView(View modalView) {
        if (modalView != null) {
            sModalViewRef = new WeakReference<>(modalView);
            if (LockShadeLandscape.isActive() && LockShadeController.isActive()) {
                LockShadeLandscape.applyModalWindow(modalView);
            }
        }
    }

    static void noteNotifViewModel(Object vm) {
        if (vm != null) sNotifVmRef = new WeakReference<>(vm);
    }

    static void onOpen() {
        ensureNumStateListener();
        sLayoutSyncedForSessionGen = LockShadeController.sessionGen();
        update(LockShadeController.progress());
    }

    private static void ensureNumStateListener() {
        if (sNumStateListenerRegistered) return;
        sNumStateListenerRegistered = true;
        try {
            NumState.INSTANCE.setFallbackStackProvider(LockShadeController::currentNssl);
            NumState.INSTANCE.addListener(inNumber -> {
                onNumStateChanged(Boolean.TRUE.equals(inNumber));
                return kotlin.Unit.INSTANCE;
            });
        } catch (Throwable ignored) {}
    }

    static void onNumStateChanged(boolean inNumber) {
        if (!LockShadeController.isActive()) return;
        sLastNormalNotifCountMs = 0L;
        refreshBottomBarNow();
        View root = LockShadeController.currentRootView();
        if (root != null && root.isAttachedToWindow()) {
            Gen.removeCallbacksOn(root, sDeferredBottomBarSync);
            Gen.postOn(root, sDeferredBottomBarSync);
        }
    }

    static void refreshBottomBarNow() {
        if (!LockShadeController.isActive()) return;
        View root = LockShadeController.currentRootView();
        View rawNssl = LockShadeController.currentNssl();
        ViewGroup nssl = rawNssl instanceof ViewGroup ? (ViewGroup) rawNssl : null;
        if (root == null || nssl == null) return;
        updateBottomBar(root, nssl, LockShadeController.progress(), sLandscapeActive);
    }

    static void onProgress(float p) {
        if (!LockShadeController.isActive()) {
            restoreAll();
            return;
        }
        if (sLandscapeActive) {
            update(p);
            return;
        }
        long gen = LockShadeController.sessionGen();
        if (sLayoutSyncedForSessionGen != gen) {
            if (p < 0.32f) {
                return;
            }
            sLayoutSyncedForSessionGen = gen;
            update(p);
            return;
        }
        if (!sBottomBarActive) {
            return;
        }
        BottomBarHolder bar = sBottomBarRef.get();
        if (bar != null && bar.container.getVisibility() == View.VISIBLE) {
            float alpha = smoothstep(0.35f, 0.90f, p);
            if (Math.abs(bar.container.getAlpha() - alpha) > 0.005f) {
                bar.container.setAlpha(alpha);
            }
        }
    }

    static void onPreDrawTick() {
        if (!LockShadeController.isActive()) return;
        View root = LockShadeController.currentRootView();
        View rawNssl = LockShadeController.currentNssl();
        ViewGroup nssl = rawNssl instanceof ViewGroup ? (ViewGroup) rawNssl : null;
        if (root == null || nssl == null) return;
        Configuration cfg = root.getResources().getConfiguration();
        boolean landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
                && root.getWidth() > root.getHeight();
        if (landscape) {
            LockShadeLandscape.update(root, nssl, measureBottomBarHeight(root, nssl, LockShadeController.progress()));
        } else {
            if (LockShadeLandscape.isActive()) {
                restoreLandscape();
            }
            checkPortraitBottomBarDirty(root, nssl);
        }
    }

    private static void checkPortraitBottomBarDirty(View root, ViewGroup nssl) {
        int inNum = isCurrentlyInNumState() ? 1 : 0;
        int liveCount = inNum == 1
                ? countNormalNotificationsCached(nssl, inNum != sLastTickInNumState)
                : 0;
        View oemNum = sOemNumStateRef.get();
        if (oemNum == null || !oemNum.isAttachedToWindow()) {
            oemNum = findOemNumStateView(root);
        }
        int count = Integer.MIN_VALUE;
        int vis = -1;
        int oemTop = Integer.MIN_VALUE;
        if (oemNum != null) {
            ensureOemNumFields(oemNum);
            if (sOemNumCountField != null) {
                try {
                    count = sOemNumCountField.getInt(oemNum);
                } catch (Throwable ignored) {}
            }
            if (sOemNumCountVisField != null) {
                try {
                    vis = sOemNumCountVisField.getBoolean(oemNum) ? 1 : 0;
                } catch (Throwable ignored) {}
            }
            if (oemNum.isAttachedToWindow() && oemNum.getHeight() > 0) {
                oemNum.getLocationOnScreen(sTmpLoc);
                oemTop = sTmpLoc[1];
            }
        }
        boolean rectMissing = sMirroredHasCount && sCountBarScreenRect.isEmpty();
        boolean oemTopChanged = oemTop != sLastTickOemTop
                && (oemTop == Integer.MIN_VALUE || sLastTickOemTop == Integer.MIN_VALUE
                || Math.abs(oemTop - sLastTickOemTop) > 1);
        if (inNum != sLastTickInNumState
                || liveCount != sLastTickNormalCount
                || count != sLastTickOemCount
                || vis != sLastTickOemCountVis
                || oemTopChanged
                || rectMissing) {
            sLastTickInNumState = inNum;
            sLastTickNormalCount = liveCount;
            sLastTickOemCount = count;
            sLastTickOemCountVis = vis;
            sLastTickOemTop = oemTop;
            updateBottomBar(root, nssl, LockShadeController.progress(), false);
        }
    }

    static void onConfigurationChanged(Configuration newConfig) {
        if (!LockShadeController.isActive()) {
            restoreAll();
            return;
        }
        update(LockShadeController.progress());
    }

    static void onExit() {
        onExit(false);
    }

    static void onExit(boolean enteringKeyguard) {
        restoreAll(enteringKeyguard);
    }

    static void retire() {
        restoreAll();
        detachBottomBar();
        sModalViewRef = new WeakReference<>(null);
        sClockInjectorRef = new WeakReference<>(null);
        sOemNumStateRef = new WeakReference<>(null);
        sHapticRef = new WeakReference<>(null);
        sNotifVmRef = new WeakReference<>(null);
        sClearAllScreenRect.setEmpty();
        sCountBarScreenRect.setEmpty();
        sLastZenDrawable = null;
        sLastMirroredTypeface = null;
        sLastClearAllText = null;
        sLastBarBottomMargin = Integer.MIN_VALUE;
        sNumStateViewId = -1;
        sAffordanceDimenId = -1;
        clearOemSubCache();
        sLastNotifCountMs = 0L;
        sCachedNotifCountNssl = null;
        sAnchorY = Float.NaN;
    }

    private static void update(float progress) {
        View root = LockShadeController.currentRootView();
        View rawNssl = LockShadeController.currentNssl();
        ViewGroup nssl = rawNssl instanceof ViewGroup ? (ViewGroup) rawNssl : null;
        if (root == null || nssl == null || !LockShadeController.isActive()) {
            restoreAll();
            return;
        }

        Configuration cfg = root.getResources().getConfiguration();
        boolean landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
                && root.getWidth() > root.getHeight();
        sLandscapeActive = landscape;

        if (!landscape) {
            if (LockShadeLandscape.isActive()) {
                restoreLandscape();
            }
            applyPortraitNoSink(root, nssl);
        } else {
            restoreMinScrollRange();
            sAnchorY = Float.NaN;
            int barH = measureBottomBarHeight(root, nssl, progress);
            LockShadeLandscape.update(root, nssl, barH);
            fadeOutPortraitShortcutsForLandscape(progress);
        }

        updateBottomBar(root, nssl, progress, landscape);
    }

    private static int measureBottomBarHeight(View root, ViewGroup nssl, float progress) {
        ViewGroup rootGroup = root instanceof ViewGroup ? (ViewGroup) root : null;
        if (rootGroup == null) return 0;
        BottomBarHolder bar = ensureBottomBarViews(rootGroup);
        if (bar == null) return 0;

        View oemNum = findOemNumStateView(root);
        syncFromOemNumState(bar, oemNum, nssl, root.getContext());
        int[] notifInfo = countNotifications(nssl);
        boolean showClear = shouldShowClearAll(
                LockShadeController.config().clearAll,
                LockShadeController.isActive(),
                progress,
                notifInfo[0],
                notifInfo[1] > 0);
        boolean showCount = shouldShowCountBar(
                LockShadeController.isActive(),
                progress,
                bar.mirroredBar.getVisibility() == View.VISIBLE);
        bar.clearAll.setVisibility(showClear ? View.VISIBLE : View.GONE);
        if (!showClear && !showCount) {
            return 0;
        }
        int h = bar.container.getHeight();
        if (h <= 0) {
            bar.container.measure(
                    View.MeasureSpec.makeMeasureSpec(root.getWidth(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(root.getHeight(), View.MeasureSpec.AT_MOST));
            h = bar.container.getMeasuredHeight();
        }
        return Math.max(0, h);
    }

    private static void fadeOutPortraitShortcutsForLandscape(float progress) {
        View shortcuts = LockShadeController.currentBottomShortcutsView();
        if (shortcuts == null) return;
        if (!sShortcutsAlphaSaved) {
            sSavedShortcutsAlpha = shortcuts.getAlpha();
            sShortcutsAlphaSaved = true;
        }
        float factor = smoothstep(0.05f, 0.85f, progress);
        float targetAlpha = 1f - factor;
        if (Math.abs(shortcuts.getAlpha() - targetAlpha) > 0.01f) {
            shortcuts.setAlpha(targetAlpha);
        }
    }

    private static void applyPortraitNoSink(View root, ViewGroup nssl) {
        if (!LockShadeController.config().noSink || LockHold.clockHeld()) {
            restoreMinScrollRange();
            sAnchorY = Float.NaN;
            return;
        }
        // Latch the unobstructed/initial clock bottom once per session so shrinking never ratchets anchorY.
        if (Float.isNaN(sAnchorY)) {
            sAnchorY = computeClockBottomAnchor(root);
        }
        applyZeroMinScrollRange(nssl);
    }

    private static float computeClockBottomAnchor(View root) {
        float density = root.getResources().getDisplayMetrics().density;
        float marginPx = 8f * density;
        Object injector = sClockInjectorRef.get();
        if (injector == null && Main.sContainer != null) {
            try {
                injector = Xp.getObjectField(Main.sContainer, "keyguardClockInjector");
            } catch (Throwable ignored) {}
        }
        if (injector != null) {
            try {
                Object bottom = Xp.callMethod(injector, "getClockBottom");
                if (bottom instanceof Number) {
                    int b = ((Number) bottom).intValue();
                    if (b > 0) return b + marginPx;
                }
            } catch (Throwable ignored) {}
        }
        if (Main.sContainer != null) {
            int h = Main.sContainer.getHeight();
            if (h > 0) return Main.sContainer.getTop() + h + marginPx;
        }
        return Float.NaN;
    }

    private static void applyZeroMinScrollRange(ViewGroup nssl) {
        if (nssl == null) return;
        try {
            Field f = findField(nssl.getClass(), "mMinScrollRange");
            if (f == null) return;
            int current = f.getInt(nssl);
            if (!sHasSavedMinScrollRange && current > 0) {
                sSavedMinScrollRange = current;
                sHasSavedMinScrollRange = true;
                sNsslChangedMinScrollRef = new WeakReference<>(nssl);
            }
            if (current != 0) {
                f.setInt(nssl, 0);
                try {
                    Xp.callMethod(nssl, "requestChildrenUpdate");
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static void restoreMinScrollRange() {
        if (!sHasSavedMinScrollRange) return;
        ViewGroup nssl = sNsslChangedMinScrollRef.get();
        sHasSavedMinScrollRange = false;
        sNsslChangedMinScrollRef = new WeakReference<>(null);
        if (nssl == null) return;
        try {
            Field f = findField(nssl.getClass(), "mMinScrollRange");
            if (f != null) {
                f.setInt(nssl, sSavedMinScrollRange);
                try {
                    Xp.callMethod(nssl, "requestChildrenUpdate");
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static LandscapeColumns resolveRootLandscapeColumns(View root) {
        int w = root.getWidth();
        int h = root.getHeight();
        float density = root.getResources().getDisplayMetrics().density;
        int padH = Math.round(16f * density);
        int padTop = Math.round(24f * density);
        int padBottom = Math.round(20f * density);
        int gutter = Math.round(24f * density);

        int safeLeft = padH;
        int safeRight = padH;
        int safeTop = padTop;
        int safeBottom = padBottom;

        WindowInsets wi = root.getRootWindowInsets();
        if (wi != null) {
            Insets sys = wi.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            safeLeft = Math.max(safeLeft, sys.left + Math.round(8f * density));
            safeRight = Math.max(safeRight, sys.right + Math.round(8f * density));
            safeTop = Math.max(safeTop, sys.top + Math.round(8f * density));
            safeBottom = Math.max(safeBottom, sys.bottom + Math.round(12f * density));
            DisplayCutout cutout = wi.getDisplayCutout();
            if (cutout != null) {
                safeLeft = Math.max(safeLeft, cutout.getSafeInsetLeft() + Math.round(8f * density));
                safeRight = Math.max(safeRight, cutout.getSafeInsetRight() + Math.round(8f * density));
            }
        }

        boolean rtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        return computeLandscapeColumns(w, h, safeLeft, safeTop, safeRight, safeBottom, gutter, rtl);
    }

    private static void restoreLandscape() {
        sLandscapeActive = false;
        LockShadeLandscape.restore();
        if (sShortcutsAlphaSaved) {
            View shortcuts = LockShadeController.currentBottomShortcutsView();
            if (shortcuts != null) shortcuts.setAlpha(sSavedShortcutsAlpha);
            sShortcutsAlphaSaved = false;
        }
    }

    private static void restoreAll() {
        restoreAll(false);
    }

    private static void restoreAll(boolean enteringKeyguard) {
        if (enteringKeyguard) {
            // Do not overwrite real-keyguard NSSL mMinScrollRange with an unlocked snapshot.
            sHasSavedMinScrollRange = false;
            sNsslChangedMinScrollRef = new WeakReference<>(null);
        } else {
            restoreMinScrollRange();
        }
        sAnchorY = Float.NaN;
        sLayoutSyncedForSessionGen = -1L;
        sBottomBarActive = false;
        sMirroredHasCount = false;
        sLastTickInNumState = -1;
        sLastTickNormalCount = Integer.MIN_VALUE;
        sLastTickOemCount = Integer.MIN_VALUE;
        sLastTickOemCountVis = -1;
        sLastTickOemTop = Integer.MIN_VALUE;
        View root = LockShadeController.currentRootView();
        if (root != null) {
            Gen.removeCallbacksOn(root, sDeferredBottomBarSync);
        }
        restoreLandscape();
        restoreOemNumStateAlpha();
        stopNumBarReleaseSpring();
        sNumBarPressedTarget = false;
        hideBottomBar();
        sLastNotifCountMs = 0L;
        sCachedNotifCountNssl = null;
        sLastNormalNotifCountMs = 0L;
        sCachedNormalNotifCount = 0;
        sCachedNormalNotifNssl = null;
        sClearAllScreenRect.setEmpty();
        sCountBarScreenRect.setEmpty();
    }

    /** Re-asserts hidden transitionAlpha on OEM NotificationNumStateView children during active LockShade. */
    static void keepOemNumStateHidden() {
        if (!LockShadeController.isActive()) return;
        View oemNum = findOemNumStateView(LockShadeController.currentRootView());
        if (oemNum != null) {
            hideOemNumState(oemNum);
        }
    }

    /** Resolves portrait bottom-bar bottomMargin, tracking OEM num-state vertical lifts (including low-FOD). */
    public static int computePortraitBottomBarMargin(
            int bottomSafe, int rootHeight, boolean hasOemNum, int oemBottomMargin) {
        if (!hasOemNum || rootHeight <= 0) return bottomSafe;
        int minValid = bottomSafe / 2;
        int maxValid = (rootHeight * 2) / 3;
        if (oemBottomMargin >= minValid && oemBottomMargin <= maxValid) {
            return oemBottomMargin;
        }
        return bottomSafe;
    }

    /** True only when the bottom bar should render DND (勿扰) itself instead of DateStatus. */
    public static boolean shouldMirrorZen(
            boolean dateStatusHidesZen, int zenViewMeasuredWidth, boolean zenTextVisible) {
        return !dateStatusHidesZen && zenViewMeasuredWidth > 0 && zenTextVisible;
    }

    private static void updateBottomBar(View root, ViewGroup nssl, float progress, boolean landscape) {
        ViewGroup rootGroup = root instanceof ViewGroup ? (ViewGroup) root : null;
        if (rootGroup == null) return;

        BottomBarHolder bar = ensureBottomBarViews(rootGroup);
        if (bar == null) return;

        View oemNum = findOemNumStateView(root);
        if (oemNum != null) {
            hideOemNumState(oemNum);
        }
        syncFromOemNumState(bar, oemNum, nssl, root.getContext());

        boolean clearAllEnabled = LockShadeController.config().clearAll;
        int notifCount = 0;
        boolean hasClearable = false;
        if (clearAllEnabled) {
            int[] notifInfo = countNotificationsCached(nssl, progress);
            notifCount = notifInfo[0];
            hasClearable = notifInfo[1] > 0;
        }
        boolean showClear = shouldShowClearAll(
                clearAllEnabled,
                LockShadeController.isActive(),
                progress,
                notifCount,
                hasClearable);
        boolean showCount = shouldShowCountBar(
                LockShadeController.isActive(),
                progress,
                bar.mirroredBar.getVisibility() == View.VISIBLE);

        int wantClearVis = showClear ? View.VISIBLE : View.GONE;
        if (bar.clearAll.getVisibility() != wantClearVis) {
            bar.clearAll.setVisibility(wantClearVis);
        }
        if (showClear) {
            updateClearAllStyle(bar, root.getContext());
        }

        if (!showClear && !showCount) {
            sBottomBarActive = false;
            sMirroredHasCount = false;
            bar.mirroredBar.animate().cancel();
            bar.mirroredBar.setTranslationY(0f);
            bar.mirroredBar.setAlpha(1f);
            if (bar.container.getVisibility() != View.GONE) bar.container.setVisibility(View.GONE);
            if (bar.wrapper.getVisibility() != View.GONE) bar.wrapper.setVisibility(View.GONE);
            sClearAllScreenRect.setEmpty();
            sCountBarScreenRect.setEmpty();
            return;
        }
        sBottomBarActive = true;

        if (bar.wrapper.getVisibility() != View.VISIBLE) bar.wrapper.setVisibility(View.VISIBLE);
        if (bar.container.getVisibility() != View.VISIBLE) bar.container.setVisibility(View.VISIBLE);
        float alpha = smoothstep(0.35f, 0.90f, progress);
        if (Math.abs(bar.container.getAlpha() - alpha) > 0.005f) {
            bar.container.setAlpha(alpha);
        }
        // Mounted inside keyguardRootView so it rides the lockscreen UI directly without rising from bottom.
        if (bar.container.getTranslationY() != 0f) {
            bar.container.setTranslationY(0f);
        }

        positionBottomBar(bar, root, rootGroup, oemNum, showClear, landscape);
        boolean settledOrNeedRects = alpha > 0.25f && (progress >= 0.98f
                || (showClear && sClearAllScreenRect.isEmpty())
                || (showCount && sMirroredHasCount && sCountBarScreenRect.isEmpty()));
        if (settledOrNeedRects || alpha <= 0.25f) {
            recordHitRects(bar, alpha > 0.25f, showClear, showCount && sMirroredHasCount);
        } else if (!sMirroredHasCount || !showCount) {
            sCountBarScreenRect.setEmpty();
        }
    }

    private static BottomBarHolder ensureBottomBarViews(ViewGroup host) {
        BottomBarHolder existing = sBottomBarRef.get();
        if (existing != null && existing.wrapper.getParent() == host) return existing;
        detachBottomBar();
        Context ctx = host.getContext();
        float d = ctx.getResources().getDisplayMetrics().density;

        FrameLayout wrapper = new FrameLayout(ctx);
        // KeyguardRootView is a ConstraintLayout: every child must carry a unique generated ID
        // or ConstraintSet.clone() throws during blueprint / configuration refreshes.
        wrapper.setId(View.generateViewId());
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);
        wrapper.setClickable(false);
        wrapper.setFocusable(false);
        wrapper.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        LinearLayout container = new LinearLayout(ctx);
        container.setId(View.generateViewId());
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        container.setClipChildren(false);
        container.setClipToPadding(false);

        LinearLayout mirror = new LinearLayout(ctx);
        mirror.setOrientation(LinearLayout.HORIZONTAL);
        mirror.setGravity(Gravity.CENTER_VERTICAL);
        mirror.setPadding(Math.round(12f * d), Math.round(4f * d), Math.round(12f * d), Math.round(4f * d));
        mirror.setVisibility(View.GONE);

        ImageView zenIcon = new ImageView(ctx);
        zenIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams zenIconLp = new LinearLayout.LayoutParams(
                Math.round(16f * d), Math.round(16f * d));
        zenIconLp.setMarginEnd(Math.round(4f * d));
        zenIcon.setVisibility(View.GONE);
        mirror.addView(zenIcon, zenIconLp);

        TextView zenText = new TextView(ctx);
        zenText.setSingleLine(true);
        zenText.setTextColor(0xFFFFFFFF);
        zenText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        zenText.setVisibility(View.GONE);
        mirror.addView(zenText);

        TextView divider = new TextView(ctx);
        divider.setSingleLine(true);
        divider.setText(" | ");
        divider.setTextColor(0x99FFFFFF);
        divider.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        divider.setVisibility(View.GONE);
        mirror.addView(divider);

        TextView count = new TextView(ctx);
        count.setSingleLine(true);
        count.setTextColor(0xFFFFFFFF);
        count.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        count.setVisibility(View.GONE);
        mirror.addView(count);

        TextView clearBtn = new TextView(ctx);
        clearBtn.setSingleLine(true);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        clearBtn.setPadding(Math.round(18f * d), Math.round(8f * d), Math.round(18f * d), Math.round(8f * d));
        clearBtn.setText(resolveClearAllLabel(ctx));
        clearBtn.setVisibility(View.GONE);

        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearLp.topMargin = Math.round(6f * d);

        container.addView(mirror, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(clearBtn, clearLp);

        FrameLayout.LayoutParams containerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        wrapper.addView(container, containerLp);

        host.addView(wrapper, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        applyConstraintMatchParentIfNeeded(wrapper);

        BottomBarHolder bar = new BottomBarHolder(
                wrapper, container, mirror, zenIcon, zenText, divider, count, clearBtn);
        Gen.layoutChange(mirror, (v, l, t, r, b, ol, ot, or, ob) -> {
            if (!sBottomBarActive || bar.container.getAlpha() <= 0.25f || !sMirroredHasCount) {
                sCountBarScreenRect.setEmpty();
            } else {
                captureRect(v, sCountBarScreenRect);
            }
        });
        Gen.layoutChange(clearBtn, (v, l, t, r, b, ol, ot, or, ob) -> {
            if (!sBottomBarActive || bar.container.getAlpha() <= 0.25f) {
                sClearAllScreenRect.setEmpty();
            } else {
                captureRect(v, sClearAllScreenRect);
            }
        });
        sBottomBarRef = new WeakReference<>(bar);
        return bar;
    }

    private static void hideBottomBar() {
        BottomBarHolder bar = sBottomBarRef.get();
        sMirroredHasCount = false;
        if (bar != null) {
            bar.mirroredBar.animate().cancel();
            bar.mirroredBar.setTranslationY(0f);
            bar.mirroredBar.setAlpha(1f);
            if (bar.container.getVisibility() != View.GONE) bar.container.setVisibility(View.GONE);
            if (bar.wrapper.getVisibility() != View.GONE) bar.wrapper.setVisibility(View.GONE);
            bar.container.setAlpha(0f);
        }
    }

    private static void detachBottomBar() {
        stopNumBarReleaseSpring();
        sNumBarPressedTarget = false;
        BottomBarHolder bar = sBottomBarRef.get();
        if (bar != null) {
            ViewParent p = bar.wrapper.getParent();
            if (p instanceof ViewGroup) ((ViewGroup) p).removeView(bar.wrapper);
        }
        sBottomBarRef = new WeakReference<>(null);
        sLastBarBottomMargin = Integer.MIN_VALUE;
    }

    private static void positionBottomBar(
            BottomBarHolder bar, View root, ViewGroup host, View oemNum, boolean showClear, boolean landscape) {
        if (bar == null) return;
        float d = root.getResources().getDisplayMetrics().density;
        int bottomSafe = Math.round(28f * d);
        if (sAffordanceDimenId == -1) {
            sAffordanceDimenId = root.getResources().getIdentifier(
                    "keyguard_affordance_fixed_height", "dimen", "com.android.systemui");
        }
        if (sAffordanceDimenId != 0) {
            try {
                int affH = root.getResources().getDimensionPixelSize(sAffordanceDimenId);
                if (affH > 0) bottomSafe = Math.max(bottomSafe, affH / 2);
            } catch (Throwable ignored) {}
        }
        WindowInsets wi = root.getRootWindowInsets();
        if (wi != null) {
            Insets sys = wi.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars());
            bottomSafe = Math.max(bottomSafe, sys.bottom + Math.round(12f * d));
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bar.container.getLayoutParams();
        if (lp == null) return;
        int targetMargin = bottomSafe;
        if (!landscape && oemNum != null && oemNum.isAttachedToWindow()
                && oemNum.getHeight() > 0 && root.getHeight() > 0) {
            oemNum.getLocationOnScreen(sTmpLoc);
            root.getLocationOnScreen(sTmpRootLoc);
            int oemBottomMargin = (sTmpRootLoc[1] + root.getHeight()) - (sTmpLoc[1] + oemNum.getHeight());
            targetMargin = computePortraitBottomBarMargin(bottomSafe, root.getHeight(), true, oemBottomMargin);
        }
        float targetTx = 0f;
        if (landscape && root.getWidth() > 0) {
            LockShadeLandscape.Metrics lm = LockShadeLandscape.currentMetrics();
            float targetCenter;
            if (lm != null && lm.notifWidth() > 0) {
                targetCenter = (lm.notifLeft + lm.notifRight) * 0.5f;
                targetMargin = Math.max(bottomSafe, lm.safeBottom + Math.round(12f * d));
            } else {
                LandscapeColumns cols = resolveRootLandscapeColumns(root);
                targetCenter = (cols.notifColumn.left + cols.notifColumn.right) * 0.5f;
            }
            float hostCenter = host.getWidth() > 0 ? host.getWidth() * 0.5f : root.getWidth() * 0.5f;
            targetTx = targetCenter - hostCenter;
        }
        if (Math.abs(bar.container.getTranslationX() - targetTx) > 0.25f) {
            bar.container.setTranslationX(targetTx);
        }
        if (Math.abs(lp.bottomMargin - targetMargin) > 1
                && (lp.bottomMargin != targetMargin || sLastBarBottomMargin != targetMargin)) {
            lp.bottomMargin = targetMargin;
            sLastBarBottomMargin = targetMargin;
            bar.container.setLayoutParams(lp);
        }
    }

    private static void clearOemSubCache() {
        sCachedOemSubOwner = new WeakReference<>(null);
        sCachedCountTv = new WeakReference<>(null);
        sCachedZenTv = new WeakReference<>(null);
        sCachedDivTv = new WeakReference<>(null);
        sCachedZenIconRaw = new WeakReference<>(null);
        sCachedZenContainer = new WeakReference<>(null);
    }

    private static void syncFromOemNumState(
            BottomBarHolder bar, View oemNum, ViewGroup nssl, Context ctx) {
        if (bar == null) return;
        TextView countTv = null;
        TextView zenTv = null;
        TextView divTv = null;
        View zenIconRaw = null;
        View zenContainer = null;
        if (oemNum != null) {
            if (sCachedOemSubOwner.get() == oemNum) {
                countTv = sCachedCountTv.get();
                zenTv = sCachedZenTv.get();
                divTv = sCachedDivTv.get();
                zenIconRaw = sCachedZenIconRaw.get();
                zenContainer = sCachedZenContainer.get();
            } else {
                countTv = findSubTextView(oemNum, "notificationCountView", "notification_count_view");
                zenTv = findSubTextView(oemNum, "zenText", "zen_text");
                divTv = findSubTextView(oemNum, "dividingLine", "dividing_line");
                zenIconRaw = findSubView(oemNum, "zenIcon", "zen_icon");
                zenContainer = findSubView(oemNum, "zenView", "zen_view");
                sCachedOemSubOwner = new WeakReference<>(oemNum);
                sCachedCountTv = new WeakReference<>(countTv);
                sCachedZenTv = new WeakReference<>(zenTv);
                sCachedDivTv = new WeakReference<>(divTv);
                sCachedZenIconRaw = new WeakReference<>(zenIconRaw);
                sCachedZenContainer = new WeakReference<>(zenContainer);
            }
        }

        float textSize = countTv != null ? countTv.getTextSize() : 14f * ctx.getResources().getDisplayMetrics().density;
        int color = countTv != null ? countTv.getCurrentTextColor() : 0;
        if (color == 0 && zenTv != null) color = zenTv.getCurrentTextColor();
        if (color == 0) color = 0xFFFFFFFF;
        int divColor = divTv != null && divTv.getCurrentTextColor() != 0 ? divTv.getCurrentTextColor() : color;
        android.graphics.Typeface tf = countTv != null ? countTv.getTypeface()
                : (zenTv != null ? zenTv.getTypeface() : null);

        if (Math.abs(sLastMirroredTextSize - textSize) > 0.25f) {
            sLastMirroredTextSize = textSize;
            bar.count.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize);
            bar.zenText.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize);
            bar.divider.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize);
        }
        if (tf != null && sLastMirroredTypeface != tf) {
            sLastMirroredTypeface = tf;
            bar.count.setTypeface(tf);
            bar.zenText.setTypeface(tf);
            bar.divider.setTypeface(tf);
        }
        if (sLastMirroredTextColor != color) {
            sLastMirroredTextColor = color;
            bar.count.setTextColor(color);
            bar.zenText.setTextColor(color);
        }
        if (sLastDividerColor != divColor) {
            sLastDividerColor = divColor;
            bar.divider.setTextColor(divColor);
        }

        boolean inNum = isCurrentlyInNumState();
        boolean islandFolding = NumState.INSTANCE.getFolding();
        boolean oemModelCountVis = false;
        int oemNotifCount = -1;
        if (oemNum != null) {
            ensureOemNumFields(oemNum);
            if (sOemNumCountVisField != null) {
                try {
                    oemModelCountVis = sOemNumCountVisField.getBoolean(oemNum);
                } catch (Throwable ignored) {}
            }
            if (sOemNumCountField != null) {
                try {
                    oemNotifCount = sOemNumCountField.getInt(oemNum);
                } catch (Throwable ignored) {}
            }
        }

        int liveNormalCount = inNum ? countNormalNotificationsCached(nssl, true) : 0;
        int effectiveCount = resolveEffectiveNumStateCount(liveNormalCount, oemNotifCount, oemModelCountVis);
        boolean allowCount = shouldShowMirroredCount(inNum, islandFolding, effectiveCount > 0);
        CharSequence rawCountTxt = countTv != null ? countTv.getText() : null;
        CharSequence formatted = allowCount ? formatNotificationCountText(ctx, effectiveCount) : null;
        CharSequence countTxt = allowCount
                ? (!TextUtils.isEmpty(formatted) ? formatted : rawCountTxt)
                : null;

        int zenMeasuredW = zenContainer != null
                ? zenContainer.getMeasuredWidth()
                : (zenTv != null ? zenTv.getMeasuredWidth() : 0);
        boolean allowZen = shouldMirrorZen(
                DateStatus.hidesZenAtBottom(),
                zenMeasuredW,
                zenTv != null && zenTv.getVisibility() == View.VISIBLE);
        CharSequence zenTxt = allowZen && zenTv != null ? zenTv.getText() : null;
        CharSequence divTxt = divTv != null && divTv.getVisibility() == View.VISIBLE ? divTv.getText() : null;

        boolean hasCount = !TextUtils.isEmpty(countTxt);
        sMirroredHasCount = hasCount;
        boolean hasZenText = !TextUtils.isEmpty(zenTxt);

        if (hasCount) {
            if (!TextUtils.equals(bar.count.getText(), countTxt)) bar.count.setText(countTxt);
            bar.count.setVisibility(View.VISIBLE);
        } else {
            bar.count.setVisibility(View.GONE);
        }
        if (hasZenText) {
            if (!TextUtils.equals(bar.zenText.getText(), zenTxt)) bar.zenText.setText(zenTxt);
            bar.zenText.setVisibility(View.VISIBLE);
        } else {
            bar.zenText.setVisibility(View.GONE);
        }
        bar.divider.setVisibility(hasCount && hasZenText && !TextUtils.isEmpty(divTxt) ? View.VISIBLE : View.GONE);
        if (!TextUtils.isEmpty(divTxt) && !TextUtils.equals(bar.divider.getText(), divTxt)) {
            bar.divider.setText(divTxt);
        }

        Drawable zenDrawable = allowZen && zenIconRaw instanceof ImageView && zenIconRaw.getVisibility() == View.VISIBLE
                ? ((ImageView) zenIconRaw).getDrawable() : null;
        if (zenDrawable != null) {
            if (sLastZenDrawable != zenDrawable) {
                sLastZenDrawable = zenDrawable;
                Drawable copy = zenDrawable.getConstantState() != null
                        ? zenDrawable.getConstantState().newDrawable().mutate() : zenDrawable;
                bar.zenIcon.setImageDrawable(copy);
            }
            bar.zenIcon.setVisibility(View.VISIBLE);
        } else {
            bar.zenIcon.setVisibility(View.GONE);
        }

        boolean any = hasCount || hasZenText || zenDrawable != null;
        bar.mirroredBar.setVisibility(any ? View.VISIBLE : View.GONE);
    }

    private static void updateClearAllStyle(BottomBarHolder bar, Context ctx) {
        if (bar == null) return;
        boolean darkUi = (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (bar.clearAll.getBackground() != null && sLastClearAllDark == darkUi) return;
        sLastClearAllDark = darkUi;
        float d = ctx.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(24f * d);
        if (darkUi) {
            bg.setColor(0x4D2A2C34);
            bg.setStroke(Math.max(1, Math.round(0.75f * d)), 0x33FFFFFF);
            bar.clearAll.setTextColor(0xFFF2F4F8);
        } else {
            bg.setColor(0x66FFFFFF);
            bg.setStroke(Math.max(1, Math.round(0.75f * d)), 0x44FFFFFF);
            bar.clearAll.setTextColor(0xFF1A1C22);
        }
        bar.clearAll.setBackground(bg);
    }

    private static void recordHitRects(BottomBarHolder bar, boolean active, boolean showClear, boolean showCount) {
        if (!active || bar == null) {
            sClearAllScreenRect.setEmpty();
            sCountBarScreenRect.setEmpty();
            return;
        }
        if (showClear) {
            captureRect(bar.clearAll, sClearAllScreenRect);
        } else {
            sClearAllScreenRect.setEmpty();
        }
        if (showCount) {
            captureRect(bar.mirroredBar, sCountBarScreenRect);
        } else {
            sCountBarScreenRect.setEmpty();
        }
    }

    private static void captureRect(View view, Rect out) {
        if (view == null || view.getVisibility() != View.VISIBLE
                || view.getWidth() <= 0 || view.getHeight() <= 0) {
            out.setEmpty();
            return;
        }
        view.getLocationOnScreen(sTmpLoc);
        out.set(sTmpLoc[0], sTmpLoc[1], sTmpLoc[0] + view.getWidth(), sTmpLoc[1] + view.getHeight());
    }

    static boolean isPointInClearAll(float rawX, float rawY) {
        return isPointInBottomControl(
                rawX, rawY,
                sClearAllScreenRect.left, sClearAllScreenRect.top,
                sClearAllScreenRect.right, sClearAllScreenRect.bottom);
    }

    static boolean isPointInCountBar(float rawX, float rawY) {
        if (!sMirroredHasCount) return false;
        refreshCountBarScreenRectIfNeeded();
        return isPointInBottomControl(
                rawX, rawY,
                sCountBarScreenRect.left, sCountBarScreenRect.top,
                sCountBarScreenRect.right, sCountBarScreenRect.bottom);
    }

    static boolean isNumStateCountVisible() {
        BottomBarHolder bar = sBottomBarRef.get();
        return sBottomBarActive
                && sMirroredHasCount
                && bar != null
                && bar.mirroredBar.getVisibility() == View.VISIBLE
                && bar.container.getAlpha() > 0.25f;
    }

    private static void refreshCountBarScreenRectIfNeeded() {
        if (!sMirroredHasCount) {
            sCountBarScreenRect.setEmpty();
            return;
        }
        BottomBarHolder bar = sBottomBarRef.get();
        if (bar != null
                && bar.mirroredBar.getVisibility() == View.VISIBLE
                && bar.mirroredBar.getWidth() > 0
                && bar.mirroredBar.getHeight() > 0) {
            captureRect(bar.mirroredBar, sCountBarScreenRect);
            return;
        }
        if (sCountBarScreenRect.isEmpty()) {
            View oemNum = sOemNumStateRef.get();
            if (oemNum != null
                    && oemNum.isAttachedToWindow()
                    && oemNum.getWidth() > 0
                    && oemNum.getHeight() > 0) {
                captureRect(oemNum, sCountBarScreenRect);
            }
        }
    }

    static boolean copyNumStateTouchableRect(
            int screenW, int affordanceW, boolean excludeAffordance, Rect out) {
        if (out == null) return false;
        out.setEmpty();
        if (!isNumStateCountVisible()) return false;
        refreshCountBarScreenRectIfNeeded();
        if (sCountBarScreenRect.isEmpty()) return false;
        if (computeNumStateTouchableBounds(
                sCountBarScreenRect.left,
                sCountBarScreenRect.top,
                sCountBarScreenRect.right,
                sCountBarScreenRect.bottom,
                screenW,
                affordanceW,
                excludeAffordance,
                sTmpTouchLtrb)) {
            out.set(sTmpTouchLtrb[0], sTmpTouchLtrb[1], sTmpTouchLtrb[2], sTmpTouchLtrb[3]);
            return true;
        }
        return false;
    }

    static int readNumStateDragRangePx(Context ctx) {
        if (ctx != null) {
            if (sDragRangeDimenId == -1) {
                Resources res = ctx.getResources();
                int id = res.getIdentifier(
                        "notif_num_state_area_drag_range", "dimen", "com.android.systemui");
                if (id == 0) {
                    id = res.getIdentifier(
                            "notification_num_state_drag_range", "dimen", "com.android.systemui");
                }
                if (id == 0) {
                    id = res.getIdentifier(
                            "num_state_drag_range", "dimen", "com.android.systemui");
                }
                sDragRangeDimenId = id;
            }
            if (sDragRangeDimenId > 0) {
                try {
                    int px = ctx.getResources().getDimensionPixelSize(sDragRangeDimenId);
                    if (px > 0) return px;
                } catch (Throwable ignored) {}
            }
        }
        float d = ctx != null ? ctx.getResources().getDisplayMetrics().density : 3f;
        return Math.max(20, Math.round(20f * d));
    }

    static void setNumStateBarPressed(boolean pressed) {
        BottomBarHolder bar = sBottomBarRef.get();
        if (bar == null) {
            sNumBarPressedTarget = false;
            return;
        }
        float want = pressed ? NUM_PRESS_ALPHA : 1f;
        if (sNumBarPressedTarget == pressed && Math.abs(bar.mirroredBar.getAlpha() - want) <= 0.01f) {
            return;
        }
        sNumBarPressedTarget = pressed;
        bar.mirroredBar.animate()
                .alpha(want)
                .setDuration(NUM_PRESS_DURATION_MS)
                .setInterpolator(sNumPressInterpolator)
                .start();
    }

    static void setNumStateBarDragOffset(float upDeltaPx, float swipeThreshPx, float dragRangePx) {
        BottomBarHolder bar = sBottomBarRef.get();
        if (bar == null) return;
        stopNumBarReleaseSpring();
        float offset = computeNumStateSwipeOffset(upDeltaPx, swipeThreshPx, dragRangePx);
        sNumBarSpringPos = offset;
        sNumBarSpringVel = 0f;
        bar.mirroredBar.setTranslationY(-offset);
    }

    static void releaseNumStateBarDrag(boolean unfolded, float velocityYPxPerSec) {
        BottomBarHolder bar = sBottomBarRef.get();
        if (bar == null) {
            stopNumBarReleaseSpring();
            sNumBarPressedTarget = false;
            return;
        }
        if (unfolded) {
            stopNumBarReleaseSpring();
            sNumBarPressedTarget = false;
            bar.mirroredBar.animate().cancel();
            bar.mirroredBar.setAlpha(1f);
            bar.mirroredBar.setTranslationY(0f);
            return;
        }
        setNumStateBarPressed(false);
        float pos = Math.max(0f, -bar.mirroredBar.getTranslationY());
        float initVel = clampNumStateReleaseSpeed(velocityYPxPerSec);
        if (pos < 0.25f && initVel < 1f) {
            stopNumBarReleaseSpring();
            bar.mirroredBar.setTranslationY(0f);
            return;
        }
        sNumBarSpringPos = pos;
        sNumBarSpringVel = initVel;
        sNumBarSpringLastNs = 0L;
        if (!sNumBarSpringRunning) {
            sNumBarSpringRunning = true;
            try {
                Gen.frame(sNumBarSpringCallback);
            } catch (Throwable ignored) {
                sNumBarSpringRunning = false;
                bar.mirroredBar.setTranslationY(0f);
            }
        }
    }

    private static void stopNumBarReleaseSpring() {
        if (sNumBarSpringRunning) {
            sNumBarSpringRunning = false;
            try {
                Gen.unframe(sNumBarSpringCallback);
            } catch (Throwable ignored) {}
        }
        sNumBarSpringPos = 0f;
        sNumBarSpringVel = 0f;
        sNumBarSpringLastNs = 0L;
    }

    private static void stepNumBarReleaseSpring(long frameTimeNanos) {
        if (!sNumBarSpringRunning) return;
        BottomBarHolder bar = sBottomBarRef.get();
        if (bar == null || !bar.mirroredBar.isAttachedToWindow()) {
            stopNumBarReleaseSpring();
            return;
        }
        float dt = sNumBarSpringLastNs == 0L
                ? (1.0f / 60.0f)
                : LockShadeSpring.clampFrameDt((frameTimeNanos - sNumBarSpringLastNs) * 1e-9f);
        sNumBarSpringLastNs = frameTimeNanos;

        float maxSubstep = 1.6f / Math.max(NUM_RELEASE_SPRING_OMEGA, NUM_RELEASE_SPRING_DAMPING);
        int steps = dt > maxSubstep ? Math.min(8, (int) Math.ceil(dt / maxSubstep)) : 1;
        float h = dt / steps;
        float pos = sNumBarSpringPos;
        float vel = sNumBarSpringVel;
        for (int i = 0; i < steps; i++) {
            float accel = -NUM_RELEASE_SPRING_STIFFNESS * pos - NUM_RELEASE_SPRING_DAMPING * vel;
            vel += accel * h;
            pos += vel * h;
        }
        sNumBarSpringPos = pos;
        sNumBarSpringVel = vel;

        if (Math.abs(pos) < 0.25f && Math.abs(vel) < 1.0f) {
            stopNumBarReleaseSpring();
            bar.mirroredBar.setTranslationY(0f);
            return;
        }
        bar.mirroredBar.setTranslationY(-pos);
        try {
            Gen.frame(sNumBarSpringCallback);
        } catch (Throwable ignored) {
            stopNumBarReleaseSpring();
            bar.mirroredBar.setTranslationY(0f);
        }
    }

    private static boolean isCurrentlyInNumState() {
        String s = NumState.INSTANCE.state();
        if (s != null) return "NUMBER".equals(s);
        return Boolean.TRUE.equals(NumState.INSTANCE.getInNumber());
    }

    private static void ensureOemNumFields(View oemNum) {
        Class<?> cls = oemNum.getClass();
        if (sOemNumFieldsClass == cls) return;
        sOemNumFieldsClass = cls;
        sOemNumCountField = findField(cls, "notificationCount");
        sOemNumCountVisField = findField(cls, "isNotificationCountViewVisible");
    }

    static void copyCountBarScreenRect(Rect out) {
        if (out != null) out.set(sCountBarScreenRect);
    }

    static boolean handleBottomControlTap(float rawX, float rawY) {
        if (isPointInClearAll(rawX, rawY)) {
            performClearAll();
            return true;
        }
        if (isPointInCountBar(rawX, rawY)) {
            performCountBarClick();
            return true;
        }
        return false;
    }

    static void performClearAll() {
        View rawNssl = LockShadeController.currentNssl();
        ViewGroup nssl = rawNssl instanceof ViewGroup ? (ViewGroup) rawNssl : null;
        if (nssl == null) return;
        triggerClearHaptic(nssl);
        boolean hasPersistent = hasNonClearableSilentNotifications(nssl);
        try {
            Method m = findMethod(nssl.getClass(), "clearNotifications",
                    int.class, boolean.class, boolean.class);
            if (m != null) {
                m.invoke(nssl, 0, Boolean.TRUE, Boolean.valueOf(!hasPersistent));
                return;
            }
            Method m2 = findMethod(nssl.getClass(), "clearNotifications", int.class, boolean.class);
            if (m2 != null) {
                m2.invoke(nssl, 0, Boolean.TRUE);
                return;
            }
            Xp.callMethod(nssl, "clearNotifications", 0, true);
        } catch (Throwable t) {
            Xp.w("LockShadeLayout clearNotifications failed: " + t);
        }
    }

    static boolean performCountBarClick() {
        Object vm = sNotifVmRef.get();
        if (vm == null) {
            vm = NumState.INSTANCE.model();
        }
        if (vm != null) {
            try {
                LockShadeReflection.callOrNull(vm, "markKeyguardMultiStateSwitchPending", "\u70b9\u51fb");
                Object flow = Xp.getObjectField(vm, "_onClicked");
                String unitName = String.join(".", "kotlin", "Unit");
                Class<?> unitCls = findClassOrNull(unitName, vm.getClass().getClassLoader());
                Object unit = unitCls != null ? Xp.getObjectField(unitCls, "INSTANCE") : null;
                if (flow != null && unit != null) {
                    Object emitted = Xp.callMethod(flow, "tryEmit", unit);
                    if (Boolean.TRUE.equals(emitted)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
        }
        View oem = sOemNumStateRef.get();
        if (oem != null) {
            try {
                if (oem.performClick()) return true;
            } catch (Throwable ignored) {}
        }
        View panel = LockShadeController.currentPanelView();
        if (panel != null) {
            try {
                Xp.callMethod(panel, "exitNumState", true);
                return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    static void triggerNumStateHaptic(View fallbackView) {
        Object haptic = resolveHapticFeedBack(fallbackView);
        if (haptic != null) {
            try {
                Xp.callMethod(haptic, "meshNormal");
                return;
            } catch (Throwable ignored) {}
        }
        if (fallbackView != null) {
            fallbackView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        }
    }

    private static Object resolveHapticFeedBack(View fallbackView) {
        Object haptic = sHapticRef.get();
        if (haptic == null && fallbackView != null) {
            try {
                ClassLoader cl = fallbackView.getClass().getClassLoader();
                Class<?> dep = findClassOrNull(
                        String.join(".", "com", "android", "systemui", "Dependency"), cl);
                Class<?> ih = findClassOrNull(
                        String.join(".", "com", "miui", "interfaces", "IHapticFeedBack"), cl);
                if (dep != null && ih != null) {
                    haptic = Xp.callMethod(dep, "get", ih);
                    if (haptic != null) sHapticRef = new WeakReference<>(haptic);
                }
            } catch (Throwable ignored) {}
        }
        return haptic;
    }

    private static void triggerClearHaptic(View fallbackView) {
        Object haptic = resolveHapticFeedBack(fallbackView);
        if (haptic != null) {
            try {
                Xp.callMethod(haptic, "clearAllNotifications");
                return;
            } catch (Throwable ignored) {}
        }
        if (fallbackView != null) {
            fallbackView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        }
    }

    private static int[] countNotificationsCached(ViewGroup nssl, float progress) {
        long now = android.os.SystemClock.uptimeMillis();
        if (progress < 0.99f
                && sCachedNotifCountNssl == nssl
                && sLastNotifCountMs != 0L
                && (now - sLastNotifCountMs) < 120L) {
            return new int[]{sCachedNotifTotal, sCachedNotifClearable};
        }
        int[] res = countNotifications(nssl);
        sCachedNotifCountNssl = nssl;
        sCachedNotifTotal = res[0];
        sCachedNotifClearable = res[1];
        sLastNotifCountMs = now;
        return res;
    }

    private static int[] countNotifications(ViewGroup nssl) {
        int total = 0;
        int clearable = 0;
        if (nssl == null) return new int[]{0, 0};
        for (int i = 0; i < nssl.getChildCount(); i++) {
            View child = nssl.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            String name = child.getClass().getName();
            if (!name.contains("ExpandableNotificationRow")) continue;
            total++;
            try {
                Object entry = Xp.getObjectField(child, "mEntry");
                Boolean isClearable = entry != null ? (Boolean) Xp.callMethod(entry, "isClearable") : Boolean.TRUE;
                if (Boolean.TRUE.equals(isClearable)) clearable++;
            } catch (Throwable ignored) {
                clearable++;
            }
        }
        return new int[]{total, clearable};
    }

    private static boolean hasNonClearableSilentNotifications(ViewGroup nssl) {
        if (nssl == null) return false;
        for (int i = 0; i < nssl.getChildCount(); i++) {
            View child = nssl.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (!child.getClass().getName().contains("ExpandableNotificationRow")) continue;
            try {
                Object entry = Xp.getObjectField(child, "mEntry");
                Boolean isClearable = entry != null ? (Boolean) Xp.callMethod(entry, "isClearable") : Boolean.TRUE;
                if (!Boolean.TRUE.equals(isClearable)) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static View findOemNumStateView(View root) {
        View cached = sOemNumStateRef.get();
        if (cached != null && cached.isAttachedToWindow()) return cached;
        View found = null;
        if (found == null) {
            if (sNumStateViewId == -1) {
                int resolved = 0;
                if (root != null) {
                    resolved = root.getResources().getIdentifier("num_state_view", "id", "com.android.systemui");
                }
                if (resolved == 0) {
                    View nc = LockShadeController.currentNotificationContainer();
                    if (nc != null) {
                        resolved = nc.getResources().getIdentifier("num_state_view", "id", "com.android.systemui");
                    }
                }
                sNumStateViewId = resolved;
            }
            if (sNumStateViewId != 0) {
                if (root != null) found = root.findViewById(sNumStateViewId);
                if (found == null) {
                    View nc = LockShadeController.currentNotificationContainer();
                    if (nc != null) found = nc.findViewById(sNumStateViewId);
                }
            }
        }
        if (found == null) found = findNumStateClassRecursive(root);
        if (found == null) found = DateStatus.numStateView();
        if (found == null) found = NumState.countView();
        if (found != null) {
            sOemNumStateRef = new WeakReference<>(found);
        }
        return found;
    }

    private static void applyConstraintMatchParentIfNeeded(View wrapper) {
        if (wrapper == null) return;
        ViewGroup.LayoutParams lp = wrapper.getLayoutParams();
        if (lp == null || !lp.getClass().getName().endsWith("ConstraintLayout$LayoutParams")) return;
        boolean ok = LockShadeReflection.setInt(lp, "leftToLeft", 0)
                & LockShadeReflection.setInt(lp, "rightToRight", 0)
                & LockShadeReflection.setInt(lp, "topToTop", 0)
                & LockShadeReflection.setInt(lp, "bottomToBottom", 0);
        LockShadeReflection.setInt(lp, "startToStart", 0);
        LockShadeReflection.setInt(lp, "endToEnd", 0);
        if (ok) {
            lp.width = 0;
            lp.height = 0;
            wrapper.setLayoutParams(lp);
        }
    }

    private static int countNormalNotificationsCached(ViewGroup nssl, boolean forceRefresh) {
        if (nssl == null) return 0;
        long now = android.os.SystemClock.uptimeMillis();
        if (!forceRefresh
                && sCachedNormalNotifNssl == nssl
                && sLastNormalNotifCountMs != 0L
                && (now - sLastNormalNotifCountMs) < 120L) {
            return sCachedNormalNotifCount;
        }
        int cnt = countNormalNotificationsForNumState(nssl);
        sCachedNormalNotifNssl = nssl;
        sCachedNormalNotifCount = cnt;
        sLastNormalNotifCountMs = now;
        return cnt;
    }

    /**
     * Counts visible (non-{@code GONE}) non-focus notification items using OEM
     * {@code NotificationNumRepositoryImpl#frameCallback} group-expansion semantics.
     */
    private static int countNormalNotificationsForNumState(ViewGroup nssl) {
        if (nssl == null) return 0;
        int count = 0;
        int childCount = nssl.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = nssl.getChildAt(i);
            if (child == null || child.getVisibility() == View.GONE) continue;
            if (!isExpandableNotificationRowView(child)) continue;
            if (isRowFocusNotification(child)) continue;
            count += readGroupOrSingleCount(child);
        }
        return count;
    }

    private static boolean isExpandableNotificationRowView(View view) {
        for (Class<?> c = view.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (c.getName().contains("ExpandableNotificationRow")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRowFocusNotification(View row) {
        try {
            if (sRowGetEntryMethod == null || !sRowGetEntryMethod.getDeclaringClass().isInstance(row)) {
                sRowGetEntryMethod = LockShadeReflection.findZeroArgMethod(row.getClass(), "getEntry");
            }
            Object entry = sRowGetEntryMethod != null ? sRowGetEntryMethod.invoke(row) : null;
            if (entry == null) {
                if (sRowEntryField == null || !sRowEntryField.getDeclaringClass().isInstance(row)) {
                    sRowEntryField = findField(row.getClass(), "mEntry");
                }
                entry = sRowEntryField != null ? sRowEntryField.get(row) : null;
            }
            if (entry == null) return false;

            if (sEntrySbnField == null || !sEntrySbnField.getDeclaringClass().isInstance(entry)) {
                sEntrySbnField = findField(entry.getClass(), "mSbn");
            }
            Object sbn = sEntrySbnField != null ? sEntrySbnField.get(entry) : null;
            if (sbn == null) {
                if (sEntryGetSbnMethod == null || !sEntryGetSbnMethod.getDeclaringClass().isInstance(entry)) {
                    sEntryGetSbnMethod = LockShadeReflection.findZeroArgMethod(entry.getClass(), "getSbn");
                }
                sbn = sEntryGetSbnMethod != null ? sEntryGetSbnMethod.invoke(entry) : null;
            }
            if (sbn == null) return false;

            if (sSbnIsFocusField == null || !sSbnIsFocusField.getDeclaringClass().isInstance(sbn)) {
                sSbnIsFocusField = findField(sbn.getClass(), "mIsFocusNotification");
            }
            if (sSbnIsFocusField != null) {
                return sSbnIsFocusField.getBoolean(sbn);
            }
            if (sSbnIsFocusMethod == null || !sSbnIsFocusMethod.getDeclaringClass().isInstance(sbn)) {
                sSbnIsFocusMethod = LockShadeReflection.findZeroArgMethod(sbn.getClass(), "isFocusNotification");
            }
            Object res = sSbnIsFocusMethod != null ? sSbnIsFocusMethod.invoke(sbn) : null;
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readGroupOrSingleCount(View row) {
        try {
            if (sRowIsGroupParentMethod == null
                    || !sRowIsGroupParentMethod.getDeclaringClass().isInstance(row)) {
                sRowIsGroupParentMethod = LockShadeReflection.findZeroArgMethod(row.getClass(), "isGroupParent");
            }
            Object isGroup = sRowIsGroupParentMethod != null ? sRowIsGroupParentMethod.invoke(row) : null;
            if (!Boolean.TRUE.equals(isGroup)) return 1;

            if (sRowGetChildrenContainerMethod == null
                    || !sRowGetChildrenContainerMethod.getDeclaringClass().isInstance(row)) {
                sRowGetChildrenContainerMethod =
                        LockShadeReflection.findZeroArgMethod(row.getClass(), "getChildrenContainer");
            }
            Object container = sRowGetChildrenContainerMethod != null
                    ? sRowGetChildrenContainerMethod.invoke(row)
                    : null;
            if (container == null) return 1;

            if (sChildrenGetCountMethod == null
                    || !sChildrenGetCountMethod.getDeclaringClass().isInstance(container)) {
                sChildrenGetCountMethod = LockShadeReflection.findZeroArgMethod(
                        container.getClass(), "getNotificationChildCount");
            }
            Object childCntObj = sChildrenGetCountMethod != null ? sChildrenGetCountMethod.invoke(container) : null;
            int childCnt = childCntObj instanceof Number ? ((Number) childCntObj).intValue() : 0;
            return childCnt > 0 ? childCnt : 1;
        } catch (Throwable ignored) {
            return 1;
        }
    }

    private static String formatNotificationCountText(Context ctx, int count) {
        if (count <= 0) return null;
        if (ctx != null) {
            Resources res = ctx.getResources();
            if (sNotifNumberPluralId == -1) {
                sNotifNumberPluralId = res.getIdentifier(
                        "notification_number", "plurals", "com.android.systemui");
            }
            if (sNotifNumberPluralId > 0) {
                try {
                    String s = res.getQuantityString(sNotifNumberPluralId, count, count);
                    if (!TextUtils.isEmpty(s)) return s;
                } catch (Throwable ignored) {}
            }
            Locale loc = res.getConfiguration().getLocales().get(0);
            String lang = loc != null ? loc.getLanguage() : "";
            if ("zh".equalsIgnoreCase(lang)) {
                return count + "\u4e2a\u901a\u77e5";
            }
            return count == 1 ? "1 notification" : count + " notifications";
        }
        return count + " notifications";
    }

    private static View findNumStateClassRecursive(View v) {
        if (v == null) return null;
        if (v.getClass().getName().endsWith("NotificationNumStateView")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View hit = findNumStateClassRecursive(vg.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static void hideOemNumState(View oemNum) {
        if (oemNum == null) return;
        sOemNumStateRef = new WeakReference<>(oemNum);
        if (Build.VERSION.SDK_INT >= 29 && oemNum instanceof ViewGroup) {
            // Hide children's transitionAlpha so NotificationNumStateViewBinder#scaleAndAlpha cannot
            // overwrite our hide and we never stomp the keyguard/bouncer parent fade on exit (#42).
            ViewGroup vg = (ViewGroup) oemNum;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c == null) continue;
                if (!sSavedOemNumChildTrans.containsKey(c)) {
                    sSavedOemNumChildTrans.put(c, c.getTransitionAlpha());
                }
                if (c.getTransitionAlpha() > 0f) {
                    c.setTransitionAlpha(0f);
                }
            }
            return;
        }
        if (!sHasSavedOemNumAlpha) {
            sSavedOemNumAlpha = oemNum.getAlpha();
            sHasSavedOemNumAlpha = true;
        }
        if (oemNum.getAlpha() > 0f) {
            oemNum.setAlpha(0f);
        }
    }

    private static void restoreOemNumStateAlpha() {
        if (Build.VERSION.SDK_INT >= 29 && !sSavedOemNumChildTrans.isEmpty()) {
            for (java.util.Map.Entry<View, Float> e : sSavedOemNumChildTrans.entrySet()) {
                View c = e.getKey();
                if (c != null) {
                    c.setTransitionAlpha(e.getValue());
                }
            }
            sSavedOemNumChildTrans.clear();
        }
        if (!sHasSavedOemNumAlpha) return;
        View oem = sOemNumStateRef.get();
        sHasSavedOemNumAlpha = false;
        if (oem != null) {
            oem.setAlpha(sSavedOemNumAlpha);
        }
    }

    private static View findSubView(View root, String fieldName, String idName) {
        if (root == null) return null;
        try {
            Object obj = Xp.getObjectField(root, fieldName);
            if (obj instanceof View) return (View) obj;
        } catch (Throwable ignored) {}
        int id = root.getResources().getIdentifier(idName, "id", "com.android.systemui");
        return id != 0 ? root.findViewById(id) : null;
    }

    private static TextView findSubTextView(View root, String fieldName, String idName) {
        View v = findSubView(root, fieldName, idName);
        return v instanceof TextView ? (TextView) v : null;
    }

    private static String resolveClearAllLabel(Context ctx) {
        if (sLastClearAllText != null) return sLastClearAllText;
        Resources res = ctx.getResources();
        String[] names = {"clear_all_notifications_text", "notifications_clear_all", "accessibility_clear_all"};
        for (String name : names) {
            int id = res.getIdentifier(name, "string", "com.android.systemui");
            if (id != 0) {
                try {
                    String s = res.getString(id);
                    if (!TextUtils.isEmpty(s)) {
                        sLastClearAllText = s;
                        return s;
                    }
                } catch (Throwable ignored) {}
            }
        }
        Locale loc = ctx.getResources().getConfiguration().getLocales().get(0);
        String lang = loc != null ? loc.getLanguage() : "";
        sLastClearAllText = "zh".equalsIgnoreCase(lang) ? "清除通知" : "Clear all";
        return sLastClearAllText;
    }

    private static Class<?> findClassOrNull(String name, ClassLoader cl) {
        if (cl == null) return null;
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) return x >= edge1 ? 1f : 0f;
        float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }
}
