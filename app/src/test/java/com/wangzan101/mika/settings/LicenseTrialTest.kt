package com.wangzan101.mika.settings

import android.app.Application
import android.content.Context
import android.provider.Settings
import com.wangzan101.mika.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 15 天自动试用 + 到期清理 + 月付/年付码规则的本地规则。 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LicenseTrialTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val day = 24 * 60 * 60 * 1000L
    private val t0 = 1_800_000_000_000L
    // 用测试设备码 A3BAF5 预先生成；测试源码里只有签名结果，没有发码私钥。
    private val monthlyFixture =
        "M20270217ZS91A3BAF5.MEUCIQCwOcwQChvEkVF6W5Qqs54T2p7I5DciXKrn2qyu-t8DRgIgEWb0NYGGdF73dNA_qEStgx2AlPR-I4VlSev5msz2PIo"

    @Before
    fun clearLicensePrefs() {
        context.getSharedPreferences("acs-license", Context.MODE_PRIVATE).edit().clear().commit()
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "ACS6TEST")
    }

    @Test
    fun autoTrialIsExactFifteenDaysAndOnlyStartsOnce() {
        val store = LicenseStore(context)
        val trial = store.ensureAutoTrial(t0)
        assertNotNull(trial)
        assertEquals(LicensePlan.Trial, trial!!.plan)
        assertEquals(t0 + 15 * day, trial.expiresAtMs)
        assertFalse("trial cannot pick models", trial.canPickModel())

        assertNotNull(store.load(t0 + 14 * day))
        assertTrue(store.trialLocked(t0 + 14 * day))
        assertFalse(store.trialCleanupNeeded(t0 + 14 * day))

        assertNull(store.load(t0 + 15 * day))
        assertFalse(store.trialLocked(t0 + 15 * day))
        assertTrue(store.trialCleanupNeeded(t0 + 15 * day))
        // 到期后不能自动重开一次试用
        assertNull(store.ensureAutoTrial(t0 + 15 * day))

        store.markTrialCleaned()
        assertFalse(store.trialCleanupNeeded(t0 + 15 * day))
    }

    @Test
    fun monthlyCodeUsesBuiltInModelAndStopsAutoTrial() {
        val store = LicenseStore(context)
        store.ensureAutoTrial(t0)
        val now = t0 + 15 * day + 1
        val device = LicenseCode.deviceFingerprint(context)
        assertEquals("A3BAF5", device)
        val raw = monthlyFixture
        val result = store.activate(raw, now)
        assertTrue(result is LicenseResult.Ok)
        val lic = (result as LicenseResult.Ok).license
        assertEquals(LicensePlan.Monthly, lic.plan)
        assertFalse(lic.canPickModel())
        assertTrue(lic.canUseBuiltInModel())
        assertTrue(lic.active(now + day))

        // 月付码已经覆盖试用，过期后也不会再自动开启免费试用
        assertTrue(store.ensureAutoTrial(now + 40 * day) == null)
        assertNull(store.load(now + 40 * day))
    }

    @Test
    fun tamperedAsymmetricCodeIsRejected() {
        val bad = monthlyFixture.substringBefore('.') + ".NEUCIQCwOcwQChvEkVF6W5Qqs54T2p7I5DciXKrn2qyu-t8DRgIgEWb0NYGGdF73dNA_qEStgx2AlPR-I4VlSev5msz2PIo"
        val r = LicenseCode.verify(bad, context, t0)
        assertTrue(r is LicenseResult.BadSignature)
    }

    @Test
    fun adminBuildCanGenerateCodesLocally() {
        if (!BuildConfig.ADMIN_CODE_GENERATOR) return
        val raw = LicenseCode.generate("A3BAF5", LicensePlan.Monthly, 30, t0)
        val result = LicenseCode.verify(raw, context, t0)
        assertTrue(result is LicenseResult.Ok)
    }

    @Test
    fun rollingClockBackCannotReviveTrial() {
        val store = LicenseStore(context)
        store.ensureAutoTrial(t0)
        // 这个时间点已过期；再往回拨时钟也不能把试用重新变有效。
        assertNull(store.load(t0 + 15 * day))
        assertNull(store.load(t0 + day))
    }
}
