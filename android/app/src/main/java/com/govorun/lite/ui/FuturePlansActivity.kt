package com.govorun.lite.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.govorun.lite.R
import com.govorun.lite.util.HomePreferences

/** Keep existing shortcuts pointing to the project information and review actions. */
class FuturePlansActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_ABOUT, true))
        finish()
    }
}

internal fun Activity.openRuStoreReview() {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.main_pro_review_url))))
        HomePreferences.markReviewInviteSeen(this)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "Не удалось открыть страницу Говоруна в RuStore", Toast.LENGTH_SHORT).show()
    }
}
