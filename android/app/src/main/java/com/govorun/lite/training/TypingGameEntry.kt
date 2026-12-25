package com.govorun.lite.training

import android.content.Context
import android.content.Intent
import com.govorun.lite.ui.TypingGameActivity

internal object TypingGameEntry {
    fun open(context: Context) = context.startActivity(Intent(context, TypingGameActivity::class.java))
    fun onSignOut(context: Context) = GameStore.invalidateSession()
}
