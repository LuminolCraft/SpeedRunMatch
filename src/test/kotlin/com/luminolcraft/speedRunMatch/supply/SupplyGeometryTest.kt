package com.luminolcraft.speedRunMatch.supply

import org.junit.jupiter.api.Test
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SupplyGeometryTest {

    private fun distance(circle: SupplyGeometry.Circle, point: Pair<Double, Double>): Double {
        val dx = point.first - circle.x
        val dz = point.second - circle.z
        return sqrt(dx * dx + dz * dz)
    }

    @Test
    fun `single point radius is zero`() {
        val circle = SupplyGeometry.enclosing(listOf(12.0 to -8.0))
        assertEquals(12.0, circle.x)
        assertEquals(-8.0, circle.z)
        assertEquals(0.0, circle.radius)
    }

    @Test
    fun `two points use midpoint and half distance`() {
        val circle = SupplyGeometry.enclosing(listOf(0.0 to 0.0, 10.0 to 0.0))
        assertEquals(5.0, circle.x)
        assertEquals(0.0, circle.z)
        assertEquals(5.0, circle.radius)
    }

    @Test
    fun `collinear points use farthest pair`() {
        val circle = SupplyGeometry.enclosing(listOf(0.0 to 0.0, 5.0 to 0.0, 20.0 to 0.0))
        assertEquals(10.0, circle.x)
        assertEquals(0.0, circle.z)
        assertEquals(10.0, circle.radius)
        assertTrue(distance(circle, 5.0 to 0.0) <= circle.radius + 1e-9)
    }

    @Test
    fun `all duplicate points collapse to one`() {
        val circle = SupplyGeometry.enclosing(listOf(3.0 to 3.0, 3.0 to 3.0, 3.0 to 3.0))
        assertEquals(0.0, circle.radius)
    }

    @Test
    fun `triangle circle encloses every point`() {
        val points = listOf(0.0 to 0.0, 4.0 to 0.0, 0.0 to 3.0)
        val circle = SupplyGeometry.enclosing(points)
        points.forEach { assertTrue(distance(circle, it) <= circle.radius + 1e-9) }
        assertEquals(2.0, circle.x, 0.0001)
        assertEquals(1.5, circle.z, 0.0001)
    }

    @Test
    fun `random point cloud stays enclosed`() {
        val random = Random(42)
        val points = List(50) { random.nextDouble(-1000.0, 1000.0) to random.nextDouble(-1000.0, 1000.0) }
        val circle = SupplyGeometry.enclosing(points)
        points.forEach { assertTrue(distance(circle, it) <= circle.radius + 1e-6) }
    }

    @Test
    fun `pick count is half rounded down with minimum one`() {
        assertEquals(1, SupplyGeometry.pickCount(0))
        assertEquals(1, SupplyGeometry.pickCount(1))
        assertEquals(1, SupplyGeometry.pickCount(2))
        assertEquals(2, SupplyGeometry.pickCount(5))
        assertEquals(4, SupplyGeometry.pickCount(8))
        assertEquals(8, SupplyGeometry.pickCount(16))
    }

    @Test
    fun `weighted pick respects weights`() {
        val random = Random(7)
        val items = listOf("low" to 0.01, "high" to 0.99)
        val counts = mutableMapOf("low" to 0, "high" to 0)
        repeat(2000) {
            val picked = SupplyGeometry.weightedPick(items, random)
            counts[picked!!] = counts.getValue(picked) + 1
        }
        assertTrue(counts.getValue("high") > counts.getValue("low") * 10)
    }

    @Test
    fun `weighted pick handles empty and zero weights`() {
        assertEquals(null, SupplyGeometry.weightedPick<String>(emptyList(), Random(1)))
        assertEquals("a", SupplyGeometry.weightedPick(listOf("a" to 0.0), Random(1)))
        assertNotNull(SupplyGeometry.weightedPick(listOf("a" to 0.0, "b" to 0.0), Random(1)))
    }
}
