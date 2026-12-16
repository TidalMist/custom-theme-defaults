package app.custom.settingseditor

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

internal data class ApkZipUpdateResult(
    val changes: List<SettingValueChange>,
)

/**
 * Replaces one ZIP entry without recompressing or moving any existing APK entry.
 *
 * The new local-file record is appended where the old central directory began.
 * A new central directory points at that record and retains every other central
 * directory record byte-for-byte. This keeps all existing local-entry offsets
 * (including native-library alignment) unchanged.
 *
 * ZIP64 and multi-disk archives are deliberately rejected rather than handled
 * partially. Normal Android APKs use the classic ZIP layout.
 */
internal object ApkZipEntryUpdater {
    private const val EOCD_SIGNATURE = 0x06054b50L
    private const val CENTRAL_SIGNATURE = 0x02014b50L
    private const val LOCAL_SIGNATURE = 0x04034b50L
    private const val MAX_U16 = 0xFFFF
    private const val MAX_U32 = 0xFFFFFFFFL
    private const val UTF8_FLAG = 0x0800
    private const val DEFLATE_METHOD = 8
    private const val EOCD_MIN_SIZE = 22
    private const val MAX_EOCD_SEARCH = EOCD_MIN_SIZE + MAX_U16
    private const val MAX_CENTRAL_DIRECTORY_SIZE = 128L * 1024L * 1024L

    fun updateJsonEntry(
        inputApk: File,
        outputApk: File,
        changesJson: String,
    ): ApkZipUpdateResult {
        require(inputApk.isFile) { "Input APK does not exist: ${inputApk.absolutePath}" }
        require(inputApk.canonicalFile != outputApk.canonicalFile) {
            "Output APK must be a separate temporary file."
        }
        outputApk.parentFile?.mkdirs()

        if (!UniversalSettingsJsonEditor.hasChanges(changesJson)) {
            FileInputStream(inputApk).use { source ->
                FileOutputStream(outputApk).use { target -> source.copyTo(target) }
            }
            return ApkZipUpdateResult(emptyList())
        }

        var pendingChanges: List<SettingValueChange> = emptyList()
        var selectedEntryName: String
        try {
            RandomAccessFile(inputApk, "r").use { input ->
                val parsed = readArchive(input)
                val candidates = parsed.entries.filter {
                    it.name.startsWith("assets/") && it.name.substringAfterLast('/') == "settings.json"
                }
                val matching = candidates.mapNotNull { candidate ->
                    try {
                        validateTargetEntry(candidate)
                        val bytes = extractEntry(input, candidate, parsed.end.centralOffset)
                        val json = bytes.toString(StandardCharsets.UTF_8)
                        val edit = UniversalSettingsJsonEditor.applyChanges(json, changesJson)
                        candidate to edit
                    } catch (_: Exception) {
                        null
                    }
                }
                require(matching.size == 1) {
                    "Expected exactly one assets/**/settings.json matching all configured keys and paths; found ${matching.size} among ${candidates.size} candidate(s)."
                }
                val (entry, edit) = matching.single()
                selectedEntryName = entry.name
                if (edit.changes.isEmpty()) {
                    input.seek(0)
                    FileOutputStream(outputApk).use { output -> input.copyExactlyTo(output, input.length()) }
                    return ApkZipUpdateResult(emptyList())
                }

                val editedBytes = edit.json.toByteArray(StandardCharsets.UTF_8)
                require(editedBytes.size.toLong() <= MAX_U32) {
                    "The updated settings.json is too large for a classic APK ZIP."
                }
                val compressedBytes = deflate(editedBytes)
                require(compressedBytes.size.toLong() <= MAX_U32) {
                    "Compressed settings.json is too large for a classic APK ZIP."
                }

                writeUpdatedArchive(input, outputApk, parsed, entry, editedBytes, compressedBytes)
                pendingChanges = edit.changes
            }

            // Validate the completed ZIP and read its actual settings asset back.
            RandomAccessFile(outputApk, "r").use { output ->
                val verifiedArchive = readArchive(output)
                val verifiedEntry = verifiedArchive.entries.singleOrNull { it.name == selectedEntryName }
                    ?: error("Internal error: updated settings asset is missing from the resulting APK.")
                val verifiedJson = extractEntry(
                    output,
                    verifiedEntry,
                    verifiedArchive.end.centralOffset,
                ).toString(StandardCharsets.UTF_8)
                val verification = UniversalSettingsJsonEditor.applyChanges(verifiedJson, changesJson)
                require(verification.changes.isEmpty()) {
                    "Internal verification failed: one or more theme defaults do not match the requested values."
                }
            }

            return ApkZipUpdateResult(changes = pendingChanges)
        } catch (failure: Throwable) {
            outputApk.delete()
            throw failure
        }
    }

