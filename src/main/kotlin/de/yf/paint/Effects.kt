package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Non-destructive layer effects: drop shadow, outer outline (stroke), outer glow.
// All fields are immutable data classes so Undo/Redo (Setting ops) and GPU cache keys compare by value.

data class DropShadow(
    val enabled: Boolean = false,
    val color: Int = 0xFF000000.toInt(),
    val opacity: Float = 0.45f,
    val blur: Float = 16f,    // 0..80 px
    val offsetX: Float = 8f,  // -100..100 px
    val offsetY: Float = 12f, // -100..100 px
)

data class LayerStroke(
    val enabled: Boolean = false,
    val color: Int = 0xFFFFFFFF.toInt(),
    val opacity: Float = 1f,
    val width: Float = 8f,    // 1..48 px
)

data class OuterGlow(
    val enabled: Boolean = false,
    val color: Int = 0xFFFFD54F.toInt(),
    val opacity: Float = 0.7f,
    val blur: Float = 24f,    // 1..100 px
)

data class LayerEffects(
    val shadow: DropShadow = DropShadow(),
    val stroke: LayerStroke = LayerStroke(),
    val glow: OuterGlow = OuterGlow(),
) {
    val active: Boolean get() = shadow.enabled || stroke.enabled || glow.enabled

    // Scales spatial parameters (blur, offset, width) when the canvas is resized or rendered at preview scale.
    fun scale(k: Float): LayerEffects = copy(
        shadow = shadow.copy(
            blur = (shadow.blur * k).coerceIn(0f, MAX_SHADOW_BLUR),
            offsetX = (shadow.offsetX * k).coerceIn(-MAX_SHADOW_OFFSET, MAX_SHADOW_OFFSET),
            offsetY = (shadow.offsetY * k).coerceIn(-MAX_SHADOW_OFFSET, MAX_SHADOW_OFFSET),
        ),
        stroke = stroke.copy(
            width = (stroke.width * k).coerceIn(1f, MAX_STROKE_WIDTH),
        ),
        glow = glow.copy(
            blur = (glow.blur * k).coerceIn(1f, MAX_GLOW_BLUR),
        ),
    )

    // The shadow turns along when the whole picture does.
    fun turned(clockwise: Boolean): LayerEffects = copy(
        shadow = if (clockwise) shadow.copy(offsetX = -shadow.offsetY, offsetY = shadow.offsetX)
        else shadow.copy(offsetX = shadow.offsetY, offsetY = -shadow.offsetX),
    )

    companion object {
        const val MAX_SHADOW_BLUR = 80f
        const val MAX_SHADOW_OFFSET = 100f
        const val MAX_STROKE_WIDTH = 48f
        const val MAX_GLOW_BLUR = 100f
    }
}

// Two-pass separable 1D Euclidean distance transform on the GPU (Android 13+, AGSL) for circular outer outlines.
// Pass 1 scans horizontally (O(width) per pixel, breaking early once a solid pixel is hit) and encodes
// (dx / (w + 1), bestAlpha, 0, 1) with a = 1 so premultiplication preserves 8-bit precision.
private const val STROKE_PASS1_SHADER = """
uniform shader content;
uniform float2 size;
uniform float width;
half4 main(float2 xy) {
    float w = clamp(width, 1.0, 48.0);
    int iw = int(ceil(w));
    float scale = w + 1.0;
    float best = scale;
    float bestA = 0.0;
    float c0 = float(content.eval(xy).a);
    if (c0 > 0.05) {
        best = (1.0 - c0) * 1.5;
        bestA = c0;
    }
    for (int i = 1; i <= 48; i++) {
        if (i > iw) break;
        float fi = float(i);
        if (fi >= best) break;
        float a = 0.0;
        if (xy.x + fi < size.x) a = max(a, float(content.eval(xy + float2(fi, 0.0)).a));
        if (xy.x - fi >= 0.0) a = max(a, float(content.eval(xy - float2(fi, 0.0)).a));
        if (a > 0.05) {
            float d = fi + (1.0 - a) * 1.5;
            if (d < best) {
                best = d;
                bestA = max(bestA, a);
            }
        }
    }
    return half4(half(clamp(best / scale, 0.0, 1.0)), half(bestA), 0.0, 1.0);
}
"""

