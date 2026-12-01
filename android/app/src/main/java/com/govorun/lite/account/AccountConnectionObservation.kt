package com.govorun.lite.account

import com.govorun.lite.network.NetworkRefusal

enum class AccountConnection { AVAILABLE, NO_INTERNET, BLOCKED, SERVICE_UNREACHABLE }

/** Content-free Android network and transport observations, independent of account authority. */
internal class AccountConnectionObservation {
    private var network = AccountConnection.AVAILABLE
    private var requestFailed = false

    @Synchronized
    fun networkChanged(available: Boolean, blocked: Boolean = false, recovered: Boolean = false): AccountConnection {
        val next = when {
            blocked -> AccountConnection.BLOCKED
            !available -> AccountConnection.NO_INTERNET
            else -> AccountConnection.AVAILABLE
        }
        if (next == AccountConnection.AVAILABLE && (network != next || recovered)) requestFailed = false
        network = next
        return current()
    }

    @Synchronized
    fun requestCompleted(succeeded: Boolean): AccountConnection {
        requestFailed = !succeeded
        return current()
    }

    private fun current() = if (network == AccountConnection.AVAILABLE && requestFailed)
        AccountConnection.SERVICE_UNREACHABLE else network
}

internal const val NO_INTERNET_MESSAGE = "Нет доступа к интернету"
private const val NO_INTERNET_HINT = "Проверьте подключение к интернету."
internal const val ACCOUNT_SERVICE_UNREACHABLE_MESSAGE = "Нет связи с сервисом «Говоруна»"
private const val ACCOUNT_NETWORK_BLOCKED_MESSAGE = "Доступ к сети для «Говоруна» ограничен"

internal fun networkRefusalMessage(refusal: NetworkRefusal): String = when (refusal) {
    NetworkRefusal.OFFLINE -> "Офлайн · Выключите в меню"
    NetworkRefusal.ROAMING -> "Офлайн в роуминге · Выключите в настройках"
}

/** Localized display of Android connectivity, transport and profile freshness. */
internal val AccountState.connectionMessage: String?
    get() = when {
        networkRefusal != null && !networkAvailable -> networkRefusalMessage(networkRefusal)
        connection == AccountConnection.NO_INTERNET -> NO_INTERNET_MESSAGE
        connection == AccountConnection.BLOCKED -> ACCOUNT_NETWORK_BLOCKED_MESSAGE
        connection == AccountConnection.SERVICE_UNREACHABLE -> ACCOUNT_SERVICE_UNREACHABLE_MESSAGE
        signedIn && !profileFresh -> "Не удалось проверить доступ к улучшению текста"
        else -> null
    }

internal val AccountState.connectionHint: String
    get() = when {
        networkRefusal != null && !networkAvailable -> ""
        connection == AccountConnection.NO_INTERNET -> NO_INTERNET_HINT
        connection == AccountConnection.BLOCKED -> "Проверьте ограничения сети в Android и настройки VPN."
        else -> "Повторите попытку позже."
    }
