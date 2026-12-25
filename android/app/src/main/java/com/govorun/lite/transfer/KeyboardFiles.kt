package com.govorun.lite.transfer

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.govorun.lite.LiteApp
import com.govorun.lite.keyboard.KeyboardStyleCatalogProvider
import com.govorun.lite.settings.ClipboardLinkCleaningPrefs
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardTransfer
import java.io.ByteArrayOutputStream

/** Live transfers run in :ime. The four application switches stay in their owning process. */
internal class KeyboardFiles(private val context: Context) {
    private val keyboard = Appearance.prefs(context)
    private val local = Stores(mapOf(
        Store.KEYBOARD to keyboard,
        Store.EMOJI to KeyboardTransfer.emojiPreferences(context),
    ))

    fun snapshot() = local.snapshot(KeyboardTransfer.snapshot(keyboard), manual = true) +
        AppSwitches.read(context)

    fun save(uri: Uri, bytes: ByteArray) {
        require(uri.scheme == "content")
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    fun open(uri: Uri): Restore? {
        require(uri.scheme == "content")
        val bytes = ByteArrayOutputStream()
        checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
            val block = ByteArray(8192)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                if (n == 0 || bytes.size() + n > SettingsFile.MAX_BYTES) return null
                bytes.write(block, 0, n)
            }
        }
        return keyboardRestorePlan(bytes.toByteArray(), ::snapshot)
    }

    fun apply(plan: Restore) {
        plan.checkCurrent(snapshot())
        local.apply(plan.after) { AppSwitches.apply(context, plan) }
    }
}

/** An older file can contain only retired fields. In that case there is
 * nothing to change, and no preference store needs to be opened for writes. */
internal fun keyboardRestorePlan(bytes: ByteArray, snapshot: () -> Values): Restore? {
    var skipped = false
    val values = SettingsFile.decode(bytes, manual = true) { skipped = true }
    if (values.isEmpty()) return if (skipped) Restore(emptyMap(), emptyMap(), skipped = true) else null
    return prepareRestore(values, snapshot(), skipped)
}

internal object AppSwitches {
    const val METHOD = "keyboardFileSwitches"
    private val keys = SettingFields.known.filterValues {
        it.store == Store.VOICE && it.scope == Scope.KEYBOARD
    }.keys

    private fun pack(values: Values) = Bundle().apply {
        for (key in keys) if (key in values) {
            val value = values[key]
            if (value == null) putString(key, null) else putBoolean(key, value as Boolean)
        }
    }

    @Suppress("DEPRECATION")
    private fun unpack(bundle: Bundle) = keys.filter(bundle::containsKey).associateWith { key ->
        bundle.get(key).also { require(it == null || it is Boolean) }
    }

    fun read(context: Context): Values = unpack(checkNotNull(
        KeyboardStyleCatalogProvider.switches(context, null)
    )).also { check(it.keys == keys) }

    fun apply(context: Context, plan: Restore) {
        if (plan.after.keys.none { it in keys }) return
        val args = Bundle().apply {
            putBundle("before", pack(plan.before))
            putBundle("after", pack(plan.after))
        }
        val reply = try {
            KeyboardStyleCatalogProvider.switches(context, args)
        } catch (_: Exception) {
            null
        }
        // A lost Binder reply is not proof the other process failed to commit.
        when (reply?.getString("result")) {
            "ok" -> return
            "changed" -> throw SettingsChanged()
            "failed" -> error("Commit failed")
            else -> throw IncompleteRestore()
        }
    }

    @Synchronized fun handle(context: Context, args: Bundle?): Bundle {
        val prefs = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
        check(!GovorunPreferences.unavailable(context))
        val current = keys.associateWith { key ->
            when {
                key == StorageKeys.Key.CLIPBOARD_CLEAN_LINKS -> ClipboardLinkCleaningPrefs.read(context)
                prefs.contains(key) -> prefs.getBoolean(key, false)
                else -> null
            }
        }
        check(!GovorunPreferences.unavailable(context))
        if (args == null) return pack(current)
        val before = unpack(checkNotNull(args.getBundle("before")))
        val after = unpack(checkNotNull(args.getBundle("after")))
        require(before.keys == after.keys)
        val result = try {
            Restore(before, after).checkCurrent(current)
            Stores(mapOf(Store.VOICE to prefs)).apply(after) { check(!GovorunPreferences.unavailable(context)) }
            "ok"
        } catch (_: SettingsChanged) {
            "changed"
        } catch (_: IncompleteRestore) {
            "partial"
        } catch (_: Exception) {
            "failed"
        }
        val app = context.applicationContext as LiteApp
        app.mainExecutor.execute(app::keyboardSettingsChanged)
        return Bundle().apply { putString("result", result) }
    }
}
