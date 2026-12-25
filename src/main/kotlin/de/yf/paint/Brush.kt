package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class Tip(val label: String) { ROUND("Rund"), GRAIN("Körnig"), CHALK("Kreide"), SPLATTER("Spritzer"), BRISTLE("Borsten") }

// Pen response curves as gamma: 1 = linear, >1 = softer start, <1 = rises faster.
// Every stroke keeps the curves it was drawn with, so changing them later doesn't change old strokes on replay.
data class Curves(val pressure: Float = 1f, val tilt: Float = 1f, val velocity: Float = 1f)

// A brush is immutable: editing makes a new one, strokes keep the one they were drawn with.
// spacing: stamp distance as fraction of the width; 0 = smooth path (fast, low latency; the head settings don't apply).
// flow: opacity of one stamp, stamps build up. opacity: of the whole stroke, overlaps inside one stroke don't darken.
data class Brush(
    val name: String,
    val tip: Tip = Tip.ROUND,
    val hardness: Float = 1f,       // round tip: 1 = hard edge, 0 = soft all the way
    val spacing: Float = 0f,
    val flow: Float = 1f,
    val opacity: Float = 1f,
    val roundness: Float = 1f,      // tip height / width
    val angle: Float = 0f,          // degrees
    val followStroke: Boolean = false,
    val angleJitter: Float = 0f,    // 0..1 of a full turn
    val sizeJitter: Float = 0f,
    val flowJitter: Float = 0f,
    val scatter: Float = 0f,        // random offset, in widths
    val pressureSize: Float = 1f,   // how much pressure changes the width
    val minSize: Float = 0.15f,     // width at zero pressure, as fraction of the size
    val pressureFlow: Float = 0f,   // how much pressure changes the flow
    val tiltSize: Float = 0f,       // a tilted pen makes the stroke up to (1 + tiltSize) times wider
    val velocitySize: Float = 0f,   // -1..1: fast strokes thinner (<0) or wider (>0)
    val grain: Float = 0f,          // paper texture cut out of the finished stroke
    val smudge: Float = 0f,         // > 0: smudge brush, drags the layer's paint instead of painting
    // 0 = the line follows the pen exactly, 1 = strongest smoothing (smoothLast). Applied while recording the
    // points (PaintView.add), so strokes keep their smoothed points and replay as drawn.
    val smoothing: Float = 0f,
    val tiltFlow: Float = 0f,       // how much a tilted pen lowers the flow
    val colorJitter: Float = 0f,    // random hue, saturation and brightness of each stamp
    // The brush takes up the colors it paints over: the share of them in its paint once it has moved a bit.
    val mix: Float = 0f,
    // The stroke starts thin and swells to its width, and gets thin again towards its end: over how long, 0..1
    // (1 = 30 brush widths). Stored in the points (Point.k).
    val taperIn: Float = 0f,
    val taperOut: Float = 0f,
    // Pen input the brush reacts to. Off = as if constant: full pressure, an upright pen, no speed; the amounts
    // above (pressureSize, tiltSize, …) are kept for when it's switched on again.
    val usePressure: Boolean = true,
    val useTilt: Boolean = true,
    val useSpeed: Boolean = true,
    // Tip made from a picture; replaces tip (and hardness) when set.
    val shape: BrushShape? = null,
    // Paper texture made from a picture; replaces the built-in grain when set. Applies through grain.
    val paper: BrushShape? = null,
    val custom: Boolean = false,
) {
    // Stamps in different colors: where symmetric copies cross, the order matters, so all copies go from point to point
    // together, however many points come at a time.
    val colorful get() = !smooth && smudge == 0f && (mix > 0f || colorJitter > 0f)
    val smooth get() = spacing == 0f && smudge == 0f

    private fun pressure(pt: PaintView.Point, cv: Curves) = if (usePressure) pt.p.coerceIn(0f, 1f).pow(cv.pressure) else 1f

    fun width(size: Float, pt: PaintView.Point, cv: Curves): Float {
        val p = pressure(pt, cv)
        var w = size * (1 - pressureSize * (1 - (minSize + (1 - minSize) * p)))
        if (useTilt) w *= 1 + tiltSize * pt.tilt.coerceIn(0f, 1f).pow(cv.tilt)
        if (useSpeed) w *= (1 + velocitySize * pt.v.coerceIn(0f, 1f).pow(cv.velocity)).coerceAtLeast(0.05f)
        return w * pt.k
    }

    fun flowAt(pt: PaintView.Point, cv: Curves): Float {
        val f = flow * (1 - pressureFlow * (1 - pressure(pt, cv)))
        return if (useTilt) f * (1 - tiltFlow * pt.tilt.coerceIn(0f, 1f).pow(cv.tilt)) else f
    }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("tip", tip.name).put("hardness", hardness.toDouble()).put("spacing", spacing.toDouble())
        .put("flow", flow.toDouble()).put("opacity", opacity.toDouble()).put("roundness", roundness.toDouble())
        .put("angle", angle.toDouble()).put("followStroke", followStroke).put("angleJitter", angleJitter.toDouble())
        .put("sizeJitter", sizeJitter.toDouble()).put("flowJitter", flowJitter.toDouble()).put("scatter", scatter.toDouble())
        .put("pressureSize", pressureSize.toDouble()).put("minSize", minSize.toDouble()).put("pressureFlow", pressureFlow.toDouble())
        .put("tiltSize", tiltSize.toDouble()).put("velocitySize", velocitySize.toDouble()).put("grain", grain.toDouble())
        .put("smudge", smudge.toDouble()).put("smoothing", smoothing.toDouble())
        .put("tiltFlow", tiltFlow.toDouble()).put("colorJitter", colorJitter.toDouble()).put("mix", mix.toDouble())
        .put("taperIn", taperIn.toDouble()).put("taperOut", taperOut.toDouble())
        .put("usePressure", usePressure).put("useTilt", useTilt).put("useSpeed", useSpeed)
        .apply {
            shape?.let { put("shape", it.encode()) }
            paper?.let { put("paper", it.encode()) }
        }

    companion object {
        // Missing fields fall back to the defaults, so brushes saved by older versions still load.
        fun fromJson(o: JSONObject): Brush {
            val d = Brush("")
            fun f(key: String, def: Float) = o.optDouble(key, def.toDouble()).toFloat()
            return Brush(
                name = o.getString("name"),
                tip = Tip.entries.find { it.name == o.optString("tip") } ?: d.tip,
                hardness = f("hardness", d.hardness), spacing = f("spacing", d.spacing), flow = f("flow", d.flow),
                opacity = f("opacity", d.opacity), roundness = f("roundness", d.roundness), angle = f("angle", d.angle),
                followStroke = o.optBoolean("followStroke"), angleJitter = f("angleJitter", d.angleJitter),
                sizeJitter = f("sizeJitter", d.sizeJitter), flowJitter = f("flowJitter", d.flowJitter),
                scatter = f("scatter", d.scatter), pressureSize = f("pressureSize", d.pressureSize),
                minSize = f("minSize", d.minSize), pressureFlow = f("pressureFlow", d.pressureFlow),
                tiltSize = f("tiltSize", d.tiltSize), velocitySize = f("velocitySize", d.velocitySize),
                grain = f("grain", d.grain), smudge = f("smudge", d.smudge), smoothing = f("smoothing", d.smoothing),
                tiltFlow = f("tiltFlow", d.tiltFlow), colorJitter = f("colorJitter", d.colorJitter), mix = f("mix", d.mix),
                taperIn = f("taperIn", d.taperIn), taperOut = f("taperOut", d.taperOut),
                usePressure = o.optBoolean("usePressure", true), useTilt = o.optBoolean("useTilt", true),
                useSpeed = o.optBoolean("useSpeed", true),
                // A broken shape falls back to the built-in tip or paper; the brush still loads.
                shape = o.optString("shape").takeIf { it.isNotEmpty() }?.let { BrushShape.decode(it) },
                paper = o.optString("paper").takeIf { it.isNotEmpty() }?.let { BrushShape.decode(it) },
                custom = true,
            )
        }
    }
}

