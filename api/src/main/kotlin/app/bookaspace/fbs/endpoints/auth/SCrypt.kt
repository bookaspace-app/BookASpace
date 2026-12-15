package app.bookaspace.fbs.endpoints.auth

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * scrypt (RFC 7914), which the C# took from BouncyCastle's `SCrypt.Generate`: the stored login codes are hashes made with it, so they have to be
 * made the same way. Written out here rather than depending on a library for the one place it is used.
 */
object SCrypt {
    /** The hash that login codes are kept as: `SCrypt.Generate(password, salt, 16384, 8, 1, 64)`, which is what Node's `crypto.scryptSync` gives with its defaults. */
    fun login(password: ByteArray, salt: ByteArray): ByteArray = generate(password, salt, 16384, 8, 1, 64)

    fun generate(password: ByteArray, salt: ByteArray, n: Int, r: Int, p: Int, length: Int): ByteArray {
        require(n > 1 && n and (n - 1) == 0) { "N must be a power of 2 greater than 1" }
        val b = pbkdf2(password, salt, p * 128 * r)
        val x = IntArray(32 * r)
        val v = IntArray(32 * r * n)
        val scratch = IntArray(32 * r)
        for (i in 0 until p) {
            val offset = i * 128 * r
            for (k in x.indices) x[k] = littleEndian(b, offset + k * 4)
            roMix(x, v, scratch, n, r)
            for (k in x.indices) putLittleEndian(b, offset + k * 4, x[k])
        }

        return pbkdf2(password, b, length)
    }

    /** PBKDF2 with HMAC-SHA-256 and a single iteration, which is all scrypt uses. */
    private fun pbkdf2(password: ByteArray, salt: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // An empty key is the same as a single zero for HMAC, but SecretKeySpec refuses it
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA256"))
        val out = ByteArray(length)
        var block = 1
        var written = 0
        while (written < length) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            val t = mac.doFinal()
            val count = minOf(t.size, length - written)
            System.arraycopy(t, 0, out, written, count)
            written += count
            block++
        }

        return out
    }

    private fun roMix(x: IntArray, v: IntArray, scratch: IntArray, n: Int, r: Int) {
        val size = 32 * r
        for (i in 0 until n) {
            System.arraycopy(x, 0, v, i * size, size)
            blockMix(x, scratch, r)
        }

        for (i in 0 until n) {
            val j = x[(2 * r - 1) * 16] and (n - 1)
            val base = j * size
            for (k in 0 until size) x[k] = x[k] xor v[base + k]
            blockMix(x, scratch, r)
        }
    }

    private fun blockMix(b: IntArray, y: IntArray, r: Int) {
        val x = IntArray(16)
        System.arraycopy(b, (2 * r - 1) * 16, x, 0, 16)
        for (i in 0 until 2 * r) {
            for (k in 0 until 16) x[k] = x[k] xor b[i * 16 + k]
            salsa20x8(x)
            // Even blocks go to the first half of the output, odd ones to the second
            val target = if (i % 2 == 0) (i / 2) * 16 else (r + i / 2) * 16
            System.arraycopy(x, 0, y, target, 16)
        }

        System.arraycopy(y, 0, b, 0, 32 * r)
    }

    private fun salsa20x8(b: IntArray) {
        val x = b.copyOf()
        repeat(4) {
            x[4] = x[4] xor Integer.rotateLeft(x[0] + x[12], 7)
            x[8] = x[8] xor Integer.rotateLeft(x[4] + x[0], 9)
            x[12] = x[12] xor Integer.rotateLeft(x[8] + x[4], 13)
            x[0] = x[0] xor Integer.rotateLeft(x[12] + x[8], 18)
            x[9] = x[9] xor Integer.rotateLeft(x[5] + x[1], 7)
            x[13] = x[13] xor Integer.rotateLeft(x[9] + x[5], 9)
            x[1] = x[1] xor Integer.rotateLeft(x[13] + x[9], 13)
            x[5] = x[5] xor Integer.rotateLeft(x[1] + x[13], 18)
            x[14] = x[14] xor Integer.rotateLeft(x[10] + x[6], 7)
            x[2] = x[2] xor Integer.rotateLeft(x[14] + x[10], 9)
            x[6] = x[6] xor Integer.rotateLeft(x[2] + x[14], 13)
            x[10] = x[10] xor Integer.rotateLeft(x[6] + x[2], 18)
            x[3] = x[3] xor Integer.rotateLeft(x[15] + x[11], 7)
            x[7] = x[7] xor Integer.rotateLeft(x[3] + x[15], 9)
            x[11] = x[11] xor Integer.rotateLeft(x[7] + x[3], 13)
            x[15] = x[15] xor Integer.rotateLeft(x[11] + x[7], 18)
            x[1] = x[1] xor Integer.rotateLeft(x[0] + x[3], 7)
            x[2] = x[2] xor Integer.rotateLeft(x[1] + x[0], 9)
            x[3] = x[3] xor Integer.rotateLeft(x[2] + x[1], 13)
            x[0] = x[0] xor Integer.rotateLeft(x[3] + x[2], 18)
            x[6] = x[6] xor Integer.rotateLeft(x[5] + x[4], 7)
            x[7] = x[7] xor Integer.rotateLeft(x[6] + x[5], 9)
            x[4] = x[4] xor Integer.rotateLeft(x[7] + x[6], 13)
            x[5] = x[5] xor Integer.rotateLeft(x[4] + x[7], 18)
            x[11] = x[11] xor Integer.rotateLeft(x[10] + x[9], 7)
            x[8] = x[8] xor Integer.rotateLeft(x[11] + x[10], 9)
            x[9] = x[9] xor Integer.rotateLeft(x[8] + x[11], 13)
            x[10] = x[10] xor Integer.rotateLeft(x[9] + x[8], 18)
            x[12] = x[12] xor Integer.rotateLeft(x[15] + x[14], 7)
            x[13] = x[13] xor Integer.rotateLeft(x[12] + x[15], 9)
            x[14] = x[14] xor Integer.rotateLeft(x[13] + x[12], 13)
            x[15] = x[15] xor Integer.rotateLeft(x[14] + x[13], 18)
        }

        for (i in 0 until 16) b[i] += x[i]
    }

    private fun littleEndian(b: ByteArray, i: Int): Int =
        (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8) or ((b[i + 2].toInt() and 0xff) shl 16) or ((b[i + 3].toInt() and 0xff) shl 24)

    private fun putLittleEndian(b: ByteArray, i: Int, value: Int) {
        b[i] = value.toByte()
        b[i + 1] = (value ushr 8).toByte()
        b[i + 2] = (value ushr 16).toByte()
        b[i + 3] = (value ushr 24).toByte()
    }
}
