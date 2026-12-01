package com.govorun.lite.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.PowerManager
import android.provider.MediaStore

/** Camera apps own volume shortcuts, including secure camera activities above the keyguard. */
internal class CameraVolumeWindow(private val service: AccessibilityService) {
    private var lastPackage: String? = null
    private var lastIsCamera = false

    fun isActive(lastForeground: String?): Boolean {
        if (service.getSystemService(PowerManager::class.java)?.isInteractive == false) return false
        val activePackage = service.rootInActiveWindow?.packageName?.toString() ?: lastForeground ?: return false
        if (activePackage != lastPackage) {
            lastIsCamera = hasCameraActivity(service.packageManager, activePackage)
            lastPackage = activePackage
        }
        return lastIsCamera
    }
}

private val cameraActions = listOf(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE,
        MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, MediaStore.ACTION_IMAGE_CAPTURE_SECURE,
        MediaStore.ACTION_IMAGE_CAPTURE, MediaStore.INTENT_ACTION_VIDEO_CAMERA)

internal fun hasCameraActivity(manager: android.content.pm.PackageManager, packageName: String) =
    cameraActions.any { manager.queryIntentActivities(Intent(it).setPackage(packageName), 0).isNotEmpty() }
