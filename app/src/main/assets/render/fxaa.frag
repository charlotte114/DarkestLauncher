// Mobile FXAA: sample along the local edge, rejecting blends outside its luminance range.
precision highp float;
uniform vec2 size;
in vec2 uv;
out vec4 color;

float luma(vec3 rgb) {
    return dot(rgb, vec3(0.299, 0.587, 0.114));
}

// Symmetric filter taps along an already rasterized edge, not MSAA coverage samples.
vec3 pairAt(vec2 offset) {
    return 0.5 * (texture(frame, uv - offset).rgb + texture(frame, uv + offset).rgb);
}

void main() {
    vec2 px = 1.0 / size;
    vec3 center = texture(frame, uv).rgb;
    float nw = luma(texture(frame, uv - px).rgb);
    float ne = luma(texture(frame, uv + vec2(px.x, -px.y)).rgb);
    float sw = luma(texture(frame, uv + vec2(-px.x, px.y)).rgb);
    float se = luma(texture(frame, uv + px).rgb);
    float low = min(luma(center), min(min(nw, ne), min(sw, se)));
    float high = max(luma(center), max(max(nw, ne), max(sw, se)));
    if (high - low < max(0.04, high * 0.125)) {
        color = vec4(center, 1.0);
        return;
    }

    vec2 along = vec2(sw + se - nw - ne, nw + sw - ne - se);
    float bias = max((nw + ne + sw + se) / 32.0, 1.0 / 128.0);
    along /= min(abs(along.x), abs(along.y)) + bias;
    along = clamp(along, -6.0, 6.0) * px;
#if FXAA_EDGE_TAPS == 2
    vec3 filtered = pairAt(along / 6.0);
#else
#if FXAA_EDGE_TAPS == 8
    vec3 inner = 0.5 * (pairAt(along / 14.0) + pairAt(along * (3.0 / 14.0)));
    vec3 outer = 0.5 * (pairAt(along * (5.0 / 14.0)) + pairAt(along * 0.5));
#else
    vec3 inner = pairAt(along / 6.0);
    vec3 outer = pairAt(along * 0.5);
#endif
    vec3 filtered = mix(inner, outer, 0.5);
    float y = luma(filtered);
    if (y < low || y > high) filtered = inner;
#endif
    // Keep some center weight to preserve the game's thin text and ink strokes.
    color = vec4(mix(center, filtered, 0.75), 1.0);
}
