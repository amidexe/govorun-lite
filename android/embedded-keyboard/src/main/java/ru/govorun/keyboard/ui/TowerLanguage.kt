// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.KeyboardLayout
import ru.govorun.keyboard.R

/** A course needs its own exercises, capture geometry, consent and progress namespace.
 * Never infer these from the active IME subtype or the interface locale. */
internal enum class TowerLanguage(
    val layout: KeyboardLayout,
    val exercises: Int,
    val token: Regex,
    val layoutId: String,
    val deckSeed: String,
    val consent: String,
    val progressSlot: String,
) {
    RUSSIAN(
        KeyboardLayout.RUSSIAN, R.raw.word_tower, Regex("[а-я&&[^ъ]]{1,15}"),
        "ru-1080-594-v1", "ru-tower-20261221-v2", "ru-tower-20261222-v3",
        "training/tower", // Existing saves, pending uploads and withdrawals keep their original key.
    );

    fun normalize(candidate: String): String = when (this) {
        RUSSIAN -> candidate.lowercase().replace('ё', 'е')
    }
}
