package com.govorun.lite.keyboard

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import com.govorun.lite.LiteApp
import com.govorun.lite.transfer.AppSwitches
import com.govorun.lite.overlay.KeyboardBirdPreferences
import com.govorun.lite.settings.ClipboardLinkCleaningPrefs
import com.govorun.lite.stylization.ManualTextStyles
import com.govorun.lite.transcriber.DictionaryRuleEditor
import com.govorun.lite.model.settings.UiThemeMode
import com.govorun.lite.util.UiAppearance
import com.govorun.lite.util.UiAppearancePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import ru.govorun.keyboard.DictationTermResult
import ru.govorun.keyboard.KeyboardToolbarSnapshot

/** The IME's toolbar editor can access app-owned settings without an active editor. */
class KeyboardStyleCatalogProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        return when (method) {
            AppSwitches.METHOD -> {
                if (Binder.getCallingUid() != Process.myUid()) return null
                AppSwitches.handle(context, extras)
            }
            READ_APPEARANCE -> UiAppearancePrefs.appearance.value.let { appearance ->
                Bundle().apply {
                    putString("theme", appearance.themeMode.id)
                    putBoolean("dynamic", appearance.dynamicColor)
                }
            }
            READ -> Bundle().apply {
                putStyles(keyboardEditingStyles(context), ManualTextStyles.usesOwnServer(context))
                putBoolean(BIRD_ON_LEFT, KeyboardBirdPreferences.onLeft(context))
            }
            SET_BIRD_SIDE -> {
                if (extras?.containsKey(BIRD_ON_LEFT) != true) return null
                val saved = KeyboardBirdPreferences.setOnLeft(context, extras.getBoolean(BIRD_ON_LEFT))
                val app = context.applicationContext as LiteApp
                app.mainExecutor.execute(app::keyboardSettingsChanged)
                Bundle().apply { putBoolean(SAVED, saved) }
            }
            READ_LINK_CLEANING -> Bundle().apply {
                putBoolean(LINK_CLEANING, ClipboardLinkCleaningPrefs.read(context))
            }
            SET_LINK_CLEANING -> {
                if (extras?.containsKey(LINK_CLEANING) != true) return null
                val saved = ClipboardLinkCleaningPrefs.write(context, extras.getBoolean(LINK_CLEANING))
                if (saved) {
                    val app = context.applicationContext as LiteApp
                    app.mainExecutor.execute(app::keyboardSettingsChanged)
                }
                Bundle().apply { putBoolean(SAVED, saved) }
            }
            ADD_DICTATION_TERM -> {
                if (Binder.getCallingUid() != Process.myUid() || arg == null) return null
                val result = DictionaryRuleEditor.addSelectedTerm(context, arg)
                Bundle().apply { putString(TERM_RESULT, result.name) }
            }
            else -> super.call(method, arg, extras)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private const val READ = "read"
        private const val READ_APPEARANCE = "readAppearance"
        private const val SET_BIRD_SIDE = "setBirdSide"
        private const val READ_LINK_CLEANING = "readLinkCleaning"
        private const val SET_LINK_CLEANING = "setLinkCleaning"
        private const val LINK_CLEANING = "linkCleaning"
        private const val ADD_DICTATION_TERM = "addDictationTerm"
        private const val TERM_RESULT = "termResult"
        private const val BIRD_ON_LEFT = "birdOnLeft"
        private const val SAVED = "saved"

        private fun uri(context: Context) = Uri.parse("content://${context.packageName}.keyboardStyles")

        internal fun switches(context: Context, args: Bundle?) =
            context.contentResolver.call(uri(context), AppSwitches.METHOD, null, args)

        internal fun observeAppearance(context: Context) = callbackFlow {
            val resolver = context.contentResolver
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { trySend(Unit) }
            }
            resolver.registerContentObserver(UiAppearancePrefs.changesUri(context), false, observer)
            trySend(Unit)
            awaitClose { resolver.unregisterContentObserver(observer) }
        }.conflate().map {
            val data = context.contentResolver.call(uri(context), READ_APPEARANCE, null, null)
            if (data == null) UiAppearancePrefs.read(context)
            else UiAppearance(UiThemeMode.fromId(data.getString("theme")), data.getBoolean("dynamic"))
        }.flowOn(Dispatchers.IO)

        internal fun read(context: Context): KeyboardToolbarSnapshot? =
            context.contentResolver.call(uri(context), READ, null, null)?.let {
                KeyboardToolbarSnapshot(it.readStyles(), it.getBoolean(BIRD_ON_LEFT), it.getBoolean("selfHostedStyles"))
            }

        internal fun addDictationTerm(context: Context, term: String): DictationTermResult =
            context.contentResolver.call(uri(context), ADD_DICTATION_TERM, term, null)
                ?.getString(TERM_RESULT)?.let(DictationTermResult::valueOf) ?: DictationTermResult.FAILED

        internal fun setBirdOnLeft(context: Context, onLeft: Boolean): Boolean =
            context.contentResolver.call(uri(context), SET_BIRD_SIDE, null,
                Bundle().apply { putBoolean(BIRD_ON_LEFT, onLeft) })?.getBoolean(SAVED) == true

        internal fun readLinkCleaning(context: Context): Boolean? =
            context.contentResolver.call(uri(context), READ_LINK_CLEANING, null, null)?.getBoolean(LINK_CLEANING)

        internal fun setLinkCleaning(context: Context, enabled: Boolean): Boolean =
            context.contentResolver.call(uri(context), SET_LINK_CLEANING, null,
                Bundle().apply { putBoolean(LINK_CLEANING, enabled) })?.getBoolean(SAVED) == true
    }
}
