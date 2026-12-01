package com.govorun.lite.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.shouldFinishAccountLogin
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.stylization.InlineStylizationConsentCard
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.stylization.StylizationConsent
import com.govorun.lite.stylization.hasInlineStylizationConsent
import com.product.ui.ProductScaffold
import com.product.ui.productScreenPadding

internal class UpgradeImprovementSetup(private val activity: ComponentActivity, private val onEnabled: () -> Unit) {
    var resumeAfterLogin by mutableStateOf(false)

    fun start() {
        if (GovorunAccountRepository.state.value.signedIn) {
            enable(afterSignIn = false)
        } else {
            activity.startActivity(Intent(activity, AccountActivity::class.java)
                .putExtra(AccountActivity.EXTRA_RETURN_TO_STYLIZATION, true)
                .putExtra(AccountActivity.EXTRA_FROM_UPGRADE_SETUP, true))
        }
    }

    private fun enable(afterSignIn: Boolean) {
        if (NetworkPolicy.choice(activity).value?.offline == true || NetworkPolicy.activeRefusal(activity) != null ||
            StylizationServerPreferences.mode(activity) == StylizationServerMode.SELF_HOSTED) return
        StylizationConsent.requestEnable(activity, afterSignIn = afterSignIn, enableAutomatic = true) { accepted ->
            if (accepted) onEnabled()
        }
    }

    @Composable
    fun showConsent(): Boolean {
        if (resumeAfterLogin) {
            val account by GovorunAccountRepository.state.collectAsStateWithLifecycle()
            LaunchedEffect(account) {
                if (!account.signedIn || shouldFinishAccountLogin(true, account)) {
                    resumeAfterLogin = false
                    if (account.signedIn) enable(afterSignIn = true)
                }
            }
        }
        if (!hasInlineStylizationConsent()) return false
        ProductScaffold(title = "Улучшение текста") { insets ->
            Column(Modifier.padding(insets).verticalScroll(rememberScrollState()).padding(productScreenPadding())) {
                InlineStylizationConsentCard()
            }
        }
        return true
    }
}