    private data class CentralEntry(
        val start: Int,
        val end: Int,
        val name: String,
        val flags: Int,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val crc32: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localOffset: Long,
        val versionMadeBy: Int,
        val versionNeeded: Int,
        val internalAttributes: Int,
        val externalAttributes: Long,
        val nameBytes: ByteArray,
        val commentBytes: ByteArray,
    )

    private data class EndRecord(
        val offset: Long,
        val centralOffset: Long,
        val centralSize: Long,
        val entryCount: Int,
        val comment: ByteArray,
    )

    private data class ParsedArchive(
        val end: EndRecord,
        val centralBytes: ByteArray,
        val entries: List<CentralEntry>,
    )

    private fun readArchive(file: RandomAccessFile): ParsedArchive {
        val end = findEndRecord(file)
        require(end.centralSize <= MAX_CENTRAL_DIRECTORY_SIZE && end.centralSize <= Int.MAX_VALUE) {
            "ZIP central directory is unexpectedly large; refusing to rewrite this APK."
        }
        require(end.centralOffset + end.centralSize == end.offset) {
            "Unexpected ZIP data between the central directory and end record. Refusing to rewrite this APK."
        }
        val central = readAt(file, end.centralOffset, end.centralSize.toInt())
        val entries = parseCentralDirectory(central)
        require(entries.size == end.entryCount) {
            "ZIP central directory entry count does not match the end record."
        }
        return ParsedArchive(end, central, entries)
    }

    private fun parseCentralDirectory(central: ByteArray): List<CentralEntry> {
        val entries = mutableListOf<CentralEntry>()
        var cursor = 0
        while (cursor < central.size) {
            require(cursor + 46 <= central.size && readU32(central, cursor) == CENTRAL_SIGNATURE) {
                "Invalid or truncated ZIP central directory record."
            }

            val versionMadeBy = readU16(central, cursor + 4)
            val versionNeeded = readU16(central, cursor + 6)
            val flags = readU16(central, cursor + 8)
            val method = readU16(central, cursor + 10)
            val dosTime = readU16(central, cursor + 12)
            val dosDate = readU16(central, cursor + 14)
            val crc32 = readU32(central, cursor + 16)
            val compressedSize = readU32(central, cursor + 20)
            val uncompressedSize = readU32(central, cursor + 24)
            val nameLength = readU16(central, cursor + 28)
            val extraLength = readU16(central, cursor + 30)
            val commentLength = readU16(central, cursor + 32)
            val diskNumberStart = readU16(central, cursor + 34)
            val internalAttributes = readU16(central, cursor + 36)
            val externalAttributes = readU32(central, cursor + 38)
            val localOffset = readU32(central, cursor + 42)

            val recordEndLong = cursor.toLong() + 46L + nameLength + extraLength + commentLength
            require(recordEndLong <= central.size) { "Truncated ZIP central directory entry." }
            require(diskNumberStart == 0) { "Multi-disk ZIP entries are not supported." }

            val nameStart = cursor + 46
            val nameBytes = central.copyOfRange(nameStart, nameStart + nameLength)
            val decodedName = String(nameBytes, StandardCharsets.UTF_8)
            val extraStart = nameStart + nameLength
            val commentStart = extraStart + extraLength
            val commentBytes = central.copyOfRange(commentStart, commentStart + commentLength)

            entries += CentralEntry(
                start = cursor,
                end = recordEndLong.toInt(),
                name = decodedName,
                flags = flags,
                method = method,
                dosTime = dosTime,
                dosDate = dosDate,
                crc32 = crc32,
                compressedSize = compressedSize,
                uncompressedSize = uncompressedSize,
                localOffset = localOffset,
                versionMadeBy = versionMadeBy,
                versionNeeded = versionNeeded,
                internalAttributes = internalAttributes,
                externalAttributes = externalAttributes,
                nameBytes = nameBytes,
                commentBytes = commentBytes,
            )
            cursor = recordEndLong.toInt()
        }
        require(cursor == central.size) { "ZIP central directory contains trailing bytes." }
        return entries
    }

