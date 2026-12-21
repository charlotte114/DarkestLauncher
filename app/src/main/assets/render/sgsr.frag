// Snapdragon Game Super Resolution 1. Adapted from sgsr1_shader_mobile_edge_direction.frag:
// https://github.com/SnapdragonGameStudios/snapdragon-gsr/tree/d926f074bcb9d714e179f1ce0fcb9ee2eeb5074e/sgsr/v1
// Copyright (c) 2025, Qualcomm Innovation Center, Inc. All rights reserved.
// Copyright (c) 2023, Qualcomm Innovation Center, Inc. All rights reserved.
// SPDX-License-Identifier: BSD-3-Clause
//
// Redistribution and use in source and binary forms, with or without
// modification, are permitted provided that the following conditions are met:
//
// 1. Redistributions of source code must retain the above copyright notice,
//    this list of conditions and the following disclaimer.
// 2. Redistributions in binary form must reproduce the above copyright notice,
//    this list of conditions and the following disclaimer in the documentation
//    and/or other materials provided with the distribution.
// 3. Neither the name of the copyright holder nor the names of its contributors
//    may be used to endorse or promote products derived from this software
//    without specific prior written permission.
//
// THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
// AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
// IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
// ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
// LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
// CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
// SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
// INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
// CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
// ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
// POSSIBILITY OF SUCH DAMAGE.
precision highp float;
uniform vec2 size;
in vec2 uv;
out vec4 color;

// RGBA mode uses green as a luma proxy. OES textures do not support textureGather.
float green(vec2 pixel) {
    return texture(frame, pixel / size).g;
}

vec2 tap(vec2 offset, float c, vec2 direction, float varianceInv) {
    float edge = dot(offset, direction.yx);
    float strength = clamp(c * c * varianceInv, 0.0, 1.0);
    float r2 = dot(offset, offset) + edge * edge * (0.7 * strength - 1.0);
    float a = r2 - 4.0;
    float weight = (r2 - 1.0) * a * a * a;
    return vec2(weight, weight * c);
}

void main() {
    vec3 base = texture(frame, uv).rgb;
    vec2 coord = uv * size - 0.5;
    vec2 q = floor(coord) + 0.5;
    vec2 p = fract(coord);
    float f = green(q);
    float j = green(q + vec2(0, 1));
    if (abs(f - j) + abs(base.g - f) + abs(base.g - j) <= 8.0 / 255.0) {
        color = vec4(base, 1.0);
        return;
    }
    vec4 left = vec4(green(q + vec2(-1, 1)), j, f, green(q + vec2(-1, 0)));
    vec4 right = vec4(green(q + vec2(1, 1)), green(q + vec2(2, 1)),
                      green(q + vec2(2, 0)), green(q + vec2(1, 0)));
    vec4 border = vec4(green(q + vec2(0, -1)), green(q + vec2(1, -1)),
                       green(q + vec2(1, 2)), green(q + vec2(0, 2)));
    float mean = (j + f + right.x + right.w) * 0.25;
    left -= mean;
    right -= mean;
    border -= mean;
    float deviation = dot(abs(left) + abs(right) + abs(border), vec4(1.0));
    float inv = 10.14185 / max(deviation, 1e-5);
    float varianceInv = inv * inv;
    vec2 diff = right.xw - left.zy;
    vec2 dir = vec2(diff.x + diff.y, diff.x - diff.y);
    dir *= inversesqrt(dot(dir, dir) + 3.07574e-5);

    vec2 sum = tap(p - vec2( 0, -1), border.x, dir, varianceInv)
             + tap(p - vec2( 1, -1), border.y, dir, varianceInv)
             + tap(p - vec2( 1,  2), border.z, dir, varianceInv)
             + tap(p - vec2( 0,  2), border.w, dir, varianceInv)
             + tap(p - vec2(-1,  1), left.x,   dir, varianceInv)
             + tap(p - vec2( 0,  1), left.y,   dir, varianceInv)
             + tap(p,                left.z,   dir, varianceInv)
             + tap(p - vec2(-1,  0), left.w,   dir, varianceInv)
             + tap(p - vec2( 1,  1), right.x,  dir, varianceInv)
             + tap(p - vec2( 2,  1), right.y,  dir, varianceInv)
             + tap(p - vec2( 2,  0), right.z,  dir, varianceInv)
             + tap(p - vec2( 1,  0), right.w,  dir, varianceInv);
    float lo = min(min(left.y, left.z), min(right.x, right.w));
    float hi = max(max(left.y, left.z), max(right.x, right.w));
    float detail = clamp(2.0 * sum.y / max(sum.x, 1e-5), lo, hi);
    float delta = clamp(detail - (base.g - mean), -23.0 / 255.0, 23.0 / 255.0);
    color = vec4(clamp(base + delta, 0.0, 1.0), 1.0);
}
