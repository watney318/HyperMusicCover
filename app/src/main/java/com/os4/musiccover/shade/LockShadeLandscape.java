package com.os4.musiccover.shade;

import android.content.res.Resources;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import com.os4.musiccover.HyperLightCompat;
import com.os4.musiccover.LockHold;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

/**
 * Port of HyperLight 1.2.4's dual-column landscape LockShade layout adapter.
 *
 * <p>Manages safe-area inset geometry, temporary {@code HyperOSKeyguardRootView.isKeyguardAllowRotate}
 * activation, portrait-forced clock measurement and visual ink-bounds centering inside the clock
 * column, right-column notification container / NSSL sizing with {@code clipBounds} and
 * {@code stackingBottom} coordination, modal window alignment, and lossless snapshot restoration
 * on exit or orientation change.
 */
public final class LockShadeLandscape {
    private LockShadeLandscape() {}

    /** Pure layout metrics computed from screen size, safe insets, bar height, and RTL flag. */
    public static final class Metrics {
        public final int width;
        public final int height;
        public final int portraitWidth;
        public final int portraitHeight;
        public final int safeLeft;
        public final int safeTop;
        public final int safeRight;
        public final int safeBottom;
        public final int statusBarTop;
        public final int usableTop;
        public final int usableBottom;
        public final int midX;
        public final int clockLeft;
        public final int clockTop;
        public final int clockRight;
        public final int clockBottom;
        public final int notifLeft;
        public final int notifTop;
        public final int notifRight;
        public final int notifBottom;
        public final int barZoneHeight;
        public final boolean isRtl;

        public Metrics(
                int width,
                int height,
                int portraitWidth,
                int portraitHeight,
                int safeLeft,
                int safeTop,
                int safeRight,
                int safeBottom,
                int statusBarTop,
                int usableTop,
                int usableBottom,
                int midX,
                int clockLeft,
                int clockTop,
                int clockRight,
                int clockBottom,
                int notifLeft,
                int notifTop,
                int notifRight,
                int notifBottom,
                int barZoneHeight,
                boolean isRtl) {
            this.width = width;
            this.height = height;
            this.portraitWidth = portraitWidth;
            this.portraitHeight = portraitHeight;
            this.safeLeft = safeLeft;
            this.safeTop = safeTop;
            this.safeRight = safeRight;
            this.safeBottom = safeBottom;
            this.statusBarTop = statusBarTop;
            this.usableTop = usableTop;
            this.usableBottom = usableBottom;
            this.midX = midX;
            this.clockLeft = clockLeft;
            this.clockTop = clockTop;
            this.clockRight = clockRight;
            this.clockBottom = clockBottom;
            this.notifLeft = notifLeft;
            this.notifTop = notifTop;
            this.notifRight = notifRight;
            this.notifBottom = notifBottom;
            this.barZoneHeight = barZoneHeight;
            this.isRtl = isRtl;
        }

        public int clockWidth() {
            return Math.max(0, clockRight - clockLeft);
        }

        public int clockHeight() {
            return Math.max(0, clockBottom - clockTop);
        }

        public int notifWidth() {
            return Math.max(0, notifRight - notifLeft);
        }
    }

    /** Computed scale/pivot/translation placing visual clock ink centered inside its column. */
    public static final class ClockTransform {
        public final float pivotX;
        public final float pivotY;
        public final float scale;
        public final float translationX;
        public final float translationY;

        public ClockTransform(
                float pivotX, float pivotY, float scale, float translationX, float translationY) {
            this.pivotX = pivotX;
            this.pivotY = pivotY;
            this.scale = scale;
            this.translationX = translationX;
            this.translationY = translationY;
        }
    }

    /** Pure geometry calculation matching HyperLight {@code p60.L0 / N0 / O}. */
    public static Metrics computeMetrics(
            int width,
            int height,
            int insetLeft,
            int insetTop,
            int insetRight,
            int insetBottom,
            int statusBarHeight,
            float density,
            int additionalInsetBottom,
            int measuredBarHeight,
            boolean isRtl) {
        int w = Math.max(0, width);
        int h = Math.max(0, height);
        int sL = Math.max(0, insetLeft);
        int sT = Math.max(0, insetTop);
        int sR = Math.max(0, insetRight);
        int sB = Math.max(0, insetBottom);
        if (sL + sR >= w) {
            sL = 0;
            sR = 0;
        }
        if (sT + sB >= h) {
            sT = 0;
            sB = 0;
        }

        float d = density > 0f ? density : 1f;
        int usableTop = sT;
        int usableBottom = Math.max(usableTop, h - sB);
        int statusBarTop = statusBarHeight > 0 ? statusBarHeight : sT;

        int usableW = Math.max(0, (w - sL) - sR);
        int midX = usableW > 0 ? sL + Math.round(usableW * 0.5f) : Math.round(w * 0.5f);
        int leftEdge = usableW > 0 ? sL : 0;
        int rightEdge = w - sR;

        int barReserveMin = Math.round(40f * d);
        int barMeasuredZone = measuredBarHeight > 0 ? Math.round((16f * d) + measuredBarHeight) : 0;
        int bottomReserve = Math.max(
                Math.max(0, additionalInsetBottom),
                Math.round((8f * d) + Math.max(barReserveMin, barMeasuredZone)));

        int notifTop = Math.max(0, statusBarTop);
        int notifBottom = Math.max(notifTop, usableBottom - bottomReserve);

        int clockLeft = isRtl ? midX : leftEdge;
        int clockRight = isRtl ? rightEdge : midX;
        int notifLeft = isRtl ? leftEdge : midX;
        int notifRight = isRtl ? midX : rightEdge;

        return new Metrics(
                w,
                h,
                Math.min(w, h),
                Math.max(w, h),
                leftEdge,
                usableTop,
                sR,
                sB,
                statusBarTop,
                usableTop,
                usableBottom,
                midX,
                clockLeft,
                usableTop,
                clockRight,
                usableBottom,
                notifLeft,
                notifTop,
                notifRight,
                notifBottom,
                bottomReserve,
                isRtl);
    }

    /** Pure clock visual-ink fitting calculation matching HyperLight {@code p60.r}. */
    public static ClockTransform computeClockTransform(
            float inkLeft,
            float inkTop,
            float inkRight,
            float inkBottom,
            int colLeft,
            int colTop,
            int colRight,
            int colBottom,
            int clockOffsetFromRootX,
            int clockOffsetFromRootY) {
        float inkW = inkRight - inkLeft;
        float inkH = inkBottom - inkTop;
        float inkCx = (inkLeft + inkRight) * 0.5f;
        float inkCy = (inkTop + inkBottom) * 0.5f;
        float colW = colRight - colLeft;
        float colH = colBottom - colTop;
        float scale = (inkW > 0f && inkH > 0f && colW > 0f && colH > 0f)
                ? Math.min(1f, Math.min(colW / inkW, colH / inkH))
                : 1f;
        float tx = ((colLeft + colRight) * 0.5f) - (clockOffsetFromRootX + inkCx);
        float ty = ((colTop + colBottom) * 0.5f) - (clockOffsetFromRootY + inkCy);
        return new ClockTransform(inkCx, inkCy, scale, tx, ty);
    }

