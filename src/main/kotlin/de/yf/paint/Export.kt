package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileDescriptor
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val MAX_SIDE = 8192
private const val MAX_PIXELS = 4096L * 4096
private const val MAX_LAYERS = 100

// Photoshop's blend mode keys.
private val PSD_BLENDS = mapOf(
    BlendMode.SRC_OVER to "norm", BlendMode.MULTIPLY to "mul ", BlendMode.DARKEN to "dark",
    BlendMode.COLOR_BURN to "idiv", BlendMode.LIGHTEN to "lite", BlendMode.SCREEN to "scrn",
    BlendMode.COLOR_DODGE to "div ", BlendMode.PLUS to "lddg", BlendMode.OVERLAY to "over",
    BlendMode.SOFT_LIGHT to "sLit", BlendMode.HARD_LIGHT to "hLit", BlendMode.DIFFERENCE to "diff",
    BlendMode.EXCLUSION to "smud", BlendMode.HUE to "hue ", BlendMode.SATURATION to "sat ",
    BlendMode.COLOR to "colr", BlendMode.LUMINOSITY to "lum ",
)

// The layer's pixels as they show: with its mask and effects applied. Adjustment layers have none (null).
private fun shownPixels(l: PaintView.Layer): Bitmap? {
    if (l.adjust != null) return null
    val m = l.mask
    val fx = l.effects?.takeIf { it.active }
    val masked = if (m != null) {
        l.bitmap.copy(Bitmap.Config.ARGB_8888, true).also {
            Canvas(it).drawBitmap(m.bitmap, 0f, 0f, Paint().apply { blendMode = BlendMode.DST_IN })
        }
    } else l.bitmap
    if (fx == null) return masked
    return Effects.renderCpu(masked, fx).also { if (masked !== l.bitmap) masked.recycle() }
}

// --- Layers as PNGs in a ZIP ---

fun writeLayersZip(out: OutputStream, p: PaintView.Project, merged: Bitmap) {
    ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry("Bild.png"))
        merged.compress(Bitmap.CompressFormat.PNG, 100, zip)
        zip.closeEntry()
        p.layers.forEachIndexed { i, l ->
            val b = shownPixels(l) ?: return@forEachIndexed
            zip.putNextEntry(ZipEntry("%02d %s.png".format(i + 1, l.name.replace(Regex("[/\\\\:*?\"<>|]"), "_"))))
            b.compress(Bitmap.CompressFormat.PNG, 100, zip)
            zip.closeEntry()
        }
    }
}

// --- PSD ---

// One layer in the PSD: pixels, or (pixels == null) a full layer of one color, used for the paper.
// section != 0: no pixels, a group marker as Photoshop's "lsct" type: 1 = group (open), 2 = group (closed), both
// above the group's layers and holding its settings; 3 = the end marker below them.
private class PsdLayer(
    val name: String, val pixels: Bitmap?, val color: Int, val opacity: Float, val blend: BlendMode,
    val clip: Boolean, val visible: Boolean, val lockAlpha: Boolean, val section: Int = 0, val passThrough: Boolean = false,
)

// PackBits as Photoshop writes it: a run of 3 or more equal bytes as (1 - n, byte), everything else as literal
// stretches (n - 1, n bytes), at most 128 bytes per packet.
private fun packBits(src: ByteArray, off: Int, len: Int, out: java.io.ByteArrayOutputStream) {
    var i = 0
    while (i < len) {
        var run = 1
        while (i + run < len && run < 128 && src[off + i + run] == src[off + i]) run++
        if (run >= 3) {
            out.write(1 - run)
            out.write(src[off + i].toInt())
            i += run
            continue
        }
        var lit = 0
        while (i + lit < len && lit < 128) {
            val k = off + i + lit
            if (i + lit + 2 < len && src[k] == src[k + 1] && src[k] == src[k + 2]) break
            lit++
        }
        out.write(lit - 1)
        out.write(src, off + i, lit)
        i += lit
    }
}

