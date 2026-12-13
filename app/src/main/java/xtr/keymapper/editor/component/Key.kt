package xtr.keymapper.editor.component

import android.content.Context
import android.view.View
import xtr.keymapper.editor.EditorUI
import xtr.keymapper.editor.EditorUiComponent
import xtr.keymapper.editor.EditorUiComponentCallback
import xtr.keymapper.floatingkeys.MovableFloatingActionKey
import xtr.keymapper.keymap.KeymapConfig

class Key private constructor(
    callback: EditorUiComponentCallback,
    context: Context,
    key: xtr.keymapper.keymap.element.Key,
    centerPosition: Boolean
) : EditorUiComponent(callback, context, key.x, key.y) {

    private val floatingKey: MovableFloatingActionKey = addKey(key, centerPosition)

    constructor(
        callback: EditorUiComponentCallback,
        context: Context,
        key: xtr.keymapper.keymap.element.Key
    ) : this(callback, context, key, false)

    constructor(
        callback: EditorUiComponentCallback,
        context: Context,
        x: Float,
        y: Float
    ) : this(
        callback, context, xtr.keymapper.keymap.element.Key().also {
            it.code = "KEY_X"
            it.x = x
            it.y = y
        }, true
    )

    override fun toConfigLine(): String {
        return floatingKey.getData()
    }

    private fun addKey(key: xtr.keymapper.keymap.element.Key, centerPosition: Boolean): MovableFloatingActionKey {
        val keymapConfig = KeymapConfig(context)

        val floatingKey = MovableFloatingActionKey(context, { floatingActionKey ->
            callback.removeComponent(this, floatingActionKey.frameView)
        }, callback.keysContainerView)

        floatingKey.setText(key.code!!.substring(4))
        if (centerPosition) {
            floatingKey.animateCenterToPosition(key.x, key.y, 300L)
        } else {
            floatingKey.animateToPosition(key.x, key.y, 300L)
        }
        floatingKey.setOnClickListener(this::onFloatingKeyClick)

        val scale = keymapConfig.floatingKeysSize.takeIf { it > 0f }?.coerceIn(0.5f, 1.5f) ?: 1f
        floatingKey.frameView.scaleX = scale
        floatingKey.frameView.scaleY = scale

        return floatingKey
    }

    private fun onFloatingKeyClick(view: View) {
        callback.setOnKeyListener(EditorUI.KeyInFocusListener { floatingKey.setText(it!!) })
    }
}
