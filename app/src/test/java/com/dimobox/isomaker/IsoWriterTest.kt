package com.dimobox.isomaker

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.InputStream

/**
 * Собирает тестовый образ на ПК. Проверка содержимого — внешними средствами
 * (7-Zip и tools/check_iso.py), см. README.
 * Выходной файл: -Diso.out=... (по умолчанию app/build/test-iso/test.iso).
 * Большой файл > 4 ГБ (multi-extent): -Diso.big=true
 */
class IsoWriterTest {

    /** Детерминированное содержимое: байт i = (i * 31 + seed) & 0xFF. */
    private class Pattern(private val size: Long, private val seed: Int) : InputStream() {
        private var pos = 0L
        override fun read(): Int = if (pos >= size) -1 else ((pos++ * 31 + seed) and 0xFF).toInt()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= size) return -1
            val n = minOf(len.toLong(), size - pos).toInt()
            for (i in 0 until n) b[off + i] = (((pos + i) * 31 + seed) and 0xFF).toByte()
            pos += n
            return n
        }
    }

    private fun file(name: String, size: Long) = IsoNode(name, false, null, size)
    private fun dir(name: String, vararg c: IsoNode) = IsoNode(name, true).also { d -> c.forEach { d.children.add(it) } }

    @Test
    fun buildTestImage() {
        val big = System.getProperty("iso.big") == "true"
        val root = dir(
            "",
            file("SYSTEM.CNF", 60),
            file("SLUS_200.62", 1_234_567),
            file("readme.txt", 5),
            file("пустой.bin", 0),
            file("Очень длинное имя файла для проверки Joliet — с кириллицей и пробелами (v1.0).iso.txt", 3000),
            file("same name.dat", 2048),
            file("same_name.dat", 2049),
            dir(
                "PSP_GAME",
                file("PARAM.SFO", 700),
                dir("SYSDIR", file("EBOOT.BIN", 300_000), file("BOOT.BIN", 4096)),
                dir("ICON", file("ICON0.PNG", 9000)),
            ),
            dir("Игры", dir("Уровень 1", file("карта.dat", 77_777)), file("сейв.sav", 1)),
            dir("many", *Array(120) { file("file_${it.toString().padStart(3, '0')}_with_long_name.bin", (it * 97L) % 5000) }),
        )
        if (big) root.children.add(file("big_4.5GB.bin", 4_500_000_000L))

        val seeds = HashMap<IsoNode, Int>()
        var s = 1
        fun assign(n: IsoNode) { if (n.isDir) n.children.forEach { assign(it) } else seeds[n] = s++ }
        assign(root)

        val w = IsoWriter(root, "Dimobox тест") { n -> Pattern(n.size, seeds[n]!!) }
        val out = File(System.getProperty("iso.out") ?: "build/test-iso/test.iso")
        out.parentFile?.mkdirs()
        // манифест для проверки: путь \t размер \t seed
        File(out.path + ".manifest.tsv").bufferedWriter(Charsets.UTF_8).use { m ->
            fun walk(n: IsoNode, path: String) {
                for (c in n.children) {
                    val p = if (path.isEmpty()) c.name else "$path/${c.name}"
                    if (c.isDir) walk(c, p) else m.write("$p\t${c.size}\t${seeds[c]}\n")
                }
            }
            walk(root, "")
        }
        val short = out.outputStream().buffered(1 shl 20).use {
            w.write(it, object : IsoWriter.Listener {
                override fun onProgress(done: Long, total: Long, currentFile: String) {}
                override fun isCancelled() = false
            })
        }
        assertEquals(0, short)
        assertEquals(w.totalBytes, out.length())
        println("ISO: ${out.absolutePath} (${out.length()} bytes)")
    }
}
