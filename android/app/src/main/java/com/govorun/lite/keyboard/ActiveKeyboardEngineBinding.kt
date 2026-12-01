package com.govorun.lite.keyboard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder

/** Raise engine importance only while the IME has user-requested capture/recognition work. */
internal class ActiveKeyboardEngineBinding(private val context: Context) {
    private var connection: ServiceConnection? = null

    fun acquire(): Boolean {
        if (connection != null) return true
        val next = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val bound = try {
            context.bindService(Intent(context, KeyboardEngineService::class.java), next,
                Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES)
        } catch (_: SecurityException) {
            false
        }
        if (bound) connection = next
        return bound
    }

    fun release() {
        val previous = connection ?: return
        connection = null
        try { context.unbindService(previous) } catch (_: IllegalArgumentException) { }
    }
}
