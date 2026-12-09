package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.media.TouchMoveCoalescer.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchMoveCoalescerTest {
    @Test
    fun coalescesBackToBackMovesToLatestCoordinates() {
        val coalescer = TouchMoveCoalescer()
        val down = listOf(AirPlayContact(id = 0, x = 0.1, y = 0.1, down = true))
        val move1 = listOf(AirPlayContact(id = 0, x = 0.2, y = 0.2, down = true))
        val move2 = listOf(AirPlayContact(id = 0, x = 0.3, y = 0.3, down = true))
        val move3 = listOf(AirPlayContact(id = 0, x = 0.4, y = 0.4, down = true))

        assertEquals(Action.SendImmediately, coalescer.submit(down))
        val task = coalescer.submit(move1) as Action.ScheduleMove
        assertEquals(Action.Coalesced, coalescer.submit(move2))
        assertEquals(Action.Coalesced, coalescer.submit(move3))
        assertEquals(move3, coalescer.takePendingMove(task.generation))
        assertNull(coalescer.takePendingMove(task.generation))
    }

    @Test
    fun liftClearsPendingMoveAndSendsImmediately() {
        val coalescer = TouchMoveCoalescer()
        val down = listOf(AirPlayContact(id = 0, x = 0.1, y = 0.1, down = true))
        val move = listOf(AirPlayContact(id = 0, x = 0.5, y = 0.5, down = true))
        val up = listOf(AirPlayContact(id = 0, x = 0.5, y = 0.5, down = false))

        assertEquals(Action.SendImmediately, coalescer.submit(down))
        val task = coalescer.submit(move) as Action.ScheduleMove
        assertEquals(Action.SendImmediately, coalescer.submit(up))
        assertNull(coalescer.takePendingMove(task.generation))
    }

    @Test
    fun queuedMoveFromPreviousGestureCannotTakeMoveFromNextGesture() {
        val coalescer = TouchMoveCoalescer()
        val firstDown = AirPlayContact(id = 0, x = 0.1, y = 0.1, down = true)
        val firstMove = firstDown.copy(x = 0.2)
        val secondDown = firstDown.copy(x = 0.7)
        val secondMove = secondDown.copy(x = 0.8)

        assertEquals(Action.SendImmediately, coalescer.submit(listOf(firstDown)))
        val firstTask = coalescer.submit(listOf(firstMove)) as Action.ScheduleMove
        assertEquals(Action.SendImmediately, coalescer.submit(listOf(firstMove.copy(down = false))))
        assertEquals(Action.SendImmediately, coalescer.submit(listOf(secondDown)))
        val secondTask = coalescer.submit(listOf(secondMove)) as Action.ScheduleMove

        assertNull(coalescer.takePendingMove(firstTask.generation))
        assertEquals(listOf(secondMove), coalescer.takePendingMove(secondTask.generation))
    }

    @Test
    fun secondPointerChangeIsNeverCoalesced() {
        val coalescer = TouchMoveCoalescer()
        val oneDown = listOf(AirPlayContact(id = 0, x = 0.2, y = 0.2, down = true))
        val twoDown = listOf(
            AirPlayContact(id = 0, x = 0.2, y = 0.2, down = true),
            AirPlayContact(id = 1, x = 0.8, y = 0.8, down = true),
        )
        val twoMove = listOf(
            AirPlayContact(id = 0, x = 0.25, y = 0.25, down = true),
            AirPlayContact(id = 1, x = 0.75, y = 0.75, down = true),
        )

        assertEquals(Action.SendImmediately, coalescer.submit(oneDown))
        assertEquals(Action.SendImmediately, coalescer.submit(twoDown))
        val task = coalescer.submit(twoMove) as Action.ScheduleMove
        assertEquals(twoMove, coalescer.takePendingMove(task.generation))
    }
}
