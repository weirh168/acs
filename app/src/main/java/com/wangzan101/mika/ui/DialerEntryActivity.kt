package com.wangzan101.mika.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Minimal dialer entry for the explicit default-dialer build.
 *
 * It only satisfies the dial role entry and forwards to ACS; incoming call control is
 * handled by MikaInCallService. This mode is never enabled in normal ACS builds.
 */
class DialerEntryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
