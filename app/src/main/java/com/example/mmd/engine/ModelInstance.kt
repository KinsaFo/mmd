package com.example.mmd.engine

import com.example.mmd.anim.MorphEvaluator
import com.example.mmd.anim.Pose
import com.example.mmd.anim.Skeleton
import com.example.mmd.model.PmxModel
import com.example.mmd.model.VmdMotion
import com.example.mmd.physics.VerletPhysics
import java.io.File

/**
 * One loaded model. Written only by the game-loop thread (evaluate); the render thread reads the
 * @Volatile snapshots (skin, morphPositions), which are always replaced, never mutated in place.
 */
class ModelInstance(val id: Int, val name: String, val model: PmxModel, val dir: File) {
    private val skeleton = Skeleton(model.bones)
    private val pose = Pose(skeleton)
    private val physics = VerletPhysics(model.rigidBodies, model.joints, skeleton).takeIf { it.hasDynamic }
    private val morphs = MorphEvaluator(model)
    private var physicsStale = true
    private var ikBindings: List<Pair<Int, com.example.mmd.model.IkTrack>> = emptyList()

    @Volatile var motion: VmdMotion? = null; private set
    @Volatile var motionName: String? = null; private set
    @Volatile var visible = true
    @Volatile var skin: FloatArray = FloatArray(model.bones.size.coerceAtLeast(1) * 16).also { identity(it) }; private set
    @Volatile var morphPositions: FloatArray? = null; private set

    val morphNames: List<String> get() = morphs.names
    fun setMorphWeight(index: Int, w: Float) { if (index in morphs.manual.indices) morphs.manual[index] = w }
    fun clearMorphWeights() { morphs.manual.fill(Float.NaN) }
    fun resetPhysics() { physicsStale = true }

    fun setMotion(m: VmdMotion?, label: String?) {
        motion = m; motionName = label
        pose.bindMotion(m)
        pose.ikEnabled.fill(true)
        ikBindings = m?.ikSwitches?.mapNotNull { (n, t) ->
            val idx = skeleton.names.indexOf(n)
            if (idx >= 0 && skeleton.ikOf[idx] != null) idx to t else null
        } ?: emptyList()
        physicsStale = true
    }

    /** simulate=false snaps physics to the animated pose (scrubbing, first frame, loop wrap). */
    fun evaluate(frame: Float, simulate: Boolean) {
        pose.clearAnim()
        pose.sampleMotion(frame)
        for ((idx, t) in ikBindings) pose.ikEnabled[idx] = com.example.mmd.anim.Interp.ikEnabled(t, frame)
        pose.computeAll()
        pose.solveIk()
        pose.computeAll()
        physics?.let { ph ->
            if (!simulate || physicsStale) {
                ph.reset(pose); physicsStale = false
            } else {
                ph.step(pose, DT)
                ph.writeBack(pose)
                pose.computeAll()
            }
        }
        val out = FloatArray(skeleton.n.coerceAtLeast(1) * 16)
        pose.writeSkin(out)
        skin = out
        morphs.evaluate(motion, frame)?.let { morphPositions = it }
    }

    private fun identity(a: FloatArray) {
        for (i in 0 until a.size / 16) { a[i * 16] = 1f; a[i * 16 + 5] = 1f; a[i * 16 + 10] = 1f; a[i * 16 + 15] = 1f }
    }

    companion object { const val DT = 1f / 60f }
}
