#version 300 es
uniform mat4 transform;
out vec2 uv;

void main() {
    // One full-screen triangle. The SurfaceTexture matrix accounts for crop and Y orientation.
    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    uv = (transform * vec4(p, 0.0, 1.0)).xy;
}
