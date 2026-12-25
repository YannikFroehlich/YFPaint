package de.yf.paint

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.SpannableString
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread

// Gallery, stacks, trash and earlier versions of a picture.

// Save queue: copies the saved picture into its versions, then drops the oldest automatic ones.
// preserve: optional version file being restored right now that must not be pruned.
internal fun MainActivity.addVersion(id: String, time: Long, name: String?, preserve: File? = null) {
    val dir = versionsDir(id).apply { mkdirs() }
    val tmp = File(dir, "$time.tmp")
    pictureFile(id).copyTo(tmp, overwrite = true)
    thumbFile(id).takeIf { it.exists() }?.copyTo(File(dir, "$time.png"), overwrite = true)
    if (name != null) File(dir, "$time.name").writeText(name.take(100))
    tmp.renameTo(File(dir, "$time.yfpaint"))
    versionList(id)
        .filter { !File(dir, "${it.nameWithoutExtension}.name").exists() }
        .drop(MAX_AUTO_VERSIONS)
        .filter { preserve == null || it.name != preserve.name }
        .forEach { deleteVersion(it) }
}

// A picture's versions, newest first.
internal fun MainActivity.versionList(id: String) = versionsDir(id).listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty()
    .sortedByDescending { it.nameWithoutExtension.toLongOrNull() ?: 0L }

internal fun MainActivity.deleteVersion(v: File) {
    for (ext in listOf("yfpaint", "png", "name")) File(v.parentFile, "${v.nameWithoutExtension}.$ext").delete()
}

// Save queue: keeps the picture's saved state as a version unless the newest version was made after the
// last save (so it is that state), so restoring an older version never loses the current one.
// (Comparing bytes doesn't work: every save writes new zip timestamps.)
internal fun MainActivity.keepCurrentAsVersion(id: String, preserve: File? = null) {
    val file = pictureFile(id)
    if (!file.exists()) return
    val newest = versionList(id).firstOrNull()
    if (newest != null && newest.lastModified() >= file.lastModified()) return
    addVersion(id, System.currentTimeMillis(), null, preserve)
}

// Versions of a gallery picture: tap one to restore it (the current state becomes a version first, so this
// can be undone) or to open it as a new picture.
internal fun MainActivity.versionsDialog(id: String) {
    val versions = versionList(id)
    val format = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY)
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    lateinit var dialog: Dialog
    fun reopen() = autosaveQueue.execute { runOnUiThread { if (!isFinishing && !isDestroyed) versionsDialog(id) } }
    for (v in versions) {
        val time = v.nameWithoutExtension.toLongOrNull() ?: 0L
        val nameFile = File(v.parentFile, "${v.nameWithoutExtension}.name")
        val name = runCatching { nameFile.readText().trim() }.getOrNull()?.ifEmpty { null }
        list.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            addView(ImageView(this@versionsDialog).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(BitmapFactory.decodeFile(File(v.parentFile, "${v.nameWithoutExtension}.png").path))
            }, LinearLayout.LayoutParams((120 * dp).toInt(), (90 * dp).toInt()))
            addView(TextView(this@versionsDialog).apply {
                text = format.format(java.util.Date(time)) + "\n" +
                    (name ?: "Automatisch") + " · " + "%.1f MB".format(java.util.Locale.GERMANY, v.length() / 1e6)
                setPadding((16 * dp).toInt(), 0, 0, 0)
            })
            setOnClickListener { row ->
                gridMenu(row, listOf("Version" to listOf(
                    Tile("Wieder\u00ADherstellen", R.drawable.ic_history) {
                        dialog.dismiss()
                        restoreVersion(id, v)
                    },
                    Tile("Als neues Bild öffnen", R.drawable.ic_file_plus) {
                        dialog.dismiss()
                        val copy = newId()
                        val title = (nameOf(id) ?: "Ohne Namen") + " (" + format.format(java.util.Date(time)) + ")"
                        autosaveQueue.execute {
                            val ok = runCatching {
                                v.copyTo(pictureFile(copy))
                                File(v.parentFile, "${v.nameWithoutExtension}.png").takeIf { it.exists() }?.copyTo(thumbFile(copy))
                                setName(copy, title)
                            }.isSuccess
                            runOnUiThread { if (ok) openPicture(copy) }
                        }
                    },
                    Tile(if (name == null) "Behalten und benennen" else "Umbenennen", R.drawable.ic_pencil) {
                        promptCard("Version benennen", initial = name.orEmpty(), allowEmpty = true) { entered ->
                            dialog.dismiss()
                            val text = entered.ifEmpty { "Sicherungspunkt" }
                            autosaveQueue.execute { runCatching { nameFile.writeText(text.take(100)) } }
                            reopen()
                        }
                    },
                    Tile("Löschen", R.drawable.ic_trash, danger = true) {
                        confirmCard("Version löschen", "Diese Version endgültig löschen?", "Löschen") {
                            dialog.dismiss()
                            autosaveQueue.execute { deleteVersion(v) }
                            reopen()
                        }
                    },
                )))
            }
        })
    }
    if (versions.isEmpty()) list.addView(uiText(
        "Noch keine Versionen. Sie entstehen, wenn du das Bild verlässt, und alle 10 Minuten beim Malen.",
        14f, MUTED,
    ))
    list.addView(uiText(
        "Automatische Versionen: die letzten $MAX_AUTO_VERSIONS. Benannte bleiben, bis du sie löschst.",
        12f, MUTED,
    ).apply { setPadding(0, (12 * dp).toInt(), 0, 0) })
    dialog = cardDialog(
        title = "Versionen · " + (nameOf(id) ?: "Ohne Namen"),
        body = list,
        widthDp = 440,
        okLabel = if (id == currentId) "Sicherungspunkt…" else null,
        okIcon = R.drawable.ic_plus,
        cancelLabel = "Schließen",
        onOk = if (id == currentId) ({
            promptCard("Sicherungspunkt", hint = "Name (optional)", okLabel = "Sichern", allowEmpty = true) { entered ->
                saveAutosave(versionName = entered.ifEmpty { "Sicherungspunkt" })
                reopen()
            }
            true
        }) else null,
    )
}

