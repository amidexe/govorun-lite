package com.govorun.lite.ui

internal object AppBuildIdentity {
    fun settingsValue(versionName: String, versionCode: Int): String {
        val name = versionName.substringBefore("-keyboardtest.").removeSuffix("-debug")
        return "$name ($versionCode)"
    }
}
