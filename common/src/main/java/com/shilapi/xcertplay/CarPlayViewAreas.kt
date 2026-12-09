package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.AirPlayInfoPlist
import com.shilapi.xcertplay.airplay.AirPlayViewArea

/** The full-size areas used to move a fixed dock during a CarPlay session. */
class CarPlayViewAreas private constructor(
    val areas: List<AirPlayViewArea>,
    initial: Int,
) {
    @Volatile var current: Int = initial
        private set

    fun withDock(dockEdge: Int): Int? = areas.indexOfFirst { it.dockEdge == dockEdge }.takeIf { it >= 0 }

    fun use(index: Int) {
        current = index.coerceIn(0, areas.lastIndex)
    }

    companion object {
        fun build(width: Int, height: Int, dock: CarPlayDock): CarPlayViewAreas? {
            val edge = dock.edge ?: return null
            val areas = listOf(
                AirPlayViewArea(width, height, dockEdge = AirPlayInfoPlist.DOCK_EDGE_DRIVER_SIDE),
                AirPlayViewArea(width, height, dockEdge = AirPlayInfoPlist.DOCK_EDGE_BOTTOM),
            )
            return CarPlayViewAreas(areas, areas.indexOfFirst { it.dockEdge == edge })
        }
    }
}
