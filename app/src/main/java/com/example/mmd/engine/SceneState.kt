package com.example.mmd.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

enum class CameraMode { FREE, MOTION }

/**
 * MMD-style camera: looks at (tx,ty,tz); eye = target + Ry*Rx*Rz * (0, 0, distance).
 * distance is negative (camera in front of the model, which faces -Z).
 */
data class SceneCamera(
    val tx: Float = 0f, val ty: Float = 10f, val tz: Float = 0f,
    val distance: Float = -40f,
    val rotX: Float = 0f, val rotY: Float = 0f, val rotZ: Float = 0f,
    val fovDeg: Float = 30f,
)

data class ModelInfo(
    val id: Int,
    val name: String,
    val vertexCount: Int,
    val boneCount: Int,
    val materialCount: Int,
    val visible: Boolean,
    val motionName: String?,
)

/** Everything the UI and the render loop share. The UI writes it via ViewModel, the game loop advances it. */
data class SceneState(
    val frame: Float = 0f,          // 30 fps animation frames
    val lastFrame: Int = 0,
    val playing: Boolean = false,
    val loop: Boolean = true,
    val camera: SceneCamera = SceneCamera(),
    val cameraMode: CameraMode = CameraMode.FREE,
    val hasCameraMotion: Boolean = false,
    val models: List<ModelInfo> = emptyList(),
    val selectedModelId: Int? = null,
    val physicsEnabled: Boolean = true,
    val outline: Boolean = true,
    val groundShadow: Boolean = true,
    val speed: Float = 1f,
    val lightYaw: Float = -0.38f,      // direction the light travels: x = sin(yaw)cos(pitch), y = sin(pitch), z = cos(yaw)cos(pitch)
    val lightPitch: Float = -0.64f,
    val loading: Boolean = false,
    val message: String? = null,
)

@Singleton
class SceneStore @Inject constructor() {
    val state = MutableStateFlow(SceneState())
    fun update(f: (SceneState) -> SceneState) = state.update(f)
}