    /** Scroll range helper matching HyperLight {@code j51(16)}. */
    public static int computeLandscapeScrollRange(
            int contentHeight,
            float topPadding,
            int bottomPadding,
            float stackingBottom,
            float notifTop) {
        return Math.max(0, ((contentHeight - (int) topPadding) - bottomPadding)
                - (int) (stackingBottom - notifTop));
    }

    // ------------------------------------------------------------------ Live state snapshots

    private static final class SavedClip {
        final ViewGroup vg;
        final boolean clipChildren;
        final boolean clipToPadding;
        final boolean clipToOutline;

        SavedClip(ViewGroup vg) {
            this.vg = vg;
            this.clipChildren = vg.getClipChildren();
            this.clipToPadding = vg.getClipToPadding();
            this.clipToOutline = vg.getClipToOutline();
        }

        void restore() {
            vg.setClipChildren(clipChildren);
            vg.setClipToPadding(clipToPadding);
            vg.setClipToOutline(clipToOutline);
        }
    }

    private static final class SavedAncestorVis {
        final View view;
        final int visibility;
        final float alpha;
        final float transitionAlpha;

        SavedAncestorVis(View view) {
            this.view = view;
            this.visibility = view.getVisibility();
            this.alpha = view.getAlpha();
            this.transitionAlpha = Build.VERSION.SDK_INT >= 29 ? view.getTransitionAlpha() : 1f;
        }

        void restore() {
            view.setVisibility(visibility);
            view.setAlpha(alpha);
            if (Build.VERSION.SDK_INT >= 29) {
                view.setTransitionAlpha(transitionAlpha);
            }
        }
    }

    private static final class SavedSiblingAlpha {
        final View view;
        final float alpha;
        final float transitionAlpha;

        SavedSiblingAlpha(View view) {
            this.view = view;
            this.alpha = view.getAlpha();
            this.transitionAlpha = Build.VERSION.SDK_INT >= 29 ? view.getTransitionAlpha() : 1f;
        }

        void restore() {
            view.setAlpha(alpha);
            if (Build.VERSION.SDK_INT >= 29) {
                view.setTransitionAlpha(transitionAlpha);
            }
        }
    }

    private static final class SavedLayoutSize {
        View view;
        boolean savedSize;
        int width;
        int height;
        boolean savedLeftMargin;
        int leftMargin;

        void saveAndApply(View target, int targetW, int targetH, int targetLeftMargin, boolean applyMargin) {
            if (target == null) return;
            ViewGroup.LayoutParams lp = target.getLayoutParams();
            if (lp == null || targetW <= 0 || targetH <= 0) return;
            if (view != target) {
                restore();
                view = target;
            }
            if (!savedSize) {
                width = lp.width;
                height = lp.height;
                savedSize = true;
            }
            boolean changed = lp.width != targetW || lp.height != targetH;
            if (changed) {
                lp.width = targetW;
                lp.height = targetH;
            }
            if (applyMargin && lp instanceof ViewGroup.MarginLayoutParams && targetLeftMargin >= 0) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (!savedLeftMargin) {
                    leftMargin = mlp.leftMargin;
                    savedLeftMargin = true;
                }
                if (mlp.leftMargin != targetLeftMargin) {
                    mlp.leftMargin = targetLeftMargin;
                    changed = true;
                }
            }
            if (changed) {
                target.setLayoutParams(lp);
            }
        }

