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

// The layer's pixels as they show: with its mask applied. Adjustment layers have none (null).
private fun shownPixels(l: PaintView.Layer): Bitmap? {
    if (l.adjust != null) return null
    val m = l.mask ?: return l.bitmap
    return l.bitmap.copy(Bitmap.Config.ARGB_8888, true).also {
        Canvas(it).drawBitmap(m.bitmap, 0f, 0f, Paint().apply { blendMode = BlendMode.DST_IN })
    }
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
private class PsdLayer(
    val name: String, val pixels: Bitmap?, val color: Int, val opacity: Float, val blend: BlendMode,
    val clip: Boolean, val visible: Boolean, val lockAlpha: Boolean,
)

// Photoshop file, 8 bit RGB, uncompressed. Every layer covers the whole canvas; masks are applied to the pixels,
// adjustment layers are left out. The paper becomes the bottom layer "Papier".
// ponytail: raw channels (no RLE), so files are about width × height × 4 bytes per layer; add PackBits if size matters.
fun writePsd(out: OutputStream, p: PaintView.Project, merged: Bitmap) {
    val w = p.w
    val h = p.h
    val n = w * h
    val layers = listOf(PsdLayer("Papier", null, p.paper, 1f, BlendMode.SRC_OVER, false, true, false)) +
        p.layers.mapNotNull { l ->
            shownPixels(l)?.let { PsdLayer(l.name, it, 0, l.opacity, l.blend, l.clip, l.visible, l.lockAlpha) }
        }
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
    val extras = layers.map { pascal(it.name) + luni(it.name) }
    val recordSize = extras.map { 16 + 2 + 4 * 6 + 4 + 4 + 4 + 4 + 8 + it.size }
    var layerInfo = 2L + recordSize.sum() + layers.size * 4L * (2 + n)
    if (layerInfo % 2 == 1L) layerInfo++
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
            d.writeInt(0); d.writeInt(0); d.writeInt(h); d.writeInt(w)
            d.writeShort(4)
            for (ch in intArrayOf(-1, 0, 1, 2)) {
                d.writeShort(ch)
                d.writeInt(2 + n)
            }
            d.writeBytes("8BIM")
            d.writeBytes(PSD_BLENDS[l.blend] ?: "norm")
            d.writeByte((l.opacity * 255).toInt())
            d.writeByte(if (l.clip) 1 else 0)
            d.writeByte((if (l.lockAlpha) 1 else 0) or (if (l.visible) 0 else 2))
            d.writeByte(0)
            d.writeInt(8 + extras[i].size)
            d.writeInt(0) // layer mask data
            d.writeInt(0) // blending ranges
            d.write(extras[i])
        }
        val px = IntArray(n)
        val row = ByteArray(n)
        for (l in layers) {
            if (l.pixels != null) l.pixels.getPixels(px, 0, w, 0, 0, w, h) else px.fill(l.color or 0xFF000000.toInt())
            for (shift in intArrayOf(24, 16, 8, 0)) {
                d.writeShort(0) // raw
                for (k in 0 until n) row[k] = (px[k] ushr shift).toByte()
                d.write(row, 0, n)
            }
        }
        if ((2L + recordSize.sum() + layers.size * 4L * (2 + n)) % 2 == 1L) d.writeByte(0)
        d.writeInt(0) // global layer mask info
        // Merged picture (what other apps show as a preview), RGB planes.
        merged.getPixels(px, 0, w, 0, 0, w, h)
        d.writeShort(0)
        for (shift in intArrayOf(16, 8, 0)) {
            for (k in 0 until n) row[k] = (px[k] ushr shift).toByte()
            d.write(row, 0, n)
        }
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

// Photoshop file (8 bit RGB, raw or RLE) as a project: each pixel layer becomes a layer, groups are flattened away.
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
                val flags: Int, var name: String, var divider: Boolean,
            )
            val recs = List(count) {
                val top = d.readInt(); val left = d.readInt(); val bottom = d.readInt(); val right = d.readInt()
                val nch = d.readUnsignedShort()
                require(nch <= 64) { "ungültige Ebene" }
                val ch = List(nch) { d.readShort().toInt() to (d.readInt().toLong() and 0xFFFFFFFFL) }
                require(d.key() == "8BIM") { "ungültige Ebene" }
                val blend = d.key()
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
                var divider = false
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
                        "lsct" -> if (len >= 4) divider = d.readInt() != 0
                    }
                    d.skipFully(end - c.pos)
                }
                d.skipFully(extraEnd - c.pos)
                Rec(Rect(left, top, right, bottom), ch, blend, opacity, clip, flags, name, divider)
            }
            val blends = PSD_BLENDS.entries.associate { (k, v) -> v to k }
            for (rec in recs) {
                val rw = rec.r.width()
                val rh = rec.r.height()
                val keep = !rec.divider && rw >= 0 && rh >= 0 && rw.toLong() * rh <= MAX_PIXELS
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
                if (!keep) continue
                require(layers.size < MAX_LAYERS) { "mehr als $MAX_LAYERS Ebenen" }
                val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                px?.let { Canvas(full).drawBitmap(Bitmap.createBitmap(it, rw, rh, Bitmap.Config.ARGB_8888), rec.r.left.toFloat(), rec.r.top.toFloat(), null) }
                layers += PaintView.Layer(rec.name.ifBlank { "Ebene ${layers.size + 1}" }, full, full.copy(Bitmap.Config.ARGB_8888, false)).apply {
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
        val b = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        layers += PaintView.Layer("Ebene 1", b.copy(Bitmap.Config.ARGB_8888, true), b)
    }
    return PaintView.Project(w, h, layers, layers.lastIndex, layers.size)
}

