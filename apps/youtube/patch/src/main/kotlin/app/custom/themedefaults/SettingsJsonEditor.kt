package app.custom.themedefaults

/** A precise edit to one setting's default value; all other source text is preserved. */
internal data class SettingDefaultChange(
    val key: String,
    val oldValue: String,
    val newValue: String,
)

internal data class SettingsJsonEdit(
    val json: String,
    val changes: List<SettingDefaultChange>,
)

/**
 * Minimal structural JSON parser used to locate the theme and optional custom-color setting objects.
 * It records token offsets so we can replace only the relevant default tokens,
 * without reserializing (and reformatting) the 1 MB settings file.
 */
internal object SettingsJsonEditor {
    fun setThemeDefaults(
        source: String,
        darkThemeDefault: String,
        lightThemeDefault: String,
        darkThemeKey: String,
        lightThemeKey: String,
        darkThemeColorHex: String = "",
        lightThemeColorHex: String = "",
        darkThemeColorKey: String = "morphe_dark_theme_custom_color",
        lightThemeColorKey: String = "morphe_light_theme_custom_color",
    ): SettingsJsonEdit {
        val allKeys = listOf(darkThemeKey, lightThemeKey, darkThemeColorKey, lightThemeColorKey)
        require(allKeys.all { it.isNotBlank() }) { "Setting keys must not be blank." }
        require(allKeys.distinct().size == allKeys.size) {
            "Dark/light theme and custom-color setting keys must all be different."
        }
        val requestedDefaults = linkedMapOf(
            darkThemeKey to darkThemeDefault,
            lightThemeKey to lightThemeDefault,
        )
        val root = JsonParser(source).parse()
        require(root.kind == JsonKind.OBJECT) {
            "Anddea settings.json root is not a JSON object."
        }

        val objects = mutableListOf<JsonNode>()
        collectObjects(root, objects)

        val replacements = mutableListOf<Replacement>()
        val changes = mutableListOf<SettingDefaultChange>()

        for ((settingKey, requestedValue) in requestedDefaults) {
            val matches = objects.filter { obj -> obj.stringProperty("key") == settingKey }
            require(matches.size == 1) {
                "Expected exactly one '$settingKey' setting object, found ${matches.size}. " +
                    "The Anddea settings schema may have changed."
            }

            val setting = matches.single()
            val choices = setting.singleProperty("choices")
            require(choices.kind == JsonKind.ARRAY) {
                "'$settingKey' has no valid choices array."
            }
            val requestedChoiceExists = choices.items.orEmpty().any { choice ->
                choice.kind == JsonKind.OBJECT && choice.stringProperty("value") == requestedValue
            }
            require(requestedChoiceExists) {
                "'$settingKey' does not contain the requested choice '$requestedValue'; " +
                    "refusing to set an unsupported theme default."
            }

            val defaultValue = setting.singleProperty("default")
            require(defaultValue.kind == JsonKind.STRING) {
                "'$settingKey'.default is not a string."
            }
            val oldValue = requireNotNull(defaultValue.stringValue)
            if (oldValue != requestedValue) {
                replacements += Replacement(
                    defaultValue.start,
                    defaultValue.end,
                    encodeJsonString(requestedValue),
                )
                changes += SettingDefaultChange(settingKey, oldValue, requestedValue)
            }
        }


        val optionalColors = listOf(
            Triple(darkThemeColorKey, darkThemeColorHex, "dark"),
            Triple(lightThemeColorKey, lightThemeColorHex, "light"),
        )
        for ((settingKey, hexValue, themeName) in optionalColors) {
            if (hexValue.isBlank()) continue

            val decimalValue = parseArgbHex(hexValue)
            val matches = objects.filter { obj -> obj.stringProperty("key") == settingKey }
            require(matches.size == 1) {
                "Expected exactly one '$settingKey' color setting object, found ${matches.size}."
            }

            val setting = matches.single()
            require(setting.stringProperty("type") == "color") {
                "'$settingKey' is not a color setting."
            }
            val defaultValue = setting.singleProperty("default")
            require(defaultValue.kind == JsonKind.NUMBER) {
                "'$settingKey'.default is not a JSON number."
            }
            val oldValue = source.substring(defaultValue.start, defaultValue.end)
            if (oldValue != decimalValue) {
                replacements += Replacement(defaultValue.start, defaultValue.end, decimalValue)
                changes += SettingDefaultChange(settingKey, oldValue, decimalValue)
            }
        }

        if (replacements.isEmpty()) {
            return SettingsJsonEdit(source, emptyList())
        }

        // Descending order keeps earlier token offsets valid while editing.
        val edited = StringBuilder(source)
        replacements.sortedByDescending { it.start }.forEach { replacement ->
            edited.replace(replacement.start, replacement.end, replacement.text)
        }

        // Parse the result again before allowing it to be written into an APK.
        val verified = JsonParser(edited.toString()).parse()
        require(verified.kind == JsonKind.OBJECT)
        val verifiedObjects = objectsIn(verified)
        for ((key, expected) in requestedDefaults) {
            val setting = verifiedObjects.single { it.stringProperty("key") == key }
            require(setting.singleProperty("default").stringValue == expected) {
                "Post-edit verification failed for '$key'."
            }
        }
        for ((key, hexValue, _) in optionalColors) {
            if (hexValue.isBlank()) continue
            val expected = parseArgbHex(hexValue)
            val setting = verifiedObjects.single { it.stringProperty("key") == key }
            val defaultValue = setting.singleProperty("default")
            require(defaultValue.kind == JsonKind.NUMBER &&
                edited.toString().substring(defaultValue.start, defaultValue.end) == expected
            ) {
                "Post-edit verification failed for color setting '$key'."
            }
        }

        return SettingsJsonEdit(edited.toString(), changes)
    }

