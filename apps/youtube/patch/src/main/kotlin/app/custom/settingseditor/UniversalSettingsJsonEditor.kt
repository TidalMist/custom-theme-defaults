package app.custom.settingseditor

internal data class SettingValueChange(val key: String, val path: String, val oldValue: String, val newValue: String)
internal data class SettingsEdit(val json: String, val changes: List<SettingValueChange>)

internal object UniversalSettingsJsonEditor {
    fun hasChanges(changesJson: String): Boolean {
        val config = JsonParser(changesJson).parse()
        require(config.kind == JsonKind.ARRAY) { "The changes option must be a JSON array." }
        val operations = config.items.orEmpty()
        require(operations.size <= 200) { "At most 200 changes are allowed per patch." }
        return operations.isNotEmpty()
    }

    fun applyChanges(source: String, changesJson: String): SettingsEdit {
        val root = JsonParser(source).parse()
        require(root.kind == JsonKind.OBJECT) { "settings.json root must be a JSON object." }
        val config = JsonParser(changesJson).parse()
        require(config.kind == JsonKind.ARRAY) { "The changes option must be a JSON array." }
        val operations = config.items.orEmpty()
        if (operations.isEmpty()) return SettingsEdit(source, emptyList())
        require(operations.size <= 200) { "At most 200 changes are allowed per patch." }
        val objects = mutableListOf<JsonNode>()
        collectObjects(root, objects)
        val replacements = mutableListOf<Replacement>()
        val changes = mutableListOf<SettingValueChange>()
        val seen = mutableSetOf<Pair<String, String>>()
        operations.forEachIndexed { index, operation ->
            require(operation.kind == JsonKind.OBJECT) { "Change #${index + 1} must be an object." }
            val key = operation.requiredString("key", index)
            val path = operation.requiredString("path", index)
            require(key.isNotBlank()) { "Change #${index + 1}: key cannot be blank." }
            require(path.startsWith("/") && path.length > 1) { "Change #${index + 1}: path must be a non-root JSON Pointer, e.g. /default." }
            require(seen.add(key to path)) { "Duplicate change for '$key' at '$path'." }
            val matches = objects.filter { it.stringProperty("key") == key }
            require(matches.size == 1) { "Expected exactly one setting with key '$key', found ${matches.size}." }
            val target = resolvePointer(matches.single(), path, key)
            val newValue = operation.singleProperty("value")
            val newRaw = changesJson.substring(newValue.start, newValue.end)
            operation.optionalProperty("expected")?.let { expected ->
                require(canonical(source, target) == canonical(changesJson, expected)) {
                    "Expected value mismatch for '$key' at '$path'; no changes were written."
                }
            }
            val oldRaw = source.substring(target.start, target.end)
            if (canonical(source, target) != canonical(changesJson, newValue)) {
                replacements += Replacement(target.start, target.end, newRaw)
                changes += SettingValueChange(key, path, oldRaw, newRaw)
            }
        }
        if (replacements.isEmpty()) return SettingsEdit(source, emptyList())
        val ascending = replacements.sortedBy { it.start }
        for (i in 1 until ascending.size) {
            require(ascending[i - 1].end <= ascending[i].start) { "Configured changes overlap; refusing to edit settings.json." }
        }
        val edited = StringBuilder(source)
        replacements.sortedByDescending { it.start }.forEach { edited.replace(it.start, it.end, it.text) }
        val editedText = edited.toString()
        val verifiedRoot = JsonParser(editedText).parse()
        val verifiedObjects = mutableListOf<JsonNode>()
        collectObjects(verifiedRoot, verifiedObjects)
        changes.forEach { change ->
            val setting = verifiedObjects.single { it.stringProperty("key") == change.key }
            val actual = resolvePointer(setting, change.path, change.key)
            val expected = JsonParser(change.newValue).parse()
            require(canonical(editedText, actual) == canonical(change.newValue, expected)) {
                "Post-edit verification failed for '${change.key}' at '${change.path}'."
            }
        }
        return SettingsEdit(editedText, changes)
    }

    private fun resolvePointer(setting: JsonNode, pointer: String, key: String): JsonNode {
        val segments = pointer.substring(1).split('/').map { part ->
            require(!Regex("~(?![01])").containsMatchIn(part)) { "Invalid JSON Pointer escape in '$pointer'." }
            part.replace("~1", "/").replace("~0", "~")
        }
        var node = setting
        for (segment in segments) {
            node = when (node.kind) {
                JsonKind.OBJECT -> {
                    val found = node.fields.orEmpty().filter { it.first == segment }
                    require(found.size == 1) { "Path '$pointer' for '$key' has missing or duplicate property '$segment'." }
                    found.single().second
                }
                JsonKind.ARRAY -> {
                    require(segment == "0" || (segment.isNotEmpty() && segment[0] in '1'..'9' && segment.all { it.isDigit() })) { "Invalid array index '$segment' in '$pointer'." }
                    val i = segment.toIntOrNull()
                    require(i != null && i in node.items.orEmpty().indices) { "Array index '$segment' is out of range in '$pointer'." }
                    node.items!![i]
                }
                else -> error("Path '$pointer' for '$key' traverses through a scalar.")
            }
        }
        return node
    }
    private fun canonical(source: String, node: JsonNode): String = when (node.kind) {
        JsonKind.OBJECT -> node.fields.orEmpty().sortedBy { it.first }.joinToString(separator = ",", prefix = "{", postfix = "}") { encodeString(it.first) + ":" + canonical(source, it.second) }
        JsonKind.ARRAY -> node.items.orEmpty().joinToString(separator = ",", prefix = "[", postfix = "]") { canonical(source, it) }
        JsonKind.STRING -> encodeString(node.stringValue.orEmpty())
        else -> source.substring(node.start, node.end)
    }
    private fun encodeString(value: String): String = buildString {
        append('"')
        value.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u${c.code.toString(16).padStart(4, '0')}") else append(c)
            }
        }
        append('"')
    }
    private fun collectObjects(node: JsonNode, out: MutableList<JsonNode>) {
        when (node.kind) {
            JsonKind.OBJECT -> { out += node; node.fields.orEmpty().forEach { collectObjects(it.second, out) } }
            JsonKind.ARRAY -> node.items.orEmpty().forEach { collectObjects(it, out) }
            else -> Unit
        }
    }
    private fun JsonNode.requiredString(name: String, index: Int): String {
        val value = singleProperty(name)
        require(value.kind == JsonKind.STRING) { "Change #${index + 1}: '$name' must be a string." }
        return value.stringValue.orEmpty()
    }
    private fun JsonNode.optionalProperty(name: String): JsonNode? {
        val found = fields.orEmpty().filter { it.first == name }
        require(found.size <= 1) { "Duplicate '$name' in change object." }
        return found.singleOrNull()?.second
    }
    private fun JsonNode.singleProperty(name: String): JsonNode {
        require(kind == JsonKind.OBJECT)
        val found = fields.orEmpty().filter { it.first == name }
        require(found.size == 1) { "Expected exactly one '$name' property, found ${found.size}." }
        return found.single().second
    }
    private fun JsonNode.stringProperty(name: String): String? {
        val found = fields.orEmpty().filter { it.first == name }
        return found.singleOrNull()?.second?.takeIf { it.kind == JsonKind.STRING }?.stringValue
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
