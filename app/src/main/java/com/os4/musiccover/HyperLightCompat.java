package com.os4.musiccover;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import com.os4.musiccover.card.MediaCard;
import com.os4.musiccover.clock.AodColour;
import com.os4.musiccover.clock.ClockCollapse;
import com.os4.musiccover.clock.ClockGlass;
import com.os4.musiccover.cover.CoverCardLayer;
import com.os4.musiccover.cover.CoverCardStyle;
import com.os4.musiccover.cover.CoverMorphLayer;
import com.os4.musiccover.cover.CoverPush;
import com.os4.musiccover.island.LockIslands;
import com.os4.musiccover.island.MiniPlayerRuntime;
import com.os4.musiccover.lyrics.LockLyrics;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;

/**
 * Compatibility bridge for HyperLight's unlocked lockscreen-integrated notification centre
 * ("锁屏通知中心 / 通知锁屏一体").
 *
 * <p>HyperLight pulls the real {@code keyguardRootView} and lockscreen
 * {@code NotificationStackScrollLayout} down while the phone remains unlocked, intentionally
 * keeping {@code KeyguardManager.isKeyguardLocked()} and {@code StatusBarStateController} at 0,
 * setting {@code NotificationStackScrollLayout.setStatusBarState(1)} and
 * {@code KeyguardPanelViewController.interceptInvisible = true}, and hiding
 * {@code keyguard_foreground_layer}. Without bridging those native SystemUI signals, our cover,
 * clock collapse, media card restyle, lyrics, and super islands treat the phone as unlocked and
 * hide themselves.
 *
 * <p>No HyperLight obfuscated symbols are referenced here: all detection relies solely on standard
 * SystemUI classes and fields, gated behind {@link Settings#HYPERLIGHT_COMPAT}.
 */
public final class HyperLightCompat {

    private HyperLightCompat() {}

    private static final String TAG = "[MCHLCompat] ";
    private static final String CLS_NSSL =
            "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout";
    private static final String CLS_KG_PANEL =
            "com.android.keyguard.panel.KeyguardPanelViewController";
    private static final String CLS_CLOCK_INJ =
            "com.android.keyguard.injector.KeyguardClockInjector";

    /** Pixel tolerance around resting origin (0, 0) for treating the panel as settled open. */
    static final float SETTLED_SLOP_PX = 2f;

    private static volatile WeakReference<Object> sPanel;
    private static volatile WeakReference<View> sNssl;
    private static volatile WeakReference<View> sRoot;
    private static volatile int sNsslBarState;
    private static volatile boolean sActive;
    private static volatile boolean sBuiltInActive;
    private static volatile int sBuiltInEnterGen;
    private static volatile float sBuiltInBackdropAlpha = 1f;
    private static volatile boolean sLandscape;
    private static volatile float sTranslationX;
    private static volatile float sTranslationY;
    private static volatile float sRootAlpha = 1f;
    private static volatile int sRootHeight;
    private static volatile int sScreenWidth;
    private static volatile int sSafeLeft;
    private static volatile int sSafeRight;

    private static volatile Class<?> sPanelCls;
    private static volatile Field sInterceptField;
    private static volatile Field sRootField;

    private static ViewTreeObserver sPreDrawVto;
    private static ViewTreeObserver.OnPreDrawListener sPreDrawListener;
    private static boolean sPostPending;
    private static boolean sHooksInstalled;

    private static final Runnable REEVAL_TASK = () -> {
        sPostPending = false;
        reevaluate("post");
    };

    // ------------------------------------------------------------------ hooks

