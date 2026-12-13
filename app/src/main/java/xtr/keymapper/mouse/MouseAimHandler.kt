package xtr.keymapper.mouse

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import xtr.keymapper.InputEventCodes.BTN_EXTRA
import xtr.keymapper.InputEventCodes.BTN_MIDDLE
import xtr.keymapper.InputEventCodes.BTN_MOUSE
import xtr.keymapper.InputEventCodes.BTN_RIGHT
import xtr.keymapper.InputEventCodes.BTN_SIDE
import xtr.keymapper.InputEventCodes.REL_X
import xtr.keymapper.InputEventCodes.REL_Y
import xtr.keymapper.keymap.element.Camera
import xtr.keymapper.keymap.element.MouseAimConfig
import xtr.keymapper.server.IInputInterface
import xtr.keymapper.server.InputService
import xtr.keymapper.server.pid.PointerId
import kotlin.math.hypot
import kotlin.math.sqrt

internal interface AimScheduler {
    fun postDelayed(delayMs: Long, task: Runnable)
    fun cancelAll()
}

private class MainAimScheduler : AimScheduler {
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override fun postDelayed(delayMs: Long, task: Runnable) {
        handler.postDelayed(task, delayMs)
    }

    override fun cancelAll() {
        handler.removeCallbacksAndMessages(null)
    }
}

