package com.example.mmd.ui

import android.opengl.GLSurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.mmd.engine.CameraMode

private enum class Panel { NONE, MODELS, SETTINGS, FACE }

@Composable
fun MainScreen(vm: MainViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val glRef = remember { arrayOfNulls<GLSurfaceView>(1) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var showAdd by remember { mutableStateOf(false) }
    fun toggle(p: Panel) { panel = if (panel == p) Panel.NONE else p }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addModelFolder) }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::addModelZip) }
    val pickMotion = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::loadMotion) }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::loadAudio) }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { glRef[0]?.onPause(); vm.setActive(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { glRef[0]?.onResume(); vm.setActive(true) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 24, 8)      // 8 stencil bits for the ground shadow
                    preserveEGLContextOnPause = true
                    setRenderer(vm.renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    glRef[0] = this
                }
            },
        )

        // Touch layer: 1 finger orbit, 2 fingers pan + pinch zoom.
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Main)
                        val down = ev.changes.filter { it.pressed }
                        if (down.size == 1) {
                            val d = down[0].positionChange()
                            vm.orbit(d.x, d.y)
                        } else if (down.size >= 2) {
                            val p = ev.calculatePan()
                            vm.pan(p.x, p.y)
                            vm.zoom(ev.calculateZoom())
                        }
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                }
            }
        )

        // ---- top bar
        Column(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp)) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                val pad = PaddingValues(horizontal = 12.dp)
                FilledTonalButton(onClick = { showAdd = !showAdd }, contentPadding = pad) { Text("+ Model") }
                FilledTonalButton(onClick = { pickMotion.launch(arrayOf("*/*")) }, contentPadding = pad) { Text("Motion") }
                FilledTonalButton(onClick = { pickAudio.launch(arrayOf("audio/*")) }, contentPadding = pad) { Text("Music") }
                FilledTonalButton(onClick = { toggle(Panel.MODELS) }, contentPadding = pad) { Text("Models (${s.models.size})") }
                FilledTonalButton(onClick = { toggle(Panel.FACE) }, contentPadding = pad) { Text("Face") }
                FilledTonalButton(onClick = { toggle(Panel.SETTINGS) }, contentPadding = pad) { Text("Settings") }
                FilledTonalButton(onClick = vm::capture, contentPadding = pad) { Text("Photo") }
                if (s.loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            if (showAdd) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(onClick = { showAdd = false; vm.loadSample() }) { Text("Sample") }
                OutlinedButton(onClick = { showAdd = false; pickFolder.launch(null) }) { Text("Folder") }
                OutlinedButton(onClick = { showAdd = false; pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Text("ZIP") }
            }
            s.message?.let {
                Text(it, Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000)).padding(8.dp),
                    color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }

        // ---- side panels
        val panelMod = Modifier.align(Alignment.CenterEnd).padding(8.dp).widthIn(max = 300.dp).heightIn(max = 360.dp)
        val panelColor = Color(0xE6202228)
        when (panel) {
            Panel.NONE -> {}
            Panel.MODELS -> Surface(panelMod, shape = RoundedCornerShape(12.dp), color = panelColor) {
                if (s.models.isEmpty()) Text("No models loaded", Modifier.padding(16.dp))
                else LazyColumn(Modifier.padding(8.dp)) {
                    items(s.models, key = { it.id }) { m ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = s.selectedModelId == m.id, onClick = { vm.select(m.id) })
                            Column(Modifier.weight(1f)) {
                                Text(m.name, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                                Text("${m.boneCount} bones" + (m.motionName?.let { " · $it" } ?: ""),
                                    maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                            Checkbox(checked = m.visible, onCheckedChange = { vm.setVisible(m.id, it) })
                            TextButton(onClick = { vm.remove(m.id) }, contentPadding = PaddingValues(4.dp)) { Text("✕") }
                        }
                    }
                }
            }
            Panel.FACE -> Surface(panelMod, shape = RoundedCornerShape(12.dp), color = panelColor) {
                val sel = s.selectedModelId
                val list = remember(sel, s.models.size) { vm.morphList(sel) }
                val values = remember(sel) { mutableStateMapOf<Int, Float>() }
                if (sel == null || list.isEmpty()) Text("Select a model that has morphs", Modifier.padding(16.dp))
                else Column(Modifier.padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Expressions (touch a slider to override the motion)", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { values.clear(); vm.clearMorphs(sel) }) { Text("Clear") }
                    }
                    LazyColumn {
                        items(list, key = { it.first }) { (idx, name) ->
                            Text(name, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = values[idx] ?: 0f,
                                onValueChange = { values[idx] = it; vm.setMorph(sel, idx, it) },
                                valueRange = 0f..1f,
                            )
                        }
                    }
                }
            }
            Panel.SETTINGS -> Surface(panelMod, shape = RoundedCornerShape(12.dp), color = panelColor) {
                Column(Modifier.padding(10.dp).verticalScroll(rememberScrollState())) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = s.loop, onClick = vm::toggleLoop, label = { Text("Loop") })
                        FilterChip(selected = s.outline, onClick = vm::toggleOutline, label = { Text("Outline") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = s.physicsEnabled, onClick = vm::togglePhysics, label = { Text("Physics") })
                        FilterChip(selected = s.groundShadow, onClick = vm::toggleShadow, label = { Text("Shadow") })
                    }
                    OutlinedButton(onClick = vm::resetPhysics) { Text("Reset physics") }
                    Text("Speed", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (v in listOf(0.25f, 0.5f, 1f, 2f))
                            FilterChip(selected = s.speed == v, onClick = { vm.setSpeed(v) }, label = { Text("${v}x") })
                    }
                    Text("Light direction", style = MaterialTheme.typography.labelSmall)
                    Slider(value = s.lightYaw, onValueChange = vm::setLightYaw, valueRange = -3.14f..3.14f)
                    Text("Light height", style = MaterialTheme.typography.labelSmall)
                    Slider(value = s.lightPitch, onValueChange = vm::setLightPitch, valueRange = -1.5f..-0.15f)
                    Text("Camera field of view: ${s.camera.fovDeg.toInt()}°", style = MaterialTheme.typography.labelSmall)
                    Slider(value = s.camera.fovDeg.coerceIn(10f, 100f), onValueChange = vm::setFov, valueRange = 10f..100f)
                }
            }
        }

        // ---- timeline
        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), color = Color(0xD9181A20)) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(onClick = vm::togglePlay, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(if (s.playing) "Pause" else "Play") }
                    OutlinedButton(onClick = { vm.stepFrame(-1) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("-1") }
                    OutlinedButton(onClick = { vm.stepFrame(1) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+1") }
                    Text("Frame ${s.frame.toInt()} / ${s.lastFrame}", style = MaterialTheme.typography.bodyMedium)
                    FilterChip(
                        selected = s.cameraMode == CameraMode.MOTION,
                        onClick = vm::toggleCameraMode,
                        enabled = s.hasCameraMotion || s.cameraMode == CameraMode.MOTION,
                        label = { Text(if (s.cameraMode == CameraMode.MOTION) "Cam: motion" else "Cam: free") },
                    )
                    TextButton(onClick = vm::resetCamera, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Reset cam") }
                }
                Slider(
                    value = s.frame.coerceIn(0f, s.lastFrame.coerceAtLeast(1).toFloat()),
                    onValueChange = vm::setFrame,
                    valueRange = 0f..s.lastFrame.coerceAtLeast(1).toFloat(),
                    enabled = s.lastFrame > 0,
                )
            }
        }
    }
}
