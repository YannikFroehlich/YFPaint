package de.yf.paint

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

// Multi-stop gradients for the gradient tool (linear, radial, sweep) and Gradient Map (filter + GPU adjustment layer).
// Pure Kotlin math so sampling, LUT generation, encoding and reversal are unit-testable on the JVM.

data class GradStop(val pos: Float, val color: Int)

data class GradSpec(val stops: List<GradStop>) {
    // Stops sorted by position in 0..1; always at least 2 stops.
    val normalized: List<GradStop> = stops
        .map { GradStop(it.pos.coerceIn(0f, 1f), it.color) }
        .sortedBy { it.pos }
        .let { list ->
            when {
                list.isEmpty() -> listOf(GradStop(0f, 0xFF000000.toInt()), GradStop(1f, 0xFFFFFFFF.toInt()))
                list.size == 1 -> listOf(GradStop(0f, list[0].color), GradStop(1f, list[0].color))
                else -> list
            }
        }

    fun reversed(): GradSpec = GradSpec(normalized.map { GradStop(1f - it.pos, it.color) }.reversed())

    fun colorsArray(): IntArray = IntArray(normalized.size) { normalized[it].color }
    fun positionsArray(): FloatArray = FloatArray(normalized.size) { normalized[it].pos }
}

data class NamedGradient(val name: String, val spec: GradSpec, val custom: Boolean = false)

object Gradients {
    private const val OPAQUE = 0xFF000000.toInt()
    const val MAX_STOPS = 12

    val PRESETS: List<NamedGradient> = listOf(
        NamedGradient("Sonnenuntergang", GradSpec(listOf(
            GradStop(0f, 0xFF1D1135.toInt()),
            GradStop(0.35f, 0xFF8F2D56.toInt()),
            GradStop(0.72f, 0xFFF46036.toInt()),
            GradStop(1f, 0xFFFFD166.toInt()),
        ))),
        NamedGradient("Ozean", GradSpec(listOf(
            GradStop(0f, 0xFF03045E.toInt()),
            GradStop(0.38f, 0xFF0077B6.toInt()),
            GradStop(0.72f, 0xFF00B4D8.toInt()),
            GradStop(1f, 0xFFCAF0F8.toInt()),
        ))),
        NamedGradient("Neon", GradSpec(listOf(
            GradStop(0f, 0xFF0B032D.toInt()),
            GradStop(0.38f, 0xFF843B62.toInt()),
            GradStop(0.72f, 0xFFF67E7D.toInt()),
            GradStop(1f, 0xFF48CAE4.toInt()),
        ))),
        NamedGradient("Gold", GradSpec(listOf(
            GradStop(0f, 0xFF1B120B.toInt()),
            GradStop(0.4f, 0xFF7F4F24.toInt()),
            GradStop(0.75f, 0xFFD4A373.toInt()),
            GradStop(1f, 0xFFFFF3B0.toInt()),
        ))),
        NamedGradient("Wald", GradSpec(listOf(
            GradStop(0f, 0xFF081C15.toInt()),
            GradStop(0.4f, 0xFF2D6A4F.toInt()),
            GradStop(0.75f, 0xFF74C69D.toInt()),
            GradStop(1f, 0xFFD8F3DC.toInt()),
        ))),
        NamedGradient("Wärmebild", GradSpec(listOf(
            GradStop(0f, 0xFF0D0887.toInt()),
            GradStop(0.35f, 0xFF9C179E.toInt()),
            GradStop(0.7f, 0xFFED7953.toInt()),
            GradStop(1f, 0xFFF0F921.toInt()),
        ))),
        NamedGradient("Duoton", GradSpec(listOf(
            GradStop(0f, 0xFF14213D.toInt()),
            GradStop(0.55f, 0xFFE5989B.toInt()),
            GradStop(1f, 0xFFFFF1E6.toInt()),
        ))),
        NamedGradient("Schwarz–Weiß", GradSpec(listOf(
            GradStop(0f, 0xFF000000.toInt()),
            GradStop(1f, 0xFFFFFFFF.toInt()),
        ))),
    )