    public static void install(ClassLoader cl) {
        if (sHooksInstalled) return;
        sHooksInstalled = true;

        try {
            Class<?> nssl = Xp.findClass(CLS_NSSL, cl);
            Xp.hookAll("sysui.compat.nssl_bar_state", nssl, "setStatusBarState", chain -> {
                Object[] args = chain.getArgs().toArray();
                if (args.length == 1 && args[0] instanceof Integer) {
                    if (chain.getThisObject() instanceof View) {
                        sNssl = new WeakReference<>((View) chain.getThisObject());
                    }
                    sNsslBarState = (Integer) args[0];
                }
                Object res = chain.proceed();
                if (enabled()) {
                    reevaluate("nsslBarState=" + sNsslBarState);
                    if (!Main.realKeyguardLocked() && sNsslBarState == 1) {
                        ensurePreDraw();
                        scheduleReevaluate();
                    }
                }
                return res;
            });
            Xp.log(TAG + "hooked NSSL.setStatusBarState");
        } catch (Throwable t) {
            Xp.w(TAG + "NSSL.setStatusBarState hook unavailable: " + t);
        }

        try {
            Class<?> panelCls = Xp.findClass(CLS_KG_PANEL, cl);
            Xp.hookAllConstructors("sysui.compat.kg_panel_ctor", panelCls, chain -> {
                Object res = chain.proceed();
                noteKeyguardPanel(chain.getThisObject());
                return res;
            });
            Xp.hookAll("sysui.compat.kg_panel_vis", panelCls, "updateVisibility", chain -> {
                noteKeyguardPanel(chain.getThisObject());
                Object res = chain.proceed();
                if (enabled()) reevaluate("updateVisibility");
                return res;
            });
            Xp.log(TAG + "hooked KeyguardPanelViewController");
        } catch (Throwable t) {
            Xp.w(TAG + "KeyguardPanelViewController hook unavailable: " + t);
        }

        try {
            Class<?> clockInj = Xp.findClass(CLS_CLOCK_INJ, cl);
            Xp.hookAll("sysui.compat.clock_bottom", clockInj, "getClockBottom", chain -> {
                Object orig = chain.proceed();
                if (!active() || isLandscape() || !(orig instanceof Number)) return orig;
                float cardBottom = CoverCardLayer.drawnBottomPx();
                if (Float.isNaN(cardBottom)) return orig;
                float origVal = ((Number) orig).floatValue();
                if (cardBottom <= origVal) return orig;
                if (orig instanceof Integer) return Math.round(cardBottom);
                if (orig instanceof Float) return cardBottom;
                return orig;
            });
            Xp.log(TAG + "hooked KeyguardClockInjector.getClockBottom");
        } catch (Throwable t) {
            Xp.w(TAG + "KeyguardClockInjector.getClockBottom hook unavailable: " + t);
        }
    }

    /** Records the host's KeyguardPanelViewController instance whenever any hook observes it. */
    public static void noteKeyguardPanel(Object panel) {
        if (panel == null) return;
        WeakReference<Object> ref = sPanel;
        if (ref == null || ref.get() != panel) {
            sPanel = new WeakReference<>(panel);
        }
        resolvePanelFields(panel.getClass());
        View root = readPanelRoot(panel);
        if (root != null) {
            WeakReference<View> rRef = sRoot;
            if (rRef == null || rRef.get() != root) {
                sRoot = new WeakReference<>(root);
            }
        }
    }

    // ------------------------------------------------------------------ public state

    public static boolean enabled() {
        return Settings.HYPERLIGHT_COMPAT.on() || Settings.LOCK_SHADE.on();
    }

    /** True only while built-in LockShade owns the unlocked lockscreen notification centre. */
    public static boolean isBuiltInActive() {
        return sBuiltInActive && !Main.realKeyguardLocked();
    }

    /** True only while compat (external or built-in) is active on an unlocked lockscreen. */
    public static boolean active() {
        return !Main.realKeyguardLocked()
                && (sBuiltInActive || (Settings.HYPERLIGHT_COMPAT.on() && sActive));
    }

    /** True once the unlocked lockscreen shade has settled at rest (not pulling or switching). */
    public static boolean isSettledOpen() {
        return active() && isWithinSettledBounds(sTranslationX, sTranslationY);
    }

