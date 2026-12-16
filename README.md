# Custom Theme Defaults for Anddea / Reseam

Отдельный Reseam-патч, который после применения Anddea **Settings for YouTube** меняет значения по умолчанию в `assets/reseam/rvx-patches/settings.json`: две темы и, если заданы цветовые опции, два custom-цвета. Имена JSON-ключей и значения по умолчанию задаются независимо. Для custom-цветов есть дополнительные опции: они пустые по умолчанию и не меняют исходные значения, пока явно не заданы. Цвет вводится как 8 hex-цифр в формате ARGB (например, `ff000000`); патч преобразует его в unsigned decimal JSON number. Ключи цветовых настроек также можно переопределить.

| Setting key | Было в загруженном `settings.json` | Станет |
|---|---:|---:|
| `morphe_dark_theme` | `stock` | `custom` |
| `morphe_light_theme` | `white` | `custom` |
| `morphe_dark_theme_custom_color` | `4278190080` (`FF000000`) | только при заданной опции |
| `morphe_light_theme_custom_color` | `4294967295` (`FFFFFFFF`) | только при заданной опции |

Опции `dark_theme` и `light_theme` принимают строковые значения без списка `validValues`. `dark_theme_key` и `light_theme_key` задают имена JSON-ключей для поиска (по умолчанию `morphe_dark_theme` и `morphe_light_theme`). Запрошенное значение должно присутствовать среди `choices` найденной настройки Anddea. Ключи должны быть непустыми, разными и каждый должен находить ровно один объект; иначе патч безопасно пропускает изменение целиком с предупреждением. Anddea bundle не входит в этот репозиторий, не используется при сборке и не является зависимостью нашего патча.

## Порядок применения

Порядок задаётся конфигурацией, которая подключает оба bundle (например, jhc-reseam-sync):
1. Anddea Settings for YouTube создаёт settings.json.
2. Наш custom-theme-defaults устанавливает defaults тёмной/светлой темы; custom-цвета меняет только при непустых цветовых опциях.

Наш патч намеренно не объявляет compile-time зависимость от Anddea. Поэтому в конфигурации sync Anddea bundle должен стоять перед нашим bundle. Если файл настроек отсутствует или его структура изменилась, наш патч выдаст предупреждение и пропустит только собственное изменение.

## Что находится в проекте

- `apps/youtube/patch/` — Kotlin-патч и безопасный редактор JSON/ZIP.
- `scripts/build.ps1` — сборка `.reseam` на Windows.
- `scripts/patch.ps1` — применение только нашего bundle к APK, который уже обработан Anddea Settings for YouTube.

## Требования для сборки на Windows

- JDK 17 или новее.
- Android SDK, в котором установлен хотя бы один Android SDK Platform (`platforms\android-*\android.jar`); переменная `ANDROID_HOME` или `ANDROID_SDK_ROOT` должна указывать на каталог SDK. Скрипт также проверяет стандартный путь `%LOCALAPPDATA%\Android\Sdk`.
- Доступ к интернету для первой загрузки Gradle 9.9.4, Reseam CLI 1.6.0 и Gradle-зависимостей.

Скрипт загружает Gradle 9.9.4 и сверяет SHA-256 с опубликованной контрольной суммой. Reseam CLI скачивается в версии 1.6.0.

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

После успешной сборки скрипт применяет только наш bundle. Входной APK должен уже содержать настройки, созданные Anddea Settings for YouTube:

```powershell
.\scripts\patch.ps1 .\youtube-already-patched-by-anddea.apk
```

По умолчанию обе темы устанавливаются в `custom`, а ключи поиска — `morphe_dark_theme` и `morphe_light_theme`. Все параметры можно переопределить отдельно:

```powershell
.\scripts\patch.ps1 .\youtube-already-patched-by-anddea.apk `
  -DarkThemeDefault material_you_neutral `
  -LightThemeDefault custom `
  -DarkThemeKey morphe_dark_theme `
  -LightThemeKey morphe_light_theme `
  -DarkThemeColor ff000000 `
  -LightThemeColor ffffffff `
  -DarkThemeColorKey morphe_dark_theme_custom_color `
  -LightThemeColorKey morphe_light_theme_custom_color
```

Результат будет рядом с исходным APK и получит суффикс `-custom-theme.apk`.

Вызов CLI использует только наш bundle и наш доверенный ключ:

```text
--bundle custom-theme-defaults.reseam
--trust <custom public key>
--enable app.custom.themedefaults.setCustomThemeDefaults
```

В jhc-reseam-sync это обеспечивается порядком bundle: сначала Anddea, затем наш патч. Внутренний ZIP-редактор работает на стадии `afterWrite`, читает и проверяет только нужный JSON, добавляет обновлённую запись в конец области ZIP-данных и перестраивает центральный каталог. Остальные ZIP-записи не перепаковываются и их смещения не сдвигаются.

**Если ломается именно наш этап обработки JSON/ZIP**, например Anddea переименовал файл, изменил структуру JSON или убрал вариант `custom`, патч записывает предупреждение и пропускает только собственное изменение. APK остаётся в том состоянии, в котором его оставили успешно применённые патчи Anddea. Он не пытается подменять неизвестную структуру и не меняет APK частично.

Наш bundle не запускает Anddea и не скрывает ошибки его патчей: их обработка остаётся ответственностью jhc-reseam-sync.

ZIP64 и повреждённые/неожиданные структуры не переписываются: собственный патч пропускается с предупреждением. Так как `afterWrite` изменяет уже собранный выходной APK, патч рассчитан на обычный режим `reseam patch`. В mount-сборках и browser patcher патчи с `afterWrite` пропускаются.

## Важное о подписи APK и установке

Reseam CLI подписывает выходной APK. Если требуется установить его **поверх уже установленного приложения без потери данных**, сертификат подписи должен совпасть с сертификатом установленного APK. При наличии прежнего PKCS#8 key и DER certificate передай их скрипту:

```powershell
.\scripts\patch.ps1 .\youtube-already-patched-by-anddea.apk `
  -SigningKeyPath .\my-signing-key.pk8 `
  -CertificatePath .\my-certificate.der
```

Либо используй PKCS#12 keystore; скрипт запросит его пароль скрытым вводом:

```powershell
.\scripts\patch.ps1 .\youtube-already-patched-by-anddea.apk `
  -KeystorePath .\my-signing-key.p12
```

Не устанавливай APK поверх текущего приложения, пока не убедишься, что используешь тот же сертификат. Если прежний ключ подписи недоступен, Android не разрешит обновление поверх установленной копии. Сам патч не удаляет и не сбрасывает данные приложения.

## Ограничения совместимости

Патч объявляет совместимость с пакетом `com.google.android.youtube` без ограничения по номеру версии. Это позволяет не обновлять список версий нашего патча при каждом новом релизе Anddea. Если структура settings.json несовместима или выбранного значения нет среди вариантов соответствующей настройки, безопасный JSON/ZIP этап пропустит только наше изменение с предупреждением.

## Тестирование исходников

В исходном проекте ранее выполнялись проверки Kotlin-компиляции редактора JSON/ZIP, обработки `settings.json` и ZIP-архива на синтетическом APK. Текущая версия с обработкой исключения должна дополнительно пройти Gradle-сборку и реальный прогон Reseam CLI перед публикацией нового bundle.
