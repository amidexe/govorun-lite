package com.govorun.lite.account

import android.app.Activity
import android.content.Intent
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.util.StylizationPrefs
import com.govorun.lite.ui.OnboardingActivity
import com.govorun.lite.util.HomePreferences
import com.govorun.lite.ui.MainActivity
import com.govorun.lite.ui.SubscriptionActivity

/** The device-limit branch must finish at the same destination as ordinary OAuth. */
internal fun finishAccountLogin(activity: Activity, account: AccountState = GovorunAccountRepository.state.value) {
    val destination = AccountLoginReturnHandoff.consume(activity)
    val intent = accountLoginDestinationIntent(activity, destination)
    if (account.signedIn && account.secureStorageProblem == null) {
        val official = StylizationServerPreferences.mode(activity) == StylizationServerMode.GOVORUN &&
            NetworkPolicy.choice(activity).value?.offline != true
        val firstLogin = StylizationPrefs.beginFirstLogin(activity, official)
        if (firstLogin && (destination == AccountLoginDestination.HOME || destination == AccountLoginDestination.SUBSCRIPTION) &&
            (account.hasEntitlement || account.freeAccessAvailable) && NetworkPolicy.activeRefusal(activity) == null) {
            intent.putExtra(MainActivity.EXTRA_CONTINUE_STYLIZATION, true)
        }
    }
    activity.startActivity(intent)
    activity.finish()
}

internal fun accountLoginDestinationIntent(context: android.content.Context, destination: AccountLoginDestination): Intent {
    val intent = when {
        destination == AccountLoginDestination.UPGRADE_SETUP && HomePreferences.keyboardIntroVisible(context) ->
            OnboardingActivity.dictationSurfaceIntent(context, tryKeyboard = true)
                .putExtra(OnboardingActivity.EXTRA_CONTINUE_IMPROVEMENT, true)
        destination == AccountLoginDestination.SUBSCRIPTION -> Intent(context, SubscriptionActivity::class.java)
        else -> Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_CONTINUE_STYLIZATION,
                destination == AccountLoginDestination.STYLIZATION || destination == AccountLoginDestination.UPGRADE_SETUP)
    }
    return intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}

internal fun shouldFinishAccountLogin(explicitLogin: Boolean, state: AccountState): Boolean =
    explicitLogin && state.signedIn && !state.syncing && !state.deviceLimitReached &&
        state.secureStorageProblem == null && state.dataSyncMode != AccountDataSyncMode.EVALUATING