class MouseAimHandler internal constructor(
    private val config: MouseAimConfig,
    private val scheduler: AimScheduler
) {
    private val aimLock = Any()
    private var currentX = config.xCenter
    private var currentY = config.yCenter
    private var aimPointerDown = false
    private var resetting = false
    private var resetGeneration = 0L
    private var pendingDx = 0f
    private var pendingDy = 0f

    private val rapidFireLock = Any()
    private var rapidFireThread: Thread? = null
    private var rapidFireActive = false
    private var rapidFireGeneration = 0L

    private val area = RectF()
    private lateinit var service: IInputInterface
    private val pointerIdMouse = PointerId.pid1.id
    private val pointerIdAim = PointerId.pid2.id

    constructor(config: MouseAimConfig) : this(config, MainAimScheduler())

    constructor(camera: Camera) : this(
        MouseAimConfig(
            camera.x, camera.y, 0F, 0F, 0F, 0F, true,
            camera.xSensitivity, camera.ySensitivity, false
        )
    )

    fun setInterface(input: IInputInterface) {
        service = input
    }

    fun setDimensions(width: Int, height: Int) {
        if (config.width == 0F || config.height == 0F) {
            // Reset pointer if jumping out of screenspace
            area.left = 0F; area.top = 0F
            area.right = width.toFloat()
            area.bottom = height.toFloat()
        } else {
            // An area around the center point
            area.left = config.xCenter - config.width
            area.right = config.xCenter + config.width
            area.top = config.yCenter - config.height
            area.bottom = config.yCenter + config.height
        }
    }

    fun resetPointer() {
        val delayMs = service.keymapConfig.swipeDelayMs.coerceAtLeast(0).toLong()
        val needUpFirst: Boolean
        val upX: Float
        val upY: Float
        val gen: Long
        synchronized(aimLock) {
            if (resetting) return
            needUpFirst = aimPointerDown
            upX = currentX
            upY = currentY
            pendingDx = 0f
            pendingDy = 0f
            if (!needUpFirst || delayMs == 0L) {
                currentX = config.xCenter
                currentY = config.yCenter
                aimPointerDown = true
            } else {
                aimPointerDown = false
                resetting = true
            }
            gen = ++resetGeneration
        }

        if (!needUpFirst) {
            service.injectEvent(config.xCenter, config.yCenter, InputService.DOWN, pointerIdAim)
            return
        }

        service.injectEvent(upX, upY, InputService.UP, pointerIdAim)

        if (delayMs == 0L) {
            service.injectEvent(config.xCenter, config.yCenter, InputService.DOWN, pointerIdAim)
            return
        }

        scheduler.postDelayed(delayMs) {
            val downX: Float
            val downY: Float
            val moveX: Float
            val moveY: Float
            val hasPendingMove: Boolean
            synchronized(aimLock) {
                if (!resetting || gen != resetGeneration) return@postDelayed
                resetting = false
                aimPointerDown = true
                currentX = config.xCenter
                currentY = config.yCenter
                downX = currentX
                downY = currentY
                hasPendingMove = pendingDx != 0f || pendingDy != 0f
                if (hasPendingMove) {
                    currentX += pendingDx
                    currentY += pendingDy
                    pendingDx = 0f
                    pendingDy = 0f
                    if (config.limitedBounds && area.width() > 0f && area.height() > 0f) {
                        currentX = currentX.coerceIn(area.left, area.right)
                        currentY = currentY.coerceIn(area.top, area.bottom)
                    }
                }
                moveX = currentX
                moveY = currentY
            }
            service.injectEvent(downX, downY, InputService.DOWN, pointerIdAim)
            if (hasPendingMove) {
                service.injectEvent(moveX, moveY, InputService.MOVE, pointerIdAim)
            }
        }
    }

    fun handleEvent(code: Int, value: Int, listener: OnButtonClickListener) {
        when (code) {
            REL_X -> handleRelativeMove(dx = calculateScaledX(value), dy = 0f)
            REL_Y -> handleRelativeMove(dx = 0f, dy = calculateScaledY(value))

            BTN_MOUSE -> handlePrimaryClick(value)

            BTN_SIDE, BTN_MIDDLE, BTN_EXTRA, BTN_RIGHT ->
                listener.onButtonClick(code, value)
        }
    }

    private fun handleRelativeMove(dx: Float, dy: Float) {
        var triggerReset = false
        val targetX: Float
        val targetY: Float
        synchronized(aimLock) {
            if (resetting) {
                pendingDx += dx
                pendingDy += dy
                return
            }
            currentX += dx
            currentY += dy
            if (config.limitedBounds && area.width() > 0f && area.height() > 0f &&
                (currentX > area.right || currentX < area.left ||
                    currentY > area.bottom || currentY < area.top)
            ) {
                currentX = currentX.coerceIn(area.left, area.right)
                currentY = currentY.coerceIn(area.top, area.bottom)
                triggerReset = true
            }
            targetX = currentX
            targetY = currentY
        }
        if (triggerReset) {
            resetPointer()
        } else {
            service.injectEvent(targetX, targetY, InputService.MOVE, pointerIdAim)
        }
    }

    private fun handlePrimaryClick(value: Int) {
        if (value == InputService.DOWN && service.keymapConfig.rapidFireEnabled) {
            startRapidFire()
            return
        }
        if (value == InputService.UP && stopRapidFire()) {
            return
        }
        service.injectEvent(config.xleftClick, config.yleftClick, value, pointerIdMouse)
    }

    private fun startRapidFire() {
        val cps = service.keymapConfig.rapidFireCps.coerceIn(4, 25)
        val periodMs = (1000L / cps).coerceAtLeast(40L)
        val holdMs = minOf(25L, periodMs / 2L)
        val restMs = (periodMs - holdMs).coerceAtLeast(15L)

        synchronized(rapidFireLock) {
            if (rapidFireActive) return
            rapidFireActive = true
            val gen = ++rapidFireGeneration
            rapidFireThread = Thread({
                var held = false
                try {
                    while (true) {
                        val active = synchronized(rapidFireLock) {
                            rapidFireActive && gen == rapidFireGeneration
                        }
                        if (!active) break
                        service.injectEvent(config.xleftClick, config.yleftClick, InputService.DOWN, pointerIdMouse)
                        held = true
                        Thread.sleep(holdMs)
                        service.injectEvent(config.xleftClick, config.yleftClick, InputService.UP, pointerIdMouse)
                        held = false
                        Thread.sleep(restMs)
                    }
                } catch (_: InterruptedException) {
                } finally {
                    if (held) {
                        service.injectEvent(config.xleftClick, config.yleftClick, InputService.UP, pointerIdMouse)
                    }
                    synchronized(rapidFireLock) {
                        if (gen == rapidFireGeneration) {
                            rapidFireActive = false
                            rapidFireThread = null
                        }
                    }
                }
            }, "xtmapper-rapidfire").also { it.start() }
        }
    }

    private fun stopRapidFire(): Boolean {
        val threadToStop: Thread?
        val wasActive: Boolean
        synchronized(rapidFireLock) {
            wasActive = rapidFireActive
            rapidFireActive = false
            rapidFireGeneration++
            threadToStop = rapidFireThread
            rapidFireThread = null
        }
        threadToStop?.interrupt()
        return wasActive
    }

    private fun calculateScaledX(value: Int): Float {
        if (config.applyNonLinearScaling) {
            val dx = (config.xCenter - currentX).toDouble()
            val dy = (config.yCenter - currentY).toDouble()
            val distance = hypot(dx, dy)

            val maxWidth = (area.right - area.left).toDouble()
            val minDistanceToApplyScaling = maxWidth / 20
            return if (maxWidth > 0.0 && distance > minDistanceToApplyScaling)
                config.xSensitivity * value * sqrt(minDistanceToApplyScaling / distance).toFloat()
            else value * config.xSensitivity
        }
        return if (config.xSensitivity != 1.0F) value * config.xSensitivity else value.toFloat()
    }

    private fun calculateScaledY(value: Int): Float =
        if (config.ySensitivity != 1.0F) value * config.ySensitivity else value.toFloat()

    internal fun cancelPendingReset() {
        synchronized(aimLock) {
            resetting = false
            resetGeneration++
            pendingDx = 0f
            pendingDy = 0f
        }
        scheduler.cancelAll()
    }

    internal fun stopQuietly() {
        cancelPendingReset()
        stopRapidFire()
    }

    fun stop() {
        stopQuietly()
        val shouldUp: Boolean
        val x: Float
        val y: Float
        synchronized(aimLock) {
            shouldUp = aimPointerDown
            aimPointerDown = false
            x = currentX
            y = currentY
        }
        if (shouldUp) {
            service.injectEvent(x, y, InputService.UP, pointerIdAim)
        }
    }

    fun interface OnButtonClickListener {
        fun onButtonClick(code: Int, value: Int)
    }
}
