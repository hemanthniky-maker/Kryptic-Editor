package com.example.model

import java.util.UUID
import kotlin.math.abs

enum class EasingType(val id: String, val label: String) {
    LINEAR("linear", "Linear"),
    EASE_IN("ease_in", "Ease In"),
    EASE_OUT("ease_out", "Ease Out"),
    EASE_IN_OUT("ease_in_out", "Ease In-Out");

    fun apply(progress: Double): Double {
        val u = progress.coerceIn(0.0, 1.0)
        if (u <= 0.0) return 0.0
        if (u >= 1.0) return 1.0
        return when (this) {
            LINEAR -> u
            EASE_IN -> evaluateCubicBezier(0.42, 0.0, 1.0, 1.0, u)
            EASE_OUT -> evaluateCubicBezier(0.0, 0.0, 0.58, 1.0, u)
            EASE_IN_OUT -> evaluateCubicBezier(0.42, 0.0, 0.58, 1.0, u)
        }
    }

    companion object {
        fun fromId(id: String?): EasingType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true) }
                ?: EASE_IN_OUT

        /**
         * Evaluates 1D cubic Bezier curve defined by P0=(0,0), P1=(p1x,p1y), P2=(p2x,p2y), P3=(1,1)
         * at horizontal progress x in [0, 1] using Newton-Raphson with bisection fallback.
         */
        fun evaluateCubicBezier(
            p1x: Double,
            p1y: Double,
            p2x: Double,
            p2y: Double,
            x: Double
        ): Double {
            val targetX = x.coerceIn(0.0, 1.0)
            var t = targetX
            var lo = 0.0
            var hi = 1.0

            repeat(8) {
                val curX = sampleCurve(p1x, p2x, t)
                val err = curX - targetX
                if (abs(err) < 1e-6) {
                    return sampleCurve(p1y, p2y, t).coerceIn(0.0, 1.0)
                }
                if (err < 0.0) lo = t else hi = t
                val deriv = sampleCurveDerivative(p1x, p2x, t)
                val next = if (abs(deriv) > 1e-6) t - err / deriv else (lo + hi) * 0.5
                t = if (next > lo && next < hi) next else (lo + hi) * 0.5
            }

            repeat(10) {
                val curX = sampleCurve(p1x, p2x, t)
                val err = curX - targetX
                if (abs(err) < 1e-6) return@repeat
                if (err < 0.0) lo = t else hi = t
                t = (lo + hi) * 0.5
            }
            return sampleCurve(p1y, p2y, t).coerceIn(0.0, 1.0)
        }

        private fun sampleCurve(p1: Double, p2: Double, t: Double): Double {
            val inv = 1.0 - t
            return 3.0 * inv * inv * t * p1 + 3.0 * inv * t * t * p2 + t * t * t
        }

        private fun sampleCurveDerivative(p1: Double, p2: Double, t: Double): Double {
            val inv = 1.0 - t
            return 3.0 * inv * inv * p1 + 6.0 * inv * t * (p2 - p1) + 3.0 * t * t * (1.0 - p2)
        }
    }
}

enum class AnimatableProperty(
    val id: String,
    val label: String,
    val minValue: Float,
    val maxValue: Float,
    val defaultValue: Float
) {
    SCALE("scale", "Scale", 0.20f, 4.0f, 1.0f),
    POSITION_X("position_x", "Position X", -1.0f, 1.0f, 0.0f),
    POSITION_Y("position_y", "Position Y", -1.0f, 1.0f, 0.0f),
    ROTATION("rotation", "Rotation", -180f, 180f, 0.0f),
    OPACITY("opacity", "Opacity", 0.0f, 1.0f, 1.0f),
    COLOR_BRIGHTNESS("color_brightness", "Brightness", -0.5f, 0.5f, 0.0f),
    COLOR_CONTRAST("color_contrast", "Contrast", 0.5f, 1.8f, 1.0f),
    COLOR_SATURATION("color_saturation", "Saturation", 0.0f, 2.0f, 1.0f),
    AUDIO_VOLUME("audio_volume", "Volume", 0.0f, 2.0f, 1.0f);

    fun clamp(value: Float): Float = value.coerceIn(minValue, maxValue)

    companion object {
        fun fromId(id: String?): AnimatableProperty? =
            entries.firstOrNull {
                it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true)
            }
    }
}

