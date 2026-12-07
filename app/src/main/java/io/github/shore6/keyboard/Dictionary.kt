package io.github.shore6.keyboard

import java.nio.ByteBuffer

/**
 * BuildDictionaryTask が生成した dict.bin / conn.bin を読む (Android 非依存)。
 * 形式の詳細は BuildDictionaryTask のコメントを参照。
 */
class Dictionary(private val dict: ByteBuffer, private val conn: ByteBuffer) {
    val readingCount: Int
    private val blockCount: Int
    private val blockSize: Int
    private val chars: CharArray
    private val blockOffPos: Int
    private val pairsPos: Int
    private val poolPos: Int
    private val recordsPos: Int

    /** 品詞 ID の数 */
    val idCount: Int
    /** 未知語・ユーザー辞書の単語に使う品詞 (名詞,一般) */
    val unknownId: Int
    /** 記号に使う品詞 (記号,一般) */
    val symbolId: Int
    private val words64: Int
    private val posFlagsPos: Int
    private val defaultsPos: Int
    private val rowBasePos: Int
    private val bitsPos: Int
    private val rankPos: Int
    private val valuesPos: Int

    init {
        require(dict.getInt(0) == 0x4D5A4432) { "bad dict.bin" }
        require(conn.getInt(0) == 0x4D5A4332) { "bad conn.bin" }
        readingCount = dict.getInt(4)
        blockCount = dict.getInt(8)
        blockSize = dict.getInt(12)
        val pairCount = dict.getInt(16)
        val poolChars = dict.getInt(20)
        val charCount = dict.getInt(24)
        chars = CharArray(charCount) { dict.getChar(32 + it * 2) }
        blockOffPos = 32 + charCount * 2
        pairsPos = blockOffPos + (blockCount + 1) * 4
        poolPos = pairsPos + pairCount * 4
        recordsPos = poolPos + poolChars * 2

        idCount = conn.getInt(4)
        words64 = conn.getInt(8)
        unknownId = conn.getInt(16)
        symbolId = conn.getInt(20)
        posFlagsPos = 24
        defaultsPos = posFlagsPos + idCount
        rowBasePos = defaultsPos + idCount * 2
        bitsPos = rowBasePos + idCount * 4
        rankPos = bitsPos + idCount * words64 * 8
        valuesPos = rankPos + idCount * words64 * 2
    }

    // ---------------------------------------------------------------- 品詞

    /** 前の単語の右 ID → 次の単語の左 ID の連接コスト */
    fun connection(rid: Int, lid: Int): Int {
        val wi = rid * words64 + (lid ushr 6)
        val word = conn.getLong(bitsPos + wi * 8)
        val bit = 1L shl (lid and 63)
        if (word and bit == 0L) return conn.getShort(defaultsPos + rid * 2).toInt()
        val idx = conn.getInt(rowBasePos + rid * 4) + (conn.getShort(rankPos + wi * 2).toInt() and 0xFFFF) +
            java.lang.Long.bitCount(word and (bit - 1))
        return conn.getShort(valuesPos + idx * 2).toInt()
    }

    /** 品詞のフラグ (POS_ATTACH: 前の文節に付く語 / POS_PREFIX: 接頭詞) */
    fun posFlags(id: Int): Int = if (id in 0 until idCount) conn.get(posFlagsPos + id).toInt() else 0

    // ---------------------------------------------------------------- 読みの検索