// Pass 2 scans vertically over Pass 1's horizontal distances and computes exact Euclidean distance sqrt(dx^2 + dy^2),
// breaking as soon as |dy| >= best. Outputs premultiplied anti-aliased stroke color.
private const val STROKE_PASS2_SHADER = """
uniform shader content;
uniform float2 size;
uniform float width;
uniform float4 color;
half4 main(float2 xy) {
    float w = clamp(width, 1.0, 48.0);
    int iw = int(ceil(w));
    float scale = w + 1.0;
    float best = scale;
    float bestA = 0.0;
    for (int j = 0; j <= 48; j++) {
        if (j > iw) break;
        float fj = float(j);
        if (fj >= best) break;
        if (xy.y + fj < size.y) {
            half4 h = content.eval(xy + float2(0.0, fj));
            if (h.g > 0.01) {
                float d = length(float2(float(h.r) * scale, fj));
                if (d < best) {
                    best = d;
                    bestA = max(bestA, float(h.g));
                }
            }
        }
        if (j > 0 && xy.y - fj >= 0.0) {
            half4 h = content.eval(xy - float2(0.0, fj));
            if (h.g > 0.01) {
                float d = length(float2(float(h.r) * scale, fj));
                if (d < best) {
                    best = d;
                    bestA = max(bestA, float(h.g));
                }
            }
        }
    }
    float a = clamp(w + 0.5 - best, 0.0, 1.0) * clamp(bestA * 2.0, 0.0, 1.0) * color.a;
    return half4(half3(color.rgb) * half(a), half(a));
}
"""

object Effects {
    // Converts our CPU 3x box-blur radius to Skia's RenderEffect blur radius (same sigma mapping as PaintView.filterEffect).
    private fun blurRadius(r: Float): Float {
        val ri = r.roundToInt()
        if (ri <= 0) return 0f
        return maxOf(0f, (sqrt(ri * (ri + 1f)) - 0.5f) / 0.57735f)
    }

    // GPU RenderEffect for drop shadow or outer glow (API 31+): solid tint + Gaussian blur with transparent edges.
    fun tintBlurEffect(color: Int, blur: Float): RenderEffect? {
        if (Build.VERSION.SDK_INT < 31) return null
        val tint = RenderEffect.createColorFilterEffect(
            BlendModeColorFilter(color or 0xFF000000.toInt(), BlendMode.SRC_IN),
        )
        val r = blurRadius(blur)
        return if (r > 0f) RenderEffect.createBlurEffect(r, r, tint, Shader.TileMode.DECAL) else tint
    }

    // GPU RenderEffect for circular outer outline (API 33+, 2-pass separable EDT).
    fun strokeEffect(stroke: LayerStroke, docW: Int, docH: Int): RenderEffect? {
        if (Build.VERSION.SDK_INT < 33) return null
        val w = stroke.width.coerceIn(1f, LayerEffects.MAX_STROKE_WIDTH)
        val s1 = RuntimeShader(STROKE_PASS1_SHADER).apply {
            setFloatUniform("size", docW.toFloat(), docH.toFloat())
            setFloatUniform("width", w)
        }
        val s2 = RuntimeShader(STROKE_PASS2_SHADER).apply {
            setFloatUniform("size", docW.toFloat(), docH.toFloat())
            setFloatUniform("width", w)
            setFloatUniform(
                "color",
                Color.red(stroke.color) / 255f,
                Color.green(stroke.color) / 255f,
                Color.blue(stroke.color) / 255f,
                stroke.opacity.coerceIn(0f, 1f),
            )
        }
        return RenderEffect.createChainEffect(
            RenderEffect.createRuntimeShaderEffect(s2, "content"),
            RenderEffect.createRuntimeShaderEffect(s1, "content"),
        )
    }

    // Whether all enabled effects in `fx` can run natively on the GPU at this API level.
    fun canUseGpu(fx: LayerEffects): Boolean {
        if ((fx.shadow.enabled || fx.glow.enabled) && Build.VERSION.SDK_INT < 31) return false
        if (fx.stroke.enabled && Build.VERSION.SDK_INT < 33) return false
        return true
    }