// Slider through the undo history; the canvas follows live. Abbrechen goes back to where it started.
// The panel sits at the bottom without dimming, so the picture stays visible.
internal fun MainActivity.historySlider() {
    val start = paintView.historyPos
    val total = paintView.historySize
    if (total == 0) {
        note("Noch keine Schritte")
        return
    }
    val label = uiText("", 14f, TEXT, medium = true)
    fun show(n: Int) {
        label.text = if (n == 0) "Anfang (0 von $total)" else "Schritt $n von $total · ${paintView.stepLabel(n - 1)}"
    }
    show(start)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = (4 * dp).toInt() })
        addView(modernSlider(max = total, progress = start, label = "Verlauf") {
            paintView.goTo(it); show(it)
        })
    }
    cardDialog(
        title = "Verlauf",
        body = box,
        widthDp = 440,
        okLabel = "Fertig",
        bottom = true,
        dim = 0f,
        scrollable = false,
        onCancel = { paintView.goTo(start) },
    )
}

// Puts a version back. The current state is kept as a version first. An open picture is loaded again and
// saved; another one just gets the version's files.
internal fun MainActivity.restoreVersion(id: String, v: File) {
    val format = java.text.SimpleDateFormat("dd.MM. HH:mm", java.util.Locale.GERMANY)
    val label = format.format(java.util.Date(v.nameWithoutExtension.toLongOrNull() ?: 0L))
    val open = id == currentId
    // Unchanged since the last save: the file already is the current state, and saving again would
    // make it look newer than its version.
    if (open && changedSinceVersion) {
        paintView.removeCallbacks(autosaveSoon)
        saveAutosave()
    }
    autosaveQueue.execute {
        val result = runCatching {
            keepCurrentAsVersion(id, preserve = v)
            if (open) {
                v.inputStream().use { readProject(it) }
            } else {
                val tmp = File(picturesDir, "$id.tmp")
                v.copyTo(tmp, overwrite = true)
                tmp.renameTo(pictureFile(id))
                File(v.parentFile, "${v.nameWithoutExtension}.png").takeIf { it.exists() }?.copyTo(thumbFile(id), overwrite = true)
                null
            }
        }
        runOnUiThread {
            result.onSuccess { p ->
                if (p != null && id == currentId) {
                    paintView.load(p)
                    blank = false
                    saveAutosave()
                    changedSinceVersion = false
                }
                note("Version vom $label wiederhergestellt", long = true)
            }.onFailure {
                note("Wiederherstellen fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", long = true)
            }
        }
    }
}

