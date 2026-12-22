package io.legado.tracker

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.time.ZoneId

internal class ReaderService : AccessibilityService() {
    companion object {
        var running: ReaderService? = null
            private set
    }

    val pending = linkedMapOf<String, Book>()
    var collecting = false
    var notice = ""
    val identity = ReaderIdentity()
    private val handler = Handler(Looper.getMainLooper())
    private val timer = ReadingTimer { book, end, duration ->
        val zone = ZoneId.systemDefault()
        worker.execute {
            runCatching { store.add(book, end, duration, zone) }.onFailure {
                handler.post { notice = "记录保存失败，请检查手机剩余空间" }
            }
        }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) pause() else schedule(200)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (running !== this) {
            registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
            })
        }
        running = this
        schedule(100)
    }

    private var scheduledAt = Long.MAX_VALUE
    private val scheduled = Runnable {
        scheduledAt = Long.MAX_VALUE
        val reading = runCatching { inspect() }.getOrNull()
        timer.observe(reading, SystemClock.elapsedRealtime(), System.currentTimeMillis())
        if (reading != null) schedule(2000)
    }

    private fun schedule(delay: Long) {
        val at = SystemClock.uptimeMillis() + delay
        if (at >= scheduledAt) return
        handler.removeCallbacks(scheduled)
        scheduledAt = at
        handler.postAtTime(scheduled, at)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() != FANQIE) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            event.source?.let { node ->
                node.bookRow()?.let { identity.click(it, SystemClock.elapsedRealtime()) }
            }
        }
        schedule(170)
    }

    // Resource IDs in the published 7.4.9.32 client. Never fall back to timing the whole app.
    private fun AccessibilityNodeInfo.nodes(id: String) =
        findAccessibilityNodeInfosByViewId("$FANQIE:id/$id").filter { it.isVisibleToUser }

    private fun AccessibilityNodeInfo.label(id: String) =
        nodes(id).firstOrNull()?.text?.toString()?.trim()?.takeIf { it.length <= 160 }.orEmpty()

    private fun AccessibilityNodeInfo.bookRow(): Book? {
        val titles = nodes("jtj")
        if (titles.size != 1) return null
        val title = titles.first().text?.toString()?.trim()?.takeIf { it.length in 1..120 } ?: return null
        return Book(title, chapter = label("kcw"))
    }

    private fun inspect(): Book? {
        if (!getSystemService(PowerManager::class.java).isInteractive ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
        val root = rootInActiveWindow ?: return null
        if (root.packageName?.toString() != FANQIE) return null
        val counter = root.label("jxc")
        if (counter.isEmpty() && collecting && root.nodes("co").any { it.text?.toString() == "历史" }) {
            for (title in root.nodes("jtj")) {
                title.parent?.bookRow()?.let { pending[it.title] = it }
            }
        }
        val detail = root.label("jd0").takeIf { it.isNotBlank() }?.let {
            Book(it.substringBefore('（').ifBlank { it }, root.label("jbw"))
        }
        if (counter.isEmpty() && detail == null) return null
        val header = root.label("jfw")
        val paused = root.label("jf2") == "目录" ||
            root.findAccessibilityNodeInfosByText("广告").any { it.isVisibleToUser && it.text?.length in 2..10 }
        val book = identity.reader(root.windowId, SystemClock.elapsedRealtime(), header, counter, detail, paused)
        if (book != null) notice = "上次识别  ${book.title}"
        else if (counter.isNotEmpty() && !paused) notice = "未识别书名，可点记录指定当前书籍"
        return book
    }

    fun pause() {
        handler.removeCallbacks(scheduled)
        scheduledAt = Long.MAX_VALUE
        timer.observe(null, SystemClock.elapsedRealtime(), System.currentTimeMillis())
    }

    override fun onInterrupt() = pause()

    override fun onDestroy() {
        pause()
        if (running === this) {
            unregisterReceiver(screen)
            running = null
        }
        super.onDestroy()
    }
}
