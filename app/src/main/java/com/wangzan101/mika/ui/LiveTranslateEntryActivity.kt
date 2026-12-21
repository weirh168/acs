package com.wangzan101.mika.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.ui.theme.appearanceDark
import com.wangzan101.mika.ui.theme.systemBarsFor

/**
 * 首页「语音同传」入口的落地页。
 *
 * 为什么单独一个 Activity 而不是在设置页里加路由：首页点进来是**功能入口**，
 * 不是"改配置"——用户从首页进来时不想先看到设置页的层级，只想看到「打开对话板 / 开悬浮字幕」。
 * 这里直接复用同一套 [LiveTranslateSettingsScreen]，但返回键回到首页，不是回到设置。
 */
class LiveTranslateEntryActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            MikaTheme(dark = dark, reduceMotion = animationsOff(this)) {
                LiveTranslateSettingsScreen(onBack = { finish() })
            }
        }
    }
}
