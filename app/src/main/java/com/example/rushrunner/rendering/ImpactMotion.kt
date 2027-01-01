package com.example.rushrunner.rendering

import com.example.rushrunner.gameplay.ObstacleType
import com.example.rushrunner.gameplay.RunnerImpact
import kotlin.math.sin

internal fun impactEase(elapsedNanos: Long, durationNanos: Long): Float {
    val t = (elapsedNanos.toFloat() / durationNanos).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun impactCameraKick(elapsedNanos: Long): Double =
    sin(46.0 * elapsedNanos / NANOS_PER_SECOND) * (1.0 - impactEase(elapsedNanos, 240_000_000L))

internal fun impactRecoil(impact: RunnerImpact): Float {
    val obstacle = impact.obstacle
    if (obstacle.type == ObstacleType.HURDLE) return 0f

    // Account for how far an oncoming car moved in the collision frame.
    val frontEdge = obstacle.z + obstacle.type.halfDepthMeters
    val distance = maxOf(if (impact.wasAirborne) 0.62f else 0.34f, frontEdge + 0.38f)
    val duration = if (impact.wasAirborne) 260_000_000L else 175_000_000L
    return distance * impactEase(impact.elapsedNanos, duration)
}
