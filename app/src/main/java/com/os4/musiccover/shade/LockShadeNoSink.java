package com.os4.musiccover.shade;

import android.view.View;
import android.view.ViewGroup;
import com.os4.musiccover.Gen;
import com.os4.musiccover.Xp;
import com.os4.musiccover.island.MiniPlayerRuntime;
import com.os4.musiccover.island.NumState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Bottom-up flat-list notification layout policy for built-in LockShade ({@code noSink}).
 *
 * <p>Instead of fighting HyperOS's bottom-up stack architecture with top-down {@code topPadding}
 * overrides, this policy keeps LockShade in HyperOS's native {@code LIST} state so notifications
 * expand flat from the bottom upward without stacking into {@code STACK} or {@code NUMBER}.
 * The clock adapts natively via {@code KeyguardClockNotifInteractor} + {@code ClockRoom},
 * shrinking down to {@code keyguardClockMinHeight} (the minimum clock state before scrolling up)
 * when notifications fill the screen.
 *
 * <p>Super Island compatibility:
 * <ul>
 *   <li>Never mutates {@code StackScrollAlgorithmState.visibleChildren}, {@code topPadding}, or
 *       {@code getScrollRange()}, preserving {@code MiniCardMorph} geometry and preventing NSSL
 *       index/layout crashes.</li>
 *   <li>Compensates {@code targetY} for a super-island-suppressed ({@code View.INVISIBLE})
 *       {@code MiuiMediaHeaderView} so visible notifications still fill up to
 *       {@code keyguardClockMinHeight} while {@code ClockRoom} keeps the clock aligned to the
 *       first visible notification.</li>
 *   <li>Only active while built-in LockShade is open and yields whenever {@link LockHold} owns
 *       the clock, leaving real-lockscreen {@code NumState} folding untouched.</li>
 * </ul>
 */
public final class LockShadeNoSink {
    private static final String TAG = "[LockShadeNoSink] ";

    private LockShadeNoSink() {}

    // Reflection handles for reading KeyguardNotifStackStatusInfo and suppressed media header height.
    private static volatile boolean sReflectionReady;
    private static Field sInfoIsNotifEmpty;
    private static Field sInfoIsNumberState;
    private static Field sInfoNotifsHeight;
    private static Field sInfoFocusNotifsHeight;
    private static Field sInfoNotifBottom;
    private static Field sInfoScrimTopPadding;
    private static Field sInfoClockMinHeight;
    private static Field sInfoCurrentTopY;
    private static Field sInfoStackShowEvent;
    private static Field sNsslPaddingBetweenElements;
    private static Field sNsslScroller;
    private static Method sExpandableGetActualHeight;

    // Preserves the pre-expand visible notification top (and clock height) when expanding a
    // collapsed Media Super Island into MiuiMediaHeaderView so the card pushes rows downward.
    private static volatile boolean sLastMediaHeaderSuppressed;
    private static volatile float sLastSuppressedVisualTopY = Float.NaN;
    private static volatile float sExpandedCardAnchorTopY = Float.NaN;

    private static final Runnable SYNC_LIST_RUNNABLE = LockShadeNoSink::runDeferredListSync;