    /** True while active in landscape orientation (HyperLight splits clock left / notifs right). */
    public static boolean isLandscape() {
        return active() && sLandscape;
    }

    public static float rootTranslationX() {
        return active() ? sTranslationX : 0f;
    }

    public static float rootTranslationY() {
        return active() ? sTranslationY : 0f;
    }

    public static float rootAlpha() {
        return active() ? sRootAlpha : 1f;
    }

    /** Fade alpha (0..1) matching HyperLight's pull-down backdrop reveal over progress 0.5..1.0. */
    public static float backdropAlpha() {
        if (!active()) return 1f;
        return sBuiltInActive ? sBuiltInBackdropAlpha : pullFadeAlpha(sTranslationY, sRootHeight);
    }

    static int rootHeight() {
        return sRootHeight;
    }

    /** True while the independent compat backdrop holds or is crossfading [b]. */
    public static boolean holdsCompatBitmap(Bitmap b) {
        return HyperLightBackdrop.holdsBitmap(b);
    }

    public static View keyguardRootView() {
        WeakReference<View> ref = sRoot;
        View v = ref == null ? null : ref.get();
        if (v != null && v.isAttachedToWindow()) return v;
        Object panel = currentPanel();
        if (panel != null) {
            v = readPanelRoot(panel);
            if (v != null) {
                sRoot = new WeakReference<>(v);
                return v;
            }
        }
        v = findKeyguardRootFromContainer();
        if (v != null) sRoot = new WeakReference<>(v);
        return v;
    }

    /** Updates safe horizontal insets from built-in LockShade landscape geometry. */
    public static void setBuiltInLandscapeInsets(
            boolean landscape, int screenWidth, int safeLeft, int safeRight) {
        if (!sBuiltInActive && !landscape) return;
        sLandscape = landscape;
        if (landscape) {
            if (screenWidth > 0) sScreenWidth = screenWidth;
            sSafeLeft = Math.max(0, safeLeft);
            sSafeRight = Math.max(0, safeRight);
        } else {
            sSafeLeft = 0;
            sSafeRight = 0;
        }
    }

    /** Left-half safe bounds `[left, right]` in screen pixels when active in landscape. */
    public static int[] landscapeLeftColumn() {
        int sw = sScreenWidth > 0 ? sScreenWidth : Main.screenWidth();
        return landscapeLeftBounds(sw, sSafeLeft, sSafeRight);
    }

    // ------------------------------------------------------------------ pure testable logic

    static boolean computeActive(boolean compatEnabled, boolean realLocked,
                                 boolean hasPanel, boolean interceptInvisible,
                                 int nsslBarState, boolean rootShown) {
        if (!compatEnabled || realLocked) return false;
        if (hasPanel) return interceptInvisible;
        return nsslBarState == 1 && rootShown;
    }

    static boolean isWithinSettledBounds(float tx, float ty) {
        return Math.abs(tx) < SETTLED_SLOP_PX && Math.abs(ty) < SETTLED_SLOP_PX;
    }

    /**
     * Matches HyperLight's wallpaper fade-in curve (progress 0.5 -> 1.0) so its rounded-corner
     * glass/blur pull-down curtain remains translucent through the first half of the pull.
     */
    static float pullFadeAlpha(float translationY, int rootHeight) {
        if (rootHeight <= 0) return Math.abs(translationY) < SETTLED_SLOP_PX ? 1f : 0f;
        float progress = clamp01(1f + translationY / rootHeight);
        return clamp01((progress - 0.5f) / 0.5f);
    }

    static boolean isCoverBackdropWanted(boolean compatActive, boolean coverMode,
                                         boolean keepsWallpaper, boolean videoWallpaper) {
        return compatActive && coverMode && !keepsWallpaper;
    }

