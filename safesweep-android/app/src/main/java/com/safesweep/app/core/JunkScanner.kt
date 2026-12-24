package com.safesweep.app.core

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Walks shared storage and sorts candidates into [Category]s. Scanning NEVER modifies anything.
 *
 * Conservative rules:
 *  - Android/ is not walked (app data, OBB game files, app media), except the WhatsApp/Telegram
 *    media folders allowed by [SafetyGuard.chatFileKind]. The names of folders directly in
 *    Android/media are compared against installed apps, to find leftovers.
 *  - Hidden folders (".something") are not walked, except gallery ".thumbnails" caches,
 *    because apps often keep private data there.
 *  - Symbolic links are never followed.
 *  - Every candidate is also passed through [SafetyGuard.checkDeletable].
 */
class JunkScanner(
    private val guard: SafetyGuard,
    /** Installed package names, or null if unknown (then leftover detection is skipped). */
    private val installedPackages: Set<String>?,
    private val now: Long = System.currentTimeMillis(),
    private val config: Config = Config(),
    /** Looks at one photo, or null to skip the (slower) photo checks. */
    private val photoCheck: ((File) -> PhotoInfo?)? = null,
    /** Describes an APK. By default nothing is known about it, so it is listed but not pre-ticked. */
    private val apkVerdict: (File) -> ApkVerdict = { ApkVerdict(null, false) },
) {
    data class ApkVerdict(val note: String?, val redundant: Boolean)

    data class Config(
        val largeFileBytes: Long = 100L * 1024 * 1024,
        val oldDownloadDays: Int = 90,
        val oldScreenshotDays: Int = 90,
        val tempMinAgeHours: Int = 24,
        val incompleteMinAgeDays: Int = 7,
        val chatCacheMinAgeDays: Int = 2,
        val chatMediaMinAgeDays: Int = 180,
        val chatMediaMinBytes: Long = 256L * 1024,
        /** Thumbnails get rebuilt, so removing them is only worth it when storage is nearly full. */
        val preselectThumbnails: Boolean = false,
        val duplicateMinBytes: Long = 512L * 1024,
        val duplicateMaxBytes: Long = 2L * 1024 * 1024 * 1024,
        val photoMinBytes: Long = 100L * 1024,
        val similarWindowMs: Long = 2 * 60 * 1000L,
        val maxDepth: Int = 30,
    )

    private class Entry(val file: File, val rel: String, val size: Long, val mtime: Long)

    private val files = ArrayList<Entry>()
    private val emptyDirs = ArrayList<File>()
    private var scanned = 0
    private val usage = HashMap<String, Long>()

    fun scan(
        progress: (filesScanned: Int, current: String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): ScanResult {
        val start = System.currentTimeMillis()
        val items = ArrayList<JunkItem>()

        walk(guard.root, "", 0, progress, isCancelled)
        if (isCancelled()) return ScanResult(emptyList(), scanned, 0)

        // ---- per-file categories (first match wins) -----------------------------------
        val dupCandidates = ArrayList<Entry>()
        val provisional = HashMap<String, JunkItem>() // path -> large/old item (may be replaced by duplicate)
        val dayMs = 24L * 3600 * 1000
        for (e in files) {
            val relLower = e.rel.lowercase()
            val name = e.file.name.lowercase()
            val ext = name.substringAfterLast('.', "")
            val ageMs = now - e.mtime

            if (isThumbnailPath(relLower)) {
                // Never .nomedia: without it the previews would show up as photos in the gallery.
                if (ext in THUMB_EXT || name.startsWith(".thumbdata")) items += JunkItem(
                    e.file, e.size, e.mtime, Category.THUMBNAILS, preselected = config.preselectThumbnails)
                continue
            }
            // Android names these itself: .pending-<expiry>-name and .trashed-<expiry>-name (epoch seconds).
            val marked = if (isInHiddenDir(relLower)) null else MEDIASTORE_RE.matchEntire(e.file.name)
            if (marked != null) {
                val expires = (marked.groupValues[2].toLongOrNull() ?: Long.MAX_VALUE / 1000) * 1000
                val realName = marked.groupValues[3]
                if (marked.groupValues[1] == "trashed") {
                    val days = (expires - now) / dayMs
                    items += JunkItem(e.file, e.size, e.mtime, Category.SYSTEM_BIN,
                        note = if (expires > now) "$realName · Android removes it in about ${days + 1} days"
                        else "$realName · overdue for removal")
                } else if (expires < now && ageMs > config.incompleteMinAgeDays * dayMs) {
                    items += JunkItem(e.file, e.size, e.mtime, Category.INCOMPLETE_DOWNLOADS, note = realName)
                }
                continue
            }
            if (isInHiddenDir(relLower) || name.startsWith(".")) continue

            if (ext in APK_EXT) {
                if (ageMs > config.tempMinAgeHours * 3600L * 1000) { // younger: may still be downloading
                    val v = apkVerdict(e.file)
                    items += JunkItem(e.file, e.size, e.mtime, Category.APK_FILES, note = v.note, preselected = v.redundant)
                }
                continue
            }
            if (ext in PARTIAL_EXT) {
                if (ageMs > config.incompleteMinAgeDays * dayMs)
                    items += JunkItem(e.file, e.size, e.mtime, Category.INCOMPLETE_DOWNLOADS)
                continue
            }
            if (ext in TEMP_EXT && ageMs > config.tempMinAgeHours * 3600L * 1000) {
                items += JunkItem(e.file, e.size, e.mtime, Category.TEMP_FILES); continue
            }
            if (e.size in config.duplicateMinBytes..config.duplicateMaxBytes) dupCandidates += e
            if (relLower.startsWith("download/") && ageMs > config.oldDownloadDays * dayMs) {
                provisional[e.file.path] = JunkItem(e.file, e.size, e.mtime, Category.OLD_DOWNLOADS,
                    note = "${ageMs / dayMs} days old")
            } else if (isScreenshot(relLower) && ageMs > config.oldScreenshotDays * dayMs) {
                provisional[e.file.path] = JunkItem(e.file, e.size, e.mtime, Category.OLD_SCREENSHOTS,
                    note = "${ageMs / dayMs} days old")
            } else if (e.size >= config.largeFileBytes) {
                provisional[e.file.path] = JunkItem(e.file, e.size, e.mtime, Category.LARGE_FILES)
            }
        }

        // ---- duplicates: same size -> same first 64 KB -> same full SHA-256 --------------
        progress(scanned, "Checking for duplicates…")
        val inDuplicateSet = HashSet<String>()
        for (group in findDuplicates(dupCandidates, isCancelled)) {
            group.mapTo(inDuplicateSet) { it.file.path }
            val keeper = group.sortedWith(
                compareByDescending<Entry> { isCameraFolder(it.rel.lowercase()) }
                    .thenBy { it.mtime }
                    .thenBy { it.rel.length }
            ).first()
            // The kept copy must not be offered in any other category, or ticking both would lose the file.
            provisional.remove(keeper.file.path)
            for (e in group) if (e !== keeper) {
                provisional.remove(e.file.path)
                items += JunkItem(e.file, e.size, e.mtime, Category.DUPLICATES,
                    note = "Copy of ${keeper.rel}", keeper = Keeper(keeper.file, keeper.size, keeper.mtime))
            }
        }
        if (isCancelled()) return ScanResult(emptyList(), scanned, 0)
        if (photoCheck != null) checkPhotos(photoCheck, inDuplicateSet, provisional, items, progress, isCancelled)
        if (isCancelled()) return ScanResult(emptyList(), scanned, 0)
        items += provisional.values

        // ---- WhatsApp / Telegram media ---------------------------------------------------
        for (pkg in SafetyGuard.CHAT_PACKAGES) {
            // If the app is gone, the whole folder is offered as a leftover instead.
            if (installedPackages != null && pkg !in installedPackages) continue
            val dir = File(guard.root, "Android/media/$pkg")
            if (dir.isDirectory && !guard.isSymlink(dir)) {
                walkChat(dir, "Android/media/$pkg", 0, dayMs, items, progress, isCancelled)
            }
        }
        if (isCancelled()) return ScanResult(emptyList(), scanned, 0)

        // ---- leftovers of uninstalled apps in Android/media -----------------------------
        // A phone always has some packages: an empty list means the lookup failed, so skip.
        if (!installedPackages.isNullOrEmpty()) {
            val installedLower = installedPackages.mapTo(HashSet()) { it.lowercase() }
            val media = File(guard.root, "Android/media")
            media.listFiles()?.forEach { d ->
                if (d.isDirectory && !guard.isSymlink(d) &&
                    SafetyGuard.looksLikePackageName(d.name) && d.name.lowercase() !in installedLower
                ) {
                    val size = sizeOf(d, guard)
                    items += JunkItem(d, size, d.lastModified(), Category.LEFTOVER_APP_FOLDERS,
                        isDirectory = true, note = if (d.name.lowercase() in SafetyGuard.CHAT_PACKAGES)
                            "Careful: may hold your chat backups and photos"
                        else "App \"${d.name}\" is not installed")
                }
            }
        }

        // ---- empty folders ----------------------------------------------------------------
        for (d in emptyDirs) items += JunkItem(d, 0, d.lastModified(), Category.EMPTY_FOLDERS, isDirectory = true)

        // ---- final safety filter --------------------------------------------------------
        val safe = items.filter {
            guard.checkDeletable(it.file, it.category.scope) == null
        }.sortedByDescending { it.size }

        return ScanResult(safe, scanned, System.currentTimeMillis() - start,
            usage.filter { it.value > 0 }.toList().sortedByDescending { it.second })
    }

    private fun count(name: String, size: Long) {
        val kind = KINDS[name.substringAfterLast('.', "").lowercase()] ?: "Other files"
        usage[kind] = (usage[kind] ?: 0) + size
    }

    /**
     * Photos only match others taken moments apart, so different scenes that merely look alike never do.
     * Anything in a duplicate set is left out: its kept copy must not be offered again here.
     */
    private fun checkPhotos(
        check: (File) -> PhotoInfo?, skip: Set<String>, provisional: MutableMap<String, JunkItem>,
        out: MutableList<JunkItem>, progress: (Int, String) -> Unit, isCancelled: () -> Boolean,
    ) {
        val photos = files.filter {
            val rel = it.rel.lowercase()
            it.size >= config.photoMinBytes && it.file.path !in skip && !it.file.name.startsWith(".") &&
                isCameraFolder(rel) && !isScreenshot(rel) && !isInHiddenDir(rel) && !isThumbnailPath(rel) &&
                rel.substringAfterLast('.', "") in PHOTO_EXT
        }.sortedBy { it.mtime }
        var set = ArrayList<Pair<Entry, PhotoInfo>>()
        fun finishSet() {
            if (set.size > 1) {
                val keep = set.maxBy { it.first.size }.first
                provisional.remove(keep.file.path)
                for ((e, _) in set) if (e !== keep) {
                    provisional.remove(e.file.path)
                    out += JunkItem(e.file, e.size, e.mtime, Category.SIMILAR_PHOTOS,
                        note = "Like ${keep.file.name}", keeper = Keeper(keep.file, keep.size, keep.mtime))
                }
            } else set.firstOrNull()?.let { (e, info) ->
                PhotoCheck.problem(info)?.let { why ->
                    provisional.remove(e.file.path)
                    out += JunkItem(e.file, e.size, e.mtime, Category.POOR_PHOTOS, note = why)
                }
            }
            set = ArrayList()
        }
        photos.forEachIndexed { i, e ->
            if (isCancelled()) return
            if (i % 5 == 0) progress(scanned, "Looking at photo ${i + 1} of ${photos.size}")
            val info = check(e.file) ?: return@forEachIndexed
            val first = set.firstOrNull()
            // Compared with the first of the set, so a slowly changing scene can't chain together.
            if (first != null && (e.mtime - first.first.mtime > config.similarWindowMs ||
                    !PhotoCheck.looksSame(first.second, info))) finishSet()
            set += e to info
        }
        finishSet()
    }

    private fun walkChat(
        dir: File, rel: String, depth: Int, dayMs: Long, out: MutableList<JunkItem>,
        progress: (Int, String) -> Unit, isCancelled: () -> Boolean,
    ) {
        if (depth > config.maxDepth || isCancelled()) return
        for (c in dir.listFiles() ?: return) {
            if (guard.isSymlink(c)) continue
            val childRel = "$rel/${c.name}"
            if (c.isDirectory) {
                walkChat(c, childRel, depth + 1, dayMs, out, progress, isCancelled); continue
            }
            if (!c.isFile) continue
            scanned++
            if (scanned % 200 == 0) progress(scanned, childRel)
            count(c.name, c.length())
            val kind = SafetyGuard.chatFileKind(childRel.split('/')) ?: continue
            val size = c.length()
            val mtime = c.lastModified()
            val ageDays = (now - mtime) / dayMs
            if (kind == SafetyGuard.ChatFileKind.CACHE) {
                if (ageDays >= config.chatCacheMinAgeDays) out += JunkItem(c, size, mtime, Category.CHAT_CACHE)
            } else if (ageDays >= config.chatMediaMinAgeDays && size >= config.chatMediaMinBytes) {
                val sent = childRel.lowercase().contains("/sent/")
                out += JunkItem(c, size, mtime, Category.CHAT_MEDIA,
                    note = "$ageDays days old" + if (sent) " · sent by you" else "")
            }
        }
    }

    /** Returns true if [dir] holds nothing at all, or nothing but folders that are themselves empty. */
    private fun walk(
        dir: File, rel: String, depth: Int,
        progress: (Int, String) -> Unit, isCancelled: () -> Boolean,
    ): Boolean {
        if (depth > config.maxDepth || isCancelled()) return false
        val children = dir.listFiles() ?: return false // unreadable: skip, never guess
        var empty = true
        for (c in children) {
            if (guard.isSymlink(c)) { empty = false; continue }
            val childRel = if (rel.isEmpty()) c.name else "$rel/${c.name}"
            val lower = childRel.lowercase()
            if (c.isDirectory) {
                if ((depth == 0 && (lower == "android" || lower == Trash.DIR_NAME.lowercase())) ||
                    (c.name.startsWith(".") && !THUMB_DIR_RE.matches(lower))
                ) { empty = false; continue }
                if (!walk(c, childRel, depth + 1, progress, isCancelled)) empty = false
            } else {
                empty = false
                if (!c.isFile) continue
                files += Entry(c, childRel, c.length(), c.lastModified())
                count(c.name, files.last().size)
                scanned++
                if (scanned % 200 == 0) progress(scanned, childRel)
            }
        }
        if (empty && depth > 0 && !isInHiddenDir(rel.lowercase() + "/")) emptyDirs += dir
        return empty
    }

    private fun findDuplicates(candidates: List<Entry>, isCancelled: () -> Boolean): List<List<Entry>> {
        val result = ArrayList<List<Entry>>()
        val bySize = candidates.groupBy { it.size }.values.filter { it.size > 1 }
        for (sameSize in bySize) {
            if (isCancelled()) break
            val byHead = sameSize.groupBy { hash(it.file, HEAD_BYTES, isCancelled) }.filterKeys { it != null }.values
            for (sameHead in byHead) {
                if (sameHead.size < 2) continue
                val byFull = sameHead.groupBy { hash(it.file, Long.MAX_VALUE, isCancelled) }.filterKeys { it != null }.values
                byFull.filter { it.size > 1 }.forEach { result += it }
            }
        }
        return result
    }

    private fun hash(f: File, limit: Long, isCancelled: () -> Boolean): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { input ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (total < limit) {
                if (isCancelled()) return null
                val n = input.read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
                if (n <= 0) break
                md.update(buf, 0, n)
                total += n
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null // unreadable files are never reported as duplicates
    }

    companion object {
        private const val HEAD_BYTES = 64L * 1024
        val APK_EXT = setOf("apk", "apks", "xapk", "apkm")
        val TEMP_EXT = setOf("tmp", "temp", "log", "dmp", "hprof")
        val PARTIAL_EXT = setOf("crdownload", "opdownload", "part", "partial")
        private val PHOTO_EXT = setOf("jpg", "jpeg", "heic", "heif", "webp")
        private val KINDS = HashMap<String, String>().apply {
            for (e in listOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "dng", "bmp")) put(e, "Photos & pictures")
            for (e in listOf("mp4", "mkv", "mov", "3gp", "webm", "avi", "m4v")) put(e, "Videos")
            for (e in listOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac", "amr")) put(e, "Music & audio")
            for (e in listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "epub")) put(e, "Documents")
            for (e in listOf("zip", "rar", "7z", "gz", "tar", "apk", "apks", "xapk", "apkm")) put(e, "Zips & installers")
        }
        private val THUMB_EXT = setOf("jpg", "jpeg", "png", "webp")
        private val MEDIASTORE_RE = Regex("^\\.(pending|trashed)-(\\d+)-(.+)$")
        private val THUMB_RE = Regex("^(dcim|pictures|movies|music)/\\.thumbnails/.+")
        private val THUMB_DIR_RE = Regex("^(dcim|pictures|movies|music)/\\.thumbnails(/.*)?$")

        fun isThumbnailPath(relLower: String) = THUMB_RE.matches(relLower)

        /** True if any folder in the path starts with '.', ignoring thumbnail caches. */
        fun isInHiddenDir(relLower: String): Boolean {
            if (isThumbnailPath(relLower)) return false
            val segments = relLower.split('/')
            return segments.dropLast(1).any { it.startsWith(".") }
        }

        fun isScreenshot(relLower: String) =
            relLower.substringBeforeLast('/', "").split('/').any { it == "screenshots" }

        fun isCameraFolder(relLower: String) =
            relLower.startsWith("dcim/") || relLower.startsWith("pictures/")
    }
}
