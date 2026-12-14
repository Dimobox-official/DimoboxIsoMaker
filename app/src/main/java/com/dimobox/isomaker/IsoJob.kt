package com.dimobox.isomaker

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import java.io.BufferedOutputStream

/** Один выбранный пользователем элемент (файл или папка) — живёт, пока жив процесс. */
class Entry(val node: IsoNode, val isFolder: Boolean)

/** Состояние приложения, переживает поворот экрана и закрытие окна. */
object AppState {
    val entries = ArrayList<Entry>()
    var contentsToRoot = true
}

sealed class JobState {
    object Idle : JobState()
    data class Running(val done: Long, val total: Long, val file: String) : JobState()
    data class Done(val uri: Uri, val name: String, val bytes: Long, val shortFiles: Int) : JobState()
    data class Failed(val message: String) : JobState()
    object Cancelled : JobState()
}

object IsoJob {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<(JobState) -> Unit>()

    @Volatile var state: JobState = JobState.Idle
        private set
    @Volatile private var cancel = false

    val isRunning get() = state is JobState.Running

    fun addListener(l: (JobState) -> Unit) { listeners.add(l); l(state) }
    fun removeListener(l: (JobState) -> Unit) { listeners.remove(l) }

    private fun post(s: JobState) {
        state = s
        main.post { listeners.toList().forEach { it(s) } }
    }

    fun cancel() { cancel = true }

    fun reset() { if (!isRunning) post(JobState.Idle) }

    /** Выполняется в фоновом потоке сервиса. */
    fun run(ctx: Context, root: IsoNode, label: String, out: Uri, outName: String) {
        cancel = false
        post(JobState.Running(0, 1, ""))
        try {
            val writer = IsoWriter(root, label) { node ->
                ctx.contentResolver.openInputStream(node.uri!!) ?: error("Не удалось открыть ${node.name}")
            }
            val stream = ctx.contentResolver.openOutputStream(out, "w") ?: error("Не удалось создать файл")
            var short = 0
            BufferedOutputStream(stream, 1 shl 20).use { bos ->
                short = writer.write(bos, object : IsoWriter.Listener {
                    override fun onProgress(done: Long, total: Long, currentFile: String) =
                        post(JobState.Running(done, total, currentFile))
                    override fun isCancelled() = cancel
                })
            }
            post(JobState.Done(out, outName, writer.totalBytes, short))
        } catch (e: IsoCancelledException) {
            deleteQuietly(ctx, out)
            post(JobState.Cancelled)
        } catch (e: Throwable) {
            deleteQuietly(ctx, out)
            post(JobState.Failed(e.message ?: e.javaClass.simpleName))
        }
    }

    private fun deleteQuietly(ctx: Context, uri: Uri) {
        try { DocumentsContract.deleteDocument(ctx.contentResolver, uri) } catch (_: Exception) { }
    }
}
