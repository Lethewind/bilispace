package dev.lethewind.bilispace.cinema

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D
import com.pico.spatial.ui.foundation.gesture.detectSpatialRotateGesture

@Composable
internal fun Modifier.panelRotation(gesture: CinemaScaleGesture, session: Long): Modifier {
    val context = LocalContext.current
    return pointerInput(gesture, session) {
        try {
            detectSpatialRotateGesture(context, null, constraintsRotationAxis = RotationAxis3D.Y,
                onRotateStart = { gesture.beginPanel(PanelHandle.ROTATE) },
                onRotateEnd = { gesture.finishPanel(commit = true, target = PanelHandle.ROTATE) },
                onRotateCancel = { gesture.finishPanel(commit = false, target = PanelHandle.ROTATE) },
            ) { value ->
                val rotation = value.rotation
                gesture.rotatePanel(rotation.degree, rotation.axis.y)
            }
        } finally {
            gesture.finishPanel(commit = false, target = PanelHandle.ROTATE)
        }
    }
}
