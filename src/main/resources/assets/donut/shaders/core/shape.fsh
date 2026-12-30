#version 330

in vec4 tint;
in vec2 local;
flat in vec2 halfSize;
flat in float radius;
flat in int corners;
flat in int effect;
out vec4 fragColor;

void main() {
    int corner = (local.x >= 0.0 ? 1 : 0) + (local.y >= 0.0 ? 2 : 0);
    float r = (corners & (1 << corner)) != 0 ? radius : 0.0;
    vec2 q = abs(local) - halfSize + r;
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    // Use local-coordinate derivatives even on the centerline of a subpixel stroke.
    float aa = max(0.0001, 0.5 * max(length(dFdx(local)), length(dFdy(local))));
    float alpha = 1.0 - smoothstep(-aa, aa, d);
    if (effect < 0) {
        float t = max(0.0, d / (-float(effect) / 64.0) + 0.33);
        alpha = exp(-3.6 * t * t);
    } else if (effect >= 16384) {
        float progress = float(effect - 16384) / 1024.0;
        float edge = mix(-0.2, 1.2, progress);
        alpha *= 1.0 - smoothstep(edge - 0.2, edge + 0.2, local.x / (2.0 * halfSize.x) + 0.5);
    } else if (effect > 0) {
        alpha -= 1.0 - smoothstep(-aa, aa, d + float(effect) / 64.0);
    }
    if (alpha <= 0.0) discard;
    fragColor = vec4(tint.rgb, tint.a * alpha);
}
