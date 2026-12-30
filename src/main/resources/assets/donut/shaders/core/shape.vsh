#version 330
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;

out vec4 tint;
out vec2 local;
flat out vec2 halfSize;
flat out float radius;
flat out int corners;
flat out int effect;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    tint = Color * ColorModulator;
    halfSize = vec2(UV1) / 16.0;
    local = UV0 - halfSize;
    radius = min(float(UV2.x >> 4) / 16.0, min(halfSize.x, halfSize.y));
    corners = UV2.x & 15;
    effect = UV2.y;
}
