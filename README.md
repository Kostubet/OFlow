# OFlow

**Frosted и Liquid Glass для ColorOS** · модуль LSPosed на Kotlin

Модуль всё ещё на ранней стадии разработки. Возможны сбои и различия между версиями ColorOS.

The module is still in early development. Expect bugs and differences between ColorOS versions.

Зимнее оформление добавляет снег на страницы приложения. Зажатие баннера OFlow запускает праздничную мелодию с салютом и вибрацией на каждой ноте. Оба эффекта отключаются отдельно в **О модуле → Настройки**. Прежние звук и вибрация возвращаются при отключении праздничной мелодии.

[![Kostubet Topics in Telegram](https://img.shields.io/badge/Telegram-Kostubet%20Topics-229ED9?style=for-the-badge&logo=telegram&logoColor=white)](https://t.me/KostubetTopics)

[Русский](#русский) · [English](#english) · [Releases](https://github.com/Kostubet/OFlow/releases) · [Actions](https://github.com/Kostubet/OFlow/actions)

[Изменения / What's new](CHANGELOG.md)

## Русский

Модуль LSPosed на Kotlin, который добавляет Frosted и Liquid Glass для иконок лаунчера. Красивый фон иконок с гибкой настройкой. Форк [CherryPick Icons](https://github.com/immorgue/CherryPick-Icons).

### Возможности

- Разделы «Функций» сгруппированы в System Launcher, System UI и общие настройки. Поиск по русским и английским названиям показывает найденную настройку под названием раздела.
- В «О модуле → Настройки → Оформление COUI» можно переключаться между оригинальным COUI и COUI 2.0 независимо от светлой или тёмной темы.
- Стекло для иконок, папок, виджетов, докбара и индикатора страниц. Для разных элементов доступны свои настройки.
- В **Функции → Папки → Общие** можно включить раскрытие папок рабочего стола по центру. В **Стиль → Стекло открытой папки** отдельно настраивается её фон.
- Стекло для баннеров уведомлений, развёрнутых «Живых оповещений», панели громкости и элементов экрана блокировки.
- Независимое стекло центра управления и центра уведомлений ColorOS 17 с живым фоном, настройками отдельных компонентов и предпросмотром.
- Размытие и его прозрачность под выбором материала, опциональная оптика AndroidLiquidGlass, окрашивание под обои, краевое освещение и контуры. Живой фон обновляется с частотой дисплея до 120 к/с.
- Эффект «джина» при открытии и закрытии приложений. Деформация окна следует за системным переходом ColorOS.
- Предпросмотр стекла, сохранение именованных настроек и экспорт диагностики. Конфигом можно поделиться в JSON и посмотреть его оформление на обоях и системных элементах устройства получателя перед применением. Интерфейс на русском и английском.
- Для предпросмотра виджетов и папок подходят системные образцы, даже если элемента нет на рабочем столе. Кадры живых обоев обновляются в открытом предпросмотре, когда прошивка предоставляет их модулю.
- Вкладка «Камера» открывает экспериментальный iOS Smooth Video Zoom для задней камеры в режиме записи. Для сборки OnePlus 13 IN `CPH2649_17.0.0.102(EX01)` проверяется версия `com.oplus.camera` 7.006.144 и сигнатуры контроллера.

### Установка и совместимость

В разделе «Анимации iOS» можно включить движок переходов между приложениями и рабочим столом, настроить наклон и деформацию. На прошивках, где системный переход не поддерживается, OFlow сохраняет штатную анимацию.

1. Скачайте подписанный APK из [Releases](https://github.com/Kostubet/OFlow/releases).
2. Установите его и включите **OFlow** в LSPosed. Совместимость отдельных функций с Vector ограничена.
3. Выберите системный лаунчер в области действия модуля. Для эффектов уведомлений, громкости и экрана блокировки выберите также **System UI**.
4. В настройках значков ColorOS стиль Flux называется **«Градиент»**. При выборе стиля в «Оформлении» OFlow переводит классический режим и «Градиент → Чёткий» в **«Градиент → Тёмный»**. После изменения области действия перезапустите соответствующий процесс.

Основная конфигурация разработки — OnePlus 13, ColorOS 17 и системный лаунчер 17.3.12. Доступность отдельных эффектов зависит от версии прошивки и лаунчера. [Подробнее об установке](INSTALL.md#русский)

Для плавного зума выберите штатную «Камеру» в области OFlow в LSPosed и запустите её заново. В OFlow откройте «Камера → iOS Smooth Video Zoom», включите сглаживание и выберите нужные виды управления. График реагирует на ручные настройки и меняет шкалу времени под выбранную траекторию. Запишите короткое приближение и отдаление внутри диапазона одного объектива на 1080p и 4K при 30 и 60 FPS. Сравните сохранённые ролики с выключенной функцией. Для проверки быстрого разворота смените направление зума в середине движения. Переходы между объективами выполняет штатная камера. Числа в диагностике доступны при включённом сборе метрик, если камера возвращает коэффициент в метаданных кадров.

В «Функции → Стекло центра управления и уведомлений» выберите панель, включите стекло и настройте материал. Оба эффекта по умолчанию выключены и требуют области **System UI**. У каждого поддерживаемого элемента можно переопределить радиус размытия и непрозрачность либо вернуть системное оформление.

Фон центра управления использует системную анимацию ColorOS. У него свои настройки радиуса размытия, яркости и затемнения.

У стекла «Мягкий свет» независимые профили для центра управления, центра уведомлений, уведомлений и развёрнутых активностей на экране блокировки и умной боковой панели. Для первых трёх выберите область **System UI**, для боковой панели — **Умная боковая панель** (`com.coloros.smartsidebar`). После первого включения перезапустите соответствующее системное приложение. Кнопка перезапуска боковой панели находится вверху её раздела. Для плиток и уведомлений в шторке «Мягкий свет» — единственный стиль. В остальных разделах его можно выбрать в меню «Тип стекла» и настроить ширину зоны преломления отдельно.

Откройте **О модуле → Обновления**, чтобы проверить опубликованные сборки, включить уведомления и установить подписанный APK прямо из OFlow. Android может запросить разрешение на установку или показать окно подтверждения.

Начиная со сборки 426, проверка использует публичный файл версии и резервное зеркало; API GitHub остаётся запасным источником. Файл обновляется автоматически после публикации релиза. Если старая сборка не видит OFlow после переезда репозитория, скачайте подписанный APK из Releases и установите его поверх текущей версии. Фоновые проверки выполняются примерно раз в 8 часов с учётом ограничений Android; кнопка проверки запрашивает данные сразу.

На совместимом лаунчере ColorOS 17 войдите в режим редактирования рабочего стола и нажмите **Оформление**. Режим «По умолчанию» возвращает штатный вид иконок и виджетов. Чтобы снова применить прежние настройки OFlow, выберите **Использовать ручные настройки** в разделе «Иконки» или «Виджеты».

В каждом разделе стекла настройки «Размытие» и «Прозрачность размытия» находятся сразу после выбора материала. Прозрачность определяет, сколько исходного фона видно через размытый слой. У нового движка остаются настройки оптики. Живой фон обновляется автоматически с целью до 120 к/с. Фактическая частота зависит от дисплея и того, как быстро система отдаёт новые кадры.

Настройки материала сгруппированы по размытию, качеству и частоте обновления, а также оптике. Уровень размытия нового движка регулируется до 200%. Яркость фона можно менять отдельно от размытия и непрозрачности стекла.

### Каталог конфигов

Откройте **Функции → Каталог конфигов**. Ищите по названию, описанию или нику автора. Нажмите на конфиг, чтобы открыть предпросмотр на своих обоях. Поверхности в предпросмотре сгруппированы по типу стекла. Для публикации войдите через GitHub в **О модуле → Аккаунт OFlow**, выберите публичный ник и нажмите «+» внизу каталога. Свои конфиги можно удалить из каталога через «Мои публикации». Лайки и избранное привязаны к аккаунту OFlow. Их счётчики видны всем.

Для включения каталога в сборке подключите [сервер каталога](supabase/README.md).

### Сборка и публикация

Понадобятся JDK 21 и Android SDK API 37. Укажите SDK через `ANDROID_HOME` или `local.properties`. Интерфейс настроек использует официальные библиотеки COUI 2.0.0 из Maven Central. [Исходники COUI](https://github.com/suqi8/coui/tree/v2.0.0)

~~~sh
./gradlew :app:assembleRelease :app:lintRelease :app:testDebugUnitTest
~~~

На Windows используйте `gradlew.bat`. Gradle записывает APK в `app/build/outputs/apk/release/app-release.apk`.

GitHub Actions запускает сборку, lint и unit-тесты при изменениях `main` и в pull request. В отчёте запуска доступны APK `oflow-preview` и результаты проверок `android-checks`. APK из CI подписан тестовым ключом для пробной установки. Подписанные обновления находятся в Releases.

Для новой публикации обновите `versionName` и `versionCode`, отправьте коммит и поставьте соответствующий тег. После проверок Actions подпишет APK и опубликует предварительный релиз с файлом SHA-256.

~~~sh
git tag v0.2.78-build328
git push origin v0.2.78-build328
~~~

Для подписи используются секреты GitHub Actions `CPI_SIGNING_KEYSTORE`, `CPI_SIGNING_STORE_PASSWORD` и `CPI_SIGNING_KEY_PASSWORD`. Переменные `CPI_SIGNING_KEY_ALIAS` и `CPI_SIGNING_CERT_SHA256` задают псевдоним и отпечаток сертификата. Для обновления установленного OFlow нужен прежний сертификат.

### Исходники и поддержка

- [Архитектура рендера](ARCHITECTURE.md) и [настройки материалов](CUSTOM_GLASS.md).
- [Как предложить изменения](CONTRIBUTING.md#русский).
- [Сообщить об ошибке](https://github.com/Kostubet/OFlow/issues/new/choose) или обсудить её в [Kostubet Topics](https://t.me/KostubetTopics).
- [Лицензия GPL v3](COPYING), [благодарности и сторонний код](THIRD_PARTY_NOTICES.md), [поддержать разработку](https://pay.cloudtips.ru/p/e6230fb4).

## English

Winter decoration adds snowfall throughout the app. Holding the OFlow banner plays a festive melody with a firework and haptic tap on every note. Both effects have separate switches in **About → Settings**. Disabling the festive melody restores the original audio and vibration.

An LSPosed module written in Kotlin that brings Frosted and Liquid Glass design to launcher icons. A beautiful icon backdrop engine with nice customisation. A fork of [CherryPick Icons](https://github.com/immorgue/CherryPick-Icons).

- Frosted and Liquid Glass for icons, folders, widgets, the dock and page indicators.
- In **Features → Folders → General**, enable centered opening for home screen folders. **Style → Open folder glass** controls the open folder's background independently.
- In About → Settings → COUI appearance, choose Original COUI or COUI 2.0 independently of light or dark mode.
- Glass settings for notification banners, expanded Live Alerts, the volume panel and lock screen elements.
- Independent glass controls and live material previews for the original ColorOS 17 Control and Notification Centers.
- Each glass section puts Blur and Blur transparency directly below the material picker. AndroidLiquidGlass optics are optional. Moving backdrops target up to 120 FPS, subject to the display and capture performance.
- Live wallpaper blur, refraction, wallpaper tint, edge highlights and outlines.
- Genie-style window deformation during app launch and return, driven by the stock ColorOS transition.
- Material previews, named settings profiles and diagnostic export. Share settings as JSON and preview them with the recipient’s wallpaper and system elements before applying.
- Widget and folder previews can use system samples without adding anything to the home screen. An open preview refreshes live wallpaper frames when the firmware makes them available.
- The Camera tab contains experimental iOS Smooth Video Zoom for rear-camera recording. Compatibility checks cover stock Camera 7.006.144 on OnePlus 13 IN `CPH2649_17.0.0.102(EX01)`.

### Installation

The iOS Animations page lets you enable the transition engine for opening apps and returning home and adjust tilt and deformation. OFlow uses the stock animation on firmware where the system transition is unsupported.

Install the signed APK from [Releases](https://github.com/Kostubet/OFlow/releases). Enable the module in LSPosed and select the system launcher. Some features have limited compatibility with Vector. Select **System UI** for system overlays and the lock screen. ColorOS calls its Flux icon style **Gradient**. Choosing a OFlow Appearance style changes Classic and Gradient → Bright to **Gradient → Dark**. The main development device is the OnePlus 13 on ColorOS 17 with launcher 17.3.12. Feature availability depends on the firmware. [Full installation guide](INSTALL.md#english)

To test smooth zoom, add stock Camera to the LSPosed scope and reopen it. In OFlow, open **Camera → iOS Smooth Video Zoom**, turn it on, and select the controls to smooth. The graph updates with manual adjustments and scales its time axis to the trajectory. Compare saved recordings at 1080p and 4K, at 30 and 60 FPS, while zooming within one lens range and changing direction mid-zoom. Lens switches use the stock camera path.

Soft-light glass has independent profiles for control center, notification shade, lock-screen notifications and expanded live activities, and Smart Sidebar. Select **System UI** in LSPosed for the first three, or **Smart Sidebar** (`com.coloros.smartsidebar`) for the sidebar. Restart the affected system app after enabling the effect for the first time. The Smart Sidebar settings have a restart button. Soft Light is the only card material for Control Center and Notification Center. In other glass sections, choose it under Glass type to adjust the refraction width.

Open **About → Updates** to check releases, receive update notifications, and install a signed build from OFlow. Android may ask for installation permission or confirmation.

Starting with build 426, checks use a public release manifest and a fallback mirror, with the GitHub API as a backup. Release publication refreshes the manifest automatically. If an older build cannot discover updates because of the API quota, install the new APK manually once. Background checks run roughly every eight hours subject to Android scheduling; the check button requests fresh data immediately.

On a compatible ColorOS 17 launcher, enter home screen edit mode and tap **Appearance**. Default restores the stock icon and widget appearance. Select **Use manual settings** in Icons or Widgets to reapply your saved OFlow settings.

### Config catalog

Open **Features → Config catalog**. Search by title, description, or the author’s nickname. Open a result to preview it with your wallpaper. Preview surfaces are grouped by glass material. To publish, sign in with GitHub under **About → OFlow account**, choose a public nickname, and tap “+” at the bottom of the catalog. You can remove your configs under “My publications.” Like and favorite configs with your OFlow account. Both counts are public.

To enable the catalog in a build, connect the [catalog backend](supabase/README.md).

### Build and release

The settings interface uses the official COUI 2.0.0 Android libraries from Maven Central. [COUI source](https://github.com/suqi8/coui/tree/v2.0.0)

Use JDK 21 and Android SDK API 37. Run `./gradlew :app:assembleRelease :app:lintRelease :app:testDebugUnitTest` or use `gradlew.bat` on Windows. [GitHub Actions](https://github.com/Kostubet/OFlow/actions) runs these checks and uploads a test APK. A tag of the form `v<versionName>-build<versionCode>` publishes a signed prerelease and SHA-256 checksum after the checks pass.

[Contribute](CONTRIBUTING.md#english) · [Report a bug](https://github.com/Kostubet/OFlow/issues/new/choose) · [Telegram forum](https://t.me/KostubetTopics) · [GPL v3](COPYING) · [Credits](THIRD_PARTY_NOTICES.md)