// A w × h plane, RLE compressed: (row lengths, 2 bytes each; packed rows).
private fun rle(plane: ByteArray, w: Int, h: Int): Pair<ByteArray, ByteArray> {
    val counts = java.io.ByteArrayOutputStream(2 * h)
    val data = java.io.ByteArrayOutputStream()
    for (y in 0 until h) {
        val before = data.size()
        packBits(plane, y * w, w, data)
        val len = data.size() - before
        counts.write(len shr 8)
        counts.write(len)
    }
    return counts.toByteArray() to data.toByteArray()
}

// Photoshop file, 8 bit RGB, RLE compressed like Photoshop's own files. Every layer covers the whole canvas; masks
// are applied to the pixels, adjustment layers are left out. Groups become Photoshop groups (one level, like here);
// a group's blend mode stays as it is, "Hindurchwirken" is Photoshop's "pass" in the group marker.
// The paper becomes the bottom layer "Papier".
// All channels are compressed in memory first, because the layer records before them need their sizes.
fun writePsd(out: OutputStream, p: PaintView.Project, merged: Bitmap) {
    val w = p.w
    val h = p.h
    val n = w * h
    // Bottom first: the end marker, the group's layers, then the group itself.
    val layers = arrayListOf(PsdLayer("Papier", null, p.paper, 1f, BlendMode.SRC_OVER, false, true, false))
    var open: PaintView.Group? = null
    fun close() {
        val g = open ?: return
        layers += PsdLayer(g.name, null, 0, g.opacity, g.blend, false, g.visible, false, if (g.collapsed) 2 else 1, g.passThrough)
        open = null
    }
    for (l in p.layers) {
        if (l.group !== open) {
            close()
            l.group?.let {
                layers += PsdLayer("</Layer group>", null, 0, 1f, BlendMode.SRC_OVER, false, true, false, 3)
                open = it
            }
        }
        shownPixels(l)?.let { layers += PsdLayer(l.name, it, 0, l.opacity, l.blend, l.clip, l.visible, l.lockAlpha) }
    }
    close()
    fun pascal(s: String): ByteArray {
        val b = s.take(255).map { c -> if (c.code in 32..255) c.code.toByte() else '?'.code.toByte() }.toByteArray()
        val size = (1 + b.size + 3) / 4 * 4
        return ByteArray(size).also { it[0] = b.size.toByte(); b.copyInto(it, 1) }
    }
    // Unicode layer name ("luni"), so umlauts survive.
    fun luni(s: String): ByteArray {
        val dataLen = (4 + 2 * s.length + 3) / 4 * 4
        val o = java.io.ByteArrayOutputStream()
        DataOutputStream(o).apply {
            writeBytes("8BIMluni")
            writeInt(dataLen)
            writeInt(s.length)
            writeChars(s)
            repeat(dataLen - 4 - 2 * s.length) { writeByte(0) }
        }
        return o.toByteArray()
    }
    val px = IntArray(n)
    val plane = ByteArray(n)
    // Channel planes of a bitmap (or a single color), each RLE compressed.
    fun planes(src: Bitmap?, color: Int, shifts: IntArray): List<Pair<ByteArray, ByteArray>> {
        if (src != null) src.getPixels(px, 0, w, 0, 0, w, h) else px.fill(color or 0xFF000000.toInt())
        return shifts.map { s ->
            for (k in 0 until n) plane[k] = (px[k] ushr s).toByte()
            rle(plane, w, h)
        }
    }
    // Group markers have no pixels: an empty rectangle and four empty channels.
    val channels = layers.map { if (it.section != 0) null else planes(it.pixels, it.color, intArrayOf(24, 16, 8, 0)) }
    val mergedPlanes = planes(merged, 0, intArrayOf(16, 8, 0))
    // Group markers: "lsct" with the type and, for the group itself, its blend mode.
    fun lsct(l: PsdLayer): ByteArray {
        if (l.section == 0) return ByteArray(0)
        val o = java.io.ByteArrayOutputStream()
        DataOutputStream(o).apply {
            writeBytes("8BIMlsct")
            if (l.section == 3) {
                writeInt(4)
                writeInt(3)
            } else {
                writeInt(12)
                writeInt(l.section)
                writeBytes("8BIM")
                writeBytes(if (l.passThrough) "pass" else PSD_BLENDS[l.blend] ?: "norm")
            }
        }
        return o.toByteArray()
    }
    val extras = layers.map { pascal(it.name) + luni(it.name) + lsct(it) }
    val recordSize = extras.map { 16 + 2 + 4 * 6 + 4 + 4 + 4 + 4 + 8 + it.size }
    val dataSize = channels.sumOf { ch -> ch?.sumOf { (c, d) -> 2L + c.size + d.size } ?: (4 * 2L) }
    val rawInfo = 2L + recordSize.sum() + dataSize
    val layerInfo = rawInfo + rawInfo % 2
    DataOutputStream(BufferedOutputStream(out, 1 shl 16)).use { d ->
        d.writeBytes("8BPS")
        d.writeShort(1)
        repeat(6) { d.writeByte(0) }
        d.writeShort(3)
        d.writeInt(h)
        d.writeInt(w)
        d.writeShort(8)
        d.writeShort(3) // RGB
        d.writeInt(0) // color mode data
        d.writeInt(0) // image resources
        d.writeInt((4 + layerInfo + 4).toInt())
        d.writeInt(layerInfo.toInt())
        d.writeShort(layers.size)
        layers.forEachIndexed { i, l ->
            val ch = channels[i]
            d.writeInt(0); d.writeInt(0); d.writeInt(if (ch == null) 0 else h); d.writeInt(if (ch == null) 0 else w)
            d.writeShort(4)
            intArrayOf(-1, 0, 1, 2).forEachIndexed { c, id ->
                d.writeShort(id)
                d.writeInt(ch?.get(c)?.let { (counts, data) -> 2 + counts.size + data.size } ?: 2)
            }
            d.writeBytes("8BIM")
            d.writeBytes(PSD_BLENDS[l.blend] ?: "norm")
            d.writeByte((l.opacity * 255).toInt())
            d.writeByte(if (l.clip) 1 else 0)
            // 0x18 on group markers: "pixel data irrelevant", as Photoshop writes them.
            d.writeByte((if (l.lockAlpha) 1 else 0) or (if (l.visible) 0 else 2) or (if (l.section != 0) 0x18 else 0))
            d.writeByte(0)
            d.writeInt(8 + extras[i].size)
            d.writeInt(0) // layer mask data
            d.writeInt(0) // blending ranges
            d.write(extras[i])
        }
        for (ch in channels) {
            if (ch == null) repeat(4) { d.writeShort(0) } // raw, no rows
            else for ((counts, data) in ch) {
                d.writeShort(1) // RLE
                d.write(counts)
                d.write(data)
            }
        }
        if (rawInfo % 2 == 1L) d.writeByte(0)
        d.writeInt(0) // global layer mask info
        // Merged picture (what other apps show as a preview): RLE, all row lengths first, then the rows.
        d.writeShort(1)
        for ((counts, _) in mergedPlanes) d.write(counts)
        for ((_, data) in mergedPlanes) d.write(data)
    }
}