    static void initReflection(ClassLoader cl) {
        if (cl == null || sReflectionReady) return;
        try {
            Class<?> infoCls = findClass(cl, "com.miui.systemui.notification.view.KeyguardNotifStackStatusInfo");
            Class<?> nsslCls = findClass(cl, "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
            Class<?> expandableCls = findClass(cl, "com.android.systemui.statusbar.notification.row.ExpandableView");

            if (infoCls != null) {
                sInfoIsNotifEmpty = findField(infoCls, "isNotifEmpty");
                sInfoIsNumberState = findField(infoCls, "isNumberState");
                sInfoNotifsHeight = findField(infoCls, "notifsHeight");
                sInfoFocusNotifsHeight = findField(infoCls, "focusNotifsHeight");
                sInfoNotifBottom = findField(infoCls, "notificationBottomOnKeyguard");
                sInfoScrimTopPadding = findField(infoCls, "scrimTopPadding");
                sInfoClockMinHeight = findField(infoCls, "keyguardClockMinHeight");
                sInfoCurrentTopY = findField(infoCls, "nsslTopYPositionWithoutOverScroll");
                sInfoStackShowEvent = findField(infoCls, "stackShowEvent");
            }
            if (nsslCls != null) {
                sNsslPaddingBetweenElements = findField(nsslCls, "mPaddingBetweenElements");
                sNsslScroller = findField(nsslCls, "mScroller");
            }
            if (expandableCls != null) {
                sExpandableGetActualHeight = findMethod(expandableCls, "getActualHeight");
            }
            sReflectionReady = true;
        } catch (Throwable t) {
            Xp.w(TAG + "initReflection failed: " + t);
        }
    }

    /** Active only inside built-in LockShade when flat-list mode is enabled. */
    public static boolean isActive() {
        return LockShadeController.enabled()
                && LockShadeController.isActive()
                && LockShadeController.config().noSink;
    }

    /**
     * Pure bottom-up flat-list target Y calculation.
     *
     * <p>Places visible notifications flat from {@code notificationBottomOnKeyguard - scrimTopPadding}
     * upward, stopping at {@code keyguardClockMinHeight} when notifications overflow. If a
     * super-island-collapsed {@code MiuiMediaHeaderView} occupies {@code suppressedHeaderSlotPx}
     * at index 0 as {@code View.INVISIBLE}, shifts {@code targetY} upward by that slot so the
     * first visible notification aligns to {@code max(bottom - visibleHeight, keyguardClockMinHeight)}.
     *
     * <p>When {@code preserveScrolledAboveMinClock} is true and the user has already scrolled
     * deeper into the list ({@code currentTopY < restTargetY}), preserves {@code currentTopY}.
     */
    public static float computeFlatListTargetY(
            boolean isNotifEmpty,
            float notificationBottomOnKeyguard,
            float scrimTopPadding,
            float notifsHeight,
            float keyguardClockMinHeight,
            float currentTopY,
            boolean preserveScrolledAboveMinClock,
            float suppressedHeaderSlotPx) {
        return computeFlatListTargetY(
                isNotifEmpty,
                notificationBottomOnKeyguard,
                scrimTopPadding,
                notifsHeight,
                keyguardClockMinHeight,
                currentTopY,
                preserveScrolledAboveMinClock,
                suppressedHeaderSlotPx,
                0f,
                Float.NaN);
    }

    /**
     * Pure bottom-up flat-list target Y calculation with optional Super Island expand anchor.
     *
     * <p>When {@code suppressedHeaderSlotPx <= 0} and {@code expandedCardAnchorTopY} is finite
     * (meaning the user just expanded a collapsed Media Super Island into the music card), keeps
     * the stack top anchored at {@code max(keyguardClockMinHeight, min(expandedCardAnchorTopY,
     * bottom - focusNotifsHeight))} so the clock and notification top stay steady while the music
     * card pushes ordinary notifications downward.
     */
    public static float computeFlatListTargetY(
            boolean isNotifEmpty,
            float notificationBottomOnKeyguard,
            float scrimTopPadding,
            float notifsHeight,
            float keyguardClockMinHeight,
            float currentTopY,
            boolean preserveScrolledAboveMinClock,
            float suppressedHeaderSlotPx,
            float focusNotifsHeight,
            float expandedCardAnchorTopY) {
        float bottom = notificationBottomOnKeyguard - scrimTopPadding;
        if (isNotifEmpty) {
            return bottom;
        }
        float suppressed = Math.max(0f, suppressedHeaderSlotPx);
        float visibleHeight = Math.max(0f, notifsHeight - suppressed);
        if (visibleHeight <= 0.5f) {
            return bottom - suppressed;
        }
        float desiredVisualTop = Math.max(bottom - visibleHeight, keyguardClockMinHeight);
        float restTargetY;
        if (suppressed <= 0.5f && Float.isFinite(expandedCardAnchorTopY)) {
            float maxTopForCard = bottom - Math.max(0f, focusNotifsHeight);
            float anchored = Math.min(expandedCardAnchorTopY, maxTopForCard);
            restTargetY = Math.max(keyguardClockMinHeight, anchored);
        } else {
            restTargetY = desiredVisualTop - suppressed;
        }
        if (preserveScrolledAboveMinClock
                && Float.isFinite(currentTopY)
                && currentTopY < restTargetY) {
            return currentTopY;
        }
        return restTargetY;
    }

    /**
     * Pure gate deciding whether a {@code switchStackStatus} event should be redirected to flat
     * {@code LIST}. Explicit {@code SHOW_NUMBER} and {@code HANDS_UP} when the user has already
     * pulled past the fold threshold ({@code isNumberState == true}) are allowed through so
     * notifications fold cleanly into the bottom count text.
     */
    public static boolean shouldOverrideStackEvent(String eventName, boolean isNumberState) {
        if ("SHOW_NUMBER".equals(eventName)) return false;
        if ("HANDS_UP".equals(eventName)) return !isNumberState;
        return !isNumberState;
    }

    /**
     * Resolves flat-list target Y from a {@code KeyguardNotifStackStatusInfo} inside
     * {@code NotificationContainerViewModel.switchStackStatus}.
     */
    public static Float resolveStackStatusTargetY(Object statusInfo) {
        if (!isActive() || statusInfo == null) return null;
        String eventName = readStackShowEventName(statusInfo);
        boolean isNumberState = readBool(statusInfo, sInfoIsNumberState, "isNumberState");
        if (!shouldOverrideStackEvent(eventName, isNumberState)) return null;
        boolean handsUp = "HANDS_UP".equals(eventName);
        return resolveFromStatusInfo(statusInfo, null, handsUp);
    }

    /**
     * Resolves flat-list target Y from {@code KeyguardNotification*StateStrategy.calculateTargetYPosition}.
     * Handles both 1-arg {@code (info)} and 2-arg {@code (oldInfo, newInfo)} overloads.
     * Always yields when {@code isNumberState == true} so user-initiated folding works natively.
     */
    static Float resolveStrategyTargetY(Object firstInfo, Object secondInfo) {
        if (!isActive()) return null;
        Object targetInfo = secondInfo != null ? secondInfo : firstInfo;
        if (targetInfo == null) return null;
        String eventName = readStackShowEventName(targetInfo);
        boolean isNumberState = readBool(targetInfo, sInfoIsNumberState, "isNumberState");
        if (!shouldOverrideStackEvent(eventName, isNumberState)) return null;
        if (secondInfo != null) {
            return resolveFromStatusInfo(secondInfo, firstInfo, true);
        }
        return resolveFromStatusInfo(firstInfo, null, "HANDS_UP".equals(eventName));
    }

    private static Float resolveFromStatusInfo(
            Object info, Object oldInfo, boolean preserveScrolledAboveMinClock) {
        if (info == null) return null;
        boolean empty = readBool(info, sInfoIsNotifEmpty, "isNotifEmpty");
        float bottom = readFloat(info, sInfoNotifBottom, "notificationBottomOnKeyguard", Float.NaN);
        float scrim = readFloat(info, sInfoScrimTopPadding, "scrimTopPadding", 0f);
        float notifsH = readFloat(info, sInfoNotifsHeight, "notifsHeight", 0f);
        float focusH = readFloat(info, sInfoFocusNotifsHeight, "focusNotifsHeight", 0f);
        float minClock = readFloat(info, sInfoClockMinHeight, "keyguardClockMinHeight", Float.NaN);
        if (!Float.isFinite(bottom) || !Float.isFinite(minClock)) return null;

        Object topSource = oldInfo != null ? oldInfo : info;
        float currentTopY = readFloat(
                topSource, sInfoCurrentTopY, "nsslTopYPositionWithoutOverScroll", Float.NaN);
        float suppressedSlot = measureSuppressedMediaHeaderSlotPx(LockShadeController.currentNssl());

        if (suppressedSlot > 0.5f) {
            sLastMediaHeaderSuppressed = true;
            sExpandedCardAnchorTopY = Float.NaN;
            float visibleH = Math.max(0f, notifsH - suppressedSlot);
            if (!empty && visibleH > 0.5f) {
                sLastSuppressedVisualTopY = Math.max((bottom - scrim) - visibleH, minClock);
            }
        } else if (sLastMediaHeaderSuppressed) {
            sLastMediaHeaderSuppressed = false;
            if (Float.isFinite(sLastSuppressedVisualTopY) && !empty) {
                sExpandedCardAnchorTopY = sLastSuppressedVisualTopY;
            }
        }

        return computeFlatListTargetY(
                empty,
                bottom,
                scrim,
                notifsH,
                minClock,
                currentTopY,
                preserveScrolledAboveMinClock,
                suppressedSlot,
                focusH,
                sExpandedCardAnchorTopY);
    }

    private static String readStackShowEventName(Object info) {
        Object ev = sInfoStackShowEvent != null
                ? readObj(info, sInfoStackShowEvent)
                : LockShadeReflection.getObj(info, "stackShowEvent");
        return ev instanceof Enum<?> ? ((Enum<?>) ev).name() : null;
    }

    /**
     * Pure gate for measuring a super-island-collapsed {@code MiuiMediaHeaderView} slot.
     */
    public static boolean isSuppressedMediaHeaderState(
            boolean noSinkActive,
            boolean isMediaHeader,
            int visibility,
            boolean nativeHeaderHidden) {
        return noSinkActive && isMediaHeader && visibility != View.VISIBLE && nativeHeaderHidden;
    }

    private static boolean isMediaHeaderView(View v) {
        return v != null && v.getClass().getName().contains("MiuiMediaHeaderView");
    }

    private static boolean isSuppressedMediaHeader(View child) {
        if (!isMediaHeaderView(child)) return false;
        return isSuppressedMediaHeaderState(
                isActive(), true, child.getVisibility(), MiniPlayerRuntime.nativeHeaderHidden());
    }

    private static int measureSuppressedMediaHeaderSlotPx(View nssl) {
        if (!(nssl instanceof ViewGroup) || !MiniPlayerRuntime.nativeHeaderHidden()) return 0;
        ViewGroup vg = (ViewGroup) nssl;
        int gap = readInt(nssl, sNsslPaddingBetweenElements, 0);
        int total = 0;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (!isSuppressedMediaHeader(child)) continue;
            int h = 0;
            if (sExpandableGetActualHeight != null) {
                try {
                    Object res = sExpandableGetActualHeight.invoke(child);
                    if (res instanceof Integer) h = (Integer) res;
                } catch (Throwable ignored) {}
            }
            if (h <= 0) h = child.getHeight();
            if (h > 0) total += h + Math.max(0, gap);
        }
        return total;
    }

