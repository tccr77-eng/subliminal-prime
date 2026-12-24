package com.safesweep.app

import android.app.job.JobScheduler
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Environment
import android.os.SystemClock
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.safesweep.app.core.AppAnalyzer
import com.safesweep.app.core.Category
import com.safesweep.app.core.Cleaner
import com.safesweep.app.core.JunkScanner
import com.safesweep.app.core.PhoneScan
import com.safesweep.app.core.SafetyGuard
import com.safesweep.app.core.Trash
import com.safesweep.app.core.deleteRecursivelySafely
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the real app on a real Android version, against the device's own shared storage. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val root = Environment.getExternalStorageDirectory()
    private val day = 24L * 3600 * 1000
    private val made = ArrayList<File>()

    private fun file(rel: String, bytes: Int, ageDays: Int, seed: Int = rel.hashCode()): File {
        val f = File(root, rel)
        assertTrue("mkdirs $rel", f.parentFile!!.isDirectory || f.parentFile!!.mkdirs())
        f.writeBytes(ByteArray(bytes) { (it * 31 + seed).toByte() })
        assertTrue(f.setLastModified(System.currentTimeMillis() - ageDays * day))
        made += f
        return f
    }

    @Before @After
    fun tidy() {
        made.forEach { it.delete() }
        File(root, Trash.DIR_NAME).deleteRecursivelySafely()
        File(root, "Android/media/com.gone.app").deleteRecursivelySafely()
        File(root, "Android/media/com.whatsapp").deleteRecursivelySafely()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        SystemClock.sleep(400)
        val b = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val f = File(root, "Pictures/SafeSweepShots/$name.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun waitFor(text: String) = rule.waitUntil(30_000) {
        rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun scrollTo(text: String) =
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true))

    @Test
    fun fullWalkThrough() {
        val junk = file("Download/film.mp4.crdownload", 900_000, 20)
        val log = file("Documents/trace.log", 5_000, 5)
        val a = file("Download/a.zip", 700_000, 200, seed = 7)
        val b = file("Download/b.zip", 700_000, 190, seed = 7)
        val photo = file("DCIM/Camera/IMG_1.jpg", 50_000, 10)
        val shotFile = file("Pictures/Screenshots/old.png", 70_000, 120)

        waitFor("Scan now")
        rule.onNodeWithText("Scan now").performClick()
        waitFor("Scan again")
        scrollTo("Duplicate files")
        shot("1-scan")
        rule.onNodeWithText("Clean 2 items", substring = true).performClick()
        shot("2-confirm")
        rule.onAllNodesWithText("Clean").filterToOne(hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(30_000) { !junk.exists() && !log.exists() }
        for (f in listOf(a, b, photo, shotFile)) assertTrue("must stay: $f", f.exists())
        scrollTo("Empty bin and free")
        shot("3-done")

        rule.onNodeWithText("Speed").performClick()
        waitFor("Restarted recently")
        shot("4-speed")
        rule.onNodeWithText("Apps").performClick()
        waitFor("Biggest caches")
        shot("5-apps")
        rule.onNodeWithText("Unused 30+ days").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Busy in background").performClick(); rule.waitForIdle()
        scrollToChip("Pre-installed")
        shot("6-preinstalled")

        rule.onNodeWithText("Recycle bin").performClick()
        waitFor("film.mp4.crdownload")
        shot("7-bin")
        rule.onAllNodesWithText("Restore").onFirst().performClick()
        rule.waitUntil(30_000) { junk.exists() || log.exists() }

        rule.activityRule.scenario.recreate() // rotation / theme change
        waitFor("Recycle bin")
        rule.onNodeWithText("Empty now to free space").performClick()
        rule.onNodeWithText("Empty").performClick()
        waitFor("The recycle bin is empty.")
        rule.onNodeWithText("The recycle bin is empty.").assertIsDisplayed()
        assertEquals(1, listOf(junk, log).count { it.exists() })
    }

    private fun scrollToChip(label: String) {
        rule.onNodeWithText(label).performScrollTo().performClick(); rule.waitForIdle()
    }

    /** Regression for the freeze on real phones: thousands of results, then tick by tapping like a person. */
    @Test
    fun tickingWithThousandsOfResultsStaysResponsive() {
        repeat(6_000) { i ->
            File(root, "Download/many/shot$i.pdf").apply {
                if (i == 0) parentFile!!.mkdirs()
                writeBytes(byteArrayOf(i.toByte(), (i shr 8).toByte()))
                setLastModified(System.currentTimeMillis() - 200 * day)
                made += this
            }
        }
        waitFor("Scan now")
        rule.onNodeWithText("Scan now").performClick()
        waitFor("Scan again")
        scrollTo("Old downloads")
        val box = { rule.onNodeWithContentDescription("Select all Old downloads") }
        var worst = 0L
        repeat(6) {
            val t = SystemClock.elapsedRealtime()
            box().performClick(); rule.waitForIdle()
            worst = maxOf(worst, SystemClock.elapsedRealtime() - t)
        }
        box().performClick()
        waitFor("Clean 6000 items")
        shot("8-many-ticked")
        assertTrue("slowest tick took $worst ms", worst < 2_000)
        rule.onNodeWithText("Clean 6000 items", substring = true).performClick()
        rule.onAllNodesWithText("Clean").filterToOne(hasAnyAncestor(isDialog())).performClick()
        waitFor("Cleaning…")
        shot("9-cleaning")
        rule.waitUntil(300_000) { File(root, "Download/many").list().isNullOrEmpty() }
        assertEquals(6_000, Trash(SafetyGuard(root)).list().size)
        File(root, "Download/many").delete()
    }

    private fun photo(name: String, ageSeconds: Long, seed: Long, quality: Int, dark: Boolean = false): File {
        val b = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val r = java.util.Random(seed)
        val p = Paint()
        for (y in 0 until 60) for (x in 0 until 80) {
            val v = if (dark) r.nextInt(12) else 30 + r.nextInt(200)
            p.color = Color.rgb(v, v, v)
            c.drawRect(x * 20f, y * 20f, x * 20f + 20, y * 20f + 20, p)
        }
        return File(root, "DCIM/Camera/$name").apply {
            parentFile!!.mkdirs()
            outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            setLastModified(System.currentTimeMillis() - 5 * day - ageSeconds * 1000)
            made += this
        }
    }

    @Test
    fun photoCheckPreviewAndPutEverythingBack() {
        val best = photo("p1.jpg", 10, 5, 100)
        val lesser = photo("p2.jpg", 9, 5, 90)
        val other = photo("p3.jpg", 8, 77, 95)
        for (f in listOf(best, lesser, other)) assertTrue("${f.name} ${f.length()}", f.length() > 100 * 1024)
        waitFor("Scan now")
        rule.onNodeWithText("Also check photos (slower)", substring = true).performClick()
        rule.onNodeWithText("Scan now").performClick()
        waitFor("Scan again")
        scrollTo("Similar photos")
        rule.onNodeWithText("Similar photos").performClick()
        rule.waitForIdle()
        scrollTo("p2.jpg")
        shot("10-similar")
        assertTrue(rule.onAllNodesWithText("p3.jpg").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithContentDescription("Preview p2.jpg").performClick()
        waitFor("The one that stays: p1.jpg")
        SystemClock.sleep(1500)
        shot("11-compare")
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithContentDescription("Select all Similar photos").performScrollTo().performClick()
        rule.onNodeWithText("Clean 1 items", substring = true).performClick()
        rule.onAllNodesWithText("Clean").filterToOne(hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(30_000) { !lesser.exists() }
        assertTrue(best.exists() && other.exists())
        scrollTo("What's using your space")
        shot("12-usage")
        rule.onNodeWithText("Recycle bin").performClick()
        waitFor("Put everything back")
        rule.onNodeWithText("Put everything back").performClick()
        rule.waitUntil(30_000) { lesser.exists() }
    }

    @Test
    fun weeklyTidyOnlyMovesClearJunk() {
        val junk = file("Download/x.crdownload", 5_000, 30)
        val log = file("Documents/y.log", 5_000, 30)
        val keep = listOf(file("Download/letter.pdf", 5_000, 400), file("DCIM/Camera/z.jpg", 5_000, 400),
            file("Pictures/Screenshots/s.png", 5_000, 400), file("Download/v.mp4", 5_000, 400))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val rep = PhoneScan.autoTidy(ctx, SafetyGuard(root)) { false }
        assertEquals(rep.failures.toString(), 2, rep.itemsDone)
        assertFalse(junk.exists() || log.exists())
        keep.forEach { assertTrue(it.path, it.exists()) }
        assertEquals(2, Trash(SafetyGuard(root)).list().size)
    }

    /** Moves out of Android/media and back again are the riskiest file operations, so prove them on-device. */
    @Test
    fun chatMediaAndLeftoversRoundTrip() {
        val wa = "Android/media/com.whatsapp/WhatsApp"
        val old = file("$wa/Media/WhatsApp Video/old.mp4", 400_000, 300)
        val status = file("$wa/Media/.Statuses/seen.jpg", 9_000, 5)
        val backup = file("$wa/Databases/msgstore.db.crypt15", 400_000, 300)
        val gone = file("Android/media/com.gone.app/x.jpg", 9_000, 5)
        val before = old.readBytes()

        val guard = SafetyGuard(root)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val installed = AppAnalyzer.installedPackageNames(ctx)
        assertTrue("implausible app list: ${installed.size}", installed.size > 20 && ctx.packageName in installed)
        val items = JunkScanner(guard, installed + "com.whatsapp").scan().items.filter {
            it.category in setOf(Category.CHAT_MEDIA, Category.CHAT_CACHE) || it.file.name == "com.gone.app"
        }
        assertEquals(setOf(old.name, status.name, "com.gone.app"), items.map { it.file.name }.toSet())
        val trash = Trash(guard)
        val rep = Cleaner(guard, trash).clean(items)
        assertEquals(rep.failures.toString(), 3, rep.itemsDone)
        assertFalse(old.exists()); assertFalse(gone.exists()); assertTrue(backup.exists())

        trash.list().forEach { assertNull(trash.restore(it)) }
        assertTrue(before.contentEquals(old.readBytes()))
        assertTrue(status.exists()); assertTrue(gone.exists())
    }

    /** The read-only app and phone checks work, and the daily Recycle bin job is scheduled. */
    @Test
    fun readsPhoneStateAndSchedulesPurge() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(AppAnalyzer.hasUsageAccess(ctx))
        val apps = AppAnalyzer.loadApps(ctx)
        assertTrue(apps.any { it.appBytes > 0 })
        val state = AppAnalyzer.phoneState(ctx, apps)
        assertTrue(state.totalBytes > state.freeBytes && state.freeBytes > 0)
        assertNotNull(ctx.getSystemService(JobScheduler::class.java).getPendingJob(1))
    }
}
