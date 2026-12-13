package com.os4.musiccover.shade;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

import com.os4.musiccover.Gen;
import com.os4.musiccover.HyperLightCompat;
import com.os4.musiccover.Main;
import com.os4.musiccover.island.MiniPlayerRuntime;
import com.os4.musiccover.island.NumState;

import java.lang.ref.WeakReference;

import io.github.libxposed.api.XposedInterface;

/**
 * Unified Stage 3 touch pipeline for the built-in LockShade.
 *
 * <p>Coordinates with {@code LockTaps} ({@code NotificationShadeWindowView#dispatchTouchEvent}) and
 * {@code UnlockSwipeRegion} ({@code NSSL#isInScrollableRegion}):
 * <ul>
 *   <li>Active pull/settle/dismiss motions ({@code state 1, 2, 3, 5, 6}) are tracked directly.
 *   <li>When settled {@code OPEN (4)}, touches inside {@code NotificationShadeWindowView} are
 *       directly dispatched in local coordinates to the bottom bar, shortcuts, or {@code NSSL}
 *       while preserving bottom-edge / empty-space upward dismiss flings and horizontal Control
 *       Center switching.
 * </ul>
 */
public final class LockShadeTouch {
    private static final int MODE_NONE = 0;
    private static final int MODE_OBSERVING = 1;
    private static final int MODE_DISMISS = 2;
    private static final int MODE_SWITCH_CC = 3;
    private static final int MODE_PASSTHROUGH = 4;
    private static final int MODE_NUM_UNFOLD = 5;

    /** Exact OEM {@code NotificationNumStateAreaTouchHandler#SWIPE_DISTANCE_THRESHOLD}. */
    public static final float NUM_STATE_SWIPE_DISTANCE_PX = 300f;
    /** Exact OEM {@code NotificationNumStateAreaTouchHandler#SWIPE_VELOCITY_THRESHOLD}. */
    public static final float NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC = 1000f;

    private static int sMode = MODE_NONE;
    private static int sPointerId = MotionEvent.INVALID_POINTER_ID;
    private static float sDownX;
    private static float sDownY;
    private static float sDismissAnchorY;
    private static float sLastX;
    private static float sLastY;
    private static boolean sDownInDrawnRows;
    private static boolean sDownInClearAll;
    private static boolean sDownInCountBar;
    private static boolean sDownInNumUnfoldArea;
    private static boolean sDownInNumStatePullZone;
    private static boolean sNumPendingClick;
    private static boolean sNumSwiped;
    private static float sNumUnfoldAnchorY;
    private static float sNumDragRangePx;
    private static boolean sDownInBottomEdge;
    private static boolean sDownAtScrollBottom;
    private static boolean sNsslOwnsGesture;
    private static int sDownScrollY;
    private static boolean sMovedBeyondSlop;
    private static View sDirectTarget;
    private static boolean sDirectTargetIsShortcut;
    private static boolean sDirectTargetIsNssl;
    private static boolean sLastConsumedForTapCancel;
    private static boolean sDragFromOpen;
    private static int sDragOrigin = LockShadeState.ORIGIN_DISMISS;
    private static float sCatchPrevTarget = 1f;
    private static boolean sCatchMovedBeyondSlop;
    private static float sAnchorProgress = 1f;
    private static long sLastActiveEventTime = -1L;
    private static int sLastActiveEventAction = -1;
    private static final LockShadeState.VelocityEstimator sTouchVel =
            new LockShadeState.VelocityEstimator();
    private static VelocityTracker sVelocityTracker;
    private static final Rect sTmpOemNumRect = new Rect();
    private static final Rect sTmpCountBarRect = new Rect();
    private static final Rect sTmpIslandRect = new Rect();
    private static final int[] sTmpOemLtrb = new int[4];
    private static final int[] sTmpAffordance = new int[1];
    private static final int[] sTmpLoc = new int[2];
    private static float sCachedTouchSlopPx = -1f;
    private static long sCachedRowsDownTime = Long.MIN_VALUE;
    private static float sCachedRowsX = Float.NaN;
    private static float sCachedRowsY = Float.NaN;
    private static boolean sCachedRowsHit = false;
    private static java.lang.reflect.Method sRowGetInjectorMethod;
    private static java.lang.reflect.Field sInjNumStateAlphaField;
    private static java.lang.reflect.Method sRowGetActualHeightMethod;
    private static java.lang.reflect.Method sInjIsFocusMethod;
    private static WeakReference<View> sPendingLongPressRow;
    private static final Runnable LONG_PRESS_RUNNABLE = LockShadeTouch::runPendingLongPress;

    private LockShadeTouch() {}

    /** True if the last settled OPEN touch was handled by a card, shortcut, bar, or shade gesture. */
    public static boolean shouldCancelLockTap() {
        return sLastConsumedForTapCancel;
    }

    /** Cancels any active LockShade direct target (such as NSSL) when CardTouch claims a card swipe. */
    public static void cancelActiveChildForCardSwipe(MotionEvent src) {
        cancelDirectTarget(src);
        resetTracking();
        sLastConsumedForTapCancel = true;
    }

    /** True if {@code LockShadeTouch} should intercept the active non-OPEN window touch stream. */
    public static boolean shouldInterceptActiveMotion(MotionEvent ev) {
        if (ev == null) return false;
        int state = LockShadeController.state();
        if (state == LockShadeState.ARMED) {
            return LockShadeController.isPullCapturing();
        }
        if (LockShadeController.isNativeSwitchDragging()) {
            return true;
        }
        if (state == LockShadeState.IDLE) {
            return false;
        }
        if (state == LockShadeState.OPEN) {
            return sMode == MODE_DISMISS || sMode == MODE_SWITCH_CC;
        }
        // Any active transition state (PULLING / SETTLING_OPEN / SETTLING_CLOSE / DISMISSING)
        // must always be handled by LockShade so touches never leak into OEM shade views.
        return true;
    }

    /** Routes status-bar or external touches arriving while LockShade is already active. */
    public static boolean onActiveOrOpenExternalTouch(MotionEvent ev) {
        if (ev == null) return false;
        int state = LockShadeController.state();
        if (state == LockShadeState.OPEN && sMode != MODE_DISMISS && sMode != MODE_SWITCH_CC) {
            if (isDuplicateActiveEvent(ev)) return true;
            return onSettledFallbackTouch(ev, null);
        }
        return onActiveDispatchTouch(ev);
    }

    private static boolean isDuplicateActiveEvent(MotionEvent ev) {
        long t = ev.getEventTime();
        int act = ev.getActionMasked();
        if (t == sLastActiveEventTime && act == sLastActiveEventAction) {
            return true;
        }
        sLastActiveEventTime = t;
        sLastActiveEventAction = act;
        return false;
    }

    /** Handles window dispatch touches while LockShade is armed, pulling, settling, or dismissing. */
    public static boolean onActiveDispatchTouch(MotionEvent ev) {
        if (ev == null) return false;
        if (LockShadeController.isPullOrArmed() && LockShadeController.isPullCapturing()) {
            return LockShadeController.handlePullStreamEvent(ev);
        }
        if (LockShadeController.isNativeSwitchDragging()) {
            return LockShadeController.handleActiveNativeSwitchEvent(ev);
        }
        if (isDuplicateActiveEvent(ev)) {
            return true;
        }
        int action = ev.getActionMasked();
        if (sMode == MODE_DISMISS || sMode == MODE_SWITCH_CC) {
            return handleOpenDragMotion(ev, null);
        }
        int state = LockShadeController.state();
        if (action == MotionEvent.ACTION_DOWN) {
            if (state == LockShadeState.SETTLING_CLOSE || state == LockShadeState.SETTLING_OPEN
                    || state == LockShadeState.PULLING || state == LockShadeState.DISMISSING) {
                // Immediately catch the flying shade on DOWN (zero slop delay, 22% recoil cushion)
                // so a fast down-then-up gesture cannot race with enterOpen() or endSession().
                sCatchPrevTarget = LockShadeController.target();
                sCatchMovedBeyondSlop = false;
                float caught = LockShadeController.interruptSettleImmediate();
                MiniPlayerRuntime.cancelPressed();
                cancelDirectTarget(ev);
                sMode = MODE_DISMISS;
                sDragFromOpen = false;
                sDragOrigin = LockShadeState.ORIGIN_CATCH;
                sAnchorProgress = caught;
                sPointerId = ev.getPointerId(0);
                sDownX = ev.getRawX();
                sDownY = ev.getRawY();
                sDismissAnchorY = sDownY;
                sLastX = sDownX;
                sLastY = sDownY;
                sTouchVel.reset(sDownY, ev.getEventTime());
                resetVelocityTracker();
                sVelocityTracker = VelocityTracker.obtain();
                sVelocityTracker.addMovement(ev);
                return true;
            }
        }
        return LockShadeState.isActive(state) && state != LockShadeState.OPEN;
    }

