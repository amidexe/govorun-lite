package com.govorun.lite.util

/** Current preference names; preserve them when changing UI or adapters. */
internal object StorageKeys {
    const val PREFS_FILE = "govorun_lite_prefs"

    object Key {
        // Declare ordinary portable switches here once. Consent, access and local state stay plain keys.
        private val switches = linkedSetOf<String>()
        internal val portableSwitches: Set<String> get() = switches
        private fun portableSwitch(key: String) = key.also { check(switches.add(it)) }

        val HEADSET_MICROPHONE = portableSwitch("headset_microphone")
        const val AUTOMATIC_MICROPHONE = "automatic_microphone"
        val PAUSE_MEDIA_FOR_DICTATION = portableSwitch("pause_media_for_dictation")
        val HAPTICS_ENABLED = portableSwitch("haptics_enabled")
        const val VOLUME_KEY_ENABLED = "volume_key_enabled"
        // The old switch controlled both gestures. Keep it as a read-only upgrade fallback.
        const val LEGACY_HOLD_PLAIN = "volume_key_plain"
        val BUTTON_HOLD_PLAIN = portableSwitch("dictation_button_hold_plain")
        val VOLUME_HOLD_PLAIN = portableSwitch("volume_hold_plain")
        val HIDE_IN_SEARCH = portableSwitch("hide_in_search")
        val BIRD_SELECTION_EDIT = portableSwitch("bird_selection_edit")
        const val FLOATING_BIRD_ENABLED = "floating_bird_enabled"
        const val BUBBLE_ALPHA = "bubble_alpha"
        const val BUBBLE_RECORDING_ALPHA = "bubble_recording_alpha"
        const val BUBBLE_COLOR = "bubble_color"
        val BUBBLE_ALPHA_CHOSEN_FOR_COLOR = portableSwitch("bubble_alpha_chosen_for_color")
        const val BUBBLE_SIZE = "bubble_size"
        const val BUBBLE_Y = "bubble_y"
        const val BUBBLE_Y_PORTRAIT = "bubble_y_portrait"
        const val BUBBLE_Y_LANDSCAPE = "bubble_y_landscape"
        const val BUBBLE_SIDE = "bubble_side"
        const val BUBBLE_EDGE_MARGIN = "bubble_edge_margin"
        val BUBBLE_POSITION_LOCKED = portableSwitch("bubble_position_locked")
        const val DICTIONARY = "dictionary_text"
        const val DICTIONARY_PHONETIC = "dictionary_phonetic_beta"
        const val DICTIONARY_REGEX = "dictionary_regex_experiment"
        val CLIPBOARD_CLEAN_LINKS = portableSwitch("keyboard_clipboard_clean_links")
        const val DICTIONARY_ENABLED = "dictionary_enabled"
        /** Read only: the choice before 2.0.48, when «medium» was stored for everyone. */
        const val PAUSE_LENGTH = "pause_length"
        const val PAUSE_CHOICE = "pause_choice"
        val KEEP_SCREEN_ON = portableSwitch("keep_screen_on")
        const val COPY_BIRD_DICTATION_ON_FAILURE = "copy_bird_dictation_on_failure"
        const val REMEMBER_LAST_DICTATION = "remember_last_dictation"
        const val MODEL_UNLOAD_MINUTES = "model_unload_minutes"
        const val AUTO_STOP_MINUTES = "auto_stop_minutes"
        const val STYLIZATION_ENABLED = "stylization_enabled"
        const val STYLIZATION_STYLE = "stylization_style"
        const val STYLIZATION_CONSENT_VERSION = "stylization_consent_version"
        const val STYLIZATION_CONSENT_AT = "stylization_consent_at"
        const val APP_FILTER_MODE = "app_filter_mode"
        const val APP_FILTER_PACKAGES = "app_filter_packages"
        const val ONBOARDING_STEP = "onboarding_step"
        const val ONBOARDING_DONE = "onboarding_done"
        const val DICTATION_IN_KEYBOARD = "dictation_in_keyboard"
        const val KEYBOARD_SUGGEST_EDIT_WHILE_TYPING = "keyboard_suggest_edit_while_typing"
        val KEYBOARD_COMPACT_ON_VOLUME_HOLD = portableSwitch("keyboard_compact_on_volume_hold")
        val FULL_KEYBOARD_IN_SEARCH = portableSwitch("full_keyboard_in_search")
        const val LAST_ORDINARY_KEYBOARD_COMPACT = "last_ordinary_keyboard_compact"
        const val STATS_WORDS = "stats_words_total"
        const val STATS_SECONDS = "stats_seconds_total"
        const val STATS_WORDS_TODAY = "stats_words_today"
        const val STATS_TODAY_DATE = "stats_today_date"
        const val OFFLINE_MODE = "offline_mode"
        const val NO_NETWORK_IN_ROAMING = "no_network_in_roaming"
        // Ids of the server's home-screen announcements this person closed; local only, never synced.
        const val ANNOUNCEMENTS_CLOSED = "announcements_closed"
    }
}