    static int[] landscapeLeftBounds(int screenWidth, int safeLeft, int safeRight) {
        int w = Math.max(0, screenWidth);
        int left = Math.max(0, Math.min(safeLeft, w));
        int right = Math.max(left, w - Math.max(0, safeRight));
        int mid = (left + right) / 2;
        return new int[]{left, mid};
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    // ------------------------------------------------------------------ evaluation & transitions

    public static void onSettingChanged(boolean on) {
        if (!on) {
            if (sBuiltInActive) return;
            stopPreDraw();
            if (sActive) setActive(false, "setting-off");
            else HyperLightBackdrop.hide(false);
            CoverPush.retireCompat();
            return;
        }
        com.os4.musiccover.shade.LockShadeController.setEnabled(false);
        CoverPush.precomposeCompatAsync();
        reevaluate("setting-on");
    }

    /** Called by the built-in LockShade state machine when entering or leaving unlocked lockshade. */
    public static void onBuiltInState(
            boolean active, View root, View nssl, boolean landscape, Object panel) {
        onBuiltInState(active, root, nssl, landscape, panel, false);
    }

    /** Called by the built-in LockShade state machine, preserving keyguard transition intent. */
    public static void onBuiltInState(
            boolean active, View root, View nssl, boolean landscape, Object panel,
            boolean enteringKeyguard) {
        if (panel != null) noteKeyguardPanel(panel);
        if (nssl != null) sNssl = new WeakReference<>(nssl);
        if (root != null) sRoot = new WeakReference<>(root);
        sLandscape = landscape;
        if (sBuiltInActive == active && sActive == active) return;
        sBuiltInActive = active;
        if (active) {
            if (root != null) readRootMetrics(root);
        } else {
            sBuiltInBackdropAlpha = 1f;
            sTranslationX = 0f;
            sTranslationY = 0f;
            sRootAlpha = 1f;
        }
        com.os4.musiccover.immersive.ImmersiveHost.onLockShadeState(active, enteringKeyguard);
        if (active != sActive) {
            String reason = active ? "lockshade" : (enteringKeyguard ? "lockshade-keyguard" : "lockshade-exit");
            setActive(active, reason, enteringKeyguard);
        }
    }

    /** Pushes per-frame LockShade transforms to downstream cover/card/lyrics layers. */
    public static void onBuiltInFrame(
            float tx, float ty, float alpha, int height, float backdropAlpha) {
        sTranslationX = tx;
        sTranslationY = ty;
        sRootAlpha = alpha;
        sRootHeight = height;
        sBuiltInBackdropAlpha = backdropAlpha;
        com.os4.musiccover.immersive.ImmersiveHost.onLockShadeFrame(
                tx, ty, alpha, backdropAlpha);
        if (active()) {
            HyperLightBackdrop.syncHostAlpha();
            if (Settings.LYRIC_HDR.on()) {
                LockLyrics.syncCompatWindow();
            }
        }
    }

    public static void onRealKeyguardChanged(boolean realLocked) {
        if (realLocked) {
            com.os4.musiccover.shade.LockShadeController.onRealKeyguardShown("real-keyguard");
            sBuiltInActive = false;
            stopPreDraw();
            if (sActive) setActive(false, "real-keyguard", true);
            else HyperLightBackdrop.hide(false);
            return;
        }
        reevaluate("real-unlocked");
    }

    public static void onCoverUpdated() {
        if (active()) {
            syncCompatCover(true);
            ClockGlass.applyGlassBrightness();
            if (Main.sCoverMode) AodColour.recolorClock();
        } else {
            HyperLightBackdrop.hide(false);
        }
    }

    private static void scheduleReevaluate() {
        if (sPostPending) return;
        sPostPending = true;
        Main.main().post(REEVAL_TASK);
    }

    public static void reevaluate(String why) {
        if (sBuiltInActive) return;
        boolean compatOn = Settings.HYPERLIGHT_COMPAT.on();
        boolean realLocked = Main.realKeyguardLocked();
        Object panel = currentPanel();
        boolean hasPanel = panel != null && sInterceptField != null;
        boolean intercept = hasPanel && readInterceptInvisible(panel);
        View root = keyguardRootView();
        boolean rootShown = root != null && root.isShown();

        if (!realLocked && compatOn && (intercept || sNsslBarState == 1 || sActive)) {
            ensurePreDraw();
        } else {
            stopPreDraw();
        }

        if (root != null) readRootMetrics(root);

        boolean next = computeActive(compatOn, realLocked, hasPanel, intercept, sNsslBarState, rootShown);
        if (next != sActive) {
            setActive(next, why);
        } else if (next) {
            syncCompatCover(false);
        }
    }

    private static void setActive(boolean now, String why) {
        setActive(now, why, false);
    }

    private static void setActive(boolean now, String why, boolean enteringKeyguard) {
        sActive = now;
        final int enterGen = ++sBuiltInEnterGen;
        Xp.log(TAG + (now ? "entered" : "exited") + " (" + why + ")");
        if (now) {
            if (!sBuiltInActive) ensurePreDraw();
            CoverPush.precomposeCompatAsync();
            LockLyrics.clearLeavingForCompat();
            if (Main.clockHeld()) {
                ClockCollapse.enter(false, false, "hyperlight-nc");
            }
            syncCompatCover(false);
            if (!sBuiltInActive) {
                if (Main.sCoverMode && Settings.COVER_STYLE.get().mode == CoverCardStyle.CARD) {
                    ViewGroup bg = CoverPush.coverLayer();
                    if (bg != null) {
                        CoverCardLayer.attach(bg);
                        CoverCardLayer.style(Settings.COVER_STYLE.get());
                        CoverCardLayer.playback(Main.sCoverCardPlaying);
                    }
                }
                ClockGlass.applyGlassBrightness();
                if (Main.sCoverMode) AodColour.recolorClock();
                CoverCardLayer.refresh();
                MediaCard.applyMediaCard();
                LockLyrics.attach();
                LockLyrics.refresh();
                LockIslands.INSTANCE.invalidate("hyperlight-enter");
                MiniPlayerRuntime.refresh();
                Main.startBlurSync("hyperlight-enter");
            } else {
                // Split secondary subsystem refreshes across the next two animation frames so
                // pull-down and CC -> NC switch frame 0 stays comfortably inside 8.3ms.
                Gen.post(() -> {
                    if (!Gen.live() || !sBuiltInActive || !sActive || sBuiltInEnterGen != enterGen) return;
                    if (Main.sCoverMode && Settings.COVER_STYLE.get().mode == CoverCardStyle.CARD) {
                        ViewGroup bg = CoverPush.coverLayer();
                        if (bg != null) {
                            CoverCardLayer.attach(bg);
                            CoverCardLayer.style(Settings.COVER_STYLE.get());
                            CoverCardLayer.playback(Main.sCoverCardPlaying);
                        }
                    }
                    ClockGlass.applyGlassBrightness();
                    if (Main.sCoverMode) AodColour.recolorClock();
                    CoverCardLayer.refresh();
                    LockIslands.INSTANCE.invalidate("hyperlight-enter");
                    MiniPlayerRuntime.onBuiltInShadeMaterialChanged();
                    Gen.post(() -> {
                        if (!Gen.live() || !sBuiltInActive || !sActive || sBuiltInEnterGen != enterGen) return;
                        MediaCard.applyMediaCard();
                        LockLyrics.attach();
                        LockLyrics.refresh();
                        Main.startBlurSync("hyperlight-enter");
                    });
                });
            }
        } else {
            stopPreDraw();
            HyperLightBackdrop.hide(false);
            LockLyrics.onCompatExited();
            if (!Main.realKeyguardLocked() && !enteringKeyguard) {
                ClockCollapse.release("hyperlight-nc-exit");
                CoverCardLayer.hideNow();
                CoverMorphLayer.cancel();
                MediaCard.applyMediaCard();
                ClockGlass.applyGlassBrightness();
                LockLyrics.refresh();
            }
            LockIslands.INSTANCE.onCompatExited();
            MiniPlayerRuntime.onBuiltInShadeMaterialChanged();
            MiniPlayerRuntime.checkStackFloor();
            Gen.postDelayed(MiniPlayerRuntime::checkStackFloor, 120L);
        }
    }

    // ------------------------------------------------------------------ pre-draw watcher

    private static void ensurePreDraw() {
        View root = keyguardRootView();
        if (root == null || !root.isAttachedToWindow()) return;
        ViewTreeObserver vto = root.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) return;
        if (sPreDrawVto == vto && sPreDrawListener != null) return;
        stopPreDraw();
        sPreDrawListener = () -> {
            onPreDrawTick(root);
            return true;
        };
        sPreDrawVto = vto;
        Gen.preDraw(vto, sPreDrawListener);
    }

