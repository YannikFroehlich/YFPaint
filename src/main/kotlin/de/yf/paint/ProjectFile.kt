package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val MAX_SIDE = 8192

// .yfpaint file = zip with project.json plus one PNG per layer (layer0.png = bottom).
// A layer that carries its PNG (Layer.png, from snapshot(forSave = true)) is written as it is; every other one is
// encoded and handed to encoded.
// ponytail: pixels only, the undo history is not saved.
fun writeProject(out: OutputStream, p: PaintView.Project, encoded: (PaintView.Layer, ByteArray) -> Unit = { _, _ -> }) {
    fun png(l: PaintView.Layer): ByteArray = l.png
        ?: java.io.ByteArrayOutputStream().also { l.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also { encoded(l, it) }
    val layers = JSONArray()
    val groups = p.layers.mapNotNull { it.group }.distinct()
    ZipOutputStream(out).use { zip ->
        p.layers.forEachIndexed { i, l ->
            val o = JSONObject()
                .put("name", l.name)
                .put("visible", l.visible)
                .put("opacity", l.opacity.toDouble())
                .put("blend", l.blend.name)
                .put("lockAlpha", l.lockAlpha)
                .put("reference", l.reference)
                .put("clip", l.clip)
                .put("mask", l.mask != null)
            l.adjust?.let { a ->
                o.put("adjust", a.kind.name).put("adjustParams", JSONArray(a.params.map { it.toDouble() }))
            }
            l.effects?.takeIf { it.active }?.let { fx ->
                val eo = JSONObject()
                if (fx.shadow.enabled) eo.put("shadow", JSONObject()
                    .put("color", fx.shadow.color).put("opacity", fx.shadow.opacity.toDouble())
                    .put("blur", fx.shadow.blur.toDouble())
                    .put("offsetX", fx.shadow.offsetX.toDouble()).put("offsetY", fx.shadow.offsetY.toDouble()))
                if (fx.stroke.enabled) eo.put("stroke", JSONObject()
                    .put("color", fx.stroke.color).put("opacity", fx.stroke.opacity.toDouble())
                    .put("width", fx.stroke.width.toDouble()))
                if (fx.glow.enabled) eo.put("glow", JSONObject()
                    .put("color", fx.glow.color).put("opacity", fx.glow.opacity.toDouble())
                    .put("blur", fx.glow.blur.toDouble()))
                o.put("effects", eo)
            }
            l.group?.let { o.put("group", groups.indexOf(it)) }
            l.text?.let { t ->
                val m = FloatArray(9).also { t.matrix.getValues(it) }
                o.put("text", JSONObject()
                    .put("text", t.text).put("size", t.size.toDouble()).put("color", t.color).put("family", t.family)
                    .put("bold", t.bold).put("italic", t.italic).put("align", t.align.name)
                    .put("lineSpacing", t.lineSpacing.toDouble()).put("letterSpacing", t.letterSpacing.toDouble())
                    .put("pad", t.pad).put("w", t.w).put("h", t.h)
                    .put("matrix", JSONArray(m.map { it.toDouble() })))
            }
            layers.put(o)
            zip.putNextEntry(ZipEntry("layer$i.png"))
            zip.write(png(l))
            zip.closeEntry()
            l.mask?.let {
                zip.putNextEntry(ZipEntry("mask$i.png"))
                zip.write(png(it))
                zip.closeEntry()
            }
        }
        val json = JSONObject()
            .put("version", 1)
            .put("width", p.w)
            .put("height", p.h)
            .put("active", p.active)
            .put("layerCount", p.layerCount)
            .put("paper", p.paper)
            .put("layers", layers)
            .put("groups", JSONArray(groups.map { g ->
                JSONObject()
                    .put("name", g.name)
                    .put("visible", g.visible)
                    .put("opacity", g.opacity.toDouble())
                    .put("blend", g.blend.name)
                    .put("passThrough", g.passThrough)
                    .put("collapsed", g.collapsed)
            }))
        p.guide?.let { g -> json.put("guide", JSONObject().put("type", g.type.name).put("points", JSONArray(g.pts.map { it.toDouble() }))) }
        p.ruler?.let { r -> json.put("ruler", JSONObject().put("x", r.x.toDouble()).put("y", r.y.toDouble()).put("deg", r.deg.toDouble())) }
        p.grid?.let { gr ->
            json.put("grid", JSONObject()
                .put("type", gr.type.name)
                .put("spacing", gr.spacing.toDouble())
                .put("opacity", gr.opacity.toDouble())
                .put("color", gr.color)
                .put("snap", gr.snap))
        }
        p.reference?.let { ref ->
            val refBytes = ref.png ?: java.io.ByteArrayOutputStream().also {
                ref.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }.toByteArray()
            json.put("reference", JSONObject()
                .put("x", ref.x.toDouble())
                .put("y", ref.y.toDouble())
                .put("w", ref.w))
            zip.putNextEntry(ZipEntry("reference.png"))
            zip.write(refBytes)
            zip.closeEntry()
        }
        zip.putNextEntry(ZipEntry("project.json"))
        zip.write(json.toString().toByteArray())
        zip.closeEntry()
    }
}

// The file comes from outside the app: every size is checked before a bitmap is allocated.
fun readProject(input: InputStream): PaintView.Project {
    val files = HashMap<String, ByteArray>()
    ZipInputStream(input).use { zip -> generateSequence { zip.nextEntry }.forEach { files[it.name] = zip.readBytes() } }
    val json = JSONObject(String(files["project.json"] ?: error("keine YF-Paint-Datei")))
    val w = json.getInt("width")
    val h = json.getInt("height")
    require(w in 1..MAX_SIDE && h in 1..MAX_SIDE) { "ungültige Bildgröße ${w}×$h" }
    val arr = json.getJSONArray("layers")
    require(arr.length() > 0) { "keine Ebenen" }
    // A PNG of exactly the image size, as an editable layer that starts with the loaded pixels.
    fun layer(name: String, file: String): PaintView.Layer {
        val png = files[file] ?: error("$file fehlt")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        require(bounds.outWidth == w && bounds.outHeight == h) { "$file hat falsche Größe" }
        val read = BitmapFactory.decodeByteArray(png, 0, png.size, BitmapFactory.Options().apply { inMutable = true }) ?: error("$file unlesbar")
        val pixels = if (read.isMutable && read.config == Bitmap.Config.ARGB_8888) read else read.copy(Bitmap.Config.ARGB_8888, true)
        // A PNG without alpha channel would otherwise turn erased pixels black.
        pixels.setHasAlpha(true)
        return PaintView.Layer(name, pixels, filled = true)
    }
    // Optional (files from before groups have none).
    val groupArr = json.optJSONArray("groups") ?: JSONArray()
    val groups = (0 until groupArr.length()).map { k ->
        val o = groupArr.getJSONObject(k)
        PaintView.Group(o.getString("name")).apply {
            visible = o.optBoolean("visible", true)
            opacity = o.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f)
            blend = BlendMode.valueOf(o.optString("blend", "SRC_OVER"))
            passThrough = o.optBoolean("passThrough")
            collapsed = o.optBoolean("collapsed")
        }
    }
    val layers = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        layer(o.getString("name"), "layer$i.png").apply {
            visible = o.getBoolean("visible")
            opacity = o.getDouble("opacity").toFloat().coerceIn(0f, 1f)
            blend = BlendMode.valueOf(o.getString("blend"))
            // Optional: files from before these settings existed don't have them.
            lockAlpha = o.optBoolean("lockAlpha")
            reference = o.optBoolean("reference")
            clip = o.optBoolean("clip")
            if (o.optBoolean("mask")) mask = layer("Maske", "mask$i.png")
            group = groups.getOrNull(o.optInt("group", -1))
            // Optional; a broken one only means the text can't be edited, the pixels are there.
            text = o.optJSONObject("text")?.let { t ->
                runCatching {
                    val ms = t.getJSONArray("matrix")
                    require(ms.length() == 9)
                    val m = FloatArray(9) { k -> ms.getDouble(k).toFloat().also { require(it.isFinite()) } }
                    TextSpec(
                        t.getString("text"), t.getDouble("size").toFloat().coerceIn(1f, 1000f), t.getInt("color"),
                        t.getString("family"), t.getBoolean("bold"), t.getInt("pad").coerceIn(0, 1000),
                        t.getInt("w").coerceIn(1, MAX_SIDE), t.getInt("h").coerceIn(1, MAX_SIDE),
                        android.graphics.Matrix().apply { setValues(m) },
                        italic = t.optBoolean("italic", false),
                        align = runCatching { TextAlign.valueOf(t.optString("align", "LEFT")) }.getOrDefault(TextAlign.LEFT),
                        lineSpacing = t.optDouble("lineSpacing", 1.0).toFloat().coerceIn(0.6f, 3.0f),
                        letterSpacing = t.optDouble("letterSpacing", 0.0).toFloat().coerceIn(-0.15f, 0.8f),
                    )
                }.getOrNull()
            }
            if (o.has("adjust")) {
                val kind = FilterKind.valueOf(o.getString("adjust"))
                val ps = o.getJSONArray("adjustParams")
                if (kind == FilterKind.GRADIENT_MAP) {
                    require(ps.length() in 8..(Gradients.MAX_STOPS * 4) && ps.length() % 4 == 0) { "Einstellungsebene $i: falsche Verlaufswerte" }
                    val raw = FloatArray(ps.length()) { k ->
                        val v = ps.getDouble(k).toFloat()
                        if (k % 4 == 0) v.coerceIn(0f, 1f) else v.coerceIn(0f, 255f)
                    }
                    adjust = PaintView.Adjust(kind, raw)
                } else {
                    require(ps.length() == kind.params.size) { "Einstellungsebene $i: falsche Werte" }
                    adjust = PaintView.Adjust(kind, FloatArray(ps.length()) { k ->
                        val p = kind.params[k]
                        ps.getDouble(k).toFloat().coerceIn(p.min, p.max)
                    })
                }
            }
            o.optJSONObject("effects")?.let { eo ->
                effects = runCatching {
                    val sh = eo.optJSONObject("shadow")?.let { s ->
                        DropShadow(
                            enabled = true,
                            color = s.optInt("color", 0xFF000000.toInt()) or 0xFF000000.toInt(),
                            opacity = s.optDouble("opacity", 0.45).toFloat().coerceIn(0f, 1f),
                            blur = s.optDouble("blur", 16.0).toFloat().coerceIn(0f, LayerEffects.MAX_SHADOW_BLUR),
                            offsetX = s.optDouble("offsetX", 8.0).toFloat().coerceIn(-LayerEffects.MAX_SHADOW_OFFSET, LayerEffects.MAX_SHADOW_OFFSET),
                            offsetY = s.optDouble("offsetY", 12.0).toFloat().coerceIn(-LayerEffects.MAX_SHADOW_OFFSET, LayerEffects.MAX_SHADOW_OFFSET),
                        )
                    } ?: DropShadow()
                    val st = eo.optJSONObject("stroke")?.let { s ->
                        LayerStroke(
                            enabled = true,
                            color = s.optInt("color", 0xFFFFFFFF.toInt()) or 0xFF000000.toInt(),
                            opacity = s.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f),
                            width = s.optDouble("width", 8.0).toFloat().coerceIn(1f, LayerEffects.MAX_STROKE_WIDTH),
                        )
                    } ?: LayerStroke()
                    val gl = eo.optJSONObject("glow")?.let { s ->
                        OuterGlow(
                            enabled = true,
                            color = s.optInt("color", 0xFFFFD54F.toInt()) or 0xFF000000.toInt(),
                            opacity = s.optDouble("opacity", 0.7).toFloat().coerceIn(0f, 1f),
                            blur = s.optDouble("blur", 24.0).toFloat().coerceIn(1f, LayerEffects.MAX_GLOW_BLUR),
                        )
                    } ?: OuterGlow()
                    LayerEffects(sh, st, gl).takeIf { it.active }
                }.getOrNull()
            }
        }
    }
    // A group's layers must lie together: a layer that comes after its group ended is left outside it.
    val ended = HashSet<PaintView.Group>()
    layers.forEachIndexed { i, l ->
        val prev = layers.getOrNull(i - 1)?.group
        if (prev != null && prev !== l.group) ended += prev
        if (l.group in ended) l.group = null
    }
    val paper = json.optInt("paper", Color.WHITE) or 0xFF000000.toInt()
    // A broken guide or ruler is dropped; the picture still opens.
    val lim = 10f * maxOf(w, h)
    fun coord(v: Double) = v.toFloat().takeIf { it.isFinite() }?.coerceIn(-lim, lim) ?: 0f
    val guide = json.optJSONObject("guide")?.let { g ->
        runCatching {
            val type = GuideType.valueOf(g.getString("type"))
            val ps = g.getJSONArray("points")
            require(ps.length() == 2 * type.points)
            Guide(type, FloatArray(ps.length()) { k -> coord(ps.getDouble(k)) })
        }.getOrNull()
    }
    val ruler = json.optJSONObject("ruler")?.let { r ->
        runCatching { PaintView.Ruler(coord(r.getDouble("x")), coord(r.getDouble("y")), (r.getDouble("deg") % 360).toFloat().takeIf { it.isFinite() } ?: 0f) }.getOrNull()
    }
    val grid = json.optJSONObject("grid")?.let { gr ->
        runCatching {
            DrawingGrid(
                type = GridType.valueOf(gr.getString("type")),
                spacing = gr.optDouble("spacing", 80.0).toFloat().coerceIn(DrawingGrid.MIN_SPACING, DrawingGrid.MAX_SPACING),
                opacity = gr.optDouble("opacity", 0.35).toFloat().coerceIn(0.05f, 1f),
                color = gr.optInt("color", 0xFF3D7BFF.toInt()) or 0xFF000000.toInt(),
                snap = gr.optBoolean("snap", false),
            )
        }.getOrNull()
    }
    val reference = json.optJSONObject("reference")?.let { ro ->
        files["reference.png"]?.let { refBytes ->
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(refBytes, 0, refBytes.size, bounds)
                require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
                val bmp = BitmapFactory.decodeByteArray(refBytes, 0, refBytes.size) ?: error("reference.png unlesbar")
                PaintView.ReferenceImage(
                    bitmap = bmp,
                    x = ro.optDouble("x", 0.0).toFloat().takeIf { it.isFinite() } ?: 0f,
                    y = ro.optDouble("y", 0.0).toFloat().takeIf { it.isFinite() } ?: 0f,
                    w = ro.optInt("w", 240).coerceIn(40, 4096),
                    png = refBytes,
                )
            }.getOrNull()
        }
    }
    return PaintView.Project(w, h, layers, json.getInt("active").coerceIn(layers.indices), json.getInt("layerCount"), paper, guide, ruler, grid, reference)
}
