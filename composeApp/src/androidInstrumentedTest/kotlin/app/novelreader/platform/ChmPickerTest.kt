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
                visible = current.mapNotNull { (it.text ?: it.contentDescription)?.toString() }
            }
            SystemClock.sleep(200)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Missing $label. Visible: $visible")
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val bounds = Rect().also(node::getBoundsInScreen)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            device.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")
        ).use { it.readBytes() }
    }

    @Test fun selectChmWithUnrecognizedMimeFromSystemPicker() {
        if (Build.VERSION.SDK_INT >= 33) device.grantRuntimePermission(
            "app.novelreader", Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(MainActivity::class.java).use {
            tap(find("import book") { it.text?.toString() == "匯入書籍" })
            tap(find("picker navigation drawer") {
                it.packageName.toString().endsWith(".documentsui") &&
                    it.className == "android.widget.ImageButton" && it.isClickable &&
                    (it.contentDescription.toString().contains("root", true) ||
                        it.contentDescription.toString().contains("navigation", true))
            })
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
