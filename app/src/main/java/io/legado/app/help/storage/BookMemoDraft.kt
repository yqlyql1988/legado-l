package io.legado.app.help.storage

import android.content.Context
import android.util.AtomicFile
import androidx.annotation.Keep
import io.legado.app.data.entities.BookMemoCardImage
import io.legado.app.utils.GSON
import io.legado.app.utils.MD5Utils
import java.io.File
import java.io.FileNotFoundException

@Keep
internal data class BookMemoDraft(
    val title: String,
    val content: String,
    val tags: String,
    val categoryId: String,
    val baseUpdatedAt: Long,
    val images: List<BookMemoCardImage> = emptyList(),
    val removed: Set<String> = emptySet(),
    val selection: String = "",
) {
    fun withSelection(text: String): BookMemoDraft {
        val addition = text.trim()
        if (addition.isEmpty() || addition == selection) return this
        return copy(
            content = if (content.isBlank()) addition else content.trimEnd() + "\n\n" + addition,
            selection = addition,
        )
    }
}

/** One new-card draft per book and one per existing card. Never part of a backup. */
internal class BookMemoDraftStore(context: Context, bookUrl: String, cardId: String) {
    private val key = if (cardId.isBlank()) "new:$bookUrl" else "edit:$cardId"
    val directory = File(context.noBackupFilesDir, "memo-drafts/" + MD5Utils.md5Encode(key))
    private val file = AtomicFile(File(directory, "draft.json"))

    fun load(): BookMemoDraft? {
        val draft = try {
            file.openRead().bufferedReader().use { GSON.fromJson(it, BookMemoDraft::class.java) }
        } catch (_: FileNotFoundException) {
            null
        }
        // A process exit can interrupt the image picker before it updates the draft.
        val keep = draft?.images.orEmpty().flatMap { listOf(it.fileName, it.thumbnailFileName) }.toSet()
        directory.listFiles()?.filter { it.extension in listOf("jpg", "png") && it.name !in keep }
            ?.forEach { it.delete() }
        return draft
    }

    fun write(draft: BookMemoDraft) {
        directory.mkdirs()
        val output = file.startWrite()
        try {
            output.write(GSON.toJson(draft).toByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    fun clear() {
        directory.deleteRecursively()
    }
}

/** Keep the staged originals for retry until Room has committed all attachment rows. */
internal fun commitMemoImages(
    staging: File,
    target: File,
    images: List<BookMemoCardImage>,
    save: () -> Unit,
) {
    val copied = mutableListOf<File>()
    try {
        if (images.isNotEmpty()) target.mkdirs()
        for (image in images) {
            for (name in listOf(image.fileName, image.thumbnailFileName)) {
                require(name.isNotBlank() && File(name).name == name)
                val destination = File(target, name)
                check(destination.createNewFile())
                copied.add(destination)
                File(staging, name).copyTo(destination, overwrite = true)
            }
        }
        save()
    } catch (e: Exception) {
        copied.forEach { it.delete() }
        throw e
    }
}
