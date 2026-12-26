package com.os4.musiccover.shade;

import org.json.JSONObject;

import java.util.Objects;

/**
 * Immutable configuration for the built-in unlocked lockscreen-integrated notification centre.
 *
 * <p>Serializes to compact single-line JSON so {@link com.os4.musiccover.ModuleState} keeps one
 * setting entry per line cleanly.
 */
public final class LockShadeConfig {
    public static final int STYLE_SOFT_GLASS = 0;
    public static final int STYLE_CLASSIC_BLUR = 1;

    public static final int MATERIAL_BLUR = 0;
    public static final int MATERIAL_SOFT_GLASS = 1;

    public static final int BG_SYSTEM = 0;
    public static final int BG_CUSTOM = 1;

    public static final int DEFAULT_CLASSIC_DESKTOP_BLUR = 90;
    public static final int DEFAULT_CLASSIC_WALLPAPER_BLUR = 36;
    public static final int DEFAULT_CLASSIC_FADE_END_PERCENT = 70;

    public static final LockShadeConfig DEFAULT = new LockShadeConfig(
            false,
            1.2f,
            0,
            MATERIAL_SOFT_GLASS,
            100,
            40,
            1.5f,
            BG_SYSTEM,
            false,
            0,
            false,
            false,
            STYLE_SOFT_GLASS,
            DEFAULT_CLASSIC_DESKTOP_BLUR,
            DEFAULT_CLASSIC_WALLPAPER_BLUR,
            DEFAULT_CLASSIC_FADE_END_PERCENT,
            false,
            false
    );

    public final boolean coverScaleEnabled;
    public final float coverScaleRatio;
    public final int bgBlurRadius;
    public final int coverMaterial;
    public final int coverBlurRadius;
    public final int coverGlassBlurRadius;
    public final float coverRefractionRatio;
    public final int bgSource;
    public final boolean bgSplit;
    public final int bgRev;
    public final boolean noSink;
    public final boolean clearAll;
    public final int shadeStyle;
    public final int classicDesktopBlurRadius;
    public final int classicWallpaperBlurRadius;
    public final int classicFadeEndPercent;
    public final boolean topRightCcPull;
    public final boolean phoneLandscapeEnabled;

    public LockShadeConfig(
            boolean coverScaleEnabled,
            float coverScaleRatio,
            int bgBlurRadius,
            int coverMaterial,
            int coverBlurRadius,
            int coverGlassBlurRadius,
            float coverRefractionRatio,
            int bgSource,
            boolean bgSplit,
            int bgRev,
            boolean noSink,
            boolean clearAll
    ) {
        this(
                coverScaleEnabled,
                coverScaleRatio,
                bgBlurRadius,
                coverMaterial,
                coverBlurRadius,
                coverGlassBlurRadius,
                coverRefractionRatio,
                bgSource,
                bgSplit,
                bgRev,
                noSink,
                clearAll,
                STYLE_SOFT_GLASS,
                DEFAULT_CLASSIC_DESKTOP_BLUR,
                DEFAULT_CLASSIC_WALLPAPER_BLUR,
                DEFAULT_CLASSIC_FADE_END_PERCENT,
                false
        );
    }

    public LockShadeConfig(
            boolean coverScaleEnabled,
            float coverScaleRatio,
            int bgBlurRadius,
            int coverMaterial,
            int coverBlurRadius,
            int coverGlassBlurRadius,
            float coverRefractionRatio,
            int bgSource,
            boolean bgSplit,
            int bgRev,
            boolean noSink,
            boolean clearAll,
            int shadeStyle,
            int classicDesktopBlurRadius,
            int classicWallpaperBlurRadius,
            int classicFadeEndPercent
    ) {
        this(
                coverScaleEnabled,
                coverScaleRatio,
                bgBlurRadius,
                coverMaterial,
                coverBlurRadius,
                coverGlassBlurRadius,
                coverRefractionRatio,
                bgSource,
                bgSplit,
                bgRev,
                noSink,
                clearAll,
                shadeStyle,
                classicDesktopBlurRadius,
                classicWallpaperBlurRadius,
                classicFadeEndPercent,
                false
        );
    }

