package ru.govorun.keyboard.ui

import android.content.res.AssetManager
import android.graphics.Paint
import ru.govorun.keyboard.R

internal enum class EmojiCategory(val id: String, val title: String, val starter: List<String> = emptyList(), val tabTitle: String = title) {
    SMILEYS("smileys", "Смайлы", listOf("😭", "🤣", "😂", "😘", "🥰", "😍", "😁", "😊", "😅",
        "🤔", "🙂", "😉", "😎", "🙄", "😢", "😮", "😆", "😀")),
    PEOPLE("people", "Жесты и люди", listOf("🙏", "👍", "👏", "🙌", "👌", "✌️", "👋", "💪", "🤝", "🫰",
        "🤦", "🤷", "🤞", "👇", "👀", "🫶", "🤗", "✊", "👎"), "Люди"),
    REACTIONS("reactions", "Сердца и реакции", listOf("❤️", "💕", "🔥", "🎉", "✨", "💔", "💖", "💙", "💯",
        "✅", "💜", "♥️", "💞", "❣️", "💚", "💛", "💓", "🖤"), "Сердца"),
    NATURE("nature", "Животные и природа", listOf("🌹", "🥀", "🌷", "🌸", "☀️", "🌙", "⭐", "🌈", "🐱", "🐶"), "Природа"),
    FOOD("food", "Еда и напитки", tabTitle = "Еда"),
    ACTIVITIES("activities", "Занятия"),
    TRAVEL("travel", "Путешествия и места", tabTitle = "Поездки"),
    OBJECTS("objects", "Предметы"),
    SYMBOLS("symbols", "Символы"),
    FLAGS("flags", "Флаги"),
}

internal data class KeyboardEmoji(val category: EmojiCategory, val text: String)

internal class KeyboardEmojiCatalog private constructor(val entries: List<KeyboardEmoji>) {
    val groups = entries.groupBy { it.category }
    val byText = entries.associateBy { it.text }

    private val categoryItems = EmojiCategory.entries.associateWith { category ->
        (category.starter.filter { it in byText } + groups[category].orEmpty().map { it.text }).distinct()
    }

    fun categoryItems(category: EmojiCategory) = categoryItems.getValue(category)

    companion object {
        private var catalog: KeyboardEmojiCatalog? = null

        @Synchronized fun load(assets: AssetManager): KeyboardEmojiCatalog = catalog ?: run {
            val categories = EmojiCategory.entries.associateBy { it.id }
            val systemFont = Paint()
            val entries = assets.open("keyboard/emoji.tsv").bufferedReader().useLines { lines ->
                lines.map { line ->
                    val (category, group, emoji) = line.split('\t')
                    KeyboardEmoji(if (group == "hearts-emotions") EmojiCategory.REACTIONS else categories.getValue(category), emoji)
                }.filter { systemFont.hasGlyph(it.text) }.toList()
            }
            KeyboardEmojiCatalog(entries).also { catalog = it }
        }
    }
}

internal val EmojiCategory.icon get() = when (this) {
    EmojiCategory.SMILEYS -> R.drawable.ic_emoji
    EmojiCategory.PEOPLE -> R.drawable.ic_emoji_people
    EmojiCategory.REACTIONS -> R.drawable.ic_emoji_reactions
    EmojiCategory.NATURE -> R.drawable.ic_emoji_nature
    EmojiCategory.FOOD -> R.drawable.ic_emoji_food
    EmojiCategory.ACTIVITIES -> R.drawable.ic_emoji_activities
    EmojiCategory.TRAVEL -> R.drawable.ic_emoji_travel
    EmojiCategory.OBJECTS -> R.drawable.ic_emoji_objects
    EmojiCategory.SYMBOLS -> R.drawable.ic_emoji_symbols
    EmojiCategory.FLAGS -> R.drawable.ic_emoji_flags
}

internal fun EmojiCollection.icon(catalog: KeyboardEmojiCatalog): Int =
    (EmojiCategory.entries.firstOrNull { it.id == icon }
        ?: items.firstNotNullOfOrNull { catalog.byText[it]?.category })?.icon
        ?: R.drawable.ic_keyboard_tools
