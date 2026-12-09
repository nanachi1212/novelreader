package app.novelreader.platform

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.Manifest
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.novelreader.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChmPickerTest {
    private val device = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun nodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for (i in 0 until root.childCount) root.getChild(i)?.let { yieldAll(nodes(it)) }
    }

    private fun find(label: String, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 20000
        var visible = emptyList<String>()
        do {
            device.rootInActiveWindow?.let { root ->
                val current = nodes(root).filter { it.isVisibleToUser }.toList()
                current.firstOrNull(match)?.let { return it }
                visible = current.flatMap { listOfNotNull(it.text, it.contentDescription) }.map { it.toString() }
            }
            SystemClock.sleep(200)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Missing $label. Visible: $visible")
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val bounds = Rect().also(node::getBoundsInScreen)
        tap(bounds.centerX(), bounds.centerY())
    }

    private fun tap(x: Int, y: Int) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            device.executeShellCommand("input tap $x $y")
        ).use { it.readBytes() }
        device.waitForIdle(400, 10000)
    }

    @Test fun externalChmAppearsInChooserAndOpensChineseBody() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) device.grantRuntimePermission(
            context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        context.startActivity(Intent().setClassName(instrumentation.context.packageName,
            "app.novelreader.platform.ExternalChmSender").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        tap(find("reader in Android chooser") {
            it.packageName != context.packageName && it.text?.toString() == "輕閱"
        })
        try {
            find("Chinese body from externally granted CHM") {
                it.packageName == context.packageName && it.text?.contains("測試首頁 Big5") == true
            }
        } finally {
            instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<MainActivity>().forEach { it.finish() }
            }
        }
    }

    @Test fun viewFiltersMatchChmWithoutClaimingOtherExtensions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun matches(path: String, mime: String?): Boolean {
            val uri = Uri.Builder().scheme("content").authority("example.files").appendPath(path).build()
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
            return context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .any { it.activityInfo.name == MainActivity::class.java.name }
        }
        assertTrue(matches("17", "application/vnd.ms-htmlhelp"))
        assertTrue(matches("17", "application/octet-stream"))
        assertTrue(matches("目錄/規則.2.34.CHM", "application/x-picker-help"))
        assertTrue(matches("目錄/規則.2.34.chm", null))
        org.junit.Assert.assertFalse(matches("規則.chm.png", "image/png"))
        org.junit.Assert.assertFalse(matches("photo.png", null))
    }

    @Test fun selectChmWithUnrecognizedMimeFromSystemPicker() =
        openDocument("PickerSample.chm", "歡迎光臨正文", folder = false) { scenario ->
            val frame = Rect()
            scenario.onActivity { it.window.decorView.getWindowVisibleDisplayFrame(frame) }
            tap(frame.centerX(), frame.centerY())
            val back = find("reader title bar") { it.contentDescription?.toString() == "返回書架" }
            val title = Rect().also(back::getBoundsInScreen)
            assertTrue("Title bar overlaps system status bar: $title, frame $frame", title.top >= frame.top)
            for (label in listOf("目錄", "上一章", "下一章", "書籤", "搜尋", "Aa")) {
                val button = find(label) { it.text?.toString() == label || it.contentDescription?.toString() == label }
                val bounds = Rect().also(button::getBoundsInScreen)
                assertTrue("$label outside upper toolbar: $bounds, title $title, frame $frame",
                    frame.contains(bounds) && bounds.top >= title.bottom && bounds.bottom < frame.centerY())
            }
            tap(find("bookmark button") { it.text?.toString() == "書籤" })
            find("bookmarks opened by touch") { it.text?.toString() == "加入目前位置" }
        }

    @Test fun selectPdfFromSystemPicker() =
        openDocument("ReadablePdf.pdf", "Readable PDF page", folder = false)

    @Test fun selectChmInsideReaderAfterFolderGrant() =
        openDocument("PickerSample.chm", "歡迎光臨正文", folder = true)

    @Test fun selectPdfInsideReaderAfterFolderGrant() =
        openDocument("ReadablePdf.pdf", "Readable PDF page", folder = true)

    private fun openDocument(
        name: String, expected: String, folder: Boolean,
        afterOpen: (ActivityScenario<MainActivity>) -> Unit = {},
    ) {
        if (Build.VERSION.SDK_INT >= 33) device.grantRuntimePermission(
            "app.novelreader", Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            find("bookshelf") { it.text?.toString() == "書架" }
            // Some Compose versions omit the extended FAB in the accessibility tree.
            // Tap its visible bottom-end position inside the activity's system insets.
            var x = 0
            var y = 0
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val frame = Rect().also(view::getWindowVisibleDisplayFrame)
                val dp = view.resources.displayMetrics.density
                x = frame.right - (72 * dp).toInt()
                y = frame.bottom - ((if (folder) 112 else 44) * dp).toInt()
            }
            tap(x, y)
            // DocumentsUI may reopen the previously visited directory.
            val entry = find("picker") {
                it.packageName.toString().endsWith(".documentsui") &&
                    (it.text?.toString() in listOf(name, "電子書", "CHM picker test") ||
                        it.className == "android.widget.ImageButton" && it.isClickable)
            }
            val current = device.rootInActiveWindow?.let { root ->
                nodes(root).filter { it.isVisibleToUser }.mapNotNull { it.text?.toString() }.toList()
            }.orEmpty()
            if (name !in current) {
                if ("電子書" !in current) {
                    if ("CHM picker test" !in current) tap(entry)
                    tap(find("test provider") { it.text?.toString() == "CHM picker test" })
                }
                tap(find("ebook directory") { it.text?.toString() == "電子書" })
            }
            // The new DocumentsUI can briefly show the previous provider's rows while
            // switching roots. Use the settled file list to confirm folder navigation.
            if (!folder) {
                val listing = find("sample file or its directory") {
                    it.packageName.toString().endsWith(".documentsui") &&
                        (it.text?.toString() == name || (it.text?.toString() == "電子書" &&
                            it.viewIdResourceName?.endsWith("/title") == true))
                }
                if (listing.text?.toString() != name) tap(listing)
            }
            if (folder) {
                tap(find("use this folder") { it.text?.toString().equals("Use this folder", true) })
                tap(find("confirm access") { it.text?.toString().equals("Allow", true) })
            }
            val book = find(name) {
                val packageName = it.packageName.toString()
                (if (folder) packageName == "app.novelreader" else packageName.endsWith(".documentsui")) &&
                    it.text?.contains(name) == true
            }
            assertTrue("Disabled file: $name", book.isEnabled)
            tap(book)
            if (folder) tap(find("import one book") { it.text?.toString() == "匯入（1 本）" })
            find("decoded first page") {
                it.packageName == "app.novelreader" && it.text?.contains(expected) == true
            }
            afterOpen(scenario)
        }
    }
}
