package com.govorun.lite.ui.home

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.ArrowCircleUp
import com.adamglin.phosphoricons.regular.Newspaper
import com.adamglin.phosphoricons.regular.X
import com.govorun.lite.BuildConfig
import com.govorun.lite.account.Announcement
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.util.StorageKeys
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.ProductTokens

/**
 * The server's message for signed-in people (a new version, news): the first one for a version below the one named
 * that the person has not closed. Closing is kept on the device only.
 */
internal object HomeAnnouncements {
    fun pick(context: Context, announcements: List<Announcement>): Announcement? =
        choose(announcements, closed(context), BuildConfig.VERSION_CODE)

    /** The rule alone: a version below the named one (0: any), not closed. */
    fun choose(announcements: List<Announcement>, closed: Set<String>, versionCode: Int): Announcement? =
        announcements.firstOrNull { it.id !in closed && (it.belowVersionCode <= 0 || versionCode < it.belowVersionCode) }

    fun close(context: Context, id: String) {
        val kept = (closed(context) + id).toList().takeLast(KEPT)
        prefs(context).edit().putString(StorageKeys.Key.ANNOUNCEMENTS_CLOSED, kept.joinToString("\n")).apply()
    }

    private fun closed(context: Context): Set<String> =
        prefs(context).getString(StorageKeys.Key.ANNOUNCEMENTS_CLOSED, null).orEmpty().split('\n').filter(String::isNotEmpty).toSet()

    private fun prefs(context: Context) = GovorunPreferences.of(context.applicationContext, StorageKeys.PREFS_FILE)

    /** A handful of the last closed ids is enough: the server keeps at most five announcements at a time. */
    private const val KEPT = 20
}

/** Optional news share a card with an action and a separate dismissal. */
@Composable
internal fun HomeAnnouncementCard(announcement: Announcement, onOpen: (String) -> Unit, onClose: () -> Unit) {
    HomeNoticeCard(
        title = announcement.title,
        icon = PhosphorIcons.Regular.Newspaper,
        text = announcement.text,
        action = announcement.action.takeIf { announcement.url.isNotEmpty() },
        onAction = { onOpen(announcement.url) },
        onClose = onClose,
    )
}

@Composable
internal fun HomeNoticeCard(
    title: String,
    text: String,
    action: String?,
    onAction: () -> Unit,
    icon: ImageVector,
    onClose: () -> Unit,
) {
    com.product.ui.SettingsMessageCard(icon, title, trailing = {
        IconButton(onClick = onClose) {
            Icon(PhosphorIcons.Regular.X, "Закрыть «$title»", Modifier.size(ProductTokens.Size.TopBarActionIcon))
        }
    }) {
        if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
internal fun KeyboardHomeUpdateCard(versionName: String, onOpenAbout: () -> Unit) {
    SettingsSection {
        SettingsLinkRow(PhosphorIcons.Regular.ArrowCircleUp, "Доступно обновление",
            summary = "Тестовая версия $versionName", onClick = onOpenAbout)
    }
}
