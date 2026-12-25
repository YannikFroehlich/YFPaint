package de.yf.paint

import android.app.Dialog
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import de.yf.paint.MainActivity.ImageType
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.roundToInt

// Sharing, exporting, opening files, timelapse, library and backup.

// The picture's name as a file name, without extension.
internal fun MainActivity.fileName() = (nameOf(currentId) ?: "Zeichnung").replace(Regex("[^\\p{L}\\p{N} _-]"), "_").take(60)

// The picture as PNG to another app (chat, mail, Drive) through the share sheet. The file lies in the cache and is
// handed out by FileProvider (androidx.core, which graphics-core brings along); sharing the same name again
// replaces it.
internal fun MainActivity.sharePicture() {
    val bitmap = paintView.export()
    val name = fileName()
    thread {
        val result = runCatching {
            val file = File(File(cacheDir, "share").apply { mkdirs() }, "$name.png")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            FileProvider.getUriForFile(this, "$packageName.share", file)
        }
        bitmap.recycle()
        runOnUiThread {
            result.onSuccess { uri ->
                // ClipData carries the read grant through the chooser and gives the share sheet its preview.
                val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(name, uri)
                startActivity(Intent.createChooser(send, null))
            }.onFailure { note("Teilen fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", long = true) }
        }
    }
}

internal fun MainActivity.requestBackup() {
    val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.GERMANY).format(java.util.Date())
    startActivityForResult(
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
            .putExtra(Intent.EXTRA_TITLE, "YFPaint-Galerie-$date.zip"),
        REQ_BACKUP,
    )
}

// Own brushes, palettes and gradients as a file (Library), for another device. before: e.g. closes the gallery.
internal fun MainActivity.libraryTiles(before: () -> Unit) = listOf(
    Tile("Exportieren", R.drawable.ic_upload) {
        before()
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.GERMANY).format(java.util.Date())
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "YFPaint-Pinsel-$date.json"),
            REQ_LIB_EXPORT,
        )
    },
    Tile("Importieren", R.drawable.ic_archive_restore) {
        before()
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
            REQ_LIB_IMPORT,
        )
    },
)

internal fun MainActivity.currentLibrary() = Library(
    customBrushes.toList(),
    palettes.map { NamedPalette(it.name, it.colors.toMutableList()) },
    customGradients.toList(),
)

// Adds what a library brings and isn't here yet (mergeByName) and says what came in. UI thread.
internal fun MainActivity.mergeLibrary(lib: Library): String {
    val brushes = mergeByName(customBrushes, lib.brushes, { it.name }, { a, b -> a.copy(name = "") == b.copy(name = "") },
        { b, n -> b.copy(name = n) }, Brushes.presets.map { it.name }.toSet())
    val pals = mergeByName(palettes, lib.palettes, { it.name }, { a, b -> a.colors == b.colors },
        { p, n -> NamedPalette(n, p.colors.toMutableList()) })
    val grads = mergeByName(customGradients, lib.gradients, { it.name }, { a, b -> a.spec.normalized == b.spec.normalized },
        { g, n -> g.copy(name = n) }, Gradients.PRESETS.map { it.name }.toSet())
    if (brushes.isNotEmpty()) { customBrushes += brushes; storeCustomBrushes() }
    if (pals.isNotEmpty()) { palettes += pals; storePalette() }
    if (grads.isNotEmpty()) { customGradients += grads; storeGradients() }
    val parts = listOfNotNull(
        brushes.size.takeIf { it > 0 }?.let { "$it Pinsel" },
        pals.size.takeIf { it > 0 }?.let { if (it == 1) "1 Palette" else "$it Paletten" },
        grads.size.takeIf { it > 0 }?.let { if (it == 1) "1 Verlauf" else "$it Verläufe" },
    )
    return if (parts.isEmpty()) "Pinsel und Paletten: nichts Neues" else "Neu: " + parts.joinToString(", ")
}