data class Keyframe(
    val id: String = UUID.randomUUID().toString(),
    val timeOffsetSec: Double,
    val value: Float,
    val easing: EasingType = EasingType.EASE_IN_OUT
)

object KeyframeInterpolator {
    const val MATCH_TOLERANCE_SEC = 0.06

    fun evaluateAt(
        keyframes: List<Keyframe>,
        timeOffsetSec: Double,
        fallback: Float
    ): Float {
        if (keyframes.isEmpty()) return fallback
        val sorted = keyframes.sortedBy { it.timeOffsetSec }
        if (sorted.size == 1 || timeOffsetSec <= sorted.first().timeOffsetSec) {
            return sorted.first().value
        }
        if (timeOffsetSec >= sorted.last().timeOffsetSec) {
            return sorted.last().value
        }
        for (i in 0 until sorted.lastIndex) {
            val k0 = sorted[i]
            val k1 = sorted[i + 1]
            if (timeOffsetSec <= k1.timeOffsetSec) {
                val span = (k1.timeOffsetSec - k0.timeOffsetSec)
                if (span <= 1e-6) return k1.value
                val u = ((timeOffsetSec - k0.timeOffsetSec) / span).coerceIn(0.0, 1.0)
                val eased = k1.easing.apply(u)
                return k0.value + (k1.value - k0.value) * eased.toFloat()
            }
        }
        return sorted.last().value
    }

    fun findNear(
        keyframes: List<Keyframe>,
        timeOffsetSec: Double,
        toleranceSec: Double = MATCH_TOLERANCE_SEC
    ): Keyframe? = keyframes
        .filter { abs(it.timeOffsetSec - timeOffsetSec) <= toleranceSec }
        .minByOrNull { abs(it.timeOffsetSec - timeOffsetSec) }

    fun toggleAt(
        keyframes: List<Keyframe>,
        timeOffsetSec: Double,
        value: Float,
        easing: EasingType = EasingType.EASE_IN_OUT,
        maxTimeSec: Double = Double.MAX_VALUE
    ): List<Keyframe> {
        val clampedTime = timeOffsetSec.coerceIn(0.0, maxTimeSec.coerceAtLeast(0.0))
        val existing = findNear(keyframes, clampedTime)
        return if (existing != null) {
            keyframes.filterNot { it.id == existing.id }
        } else {
            (keyframes + Keyframe(
                timeOffsetSec = roundTimeSec(clampedTime),
                value = value,
                easing = easing
            )).sortedBy { it.timeOffsetSec }
        }
    }

    fun upsertAt(
        keyframes: List<Keyframe>,
        timeOffsetSec: Double,
        value: Float,
        easing: EasingType = EasingType.EASE_IN_OUT,
        maxTimeSec: Double = Double.MAX_VALUE
    ): List<Keyframe> {
        val clampedTime = timeOffsetSec.coerceIn(0.0, maxTimeSec.coerceAtLeast(0.0))
        val existing = findNear(keyframes, clampedTime)
        return if (existing != null) {
            keyframes.map { kf ->
                if (kf.id == existing.id) kf.copy(value = value) else kf
            }.sortedBy { it.timeOffsetSec }
        } else {
            (keyframes + Keyframe(
                timeOffsetSec = roundTimeSec(clampedTime),
                value = value,
                easing = easing
            )).sortedBy { it.timeOffsetSec }
        }
    }

    fun updateEasingNear(
        keyframes: List<Keyframe>,
        timeOffsetSec: Double,
        easing: EasingType
    ): List<Keyframe> {
        val existing = findNear(keyframes, timeOffsetSec) ?: return keyframes
        return keyframes.map { kf ->
            if (kf.id == existing.id) kf.copy(easing = easing) else kf
        }
    }