// Main menu: all pictures, newest change first, full screen. Tap = open (the open one: back to it),
// ⋯ or long press = rename, versions, duplicate, delete (moves to trash for TRASH_RETENTION_DAYS). Back closes it
// (or leaves the trash view back to the gallery).
internal fun MainActivity.gallery() {
    var showingTrash = false
    var trashCount = 0
    // The stack being looked into (null = the gallery itself), the search text and the order.
    var openStack: String? = null
    var query = ""
    var sort = GallerySort.of(prefs.getString(GALLERY_SORT_KEY, null))
    lateinit var setTrashMode: (Boolean) -> Unit
    lateinit var showStack: (String?) -> Unit
    // Back leaves the trash or a stack before it closes the gallery.
    fun inSubView() = showingTrash || openStack != null
    fun leaveSubView() = if (showingTrash) setTrashMode(false) else showStack(null)
    val dialog = object : Dialog(this, R.style.YF_Gallery) {
        @Suppress("DEPRECATION")
        override fun onBackPressed() {
            if (inSubView()) leaveSubView() else super.onBackPressed()
        }
    }
    val backCallback = if (Build.VERSION.SDK_INT >= 33) android.window.OnBackInvokedCallback { leaveSubView() } else null
    var backRegistered = false
    fun syncBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            if (inSubView() && !backRegistered) {
                dialog.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback
                )
                backRegistered = true
            } else if (!inSubView() && backRegistered) {
                dialog.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
                backRegistered = false
            }
        }
    }
    dialog.setOnDismissListener {
        galleryDialog = null
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null && backRegistered) {
            runCatching { dialog.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback) }
            backRegistered = false
        }
    }
    val metrics = resources.displayMetrics
    val wideHeader = metrics.widthPixels / dp >= 900
    val cols = if (wideHeader) 3 else 2
    val side = ((if (compact) 16 else 40) * dp).toInt()
    val gap = ((if (compact) 16 else 24) * dp).toInt()
    val cellW = (metrics.widthPixels - 2 * side - (cols - 1) * gap) / cols
    // All cards are children of one grid (half the gap as margin on each side), so its layout transition lets
    // them come, go and move up into a gap.
    val grid = GridLayout(this).apply { columnCount = cols }
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(grid)
    }
    val title = uiText("Galerie", 28f, TEXT, medium = true).apply {
        letterSpacing = -0.02f
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    val count = uiText("", 13f, MUTED).apply {
        if (!wideHeader) setPadding(0, (2 * dp).toInt(), 0, 0) else setPadding((14 * dp).toInt(), 0, 0, 0)
    }
    val cards = HashMap<String, View>()
    // Stack cards show their pictures' count and first thumbnail: a card whose stack changed is made again.
    val stackSigs = HashMap<String, String>()
    lateinit var fill: (String?) -> Unit
    val trashBtn = pill("Papierkorb", R.drawable.ic_trash, primary = false) { setTrashMode(true) }
    val galleryBtn = pill("Galerie", R.drawable.ic_image, primary = false) { leaveSubView() }.apply { visibility = View.GONE }
    val stackMoreBtn = iconButton(R.drawable.ic_more, "Stapel umbenennen oder auflösen") { anchor ->
        openStack?.let { stackMenu(anchor, it) { renamedTo -> showStack(renamedTo) } }
    }.apply {
        background = rounded(Color.TRANSPARENT, 10f, BORDER)
        layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply { marginStart = (8 * dp).toInt() }
        visibility = View.GONE
    }
    // Empties the grid at once (no transition), for a different view or order.
    fun resetGrid() {
        val transition = grid.layoutTransition
        grid.layoutTransition = null
        cards.clear()
        stackSigs.clear()
        grid.removeAllViews()
        scroll.scrollTo(0, 0)
        fill(null)
        grid.post { grid.layoutTransition = transition ?: Motion.smoothLayout() }
    }
    lateinit var sortBtn: TextView
    sortBtn = pill(sort.label, R.drawable.ic_chevron_down, primary = false) { anchor ->
        gridMenu(anchor, listOf("Sortieren nach" to GallerySort.entries.map { option ->
            Tile(option.label, SORT_ICONS.getValue(option), selected = option == sort) {
                if (option != sort) {
                    sort = option
                    prefs.edit().putString(GALLERY_SORT_KEY, option.key).apply()
                    sortBtn.text = option.label
                    resetGrid()
                }
            }
        }), columns = 4)
    }.apply {
        contentDescription = "Sortieren: ${sort.label}"
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, (44 * dp).toInt()).apply { marginStart = (10 * dp).toInt() }
    }
    val clearSearch = iconButton(R.drawable.ic_x, "Suche leeren", 36).apply {
        imageTintList = ColorStateList.valueOf(MUTED)
        visibility = View.GONE
    }
    val search = EditText(this).apply {
        hint = "Bilder und Stapel suchen"
        setHintTextColor(MUTED)
        setTextColor(TEXT)
        textSize = 15f
        setSingleLine()
        background = null
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        setPadding((8 * dp).toInt(), 0, 0, 0)
        setOnEditorActionListener { v, _, _ ->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
            true
        }
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(t: android.text.Editable?) {
                val q = t?.toString().orEmpty()
                if (q == query) return
                query = q
                clearSearch.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                fill(null)
            }
        })
    }
    clearSearch.setOnClickListener { search.setText("") }
    // Search field (a rounded box with the magnifier) and the order, above the grid.
    val controls = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, ((if (compact) 14 else 20) * dp).toInt())
        addView(LinearLayout(this@gallery).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(RAISED, 10f, BORDER)
            setPadding((12 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            addView(ImageView(this@gallery).apply {
                setImageResource(R.drawable.ic_search)
                imageTintList = ColorStateList.valueOf(MUTED)
            }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()))
            addView(search, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(clearSearch)
        }, LinearLayout.LayoutParams(0, (44 * dp).toInt(), 1f))
        addView(sortBtn)
    }
    val emptyBtn = pill(if (!wideHeader) "Papierkorb leeren" else "Leeren", R.drawable.ic_trash, primary = false) {
        confirmCard(
            "Papierkorb leeren",
            "Alle ${pictures(trashCount)} im Papierkorb endgültig löschen? Das lässt sich nicht rückgängig machen.",
            "Leeren",
        ) {
            autosaveQueue.execute {
                emptyTrash(trashDir)
                runOnUiThread {
                    if (dialog.isShowing) fill(null)
                    note("Papierkorb geleert")
                }
            }
        }
    }.apply {
        setTextColor(DANGER)
        compoundDrawableTintList = ColorStateList.valueOf(DANGER)
        background = rounded(Color.TRANSPARENT, 10f, DANGER)
        visibility = View.GONE
        if (!wideHeader) layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, (40 * dp).toInt()).apply { topMargin = (10 * dp).toInt() }
    }
    setTrashMode = { trash ->
        if (showingTrash != trash) {
            showingTrash = trash
            syncBackCallback()
            resetGrid()
        }
    }
    showStack = { stack ->
        if (openStack != stack) {
            openStack = stack
            syncBackCallback()
            resetGrid()
        }
    }
    // The pictures, the open one first, then the newest (or trashed pictures, newest deleted first).
    // Cards of pictures that stay are kept; renamed: that card is made again in place, without animation.
    fill = fill@{ renamed ->
        val trashed = listTrash(trashDir)
        trashCount = trashed.size
        trashBtn.text = if (trashCount > 0) "Papierkorb ($trashCount)" else "Papierkorb"
        trashBtn.visibility = if (inSubView()) View.GONE else View.VISIBLE
        galleryBtn.visibility = if (inSubView()) View.VISIBLE else View.GONE
        emptyBtn.visibility = if (showingTrash && trashCount > 0) View.VISIBLE else View.GONE
        stackMoreBtn.visibility = if (!showingTrash && openStack != null) View.VISIBLE else View.GONE
        controls.visibility = if (showingTrash) View.GONE else View.VISIBLE
        title.text = if (showingTrash) "Papierkorb" else openStack ?: "Galerie"
        fun params() = GridLayout.LayoutParams().apply {
            width = cellW
            setMargins(gap / 2, 0, gap / 2, (28 * dp).toInt())
        }
        if (!showingTrash) {
            val saved = listGallery(picturesDir, ::nameOf)
            // A new picture may not be saved yet.
            val all = if (blank || saved.any { it.id == currentId }) saved
            else saved + GalleryPicture(currentId, nameOf(currentId), stackOf(picturesDir, currentId), System.currentTimeMillis(), 0L)
            // A stack whose last picture left it is gone: back to the gallery.
            if (openStack != null && all.none { it.stack == openStack }) {
                openStack = null
                syncBackCallback()
                return@fill resetGrid()
            }
            val entries = galleryEntries(all, sort, query, openStack, pinned = currentId.takeIf { !blank })
            fun keyOf(e: GalleryEntry) = when (e) {
                is GalleryEntry.Picture -> e.picture.id
                is GalleryEntry.Stack -> "stack:" + e.name
            }
            fun sigOf(e: GalleryEntry.Stack) = "${e.pictures.size}:${e.pictures.first().id}:${e.pictures.any { it.id == currentId }}"
            fun newCard(e: GalleryEntry): View = when (e) {
                is GalleryEntry.Picture -> pictureCard(e.picture.id, cellW * 10 / 16, dialog, fill, detailOf(e.picture, sort, showStack = query.isNotBlank() && openStack == null))
                is GalleryEntry.Stack -> stackCard(e, cellW * 10 / 16, open = { showStack(e.name) }) { anchor ->
                    stackMenu(anchor, e.name) { fill(null) }
                }.also { stackSigs[keyOf(e)] = sigOf(e) }
            }.also { cards[keyOf(e)] = it }
            // Cards that must show something new are made again in place, without animation.
            val stale = listOfNotNull(renamed) + entries.filterIsInstance<GalleryEntry.Stack>()
                .filter { keyOf(it) in cards && stackSigs[keyOf(it)] != sigOf(it) }.map { keyOf(it) }
            for (key in stale) {
                val old = cards.remove(key) ?: continue
                val entry = entries.firstOrNull { keyOf(it) == key } ?: continue
                val transition = grid.layoutTransition
                grid.layoutTransition = null
                val i = grid.indexOfChild(old)
                grid.removeViewAt(i)
                grid.addView(newCard(entry), i, params())
                grid.layoutTransition = transition
            }
            val keys = entries.map { keyOf(it) }.toSet()
            cards.keys.filter { it !in keys }.forEach { grid.removeView(cards.remove(it)); stackSigs.remove(it) }
            val order = entries.mapIndexed { k, e -> cards[keyOf(e)] ?: newCard(e).also { grid.addView(it, minOf(k, grid.childCount), params()) } }
            if ((0 until grid.childCount).map { grid.getChildAt(it) } != order) order.forEach { grid.bringChildToFront(it) }
            val shown = entries.sumOf { if (it is GalleryEntry.Stack) it.pictures.size else 1 }
            count.text = when {
                all.isEmpty() -> "Keine Bilder"
                query.isNotBlank() -> if (shown == 0) "Nichts gefunden" else "${pictures(shown)} gefunden"
                openStack != null -> "Stapel · ${pictures(shown)}"
                else -> "${pictures(all.size)} · alles automatisch gespeichert"
            }
        } else {
            val ids = trashed.map { it.id }
            val byId = trashed.associateBy { it.id }
            fun newCard(id: String) = trashedCard(byId.getValue(id), cellW * 10 / 16, fill).also { cards[id] = it }
            cards.keys.filter { it !in ids }.forEach { grid.removeView(cards.remove(it)) }
            val order = ids.mapIndexed { k, id -> cards[id] ?: newCard(id).also { grid.addView(it, minOf(k, grid.childCount), params()) } }
            if ((0 until grid.childCount).map { grid.getChildAt(it) } != order) order.forEach { grid.bringChildToFront(it) }
            count.text = if (trashed.isEmpty()) {
                "Papierkorb ist leer · gelöschte Bilder bleiben $TRASH_RETENTION_DAYS Tage"
            } else {
                "${pictures(trashed.size)} · nach $TRASH_RETENTION_DAYS Tagen automatisch gelöscht"
            }
        }
    }
    fill(null)
    autosaveQueue.execute {
        if (runCatching { purgeExpiredTrash(trashDir) }.getOrDefault(0) > 0) {
            runOnUiThread { if (dialog.isShowing) fill(null) }
        }
    }
    val wordmark = SpannableString("YFPaint").apply { setSpan(StyleSpan(Typeface.BOLD), 0, 2, 0) }
    // fitsSystemWindows replaces a view's padding with the insets, so it sits on a wrapper around the padded column.
    dialog.setContentView(FrameLayout(this).apply { fitsSystemWindows = true }.also { it.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(side, ((if (compact) 16 else 28) * dp).toInt(), side, 0)
        addView(LinearLayout(this@gallery).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(this@gallery).apply {
                setImageResource(R.drawable.logo)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "YFPaint"
            }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
            // Phone: no room for the wordmark, and "Öffnen" is an icon.
            addView(uiText("", 22f, TEXT).apply {
                if (!compact) text = wordmark
                letterSpacing = -0.02f
                setPadding((12 * dp).toInt(), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (compact) addView(iconButton(R.drawable.ic_folder, "Öffnen") { dialog.dismiss(); openDocument() }.apply {
                background = rounded(Color.TRANSPARENT, 10f, BORDER)
            })
            else addView(pill("Öffnen", R.drawable.ic_folder, primary = false) { dialog.dismiss(); openDocument() })
            addView(iconButton(R.drawable.ic_settings, "Einstellungen") { settings(over = dialog) }.apply {
                background = rounded(Color.TRANSPARENT, 10f, BORDER)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { marginStart = (8 * dp).toInt(); marginEnd = 0 }
            })
            addView(iconButton(R.drawable.ic_archive, "Galerie sichern oder wiederherstellen") { anchor ->
                gridMenu(anchor, listOf(
                    "Galerie" to listOf(
                        Tile("Sichern (ZIP)", R.drawable.ic_archive) { dialog.dismiss(); requestBackup() },
                        Tile("Wieder\u00ADherstellen", R.drawable.ic_archive_restore) { dialog.dismiss(); requestRestore() },
                    ),
                    "Pinsel und Paletten" to libraryTiles { dialog.dismiss() },
                ), columns = 2)
            }.apply {
                background = rounded(Color.TRANSPARENT, 10f, BORDER)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { marginStart = (8 * dp).toInt(); marginEnd = 0 }
            })
            addView(pill("Neues Bild", R.drawable.ic_plus, primary = true) { dialog.dismiss(); newPictureDialog() })
        })
        if (!wideHeader) {
            addView(LinearLayout(this@gallery).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, ((if (compact) 20 else 28) * dp).toInt(), 0, (16 * dp).toInt())
                addView(LinearLayout(this@gallery).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(trashBtn)
                    addView(galleryBtn)
                    addView(stackMoreBtn)
                })
                addView(count)
                addView(emptyBtn)
            })
            addView(controls)
        } else {
            addView(LinearLayout(this@gallery).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (28 * dp).toInt(), 0, (20 * dp).toInt())
                // Title and count share a baseline (LinearLayout aligns baselines by default).
                addView(LinearLayout(this@gallery).apply {
                    addView(title)
                    addView(count)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(trashBtn)
                addView(galleryBtn)
                addView(stackMoreBtn)
                addView(emptyBtn)
            })
            addView(controls)
        }
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
            // The cards' half-gap margins reach into the side padding.
            marginStart = -gap / 2
            marginEnd = -gap / 2
        })
    }) })
    galleryDialog = dialog
    dialog.show()
    // The cards come in one after another; from then on the grid animates changes.
    for (k in 0 until grid.childCount) grid.getChildAt(k).apply {
        alpha = 0f
        translationY = 24 * dp
        animate().alpha(1f).translationY(0f).setStartDelay(80L + 40L * minOf(k, 8))
            .setDuration(Motion.ENTER_MS).setInterpolator(Spring())
    }
    grid.post { grid.layoutTransition = Motion.smoothLayout() }
}