    private fun validateTargetEntry(entry: CentralEntry) {
        require(entry.compressedSize != MAX_U32 && entry.uncompressedSize != MAX_U32 && entry.localOffset != MAX_U32) {
            "The settings asset '${entry.name}' uses ZIP64 and cannot be safely updated."
        }
        require(entry.flags and 0x0001 == 0) {
            "The settings asset '${entry.name}' is encrypted; refusing to edit it."
        }
        require(entry.method == 0 || entry.method == DEFLATE_METHOD) {
            "Unsupported compression method ${entry.method} for '${entry.name}'."
        }
    }

    private fun extractEntry(
        file: RandomAccessFile,
        entry: CentralEntry,
        centralDirectoryOffset: Long,
    ): ByteArray {
        require(entry.localOffset <= file.length() - 30) { "Invalid local ZIP header offset for '${entry.name}'." }
        file.seek(entry.localOffset)
        val localHeader = ByteArray(30)
        file.readFully(localHeader)
        require(readU32(localHeader, 0) == LOCAL_SIGNATURE) {
            "Invalid local ZIP header for '${entry.name}'."
        }

        val localFlags = readU16(localHeader, 6)
        val localMethod = readU16(localHeader, 8)
        val nameLength = readU16(localHeader, 26)
        val extraLength = readU16(localHeader, 28)
        require(localFlags and 0x0001 == 0 && localMethod == entry.method) {
            "Local and central ZIP headers disagree for '${entry.name}'."
        }
        val localName = ByteArray(nameLength)
        file.seek(entry.localOffset + 30L)
        file.readFully(localName)
        require(localName.contentEquals(entry.nameBytes)) {
            "Local and central ZIP filenames disagree for '${entry.name}'."
        }
        val dataOffset = entry.localOffset + 30L + nameLength + extraLength
        require(dataOffset + entry.compressedSize <= centralDirectoryOffset) {
            "Compressed data for '${entry.name}' overlaps the ZIP central directory."
        }
        require(entry.compressedSize <= Int.MAX_VALUE && entry.uncompressedSize <= Int.MAX_VALUE) {
            "Target ZIP entry is too large to read safely."
        }
        val compressed = ByteArray(entry.compressedSize.toInt())
        file.seek(dataOffset)
        file.readFully(compressed)

        val data = when (entry.method) {
            0 -> compressed
            DEFLATE_METHOD -> inflateRaw(compressed, entry.uncompressedSize)
            else -> error("Unsupported compression method ${entry.method}.")
        }
        require(data.size.toLong() == entry.uncompressedSize) {
            "Uncompressed size mismatch for '${entry.name}'."
        }
        val crc = CRC32().apply { update(data) }.value
        require(crc == entry.crc32) { "CRC check failed for '${entry.name}'." }
        return data
    }

