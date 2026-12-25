package de.yf.paint

import java.io.File
import java.text.Collator
import java.util.Locale

// The gallery's listing: which pictures there are, how they are sorted, searched and grouped into stacks.
// A stack is a plain name in <id>.stack next to the picture (like <id>.name), so moving a picture into a stack never
// rewrites the picture. A stack exists while one of its pictures does.

const val STACK_NAME_MAX = 60

enum class GallerySort(val key: String, val label: String) {
    MODIFIED("modified", "Zuletzt geändert"),
    CREATED("created", "Erstellt"),
    NAME("name", "Name"),
    SIZE("size", "Dateigröße");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: MODIFIED
    }
}

// id is the creation time in ms; size is the .yfpaint file's size in bytes.
data class GalleryPicture(val id: String, val name: String?, val stack: String?, val modified: Long, val size: Long) {
    val created get() = id.toLongOrNull() ?: modified
}

sealed interface GalleryEntry {
    data class Picture(val picture: GalleryPicture) : GalleryEntry
    data class Stack(val name: String, val pictures: List<GalleryPicture>) : GalleryEntry
}

fun stackFile(picturesDir: File, id: String) = File(picturesDir, "$id.stack")

// Pictures hidden as <id>.yfpaint.defekt get their name back, or the next free id where a new picture took theirs.
fun unhideBroken(picturesDir: File) {
    for (f in picturesDir.listFiles { f -> f.name.endsWith(".yfpaint.defekt") }.orEmpty()) {
        var id = f.name.removeSuffix(".yfpaint.defekt").toLongOrNull() ?: continue
        while (File(picturesDir, "$id.yfpaint").exists()) id++
        f.renameTo(File(picturesDir, "$id.yfpaint"))
    }
}

fun cleanStackName(name: String?) = name?.trim()?.replace(Regex("\\s+"), " ")?.take(STACK_NAME_MAX)?.ifEmpty { null }

fun stackOf(picturesDir: File, id: String): String? =
    cleanStackName(runCatching { stackFile(picturesDir, id).readText() }.getOrNull())

// null or blank takes the picture out of its stack.
fun setStack(picturesDir: File, id: String, stack: String?) {
    val clean = cleanStackName(stack)
    val file = stackFile(picturesDir, id)
    if (clean == null) file.delete() else file.writeText(clean)
}

// Renames a stack (or, with a name another stack has, merges it into that one). Returns the pictures moved.
fun renameStack(picturesDir: File, from: String, to: String): Int {
    val target = cleanStackName(to) ?: return 0
    var n = 0
    for (f in picturesDir.listFiles { f -> f.name.endsWith(".stack") }.orEmpty()) {
        val id = f.nameWithoutExtension
        if (stackOf(picturesDir, id) == from && File(picturesDir, "$id.yfpaint").exists()) {
            f.writeText(target)
            n++
        }
    }
    return n
}

// Takes every picture out of the stack; the pictures stay in the gallery.
fun dissolveStack(picturesDir: File, stack: String): Int {
    var n = 0
    for (f in picturesDir.listFiles { f -> f.name.endsWith(".stack") }.orEmpty()) {
        if (stackOf(picturesDir, f.nameWithoutExtension) == stack) {
            f.delete()
            n++
        }
    }
    return n
}

// The stack files whose picture is gone (deleted outside the app, or a crash between moves) are left alone: they
// cost nothing and the listing only reads stacks of pictures that exist.
fun listGallery(picturesDir: File, nameOf: (String) -> String?): List<GalleryPicture> =
    picturesDir.listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty().map { f ->
        val id = f.nameWithoutExtension
        GalleryPicture(id, nameOf(id), stackOf(picturesDir, id), f.lastModified(), f.length())
    }

private val collator: Collator = Collator.getInstance(Locale.GERMANY).apply { strength = Collator.SECONDARY }

