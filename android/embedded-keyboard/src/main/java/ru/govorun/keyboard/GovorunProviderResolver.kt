package ru.govorun.keyboard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

internal class GovorunProviderResolver(private val context: Context) {
    fun resolve(): ComponentName? {
        val packages = context.packageManager
        return try {
            val providerPackage = if (BuildConfig.EMBEDDED) context.packageName else PROVIDER_PACKAGE
            if (!BuildConfig.EMBEDDED && !packages.hasGovorunSigner()) return null

            val intent = Intent(SERVICE_ACTION).setPackage(providerPackage)
            val service = packages.queryIntentServices(intent, PackageManager.MATCH_ALL)
                .firstOrNull()?.serviceInfo ?: return null
            ComponentName(providerPackage, service.name)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    @Suppress("DEPRECATION") // The integer flags overload also supports Android 8.
    private fun PackageManager.hasGovorunSigner(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = getPackageInfo(PROVIDER_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo ?: return false
            return !signing.hasMultipleSigners() && hasSigningCertificate(
                PROVIDER_PACKAGE,
                PRODUCTION_CERT_SHA256,
                PackageManager.CERT_INPUT_SHA256,
            )
        }

        val digest = MessageDigest.getInstance("SHA-256")
        return getPackageInfo(PROVIDER_PACKAGE, PackageManager.GET_SIGNATURES).signatures
            ?.any { digest.digest(it.toByteArray()).contentEquals(PRODUCTION_CERT_SHA256) } == true
    }

    companion object {
        const val SERVICE_ACTION = "com.govorun.api.RECOGNITION_SERVICE"
        private const val PROVIDER_PACKAGE = "com.govorun.lite"
        private val PRODUCTION_CERT_SHA256 =
            "190e293847873495c5b79d203650bae2b9f7c90ba1a27648fa203ab88cff6d42"
                .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
