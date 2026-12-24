package com.safesweep.app.core

import java.io.File

enum class Category(
    val title: String,
    val description: String,
    /** Pre-ticked after a scan. Only categories that are clearly junk. */
    val selectedByDefault: Boolean,
    /** Move to the recycle bin (restorable for 7 days) instead of deleting outright. */
    val useTrash: Boolean,
    /** Which parts of storage [SafetyGuard] lets this category touch. */
    val scope: SafetyGuard.Scope = SafetyGuard.Scope.NORMAL,
) {
    THUMBNAILS(
        "Thumbnail cache",
        "Preview images your gallery made. Android rebuilds them, so clearing them only helps when space is " +
            "short (they are pre-ticked only then).",
        selectedByDefault = true, useTrash = false,
    ),
    TEMP_FILES(
        "Temporary & log files",
        ".tmp / .log / crash-dump files more than a day old.",
        selectedByDefault = true, useTrash = true,
    ),
    INCOMPLETE_DOWNLOADS(
        "Abandoned downloads",
        "Half-finished downloads untouched for more than a week. They can't be opened.",
        selectedByDefault = true, useTrash = true,
    ),
    CHAT_CACHE(
        "Chat app leftovers",
        "Expired WhatsApp statuses you viewed and temporary sharing copies. Not your chats, photos or backups.",
        selectedByDefault = true, useTrash = true, scope = SafetyGuard.Scope.CHAT_MEDIA,
    ),
    APK_FILES(
        "Installer files (APKs)",
        "App install packages left in your storage. The apps themselves are not affected. Only installers for " +
            "apps you already have (same version or newer) are pre-ticked.",
        selectedByDefault = true, useTrash = true,
    ),
    LEFTOVER_APP_FOLDERS(
        "Leftovers of uninstalled apps",
        "Media folders left behind by apps you have removed. Review before cleaning — could contain old media from that app.",
        selectedByDefault = false, useTrash = true, scope = SafetyGuard.Scope.LEFTOVER_MEDIA,
    ),
    SYSTEM_BIN(
        "Already in your phone's bin",
        "Photos and files you deleted in your gallery or Files app that are still taking up space.",
        selectedByDefault = false, useTrash = true,
    ),
    CHAT_MEDIA(
        "Old chat photos, videos & audio",
        "WhatsApp and Telegram media over 6 months old. Often the biggest space user on a phone. Once removed it " +
            "no longer opens in the chat and may not download again, so review before cleaning.",
        selectedByDefault = false, useTrash = true, scope = SafetyGuard.Scope.CHAT_MEDIA,
    ),
    DUPLICATES(
        "Duplicate files",
        "Byte-for-byte identical copies (verified by SHA-256). One copy of each is always kept and never listed.",
        selectedByDefault = false, useTrash = true,
    ),
    SIMILAR_PHOTOS(
        "Similar photos",
        "Near-identical shots taken within two minutes of each other. The biggest file of each set is kept and " +
            "not listed. Tap a picture to compare before cleaning.",
        selectedByDefault = false, useTrash = true,
    ),
    POOR_PHOTOS(
        "Poor-quality photos",
        "Photos that look very blurry, almost black or almost white. The check can be wrong, so look first.",
        selectedByDefault = false, useTrash = true,
    ),
    OLD_DOWNLOADS(
        "Old downloads",
        "Files in Download not changed for 90+ days. Your files — review before cleaning.",
        selectedByDefault = false, useTrash = true,
    ),
    OLD_SCREENSHOTS(
        "Old screenshots",
        "Screenshots over 90 days old. Your files — review before cleaning.",
        selectedByDefault = false, useTrash = true,
    ),
    LARGE_FILES(
        "Large files",
        "Files over 100 MB. Your files — review before cleaning.",
        selectedByDefault = false, useTrash = true,
    ),
    EMPTY_FOLDERS(
        "Empty folders",
        "Folders with nothing in them. Tidies up but frees almost no space.",
        selectedByDefault = false, useTrash = false,
    );
}

data class JunkItem(
    val file: File,
    val size: Long,
    val lastModified: Long,
    val category: Category,
    val isDirectory: Boolean = false,
    val note: String? = null,
    /** Ticked after a scan. Usually the category default, but some items are judged one by one. */
    val preselected: Boolean = category.selectedByDefault,
    /** For duplicates and similar photos: the one that stays. Re-checked before this one is removed. */
    val keeper: Keeper? = null,
) {
    val path: String get() = file.path
}

data class Keeper(val file: File, val size: Long, val lastModified: Long)

data class ScanResult(
    val items: List<JunkItem>,
    val filesScanned: Int,
    val durationMs: Long,
    /** Space used by each kind of file the scan could see, biggest first. */
    val usage: List<Pair<String, Long>> = emptyList(),
)

data class CleanReport(
    val freedNow: Long,
    val movedToTrash: Long,
    val itemsDone: Int,
    val failures: List<Pair<JunkItem, String>>,
)

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var i = 0
    while (value >= 1024 && i < units.lastIndex) {
        value /= 1024.0
        i++
    }
    return if (value >= 100) "%.0f %s".format(value, units[i]) else "%.1f %s".format(value, units[i])
}
