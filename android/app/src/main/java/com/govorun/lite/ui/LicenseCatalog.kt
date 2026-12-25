package com.govorun.lite.ui

import android.content.res.AssetManager

internal data class LicenseDocument(val title: String, val group: String, val read: () -> String)

internal class LicenseCatalog(private val assets: AssetManager) {
    private fun readAsset(path: String): String = assets.open(path).bufferedReader().use { it.readText() }

    fun documents(): List<LicenseDocument> = buildList {
        val project = "Говорун"
        add(LicenseDocument("Авторы клавиатуры", project) {
            "Русские словари подсказок и свайпа — проект «Говорун».\n" +
                "Декодер русского свайпа — Дмитрий Киселев (Говорун / Govorun).\n" +
                "https://govorun.club\n\nКлавиатура Говоруна · Powered by FUTO Swipe technology"
        })
        val bundled = readAsset("third_party_licenses.txt")
        val appendixStart = sharedNotice.find(bundled)?.range?.first ?: bundled.length
        val main = bundled.substring(0, appendixStart)
        val shared = sharedNotice.findAll(bundled, appendixStart).associate { it.groupValues[1] to it.groups[2]!!.range }
        val starts = noticeHeading.findAll(main).toList()
        val introEnd = starts.firstOrNull()?.range?.first ?: bundled.length
        if (introEnd > 0) add(LicenseDocument("Сторонние компоненты", project) { bundled.substring(0, introEnd).trim() })
        starts.forEachIndexed { i, start ->
            val heading = start.groups[1] ?: requireNotNull(start.groups[2])
            val title = heading.value.trim()
            val end = starts.getOrNull(i + 1)?.range?.first ?: main.length
            val group = when {
                title.endsWith("(cargo)") || title == coreHeading || title == extraHeading -> "Библиотеки Rust"
                listOf("GigaAM", "Silero", "sherpa-onnx", "ONNX").any(title::startsWith) -> "Распознавание речи"
                else -> "Библиотеки Android и интерфейс"
            }
            val label = if (title == extraHeading) "Дополнительные зависимости Rust" else title.removeSuffix(" (cargo)")
            add(LicenseDocument(label, group) {
                val text = main.substring(heading.range.first, end).trim()
                val references = noticeReference.findAll(text).mapNotNull { shared[it.groupValues[1]] }.toList()
                if (references.isEmpty()) text else buildString {
                    append(text)
                    references.forEach { append("\n\n").append(bundled.substring(it).trim()) }
                }
            })
        }
        if (appendixStart < bundled.length) add(LicenseDocument("Общие тексты лицензий Rust", "Библиотеки Rust") {
            bundled.substring(appendixStart)
        })
        for ((title, path) in phoneticNotices + keyboardNotices) {
            val group = when {
                path.endsWith("/GPL-3.0.txt") -> project
                path.contains("/govorun-terms/") -> "Фонетический словарь"
                path.endsWith("/GEIST-OFL.txt") || path.endsWith("/ANDROID-RUNTIME-NOTICES.txt") -> "Библиотеки Android и интерфейс"
                else -> "Клавиатура и словари"
            }
            add(LicenseDocument(title, group) { readAsset(path) })
        }
    }

    private companion object {
        const val coreHeading = "Общее бизнес-ядро Rust (Android JNI)"
        const val extraHeading = "Additional locked Rust components (all targets and build tools):"
        val noticeHeading = Regex("""(?m)^([^\r\n]+ \(cargo\)|${Regex.escape(coreHeading)}|${Regex.escape(extraHeading)})\r?$|^={80}\r?\n([^\r\n]+)$""")
        val sharedNotice = Regex("""(?ms)^===== BEGIN LICENSE ([a-f0-9]{64}) =====\r?\n(.*?)^===== END LICENSE \1 =====""")
        val noticeReference = Regex("""(?m)^Notice: text-([a-f0-9]{64})\r?$""")
    }

    private val phoneticNotices = listOf(
        "Фонетические замены · авторы" to "licenses/govorun-terms/NOTICE",
        "Фонетические замены · MIT" to "licenses/govorun-terms/LICENSE-MIT",
        "Apache Commons Codec · Apache 2.0" to "licenses/govorun-terms/LICENSE-APACHE",
    )

    private val keyboardNotices = listOf(
        "Обучение клавиатуры · HeliBoard" to "licenses/keyboard-history/NOTICE.txt",
        "Очистка ссылок · AdGuard URL Tracking" to "licenses/clean-link/NOTICE.txt",
        "Каталог эмодзи · источники" to "licenses/keyboard-emoji/NOTICE.txt",
        "Каталог эмодзи · MIT" to "licenses/keyboard-emoji/MIT.txt",
        "FlorisBoard · Apache 2.0" to "licenses/keyboard-input/FLORISBOARD-NOTICE.txt",
        "AOSP LatinIME · Apache 2.0" to "licenses/keyboard-input/AOSP-NOTICE.txt",
        "Непрерывный ввод · RU" to "licenses/swipe-ru/ENGINE-NOTICE.txt",
        "Декодер Говоруна · GPLv3" to "licenses/swipe-ru/DECODER-LICENSE.txt",
        "FUTO Swipe · модель" to "licenses/swipe-ru/FUTO-model-LICENSE.txt",
        "Словарь RU · источники" to "licenses/swipe-ru/NOTICE.txt",
        "Словарь Лебедева" to "licenses/swipe-ru/README_ru_RU.txt",
        "Русские подсказки · источники и изменения" to "licenses/russian-suggestions/NOTICE.txt",
        "Модель подсказок Говоруна · источники" to "licenses/prefix-ranker/NOTICE.txt",
        "Модель подсказок · авторы Tatoeba" to "licenses/prefix-ranker/Tatoeba-authors.txt",
        "llama.cpp · MIT" to "licenses/prefix-ranker/llama.cpp-MIT.txt",
        "SentencePiece · Apache 2.0" to "licenses/prefix-ranker/SentencePiece-Apache-2.0.txt",
        "Разговорные подсказки · участники Tatoeba" to "licenses/russian-suggestions/Tatoeba-conversation.json",
        "Английские подсказки · источники и изменения" to "licenses/english-suggestions/NOTICE.txt",
        "Русские подсказки · CC BY-SA 4.0" to "licenses/russian-suggestions/CC-BY-SA-4.0.txt",
        "Калибровка RU · CC BY-SA 4.0" to "licenses/swipe-ru/CALIBRATION-CC-BY-SA-4.0.txt",
        "Контекст · Tatoeba" to "licenses/swipe-ru/CONTEXT-NOTICE.txt",
        "Участники Tatoeba" to "licenses/swipe-ru/TATOEBA-CONTRIBUTORS.json",
        "ExecuTorch · runtime" to "licenses/swipe-ru/EXECUTORCH-LICENSE",
        "Android-библиотеки" to "licenses/ANDROID-RUNTIME-NOTICES.txt",
        "Непрерывный ввод · EN" to "licenses/swipe-en/NOTICE.txt",
        "Данные жестов FUTO · MIT" to "licenses/swipe-en/FUTO-DATA-LICENSE.txt",
        "Приложение · GPLv3" to "licenses/GPL-3.0.txt",
        "Geist · SIL OFL" to "licenses/GEIST-OFL.txt",
    )
}
