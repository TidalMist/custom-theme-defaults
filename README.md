# Custom Theme Defaults for Anddea / Reseam

Отдельный Reseam-патч, который после применения Anddea **Settings for YouTube** меняет только два значения в `assets/reseam/rvx-patches/settings.json`:

| Setting key | Было в загруженном `settings.json` | Станет |
|---|---:|---:|
| `morphe_dark_theme` | `stock` | `custom` |
| `morphe_light_theme` | `white` | `custom` |

Никакие другие параметры настроек не меняются. Патч не изменяет исходный `rvx-patches.reseam`: он подключает его как зависимость на этапе сборки и требует оба bundle при запуске CLI.

В архив включён Anddea bundle из исходного проекта: `rvx-patches` версии `5.0.0-dev.2`, engine `1.4.1`. Это фиксированная копия, а не автоматическое обновление из сети.

## Что находится в проекте

- `apps/youtube/patch/` — Kotlin-патч и безопасный редактор JSON/ZIP.
- `bundles/rvx-patches.reseam` — Anddea bundle.
- `bundles/rvx-patches.pubkey` — публичный ключ Anddea для проверки подписи bundle.
- `scripts/build.ps1` — сборка `.reseam` на Windows.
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

## Постоянная подпись bundle в GitHub Actions

GitHub Actions использует **ту же пару Ed25519-ключей**, что и локальная сборка. Поэтому повторные сборки сохраняют один и тот же signer, и опубликованный публичный ключ остаётся постоянным.

Один раз создай ключ локально, запустив `.\scripts\build.ps1`. Скрипт создаст:

- `.local\bundle-signing.key` — приватный ключ (не публиковать и не отправлять в репозиторий).
- `.local\custom-public-key.txt` — публичный ключ в hex.

В GitHub открой **Settings → Secrets and variables → Actions** и добавь:

- В разделе **Secrets** → **New repository secret**:
  - Name: `RESEAM_SIGNING_PRIVATE_KEY`
  - Value: Base64 от байтов файла `.local\bundle-signing.key`.
- В разделе **Variables** → **New repository variable**:
  - Name: `RESEAM_SIGNING_PUBLIC_KEY`
  - Value: полное содержимое `.local\custom-public-key.txt` (64 hex-символа).

Base64 для приватного ключа можно получить в PowerShell:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes(".local\bundle-signing.key"))
```

Скопируй всю выведенную строку в секрет `RESEAM_SIGNING_PRIVATE_KEY`, а hex-строку — в переменную `RESEAM_SIGNING_PUBLIC_KEY`. Публичный ключ не является секретом; он хранится в Variables, чтобы workflow мог проверить подпись bundle.

**Не добавляй приватный ключ в репозиторий, Releases или Actions artifacts.** Не используй для этого ключ подписи APK — это отдельный ключ.

Workflow больше не генерирует временную пару. Если приватный секрет или публичная переменная отсутствует, Base64 некорректен или публичный ключ не соответствует приватному, job завершится ошибкой вместо выпуска bundle с другой подписью. Публичный ключ в artifact нужен для настройки доверия к bundle в Reseam.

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

`Settings for YouTube` подключён как обязательная зависимость патча. Поэтому его настройки создаются до изменения JSON. Внутренний ZIP-редактор работает на стадии `afterWrite`, читает и проверяет только нужный JSON, добавляет обновлённую запись в конец области ZIP-данных и перестраивает центральный каталог. Остальные ZIP-записи не перепаковываются и их смещения не сдвигаются.

**Если ломается именно наш этап обработки JSON/ZIP**, например Anddea переименовал файл, изменил структуру JSON или убрал вариант `custom`, патч записывает предупреждение и пропускает только собственное изменение. APK остаётся в том состоянии, в котором его оставили успешно применённые патчи Anddea. Он не пытается подменять неизвестную структуру и не меняет APK частично.

При этом зависимость `Settings for YouTube` остаётся обязательной. Если сам патч Anddea завершится ошибкой, ошибка не перехватывается нашим кодом и должна по-прежнему считаться ошибкой сборки. Так мы не скрываем поломки Anddea.

ZIP64 и повреждённые/неожиданные структуры не переписываются: собственный патч пропускается с предупреждением. Так как `afterWrite` изменяет уже собранный выходной APK, патч рассчитан на обычный режим `reseam patch`. В mount-сборках и browser patcher патчи с `afterWrite` пропускаются.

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

Если Anddea обновит bundle, нужно будет заменить `bundles\rvx-patches.reseam` и сверить список совместимых версий в `SetCustomThemeDefaults.kt`. Если поменяется структура, наш патч пропустит свою часть, но это не означает, что APK автоматически получит новые значения по умолчанию.

## Тестирование исходников

В исходном проекте ранее выполнялись проверки Kotlin-компиляции редактора JSON/ZIP, обработки `settings.json` и ZIP-архива на синтетическом APK. Текущая версия с обработкой исключения должна дополнительно пройти Gradle-сборку и реальный прогон Reseam CLI перед публикацией нового bundle.