    /** 文字 → 読みの文字番号 (辞書の読みに使われていない文字なら -1) */
    private fun code(c: Char): Int {
        var lo = 0
        var hi = chars.size - 1
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            val v = chars[m]
            if (v < c) lo = m + 1 else if (v > c) hi = m - 1 else return m
        }
        return -1
    }

    private fun encode(s: CharSequence, start: Int, maxLen: Int): ByteArray {
        val n = minOf(maxLen, s.length - start, 255)
        var len = 0
        val out = ByteArray(n.coerceAtLeast(0))
        while (len < n) {
            val c = code(s[start + len])
            if (c < 0) break
            out[len++] = c.toByte()
        }
        return if (len == out.size) out else out.copyOf(len)
    }

    private fun blockOff(b: Int) = recordsPos + dict.getInt(blockOffPos + b * 4)

    /** レコードを順に読むためのカーソル。buf/len に現在の読み (文字番号) を持つ */
    private inner class Cursor {
        val buf = ByteArray(256)
        var len = 0
        var index = -1
        var entries = 0
        private var next = 0

        fun seekBlock(b: Int) {
            index = b * blockSize
            read(blockOff(b))
        }

        fun advance(): Boolean {
            if (index + 1 >= readingCount) {
                index = readingCount
                return false
            }
            index++
            read(next)
            return true
        }

        val valid get() = index in 0 until readingCount

        private fun read(pos: Int) {
            var p = pos
            val shared = dict.get(p++).toInt() and 0xFF
            val suffix = dict.get(p++).toInt() and 0xFF
            for (k in 0 until suffix) buf[shared + k] = dict.get(p + k)
            len = shared + suffix
            p += suffix
            entries = p
            val count = dict.get(p++).toInt() and 0xFF
            repeat(count) {
                val type = (dict.getShort(p).toInt() and 0xFFFF) ushr 14
                p += if (type == 0) 8 else 4
            }
            next = p
        }

        /** 現在の読みと key[0, klen) の比較 */
        fun compare(key: ByteArray, klen: Int): Int {
            val m = minOf(len, klen)
            for (i in 0 until m) {
                val a = buf[i].toInt() and 0xFF
                val b = key[i].toInt() and 0xFF
                if (a != b) return a - b
            }
            return len - klen
        }

        fun startsWith(key: ByteArray, klen: Int): Boolean {
            if (len < klen) return false
            for (i in 0 until klen) if (buf[i] != key[i]) return false
            return true
        }

        fun reading(): String {
            val sb = StringBuilder(len)
            for (i in 0 until len) sb.append(chars[buf[i].toInt() and 0xFF])
            return sb.toString()
        }
    }

    private fun compareHead(b: Int, key: ByteArray, klen: Int): Int {
        var p = blockOff(b) + 1 // 先頭レコードは shared = 0
        val hlen = dict.get(p++).toInt() and 0xFF
        val m = minOf(hlen, klen)
        for (i in 0 until m) {
            val a = dict.get(p + i).toInt() and 0xFF
            val c = key[i].toInt() and 0xFF
            if (a != c) return a - c
        }
        return hlen - klen
    }

    /** key[0, klen) 以上の最初の読みにカーソルを置く (無ければ valid = false) */
    private fun lowerBound(key: ByteArray, klen: Int, fromBlock: Int = 0): Cursor {
        var lo = fromBlock
        var hi = blockCount - 1
        var block = fromBlock
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            if (compareHead(m, key, klen) <= 0) {
                block = m
                lo = m + 1
            } else {
                hi = m - 1
            }
        }
        val cur = Cursor()
        cur.seekBlock(block)
        while (cur.compare(key, klen) < 0) {
            if (!cur.advance()) break
        }
        return cur
    }

    /**
     * input の start から始まる読みのうち辞書にあるものを短い順に探し、
     * 見つかるたびに onMatch(読みの長さ, エントリ列の位置) を呼ぶ。
     */
    fun commonPrefixSearch(input: CharSequence, start: Int, maxLen: Int, onMatch: (len: Int, entries: Int) -> Unit) {
        val key = encode(input, start, maxLen)
        var block = 0
        for (len in 1..key.size) {
            val cur = lowerBound(key, len, block)
            if (!cur.valid || !cur.startsWith(key, len)) break
            if (cur.len == len) onMatch(len, cur.entries)
            block = cur.index / blockSize
        }
    }

    /** prefix で始まり prefix より長い読みを辞書順に最大 limit 個 */
    fun predictiveSearch(prefix: CharSequence, limit: Int, onMatch: (reading: String, entries: Int) -> Unit) {
        val key = encode(prefix, 0, prefix.length)
        if (key.size != prefix.length || key.isEmpty()) return
        val cur = lowerBound(key, key.size)
        var count = 0
        while (cur.valid && cur.startsWith(key, key.size) && count < limit) {
            if (cur.len > key.size) {
                onMatch(cur.reading(), cur.entries)
                count++
            }
            if (!cur.advance()) break
        }
    }

    /** 読みが reading のエントリ列 (コスト順) を最大 limit 個たどる */
    fun forEachEntry(entries: Int, reading: String, limit: Int, f: (lid: Int, rid: Int, cost: Int, word: String) -> Unit) {
        var p = entries
        val count = dict.get(p++).toInt() and 0xFF
        for (i in 0 until minOf(count, limit)) {
            val a = dict.getShort(p).toInt() and 0xFFFF
            val cost = dict.getShort(p + 2).toInt()
            p += 4
            val pair = pairsPos + (a and 0x3FFF) * 4
            val lid = dict.getShort(pair).toInt()
            val rid = dict.getShort(pair + 2).toInt()
            val word = when (a ushr 14) {
                1 -> reading
                2 -> Kana.toKatakana(reading)
                else -> {
                    val w = dict.getInt(p)
                    p += 4
                    val shared = w ushr 28
                    val stemLen = (w ushr 22) and 0x3F
                    val off = w and 0x3FFFFF
                    val sb = StringBuilder(stemLen + shared)
                    for (k in 0 until stemLen) sb.append(dict.getChar(poolPos + (off + k) * 2))
                    sb.append(reading, reading.length - shared, reading.length)
                    sb.toString()
                }
            }
            f(lid, rid, cost, word)
        }
    }

    /** 読みに完全一致するエントリ列の位置 (無ければ -1) */
    fun lookup(reading: CharSequence): Int {
        val key = encode(reading, 0, reading.length)
        if (key.size != reading.length || key.isEmpty()) return -1
        val cur = lowerBound(key, key.size)
        return if (cur.valid && cur.compare(key, key.size) == 0) cur.entries else -1
    }

    companion object {
        const val POS_ATTACH = 1
        const val POS_PREFIX = 2
    }
}
