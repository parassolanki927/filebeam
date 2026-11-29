package com.rahul.filebeam

/** Minimal QR code encoder: byte mode, error correction level M, versions 1-10. */
object Qr {
    // version -> [ecPerBlock, g1Blocks, g1Data, g2Blocks, g2Data]
    private val TABLE = arrayOf(
        intArrayOf(10, 1, 16, 0, 0), intArrayOf(16, 1, 28, 0, 0), intArrayOf(26, 1, 44, 0, 0), intArrayOf(18, 2, 32, 0, 0),
        intArrayOf(24, 2, 43, 0, 0), intArrayOf(16, 4, 27, 0, 0), intArrayOf(18, 4, 31, 0, 0), intArrayOf(22, 2, 38, 2, 39),
        intArrayOf(22, 3, 36, 2, 37), intArrayOf(26, 4, 43, 1, 44)
    )
    private val ALIGN = arrayOf(
        intArrayOf(), intArrayOf(6, 18), intArrayOf(6, 22), intArrayOf(6, 26), intArrayOf(6, 30), intArrayOf(6, 34),
        intArrayOf(6, 22, 38), intArrayOf(6, 24, 42), intArrayOf(6, 26, 46), intArrayOf(6, 28, 50)
    )

    private fun dataCodewords(v: Int): Int { val t = TABLE[v - 1]; return t[1] * t[2] + t[3] * t[4] }

    // ---- Reed-Solomon over GF(256) ----
    private val EXP = IntArray(512); private val LOG = IntArray(256)
    init { var x = 1; for (i in 0 until 255) { EXP[i] = x; LOG[x] = i; x = x shl 1; if (x >= 256) x = x xor 0x11D }; for (i in 255 until 512) EXP[i] = EXP[i - 255] }
    private fun mul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

    private fun generator(deg: Int): IntArray {
        var g = intArrayOf(1)
        for (i in 0 until deg) {
            val n = IntArray(g.size + 1)
            for (j in g.indices) { n[j] = n[j] xor g[j]; n[j + 1] = n[j + 1] xor mul(g[j], EXP[i]) }
            g = n
        }
        return g // highest degree first
    }

    private fun ecc(data: IntArray, deg: Int): IntArray {
        val g = generator(deg)
        val res = IntArray(deg)
        for (b in data) {
            val f = b xor res[0]
            for (i in 0 until deg - 1) res[i] = res[i + 1]
            res[deg - 1] = 0
            for (i in 0 until deg) res[i] = res[i] xor mul(g[i + 1], f)
        }
        return res
    }

    private fun bit(x: Int, i: Int) = ((x ushr i) and 1) != 0

    fun encode(text: String): Array<BooleanArray> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        var v = 1
        while (v <= 10) {
            val lenBits = if (v >= 10) 16 else 8
            if (4 + lenBits + 8 * bytes.size <= dataCodewords(v) * 8) break
            v++
        }
        require(v <= 10) { "text too long" }
        // ---- bit stream ----
        val bits = ArrayList<Boolean>()
        fun put(value: Int, n: Int) { for (i in n - 1 downTo 0) bits.add(bit(value, i)) }
        put(4, 4); put(bytes.size, if (v >= 10) 16 else 8)
        for (b in bytes) put(b.toInt() and 0xFF, 8)
        val cap = dataCodewords(v) * 8
        put(0, minOf(4, cap - bits.size))
        while (bits.size % 8 != 0) bits.add(false)
        var pad = 0xEC
        while (bits.size < cap) { put(pad, 8); pad = if (pad == 0xEC) 0x11 else 0xEC }
        val data = IntArray(cap / 8) { i -> var x = 0; for (k in 0 until 8) x = (x shl 1) or (if (bits[i * 8 + k]) 1 else 0); x }
        // ---- blocks + interleave ----
        val t = TABLE[v - 1]
        val blocks = ArrayList<IntArray>(); val eccs = ArrayList<IntArray>()
        var pos = 0
        for (k in 0 until t[1] + t[3]) {
            val n = if (k < t[1]) t[2] else t[4]
            val blk = data.copyOfRange(pos, pos + n); pos += n
            blocks.add(blk); eccs.add(ecc(blk, t[0]))
        }
        val out = ArrayList<Int>()
        val maxLen = blocks.maxOf { it.size }
        for (i in 0 until maxLen) for (b in blocks) if (i < b.size) out.add(b[i])
        for (i in 0 until t[0]) for (e in eccs) out.add(e[i])
        val finalBits = ArrayList<Boolean>()
        for (cw in out) for (i in 7 downTo 0) finalBits.add(bit(cw, i))

