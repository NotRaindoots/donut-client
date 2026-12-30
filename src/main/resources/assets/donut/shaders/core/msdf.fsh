#version 330

uniform sampler2D Sampler0;
in vec2 uv;
in vec4 tint;
out vec4 fragColor;

void main() {
    vec3 s = texture(Sampler0, uv).rgb;
    float median = max(min(s.r, s.g), min(max(s.r, s.g), s.b));
    // All packaged atlases have a six-texel distance range. Derivatives include
    // the actual framebuffer scale and any fractional animation transform.
    vec2 unitRange = vec2(6.0) / vec2(textureSize(Sampler0, 0));
    float pxRange = max(0.5 * dot(unitRange, 1.0 / max(fwidth(uv), vec2(1e-7))), 1.0);
    float coverage = clamp((median - 0.5) * pxRange + 0.5, 0.0, 1.0);
    if (coverage <= 0.0) discard;
    fragColor = vec4(tint.rgb, tint.a * coverage);
}