    public LockShadeConfig(
            boolean coverScaleEnabled,
            float coverScaleRatio,
            int bgBlurRadius,
            int coverMaterial,
            int coverBlurRadius,
            int coverGlassBlurRadius,
            float coverRefractionRatio,
            int bgSource,
            boolean bgSplit,
            int bgRev,
            boolean noSink,
            boolean clearAll,
            int shadeStyle,
            int classicDesktopBlurRadius,
            int classicWallpaperBlurRadius,
            int classicFadeEndPercent,
            boolean topRightCcPull
    ) {
        this(
                coverScaleEnabled,
                coverScaleRatio,
                bgBlurRadius,
                coverMaterial,
                coverBlurRadius,
                coverGlassBlurRadius,
                coverRefractionRatio,
                bgSource,
                bgSplit,
                bgRev,
                noSink,
                clearAll,
                shadeStyle,
                classicDesktopBlurRadius,
                classicWallpaperBlurRadius,
                classicFadeEndPercent,
                topRightCcPull,
                false
        );
    }

    public LockShadeConfig(
            boolean coverScaleEnabled,
            float coverScaleRatio,
            int bgBlurRadius,
            int coverMaterial,
            int coverBlurRadius,
            int coverGlassBlurRadius,
            float coverRefractionRatio,
            int bgSource,
            boolean bgSplit,
            int bgRev,
            boolean noSink,
            boolean clearAll,
            int shadeStyle,
            int classicDesktopBlurRadius,
            int classicWallpaperBlurRadius,
            int classicFadeEndPercent,
            boolean topRightCcPull,
            boolean phoneLandscapeEnabled
    ) {
        this.coverScaleEnabled = false;
        this.coverScaleRatio = clampFloat(coverScaleRatio, 0.0f, 4.0f, 1.2f);
        this.bgBlurRadius = 0;
        this.coverMaterial = coverMaterial == MATERIAL_SOFT_GLASS ? MATERIAL_SOFT_GLASS : MATERIAL_BLUR;
        this.coverBlurRadius = clampInt(coverBlurRadius, 0, 150);
        this.coverGlassBlurRadius = clampInt(coverGlassBlurRadius, 0, 160);
        this.coverRefractionRatio = clampFloat(coverRefractionRatio, 0.0f, 4.0f, 1.5f);
        this.bgSource = bgSource == BG_CUSTOM ? BG_CUSTOM : BG_SYSTEM;
        this.bgSplit = bgSplit;
        this.bgRev = Math.max(0, bgRev);
        this.noSink = noSink;
        this.clearAll = false;
        this.shadeStyle = shadeStyle == STYLE_CLASSIC_BLUR ? STYLE_CLASSIC_BLUR : STYLE_SOFT_GLASS;
        this.classicDesktopBlurRadius = clampInt(classicDesktopBlurRadius, 0, 150);
        this.classicWallpaperBlurRadius = clampInt(classicWallpaperBlurRadius, 0, 100);
        this.classicFadeEndPercent = clampInt(classicFadeEndPercent, 30, 100);
        this.topRightCcPull = topRightCcPull;
        this.phoneLandscapeEnabled = phoneLandscapeEnabled;
    }

    public static LockShadeConfig parse(String raw) {
        if (raw == null) return DEFAULT;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return DEFAULT;
        try {
            JSONObject obj = new JSONObject(trimmed);
            return new LockShadeConfig(
                    obj.optBoolean("coverScaleEnabled", DEFAULT.coverScaleEnabled),
                    (float) obj.optDouble("coverScaleRatio", DEFAULT.coverScaleRatio),
                    obj.optInt("bgBlurRadius", DEFAULT.bgBlurRadius),
                    obj.optInt("coverMaterial", DEFAULT.coverMaterial),
                    obj.optInt("coverBlurRadius", DEFAULT.coverBlurRadius),
                    obj.optInt("coverGlassBlurRadius", DEFAULT.coverGlassBlurRadius),
                    (float) obj.optDouble("coverRefractionRatio", DEFAULT.coverRefractionRatio),
                    obj.optInt("bgSource", DEFAULT.bgSource),
                    obj.optBoolean("bgSplit", DEFAULT.bgSplit),
                    obj.optInt("bgRev", DEFAULT.bgRev),
                    obj.optBoolean("noSink", DEFAULT.noSink),
                    obj.optBoolean("clearAll", DEFAULT.clearAll),
                    obj.optInt("shadeStyle", DEFAULT.shadeStyle),
                    obj.optInt("classicDesktopBlurRadius", DEFAULT.classicDesktopBlurRadius),
                    obj.optInt("classicWallpaperBlurRadius", DEFAULT.classicWallpaperBlurRadius),
                    obj.optInt("classicFadeEndPercent", DEFAULT.classicFadeEndPercent),
                    obj.optBoolean("topRightCcPull", DEFAULT.topRightCcPull),
                    obj.optBoolean("phoneLandscapeEnabled", DEFAULT.phoneLandscapeEnabled)
            );
        } catch (Throwable ignored) {
            return DEFAULT;
        }
    }