    private fun writeUpdatedArchive(
        input: RandomAccessFile,
        outputApk: File,
        archive: ParsedArchive,
        oldEntry: CentralEntry,
        uncompressed: ByteArray,
        compressed: ByteArray,
    ) {
        val end = archive.end
        val localRecordOffset = end.centralOffset
        require(localRecordOffset <= MAX_U32) { "APK central directory offset uses ZIP64." }

        val crc = CRC32().apply { update(uncompressed) }.value
        val localHeader = buildLocalHeader(oldEntry, crc, compressed.size.toLong(), uncompressed.size.toLong())
        val central = ByteArrayOutputStream(archive.centralBytes.size + 128)
        for (entry in archive.entries) {
            if (entry.start == oldEntry.start) {
                central.write(
                    buildCentralHeader(
                        old = oldEntry,
                        crc = crc,
                        compressedSize = compressed.size.toLong(),
                        uncompressedSize = uncompressed.size.toLong(),
                        localOffset = localRecordOffset,
                    ),
                )
            } else {
                central.write(archive.centralBytes, entry.start, entry.end - entry.start)
            }
        }
        val centralBytes = central.toByteArray()

        val newEntryCount = archive.entries.size
        require(newEntryCount <= MAX_U16) { "ZIP entry count exceeds the classic ZIP limit." }
        val newCentralOffset = localRecordOffset + localHeader.size + compressed.size
        val newCentralSize = centralBytes.size.toLong()
        require(newCentralOffset <= MAX_U32 && newCentralSize <= MAX_U32) {
            "Updated APK exceeds the classic ZIP offset/size limit."
        }
        val newEnd = buildEndRecord(newEntryCount, newCentralSize, newCentralOffset, end.comment)

        BufferedOutputStream(FileOutputStream(outputApk)).use { output ->
            input.seek(0)
            input.copyExactlyTo(output, end.centralOffset)
            output.write(localHeader)
            output.write(compressed)
            output.write(centralBytes)
            output.write(newEnd)
        }
    }

    private fun buildLocalHeader(
        old: CentralEntry,
        crc: Long,
        compressedSize: Long,
        uncompressedSize: Long,
    ): ByteArray {
        val header = ByteArrayOutputStream(30 + old.nameBytes.size)
        writeU32(header, LOCAL_SIGNATURE)
        writeU16(header, maxOf(old.versionNeeded, 20))
        writeU16(header, UTF8_FLAG)
        writeU16(header, DEFLATE_METHOD)
        writeU16(header, old.dosTime)
        writeU16(header, old.dosDate)
        writeU32(header, crc)
        writeU32(header, compressedSize)
        writeU32(header, uncompressedSize)
        writeU16(header, old.nameBytes.size)
        writeU16(header, 0)
        header.write(old.nameBytes)
        return header.toByteArray()
    }

    private fun buildCentralHeader(
        old: CentralEntry,
        crc: Long,
        compressedSize: Long,
        uncompressedSize: Long,
        localOffset: Long,
    ): ByteArray {
        val header = ByteArrayOutputStream(46 + old.nameBytes.size + old.commentBytes.size)
        writeU32(header, CENTRAL_SIGNATURE)
        writeU16(header, old.versionMadeBy)
        writeU16(header, maxOf(old.versionNeeded, 20))
        writeU16(header, UTF8_FLAG)
        writeU16(header, DEFLATE_METHOD)
        writeU16(header, old.dosTime)
        writeU16(header, old.dosDate)
        writeU32(header, crc)
        writeU32(header, compressedSize)
        writeU32(header, uncompressedSize)
        writeU16(header, old.nameBytes.size)
        writeU16(header, 0)
        writeU16(header, old.commentBytes.size)
        writeU16(header, 0)
        writeU16(header, old.internalAttributes)
        writeU32(header, old.externalAttributes)
        writeU32(header, localOffset)
        header.write(old.nameBytes)
        header.write(old.commentBytes)
        return header.toByteArray()
    }

    private fun buildEndRecord(
        entryCount: Int,
        centralSize: Long,
        centralOffset: Long,
        comment: ByteArray,
    ): ByteArray {
        val result = ByteArrayOutputStream(EOCD_MIN_SIZE + comment.size)
        writeU32(result, EOCD_SIGNATURE)
        writeU16(result, 0)
        writeU16(result, 0)
        writeU16(result, entryCount)
        writeU16(result, entryCount)
        writeU32(result, centralSize)
        writeU32(result, centralOffset)
        writeU16(result, comment.size)
        result.write(comment)
        return result.toByteArray()
    }