object Brushes {
    // The brush picker shows the presets in these groups, in this order. The first one is the default brush.
    val groups = listOf(
        "Stifte" to listOf(
            Brush("Stift"),
            Brush("Fineliner", pressureSize = 0f),
            // Even width, smoothed: clean line art.
            Brush("Monoline", pressureSize = 0f, smoothing = 0.5f),
            Brush("Tempo-Stift", pressureSize = 0.5f, velocitySize = -0.7f),
            // Thin, darker the harder it is pressed: low flow, so the stamps only build up under pressure.
            Brush("Kugelschreiber", spacing = 0.08f, flow = 0.35f, pressureSize = 0.25f, minSize = 0.6f, pressureFlow = 0.8f),
            // Brush pen: from a hairline to full width, a little thinner when fast.
            Brush("Pinselstift", pressureSize = 1f, minSize = 0.05f, velocitySize = -0.3f, smoothing = 0.3f),
            Brush("Gelstift", pressureSize = 0.2f, minSize = 0.7f, smoothing = 0.25f),
            Brush("Tintenroller", pressureSize = 0.35f, minSize = 0.5f, velocitySize = -0.4f, smoothing = 0.15f),
            Brush("Füller", spacing = 0.02f, roundness = 0.7f, angle = 40f, pressureSize = 0.4f, minSize = 0.5f, smoothing = 0.2f),
            Brush("Faserstift", hardness = 0.75f, spacing = 0.06f, flow = 0.8f, pressureSize = 0.25f, minSize = 0.6f, grain = 0.2f),
            Brush("Weicher Stift", hardness = 0.35f, spacing = 0.05f, flow = 0.7f, pressureSize = 0.8f, smoothing = 0.2f),
            Brush("Rauer Stift", pressureSize = 0.6f, minSize = 0.3f, grain = 0.5f),
            Brush("Trockener Kuli", tip = Tip.GRAIN, spacing = 0.1f, flow = 0.5f, angleJitter = 1f, pressureSize = 0.2f, minSize = 0.6f, pressureFlow = 0.6f, grain = 0.3f),
            // Pale, for construction lines under the drawing.
            Brush("Vorzeichenstift", opacity = 0.35f, pressureSize = 0.4f, minSize = 0.4f, smoothing = 0.2f),
        ),
        // Clean lines with thin ends (taperIn, taperOut).
        "Lineart" to listOf(
            // Thin, swells to full width, thin again, whatever the pressure: also with a finger.
            Brush("Schwungstift", pressureSize = 0f, smoothing = 0.7f, taperIn = 0.3f, taperOut = 0.3f),
            // G-pen: pressure makes the line, the ends are always sharp.
            Brush("Manga-Feder", pressureSize = 0.9f, minSize = 0.1f, smoothing = 0.5f, taperIn = 0.1f, taperOut = 0.2f),
            Brush("Comic-Pinsel", pressureSize = 1f, minSize = 0.05f, velocitySize = 0.3f, smoothing = 0.6f, taperIn = 0.15f, taperOut = 0.4f),
            // Full at the root, then a long thin tip.
            Brush("Haarsträhne", pressureSize = 0.3f, minSize = 0.4f, smoothing = 0.8f, taperIn = 0.2f, taperOut = 1f),
            Brush("Wimpern", pressureSize = 0f, smoothing = 0.6f, taperOut = 0.35f),
            Brush("Action-Linie", pressureSize = 0f, smoothing = 1f, taperIn = 1f),
            Brush("Lettering", pressureSize = 1f, minSize = 0.2f, smoothing = 0.9f, taperIn = 0.05f, taperOut = 0.08f),
            Brush("Skizzenstift", tip = Tip.GRAIN, spacing = 0.1f, flow = 0.6f, angleJitter = 1f, pressureSize = 0.5f, minSize = 0.3f, pressureFlow = 0.5f, smoothing = 0.3f, taperIn = 0.15f, taperOut = 0.4f),
            // The finest manga nib: a hairline that opens only under pressure.
            Brush("Maru-Feder", pressureSize = 1f, minSize = 0.03f, velocitySize = -0.2f, smoothing = 0.4f, taperIn = 0.04f, taperOut = 0.1f),
            Brush("Kontur", pressureSize = 0.4f, minSize = 0.5f, smoothing = 0.7f, taperIn = 0.05f, taperOut = 0.05f),
            Brush("Raue Kontur", pressureSize = 0.7f, minSize = 0.2f, grain = 0.45f, smoothing = 0.5f, taperIn = 0.08f, taperOut = 0.15f),
            Brush("Schraffur", pressureSize = 0.2f, minSize = 0.6f, smoothing = 0.3f, taperIn = 0.03f, taperOut = 0.25f),
            Brush("Faltenlinie", pressureSize = 0f, smoothing = 0.7f, taperIn = 0.05f, taperOut = 0.8f),
            Brush("Ranke", pressureSize = 0.6f, minSize = 0.3f, smoothing = 1f, taperIn = 0.5f, taperOut = 0.5f),
        ),
        "Marker" to listOf(
            Brush("Marker", opacity = 0.5f, pressureSize = 0.3f),
            Brush("Pinselmarker", opacity = 0.6f, pressureSize = 0.8f, minSize = 0.2f, smoothing = 0.4f, taperIn = 0.05f, taperOut = 0.15f),
            Brush("Filzstift", hardness = 0.8f, spacing = 0.08f, flow = 0.7f, opacity = 0.9f, pressureSize = 0.4f),
            // Chisel tip: wide across horizontal strokes, narrow across vertical ones.
            Brush("Textmarker", spacing = 0.02f, opacity = 0.4f, roundness = 0.3f, angle = 75f, pressureSize = 0f),
            Brush("Permanentmarker", hardness = 0.9f, spacing = 0.03f, flow = 0.95f, roundness = 0.75f, angle = 45f, pressureSize = 0.15f),
            Brush("Alkoholmarker", hardness = 0.85f, spacing = 0.02f, flow = 0.5f, opacity = 0.45f, roundness = 0.45f, angle = 60f, pressureSize = 0.1f),
            Brush("Layoutmarker", opacity = 0.25f, pressureSize = 0f, smoothing = 0.3f),
            Brush("Acrylmarker", hardness = 0.95f, spacing = 0.04f, pressureSize = 0.2f, minSize = 0.7f, smoothing = 0.2f),
            Brush("Kreidemarker", hardness = 0.85f, spacing = 0.05f, flow = 0.9f, pressureSize = 0.2f, grain = 0.4f),
            Brush("Pastellmarker", hardness = 0.5f, spacing = 0.04f, flow = 0.3f, opacity = 0.5f, pressureSize = 0.3f, pressureFlow = 0.4f),
            // Almost empty: streaks and gaps.
            Brush("Trockener Marker", tip = Tip.BRISTLE, spacing = 0.03f, flow = 0.4f, opacity = 0.8f, followStroke = true, pressureSize = 0.2f, pressureFlow = 0.5f, grain = 0.35f),
        ),
        "Bleistift und Kreide" to listOf(
            Brush("Bleistift", tip = Tip.GRAIN, spacing = 0.3f, flow = 0.5f, angleJitter = 1f),
            Brush("HB-Bleistift", tip = Tip.GRAIN, spacing = 0.2f, flow = 0.35f, angleJitter = 1f, pressureFlow = 0.8f, tiltSize = 1.5f, grain = 0.3f),
            Brush("6B-Bleistift", tip = Tip.GRAIN, spacing = 0.15f, flow = 0.7f, angleJitter = 1f, pressureSize = 0.5f, pressureFlow = 0.6f, tiltSize = 2f, grain = 0.2f),
            Brush("Buntstift", tip = Tip.GRAIN, spacing = 0.15f, flow = 0.55f, angleJitter = 1f, pressureSize = 0.4f, pressureFlow = 0.7f, tiltSize = 1f, grain = 0.45f),
            Brush("Kohle", tip = Tip.CHALK, spacing = 0.15f, flow = 0.6f, angleJitter = 1f, pressureFlow = 0.5f, grain = 0.6f),
            Brush("Kreide", tip = Tip.CHALK, spacing = 0.2f, flow = 0.5f, angleJitter = 1f, tiltSize = 1f, grain = 0.8f),
            Brush("Wachsmalstift", tip = Tip.CHALK, spacing = 0.12f, flow = 0.9f, angleJitter = 1f, sizeJitter = 0.1f, pressureSize = 0.3f, grain = 0.55f),
            Brush("2H-Bleistift", tip = Tip.GRAIN, spacing = 0.2f, flow = 0.2f, angleJitter = 1f, pressureSize = 0.3f, minSize = 0.5f, pressureFlow = 0.7f, grain = 0.25f),
            Brush("Druckbleistift", tip = Tip.GRAIN, spacing = 0.1f, flow = 0.45f, angleJitter = 1f, pressureSize = 0.1f, pressureFlow = 0.7f),
            // Held flat it shades wide areas.
            Brush("Grafitblock", tip = Tip.GRAIN, spacing = 0.08f, flow = 0.4f, roundness = 0.5f, angleJitter = 1f, pressureSize = 0.3f, pressureFlow = 0.6f, tiltSize = 3f, grain = 0.5f),
            Brush("Zeichenkohle", tip = Tip.CHALK, spacing = 0.08f, flow = 0.2f, angleJitter = 1f, pressureSize = 0.5f, pressureFlow = 0.7f, tiltSize = 2f, grain = 0.45f),
            Brush("Rötel", tip = Tip.CHALK, spacing = 0.12f, flow = 0.45f, angleJitter = 1f, pressureSize = 0.6f, minSize = 0.3f, pressureFlow = 0.6f, tiltSize = 1.5f, grain = 0.35f),
            Brush("Pastellkreide", hardness = 0.4f, spacing = 0.06f, flow = 0.3f, pressureSize = 0.3f, pressureFlow = 0.5f, tiltSize = 1f, grain = 0.6f),
            Brush("Ölkreide", tip = Tip.CHALK, spacing = 0.06f, flow = 0.95f, angleJitter = 1f, sizeJitter = 0.15f, pressureSize = 0.3f, grain = 0.3f),
            Brush("Straßenkreide", tip = Tip.CHALK, spacing = 0.25f, flow = 0.9f, scatter = 0.1f, sizeJitter = 0.2f, angleJitter = 1f, pressureSize = 0.1f, grain = 0.95f),
        ),
        "Pinsel" to listOf(
            Brush("Weicher Pinsel", hardness = 0.3f, spacing = 0.1f, flow = 0.3f, pressureFlow = 0.7f),
            Brush("Harter Pinsel", hardness = 0.9f, spacing = 0.05f, flow = 0.9f, pressureSize = 0.8f),
            Brush("Gouache", hardness = 0.7f, spacing = 0.03f, flow = 0.5f, sizeJitter = 0.05f, pressureSize = 0.5f, pressureFlow = 0.5f),
            // Flat tips across the stroke, like Bandzug; dry brush with a chalk tip and paper grain.
            Brush("Flachpinsel", hardness = 0.8f, spacing = 0.03f, flow = 0.7f, roundness = 0.25f, angle = 90f, followStroke = true, pressureSize = 0.4f),
            Brush("Trockenpinsel", tip = Tip.CHALK, spacing = 0.05f, flow = 0.5f, roundness = 0.4f, angle = 90f, followStroke = true, pressureFlow = 0.5f, grain = 0.5f),
            // Bristles that follow the stroke leave streaks.
            Brush("Borstenpinsel", tip = Tip.BRISTLE, spacing = 0.02f, flow = 0.3f, followStroke = true, pressureSize = 0.5f, pressureFlow = 0.6f, smoothing = 0.3f),
            Brush("Ölpinsel", tip = Tip.BRISTLE, spacing = 0.02f, flow = 0.9f, followStroke = true, pressureSize = 0.4f, minSize = 0.4f, smoothing = 0.3f, taperOut = 0.1f),
            Brush("Fell und Gras", tip = Tip.BRISTLE, spacing = 0.02f, flow = 0.8f, followStroke = true, pressureSize = 0.2f, smoothing = 0.4f, taperIn = 0.03f, taperOut = 0.25f),
            Brush("Rundpinsel", hardness = 0.8f, spacing = 0.03f, flow = 0.8f, pressureSize = 1f, minSize = 0.1f, smoothing = 0.3f, taperOut = 0.1f),
            Brush("Acrylpinsel", tip = Tip.BRISTLE, spacing = 0.015f, followStroke = true, pressureSize = 0.3f, minSize = 0.5f, sizeJitter = 0.05f, grain = 0.15f),
            Brush("Fächerpinsel", tip = Tip.BRISTLE, spacing = 0.02f, flow = 0.5f, roundness = 0.2f, angle = 90f, followStroke = true, pressureSize = 0.3f, pressureFlow = 0.5f),
            // Palette knife: a wide, hard edge across the stroke.
            Brush("Spachtel", spacing = 0.015f, flow = 0.9f, roundness = 0.1f, angle = 90f, followStroke = true, pressureSize = 0.1f, grain = 0.25f),
            Brush("Stupfpinsel", tip = Tip.BRISTLE, spacing = 0.3f, flow = 0.7f, angleJitter = 1f, sizeJitter = 0.25f, scatter = 0.15f, pressureSize = 0.4f, pressureFlow = 0.4f),
            // Takes up the wet paint under it.
            Brush("Mischpinsel", tip = Tip.BRISTLE, spacing = 0.04f, flow = 0.6f, followStroke = true, pressureSize = 0.4f, minSize = 0.4f, pressureFlow = 0.3f, smoothing = 0.3f, mix = 0.6f),
            Brush("Öl-Lasur", tip = Tip.BRISTLE, spacing = 0.02f, flow = 0.15f, opacity = 0.55f, followStroke = true, pressureSize = 0.3f, pressureFlow = 0.5f, smoothing = 0.3f),
        ),
        "Aquarell und Airbrush" to listOf(
            Brush("Aquarell", hardness = 0.2f, spacing = 0.05f, flow = 0.1f, opacity = 0.6f, sizeJitter = 0.2f, pressureFlow = 0.5f),
            Brush("Aquarell auf Papier", hardness = 0f, spacing = 0.04f, flow = 0.08f, opacity = 0.5f, sizeJitter = 0.3f, scatter = 0.1f, pressureFlow = 0.5f, grain = 0.2f),
            // A pointed watercolor brush: leaves and petals in one stroke.
            Brush("Aquarell-Spitzpinsel", hardness = 0.6f, spacing = 0.03f, flow = 0.15f, opacity = 0.65f, pressureSize = 0.9f, pressureFlow = 0.4f, grain = 0.15f, smoothing = 0.4f, taperIn = 0.12f, taperOut = 0.2f),
            // A thin, even glaze over what is there.
            Brush("Lasur", hardness = 0f, spacing = 0.05f, flow = 0.06f, opacity = 0.35f, pressureFlow = 0.6f),
            Brush("Airbrush", hardness = 0f, spacing = 0.08f, flow = 0.08f),
            Brush("Nebel", hardness = 0f, spacing = 0.06f, flow = 0.12f, opacity = 0.6f, scatter = 0.35f, sizeJitter = 0.5f, flowJitter = 0.6f, pressureSize = 0.2f, pressureFlow = 0.7f),
            Brush("Nass in Nass", hardness = 0f, spacing = 0.06f, flow = 0.1f, opacity = 0.55f, sizeJitter = 0.5f, flowJitter = 0.5f, scatter = 0.25f, pressureSize = 0.4f, pressureFlow = 0.4f),
            Brush("Aquarell-Flachpinsel", hardness = 0.6f, spacing = 0.03f, flow = 0.15f, opacity = 0.6f, roundness = 0.3f, angle = 90f, followStroke = true, pressureSize = 0.3f, pressureFlow = 0.4f, grain = 0.15f),
            Brush("Trockenes Aquarell", tip = Tip.BRISTLE, spacing = 0.03f, flow = 0.2f, opacity = 0.65f, followStroke = true, pressureSize = 0.5f, pressureFlow = 0.6f, grain = 0.5f),
            Brush("Verdünnte Tusche", hardness = 0.7f, spacing = 0.03f, flow = 0.3f, opacity = 0.45f, pressureSize = 0.9f, minSize = 0.1f, smoothing = 0.3f, taperOut = 0.15f),
            Brush("Feiner Airbrush", hardness = 0.2f, spacing = 0.06f, flow = 0.2f, pressureSize = 0.7f, pressureFlow = 0.8f),
            Brush("Körniger Airbrush", tip = Tip.GRAIN, spacing = 0.1f, flow = 0.12f, angleJitter = 1f, sizeJitter = 0.4f, pressureSize = 0.2f, pressureFlow = 0.6f),
        ),
        "Tusche" to listOf(
            Brush("Tusche", spacing = 0.02f, roundness = 0.35f, angle = 45f, pressureSize = 0.8f),
            // Dip pen: strong pressure, slightly flat nib.
            Brush("Feder", spacing = 0.02f, roundness = 0.6f, angle = 30f, pressureSize = 1f, minSize = 0.1f, velocitySize = -0.3f),
            Brush("Kalligraphie", spacing = 0.02f, roundness = 0.15f, angle = 30f, pressureSize = 0.5f),
            // Angle 90 + following the stroke: the long side of the tip stays across the stroke, a ribbon.
            Brush("Bandzug", spacing = 0.02f, roundness = 0.2f, angle = 90f, followStroke = true, pressureSize = 0.6f),
            // Asian ink brush: from a hairline to full, dry streaks, a long tip.
            Brush("Sumi-Pinsel", tip = Tip.BRISTLE, spacing = 0.015f, flow = 0.9f, followStroke = true, pressureSize = 1f, minSize = 0.08f, smoothing = 0.5f, taperIn = 0.08f, taperOut = 0.25f),
            Brush("Trockene Tusche", tip = Tip.BRISTLE, spacing = 0.03f, flow = 0.45f, followStroke = true, pressureSize = 0.7f, pressureFlow = 0.7f, velocitySize = 0.2f, grain = 0.5f, smoothing = 0.3f, taperOut = 0.3f),
            // Copperplate nib: hairlines up, full strokes down.
            Brush("Spitzfeder", pressureSize = 1f, minSize = 0.06f, smoothing = 0.7f, taperIn = 0.02f, taperOut = 0.04f),
            Brush("Breitfeder", spacing = 0.015f, roundness = 0.08f, angle = 135f, pressureSize = 0f, smoothing = 0.3f),
            Brush("Rohrfeder", spacing = 0.02f, roundness = 0.4f, angle = 35f, pressureSize = 0.4f, minSize = 0.4f, grain = 0.4f),
            Brush("Fude-Stift", spacing = 0.02f, roundness = 0.5f, angle = 60f, pressureSize = 0.9f, minSize = 0.1f, smoothing = 0.4f, taperOut = 0.15f),
            // The nib scratches and drops ink.
            Brush("Kratzige Feder", spacing = 0.12f, sizeJitter = 0.6f, scatter = 0.08f, pressureSize = 0.7f, minSize = 0.2f),
        ),
        "Struktur" to listOf(
            Brush("Spritzer", tip = Tip.SPLATTER, spacing = 0.5f, scatter = 0.6f, sizeJitter = 0.5f, angleJitter = 1f, flowJitter = 0.4f, pressureSize = 0.5f),
            Brush("Sprühdose", tip = Tip.SPLATTER, spacing = 0.3f, flow = 0.5f, scatter = 1f, sizeJitter = 0.3f, angleJitter = 1f, pressureSize = 0.3f, pressureFlow = 0.6f),
            Brush("Lichtpunkte", hardness = 0.5f, spacing = 0.25f, scatter = 1.5f, sizeJitter = 0.95f, flowJitter = 0.7f, pressureSize = 0.4f),
            Brush("Struktur", tip = Tip.CHALK, spacing = 0.4f, scatter = 0.3f, sizeJitter = 0.4f, angleJitter = 1f, flow = 0.8f),
            Brush("Schwamm", tip = Tip.CHALK, spacing = 0.3f, flow = 0.4f, scatter = 0.2f, sizeJitter = 0.3f, angleJitter = 1f, pressureSize = 0f, pressureFlow = 0.6f),
            Brush("Feine Spritzer", tip = Tip.SPLATTER, spacing = 0.25f, flow = 0.7f, scatter = 1.5f, sizeJitter = 0.85f, angleJitter = 1f, flowJitter = 0.4f, pressureSize = 0.3f),
            Brush("Stein", tip = Tip.CHALK, spacing = 0.2f, flow = 0.35f, scatter = 0.5f, sizeJitter = 0.8f, angleJitter = 1f, pressureSize = 0.2f, pressureFlow = 0.4f),
            Brush("Rost", tip = Tip.SPLATTER, spacing = 0.12f, flow = 0.4f, scatter = 0.3f, sizeJitter = 0.5f, angleJitter = 1f, pressureSize = 0.2f, grain = 0.5f),
            Brush("Sand", tip = Tip.GRAIN, spacing = 0.3f, flow = 0.7f, scatter = 0.6f, sizeJitter = 0.5f, angleJitter = 1f, pressureSize = 0.2f, pressureFlow = 0.4f),
            Brush("Holzmaserung", tip = Tip.BRISTLE, spacing = 0.015f, flow = 0.25f, followStroke = true, pressureSize = 0f, pressureFlow = 0.4f, smoothing = 0.5f, grain = 0.25f),
        ),
        // Single stamps that stay apart (spacing) or fly around (scatter).
        "Muster und Effekte" to listOf(
            Brush("Punktlinie", spacing = 2f, pressureSize = 0f, smoothing = 0.5f),
            Brush("Strichlinie", spacing = 1.6f, roundness = 0.25f, followStroke = true, pressureSize = 0f, smoothing = 0.5f),
            Brush("Perlenkette", spacing = 1f, pressureSize = 0.7f, minSize = 0.3f, smoothing = 0.5f),
            // Short bars across the stroke.
            Brush("Sprossen", spacing = 0.4f, roundness = 0.1f, angle = 90f, followStroke = true, pressureSize = 0f, smoothing = 0.5f),
            Brush("Konfetti", spacing = 0.7f, roundness = 0.45f, angleJitter = 1f, sizeJitter = 0.4f, scatter = 1.5f, pressureSize = 0f),
            Brush("Laub", spacing = 0.35f, flow = 0.85f, roundness = 0.4f, angleJitter = 1f, sizeJitter = 0.6f, flowJitter = 0.5f, scatter = 0.8f, pressureSize = 0.3f),
            Brush("Herbstlaub", spacing = 0.4f, flow = 0.9f, roundness = 0.4f, angleJitter = 1f, sizeJitter = 0.6f, scatter = 0.8f, pressureSize = 0.3f, colorJitter = 0.5f),
            Brush("Grashalme", spacing = 0.15f, roundness = 0.06f, angle = 75f, angleJitter = 0.08f, sizeJitter = 0.6f, scatter = 0.1f, pressureSize = 0.4f),
            Brush("Schnee", hardness = 0.4f, spacing = 0.5f, sizeJitter = 0.85f, flowJitter = 0.4f, scatter = 2f, pressureSize = 0.2f),
            Brush("Regen", spacing = 0.4f, flow = 0.6f, roundness = 0.04f, angle = 105f, sizeJitter = 0.6f, flowJitter = 0.6f, scatter = 1.5f, pressureSize = 0f),
            Brush("Funken", hardness = 0.1f, spacing = 0.12f, sizeJitter = 0.95f, flowJitter = 0.3f, scatter = 0.9f, pressureSize = 0.6f),
        ),
        "Verwischen" to listOf(
            Brush("Verwischen", hardness = 0.5f, spacing = 0.05f, smudge = 0.8f, pressureSize = 0.5f),
            Brush("Weich verwischen", hardness = 0.1f, spacing = 0.05f, smudge = 0.5f, pressureSize = 0.3f),
            Brush("Hart verwischen", hardness = 0.9f, spacing = 0.04f, smudge = 0.9f, pressureSize = 0.4f),
            Brush("Farbe ziehen", hardness = 0.4f, spacing = 0.03f, smudge = 0.97f, pressureSize = 0.3f),
            Brush("Sanft mischen", hardness = 0f, spacing = 0.08f, smudge = 0.25f, pressureSize = 0f),
        ),
    )
    val presets = groups.flatMap { it.second }
}

