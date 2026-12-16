# Custom Theme Defaults for Anddea / Reseam

Отдельный Reseam-патч, который после применения Anddea **Settings for YouTube** меняет только два значения в `assets/reseam/rvx-patches/settings.json`:

| Setting key | Было в загруженном `settings.json` | Станет |
|---|---:|---:|
| `morphe_dark_theme` | `stock` | `custom` |
| `morphe_light_theme` | `white` | `custom` |

Никакие другие параметры настроек не меняются. Патч не изменяет исходный `rvx-patches.reseam`: он подключает его как зависимость на этапе сборки и требует оба bundle при запуске CLI.

В архив включён Anddea bundle из твоей загрузки: `rvx-patches` версии `5.0.0-dev.2`, engine `1.4.1`. Это фиксированная копия, а не автоматическое обновление из сети.

## Что находится в проекте

- `apps/youtube/patch/` — Kotlin-патч и безопасный редактор JSON/ZIP.
- `bundles/rvx-patches.reseam` — исходный Anddea bundle, загруженный вместе с запросом.
- `bundles/rvx-patches.pubkey` — публичный ключ Anddea для проверки подписи bundle.
- `scripts/build.ps1` — загрузка нужных инструментов, создание локального ключа подписи и сборка `.reseam`.
- `scripts/patch.ps1` — запуск двух bundle на APK.

## Требования для сборки на Windows

- JDK 17 или новее.
- Android SDK, в котором установлен хотя бы один Android SDK Platform (`platforms\android-*\android.jar`); переменная `ANDROID_HOME` или `ANDROID_SDK_ROOT` должна указывать на каталог SDK. Скрипт также проверяет стандартный путь `%LOCALAPPDATA%\Android\Sdk`.
- Доступ к интернету для первой загрузки Gradle 9.8.0, Reseam CLI 1.4.1 и Gradle-зависимостей.

Скрипт загружает Gradle 9.8.0 и сверяет SHA-256 с опубликованной контрольной суммой. Reseam CLI скачивается в версии 1.4.1 — она совпадает с версией Gradle-плагина и движком загруженного Anddea bundle.

## Сборка

Открой PowerShell в каталоге проекта и выполни:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\scripts\build.ps1
```

Результат:

```text
build\reseam\custom-theme-defaults.reseam
```

При первой сборке создаются:

```text
.local\bundle-signing.key
.local\custom-public-key.txt
```

**Не удаляй и не публикуй `.local\bundle-signing.key`.** Сохрани резервную копию. Этот ключ нужен, чтобы в будущем собирать обновления того же источника с прежней подписью. Если потерять ключ, придётся доверять новому ключу как новому источнику.

## Применение к APK

После успешной сборки:

```powershell
.\scripts\patch.ps1 .\youtube.apk
```

По умолчанию результат будет рядом с исходным APK и получит суффикс `-custom-theme.apk`.

Вызов CLI использует оба bundle и оба доверенных ключа:

```text
--bundle rvx-patches.reseam
--bundle custom-theme-defaults.reseam
--trust <Anddea public key>
--trust <custom public key>
--enable app.custom.themedefaults.setCustomThemeDefaults
```

`Settings for YouTube` подключён как обязательная зависимость патча. Поэтому его настройки создаются до изменения JSON. Внутренний ZIP-редактор работает на стадии `afterWrite`, читает и проверяет только нужный JSON, добавляет обновлённую запись в конец области ZIP-данных и перестраивает центральный каталог. Остальные ZIP-записи не перепаковываются и их смещения не сдвигаются. ZIP64 и повреждённые/неожиданные структуры приводят к ошибке вместо рискованной записи.

Так как `afterWrite` изменяет уже собранный выходной APK, этот патч рассчитан на обычный режим `reseam patch`. В mount-сборках и browser patcher патчи с `afterWrite` пропускаются.

## Важное о подписи APK и установке

Reseam CLI подписывает выходной APK. Если требуется установить его **поверх уже установленного приложения без потери данных**, сертификат подписи должен совпасть с сертификатом установленного APK. При наличии прежнего PKCS#8 key и DER certificate передай их скрипту:

```powershell
.\scripts\patch.ps1 .\youtube.apk `
  -SigningKeyPath .\my-signing-key.pk8 `
  -CertificatePath .\my-certificate.der
```

Либо используй PKCS#12 keystore; скрипт запросит его пароль скрытым вводом:

```powershell
.\scripts\patch.ps1 .\youtube.apk `
  -KeystorePath .\my-signing-key.p12
```

Не устанавливай APK поверх текущего приложения, пока не убедишься, что используешь тот же сертификат. Если прежний ключ подписи недоступен, Android не разрешит обновление поверх установленной копии. Сам патч не удаляет и не сбрасывает данные приложения.

## Ограничения совместимости

Патч привязан к пакету `com.google.android.youtube` и версиям, для которых загруженный `rvx-patches.reseam` объявляет совместимость `Settings for YouTube`:

`21.45.90`, `21.39.525`, `21.13.164`, `20.21.37`, `20.05.46`, `19.28.42`.

Если Anddea обновит bundle, нужно будет заменить `bundles\rvx-patches.reseam` и сверить список совместимых версий в `SetCustomThemeDefaults.kt`. Если Anddea обновит схему JSON или уберёт выбор `custom`, патч завершится с понятной ошибкой. Он не будет вслепую заменять текст по всему файлу.

## Тестирование исходников

На этапе подготовки проверено:

- Kotlin-компиляция редактора JSON и ZIP без сторонних библиотек.
- Компиляция файла патча с заглушками API, чтобы проверить синтаксис объявления и типы вызовов.
- Обработка загруженного `settings.json`: ровно два нужных значения обнаружены и изменены.
- ZIP-тест на синтетическом APK: архив открывается, CRC проходит, порядок элементов и смещения всех остальных ZIP-записей сохраняются, значения становятся `custom`.

Полная сборка Gradle-проектом и реальный прогон Reseam CLI над APK должны быть выполнены на машине с JDK, Android SDK и Reseam CLI. Готовый `.reseam` в этом исходном архиве ещё не собран.