// Opens a picture from its gallery card. The gallery goes at once; the card's picture flies to where the picture
// will be on the canvas (the fit for its aspect, or where the open one is now) while the gallery's backdrop fades,
// and stays until the picture is loaded, then fades into it. Without animations or a thumbnail it just opens.
internal fun MainActivity.flyOpen(id: String, image: ImageView, dialog: Dialog) {
    val bmp = (image.drawable as? BitmapDrawable)?.bitmap
    if (bmp == null || !ValueAnimator.areAnimatorsEnabled() || paintView.width == 0) {
        dialog.dismiss()
        openPicture(id)
        return
    }
    val decor = window.decorView
    val origin = IntArray(2).also { decor.getLocationOnScreen(it) }
    val card = IntArray(2).also { image.getLocationOnScreen(it) }.let {
        RectF(0f, 0f, image.width.toFloat(), image.height.toFloat()).apply { offset((it[0] - origin[0]).toFloat(), (it[1] - origin[1]).toFloat()) }
    }
    val target = (if (id == currentId) paintView.docOnScreen() else paintView.fitRect(bmp.width, bmp.height)).apply {
        val p = IntArray(2).also { paintView.getLocationOnScreen(it) }
        offset((p[0] - origin[0]).toFloat(), (p[1] - origin[1]).toFloat())
    }
    val backdrop = ColorDrawable(BG).apply { setBounds(0, 0, decor.width, decor.height) }
    val flyer = Flyer(bmp, card, 14 * dp, target).apply { setBounds(0, 0, decor.width, decor.height) }
    decor.overlay.add(backdrop)
    decor.overlay.add(flyer)
    // The gallery goes at once: its window's exit animation would fade it over the flight. The new window
    // animation reaches the window manager with the gallery's next frame, so it closes one frame after that.
    dialog.window?.setWindowAnimations(0)
    dialog.window?.decorView?.let { d -> d.postOnAnimation { d.postOnAnimation { dialog.dismiss() } } }
    var landed = false
    var loaded = false
    fun finish() {
        if (!landed || !loaded) return
        ValueAnimator.ofInt(255, 0).apply {
            duration = Motion.FADE_MS
            addUpdateListener { flyer.alpha = it.animatedValue as Int }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    decor.overlay.remove(flyer)
                    decor.overlay.remove(backdrop)
                }
            })
            start()
        }
    }
    ValueAnimator.ofFloat(0f, 1f).apply {
        duration = Motion.ENTER_MS + 80
        interpolator = Spring()
        addUpdateListener { flyer.f = it.animatedValue as Float }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: Animator) {
                landed = true
                finish()
            }
        })
        start()
    }
    ValueAnimator.ofInt(255, 0).apply {
        duration = 300
        interpolator = Motion.EASE
        addUpdateListener { backdrop.alpha = it.animatedValue as Int }
        start()
    }
    openPicture(id) {
        loaded = true
        finish()
    }
}