// Stamp tips as alpha masks, drawn in the paint color. Generated once per shape and hardness.
object Tips {
    private val cache = HashMap<String, Bitmap>()

    // The tip a brush stamps with: its own shape from a picture, else the built-in one.
    fun of(b: Brush): Bitmap = b.shape?.bitmap ?: get(b.tip, b.hardness)

    // The paper a brush's grain cuts out: its own texture from a picture, else the built-in grain.
    fun grainOf(b: Brush): Shader = b.paper?.shader ?: grain

    @Synchronized
    fun get(tip: Tip, hardness: Float): Bitmap {
        val h = (hardness.coerceIn(0f, 1f) * 20).roundToInt() / 20f
        return cache.getOrPut("$tip$h") {
            when (tip) {
                Tip.ROUND -> make(128) { d, _ -> roundAlpha(d, h) }
                Tip.GRAIN -> make(64) { d, r -> if (d < 1 && r.nextFloat() < 0.45f) r.nextFloat() else 0f }
                Tip.CHALK -> make(96) { d, r ->
                    val edge = 0.7f + 0.3f * r.nextFloat()
                    if (d < edge && r.nextFloat() < 0.7f) 0.4f + 0.6f * r.nextFloat() else 0f
                }
                Tip.SPLATTER -> splatter(128)
                Tip.BRISTLE -> bristle(64)
            }
        }
    }