    fun findPreviousTimeSec(
        keyframes: List<Keyframe>,
        currentTimeOffsetSec: Double,
        toleranceSec: Double = MATCH_TOLERANCE_SEC
    ): Double? = keyframes
        .filter { it.timeOffsetSec < currentTimeOffsetSec - toleranceSec }
        .maxOfOrNull { it.timeOffsetSec }

    fun findNextTimeSec(
        keyframes: List<Keyframe>,
        currentTimeOffsetSec: Double,
        toleranceSec: Double = MATCH_TOLERANCE_SEC
    ): Double? = keyframes
        .filter { it.timeOffsetSec > currentTimeOffsetSec + toleranceSec }
        .minOfOrNull { it.timeOffsetSec }

    fun allUniqueTimestampsSec(
        tracks: Map<AnimatableProperty, List<Keyframe>>,
        mergeWithinSec: Double = 0.03
    ): List<Double> {
        val raw = tracks.values.flatten().map { it.timeOffsetSec }.sorted()
        val result = mutableListOf<Double>()
        for (t in raw) {
            val prev = result.lastOrNull()
            if (prev == null || abs(t - prev) > mergeWithinSec) {
                result += t
            }
        }
        return result
    }

    fun sliceKeyframes(
        tracks: Map<AnimatableProperty, List<Keyframe>>,
        fromSec: Double,
        toSec: Double
    ): Map<AnimatableProperty, List<Keyframe>> {
        if (tracks.isEmpty()) return emptyMap()
        val span = (toSec - fromSec).coerceAtLeast(0.05)
        val out = mutableMapOf<AnimatableProperty, List<Keyframe>>()
        tracks.forEach { (prop, list) ->
            val sorted = list.sortedBy { it.timeOffsetSec }
            val inside = sorted.filter { it.timeOffsetSec in (fromSec - 0.02)..(toSec + 0.02) }
                .map {
                    it.copy(
                        id = UUID.randomUUID().toString(),
                        timeOffsetSec = roundTimeSec((it.timeOffsetSec - fromSec).coerceIn(0.0, span))
                    )
                }
                .toMutableList()
            val spansStart = fromSec > 0.0 &&
                sorted.any { it.timeOffsetSec < fromSec - 0.02 } &&
                sorted.any { it.timeOffsetSec > fromSec + 0.02 }
            if (spansStart && inside.none { it.timeOffsetSec <= 0.02 }) {
                val boundaryVal = evaluateAt(sorted, fromSec, sorted.first().value)
                inside += Keyframe(
                    timeOffsetSec = 0.0,
                    value = boundaryVal,
                    easing = EasingType.LINEAR
                )
            }
            val spansEnd = sorted.any { it.timeOffsetSec < toSec - 0.02 } &&
                sorted.any { it.timeOffsetSec > toSec + 0.02 }
            if (spansEnd && inside.none { abs(it.timeOffsetSec - span) <= 0.02 }) {
                val boundaryVal = evaluateAt(sorted, toSec, sorted.last().value)
                val segEasing = sorted.firstOrNull { it.timeOffsetSec > toSec }?.easing ?: EasingType.EASE_IN_OUT
                inside += Keyframe(
                    timeOffsetSec = roundTimeSec(span),
                    value = boundaryVal,
                    easing = segEasing
                )
            }
            if (inside.isNotEmpty()) {
                out[prop] = inside.sortedBy { it.timeOffsetSec }
            }
        }
        return out
    }

    private fun roundTimeSec(v: Double): Double = (v * 1000.0).let { kotlin.math.round(it) / 1000.0 }
}

fun Map<AnimatableProperty, List<Keyframe>>.evaluateProperty(
    property: AnimatableProperty,
    timeOffsetSec: Double,
    fallback: Float
): Float {
    val track = this[property]
    if (track.isNullOrEmpty()) return fallback
    return KeyframeInterpolator.evaluateAt(track, timeOffsetSec, fallback)
}