    static boolean hasVisibleNotifications(View nssl) {
        if (!(nssl instanceof ViewGroup)) return false;
        ViewGroup vg = (ViewGroup) nssl;
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            String name = child.getClass().getName();
            if (name.contains("ExpandableNotificationRow")
                    && !Boolean.TRUE.equals(LockShadeReflection.getBool(child, "mRemoved"))) {
                return true;
            }
            if (name.contains("MiuiMediaHeaderView")
                    && child.getAlpha() > 0.01f
                    && !MiniPlayerRuntime.nativeHeaderHidden()) {
                return true;
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Lifecycle sync
    // -------------------------------------------------------------------------

    /** Pre-aligns LockShade into flat {@code LIST} at session start without entry animation. */
    static void onBeginSession() {
        clearExpandAnchor();
        if (!isActive()) return;
        syncToListState(false, "lockshade-begin-list", true, false);
    }

    /** Ensures LockShade opens in native flat {@code LIST} state instead of {@code STACK}/{@code NUMBER}. */
    static void onOpen() {
        if (!isActive()) return;
        syncToListState(false, "lockshade-open-list", true, false);
    }

    /**
     * Re-aligns the flat {@code LIST} scroll target when {@code MiuiMediaHeaderView} toggles
     * between {@code VISIBLE} and {@code INVISIBLE} (super-island collapse/expand).
     * Does not unfold notifications if the user has already folded them into {@code NUMBER}.
     */
    public static void onMediaHeaderSuppressionChanged() {
        if (!isActive()) return;
        boolean hidden = MiniPlayerRuntime.nativeHeaderHidden();
        if (!hidden) {
            if (sLastMediaHeaderSuppressed && Float.isFinite(sLastSuppressedVisualTopY)) {
                sExpandedCardAnchorTopY = sLastSuppressedVisualTopY;
            }
            sLastMediaHeaderSuppressed = false;
            Gen.removeCallbacks(SYNC_LIST_RUNNABLE);
            View nssl = LockShadeController.currentNssl();
            if (!isNsslDraggingOrFlinging(nssl)) {
                // Snap synchronously before MiniCardMorph measures MiuiMediaHeaderView so the
                // card lands at the existing notification top and pushes rows downward.
                syncToListState(false, "media-header-expand", false, true);
            }
            return;
        }
        sLastMediaHeaderSuppressed = true;
        sExpandedCardAnchorTopY = Float.NaN;
        Gen.removeCallbacks(SYNC_LIST_RUNNABLE);
        if (LockShadeController.isSuppressingStackEntryAnim()) {
            View nssl = LockShadeController.currentNssl();
            if (!isNsslDraggingOrFlinging(nssl)) {
                syncToListState(false, "media-header-entry-suppress", false, true);
            }
            return;
        }
        Gen.post(SYNC_LIST_RUNNABLE);
    }

    private static void runDeferredListSync() {
        if (!Gen.live() || !isActive()) return;
        View nssl = LockShadeController.currentNssl();
        if (isNsslDraggingOrFlinging(nssl)) return;
        boolean anim = !LockShadeController.isSuppressingStackEntryAnim();
        syncToListState(anim, "media-header-toggle", false, true);
    }

    private static void syncToListState(
            boolean anim, String why, boolean unfoldFromNumber, boolean bidirectional) {
        View nssl = LockShadeController.currentNssl();
        if (nssl == null || !hasVisibleNotifications(nssl)) return;
        String curState = NumState.INSTANCE.state();
        boolean inNumber = Boolean.TRUE.equals(NumState.INSTANCE.getInNumber())
                || "NUMBER".equals(curState);
        if (inNumber) {
            if (unfoldFromNumber) {
                NumState.INSTANCE.goTo("LIST", anim, false, why);
            }
            return;
        }
        if ("STACK".equals(curState)) {
            NumState.INSTANCE.goTo("LIST", anim, false, why);
            return;
        }
        Integer curY = NumState.INSTANCE.scrollY();
        Integer listY = NumState.INSTANCE.scrollTo("LIST");
        if (curY != null && listY != null) {
            boolean needsSync = bidirectional
                    ? Math.abs(curY - listY) > 2
                    : curY < listY - 2;
            if (needsSync) {
                NumState.INSTANCE.goTo("LIST", anim, false, why);
            }
        }
    }

    private static void clearExpandAnchor() {
        sLastMediaHeaderSuppressed = false;
        sLastSuppressedVisualTopY = Float.NaN;
        sExpandedCardAnchorTopY = Float.NaN;
    }

    private static boolean isNsslDraggingOrFlinging(View nssl) {
        if (LockShadeTouch.isNsslTouchActive()) return true;
        if (nssl == null) return false;
        if (Boolean.TRUE.equals(LockShadeReflection.callOrNull(nssl, "getIsBeingDragged"))) {
            return true;
        }
        if (sNsslScroller != null) {
            Object scroller = readObj(nssl, sNsslScroller);
            if (scroller != null && Boolean.FALSE.equals(LockShadeReflection.callOrNull(scroller, "isFinished"))) {
                return true;
            }
        }
        return false;
    }

    static void restoreOnExit(boolean enteringKeyguard) {
        Gen.removeCallbacks(SYNC_LIST_RUNNABLE);
        clearExpandAnchor();
    }

    static void onConfigurationChanged() {
        Gen.removeCallbacks(SYNC_LIST_RUNNABLE);
        clearExpandAnchor();
    }

    static void retire() {
        Gen.removeCallbacks(SYNC_LIST_RUNNABLE);
        clearExpandAnchor();
    }

    // -------------------------------------------------------------------------
    // Reflection helpers
    // -------------------------------------------------------------------------

    private static Class<?> findClass(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    private static Object readObj(Object target, Field f) {
        if (target == null || f == null) return null;
        try {
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int readInt(Object target, Field f, int fallback) {
        if (target == null || f == null) return fallback;
        try {
            return f.getInt(target);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static float readFloat(Object target, Field f, String fallbackName, float fallback) {
        if (target == null) return fallback;
        if (f != null) {
            try {
                return f.getFloat(target);
            } catch (Throwable ignored) {}
        }
        Object v = LockShadeReflection.getObj(target, fallbackName);
        return v instanceof Number ? ((Number) v).floatValue() : fallback;
    }

    private static boolean readBool(Object target, Field f, String fallbackName) {
        if (target == null) return false;
        if (f != null) {
            try {
                return f.getBoolean(target);
            } catch (Throwable ignored) {}
        }
        return Boolean.TRUE.equals(LockShadeReflection.getBool(target, fallbackName));
    }
}
