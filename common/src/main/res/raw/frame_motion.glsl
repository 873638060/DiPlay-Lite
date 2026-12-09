#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 position;
uniform sampler2D older;
uniform sampler2D newer;
uniform vec2 pixel;

float difference(vec2 point, vec2 shift) {
    vec3 a = texture2D(older, point - shift).rgb;
    vec3 b = texture2D(newer, point + shift).rgb;
    return dot(abs(a - b), vec3(0.25, 0.5, 0.25));
}

float blockError(vec2 offset) {
    vec2 shift = offset * pixel;
    vec2 corner = 6.0 * pixel;
    return 0.2 * (difference(position, shift)
        + difference(position + corner, shift)
        + difference(position - corner, shift)
        + difference(position + vec2(corner.x, -corner.y), shift)
        + difference(position + vec2(-corner.x, corner.y), shift));
}

void consider(vec2 candidate, inout vec2 best, inout float bestError) {
    float error = blockError(candidate) + 0.005 * length(candidate);
    if (error < bestError) {
        best = candidate;
        bestError = error;
    }
}

void main() {
    float stationary = blockError(vec2(0.0));
    if (stationary <= 0.015) {
        gl_FragColor = vec4(vec2(128.0 / 255.0), 0.0, 1.0);
        return;
    }
    float bestError = stationary;
    vec2 best = vec2(0.0);
    // Lightweight hierarchical diamond search (<= 25 candidates vs 84 in exhaustive grid)
    // to keep Mali-T720 MP2 frame-generation within budget while covering +-12 px motion.
    // Stage 1: coarse 8-direction search at step 4.
    consider(vec2(-4.0, 0.0), best, bestError);
    consider(vec2(4.0, 0.0), best, bestError);
    consider(vec2(0.0, -4.0), best, bestError);
    consider(vec2(0.0, 4.0), best, bestError);
    consider(vec2(-4.0, -4.0), best, bestError);
    consider(vec2(4.0, -4.0), best, bestError);
    consider(vec2(-4.0, 4.0), best, bestError);
    consider(vec2(4.0, 4.0), best, bestError);
    // Extend one more step for fast pans when coarse match is still weak.
    if (bestError > 0.035 && dot(best, best) > 0.5) {
        vec2 farCenter = best;
        consider(farCenter + vec2(-4.0, 0.0), best, bestError);
        consider(farCenter + vec2(4.0, 0.0), best, bestError);
        consider(farCenter + vec2(0.0, -4.0), best, bestError);
        consider(farCenter + vec2(0.0, 4.0), best, bestError);
    }
    // Stage 2: medium 8-direction search at step 2.
    vec2 medCenter = best;
    consider(medCenter + vec2(-2.0, 0.0), best, bestError);
    consider(medCenter + vec2(2.0, 0.0), best, bestError);
    consider(medCenter + vec2(0.0, -2.0), best, bestError);
    consider(medCenter + vec2(0.0, 2.0), best, bestError);
    consider(medCenter + vec2(-2.0, -2.0), best, bestError);
    consider(medCenter + vec2(2.0, -2.0), best, bestError);
    consider(medCenter + vec2(-2.0, 2.0), best, bestError);
    consider(medCenter + vec2(2.0, 2.0), best, bestError);
    // Stage 3: fine 1-pixel cardinal refinement.
    vec2 fineCenter = best;
    consider(fineCenter + vec2(-1.0, 0.0), best, bestError);
    consider(fineCenter + vec2(1.0, 0.0), best, bestError);
    consider(fineCenter + vec2(0.0, -1.0), best, bestError);
    consider(fineCenter + vec2(0.0, 1.0), best, bestError);
    float confidence = smoothstep(0.015, 0.08, stationary - bestError)
        * (1.0 - smoothstep(0.075, 0.21, bestError));
    gl_FragColor = vec4((best * confidence + 128.0) / 255.0, confidence, 1.0);
}
