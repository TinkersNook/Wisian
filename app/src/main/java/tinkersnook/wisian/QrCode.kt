package tinkersnook.wisian

import kotlin.math.abs

/**
 * A small QR code encoder: byte mode, error correction level M, versions 1 to 10 (up to 213 bytes). Enough for a Wi-Fi
 * join code or a short address, with no library.
 */
class QrCode private constructor(val size: Int, private val modules: BooleanArray) {
    /** True where the module is dark. */
    fun dark(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && modules[y * size + x]

    companion object {
        private val ECC_PER_BLOCK = intArrayOf(10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
        private val BLOCKS = intArrayOf(1, 1, 1, 2, 2, 4, 4, 4, 5, 5)

        /** Encodes [text] as UTF-8, or returns null when it is too long. */
        fun encode(text: String): QrCode? {
            val data = text.toByteArray(Charsets.UTF_8)
            var version = 1
            while (version <= 10 && dataCodewords(version) < (4 + countBits(version) + data.size * 8 + 7) / 8) version++
            if (version > 10) return null
            val bits = ArrayList<Boolean>()
            fun put(v: Int, n: Int) { for (i in n - 1 downTo 0) bits.add((v ushr i) and 1 == 1) }
            put(4, 4); put(data.size, countBits(version))
            data.forEach { put(it.toInt() and 0xFF, 8) }
            val capacity = dataCodewords(version) * 8
            put(0, minOf(4, capacity - bits.size))
            while (bits.size % 8 != 0) bits.add(false)
            var pad = 0xEC
            while (bits.size < capacity) { put(pad, 8); pad = pad xor 0xEC xor 0x11 }
            val codewords = ByteArray(bits.size / 8) { i -> var b = 0; for (k in 0 until 8) b = (b shl 1) or (if (bits[i * 8 + k]) 1 else 0); b.toByte() }
            return build(version, interleave(version, codewords))
        }

        /** Width of the length field: 8 bits up to version 9, then 16. */
        private fun countBits(version: Int) = if (version <= 9) 8 else 16

        private fun rawModules(v: Int): Int {
            var r = (16 * v + 128) * v + 64
            if (v >= 2) { val a = v / 7 + 2; r -= (25 * a - 10) * a - 55; if (v >= 7) r -= 36 }
            return r
        }

        private fun dataCodewords(v: Int) = rawModules(v) / 8 - ECC_PER_BLOCK[v - 1] * BLOCKS[v - 1]

        private fun interleave(v: Int, data: ByteArray): ByteArray {
            val blocks = BLOCKS[v - 1]
            val ecc = ECC_PER_BLOCK[v - 1]
            val total = rawModules(v) / 8
            val shortBlocks = blocks - total % blocks
            val shortLen = total / blocks - ecc
            val div = reedSolomonDivisor(ecc)
            val parts = ArrayList<ByteArray>()
            val eccs = ArrayList<ByteArray>()
            var k = 0
            for (i in 0 until blocks) {
                val len = shortLen + (if (i < shortBlocks) 0 else 1)
                val block = data.copyOfRange(k, k + len)
                k += len
                parts.add(block)
                eccs.add(reedSolomonRemainder(block, div))
            }
            val out = ArrayList<Byte>()
            for (i in 0..shortLen) for (j in 0 until blocks) if (i < parts[j].size && !(i == shortLen && j < shortBlocks)) out.add(parts[j][i])
            for (i in 0 until ecc) for (j in 0 until blocks) out.add(eccs[j][i])
            return out.toByteArray()
        }

        private fun gfMul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) { z = (z shl 1) xor ((z ushr 7) * 0x11D); z = z xor (((y ushr i) and 1) * x) }
            return z
        }

        private fun reedSolomonDivisor(degree: Int): IntArray {
            val r = IntArray(degree); r[degree - 1] = 1
            var root = 1
            for (i in 0 until degree) {
                for (j in 0 until degree) { r[j] = gfMul(r[j], root); if (j + 1 < degree) r[j] = r[j] xor r[j + 1] }
                root = gfMul(root, 2)
            }
            return r
        }

        private fun reedSolomonRemainder(data: ByteArray, div: IntArray): ByteArray {
            val r = IntArray(div.size)
            for (b in data) {
                val f = (b.toInt() and 0xFF) xor r[0]
                for (i in 0 until r.size - 1) r[i] = r[i + 1]
                r[r.size - 1] = 0
                for (i in r.indices) r[i] = r[i] xor gfMul(div[i], f)
            }
            return ByteArray(r.size) { r[it].toByte() }
        }

        private fun alignment(v: Int): IntArray {
            if (v == 1) return IntArray(0)
            val n = v / 7 + 2
            val size = v * 4 + 17
            val step = (v * 4 + n * 2 + 1) / (n * 2 - 2) * 2
            val r = IntArray(n); r[0] = 6
            var pos = size - 7
            for (i in n - 1 downTo 1) { r[i] = pos; pos -= step }
            return r
        }

        private fun build(version: Int, codewords: ByteArray): QrCode {
            val size = version * 4 + 17
            val dark = BooleanArray(size * size)
            val fn = BooleanArray(size * size)
            fun set(x: Int, y: Int, d: Boolean) { if (x in 0 until size && y in 0 until size) { dark[y * size + x] = d; fn[y * size + x] = true } }
            for (i in 0 until size) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
            for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4))
                for (dy in -4..4) for (dx in -4..4) { val d = maxOf(abs(dx), abs(dy)); set(cx + dx, cy + dy, d != 2 && d != 4) }
            val al = alignment(version)
            for (i in al.indices) for (j in al.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == al.size - 1) || (i == al.size - 1 && j == 0)) continue
                for (dy in -2..2) for (dx in -2..2) set(al[i] + dx, al[j] + dy, maxOf(abs(dx), abs(dy)) != 1)
            }
            drawFormat(size, 0, ::set)
            if (version >= 7) {
                var rem = version
                for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
                val bits = (version shl 12) or rem
                for (i in 0 until 18) {
                    val b = (bits ushr i) and 1 == 1
                    val a = size - 11 + i % 3; val c = i / 3
                    set(a, c, b); set(c, a, b)
                }
            }
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) for (j in 0 until 2) {
                    val x = right - j
                    val y = if ((right + 1) and 2 == 0) size - 1 - vert else vert
                    if (!fn[y * size + x] && i < codewords.size * 8) { dark[y * size + x] = (codewords[i ushr 3].toInt() ushr (7 - (i and 7))) and 1 == 1; i++ }
                }
                right -= 2
            }
            var best = -1
            var bestScore = Int.MAX_VALUE
            for (m in 0 until 8) {
                mask(dark, fn, size, m)
                drawFormat(size, m) { x, y, d -> dark[y * size + x] = d }
                val s = penalty(dark, size)
                if (s < bestScore) { bestScore = s; best = m }
                mask(dark, fn, size, m)
            }
            mask(dark, fn, size, best)
            drawFormat(size, best) { x, y, d -> dark[y * size + x] = d }
            return QrCode(size, dark)
        }

        private fun mask(dark: BooleanArray, fn: BooleanArray, size: Int, m: Int) {
            for (y in 0 until size) for (x in 0 until size) {
                val flip = when (m) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                if (flip && !fn[y * size + x]) dark[y * size + x] = !dark[y * size + x]
            }
        }

        /** Format bits for level M (code 0) and [mask], written to both copies, with the fixed dark module. */
        private fun drawFormat(size: Int, mask: Int, set: (Int, Int, Boolean) -> Unit) {
            var rem = mask
            for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
            val bits = ((mask shl 10) or rem) xor 0x5412
            fun bit(i: Int) = (bits ushr i) and 1 == 1
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
            for (i in 9..14) set(14 - i, 8, bit(i))
            for (i in 0..7) set(size - 1 - i, 8, bit(i))
            for (i in 8..14) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true)
        }

        /** Penalty for long runs and 2x2 blocks: lower scans more reliably. */
        private fun penalty(dark: BooleanArray, size: Int): Int {
            var p = 0
            for (pass in 0..1) for (a in 0 until size) {
                var run = 1
                for (b in 1 until size) {
                    val cur = if (pass == 0) dark[a * size + b] else dark[b * size + a]
                    val prev = if (pass == 0) dark[a * size + b - 1] else dark[(b - 1) * size + a]
                    if (cur == prev) { run++; if (run == 5) p += 3 else if (run > 5) p++ } else run = 1
                }
            }
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val c = dark[y * size + x]
                if (c == dark[y * size + x + 1] && c == dark[(y + 1) * size + x] && c == dark[(y + 1) * size + x + 1]) p += 3
            }
            return p
        }
    }
}
