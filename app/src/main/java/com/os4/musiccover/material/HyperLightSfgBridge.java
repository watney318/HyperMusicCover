package com.os4.musiccover.material;

import android.content.Context;
import android.view.View;

import com.os4.musiccover.BuildConfig;
import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;
import com.os4.musiccover.island.MiniPlayerRuntime;
import com.os4.musiccover.shade.LockShadeBackdrop;
import com.os4.musiccover.shade.LockShadeMaterial;

/**
 * SystemUI-side bridge for HyperLight SFG API (Soft Glass API v1).
 *
 * <p>Manages the {@link HyperLightSoftGlassClient} lifecycle behind {@link Settings#HYPERLIGHT_SFG_API},
 * guarantees clean HotReload teardown, and fans out live snapshot updates to lockscreen islands,
 * shortcut discs, and built-in LockShade surfaces. When API mode is off, or when HyperLight SFG
 * API is unavailable / soft glass is disabled, callers fall back cleanly to native rendering.
 */
public final class HyperLightSfgBridge {

    private static final String TAG = "[MCSfg] ";

    private static volatile Context sAppCtx;
    private static volatile HyperLightSoftGlassClient sClient;

    private HyperLightSfgBridge() {}

    /** Pure policy check: whether API material pipeline should actively take over rendering. */
    public static boolean shouldUseApiMaterial(
            boolean apiSettingEnabled, boolean snapshotAvailable, boolean softGlassEnabled) {
        return apiSettingEnabled && snapshotAvailable && softGlassEnabled;
    }

    /** Pure policy check: whether legacy tag-spoofing/guard compatibility hooks should run. */
    public static boolean shouldUseLegacyMaterialCompat(boolean apiSettingEnabled) {
        return !apiSettingEnabled;
    }

    /**
     * Full fallback-aware policy check: when API mode is requested but the provider snapshot is
     * not yet available (boot race / transient IPC miss) or HyperLight is using Liquid Glass
     * instead of Soft Glass, keep legacy lockscreen classification active so normal notification
     * rows never fall into an unguarded dark state.
     */
    public static boolean shouldUseLegacyMaterialCompat(
            boolean apiSettingEnabled,
            boolean snapshotAvailable,
            boolean softGlassEnabled,
            boolean liquidGlassEnabled) {
        if (!apiSettingEnabled) {
            return true;
        }
        if (!snapshotAvailable) {
            return true;
        }
        return !softGlassEnabled && liquidGlassEnabled;
    }

    /** True when the user selected HyperLight SFG API mode. */
    public static boolean isApiRequested() {
        return Settings.HYPERLIGHT_SFG_API.on();
    }

    private static HyperLightSoftGlassClient ensureReadyIfRequested() {
        if (!Settings.HYPERLIGHT_SFG_API.on()) {
            return null;
        }
        HyperLightSoftGlassClient c = sClient;
        if (c == null) {
            Context app = sAppCtx != null ? sAppCtx : Main.sAppCtx;
            if (app != null) {
                ensureStarted(app);
                c = sClient;
            }
        }
        if (c != null && !c.getSnapshot().available) {
            c.refreshIfUnavailable();
        }
        return c;
    }

    /** True when legacy compatibility hooks should operate (including safe fallback when SFG API is unavailable). */
    public static boolean isLegacyCompatActive() {
        if (!Settings.HYPERLIGHT_SFG_API.on()) {
            return true;
        }
        HyperLightSoftGlassClient c = ensureReadyIfRequested();
        HyperLightSoftGlassClient.Snapshot snap = c != null
                ? c.getSnapshot() : HyperLightSoftGlassClient.Snapshot.empty();
        return shouldUseLegacyMaterialCompat(
                true, snap.available, snap.softGlassEnabled, snap.liquidGlassEnabled);
    }

    /** True when API mode is selected AND HyperLight reports soft glass enabled. */
    public static boolean isApiMaterialActive() {
        HyperLightSoftGlassClient c = ensureReadyIfRequested();
        if (c == null) {
            return false;
        }
        HyperLightSoftGlassClient.Snapshot snap = c.getSnapshot();
        return shouldUseApiMaterial(true, snap.available, snap.softGlassEnabled);
    }

    public static HyperLightSoftGlassClient.Snapshot snapshot() {
        HyperLightSoftGlassClient c = sClient;
        return c != null ? c.getSnapshot() : HyperLightSoftGlassClient.Snapshot.empty();
    }

    /** Binds live toggle handling from {@link Main#bindSettings()}. */
    public static void bindSettings() {
        Settings.HYPERLIGHT_SFG_API.apply((c, v) -> {
            boolean prev = Settings.HYPERLIGHT_SFG_API.on();
            Settings.HYPERLIGHT_SFG_API.set(v);
            if (prev != v) {
                onSettingChanged(c != null ? c : Main.sAppCtx, v);
            }
            return true;
        });
    }

    /** Starts the SFG client at SystemUI boot if API mode is enabled. */
    public static void onBoot(Context ctx) {
        if (ctx != null) {
            sAppCtx = ctx.getApplicationContext();
        }
        if (Settings.HYPERLIGHT_SFG_API.on()) {
            ensureStarted(sAppCtx);
        }
    }

    public static void onSettingChanged(Context ctx, boolean enabled) {
        if (ctx != null) {
            sAppCtx = ctx.getApplicationContext();
        }
        Xp.log(TAG + "mode -> " + (enabled ? "sfg_api" : "legacy_compat"));
        if (enabled) {
            ensureStarted(sAppCtx);
        } else {
            stopClient();
        }
        notifyConsumers("setting");
    }

    public static void retire() {
        stopClient();
        sAppCtx = null;
    }