    // Samples ARGB color at position t in 0..1 with linear channel interpolation.
    fun sample(spec: GradSpec, t: Float): Int {
        val s = spec.normalized
        val x = t.coerceIn(0f, 1f)
        if (x <= s.first().pos) return s.first().color
        if (x >= s.last().pos) return s.last().color
        var hi = 1
        while (hi < s.size && s[hi].pos < x) hi++
        val a = s[hi - 1]
        val b = s[hi]
        val span = b.pos - a.pos
        val k = if (span <= 1e-6f) 0f else ((x - a.pos) / span).coerceIn(0f, 1f)
        fun lerp(shift: Int): Int {
            val c0 = a.color ushr shift and 255
            val c1 = b.color ushr shift and 255
            return (c0 + (c1 - c0) * k).roundToInt().coerceIn(0, 255)
        }
        return (lerp(24) shl 24) or (lerp(16) shl 16) or (lerp(8) shl 8) or lerp(0)
    }

    // 256-entry opaque RGB LUT mapping Rec. 709 luminance (0..255) to the gradient's color.
    fun buildLut256(spec: GradSpec): IntArray = IntArray(256) { i ->
        sample(spec, i / 255f) or OPAQUE
    }

    // Lossless FloatArray encoding for FilterKind.GRADIENT_MAP (4 floats per stop: pos, r, g, b).
    fun encodeParams(spec: GradSpec): FloatArray {
        val s = spec.normalized.take(MAX_STOPS)
        return FloatArray(s.size * 4).also { out ->
            s.forEachIndexed { i, st ->
                val base = i * 4
                out[base] = st.pos
                out[base + 1] = (st.color shr 16 and 255).toFloat()
                out[base + 2] = (st.color shr 8 and 255).toFloat()
                out[base + 3] = (st.color and 255).toFloat()
            }
        }
    }

    fun decodeParams(params: FloatArray): GradSpec {
        val n = params.size / 4
        if (n < 2) return PRESETS[0].spec
        val stops = List(n.coerceAtMost(MAX_STOPS)) { i ->
            val base = i * 4
            val pos = params[base].takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: (i.toFloat() / (n - 1))
            val r = params[base + 1].takeIf { it.isFinite() }?.roundToInt()?.coerceIn(0, 255) ?: 0
            val g = params[base + 2].takeIf { it.isFinite() }?.roundToInt()?.coerceIn(0, 255) ?: 0
            val b = params[base + 3].takeIf { it.isFinite() }?.roundToInt()?.coerceIn(0, 255) ?: 0
            GradStop(pos, OPAQUE or (r shl 16) or (g shl 8) or b)
        }
        return GradSpec(stops)
    }

    // Applies a Gradient Map LUT to an ARGB pixel array in place, preserving each pixel's alpha.
    fun applyLut(pixels: IntArray, lut: IntArray) {
        for (i in pixels.indices) {
            val c = pixels[i]
            val a = c ushr 24
            if (a == 0) continue
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            // Rec. 709 luminance (0.2126*r + 0.7152*g + 0.0722*b), matching GRAD_MAP_SHADER.
            val lum = (0.2126f * r + 0.7152f * g + 0.0722f * b).roundToInt().coerceIn(0, 255)
            pixels[i] = (a shl 24) or (lut[lum] and 0x00FFFFFF)
        }
    }

    fun encodeSpecJson(spec: GradSpec): JSONArray = JSONArray(spec.normalized.map { st ->
        JSONObject().put("pos", st.pos.toDouble()).put("color", st.color)
    })

    fun decodeSpecJson(arr: JSONArray): GradSpec? {
        if (arr.length() < 2) return null
        val stops = ArrayList<GradStop>(arr.length().coerceAtMost(MAX_STOPS))
        for (i in 0 until arr.length().coerceAtMost(MAX_STOPS)) {
            val o = arr.getJSONObject(i)
            val pos = o.optDouble("pos", i.toDouble() / (arr.length() - 1)).toFloat()
            if (!pos.isFinite()) return null
            stops += GradStop(pos.coerceIn(0f, 1f), o.getInt("color"))
        }
        return GradSpec(stops)
    }

    fun encodeCustom(list: List<NamedGradient>): String = JSONArray(list.map { g ->
        JSONObject().put("name", g.name).put("stops", encodeSpecJson(g.spec))
    }).toString()

    fun decodeCustom(json: String): MutableList<NamedGradient> {
        val arr = JSONArray(json)
        val out = ArrayList<NamedGradient>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.optString("name", "").trim().ifEmpty { "Verlauf ${i + 1}" }
            val spec = o.optJSONArray("stops")?.let { decodeSpecJson(it) } ?: continue
            out += NamedGradient(name, spec, custom = true)
        }
        return out
    }
}