// --- Timelapse ---

// Frames (JPEGs, oldest first) as an H.264 MP4 at 30 frames per second, each drawn fitted on white; the last frame
// stays for two seconds. Video size: long side up to 1280, both sides a multiple of 16.
fun encodeTimelapse(frames: List<File>, out: FileDescriptor) {
    val first = frames.firstNotNullOfOrNull { BitmapFactory.decodeFile(it.path) } ?: error("keine Bilder")
    val s = minOf(1f, 1280f / maxOf(first.width, first.height))
    val w = maxOf(16, (first.width * s).toInt() / 16 * 16)
    val h = maxOf(16, (first.height * s).toInt() / 16 * 16)
    first.recycle()
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, w * h * 4)
        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    codec.start()
    val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var track = -1
    val info = MediaCodec.BufferInfo()
    // Hands finished video data to the muxer; returns true at the end of the stream.
    fun drain(): Boolean {
        while (true) {
            val i = codec.dequeueOutputBuffer(info, 10_000)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                i >= 0 -> {
                    val buf = codec.getOutputBuffer(i)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
        }
    }
    val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val px = IntArray(w * h)
    var n = 0L
    fun queue(eos: Boolean) {
        while (true) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i < 0) {
                drain()
                continue
            }
            val pts = n * 1_000_000 / 30
            if (eos) {
                codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return
            }
            val img = codec.getInputImage(i)!!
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
            codec.queueInputBuffer(i, 0, w * h * 3 / 2, pts, 0)
            n++
            drain()
            return
        }
    }
    try {
        var last = false
        for ((k, f) in frames.withIndex()) {
            val b = BitmapFactory.decodeFile(f.path) ?: continue
            canvas.drawColor(Color.WHITE)
            val fs = minOf(w.toFloat() / b.width, h.toFloat() / b.height)
            val dw = b.width * fs
            val dh = b.height * fs
            canvas.drawBitmap(b, null, android.graphics.RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
            b.recycle()
            frame.getPixels(px, 0, w, 0, 0, w, h)
            last = k == frames.lastIndex
            repeat(if (last) 60 else 1) { queue(false) }
        }
        if (!last) repeat(60) { queue(false) }
        queue(true)
        while (!drain()) { /* until end of stream */ }
    } finally {
        codec.stop()
        codec.release()
        if (track >= 0) muxer.stop()
        muxer.release()
        frame.recycle()
    }
}