internal fun MainActivity.exportLibrary(uri: Uri) {
    val text = currentLibrary().encode()
    background("Pinsel und Paletten exportiert", "Exportieren fehlgeschlagen") {
        contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("Datei nicht beschreibbar")
    }
}

internal fun MainActivity.importLibrary(uri: Uri) {
    thread {
        val lib = runCatching {
            val bytes = contentResolver.openInputStream(uri)?.use { readLimited(it, Library.MAX_BYTES) } ?: error("Datei nicht lesbar")
            Library.decode(String(bytes))
        }
        runOnUiThread {
            lib.onSuccess { note(mergeLibrary(it), long = true) }
                .onFailure { note("Importieren fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", long = true) }
        }
    }
}

// The rest of input, at most max bytes (else it throws): for small untrusted files.
internal fun MainActivity.readLimited(input: java.io.InputStream, max: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(1 shl 16)
    var total = 0L
    while (true) {
        val r = input.read(buf)
        if (r < 0) break
        total += r
        require(total <= max) { "Datei ist zu groß" }
        out.write(buf, 0, r)
    }
    return out.toByteArray()
}

internal fun MainActivity.requestRestore() = startActivityForResult(
    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
    REQ_RESTORE,
)

// The whole gallery (pictures, thumbnails, timelapse frames) as one ZIP. Runs on the save queue, after the
// current picture's save, so the backup has its latest state.
internal fun MainActivity.backupGallery(uri: Uri) {
    saveAutosave()
    val library = currentLibrary().takeIf { !it.isEmpty }?.encode()
    autosaveQueue.execute {
        val message = try {
            var n = 0
            contentResolver.openOutputStream(uri, "wt")?.use { out ->
                java.util.zip.ZipOutputStream(out.buffered()).use { zip ->
                    // The files are PNG/JPEG/zip already; stronger compression only costs time.
                    zip.setLevel(1)
                    if (library != null) {
                        zip.putNextEntry(java.util.zip.ZipEntry(Library.LIBRARY_ENTRY))
                        zip.write(library.toByteArray())
                        zip.closeEntry()
                    }
                    for (f in picturesDir.walkTopDown()) {
                        val name = f.relativeTo(picturesDir).invariantSeparatorsPath
                        if (!f.isFile || !BACKUP_NAME.matches(name)) continue
                        if (name.endsWith(".yfpaint")) n++
                        zip.putNextEntry(java.util.zip.ZipEntry(name))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                    // Text layers name their font file; without it the text would come back in another font.
                    for (f in fontsDir.listFiles { f -> isFontFile(f.name) }.orEmpty()) {
                        zip.putNextEntry(java.util.zip.ZipEntry("$FONT_DIR/${f.name}"))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            } ?: error("Datei nicht beschreibbar")
            "Galerie gesichert: ${pictures(n)}"
        } catch (e: Throwable) {
            "Sichern fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
        }
        runOnUiThread { note(message, long = true) }
    }
}

// Adds the pictures of a backup ZIP to the gallery. Pictures that are already here (same id, e.g. the backup
// of this tablet) are skipped, so nothing in the gallery is overwritten. The ZIP is untrusted: only gallery
// file names are written, each through a temp file, each below MAX_BACKUP_ENTRY.
internal fun MainActivity.restoreGallery(uri: Uri) {
    autosaveQueue.execute {
        var library: Library? = null
        val message = try {
            val existing = picturesDir.listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty()
                .map { it.nameWithoutExtension }.toSet()
            var added = 0
            var skipped = 0
            contentResolver.openInputStream(uri)?.use { input ->
                java.util.zip.ZipInputStream(input.buffered()).use { zip ->
                    for (e in generateSequence { zip.nextEntry }) {
                        val name = e.name
                        if (name == Library.LIBRARY_ENTRY) {
                            // Broken or too large: the pictures still come back.
                            library = runCatching { Library.decode(String(readLimited(zip, Library.MAX_BYTES))) }.getOrNull()
                            continue
                        }
                        if (name.startsWith("$FONT_DIR/")) {
                            // A font that is here already stays; a broken one is skipped, the pictures still come back.
                            val font = name.removePrefix("$FONT_DIR/")
                            val dest = File(fontsDir, font)
                            if (isFontFile(font) && !dest.exists()) runCatching { keepFont(readLimited(zip, MAX_FONT_BYTES), dest) }
                            continue
                        }
                        if (e.isDirectory || !BACKUP_NAME.matches(name)) continue
                        val isPicture = name.endsWith(".yfpaint") && '/' !in name // not its versions
                        if (name.takeWhile { it.isDigit() } in existing) {
                            if (isPicture) skipped++
                            continue
                        }
                        val target = File(picturesDir, name)
                        target.parentFile?.mkdirs()
                        val part = File(target.path + ".part")
                        try {
                            part.outputStream().use { out ->
                                val buf = ByteArray(1 shl 16)
                                var total = 0L
                                while (true) {
                                    val r = zip.read(buf)
                                    if (r < 0) break
                                    total += r
                                    require(total <= MAX_BACKUP_ENTRY) { "$name ist zu groß" }
                                    out.write(buf, 0, r)
                                }
                            }
                        } catch (t: Throwable) {
                            part.delete()
                            throw t
                        }
                        part.renameTo(target)
                        if (isPicture) added++
                    }
                }
            } ?: error("Datei nicht lesbar")
            require(added + skipped > 0) { "keine YF-Paint-Galerie" }
            "${pictures(added)} wiederhergestellt" + if (skipped > 0) ", ${pictures(skipped)} schon vorhanden" else ""
        } catch (e: Throwable) {
            library = null
            "Wiederherstellen fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
        }
        val lib = library
        runOnUiThread {
            // Own brushes and palettes of the backup are merged like an import (nothing replaced).
            val extra = lib?.let { mergeLibrary(it).takeUnless { m -> m.endsWith("nichts Neues") } }
            note(listOfNotNull(message, extra).joinToString(" · "), long = true)
        }
    }
}

// A file from outside as a new gallery picture; the current one stays.
internal fun MainActivity.openDocument() = startActivityForResult(
    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
    REQ_OPEN,
)

internal fun MainActivity.exportMenu(anchor: View) {
    fun create(type: String, name: String, req: Int) = startActivityForResult(
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE, name),
        req,
    )
    val name = fileName()
    gridMenu(anchor, listOf(
        "Bild (in Bilder/YFPaint)" to ImageType.entries.map { t -> Tile(t.label, R.drawable.ic_image) { exportImage(t) } } +
            Tile("Mit Optionen…", R.drawable.ic_settings) { exportDialog() },
        "Mit Ebenen" to listOf(
            Tile("PSD (Photoshop)", R.drawable.ic_layers) { create("image/vnd.adobe.photoshop", "$name.psd", REQ_PSD) },
            Tile("Ebenen als PNGs (ZIP)", R.drawable.ic_archive) { create("application/zip", "$name-Ebenen.zip", REQ_ZIP) },
            Tile("Projekt (.yfpaint)", R.drawable.ic_file) { create("application/octet-stream", "$name.yfpaint", REQ_SAVE) },
        ),
        "Video (in Filme/YFPaint)" to listOf(Tile("Zeitraffer", R.drawable.ic_video) { timelapseDialog() }),
    ))
}

// paper = false: transparent where nothing is painted (JPEG can't). percent: size of the picture.
internal fun MainActivity.exportImage(t: ImageType, paper: Boolean = true, percent: Int = 100, quality: Int = JPEG_QUALITY) {
    val name = fileName()
    val full = paintView.export(paper || t == ImageType.JPEG)
    background("Gespeichert in Bilder/YFPaint", "Speichern fehlgeschlagen") {
        val b = if (percent == 100) full else {
            Bitmap.createScaledBitmap(full, scaled(full.width, percent), scaled(full.height, percent), true)
        }
        saveImage(b, name, t, quality)
    }
}

internal fun MainActivity.scaled(side: Int, percent: Int) = (side * percent / 100f).roundToInt().coerceAtLeast(1)

// Format, transparency, JPEG quality and size; kept for the next time.
internal fun MainActivity.exportDialog() {
    val pv = paintView
    var type = ImageType.entries.find { it.name == prefs.getString("exportType", null) } ?: ImageType.PNG
    var clear = prefs.getBoolean("exportClear", true)
    var quality = prefs.getInt("exportQuality", JPEG_QUALITY).coerceIn(10, 100)
    var percent = prefs.getInt("exportPercent", 100).coerceIn(10, 100)
    val gap = (12 * dp).toInt()
    val qualityLabel = uiText("", 13f, MUTED).apply { setPadding(0, gap, 0, 0) }
    val sizeLabel = uiText("", 13f, MUTED).apply { setPadding(0, gap, 0, 0) }
    fun show() {
        qualityLabel.text = "Qualität $quality %"
        sizeLabel.text = "Größe $percent % · ${scaled(pv.docW, percent)} × ${scaled(pv.docH, percent)} px"
    }
    show()
    val clearRow = switchRow("Durchsichtiger Hintergrund", clear, "Ohne die Papierfarbe") { clear = it }.apply { setPadding(0, gap, 0, 0) }
    val qualitySlider = modernSlider(max = 100, min = 10, progress = quality, label = "JPEG-Qualität") { quality = it; show() }
    fun forType() {
        val jpeg = type == ImageType.JPEG
        clearRow.visibility = if (jpeg) View.GONE else View.VISIBLE
        qualityLabel.visibility = if (jpeg) View.VISIBLE else View.GONE
        qualitySlider.visibility = qualityLabel.visibility
    }
    forType()
    cardDialog(
        title = "Bild exportieren",
        subtitle = "„${fileName()}“ in Bilder/YFPaint",
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(segmented(ImageType.entries.map { it.label }, type.ordinal) { type = ImageType.entries[it]; forType() })
            addView(clearRow)
            addView(qualityLabel)
            addView(qualitySlider)
            addView(sizeLabel)
            addView(modernSlider(max = 100, min = 10, progress = percent, label = "Größe in Prozent") { percent = it; show() })
        },
        widthDp = 380,
        okLabel = "Exportieren",
    ) {
        prefs.edit().putString("exportType", type.name).putBoolean("exportClear", clear)
            .putInt("exportQuality", quality).putInt("exportPercent", percent).apply()
        exportImage(type, paper = !clear, percent = percent, quality = quality)
        true
    }
}

internal fun MainActivity.timelapseDialog() {
    val id = currentId
    val frames = timelapseFrames(id)
    var currentIndex = frames.lastIndex.coerceAtLeast(0)
    var playing = false
    var shownBitmap: Bitmap? = null
    val handler = android.os.Handler(mainLooper)
    val preview = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = GradientDrawable().apply {
            setColor(BG)
            cornerRadius = 12 * dp
        }
        clipToOutline = true
    }
    val statusLabel = uiText("", 12f, MUTED).apply { fontFeatureSettings = "tnum" }
    val totalBytes = frames.sumOf { it.length() }
    val sizeText = when {
        totalBytes >= 1_048_576L -> "%.1f MB".format(totalBytes / 1_048_576.0)
        totalBytes >= 1024L -> "${totalBytes / 1024L} KB"
        else -> "$totalBytes B"
    }
    fun showFrame(index: Int) {
        if (frames.isEmpty()) {
            preview.setImageBitmap(null)
            statusLabel.text = "Noch keine Einzelbilder aufgenommen"
            return
        }
        val i = index.coerceIn(0, frames.lastIndex)
        currentIndex = i
        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
        val next = runCatching { BitmapFactory.decodeFile(frames[i].path, opts) }.getOrNull()
        if (next != null) {
            preview.setImageBitmap(next)
            shownBitmap?.recycle()
            shownBitmap = next
        }
        val secs = (frames.size / 30.0) + 2.0
        statusLabel.text = "Bild ${i + 1} / ${frames.size}  •  ~%.1f s  •  $sizeText".format(secs)
    }
    var scrubber: View? = null
    var updatingSlider = false
    var setScrubberProgress: (Int) -> Unit = {}
    lateinit var playBtn: TextView
    val tick = object : Runnable {
        override fun run() {
            if (!playing || frames.size < 2) return
            val next = if (currentIndex >= frames.lastIndex) 0 else currentIndex + 1
            showFrame(next)
            setScrubberProgress(next)
            handler.postDelayed(this, 80L)
        }
    }
    fun stopPlayback() {
        playing = false
        handler.removeCallbacks(tick)
        playBtn.text = "Abspielen"
    }
    fun startPlayback() {
        if (frames.size < 2) return
        if (currentIndex >= frames.lastIndex) {
            currentIndex = 0
            showFrame(0)
            setScrubberProgress(0)
        }
        playing = true
        playBtn.text = "Pause"
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 80L)
    }
    playBtn = chip(R.drawable.ic_video, "Abspielen").apply {
        isEnabled = frames.size >= 2
        alpha = if (frames.size >= 2) 1f else 0.45f
        setOnClickListener {
            if (playing) stopPlayback() else startPlayback()
        }
    }
    if (frames.size >= 2) {
        val slider = modernSlider(min = 0, max = frames.lastIndex, progress = currentIndex, label = "Zeitraffer-Vorschau") { pos ->
            if (updatingSlider) return@modernSlider
            if (playing) stopPlayback()
            showFrame(pos)
        }
        scrubber = slider
        setScrubberProgress = { pos ->
            updatingSlider = true
            slider.progress = pos
            updatingSlider = false
        }
    }
    lateinit var dlg: Dialog
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        if (frames.isNotEmpty()) {
            addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, (220 * dp).toInt()))
            addView(LinearLayout(this@timelapseDialog).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, (4 * dp).toInt())
                addView(playBtn)
                addView(statusLabel.apply { setPadding((12 * dp).toInt(), 0, 0, 0) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
            scrubber?.let { addView(it) }
        } else {
            addView(statusLabel.apply { setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt()) })
        }
        addView(switchRow("Aufnahme für dieses Bild pausieren", isTimelapsePaused(id)) { paused ->
            setTimelapsePaused(id, paused)
            note(if (paused) "Zeitraffer-Aufnahme pausiert" else "Zeitraffer-Aufnahme aktiv")
        }.apply { setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt()) })
        if (frames.size >= 2) {
            addView(LinearLayout(this@timelapseDialog).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                addView(chip(R.drawable.ic_video, "Volle Länge").apply {
                    setOnClickListener {
                        stopPlayback()
                        dlg.dismiss()
                        exportTimelapse(targetSeconds = null)
                    }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = (6 * dp).toInt() })
                addView(chip(R.drawable.ic_video, "30-Sek.-Export").apply {
                    setOnClickListener {
                        stopPlayback()
                        dlg.dismiss()
                        exportTimelapse(targetSeconds = 30)
                    }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = (6 * dp).toInt() })
            })
        }
        if (frames.isNotEmpty()) {
            addView(chip(R.drawable.ic_trash, "Aufgenommene Frames löschen ($sizeText)").apply {
                setTextColor(DANGER)
                compoundDrawableTintList = ColorStateList.valueOf(DANGER)
                setOnClickListener {
                    stopPlayback()
                    confirmCard(
                        title = "Zeitraffer-Frames löschen?",
                        message = "Alle ${frames.size} Einzelbilder ($sizeText) dieses Projekts werden entfernt. Das Bild selbst bleibt unverändert.",
                        okLabel = "Löschen",
                        danger = true,
                    ) {
                        dlg.dismiss()
                        autosaveQueue.execute {
                            frames.forEach { it.delete() }
                            runOnUiThread { note("Zeitraffer-Frames gelöscht") }
                        }
                    }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() }
            })
        }
    }
    showFrame(currentIndex)
    dlg = cardDialog(
        title = "Zeitraffer",
        body = box,
        widthDp = 460,
        okLabel = null,
        cancelLabel = "Schließen",
        onCancel = {
            stopPlayback()
            shownBitmap?.recycle()
            shownBitmap = null
        },
    )
    dlg.setOnDismissListener {
        stopPlayback()
        shownBitmap?.recycle()
        shownBitmap = null
    }
    if (frames.size >= 2) startPlayback()
}

