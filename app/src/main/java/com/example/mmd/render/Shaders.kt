package com.example.mmd.render

import android.opengl.GLES30

object Shaders {
    const val MODEL_VS = """#version 300 es
precision highp float;
precision highp int;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNrm;
layout(location=2) in vec2 aUv;
layout(location=3) in ivec4 aBone;
layout(location=4) in vec4 aWeight;
uniform mat4 uVP;
uniform mat4 uView;
uniform sampler2D uBones;   // 4 texels (matrix columns) per row, one row per bone
uniform int uEdge;
uniform float uEdgeWidth;
uniform int uShadow;
uniform mat4 uShadowMat;
out vec2 vUv;
out vec3 vN;
out vec3 vVN;
out vec3 vWP;
mat4 boneMat(int i) {
    return mat4(texelFetch(uBones, ivec2(0, i), 0), texelFetch(uBones, ivec2(1, i), 0),
                texelFetch(uBones, ivec2(2, i), 0), texelFetch(uBones, ivec2(3, i), 0));
}
void main() {
    float ws = aWeight.x + aWeight.y + aWeight.z + aWeight.w;
    vec4 p; vec3 n;
    if (ws < 0.0001) { p = vec4(aPos, 1.0); n = aNrm; }
    else {
        mat4 m = (boneMat(aBone.x) * aWeight.x + boneMat(aBone.y) * aWeight.y +
                  boneMat(aBone.z) * aWeight.z + boneMat(aBone.w) * aWeight.w) / ws;
        p = m * vec4(aPos, 1.0);
        n = mat3(m) * aNrm;
    }
    n = normalize(n);
    if (uEdge == 1) p.xyz += n * uEdgeWidth;
    if (uShadow == 1) p = uShadowMat * p;
    vWP = p.xyz; vN = n; vVN = mat3(uView) * n; vUv = aUv;
    gl_Position = uVP * p;
}"""

    const val MODEL_FS = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
in vec3 vN;
in vec3 vVN;
in vec3 vWP;
uniform sampler2D uTex;
uniform sampler2D uSph;
uniform int uHasTex;
uniform int uSphMode;
uniform vec4 uDiffuse;
uniform vec3 uAmbient;
uniform sampler2D uToon;
uniform int uToonOn;
uniform vec3 uSpec;
uniform float uSpecPow;
uniform vec3 uLightDir;
uniform vec3 uEye;
uniform int uEdge;
uniform int uShadow;
uniform vec4 uEdgeColor;
out vec4 oColor;
void main() {
    if (uShadow == 1) { oColor = vec4(0.0, 0.0, 0.0, 0.4); return; }
    if (uEdge == 1) { oColor = uEdgeColor; return; }
    // MMD default light (154/255 = 0.6): colour = saturate(diffuse * 0.6 + ambient), then texture, sphere, toon.
    vec4 base = vec4(min(uDiffuse.rgb * 0.6 + uAmbient, vec3(1.0)), uDiffuse.a);
    if (uHasTex == 1) base *= texture(uTex, vUv);
    if (base.a < 0.02) discard;
    vec3 n = normalize(vN);
    float ndl = clamp(dot(n, -uLightDir), -1.0, 1.0);
    vec3 col = base.rgb;
    if (uSphMode > 0) {
        vec3 s = texture(uSph, vec2(vVN.x * 0.5 + 0.5, 0.5 - vVN.y * 0.5)).rgb;
        col = uSphMode == 2 ? col + s : col * s;
    }
    if (uToonOn == 1) col *= texture(uToon, vec2(0.5, 0.5 - ndl * 0.5)).rgb;   // toon bitmap: top = lit, bottom = shade
    else col *= mix(0.75, 1.0, ndl * 0.5 + 0.5);
    if (uSpecPow > 0.0) {
        vec3 h = normalize(-uLightDir + normalize(uEye - vWP));
        col += uSpec * pow(max(dot(n, h), 0.0), max(uSpecPow, 1.0));
    }
    oColor = vec4(col, base.a);
}"""

    const val LINE_VS = """#version 300 es
layout(location=0) in vec3 aPos;
uniform mat4 uVP;
void main() { gl_Position = uVP * vec4(aPos, 1.0); }"""

    const val LINE_FS = """#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 oColor;
void main() { oColor = uColor; }"""
}

class Program(vs: String, fs: String) {
    val id: Int
    private val locs = HashMap<String, Int>()

    init {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, v); GLES30.glAttachShader(id, f)
        GLES30.glLinkProgram(id)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Link failed: " + GLES30.glGetProgramInfoLog(id))
        GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
    }

    fun u(name: String): Int = locs.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Shader compile failed: " + GLES30.glGetShaderInfoLog(s))
        return s
    }
}
