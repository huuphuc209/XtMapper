package xtr.keymapper.editor.component

import android.content.Context
import xtr.keymapper.R
import xtr.keymapper.editor.EditorUiComponent
import xtr.keymapper.editor.EditorUiComponentCallback
import xtr.keymapper.floatingkeys.MovableFloatingActionKey
import xtr.keymapper.keymap.KeymapProfiles
import xtr.keymapper.keymap.element.Key

class RightClick(
    mCallback: EditorUiComponentCallback,
    context: Context,
    x: Float,
    y: Float
) : EditorUiComponent(mCallback, context, x, y) {

    private val rightClick: MovableFloatingActionKey = MovableFloatingActionKey(
        context, { floatingActionKey ->
            callback.removeComponent(this, floatingActionKey.frameView)
        }, mCallback.keysContainerView
    ).also {
        val scale = xtr.keymapper.keymap.KeymapConfig(context).floatingKeysSize
            .takeIf { s -> s > 0f }?.coerceIn(0.5f, 1.5f) ?: 1f
        it.setText(R.string.right_click)
        it.frameView.scaleX = scale
        it.frameView.scaleY = scale
        it.animateCenterToPosition(x, y, 300L)
    }

    constructor(mCallback: EditorUiComponentCallback, context: Context, rightClick: Key?) :
        this(mCallback, context, rightClick!!.x, rightClick.y)

    override fun toConfigLine(): String {
        return KeymapProfiles.MOUSE_RIGHT + " " + rightClick.getCenterX() + " " + rightClick.getCenterY()
    }
}
