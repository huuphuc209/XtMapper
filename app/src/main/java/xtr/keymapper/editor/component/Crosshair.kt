package xtr.keymapper.editor.component

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import xtr.keymapper.R
import xtr.keymapper.databinding.CrosshairBinding
import xtr.keymapper.databinding.MouseAimConfigBinding
import xtr.keymapper.databinding.ResizableBinding
import xtr.keymapper.editor.EditorUI
import xtr.keymapper.editor.EditorUiComponent
import xtr.keymapper.editor.EditorUiComponentCallback
import xtr.keymapper.floatingkeys.MovableFloatingActionKey
import xtr.keymapper.floatingkeys.MovableFrameLayout
import xtr.keymapper.keymap.KeymapConfig
import xtr.keymapper.keymap.KeymapProfile
import xtr.keymapper.keymap.element.MouseAimConfig

class Crosshair(callback: EditorUiComponentCallback, context: Context, x: Float, y: Float) :
    EditorUiComponent(callback, context, x, y) {

    private val crosshairView: MovableFrameLayout
    private val leftClick: MovableFloatingActionKey

    private val profile: KeymapProfile
        get() = callback.profile

    private val mouseAimConfig: MouseAimConfig
        get() = profile.mouseAimConfig!!

    constructor(mCallback: EditorUiComponentCallback, context: Context, mouseAimConfig: MouseAimConfig) :
            this(mCallback, context, mouseAimConfig.xCenter, mouseAimConfig.yCenter)

    init {
        if (profile.mouseAimConfig == null) {
            profile.mouseAimConfig = MouseAimConfig()
        }

        val binding = CrosshairBinding.inflate(layoutInflater, callback.keysContainerView, true)
        crosshairView = binding.root

        with(binding) {
            expandButton.setOnClickListener { view -> onExpandButtonClicked(view) }
            editButton.setOnClickListener { showMouseAimSettingsDialog() }
            closeButton.setOnClickListener {
                callback.removeComponent(this@Crosshair, crosshairView, leftClick.frameView)
            }
        }

        crosshairView.animateToPosition(x, y, 500L)

        leftClick = addLeftClick(mouseAimConfig.xleftClick, mouseAimConfig.yleftClick)
    }

    override fun toConfigLine(): String {
        crosshairView.finishPendingPositionAnimation()
        return mouseAimConfig.apply {
            setCenterXY(crosshairView)
            setLeftClickXY(leftClick)
        }.data
    }

   private fun onExpandButtonClicked(view: View) {
    val options = arrayOf<CharSequence>(
        context.getString(R.string.limit_to_specified_area),
        context.getString(R.string.allow_moving_pointer_out_of_screen)
    )

    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.adjust_bounds)
        .setItems(options) { _, which ->
            mouseAimConfig.apply {
                width = 0f
                height = 0f
                if (which == 0) {
                    limitedBounds = true
                    // Delay for 100ms to skip layout changes
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ ResizableArea() }, 100)
                } else {
                    limitedBounds = false
                }
            }
        }
        .create()
        .apply {
            setupOverlayWindowType()
            show()
        }
}

    private fun addLeftClick(x: Float, y: Float): MovableFloatingActionKey {
        val scale = KeymapConfig(context).floatingKeysSize.takeIf { it > 0f }?.coerceIn(0.5f, 1.5f) ?: 1f
        return MovableFloatingActionKey(context, { }, callback.keysContainerView).apply {
            setText(R.string.left_click)
            frameView.scaleX = scale
            frameView.scaleY = scale
            animateCenterToPosition(x, y, 300L)
        }
    }

    fun showMouseAimSettingsDialog() {
        val keymapConfig = KeymapConfig(context)
        val binding = MouseAimConfigBinding.inflate(layoutInflater, null, false)

        with(binding) {
            rightClickCheckbox.isChecked = keymapConfig.rightClickMouseAim
            graveKeyCheckbox.isChecked = keymapConfig.keyGraveMouseAim
            applyNonLinearScalingCheckbox.isChecked = mouseAimConfig.applyNonLinearScaling
            sliderXSensitivity.value = mouseAimConfig.xSensitivity
            sliderYSensitivity.value = mouseAimConfig.ySensitivity
        }

        AlertDialog.Builder(context)
            .setView(binding.root)
            .setPositiveButton(R.string.ok) { _, _ ->
                keymapConfig.apply {
                    rightClickMouseAim = binding.rightClickCheckbox.isChecked
                    keyGraveMouseAim = binding.graveKeyCheckbox.isChecked
                    applySharedPrefs()
                }

                mouseAimConfig.apply {
                    applyNonLinearScaling = binding.applyNonLinearScalingCheckbox.isChecked
                    xSensitivity = binding.sliderXSensitivity.value
                    ySensitivity = binding.sliderYSensitivity.value
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
            .apply {
                setupOverlayWindowType()
                show()
            }
    }

    private fun AlertDialog.setupOverlayWindowType() {
        if (android.provider.Settings.canDrawOverlays(context)) {
            @Suppress("DEPRECATION")
            window?.setType(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            )
        }
    }

    fun animateLeftClick(x: Float, y: Float) {
        leftClick.animateCenterToPosition(x, y, 300L)
    }

    inner class ResizableArea : View.OnTouchListener, View.OnClickListener {
        private val rootView: ViewGroup
        private var defaultPivotX = 0f
        private var defaultPivotY = 0f

        init {
            val resizableBinding = ResizableBinding.inflate(layoutInflater, callback.keysContainerView, true)
            rootView = resizableBinding.root
            resizableBinding.dragHandle.setOnTouchListener(this)
            resizableBinding.saveButton.setOnClickListener(this)
            moveView()
        }

        private fun updatePivotAndAdjustPosition() {
            // Keep view centered during resizing actions
            if (defaultPivotX > 0) {
                val deltaX = rootView.pivotX - defaultPivotX
                val deltaY = rootView.pivotY - defaultPivotY
                rootView.x -= deltaX
                rootView.y -= deltaY
            }
            defaultPivotX = rootView.pivotX
            defaultPivotY = rootView.pivotY
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_MOVE) {
                EditorUI.resizeView(rootView, event.x.toInt(), event.y.toInt())
                updatePivotAndAdjustPosition()
            } else {
                v.performClick()
            }
            return true
        }

        override fun onClick(v: View) {
            val centerX = rootView.x + rootView.pivotX
            val centerY = rootView.y + rootView.pivotY

            crosshairView.finishPendingPositionAnimation()
            crosshairView.apply {
                x = centerX
                y = centerY
            }

            mouseAimConfig.apply {
                width = rootView.pivotX
                height = rootView.pivotY
            }

            callback.keysContainerView.removeView(rootView)
            rootView.invalidate()
        }

        private fun moveView() {
            rootView.x = crosshairView.x - crosshairView.width
            rootView.y = crosshairView.y - crosshairView.height
        }
    }
}