// One gallery picture: thumbnail (cropped to the card), name and last change. The open one has an accent frame.
// refill: shows the gallery's changes (see gallery()), with the id of a renamed picture.
internal fun MainActivity.pictureCard(id: String, thumbH: Int, dialog: Dialog, refill: (String?) -> Unit, detail: String? = null): View {
    val open = id == currentId
    val name = nameOf(id)
    val image = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageBitmap(if (open) paintView.preview(THUMB_SIDE) else BitmapFactory.decodeFile(thumbFile(id).path))
    }
    val thumb = FrameLayout(this).apply {
        background = rounded(Color.WHITE, 14f, BORDER)
        clipToOutline = true
        foreground = if (open) GradientDrawable().apply {
            cornerRadius = 14 * dp
            setStroke((3 * dp).toInt(), ACCENT)
        } else highlight(14f)
        addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (open) addView(uiText("Geöffnet", 11f, ON_ACCENT).apply {
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(ACCENT, 7f)
            setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            leftMargin = (12 * dp).toInt()
            topMargin = (12 * dp).toInt()
        })
        contentDescription = if (open) "${name ?: "Bild"} weiterzeichnen" else "${name ?: "Bild ohne Namen"} öffnen"
        setOnClickListener { flyOpen(id, image, dialog) }
        setOnLongClickListener { pictureMenu(it, id, dialog, refill); true }
        springy(0.97f)
    }
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(thumb, LinearLayout.LayoutParams(MATCH_PARENT, thumbH))
        addView(LinearLayout(this@pictureCard).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * dp).toInt(), 0, 0)
            addView(LinearLayout(this@pictureCard).apply {
                orientation = LinearLayout.VERTICAL
                addView(uiText(name ?: "Ohne Namen", 14f, if (name != null) TEXT else MUTED, medium = true).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(uiText(if (open) "Wird bearbeitet" else detail ?: whenText(pictureFile(id).lastModified()), 12f, MUTED).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.ic_more, "Optionen für ${name ?: "Bild"}", 36) { pictureMenu(it, id, dialog, refill) }.apply {
                imageTintList = ColorStateList.valueOf(MUTED)
            })
        })
    }
}

