package com.govorun.lite.ui.home

import androidx.compose.runtime.Composable
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.ui.settings.AboutVersionRow

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun rememberKeyboardHomeUpdateCard(
    network: NetworkPolicy.Choice,
    onOpenAbout: () -> Unit,
): (@Composable () -> Unit)? = null

@Composable
internal fun KeyboardAboutVersionRow(version: String) = AboutVersionRow(version)
