package com.safesweep.app.core

import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Performs the clean-up the user confirmed. Every item is re-checked right before it is touched:
 *  - it must pass [SafetyGuard] again
 *  - a file must still have exactly the size and timestamp it had when scanned
 *    (if an app wrote to it since, it's skipped)
 *  - a duplicate is only removed while its kept copy is still there, unchanged
 *  - a leftover folder is only removed while its app is still not installed
 *  - an "empty folder" must still be empty (and plain File.delete() refuses non-empty folders anyway)
 */
class Cleaner(
    private val guard: SafetyGuard,
    private val trash: Trash,
    /** Fresh check at clean time. If it can't tell, it should say true (= leave the folder alone). */
    private val isInstalled: (packageName: String) -> Boolean = { false },
) {

    fun clean(items: List<JunkItem>, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): CleanReport {
        var freed = 0L
        var trashed = 0L
        var done = 0
        val failures = ArrayList<Pair<JunkItem, String>>()

        // Empty folders last and deepest first, so a nest of empty folders goes in one pass.
        val ordered = items.filter { it.category != Category.EMPTY_FOLDERS } +
            items.filter { it.category == Category.EMPTY_FOLDERS }.sortedByDescending { it.path.count { c -> c == '/' } }

        ordered.forEachIndexed { index, item ->
            progress(index, items.size)
            // One awkward file must never stop the rest or crash the app.
            try {
                val f = item.file
                val reason = guard.checkDeletable(f, item.category.scope)
                when {
                    reason != null -> failures += item to "Skipped: $reason"
                    !Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS) -> failures += item to "Already gone"
                    item.isDirectory != f.isDirectory -> failures += item to "Skipped: changed since scan"
                    !item.isDirectory && (f.length() != item.size || f.lastModified() != item.lastModified) ->
                        failures += item to "Skipped: changed since scan"

                    item.category in NEEDS_KEEPER && !keeperIntact(item) ->
                        failures += item to "Skipped: the copy to keep has changed or gone"
                    item.category == Category.LEFTOVER_APP_FOLDERS && isInstalled(f.name) ->
                        failures += item to "Skipped: this app is installed"

                    item.category == Category.EMPTY_FOLDERS -> {
                        if (f.listFiles()?.isEmpty() == true && f.delete()) done++
                        else failures += item to "Skipped: folder is no longer empty"
                    }

                    item.category.useTrash -> {
                        val err = trash.moveIn(f)
                        if (err == null) { trashed += item.size; done++ } else failures += item to err
                    }

                    else -> { // regenerable cache files only (thumbnails)
                        if (f.isFile && f.delete()) { freed += item.size; done++ }
                        else failures += item to "Could not delete"
                    }
                }
            } catch (e: Exception) {
                failures += item to "Skipped: ${e.javaClass.simpleName}"
            }
        }
        progress(items.size, items.size)
        return CleanReport(freed, trashed, done, failures)
    }

    private companion object {
        val NEEDS_KEEPER = setOf(Category.DUPLICATES, Category.SIMILAR_PHOTOS)
    }

    private fun keeperIntact(item: JunkItem): Boolean {
        val k = item.keeper ?: return false
        return k.file.path != item.path && !guard.isSymlink(k.file) && k.file.isFile &&
            k.file.length() == k.size && k.file.lastModified() == k.lastModified
    }
}
