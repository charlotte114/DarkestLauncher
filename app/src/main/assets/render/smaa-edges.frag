// SMAA 1x High / Ultra, pass 1: luma and local contrast (iryoku/smaa, see SMAA-LICENSE.txt).
precision highp float;
uniform vec2 size;
in vec2 uv;
out vec4 color;

float luma(vec2 offset) {
    return dot(texture(frame, uv + offset / size).rgb, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    float center = luma(vec2(0));
    vec2 adjacent = vec2(luma(vec2(-1, 0)), luma(vec2(0, -1)));
    vec2 delta = abs(center - adjacent);
#ifdef SMAA_PRESET_ULTRA
    vec2 edges = step(vec2(0.05), delta);
#else
    vec2 edges = step(vec2(0.1), delta);
#endif
    // Always overwrite the edge map, including flat pixels left over from the last frame.
    if (edges.x + edges.y > 0.0) {
        vec2 opposite = vec2(luma(vec2(1, 0)), luma(vec2(0, 1)));
        vec2 further = vec2(luma(vec2(-2, 0)), luma(vec2(0, -2)));
        vec2 largest = max(delta, max(abs(center - opposite), abs(adjacent - further)));
        edges *= step(max(largest.x, largest.y), 2.0 * delta);
    }
    color = vec4(edges, 0.0, 1.0);
}
