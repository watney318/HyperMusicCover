package com.os4.musiccover;

import android.animation.ValueAnimator;
import android.app.WallpaperInfo;
import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.util.SparseArray;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Compatibility bridge and live wallpaper detection for HyperPoster super wallpaper.
 *
 * <p>Handles three responsibilities when {@link #isCompatEnabled()} is active:
 * <ol>
 *   <li>Detects whether {@code com.hyper.poster} is currently active as the lockscreen or system
 *       super wallpaper and keeps {@link Settings#HYPERPOSTER_COMPAT} synchronized on boot and
 *       wallpaper changes.</li>
 *   <li>Enforces music lockscreen visual priority by yielding HyperPoster's foreground depth
 *       {@code TextureView} ({@link #TAG_FOREGROUND_VIEW}) while music cover mode is active, and
 *       cleanly restoring it when music cover exits or the compat switch is turned off.</li>
 *   <li>Restores the static-wallpaper-style pull-up unlock zoom &amp; blur animation on
 *       {@link Main#sCover} by mirroring {@code MiuiKeyguardWallPaperManager.updateKeyguardWallpaperRatio}.</li>
 * </ol>
 */
public final class HyperPosterCompat {

    private static final String TAG = "[MCHPCompat] ";

    public static final String PACKAGE_NAME = "com.hyper.poster";
    public static final String WALLPAPER_SERVICE_CLASS =
            "com.hyper.poster.wallpaper.HyperPosterWallpaperService";
    public static final String BRIDGE_SERVICE_CLASS =
            "com.hyper.poster.ipc.HyperPosterBridgeService";
    public static final String BRIDGE_ACTION = "com.hyper.poster.action.BIND_BRIDGE";
    private static final String BRIDGE_DESCRIPTOR = "com.hyper.poster.ipc.IHyperPosterBridge";
    /** Matches the 10th method in IHyperPosterBridge.aidl: setMusicCoverOverride(boolean, ParcelFileDescriptor). */
    static final int TX_SET_MUSIC_COVER_OVERRIDE = IBinder.FIRST_CALL_TRANSACTION + 9;
    /** Matches the 11th method in IHyperPosterBridge.aidl: setLockShadeSurface(Surface, int, int). */
    static final int TX_SET_LOCK_SHADE_SURFACE = IBinder.FIRST_CALL_TRANSACTION + 10;
    /** Matches the 12th method in IHyperPosterBridge.aidl: onLockShadeProgress(boolean, float, boolean). */
    static final int TX_ON_LOCK_SHADE_PROGRESS = IBinder.FIRST_CALL_TRANSACTION + 11;
    /** Matches the 13th method in IHyperPosterBridge.aidl: onLockShadeSurfaceVisibility(int). */
    static final int TX_ON_LOCK_SHADE_SURFACE_VISIBILITY = IBinder.FIRST_CALL_TRANSACTION + 12;
    public static final int SHADE_VIS_HIDDEN = 0;
    public static final int SHADE_VIS_BLENDING = 1;
    public static final int SHADE_VIS_OPAQUE = 2;
    public static final String TAG_FOREGROUND_VIEW = "hyperposter_fg_surface";

    private static final String CLS_KG_WP_MGR =
            "com.android.keyguard.wallpaper.MiuiKeyguardWallPaperManager";
    private static final String CLS_SHADE_EXPANSION =
            "com.android.systemui.shade.ShadeExpansionStateManager";
    private static final String CLS_NOTIF_PANEL =
            "com.android.systemui.shade.NotificationPanelViewController";

    /** Pull-up unlock blur target matching HyperOS static lockscreen wallpaper feel (blur only, no zoom). */
    static final float UNLOCK_MAX_BLUR_DP = 24f;
    private static final int BLUR_CACHE_MAX = 40;

    private static volatile Context sAppContext;
    private static volatile boolean sSuperWallpaperActive;
    private static volatile boolean sHooksInstalled;

    /** Foreground depth view yield state so we always restore what we hid. */
    private static volatile boolean sFgYielded;
    private static volatile WeakReference<View> sFgViewRef;

    /** Pull-up unlock animation state driven by ShadeExpansionStateManager & MiuiKeyguardWallPaperManager. */
    private static volatile float sUnlockRatio;
    private static volatile boolean sBouncerShowing;
    private static ValueAnimator sUnlockAnim;
    private static int sLastUnlockBlurPx;
    private static final SparseArray<RenderEffect> sBlurCache = new SparseArray<>();

    /** Lightweight decoupled Binder client to HyperPosterBridgeService. */
    private static final Object sBridgeLock = new Object();
    private static volatile IBinder sBridgeBinder;
    private static volatile boolean sBridgeBound;
    private static volatile boolean sCoverPushedToBridge;
    private static volatile Bitmap sPendingBridgeCover;
    private static volatile long sBridgePushSeq;

    /** Unlocked LockShade live super-wallpaper surface & deduplicated progress state. */
    private static volatile Surface sShadeSurface;
    private static volatile int sShadeSurfaceW;
    private static volatile int sShadeSurfaceH;
    private static volatile boolean sLastShadeActive;
    private static volatile float sLastShadeProgress = -1f;
    private static volatile boolean sLastShadeSettledOpen;
    private static volatile int sLastShadeVisMode = -1;

    private static final ServiceConnection sBridgeConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            sBridgeBinder = service;
            Xp.log(TAG + "bridge connected");
            final Bitmap pending = sPendingBridgeCover;
            if (isCompatEnabled() && Main.sCoverMode && pending != null && !pending.isRecycled()) {
                pushCoverToWallpaper(pending);
            } else {
                clearCoverFromWallpaper();
            }
            final Surface shadeSurf = sShadeSurface;
            final int sw = sShadeSurfaceW;
            final int sh = sShadeSurfaceH;
            if (isCompatEnabled() && shadeSurf != null && shadeSurf.isValid() && sw > 0 && sh > 0) {
                sendBridgeLockShadeSurface(service, shadeSurf, sw, sh);
                if (sLastShadeVisMode >= 0) {
                    sendBridgeLockShadeSurfaceVisibility(service, sLastShadeVisMode);
                }
                if (sLastShadeActive) {
                    sendBridgeLockShadeProgress(service, true, sLastShadeProgress, sLastShadeSettledOpen);
                }
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            sBridgeBinder = null;
            sCoverPushedToBridge = false;
            Xp.log(TAG + "bridge disconnected");
        }

        @Override
        public void onBindingDied(ComponentName name) {
            sBridgeBinder = null;
            sCoverPushedToBridge = false;
            sBridgeBound = false;
            Xp.log(TAG + "bridge binding died");
        }
    };

    private HyperPosterCompat() {}

    // ================================================================ pure testable helpers

    /** Pure matcher shared by runtime detection and unit tests. */
    static boolean matchesPackage(String packageName) {
        return PACKAGE_NAME.equals(packageName);
    }

    static float clamp01(float v) {
        if (!Float.isFinite(v) || v <= 0f) return 0f;
        return Math.min(1f, v);
    }

    /**
     * Pull-up unlock scale factor. Static HyperOS lockscreen wallpapers blur without zooming on
     * pull-up, so this intentionally stays at 1.0f.
     */
    public static float unlockScaleForRatio(float ratio) {
        return 1f;
    }

    /** Quantized integer blur radius (px) for a pull-up unlock ratio in [0, 1]. */
    public static int unlockBlurPxForRatio(float ratio, float density) {
        float r = clamp01(ratio);
        if (r <= 0.01f || !Float.isFinite(density) || density <= 0f) return 0;
        int px = Math.round(UNLOCK_MAX_BLUR_DP * density * r);
        return Math.max(0, px);
    }

    /**
     * Pure policy check: whether unlocked LockShade should render the live HyperPoster super
     * wallpaper directly instead of a static system wallpaper preview.
     */
    public static boolean shouldUseSuperWallpaperForLockShade(
            int bgSource, boolean compatEnabled, boolean bridgeConnected) {
        return bgSource == com.os4.musiccover.shade.LockShadeConfig.BG_SYSTEM
                && compatEnabled
                && bridgeConnected;
    }

    /** Maps LockShade pull progress [0 = closed/desktop, 1 = open/locked] to HyperPoster unlockRatio. */
    public static float lockShadeUnlockRatioForProgress(float progress) {
        return clamp01(1f - clamp01(progress));
    }

    /**
     * Pure policy helper mapping LockShade super-wallpaper TextureView state to the coarse
     * visibility mode reported to {@code DualSurfaceRenderer}:
     * <ul>
     *   <li>{@link #SHADE_VIS_HIDDEN}: inactive, or primed with {@code fade <= 0.001f}</li>
     *   <li>{@link #SHADE_VIS_BLENDING}: awaiting first prime frame, or fading {@code 0 < fade < 1}</li>
     *   <li>{@link #SHADE_VIS_OPAQUE}: primed and fully opaque ({@code fade >= 0.999f})</li>
     * </ul>
     */
    public static int resolveLockShadeSurfaceVisibility(
            boolean superActive, boolean superReady, float fade) {
        if (!superActive) return SHADE_VIS_HIDDEN;
        if (!superReady) return SHADE_VIS_BLENDING;
        float a = clamp01(fade);
        if (a <= 0.001f) return SHADE_VIS_HIDDEN;
        if (a >= 0.999f) return SHADE_VIS_OPAQUE;
        return SHADE_VIS_BLENDING;
    }

    // ================================================================ detection & lifecycle

    /**
     * Queries {@link WallpaperManager} for whether HyperPoster is active on lock or system slot.
     * Safe to call from SystemUI.
     */
    public static boolean detectSuperWallpaperActive(Context ctx) {
        if (ctx == null) return false;
        try {
            WallpaperManager wm = WallpaperManager.getInstance(ctx);
            if (wm == null) return false;
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    WallpaperInfo lockInfo = wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK);
                    if (lockInfo != null && matchesPackage(lockInfo.getPackageName())) {
                        return true;
                    }
                } catch (Throwable ignored) {
                    // Fall through to system wallpaper slot.
                }
            }
            WallpaperInfo sysInfo = wm.getWallpaperInfo();
            return sysInfo != null && matchesPackage(sysInfo.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** Called on SystemUI boot off the main thread to seed detection and auto-sync the switch. */
    public static void onBoot(Context ctx) {
        if (ctx == null) return;
        sAppContext = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (syncFromWallpaper(sAppContext, "boot") || isCompatEnabled()) {
            ensureBridgeBound();
        }
    }

    /** Called when MIUI reports a system/lockscreen wallpaper change. */
    public static void onSystemWallpaperChanged() {
        final Context ctx = sAppContext != null ? sAppContext : Main.appContext();
        if (ctx == null) return;
        Main.worker().post(() -> syncFromWallpaper(ctx, "wallpaper_changed"));
    }

    /**
     * Refreshes the cached active state and synchronizes {@link Settings#HYPERPOSTER_COMPAT} to
     * match whether HyperPoster super wallpaper is enabled.
     */
    public static boolean syncFromWallpaper(Context ctx, String reason) {
        boolean active = detectSuperWallpaperActive(ctx);
        boolean prevActive = sSuperWallpaperActive;
        sSuperWallpaperActive = active;
        boolean prevSwitch = Settings.HYPERPOSTER_COMPAT.on();
        if (prevSwitch != active) {
            Settings.HYPERPOSTER_COMPAT.set(active);
            ModuleState.saveState();
            Main.main().post(HyperPosterCompat::onCompatSwitchChanged);
        }
        if (prevActive != active || prevSwitch != active) {
            Xp.log(TAG + reason + ": hyperposterActive=" + active
                    + " compatSwitch=" + Settings.HYPERPOSTER_COMPAT.on());
        }
        return active;
    }

    /** Last detected state of HyperPoster super wallpaper in SystemUI. */
    public static boolean isSuperWallpaperActive() {
        return sSuperWallpaperActive;
    }

    /** Effective compatibility switch state (auto-synced with wallpaper, manually overridable). */
    public static boolean isCompatEnabled() {
        return Settings.HYPERPOSTER_COMPAT.on();
    }

    /** Called when the user or auto-sync toggles {@link Settings#HYPERPOSTER_COMPAT}. */
    public static void onCompatSwitchChanged() {
        if (!isCompatEnabled()) {
            // Immediately stop all compat side effects and restore OEM/HyperPoster views.
            unbindBridge();
            resetUnlockEffect(Main.sCover);
            restoreForegroundIfYielded();
        } else {
            ensureBridgeBound();
            if (Main.sCoverMode && Main.onKeyguardNow()) {
                applyForegroundYield(true);
                if (Main.sVideoWallpaper) {
                    Bitmap cur = Main.sVideoCoverBlurred && Main.sCoverBlurBitmap != null
                            ? Main.sCoverBlurBitmap : Main.sCoverBitmap;
                    if (cur != null && !cur.isRecycled()) {
                        pushCoverToWallpaper(cur);
                    }
                }
            }
        }
        com.os4.musiccover.shade.LockShadeBackdrop.onHyperPosterCompatChanged();
        com.os4.musiccover.cover.CoverPush.syncLockscreenMotion();
        if (Main.sCoverMode && Main.sVideoWallpaper) {
            com.os4.musiccover.cover.MotionCover.onCover(
                    Settings.COVER_STYLE.get().mode == com.os4.musiccover.cover.CoverCardStyle.CARD);
            com.os4.musiccover.cover.CoverPalette.refreshSoon(120L);
        }
    }

    // ================================================================ HyperPoster wallpaper bridge

    /** True when HyperPoster's WallpaperService is actively rendering our music cover below SystemUI. */
    public static boolean isWallpaperBridgeActive() {
        IBinder b = sBridgeBinder;
        return isCompatEnabled() && sCoverPushedToBridge && b != null && b.isBinderAlive();
    }

    /** True when the Binder to HyperPosterBridgeService is connected and ready to crossfade. */
    public static boolean isBridgeConnected() {
        IBinder b = sBridgeBinder;
        return isCompatEnabled() && b != null && b.isBinderAlive();
    }

    /** True when pull-up unlock blur is currently non-zero and needs Main.sCover visible. */
    public static boolean isUnlockBlurActive() {
        return sUnlockRatio > 0.01f || sBouncerShowing;
    }

    private static void ensureBridgeBound() {
        if (!isCompatEnabled()) return;
        IBinder cur = sBridgeBinder;
        if (cur != null && cur.isBinderAlive()) return;
        Context ctx = sAppContext != null ? sAppContext : Main.appContext();
        if (ctx == null) return;
        synchronized (sBridgeLock) {
            if (sBridgeBound && sBridgeBinder != null && sBridgeBinder.isBinderAlive()) return;
            try {
                Intent intent = new Intent(BRIDGE_ACTION);
                intent.setComponent(new ComponentName(PACKAGE_NAME, BRIDGE_SERVICE_CLASS));
                boolean ok = ctx.bindService(intent, sBridgeConn, Context.BIND_AUTO_CREATE);
                sBridgeBound = ok;
                if (!ok) Xp.w(TAG + "bindService returned false for HyperPosterBridgeService");
            } catch (Throwable t) {
                sBridgeBound = false;
                Xp.w(TAG + "bindService failed: " + t);
            }
        }
    }

    private static void unbindBridge() {
        sPendingBridgeCover = null;
        sCoverPushedToBridge = false;
        sBridgePushSeq++;
        final boolean hadShade = sLastShadeActive || sShadeSurface != null;
        sLastShadeActive = false;
        sLastShadeProgress = -1f;
        sLastShadeSettledOpen = false;
        sLastShadeVisMode = -1;
        final IBinder binder = sBridgeBinder;
        sBridgeBinder = null;
        if (binder != null && binder.isBinderAlive()) {
            Main.worker().post(() -> {
                sendBridgeCoverOverride(binder, false, null);
                if (hadShade) {
                    sendBridgeLockShadeProgress(binder, false, 0f, false);
                    sendBridgeLockShadeSurface(binder, null, 0, 0);
                }
            });
        }
        Context ctx = sAppContext != null ? sAppContext : Main.appContext();
        synchronized (sBridgeLock) {
            if (sBridgeBound && ctx != null) {
                try {
                    ctx.unbindService(sBridgeConn);
                } catch (Throwable ignored) {
                }
            }
            sBridgeBound = false;
        }
    }

    /**
     * Sends the composed lockscreen music cover to HyperPoster's WallpaperService via a shared
     * read-only file descriptor so compositor backdrop (clock blend/glass, notifications) and
     * Full-Screen AOD sample the music cover natively below SystemUI.
     */
    public static void pushCoverToWallpaper(final Bitmap bmp) {
        if (!isCompatEnabled() || !Main.sVideoWallpaper || bmp == null || bmp.isRecycled()) {
            clearCoverFromWallpaper();
            return;
        }
        sPendingBridgeCover = bmp;
        ensureBridgeBound();
        final long seq = ++sBridgePushSeq;
        final Context ctx = sAppContext != null ? sAppContext : Main.appContext();
        if (ctx == null) return;
        Main.worker().post(() -> {
            if (seq != sBridgePushSeq || !isCompatEnabled()) return;
            IBinder binder = sBridgeBinder;
            if (binder == null || !binder.isBinderAlive()) return;
            if (bmp.isRecycled()) return;
            File outFile = new File(ctx.getCacheDir(), "mc_hp_cover.jpg");
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)) return;
                fos.flush();
            } catch (Throwable t) {
                Xp.w(TAG + "failed writing bridge cover file: " + t);
                return;
            }
            if (seq != sBridgePushSeq || !isCompatEnabled()) return;
            ParcelFileDescriptor pfd = null;
            try {
                pfd = ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_READ_ONLY);
                if (sendBridgeCoverOverride(binder, true, pfd)) {
                    sCoverPushedToBridge = true;
                    com.os4.musiccover.cover.CoverPalette.refreshSoon(140L);
                }
            } catch (Throwable t) {
                Xp.w(TAG + "failed sending bridge cover fd: " + t);
            } finally {
                if (pfd != null) {
                    try {
                        pfd.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    /** Clears the music cover override in HyperPoster so the super wallpaper resumes. */
    public static void clearCoverFromWallpaper() {
        sPendingBridgeCover = null;
        boolean wasPushed = sCoverPushedToBridge;
        sCoverPushedToBridge = false;
        sBridgePushSeq++;
        final IBinder binder = sBridgeBinder;
        if (binder != null && binder.isBinderAlive() && wasPushed) {
            Main.worker().post(() -> sendBridgeCoverOverride(binder, false, null));
        }
    }

    private static boolean sendBridgeCoverOverride(IBinder binder, boolean active,
                                                   ParcelFileDescriptor pfd) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(BRIDGE_DESCRIPTOR);
            data.writeInt(active ? 1 : 0);
            if (pfd != null) {
                data.writeInt(1);
                pfd.writeToParcel(data, 0);
            } else {
                data.writeInt(0);
            }
            return binder.transact(TX_SET_MUSIC_COVER_OVERRIDE, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable t) {
            Xp.w(TAG + "bridge transact failed: " + t);
            return false;
        } finally {
            data.recycle();
        }
    }

    /**
     * Returns true when LockShade should use HyperPoster's live super wallpaper directly for the
     * given config (BG_SYSTEM + HyperPoster compat enabled + bridge alive). Ensures bridge binding
     * is initiated if compat is enabled so the next frame can attach cleanly.
     */
    public static boolean shouldUseForLockShade(com.os4.musiccover.shade.LockShadeConfig cfg) {
        if (cfg == null || cfg.bgSource != com.os4.musiccover.shade.LockShadeConfig.BG_SYSTEM) {
            return false;
        }
        if (!isCompatEnabled()) return false;
        ensureBridgeBound();
        return shouldUseSuperWallpaperForLockShade(cfg.bgSource, true, isBridgeConnected());
    }

    /** Hands over or clears the LockShade backdrop TextureView Surface on HyperPoster's bridge. */
    public static void setLockShadeSurface(Surface surface, int width, int height) {
        final boolean valid = surface != null && surface.isValid() && width > 0 && height > 0;
        sShadeSurface = valid ? surface : null;
        sShadeSurfaceW = valid ? width : 0;
        sShadeSurfaceH = valid ? height : 0;
        if (!valid) {
            sLastShadeVisMode = -1;
        }
        if (valid) {
            if (!isCompatEnabled()) return;
            ensureBridgeBound();
        }
        final IBinder binder = sBridgeBinder;
        if (binder != null && binder.isBinderAlive()) {
            sendBridgeLockShadeSurface(binder, valid ? surface : null, valid ? width : 0, valid ? height : 0);
        }
    }

    /**
     * Reports coarse visibility transitions of the LockShade super-wallpaper TextureView
     * ({@link #SHADE_VIS_HIDDEN}, {@link #SHADE_VIS_BLENDING}, {@link #SHADE_VIS_OPAQUE})
     * so HyperPoster renders at most one Surface per VSync and skips invisible offscreen frames.
     */
    public static void onLockShadeSurfaceVisibility(int visibilityMode) {
        int clamped = Math.max(SHADE_VIS_HIDDEN, Math.min(SHADE_VIS_OPAQUE, visibilityMode));
        if (sLastShadeVisMode == clamped) return;
        sLastShadeVisMode = clamped;
        final IBinder binder = sBridgeBinder;
        if (binder != null && binder.isBinderAlive()) {
            sendBridgeLockShadeSurfaceVisibility(binder, clamped);
        }
    }

    /**
     * Pure deduplication policy for {@link #onLockShadeProgress(boolean, float, boolean)}.
     * When {@code active} is {@code false}, only the first exit transition from an active session
     * is sent so subsequent {@code hide()} cleanup cannot overwrite an earlier {@code keepLockedPose}
     * exit signal with a conflicting desktop-restore signal.
     */
    static boolean shouldSendLockShadeProgress(
            boolean prevActive,
            float prevProgress,
            boolean prevSettled,
            boolean active,
            float clampedProgress,
            boolean settledOrKeepLocked) {
        if (!active) {
            return prevActive;
        }
        return !prevActive
                || settledOrKeepLocked != prevSettled
                || Math.abs(clampedProgress - prevProgress) >= 0.0015f;
    }

    /**
     * Streams 120Hz LockShade pull/dismiss progress to HyperPoster via non-blocking oneway Binder
     * IPC with delta deduplication.
     *
     * <p>When {@code active} is {@code false}, {@code settledOrKeepLocked} carries
     * {@code keepLockedPose}: {@code true} when exiting directly to keyguard / screen-off so
     * HyperPoster stays on the LOCKED pose until the sleep transition arrives instead of snapping
     * back to UNLOCK.
     */
    public static void onLockShadeProgress(
            boolean active, float progress, boolean settledOrKeepLocked) {
        final float clampedP = active ? clamp01(progress) : 0f;
        if (!shouldSendLockShadeProgress(
                sLastShadeActive, sLastShadeProgress, sLastShadeSettledOpen,
                active, clampedP, settledOrKeepLocked)) {
            return;
        }
        sLastShadeActive = active;
        sLastShadeProgress = active ? clampedP : -1f;
        sLastShadeSettledOpen = active && settledOrKeepLocked;
        if (!active) {
            sLastShadeVisMode = -1;
        }
        final IBinder binder = sBridgeBinder;
        if (binder != null && binder.isBinderAlive()) {
            sendBridgeLockShadeProgress(binder, active, clampedP, settledOrKeepLocked);
        }
    }

    private static boolean sendBridgeLockShadeSurface(IBinder binder, Surface surface, int w, int h) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(BRIDGE_DESCRIPTOR);
            if (surface != null && surface.isValid()) {
                data.writeInt(1);
                surface.writeToParcel(data, 0);
            } else {
                data.writeInt(0);
            }
            data.writeInt(w);
            data.writeInt(h);
            return binder.transact(TX_SET_LOCK_SHADE_SURFACE, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable t) {
            Xp.w(TAG + "lockShade surface transact failed: " + t);
            return false;
        } finally {
            data.recycle();
        }
    }

    private static boolean sendBridgeLockShadeProgress(
            IBinder binder, boolean active, float progress, boolean settledOpen) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(BRIDGE_DESCRIPTOR);
            data.writeInt(active ? 1 : 0);
            data.writeFloat(progress);
            data.writeInt(settledOpen ? 1 : 0);
            return binder.transact(TX_ON_LOCK_SHADE_PROGRESS, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable t) {
            Xp.w(TAG + "lockShade progress transact failed: " + t);
            return false;
        } finally {
            data.recycle();
        }
    }

    private static boolean sendBridgeLockShadeSurfaceVisibility(IBinder binder, int visibilityMode) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(BRIDGE_DESCRIPTOR);
            data.writeInt(visibilityMode);
            return binder.transact(TX_ON_LOCK_SHADE_SURFACE_VISIBILITY, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable t) {
            Xp.w(TAG + "lockShade visibility transact failed: " + t);
            return false;
        } finally {
            data.recycle();
        }
    }

    // ================================================================ SystemUI hooks

    /**
     * Installs pull-up unlock ratio/state hooks:
     * <ol>
     *   <li>{@code ShadeExpansionStateManager.onPanelExpansionChanged}: primary 120Hz lockscreen
     *       swipe-up drag bus on HyperOS 4 ({@code unlockRatio = 1f - fraction}).</li>
     *   <li>{@code NotificationPanelViewController.setBouncerShowing}: smooth enter/exit zoom &amp;
     *       blur when opening or dismissing the PIN/pattern bouncer.</li>
     *   <li>{@code MiuiKeyguardWallPaperManager}: secondary ratio/state fallback.</li>
     * </ol>
     * Each hook is wrapped independently so a missing symbol only drops that single trigger.
     */
    public static void install(ClassLoader cl) {
        if (sHooksInstalled) return;
        sHooksInstalled = true;

        try {
            Class<?> shadeCls = Xp.findClass(CLS_SHADE_EXPANSION, cl);
            Xp.hookAll("sysui.compat.hyperposter_shade_exp", shadeCls, "onPanelExpansionChanged",
                    chain -> {
                        Object res = chain.proceed();
                        if (isCompatEnabled() && Main.sCoverMode && Main.sVideoWallpaper
                                && Main.onKeyguardNow() && !HyperLightCompat.active()) {
                            List<Object> args = chain.getArgs();
                            if (args != null && !args.isEmpty() && args.get(0) instanceof Float) {
                                float frac = (Float) args.get(0);
                                // On keyguard, fraction=1.0 is resting locked; swiping up drops toward 0.0.
                                float ratio = clamp01(1f - frac);
                                if (!sBouncerShowing || ratio >= 0.9f) {
                                    onUnlockRatio(ratio, 0L);
                                }
                            }
                        }
                        return res;
                    });
        } catch (Throwable t) {
            Xp.w(TAG + "ShadeExpansionStateManager hook failed: " + t);
        }

        try {
            Class<?> panelCls = Xp.findClass(CLS_NOTIF_PANEL, cl);
            Xp.hookAll("sysui.compat.hyperposter_bouncer", panelCls, "setBouncerShowing",
                    chain -> {
                        List<Object> args = chain.getArgs();
                        if (args != null && !args.isEmpty() && args.get(0) instanceof Boolean) {
                            boolean showing = (Boolean) args.get(0);
                            sBouncerShowing = showing;
                            if (isCompatEnabled() && Main.sCoverMode && Main.sVideoWallpaper
                                    && Main.onKeyguardNow() && !HyperLightCompat.active()) {
                                Main.main().post(() -> onUnlockRatio(showing ? 1f : 0f, showing ? 240L : 200L));
                            }
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationPanelViewController bouncer hook failed: " + t);
        }

        try {
            Class<?> cls = Xp.findClass(CLS_KG_WP_MGR, cl);
            Xp.hookAll("sysui.compat.hyperposter_wp_ratio", cls, "updateKeyguardWallpaperRatio",
                    chain -> {
                        if (isCompatEnabled() && Main.sCoverMode && Main.sVideoWallpaper
                                && Main.onKeyguardNow() && !HyperLightCompat.active()) {
                            List<Object> args = chain.getArgs();
                            if (args != null && !args.isEmpty() && args.get(0) instanceof Float) {
                                final float ratio = (Float) args.get(0);
                                final long dur = args.size() >= 2 && args.get(1) instanceof Number
                                        ? ((Number) args.get(1)).longValue() : 0L;
                                Main.main().post(() -> onUnlockRatio(ratio, dur));
                            }
                        }
                        return chain.proceed();
                    });
            Xp.hookAll("sysui.compat.hyperposter_wp_state", cls, "updateKeyguardWallpaperState",
                    chain -> {
                        if (isCompatEnabled() && Main.sVideoWallpaper) {
                            List<Object> args = chain.getArgs();
                            if (args != null && !args.isEmpty() && args.get(0) instanceof Boolean) {
                                final boolean showing = (Boolean) args.get(0);
                                Main.main().post(() -> onKeyguardWallpaperState(showing));
                            }
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiKeyguardWallPaperManager hook failed: " + t);
        }
    }

    private static void onKeyguardWallpaperState(boolean showing) {
        if (!showing || !Main.sCoverMode) {
            resetUnlockEffect(Main.sCover);
        } else if (sUnlockRatio > 0.001f) {
            onUnlockRatio(0f, 180L);
        }
    }

    private static void onUnlockRatio(float targetRatio, long durMs) {
        if (!isCompatEnabled() || !Main.sCoverMode || !Main.sVideoWallpaper
                || HyperLightCompat.active()) {
            resetUnlockEffect(Main.sCover);
            return;
        }
        final float target = clamp01(targetRatio);
        if (sUnlockAnim != null) {
            sUnlockAnim.cancel();
            sUnlockAnim = null;
        }
        if (durMs > 16L && Math.abs(target - sUnlockRatio) > 0.005f) {
            final float from = sUnlockRatio;
            ValueAnimator anim = Gen.anim(ValueAnimator.ofFloat(from, target));
            anim.setDuration(Math.min(durMs, 450L));
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                sUnlockRatio = clamp01((Float) a.getAnimatedValue());
                applyLiveUnlockTransform(Main.sCover);
            });
            sUnlockAnim = anim;
            anim.start();
        } else {
            sUnlockRatio = target;
            applyLiveUnlockTransform(Main.sCover);
        }
    }

    private static void applyLiveUnlockTransform(View cover) {
        if (cover == null) return;
        if (isWallpaperBridgeActive() && isUnlockBlurActive()
                && Main.sCoverMode && Main.onKeyguardNow() && Main.screenOnCached()
                && cover.getVisibility() != View.VISIBLE) {
            cover.setAlpha(1f);
            cover.setVisibility(View.VISIBLE);
        }
        if (!com.os4.musiccover.cover.CoverPush.isCoverBlurAnimRunning()) {
            applyUnlockEffectToCover(cover, false);
        }
        cover.invalidate();
    }

    // ================================================================ unlock blur (no zoom)

    /** Pull-up unlock does not zoom the cover; always returns 1.0f. */
    public static float activeUnlockScale() {
        return 1f;
    }

    /**
     * Remaps a palette color's hue & saturation to {@code coverTint} while preserving its original
     * value/brightness and alpha, so OEM clock palettes follow the music cover under super wallpaper.
     */
    public static int tintPaletteColor(int argb, int coverTint) {
        if (coverTint == 0) return argb;
        int alpha = android.graphics.Color.alpha(argb);
        if (alpha == 0) return argb;
        float[] cover = new float[3];
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(coverTint, cover);
        android.graphics.Color.colorToHSV(argb, hsv);
        hsv[0] = cover[0];
        // Blend saturation gently so near-neutral palette slots stay legible while chromatic slots
        // clearly adopt the music cover's hue.
        hsv[1] = hsv[1] < 0.08f ? hsv[1] : Math.max(0.18f, Math.min(0.85f, cover[1]));
        return android.graphics.Color.HSVToColor(alpha, hsv);
    }

    /** Whether the sampled cover tint behind the clock is light enough to prefer dark text. */
    public static boolean isCoverTintLight(int coverTint) {
        if (coverTint == 0) return false;
        int r = (coverTint >> 16) & 0xFF;
        int g = (coverTint >> 8) & 0xFF;
        int b = coverTint & 0xFF;
        double luma = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
        return luma >= 0.58;
    }

    /**
     * Applies or clears quantized pull-up unlock {@link RenderEffect} blur on {@code cover}.
     * Skips writing while a cover-transition blur animator owns the view's RenderEffect.
     */
    public static void applyUnlockEffectToCover(View cover, boolean transitionBlurActive) {
        if (cover == null) return;
        boolean active = isCompatEnabled() && Main.sCoverMode && Main.sVideoWallpaper
                && Main.onKeyguardNow() && !HyperLightCompat.active();
        if (!active) {
            if (sLastUnlockBlurPx > 0 && !transitionBlurActive) {
                sLastUnlockBlurPx = 0;
                try {
                    cover.setRenderEffect(null);
                } catch (Throwable ignored) {
                }
            }
            if (!Main.onKeyguardNow()) sUnlockRatio = 0f;
            return;
        }
        if (transitionBlurActive) return;
        float density = cover.getResources().getDisplayMetrics().density;
        int px = unlockBlurPxForRatio(sUnlockRatio, density);
        if (px == sLastUnlockBlurPx) return;
        sLastUnlockBlurPx = px;
        try {
            if (px <= 0) {
                cover.setRenderEffect(null);
            } else {
                RenderEffect effect = sBlurCache.get(px);
                if (effect == null) {
                    effect = RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP);
                    if (sBlurCache.size() < BLUR_CACHE_MAX) {
                        sBlurCache.put(px, effect);
                    }
                }
                cover.setRenderEffect(effect);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Resets all pull-up unlock animation state and clears any unlock blur we applied. */
    public static void resetUnlockEffect(View cover) {
        if (sUnlockAnim != null) {
            sUnlockAnim.cancel();
            sUnlockAnim = null;
        }
        sUnlockRatio = 0f;
        sBouncerShowing = false;
        if (sLastUnlockBlurPx > 0) {
            sLastUnlockBlurPx = 0;
            if (cover != null && !com.os4.musiccover.cover.CoverPush.isCoverBlurAnimRunning()) {
                try {
                    cover.setRenderEffect(null);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ================================================================ foreground depth yield

    /** Finds HyperPoster's mounted foreground TextureView inside {@code keyguard_foreground_layer}. */
    public static View findHyperPosterForegroundView() {
        View cached = sFgViewRef != null ? sFgViewRef.get() : null;
        if (cached != null && cached.isAttachedToWindow()
                && TAG_FOREGROUND_VIEW.equals(cached.getTag())) {
            return cached;
        }
        View c = Main.sContainer;
        if (c == null) return null;
        View root = c.getRootView();
        if (root == null) return null;
        int id = root.getResources().getIdentifier(
                "keyguard_foreground_layer", "id", "com.android.systemui");
        if (id == 0) return null;
        View layer = root.findViewById(id);
        if (!(layer instanceof ViewGroup)) return null;
        ViewGroup vg = (ViewGroup) layer;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child != null && TAG_FOREGROUND_VIEW.equals(child.getTag())) {
                sFgViewRef = new WeakReference<>(child);
                return child;
            }
        }
        return null;
    }

    /**
     * Suppresses HyperPoster's foreground depth TextureView while music cover is active so the
     * music lockscreen has absolute visual priority, and restores it cleanly when cover exits.
     */
    public static void applyForegroundYield(boolean hide) {
        if (hide) {
            if (!isCompatEnabled()) return;
            View fg = findHyperPosterForegroundView();
            if (fg == null) return;
            sFgYielded = true;
            if (fg.getVisibility() != View.INVISIBLE) fg.setVisibility(View.INVISIBLE);
            if (fg.getAlpha() != 0f) fg.setAlpha(0f);
        } else {
            restoreForegroundIfYielded();
        }
    }

    private static void restoreForegroundIfYielded() {
        if (!sFgYielded) return;
        sFgYielded = false;
        View fg = findHyperPosterForegroundView();
        if (fg == null) return;
        if (Main.onKeyguardNow()) {
            if (fg.getVisibility() != View.VISIBLE) fg.setVisibility(View.VISIBLE);
            if (fg.getAlpha() < 1f) fg.setAlpha(1f);
        }
    }
}