// Rename, duplicate and delete change the open gallery in place (refill), so the cards animate.
internal fun MainActivity.pictureMenu(anchor: View, id: String, dialog: Dialog, refill: (String?) -> Unit) = gridMenu(anchor, listOf("Bild" to listOf(
    Tile("Umbenennen", R.drawable.ic_pencil) { renamePicture(id) { refill(id) } },
    Tile(if (stackOf(picturesDir, id) == null) "In Stapel" else "Stapel ändern", R.drawable.ic_stack) { stackChooser(anchor, id, refill) },
    Tile("Versionen", R.drawable.ic_history) {
        dialog.dismiss()
        versionsDialog(id)
    },
    Tile("Duplizieren", R.drawable.ic_copy) {
        if (id == currentId) saveAutosave()
        val copy = newId()
        autosaveQueue.execute {
            runCatching {
                pictureFile(id).copyTo(pictureFile(copy))
                thumbFile(id).takeIf { it.exists() }?.copyTo(thumbFile(copy))
                nameOf(id)?.let { setName(copy, "$it Kopie") }
                stackOf(picturesDir, id)?.let { setStack(picturesDir, copy, it) }
            }
            runOnUiThread { refill(null) }
        }
    },
    Tile("Löschen", R.drawable.ic_trash, danger = true) {
        if (id == currentId) {
            saveAutosave()
            if (!blankCanvas()) return@Tile
        }
        autosaveQueue.execute {
            val moved = movePictureToTrash(picturesDir, trashDir, id)
            runOnUiThread {
                refill(null)
                if (moved) note("In den Papierkorb verschoben")
            }
        }
    },
)))