private class Counting(input: InputStream) : FilterInputStream(input) {
    var pos = 0L
    override fun read(): Int = super.read().also { if (it >= 0) pos++ }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) pos += it }
    override fun skip(n: Long): Long = super.skip(n).also { pos += it }
}

private fun DataInputStream.skipFully(n: Long) {
    var left = n
    while (left > 0) {
        val s = skip(left)
        if (s <= 0) {
            if (read() < 0) throw EOFException()
            left--
        } else {
            left -= s
        }
    }
}

private fun DataInputStream.key() = String(ByteArray(4).also { readFully(it) }, Charsets.ISO_8859_1)

// Reads h rows of w bytes, raw (compression 0) or PackBits (1). RLE row lengths come first (one per row).
private fun DataInputStream.plane(compression: Int, w: Int, h: Int, counts: IntArray?, countAt: Int): ByteArray {
    val out = ByteArray(w * h)
    if (compression == 0) {
        readFully(out)
        return out
    }
    for (y in 0 until h) {
        val len = counts!![countAt + y]
        val src = ByteArray(len).also { readFully(it) }
        var i = 0
        var x = 0
        val base = y * w
        while (i < len && x < w) {
            val c = src[i++].toInt()
            if (c >= 0) {
                for (k in 0..c) if (i < len && x < w) out[base + x++] = src[i++] else i++
            } else if (c != -128) {
                val v = if (i < len) src[i++] else 0
                for (k in 0..-c) if (x < w) out[base + x++] = v
            }
        }
    }
    return out
}