    public String toJson() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("coverScaleEnabled", coverScaleEnabled);
            obj.put("coverScaleRatio", Math.round(coverScaleRatio * 1000f) / 1000.0);
            obj.put("bgBlurRadius", bgBlurRadius);
            obj.put("coverMaterial", coverMaterial);
            obj.put("coverBlurRadius", coverBlurRadius);
            obj.put("coverGlassBlurRadius", coverGlassBlurRadius);
            obj.put("coverRefractionRatio", Math.round(coverRefractionRatio * 1000f) / 1000.0);
            obj.put("bgSource", bgSource);
            obj.put("bgSplit", bgSplit);
            obj.put("bgRev", bgRev);
            obj.put("noSink", noSink);
            obj.put("clearAll", clearAll);
            obj.put("shadeStyle", shadeStyle);
            obj.put("classicDesktopBlurRadius", classicDesktopBlurRadius);
            obj.put("classicWallpaperBlurRadius", classicWallpaperBlurRadius);
            obj.put("classicFadeEndPercent", classicFadeEndPercent);
            obj.put("topRightCcPull", topRightCcPull);
            obj.put("phoneLandscapeEnabled", phoneLandscapeEnabled);
            return obj.toString().replace('\n', ' ').replace('\r', ' ');
        } catch (Throwable ignored) {
            return "";
        }
    }

    public boolean usesClassicBlurStyle() {
        return shadeStyle == STYLE_CLASSIC_BLUR;
    }

    public boolean usesSoftGlass() {
        return coverMaterial == MATERIAL_SOFT_GLASS;
    }

    public int effectiveCurtainBlurRadius() {
        return usesSoftGlass() ? coverGlassBlurRadius : coverBlurRadius;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LockShadeConfig)) return false;
        LockShadeConfig that = (LockShadeConfig) o;
        return coverScaleEnabled == that.coverScaleEnabled
                && Float.compare(that.coverScaleRatio, coverScaleRatio) == 0
                && bgBlurRadius == that.bgBlurRadius
                && coverMaterial == that.coverMaterial
                && coverBlurRadius == that.coverBlurRadius
                && coverGlassBlurRadius == that.coverGlassBlurRadius
                && Float.compare(that.coverRefractionRatio, coverRefractionRatio) == 0
                && bgSource == that.bgSource
                && bgSplit == that.bgSplit
                && bgRev == that.bgRev
                && noSink == that.noSink
                && clearAll == that.clearAll
                && shadeStyle == that.shadeStyle
                && classicDesktopBlurRadius == that.classicDesktopBlurRadius
                && classicWallpaperBlurRadius == that.classicWallpaperBlurRadius
                && classicFadeEndPercent == that.classicFadeEndPercent
                && topRightCcPull == that.topRightCcPull
                && phoneLandscapeEnabled == that.phoneLandscapeEnabled;
    }

    @Override
    public int hashCode() {
        return Objects.hash(coverScaleEnabled, coverScaleRatio, bgBlurRadius, coverMaterial,
                coverBlurRadius, coverGlassBlurRadius, coverRefractionRatio, bgSource, bgSplit,
                bgRev, noSink, clearAll, shadeStyle, classicDesktopBlurRadius,
                classicWallpaperBlurRadius, classicFadeEndPercent, topRightCcPull,
                phoneLandscapeEnabled);
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clampFloat(float v, float min, float max, float fallback) {
        if (!Float.isFinite(v)) return fallback;
        return Math.max(min, Math.min(max, v));
    }
}
