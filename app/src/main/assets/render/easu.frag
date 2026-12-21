// EASU only, adapted to GLSL ES and SurfaceTexture from FidelityFX Super Resolution 1.
// https://github.com/GPUOpen-Effects/FidelityFX-FSR/blob/a21ffb8f6c13233ba336352bdff293894c706575/ffx-fsr/ffx_fsr1.h
// Copyright (c) 2021 Advanced Micro Devices, Inc. All rights reserved.
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
precision highp float;
uniform vec2 size;
in vec2 uv;
out vec4 color;

// External OES textures have no textureGather. Fetch RGB and luma together at texel centers.
vec4 sampleAt(vec2 pixel) {
    vec3 c = texture(frame, pixel / size).rgb;
    return vec4(c, dot(c, vec3(0.5, 1.0, 0.5)));
}

// Estimate edge direction and confidence. Reversing gradients lower confidence.
vec3 edge(float top, float left, float center, float right, float bottom) {
    vec2 a = vec2(left, top);
    vec2 b = vec2(right, bottom);
    vec2 delta = b - a;
    vec2 span = max(abs(a - center), abs(b - center));
    vec2 confidence = min(abs(delta) / max(span, vec2(1e-6)), vec2(1.0));
    return vec3(delta, dot(confidence, confidence));
}

// Directional Lanczos-2 approximation. Accumulate the normalization factor in alpha.
vec4 tap(vec3 rgb, vec2 offset, mat2 kernel, float lobe) {
    vec2 v = kernel * offset;
    float r2 = min(dot(v, v), 1.0 / lobe);
    float base = 0.4 * r2 - 1.0;
    float window = lobe * r2 - 1.0;
    return vec4(rgb, 1.0) * ((1.5625 * base * base - 0.5625) * window * window);
}

void main() {
    vec2 position = uv * size - 0.5;
    vec2 origin = floor(position) + 0.5;
    vec2 p = fract(position);
    //     b c
    //   e f g h
    //   i j k l
    //     n o
    vec4 b = sampleAt(origin + vec2( 0, -1));
    vec4 c = sampleAt(origin + vec2( 1, -1));
    vec4 e = sampleAt(origin + vec2(-1,  0));
    vec4 f = sampleAt(origin);
    vec4 g = sampleAt(origin + vec2( 1,  0));
    vec4 h = sampleAt(origin + vec2( 2,  0));
    vec4 i = sampleAt(origin + vec2(-1,  1));
    vec4 j = sampleAt(origin + vec2( 0,  1));
    vec4 k = sampleAt(origin + vec2( 1,  1));
    vec4 l = sampleAt(origin + vec2( 2,  1));
    vec4 n = sampleAt(origin + vec2( 0,  2));
    vec4 o = sampleAt(origin + vec2( 1,  2));

    vec3 grad = mix(mix(edge(b.a, e.a, f.a, g.a, j.a), edge(c.a, f.a, g.a, h.a, k.a), p.x),
                    mix(edge(f.a, i.a, j.a, k.a, n.a), edge(g.a, j.a, k.a, l.a, o.a), p.x), p.y);
    vec2 dir = dot(grad.xy, grad.xy) < 1.0 / 32768.0 ? vec2(1, 0) : normalize(grad.xy);
    float power = 0.25 * grad.z * grad.z;
    float stretch = mix(1.0, 1.0 / max(abs(dir.x), abs(dir.y)), power);
    float width = 1.0 - 0.5 * power;
    mat2 kernel = mat2(dir.x * stretch, -dir.y * width, dir.y * stretch, dir.x * width);
    float lobe = mix(0.5, 0.21, power);
    vec4 sum = tap(b.rgb, vec2( 0, -1) - p, kernel, lobe)
             + tap(c.rgb, vec2( 1, -1) - p, kernel, lobe)
             + tap(e.rgb, vec2(-1,  0) - p, kernel, lobe)
             + tap(f.rgb,              -p, kernel, lobe)
             + tap(g.rgb, vec2( 1,  0) - p, kernel, lobe)
             + tap(h.rgb, vec2( 2,  0) - p, kernel, lobe)
             + tap(i.rgb, vec2(-1,  1) - p, kernel, lobe)
             + tap(j.rgb, vec2( 0,  1) - p, kernel, lobe)
             + tap(k.rgb, vec2( 1,  1) - p, kernel, lobe)
             + tap(l.rgb, vec2( 2,  1) - p, kernel, lobe)
             + tap(n.rgb, vec2( 0,  2) - p, kernel, lobe)
             + tap(o.rgb, vec2( 1,  2) - p, kernel, lobe);
    vec3 lo = min(min(f.rgb, g.rgb), min(j.rgb, k.rgb));
    vec3 hi = max(max(f.rgb, g.rgb), max(j.rgb, k.rgb));
    color = vec4(clamp(sum.rgb / max(sum.a, 1e-6), lo, hi), 1.0);
}
