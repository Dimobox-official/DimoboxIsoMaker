package com.dimobox.isomaker

import android.net.Uri
import java.io.InputStream
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.Calendar
import java.util.IdentityHashMap
import java.util.Locale
import java.util.TimeZone
import kotlin.math.min

/** Узел дерева будущего образа: файл (uri + размер) или папка (children). */
class IsoNode(var name: String, val isDir: Boolean, val uri: Uri? = null, val size: Long = 0) {
    val children = ArrayList<IsoNode>()

    fun deepCopy(): IsoNode {
        val n = IsoNode(name, isDir, uri, size)
        children.forEach { n.children.add(it.deepCopy()) }
        return n
    }

    val totalSize: Long get() = if (isDir) children.sumOf { it.totalSize } else size
    val fileCount: Int get() = if (isDir) children.sumOf { it.fileCount } else 1

    /** Добавляет потомка; одноимённые папки сливаются в одну. */
    fun addMerged(child: IsoNode) {
        if (child.isDir) {
            val same = children.firstOrNull { it.isDir && it.name.equals(child.name, ignoreCase = true) }
            if (same != null) {
                child.children.forEach { same.addMerged(it) }
                return
            }
        }
        children.add(child)
    }
}

class IsoCancelledException : Exception("cancelled")

/**
 * Генератор образа ISO 9660 (Level 2 имена + многоэкстентные файлы > 4 ГБ)
 * с расширением Joliet (длинные имена, кириллица). Пишет потоково, без временных файлов.
 */
