package com.wangzan101.mika.voice

import android.content.Context
import android.content.Intent
import com.wangzan101.mika.core.cap.interpret.InterpretLine
import com.wangzan101.mika.core.cap.interpret.InterpretPort
import com.wangzan101.mika.core.cap.interpret.InterpretPorts
import com.wangzan101.mika.ui.LiveTranslateBoardActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把同传引擎接给 agent（core 侧只声明了 [InterpretPort]）。
 *
 * 两件事：开/停会话、把翻好的段落读出去。
 * 界面要在主线程碰（Activity 启动、浮层窗口），麦克风和网络在各自的协程里，所以入口统一切主线程。
 */

/**
 * 调试落盘：真机上 logcat 有时捞不到（release 变体可能剥日志、缓冲也会被刷掉），
 * 关键节点同时写一份到 `files/interp.log`，用 `adb pull` 就能看。
 */
object InterpLog {
    @Volatile private var dir: java.io.File? = null

    fun init(app: Context) {
        dir = java.io.File(app.filesDir, "interp.log")
    }

    fun w(line: String) {
        val f = dir ?: return
        runCatching {
            if (f.length() > 512 * 1024) f.delete()
            val ts = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.CHINA)
                .format(java.util.Date())
            f.appendText("[$ts] $line\n")
        }
    }
}

object InterpretPortImpl {

    fun install(app: Context) {
        InterpLog.init(app)
        InterpLog.w("install: 端口已装")
        android.util.Log.i("MIKA-INTERP", "agent 端口已装：translate_start / translate_stop / translate_transcript 可用")
        InterpretRuntime.initApp(app)
        InterpretPorts.port = object : InterpretPort {
            override suspend fun start(targetLang: String?, overlay: Boolean): String {
                InterpLog.w("agent 调 translate_start target=$targetLang overlay=$overlay")
                if (!InterpretConfig.hasKey(app)) return "还没填百炼 API Key"
                withContext(Dispatchers.Main) {
                    if (!targetLang.isNullOrBlank()) InterpretConfig.putTargetLang(app, targetLang)
                }
                return if (overlay) {
                    withContext(Dispatchers.Main) {
                        val err = InterpretRuntime.startOverlayMode(app)
                        if (err.isNotEmpty()) err else InterpretOverlay.show()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        val err = InterpretRuntime.start(
                            app,
                            InterpretConfig.targetLang(app),
                            InterpretConfig.withAudio(app),
                        )
                        if (err.isEmpty()) {
                            runCatching {
                                app.startActivity(
                                    Intent(app, LiveTranslateBoardActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                        err
                    }
                }
            }

            override suspend fun stop() = withContext(Dispatchers.Main) {
                InterpLog.w("agent 调 translate_stop")
                InterpretOverlay.hide()
                InterpretRuntime.stop()
            }

            override fun transcript(last: Int): List<InterpretLine> =
                InterpretRuntime.state.value.segments
                    .takeLast(last.coerceIn(1, 200))
                    .map { InterpretLine(it.seq, it.source, it.target) }

            override fun isRunning(): Boolean = InterpretRuntime.isRunning()
        }
    }
}