    /**
     * Handles settled {@code OPEN} touches after music-cover card/player interceptors have run.
     * Directly dispatches events to bottom controls, keyguard shortcuts, or {@code NSSL} in local
     * coordinates instead of falling through to the collapsed OEM panel handler.
     */
    public static boolean onSettledFallbackTouch(MotionEvent ev, XposedInterface.Chain chain) {
        if (ev == null || !HyperLightCompat.isBuiltInActive()) {
            sLastConsumedForTapCancel = false;
            cancelDirectTarget(ev);
            resetTracking();
            return false;
        }
        if (LockShadeController.isIgnoredSwitchGesture(ev)) {
            cancelDirectTarget(ev);
            resetTracking();
            return true;
        }
        if (sMode == MODE_DISMISS || sMode == MODE_SWITCH_CC) {
            return handleOpenDragMotion(ev, chain);
        }

        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelDirectTarget(ev);
            resetVelocityTracker();
            sLastConsumedForTapCancel = false;
            sPointerId = ev.getPointerId(0);
            sDownX = ev.getRawX();
            sDownY = ev.getRawY();
            sDismissAnchorY = sDownY;
            sLastX = sDownX;
            sLastY = sDownY;
            sMovedBeyondSlop = false;
            sNsslOwnsGesture = false;

            View root = LockShadeController.currentRootView();
            View nssl = LockShadeController.currentNssl();
            int rootH = (root != null && root.getHeight() > 0) ? root.getHeight() : Math.max(1, Main.sScreenH);
            Context ctx = root != null ? root.getContext() : Main.sAppCtx;

            LockShadeController.prepareHostForOpenTouch();

            boolean downInIslandBottomStrip = MiniPlayerRuntime.isInBottomEdgeStrip(sDownX, sDownY);
            sDownInClearAll = !downInIslandBottomStrip && LockShadeLayout.isPointInClearAll(sDownX, sDownY);
            boolean inNumState = isCurrentlyInNumberState();
            boolean numCountVisible = inNumState && LockShadeLayout.isNumStateCountVisible();
            sDownInCountBar = !downInIslandBottomStrip && !sDownInClearAll && numCountVisible
                    && LockShadeLayout.isPointInCountBar(sDownX, sDownY);
            int rootW = (root != null && root.getWidth() > 0) ? root.getWidth() : Math.max(1, Main.sScreenW);
            boolean hitNumRegion = !downInIslandBottomStrip && !sDownInClearAll && numCountVisible
                    && (sDownInCountBar || isPointInNumStateUnfoldArea(sDownX, sDownY, rootW, rootH));
            boolean downInShortcuts = !downInIslandBottomStrip && !sDownInClearAll && !hitNumRegion
                    && isPointInShortcutArea(sDownX, sDownY);
            boolean downInBottomBar = sDownInClearAll || sDownInCountBar;
            sDownInDrawnRows = !downInIslandBottomStrip && !downInBottomBar && !hitNumRegion && !downInShortcuts
                    && isPointInsideDrawnRowsCached(nssl, ev.getDownTime(), sDownX, sDownY);
            sDownInNumUnfoldArea = hitNumRegion && !downInShortcuts && !sDownInDrawnRows;
            sDownInNumStatePullZone = !downInIslandBottomStrip && !downInBottomBar && !hitNumRegion
                    && !downInShortcuts && !sDownInDrawnRows
                    && inNumState
                    && isPointInNumStatePullZone(nssl, sDownX, sDownY);
            sNumPendingClick = false;
            sNumSwiped = false;
            sDownInBottomEdge = downInIslandBottomStrip
                    || (!sDownInDrawnRows && !downInBottomBar && !downInShortcuts
                    && !sDownInNumUnfoldArea && !sDownInNumStatePullZone
                    && rootH > 0 && sDownY >= (rootH - dpToPx(ctx, 56f)));
            sDownAtScrollBottom = !canNsslScrollDown(nssl);
            sDownScrollY = readNsslScrollY(nssl);
            boolean switchingNow = LockShadeController.isControlCenterSwitching();
            // Bottom bar/shortcuts, NUMBER-state unfold hot zone, and island bottom strip lock out CC switching.
            LockShadeController.onNativeSwitchDown(
                    ev,
                    !shouldAllowNativeSwitchDown(
                            downInBottomBar || sDownInNumUnfoldArea || downInIslandBottomStrip,
                            downInShortcuts, sDownInDrawnRows, switchingNow));

            sVelocityTracker = VelocityTracker.obtain();
            sVelocityTracker.addMovement(ev);
            sTouchVel.reset(sDownY, ev.getEventTime());

            if (sDownInClearAll) {
                sDirectTarget = null;
                sDirectTargetIsShortcut = false;
                sDirectTargetIsNssl = false;
                sMode = MODE_OBSERVING;
                sLastConsumedForTapCancel = true;
                return true;
            }
            if (downInShortcuts) {
                View shortcuts = LockShadeController.currentBottomShortcutsView();
                if (shortcuts != null && dispatchDirectTouch(shortcuts, ev)) {
                    sDirectTarget = shortcuts;
                    sDirectTargetIsShortcut = true;
                    sDirectTargetIsNssl = false;
                    sDownInBottomEdge = false;
                    sMode = MODE_PASSTHROUGH;
                    sLastConsumedForTapCancel = true;
                    return true;
                }
            }
            if (sDownInNumUnfoldArea && !switchingNow) {
                sNumPendingClick = true;
                sNumSwiped = false;
                sNumUnfoldAnchorY = sDownY;
                sNumDragRangePx = LockShadeLayout.readNumStateDragRangePx(ctx);
                LockShadeLayout.setNumStateBarPressed(true);
                sDirectTarget = null;
                sDirectTargetIsShortcut = false;
                sDirectTargetIsNssl = false;
                sMode = MODE_OBSERVING;
                sLastConsumedForTapCancel = true;
                return true;
            }
            if (!switchingNow
                    && (sDownInDrawnRows || sDownInCountBar || sDownInNumStatePullZone)
                    && nssl != null
                    && nssl.getVisibility() == View.VISIBLE
                    && nssl.getAlpha() > 0.01f
                    && nssl.isAttachedToWindow()
                    && nssl.getWidth() > 0
                    && nssl.getHeight() > 0) {
                if (dispatchDirectTouchToNssl(nssl, ev)) {
                    sDirectTarget = nssl;
                    sDirectTargetIsShortcut = false;
                    sDirectTargetIsNssl = true;
                    sNsslOwnsGesture = sDownInDrawnRows || sDownInCountBar;
                    sMode = MODE_OBSERVING;
                    sLastConsumedForTapCancel = true;
                    if (sDownInDrawnRows) {
                        scheduleRowLongPress(nssl, sDownX, sDownY);
                    }
                    return true;
                }
                if (sDownInCountBar) {
                    sDirectTarget = null;
                    sDirectTargetIsShortcut = false;
                    sDirectTargetIsNssl = false;
                    sMode = MODE_OBSERVING;
                    sLastConsumedForTapCancel = true;
                    return true;
                }
            } else if (sDownInCountBar) {
                sDirectTarget = null;
                sDirectTargetIsShortcut = false;
                sDirectTargetIsNssl = false;
                sMode = MODE_OBSERVING;
                sLastConsumedForTapCancel = true;
                return true;
            }
            sDirectTarget = null;
            sDirectTargetIsShortcut = false;
            sDirectTargetIsNssl = false;
            sMode = MODE_OBSERVING;
            sLastConsumedForTapCancel = false;
            return true;
        }

