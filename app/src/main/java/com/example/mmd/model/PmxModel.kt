package com.example.mmd.model

data class Vec2(val x: Float, val y: Float)
data class Vec3(val x: Float, val y: Float, val z: Float)
data class Vec4(val x: Float, val y: Float, val z: Float, val w: Float)

data class PmxHeader(
    val version: Float,
    val utf8: Boolean,
    val additionalUvCount: Int,
    val vertexIndexSize: Int,
    val textureIndexSize: Int,
    val materialIndexSize: Int,
    val boneIndexSize: Int,
    val morphIndexSize: Int,
    val rigidIndexSize: Int,
)

data class PmxInfo(
    val name: String,
    val nameEn: String,
    val comment: String,
    val commentEn: String,
)

object SkinType {
    const val BDEF1: Byte = 0
    const val BDEF2: Byte = 1
    const val BDEF4: Byte = 2
    const val SDEF: Byte = 3
    const val QDEF: Byte = 4
}

/**
 * Structure-of-arrays mesh, laid out for direct upload to GL buffers.
 * Every vertex is normalized to 4 bone influences (unused slots: index 0, weight 0).
 * Arrays:
 *  positions/normals: 3 floats per vertex, uvs: 2, additionalUvs: 4 * additionalUvCount,
 *  boneIndices: 4 ints, boneWeights: 4 floats, sdef: 9 floats (C, R0, R1) only meaningful for SDEF vertices.
 */
data class PmxMesh(
    val vertexCount: Int,
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val additionalUvs: FloatArray,
    val boneIndices: IntArray,
    val boneWeights: FloatArray,
    val skinTypes: ByteArray,
    val sdef: FloatArray,
    val edgeScales: FloatArray,
    val indices: IntArray,
)

data class PmxMaterial(
    val name: String,
    val nameEn: String,
    val diffuse: Vec4,
    val specular: Vec3,
    val specularPower: Float,
    val ambient: Vec3,
    val flags: Int,
    val edgeColor: Vec4,
    val edgeSize: Float,
    val textureIndex: Int,
    val sphereTextureIndex: Int,
    val sphereMode: Int,        // 0 none, 1 multiply, 2 add, 3 subtexture
    val sharedToon: Boolean,
    val toonIndex: Int,         // texture index, or shared toon 0..9 when sharedToon
    val memo: String,
    val indexOffset: Int,       // first index in PmxMesh.indices
    val indexCount: Int,
) {
    val doubleSided get() = flags and 0x01 != 0
    val groundShadow get() = flags and 0x02 != 0
    val castShadow get() = flags and 0x04 != 0
    val receiveShadow get() = flags and 0x08 != 0
    val drawEdge get() = flags and 0x10 != 0
}

data class PmxIkLink(
    val boneIndex: Int,
    val hasLimit: Boolean,
    val limitMin: Vec3?,
    val limitMax: Vec3?,
)

data class PmxIk(
    val targetBone: Int,
    val loopCount: Int,
    val limitAngle: Float,
    val links: List<PmxIkLink>,
)

data class PmxBone(
    val name: String,
    val nameEn: String,
    val position: Vec3,
    val parentIndex: Int,
    val layer: Int,
    val flags: Int,
    val tailBone: Int,          // -1 if tail is an offset
    val tailOffset: Vec3?,
    val inheritParent: Int,     // -1 if none
    val inheritRate: Float,
    val fixedAxis: Vec3?,
    val localAxisX: Vec3?,
    val localAxisZ: Vec3?,
    val externalParentKey: Int,
    val ik: PmxIk?,
) {
    val rotatable get() = flags and 0x0002 != 0
    val translatable get() = flags and 0x0004 != 0
    val visible get() = flags and 0x0008 != 0
    val inheritRotation get() = flags and 0x0100 != 0
    val inheritTranslation get() = flags and 0x0200 != 0
    val physicsAfterDeform get() = flags and 0x1000 != 0
}

sealed interface PmxMorphOffset {
    data class Group(val morph: Int, val rate: Float) : PmxMorphOffset
    data class Vertex(val vertex: Int, val offset: Vec3) : PmxMorphOffset
    data class Bone(val bone: Int, val translation: Vec3, val rotation: Vec4) : PmxMorphOffset
    /** For UV morph types 3..7 (UV, UV ext 1..4). */
    data class Uv(val vertex: Int, val offset: Vec4) : PmxMorphOffset
    data class Material(
        val material: Int, val operation: Int,
        val diffuse: Vec4, val specular: Vec3, val specularPower: Float, val ambient: Vec3,
        val edgeColor: Vec4, val edgeSize: Float,
        val textureTint: Vec4, val sphereTint: Vec4, val toonTint: Vec4,
    ) : PmxMorphOffset
    data class Flip(val morph: Int, val rate: Float) : PmxMorphOffset
    data class Impulse(val rigid: Int, val local: Boolean, val velocity: Vec3, val torque: Vec3) : PmxMorphOffset
}

data class PmxMorph(
    val name: String,
    val nameEn: String,
    val panel: Int,             // 0 system, 1 brows, 2 eyes, 3 mouth, 4 other
    val type: Int,              // 0 group, 1 vertex, 2 bone, 3 uv, 4-7 uv ext, 8 material, 9 flip, 10 impulse
    val offsets: List<PmxMorphOffset>,
)

data class PmxDisplayFrame(
    val name: String,
    val nameEn: String,
    val special: Boolean,
    val elements: List<Element>,
) {
    data class Element(val isMorph: Boolean, val index: Int)
}

data class PmxRigidBody(
    val name: String,
    val nameEn: String,
    val boneIndex: Int,
    val group: Int,
    val nonCollisionMask: Int,
    val shape: Int,             // 0 sphere, 1 box, 2 capsule
    val size: Vec3,
    val position: Vec3,
    val rotation: Vec3,         // Euler radians
    val mass: Float,
    val linearDamping: Float,
    val angularDamping: Float,
    val restitution: Float,
    val friction: Float,
    val mode: Int,              // 0 follow bone, 1 physics, 2 physics + bone align
)

data class PmxJoint(
    val name: String,
    val nameEn: String,
    val type: Int,
    val rigidA: Int,
    val rigidB: Int,
    val position: Vec3,
    val rotation: Vec3,
    val posLimitMin: Vec3,
    val posLimitMax: Vec3,
    val rotLimitMin: Vec3,
    val rotLimitMax: Vec3,
    val springPos: Vec3,
    val springRot: Vec3,
)

data class PmxModel(
    val header: PmxHeader,
    val info: PmxInfo,
    val mesh: PmxMesh,
    val texturePaths: List<String>,
    val materials: List<PmxMaterial>,
    val bones: List<PmxBone>,
    val morphs: List<PmxMorph>,
    val displayFrames: List<PmxDisplayFrame>,
    val rigidBodies: List<PmxRigidBody>,
    val joints: List<PmxJoint>,
)
