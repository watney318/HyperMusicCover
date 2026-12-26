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
import java.util.List;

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
 * SystemUI classes and fields, driven by built-in LockShade ({@link Settings#LOCK_SHADE}).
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
    private static volatile float sTranslationX;
    private static volatile float sTranslationY;
    private static volatile float sRootAlpha = 1f;
    private static volatile int sRootHeight;
    private static volatile int sScreenWidth;
    private static boolean sLastPushedValid;
    private static float sLastPushedTx;
    private static float sLastPushedTy;
    private static float sLastPushedAlpha;
    private static int sLastPushedHeight;
    private static float sLastPushedBackdropAlpha;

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
                List<Object> args = chain.getArgs();
                if (args != null && args.size() == 1 && args.get(0) instanceof Integer) {
                    if (chain.getThisObject() instanceof View) {
                        sNssl = new WeakReference<>((View) chain.getThisObject());
                    }
                    sNsslBarState = (Integer) args.get(0);
                }
                Object res = chain.proceed();
                if (enabled()
                        && !shouldSuppressPreDrawWatcher(
                                sBuiltInActive,
                                com.os4.musiccover.shade.LockShadeController.isActive())) {
                    reevaluate("nsslBarState=" + sNsslBarState);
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
                if (enabled()
                        && !shouldSuppressPreDrawWatcher(
                                sBuiltInActive,
                                com.os4.musiccover.shade.LockShadeController.isActive())) {
                    reevaluate("updateVisibility");
                }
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
                if (!active() || !(orig instanceof Number)) return orig;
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
        return Settings.LOCK_SHADE.on();
    }

    /** True only while built-in LockShade owns the unlocked lockscreen notification centre. */
    public static boolean isBuiltInActive() {
        return sBuiltInActive && !Main.realKeyguardLocked();
    }

    /** True only while built-in LockShade is active on an unlocked lockscreen. */
    public static boolean active() {
        return !Main.realKeyguardLocked() && sBuiltInActive;
    }

    /** True once the unlocked lockscreen shade has settled at rest (not pulling or switching). */
    public static boolean isSettledOpen() {
        return active() && isWithinSettledBounds(sTranslationX, sTranslationY);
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

    /**
     * Built-in LockShade drives frames explicitly via {@link #onBuiltInFrame}, so the legacy
     * 120Hz ViewTreeObserver PreDraw watcher must stay off whenever built-in LockShade is active.
     */
    static boolean shouldSuppressPreDrawWatcher(boolean builtInActive, boolean lockShadeActive) {
        return builtInActive || lockShadeActive;
    }

    /** Returns true when a built-in LockShade frame differs materially from the previous push. */
    static boolean shouldDispatchBuiltInFrame(
            boolean hasPrevious,
            float prevTx, float prevTy, float prevAlpha, int prevHeight, float prevBackdropAlpha,
            float tx, float ty, float alpha, int height, float backdropAlpha) {
        if (!hasPrevious) return true;
        return prevHeight != height
                || Math.abs(prevTx - tx) > 0.01f
                || Math.abs(prevTy - ty) > 0.01f
                || Math.abs(prevAlpha - alpha) > 0.0005f
                || (tx == 0f) != (prevTx == 0f)
                || (ty == 0f) != (prevTy == 0f)
                || (alpha == 0f) != (prevAlpha == 0f)
                || (alpha == 1f) != (prevAlpha == 1f)
                || shouldSyncBackdropAlpha(true, prevBackdropAlpha, backdropAlpha);
    }

    /** Returns true when built-in backdrop alpha changed enough to require a cover-alpha sync. */
    static boolean shouldSyncBackdropAlpha(
            boolean hasPrevious, float prevBackdropAlpha, float backdropAlpha) {
        if (!hasPrevious) return true;
        return Math.abs(prevBackdropAlpha - backdropAlpha) > 0.0005f
                || (backdropAlpha == 0f) != (prevBackdropAlpha == 0f)
                || (backdropAlpha == 1f) != (prevBackdropAlpha == 1f);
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
        if (active) {
            Main.main().removeCallbacks(REEVAL_TASK);
            sPostPending = false;
            stopPreDraw();
        }
        sLastPushedValid = false;
        if (sBuiltInActive == active && sActive == active) {
            if (active && root != null) readRootMetrics(root);
            return;
        }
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
        boolean hasPrev = sLastPushedValid;
        boolean needDispatch = shouldDispatchBuiltInFrame(
                hasPrev,
                sLastPushedTx, sLastPushedTy, sLastPushedAlpha, sLastPushedHeight, sLastPushedBackdropAlpha,
                tx, ty, alpha, height, backdropAlpha);
        boolean needBackdrop = shouldSyncBackdropAlpha(hasPrev, sLastPushedBackdropAlpha, backdropAlpha)
                || HyperLightBackdrop.isUsingFallbackWindow();
        sTranslationX = tx;
        sTranslationY = ty;
        sRootAlpha = alpha;
        sRootHeight = height;
        sBuiltInBackdropAlpha = backdropAlpha;
        if (!needDispatch && !needBackdrop) {
            return;
        }
        sLastPushedValid = true;
        sLastPushedTx = tx;
        sLastPushedTy = ty;
        sLastPushedAlpha = alpha;
        sLastPushedHeight = height;
        sLastPushedBackdropAlpha = backdropAlpha;
        if (needDispatch) {
            com.os4.musiccover.immersive.ImmersiveHost.onLockShadeFrame(
                    tx, ty, alpha, backdropAlpha);
        }
        if (active()) {
            if (needBackdrop) {
                HyperLightBackdrop.syncHostAlpha();
            }
            if (needDispatch && Settings.LYRIC_HDR.on()) {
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

    /** Called when built-in LockShade enters or leaves settled OPEN (syncs clipped Classic video surface). */
    public static void onBuiltInOpenPhaseChanged() {
        if (active()) {
            HyperLightBackdrop.syncVideoState();
        }
    }

    private static void scheduleReevaluate() {
        if (sPostPending) return;
        sPostPending = true;
        Main.main().post(REEVAL_TASK);
    }

    public static void reevaluate(String why) {
        if (sBuiltInActive) return;
        stopPreDraw();
        if (sActive) {
            setActive(false, why);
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
                        // Built-in LockShade renders its backdrop synchronously in SystemUI, so a
                        // short 48ms (3-4 frame) blur-resample pulse replaces the 1400ms wallpaper-IPC pump.
                        if (Main.sCoverMode) {
                            Main.startBlurSync("hyperlight-enter", 48L);
                        }
                    });
                });
            }
        } else {
            stopPreDraw();
            HyperLightBackdrop.hide(false);
            if (!enteringKeyguard) {
                Main.stopBlurSync();
            }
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
        if (shouldSuppressPreDrawWatcher(
                sBuiltInActive,
                com.os4.musiccover.shade.LockShadeController.isActive())) {
            stopPreDraw();
            return;
        }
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
        if (shouldSuppressPreDrawWatcher(
                sBuiltInActive,
                com.os4.musiccover.shade.LockShadeController.isActive())) {
            stopPreDraw();
            return;
        }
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
        int prevW = sScreenWidth;
        int prevH = sRootHeight;
        sRootHeight = root.getHeight();
        sScreenWidth = root.getResources().getDisplayMetrics().widthPixels;
        if (sActive && prevW > 0 && prevH > 0 && (prevW != sScreenWidth || prevH != sRootHeight)) {
            CoverPush.precomposeCompatAsync();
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

    /**
     * Built-in LockShade now always uses native bottom-up layout (including flat-list mode),
     * so bottom-up settle shifts and push-up holds remain active.
     */
    public static boolean isBuiltInTopAnchored() {
        return false;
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
        sLastPushedValid = false;
        sBuiltInBackdropAlpha = 1f;
        sNsslBarState = 0;
        sTranslationX = 0f;
        sTranslationY = 0f;
        sRootAlpha = 1f;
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