// One trashed picture: thumbnail, name and days remaining before automatic permanent deletion.
internal fun MainActivity.trashedCard(item: TrashedPicture, thumbH: Int, refill: (String?) -> Unit): View {
    val name = trashNameOf(trashDir, item.id)
    val daysText = if (item.daysLeft <= 1) "Noch 1 Tag" else "Noch ${item.daysLeft} Tage"
    val image = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageBitmap(BitmapFactory.decodeFile(trashThumbFile(trashDir, item.id).path))
    }
    val thumb = FrameLayout(this).apply {
        background = rounded(Color.WHITE, 14f, BORDER)
        clipToOutline = true
        foreground = highlight(14f)
        addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        contentDescription = "Optionen für gelöschtes Bild ${name ?: "ohne Namen"}"
        setOnClickListener { trashPictureMenu(it, item.id, refill) }
        setOnLongClickListener { trashPictureMenu(it, item.id, refill); true }
        springy(0.97f)
    }
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(thumb, LinearLayout.LayoutParams(MATCH_PARENT, thumbH))
        addView(LinearLayout(this@trashedCard).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * dp).toInt(), 0, 0)
            addView(LinearLayout(this@trashedCard).apply {
                orientation = LinearLayout.VERTICAL
                addView(uiText(name ?: "Ohne Namen", 14f, if (name != null) TEXT else MUTED, medium = true).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(uiText(daysText, 12f, MUTED))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.ic_more, "Optionen für ${name ?: "Bild"}", 36) { trashPictureMenu(it, item.id, refill) }.apply {
                imageTintList = ColorStateList.valueOf(MUTED)
            })
        })
    }
}

internal fun MainActivity.trashPictureMenu(anchor: View, id: String, refill: (String?) -> Unit) = gridMenu(anchor, listOf("Papierkorb" to listOf(
    Tile("Wieder\u00ADherstellen", R.drawable.ic_archive_restore) {
        autosaveQueue.execute {
            val restoredId = restorePictureFromTrash(picturesDir, trashDir, id)
            runOnUiThread {
                if (restoredId != null) {
                    refill(null)
                    note("Bild wiederhergestellt")
                } else {
                    note("Wiederherstellen fehlgeschlagen")
                }
            }
        }
    },
    Tile("Endgültig löschen", R.drawable.ic_trash, danger = true) {
        confirmCard(
            "Bild endgültig löschen",
            "Dieses Bild endgültig löschen? Das lässt sich nicht rückgängig machen.",
            "Löschen",
        ) {
            autosaveQueue.execute {
                deleteTrashedPicture(trashDir, id)
                runOnUiThread {
                    refill(null)
                    note("Bild endgültig gelöscht")
                }
            }
        }
    },
)), columns = 2)

// A picture card's second line for the gallery's order: when it was made, its file size, or its last change.
// showStack: searching lists pictures out of their stacks, so the card names its stack.
internal fun MainActivity.detailOf(p: GalleryPicture, sort: GallerySort, showStack: Boolean): String {
    val text = when (sort) {
        GallerySort.CREATED -> "Erstellt ${whenText(p.created)}"
        GallerySort.SIZE -> "${sizeText(p.size)} · ${whenText(p.modified)}"
        else -> whenText(p.modified)
    }
    return if (showStack && p.stack != null) "${p.stack} · $text" else text
}

// A stack in the gallery: its first picture with two sheets peeking out behind it, its name and size.
// Tap = look into it; ⋯ or long press = rename or dissolve.
internal fun MainActivity.stackCard(stack: GalleryEntry.Stack, thumbH: Int, open: () -> Unit, menu: (View) -> Unit): View {
    val first = stack.pictures.first()
    val peek = (10 * dp).toInt()
    val image = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageBitmap(if (first.id == currentId && !blank) paintView.preview(THUMB_SIDE) else BitmapFactory.decodeFile(thumbFile(first.id).path))
    }
    val sheets = FrameLayout(this).apply {
        for ((inset, top) in listOf(16 to 0, 8 to peek / 2)) addView(View(this@stackCard).apply {
            background = rounded(RAISED, 14f, BORDER)
        }, FrameLayout.LayoutParams(MATCH_PARENT, thumbH - peek).apply {
            leftMargin = (inset * dp).toInt()
            rightMargin = (inset * dp).toInt()
            topMargin = top
        })
        addView(FrameLayout(this@stackCard).apply {
            background = rounded(Color.WHITE, 14f, BORDER)
            clipToOutline = true
            foreground = highlight(14f)
            addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(uiText(pictures(stack.pictures.size), 11f, TEXT).apply {
                typeface = Typeface.DEFAULT_BOLD
                background = rounded(SURFACE, 7f, BORDER)
                setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                leftMargin = (12 * dp).toInt()
                topMargin = (12 * dp).toInt()
            })
            contentDescription = "Stapel ${stack.name} öffnen, ${pictures(stack.pictures.size)}"
            setOnClickListener { open() }
            setOnLongClickListener { menu(it); true }
            springy(0.97f)
        }, FrameLayout.LayoutParams(MATCH_PARENT, thumbH - peek).apply { topMargin = peek })
    }
    val holdsOpen = !blank && stack.pictures.any { it.id == currentId }
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(sheets, LinearLayout.LayoutParams(MATCH_PARENT, thumbH))
        addView(LinearLayout(this@stackCard).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * dp).toInt(), 0, 0)
            addView(LinearLayout(this@stackCard).apply {
                orientation = LinearLayout.VERTICAL
                addView(uiText(stack.name, 14f, TEXT, medium = true).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(uiText(if (holdsOpen) "Stapel · mit dem geöffneten Bild" else "Stapel · ${whenText(stack.pictures.maxOf { it.modified })}", 12f, MUTED).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.ic_more, "Optionen für Stapel ${stack.name}", 36) { menu(it) }.apply {
                imageTintList = ColorStateList.valueOf(MUTED)
            })
        })
    }
}

