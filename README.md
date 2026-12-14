<p align="center">
  <img src="assets/hero.png" alt="Говорун для Android, macOS и Windows" width="100%">
</p>

<p>
  <a href="https://github.com/amidexe/govorun-echo"><img align="left" src="assets/echo-screens.png" width="124" alt="Эхо: запись с расшифровкой, список заметок и фильтры"></a>
  <a href="https://github.com/amidexe/govorun-echo"><strong>Попробуйте Говорун Эхо →</strong></a><br>
  Голосовые заметки с распознаванием Говоруна, поиском и тегами.
  <br clear="left">
</p>

## Что умеет Говорун 2

- **Диктовка на Android.** Обновили модель распознавания до GigaAM v4. Говорун лучше распознаёт русский и английский. Текст может появляться по ходу диктовки или после подтверждения. В настройках диктовки можно включить вариант **GigaAM-Dev** — community-дообучение GigaAM v4, которое точнее пишет IT-термины (MIT).
- **Диктовка на компьютере.** Голосовой ввод запускается сочетанием клавиш. Текст появляется там, где курсор.
- **Один Говорун на телефоне и компьютере.** Android, macOS и Windows с общим словарём, стилями и статистикой.
- **Свой словарь.** Имена, термины и замены. Новые слова можно добавлять голосом.
- **Статистика.** Сколько слов надиктовано и сколько времени заняла диктовка. На Android отдельно видны показатели набора и свайпа.
- **Улучшение текста нейросетью (бета).** Убрать повторы, сократить, оформить в нужном стиле — через свой OpenAI-совместимый сервер без аккаунта или через сервис Говоруна.
- **Синхронизация.** Настройки, словарь и стили на всех ваших устройствах — по желанию, после входа.
- **Доступность.** Отдельные озвучиваемые действия для экранного диктора.
- **Recognition API для разработчиков.** Другие Android-приложения — заметки, планеры, дневники — могут распознавать речь через Говорун, без своей модели и интернета.

### Клавиатура Говоруна на Android

С клавиатурой Говоруна можно диктовать и сразу править текст или улучшать его нейросетью.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/android-keyboard/keyboard-voice-dark.png">
  <img src="assets/android-keyboard/keyboard-voice-light.png" width="100%" alt="Три экрана Говоруна на Android. Клавиатура для диктовки и правки, компактная панель и график за неделю с демонстрационными данными.">
</picture>

- **Компактная панель.** Клавиатуру можно свернуть до одной строки, чтобы освободить место для текста.
- **Набор и жесты.** Свайп на русском и английском, подсказки, автокоррекция и жесты для редактирования.
- **Внешний вид.** Светлая и тёмная темы, динамические цвета Android, настройки высоты клавиатуры и шрифта.

Для клавиатуры Говоруна специальные возможности не нужны.

Со своей клавиатурой можно диктовать в режиме совместимости через плавающую кнопку Говоруна (нужно включить специальные возможности Android).

Для свайпа используются FUTO Swipe, ExecuTorch и декодер Говоруна на Rust.

## Скачать

**Android**

