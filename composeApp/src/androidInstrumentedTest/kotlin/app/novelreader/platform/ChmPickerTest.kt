package app.novelreader.platform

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
    }

    @Test fun selectChmWithUnrecognizedMimeFromSystemPicker() {
        if (Build.VERSION.SDK_INT >= 33) device.grantRuntimePermission(
            "app.novelreader", Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            find("bookshelf") { it.text?.contains("點「匯入書籍」") == true }
            // Some Compose versions omit the extended FAB in the accessibility tree.
            // Tap its visible bottom-end position inside the activity's system insets.
            var x = 0
            var y = 0
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val frame = Rect().also(view::getWindowVisibleDisplayFrame)
                val dp = view.resources.displayMetrics.density
                x = frame.right - (72 * dp).toInt()
                y = frame.bottom - (44 * dp).toInt()
            }
            tap(x, y)
            val navigation = find("picker navigation drawer") {
                it.packageName.toString().endsWith(".documentsui") &&
                    (it.text?.toString() == "CHM picker test" ||
                        (it.className == "android.widget.ImageButton" && it.isClickable))
            }
            if (navigation.text?.toString() != "CHM picker test") tap(navigation)
            tap(find("test book provider") { it.text?.toString() == "CHM picker test" })
            val book = find("CHM file") { it.text?.toString() == "PickerSample.chm" }
            assertTrue("System picker disabled the CHM", book.isEnabled)
            tap(book)
            find("decoded first chapter") {
                it.packageName == "app.novelreader" && it.text?.contains("歡迎光臨正文") == true
            }
        }
    }
}
