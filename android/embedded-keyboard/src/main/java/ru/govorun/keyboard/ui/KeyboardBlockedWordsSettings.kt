// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import com.product.ui.productSettingsPadding
import java.text.Collator
import ru.govorun.keyboard.PersonalDictionary
import ru.govorun.keyboard.R
import ru.govorun.keyboard.suggestions.KeyboardLearning

@Composable
internal fun KeyboardBlockedWordsSettings(modifier: Modifier) {
    val context = LocalContext.current
    var words by remember(context) {
        mutableStateOf(KeyboardLearning.hiddenWords(context).sortedWith(Collator.getInstance()))
    }
    LazyColumn(modifier, contentPadding = productSettingsPadding(),
        verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.CellGap)) {
        if (words.isEmpty()) item {
            Text(stringResource(R.string.keyboard_hidden_words_empty), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
        }
        items(words, key = { it }) { word ->
            SettingsCells(1) {
                Row(Modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Row)
                    .padding(start = ProductTokens.Settings.RowInset, end = ProductTokens.Spacing.Sm),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(word, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    IconButton(onClick = {
                        PersonalDictionary.restoreSuggestion(context, word) { restored -> if (restored) words = words - word }
                    }) {
                        Icon(painterResource(R.drawable.ic_restore_dictation),
                            stringResource(R.string.keyboard_restore_suggestion, word),
                            Modifier.size(ProductTokens.Size.TopBarActionIcon))
                    }
                }
            }
        }
    }
}
