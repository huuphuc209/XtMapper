package xtr.keymapper.mouse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xtr.keymapper.IRemoteServiceCallback
import xtr.keymapper.InputEventCodes.REL_X
import xtr.keymapper.InputEventCodes.REL_Y
import xtr.keymapper.keymap.KeymapConfig
import xtr.keymapper.keymap.KeymapProfile
import xtr.keymapper.keymap.element.MouseAimConfig
import xtr.keymapper.server.IInputInterface
import xtr.keymapper.server.InputService
import xtr.keymapper.server.event.KeyEventHandler
import xtr.keymapper.server.event.MouseEventHandler

class MouseAimHandlerTest {

    private data class RecordedEvent(
        val x: Float,
        val y: Float,
        val action: Int,
        val pointerId: Int
    )

    private class FakeScheduler : AimScheduler {
        val pending = mutableListOf<Runnable>()

        override fun postDelayed(delayMs: Long, task: Runnable) {
            pending.add(task)
        }

        override fun cancelAll() {
            pending.clear()
        }

        fun runNext() {
            pending.removeAt(0).run()
        }
    }

    private class FakeInputInterface(override val keymapConfig: KeymapConfig) : IInputInterface {
        val events = mutableListOf<RecordedEvent>()

        override fun injectEvent(x: Float, y: Float, action: Int, pointerId: Int) {
            events.add(RecordedEvent(x, y, action, pointerId))
        }

        override fun injectHoverEvent(x: Float, y: Float, pointerId: Int) {}
        override fun injectRightClickEvent(x: Float, y: Float, pointerId: Int, pressed: Boolean) {}
        override fun injectMiddleClickEvent(x: Float, y: Float, pointerId: Int, pressed: Boolean) {}
        override fun injectScroll(x: Float, y: Float, value: Float) {}
        override fun pauseResumeKeymap() {}
        override val keyEventHandler: KeyEventHandler get() = throw UnsupportedOperationException()
        override val mouseEventHandler: MouseEventHandler get() = throw UnsupportedOperationException()
        override val keymapProfile: KeymapProfile get() = throw UnsupportedOperationException()
        override val callback: IRemoteServiceCallback get() = throw UnsupportedOperationException()
        override fun moveCursorX(x: Int) {}
        override fun moveCursorY(y: Int) {}
        override fun hideCursor() {}
        override fun showCursor() {}
        override fun toggleKeyboardBlock() {}
        override val isKeyboardBlocked: Boolean get() = false
    }

    @Test
    fun initialEntryInjectsDownDirectlyAndZeroDelayEdgeResetIsSynchronous() {
        val config = KeymapConfig(null).apply { swipeDelayMs = 0 }
        val input = FakeInputInterface(config)
        val scheduler = FakeScheduler()
        val aim = MouseAimConfig(500f, 500f, 100f, 100f, 100f, 100f, true, 1f, 1f, false)
        val handler = MouseAimHandler(aim, scheduler).apply {
            setInterface(input)
            setDimensions(1920, 1080)
        }

        handler.resetPointer()
        assertEquals(0, scheduler.pending.size)
        assertEquals(listOf(InputService.DOWN), input.events.map { it.action })

        // Crosses the right edge (> 600), triggering synchronous UP -> DOWN reset.
        input.events.clear()
        handler.handleEvent(REL_X, 150) {}
        assertEquals(0, scheduler.pending.size)
        assertEquals(listOf(InputService.UP, InputService.DOWN), input.events.map { it.action })
        assertEquals(500f, input.events.last().x, 0.01f)
        assertEquals(500f, input.events.last().y, 0.01f)
    }

    @Test
    fun delayedEdgeResetCoalescesMovementWithoutDuplicateResets() {
        val config = KeymapConfig(null).apply { swipeDelayMs = 10 }
        val input = FakeInputInterface(config)
        val scheduler = FakeScheduler()
        val aim = MouseAimConfig(500f, 500f, 100f, 100f, 100f, 100f, true, 1f, 1f, false)
        val handler = MouseAimHandler(aim, scheduler).apply {
            setInterface(input)
            setDimensions(1920, 1080)
        }

        // Initial activation presses down immediately without a stray UP.
        handler.resetPointer()
        assertEquals(0, scheduler.pending.size)
        assertEquals(listOf(InputService.DOWN), input.events.map { it.action })
        input.events.clear()

        // Crosses the right edge (> 600), triggering a single delayed reset.
        handler.handleEvent(REL_X, 150) {}
        assertEquals(1, scheduler.pending.size)
        assertEquals(listOf(InputService.UP), input.events.map { it.action })

        // Movement arriving during the reset delay is buffered rather than emitting MOVE after UP.
        handler.handleEvent(REL_X, 20) {}
        handler.handleEvent(REL_Y, -15) {}
        assertEquals(1, scheduler.pending.size)
        assertEquals(listOf(InputService.UP), input.events.map { it.action })

        // Completing the reset emits DOWN at center followed by a single MOVE with buffered delta.
        scheduler.runNext()
        assertEquals(
            listOf(InputService.UP, InputService.DOWN, InputService.MOVE),
            input.events.map { it.action }
        )
        assertEquals(500f, input.events[1].x, 0.01f)
        assertEquals(500f, input.events[1].y, 0.01f)
        assertEquals(520f, input.events[2].x, 0.01f)
        assertEquals(485f, input.events[2].y, 0.01f)
    }

    @Test
    fun stopCancelsPendingResetAndOnlyReleasesIfDown() {
        val config = KeymapConfig(null).apply { swipeDelayMs = 10 }
        val input = FakeInputInterface(config)
        val scheduler = FakeScheduler()
        val aim = MouseAimConfig(500f, 500f, 100f, 100f, 100f, 100f, true, 1f, 1f, false)
        val handler = MouseAimHandler(aim, scheduler).apply {
            setInterface(input)
            setDimensions(1920, 1080)
        }

        // Stopping before activation does not inject an extra UP.
        handler.stop()
        assertTrue(input.events.isEmpty())

        // Activate then hit edge to queue delayed reset.
        handler.resetPointer()
        handler.handleEvent(REL_X, 150) {}
        assertEquals(1, scheduler.pending.size)

        handler.stop()
        assertTrue(scheduler.pending.isEmpty())
    }
}
