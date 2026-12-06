package com.govorun.lite.ui.onboarding

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.AccountState
import com.govorun.lite.account.connectionMessage
import com.govorun.lite.account.styleSetupNeedsSubscription
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.StylizationPrefs

@Composable
internal fun onboardingTrialAvailable(upgrading: Boolean = false): Boolean {
    val context = LocalContext.current
    val account by GovorunAccountRepository.state.collectAsStateWithLifecycle()
    val network by NetworkPolicy.choice(context).collectAsStateWithLifecycle()
    return network?.offline != true && onboardingTrialAvailable(context, account, upgrading)
}

internal fun onboardingTrialAvailable(context: Context, account: AccountState, upgrading: Boolean): Boolean {
    if (NetworkPolicy.activeRefusal(context) != null ||
        StylizationServerPreferences.mode(context) == StylizationServerMode.SELF_HOSTED ||
        StylizationPrefs.automaticOptedOut(context)) return false
    if (upgrading && Prefs.isStylizationEnabled(context)) return false
    if (!account.available || !account.signedIn) return account.available
    if (account.connectionMessage != null || styleSetupNeedsSubscription(account)) return false
    return if (account.hasEntitlement) upgrading && account.hasOfficialAccess else account.starterGrant.eligible
}
