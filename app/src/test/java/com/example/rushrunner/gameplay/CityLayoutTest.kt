package com.example.rushrunner.gameplay

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CityLayoutTest {
    @Test
    fun theSameSeedReproducesLayoutsRegardlessOfVisitOrder() {
        val first = CityLayout(1234L)
        val repeated = CityLayout(1234L)
        val different = CityLayout(4321L)
        val sections = (0L..45L).associateWith { snapshot(first, it) }

        for (sectionId in 45L downTo 0L) {
            assertEquals(sections.getValue(sectionId), snapshot(repeated, sectionId))
        }
        assertNotEquals(sections.getValue(0L), snapshot(different, 0L))
        val lotAssignments = sections.values.map { section ->
            buildings.map { building ->
                val placement = section.getValue(building).single()
                val side = if (placement.x < 0f) 0 else 2
                val lot = if (placement.z > -15f) 0 else 1
                side + lot
            }
        }
        assertTrue(lotAssignments.toSet().size > 1)
    }

    @Test
    fun sceneryFitsItsSectionAndLeavesTheRoadClear() {
        val layout = CityLayout()
        for (sectionId in 0L..199L) {
            layout.setSection(sectionId)
            val scenery = CityModule.entries.filter { it != CityModule.SIDEWALK }.flatMap { module ->
                val (halfX, halfZ) = when (module) {
                    CityModule.LAMP -> .85f to .55f
                    CityModule.RAILING -> .20f to 2f
                    CityModule.TREE -> 1.30f to 1.30f
                    else -> 4f to 5.7f
                }
                layout[module].map { placement ->
                    val ground = if (module in buildings) 0f else .14f
                    assertEquals(ground, placement.y, 0f)
                    assertEquals(placement.x < 0f, placement.halfTurn)
                    assertTrue("$module intrudes on a lane in section $sectionId", abs(placement.x) - halfX >= 4.5f)
                    assertTrue("$module crosses a section join in section $sectionId", placement.z + halfZ <= 0f)
                    assertTrue("$module crosses a section join in section $sectionId", placement.z - halfZ >= -30f)
                    Footprint(module, placement.x, placement.z, halfX, halfZ)
                }
            }
            for (index in scenery.indices) {
                val first = scenery[index]
                for (otherIndex in index + 1 until scenery.size) {
                    val second = scenery[otherIndex]
                    val separated = abs(first.x - second.x) >= first.halfX + second.halfX ||
                        abs(first.z - second.z) >= first.halfZ + second.halfZ
                    assertTrue("${first.module} overlaps ${second.module} in section $sectionId", separated)
                }
            }
        }
    }

    @Test
    fun sectionIdsStayOnTheirSlotsUntilThoseSlotsRecycle() {
        val track = EndlessTrack()
        var before = sectionIds(track)
        repeat(40) { wrap ->
            track.advance(2_999_999_999L)
            assertArrayEquals(before, sectionIds(track))
            track.advance(1L)
            val after = sectionIds(track)
            val recycledSlot = wrap % EndlessTrack.SECTION_COUNT
            val expected = before.copyOf().apply { this[recycledSlot] += EndlessTrack.SECTION_COUNT.toLong() }
            assertArrayEquals(expected, after)
            val slotsFromCamera = after.indices.sortedByDescending(track::sectionZ)
            assertEquals((wrap + 1L..wrap + EndlessTrack.SECTION_COUNT.toLong()).toList(), slotsFromCamera.map { after[it] })
            before = after
        }
        assertEquals(1_200.0, track.distanceMeters, 0.0)

        track.advance(22_500_000_000L)
        assertEquals(47L, track.sectionLengthsTravelled)
        assertEquals((47L..52L).toList(), sectionIds(track).sorted())
    }

    private fun snapshot(layout: CityLayout, sectionId: Long): Map<CityModule, List<CityLayout.Placement>> {
        layout.setSection(sectionId)
        return CityModule.entries.associateWith { module -> layout[module].map { it.copy() } }
    }

    private fun sectionIds(track: EndlessTrack) = LongArray(EndlessTrack.SECTION_COUNT) { slot ->
        CityLayout.sectionIdAt(slot, track.sectionLengthsTravelled)
    }

    private data class Footprint(val module: CityModule, val x: Float, val z: Float, val halfX: Float, val halfZ: Float)

    private companion object {
        val buildings = setOf(CityModule.CORAL_LOFT, CityModule.MINT_ARCADE, CityModule.CREAM_TOWER, CityModule.LILAC_HALL)
    }
}