class IsoWriter(
    private val root: IsoNode,
    volumeLabel: String,
    private val open: (IsoNode) -> InputStream,
) {
    interface Listener {
        fun onProgress(done: Long, total: Long, currentFile: String)
        fun isCancelled(): Boolean
    }

    companion object {
        const val S = 2048
        const val MAX_EXTENT = 0xFFFFF800L
        private const val JOLIET_MAX = 103

        /** Метка для ISO 9660: d-символы, без хвостов из «_» (кириллица → только в Joliet-метке). */
        fun primaryLabel(s: String): String =
            dchars(s).replace(Regex("_+"), "_").trim('_').take(32).ifEmpty { "DIMOBOX" }

        private fun dchars(s: String): String = buildString {
            for (ch in s.uppercase(Locale.ROOT)) {
                append(if (ch in 'A'..'Z' || ch in '0'..'9' || ch == '_') ch else '_')
            }
        }

        private fun jclean(s: String): String = buildString {
            for (ch in s) {
                append(
                    if (ch.code < 0x20 || ch in "*/:;?\\" || Character.isSurrogate(ch)) '_' else ch
                )
            }
        }
    }

    private val labelPrimary = primaryLabel(volumeLabel)
    private val labelJoliet = jclean(volumeLabel.trim()).take(16).ifEmpty { "Dimobox" }

    private class Tree(val joliet: Boolean) {
        val ids = IdentityHashMap<IsoNode, ByteArray>()
        val sorted = IdentityHashMap<IsoNode, List<IsoNode>>()
        val dirs = ArrayList<IsoNode>()
        val dirNum = IdentityHashMap<IsoNode, Int>()
        val parentOf = IdentityHashMap<IsoNode, IsoNode>()
        val dirLba = IdentityHashMap<IsoNode, Long>()
        val dirSize = IdentityHashMap<IsoNode, Long>()
        var ptSize = 0
        var ptL = 0L
        var ptM = 0L
    }

    private val primary = Tree(false)
    private val joliet = Tree(true)
    private val fileLba = IdentityHashMap<IsoNode, Long>()
    private val fileOrder = ArrayList<IsoNode>()
    var totalSectors = 0L
        private set

    val totalBytes: Long get() = totalSectors * S

    init {
        buildTree(primary)
        buildTree(joliet)
        layout()
    }

    // ---------------- имена ----------------

    private fun primaryNames(children: List<IsoNode>): Map<IsoNode, ByteArray> {
        val used = HashSet<String>()
        val res = IdentityHashMap<IsoNode, ByteArray>()
        for (c in children) {
            val id: String
            if (c.isDir) {
                val base = dchars(c.name).take(31).ifEmpty { "_" }
                var cand = base
                var i = 1
                while (!used.add(cand)) {
                    val suf = "_$i"; i++
                    cand = base.take(31 - suf.length) + suf
                }
                id = cand
            } else {
                val dot = c.name.lastIndexOf('.')
                val rawBase = if (dot > 0) c.name.substring(0, dot) else c.name
                val rawExt = if (dot > 0) c.name.substring(dot + 1) else ""
                val ext = dchars(rawExt).take(8)
                val maxBase = 29 - ext.length
                val base = dchars(rawBase).take(maxBase).ifEmpty { "_" }
                var cand = "$base.$ext"
                var i = 1
                while (!used.add(cand)) {
                    val suf = "_$i"; i++
                    cand = base.take(maxBase - suf.length) + suf + "." + ext
                }
                id = "$cand;1"
            }
            res[c] = id.toByteArray(Charsets.US_ASCII)
        }
        return res
    }

    private fun jolietNames(children: List<IsoNode>): Map<IsoNode, ByteArray> {
        val used = HashSet<String>()
        val res = IdentityHashMap<IsoNode, ByteArray>()
        for (c in children) {
            val clean = jclean(c.name).ifEmpty { "_" }
            val dot = if (c.isDir) -1 else clean.lastIndexOf('.')
            val base0 = if (dot > 0) clean.substring(0, dot) else clean
            val ext0 = if (dot > 0) clean.substring(dot) else ""   // с точкой
            val ext = if (ext0.length > 20) "" else ext0
            val base = if (ext.isEmpty() && ext0.isNotEmpty()) clean else base0
            fun make(suf: String) = base.take(JOLIET_MAX - ext.length - suf.length) + suf + ext
            var cand = make("")
            var i = 1
            while (!used.add(cand.lowercase(Locale.ROOT))) {
                cand = make(" ($i)"); i++
            }
            res[c] = cand.toByteArray(Charsets.UTF_16BE)
        }
        return res
    }

    private fun cmp(a: ByteArray, b: ByteArray): Int {
        val n = min(a.size, b.size)
        for (i in 0 until n) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    private fun buildTree(t: Tree) {
        val queue = ArrayDeque<IsoNode>()
        queue.add(root)
        t.parentOf[root] = root
        while (queue.isNotEmpty()) {
            val d = queue.poll()!!
            t.dirs.add(d)
            t.dirNum[d] = t.dirs.size
            val names = if (t.joliet) jolietNames(d.children) else primaryNames(d.children)
            t.ids.putAll(names)
            val sorted = d.children.sortedWith { a, b -> cmp(names[a]!!, names[b]!!) }
            t.sorted[d] = sorted
            for (c in sorted) if (c.isDir) {
                t.parentOf[c] = d
                queue.add(c)
            }
        }
        var size = 0
        for (d in t.dirs) {
            val l = if (d === root) 1 else t.ids[d]!!.size
            size += 8 + l + (l and 1)
        }
        t.ptSize = size
        for (d in t.dirs) t.dirSize[d] = dirBytes(t, d)
    }

    // ---------------- раскладка ----------------

    private fun recLen(idLen: Int) = 33 + idLen + (if (idLen % 2 == 0) 1 else 0)
    private fun extents(size: Long) = maxOf(1L, (size + MAX_EXTENT - 1) / MAX_EXTENT).toInt()
    private fun secs(bytes: Long) = (bytes + S - 1) / S

    private fun dirBytes(t: Tree, d: IsoNode): Long {
        var off = 0L
        fun add(r: Int) {
            if (off % S + r > S) off = (off / S + 1) * S
            off += r
        }
        add(34); add(34)
        for (c in t.sorted[d]!!) {
            val r = recLen(t.ids[c]!!.size)
            repeat(if (c.isDir) 1 else extents(c.size)) { add(r) }
        }
        return secs(off) * S
    }

    private fun layout() {
        var lba = 19L // 0-15 system area, 16 PVD, 17 Joliet SVD, 18 terminator
        for (t in listOf(primary, joliet)) {
            t.ptL = lba; lba += secs(t.ptSize.toLong())
            t.ptM = lba; lba += secs(t.ptSize.toLong())
        }
        for (t in listOf(primary, joliet)) for (d in t.dirs) {
            t.dirLba[d] = lba
            lba += t.dirSize[d]!! / S
        }
        // файлы — в порядке обхода дерева (лучшая локальность чтения)
        fun walk(d: IsoNode) {
            for (c in primary.sorted[d]!!) if (!c.isDir) fileOrder.add(c)
            for (c in primary.sorted[d]!!) if (c.isDir) walk(c)
        }
        walk(root)
        for (f in fileOrder) {
            fileLba[f] = lba
            lba += secs(f.size)
        }
        totalSectors = lba
    }

    // ---------------- байты ----------------

    private fun le16(b: ByteArray, o: Int, v: Int) { b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte() }
    private fun be16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }
    private fun le32(b: ByteArray, o: Int, v: Long) { for (i in 0..3) b[o + i] = (v shr (8 * i)).toByte() }
    private fun be32(b: ByteArray, o: Int, v: Long) { for (i in 0..3) b[o + 3 - i] = (v shr (8 * i)).toByte() }
    private fun both16(b: ByteArray, o: Int, v: Int) { le16(b, o, v); be16(b, o + 2, v) }
    private fun both32(b: ByteArray, o: Int, v: Long) { le32(b, o, v); be32(b, o + 4, v) }

    private val now: Calendar = Calendar.getInstance()
    private val tzQuarters: Int = TimeZone.getDefault().getOffset(now.timeInMillis) / (15 * 60 * 1000)

    private fun date7(b: ByteArray, o: Int) {
        b[o] = (now.get(Calendar.YEAR) - 1900).toByte()
        b[o + 1] = (now.get(Calendar.MONTH) + 1).toByte()
        b[o + 2] = now.get(Calendar.DAY_OF_MONTH).toByte()
        b[o + 3] = now.get(Calendar.HOUR_OF_DAY).toByte()
        b[o + 4] = now.get(Calendar.MINUTE).toByte()
        b[o + 5] = now.get(Calendar.SECOND).toByte()
        b[o + 6] = tzQuarters.toByte()
    }

    private fun date17(b: ByteArray, o: Int, empty: Boolean) {
        val s = if (empty) "0000000000000000" else String.format(
            Locale.ROOT, "%04d%02d%02d%02d%02d%02d00",
            now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH),
            now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), now.get(Calendar.SECOND)
        )
        s.toByteArray(Charsets.US_ASCII).copyInto(b, o)
        b[o + 16] = if (empty) 0 else tzQuarters.toByte()
    }

    private fun record(lba: Long, len: Long, flags: Int, id: ByteArray): ByteArray {
        val l = recLen(id.size)
        val b = ByteArray(l)
        b[0] = l.toByte()
        both32(b, 2, lba)
        both32(b, 10, len)
        date7(b, 18)
        b[25] = flags.toByte()
        both16(b, 28, 1)
        b[32] = id.size.toByte()
        id.copyInto(b, 33)
        return b
    }

    private fun dirBlock(t: Tree, d: IsoNode): ByteArray {
        val buf = ByteArray(t.dirSize[d]!!.toInt())
        var off = 0
        fun put(r: ByteArray) {
            if (off % S + r.size > S) off = (off / S + 1) * S
            r.copyInto(buf, off)
            off += r.size
        }
        val parent = t.parentOf[d]!!
        put(record(t.dirLba[d]!!, t.dirSize[d]!!, 2, byteArrayOf(0)))
        put(record(t.dirLba[parent]!!, t.dirSize[parent]!!, 2, byteArrayOf(1)))
        for (c in t.sorted[d]!!) {
            val id = t.ids[c]!!
            if (c.isDir) {
                put(record(t.dirLba[c]!!, t.dirSize[c]!!, 2, id))
            } else {
                val n = extents(c.size)
                var lba = fileLba[c]!!
                var rest = c.size
                for (i in 0 until n) {
                    val len = min(rest, MAX_EXTENT)
                    put(record(lba, len, if (i < n - 1) 0x80 else 0, id))
                    lba += len / S
                    rest -= len
                }
            }
        }
        return buf
    }

    private fun pathTable(t: Tree, bigEndian: Boolean): ByteArray {
        val b = ByteArray(t.ptSize)
        var o = 0
        for (d in t.dirs) {
            val id = if (d === root) byteArrayOf(0) else t.ids[d]!!
            b[o] = id.size.toByte()
            val lba = t.dirLba[d]!!
            val pn = t.dirNum[t.parentOf[d]!!]!!
            if (bigEndian) { be32(b, o + 2, lba); be16(b, o + 6, pn) } else { le32(b, o + 2, lba); le16(b, o + 6, pn) }
            id.copyInto(b, o + 8)
            o += 8 + id.size + (id.size and 1)
        }
        return b
    }

    private fun fillA(b: ByteArray, o: Int, len: Int, s: String) {
        for (i in 0 until len) b[o + i] = if (i < s.length) s[i].code.toByte() else 0x20
    }

    private fun fillJ(b: ByteArray, o: Int, len: Int, s: String) {
        var i = 0
        while (i + 1 < len) {
            val ch = if (i / 2 < s.length) s[i / 2].code else 0x20
            b[o + i] = (ch shr 8).toByte(); b[o + i + 1] = ch.toByte()
            i += 2
        }
        if (i < len) b[o + i] = 0
    }

    private fun volumeDescriptor(t: Tree): ByteArray {
        val b = ByteArray(S)
        b[0] = if (t.joliet) 2 else 1
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(b, 1)
        b[6] = 1
        val fill: (Int, Int, String) -> Unit = if (t.joliet) { o, l, s -> fillJ(b, o, l, s) } else { o, l, s -> fillA(b, o, l, s) }
        val label = if (t.joliet) labelJoliet else labelPrimary
        fill(8, 32, "ANDROID")
        fill(40, 32, label)
        both32(b, 80, totalSectors)
        if (t.joliet) { b[88] = 0x25; b[89] = 0x2F; b[90] = 0x45 } // UCS-2 Level 3
        both16(b, 120, 1)
        both16(b, 124, 1)
        both16(b, 128, S)
        both32(b, 132, t.ptSize.toLong())
        le32(b, 140, t.ptL)
        be32(b, 148, t.ptM)
        record(t.dirLba[root]!!, t.dirSize[root]!!, 2, byteArrayOf(0)).copyInto(b, 156)
        fill(190, 128, if (t.joliet) label else labelPrimary)
        fill(318, 128, "DIMOBOX")
        fill(446, 128, "DIMOBOX ISO MAKER")
        fill(574, 128, "DIMOBOX ISO MAKER (T.ME/DIMOBOX_OFFICIAL)")
        fill(702, 37, ""); fill(739, 37, ""); fill(776, 37, "")
        date17(b, 813, false)
        date17(b, 830, false)
        date17(b, 847, true)
        date17(b, 864, true)
        b[881] = 1
        return b
    }

    private class CountingOut(private val out: OutputStream) {
        var pos = 0L
            private set
        private val zeros = ByteArray(S)
        fun write(b: ByteArray, off: Int = 0, len: Int = b.size) { out.write(b, off, len); pos += len }
        fun zeros(n: Long) {
            var r = n
            while (r > 0) { val k = min(r, S.toLong()).toInt(); write(zeros, 0, k); r -= k }
        }
        fun padSector() { val r = pos % S; if (r != 0L) zeros(S - r) }
        fun expect(lba: Long) {
            check(pos == lba * S) { "ISO layout mismatch: at ${pos / S}, expected $lba" }
        }
    }

    /** Пишет весь образ в [output]. Возвращает число файлов, которые прочитались не полностью. */
    fun write(output: OutputStream, listener: Listener): Int {
        val out = CountingOut(output)
        val total = totalBytes
        out.zeros(16L * S)
        out.write(volumeDescriptor(primary))
        out.write(volumeDescriptor(joliet))
        val term = ByteArray(S)
        term[0] = 0xFF.toByte(); "CD001".toByteArray(Charsets.US_ASCII).copyInto(term, 1); term[6] = 1
        out.write(term)
        for (t in listOf(primary, joliet)) {
            out.expect(t.ptL); out.write(pathTable(t, false)); out.padSector()
            out.expect(t.ptM); out.write(pathTable(t, true)); out.padSector()
        }
        for (t in listOf(primary, joliet)) for (d in t.dirs) {
            out.expect(t.dirLba[d]!!)
            out.write(dirBlock(t, d))
        }
        val buf = ByteArray(1 shl 20)
        var short = 0
        var lastReport = 0L
        for (f in fileOrder) {
            if (listener.isCancelled()) throw IsoCancelledException()
            out.expect(fileLba[f]!!)
            var rest = f.size
            if (rest > 0) {
                open(f).use { inp ->
                    while (rest > 0) {
                        val n = inp.read(buf, 0, min(buf.size.toLong(), rest).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n)
                        rest -= n
                        if (out.pos - lastReport >= (4 shl 20)) {
                            lastReport = out.pos
                            listener.onProgress(out.pos, total, f.name)
                            if (listener.isCancelled()) throw IsoCancelledException()
                        }
                    }
                }
            }
            if (rest > 0) { short++; out.zeros(rest) } // файл стал короче, чем был при сканировании
            out.padSector()
        }
        out.expect(totalSectors)
        listener.onProgress(total, total, "")
        return short
    }
}
