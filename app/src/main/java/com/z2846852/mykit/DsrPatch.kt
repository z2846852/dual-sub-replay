/*
MIT License

Copyright (c) 2026 Hoang Trung Kien

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
*/
package com.z2846852.mykit

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.InflaterInputStream

/** The patch does not fit the installed APK, or is damaged; the whole APK is downloaded instead. */
class DsrPatchException(
    message: String,
) : IOException(message)

private val PATCH_MAGIC = "DSRPATCH".toByteArray(Charsets.US_ASCII)
private const val PATCH_VERSION = 1
private const val OP_END = 0
private const val OP_COPY = 1
private const val OP_DATA = 2

/** `tools/apk_patch.py` never writes more new bytes than this in one operation. */
private const val MAX_DATA_BYTES = 1 shl 20

/**
 * Rebuilds the new APK into [output] from the installed [old] APK and the downloaded [patch], and
 * returns the new APK's SHA-256 in lowercase hex. Throws [DsrPatchException] when the patch starts
 * from another APK, is damaged, or makes something other than the APK it names.
 */
fun applyDsrPatch(
    old: File,
    patch: File,
    output: File,
    maxUpdateBytes: Long,
): String {
    DataInputStream(BufferedInputStream(patch.inputStream())).use { input ->
        val header = ByteArray(PATCH_MAGIC.size)
        readOrFail(input, header)
        if (!header.contentEquals(PATCH_MAGIC) || input.read() != PATCH_VERSION) throw DsrPatchException("Not an update patch")
        val oldSize = input.readLong()
        val oldHash = ByteArray(32).also { readOrFail(input, it) }
        val newSize = input.readLong()
        val newHash = ByteArray(32).also { readOrFail(input, it) }
        if (newSize !in 0..maxUpdateBytes) throw DsrPatchException("The patch makes too big a file")
        if (old.length() != oldSize || !sha256(old).contentEquals(oldHash)) {
            throw DsrPatchException("The patch starts from another APK")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val written =
            RandomAccessFile(old, "r").use { source ->
                BufferedOutputStream(FileOutputStream(output)).use { sink ->
                    runOperations(DataInputStream(InflaterInputStream(input)), source, oldSize, newSize) { bytes, count ->
                        digest.update(bytes, 0, count)
                        sink.write(bytes, 0, count)
                    }
                }
            }
        if (written != newSize || !digest.digest().contentEquals(newHash)) {
            throw DsrPatchException("The patched APK is not the one the patch names")
        }
        return newHash.joinToString("") { "%02x".format(it) }
    }
}

/** Plays the patch's operations, handing each piece of the new APK to [write]; returns its length. */
private fun runOperations(
    ops: DataInputStream,
    source: RandomAccessFile,
    oldSize: Long,
    newSize: Long,
    write: (ByteArray, Int) -> Unit,
): Long {
    val buffer = ByteArray(64 * 1024)
    var written = 0L
    while (true) {
        val length: Long
        when (ops.read()) {
            OP_END -> return written
            OP_COPY -> {
                val offset = ops.readLong()
                length = ops.readLong()
                if (offset < 0 || length < 0 || offset > oldSize - length) throw DsrPatchException("The patch copies past the old APK")
                if (length > newSize - written) throw DsrPatchException("The patch makes a bigger APK than it says")
                source.seek(offset)
                copy(length, buffer, { size -> source.readFully(buffer, 0, size) }, write)
            }
            OP_DATA -> {
                length = ops.readInt().toLong()
                if (length !in 0..MAX_DATA_BYTES) throw DsrPatchException("Damaged patch")
                if (length > newSize - written) throw DsrPatchException("The patch makes a bigger APK than it says")
                copy(length, buffer, { size -> readOrFail(ops, buffer, size) }, write)
            }
            else -> throw DsrPatchException("Damaged patch")
        }
        written += length
    }
}

private inline fun copy(
    length: Long,
    buffer: ByteArray,
    read: (Int) -> Unit,
    write: (ByteArray, Int) -> Unit,
) {
    var left = length
    while (left > 0) {
        val size = minOf(left, buffer.size.toLong()).toInt()
        read(size)
        write(buffer, size)
        left -= size
    }
}

private fun readOrFail(
    input: DataInputStream,
    into: ByteArray,
    size: Int = into.size,
) {
    try {
        input.readFully(into, 0, size)
    } catch (_: EOFException) {
        throw DsrPatchException("The patch ends too early")
    }
}

private fun sha256(file: File): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest()
}
