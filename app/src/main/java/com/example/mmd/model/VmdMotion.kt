package com.example.mmd.model

/** Keyframes of one bone, sorted by frame. Quaternions are x,y,z,w. interp = 64 bytes per key. */
class BoneTrack(
    val name: String,
    val frames: IntArray,
    val positions: FloatArray,   // 3 per key
    val rotations: FloatArray,   // 4 per key
    val interp: ByteArray,       // 64 per key
)

class MorphTrack(val name: String, val frames: IntArray, val weights: FloatArray)

/** Camera keys. interp = 24 bytes per key (X,Y,Z,Rot,Dist,Fov; each x1,x2,y1,y2). */
class CameraTrack(
    val frames: IntArray,
    val distances: FloatArray,
    val positions: FloatArray,   // 3 per key (look-at target)
    val rotations: FloatArray,   // 3 per key (Euler radians x,y,z)
    val interp: ByteArray,
    val fovs: ShortArray,        // degrees
    val perspective: BooleanArray,
)

/** IK on/off keys (VMD "IK / display" section): enabled[i] applies from frames[i] on. */
class IkTrack(val name: String, val frames: IntArray, val enabled: BooleanArray)

class VmdMotion(
    val modelName: String,
    val bones: Map<String, BoneTrack>,
    val morphs: Map<String, MorphTrack>,
    val camera: CameraTrack?,
    val lastFrame: Int,
    val ikSwitches: Map<String, IkTrack> = emptyMap(),
)