    // Round tip: full inside the hardness radius, smooth falloff to 0 at the rim (d = 1).
    fun roundAlpha(d: Float, hardness: Float) = when {
        d >= 1 -> 0f
        d <= hardness -> 1f
        else -> {
            val t = (d - hardness) / (1 - hardness)
            1 - t * t * (3 - 2 * t)
        }
    }

    // alpha(d, random): d = distance from the tip center, 0..1 at the rim.
    private fun make(n: Int, alpha: (Float, Random) -> Float): Bitmap {
        val r = Random(1)
        val px = IntArray(n * n) { i ->
            val d = hypot(i % n - n / 2f + 0.5f, i / n - n / 2f + 0.5f) / (n / 2f)
            (alpha(d, r).coerceIn(0f, 1f) * 255).toInt() shl 24
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).extractAlpha()
    }

    private fun splatter(n: Int): Bitmap {
        val r = Random(2)
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        Canvas(b).apply {
            repeat(14) {
                val a = r.nextFloat() * 2 * PI.toFloat()
                val d = r.nextFloat() * n * 0.4f
                drawCircle(n / 2f + d * kotlin.math.cos(a), n / 2f + d * sin(a), n * (0.02f + 0.08f * r.nextFloat()), p)
            }
        }
        return b.extractAlpha()
    }

