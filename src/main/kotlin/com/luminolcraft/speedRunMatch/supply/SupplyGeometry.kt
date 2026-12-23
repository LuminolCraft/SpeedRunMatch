package com.luminolcraft.speedRunMatch.supply

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 补给选址与抽奖的纯计算：最小包围圆、中心偏移、件数与权重抽取。
 */
object SupplyGeometry {

    data class Circle(val x: Double, val z: Double, val radius: Double)

    /** Welzl 增量算法；1 点半径 0，共线取最远两点的圆。 */
    fun enclosing(points: List<Pair<Double, Double>>): Circle {
        require(points.isNotEmpty()) { "至少需要一个点" }
        val unique = points.distinct()
        if (unique.size == 1) return Circle(unique[0].first, unique[0].second, 0.0)

        var circle = Circle(unique[0].first, unique[0].second, 0.0)
        for (i in unique.indices) {
            if (inside(circle, unique[i])) continue
            circle = Circle(unique[i].first, unique[i].second, 0.0)
            for (j in 0 until i) {
                if (inside(circle, unique[j])) continue
                circle = circleFromTwo(unique[i], unique[j])
                for (k in 0 until j) {
                    if (inside(circle, unique[k])) continue
                    circle = circleFromThree(unique[i], unique[j], unique[k])
                }
            }
        }
        return circle
    }

    /** 选中补给点的人数：max(1, floor(n/2))。 */
    fun pickCount(n: Int): Int = maxOf(1, n / 2)

    /** 半径 radius 圆周上等角均匀分布的 count 个点（相对圆心偏移），phase 为弧度相位。 */
    fun ringPoints(radius: Double, count: Int, phase: Double): List<Pair<Double, Double>> {
        if (count <= 0) return emptyList()
        val step = 2 * Math.PI / count
        return List(count) { index ->
            val angle = phase + step * index
            radius * cos(angle) to radius * sin(angle)
        }
    }

    /** 按权重有放回抽取，权重不要求归一化。 */
    fun <T> weightedPick(items: List<Pair<T, Double>>, random: Random): T? {
        if (items.isEmpty()) return null
        val total = items.sumOf { it.second.coerceAtLeast(0.0) }
        if (total <= 0.0) return items.first().first
        var roll = random.nextDouble() * total
        for ([value, weight] in items) {
            roll -= weight
            if (roll < 0.0) return value
        }
        return items.last().first
    }

    private fun inside(circle: Circle, point: Pair<Double, Double>): Boolean {
        val dx = point.first - circle.x
        val dz = point.second - circle.z
        val r = circle.radius + 1e-9
        return dx * dx + dz * dz <= r * r
    }

    private fun circleFromTwo(a: Pair<Double, Double>, b: Pair<Double, Double>): Circle {
        val x = (a.first + b.first) / 2.0
        val z = (a.second + b.second) / 2.0
        return Circle(x, z, distance(x, z, a.first, a.second))
    }

    private fun circleFromThree(
        a: Pair<Double, Double>,
        b: Pair<Double, Double>,
        c: Pair<Double, Double>
    ): Circle {
        val [ax, az] = a
        val [bx, bz] = b
        val [cx, cz] = c
        val d = 2 * (ax * (bz - cz) + bx * (cz - az) + cx * (az - bz))
        if (abs(d) < 1e-9) return farthestPairCircle(a, b, c)

        val a2 = ax * ax + az * az
        val b2 = bx * bx + bz * bz
        val c2 = cx * cx + cz * cz
        val x = (a2 * (bz - cz) + b2 * (cz - az) + c2 * (az - bz)) / d
        val z = (a2 * (cx - bx) + b2 * (ax - cx) + c2 * (bx - ax)) / d
        return Circle(x, z, distance(x, z, ax, az))
    }

    /** 共线退化：取最远两点（包含中间点的那个圆）。 */
    private fun farthestPairCircle(
        a: Pair<Double, Double>,
        b: Pair<Double, Double>,
        c: Pair<Double, Double>
    ): Circle {
        val candidates = listOf(circleFromTwo(a, b), circleFromTwo(b, c), circleFromTwo(a, c))
            .filter { inside(it, a) && inside(it, b) && inside(it, c) }
        return candidates.maxByOrNull { it.radius } ?: circleFromTwo(a, b)
    }

    private fun distance(x1: Double, z1: Double, x2: Double, z2: Double): Double {
        val dx = x1 - x2
        val dz = z1 - z2
        return sqrt(dx * dx + dz * dz)
    }
}
