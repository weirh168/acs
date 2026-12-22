package com.wangzan101.mika.compat

import android.app.AlarmManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi

/**
 * 集中式的 Android 版本兼容层。
 *
 * 业务代码不再直接比较 [Build.VERSION.SDK_INT]，而是调用这里带语义名字的函数；
 * 阈值一律用 [Build.VERSION_CODES] 命名常量表达，方便 lint 通过
 * [ChecksSdkIntAtLeast]/[RequiresApi] 做分支检查，也方便单元测试按 SDK 级别验证。
 */
object AndroidCompat {

    private const val DEFAULT_PAGE_SIZE_BYTES = 4_096L
    private const val PAGE_SIZE_16_KB_BYTES = 16_384L

    /** 当前设备 SDK 级别；仅用于日志/诊断记录以及转交给按 sdk 参数判断的纯函数。 */
    val sdkInt: Int
        get() = Build.VERSION.SDK_INT

    // ---------- 界面/系统行为 ----------

    /** targetSdk 35 起系统强制 edge-to-edge，无法再关闭。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.VANILLA_ICE_CREAM)
    fun isEdgeToEdgeEnforced(): Boolean = sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    /** 系统内存页大小（字节）。查询失败或返回非正值（如单元测试环境）时退回常见设备的 4KB。 */
    fun pageSizeBytes(): Long =
        runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(0L)
            .takeIf { it > 0L } ?: DEFAULT_PAGE_SIZE_BYTES

    /** 是否运行在 16KB 页大小的设备上（Android 15+ 的 16 KB 页设备）。 */
    fun is16KbPageSizeDevice(): Boolean = pageSizeBytes() == PAGE_SIZE_16_KB_BYTES

    // ---------- 通知/前台服务 ----------

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
    fun supportsNotificationChannels(): Boolean = sdkInt >= Build.VERSION_CODES.O

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
    fun supportsForegroundServiceStart(): Boolean = sdkInt >= Build.VERSION_CODES.O

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.M)
    fun supportsIdleAlarm(): Boolean = sdkInt >= Build.VERSION_CODES.M

    /** 通知按钮支持 setAuthenticationRequired（锁屏点按需先解锁）。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsNotificationActionAuthentication(): Boolean = sdkInt >= Build.VERSION_CODES.S

    /** Android 13 起发通知需要 POST_NOTIFICATIONS 运行时权限。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun requiresPostNotificationsPermission(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 14 起 startForeground 必须带前台服务类型。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun needsForegroundServiceType(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** 本应用前台服务使用的 specialUse 类型。仅在 [needsForegroundServiceType] 为真时调用。 */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun foregroundServiceTypeSpecialUse(): Int = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsForegroundServiceBehavior(): Boolean = sdkInt >= Build.VERSION_CODES.S

    // ---------- 闹钟 ----------

    /**
     * 是否允许精确闹钟。Android 12 起需要 SCHEDULE_EXACT_ALARM 授权，
     * 之前版本直接可用。异常语义与调用方的 runCatching 组合保持一致。
     */
    fun canScheduleExactAlarms(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        } else true

    /** 已持有 AlarmManager 时的版本，避免重复取系统服务。 */
    fun canScheduleExactAlarms(manager: AlarmManager): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.canScheduleExactAlarms() else true

    // ---------- 广播接收器 ----------

    /** Android 13 起动态注册接收器必须显式指定导出标志。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun requiresExplicitReceiverExport(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 13 起 BroadcastReceiver 才有 sentFromUid。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsBroadcastSenderUid(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    // ---------- 媒体/存储/照片 ----------

    /** Android 10 起 MediaStore 使用 RELATIVE_PATH。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    fun supportsMediaStoreRelativePath(): Boolean = sdkInt >= Build.VERSION_CODES.Q

    /** Android 13 起使用 READ_MEDIA_IMAGES 而不是 READ_EXTERNAL_STORAGE。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsReadMediaImages(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 14 起支持 READ_MEDIA_VISUAL_USER_SELECTED（部分照片访问）。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun supportsSelectedPhotosAccess(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** Android 13 起有系统照片选择器 ACTION_PICK_IMAGES。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsPhotoPicker(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 10 起默认拨号器可按通话音频通路处理转写。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    fun supportsDefaultDialerCallAudio(): Boolean = sdkInt >= Build.VERSION_CODES.Q

    // ---------- 显示/渲染 ----------

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    fun supportsWindowMetrics(): Boolean = sdkInt >= Build.VERSION_CODES.R

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsRenderEffect(): Boolean = sdkInt >= Build.VERSION_CODES.S

    /** Android 13 起有 RuntimeShader/AGSL。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsRuntimeShader(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 11 起无障碍服务支持 takeScreenshot。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    fun supportsAccessibilityScreenshot(): Boolean = sdkInt >= Build.VERSION_CODES.R

    // ---------- 数据传递/剪贴板 ----------

    /** Android 13 起使用类型安全的 getParcelableExtra(key, Class)。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsTypedParcelableExtras(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 13 起剪贴板支持敏感标记（EXTRA_IS_SENSITIVE）。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsSensitiveClipboard(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    // ---------- 音频/通话 ----------

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsCommunicationDeviceRouting(): Boolean = sdkInt >= Build.VERSION_CODES.S

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsAudioTrackStartThreshold(): Boolean = sdkInt >= Build.VERSION_CODES.S

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsAudioRecordBuilderContext(): Boolean = sdkInt >= Build.VERSION_CODES.S

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun supportsAudioTrackBuilderContext(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** Android 13 起支持 PSTN 通话音频重定向。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsPstnCallAudioRedirection(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsTelephonyCallback(): Boolean = sdkInt >= Build.VERSION_CODES.S

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsTelecomManageOngoingCalls(): Boolean = sdkInt >= Build.VERSION_CODES.S

    /** Android 14 起有独立的静音回调，不再走旧版音频状态回调。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun usesDedicatedCallMuteCallback(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    // ---------- 语音识别 ----------

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsOnDeviceSpeechRecognition(): Boolean = sdkInt >= Build.VERSION_CODES.S

    /** Android 13 起可查询本机识别支持的语言列表（RecognitionSupport）。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsRecognitionSupportLanguages(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    // ---------- 无障碍/系统 ----------

    /** Android 13 起 AccessibilityEvent 自带 displayId。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsAccessibilityEventDisplayId(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 14 起防截屏窗口有专门的截图失败错误码。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun supportsScreenshotSecureWindowError(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** Android 13 起支持向指定窗口定向注入输入。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsWindowTargetedInput(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 13 起有「受限制的设置」AppOps 检查。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsRestrictedSettingsCheck(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 13 起由系统托管应用语言（LocaleManager）。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsPerAppLanguage(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    // ---------- Shell/系统内部 ----------

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun supportsActivityThreadConfigurationController(): Boolean = sdkInt >= Build.VERSION_CODES.S

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun needsDisplayOrientationWatch(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun needsPendingIntentBackgroundActivityStartMode(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun supportsTaskUserIdLookup(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /** Android 14 起 TileService 使用带 PendingIntent 的 startActivityAndCollapse 重载。 */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun supportsTileServicePendingIntent(): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
}
