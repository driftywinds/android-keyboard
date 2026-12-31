package org.futo.inputmethod.fork.emojifont

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * The code points a font file maps to glyphs, read from its cmap table.
 *
 * Paint.hasGlyph cannot answer this, as it also reports glyphs found in the system fallback fonts.
 */
class FontCoverage private constructor(private val starts: IntArray, private val ends: IntArray) {
    fun contains(codePoint: Int): Boolean {
        val i = starts.binarySearch(codePoint)
        if (i >= 0) return true
        val previous = -i - 2
        return previous >= 0 && codePoint <= ends[previous]
    }

    companion object {
        private const val TTC_TAG = 0x74746366 // "ttcf"
        private const val CMAP_TAG = 0x636D6170 // "cmap"
        private const val MAX_CMAP_SIZE = 16 * 1024 * 1024

        /** Throws [IOException] if [file] is not a usable TrueType/OpenType font. */
        fun read(file: File): FontCoverage = try {
            RandomAccessFile(file, "r").use { parse(readCmap(it)) }
        } catch (e: RuntimeException) {
            throw IOException("Malformed font", e)
        }

        private fun readCmap(file: RandomAccessFile): ByteBuffer {
            if (file.readInt() == TTC_TAG) {
                file.seek(12) // offset of the collection's first font
                file.seek(file.readInt().toLong() and 0xFFFFFFFFL)
                file.readInt()
            }
            val tableCount = file.readUnsignedShort()
            file.skipBytes(6)
            repeat(tableCount) {
                val tag = file.readInt()
                file.readInt() // checksum
                val offset = file.readInt().toLong() and 0xFFFFFFFFL
                val length = file.readInt()
                if (tag == CMAP_TAG) {
                    if (length !in 4..MAX_CMAP_SIZE) throw IOException("Bad cmap size $length")
                    val bytes = ByteArray(length)
                    file.seek(offset)
                    file.readFully(bytes)
                    return ByteBuffer.wrap(bytes)
                }
            }
            throw IOException("Not a font, or it has no cmap table")
        }

        private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xFFFF

        private fun parse(cmap: ByteBuffer): FontCoverage {
            val ranges = mutableListOf<IntRange>()
            val offsets = (0 until cmap.u16(2)).map { cmap.getInt(4 + it * 8 + 4) }.distinct()
            for (offset in offsets) {
                when (cmap.u16(offset)) {
                    4 -> readFormat4(cmap, offset, ranges)
                    12 -> readFormat12(cmap, offset, ranges)
                }
            }
            if (ranges.isEmpty()) throw IOException("No Unicode cmap")

            val merged = mutableListOf<IntRange>()
            for (range in ranges.sortedBy { it.first }) {
                val last = merged.lastOrNull()
                if (last != null && range.first <= last.last + 1) {
                    merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
                } else {
                    merged.add(range)
                }
            }
            return FontCoverage(
                IntArray(merged.size) { merged[it].first },
                IntArray(merged.size) { merged[it].last },
            )
        }

        private fun readFormat4(cmap: ByteBuffer, offset: Int, out: MutableList<IntRange>) {
            val doubledCount = cmap.u16(offset + 6)
            for (i in 0 until doubledCount step 2) {
                val end = cmap.u16(offset + 14 + i)
                val start = cmap.u16(offset + 16 + doubledCount + i)
                if (start <= end && start != 0xFFFF) out.add(start..end)
            }
        }

        private fun readFormat12(cmap: ByteBuffer, offset: Int, out: MutableList<IntRange>) {
            for (i in 0 until cmap.getInt(offset + 12)) {
                val group = offset + 16 + i * 12
                val start = cmap.getInt(group)
                val end = cmap.getInt(group + 4)
                if (start in 0..end && end <= 0x10FFFF) out.add(start..end)
            }
        }
    }
}
