package com.govorun.lite.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.govorun.lite.R
import com.govorun.lite.api.smart.EchoApp
import com.govorun.lite.stats.InputHistory
import com.govorun.lite.storage.GovorunPreferences
import java.time.LocalDate

/** Local discovery state, unrelated to accounts, entitlement or server announcements. */
internal object ProductNotice {
    const val REVISION = "echo-2026-11"
    private const val FILE = "govorun_product_notices"
    private const val KEY = "seen_revision"
    private const val FIRST_HOME_DAY = "desktop_first_home_day"
    private const val DESKTOP_SEEN = "desktop_versions_seen"
    private const val ECHO_HANDLED = "echo_home_handled"

    fun visitHome(context: Context, day: LocalDate = LocalDate.now()) {
        val prefs = GovorunPreferences.of(context, FILE)
        if (!prefs.contains(FIRST_HOME_DAY)) prefs.edit().putLong(FIRST_HOME_DAY, day.toEpochDay()).apply()
    }

    fun desktopAvailable(context: Context, input: InputHistory): Boolean {
        val prefs = GovorunPreferences.of(context, FILE)
        val today = input.today.toEpochDay()
        val firstDay = prefs.getLong(FIRST_HOME_DAY, today)
        if (prefs.getBoolean(DESKTOP_SEEN, false) || today - firstDay < 2) return false
        return input.days.withIndex().any { (index, counts) ->
            today - (input.days.lastIndex - index) >= firstDay && counts.words > 0
        }
    }

    fun echoAvailable(context: Context, input: InputHistory): Boolean {
        val prefs = GovorunPreferences.of(context, FILE)
        if (prefs.getBoolean(ECHO_HANDLED, false)) return false
        val today = input.today.toEpochDay()
        return unseen(context) && today - prefs.getLong(FIRST_HOME_DAY, today) >= 7 &&
            input.days.count { it.words > 0 } >= 2 && !EchoApp.installed(context)
    }

    fun openEcho(activity: Activity) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.echo_product_url))))
            viewed(activity)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.echo_product_link_error, Toast.LENGTH_SHORT).show()
        }
    }

    fun dismissDesktop(context: Context) {
        GovorunPreferences.of(context, FILE).edit().putBoolean(DESKTOP_SEEN, true).apply()
    }

    fun openDesktop(activity: Activity) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.desktop_versions_url))))
            dismissDesktop(activity)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
        }
    }

    fun unseen(context: Context): Boolean =
        GovorunPreferences.of(context, FILE).getString(KEY, null) != REVISION
    fun viewed(context: Context) {
        GovorunPreferences.of(context, FILE).edit().putString(KEY, REVISION).putBoolean(ECHO_HANDLED, true).apply()
    }
}