internal fun MainActivity.exportTimelapse(targetSeconds: Int? = null) {
    val frames = timelapseFrames(currentId)
    if (frames.size < 2) {
        note("Noch kein Zeitraffer: er wird beim Malen aufgenommen", long = true)
        return
    }
    val selected = selectTimelapseFrames(frames, targetSeconds)
    val suffix = if (targetSeconds != null) " (${targetSeconds}s-Kurzfassung, ${selected.size} Bilder)" else " (${frames.size} Bilder)"
    note("Zeitraffer wird erstellt$suffix…")
    background("Zeitraffer gespeichert in Filme/YFPaint", "Video fehlgeschlagen") {
        val name = if (targetSeconds != null) "yfpaint_${targetSeconds}s_${System.currentTimeMillis()}.mp4" else "yfpaint_${System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/YFPaint")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        try {
            contentResolver.openFileDescriptor(uri, "rw")?.use { encodeTimelapse(frames, it.fileDescriptor, targetSeconds) } ?: error("Datei nicht beschreibbar")
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            contentResolver.delete(uri, null, null)
            throw e
        }
    }
}

// .yfpaint or .psd (told apart by the first bytes), as a new gallery picture.
internal fun MainActivity.openFile(uri: Uri) = background("Geöffnet als neues Bild in der Galerie", "Öffnen fehlgeschlagen") {
    val project = contentResolver.openInputStream(uri)?.use { raw ->
        val input = java.io.BufferedInputStream(raw)
        input.mark(4)
        val magic = ByteArray(4).also { input.read(it) }
        input.reset()
        if (String(magic, Charsets.ISO_8859_1) == "8BPS") readPsd(input) else readProject(input)
    } ?: error("Datei nicht lesbar")
    // The file name (without extension) becomes the picture's name in the gallery.
    val title = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
        }
    }.getOrNull()
    runOnUiThread {
        saveAutosave(leaving = true)
        val id = newId()
        setCurrent(id)
        paintView.load(project)
        paintView.onEdit()
        autosaveQueue.execute {
            runCatching { setName(id, title) }
            runOnUiThread { if (id == currentId) showTitle() }
        }
    }
}

// Pictures/YFPaint via MediaStore; needs no storage permission on Android 10+.
// JPEG has no transparency; export() already puts the paper under everything.
internal fun MainActivity.saveImage(bitmap: Bitmap, name: String, type: ImageType, quality: Int) {
    fun insert(name: String) = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "$name.${type.ext}")
        put(MediaStore.Images.Media.MIME_TYPE, type.mime)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/YFPaint")
    })
    // MediaStore numbers a name that is taken ("Drache (2).png"), but gives up after some 30 of them.
    val uri = runCatching { insert(name) }.getOrNull() ?: insert("$name ${System.currentTimeMillis()}") ?: error("MediaStore insert failed")
    try {
        val out = contentResolver.openOutputStream(uri) ?: error("cannot open output stream")
        check(out.use { bitmap.compress(type.format, if (type == ImageType.JPEG) quality else 100, it) }) { "cannot write" }
    } catch (e: Throwable) {
        contentResolver.delete(uri, null, null) // no half picture in the gallery app
        throw e
    }
}
