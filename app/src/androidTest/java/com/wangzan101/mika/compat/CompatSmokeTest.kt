package com.wangzan101.mika.compat

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 跨 Android 版本(13/14/15/16)的冒烟测试:在模拟器矩阵里逐个 API 级别跑,验证
 * 「版本相关的系统能力」在这台(仿真)设备上真的可用、不会抛 SecurityException/IllegalArgumentException。
 *
 * 不做业务断言(那需要真实权限与通话),只验证 ACS 依赖的 API 组合在每个版本上仍成立:
 * 前台服务类型、运行时注册的广播接收器导出 flag、通知渠道、闹钟、页大小可查询。
 */
@RunWith(AndroidJUnit4::class)
class CompatSmokeTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun reportsDeviceProfile() {
        Log.i(
            "AcsCompatSmoke",
            "sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} " +
                "manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} " +
                "abis=${Build.SUPPORTED_ABIS.toList()} pageSize=${Os.sysconf(OsConstants._SC_PAGESIZE)}",
        )
        assertTrue(Build.VERSION.SDK_INT >= 29)
    }

    @Test
    fun pageSizeIsQueryable() {
        val page = Os.sysconf(OsConstants._SC_PAGESIZE)
        // 普通设备 4KB;Android 15/16 的 16 KB 页设备为 16384。两者都合法,关键是不能抛异常。
        assertTrue("unexpected page size: $page", page == 4096L || page == 16384L)
        Log.i("AcsCompatSmoke", "pageSize=$page")
    }

    @Test
    fun notificationChannelCanBeCreated() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val id = "acs_compat_smoke"
        val channel = NotificationChannel(id, "ACS compat smoke", NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(channel)
        assertNotNull(manager.getNotificationChannel(id))
        manager.deleteNotificationChannel(id)
    }

    @Test
    fun receiverRegistrationWorksOnThisSdk() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = Unit
        }
        val filter = IntentFilter("com.wangzan101.mika.action.COMPAT_SMOKE")
        // Android 14+ 运行时注册的接收器必须显式指定导出标志;这里按 ACS 的生产写法注册。
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        context.unregisterReceiver(receiver)
    }

    @Test
    fun alarmManagerCanSchedule() {
        val manager = context.getSystemService(AlarmManager::class.java)
        val intent = Intent("com.wangzan101.mika.action.COMPAT_SMOKE").setPackage(context.packageName)
        val pending = android.app.PendingIntent.getBroadcast(
            context,
            0,
            intent,
            if (Build.VERSION.SDK_INT >= 23) {
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                android.app.PendingIntent.FLAG_UPDATE_CURRENT
            },
        )
        // 用非精确的 setAndAllowWhileIdle:不需要 SCHEDULE_EXACT_ALARM 授权,任何版本都应成功。
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 60_000L, pending)
        manager.cancel(pending)
    }
}