    private fun parseArgbHex(input: String): String {
        val normalized = input.trim().removePrefix("#")
        require(normalized.matches(Regex("[0-9a-fA-F]{8}"))) {
            "Invalid ARGB color '$input'. Use exactly 8 hexadecimal digits, for example ff000000."
        }
        return normalized.toLong(16).toString()
    }

    private fun encodeJsonString(value: String): String = buildString {
        append('"')
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.code < 0x20) {
                    append("\\u")
                    append(character.code.toString(16).padStart(4, '0'))
                } else {
                    append(character)
                }
            }
        }
        append('"')
    }

    private fun collectObjects(node: JsonNode, destination: MutableList<JsonNode>) {
        when (node.kind) {
            JsonKind.OBJECT -> {
                destination += node
                node.fields.orEmpty().forEach { collectObjects(it.second, destination) }
            }
            JsonKind.ARRAY -> node.items.orEmpty().forEach { collectObjects(it, destination) }
            else -> Unit
        }
    }

    private fun objectsIn(root: JsonNode): List<JsonNode> = buildList {
        collectObjects(root, this)
    }

    private fun JsonNode.stringProperty(name: String): String? {
        if (kind != JsonKind.OBJECT) return null
        val values = fields.orEmpty().filter { it.first == name }
        if (values.size != 1 || values.single().second.kind != JsonKind.STRING) return null
        return values.single().second.stringValue
    }

    private fun JsonNode.singleProperty(name: String): JsonNode {
        require(kind == JsonKind.OBJECT) { "Expected a JSON object for property '$name'." }
        val values = fields.orEmpty().filter { it.first == name }
        require(values.size == 1) {
            "Expected exactly one '$name' property, found ${values.size}."
        }
        return values.single().second
    }

    private data class Replacement(val start: Int, val end: Int, val text: String)
}

private enum class JsonKind { OBJECT, ARRAY, STRING, NUMBER, BOOLEAN, NULL }

private data class JsonNode(
    val kind: JsonKind,
    val start: Int,
    val end: Int,
    val stringValue: String? = null,
    val fields: List<Pair<String, JsonNode>>? = null,
    val items: List<JsonNode>? = null,
)

private class JsonParser(private val source: String) {
    private var index = 0

    fun parse(): JsonNode {
        skipWhitespace()
        val value = parseValue()
        skipWhitespace()
        require(index == source.length) { "Unexpected trailing data in settings.json at offset $index." }
        return value
    }

