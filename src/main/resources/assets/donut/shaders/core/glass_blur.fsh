#version 330

uniform sampler2D Sampler0;

in vec2 texCoord;
flat in vec2 stepUV;
out vec4 fragColor;

vec3 pairAt(float offset) {
    vec2 delta = stepUV * offset;
    return texture(Sampler0, texCoord + delta).rgb + texture(Sampler0, texCoord - delta).rgb;
}

void main() {
    // Symmetric 13-tap Gaussian (sigma 3.2), adjacent weights paired for linear sampling.
    vec3 color = texture(Sampler0, texCoord).rgb * 0.13005292;
    color += pairAt(1.463444) * 0.23083384;
    color += pairAt(3.415373) * 0.14334720;
    color += pairAt(5.368860) * 0.06079249;
    fragColor = vec4(color, 1.0);
}
