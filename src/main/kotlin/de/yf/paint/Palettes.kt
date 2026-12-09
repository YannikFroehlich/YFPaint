package de.yf.paint

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

// Named color palettes, color harmonies and automatic color extraction from an image.
// Pure Kotlin RGB/HSV math so harmonies and extraction are unit-testable on the JVM.

data class NamedPalette(var name: String, val colors: MutableList<Int>)

enum class HarmonyKind(val label: String, val shortLabel: String) {
    COMPLEMENT("Komplementär", "Kompl."),
    ANALOG("Analog", "Analog"),
    TRIAD("Triade", "Triade"),
    SPLIT("Split-Komplementär", "Split"),
    TETRAD("Tetradisch", "Tetrad."),
}

object Palettes {
    private const val OPAQUE = 0xFF000000.toInt()

    val PASTEL_COLORS = listOf(
        0xFFFFB3BA.toInt(), 0xFFFFDFBA.toInt(), 0xFFFFFFBA.toInt(), 0xFFBAFFC9.toInt(),
        0xFFBAE1FF.toInt(), 0xFFD7BAFF.toInt(), 0xFFFFC8E2.toInt(), 0xFFF5EFE6.toInt(),
    )

    val SKIN_COLORS = listOf(
        0xFFFDE7D6.toInt(), 0xFFF5CFAF.toInt(), 0xFFE3B18A.toInt(), 0xFFC6865A.toInt(),
        0xFFA0633C.toInt(), 0xFF7B4828.toInt(), 0xFF532F1B.toInt(), 0xFFD98A7C.toInt(),
    )

    fun defaultPalettes(standardColors: List<Int>): MutableList<NamedPalette> = mutableListOf(
        NamedPalette("Standard", standardColors.toMutableList()),
        NamedPalette("Pastell", PASTEL_COLORS.toMutableList()),
        NamedPalette("Hauttöne", SKIN_COLORS.toMutableList()),
    )

    // Computes color harmonies around `color` using pure HSV hue rotation.
    fun harmony(color: Int, kind: HarmonyKind): List<Int> {
        val (h, s, v) = rgbToHsv(color)
        val shifts = when (kind) {
            HarmonyKind.COMPLEMENT -> floatArrayOf(0f, 180f)
            HarmonyKind.ANALOG -> floatArrayOf(-30f, 0f, 30f)
            HarmonyKind.TRIAD -> floatArrayOf(0f, 120f, 240f)
            HarmonyKind.SPLIT -> floatArrayOf(0f, 150f, 210f)
            HarmonyKind.TETRAD -> floatArrayOf(0f, 90f, 180f, 270f)
        }
        return shifts.map { d -> hsvToRgb((h + d + 360f) % 360f, s, v) }
    }

