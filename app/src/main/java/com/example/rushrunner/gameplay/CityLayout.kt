package com.example.rushrunner.gameplay

import java.util.Random

internal enum class CityModule(val copiesPerSection: Int) {
    SIDEWALK(1),
    CORAL_LOFT(1),
    MINT_ARCADE(1),
    CREAM_TOWER(1),
    LILAC_HALL(1),
    RAILING(2),
    LAMP(4),
    TREE(4),
}

/** Scratch layout for one 30 m section. Reuse it when a track slot recycles. */
internal class CityLayout(private val seed: Long = DEFAULT_SEED) {
    data class Placement(
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        var halfTurn: Boolean = false,
    ) {
        fun place(x: Float, y: Float, z: Float, halfTurn: Boolean) {
            this.x = x
            this.y = y
            this.z = z
            this.halfTurn = halfTurn
        }
    }

    private val random = Random(seed)
    private val placements = Array(CityModule.entries.size) { index ->
        Array(CityModule.entries[index].copiesPerSection) { Placement() }
    }
    private val buildings = arrayOf(
        CityModule.CORAL_LOFT, CityModule.MINT_ARCADE, CityModule.CREAM_TOWER, CityModule.LILAC_HALL,
    )
    private val buildingOrder = IntArray(buildings.size)

    operator fun get(module: CityModule): Array<Placement> = placements[module.ordinal]

    fun setSection(sectionId: Long) {
        // Spread neighboring section IDs across Random's seed space.
        random.setSeed(seed xor (sectionId * SECTION_SEED_STRIDE))
        for (index in buildingOrder.indices) buildingOrder[index] = index
        for (index in buildingOrder.lastIndex downTo 1) {
            val other = random.nextInt(index + 1)
            val building = buildingOrder[index]
            buildingOrder[index] = buildingOrder[other]
            buildingOrder[other] = building
        }

        for (side in 0..1) {
            val halfTurn = side == 0
            val sign = if (halfTurn) -1f else 1f
            for (lot in 0..1) {
                val slot = side * 2 + lot
                val lotStartZ = -lot * LOT_LENGTH_METERS
                val building = buildings[buildingOrder[slot]]
                this[building][0].place(
                    sign * (12.32f + jitter(.32f)), 0f, lotStartZ - 7.5f + jitter(.8f), halfTurn,
                )
                this[CityModule.LAMP][slot].place(
                    sign * (5.78f + jitter(.22f)), SIDEWALK_HEIGHT_METERS, lotStartZ - 3f + jitter(.65f), halfTurn,
                )
                this[CityModule.TREE][slot].place(
                    sign * (6.42f + jitter(.15f)), SIDEWALK_HEIGHT_METERS, lotStartZ - 8f + jitter(.85f), halfTurn,
                )
            }
            // Place the rail after a tree, clear of both the next lamp and the section join.
            val railZ = if (random.nextBoolean()) -12.9f + jitter(.45f) else -27.6f + jitter(.20f)
            this[CityModule.RAILING][side].place(
                sign * (5.18f + jitter(.24f)), SIDEWALK_HEIGHT_METERS, railZ, halfTurn,
            )
        }
    }

    private fun jitter(meters: Float): Float = (random.nextFloat() * 2f - 1f) * meters

    companion object {
        const val DEFAULT_SEED = 20261221L
        val PLACEMENTS_PER_SECTION = CityModule.entries.sumOf(CityModule::copiesPerSection)

        private const val LOT_LENGTH_METERS = EndlessTrack.SECTION_LENGTH_METERS / 2f
        private const val SIDEWALK_HEIGHT_METERS = .14f
        private const val SECTION_SEED_STRIDE = -7046029254386353131L

        /** Identifies the world section currently assigned to a reusable track slot. */
        fun sectionIdAt(slot: Int, travelledSections: Long): Long {
            val count = EndlessTrack.SECTION_COUNT
            val nearest = (travelledSections % count).toInt()
            val offset = (slot - nearest + count) % count
            return travelledSections + offset
        }
    }
}