    private static synchronized void ensureStarted(Context ctx) {
        if (sClient != null) {
            return;
        }
        Context app = ctx != null ? ctx.getApplicationContext() : Main.sAppCtx;
        if (app == null) {
            return;
        }
        sAppCtx = app;
        HyperLightSoftGlassClient client = new HyperLightSoftGlassClient(
                app,
                BuildConfig.APPLICATION_ID,
                "HyperMusicCover",
                BuildConfig.VERSION_NAME,
                snap -> {
                    if (!Gen.live()) return;
                    Xp.log(TAG + "snapshot rev=" + snap.revision
                            + " soft=" + snap.softGlassEnabled
                            + " liquid=" + snap.liquidGlassEnabled
                            + " unify=" + snap.unifyEnabled
                            + " preset=" + snap.currentPresetId);
                    notifyConsumers("snapshot");
                });
        sClient = client;
        client.start();
    }

    private static synchronized void stopClient() {
        HyperLightSoftGlassClient old = sClient;
        sClient = null;
        if (old != null) {
            try {
                old.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void notifyConsumers(String reason) {
        Gen.post(() -> {
            if (!Gen.live()) return;
            try {
                MiniPlayerRuntime.onSfgMaterialChanged();
            } catch (Throwable t) {
                Xp.w(TAG + "MiniPlayer refresh failed (" + reason + "): " + t);
            }
            try {
                LockShadeMaterial.onSfgMaterialChanged();
            } catch (Throwable t) {
                Xp.w(TAG + "LockShadeMaterial refresh failed (" + reason + "): " + t);
            }
            try {
                LockShadeBackdrop.onSfgMaterialChanged();
            } catch (Throwable t) {
                Xp.w(TAG + "LockShadeBackdrop refresh failed (" + reason + "): " + t);
            }
        });
    }

    // ------------------------------------------------------------------ rendering helpers

    public static void markManaged(View v) {
        HyperLightSoftGlassClient.markExternalManaged(v);
    }

    public static void clearManaged(View v) {
        HyperLightSoftGlassClient.clearExternalManaged(v);
    }

    public static float[] tuneGlassParams(
            float[] original,
            HyperLightSoftGlassClient.Scene scene,
            HyperLightSoftGlassClient.Tint tint,
            float dozeAmount,
            boolean isLightBackground,
            boolean followUnifyBase) {
        HyperLightSoftGlassClient c = sClient;
        if (c == null) return original;
        return c.tuneGlassParams(original, scene, tint, dozeAmount, isLightBackground, followUnifyBase);
    }

    public static void tuneInto(
            float[] original,
            float[] out,
            HyperLightSoftGlassClient.Scene scene,
            HyperLightSoftGlassClient.Tint tint,
            float dozeAmount,
            boolean isLightBackground,
            boolean followUnifyBase) {
        HyperLightSoftGlassClient c = sClient;
        if (c == null) {
            if (original != null && out != null && original.length >= HyperLightSoftGlassClient.GLASS_PARAMS_SIZE) {
                System.arraycopy(original, 0, out, 0, HyperLightSoftGlassClient.GLASS_PARAMS_SIZE);
            }
            return;
        }
        c.tuneInto(original, out, scene, tint, dozeAmount, isLightBackground, followUnifyBase);
    }

    public static int[] tuneGlassBlurRadius(int smallRadius, int bigRadius) {
        HyperLightSoftGlassClient c = sClient;
        if (c == null) return new int[]{smallRadius, bigRadius};
        return c.tuneGlassBlurRadius(smallRadius, bigRadius);
    }

    public static int tuneBackgroundBlurRadius(int radius) {
        HyperLightSoftGlassClient c = sClient;
        if (c == null) return radius;
        return c.tuneBackgroundBlurRadius(radius);
    }

    public static int tuneBlendColor(int color, HyperLightSoftGlassClient.Tint tint) {
        HyperLightSoftGlassClient c = sClient;
        if (c == null) return color;
        return c.tuneBlendColor(color, tint);
    }

    public static int[] tuneInterleavedBlends(int[] blends, HyperLightSoftGlassClient.Tint tint) {
        HyperLightSoftGlassClient c = sClient;
        if (c == null) return blends;
        return c.tuneInterleavedBlends(blends, tint);
    }

    public static String describe() {
        HyperLightSoftGlassClient c = sClient;
        HyperLightSoftGlassClient.Snapshot s = c != null
                ? c.getSnapshot() : HyperLightSoftGlassClient.Snapshot.empty();
        String err = c != null ? c.getLastError() : (isApiRequested() ? "not_started" : "");
        return "req=" + isApiRequested()
                + ",active=" + shouldUseApiMaterial(isApiRequested(), s.available, s.softGlassEnabled)
                + ",legacy=" + shouldUseLegacyMaterialCompat(
                        isApiRequested(), s.available, s.softGlassEnabled, s.liquidGlassEnabled)
                + ",avail=" + s.available
                + ",soft=" + s.softGlassEnabled
                + ",liquid=" + s.liquidGlassEnabled
                + ",unify=" + s.unifyEnabled
                + ",mat=" + s.materialActive
                + ",bgLock=" + String.format(java.util.Locale.US, "%.2f", s.bgBrightnessLockscreen)
                + ",offLock=" + String.format(java.util.Locale.US, "%.2f", s.offsetLockscreen)
                + ",gBlur=" + s.glassBlurPercent
                + ",bBlur=" + s.backgroundBlurPercent
                + ",tintN=" + s.notificationTint.active
                + ",rev=" + s.revision
                + (err.isEmpty() ? "" : ",err=" + err);
    }
}
