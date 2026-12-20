package app.icam.camera

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID

/** A group is a directory in icam's files, not twenty unrelated MediaStore entries. */
internal class BurstStore(private val context: Context) {
    private val root = File(context.filesDir, "bursts")

    fun createId(): String = "B_${System.currentTimeMillis()}_${UUID.randomUUID()}"

    fun groups(): List<CaptureItem> = root.listFiles().orEmpty().mapNotNull { folder ->
        if (!folder.isDirectory || !validId.matches(folder.name)) return@mapNotNull null
        val shots = frames(folder.name)
        val cover = shots.firstOrNull() ?: return@mapNotNull null
        cover.copy(burstId = folder.name, burstCount = shots.size)
    }

    fun frames(id: String): List<CaptureItem> = directory(id).listFiles().orEmpty()
        .filter { it.isFile && validFrame.matches(it.name) && it.length() > 0L }
        .sortedBy(File::getName).map { frame ->
            CaptureItem(FileProvider.getUriForFile(context, context.packageName + ".media", frame),
                video = false, publicFile = false, name = frame.name)
        }

    fun save(id: String, ordinal: Int, source: File) {
        require(ordinal in 1..LIMIT)
        if (source.length() == 0L) throw IOException("Empty burst frame")
        val folder = directory(id)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Couldn't create burst folder")
        val name = "Frame_%02d.jpg".format(java.util.Locale.US, ordinal)
        val final = File(folder, name)
        if (final.exists()) throw IOException("Burst frame already saved")
        val staged = File(folder, "$name.partial")
        try {
            staged.outputStream().use { out -> source.inputStream().use { it.copyTo(out) }; out.fd.sync() }
            if (!staged.renameTo(final)) throw IOException("Couldn't finish burst frame")
        } finally { staged.delete() }
    }

    /** Called only from the positive button of the keep-selected confirmation. */
    fun keepSelected(id: String, retained: Set<String>, reviewed: Set<String>): Int {
        val before = frames(id).map { it.name }.toSet()
        if (retained.isEmpty() || before != reviewed || !before.containsAll(retained)) throw IOException("Burst selection changed")
        val folder = directory(id)
        val unwanted = before - retained
        return unwanted.count { !File(folder, it).delete() }
    }

    /** Called only after confirming the entire currently reviewed burst. Never touches another directory. */
    fun deleteGroup(id:String, reviewed:Set<String>):Int {
        val before=frames(id).map { it.name }.toSet()
        if(before.isEmpty()||before!=reviewed) throw IOException("Burst changed since review")
        val folder=directory(id)
        val remaining=before.count { !File(folder,it).delete() }
        if(remaining==0) folder.delete() // Only succeeds if nothing else is in the directory.
        return remaining
    }

    private fun directory(id: String): File {
        require(validId.matches(id))
        return File(root, id)
    }

    companion object {
        const val LIMIT = 20
        private val validId = Regex("B_[0-9]{13}_[a-f0-9-]{36}")
        private val validFrame = Regex("Frame_(0[1-9]|1[0-9]|20)\\.jpg")
    }
}