        // ---- matrix ----
        val size = 17 + 4 * v
        val base = Array(size) { BooleanArray(size) }
        val fn = Array(size) { BooleanArray(size) }
        fun set(m: Array<BooleanArray>, x: Int, y: Int, d: Boolean) { m[y][x] = d; fn[y][x] = true }
        fun finder(cx: Int, cy: Int) {
            for (dy in -1..7) for (dx in -1..7) {
                val x = cx + dx; val y = cy + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val dark = dx in 0..6 && dy in 0..6 && (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4))
                set(base, x, y, dark)
            }
        }
        finder(0, 0); finder(size - 7, 0); finder(0, size - 7)
        for (i in 8 until size - 8) { set(base, i, 6, i % 2 == 0); set(base, 6, i, i % 2 == 0) }
        val al = ALIGN[v - 1]
        for (a in al) for (b in al) {
            if ((a == 6 && b == 6) || (a == 6 && b == al.last()) || (a == al.last() && b == 6)) continue
            for (dy in -2..2) for (dx in -2..2) set(base, a + dx, b + dy, maxOf(Math.abs(dx), Math.abs(dy)) != 1)
        }
        fun drawFormat(m: Array<BooleanArray>, mask: Int) {
            val d = (0 shl 3) or mask          // ECC level M = 0b00
            var rem = d shl 10
            for (i in 14 downTo 10) if (bit(rem, i)) rem = rem xor (0x537 shl (i - 10))
            val bitsF = ((d shl 10) or rem) xor 0x5412
            for (i in 0..5) set(m, 8, i, bit(bitsF, i))
            set(m, 8, 7, bit(bitsF, 6)); set(m, 8, 8, bit(bitsF, 7)); set(m, 7, 8, bit(bitsF, 8))
            for (i in 9..14) set(m, 14 - i, 8, bit(bitsF, i))
            for (i in 0..7) set(m, size - 1 - i, 8, bit(bitsF, i))
            for (i in 8..14) set(m, 8, size - 15 + i, bit(bitsF, i))
            set(m, 8, size - 8, true)
        }
        drawFormat(base, 0)
        if (v >= 7) {
            var rem = v
            for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            val vb = (v shl 12) or rem
            for (i in 0 until 18) { val a = size - 11 + i % 3; val b = i / 3; set(base, a, b, bit(vb, i)); set(base, b, a, bit(vb, i)) }
        }
        // data placement
        var idx = 0
        var x = size - 1; var upward = true
        while (x > 0) {
            if (x == 6) x--
            for (n in 0 until size) {
                val y = if (upward) size - 1 - n else n
                for (c in 0..1) {
                    val xx = x - c
                    if (!fn[y][xx]) { base[y][xx] = if (idx < finalBits.size) finalBits[idx] else false; idx++ }
                }
            }
            upward = !upward; x -= 2
        }
        // choose mask
        var best: Array<BooleanArray>? = null; var bestScore = Int.MAX_VALUE
        for (mask in 0..7) {
            val m = Array(size) { base[it].clone() }
            for (y in 0 until size) for (xx in 0 until size) if (!fn[y][xx]) {
                val inv = when (mask) {
                    0 -> (xx + y) % 2 == 0; 1 -> y % 2 == 0; 2 -> xx % 3 == 0; 3 -> (xx + y) % 3 == 0
                    4 -> (xx / 3 + y / 2) % 2 == 0; 5 -> (xx * y) % 2 + (xx * y) % 3 == 0
                    6 -> ((xx * y) % 2 + (xx * y) % 3) % 2 == 0; else -> ((xx + y) % 2 + (xx * y) % 3) % 2 == 0
                }
                if (inv) m[y][xx] = !m[y][xx]
            }
            drawFormat(m, mask)
            val s = penalty(m)
            if (s < bestScore) { bestScore = s; best = m }
        }
        return best!!
    }

    private fun penalty(m: Array<BooleanArray>): Int {
        val n = m.size; var p = 0
        for (pass in 0..1) for (a in 0 until n) {
            var run = 1
            for (b in 1 until n) {
                val cur = if (pass == 0) m[a][b] else m[b][a]; val prev = if (pass == 0) m[a][b - 1] else m[b - 1][a]
                if (cur == prev) { run++; if (run == 5) p += 3 else if (run > 5) p++ } else run = 1
            }
        }
        for (y in 0 until n - 1) for (x in 0 until n - 1) { val c = m[y][x]; if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) p += 3 }
        var dark = 0; for (r in m) for (c in r) if (c) dark++
        p += Math.abs(dark * 20 - n * n * 10) / (n * n) * 10
        return p
    }
}