// Puts a picture into a stack: an existing one, a new one, or out of its stack. Runs on the save queue, after a
// pending save of that picture.
internal fun MainActivity.stackChooser(anchor: View, id: String, refill: (String?) -> Unit) {
    val current = stackOf(picturesDir, id)
    fun move(stack: String?) {
        autosaveQueue.execute {
            runCatching { setStack(picturesDir, id, stack) }
            runOnUiThread {
                refill(null)
                note(if (stack == null) "Aus dem Stapel genommen" else "In „${cleanStackName(stack)}“ gelegt")
            }
        }
    }
    val stacks = stackNames(listGallery(picturesDir) { null })
    val footer = listOfNotNull(
        Tile("Neuer Stapel", R.drawable.ic_plus) {
            promptCard("Neuer Stapel", hint = "Name des Stapels", okLabel = "Anlegen") { move(it) }
        },
        current?.let { Tile("Aus Stapel nehmen", R.drawable.ic_x) { move(null) } },
    )
    val sections = if (stacks.isEmpty()) emptyList()
    else listOf("In Stapel legen" to stacks.map { name -> Tile(name, R.drawable.ic_stack, selected = name == current) { if (name != current) move(name) } })
    gridMenu(anchor, sections, footer = footer, columns = 4)
}

// Rename (to another stack's name: merges them) or dissolve a stack; its pictures stay in the gallery.
// changed: gets the stack's new name, or null once it is dissolved.
internal fun MainActivity.stackMenu(anchor: View, stack: String, changed: (String?) -> Unit) = gridMenu(anchor, listOf("Stapel" to listOf(
    Tile("Umbenennen", R.drawable.ic_pencil) {
        promptCard("Stapel umbenennen", initial = stack, hint = "Name des Stapels") { name ->
            val target = cleanStackName(name) ?: return@promptCard
            autosaveQueue.execute {
                runCatching { renameStack(picturesDir, stack, target) }
                runOnUiThread { changed(target) }
            }
        }
    },
    Tile("Auflösen", R.drawable.ic_x) {
        autosaveQueue.execute {
            runCatching { dissolveStack(picturesDir, stack) }
            runOnUiThread {
                changed(null)
                note("Stapel „$stack“ aufgelöst")
            }
        }
    },
)), columns = 2)

// The open picture is being deleted: an empty canvas takes its place, without saving the picture again.
internal fun MainActivity.blankCanvas(): Boolean {
    try {
        paintView.newPicture(paintView.width, paintView.height, Color.WHITE)
    } catch (e: OutOfMemoryError) {
        note("Nicht genug Speicher")
        return false
    }
    paintView.removeCallbacks(autosaveSoon)
    paintView.removeCallbacks(captureFrame)
    setCurrent(newId())
    blank = true
    return true
}

// The name is written on the save queue, after any pending save of that picture.
internal fun MainActivity.renamePicture(id: String, after: () -> Unit) {
    promptCard("Bild umbenennen", initial = nameOf(id).orEmpty(), allowEmpty = true) { name ->
        // A named canvas is a picture.
        if (id == currentId && blank) {
            blank = false
            saveAutosave()
        }
        autosaveQueue.execute {
            runCatching { setName(id, name) }
            runOnUiThread {
                if (id == currentId) showTitle()
                after()
            }
        }
    }
}

// "Heute, 14:05", "Gestern, 09:30", else the date.
internal fun MainActivity.whenText(t: Long): String {
    val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.GERMANY)
    val now = System.currentTimeMillis()
    val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY).format(java.util.Date(t))
    return when (day.format(java.util.Date(t))) {
        day.format(java.util.Date(now)) -> "Heute, $time"
        day.format(java.util.Date(now - 86_400_000L)) -> "Gestern, $time"
        else -> java.text.SimpleDateFormat("dd.MM.yyyy, HH:mm", java.util.Locale.GERMANY).format(java.util.Date(t))
    }
}

// Opens a gallery picture. The read waits on the save queue, so a save of that picture still pending lands first.
// done: runs on the UI thread once the picture is shown (or could not be read).
internal fun MainActivity.openPicture(id: String, done: () -> Unit = {}) {
    if (id == currentId) return done()
    autosaveQueue.execute {
        val result = runCatching { pictureFile(id).inputStream().use { readProject(it) } }
        runOnUiThread {
            result.onSuccess { p ->
                paintView.removeCallbacks(autosaveSoon)
                paintView.removeCallbacks(captureFrame)
                saveAutosave(leaving = true)
                setCurrent(id)
                paintView.load(p)
            }.onFailure {
                note("Bild lässt sich nicht öffnen: ${it.message ?: it.javaClass.simpleName}", long = true)
            }
            done()
        }
    }
}