private fun pictureComparator(sort: GallerySort): Comparator<GalleryPicture> = when (sort) {
    GallerySort.MODIFIED -> compareByDescending<GalleryPicture> { it.modified }.thenByDescending { it.created }
    GallerySort.CREATED -> compareByDescending<GalleryPicture> { it.created }
    GallerySort.SIZE -> compareByDescending<GalleryPicture> { it.size }.thenByDescending { it.modified }
    // Unnamed pictures last, among them the newest first.
    GallerySort.NAME -> Comparator<GalleryPicture> { a, b ->
        when {
            a.name == null && b.name == null -> 0
            a.name == null -> 1
            b.name == null -> -1
            else -> collator.compare(a.name, b.name)
        }
    }.thenByDescending { it.modified }
}

fun sortPictures(pictures: List<GalleryPicture>, sort: GallerySort): List<GalleryPicture> = pictures.sortedWith(pictureComparator(sort))

// Case and accent insensitive: "rose" finds "Rosé" and "ROSEN".
fun matchesQuery(text: String?, query: String): Boolean {
    if (text == null) return false
    fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase(Locale.GERMANY), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "")
    val haystack = fold(text)
    return fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }.all { it in haystack }
}

// What the gallery shows.
// - Inside a stack (stack != null): that stack's pictures (whose name matches query, if any), sorted.
// - Searching (query not blank): every picture whose name or stack name matches, flat, sorted.
// - Otherwise: pictures without a stack and one entry per stack, sorted together; a stack sorts like its first
//   picture (by name: its own name), so the most recently changed stack comes first.
// pinned (the open picture) goes first when sorting by last change, as the gallery always did.
fun galleryEntries(
    pictures: List<GalleryPicture>,
    sort: GallerySort,
    query: String = "",
    stack: String? = null,
    pinned: String? = null,
): List<GalleryEntry> {
    fun pin(list: List<GalleryPicture>) =
        if (sort != GallerySort.MODIFIED || pinned == null) list
        else list.filter { it.id == pinned } + list.filter { it.id != pinned }
    if (stack != null) {
        val members = pictures.filter { it.stack == stack && (query.isBlank() || matchesQuery(it.name, query)) }
        return pin(sortPictures(members, sort)).map { GalleryEntry.Picture(it) }
    }
    if (query.isNotBlank()) {
        val hits = pictures.filter { matchesQuery(it.name, query) || matchesQuery(it.stack, query) }
        return pin(sortPictures(hits, sort)).map { GalleryEntry.Picture(it) }
    }
    val loose = pictures.filter { it.stack == null }
    val stacks = pictures.filter { it.stack != null }.groupBy { it.stack!! }
        .map { (name, members) -> GalleryEntry.Stack(name, pin(sortPictures(members, sort))) }
    // Each entry sorts by a representative picture; for name sorting a stack stands in with its own name.
    fun representative(e: GalleryEntry) = when (e) {
        is GalleryEntry.Picture -> e.picture
        is GalleryEntry.Stack -> if (sort == GallerySort.NAME) e.pictures.first().copy(name = e.name) else e.pictures.first()
    }
    val comparator = pictureComparator(sort)
    val entries = (loose.map { GalleryEntry.Picture(it) } + stacks).sortedWith { a, b -> comparator.compare(representative(a), representative(b)) }
    if (sort != GallerySort.MODIFIED || pinned == null) return entries
    val first = entries.indexOfFirst { e ->
        when (e) {
            is GalleryEntry.Picture -> e.picture.id == pinned
            is GalleryEntry.Stack -> e.pictures.any { it.id == pinned }
        }
    }
    return if (first <= 0) entries else listOf(entries[first]) + entries.filterIndexed { i, _ -> i != first }
}

// The stack names in use, for the "In Stapel" menu, sorted by name.
fun stackNames(pictures: List<GalleryPicture>): List<String> =
    pictures.mapNotNull { it.stack }.distinct().sortedWith(collator)

// "840 KB", "2,4 MB".
fun sizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
    else -> String.format(Locale.GERMANY, "%.1f MB", bytes / (1024.0 * 1024.0))
}
