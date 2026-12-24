package com.example.bleledanalyzer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class AttWriteCommand(
    val index: Int,
    val opcode: Int,
    val opcodeName: String,
    val handleHex: String,
    val payloadHex: String
)

data class HciParseResult(
    val sourceName: String,
    val commands: List<AttWriteCommand>,
    val error: String? = null
)

object HciLogParser {

    private val BTSNOOP_MAGIC = byteArrayOf(
        'b'.code.toByte(),
        't'.code.toByte(),
        's'.code.toByte(),
        'n'.code.toByte(),
        'o'.code.toByte(),
        'o'.code.toByte(),
        'p'.code.toByte(),
        0x00
    )

    private const val BTSNOOP_HEADER_SIZE = 16
    private const val BTSNOOP_RECORD_HEADER_SIZE = 24
    private const val MAX_PACKET_SIZE = 65536
    private const val H4_ACL_DATA_TYPE = 0x02
    private const val L2CAP_CID_ATT = 0x0004
    private const val ATT_OPCODE_WRITE_REQUEST = 0x12
    private const val ATT_OPCODE_WRITE_COMMAND = 0x52

    fun parseUri(context: Context, uri: Uri): HciParseResult {
        val displayName = resolveDisplayName(context, uri)
        val isZipByName = displayName.lowercase(Locale.ROOT).endsWith(".zip")

        return try {
            context.contentResolver.openInputStream(uri)?.use { rawStream ->
                val buffered = BufferedInputStream(rawStream)
                if (isZipByName || hasZipMagic(buffered)) {
                    parseZipStream(buffered, displayName)
                } else {
                    val commands = parseBtsnoopStream(buffered)
                    HciParseResult(sourceName = displayName, commands = commands)
                }
            } ?: HciParseResult(
                sourceName = displayName,
                commands = emptyList(),
                error = "ファイルを開けませんでした"
            )
        } catch (e: Exception) {
            HciParseResult(
                sourceName = displayName,
                commands = emptyList(),
                error = "解析エラー: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    private fun parseZipStream(inputStream: InputStream, zipName: String): HciParseResult {
        val allEntryNames = mutableListOf<String>()
        // name -> bytes for every entry whose name contains "btsnoop"
        val candidates = mutableListOf<Pair<String, ByteArray>>()

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    allEntryNames.add(entry.name)
                    if (entry.name.lowercase(Locale.ROOT).contains("btsnoop")) {
                        candidates.add(entry.name to zis.readBytes())
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        if (candidates.isEmpty()) {
            val keywords = listOf("bluetooth", "bt", "snoop", "hci")
            val related = allEntryNames.filter { name ->
                val lower = name.lowercase(Locale.ROOT)
                keywords.any { lower.contains(it) }
            }
            val detail = if (related.isNotEmpty()) {
                "関連しそうなエントリ（${related.size}件）:\n" +
                    related.take(20).joinToString("\n")
            } else {
                "エントリ総数: ${allEntryNames.size}件、先頭${minOf(20, allEntryNames.size)}件:\n" +
                    allEntryNames.take(20).joinToString("\n")
            }
            return HciParseResult(
                sourceName = zipName,
                commands = emptyList(),
                error = "ZIP内に btsnoop を含むファイルが見つかりませんでした\n$detail"
            )
        }

        // Priority: *.log first, then *.cfa, then anything else (stable within each group)
        fun priority(name: String): Int {
            val lower = name.lowercase(Locale.ROOT)
            return when {
                lower.endsWith(".log") -> 0
                lower.endsWith(".cfa") -> 1
                else -> 2
            }
        }
        val sorted = candidates.sortedBy { priority(it.first) }

        val failures = mutableListOf<String>()
        for ((name, bytes) in sorted) {
            try {
                val commands = parseBtsnoopStream(BufferedInputStream(bytes.inputStream()))
                return HciParseResult(
                    sourceName = "$zipName -> $name",
                    commands = commands
                )
            } catch (e: Exception) {
                failures.add("$name: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        return HciParseResult(
            sourceName = zipName,
            commands = emptyList(),
            error = "btsnoop候補${sorted.size}件を解析できませんでした\n" +
                failures.take(20).joinToString("\n")
        )
    }

    fun parseBtsnoopStream(inputStream: InputStream): List<AttWriteCommand> {
        val header = readExactOrNull(inputStream, BTSNOOP_HEADER_SIZE)
            ?: throw IllegalArgumentException("btsnoopヘッダ（16バイト）を読み込めません")

        for (i in BTSNOOP_MAGIC.indices) {
            if (header[i] != BTSNOOP_MAGIC[i]) {
                throw IllegalArgumentException("有効なbtsnoopファイルではありません")
            }
        }

        val recordHeader = ByteArray(BTSNOOP_RECORD_HEADER_SIZE)
        val commands = mutableListOf<AttWriteCommand>()
        var cmdIndex = 1

        while (true) {
            val readCount = readIntoExact(inputStream, recordHeader, BTSNOOP_RECORD_HEADER_SIZE)
            if (readCount == 0) break
            if (readCount < BTSNOOP_RECORD_HEADER_SIZE) break

            val includedLength = readUInt32BE(recordHeader, 4).toInt()
            val packetFlags = readUInt32BE(recordHeader, 8).toInt()

            if (includedLength < 0 || includedLength > MAX_PACKET_SIZE) {
                break
            }

            val packetData = readExactOrNull(inputStream, includedLength) ?: break

            // bit 0: 0 = Sent (Host -> Controller), 1 = Received (Controller -> Host)
            // bit 1: 0 = Data, 1 = Command/Event
            val isSent = (packetFlags and 0x01) == 0
            val isData = (packetFlags and 0x02) == 0
            if (!isSent || !isData) continue

            // Need H4 type (1) + HCI ACL header (4) + L2CAP header (4) + ATT opcode (1) + handle (2) = 12 bytes min
            if (packetData.size < 12) continue

            // H4 packet indicator must be ACL Data (0x02)
            val h4Type = packetData[0].toInt() and 0xFF
            if (h4Type != H4_ACL_DATA_TYPE) continue

            // HCI ACL header: offset 1..4 (handle+flags 2B LE, data length 2B LE)
            val aclDataLength = readUInt16LE(packetData, 3)

            // L2CAP header: offset 5..8 (pdu length 2B LE, CID 2B LE)
            val l2capLength = readUInt16LE(packetData, 5)
            val l2capCid = readUInt16LE(packetData, 7)
            if (l2capCid != L2CAP_CID_ATT) continue

            val attOffset = 9
            if (packetData.size < attOffset + 3) continue

            val attOpcode = packetData[attOffset].toInt() and 0xFF
            if (attOpcode != ATT_OPCODE_WRITE_REQUEST && attOpcode != ATT_OPCODE_WRITE_COMMAND) {
                continue
            }

            val handle = readUInt16LE(packetData, attOffset + 1)
            val payloadStart = attOffset + 3
            val l2capEnd = (attOffset + l2capLength).coerceAtMost(packetData.size)
            val aclEnd = (5 + aclDataLength).coerceAtMost(packetData.size)
            val payloadEnd = minOf(l2capEnd, aclEnd).coerceAtLeast(payloadStart)

            val payloadBytes = packetData.copyOfRange(payloadStart, payloadEnd)
            val handleHex = String.format(Locale.US, "0x%04X", handle)
            val payloadHex = payloadBytes.joinToString(" ") { String.format(Locale.US, "%02X", it) }
            val opcodeName = if (attOpcode == ATT_OPCODE_WRITE_REQUEST) {
                "Write Req (0x12)"
            } else {
                "Write Cmd (0x52)"
            }

            commands.add(
                AttWriteCommand(
                    index = cmdIndex++,
                    opcode = attOpcode,
                    opcodeName = opcodeName,
                    handleHex = handleHex,
                    payloadHex = payloadHex
                )
            )
        }

        return commands
    }

    private fun hasZipMagic(stream: BufferedInputStream): Boolean {
        stream.mark(4)
        val magic = ByteArray(4)
        val count = readIntoExact(stream, magic, 4)
        stream.reset()
        return count == 4 &&
            magic[0] == 0x50.toByte() &&
            magic[1] == 0x4B.toByte() &&
            magic[2] == 0x03.toByte() &&
            magic[3] == 0x04.toByte()
    }

    private fun readExactOrNull(stream: InputStream, length: Int): ByteArray? {
        if (length == 0) return ByteArray(0)
        val buffer = ByteArray(length)
        val read = readIntoExact(stream, buffer, length)
        return if (read == length) buffer else null
    }

    private fun readIntoExact(stream: InputStream, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = stream.read(buffer, total, length - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    private fun readUInt32BE(bytes: ByteArray, offset: Int): Long {
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        val cursor = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        } catch (_: Exception) {
            null
        }
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = it.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment ?: "selected_file"
    }
}
