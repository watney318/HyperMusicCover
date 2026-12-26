package com.os4.musiccover.shade;

import android.annotation.SuppressLint;
import android.app.WallpaperManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Xp;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Off-main-thread lockscreen & custom wallpaper loader with LRU drawable cache.
 *
 * <p>Decodes all bitmaps on a managed {@link Gen#handlerThread} worker, calls
 * {@link Bitmap#prepareToDraw()} off the UI thread, caches up to 3 orientation/revision entries,
 * preloads the opposite orientation when split custom backgrounds are enabled, and invalidates on
 * keyguard wallpaper changes.
 */
public final class LockShadeWallpaper {
    private static final String TAG = "[MCLockShade] ";
    private static final String BG_AUTHORITY = "com.github.zyl6932.HyperMusicCover.lockshadebg";
    private static final long SYSTEM_TTL_MS = 60_000L;
    private static final int MAX_CACHE_ENTRIES = 3;

    public interface Callback {
        void onWallpaperReady(String cacheKey, Drawable drawable);
    }

    private static final class CacheEntry {
        final String key;
        final String slot;
        final Drawable drawable;
        final long generation;
        final long loadedUptimeMs;
        final boolean isSystem;

        CacheEntry(String key, String slot, Drawable drawable, long generation,
                   long loadedUptimeMs, boolean isSystem) {
            this.key = key;
            this.slot = slot;
            this.drawable = drawable;
            this.generation = generation;
            this.loadedUptimeMs = loadedUptimeMs;
            this.isSystem = isSystem;
        }

        boolean isFresh(long currentGen, long nowMs) {
            if (!isSystem) return true;
            return generation == currentGen && (nowMs - loadedUptimeMs) < SYSTEM_TTL_MS;
        }
    }

    private static final LinkedHashMap<String, CacheEntry> CACHE =
            new LinkedHashMap<>(4, 0.75f, true);

    private static volatile long sWallpaperGen = 1L;
    private static volatile WeakReference<Object> sKeyguardWpManager;
    private static volatile HandlerThread sWorkerThread;
    private static volatile Handler sWorkerHandler;
    private static volatile String sInFlightKey;
    private static volatile String sPendingPreloadKey;

    private LockShadeWallpaper() {}

    public static void noteKeyguardWallpaperManager(Object manager) {
        if (manager != null) {
            sKeyguardWpManager = new WeakReference<>(manager);
        }
    }

    public static void onSystemWallpaperChanged() {
        sWallpaperGen++;
        synchronized (CACHE) {
            Iterator<Map.Entry<String, CacheEntry>> it = CACHE.entrySet().iterator();
            while (it.hasNext()) {
                CacheEntry e = it.next().getValue();
                if (e != null && e.isSystem) it.remove();
            }
        }
        com.os4.musiccover.HyperPosterCompat.onSystemWallpaperChanged();
    }

    public static void onConfigChanged() {
        synchronized (CACHE) {
            Iterator<Map.Entry<String, CacheEntry>> it = CACHE.entrySet().iterator();
            while (it.hasNext()) {
                CacheEntry e = it.next().getValue();
                if (e != null && !e.isSystem) it.remove();
            }
        }
        sPendingPreloadKey = null;
    }

    /** Returns an immediate cached drawable (if any) and refreshes async if missing or stale. */
    public static Drawable request(
            Context ctx,
            LockShadeConfig cfg,
            boolean landscape,
            Callback callback
    ) {
        if (ctx == null || cfg == null) return null;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final boolean useCustom = cfg.bgSource == LockShadeConfig.BG_CUSTOM;
        final String slot = resolveCustomSlot(cfg, landscape);
        final String cacheKey = useCustom
                ? ("custom:" + slot + ":" + cfg.bgRev)
                : ("system:" + (landscape ? "land" : "port"));
        final long gen = sWallpaperGen;
        final long now = SystemClock.uptimeMillis();

        CacheEntry cached;
        synchronized (CACHE) {
            cached = CACHE.get(cacheKey);
        }
        if (cached != null && cached.drawable != null) {
            if (cached.isFresh(gen, now)) {
                maybePreloadOppositeCustom(appCtx, cfg, landscape, gen);
                return cached.drawable;
            }
        }

        if (!Objects.equals(sInFlightKey, cacheKey)) {
            sInFlightKey = cacheKey;
            final String oppositeSlot = useCustom && cfg.bgSplit
                    ? (landscape ? "portrait" : "landscape") : null;
            ensureWorker().post(() -> {
                try {
                    if (!Gen.live()) return;
                    Drawable d = loadOnWorker(appCtx, ctx, useCustom, slot);
                    if (d != null) {
                        prepareDrawable(d);
                        putCache(new CacheEntry(cacheKey, slot, d, gen,
                                SystemClock.uptimeMillis(), !useCustom));
                        if (callback != null && Gen.live()) {
                            Gen.post(() -> {
                                if (Gen.live()) callback.onWallpaperReady(cacheKey, d);
                            });
                        }
                    }
                    if (oppositeSlot != null && Gen.live()) {
                        preloadSlotOnWorker(appCtx, oppositeSlot, cfg.bgRev, gen);
                    }
                } finally {
                    if (Objects.equals(sInFlightKey, cacheKey)) {
                        sInFlightKey = null;
                    }
                }
            });
        }
        return cached != null ? cached.drawable : null;
    }

    private static void maybePreloadOppositeCustom(
            Context appCtx, LockShadeConfig cfg, boolean landscape, long gen) {
        if (cfg.bgSource != LockShadeConfig.BG_CUSTOM || !cfg.bgSplit) return;
        String oppSlot = landscape ? "portrait" : "landscape";
        String oppKey = "custom:" + oppSlot + ":" + cfg.bgRev;
        synchronized (CACHE) {
            if (CACHE.containsKey(oppKey)) return;
        }
        if (Objects.equals(sPendingPreloadKey, oppKey)) return;
        sPendingPreloadKey = oppKey;
        ensureWorker().post(() -> {
            if (Gen.live()) preloadSlotOnWorker(appCtx, oppSlot, cfg.bgRev, gen);
        });
    }

    private static void preloadSlotOnWorker(Context appCtx, String slot, int rev, long gen) {
        String key = "custom:" + slot + ":" + rev;
        synchronized (CACHE) {
            if (CACHE.containsKey(key)) return;
        }
        Drawable d = loadCustomDrawable(appCtx, slot, rev);
        if (d != null) {
            prepareDrawable(d);
            putCache(new CacheEntry(key, slot, d, gen, SystemClock.uptimeMillis(), false));
        }
    }

    @SuppressLint("MissingPermission")
    private static Drawable loadOnWorker(
            Context appCtx, Context uiCtx, boolean useCustom, String customSlot) {
        if (useCustom && customSlot != null) {
            Drawable d = loadCustomDrawable(appCtx, customSlot, 0);
            if (d != null) return d;
        }
        Object mgr = sKeyguardWpManager != null ? sKeyguardWpManager.get() : null;
        if (mgr != null) {
            Object preview = LockShadeReflection.callOrNull(mgr, "getKeyguardWallPaperPreview", uiCtx);
            if (preview instanceof Drawable) {
                return (Drawable) preview;
            }
        }
        try {
            WallpaperManager wm = WallpaperManager.getInstance(appCtx);
            Drawable d = wm.getDrawable(WallpaperManager.FLAG_LOCK);
            if (d == null) d = wm.getDrawable();
            return d;
        } catch (Throwable t) {
            Xp.w(TAG + "system wallpaper read failed: " + t);
            return null;
        }
    }

    private static Drawable loadCustomDrawable(Context appCtx, String slot, int rev) {
        Uri uri = Uri.parse("content://" + BG_AUTHORITY + "/image/" + slot + "?rev=" + rev);
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = appCtx.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int maxDim = 2560;
            try {
                DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
                int dmMax = Math.max(dm.widthPixels, dm.heightPixels);
                if (dmMax > 0) maxDim = Math.min(2560, Math.max(1280, dmMax));
            } catch (Throwable ignored) {
            }
            int sample = 1;
            int imgMax = Math.max(bounds.outWidth, bounds.outHeight);
            while (imgMax / sample > maxDim) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in2 = appCtx.getContentResolver().openInputStream(uri)) {
                if (in2 == null) return null;
                bmp = BitmapFactory.decodeStream(in2, null, opts);
            }
            if (bmp == null) return null;
            return new BitmapDrawable(appCtx.getResources(), bmp);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String resolveCustomSlot(LockShadeConfig cfg, boolean landscape) {
        if (cfg == null || !cfg.bgSplit) return "shared";
        return landscape ? "landscape" : "portrait";
    }

    public static String buildCacheKey(LockShadeConfig cfg, boolean landscape) {
        if (cfg != null && cfg.bgSource == LockShadeConfig.BG_CUSTOM) {
            return "custom:" + resolveCustomSlot(cfg, landscape) + ":" + cfg.bgRev;
        }
        return "system:" + (landscape ? "land" : "port");
    }

    private static void prepareDrawable(Drawable d) {
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            if (b != null && !b.isRecycled()) {
                b.prepareToDraw();
            }
        }
    }

    private static void putCache(CacheEntry entry) {
        synchronized (CACHE) {
            if (!entry.isSystem && entry.slot != null) {
                Iterator<Map.Entry<String, CacheEntry>> it = CACHE.entrySet().iterator();
                while (it.hasNext()) {
                    CacheEntry old = it.next().getValue();
                    if (old != null && !old.isSystem && Objects.equals(entry.slot, old.slot)
                            && !Objects.equals(entry.key, old.key)) {
                        it.remove();
                    }
                }
            }
            CACHE.put(entry.key, entry);
            while (CACHE.size() > MAX_CACHE_ENTRIES) {
                Iterator<Map.Entry<String, CacheEntry>> it = CACHE.entrySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
        }
    }

    private static synchronized Handler ensureWorker() {
        HandlerThread ht = sWorkerThread;
        Handler h = sWorkerHandler;
        if (ht != null && ht.isAlive() && h != null) return h;
        ht = Gen.handlerThread("mc-lockshade-wp");
        h = new Handler(ht.getLooper());
        sWorkerThread = ht;
        sWorkerHandler = h;
        return h;
    }

    public static void retire() {
        synchronized (CACHE) {
            CACHE.clear();
        }
        sInFlightKey = null;
        sPendingPreloadKey = null;
        sKeyguardWpManager = null;
        sWorkerHandler = null;
        sWorkerThread = null;
    }

    public static boolean isLandscape(Context ctx) {
        return ctx != null
                && ctx.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }
}
