package `fun`.abbas.replay.recorder.internal

import android.app.Activity
import android.app.Dialog
import android.widget.PopupWindow
import `fun`.abbas.replay.recorder.api.ReplayWindowType

/**
 * Stable multi-window identity for capture + scene aggregation.
 * Prefer instance-scoped ids so two simultaneous dialogs do not collide.
 */
data class WindowDescriptor(
    val id: String,
    val name: String,
    val type: ReplayWindowType,
    val zIndex: Int,
) {
    companion object {
        fun forActivity(activity: Activity, zIndex: Int): WindowDescriptor {
            val name = activity.javaClass.simpleName
            // Instance-scoped (same strategy as Dialog/Popup) so recreate and
            // two live Activities of the same class do not share a capture session.
            return WindowDescriptor(
                id = "activity:${activity.javaClass.name}:${System.identityHashCode(activity)}",
                name = name,
                type = ReplayWindowType.Activity,
                zIndex = zIndex,
            )
        }

        fun forDialog(dialog: Dialog, name: String, zIndex: Int): WindowDescriptor =
            WindowDescriptor(
                id = "dialog:${dialog.javaClass.simpleName}:${System.identityHashCode(dialog)}",
                name = name,
                type = ReplayWindowType.Dialog,
                zIndex = zIndex,
            )

        fun forPopup(popup: PopupWindow, name: String, zIndex: Int): WindowDescriptor =
            WindowDescriptor(
                id = "popup:$name:${System.identityHashCode(popup)}",
                name = name,
                type = ReplayWindowType.Popup,
                zIndex = zIndex,
            )

        fun forWindow(
            window: android.view.Window,
            name: String,
            type: ReplayWindowType,
            zIndex: Int,
        ): WindowDescriptor =
            WindowDescriptor(
                id = when (type) {
                    ReplayWindowType.Dialog ->
                        "dialog:$name:${System.identityHashCode(window)}"
                    ReplayWindowType.Popup ->
                        "popup:$name:${System.identityHashCode(window)}"
                    ReplayWindowType.Activity ->
                        "activity:$name:${System.identityHashCode(window)}"
                    ReplayWindowType.Other ->
                        "other:$name:${System.identityHashCode(window)}"
                },
                name = name,
                type = type,
                zIndex = zIndex,
            )
    }
}

fun ReplayWindowType.wireName(): String = when (this) {
    ReplayWindowType.Activity -> "activity"
    ReplayWindowType.Dialog -> "dialog"
    ReplayWindowType.Popup -> "popup"
    ReplayWindowType.Other -> "other"
}
