package de.yf.paint

import java.io.File

const val TRASH_RETENTION_DAYS = 30
const val TRASH_DAY_MS = 86_400_000L
const val TRASH_RETENTION_MS = TRASH_RETENTION_DAYS * TRASH_DAY_MS

data class TrashedPicture(val id: String, val deletedAt: Long, val daysLeft: Int)

private val COMPANION_EXTS = listOf("png", "name", "stack")
private val COMPANION_DIRS = listOf("frames", "versions")

fun trashThumbFile(trashDir: File, id: String) = File(trashDir, "$id.png")

fun trashNameOf(trashDir: File, id: String) =
    runCatching { File(trashDir, "$id.name").readText().trim().take(100) }.getOrNull()?.ifEmpty { null }

fun trashDaysLeft(deletedAt: Long, now: Long, retentionMs: Long = TRASH_RETENTION_MS): Int {
    val remaining = (retentionMs - (now - deletedAt)).coerceAtLeast(0L)
    if (remaining == 0L) return 0
    return ((remaining + TRASH_DAY_MS - 1) / TRASH_DAY_MS).toInt().coerceIn(1, TRASH_RETENTION_DAYS)
}

private fun deletedAtOf(trashDir: File, id: String, fallback: Long): Long =
    runCatching { File(trashDir, "$id.deleted").readText().trim().toLong() }.getOrNull() ?: fallback

private fun moveEntry(src: File, dst: File): Boolean {
    if (!src.exists()) return true
    if (dst.exists()) dst.deleteRecursively()
    if (src.renameTo(dst)) return true
    val lastMod = src.lastModified()
    return try {
        val ok = src.copyRecursively(dst, overwrite = true)
        if (ok) {
            if (dst.isFile) dst.setLastModified(lastMod)
            src.deleteRecursively()
        }
        ok
    } catch (_: Throwable) {
        false
    }
}

// Moves a gallery picture and all of its companions (thumbnail, name, timelapse frames, versions) into trashDir,
// recording the deletion time in <id>.deleted. Assigns a fresh id if trashDir already holds `id` so nothing in trash
// is overwritten or inherits stale companion files. Moves .yfpaint last so the picture switches atomically.
fun movePictureToTrash(picturesDir: File, trashDir: File, id: String, now: Long = System.currentTimeMillis()): Boolean {
    val srcPicture = File(picturesDir, "$id.yfpaint")
    if (!srcPicture.exists()) return false
    trashDir.mkdirs()
    val targetId = if (!File(trashDir, "$id.yfpaint").exists()) id else {
        var candidate = now
        while (File(trashDir, "$candidate.yfpaint").exists()) candidate++
        candidate.toString()
    }
    File(trashDir, "$targetId.deleted").writeText(now.toString())
    for (ext in COMPANION_EXTS) {
        val src = File(picturesDir, "$id.$ext")
        val dst = File(trashDir, "$targetId.$ext")
        if (src.exists()) moveEntry(src, dst) else dst.delete()
    }
    for (dir in COMPANION_DIRS) {
        val src = File(picturesDir, "$id-$dir")
        val dst = File(trashDir, "$targetId-$dir")
        if (src.exists()) moveEntry(src, dst) else dst.deleteRecursively()
    }
    return moveEntry(srcPicture, File(trashDir, "$targetId.yfpaint"))
}

// Restores a trashed picture back into picturesDir. If the original id already exists in picturesDir (e.g. from a
// gallery backup restore), assigns a fresh unused numeric id so nothing is overwritten.
fun restorePictureFromTrash(picturesDir: File, trashDir: File, id: String, now: Long = System.currentTimeMillis()): String? {
    val srcPicture = File(trashDir, "$id.yfpaint")
    if (!srcPicture.exists()) return null
    picturesDir.mkdirs()
    val targetId = if (!File(picturesDir, "$id.yfpaint").exists()) id else {
        var candidate = now
        while (File(picturesDir, "$candidate.yfpaint").exists()) candidate++
        candidate.toString()
    }
    for (ext in COMPANION_EXTS) moveEntry(File(trashDir, "$id.$ext"), File(picturesDir, "$targetId.$ext"))
    for (dir in COMPANION_DIRS) moveEntry(File(trashDir, "$id-$dir"), File(picturesDir, "$targetId-$dir"))
    if (!moveEntry(srcPicture, File(picturesDir, "$targetId.yfpaint"))) return null
    File(trashDir, "$id.deleted").delete()
    return targetId
}

fun deleteTrashedPicture(trashDir: File, id: String) {
    File(trashDir, "$id.yfpaint").delete()
    File(trashDir, "$id.deleted").delete()
    for (ext in COMPANION_EXTS) File(trashDir, "$id.$ext").delete()
    for (dir in COMPANION_DIRS) File(trashDir, "$id-$dir").deleteRecursively()
}

fun emptyTrash(trashDir: File): Int {
    if (!trashDir.exists()) return 0
    val count = trashDir.listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty().size
    trashDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
    return count
}

// Lists non-expired pictures in trashDir, most recently deleted first.
fun listTrash(trashDir: File, now: Long = System.currentTimeMillis(), retentionMs: Long = TRASH_RETENTION_MS): List<TrashedPicture> {
    if (!trashDir.exists()) return emptyList()
    return trashDir.listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty().mapNotNull { f ->
        val id = f.nameWithoutExtension
        val deletedAt = deletedAtOf(trashDir, id, f.lastModified())
        if (now - deletedAt >= retentionMs) return@mapNotNull null
        TrashedPicture(id, deletedAt, trashDaysLeft(deletedAt, now, retentionMs))
    }.sortedByDescending { it.deletedAt }
}

// Permanently deletes trashed pictures whose retention period has elapsed.
fun purgeExpiredTrash(trashDir: File, now: Long = System.currentTimeMillis(), retentionMs: Long = TRASH_RETENTION_MS): Int {
    if (!trashDir.exists()) return 0
    var purged = 0
    for (f in trashDir.listFiles { it.name.endsWith(".yfpaint") }.orEmpty()) {
        val id = f.nameWithoutExtension
        val deletedAt = deletedAtOf(trashDir, id, f.lastModified())
        if (now - deletedAt >= retentionMs) {
            deleteTrashedPicture(trashDir, id)
            purged++
        }
    }
    return purged
}