    private fun parseValue(): JsonNode {
        skipWhitespace()
        require(index < source.length) { "Unexpected end of settings.json." }
        return when (source[index]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseStringNode()
            't' -> parseLiteral("true", JsonKind.BOOLEAN)
            'f' -> parseLiteral("false", JsonKind.BOOLEAN)
            'n' -> parseLiteral("null", JsonKind.NULL)
            '-', in '0'..'9' -> parseNumber()
            else -> error("Invalid JSON value at offset $index.")
        }
    }

    private fun parseObject(): JsonNode {
        val start = index++
        skipWhitespace()
        val fields = mutableListOf<Pair<String, JsonNode>>()
        if (consume('}')) return JsonNode(JsonKind.OBJECT, start, index, fields = fields)

        while (true) {
            skipWhitespace()
            require(index < source.length && source[index] == '"') {
                "Expected an object key at offset $index."
            }
            val key = parseStringNode().stringValue!!
            skipWhitespace()
            expect(':')
            val value = parseValue()
            fields += key to value
            skipWhitespace()
            if (consume('}')) break
            expect(',')
        }
        return JsonNode(JsonKind.OBJECT, start, index, fields = fields)
    }

    private fun parseArray(): JsonNode {
        val start = index++
        skipWhitespace()
        val items = mutableListOf<JsonNode>()
        if (consume(']')) return JsonNode(JsonKind.ARRAY, start, index, items = items)

        while (true) {
            items += parseValue()
            skipWhitespace()
            if (consume(']')) break
            expect(',')
        }
        return JsonNode(JsonKind.ARRAY, start, index, items = items)
    }

    private fun parseStringNode(): JsonNode {
        val start = index
        expect('"')
        val value = StringBuilder()
        while (index < source.length) {
            val character = source[index++]
            when {
                character == '"' -> return JsonNode(
                    JsonKind.STRING,
                    start,
                    index,
                    stringValue = value.toString(),
                )
                character == '\\' -> {
                    require(index < source.length) { "Incomplete escape in JSON string at offset $index." }
                    when (val escaped = source[index++]) {
                        '"' -> value.append('"')
                        '\\' -> value.append('\\')
                        '/' -> value.append('/')
                        'b' -> value.append('\b')
                        'f' -> value.append('\u000C')
                        'n' -> value.append('\n')
                        'r' -> value.append('\r')
                        't' -> value.append('\t')
                        'u' -> {
                            require(index + 4 <= source.length) { "Incomplete Unicode escape at offset $index." }
                            val code = source.substring(index, index + 4).toIntOrNull(16)
                                ?: error("Invalid Unicode escape at offset $index.")
                            value.append(code.toChar())
                            index += 4
                        }
                        else -> error("Invalid JSON escape '\\$escaped' at offset ${index - 1}.")
                    }
                }
                character.code < 0x20 -> error("Unescaped control character in JSON string at offset ${index - 1}.")
                else -> value.append(character)
            }
        }
        error("Unterminated JSON string at offset $start.")
    }

    private fun parseNumber(): JsonNode {
        val start = index
        consume('-')
        if (!consume('0')) {
            require(index < source.length && source[index] in '1'..'9') { "Invalid JSON number at offset $index." }
            while (index < source.length && source[index].isDigit()) index++
        }
        if (consume('.')) {
            require(index < source.length && source[index].isDigit())
            while (index < source.length && source[index].isDigit()) index++
        }
        if (index < source.length && source[index] in "eE") {
            index++
            if (index < source.length && source[index] in "+-") index++
            require(index < source.length && source[index].isDigit())
            while (index < source.length && source[index].isDigit()) index++
        }
        return JsonNode(JsonKind.NUMBER, start, index)
    }

    private fun parseLiteral(literal: String, kind: JsonKind): JsonNode {
        val start = index
        require(source.regionMatches(index, literal, 0, literal.length)) {
            "Invalid JSON token at offset $index."
        }
        index += literal.length
        return JsonNode(kind, start, index)
    }

    private fun skipWhitespace() {
        while (index < source.length && source[index] in charArrayOf(' ', '\t', '\r', '\n')) index++
    }

    private fun consume(character: Char): Boolean {
        if (index < source.length && source[index] == character) {
            index++
            return true
        }
        return false
    }

    private fun expect(character: Char) {
        require(consume(character)) { "Expected '$character' at offset $index." }
    }
}