    // Dots of different size and strength: each bristle draws its own streak when the tip follows the stroke.
    private fun bristle(n: Int): Bitmap {
        val r = Random(4)
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        Canvas(b).apply {
            repeat(40) {
                val a = r.nextFloat() * 2 * PI.toFloat()
                val d = sqrt(r.nextFloat()) * n * 0.46f
                p.alpha = (255 * (0.3f + 0.7f * r.nextFloat())).toInt()
                drawCircle(n / 2f + d * kotlin.math.cos(a), n / 2f + d * sin(a), n * (0.015f + 0.025f * r.nextFloat()), p)
            }
        }
        return b.extractAlpha()
    }

    // Paper grain, repeated over the document; brush grain cuts it out of the finished stroke.
    val grain: Shader by lazy {
        val n = 256
        val r = Random(3)
        val px = IntArray(n * n) { ((r.nextFloat().pow(2)) * 255).toInt() shl 24 }
        BitmapShader(Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
}

// Smudge carry where the brush holds no paint. getPixels reads a transparent pixel as 0, so the bitmap never has it.
private const val NO_PAINT = 0x00FFFFFF
// Steps of the smudge falloff table; finer than any visible difference in strength.
private const val FALLOFF_STEPS = 4096

// Draws strokes. One instance per thread: it owns its scratch Paint/Path/Matrix.
// Drawing a stroke in pieces through a Cursor gives exactly the same pixels as drawing it at once,
// which lets the wet layer and the smudge brush draw only what is new while undo draws finished strokes whole.
class StrokeRenderer {
    // from: go on where that cursor is, on a stroke that starts with the same points (not for smudge).
    class Cursor(val stroke: PaintView.Stroke, from: Cursor? = null) {
        var next: Int = from?.next ?: 0          // next point index to draw
        var walked: Float = from?.walked ?: 0f   // stamp brushes: distance since the last stamp
        private var rnd: Long = from?.rnd ?: stroke.seed.toLong()
        // Mixing brush: the color it carries now (red, green, blue, 0..255).
        var paint: FloatArray? = from?.paint?.copyOf()
        // Smudge: where a symmetric copy of the stroke puts its stamps; null = the stroke itself.
        var map: Matrix? = null
        // Smudge: the paint the brush carries, n×n not premultiplied ARGB; NO_PAINT where it picked up nothing yet.
        var carry: IntArray? = null
        // Smudge: strength by squared distance from the stamp center, (distance / radius)² in FALLOFF_STEPS steps.
        var falloff: FloatArray? = null

        // Stamp randomness, 0..1. SplitMix64 instead of kotlin.random.Random, whose state can't be copied.
        fun random(): Float {
            rnd += -0x61c8864680b583ebL
            var z = rnd
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return ((z xor (z ushr 31)) ushr 40).toInt() / 16777216f
        }
    }

    companion object {
        // How far ink of this stroke can reach from one of its points: the widest tilt and speed allow, scatter,
        // anti-aliasing.
        fun reach(s: PaintView.Stroke): Float {
            val b = s.brush
            return s.size * (1 + maxOf(0f, b.tiltSize)) * (1 + maxOf(0f, b.velocitySize)) * (1 + 2 * b.scatter) + 2
        }

        // Everything the stroke and its symmetric copies can touch, with room for tilt, scatter and size jitter.
        fun strokeBounds(s: PaintView.Stroke, out: RectF) {
            val p0 = s.points.firstOrNull() ?: return out.setEmpty()
            out.set(p0.x, p0.y, p0.x, p0.y)
            for (p in s.points) out.union(p.x, p.y)
            val m = reach(s)
            out.inset(-m, -m)
            val sym = s.sym ?: return
            val one = RectF(out)
            val r = RectF()
            for (mx in sym.matrices) {
                mx.mapRect(r, one)
                out.union(r)
            }
        }
    }

    private val path = Path()
    private val matrix = Matrix()
    private val eraseMode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val stampPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val layerPaint = Paint()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grainPaint = Paint().apply {
        shader = Tips.grain
        blendMode = BlendMode.DST_OUT
    }
    private val clonePaint = Paint().apply { blendMode = BlendMode.SRC_IN }
    private val bounds = RectF()
    private var smudgePx = IntArray(0) // the layer pixels under one smudge stamp
    private var maskPx = IntArray(0) // the stroke's selection under it
    private val hsv = FloatArray(3)
    private val at = FloatArray(2)
    // Smudge: told which pixels of the layer (left, top, right, bottom) each stamp may have changed.
    var onSmudged: ((Int, Int, Int, Int) -> Unit)? = null

    // A smudge stroke in progress: a cursor for each symmetric copy.
    class Smudge(val stroke: PaintView.Stroke) {
        internal val cursors = (stroke.sym?.matrices ?: listOf(null)).map { m -> Cursor(stroke).also { it.map = m } }
    }

    // Goes on with a smudge stroke. All copies go from point to point together: where they cross, each works on what
    // the others left, and that must not depend on how many points came at a time.
    fun smudgeMore(s: Smudge, complete: Boolean, limit: Int = Int.MAX_VALUE) {
        val canvas = s.stroke.layer.canvas
        for (k in s.cursors[0].next + 1..minOf(s.stroke.points.size, limit)) {
            for (c in s.cursors) drawMore(canvas, c, complete, limit = k)
        }
    }

    // A finished stroke as it ends up in its layer: its fill and symmetric copies, then stroke opacity, locked
    // transparency and grain applied once to all of it. The smudge brush works on the layer pixels directly,
    // so it gets none of these. A clone stamp stroke is drawn as a shape that its source pixels then fill.
    // ink: the start of s already drawn, for a stroke in progress; then only the rest is drawn here.
    fun drawFinished(canvas: Canvas, s: PaintView.Stroke, ink: Ink? = null) {
        val b = s.brush
        if (b.smudge > 0f && !s.erase) {
            smudgeMore(Smudge(s), complete = true)
            return
        }
        val faded = b.opacity < 1f && !s.erase
        val atop = s.lockAlpha && !s.erase
        val grain = b.grain > 0f && !s.erase
        val clone = s.clone.takeIf { !s.erase }
        // A mixing brush reads the layer as it was before the stroke, so nothing may land there before the end.
        val wrap = faded || atop || grain || clone != null || (b.mix > 0f && !s.erase)
        if (wrap) {
            strokeBounds(s, bounds)
            layerPaint.alpha = if (faded) (b.opacity * 255).toInt() else 255
            layerPaint.blendMode = if (atop) BlendMode.SRC_ATOP else BlendMode.SRC_OVER
            canvas.saveLayer(bounds, layerPaint)
        }
        ink?.draw(canvas)
        val copies = s.sym?.matrices ?: listOf(null)
        val together = s.outline && copies.size > 1 && b.colorful && !s.erase
        for (m in copies) {
            if (m != null) {
                canvas.save()
                canvas.concat(m)
            }
            if (s.fill) fillShape(canvas, s)
            if (s.outline && !together) drawMore(canvas, Cursor(s, ink?.cursor), complete = true)
            if (m != null) canvas.restore()
        }
        if (together) {
            val cursors = copies.map { Cursor(s, ink?.cursor) }
            for (k in cursors[0].next + 1..s.points.size) for ((i, c) in cursors.withIndex()) {
                canvas.save()
                canvas.concat(copies[i])
                drawMore(canvas, c, complete = true, limit = k)
                canvas.restore()
            }
        }
        if (clone != null) {
            // Where the source has no pixels (off the layer) the shape goes; inside, the pixels take its place.
            val p = clone.pixels
            canvas.save()
            canvas.clipOutRect(clone.left, clone.top, clone.left + p.width, clone.top + p.height)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.restore()
            canvas.drawBitmap(p, clone.left.toFloat(), clone.top.toFloat(), clonePaint)
        }
        if (wrap) {
            if (grain) {
                grainPaint.shader = Tips.grainOf(b)
                grainPaint.alpha = (b.grain * 255).toInt()
                canvas.drawRect(bounds, grainPaint)
            }
            canvas.restore()
        }
    }

    // Closed shapes drawn with "filled": the area inside the points, in the stroke color.
    private fun fillShape(canvas: Canvas, s: PaintView.Stroke) {
        val pts = s.points
        if (pts.size < 3) return
        path.reset()
        path.moveTo(pts[0].x, pts[0].y)
        for (p in pts) path.lineTo(p.x, p.y)
        path.close()
        fillPaint.color = s.color
        fillPaint.xfermode = if (s.erase) eraseMode else null
        canvas.drawPath(path, fillPaint)
    }

    // complete = no more points will come, so the end of the stroke can be drawn too.
    // limit = stop when the cursor reaches this point index, to redraw exactly what an earlier cursor drew.
    // cull = skip drawing (but keep walking, so stamps stay identical) whatever lies outside this rect.
    fun drawMore(canvas: Canvas, c: Cursor, complete: Boolean, limit: Int = Int.MAX_VALUE, cull: RectF? = null) {
        if (c.stroke.points.isEmpty()) return
        if (c.stroke.brush.smooth) smooth(canvas, c, complete, limit, cull) else stamps(canvas, c, complete, limit, cull)
    }

    // Quadratic curve from midpoint to midpoint, each input point is the control point.
    // Segment i needs point i+1, so the last one waits until the stroke is complete.
    // Where the width changes by a pixel or more, the curve is split so it grows evenly instead of in steps.
    private fun smooth(canvas: Canvas, c: Cursor, complete: Boolean, limit: Int, cull: RectF?) {
        val s = c.stroke
        val pts = s.points
        paint.color = s.color
        paint.xfermode = if (s.erase) eraseMode else null
        if (pts.size == 1) {
            if (complete && c.next == 0 && limit > 0) {
                paint.strokeWidth = s.brush.width(s.size, pts[0], s.curves)
                canvas.drawPoint(pts[0].x, pts[0].y, paint)
                c.next = 1
            }
            return
        }
        val end = minOf(if (complete) pts.size else pts.size - 1, limit)
        if (c.next >= end) return
        fun widthAt(i: Int) = s.brush.width(s.size, pts[i.coerceIn(0, pts.lastIndex)], s.curves)
        var before = widthAt(c.next - 1)
        var here = widthAt(c.next)
        while (c.next < end) {
            val i = c.next++
            val prev = pts[maxOf(i - 1, 0)]
            val cur = pts[i]
            val next = pts[minOf(i + 1, pts.lastIndex)]
            val w = here
            here = widthAt(i + 1)
            val wa = (before + w) / 2
            val wb = (w + here) / 2
            before = w
            val m = maxOf(w, wa, wb)
            if (cull != null && !cull.intersects(
                    minOf(prev.x, cur.x, next.x) - m, minOf(prev.y, cur.y, next.y) - m,
                    maxOf(prev.x, cur.x, next.x) + m, maxOf(prev.y, cur.y, next.y) + m,
                )
            ) continue
            val ax = (prev.x + cur.x) / 2
            val ay = (prev.y + cur.y) / 2
            val bx = (cur.x + next.x) / 2
            val by = (cur.y + next.y) / 2
            val n = ((abs(w - wa) + abs(wb - w)).toInt() + 1).coerceAtMost(16)
            for (j in 0 until n) {
                val t0 = j.toFloat() / n
                val t1 = (j + 1f) / n
                // Point of the curve (t = u) or control point of the part from t to u.
                fun x(t: Float, u: Float) = lerp(lerp(ax, cur.x, t), lerp(cur.x, bx, t), u)
                fun y(t: Float, u: Float) = lerp(lerp(ay, cur.y, t), lerp(cur.y, by, t), u)
                path.reset()
                path.moveTo(x(t0, t0), y(t0, t0))
                path.quadTo(x(t0, t1), y(t0, t1), x(t1, t1), y(t1, t1))
                val tm = t0 + t1 // twice the middle: 0..1 up to the point, 1..2 after it
                paint.strokeWidth = if (tm < 1) lerp(wa, w, tm) else lerp(w, wb, tm - 1)
                canvas.drawPath(path, paint)
            }
        }
    }

    private fun direction(a: PaintView.Point, b: PaintView.Point) = Math.toDegrees(atan2(b.y - a.y, b.x - a.x).toDouble()).toFloat()

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    // A stamp every spacing × width along the stroke.
    // ponytail: walks straight lines between input points (dense for a pen); smooth the curve if sparse input looks jagged.
    private fun stamps(canvas: Canvas, c: Cursor, complete: Boolean, limit: Int, cull: RectF?) {
        val s = c.stroke
        val b = s.brush
        val pts = s.points
        // null = smudge, which draws the carried paint instead of a tip
        val tip = if (b.smudge > 0f && !s.erase) null else Tips.of(b)
        stampPaint.color = s.color
        stampPaint.xfermode = if (s.erase) eraseMode else null
        if (c.next == 0 && limit > 0) {
            // A tip that follows the stroke waits until the pen has moved and the direction is known.
            val to = if (b.followStroke) pts.firstOrNull { hypot(it.x - pts[0].x, it.y - pts[0].y) > 1f } else null
            if (b.followStroke && to == null && !complete) return
            stamp(canvas, c, tip, pts[0], to?.let { direction(pts[0], it) } ?: 0f, cull)
            c.next = 1
        }
        while (c.next < minOf(pts.size, limit)) {
            val a = pts[c.next - 1]
            val e = pts[c.next++]
            val len = hypot(e.x - a.x, e.y - a.y)
            if (len < 1e-4f) continue
            val dir = direction(a, e)
            var t = 0f
            while (true) {
                val need = maxOf(0f, maxOf(1f, b.width(s.size, a, s.curves) * b.spacing) - c.walked)
                if (t + need > len) {
                    c.walked += len - t
                    break
                }
                t += need
                c.walked = 0f
                val f = t / len
                val pt = PaintView.Point(
                    a.x + (e.x - a.x) * f, a.y + (e.y - a.y) * f, a.p + (e.p - a.p) * f,
                    a.tilt + (e.tilt - a.tilt) * f, a.v + (e.v - a.v) * f, a.k + (e.k - a.k) * f,
                )
                stamp(canvas, c, tip, pt, dir, cull)
            }
        }
    }

    private fun stamp(canvas: Canvas, c: Cursor, tip: Bitmap?, pt: PaintView.Point, dir: Float, cull: RectF?) {
        val s = c.stroke
        val b = s.brush
        // Always the same random numbers in the same order, culled or not, so later stamps keep their look.
        val rAngle = c.random()
        val rSize = c.random()
        val rFlow = c.random()
        val rx = c.random()
        val ry = c.random()
        val w = b.width(s.size, pt, s.curves) * (1 - b.sizeJitter * rSize)
        val x = pt.x + (rx - 0.5f) * 2 * b.scatter * w
        val y = pt.y + (ry - 0.5f) * 2 * b.scatter * w
        if (tip == null) {
            at[0] = x
            at[1] = y
            c.map?.mapPoints(at)
            smudge(c, at[0], at[1], w)
            return
        }
        if (!s.erase && (b.mix > 0f || b.colorJitter > 0f)) {
            var color = if (b.mix > 0f) mixed(c, x, y, w) else s.color
            if (b.colorJitter > 0f) {
                Color.colorToHSV(color, hsv)
                hsv[0] = (hsv[0] + (c.random() - 0.5f) * 120 * b.colorJitter + 360) % 360
                hsv[1] = (hsv[1] + (c.random() - 0.5f) * b.colorJitter).coerceIn(0f, 1f)
                hsv[2] = (hsv[2] + (c.random() - 0.5f) * b.colorJitter).coerceIn(0f, 1f)
                color = Color.HSVToColor(hsv)
            }
            stampPaint.color = color
        }
        if (cull != null && !cull.intersects(x - w, y - w, x + w, y + w)) return
        stampPaint.alpha = (b.flowAt(pt, s.curves) * (1 - b.flowJitter * rFlow) * 255).toInt().coerceIn(1, 255)
        matrix.setTranslate(-tip.width / 2f, -tip.height / 2f)
        matrix.postScale(w / tip.width, w * b.roundness / tip.height)
        matrix.postRotate(b.angle + (if (b.followStroke) dir else 0f) + b.angleJitter * 360f * rAngle)
        matrix.postTranslate(x, y)
        canvas.drawBitmap(tip, matrix, stampPaint)
    }

    // The color a mixing brush carries after going on to (x, y): towards what lies there on the layer, and back towards
    // its own. Symmetric copies all use the colors under the stroke itself, so they stay exact mirror images.
    private fun mixed(c: Cursor, x: Float, y: Float, w: Float): Int {
        val s = c.stroke
        val b = s.brush
        val own = s.color
        val p = c.paint ?: floatArrayOf((own shr 16 and 255).toFloat(), (own shr 8 and 255).toFloat(), (own and 255).toFloat()).also { c.paint = it }
        val bmp = s.layer.bitmap
        var a = 0f
        var red = 0f
        var green = 0f
        var blue = 0f
        // The middle and four points around it stand for all pixels under the tip.
        for (k in 0..4) {
            val px = (x + (if (k == 1) -0.3f else if (k == 2) 0.3f else 0f) * w).toInt()
            val py = (y + (if (k == 3) -0.3f else if (k == 4) 0.3f else 0f) * w).toInt()
            if (px !in 0 until bmp.width || py !in 0 until bmp.height) continue
            val v = bmp.getPixel(px, py)
            val va = (v ushr 24) / 255f
            a += va
            red += (v shr 16 and 255) * va
            green += (v shr 8 and 255) * va
            blue += (v and 255) * va
        }
        // Over about half its width the brush changes its paint, however close the stamps are.
        val rate = (2 * maxOf(1f, w * b.spacing) / w.coerceAtLeast(1f)).coerceAtMost(1f)
        val take = b.mix * rate * a / 5
        val back = (1 - b.mix) * rate
        fun next(now: Float, under: Float, own: Int) = now + (if (a > 0f) (under / a - now) * take else 0f) + (own - now) * back
        p[0] = next(p[0], red, own shr 16 and 255)
        p[1] = next(p[1], green, own shr 8 and 255)
        p[2] = next(p[2], blue, own and 255)
        return Color.rgb((p[0] + 0.5f).toInt().coerceIn(0, 255), (p[1] + 0.5f).toInt().coerceIn(0, 255), (p[2] + 0.5f).toInt().coerceIn(0, 255))
    }

    // Smudge: blend the paint picked up at the last stamp into the layer through a soft round mask, then pick up
    // what is under the brush now. Works on the stroke's own layer bitmap directly, with float math and proper
    // rounding: blending with the canvas in 8 bit drifts towards black over hundreds of overlapping stamps.
    // Only the stamp's circle inside the bitmap is read and written: past the canvas edge the brush keeps the paint
    // it carries there and puts none down, so dragging in from outside brings in nothing (not transparency, which
    // showed as paper). The selection weakens it pixel by pixel; locked transparency keeps each pixel's alpha.
    private fun smudge(c: Cursor, x: Float, y: Float, w: Float) {
        val s = c.stroke
        val bmp = s.layer.bitmap
        val n = ceil(s.size * (1 + s.brush.tiltSize)).toInt().coerceIn(2, 512) // fixed per stroke
        val left = (x - n / 2f).roundToInt()
        val top = (y - n / 2f).roundToInt()
        val r = w.coerceAtMost(n.toFloat()) / 2
        // The circle's bounds, inside the n×n square and the bitmap.
        val x0 = maxOf(left, floor(x - r).toInt(), 0)
        val y0 = maxOf(top, floor(y - r).toInt(), 0)
        val x1 = minOf(left + n, ceil(x + r).toInt(), bmp.width)
        val y1 = minOf(top + n, ceil(y + r).toInt(), bmp.height)
        if (x1 <= x0 || y1 <= y0) return
        val rw = x1 - x0
        val rh = y1 - y0
        if (smudgePx.size < rw * rh) smudgePx = IntArray(n * n)
        val px = smudgePx
        bmp.getPixels(px, 0, rw, x0, y0, rw, rh) // not premultiplied
        val mask = s.mask
        if (mask != null) {
            if (maskPx.size < rw * rh) maskPx = IntArray(n * n)
            mask.getPixels(maskPx, 0, rw, x0, y0, rw, rh) // ALPHA_8: the selection in the alpha byte
        }
        val carry = c.carry ?: IntArray(n * n).also {
            it.fill(NO_PAINT)
            c.carry = it
        }
        val r2 = r * r
        // A table instead of sqrt() per pixel: Math.sqrt is a JNI call in a debuggable build.
        val falloff = c.falloff ?: FloatArray(FALLOFF_STEPS) { i ->
            s.brush.smudge * Tips.roundAlpha(sqrt((i + 0.5f) / FALLOFF_STEPS), s.brush.hardness)
        }.also { c.falloff = it }
        val step = FALLOFF_STEPS / r2
        var changed = false
        for (j in 0 until rh) {
            val dy = y0 + j + 0.5f - y
            for (i in 0 until rw) {
                val dx = x0 + i + 0.5f - x
                val d2 = dx * dx + dy * dy
                if (d2 >= r2) continue
                val src = carry[(y0 + j - top) * n + (x0 + i - left)]
                val idx = j * rw + i
                if (src == NO_PAINT || src == px[idx]) continue
                var k = falloff[minOf((d2 * step).toInt(), FALLOFF_STEPS - 1)]
                if (mask != null) k *= (maskPx[idx] ushr 24) / 255f
                if (k <= 0f) continue
                val dst = px[idx]
                val out = mix(dst, src, k)
                px[idx] = if (s.lockAlpha) (out and 0xFFFFFF) or (dst and 0xFF000000.toInt()) else out
                changed = true
            }
        }
        if (changed) {
            bmp.setPixels(px, 0, rw, x0, y0, rw, rh)
            onSmudged?.invoke(x0, y0, x1, y1)
        }
        // Pick up what is under the brush now.
        for (j in 0 until rh) System.arraycopy(px, j * rw, carry, (y0 + j - top) * n + (x0 - left), rw)
    }

    // dst moved towards src by k, in premultiplied terms, rounded to nearest. Colors are not premultiplied ARGB.
    // Rounds with + 0.5f and toInt() (no value is negative): roundToInt() costs a JNI call per value in a debuggable
    // build, four per pixel, which took most of the time of a fast smudge stroke.
    private fun mix(dst: Int, src: Int, k: Float): Int {
        val da = (dst ushr 24) / 255f
        val sa = (src ushr 24) / 255f
        val a = da + (sa - da) * k
        if (a <= 0.5f / 255f) return 0
        fun ch(shift: Int): Int {
            val dc = (dst shr shift and 0xFF) * da
            val sc = (src shr shift and 0xFF) * sa
            val v = ((dc + (sc - dc) * k) / a + 0.5f).toInt()
            return if (v > 255) 255 else v
        }
        return ((a * 255 + 0.5f).toInt() shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

// Sample stroke for the brush picker and editor: an S curve, pressure rising and falling, getting faster.
fun brushPreview(b: Brush, cv: Curves, w: Int, h: Int, color: Int): Bitmap {
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val layer = PaintView.Layer("", bmp)
    if (b.smudge > 0f || b.mix > 0f) {
        // Something to smudge or to take up: colored bands.
        val p = Paint()
        listOf(0xFFE53935, 0xFF1E88E5, 0xFFFDD835, 0xFF43A047).forEachIndexed { i, c ->
            p.color = c.toInt()
            layer.canvas.drawRect(w * i / 4f, 0f, w * (i + 1) / 4f, h.toFloat(), p)
        }
    }
    val s = PaintView.Stroke(layer, color, h * 0.4f, b, erase = false, seed = 1, curves = cv)
    for (i in 0..80) {
        val t = i / 80f
        s.points.add(PaintView.Point(w * (0.08f + 0.84f * t), h / 2f + sin(t * 2 * PI.toFloat()) * h * 0.22f, sin(t * PI.toFloat()), 0f, t))
    }
    // The sample is short for its width: shorten long thin ends so it still reaches its full width.
    taper(s.points, b, minOf(s.size, w * 0.03f / maxOf(b.taperIn + b.taperOut, 0.01f)))
    StrokeRenderer().drawFinished(layer.canvas, s)
    return bmp
}