    private fun findEndRecord(archive: RandomAccessFile): EndRecord {
        val fileLength = archive.length()
        require(fileLength >= EOCD_MIN_SIZE) { "APK is too small to be a ZIP archive." }
        val lowerBound = maxOf(0L, fileLength - MAX_EOCD_SEARCH)
        var offset = fileLength - EOCD_MIN_SIZE
        val signatureBytes = ByteArray(4)
        val header = ByteArray(EOCD_MIN_SIZE)
        while (offset >= lowerBound) {
            archive.seek(offset)
            archive.readFully(signatureBytes)
            if (readU32(signatureBytes, 0) == EOCD_SIGNATURE) {
                archive.seek(offset)
                archive.readFully(header)
                val commentLength = readU16(header, 20)
                if (offset + EOCD_MIN_SIZE + commentLength == fileLength) {
                    val diskNumber = readU16(header, 4)
                    val centralDisk = readU16(header, 6)
                    val diskEntries = readU16(header, 8)
                    val totalEntries = readU16(header, 10)
                    val centralSize = readU32(header, 12)
                    val centralOffset = readU32(header, 16)
                    require(diskNumber == 0 && centralDisk == 0 && diskEntries == totalEntries) {
                        "Multi-disk ZIP archives are not supported."
                    }
                    require(
                        totalEntries != MAX_U16 && centralSize != MAX_U32 && centralOffset != MAX_U32,
                    ) { "ZIP64 APK archives are not supported by this safe ZIP updater." }
                    val comment = ByteArray(commentLength)
                    if (commentLength > 0) archive.readFully(comment)
                    return EndRecord(offset, centralOffset, centralSize, totalEntries, comment)
                }
            }
            offset--
        }
        error("Could not find a valid ZIP end-of-central-directory record.")
    }

    private fun readAt(file: RandomAccessFile, offset: Long, length: Int): ByteArray {
        require(offset >= 0 && offset + length <= file.length()) { "ZIP section is outside the APK." }
        val result = ByteArray(length)
        file.seek(offset)
        file.readFully(result)
        return result
    }

    private fun deflate(data: ByteArray): ByteArray {
        val output = ByteArrayOutputStream(data.size / 2)
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            DeflaterOutputStream(output, deflater, 8192).use { it.write(data) }
        } finally {
            deflater.end()
        }
        return output.toByteArray()
    }

    private fun inflateRaw(data: ByteArray, expectedSize: Long): ByteArray {
        require(expectedSize <= Int.MAX_VALUE) { "Target ZIP entry is too large to read safely." }
        val inflater = Inflater(true)
        try {
            inflater.setInput(data)
            val output = ByteArrayOutputStream(expectedSize.toInt())
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    output.write(buffer, 0, count)
                } else if (inflater.needsDictionary() || inflater.needsInput()) {
                    break
                } else {
                    error("Unable to decompress the settings JSON entry.")
                }
            }
            require(inflater.finished()) { "Compressed settings.json stream ended unexpectedly." }
            return output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun RandomAccessFile.copyExactlyTo(output: OutputStream, byteCount: Long) {
        var remaining = byteCount
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val count = read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            require(count > 0) { "Unexpected end of original APK while copying its ZIP entries." }
            output.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int {
        require(offset >= 0 && offset + 2 <= bytes.size) { "Unexpected end of ZIP archive." }
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long {
        require(offset >= 0 && offset + 4 <= bytes.size) { "Unexpected end of ZIP archive." }
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }

    private fun writeU16(output: ByteArrayOutputStream, value: Int) {
        require(value in 0..MAX_U16)
        output.write(value and 0xFF)
        output.write((value ushr 8) and 0xFF)
    }

    private fun writeU32(output: ByteArrayOutputStream, value: Long) {
        require(value in 0..MAX_U32)
        output.write((value and 0xFF).toInt())
        output.write(((value ushr 8) and 0xFF).toInt())
        output.write(((value ushr 16) and 0xFF).toInt())
        output.write(((value ushr 24) and 0xFF).toInt())
    }
}
