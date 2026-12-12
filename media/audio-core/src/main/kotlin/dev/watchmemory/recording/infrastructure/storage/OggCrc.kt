package dev.watchmemory.recording.infrastructure.storage

object OggCrc {
    private val table = IntArray(256) { value ->
        var crc = value shl 24
        repeat(8) { crc = (crc shl 1) xor if (crc < 0) 0x04c11db7 else 0 }
        crc
    }
    fun calculate(bytes: ByteArray, length: Int = bytes.size): Int {
        var crc = 0
        for (i in 0 until length) crc = (crc shl 8) xor table[((crc ushr 24) xor bytes[i].toInt()) and 255]
        return crc
    }
}
