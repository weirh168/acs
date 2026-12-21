package com.wangzan101.mika.task

import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import com.wangzan101.mika.cap.sandbox.SandboxDirs

/** 监听全局插件目录，ui.json/plugin.json 变化后通知聊天页刷新声明式槽位。 */
class PluginFileWatcher(context: Context, private val onChange: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val root = java.io.File(SandboxDirs(context).rootfs, "opt/mika/plugins")
    private var lastSnapshot = snapshot()
    private val observer = runCatching {
        if (!root.isDirectory) return@runCatching null
        object : FileObserver(
            root.absolutePath,
            CLOSE_WRITE or CREATE or DELETE or MOVED_TO or MOVED_FROM,
        ) {
            override fun onEvent(event: Int, path: String?) {
                handler.post { onChange() }
            }
        }
    }.getOrNull()
    private val poll = object : Runnable {
        override fun run() {
            val next = snapshot()
            if (next != lastSnapshot) {
                lastSnapshot = next
                onChange()
            }
            handler.postDelayed(this, POLL_MS)
        }
    }

    private fun snapshot(): Long =
        if (!root.isDirectory) 0L
        else root.walkTopDown().filter { it.isFile }.sumOf {
            it.lastModified() + it.length() + it.relativeTo(root).path.hashCode()
        }

    fun start() {
        runCatching { observer?.startWatching() }
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, POLL_MS)
    }

    fun stop() {
        runCatching { observer?.stopWatching() }
        handler.removeCallbacks(poll)
    }

    private companion object {
        const val POLL_MS = 1500L
    }
}
