package com.os4.musiccover

/**
 * What the module and the app have to agree on for a hot reload: the protocol number in the
 * extras, the process list both sides work from, and the remote preferences that switch it off.
 *
 * The app picks a plan per running target from [SUPPORTED]; the module's retirement checks the
 * same [SUPPORTED] before it lets go of anything. One file on purpose - two copies would let the
 * app ask a process the module refuses, or the other way round.
 */
object HotReloadPolicy {
    /** Bumped when the extras or the saved state change shape; the app sends the same number. */
    const val PROTOCOL = 1

    const val KEY_PROTOCOL = "hr_protocol"
    const val KEY_BUILD = "hr_build_mark"
    /** Debug only: which step to fail on purpose. See HotReload. */
    const val KEY_FAULT = "hr_fi"

    /**
     * The app's question to one package's processes: which of you went inert? Only an inert
     * generation registers for it (HotReload.goInert), so a healthy process has no receiver and
     * the ordered broadcast comes straight back empty. LSPosed reports such a process as up to
     * date - the adoption failed after its part was done - so this is the only way to learn it.
     */
    const val ACTION_INERT = "com.os4.musiccover.INERT"
    /** The answer's process names, accumulated across the package's processes. */
    const val KEY_INERT_PROCS = "hr_inert_procs"

    /**
     * Processes (not packages) whose retirement and adoption are implemented and have passed
     * the on-device matrix: Apple Music, 背屏, 高德, AOD, 小爱, and the wallpaper process.
     * The module matches the exact process name.
     *
     * SystemUI (`com.android.systemui`) is intentionally omitted so module updates trigger a clean
     * SystemUI restart instead of in-place hot reload, avoiding stale constructor-captured
     * singletons (e.g. ShadeSwitchControllerImpl, ModalControllerImpl, wallpaper observers).
     */
    @JvmField
    val SUPPORTED: Set<String> = setOf(
        "com.apple.android.music",
        "com.xiaomi.subscreencenter",
        "com.autonavi.minimap",
        "com.autonavi.minimap:locationservice",
        "com.autonavi.minimap:widgetProvider",
        "com.miui.aod",
        "com.miui.personalassistant",
        "com.miui.miwallpaper",
    )

    /**
     * Released version codes whose retirement is known to be broken.
     *
     * <p>Read by the generation that comes after one: the retiring build's version code travels
     * in the saved state, and a build named here is not adopted from - by then its retirement
     * has already run, so the new generation goes inert and the app's 「需要重启」 card restarts
     * the process. A build that crashes on its way in needs no entry: the module's own breaker
     * (HotReload's pending/blocked files) catches that.
     */
    @JvmField
    val BROKEN_RETIRE: Set<Int> = emptySet()

    /**
     * The first release that ships the whole matrix: every supported process reloads in place,
     * the circuit breaker is enforced, and the wallpaper process was verified on device.
     *
     * <p>A record for the release notes, not a gate: nothing compares it at runtime. An older
     * module build cannot read a constant compiled into a newer one, so a runtime check here
     * could never refuse anything that a build without it would accept.
     */
    const val FIRST_HOT_RELOAD_VERSION = 947058
}
