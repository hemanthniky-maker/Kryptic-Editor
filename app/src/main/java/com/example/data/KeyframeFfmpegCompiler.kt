package com.example.data

import com.example.model.AnimatableProperty
import com.example.model.EasingType
import com.example.model.Keyframe
import java.util.Locale
import kotlin.math.abs

/**
 * Compiles keyframe tracks into LGPL-safe FFmpeg filter expression strings
 * supporting LINEAR, EASE_IN, EASE_OUT, and EASE_IN_OUT interpolation curves.
 * All expressions evaluate cleanly using standard FFmpeg avutil math/logic primitives
 * without any GPL filters.
 */
object KeyframeFfmpegCompiler {

    fun compileExpression(
        keyframes: List<Keyframe>,
        defaultValue: Float,
        timeVar: String = "t",
        timeShiftSec: Double = 0.0,
        clampMin: Float? = null,
        clampMax: Float? = null
    ): String {
        if (keyframes.isEmpty()) {
            val clamped = clampStatic(defaultValue, clampMin, clampMax)
            return fmt(clamped.toDouble())
        }
        val sorted = keyframes.sortedBy { it.timeOffsetSec }
        if (sorted.size == 1) {
            val clamped = clampStatic(sorted.first().value, clampMin, clampMax)
            return fmt(clamped.toDouble())
        }

        val uExpr = when {
            abs(timeShiftSec) <= 1e-4 -> timeVar
            timeShiftSec > 0.0 -> "($timeVar-${fmt(timeShiftSec)})"
            else -> "($timeVar+${fmt(-timeShiftSec)})"
        }

        val lastVal = clampStatic(sorted.last().value, clampMin, clampMax).toDouble()
        var expr = fmt(lastVal)

        for (i in sorted.lastIndex - 1 downTo 0) {
            val k0 = sorted[i]
            val k1 = sorted[i + 1]
            val t0 = k0.timeOffsetSec
            val t1 = k1.timeOffsetSec
            val v0 = clampStatic(k0.value, clampMin, clampMax).toDouble()
            val v1 = clampStatic(k1.value, clampMin, clampMax).toDouble()
            val span = t1 - t0
            val dv = v1 - v0

            val segExpr = if (span <= 1e-4 || abs(dv) <= 1e-5) {
                fmt(v0)
            } else {
                val pExpr = "clip(($uExpr-${fmt(t0)})/${fmt(span)},0,1)"
                // Match KeyframeModel cubic-bezier curves: (0.42,0,1,1), (0,0,0.58,1), (0.42,0,0.58,1).
                val easedFactor = when (k1.easing) {
                    EasingType.LINEAR -> pExpr
                    EasingType.EASE_IN -> "pow($pExpr,1.68)"
                    EasingType.EASE_OUT -> "(1-pow(1-$pExpr,1.68))"
                    EasingType.EASE_IN_OUT -> "if(lt($pExpr,0.5),2*pow($pExpr,2),1-2*pow(1-$pExpr,2))"
                }
                "(${fmt(v0)}+(${fmt(dv)})*$easedFactor)"
            }
            expr = "if(lt($uExpr,${fmt(t1)}),$segExpr,$expr)"
        }

        val first = sorted.first()
        val firstVal = clampStatic(first.value, clampMin, clampMax).toDouble()
        expr = "if(lt($uExpr,${fmt(first.timeOffsetSec)}),${fmt(firstVal)},$expr)"

        return if (clampMin != null && clampMax != null) {
            "clip($expr,${fmt(clampMin.toDouble())},${fmt(clampMax.toDouble())})"
        } else {
            expr
        }
    }

    fun hasAnimatedTrack(
        tracks: Map<AnimatableProperty, List<Keyframe>>,
        property: AnimatableProperty
    ): Boolean = tracks[property]?.isNotEmpty() == true

    private fun clampStatic(v: Float, minV: Float?, maxV: Float?): Float {
        var out = v
        if (minV != null) out = maxOf(out, minV)
        if (maxV != null) out = minOf(out, maxV)
        return out
    }

    private fun fmt(value: Double): String = String.format(Locale.US, "%.4f", value)
        .trimEnd('0')
        .let { if (it.endsWith('.')) "${it}0" else it }
}
