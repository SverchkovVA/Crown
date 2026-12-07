package ru.crown.finance.pairing

import android.app.Activity
import android.content.Intent
import android.os.Bundle

internal const val EXTRA_CAMERA_INVITE = "ru.crown.finance.pairing.CAMERA_INVITE"

internal class PairingLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.dataString
        if (savedInstanceState == null && intent.action == Intent.ACTION_VIEW &&
            link != null && link.startsWith(PairingInvite.LINK_PREFIX)
        ) {
            startActivity(Intent(this, PairingActivity::class.java).putExtra(EXTRA_CAMERA_INVITE, link))
        }
        finish()
    }
}
