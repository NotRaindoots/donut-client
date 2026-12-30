#version 330
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;

out vec2 plane;
flat out vec4 tint;
flat out mat3 rotation;

void main() {
    vec3 angle = vec3(0.38, vec2(UV1) / 8192.0);
    vec3 c = cos(angle), s = sin(angle);
    mat3 pitch = mat3(1,0,0, 0,c.x,s.x, 0,-s.x,c.x);
    mat3 yaw = mat3(c.y,0,-s.y, 0,1,0, s.y,0,c.y);
    mat3 roll = mat3(c.z,s.z,0, -s.z,c.z,0, 0,0,1);
    rotation = roll * yaw * pitch;
    plane = (UV0 - vec2(0.5, 0.47)) * vec2(1.0, -1.0) / 0.46;
    tint = Color * ColorModulator;
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
}
