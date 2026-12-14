package de.yf.paint

import org.json.JSONArray
import org.json.JSONObject

// The user's own brushes, palettes and gradients as one JSON file ("Pinsel & Paletten"), for export/import between
// devices and inside the gallery backup (LIBRARY_ENTRY). They otherwise live only in the "tools" prefs.
data class Library(
    val brushes: List<Brush> = emptyList(),
    val palettes: List<NamedPalette> = emptyList(),
    val gradients: List<NamedGradient> = emptyList(),
) {
    val isEmpty get() = brushes.isEmpty() && palettes.isEmpty() && gradients.isEmpty()

    fun encode(): String = JSONObject()
        .put("format", FORMAT)
        .put("version", 1)
        .put("brushes", JSONArray(brushes.map { it.toJson() }))
        .put("palettes", JSONArray(Palettes.encode(palettes)))
        .put("gradients", JSONArray(Gradients.encodeCustom(gradients)))
        .toString(1)

    companion object {
        const val FORMAT = "yfpaint-library"
        // Name of the library inside a gallery backup ZIP.
        const val LIBRARY_ENTRY = "library.json"
        // A library file is untrusted and tiny; anything larger is not one.
        const val MAX_BYTES = 4L shl 20

        // Throws on anything that is not a library file. Broken single entries are skipped.
        fun decode(json: String): Library {
            val o = JSONObject(json)
            require(o.optString("format") == FORMAT) { "keine YF-Paint-Pinseldatei" }
            val brushes = o.optJSONArray("brushes")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> runCatching { Brush.fromJson(arr.getJSONObject(i)) }.getOrNull() }
            }.orEmpty().filter { it.name.isNotBlank() }
            val palettes = o.optJSONArray("palettes")?.let { runCatching { Palettes.decode(it.toString()) }.getOrNull() }.orEmpty()
            val gradients = o.optJSONArray("gradients")?.let { runCatching { Gradients.decodeCustom(it.toString()) }.getOrNull() }.orEmpty()
            return Library(brushes, palettes, gradients)
        }
    }
}

// Which of incoming to add to existing, by name: an item whose name and content are already there is skipped (so
// importing the same file twice, or restoring the backup of this device, adds nothing, also when it had to be
// renamed the first time); one whose name is taken
// (by existing, reserved names such as the presets, or an earlier incoming item) by something else gets "Name 2",
// "Name 3", …. Pure, so the merge rules are unit-testable.
fun <T> mergeByName(
    existing: List<T>,
    incoming: List<T>,
    nameOf: (T) -> String,
    sameContent: (T, T) -> Boolean,
    rename: (T, String) -> T,
    reserved: Set<String> = emptySet(),
): List<T> {
    val taken = HashSet(reserved).apply { existing.mapTo(this, nameOf) }
    val known = existing.toMutableList()
    val added = ArrayList<T>()
    for (item in incoming) {
        val name = nameOf(item).trim()
        if (name.isEmpty()) continue
        // Also "Name 2" with the same content: an earlier import of this item that had to be renamed.
        val numbered = Regex(Regex.escape(name) + " \\d+")
        if (known.any { (nameOf(it) == name || numbered.matches(nameOf(it))) && sameContent(it, item) }) continue
        var unique = name
        var n = 2
        while (unique in taken) unique = "$name ${n++}"
        val placed = if (unique == nameOf(item)) item else rename(item, unique)
        taken += unique
        known += placed
        added += placed
    }
    return added
}
