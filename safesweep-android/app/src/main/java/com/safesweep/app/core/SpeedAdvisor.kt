package com.safesweep.app.core

/** What the phone reports about itself. Everything here is read-only. */
data class PhoneState(
    val totalBytes: Long,
    val freeBytes: Long,
    val uptimeMs: Long,
    val lowMemory: Boolean,
    val powerSaver: Boolean,
    val overheating: Boolean,
    /** Names of accessibility services switched on (they can slow every screen). */
    val accessibilityServices: List<String>,
    /** null when Usage access is off. */
    val unusedApps: Int?,
    val busyBackgroundApps: Int?,
)

enum class TipAction { CLEAN, UNUSED_APPS, BACKGROUND_APPS, BATTERY_SAVER, ACCESSIBILITY, NONE }

data class SpeedTip(val title: String, val detail: String, val ok: Boolean, val action: TipAction = TipAction.NONE)

/** Turns [PhoneState] into plain advice, limited to things that really affect speed. */
object SpeedAdvisor {
    private const val GB = 1024L * 1024 * 1024
    private const val DAY = 24L * 3600 * 1000

    /** 15% free is comfortable; on big phones 20 GB is plenty whatever the percentage. */
    fun targetFree(total: Long): Long = minOf(total * 15 / 100, 20 * GB)

    fun isLowOnSpace(total: Long, free: Long) = total > 0 && free < targetFree(total)

    /** Problems first, then the checks that passed. */
    fun evaluate(s: PhoneState): List<SpeedTip> {
        val tips = ArrayList<SpeedTip>()

        val target = targetFree(s.totalBytes)
        tips += if (isLowOnSpace(s.totalBytes, s.freeBytes)) SpeedTip(
            "Free up ${formatBytes(target - s.freeBytes)}",
            "You have ${formatBytes(s.freeBytes)} free. Phones slow down when storage is nearly full; " +
                "aim for at least ${formatBytes(target)}. Items in the Recycle bin still use space until you empty it.",
            ok = false, action = TipAction.CLEAN,
        ) else SpeedTip(
            "Plenty of free storage", "${formatBytes(s.freeBytes)} free. Deleting more won't make the phone faster.", ok = true,
        )

        val days = s.uptimeMs / DAY
        tips += if (days >= 7) SpeedTip(
            "Restart your phone", "It has been on for $days days. A restart clears stuck apps and memory leaks.", ok = false,
        ) else SpeedTip("Restarted recently", "On for ${if (days < 1) "less than a day" else "$days day(s)"}.", ok = true)

        if (s.overheating) tips += SpeedTip(
            "Your phone is hot",
            "Android slows the processor down to cool it. Take it out of the sun or off charge for a while.", ok = false,
        )
        if (s.powerSaver) tips += SpeedTip(
            "Battery saver is on", "It slows the phone down on purpose. Turn it off when you don't need it.",
            ok = false, action = TipAction.BATTERY_SAVER,
        )
        if (s.lowMemory) tips += SpeedTip(
            "Memory is short right now",
            "Too much is running at once. Look at what's busy in the background, or restart.",
            ok = false, action = TipAction.BACKGROUND_APPS,
        )
        if (s.accessibilityServices.isNotEmpty()) tips += SpeedTip(
            "Apps with accessibility access",
            "${s.accessibilityServices.joinToString()}. These can slow every screen. Keep the ones you rely on and " +
                "switch off any you don't recognise.",
            ok = false, action = TipAction.ACCESSIBILITY,
        )
        s.busyBackgroundApps?.let {
            tips += if (it > 0) SpeedTip(
                "$it app(s) busy in the background",
                "They ran for over an hour in the background this week. That's normal for music or fitness " +
                    "apps; for others, restrict them.",
                ok = false, action = TipAction.BACKGROUND_APPS,
            ) else SpeedTip("No apps hogging the background", "None ran for over an hour this week.", ok = true)
        }
        s.unusedApps?.let {
            tips += if (it > 0) SpeedTip(
                "$it app(s) you haven't opened in 30+ days",
                "Uninstalling them frees space and stops their background work.", ok = false, action = TipAction.UNUSED_APPS,
            ) else SpeedTip("No unused apps", "You've opened everything in the last 30 days.", ok = true)
        }
        return tips.sortedBy { it.ok }
    }
}
