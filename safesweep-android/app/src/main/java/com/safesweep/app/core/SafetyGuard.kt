package com.safesweep.app.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * The last line of defence. EVERY delete or move SafeSweep performs is checked here first,
 * both when the scan finds a file and again right before it is touched.
 *
 * Layer 1 (Android itself): a normal, non-root app physically cannot write to /system, /data,
 * /vendor, the boot partitions or other apps' private storage. That is what makes bricking
 * impossible, whatever bugs this app might have.
 *
 * Layer 2 (this class), for the shared storage we *can* write to:
 *  - only paths strictly inside the storage root, resolved canonically (no ".." or symlink escapes)
 *  - never follows or deletes through symbolic links
 *  - never the storage root itself, nor standard folders (DCIM, Download, Pictures, ...) themselves
 *  - never anything under Android/ (app data, OBB game data), with two narrow exceptions:
 *    a leftover Android/media/<package> folder of an app that is no longer installed, and
 *    single media files in the named WhatsApp/Telegram folders matched by [chatFileKind]
 *  - never an encrypted chat backup (*.crypt12, *.crypt14, *.crypt15 ...), wherever it is
 *  - never our own recycle bin (that is managed only by [Trash])
 */
class SafetyGuard(storageRoot: File) {

    enum class Scope { NORMAL, LEFTOVER_MEDIA, CHAT_MEDIA }
    enum class ChatFileKind { CACHE, MEDIA }

    val root: File = storageRoot.canonicalFile

    fun isSymlink(f: File): Boolean = try {
        Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        true // if we can't tell, assume the worst
    }

    fun canonicalOrNull(f: File): File? = try {
        f.canonicalFile
    } catch (e: IOException) {
        null
    }

    /** Path of [f] relative to the storage root, or null if it is not strictly inside it. */
    fun relativePath(f: File): String? {
        val c = canonicalOrNull(f) ?: return null
        val rootPath = root.path
        if (!c.path.startsWith(rootPath + File.separator)) return null
        val rel = c.path.substring(rootPath.length + 1)
        return rel.ifEmpty { null }
    }

    fun isInsideRoot(f: File): Boolean = relativePath(f) != null

    /**
     * Returns null when [f] may be deleted/moved, otherwise a human readable reason why not.
     * @param scope which exception to the "never under Android/" rule applies, if any.
     */
    fun checkDeletable(f: File, scope: Scope = Scope.NORMAL): String? {
        if (isSymlink(f)) return "is a symbolic link"
        // Also refuse if any parent directory (inside the root) is a symlink:
        // canonical resolution would otherwise silently redirect us somewhere else.
        val abs = f.absoluteFile
        var p: File? = abs.parentFile
        while (p != null && p.path.length > root.path.length) {
            if (isSymlink(p)) return "is inside a symbolic link"
            p = p.parentFile
        }
        val rel = relativePath(f) ?: return "outside the user storage area"
        val parts = rel.split(File.separatorChar).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "is the storage root"
        val first = parts[0].lowercase()

        if (first == Trash.DIR_NAME.lowercase()) return "is inside the recycle bin"

        if (CHAT_BACKUP_RE.containsMatchIn(parts.last())) return "is a chat backup"
        val lower = parts.map { it.lowercase() }
        val chatRoot = lower.indexOfFirst { it.startsWith("whatsapp") }
        if (chatRoot >= 0 && lower.drop(chatRoot + 1).any { it == "databases" || it == "backups" })
            return "is in a chat backup folder"

        if (first == "android") {
            if (scope == Scope.CHAT_MEDIA && chatFileKind(parts) != null &&
                Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return null
            if (scope == Scope.LEFTOVER_MEDIA &&
                parts.size == 3 &&
                parts[1].lowercase() == "media" &&
                looksLikePackageName(parts[2])
            ) return null
            return "is an Android system/app folder"
        }
        if (scope != Scope.NORMAL) return "is not where this category looks"

        if (parts.size == 1 && first in PROTECTED_TOP_LEVEL &&
            Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) return "is a standard folder"

        return null
    }

    companion object {
        /** Standard top-level folders that must never be removed themselves. */
        val PROTECTED_TOP_LEVEL = setOf(
            "android", "dcim", "pictures", "download", "downloads", "music", "movies",
            "documents", "alarms", "notifications", "ringtones", "podcasts", "audiobooks",
            "recordings", "screenshots", "dcim", "bluetooth"
        )

        val CHAT_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger")
        private val CHAT_BACKUP_RE = Regex("\\.crypt\\d+$", RegexOption.IGNORE_CASE)
        private val CHAT_MEDIA_DIR_RE = Regex(
            "^(whatsapp|whatsapp business|telegram) " +
                "(images|video|video notes|animated gifs|audio|voice notes)$"
        )

        /**
         * Classifies a file under Android/media/<chat app>/. This is an allow-list: documents, stickers,
         * wallpapers, databases, backups and any folder we don't recognise return null and stay off limits.
         */
        fun chatFileKind(parts: List<String>): ChatFileKind? {
            if (parts.size < 5) return null
            val p = parts.map { it.lowercase() }
            if (p[0] != "android" || p[1] != "media" || p[2] !in CHAT_PACKAGES) return null
            if (p.last().startsWith(".")) return null // .nomedia and the like
            val dirs = p.subList(3, p.size - 1)
            return when {
                dirs.any { it == "databases" || it == "backups" } -> null
                dirs.any { it == ".statuses" || it == ".shared" } -> ChatFileKind.CACHE
                dirs.any { it.startsWith(".") } -> null
                dirs.any { CHAT_MEDIA_DIR_RE.matches(it) } -> ChatFileKind.MEDIA
                else -> null
            }
        }

        private val PACKAGE_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        fun looksLikePackageName(s: String) = PACKAGE_RE.matches(s)
    }
}
