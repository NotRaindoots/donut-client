#version 330

in vec2 plane;
flat in vec4 tint;
flat in mat3 rotation;
out vec4 fragColor;

const float PI = 3.14159265;
const vec3 candy[6] = vec3[6](
    vec3(1.0,0.94,0.69), vec3(0.48,0.90,0.81), vec3(0.71,0.63,0.96),
    vec3(1.0,0.96,0.94), vec3(0.47,0.75,1.0), vec3(0.97,0.83,0.35));

vec3 icing(float u, float v, float height, float aa) {
    vec3 pink = mix(vec3(0.81,0.40,0.56), vec3(0.96,0.65,0.74), 0.45 + 0.35 * height);
    // Short candy capsules distributed in the pastry's own surface coordinates.
    vec2 grid = vec2((u / (2.0 * PI) + 0.5) * 24.0, v / PI * 5.0);
    if (grid.y < 1.0 || grid.y >= 4.0) return pink;
    vec2 cell = floor(grid);
    float seed = dot(cell, vec2(37.0, 131.0));
    vec3 noise = fract(sin(seed + vec3(0.0, 4.0, 8.0)) * 1427.0);
    vec2 p = (fract(grid) - 0.5 + (noise.xy - 0.5) * 0.33) * vec2(0.152, 0.172);
    float theta = noise.z * PI;
    vec2 axis = vec2(cos(theta), sin(theta));
    float d = length(p - axis * clamp(dot(p, axis), -0.031, 0.031));
    return mix(pink, candy[int(mod(seed, 6.0))], 1.0 - smoothstep(0.014 - aa, 0.014 + aa, d));
}

vec4 pastry(vec2 xy, float pixel) {
    vec3 origin = vec3(0.0, 0.0, 4.0) * rotation;
    vec3 ray = normalize(vec3(xy, -4.0)) * rotation;
    float t = 3.12;
    vec3 p;
    float d = 1.0;
    for (int i = 0; i < 28; i++) {
        p = origin + t * ray;
        d = length(vec2(length(p.xy) - 0.58, p.z)) - 0.273;
        if (d < 0.0006) break;
        t += d;
        if (t > 4.9) return vec4(0.0);
    }
    float coverage = 1.0 - smoothstep(0.0006, 0.0006 + pixel * 0.2, d);
    vec3 normal = normalize(p - vec3(normalize(p.xy) * 0.58, 0.0));
    vec3 n = rotation * normal;
    float u = atan(p.y, p.x);
    float v = atan(p.z, length(p.xy) - 0.58);
    float edge = 0.10 + 0.14 * sin(9.0 * u) + 0.08 * sin(13.0 * u + 0.7);
    float glaze = smoothstep(edge - pixel, edge + pixel, normal.z);
    float baked = 0.5 + 0.30 * sin(3.0 * v) + 0.06 * sin(31.0 * u + 7.0 * v);
    vec3 color = mix(vec3(0.66,0.36,0.15), vec3(0.95,0.75,0.45), baked);
    if (glaze > 0.0) color = mix(color, icing(u, v, normal.z, pixel * 0.38), glaze);
    float diffuse = max(0.0, dot(n, vec3(-0.36, 0.48, 0.8)));
    float gloss = pow(max(0.0, dot(n, normalize(vec3(-0.2,0.3,0.933)))), 32.0);
    color *= 0.38 + 0.64 * diffuse;
    color += vec3(1.0,0.94,0.9) * gloss * mix(0.12, 0.7, glaze);
    return vec4(min(color, vec3(1.0)) * coverage, coverage);
}

void main() {
    vec2 dx = dFdx(plane), dy = dFdy(plane);
    float pixel = max(length(dx), length(dy));
    if (length(plane) > 0.91 + pixel) discard;
    vec2 a = 0.375 * dx + 0.125 * dy;
    vec2 b = 0.375 * dy - 0.125 * dx;
    vec4 sum = pastry(plane + a, pixel) + pastry(plane - a, pixel)
             + pastry(plane + b, pixel) + pastry(plane - b, pixel);
    if (sum.a <= 0.0) discard;
    fragColor = vec4(sum.rgb / sum.a, sum.a * 0.25) * tint;
}