    // Extracts up to `count` distinct representative colors from an ARGB pixel array (downsampled image).
    // Uses 5-bit RGB bucketing + farthest-color seeding + k-means refinement: < 5 ms for a 64x64 preview.
    fun extractFromPixels(pixels: IntArray, count: Int = 8): List<Int> {
        if (count <= 0 || pixels.isEmpty()) return emptyList()
        // Histogram in 32x32x32 RGB space (ignores nearly transparent pixels).
        val hist = HashMap<Int, LongArray>() // key -> [count, sumR, sumG, sumB]
        for (px in pixels) {
            if ((px ushr 24) < 128) continue
            val r = px shr 16 and 255
            val g = px shr 8 and 255
            val b = px and 255
            val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
            val acc = hist.getOrPut(key) { LongArray(4) }
            acc[0]++
            acc[1] += r
            acc[2] += g
            acc[3] += b
        }
        if (hist.isEmpty()) return emptyList()

        // Representative weighted points sorted by frequency (cap to top 256 buckets for speed).
        class Bucket(val r: Float, val g: Float, val b: Float, val w: Float)
        val buckets = hist.values
            .sortedByDescending { it[0] }
            .take(256)
            .map { a -> Bucket(a[1].toFloat() / a[0], a[2].toFloat() / a[0], a[3].toFloat() / a[0], a[0].toFloat()) }

        val k = minOf(count, buckets.size)
        val cr = FloatArray(k)
        val cg = FloatArray(k)
        val cb = FloatArray(k)

        // Seed 0: most frequent color; subsequent seeds maximize (distance^2 * sqrt(weight)) for vivid diversity.
        cr[0] = buckets[0].r; cg[0] = buckets[0].g; cb[0] = buckets[0].b
        for (c in 1 until k) {
            var bestIdx = 0
            var bestScore = -1f
            for (i in buckets.indices) {
                val bk = buckets[i]
                var minD2 = Float.MAX_VALUE
                for (j in 0 until c) {
                    val dr = bk.r - cr[j]
                    val dg = bk.g - cg[j]
                    val db = bk.b - cb[j]
                    val d2 = dr * dr + dg * dg + db * db
                    if (d2 < minD2) minD2 = d2
                }
                val score = minD2 * kotlin.math.sqrt(bk.w)
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
            cr[c] = buckets[bestIdx].r; cg[c] = buckets[bestIdx].g; cb[c] = buckets[bestIdx].b
        }

        // 6 weighted k-means iterations.
        val sumR = FloatArray(k)
        val sumG = FloatArray(k)
        val sumB = FloatArray(k)
        val sumW = FloatArray(k)
        repeat(6) {
            sumR.fill(0f); sumG.fill(0f); sumB.fill(0f); sumW.fill(0f)
            for (bk in buckets) {
                var best = 0
                var bestD2 = Float.MAX_VALUE
                for (j in 0 until k) {
                    val dr = bk.r - cr[j]
                    val dg = bk.g - cg[j]
                    val db = bk.b - cb[j]
                    val d2 = dr * dr + dg * dg + db * db
                    if (d2 < bestD2) {
                        bestD2 = d2
                        best = j
                    }
                }
                sumR[best] += bk.r * bk.w
                sumG[best] += bk.g * bk.w
                sumB[best] += bk.b * bk.w
                sumW[best] += bk.w
            }
            for (j in 0 until k) {
                if (sumW[j] > 0f) {
                    cr[j] = sumR[j] / sumW[j]
                    cg[j] = sumG[j] / sumW[j]
                    cb[j] = sumB[j] / sumW[j]
                }
            }
        }

        // Deduplicate very close centroids and sort cleanly: grays by brightness, then chromatic colors by hue.
        val out = ArrayList<Int>(k)
        for (j in 0 until k) {
            if (sumW[j] <= 0f) continue
            val rgb = OPAQUE or
                (cr[j].roundToInt().coerceIn(0, 255) shl 16) or
                (cg[j].roundToInt().coerceIn(0, 255) shl 8) or
                cb[j].roundToInt().coerceIn(0, 255)
            if (rgb !in out) out += rgb
        }
        return out.sortedWith(compareBy({ rgbToHsv(it)[1] >= 0.12f }, {
            val hsv = rgbToHsv(it)
            if (hsv[1] < 0.12f) hsv[2] else hsv[0]
        }))
    }

    fun encode(list: List<NamedPalette>): String = JSONArray(list.map { p ->
        JSONObject()
            .put("name", p.name)
            .put("colors", JSONArray(p.colors))
    }).toString()

    fun decode(json: String): MutableList<NamedPalette> {
        val arr = JSONArray(json)
        val out = ArrayList<NamedPalette>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.optString("name", "").trim().ifEmpty { "Palette ${i + 1}" }
            val cs = o.optJSONArray("colors") ?: JSONArray()
            val colors = MutableList(cs.length()) { k -> cs.getInt(k) or OPAQUE }
            out += NamedPalette(name, colors)
        }
        return out
    }

    internal fun rgbToHsv(color: Int): FloatArray {
        val r = (color shr 16 and 255) / 255f
        val g = (color shr 8 and 255) / 255f
        val b = (color and 255) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val s = if (max == 0f) 0f else d / max
        return floatArrayOf(h, s, max)
    }

    internal fun hsvToRgb(h: Float, s: Float, v: Float): Int {
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (rf, gf, bf) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        return OPAQUE or (r shl 16) or (g shl 8) or b
    }
}