- **[APK на GitHub](https://github.com/amidexe/govorun-lite/releases?q=Android&expanded=true).** Для Android 12 и новее, ARM64.
- **[RuStore](https://www.rustore.ru/catalog/app/com.govorun.lite).** Пока доступен Говорун 1.0.15. Рассчитываем в ближайшее время выпустить там Говорун 2 с клавиатурой.
- **Obtainium.** Добавьте репозиторий `https://github.com/amidexe/govorun-lite` с настройками по умолчанию. Obtainium выберет выпуски с APK.

**Windows и macOS**

[Скачать установщик на GitHub](https://github.com/amidexe/govorun-lite/releases?q=Windows&expanded=true)

- **Windows 10 и 11, x64.** Установщик работает без прав администратора.
- **macOS 13.4 и новее, Apple Silicon (M1 и новее).** Перенесите приложение из DMG в «Программы» и выдайте разрешения при первом запуске.

Если Говорун уже установлен на компьютере, обновление можно проверить в разделе «О программе» кнопкой «Проверить обновления». Настройки, словарь и статистика сохранятся.

**Рекомендуемая конфигурация.** Для Windows — процессор с 4 ядрами и от 8 ГБ памяти, лучше 16 ГБ. Для Mac — от 8 ГБ памяти.

**GigaAM v4 для Windows и macOS** пока доступна только в тестовом канале. Стабильный релиз планируем выпустить в ближайшее время после тестирования.

В этих сборках распознавание ускоряется через Core ML на macOS и DirectML на совместимых видеокартах Windows. Доступен и режим работы на процессоре. Скорость можно измерить в «Проверке распознавания».

Контрольные суммы файлов — в `SHA256SUMS` каждого релиза.

[Справка по первому запуску на macOS](https://support.apple.com/102445) · [Ограниченные настройки Android](https://support.google.com/android/answer/12623953?hl=ru)

## Улучшение текста и приватность

Речь распознаётся на устройстве. Улучшение текста включается отдельно, и вы выбираете, какой сервис использовать.

- **Свой сервер.** Текст обрабатывает выбранный вами OpenAI-совместимый сервер. На Android можно сохранить несколько подключений и переключаться между ними. Аккаунт Говоруна для этого не нужен.
- **Сервис Говоруна.** Требуются аккаунт и согласие с условиями. К запросу улучшения прикладывается одноразовый анонимный пропуск. Имя, почта и идентификатор аккаунта в запрос не входят.

На сервер улучшения отправляются текст и инструкция для обработки. Аудио остаётся на устройстве. [Подробности обработки данных](https://govorun.club/legal)

## Для разработчиков

### Recognition API

Приложения Android могут распознавать речь через Говорун. После разрешения пользователя они передают запись или PCM-поток и получают текст. Распознавание выполняется на устройстве. [Описание интерфейса (AIDL)](android/app/src/main/aidl/com/govorun/api/v1)

### Как устроен код

| Папка | Что внутри |
| --- | --- |
| [shared/core](shared/core) | Общая логика на Rust |
| [shared/core-http](shared/core-http), [shared/styles-http](shared/styles-http) | Сетевые запросы: аккаунт и улучшение текста |
| [shared/jvm-bridge](shared/jvm-bridge) | Связь ядра с Android |
| [shared/schema](shared/schema) | Типы данных, сгенерированные из ядра |
| [android/app](android/app), [android/product-ui](android/product-ui) | Приложение для Android |
| [android/embedded-keyboard](android/embedded-keyboard) | Клавиатура Говоруна и декодер свайпа |
| [desktop/src](desktop/src) | Интерфейс приложения для компьютера (Svelte) |
| [desktop/src-tauri](desktop/src-tauri) | Приложение для компьютера на Tauri: окна, хранилище, обновления |
| [desktop/os-runtime](desktop/os-runtime) | Микрофон, клавиши и вставка текста на macOS и Windows |
| [desktop/vendor/handy-keys](desktop/vendor/handy-keys) | Глобальные клавиши из проекта Handy (MIT). [Атрибуция](desktop/vendor/handy-keys/NOTICE.txt) |
| [macos](macos), [windows](windows) | Ресурсы и подготовка библиотек для сборки; отдельных приложений здесь нет |

В Android-версии с клавиатурой речь распознаёт GigaAM v4. Границы речи определяет Silero VAD.

### Сборка из исходников

Модели и библиотеки скачиваются при подготовке, их контрольные суммы
проверяются. Свою сборку подписывайте своим ключом.

**Android.** Для сборки нужны JDK 17, Android SDK 37.1, NDK 28.2.13676358, Rust, Python 3.11 или новее, Bash и curl. Укажите путь к SDK в `ANDROID_HOME`. Gradle собирает приложение с клавиатурой и Rust-декодером. Готовые русские и английские словари набора и свайпа входят в исходное дерево и упаковываются в APK.

```bash
rustup target add aarch64-linux-android
cd android
./scripts/download-sherpa-onnx.sh
./scripts/download-model.sh
./scripts/download-runtime-assets.sh
./gradlew :app:assembleDebug
```

Готовый APK: `android/app/build/outputs/apk/debug/app-debug.apk`. Отладочная
сборка ставится рядом с обычной и не заменяет её.

**Компьютер.** Нужны Node.js 22.12+ или 24+, Rust и Python 3. На Mac — Xcode
с Command Line Tools, на Windows — PowerShell 7 и Visual Studio Build Tools
с C++ и Windows SDK.

```bash
# macOS, Apple Silicon
python3 desktop/scripts/build-macos.py
```

```powershell
# Windows x64, Developer PowerShell
pwsh -File desktop/scripts/build-windows.ps1
```

Для сборки с GigaAM v4 используются флаги `--gigaam-v4` на macOS и `-GigaAmV4` на Windows.

Типы для Kotlin и TypeScript создаёт [генератор](shared/scripts/generate-boundary-models.py).

## Лицензии

Основной код Говоруна — [MIT](LICENSE). Код встроенной [клавиатуры Android](android/embedded-keyboard/LICENSE) и [декодера свайпа](android/embedded-keyboard/swipe/native/LICENSE) — GPL-3.0-only.

При распространении Android-сборки с клавиатурой действуют условия GPLv3, включая предоставление соответствующих исходников.

**Словари клавиатуры** подготовлены проектом «Говорун» на основе открытых источников. Авторы исходных данных, лицензии и наши доработки описаны в уведомлениях о [русских подсказках](android/embedded-keyboard/src/main/assets/licenses/russian-suggestions/NOTICE.txt), [русском свайпе](android/embedded-keyboard/swipe/dictionary-attribution.txt) и [английских подсказках](android/embedded-keyboard/src/main/assets/licenses/english-suggestions/NOTICE.txt).

**Модель свайпа для русского и английского.** Powered by FUTO Swipe technology. [Условия использования весов](android/embedded-keyboard/src/main/assets/licenses/swipe-ru/FUTO-model-LICENSE.txt).

Уведомления о сторонних библиотеках собраны отдельно для каждой платформы.
[компьютер](desktop/THIRD_PARTY_LICENSES.txt),
[Android](android/app/src/main/assets/third_party_licenses.txt),
[macOS](macos/THIRD_PARTY_LICENSES.txt), [Windows](windows/THIRD_PARTY_LICENSES.txt).

Название «Говорун», птичка и фирменные изображения по MIT не передаются —
подробности в [BRAND_NOTICE.txt](BRAND_NOTICE.txt).

### Благодарности

Говорун построен на работе замечательных открытых проектов. Спасибо их авторам:

- [GigaAM](https://github.com/salute-developers/GigaAM) — распознавание речи;
- [Silero VAD](https://github.com/snakers4/silero-vad) — определение речи и пауз;
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) — обработка речи на Android;
- [Handy](https://github.com/cjpais/Handy) — код глобальных горячих клавиш для настольного клиента.
- [Tauri](https://github.com/tauri-apps/tauri) — основа приложения для компьютера;
- [Svelte](https://github.com/sveltejs/svelte) — интерфейс приложения для компьютера.

Отдельное спасибо участникам [4PDA](https://4pda.to/forum/index.php?showtopic=1121176) и сообществу Хабра
за обратную связь и помощь в тестировании.

### Code signing policy

Подпись установщиков Windows — в процессе настройки.

Free code signing provided by [SignPath.io](https://about.signpath.io/), certificate by [SignPath Foundation](https://signpath.org/).

За изменения в коде, их проверку и ручное одобрение подписи отвечает [amidexe](https://github.com/amidexe).

[Политика обработки данных](https://govorun.club/legal#privacy)

[govorun.club](https://govorun.club) · [Условия и политика](https://govorun.club/legal) · [Говорун 1 — только офлайн](https://github.com/amidexe/govorun-lite/releases/tag/v1.0.15)