    private static void stopPreDraw() {
        if (sPreDrawVto != null && sPreDrawListener != null && sPreDrawVto.isAlive()) {
            Gen.unpreDraw(sPreDrawVto, sPreDrawListener);
        }
        sPreDrawVto = null;
        sPreDrawListener = null;
    }

    private static void onPreDrawTick(View root) {
        if (!enabled() || Main.realKeyguardLocked()) {
            if (sActive) setActive(false, "predraw-guard");
            else stopPreDraw();
            return;
        }
        Object panel = currentPanel();
        boolean hasPanel = panel != null && sInterceptField != null;
        boolean intercept = hasPanel && readInterceptInvisible(panel);
        readRootMetrics(root);
        boolean next = computeActive(true, false, hasPanel, intercept, sNsslBarState, root.isShown());
        if (next != sActive) {
            setActive(next, "predraw");
            return;
        }
        if (!next) {
            if (sNsslBarState != 1 && !intercept) stopPreDraw();
            return;
        }
        HyperLightBackdrop.syncHostAlpha();
        if (Settings.LYRIC_HDR.on()) {
            LockLyrics.syncCompatWindow();
        }
    }

    private static void readRootMetrics(View root) {
        sTranslationX = root.getTranslationX();
        sTranslationY = root.getTranslationY();
        sRootAlpha = root.getAlpha() * root.getTransitionAlpha();
        sRootHeight = root.getHeight();
        sScreenWidth = root.getResources().getDisplayMetrics().widthPixels;
        boolean prevLandscape = sLandscape;
        sLandscape = root.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        android.view.WindowInsets insets = root.getRootWindowInsets();
        if (insets != null) {
            android.view.DisplayCutout cutout = insets.getDisplayCutout();
            android.graphics.Insets sys = insets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.statusBars()
                            | android.view.WindowInsets.Type.navigationBars());
            int cutL = cutout != null ? cutout.getSafeInsetLeft() : 0;
            int cutR = cutout != null ? cutout.getSafeInsetRight() : 0;
            sSafeLeft = Math.max(cutL, sys.left);
            sSafeRight = Math.max(cutR, sys.right);
        }
        if (sActive && prevLandscape != sLandscape) {
            CoverCardLayer.refresh();
            LockLyrics.refresh();
        }
    }

    // ------------------------------------------------------------------ compat cover layer

    static void syncCompatCover(boolean animate) {
        if (!isCoverBackdropWanted(active(), Main.sCoverMode, Main.keepsWallpaper(), Main.sVideoWallpaper)) {
            HyperLightBackdrop.hide(animate);
            return;
        }
        boolean frosted = LockLyrics.blurWanted();
        Bitmap target = CoverPush.compatCoverBitmap(frosted);
        if (target == null || target.isRecycled()) {
            if (!Main.sCoverMode) HyperLightBackdrop.hide(animate);
            return;
        }
        HyperLightBackdrop.show(target, CoverPush.compatArtPrint(), frosted, animate);
    }

    // ------------------------------------------------------------------ reflection & lifecycle

    private static Object currentPanel() {
        WeakReference<Object> ref = sPanel;
        return ref == null ? null : ref.get();
    }

    private static void resolvePanelFields(Class<?> cls) {
        if (sPanelCls == cls) return;
        sPanelCls = cls;
        sInterceptField = findField(cls, "interceptInvisible");
        sRootField = findField(cls, "keyguardRootView");
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static boolean readInterceptInvisible(Object panel) {
        Field f = sInterceptField;
        if (panel == null || f == null) return false;
        try {
            return f.getBoolean(panel);
        } catch (Throwable t) {
            return false;
        }
    }

    private static View readPanelRoot(Object panel) {
        Field f = sRootField;
        if (panel == null || f == null) return null;
        try {
            Object v = f.get(panel);
            return v instanceof View ? (View) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static View findKeyguardRootFromContainer() {
        View c = Main.sContainer;
        if (c == null) return null;
        int id = c.getResources().getIdentifier("keyguard_root_view", "id", "com.android.systemui");
        if (id == 0) return null;
        for (Object p = c; p instanceof View; p = ((View) p).getParent()) {
            if (((View) p).getId() == id) return (View) p;
        }
        return null;
    }

    /** Host references preserved across hot reload so unlocked compat keeps working at once. */
    public static boolean isBuiltInTopAnchored() {
        return sBuiltInActive
                && (com.os4.musiccover.shade.LockShadeLayout.isPortraitNoSinkActive()
                || com.os4.musiccover.shade.LockShadeLayout.isLandscapeDualColumn());
    }

    public static Object[] save() {
        WeakReference<View> nRef = sNssl;
        return new Object[]{currentPanel(), nRef == null ? null : nRef.get(), keyguardRootView()};
    }

    public static void adopt(Object[] saved) {
        if (saved == null) return;
        if (saved.length > 0 && saved[0] != null) noteKeyguardPanel(saved[0]);
        if (saved.length > 1 && saved[1] instanceof View) sNssl = new WeakReference<>((View) saved[1]);
        if (saved.length > 2 && saved[2] instanceof View) sRoot = new WeakReference<>((View) saved[2]);
        if (enabled()) reevaluate("adopt");
    }

    public static void retire() {
        Main.main().removeCallbacks(REEVAL_TASK);
        sPostPending = false;
        stopPreDraw();
        if (sActive) {
            setActive(false, "retire");
        } else {
            HyperLightBackdrop.hide(false);
        }
        HyperLightBackdrop.retire();
        sBuiltInActive = false;
        sBuiltInBackdropAlpha = 1f;
        sNsslBarState = 0;
        sTranslationX = 0f;
        sTranslationY = 0f;
        sRootAlpha = 1f;
        sLandscape = false;
    }

    public static String describe() {
        Object panel = currentPanel();
        boolean hasPanel = panel != null && sInterceptField != null;
        boolean intercept = hasPanel && readInterceptInvisible(panel);
        View root = keyguardRootView();
        return "enabled=" + enabled()
                + " builtIn=" + sBuiltInActive
                + " active=" + active()
                + " rawActive=" + sActive
                + " settled=" + isSettledOpen()
                + " landscape=" + sLandscape
                + " realLocked=" + Main.realKeyguardLocked()
                + " hasPanel=" + hasPanel
                + " interceptInvisible=" + intercept
                + " nsslBarState=" + sNsslBarState
                + " root=" + (root == null ? "null" : "shown=" + root.isShown()
                        + " tx=" + (int) sTranslationX + " ty=" + (int) sTranslationY
                        + " h=" + sRootHeight)
                + " backdrop=" + HyperLightBackdrop.describe();
    }
}
