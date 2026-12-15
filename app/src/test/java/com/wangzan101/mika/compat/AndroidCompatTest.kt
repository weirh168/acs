package com.wangzan101.mika.compat

import android.app.AlarmManager
import android.app.Application
import android.content.pm.ServiceInfo
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 按 SDK 级别参数化验证兼容层阈值：@Config 中的每个级别都会把整个测试类跑一遍，
 * 因此每个函数都能在阈值两侧被验证。
 *
 * 覆盖 minSdk 29 到 targetSdk 35；Robolectric 4.15.1 支持这些级别（更高 level 36
 * 不在 targetSdk 范围内，未纳入配置）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = Application::class,
    sdk = [
        Build.VERSION_CODES.Q,
        Build.VERSION_CODES.R,
        Build.VERSION_CODES.S,
        Build.VERSION_CODES.TIRAMISU,
        Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        Build.VERSION_CODES.VANILLA_ICE_CREAM,
        Build.VERSION_CODES.BAKLAVA,
    ],
)
class AndroidCompatTest {

    private fun check(name: String, threshold: Int, actual: Boolean) {
        assertEquals("$name at sdk=${Build.VERSION.SDK_INT}", Build.VERSION.SDK_INT >= threshold, actual)
    }

    @Test
    fun sdkIntMatchesBuildVersion() {
        assertEquals(Build.VERSION.SDK_INT, AndroidCompat.sdkInt)
    }

    @Test
    fun edgeToEdgeAndPageSize() {
        check("isEdgeToEdgeEnforced", Build.VERSION_CODES.VANILLA_ICE_CREAM, AndroidCompat.isEdgeToEdgeEnforced())

        // Robolectric 的 Os.sysconf 未被实现会返回 0，兼容层会退回 4KB；真机上为 4KB 或 16KB。
        val pageSize = AndroidCompat.pageSizeBytes()
        assertTrue("unexpected page size: $pageSize", pageSize == 4_096L || pageSize == 16_384L)
        assertEquals(pageSize == 16_384L, AndroidCompat.is16KbPageSizeDevice())
    }

