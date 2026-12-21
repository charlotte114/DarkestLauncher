// SMAA 1x High / Ultra, pass 3: neighborhood blending (iryoku/smaa, see SMAA-LICENSE.txt).
precision highp float;
uniform vec2 size;
uniform highp sampler2D blendTex;
in vec2 uv;
out vec4 color;

void main() {
    vec4 a;
    a.x = texture(blendTex, uv + vec2(1, 0) / size).a;
    a.y = texture(blendTex, uv + vec2(0, 1) / size).g;
    a.wz = texture(blendTex, uv).xz;
    if (dot(a, vec4(1.0)) < 1e-5) {
        color = vec4(texture(frame, uv).rgb, 1.0);
        return;
    }
    bool horizontal = max(a.x, a.z) > max(a.y, a.w);
    vec2 weights = horizontal ? a.xz : a.yw;
    vec2 axis = (horizontal ? vec2(1, 0) : vec2(0, 1)) / size;
    vec3 positive = texture(frame, uv + axis * weights.x).rgb;
    vec3 negative = texture(frame, uv - axis * weights.y).rgb;
    color = vec4(mix(positive, negative, weights.y / (weights.x + weights.y)), 1.0);
}
