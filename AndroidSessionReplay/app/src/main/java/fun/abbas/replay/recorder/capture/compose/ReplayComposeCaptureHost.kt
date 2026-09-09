package `fun`.abbas.replay.recorder.capture.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayComposeDirtyReason

/**
 * Session lifecycle host for Compose capture. Signals host attach/detach dirty
 * hints; individual markers unregister themselves via Modifier.Node onDetach.
 * Does not hold business state.
 */
@Composable
fun ReplayComposeCaptureHost(
    scope: ReplayComposeCaptureScope,
    content: @Composable () -> Unit,
) {
    DisposableEffect(scope) {
        scope.markDirty(ReplayComposeDirtyReason.HostLifecycle)
        onDispose {
            scope.markDirty(ReplayComposeDirtyReason.HostLifecycle)
        }
    }
    content()
}