    @Test
    fun notificationAndForegroundServiceThresholds() {
        check("supportsNotificationChannels", Build.VERSION_CODES.O, AndroidCompat.supportsNotificationChannels())
        check("supportsForegroundServiceStart", Build.VERSION_CODES.O, AndroidCompat.supportsForegroundServiceStart())
        check("supportsIdleAlarm", Build.VERSION_CODES.M, AndroidCompat.supportsIdleAlarm())
        check(
            "supportsNotificationActionAuthentication",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsNotificationActionAuthentication(),
        )
        check(
            "requiresPostNotificationsPermission",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.requiresPostNotificationsPermission(),
        )
        check("needsForegroundServiceType", Build.VERSION_CODES.UPSIDE_DOWN_CAKE, AndroidCompat.needsForegroundServiceType())
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            AndroidCompat.foregroundServiceTypeSpecialUse(),
        )
        check(
            "supportsForegroundServiceBehavior",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsForegroundServiceBehavior(),
        )
    }

    @Test
    fun exactAlarmThreshold() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(AlarmManager::class.java)
        val expected = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        assertEquals(expected, AndroidCompat.canScheduleExactAlarms(context))
        assertEquals(expected, AndroidCompat.canScheduleExactAlarms(manager))
    }

    @Test
    fun receiverExportAndSenderUidThresholds() {
        check(
            "requiresExplicitReceiverExport",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.requiresExplicitReceiverExport(),
        )
        check(
            "supportsBroadcastSenderUid",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsBroadcastSenderUid(),
        )
    }

    @Test
    fun mediaAndPhotoThresholds() {
        check(
            "supportsMediaStoreRelativePath",
            Build.VERSION_CODES.Q,
            AndroidCompat.supportsMediaStoreRelativePath(),
        )
        check("supportsReadMediaImages", Build.VERSION_CODES.TIRAMISU, AndroidCompat.supportsReadMediaImages())
        check(
            "supportsSelectedPhotosAccess",
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            AndroidCompat.supportsSelectedPhotosAccess(),
        )
        check("supportsPhotoPicker", Build.VERSION_CODES.TIRAMISU, AndroidCompat.supportsPhotoPicker())
        check(
            "supportsDefaultDialerCallAudio",
            Build.VERSION_CODES.Q,
            AndroidCompat.supportsDefaultDialerCallAudio(),
        )
    }

    @Test
    fun displayAndRenderThresholds() {
        check("supportsWindowMetrics", Build.VERSION_CODES.R, AndroidCompat.supportsWindowMetrics())
        check("supportsRenderEffect", Build.VERSION_CODES.S, AndroidCompat.supportsRenderEffect())
        check("supportsRuntimeShader", Build.VERSION_CODES.TIRAMISU, AndroidCompat.supportsRuntimeShader())
        check(
            "supportsAccessibilityScreenshot",
            Build.VERSION_CODES.R,
            AndroidCompat.supportsAccessibilityScreenshot(),
        )
    }

    @Test
    fun parcelableAndClipboardThresholds() {
        check(
            "supportsTypedParcelableExtras",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsTypedParcelableExtras(),
        )
        check(
            "supportsSensitiveClipboard",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsSensitiveClipboard(),
        )
    }

    @Test
    fun audioAndTelecomThresholds() {
        check(
            "supportsCommunicationDeviceRouting",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsCommunicationDeviceRouting(),
        )
        check(
            "supportsAudioTrackStartThreshold",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsAudioTrackStartThreshold(),
        )
        check(
            "supportsAudioRecordBuilderContext",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsAudioRecordBuilderContext(),
        )
        check(
            "supportsAudioTrackBuilderContext",
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            AndroidCompat.supportsAudioTrackBuilderContext(),
        )
        check(
            "supportsPstnCallAudioRedirection",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsPstnCallAudioRedirection(),
        )
        check("supportsTelephonyCallback", Build.VERSION_CODES.S, AndroidCompat.supportsTelephonyCallback())
        check(
            "supportsTelecomManageOngoingCalls",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsTelecomManageOngoingCalls(),
        )
        check(
            "usesDedicatedCallMuteCallback",
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            AndroidCompat.usesDedicatedCallMuteCallback(),
        )
    }

    @Test
    fun speechThresholds() {
        check(
            "supportsOnDeviceSpeechRecognition",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsOnDeviceSpeechRecognition(),
        )
        check(
            "supportsRecognitionSupportLanguages",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsRecognitionSupportLanguages(),
        )
    }

    @Test
    fun accessibilityAndSystemThresholds() {
        check(
            "supportsAccessibilityEventDisplayId",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsAccessibilityEventDisplayId(),
        )
        check(
            "supportsScreenshotSecureWindowError",
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            AndroidCompat.supportsScreenshotSecureWindowError(),
        )
        check(
            "supportsWindowTargetedInput",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsWindowTargetedInput(),
        )
        check(
            "supportsRestrictedSettingsCheck",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsRestrictedSettingsCheck(),
        )
        check("supportsPerAppLanguage", Build.VERSION_CODES.TIRAMISU, AndroidCompat.supportsPerAppLanguage())
    }

    @Test
    fun shellAndTileThresholds() {
        check(
            "supportsActivityThreadConfigurationController",
            Build.VERSION_CODES.S,
            AndroidCompat.supportsActivityThreadConfigurationController(),
        )
        check(
            "needsDisplayOrientationWatch",
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            AndroidCompat.needsDisplayOrientationWatch(),
        )
        check(
            "needsPendingIntentBackgroundActivityStartMode",
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            AndroidCompat.needsPendingIntentBackgroundActivityStartMode(),
        )
        check(
            "supportsTaskUserIdLookup",
            Build.VERSION_CODES.TIRAMISU,
            AndroidCompat.supportsTaskUserIdLookup(),
        )
        check(
            "supportsTileServicePendingIntent",
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            AndroidCompat.supportsTileServicePendingIntent(),
        )
    }
}
