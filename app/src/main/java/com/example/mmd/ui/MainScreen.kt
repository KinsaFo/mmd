package com.example.mmd.ui

import android.opengl.GLSurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.mmd.engine.CameraMode

@Composable
fun MainScreen(vm: MainViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val glRef = remember { arrayOfNulls<GLSurfaceView>(1) }
    var showModels by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addModelFolder) }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::addModelZip) }
    val pickMotion = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::loadMotion) }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { glRef[0]?.onPause(); vm.setActive(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { glRef[0]?.onResume(); vm.setActive(true) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 24, 0)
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

        // Top bar
        Column(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = { showAdd = !showAdd }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("+ Model") }
                FilledTonalButton(onClick = { pickMotion.launch(arrayOf("*/*")) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Motion") }
                FilledTonalButton(onClick = { showModels = !showModels }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Models (${s.models.size})") }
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

        // Model list
        if (showModels) {
            Surface(
                Modifier.align(Alignment.CenterEnd).padding(8.dp).widthIn(max = 300.dp).heightIn(max = 320.dp),
                shape = RoundedCornerShape(12.dp), color = Color(0xE6202228),
            ) {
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
        }

        // Timeline
        Surface(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            color = Color(0xD9181A20),
        ) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::togglePlay, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(if (s.playing) "⏸ Pause" else "▶ Play") }
                    FilterChip(selected = s.loop, onClick = vm::toggleLoop, label = { Text("Loop") })
                    Text("Frame ${s.frame.toInt()} / ${s.lastFrame}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    FilterChip(
                        selected = s.cameraMode == CameraMode.MOTION,
                        onClick = vm::toggleCameraMode,
                        enabled = s.hasCameraMotion || s.cameraMode == CameraMode.MOTION,
                        label = { Text(if (s.cameraMode == CameraMode.MOTION) "Cam: motion" else "Cam: free") },
                    )
                    FilterChip(selected = s.outline, onClick = vm::toggleOutline, label = { Text("Outline") })
                    FilterChip(selected = s.physicsEnabled, onClick = vm::togglePhysics, label = { Text("Physics") })
                    TextButton(onClick = vm::resetCamera, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Reset") }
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