// Photoshop file (8 bit RGB, raw or RLE) as a project: each pixel layer becomes a layer. Groups stay groups, one
// level: a group around another group is dropped (its layers keep no group of it, its settings are lost).
// Without layers the merged picture becomes the only layer. Sizes are checked before anything is allocated.
fun readPsd(input: InputStream): PaintView.Project {
    val c = Counting(BufferedInputStream(input, 1 shl 16))
    val d = DataInputStream(c)
    require(d.key() == "8BPS") { "keine PSD-Datei" }
    require(d.readUnsignedShort() == 1) { "PSB (große PSD) wird nicht unterstützt" }
    d.skipFully(6)
    val channels = d.readUnsignedShort()
    val h = d.readInt()
    val w = d.readInt()
    require(d.readUnsignedShort() == 8) { "nur 8 Bit pro Kanal" }
    require(d.readUnsignedShort() == 3) { "nur RGB-Farben" }
    require(w in 1..MAX_SIDE && h in 1..MAX_SIDE && w.toLong() * h <= MAX_PIXELS) { "ungültige Bildgröße ${w}×$h" }
    d.skipFully(d.readInt().toLong() and 0xFFFFFFFFL)
    d.skipFully(d.readInt().toLong() and 0xFFFFFFFFL)
    val lmLen = d.readInt().toLong() and 0xFFFFFFFFL
    val lmEnd = c.pos + lmLen
    val layers = ArrayList<PaintView.Layer>()
    if (lmLen >= 4) {
        val infoLen = d.readInt()
        if (infoLen > 0) {
            val count = Math.abs(d.readShort().toInt())
            require(count <= 1000) { "zu viele Ebenen" }
            class Rec(
                val r: Rect, val ch: List<Pair<Int, Long>>, val blend: String, val opacity: Int, val clip: Boolean,
                val flags: Int, var name: String, var section: Int,
            )
            val recs = List(count) {
                val top = d.readInt(); val left = d.readInt(); val bottom = d.readInt(); val right = d.readInt()
                val nch = d.readUnsignedShort()
                require(nch <= 64) { "ungültige Ebene" }
                val ch = List(nch) { d.readShort().toInt() to (d.readInt().toLong() and 0xFFFFFFFFL) }
                require(d.key() == "8BIM") { "ungültige Ebene" }
                var blend = d.key()
                val opacity = d.readUnsignedByte()
                val clip = d.readUnsignedByte() != 0
                val flags = d.readUnsignedByte()
                d.readUnsignedByte()
                val extraLen = d.readInt().toLong() and 0xFFFFFFFFL
                val extraEnd = c.pos + extraLen
                d.skipFully(d.readInt().toLong() and 0xFFFFFFFFL) // layer mask
                d.skipFully(d.readInt().toLong() and 0xFFFFFFFFL) // blending ranges
                val nameLen = d.readUnsignedByte()
                var name = String(ByteArray(nameLen).also { d.readFully(it) }, Charsets.ISO_8859_1)
                d.skipFully(((1 + nameLen + 3) / 4 * 4 - 1 - nameLen).toLong())
                var section = 0 // lsct type: 1, 2 = group (open, closed), 3 = end marker below its layers
                while (extraEnd - c.pos >= 12) {
                    d.key() // 8BIM / 8B64
                    val key = d.key()
                    val len = d.readInt().toLong() and 0xFFFFFFFFL
                    val end = c.pos + len
                    if (end > extraEnd) break
                    when (key) {
                        "luni" -> {
                            val chars = d.readInt()
                            if (chars in 0..((len - 4) / 2)) name = String(CharArray(chars) { d.readChar() })
                        }
                        "lsct" -> if (len >= 4) {
                            section = d.readInt()
                            if (len >= 12) {
                                d.key() // 8BIM
                                blend = d.key() // the group's; the record's own can differ ("norm" for "pass")
                            }
                        }
                    }
                    d.skipFully(end - c.pos)
                }
                d.skipFully(extraEnd - c.pos)
                Rec(Rect(left, top, right, bottom), ch, blend, opacity, clip, flags, name, section)
            }
            val blends = PSD_BLENDS.entries.associate { (k, v) -> v to k }
            val starts = ArrayList<Int>() // layers.size at each open end marker, innermost last
            for (rec in recs) {
                val rw = rec.r.width()
                val rh = rec.r.height()
                val keep = rec.section == 0 && rw >= 0 && rh >= 0 && rw.toLong() * rh <= MAX_PIXELS
                var px: IntArray? = null
                for ((id, len) in rec.ch) {
                    val start = c.pos
                    val comp = d.readUnsignedShort()
                    if (keep && id >= -1 && id <= 2 && (comp == 0 || comp == 1) && rw > 0 && rh > 0) {
                        val counts = if (comp == 1) IntArray(rh) { d.readUnsignedShort() } else null
                        val bytes = d.plane(comp, rw, rh, counts, 0)
                        val p = px ?: IntArray(rw * rh) { 0xFF000000.toInt() }.also { px = it }
                        val shift = if (id == -1) 24 else 16 - 8 * id
                        val mask = (0xFF shl shift).inv()
                        for (k in p.indices) p[k] = (p[k] and mask) or ((bytes[k].toInt() and 255) shl shift)
                    }
                    d.skipFully(start + len - c.pos)
                }
                when (rec.section) {
                    3 -> starts += layers.size
                    1, 2 -> {
                        // The group's layers are those since its end marker. One that already has a group lies in a
                        // group inside this one; then this group is dropped, so every group stays in one piece.
                        val from = starts.removeLastOrNull()
                        val mine = from?.let { layers.subList(it, layers.size) }.orEmpty()
                        if (mine.isNotEmpty() && mine.all { it.group == null }) {
                            val g = PaintView.Group(rec.name.ifBlank { "Gruppe" }).apply {
                                opacity = rec.opacity / 255f
                                blend = blends[rec.blend] ?: BlendMode.SRC_OVER
                                passThrough = rec.blend == "pass"
                                visible = rec.flags and 2 == 0
                                collapsed = rec.section == 2
                            }
                            for (l in mine) l.group = g
                        }
                    }
                }
                if (!keep) continue
                require(layers.size < MAX_LAYERS) { "mehr als $MAX_LAYERS Ebenen" }
                val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                px?.let { Canvas(full).drawBitmap(Bitmap.createBitmap(it, rw, rh, Bitmap.Config.ARGB_8888), rec.r.left.toFloat(), rec.r.top.toFloat(), null) }
                layers += PaintView.Layer(rec.name.ifBlank { "Ebene ${layers.size + 1}" }, full, filled = true).apply {
                    opacity = rec.opacity / 255f
                    blend = blends[rec.blend] ?: BlendMode.SRC_OVER
                    clip = rec.clip
                    visible = rec.flags and 2 == 0
                    lockAlpha = rec.flags and 1 != 0
                }
            }
        }
    }
    if (layers.isEmpty()) {
        // No layers: the merged picture.
        d.skipFully(lmEnd - c.pos)
        val comp = d.readUnsignedShort()
        require(comp == 0 || comp == 1) { "Komprimierung $comp wird nicht unterstützt" }
        val counts = if (comp == 1) IntArray(channels * h) { d.readUnsignedShort() } else null
        val planes = (0 until minOf(channels, 4)).map { d.plane(comp, w, h, counts, it * h) }
        val px = IntArray(w * h) { k ->
            val a = if (planes.size > 3) planes[3][k].toInt() and 255 else 255
            Color.argb(a, planes[0][k].toInt() and 255, planes.getOrNull(1)?.get(k)?.toInt()?.and(255) ?: 0, planes.getOrNull(2)?.get(k)?.toInt()?.and(255) ?: 0)
        }
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.setPixels(px, 0, w, 0, 0, w, h)
        layers += PaintView.Layer("Ebene 1", b, filled = true)
    }
    return PaintView.Project(w, h, layers, layers.lastIndex, layers.size)
}