        void restore() {
            if (view == null || !savedSize) {
                savedSize = false;
                savedLeftMargin = false;
                view = null;
                return;
            }
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            boolean changed = false;
            if (lp != null) {
                if (lp.width != width || lp.height != height) {
                    lp.width = width;
                    lp.height = height;
                    changed = true;
                }
                if (savedLeftMargin && lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    if (mlp.leftMargin != leftMargin) {
                        mlp.leftMargin = leftMargin;
                        changed = true;
                    }
                }
                if (changed) {
                    view.setLayoutParams(lp);
                }
            }
            view.requestLayout();
            savedSize = false;
            savedLeftMargin = false;
            view = null;
        }
    }

    private static final class SavedForcedBounds {
        View view;
        boolean forced;
        int origLeft;
        int origTop;
        int origW;
        int origH;
        int forcedLeft;
        int forcedTop;
        int forcedW;
        int forcedH;

        void forceLayout(View target, int left, int top, int width, int height) {
            if (target == null || width <= 0 || height <= 0) return;
            if (forced && view != target) {
                restore();
            }
            if (!forced
                    || target.getLeft() != forcedLeft
                    || target.getTop() != forcedTop
                    || target.getWidth() != forcedW
                    || target.getHeight() != forcedH) {
                view = target;
                origLeft = target.getLeft();
                origTop = target.getTop();
                origW = target.getWidth();
                origH = target.getHeight();
            }
            if (target.getWidth() == width
                    && target.getMeasuredWidth() == width
                    && target.getHeight() == height
                    && target.getMeasuredHeight() == height
                    && target.getLeft() == left
                    && target.getTop() == top
                    && !target.isLayoutRequested()) {
                return;
            }
            if (target.getMeasuredWidth() != width
                    || target.getMeasuredHeight() != height
                    || target.isLayoutRequested()) {
                target.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            }
            target.layout(left, top, left + width, top + height);
            forced = true;
            forcedLeft = left;
            forcedTop = top;
            forcedW = width;
            forcedH = height;
        }

        void restore() {
            if (!forced || view == null) {
                forced = false;
                view = null;
                return;
            }
            if (view.getLeft() == forcedLeft
                    && view.getTop() == forcedTop
                    && view.getWidth() == forcedW
                    && view.getHeight() == forcedH
                    && origW > 0
                    && origH > 0) {
                view.measure(
                        View.MeasureSpec.makeMeasureSpec(origW, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(origH, View.MeasureSpec.EXACTLY));
                view.layout(origLeft, origTop, origLeft + origW, origTop + origH);
            }
            view.requestLayout();
            forced = false;
            view = null;
        }
    }

    private static final class SavedClockPose {
        View view;
        boolean saved;
        float tx;
        float ty;
        float scaleX;
        float scaleY;
        float pivotX;
        float pivotY;
        boolean pivotSet;

        void capture(View v) {
            if (v == null || (saved && view == v)) return;
            restore();
            view = v;
            tx = v.getTranslationX();
            ty = v.getTranslationY();
            scaleX = v.getScaleX();
            scaleY = v.getScaleY();
            pivotX = v.getPivotX();
            pivotY = v.getPivotY();
            pivotSet = v.isPivotSet();
            saved = true;
        }

        void apply(ClockTransform t) {
            if (view == null || t == null) return;
            if (view.getPivotX() != t.pivotX) view.setPivotX(t.pivotX);
            if (view.getPivotY() != t.pivotY) view.setPivotY(t.pivotY);
            if (view.getScaleX() != t.scale) view.setScaleX(t.scale);
            if (view.getScaleY() != t.scale) view.setScaleY(t.scale);
            if (view.getTranslationX() != t.translationX) view.setTranslationX(t.translationX);
            if (view.getTranslationY() != t.translationY) view.setTranslationY(t.translationY);
        }

        void restore() {
            if (!saved || view == null) {
                saved = false;
                view = null;
                return;
            }
            view.setScaleX(scaleX);
            view.setScaleY(scaleY);
            view.setTranslationX(tx);
            view.setTranslationY(ty);
            if (pivotSet) {
                view.setPivotX(pivotX);
                view.setPivotY(pivotY);
            } else {
                view.resetPivot();
            }
            view.requestLayout();
            saved = false;
            view = null;
        }
    }

    private static final class ModalSavedLayout {
        WeakReference<View> viewRef = new WeakReference<>(null);
        boolean saved;
        int width;
        int gravity;
        int leftMargin;
        int rightMargin;
    }

    // Active runtime state
    private static volatile boolean sActive;
    private static volatile Metrics sMetrics;
    private static volatile float sNotifTopLocal;
    private static volatile float sNotifBottomLocal;
    private static volatile float sEffectiveBottomLocal;
    private static volatile int sMeasuredBottomBarHeight;

    private static View sRootView;
    private static View sWindowRootView;
    private static View sNotifContainer;
    private static ViewGroup sNssl;
    private static View sClockView;
    private static View sSecondaryClockView;

    // Allow-rotate snapshot on HyperOSKeyguardRootView
    private static Class<?> sRotateFieldCls;
    private static Field sAllowRotateField;
    private static boolean sSavedAllowRotateValid;
    private static boolean sSavedAllowRotateVal;

    // StackingBottom & TopPadding snapshots
    private static boolean sSavedStackingBottomValid;
    private static float sSavedStackingBottomVal;
    private static float sLastWrittenStackingBottom = Float.NaN;
    private static WeakReference<Object> sChangedInjRef = new WeakReference<>(null);

    private static boolean sSavedTopPaddingValid;
    private static float sSavedTopPaddingVal;
    private static float sLastWrittenTopPadding = Float.NaN;
    private static WeakReference<ViewGroup> sChangedNsslRef = new WeakReference<>(null);

    // ClipBounds snapshot on NSSL
    private static boolean sSavedNsslClipValid;
    private static Rect sSavedNsslClipRect;
    private static int sLastClipW;
    private static int sLastClipH;
    private static final Rect sWorkClipRect = new Rect();

    // Layout & transform snapshots
    private static final ArrayList<SavedClip> sSavedClips = new ArrayList<>();
    private static final ArrayList<SavedSiblingAlpha> sSavedSiblings = new ArrayList<>();
    private static final ArrayList<SavedAncestorVis> sSavedClockAncestors = new ArrayList<>();
    private static View sClockAncestorTarget;
    private static final ArrayList<SavedAncestorVis> sSavedSecAncestors = new ArrayList<>();
    private static View sSecAncestorTarget;

    private static final SavedLayoutSize sContainerLayout = new SavedLayoutSize();
    private static final SavedLayoutSize sNsslLayout = new SavedLayoutSize();
    private static final SavedLayoutSize sClockLayout = new SavedLayoutSize();
    private static final SavedLayoutSize sSecClockLayout = new SavedLayoutSize();
    private static final SavedForcedBounds sContainerBounds = new SavedForcedBounds();
    private static final SavedForcedBounds sNsslBounds = new SavedForcedBounds();
    private static final SavedClockPose sClockPose = new SavedClockPose();
    private static final SavedClockPose sSecClockPose = new SavedClockPose();
    private static final ModalSavedLayout sModalSaved = new ModalSavedLayout();

    // Ink-bounds helpers & cached reflection
    private static final ArrayList<View> sLeafViews = new ArrayList<>();
    private static final RectF sWorkInkRectF = new RectF();
    private static final RectF sWorkChildRectF = new RectF();
    private static final Rect sWorkContentRect = new Rect();
    private static final Rect sWorkScratchRect = new Rect();
    private static final int[] sTmpLocA = new int[2];
    private static final int[] sTmpLocB = new int[2];

    private static Class<?> sClockContentCls;
    private static Field sFieldClockViewRect;
    private static Field sFieldTextArea;
    private static Field sFieldAnimContainer;
    private static Field sFieldSecClock;
    private static Method sMethodGetIClockView;
    private static Object sAnimContainerEnum;
    private static Object sAllViewEnum;

    static boolean isActive() {
        return sActive;
    }

    static Metrics currentMetrics() {
        return sMetrics;
    }

    static float notifTopPx() {
        return sActive ? sNotifTopLocal : 0f;
    }

    static float notifBottomPx() {
        return sActive ? sNotifBottomLocal : 0f;
    }

    static void noteBottomBarHeight(int heightPx) {
        if (heightPx >= 0) {
            sMeasuredBottomBarHeight = heightPx;
        }
    }

    /** Enters or updates HyperLight-style dual-column landscape adaptation. */
    static void update(View root, ViewGroup nssl, int measuredBarHeight) {
        if (root == null || nssl == null || root.getWidth() <= 0 || root.getHeight() <= 0) {
            restore();
            return;
        }
        sMeasuredBottomBarHeight = Math.max(0, measuredBarHeight);
        View notifContainer = LockShadeController.currentNotificationContainer();
        if (notifContainer == null) {
            ViewParent p = nssl.getParent();
            if (p instanceof View) notifContainer = (View) p;
        }
        View clockView = resolvePrimaryClockView(root);
        if (notifContainer == null || clockView == null) {
            restore();
            return;
        }
        View winRoot = root.getRootView();
        if (winRoot == null
                || nssl.getRootView() != winRoot
                || clockView.getRootView() != winRoot
                || !isDescendantOf(nssl, notifContainer)
                || !isDescendantOf(clockView, root)) {
            restore();
            return;
        }

        if (sActive && (sRootView != root || sClockView != clockView || sNssl != nssl)) {
            restore();
        }

        sActive = true;
        sRootView = root;
        sWindowRootView = winRoot;
        sNotifContainer = notifContainer;
        sNssl = nssl;
        sClockView = clockView;

        enableKeyguardAllowRotate(root);
        saveAndClearSiblingConflicts(root, clockView);
        if (clockView instanceof ViewGroup) saveClip((ViewGroup) clockView);
        saveAncestorClips(clockView, winRoot);
        saveAncestorClips(nssl, winRoot);
        applyClipSuppression();

        Metrics m = buildLiveMetrics(root, nssl, sMeasuredBottomBarHeight);
        sMetrics = m;
        HyperLightCompat.setBuiltInLandscapeInsets(true, m.width, m.safeLeft, m.safeRight);

        // Ensure notificationContainer spans the full root so NSSL can sit cleanly on its side.
        int rootOffsetInWinX = viewCoordInAncestor(root, winRoot, true);
        int rootOffsetInWinY = viewCoordInAncestor(root, winRoot, false);
        int ncLeft = notifContainer.getLeft() - (viewCoordInAncestor(notifContainer, winRoot, true) - rootOffsetInWinX);
        int ncTop = notifContainer.getTop() - (viewCoordInAncestor(notifContainer, winRoot, false) - rootOffsetInWinY);
        sContainerBounds.forceLayout(notifContainer, ncLeft, ncTop, m.width, m.height);

        // Place NSSL inside notif column [notifLeft, notifRight] with leftMargin + MATCH full height.
        int nsslOffsetX = viewCoordInAncestor(nssl, winRoot, true) - rootOffsetInWinX;
        int nsslOffsetY = viewCoordInAncestor(nssl, winRoot, false) - rootOffsetInWinY;
        int notifColW = m.notifWidth();
        int desiredLeftMargin = m.notifLeft - (nsslOffsetX - nssl.getLeft());
        sNsslLayout.saveAndApply(nssl, notifColW, m.height, desiredLeftMargin, true);
        int forcedNsslLeft = nssl.getLeft() + m.notifLeft - nsslOffsetX;
        int forcedNsslTop = nssl.getTop() - nsslOffsetY;
        sNsslBounds.forceLayout(nssl, forcedNsslLeft, forcedNsslTop, notifColW, m.height);

        // Compute NSSL-local vertical bounds & clipBounds.
        float nsslYInRoot = viewCoordInAncestor(nssl, winRoot, false) - rootOffsetInWinY;
        float topLocal = Math.max(0f, m.statusBarTop - nsslYInRoot);
        int visibleBottom = Math.max(0, Math.min(m.usableBottom - Math.round(nsslYInRoot),
                nssl.getHeight() - nssl.getPaddingBottom()));
        float botLocal = Math.max(0f, visibleBottom - m.barZoneHeight);
        sNotifTopLocal = topLocal;
        sNotifBottomLocal = botLocal;
        sEffectiveBottomLocal = Math.max(0f, Math.min(botLocal,
                Math.max(0f, nssl.getHeight() - nssl.getPaddingBottom())));

        updateNsslClipBounds(nssl, botLocal, topLocal, root.getResources().getDisplayMetrics().density);

        // Force portrait bounds onto primary + secondary clocks, measure ink bounds, and center in clock column.
        if (clockView instanceof ViewGroup) {
            sClockLayout.saveAndApply(clockView, m.portraitWidth, m.portraitHeight, 0, false);
            forceMeasurePortrait(clockView, m.portraitWidth, m.portraitHeight);
        }
        View clockAnimTarget = resolveClockAnimTarget(clockView);
        View secClockContainer = resolveSecondaryClockView(clockView);
        sSecondaryClockView = secClockContainer;
        View secClockInner = (secClockContainer instanceof ViewGroup && ((ViewGroup) secClockContainer).getChildCount() > 0)
                ? ((ViewGroup) secClockContainer).getChildAt(0)
                : null;
        if (secClockContainer != null) {
            sSecClockLayout.saveAndApply(secClockContainer, m.portraitWidth, m.portraitHeight, 0, false);
            forceMeasurePortrait(secClockContainer, m.portraitWidth, m.portraitHeight);
        }

        ensureClockAncestorsVisible(clockView, clockAnimTarget, winRoot);
        applyClockVisualTransform(root, winRoot, clockView, clockAnimTarget, secClockContainer, secClockInner, m);

        syncStackingBottom(nssl);
        syncNsslTopPadding(nssl);
        applyModalWindow(LockShadeLayout.currentModalView());
    }

    /** Recomputes metrics & reapplies StackingBottom after dynamic host notifications change. */
    static void refreshMetricsAndStacking() {
        if (!sActive || sRootView == null || sNssl == null) return;
        sMetrics = buildLiveMetrics(sRootView, sNssl, sMeasuredBottomBarHeight);
        syncStackingBottom(sNssl);
        syncNsslTopPadding(sNssl);
    }

    /** Syncs ModalWindowView into the landscape notifications column (Hook: ModalController / ModalWindowView). */
    static void applyModalWindow(View modalView) {
        if (modalView == null || !(modalView.getLayoutParams() instanceof FrameLayout.LayoutParams)) {
            return;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) modalView.getLayoutParams();
        if (sModalSaved.viewRef.get() != modalView) {
            sModalSaved.viewRef = new WeakReference<>(modalView);
            sModalSaved.saved = false;
        }
        if (!sModalSaved.saved) {
            sModalSaved.width = lp.width;
            sModalSaved.gravity = lp.gravity;
            sModalSaved.leftMargin = lp.leftMargin;
            sModalSaved.rightMargin = lp.rightMargin;
            sModalSaved.saved = true;
        }
        Metrics m = sActive ? sMetrics : null;
        if (m == null || m.notifWidth() <= 0) {
            applyModalParams(modalView, lp, sModalSaved.width, sModalSaved.gravity,
                    sModalSaved.leftMargin, sModalSaved.rightMargin);
        } else {
            applyModalParams(modalView, lp, m.notifWidth(),
                    Gravity.TOP | Gravity.LEFT, m.notifLeft, 0);
        }
    }

    /** Handles `NotificationStackScrollLayoutControllerInjectorImpl#updateStackingBottomForMiui`. */
    static void onHostStackingBottomUpdated(Object injector) {
        if (!sActive || sNssl == null || injector == null) return;
        if (injector != resolveNsslInjector(sNssl)) return;
        Float sb = LockShadeReflection.getFloat(injector, "stackingBottom");
        if (sb != null && sb != sLastWrittenStackingBottom) {
            sSavedStackingBottomVal = sb;
            sSavedStackingBottomValid = true;
        }
        syncStackingBottom(sNssl);
    }

    /** Handles `NotificationStackScrollLayout#getScrollRange` while landscape LockShade is active. */
    static Integer computeLiveScrollRange(View stack) {
        if (!sActive || stack == null || stack != sNssl) return null;
        float topPx = sNotifTopLocal;
        if (topPx <= 0f) return null;
        float sb = sNotifBottomLocal;
        Object inj = resolveNsslInjector(stack);
        if (sb <= topPx && inj != null) {
            Float injSb = LockShadeReflection.getFloat(inj, "stackingBottom");
            if (injSb != null) sb = injSb;
        }
        if (sb <= topPx) {
            sb = stack.getHeight() - stack.getPaddingBottom();
        }
        if (sEffectiveBottomLocal > sb) {
            sb = sEffectiveBottomLocal;
        }
        if (sb <= topPx) return null;

        Integer contentH = LockShadeReflection.getInt(stack, "mContentHeight");
        Integer botPad = LockShadeReflection.getInt(stack, "mBottomPadding");
        Object amb = LockShadeController.currentAmbientStateObj();
        Float topPad = amb != null ? LockShadeReflection.getFloat(amb, "mTopPadding") : null;
        if (contentH == null || botPad == null || topPad == null) return null;
        return Integer.valueOf(computeLandscapeScrollRange(contentH, topPad, botPad, sb, topPx));
    }

    /** Restores every host property, layout parameter, clip bound, and sibling mutated in landscape. */
    static void restore() {
        boolean wasActive = sActive;
        sActive = false;
        sMetrics = null;
        sNotifTopLocal = 0f;
        sNotifBottomLocal = 0f;
        sEffectiveBottomLocal = 0f;

        if (!wasActive
                && !sSavedAllowRotateValid
                && !sSavedNsslClipValid
                && !sSavedStackingBottomValid
                && !sSavedTopPaddingValid
                && !sModalSaved.saved) {
            HyperLightCompat.setBuiltInLandscapeInsets(false, 0, 0, 0);
            return;
        }

        sClockPose.restore();
        sSecClockPose.restore();

        if (sSavedNsslClipValid) {
            sSavedNsslClipValid = false;
            sLastClipW = 0;
            sLastClipH = 0;
            if (sNssl != null) {
                sNssl.setClipBounds(sSavedNsslClipRect);
            }
            sSavedNsslClipRect = null;
        }

        sContainerBounds.restore();
        sNsslBounds.restore();
        sNsslLayout.restore();
        sClockLayout.restore();
        sSecClockLayout.restore();

        // Restore modal to original params while sActive == false.
        View modal = sModalSaved.viewRef.get();
        if (modal != null && sModalSaved.saved && modal.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            applyModalParams(modal, (FrameLayout.LayoutParams) modal.getLayoutParams(),
                    sModalSaved.width, sModalSaved.gravity,
                    sModalSaved.leftMargin, sModalSaved.rightMargin);
        }
        sModalSaved.saved = false;

        for (int i = sSavedClips.size() - 1; i >= 0; i--) {
            sSavedClips.get(i).restore();
        }
        sSavedClips.clear();

        restoreClockAncestors();
        restoreSecAncestors();

        for (int i = 0; i < sSavedSiblings.size(); i++) {
            sSavedSiblings.get(i).restore();
        }
        sSavedSiblings.clear();

        if (sSavedAllowRotateValid && sAllowRotateField != null && sRootView != null) {
            try {
                sAllowRotateField.setBoolean(sRootView, sSavedAllowRotateVal);
            } catch (Throwable ignored) {
            }
        }
        sSavedAllowRotateValid = false;

        Object changedInj = sChangedInjRef.get();
        if (sSavedStackingBottomValid && changedInj != null) {
            Float cur = LockShadeReflection.getFloat(changedInj, "stackingBottom");
            if (cur != null && Math.abs(cur - sLastWrittenStackingBottom) < 1f) {
                LockShadeReflection.setFloat(changedInj, "stackingBottom", sSavedStackingBottomVal);
            }
            if (sNssl != null) {
                LockShadeReflection.callOrNull(sNssl, "requestChildrenUpdate");
            }
        }
        sSavedStackingBottomValid = false;
        sLastWrittenStackingBottom = Float.NaN;
        sChangedInjRef = new WeakReference<>(null);

        ViewGroup changedNssl = sChangedNsslRef.get();
        if (sSavedTopPaddingValid && changedNssl != null) {
            Object amb = LockShadeController.currentAmbientStateObj();
            Float curTop = amb != null ? LockShadeReflection.getFloat(amb, "mTopPadding") : null;
            if (curTop != null && Math.abs(curTop - sLastWrittenTopPadding) < 2f) {
                LockShadeReflection.callOrNull(changedNssl, "updateTopPadding",
                        sSavedTopPaddingVal, Boolean.FALSE);
            }
        }
        sSavedTopPaddingValid = false;
        sLastWrittenTopPadding = Float.NaN;
        sChangedNsslRef = new WeakReference<>(null);

        HyperLightCompat.setBuiltInLandscapeInsets(false, 0, 0, 0);

        sRootView = null;
        sWindowRootView = null;
        sNotifContainer = null;
        sNssl = null;
        sClockView = null;
        sSecondaryClockView = null;
    }

    // ------------------------------------------------------------------ Internals

    private static Metrics buildLiveMetrics(View root, ViewGroup nssl, int barH) {
        int w = root.getWidth();
        int h = root.getHeight();
        Resources res = root.getResources();
        float d = res.getDisplayMetrics().density;
        boolean isRtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

        int insetL = 0;
        int insetT = 0;
        int insetR = 0;
        int insetB = 0;
        int statusH = 0;
        WindowInsets wi = root.getRootWindowInsets();
        if (wi != null) {
            DisplayCutout dc = wi.getDisplayCutout();
            int cutL = dc != null ? dc.getSafeInsetLeft() : 0;
            int cutT = dc != null ? dc.getSafeInsetTop() : 0;
            int cutR = dc != null ? dc.getSafeInsetRight() : 0;
            int cutB = dc != null ? dc.getSafeInsetBottom() : 0;
            Insets bars = wi.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            insetL = Math.max(cutL, bars.left);
            insetT = Math.max(cutT, bars.top);
            insetR = Math.max(cutR, bars.right);
            insetB = Math.max(cutB, bars.bottom);
            statusH = wi.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
        }
        if (statusH <= 0) {
            try {
                int id = res.getIdentifier("status_bar_height", "dimen", "android");
                if (id != 0) statusH = res.getDimensionPixelSize(id);
            } catch (Throwable ignored) {
            }
        }
        int addBottom = 0;
        Object inj = resolveNsslInjector(nssl);
        if (inj != null) {
            Object addObj = LockShadeReflection.callOrNull(inj, "getAdditionalInsetBottom");
            if (addObj instanceof Number) addBottom = Math.max(0, ((Number) addObj).intValue());
        }
        return computeMetrics(
                w, h, insetL, insetT, insetR, insetB, statusH, d, addBottom, barH, isRtl);
    }

    private static void enableKeyguardAllowRotate(View root) {
        if (root == null) return;
        Class<?> cls = root.getClass();
        if (sAllowRotateField == null || sRotateFieldCls != cls) {
            sRotateFieldCls = cls;
            sAllowRotateField = LockShadeReflection.findField(cls, "isKeyguardAllowRotate");
        }
        if (sAllowRotateField != null) {
            try {
                boolean cur = sAllowRotateField.getBoolean(root);
                if (!sSavedAllowRotateValid) {
                    sSavedAllowRotateVal = cur;
                    sSavedAllowRotateValid = true;
                }
                if (!cur) {
                    sAllowRotateField.setBoolean(root, true);
                    root.setAlpha(1f);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void saveAndClearSiblingConflicts(View root, View clockView) {
        Object panel = LockShadeController.currentPanelObj();
        if (panel == null) return;
        String[] fields = {
                "keyguardBottomArea",
                "keyguardInfoLayer",
                "keyguardSignatureLayer",
                "keyguardTranslationInfo"
        };
        for (String name : fields) {
            Object obj = LockShadeReflection.getObj(panel, name);
            if (!(obj instanceof View) && "keyguardBottomArea".equals(name)) {
                Object inj = LockShadeReflection.getObj(panel, "keyguardBottomAreaInjector");
                obj = inj != null ? LockShadeReflection.getObj(inj, "mKeyguardBottomAreaView") : null;
            }
            if (!(obj instanceof View)) continue;
            View v = (View) obj;
            if (v == root || isDescendantOf(clockView, v)) continue;
            boolean alreadySaved = false;
            for (int i = 0; i < sSavedSiblings.size(); i++) {
                if (sSavedSiblings.get(i).view == v) {
                    alreadySaved = true;
                    break;
                }
            }
            if (!alreadySaved) {
                sSavedSiblings.add(new SavedSiblingAlpha(v));
            }
            if (v.getAlpha() != 0f) v.setAlpha(0f);
            if (Build.VERSION.SDK_INT >= 29 && v.getTransitionAlpha() != 0f) {
                v.setTransitionAlpha(0f);
            }
        }
    }

    private static void saveAncestorClips(View view, View stopAt) {
        ViewParent p = view.getParent();
        for (int i = 0; i < 32 && p instanceof ViewGroup; i++) {
            ViewGroup vg = (ViewGroup) p;
            saveClip(vg);
            if (vg == stopAt) break;
            p = vg.getParent();
        }
    }

    private static void saveClip(ViewGroup vg) {
        for (int i = 0; i < sSavedClips.size(); i++) {
            if (sSavedClips.get(i).vg == vg) return;
        }
        sSavedClips.add(new SavedClip(vg));
    }

    private static void applyClipSuppression() {
        for (int i = 0; i < sSavedClips.size(); i++) {
            ViewGroup vg = sSavedClips.get(i).vg;
            if (vg.getClipChildren()) vg.setClipChildren(false);
            if (vg.getClipToPadding()) vg.setClipToPadding(false);
            if (vg.getClipToOutline()) vg.setClipToOutline(false);
        }
    }

    private static void updateNsslClipBounds(
            ViewGroup nssl, float botLocal, float topLocal, float density) {
        int width = nssl.getWidth();
        float d = density > 0f ? density : 1f;
        int clipBottom = Math.round((4f * d) + botLocal);
        if (width > 0 && botLocal > topLocal && clipBottom > 0 && clipBottom < nssl.getHeight()) {
            if (!sSavedNsslClipValid) {
                Rect existing = nssl.getClipBounds();
                sSavedNsslClipRect = existing != null ? new Rect(existing) : null;
                sSavedNsslClipValid = true;
            }
            if (sLastClipW != width || sLastClipH != clipBottom || nssl.getClipBounds() == null) {
                sWorkClipRect.set(0, 0, width, clipBottom);
                nssl.setClipBounds(sWorkClipRect);
                sLastClipW = width;
                sLastClipH = clipBottom;
            }
        } else if (sSavedNsslClipValid) {
            sSavedNsslClipValid = false;
            sLastClipW = 0;
            sLastClipH = 0;
            nssl.setClipBounds(sSavedNsslClipRect);
            sSavedNsslClipRect = null;
        }
    }

    private static void forceMeasurePortrait(View v, int portW, int portH) {
        if (v == null || portW <= 0 || portH <= 0) return;
        if (v.getWidth() == portW && v.getHeight() == portH
                && v.getMeasuredWidth() == portW && v.getMeasuredHeight() == portH
                && !v.isLayoutRequested()) {
            return;
        }
        int left = v.getLeft();
        int top = v.getTop();
        v.measure(
                View.MeasureSpec.makeMeasureSpec(portW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(portH, View.MeasureSpec.EXACTLY));
        v.layout(left, top, left + portW, top + portH);
    }

    private static void ensureClockAncestorsVisible(View clockView, View target, View winRoot) {
        View cur = (target != null && isDescendantOf(target, clockView)) ? target : clockView;
        if (cur != sClockAncestorTarget) {
            restoreClockAncestors();
            sClockAncestorTarget = cur;
            for (int i = 0; i < 32 && cur != null; i++) {
                sSavedClockAncestors.add(new SavedAncestorVis(cur));
                if (cur == winRoot) break;
                ViewParent p = cur.getParent();
                cur = p instanceof View ? (View) p : null;
            }
        }
        for (int i = 0; i < sSavedClockAncestors.size(); i++) {
            View v = sSavedClockAncestors.get(i).view;
            if (v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
            if (v.getAlpha() != 1f) v.setAlpha(1f);
            if (Build.VERSION.SDK_INT >= 29 && v.getTransitionAlpha() != 1f) {
                v.setTransitionAlpha(1f);
            }
        }
    }

    private static void restoreClockAncestors() {
        for (int i = 0; i < sSavedClockAncestors.size(); i++) {
            sSavedClockAncestors.get(i).restore();
        }
        sSavedClockAncestors.clear();
        sClockAncestorTarget = null;
    }

    private static void ensureSecAncestorsVisible(View secInner, View winRoot) {
        if (secInner == null) {
            restoreSecAncestors();
            return;
        }
        if (secInner != sSecAncestorTarget) {
            restoreSecAncestors();
            sSecAncestorTarget = secInner;
            View cur = secInner;
            for (int i = 0; i < 32 && cur != null; i++) {
                sSavedSecAncestors.add(new SavedAncestorVis(cur));
                if (cur == winRoot) break;
                ViewParent p = cur.getParent();
                cur = p instanceof View ? (View) p : null;
            }
        }
        for (int i = 0; i < sSavedSecAncestors.size(); i++) {
            View v = sSavedSecAncestors.get(i).view;
            if (v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
            if (v.getAlpha() != 1f) v.setAlpha(1f);
            if (Build.VERSION.SDK_INT >= 29 && v.getTransitionAlpha() != 1f) {
                v.setTransitionAlpha(1f);
            }
        }
    }

    private static void restoreSecAncestors() {
        for (int i = 0; i < sSavedSecAncestors.size(); i++) {
            sSavedSecAncestors.get(i).restore();
        }
        sSavedSecAncestors.clear();
        sSecAncestorTarget = null;
    }

    private static void applyClockVisualTransform(
            View root,
            View winRoot,
            View clockView,
            View clockAnimTarget,
            View secClockContainer,
            View secClockInner,
            Metrics m) {
        sWorkInkRectF.setEmpty();
        boolean hasExact = computeExactClockContentBounds(clockView, clockAnimTarget, secClockContainer, secClockInner, sWorkContentRect);
        if (hasExact) {
            sWorkInkRectF.set(sWorkContentRect);
        } else {
            View scanRoot = (clockAnimTarget != null && isDescendantOf(clockAnimTarget, clockView))
                    ? clockAnimTarget : clockView;
            sLeafViews.clear();
            collectLeafViews(scanRoot, 0);
            for (int i = 0; i < sLeafViews.size(); i++) {
                View leaf = sLeafViews.get(i);
                sWorkChildRectF.set(0f, 0f, leaf.getWidth(), leaf.getHeight());
                if (sWorkChildRectF.isEmpty()) continue;
                View cur = leaf;
                for (int d = 0; d < 32; d++) {
                    if (cur == clockView) {
                        sWorkInkRectF.union(sWorkChildRectF);
                        break;
                    }
                    if (cur.getVisibility() != View.VISIBLE || cur.getAlpha() <= 0f) break;
                    ViewParent p = cur.getParent();
                    if (!(p instanceof View)) break;
                    View parent = (View) p;
                    cur.getMatrix().mapRect(sWorkChildRectF);
                    sWorkChildRectF.offset(
                            cur.getLeft() - parent.getScrollX(),
                            cur.getTop() - parent.getScrollY());
                    cur = parent;
                }
            }
        }

        if (sWorkInkRectF.isEmpty()) return;

        int clockInRootX = viewCoordInAncestor(clockView, winRoot, true)
                - viewCoordInAncestor(root, winRoot, true);
        int clockInRootY = viewCoordInAncestor(clockView, winRoot, false)
                - viewCoordInAncestor(root, winRoot, false);

        ClockTransform ct = computeClockTransform(
                sWorkInkRectF.left,
                sWorkInkRectF.top,
                sWorkInkRectF.right,
                sWorkInkRectF.bottom,
                m.clockLeft,
                m.clockTop,
                m.clockRight,
                m.clockBottom,
                clockInRootX,
                clockInRootY);

        sClockPose.capture(clockView);
        sClockPose.apply(ct);

        if (secClockContainer != null) {
            ensureSecAncestorsVisible(secClockInner, winRoot);
            sSecClockPose.capture(secClockContainer);
            sSecClockPose.apply(ct);
        } else {
            sSecClockPose.restore();
            restoreSecAncestors();
        }
    }

    private static boolean computeExactClockContentBounds(
            View clockView,
            View clockAnimTarget,
            View secClockContainer,
            View secClockInner,
            Rect outRect) {
        outRect.setEmpty();
        if (clockAnimTarget == null) return false;
        boolean ok = readClockRectInContainer(clockAnimTarget, clockView, outRect);
        if (!ok) return false;
        if (secClockContainer != null && secClockInner != null) {
            Rect secRect = new Rect();
            if (readClockRectInContainer(secClockInner, secClockContainer, secRect)) {
                outRect.union(secRect);
            }
        }
        return !outRect.isEmpty();
    }

    private static boolean readClockRectInContainer(View target, View container, Rect out) {
        out.setEmpty();
        if (target == null || container == null) return false;
        Class<?> cls = target.getClass();
        if (sClockContentCls != cls) {
            sClockContentCls = cls;
            sFieldClockViewRect = LockShadeReflection.findField(cls, "mClockViewRect");
            sFieldTextArea = LockShadeReflection.findField(cls, "mTextArea");
            sFieldAnimContainer = LockShadeReflection.findField(cls, "mAnimationContainer");
        }
        Object rectObj = sFieldClockViewRect != null ? getFieldObj(target, sFieldClockViewRect) : null;
        if (!(rectObj instanceof Rect)) return false;
        out.set((Rect) rectObj);
        if (out.isEmpty()) return false;

        Object animContObj = sFieldAnimContainer != null ? getFieldObj(target, sFieldAnimContainer) : null;
        if (animContObj instanceof View && container instanceof ViewGroup) {
            sWorkScratchRect.set(0, 0, 0, 0);
            try {
                ((ViewGroup) container).offsetDescendantRectToMyCoords((View) animContObj, sWorkScratchRect);
                out.offset(sWorkScratchRect.left, sWorkScratchRect.top);
            } catch (Throwable ignored) {
            }
        }
        Object textAreaObj = sFieldTextArea != null ? getFieldObj(target, sFieldTextArea) : null;
        if (textAreaObj instanceof View && container instanceof ViewGroup) {
            View ta = (View) textAreaObj;
            if (ta.getVisibility() == View.VISIBLE && ta.getWidth() > 0 && ta.getHeight() > 0) {
                sWorkScratchRect.set(0, 0, ta.getWidth(), ta.getHeight());
                try {
                    ((ViewGroup) container).offsetDescendantRectToMyCoords(ta, sWorkScratchRect);
                    out.union(sWorkScratchRect);
                } catch (Throwable ignored) {
                }
            }
        }
        return !out.isEmpty();
    }

    private static void syncStackingBottom(ViewGroup nssl) {
        if (!sActive || sNotifBottomLocal <= sNotifTopLocal) return;
        Object inj = resolveNsslInjector(nssl);
        if (inj == null) return;
        Float cur = LockShadeReflection.getFloat(inj, "stackingBottom");
        if (cur == null || Math.abs(cur - sNotifBottomLocal) < 0.5f) return;
        if (!sSavedStackingBottomValid) {
            sSavedStackingBottomVal = cur;
            sSavedStackingBottomValid = true;
            sChangedInjRef = new WeakReference<>(inj);
        }
        if (LockShadeReflection.setFloat(inj, "stackingBottom", sNotifBottomLocal)) {
            sLastWrittenStackingBottom = sNotifBottomLocal;
        }
    }

    private static void syncNsslTopPadding(ViewGroup nssl) {
        if (!sActive || sNotifTopLocal <= 0f) return;
        Object amb = LockShadeController.currentAmbientStateObj();
        if (amb == null) return;
        Float cur = LockShadeReflection.getFloat(amb, "mTopPadding");
        if (cur == null) return;
        if ((int) cur.floatValue() == (int) sNotifTopLocal) return;
        if (!sSavedTopPaddingValid) {
            sSavedTopPaddingVal = cur;
            sSavedTopPaddingValid = true;
            sChangedNsslRef = new WeakReference<>(nssl);
        }
        if (LockShadeReflection.callOrNull(nssl, "updateTopPadding", sNotifTopLocal, Boolean.FALSE) != null
                || Math.abs(LockShadeReflection.getFloat(amb, "mTopPadding") != null
                        ? LockShadeReflection.getFloat(amb, "mTopPadding") - sNotifTopLocal : 99f) < 2f) {
            sLastWrittenTopPadding = sNotifTopLocal;
        }
    }

    private static void applyModalParams(
            View view, FrameLayout.LayoutParams lp, int w, int gravity, int leftMargin, int rightMargin) {
        if (lp.width == w && lp.gravity == gravity
                && lp.leftMargin == leftMargin && lp.rightMargin == rightMargin) {
            return;
        }
        lp.width = w;
        lp.gravity = gravity;
        lp.leftMargin = leftMargin;
        lp.rightMargin = rightMargin;
        view.setLayoutParams(lp);
    }

    private static View resolvePrimaryClockView(View root) {
        Object panel = LockShadeController.currentPanelObj();
        Object inj = panel != null ? LockShadeReflection.getObj(panel, "keyguardClockInjector") : null;
        if (inj != null) {
            Object cv = LockShadeReflection.getObj(inj, "keyguardClockView");
            if (cv instanceof View && ((View) cv).isAttachedToWindow()) {
                return (View) cv;
            }
        }
        int id = root.getResources().getIdentifier(
                "miui_keyguard_clock_container", "id", "com.android.systemui");
        if (id != 0) {
            View v = root.findViewById(id);
            if (v != null) return v;
        }
        id = root.getResources().getIdentifier(
                "keyguard_clock_container", "id", "com.android.systemui");
        return id != 0 ? root.findViewById(id) : null;
    }

    private static View resolveSecondaryClockView(View primaryClock) {
        if (primaryClock == null) return null;
        if (sFieldSecClock == null) {
            sFieldSecClock = LockShadeReflection.findField(
                    primaryClock.getClass(), "mKeyguardSecondaryClockContainer");
        }
        Object obj = sFieldSecClock != null ? getFieldObj(primaryClock, sFieldSecClock) : null;
        return obj instanceof View ? (View) obj : null;
    }

    private static View resolveClockAnimTarget(View clockView) {
        if (clockView == null) return null;
        Object ctrl = LockShadeReflection.getObj(clockView, "mMiuiClockController");
        Object iClock = ctrl != null ? LockShadeReflection.getObj(ctrl, "mClockView") : null;
        if (iClock == null) return null;
        try {
            if (sMethodGetIClockView == null) {
                ClassLoader cl = clockView.getClass().getClassLoader();
                Class<?> viewTypeCls = LockShadeReflection.find(
                        cl, String.join(".", "com", "miui", "clock", "module", "ClockViewType"));
                if (viewTypeCls != null && viewTypeCls.isEnum()) {
                    for (Object constant : viewTypeCls.getEnumConstants()) {
                        String name = constant.toString();
                        if ("ANIMATION_CONTAINER".equals(name)) sAnimContainerEnum = constant;
                        else if ("ALL_VIEW".equals(name)) sAllViewEnum = constant;
                    }
                    sMethodGetIClockView = LockShadeReflection.findMethod(
                            iClock.getClass(), "getIClockView", viewTypeCls);
                }
            }
            if (sMethodGetIClockView != null) {
                if (sAnimContainerEnum != null) {
                    Object res = sMethodGetIClockView.invoke(iClock, sAnimContainerEnum);
                    if (res instanceof View) return (View) res;
                }
                if (sAllViewEnum != null) {
                    Object res = sMethodGetIClockView.invoke(iClock, sAllViewEnum);
                    if (res instanceof View) return (View) res;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object resolveNsslInjector(View nssl) {
        Object panel = LockShadeController.currentPanelObj();
        if (panel != null) {
            Object inj = LockShadeReflection.getObj(panel, "notificationStackScrollLayoutControllerInjector");
            if (inj != null) return inj;
        }
        Object ctrl = nssl != null ? LockShadeReflection.getObj(nssl, "mController") : null;
        return ctrl != null ? LockShadeReflection.getObj(ctrl, "mNsslControllerInjector") : null;
    }

    private static void collectLeafViews(View v, int depth) {
        if (v == null || depth > 8 || sLeafViews.size() >= 128) return;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int count = vg.getChildCount();
            if (count > 0) {
                for (int i = 0; i < count; i++) {
                    collectLeafViews(vg.getChildAt(i), depth + 1);
                }
                return;
            }
        }
        sLeafViews.add(v);
    }

    private static int viewCoordInAncestor(View child, View ancestor, boolean horizontal) {
        if (child == null) return 0;
        if (ancestor == null || isDescendantOf(child, ancestor)) {
            int coord = 0;
            View cur = child;
            for (int i = 0; i < 32 && cur != ancestor; i++) {
                coord += horizontal ? cur.getLeft() : cur.getTop();
                ViewParent p = cur.getParent();
                if (!(p instanceof View)) break;
                View pv = (View) p;
                coord -= horizontal ? pv.getScrollX() : pv.getScrollY();
                cur = pv;
            }
            return coord;
        }
        child.getLocationOnScreen(sTmpLocA);
        ancestor.getLocationOnScreen(sTmpLocB);
        return horizontal ? (sTmpLocA[0] - sTmpLocB[0]) : (sTmpLocA[1] - sTmpLocB[1]);
    }

    private static boolean isDescendantOf(View child, View ancestor) {
        if (child == null || ancestor == null) return false;
        if (child == ancestor) return true;
        View cur = child;
        for (int i = 0; i < 32; i++) {
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            if (p == ancestor) return true;
            cur = (View) p;
        }
        return false;
    }

    private static Object getFieldObj(Object target, Field f) {
        try {
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