    // CPU renderer for export, previews, mergeDown, and older Android versions.
    // Draws drop shadow, outer glow, outline, and finally `src` itself into a new ARGB_8888 bitmap of the same size.
    fun renderCpu(src: Bitmap, fx: LayerEffects, scale: Float = 1f): Bitmap {
        val scaled = if (scale == 1f) fx else fx.scale(scale)
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (!scaled.active) {
            Canvas(out).drawBitmap(src, 0f, 0f, null)
            return out
        }
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val alpha = IntArray(w * h) { px[it] ushr 24 }
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        if (scaled.shadow.enabled && scaled.shadow.opacity > 0f) {
            val s = scaled.shadow
            val a = blurAlpha(alpha, w, h, s.blur)
            val bmp = tintBitmap(a, w, h, s.color, s.opacity)
            canvas.drawBitmap(bmp, s.offsetX, s.offsetY, paint)
            bmp.recycle()
        }
        if (scaled.glow.enabled && scaled.glow.opacity > 0f) {
            val g = scaled.glow
            val a = blurAlpha(alpha, w, h, g.blur)
            val bmp = tintBitmap(a, w, h, g.color, g.opacity)
            canvas.drawBitmap(bmp, 0f, 0f, paint)
            bmp.recycle()
        }
        if (scaled.stroke.enabled && scaled.stroke.opacity > 0f) {
            val st = scaled.stroke
            val a = outlineAlpha(alpha, w, h, st.width)
            val bmp = tintBitmap(a, w, h, st.color, st.opacity)
            canvas.drawBitmap(bmp, 0f, 0f, paint)
            bmp.recycle()
        }
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    // Tints an 0..255 alpha array with `color` and `opacity` into an ARGB_8888 bitmap.
    private fun tintBitmap(alpha: IntArray, w: Int, h: Int, color: Int, opacity: Float): Bitmap {
        val rgb = color and 0x00FFFFFF
        val k = opacity.coerceIn(0f, 1f)
        val out = IntArray(alpha.size) { i ->
            val a = (alpha[i] * k).roundToInt().coerceIn(0, 255)
            if (a == 0) 0 else (a shl 24) or rgb
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    // Pure alpha blur (reuses Filters.boxBlur, O(w*h) regardless of radius). Testable on JVM.
    internal fun blurAlpha(srcAlpha: IntArray, w: Int, h: Int, blur: Float): IntArray {
        val out = srcAlpha.copyOf()
        val r = blur.roundToInt()
        if (r >= 1) Filters.boxBlur(out, w, h, r)
        return out
    }

    // Exact 2-pass O(w*h) Euclidean distance transform (Felzenszwalb & Huttenlocher) for circular outlines on CPU.
    // Matches the GPU 2-pass EDT outline shader; pure Kotlin IntArray so it is unit-testable on the JVM.
    internal fun outlineAlpha(srcAlpha: IntArray, w: Int, h: Int, width: Float): IntArray {
        val radius = width.coerceIn(1f, LayerEffects.MAX_STROKE_WIDTH)
        val inf = 1e12f
        val d = FloatArray(w * h) { i ->
            val a = srcAlpha[i]
            if (a > 12) {
                val e = (1f - a / 255f) * 1.5f
                e * e
            } else inf
        }
        val maxDim = maxOf(w, h)
        val f = FloatArray(maxDim)
        val out1d = FloatArray(maxDim)
        val v = IntArray(maxDim)
        val z = FloatArray(maxDim + 1)

        // Pass 1: horizontal 1D squared EDT per row.
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) f[x] = d[row + x]
            edt1d(f, out1d, v, z, w)
            for (x in 0 until w) d[row + x] = out1d[x]
        }
        // Pass 2: vertical 1D squared EDT per column.
        for (x in 0 until w) {
            for (y in 0 until h) f[y] = d[y * w + x]
            edt1d(f, out1d, v, z, h)
            for (y in 0 until h) d[y * w + x] = out1d[y]
        }
        val maxDistSq = (radius + 0.5f) * (radius + 0.5f)
        return IntArray(w * h) { i ->
            val d2 = d[i]
            if (d2 >= maxDistSq) 0
            else ((radius + 0.5f - sqrt(d2)).coerceIn(0f, 1f) * 255f).roundToInt()
        }
    }

    // 1D squared Euclidean distance transform in O(n) via lower envelope of parabolas.
    private fun edt1d(f: FloatArray, dst: FloatArray, v: IntArray, z: FloatArray, n: Int) {
        if (n <= 0) return
        val inf = 1e12f
        var k = -1
        for (q in 0 until n) {
            val fq = f[q]
            if (fq >= 1e11f) continue
            if (k < 0) {
                k = 0
                v[0] = q
                z[0] = Float.NEGATIVE_INFINITY
                z[1] = Float.POSITIVE_INFINITY
                continue
            }
            var s: Float
            while (true) {
                val vk = v[k]
                s = ((fq + q * q) - (f[vk] + vk * vk)) / (2f * (q - vk))
                if (s > z[k]) break
                k--
                if (k < 0) break
            }
            k++
            v[k] = q
            z[k] = if (k == 0) Float.NEGATIVE_INFINITY else s
            z[k + 1] = Float.POSITIVE_INFINITY
        }
        if (k < 0) {
            for (q in 0 until n) dst[q] = inf
            return
        }
        var j = 0
        for (q in 0 until n) {
            while (z[j + 1] < q) j++
            val vk = v[j]
            val dx = q - vk
            dst[q] = dx * dx + f[vk]
        }
    }
}