// --- Timelapse ---

// Picks evenly spaced frames (always keeping the first and last) so the 30 fps timelapse plus the final hold
// fits within targetSeconds. Returns frames unchanged when targetSeconds is null or already short enough.
fun <T> selectTimelapseFrames(frames: List<T>, targetSeconds: Int? = null, fps: Int = 30, holdFrames: Int = 60): List<T> {
    if (targetSeconds == null || frames.size <= 2) return frames
    val maxUnique = (targetSeconds * fps - holdFrames).coerceAtLeast(2)
    if (frames.size <= maxUnique) return frames
    val last = frames.lastIndex
    return List(maxUnique) { i ->
        val idx = ((i.toLong() * last) / (maxUnique - 1)).toInt().coerceIn(0, last)
        frames[idx]
    }
}

// Frames (JPEGs, oldest first) as an H.264 MP4 at 30 frames per second, each drawn fitted on white; the last frame
// stays for two seconds. Video size: long side up to 1280, both sides a multiple of 16.
// targetSeconds: optional cap (e.g. 30 for a 30-second social-media cut).
fun encodeTimelapse(frames: List<File>, out: FileDescriptor, targetSeconds: Int? = null) {
    val selected = selectTimelapseFrames(frames, targetSeconds)
    val first = selected.firstNotNullOfOrNull { BitmapFactory.decodeFile(it.path) } ?: error("keine Bilder")
    val s = minOf(1f, 1280f / maxOf(first.width, first.height))
    val w = maxOf(16, (first.width * s).toInt() / 16 * 16)
    val h = maxOf(16, (first.height * s).toInt() / 16 * 16)
    first.recycle()
    var codec: MediaCodec? = null
    var codecStarted = false
    var muxer: MediaMuxer? = null
    var track = -1
    val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also { codec = it }
        enc.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, w * h * 4)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        codecStarted = true
        val mux = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
        val info = MediaCodec.BufferInfo()
        // Hands finished video data to the muxer; returns true at the end of the stream.
        fun drain(): Boolean {
            while (true) {
                val i = enc.dequeueOutputBuffer(info, 10_000)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = mux.addTrack(enc.outputFormat)
                        mux.start()
                    }
                    i >= 0 -> {
                        val buf = enc.getOutputBuffer(i)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                            mux.writeSampleData(track, buf, info)
                        }
                        enc.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                    }
                }
            }
        }
        val canvas = Canvas(frame)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val px = IntArray(w * h)
        var n = 0L
        fun queue(eos: Boolean) {
            while (true) {
                val i = enc.dequeueInputBuffer(10_000)
                if (i < 0) {
                    drain()
                    continue
                }
                val pts = n * 1_000_000 / 30
                if (eos) {
                    enc.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    return
                }
                val img = enc.getInputImage(i)!!
                val (yp, up, vp) = img.planes
                for (y in 0 until h) for (x in 0 until w) {
                    val c = px[y * w + x]
                    val r = c shr 16 and 255
                    val g = c shr 8 and 255
                    val b = c and 255
                    yp.buffer.put(y * yp.rowStride + x * yp.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
                    if (y % 2 == 0 && x % 2 == 0) {
                        val o = y / 2
                        val p = x / 2
                        up.buffer.put(o * up.rowStride + p * up.pixelStride, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
                        vp.buffer.put(o * vp.rowStride + p * vp.pixelStride, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
                    }
                }
                val bufSize = enc.getInputBuffer(i)?.capacity() ?: (w * h * 3 / 2)
                enc.queueInputBuffer(i, 0, bufSize, pts, 0)
                n++
                drain()
                return
            }
        }
        var last = false
        for ((k, f) in selected.withIndex()) {
            val b = BitmapFactory.decodeFile(f.path) ?: continue
            canvas.drawColor(Color.WHITE)
            val fs = minOf(w.toFloat() / b.width, h.toFloat() / b.height)
            val dw = b.width * fs
            val dh = b.height * fs
            canvas.drawBitmap(b, null, android.graphics.RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
            b.recycle()
            frame.getPixels(px, 0, w, 0, 0, w, h)
            last = k == selected.lastIndex
            repeat(if (last) 60 else 1) { queue(false) }
        }
        if (n == 0L) error("keine Bilder")
        if (!last) repeat(60) { queue(false) }
        queue(true)
        while (!drain()) { /* until end of stream */ }
    } finally {
        if (codecStarted) runCatching { codec?.stop() }
        runCatching { codec?.release() }
        if (track >= 0) runCatching { muxer?.stop() }
        runCatching { muxer?.release() }
        frame.recycle()
    }
}
