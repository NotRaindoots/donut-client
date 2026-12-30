#version 330

uniform sampler2D Sampler0;
out vec2 texCoord;
flat out vec2 stepUV;

// One fullscreen triangle. Calculate sampling stride once per vertex.
void main() {
    texCoord = vec2(gl_VertexID == 1 ? 2.0 : 0.0, gl_VertexID == 2 ? 2.0 : 0.0);
    gl_Position = vec4(2.0 * texCoord - 1.0, 0.0, 1.0);
    vec2 texel = 1.0 / vec2(textureSize(Sampler0, 0));
#ifdef HORIZONTAL
    stepUV = vec2(2.0 * texel.x, 0.0);
#else
    stepUV = vec2(0.0, texel.y);
#endif
}
