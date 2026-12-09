#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 position;
uniform sampler2D older;
uniform sampler2D newer;
uniform sampler2D motion;
uniform vec2 pixel;

void main() {
    vec3 estimate = texture2D(motion, position).rgb;
    vec2 shift = (estimate.rg * 255.0 - 128.0) * pixel;
    vec3 a = texture2D(older, position - shift).rgb;
    vec3 b = texture2D(newer, position + shift).rgb;
    vec3 latest = texture2D(newer, position).rgb;
    float mismatch = dot(abs(b - a), vec3(0.25, 0.5, 0.25));
    float weight = smoothstep(0.15, 0.65, estimate.b) * (1.0 - smoothstep(0.12, 0.35, mismatch));
    gl_FragColor = vec4(mix(latest, (a + b) * 0.5, weight), 1.0);
}
