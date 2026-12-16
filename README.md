# Universal Settings Editor

Универсальный Reseam-патч для изменения существующих значений в `assets/reseam/rvx-patches/settings.json` после применения Anddea/Morphe Settings for YouTube.

## Конфигурация

Все изменения задаются одной опцией `changes` — JSON-массивом операций:

```toml
"--option", 'app.custom.settingseditor.editSettings.changes=[{"key":"morphe_dark_theme","path":"/default","value":"custom"},{"key":"morphe_dark_theme_custom_color","path":"/default","value":4278190080}]'
```

- `key` — точное значение поля `key` объекта настройки. Поиск рекурсивный по всему JSON, включая `stored`, `sections` и вложенные массивы.
- `path` — JSON Pointer относительно найденного объекта настройки: `/default`, `/title/name`, `/choices/0/value`.
- `value` — новое JSON-значение с сохранением типа: строка в кавычках, число без кавычек, boolean как `true`/`false`, массив или объект как JSON.
- `expected` — необязательное старое значение; если оно не совпадает, весь набор отменяется.

Пример:
```json
[
  {"key":"morphe_dark_theme","path":"/default","expected":"stock","value":"custom"},
  {"key":"morphe_dark_theme_custom_color","path":"/default","expected":4278190080,"value":4294901760}
]
```

## Защита

Ровно одно совпадение key; только существующие узлы; до 200 операций; дубликаты и пересекающиеся изменения запрещены. Неизвестный путь, неверный JSON, несовпадение expected или ошибка проверки отменяют весь набор. Все операции проверяются до записи. APK заменяется только после успешного редактирования и повторного чтения ZIP-записи. Добавление и удаление полей не поддерживаются.

Сначала Anddea/Morphe Settings for YouTube создаёт `settings.json`, затем включается `app.custom.settingseditor.editSettings`. Для новой настройки достаточно добавить операцию в `changes`; пересобирать bundle не нужно.
