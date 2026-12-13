package xtr.keymapper.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.RemoteException
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import com.google.android.material.slider.Slider
import xtr.keymapper.IRemoteService
import xtr.keymapper.R
import xtr.keymapper.Utils
import xtr.keymapper.databinding.FloatingFpsHudBinding
import xtr.keymapper.editor.ShowKeymapService
import xtr.keymapper.keymap.KeymapConfig
import xtr.keymapper.keymap.KeymapProfiles
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * GG Mouse Pro-style floating quick-access bubble, live FPS HUD panel, and optional
 * virtual center crosshair overlay managed by TouchPointer.
 */
class FloatingHudOverlay(
    context: Context,
    private val windowManager: WindowManager,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun getSelectedProfileName(): String?
        fun getRemoteService(): IRemoteService?
        fun isPaused(): Boolean
        fun togglePaused(): Boolean
        fun openEditor()
        fun stopMapping()
    }

    private val themedContext = ContextThemeWrapper(context, R.style.Theme_XtMapper)
    private val prefs = themedContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val density = themedContext.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(themedContext).scaledTouchSlop

    private var bubbleView: ImageView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null
    private var panelBinding: FloatingFpsHudBinding? = null
    private var virtualCrosshairView: VirtualCrosshairView? = null
    private var bindingUi = false

    fun syncWithConfig() {
        if (!Settings.canDrawOverlays(themedContext)) {
            destroy()
            return
        }
        val config = KeymapConfig(themedContext)
        if (config.floatingHudEnabled) {
            ensureBubbleVisible()
        } else {
            hidePanel()
            removeBubble()
        }
        if (config.virtualCrosshairEnabled) {
            ensureCrosshairVisible(config.virtualCrosshairStyle)
        } else {
            removeCrosshair()
        }
        if (panelView != null) {
            refreshPanelState()
        }
        updateBubbleTint()
    }

    fun destroy() {
        hidePanel()
        removeBubble()
        removeCrosshair()
    }

    @Suppress("DEPRECATION")
    private fun overlayWindowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureBubbleVisible() {
        if (bubbleView != null) return
        val sizePx = (42 * density).roundToInt()
        val padPx = (9 * density).roundToInt()
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xCC161116.toInt())
            setStroke((1.5f * density).roundToInt(), 0xAAFF1442.toInt())
        }
        val view = ImageView(themedContext).apply {
            setImageResource(R.drawable.ic_baseline_mouse_36)
            setPadding(padPx, padPx, padPx, padPx)
            background = bg
            elevation = 6 * density
        }
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(PREF_BUBBLE_X, (16 * density).roundToInt())
            y = prefs.getInt(PREF_BUBBLE_Y, (180 * density).roundToInt())
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var dragging = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = (startX + dx).roundToInt()
                        params.y = (startY + dy).roundToInt()
                        safeUpdateViewLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        prefs.edit()
                            .putInt(PREF_BUBBLE_X, params.x)
                            .putInt(PREF_BUBBLE_Y, params.y)
                            .apply()
                    } else {
                        togglePanel()
                    }
                    true
                }
                else -> false
            }
        }

        if (safeAddView(view, params)) {
            bubbleView = view
            bubbleParams = params
            updateBubbleTint()
        }
    }

    private fun updateBubbleTint() {
        val color = if (callbacks.isPaused()) 0xFFFF3B2D.toInt() else Color.WHITE
        bubbleView?.setColorFilter(color)
    }

    private fun togglePanel() {
        if (panelView != null) {
            hidePanel()
        } else {
            showPanel()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showPanel() {
        if (panelView != null) return
        val binding = FloatingFpsHudBinding.inflate(LayoutInflater.from(themedContext))
        val root = binding.root
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        root.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                hidePanel()
                true
            } else {
                false
            }
        }

        bindPanelListeners(binding)
        if (safeAddView(root, params)) {
            panelView = root
            panelBinding = binding
            refreshPanelState()
        }
    }

    private fun bindPanelListeners(binding: FloatingFpsHudBinding) {
        binding.hudCloseBtn.setOnClickListener { hidePanel() }

        binding.hudPauseBtn.setOnClickListener {
            callbacks.togglePaused()
            updateBubbleTint()
            refreshPauseUi(binding)
        }

        binding.hudEditorBtn.setOnClickListener {
            hidePanel()
            callbacks.openEditor()
        }

        binding.hudStopBtn.setOnClickListener {
            hidePanel()
            callbacks.stopMapping()
        }

        binding.hudSliderAimX.addOnChangeListener { _, value, fromUser ->
            binding.hudAimXLabel.text = formatSensLabel(R.string.x_sensitivity, value)
            if (fromUser) Unit
        }
        binding.hudSliderAimY.addOnChangeListener { _, value, fromUser ->
            binding.hudAimYLabel.text = formatSensLabel(R.string.y_sensitivity, value)
            if (fromUser) Unit
        }
        val aimTouchListener = object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val profileName = callbacks.getSelectedProfileName()
                val updated = KeymapProfiles(themedContext).updateMouseAimSensitivity(
                    profileName,
                    binding.hudSliderAimX.value,
                    binding.hudSliderAimY.value
                )
                if (updated) reloadRemoteKeymap()
            }
        }
        binding.hudSliderAimX.addOnSliderTouchListener(aimTouchListener)
        binding.hudSliderAimY.addOnSliderTouchListener(aimTouchListener)

        binding.hudSliderCursor.addOnChangeListener { _, value, _ ->
            binding.hudCursorLabel.text = formatSensLabel(R.string.mouse_sensitivity, value)
        }
        binding.hudSliderCursor.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                val config = KeymapConfig(themedContext)
                config.mouseSensitivity = slider.value.coerceIn(0.1f, 5.0f)
                config.applySharedPrefs(saveShortcutKeys = false)
                reloadRemoteKeymap()
            }
        })

        binding.hudSwitchRapidFire.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUi) return@setOnCheckedChangeListener
            val config = KeymapConfig(themedContext)
            config.rapidFireEnabled = isChecked
            config.applySharedPrefs(saveShortcutKeys = false)
            reloadRemoteKeymap()
        }

        binding.hudSwitchCrosshair.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUi) return@setOnCheckedChangeListener
            val config = KeymapConfig(themedContext)
            config.virtualCrosshairEnabled = isChecked
            config.applySharedPrefs(saveShortcutKeys = false)
            if (isChecked) ensureCrosshairVisible(config.virtualCrosshairStyle) else removeCrosshair()
        }

        binding.hudBtnCrosshairStyle.setOnClickListener {
            val config = KeymapConfig(themedContext)
            config.virtualCrosshairStyle = (config.virtualCrosshairStyle + 1) % 3
            config.virtualCrosshairEnabled = true
            config.applySharedPrefs(saveShortcutKeys = false)
            bindingUi = true
            binding.hudSwitchCrosshair.isChecked = true
            bindingUi = false
            ensureCrosshairVisible(config.virtualCrosshairStyle)
        }

        binding.hudSwitchShowControls.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUi) return@setOnCheckedChangeListener
            val config = KeymapConfig(themedContext)
            config.showControls = isChecked
            config.applySharedPrefs(saveShortcutKeys = false)
            if (isChecked) {
                ShowKeymapService.start(themedContext, callbacks.getSelectedProfileName())
            } else {
                themedContext.stopService(Intent(themedContext, ShowKeymapService::class.java))
            }
        }
    }

    private fun refreshPanelState() {
        val binding = panelBinding ?: return
        bindingUi = true
        try {
            val profileName = callbacks.getSelectedProfileName() ?: KeymapProfiles.DEFAULT_PROFILE_NAME
            binding.hudProfileTitle.text = profileName
            refreshPauseUi(binding)

            val profile = KeymapProfiles(themedContext).getProfile(profileName, false)
            val aim = profile.mouseAimConfig
            if (aim != null) {
                binding.hudAimSection.visibility = View.VISIBLE
                binding.hudNoAimHint.visibility = View.GONE
                val xVal = aim.xSensitivity.coerceIn(0.1f, 5.0f)
                val yVal = aim.ySensitivity.coerceIn(0.1f, 5.0f)
                binding.hudSliderAimX.value = xVal
                binding.hudSliderAimY.value = yVal
                binding.hudAimXLabel.text = formatSensLabel(R.string.x_sensitivity, xVal)
                binding.hudAimYLabel.text = formatSensLabel(R.string.y_sensitivity, yVal)
            } else {
                binding.hudAimSection.visibility = View.GONE
                binding.hudNoAimHint.visibility = View.VISIBLE
            }

            val config = KeymapConfig(themedContext)
            val cursorSens = (config.mouseSensitivity ?: 1f).coerceIn(0.1f, 5.0f)
            binding.hudSliderCursor.value = cursorSens
            binding.hudCursorLabel.text = formatSensLabel(R.string.mouse_sensitivity, cursorSens)
            binding.hudSwitchRapidFire.isChecked = config.rapidFireEnabled
            binding.hudSwitchCrosshair.isChecked = config.virtualCrosshairEnabled
            binding.hudSwitchShowControls.isChecked = config.showControls
        } finally {
            bindingUi = false
        }
    }

    private fun refreshPauseUi(binding: FloatingFpsHudBinding) {
        val paused = callbacks.isPaused()
        binding.hudStatusBadge.setText(if (paused) R.string.hud_status_paused else R.string.hud_status_active)
        binding.hudStatusBadge.setTextColor(if (paused) 0xFFFF3B2D.toInt() else 0xFF3FB900.toInt())
        binding.hudPauseBtn.setText(if (paused) R.string.hud_resume else R.string.hud_pause)
    }

    private fun formatSensLabel(resId: Int, value: Float): String =
        "${themedContext.getString(resId)}: ${((value * 100f).roundToInt() / 100f)}"

    private fun reloadRemoteKeymap() {
        try {
            callbacks.getRemoteService()?.reloadKeymap()
        } catch (e: RemoteException) {
            Log.w(TAG, "Failed to reload remote keymap from HUD", e)
        }
    }

    private fun ensureCrosshairVisible(style: Int) {
        val existing = virtualCrosshairView
        if (existing != null) {
            existing.style = style
            existing.invalidate()
            return
        }
        val sizePx = (28 * density).roundToInt()
        val view = VirtualCrosshairView(themedContext, style)
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alpha = 0.8f
            }
        }
        Utils.applyEmptyTouchableRegion(view)
        if (safeAddView(view, params)) {
            virtualCrosshairView = view
        }
    }

    private fun hidePanel() {
        panelView?.let { safeRemoveView(it) }
        panelView = null
        panelBinding = null
    }

    private fun removeBubble() {
        bubbleView?.let { safeRemoveView(it) }
        bubbleView = null
        bubbleParams = null
    }

    private fun removeCrosshair() {
        virtualCrosshairView?.let { safeRemoveView(it) }
        virtualCrosshairView = null
    }

    private fun safeAddView(view: View, params: WindowManager.LayoutParams): Boolean = try {
        windowManager.addView(view, params)
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "Failed to add floating HUD overlay view", e)
        false
    }

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to update floating HUD layout", e)
        }
    }

    private fun safeRemoveView(view: View) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.removeView(view)
            } else if (view.parent != null) {
                windowManager.removeViewImmediate(view)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to remove floating HUD view", e)
        }
    }

    private class VirtualCrosshairView(context: Context, var style: Int) : View(context) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xAA000000.toInt()
            strokeCap = Paint.Cap.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val d = resources.displayMetrics.density
            when (style) {
                1 -> {
                    fillPaint.color = 0xEEFF2947.toInt()
                    outlinePaint.strokeWidth = 1.5f * d
                    canvas.drawCircle(cx, cy, 3.2f * d, outlinePaint)
                    canvas.drawCircle(cx, cy, 2.5f * d, fillPaint)
                }
                2 -> {
                    val gap = 3.5f * d
                    val len = 9f * d
                    strokePaint.color = 0xEE00F5D4.toInt()
                    strokePaint.strokeWidth = 1.8f * d
                    outlinePaint.strokeWidth = 3.2f * d
                    drawCrossLines(canvas, cx, cy, gap, len, outlinePaint)
                    drawCrossLines(canvas, cx, cy, gap, len, strokePaint)
                }
                else -> {
                    val gap = 3f * d
                    val len = 8f * d
                    strokePaint.color = 0xEE39FF14.toInt()
                    strokePaint.strokeWidth = 1.6f * d
                    outlinePaint.strokeWidth = 3f * d
                    drawCrossLines(canvas, cx, cy, gap, len, outlinePaint)
                    drawCrossLines(canvas, cx, cy, gap, len, strokePaint)
                    fillPaint.color = 0xEEFF2947.toInt()
                    canvas.drawCircle(cx, cy, 1.6f * d, fillPaint)
                }
            }
        }

        private fun drawCrossLines(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            gap: Float,
            len: Float,
            paint: Paint
        ) {
            canvas.drawLine(cx - len, cy, cx - gap, cy, paint)
            canvas.drawLine(cx + gap, cy, cx + len, cy, paint)
            canvas.drawLine(cx, cy - len, cx, cy - gap, paint)
            canvas.drawLine(cx, cy + gap, cx, cy + len, paint)
        }
    }

    companion object {
        private const val TAG = "FloatingHudOverlay"
        private const val PREF_BUBBLE_X = "floating_hud_x"
        private const val PREF_BUBBLE_Y = "floating_hud_y"
    }
}