        if (sVelocityTracker != null) sVelocityTracker.addMovement(ev);

        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelPendingLongPress();
        }

        if (action == MotionEvent.ACTION_MOVE) {
            LockShadeController.addMotionSamples(sTouchVel, ev, sPointerId);
            float x = pointerRawX(ev, sPointerId);
            float y = pointerRawY(ev, sPointerId);
            float dx = x - sDownX;
            float dy = y - sDownY;
            float slop = touchSlopPx();
            if (sPendingLongPressRow != null && shouldCancelLongPressOnMove(dx, dy, slop)) {
                cancelPendingLongPress();
            }
            if (!sMovedBeyondSlop && (dx * dx + dy * dy) > slop * slop) {
                sMovedBeyondSlop = true;
            }
            sLastX = x;
            sLastY = y;

            if (sDirectTargetIsShortcut && sDirectTarget != null) {
                dispatchDirectTouch(sDirectTarget, ev);
                sLastConsumedForTapCancel = true;
                return true;
            }
            if (sDownInClearAll) {
                return true;
            }
            if (sDownInNumUnfoldArea) {
                if (sNumSwiped) {
                    sLastConsumedForTapCancel = true;
                    return true;
                }
                if (sMode != MODE_NUM_UNFOLD) {
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) {
                        sNumPendingClick = false;
                        if (Math.abs(dy) > Math.abs(dx) && dy < 0f) {
                            sMode = MODE_NUM_UNFOLD;
                            sNumUnfoldAnchorY = y;
                            LockShadeController.cancelNativeSwitchCandidate();
                        } else {
                            sDownInNumUnfoldArea = false;
                            LockShadeLayout.releaseNumStateBarDrag(false, 0f);
                            return true;
                        }
                    } else {
                        return true;
                    }
                }
                if (sMode == MODE_NUM_UNFOLD) {
                    float deltaY = y - sNumUnfoldAnchorY;
                    float upPx = Math.max(0f, -deltaY);
                    LockShadeLayout.setNumStateBarDragOffset(
                            upPx, NUM_STATE_SWIPE_DISTANCE_PX, sNumDragRangePx);
                    if (shouldCommitNumStateUnfold(
                            deltaY, 0f, NUM_STATE_SWIPE_DISTANCE_PX, NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC)) {
                        sNumSwiped = true;
                        LockShadeLayout.releaseNumStateBarDrag(true, 0f);
                        triggerNumStateUnfold("lockshade-num-swipe-dist");
                    }
                    sLastConsumedForTapCancel = true;
                    return true;
                }
                return true;
            }
            if (sDirectTargetIsNssl && sDirectTarget != null) {
                if (sNsslOwnsGesture && (sDownInDrawnRows || sDownInCountBar)) {
                    dispatchDirectTouch(sDirectTarget, ev);
                    sLastConsumedForTapCancel = true;
                    return true;
                }
                if (sDownInCountBar) {
                    // Preserve native upward drag unfold ("x 条通知": NUMBER -> STACK -> LIST).
                    dispatchDirectTouch(sDirectTarget, ev);
                    sNsslOwnsGesture = true;
                    LockShadeController.cancelNativeSwitchCandidate();
                    sLastConsumedForTapCancel = true;
                    return true;
                }
                if (!sDownInDrawnRows
                        && !isNsslClaimingGesture(sDirectTarget, sDownScrollY)
                        && LockShadeController.hasNativeSwitchController()
                        && LockShadeController.tryForwardNativeSwitchEvent(ev, chain)) {
                    MiniPlayerRuntime.cancelPressed();
                    cancelDirectTarget(ev);
                    resetTracking();
                    sLastConsumedForTapCancel = true;
                    return true;
                }
                dispatchDirectTouch(sDirectTarget, ev);
                if (isNsslClaimingGesture(sDirectTarget, sDownScrollY)) {
                    sNsslOwnsGesture = true;
                    LockShadeController.cancelNativeSwitchCandidate();
                    sLastConsumedForTapCancel = true;
                    return true;
                }
                if (sNsslOwnsGesture || !shouldHijackNsslForDismiss(sNsslOwnsGesture)) {
                    sLastConsumedForTapCancel = true;
                    return true;
                }
                View nssl = LockShadeController.currentNssl();
                if (!sDownInDrawnRows
                        && !sDownInNumStatePullZone
                        && shouldStartVerticalDismiss(dx, dy, slop, false, !canNsslScrollDown(nssl))) {
                    MiniPlayerRuntime.cancelPressed();
                    cancelDirectTarget(ev);
                    startInteractiveDismissFromOpen(ev, y);
                    return handleOpenDragMotion(ev, null);
                }
                return true;
            }
            if (sDownInCountBar) {
                return true;
            }

            if (LockShadeController.hasNativeSwitchController()
                    && LockShadeController.tryForwardNativeSwitchEvent(ev, chain)) {
                MiniPlayerRuntime.cancelPressed();
                cancelDirectTarget(ev);
                resetTracking();
                sLastConsumedForTapCancel = true;
                return true;
            }

            View root = LockShadeController.currentRootView();
            boolean isLandscape = HyperLightCompat.isLandscape();
            boolean isRtl = root != null && root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

            if (!LockShadeController.hasNativeSwitchController()
                    && !sDownInDrawnRows
                    && shouldStartHorizontalSwitch(dx, dy, slop, isRtl, isLandscape)
                    && LockShadeController.canSwitchToControlCenter()) {
                sMode = MODE_SWITCH_CC;
                sLastConsumedForTapCancel = true;
                MiniPlayerRuntime.cancelPressed();
                cancelDirectTarget(ev);
                LockShadeController.beginControlCenterSwitch();
                return handleOpenDragMotion(ev, null);
            }

            if (sDownInBottomEdge && dy <= -Math.max(1f, slop)) {
                MiniPlayerRuntime.cancelPressed();
                startInteractiveDismissFromOpen(ev, y);
                return handleOpenDragMotion(ev, null);
            }
            if (shouldStartVerticalDismiss(dx, dy, slop, false, true)) {
                MiniPlayerRuntime.cancelPressed();
                startInteractiveDismissFromOpen(ev, y);
                return handleOpenDragMotion(ev, null);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelPendingLongPress();
            boolean wasInClearAll = sDownInClearAll;
            boolean wasInCountBar = sDownInCountBar;
            boolean wasInBottomBar = wasInClearAll || wasInCountBar;
            boolean wasNumUnfoldArea = sDownInNumUnfoldArea;
            boolean wasNumPendingClick = sNumPendingClick;
            boolean wasNumSwiped = sNumSwiped;
            int numMode = sMode;
            float numAnchorY = sNumUnfoldAnchorY;
            boolean tappedClearAll = action == MotionEvent.ACTION_UP
                    && wasInClearAll
                    && !sMovedBeyondSlop;
            boolean tappedCountBar = action == MotionEvent.ACTION_UP
                    && wasInCountBar
                    && !wasNumUnfoldArea
                    && !sMovedBeyondSlop;
            boolean wasShortcut = sDirectTargetIsShortcut;
            boolean wasNsslOwned = sNsslOwnsGesture || sDownInDrawnRows || sDownInNumStatePullZone
                    || wasInCountBar || wasNumUnfoldArea;
            boolean wasDirectScrolling = sDirectTargetIsNssl && sDirectTarget != null
                    && isNsslActivelyScrolling(sDirectTarget, sDownScrollY);
            float vy = 0f;
            if (action == MotionEvent.ACTION_UP
                    && ((!wasInBottomBar && !wasShortcut && !wasNsslOwned && !wasDirectScrolling)
                        || numMode == MODE_NUM_UNFOLD)
                    && sVelocityTracker != null) {
                sVelocityTracker.computeCurrentVelocity(1000, 12000f);
                vy = sVelocityTracker.getYVelocity(sPointerId);
            }
            View direct = sDirectTarget;
            sDirectTarget = null;
            sDirectTargetIsShortcut = false;
            sDirectTargetIsNssl = false;
            if (direct != null) {
                dispatchDirectTouch(direct, ev);
            }
            resetTracking();
            if (tappedClearAll) {
                sLastConsumedForTapCancel = true;
                LockShadeLayout.performClearAll();
                return true;
            }
            if (tappedCountBar) {
                sLastConsumedForTapCancel = true;
                if (direct == null || !Boolean.FALSE.equals(NumState.INSTANCE.getInNumber())) {
                    LockShadeLayout.performCountBarClick();
                    if (isCurrentlyInNumberState()) {
                        triggerNumStateUnfold("lockshade-count-tap");
                    }
                }
                return true;
            }
            if (wasNumUnfoldArea) {
                sLastConsumedForTapCancel = true;
                if (wasNumSwiped) {
                    LockShadeLayout.releaseNumStateBarDrag(true, 0f);
                    return true;
                }
                if (action == MotionEvent.ACTION_CANCEL) {
                    LockShadeLayout.releaseNumStateBarDrag(false, 0f);
                    return true;
                }
                if (wasNumPendingClick) {
                    LockShadeLayout.releaseNumStateBarDrag(true, 0f);
                    triggerNumStateUnfold("lockshade-num-tap");
                    return true;
                }
                if (numMode == MODE_NUM_UNFOLD) {
                    float deltaY = sLastY - numAnchorY;
                    if (shouldCommitNumStateUnfold(
                            deltaY, vy, NUM_STATE_SWIPE_DISTANCE_PX, NUM_STATE_SWIPE_VELOCITY_PX_PER_SEC)) {
                        LockShadeLayout.releaseNumStateBarDrag(true, vy);
                        triggerNumStateUnfold("lockshade-num-swipe-vel");
                    } else {
                        LockShadeLayout.releaseNumStateBarDrag(false, vy);
                    }
                    return true;
                }
                LockShadeLayout.releaseNumStateBarDrag(false, 0f);
                return true;
            }
            if (wasInBottomBar || wasShortcut) {
                sLastConsumedForTapCancel = true;
                return true;
            }
            if (action == MotionEvent.ACTION_UP && !wasNsslOwned && !wasDirectScrolling) {
                float travel = LockShadeController.pullTravelPx();
                float velNorm = sTouchVel.computeNormalizedVelocity(SystemClock.uptimeMillis(), travel);
                if (velNorm == 0f && travel > 1f) {
                    velNorm = vy / travel;
                }
                if (velNorm <= -LockShadeState.FLING_VELOCITY_THRESHOLD) {
                    sLastConsumedForTapCancel = true;
                    LockShadeController.settleTo(0f, velNorm);
                }
            }
            return true;
        }

        if (sDirectTarget != null) {
            dispatchDirectTouch(sDirectTarget, ev);
        }
        return true;
    }

    /** Answers {@code NSSL/Injector#isInScrollableRegion(MotionEvent)} during built-in LockShade. */
    public static Boolean isInScrollableRegion(View stack, MotionEvent ev) {
        if (!HyperLightCompat.isBuiltInActive()) return null;
        if (sDownInClearAll) return Boolean.FALSE;
        if (sDownInCountBar) return Boolean.TRUE;
        if (ev == null) {
            return Boolean.valueOf(sDownInDrawnRows || sDownInNumStatePullZone || sNsslOwnsGesture);
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            return Boolean.valueOf(sDownInDrawnRows
                    || sDownInNumStatePullZone
                    || LockShadeLayout.isPointInCountBar(ev.getRawX(), ev.getRawY())
                    || isPointInsideDrawnRowsCached(stack, ev.getDownTime(), ev.getRawX(), ev.getRawY())
                    || isPointInNumStatePullZone(stack, ev.getRawX(), ev.getRawY()));
        }
        return Boolean.valueOf(sDownInDrawnRows || sDownInNumStatePullZone || sNsslOwnsGesture);
    }

    public static float computeDismissProgress(float currentY, float anchorY, float travelPx) {
        if (travelPx <= 1f) return 1f;
        return LockShadeState.clamp01(1f + ((currentY - anchorY) / travelPx));
    }

    public static boolean shouldHijackNsslForDismiss(boolean nsslOwnsGesture) {
        return !nsslOwnsGesture;
    }

    private static void startInteractiveDismissFromOpen(MotionEvent ev, float currentY) {
        sMode = MODE_DISMISS;
        sDragFromOpen = true;
        sDragOrigin = LockShadeState.ORIGIN_DISMISS;
        sAnchorProgress = 1f;
        // Anchor at sDownY so the offset spring smoothly catches up from 1.0 across touchSlop.
        sDismissAnchorY = sDownY;
        sLastConsumedForTapCancel = true;
        float travel = LockShadeController.pullTravelPx();
        float rawP = LockShadeState.computeAnchoredProgress(1f, currentY, sDismissAnchorY, travel);
        LockShadeController.beginInteractiveDismissWithOffset(rawP);
    }

    private static boolean handleOpenDragMotion(MotionEvent ev, XposedInterface.Chain chain) {
        if (sVelocityTracker != null) sVelocityTracker.addMovement(ev);
        int action = ev.getActionMasked();
        View root = LockShadeController.currentRootView();
        int width = root != null && root.getWidth() > 0 ? root.getWidth() : Math.max(1, Main.sScreenW);
        boolean isRtl = root != null && root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

        switch (action) {
            case MotionEvent.ACTION_MOVE: {
                float x = pointerRawX(ev, sPointerId);
                float y = pointerRawY(ev, sPointerId);
                LockShadeController.addMotionSamples(sTouchVel, ev, sPointerId);
                if (!sCatchMovedBeyondSlop && Math.abs(y - sDownY) >= touchSlopPx()) {
                    sCatchMovedBeyondSlop = true;
                }
                sLastX = x;
                sLastY = y;
                if (sMode == MODE_SWITCH_CC) {
                    float rawDx = x - sDownX;
                    float tx = isRtl ? Math.max(0f, rawDx) : Math.min(0f, rawDx);
                    float alpha = LockShadeState.clamp01(1f - Math.abs(tx) / (width * 0.85f));
                    LockShadeController.updateControlCenterSwitchDrag(tx, alpha);
                } else {
                    float travel = LockShadeController.pullTravelPx();
                    float rawTarget = sAnchorProgress + ((y - sDismissAnchorY) / travel);
                    LockShadeController.updateDragTarget(rawTarget);
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = ev.getActionIndex();
                if (ev.getPointerId(idx) == sPointerId && ev.getPointerCount() > 1) {
                    int next = idx == 0 ? 1 : 0;
                    float oldX = sLastX;
                    float oldY = sLastY;
                    sPointerId = ev.getPointerId(next);
                    float nx = ev.getRawX(next);
                    float ny = ev.getRawY(next);
                    sDownX += (nx - oldX);
                    sDownY += (ny - oldY);
                    sDismissAnchorY += (ny - oldY);
                    sLastX = nx;
                    sLastY = ny;
                    sTouchVel.reset(ny, ev.getEventTime());
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float vx = 0f;
                float vy = 0f;
                if (action == MotionEvent.ACTION_UP && sVelocityTracker != null) {
                    sVelocityTracker.computeCurrentVelocity(1000, 12000f);
                    vx = sVelocityTracker.getXVelocity(sPointerId);
                    vy = sVelocityTracker.getYVelocity(sPointerId);
                }
                int mode = sMode;
                int origin = sDragOrigin;
                float prevTarget = sCatchPrevTarget;
                boolean movedBeyondSlop = sCatchMovedBeyondSlop;
                float dx = sLastX - sDownX;
                float travel = LockShadeController.pullTravelPx();
                float velNorm = sTouchVel.computeNormalizedVelocity(SystemClock.uptimeMillis(), travel);
                if (velNorm == 0f && action == MotionEvent.ACTION_UP && travel > 1f) {
                    velNorm = vy / travel;
                }
                resetTracking();

                if (mode == MODE_SWITCH_CC) {
                    float absTx = isRtl ? Math.max(0f, dx) : Math.max(0f, -dx);
                    boolean commit = action == MotionEvent.ACTION_UP
                            && shouldCompleteCcSwitch(absTx, width, vx, isRtl);
                    if (commit) {
                        LockShadeController.completeControlCenterSwitch();
                    } else {
                        LockShadeController.cancelControlCenterSwitch();
                    }
                } else {
                    boolean committed = action == MotionEvent.ACTION_UP;
                    if (origin == LockShadeState.ORIGIN_CATCH && !movedBeyondSlop) {
                        float rev = committed
                                ? LockShadeState.evaluateSettlingUpReverse(prevTarget, velNorm)
                                : Float.NaN;
                        float target = Float.isNaN(rev) ? prevTarget : rev;
                        LockShadeController.settleTo(target, committed ? velNorm : 0f);
                    } else {
                        float target = LockShadeState.decideReleaseTargetProjected(
                                LockShadeController.progress(), velNorm, origin, committed);
                        LockShadeController.settleTo(target, committed ? velNorm : 0f);
                    }
                }
                cancelDirectTarget(ev);
                return true;
            }
            default:
                return true;
        }
    }

    // ------------------------------------------------------------------ Pure decision rules

    /** Portrait horizontal gesture away from notifications towards Control Center side. */
    public static boolean shouldStartHorizontalSwitch(
            float dx, float dy, float touchSlop, boolean isRtl, boolean isLandscape) {
        if (isLandscape) return false;
        if (Math.abs(dx) <= touchSlop) return false;
        if (Math.abs(dx) <= Math.abs(dy) * 1.15f) return false;
        return isRtl ? dx > 0f : dx < 0f;
    }

    /**
     * Returns true when horizontal NC &lt;-&gt; CC switching is permitted from the initial touch down.
     * Bottom controls and keyguard shortcuts always opt out; drawn notification rows yield to card
     * swipes/scrolls unless an NC &lt;-&gt; CC transition is already in progress.
     */
    public static boolean shouldAllowNativeSwitchDown(
            boolean downInBottomBar,
            boolean downInShortcuts,
            boolean downInDrawnRows,
            boolean alreadySwitching) {
        return !downInBottomBar && !downInShortcuts && (!downInDrawnRows || alreadySwitching);
    }

    /** Upward swipe on empty space (outside drawn rows) drags the entire LockShade up to dismiss. */
    public static boolean shouldStartVerticalDismiss(
            float dx, float dy, float touchSlop, boolean insideDrawnRows, boolean atScrollBottom) {
        if (insideDrawnRows) return false;
        float threshold = Math.max(12f, touchSlop);
        if (dy > -threshold) return false;
        return Math.abs(dy) > Math.abs(dx) * 1.1f;
    }

    /** Commits switch to Control Center when dragged beyond 24% width or flung cleanly. */
    public static boolean shouldCompleteCcSwitch(
            float absDragPx, int screenWidthPx, float velocityXPxPerSec, boolean isRtl) {
        if (screenWidthPx > 0 && absDragPx >= screenWidthPx * 0.24f) return true;
        return isRtl ? velocityXPxPerSec > 650f : velocityXPxPerSec < -650f;
    }

    public static boolean isPointInsideRect(
            float rawX, float rawY, int left, int top, int right, int bottom, float padPx) {
        return rawX >= (left - padPx)
                && rawX <= (right + padPx)
                && rawY >= (top - padPx)
                && rawY <= (bottom + padPx);
    }

    /** Rejects full-screen KeyguardBottomAreaView wrappers so only actual bottom controls capture touches. */
    public static boolean isBoundedShortcutHit(
            float rawX,
            float rawY,
            int left,
            int top,
            int right,
            int bottom,
            float padPx,
            int containerHeightPx) {
        int height = bottom - top;
        if (right <= left || height <= 0) return false;
        if (containerHeightPx > 0 && height > containerHeightPx * 0.45f) return false;
        return isPointInsideRect(rawX, rawY, left, top, right, bottom, padPx);
    }

    /** Continuous notification stack band check matching real-lockscreen {@code UnlockSwipeRegion} (12dp top margin + no inter-row dead gaps). */
    public static boolean isPointInStackBand(
            float rawX,
            float rawY,
            float bandLeft,
            float bandTop,
            float bandRight,
            float bandBottom,
            float marginPx) {
        if (bandRight <= bandLeft || bandBottom <= bandTop) return false;
        return rawX >= bandLeft
                && rawX <= bandRight
                && rawY >= (bandTop - marginPx)
                && rawY <= (bandBottom + marginPx);
    }

    /**
     * Pure hit-test for the folded ({@code NUMBER}) notification unfold area matching OEM
     * {@code NotificationNumStateAreaTouchHandler}: excludes side shortcuts and honors the exact
     * {@code touchableRegion} expanded around the visible {@code "x条通知"} text.
     */
    public static boolean isInNumStateUnfoldBand(
            float rawX,
            float rawY,
            int screenW,
            int screenH,
            int affordanceW,
            int regionLeft,
            int regionTop,
            int regionRight,
            int regionBottom) {
        if (screenW <= 0 || screenH <= 0) return false;
        if (regionRight <= regionLeft || regionBottom <= regionTop) return false;
        int safeAff = Math.max(0, affordanceW);
        if (rawX < safeAff || rawX > (screenW - safeAff)) return false;
        return rawX >= regionLeft && rawX <= regionRight && rawY >= regionTop && rawY <= regionBottom;
    }

    /** Pure commit rule matching OEM {@code NotificationNumStateAreaTouchHandler} distance & fling thresholds. */
    public static boolean shouldCommitNumStateUnfold(
            float dyPx, float vyPxPerSec, float distanceThreshPx, float velocityThreshPx) {
        return dyPx <= -Math.max(1f, distanceThreshPx) || vyPxPerSec <= -Math.max(1f, velocityThreshPx);
    }

    /**
     * Pure above-island pull-up unfold hit-test for {@code NUMBER} state when super-islands occupy
     * the bottom count area: bounded horizontally to the notification stack column and capped from
     * invading the top clock/dismiss region.
     */
    public static boolean isPointInAboveIslandPullZone(
            float rawX,
            float rawY,
            int colLeft,
            int colRight,
            int islandTop,
            float bandHeightPx,
            int screenH) {
        if (colRight <= colLeft || islandTop <= 0 || bandHeightPx <= 0f) return false;
        float topCap = screenH > 0 ? screenH * 0.30f : 0f;
        float zoneTop = Math.max(topCap, islandTop - bandHeightPx);
        if (rawY < zoneTop || rawY >= islandTop) return false;
        return rawX >= colLeft && rawX <= colRight;
    }

    /**
     * Prefers OEM {@code NotificationNumStateViewModel.touchableRegion} when non-empty in portrait
     * mode so low-FOD lifts and system shifts are honored; falls back to mirrored count bar bounds.
     */
    public static boolean resolvePortraitNumUnfoldRect(
            boolean hasOemRect,
            int oemL,
            int oemT,
            int oemR,
            int oemB,
            int mirrorL,
            int mirrorT,
            int mirrorR,
            int mirrorB,
            int[] outLtrb) {
        if (outLtrb == null || outLtrb.length < 4) return false;
        if (hasOemRect && oemR > oemL && oemB > oemT) {
            outLtrb[0] = oemL;
            outLtrb[1] = oemT;
            outLtrb[2] = oemR;
            outLtrb[3] = oemB;
            return true;
        }
        if (mirrorR > mirrorL && mirrorB > mirrorT) {
            outLtrb[0] = mirrorL;
            outLtrb[1] = mirrorT;
            outLtrb[2] = mirrorR;
            outLtrb[3] = mirrorB;
            return true;
        }
        return false;
    }

    private static boolean isCurrentlyInNumberState() {
        return NumState.isInNumberState();
    }

    private static boolean isPointInNumStateUnfoldArea(
            float rawX, float rawY, int screenW, int screenH) {
        sTmpOemNumRect.setEmpty();
        sTmpAffordance[0] = 0;
        boolean hasOemRect = LockShadeController.readNumStateSwipeRegion(sTmpOemNumRect, sTmpAffordance);
        boolean landscape = LockShadeLayout.isLandscapeDualColumn();
        int affW = landscape ? 0 : sTmpAffordance[0];
        boolean hasMirror = LockShadeLayout.copyNumStateTouchableRect(
                screenW, affW, !landscape, sTmpCountBarRect);
        if (!landscape) {
            if (!resolvePortraitNumUnfoldRect(
                    hasOemRect,
                    sTmpOemNumRect.left, sTmpOemNumRect.top, sTmpOemNumRect.right, sTmpOemNumRect.bottom,
                    sTmpCountBarRect.left, sTmpCountBarRect.top, sTmpCountBarRect.right, sTmpCountBarRect.bottom,
                    sTmpOemLtrb)) {
                return false;
            }
            return isInNumStateUnfoldBand(
                    rawX, rawY,
                    screenW, screenH,
                    affW,
                    sTmpOemLtrb[0], sTmpOemLtrb[1], sTmpOemLtrb[2], sTmpOemLtrb[3]);
        }
        if (!hasMirror) return false;
        return isInNumStateUnfoldBand(
                rawX, rawY,
                screenW, screenH,
                affW,
                sTmpCountBarRect.left,
                sTmpCountBarRect.top,
                sTmpCountBarRect.right,
                sTmpCountBarRect.bottom);
    }

    /**
     * Unified {@code NUMBER}-state pull-up zone above any visible super-island (shared between
     * built-in LockShade and real lockscreen): mirrors OEM {@code NumStateTouchHelper} for suppressed
     * {@code INVISIBLE MiuiMediaHeaderView} / focus rows, and opens an equivalent above-island band
     * when focus-only super-islands cover the bottom count text.
     */
    public static boolean isPointInNumStatePullZone(View stack, float rawX, float rawY) {
        if (!(stack instanceof android.view.ViewGroup) || !stack.isAttachedToWindow()) return false;
        if (!NumState.isInNumberState()) return false;
        if (!hasFoldedNormalRows(stack)) return false;
        if (!MiniPlayerRuntime.visibleIslandRectOnScreen(sTmpIslandRect)) return false;

        android.view.ViewGroup vg = (android.view.ViewGroup) stack;
        int[] loc = sTmpLoc;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() == View.GONE || child.getWidth() <= 0) continue;
            if (!isSuppressedNumStateHeaderChild(child)) continue;
            int ah = readRowActualHeightCached(child);
            if (ah == 0) continue;
            int h = ah > 0 ? ah : child.getHeight();
            if (h <= 0) continue;
            child.getLocationOnScreen(loc);
            int left = loc[0];
            int top = loc[1];
            int right = left + child.getWidth();
            int bottom = top + h;
            if (rawX >= left && rawX <= right && rawY >= top && rawY < bottom
                    && rawY < sTmpIslandRect.top) {
                return true;
            }
        }

        int colLeft;
        int colRight;
        LockShadeLandscape.Metrics lm = LockShadeLandscape.isActive() ? LockShadeLandscape.currentMetrics() : null;
        if (lm != null && lm.notifWidth() > 0) {
            colLeft = lm.notifLeft;
            colRight = lm.notifRight;
        } else {
            stack.getLocationOnScreen(loc);
            colLeft = loc[0];
            colRight = loc[0] + stack.getWidth();
        }
        int screenH = Main.sScreenH > 0 ? Main.sScreenH
                : (stack.getRootView() != null ? stack.getRootView().getHeight() : 0);
        float bandPx = dpToPx(stack.getContext(), 170f);
        return isPointInAboveIslandPullZone(rawX, rawY, colLeft, colRight, sTmpIslandRect.top, bandPx, screenH);
    }

    private static boolean hasFoldedNormalRows(View stack) {
        if (!(stack instanceof android.view.ViewGroup)) return false;
        android.view.ViewGroup vg = (android.view.ViewGroup) stack;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() == View.GONE) continue;
            if (child.getClass().getName().contains("ExpandableNotificationRow")
                    && !isFocusRowInjectorCached(child)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSuppressedNumStateHeaderChild(View child) {
        for (Class<?> c = child.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (c.getName().contains("MiuiMediaHeaderView")) return true;
        }
        return isFocusRowInjectorCached(child);
    }

    private static boolean isFocusRowInjectorCached(View child) {
        Object inj = readRowInjectorCached(child);
        if (inj == null) return false;
        try {
            if (sInjIsFocusMethod == null || !sInjIsFocusMethod.getDeclaringClass().isInstance(inj)) {
                sInjIsFocusMethod = LockShadeReflection.findZeroArgMethod(inj.getClass(), "isFocusNotification");
            }
            if (sInjIsFocusMethod != null && sInjIsFocusMethod.getDeclaringClass().isInstance(inj)) {
                return Boolean.TRUE.equals(sInjIsFocusMethod.invoke(inj));
            }
        } catch (Throwable ignored) {
        }
        return Boolean.TRUE.equals(LockShadeReflection.callOrNull(inj, "isFocusNotification"));
    }

    private static void triggerNumStateUnfold(String why) {
        // Prefer OEM NotificationContainerViewModel._onClicked so both updateStackNotifTopWithAnimation
        // (notifScrollYEaseStyle = spring(1.0, 0.5), STATE_CHANGED) and vibrateOnStateChange (meshNormal)
        // execute identically to the real lockscreen.
        if (LockShadeLayout.performCountBarClick()
                && (NumState.INSTANCE.isScrollAnimating() || !isCurrentlyInNumberState())) {
            return;
        }
        Integer cur = NumState.INSTANCE.scrollY();
        Integer num = NumState.INSTANCE.scrollTo("NUMBER");
        Integer list = NumState.INSTANCE.scrollTo("LIST");
        Integer stack = NumState.INSTANCE.scrollTo("STACK");
        int base = cur != null ? cur : (num != null ? num : 0);
        String dest;
        if (list != null && list > base) {
            dest = "LIST";
        } else if (stack != null && stack > base) {
            dest = "STACK";
        } else {
            dest = "LIST";
        }
        String res = NumState.INSTANCE.goTo(dest, true, true, why);
        if (res != null && !res.startsWith("no ") && !res.startsWith("failed")) {
            LockShadeLayout.triggerNumStateHaptic(LockShadeController.currentNssl());
        }
    }

    // ------------------------------------------------------------------ View hit-testing helpers

    private static boolean isPointInsideDrawnRowsCached(
            View stack, long downTime, float rawX, float rawY) {
        if (sCachedRowsDownTime == downTime
                && sCachedRowsX == rawX
                && sCachedRowsY == rawY) {
            return sCachedRowsHit;
        }
        boolean hit = isPointInsideDrawnRows(stack, rawX, rawY);
        sCachedRowsDownTime = downTime;
        sCachedRowsX = rawX;
        sCachedRowsY = rawY;
        sCachedRowsHit = hit;
        return hit;
    }

    public static boolean isPointInsideDrawnRows(View stack, float rawX, float rawY) {
        if (!(stack instanceof android.view.ViewGroup) || !stack.isAttachedToWindow()) return false;
        android.view.ViewGroup vg = (android.view.ViewGroup) stack;
        int[] loc = sTmpLoc;
        float marginPx = dpToPx(stack.getContext(), 12f);
        float minLeft = Float.MAX_VALUE;
        float minTop = Float.MAX_VALUE;
        float maxRight = -Float.MAX_VALUE;
        float maxBottom = -Float.MAX_VALUE;
        boolean found = false;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0.01f) {
                continue;
            }
            if (Build.VERSION.SDK_INT >= 29 && child.getTransitionAlpha() <= 0.01f) {
                continue;
            }
            if (child.getWidth() <= 0 || child.getHeight() <= 0) continue;
            if (!isNotificationOrMediaChild(child)) continue;
            Object inj = readRowInjectorCached(child);
            if (inj != null) {
                Float numStateAlpha = readInjNumStateAlphaCached(inj);
                if (numStateAlpha != null && numStateAlpha <= 0.01f) continue;
            }
            int drawnH = child.getHeight();
            int ah = readRowActualHeightCached(child);
            if (ah == 0) continue;
            if (ah > 0) {
                drawnH = Math.min(drawnH, ah);
            }
            child.getLocationOnScreen(loc);
            Rect bounds = child.getClipBounds();
            boolean hasValidClip = bounds != null && bounds.right > bounds.left;
            int topOff = hasValidClip ? Math.max(0, bounds.top) : 0;
            int botOff = hasValidClip ? Math.min(drawnH, bounds.bottom) : drawnH;
            if (botOff <= topOff) continue;
            float left = loc[0];
            float top = loc[1] + topOff;
            float right = loc[0] + child.getWidth();
            float bottom = loc[1] + botOff;
            if (left < minLeft) minLeft = left;
            if (top < minTop) minTop = top;
            if (right > maxRight) maxRight = right;
            if (bottom > maxBottom) maxBottom = bottom;
            found = true;
        }
        if (!found) return false;
        float contentTop = MiniPlayerRuntime.stackContentTop();
        if (!Float.isNaN(contentTop) && contentTop != Float.MAX_VALUE && !Float.isInfinite(contentTop)) {
            minTop = Math.min(minTop, contentTop);
        }
        return isPointInStackBand(rawX, rawY, minLeft, minTop, maxRight, maxBottom, marginPx);
    }

    private static Object readRowInjectorCached(View child) {
        try {
            if (sRowGetInjectorMethod == null || !sRowGetInjectorMethod.getDeclaringClass().isInstance(child)) {
                sRowGetInjectorMethod = LockShadeReflection.findZeroArgMethod(child.getClass(), "getInjector");
            }
            if (sRowGetInjectorMethod != null && sRowGetInjectorMethod.getDeclaringClass().isInstance(child)) {
                return sRowGetInjectorMethod.invoke(child);
            }
        } catch (Throwable ignored) {
        }
        return LockShadeReflection.callOrNull(child, "getInjector");
    }

    private static Float readInjNumStateAlphaCached(Object inj) {
        try {
            if (sInjNumStateAlphaField == null || !sInjNumStateAlphaField.getDeclaringClass().isInstance(inj)) {
                sInjNumStateAlphaField = LockShadeReflection.findField(inj.getClass(), "numStateAlpha");
            }
            if (sInjNumStateAlphaField != null && sInjNumStateAlphaField.getDeclaringClass().isInstance(inj)) {
                return sInjNumStateAlphaField.getFloat(inj);
            }
        } catch (Throwable ignored) {
        }
        return LockShadeReflection.getFloat(inj, "numStateAlpha");
    }

    private static int readRowActualHeightCached(View child) {
        try {
            if (sRowGetActualHeightMethod == null || !sRowGetActualHeightMethod.getDeclaringClass().isInstance(child)) {
                sRowGetActualHeightMethod = LockShadeReflection.findZeroArgMethod(child.getClass(), "getActualHeight");
            }
            if (sRowGetActualHeightMethod != null && sRowGetActualHeightMethod.getDeclaringClass().isInstance(child)) {
                Object val = sRowGetActualHeightMethod.invoke(child);
                if (val instanceof Number) return ((Number) val).intValue();
            }
        } catch (Throwable ignored) {
        }
        Object fallback = LockShadeReflection.callOrNull(child, "getActualHeight");
        return fallback instanceof Number ? ((Number) fallback).intValue() : -1;
    }

    private static int readNsslScrollY(View stack) {
        if (stack == null) return 0;
        Object ownObj = LockShadeReflection.callOrNull(stack, "getOwnScrollY");
        if (ownObj instanceof Number) return ((Number) ownObj).intValue();
        return stack.getScrollY();
    }

    private static boolean canNsslScrollUp(View stack) {
        if (stack == null) return false;
        if (readNsslScrollY(stack) > 0) return true;
        try {
            return stack.canScrollVertically(-1);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isNsslActivelyScrolling(View stack, int downScrollY) {
        if (stack == null) return false;
        if (readNsslScrollY(stack) != downScrollY) return true;
        return LockShadeReflection.getBoolOr(stack, "mIsBeingDragged", false)
                && (canNsslScrollDown(stack) || canNsslScrollUp(stack));
    }

    private static boolean isPointInsideView(View v, float rawX, float rawY) {
        if (v == null || !v.isAttachedToWindow()) return false;
        int w = v.getWidth();
        int h = v.getHeight();
        if (w <= 0 || h <= 0) return false;
        int[] loc = sTmpLoc;
        v.getLocationOnScreen(loc);
        return isPointInsideRect(rawX, rawY, loc[0], loc[1], loc[0] + w, loc[1] + h, 0f);
    }

    private static boolean canNsslScrollDown(View stack) {
        if (stack == null) return false;
        Object ownObj = LockShadeReflection.callOrNull(stack, "getOwnScrollY");
        Object rangeObj = LockShadeReflection.callOrNull(stack, "getScrollRange");
        if (ownObj instanceof Number && rangeObj instanceof Number) {
            return ((Number) ownObj).intValue() < ((Number) rangeObj).intValue();
        }
        try {
            return stack.canScrollVertically(1);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isNsslClaimingGesture(View stack, int downScrollY) {
        if (isNsslActivelyScrolling(stack, downScrollY)) return true;
        if (LockShadeReflection.getBoolOr(stack, "mIsBeingDragged", false)) return true;
        Object ctrl = LockShadeReflection.getObj(stack, "mController");
        Object swipeHelper = ctrl != null ? LockShadeReflection.getObj(ctrl, "mSwipeHelper") : null;
        if (swipeHelper != null) {
            if (LockShadeReflection.getBoolOr(swipeHelper, "mIsSwiping", false)) return true;
            if (LockShadeReflection.getObj(swipeHelper, "mTranslatingParentView") != null) return true;
        }
        Object gutsMgr = ctrl != null ? LockShadeReflection.getObj(ctrl, "mNotificationGutsManager") : null;
        return gutsMgr != null && LockShadeReflection.getObj(gutsMgr, "mNotificationGutsExposed") != null;
    }

    private static boolean dispatchDirectTouchToNssl(View nssl, MotionEvent ev) {
        if (dispatchDirectTouch(nssl, ev)) return true;
        if (ev == null || ev.getActionMasked() != MotionEvent.ACTION_DOWN) return false;
        int[] loc = sTmpLoc;
        nssl.getLocationOnScreen(loc);
        MotionEvent copy = MotionEvent.obtain(ev);
        copy.offsetLocation(-loc[0], -loc[1]);
        try {
            return LockShadeController.recoverAndDispatchNsslDown(nssl, copy);
        } finally {
            copy.recycle();
        }
    }

    private static boolean isPointInShortcutArea(float rawX, float rawY) {
        if (MiniPlayerRuntime.isInBottomEdgeStrip(rawX, rawY)) {
            return false;
        }
        if (MiniPlayerRuntime.isPointInShortcut(rawX, rawY)) {
            return true;
        }
        View shortcuts = LockShadeController.currentBottomShortcutsView();
        if (shortcuts == null || shortcuts.getVisibility() != View.VISIBLE || !shortcuts.isAttachedToWindow()) {
            return false;
        }
        if (shortcuts.getAlpha() < 0.05f || shortcuts.getWidth() <= 0 || shortcuts.getHeight() <= 0) {
            return false;
        }
        float pad = dpToPx(shortcuts.getContext(), 6f);
        return hitTestBoundedShortcutView(shortcuts, rawX, rawY, pad, shortcuts.getHeight(), sTmpLoc);
    }

    private static boolean hitTestBoundedShortcutView(
            View view, float rawX, float rawY, float pad, int containerH, int[] loc) {
        if (view == null || view.getVisibility() != View.VISIBLE || !view.isAttachedToWindow()) {
            return false;
        }
        if (view.getAlpha() < 0.05f || view.getWidth() <= 0 || view.getHeight() <= 0) return false;
        if (view.isClickable() || view.isLongClickable()) {
            view.getLocationOnScreen(loc);
            if (isBoundedShortcutHit(
                    rawX, rawY,
                    loc[0], loc[1],
                    loc[0] + view.getWidth(), loc[1] + view.getHeight(),
                    pad, containerH)) {
                return true;
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) view;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                if (hitTestBoundedShortcutView(vg.getChildAt(i), rawX, rawY, pad, containerH, loc)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isNotificationOrMediaChild(View v) {
        if (v == null) return false;
        String leaf = v.getClass().getName();
        if (leaf.contains("EmptyShadeView")
                || leaf.contains("FooterView")
                || leaf.contains("DismissView")
                || leaf.contains("CircleAndTickAnimView")
                || leaf.contains("NotificationNumStateView")
                || leaf.contains("Spacer")
                || leaf.contains("Placeholder")) {
            return false;
        }
        for (Class<?> c = v.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String name = c.getName();
            if (name.contains("ExpandableNotificationRow")
                    || name.contains("NotificationRow")
                    || name.contains("NotificationShelf")
                    || name.contains("MiuiMediaHeaderView")
                    || name.contains("MediaHeaderView")
                    || name.contains("MediaCarousel")
                    || name.contains("SectionHeaderView")
                    || name.contains("FoldHeader")
                    || name.contains("FoldNotification")) {
                return true;
            }
        }
        return false;
    }

    private static boolean dispatchDirectTouch(View target, MotionEvent ev) {
        if (target == null || ev == null || !target.isAttachedToWindow()) return false;
        int[] loc = sTmpLoc;
        target.getLocationOnScreen(loc);
        MotionEvent copy = MotionEvent.obtain(ev);
        copy.offsetLocation(-loc[0], -loc[1]);
        try {
            return target.dispatchTouchEvent(copy);
        } catch (Throwable ignored) {
            return false;
        } finally {
            copy.recycle();
        }
    }

    /** Pure movement guard for cancelling the LockShade row long-press timer. */
    public static boolean shouldCancelLongPressOnMove(float dx, float dy, float slopPx) {
        float s = slopPx > 0f ? slopPx : 24f;
        return Math.abs(dx) > s || Math.abs(dy) > s;
    }

    private static void scheduleRowLongPress(View nssl, float rawX, float rawY) {
        cancelPendingLongPress();
        View row = findNotificationRowAt(nssl, rawX, rawY);
        if (row == null) return;
        sPendingLongPressRow = new WeakReference<>(row);
        Gen.postDelayed(LONG_PRESS_RUNNABLE, ViewConfiguration.getLongPressTimeout());
    }

    static void cancelPendingLongPress() {
        if (sPendingLongPressRow != null) {
            sPendingLongPressRow = null;
            Gen.removeCallbacks(LONG_PRESS_RUNNABLE);
        }
    }

    private static void runPendingLongPress() {
        View row = sPendingLongPressRow != null ? sPendingLongPressRow.get() : null;
        sPendingLongPressRow = null;
        if (!Gen.live() || row == null || !row.isAttachedToWindow()) return;
        if (LockShadeController.state() != LockShadeState.OPEN || !LockShadeController.isActive()) {
            return;
        }
        try {
            LockShadeController.triggerRowLongPress(row);
        } catch (Throwable ignored) {
        }
        cancelDirectTarget(null);
    }

    private static View findNotificationRowAt(View nssl, float rawX, float rawY) {
        if (!(nssl instanceof android.view.ViewGroup)) return null;
        android.view.ViewGroup vg = (android.view.ViewGroup) nssl;
        int[] loc = sTmpLoc;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE
                    || child.getAlpha() <= 0.01f
                    || child.getWidth() <= 0 || child.getHeight() <= 0) {
                continue;
            }
            if (!child.getClass().getName().contains("ExpandableNotificationRow")) continue;
            child.getLocationOnScreen(loc);
            Rect clip = child.getClipBounds();
            int h = clip != null ? clip.bottom : child.getHeight();
            if (h <= 0) continue;
            int left = loc[0];
            int top = loc[1];
            if (isPointInsideRect(rawX, rawY, left, top, left + child.getWidth(), top + h, 0f)) {
                return child;
            }
        }
        return null;
    }

    static void cancelDirectTarget(MotionEvent src) {
        cancelPendingLongPress();
        View target = sDirectTarget;
        sDirectTarget = null;
        sDirectTargetIsShortcut = false;
        sDirectTargetIsNssl = false;
        if (target == null || !target.isAttachedToWindow()) return;
        MotionEvent cancel = src != null
                ? MotionEvent.obtain(src)
                : MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        try {
            dispatchDirectTouch(target, cancel);
        } finally {
            cancel.recycle();
        }
    }

    static void dispatchSyntheticCancel(MotionEvent src, XposedInterface.Chain chain) {
        if (chain == null || src == null) return;
        MotionEvent cancel = MotionEvent.obtain(src);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        try {
            chain.proceed(new Object[]{cancel});
        } catch (Throwable ignored) {
        } finally {
            cancel.recycle();
        }
    }

    private static float pointerRawX(MotionEvent ev, int id) {
        int idx = id == MotionEvent.INVALID_POINTER_ID ? 0 : ev.findPointerIndex(id);
        return idx >= 0 && idx < ev.getPointerCount() ? ev.getRawX(idx) : ev.getRawX();
    }

    private static float pointerRawY(MotionEvent ev, int id) {
        int idx = id == MotionEvent.INVALID_POINTER_ID ? 0 : ev.findPointerIndex(id);
        return idx >= 0 && idx < ev.getPointerCount() ? ev.getRawY(idx) : ev.getRawY();
    }

    private static float touchSlopPx() {
        if (sCachedTouchSlopPx > 0f) return sCachedTouchSlopPx;
        Context c = Main.sAppCtx;
        if (c != null) {
            int s = ViewConfiguration.get(c).getScaledTouchSlop();
            if (s > 0) {
                sCachedTouchSlopPx = s;
                return s;
            }
        }
        return 24f;
    }

    private static float dpToPx(Context ctx, float dp) {
        if (ctx == null) return dp * 3f;
        return dp * ctx.getResources().getDisplayMetrics().density;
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

    public static void resetTracking() {
        cancelPendingLongPress();
        resetVelocityTracker();
        sTouchVel.clear();
        sMode = MODE_NONE;
        sDragFromOpen = false;
        sDragOrigin = LockShadeState.ORIGIN_DISMISS;
        sCatchPrevTarget = 1f;
        sCatchMovedBeyondSlop = false;
        sAnchorProgress = 1f;
        sLastActiveEventTime = -1L;
        sLastActiveEventAction = -1;
        sPointerId = MotionEvent.INVALID_POINTER_ID;
        sDismissAnchorY = 0f;
        sMovedBeyondSlop = false;
        sDownInDrawnRows = false;
        sDownInClearAll = false;
        sDownInCountBar = false;
        sDownInNumUnfoldArea = false;
        sDownInNumStatePullZone = false;
        sNumPendingClick = false;
        sNumSwiped = false;
        sNumUnfoldAnchorY = 0f;
        sNumDragRangePx = 0f;
        sDownInBottomEdge = false;
        sDownAtScrollBottom = false;
        sNsslOwnsGesture = false;
        sDownScrollY = 0;
        sDirectTarget = null;
        sDirectTargetIsShortcut = false;
        sDirectTargetIsNssl = false;
    }
}
