// Copyright (c) 2021 Advanced Micro Devices, Inc. All rights reserved.
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files(the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and / or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions :
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
// FSR 1 EASU. Adapted to integer-center sampling of a MediaCodec external texture.
void accumulateEdge(inout vec2 direction, inout float strength, float weight,
    float a, float b, float c, float d, float e) {
    vec2 gradient = vec2(d - b, e - a);
    vec2 span = vec2(max(abs(d - c), abs(c - b)), max(abs(e - c), abs(c - a)));
    vec2 edge = clamp(abs(gradient) / max(span, vec2(0.00001)), 0.0, 1.0);
    direction += weight * gradient;
    strength += weight * dot(edge, edge);
}
float easuWeight(vec2 offset, vec2 axis, vec2 anisotropy, float lobe) {
    vec2 rotated = vec2(dot(offset, axis), dot(offset, vec2(-axis.y, axis.x))) * anisotropy;
    float distance = min(dot(rotated, rotated), 1.0 / lobe);
    float baseWeight = 0.4 * distance - 1.0;
    float windowWeight = lobe * distance - 1.0;
    return (1.5625 * baseWeight * baseWeight - 0.5625) * windowWeight * windowWeight;
}
vec3 scalePixel(vec2 uv) {
    vec2 position = uv * sourceSize - 0.5;
    vec2 base = floor(position);
    vec2 frac = fract(position);
    // Sample central 2x2 first and skip 8 outer taps + Lanczos math on flat UI/map areas.
    vec3 pf = loadPixel(base + vec2(0.0, 0.0));
    vec3 pg = loadPixel(base + vec2(1.0, 0.0));
    vec3 pj = loadPixel(base + vec2(0.0, 1.0));
    vec3 pk = loadPixel(base + vec2(1.0, 1.0));
    vec3 low = min(min(pf, pg), min(pj, pk));
    vec3 high = max(max(pf, pg), max(pj, pk));
    vec3 diff = high - low;
    if (max(diff.r, max(diff.g, diff.b)) <= 6.0 / 255.0) return sampleVideo(uv);
    vec3 pb = loadPixel(base + vec2(0.0, -1.0));
    vec3 pc = loadPixel(base + vec2(1.0, -1.0));
    vec3 pe = loadPixel(base + vec2(-1.0, 0.0));
    vec3 ph = loadPixel(base + vec2(2.0, 0.0));
    vec3 pi = loadPixel(base + vec2(-1.0, 1.0));
    vec3 pl = loadPixel(base + vec2(2.0, 1.0));
    vec3 pn = loadPixel(base + vec2(0.0, 2.0));
    vec3 po = loadPixel(base + vec2(1.0, 2.0));
    float yb = dot(pb, vec3(0.5, 1.0, 0.5));
    float yc = dot(pc, vec3(0.5, 1.0, 0.5));
    float ye = dot(pe, vec3(0.5, 1.0, 0.5));
    float yf = dot(pf, vec3(0.5, 1.0, 0.5));
    float yg = dot(pg, vec3(0.5, 1.0, 0.5));
    float yh = dot(ph, vec3(0.5, 1.0, 0.5));
    float yi = dot(pi, vec3(0.5, 1.0, 0.5));
    float yj = dot(pj, vec3(0.5, 1.0, 0.5));
    float yk = dot(pk, vec3(0.5, 1.0, 0.5));
    float yl = dot(pl, vec3(0.5, 1.0, 0.5));
    float yn = dot(pn, vec3(0.5, 1.0, 0.5));
    float yo = dot(po, vec3(0.5, 1.0, 0.5));
    vec2 axis = vec2(0.0);
    float strength = 0.0;
    accumulateEdge(axis, strength, (1.0 - frac.x) * (1.0 - frac.y), yb, ye, yf, yg, yj);
    accumulateEdge(axis, strength, frac.x * (1.0 - frac.y), yc, yf, yg, yh, yk);
    accumulateEdge(axis, strength, (1.0 - frac.x) * frac.y, yf, yi, yj, yk, yn);
    accumulateEdge(axis, strength, frac.x * frac.y, yg, yj, yk, yl, yo);
    float axisLength = dot(axis, axis);
    axis = axisLength < 1.0 / 32768.0 ? vec2(1.0, 0.0) : axis * inversesqrt(axisLength);
    float edge = strength * strength * 0.25;
    float stretch = 1.0 / max(abs(axis.x), abs(axis.y));
    vec2 anisotropy = vec2(mix(1.0, stretch, edge), 1.0 - 0.5 * edge);
    float lobe = 0.5 - 0.29 * edge;
    float wb = easuWeight(vec2(0.0, -1.0) - frac, axis, anisotropy, lobe);
    float wc = easuWeight(vec2(1.0, -1.0) - frac, axis, anisotropy, lobe);
    float we = easuWeight(vec2(-1.0, 0.0) - frac, axis, anisotropy, lobe);
    float wf = easuWeight(vec2(0.0, 0.0) - frac, axis, anisotropy, lobe);
    float wg = easuWeight(vec2(1.0, 0.0) - frac, axis, anisotropy, lobe);
    float wh = easuWeight(vec2(2.0, 0.0) - frac, axis, anisotropy, lobe);
    float wi = easuWeight(vec2(-1.0, 1.0) - frac, axis, anisotropy, lobe);
    float wj = easuWeight(vec2(0.0, 1.0) - frac, axis, anisotropy, lobe);
    float wk = easuWeight(vec2(1.0, 1.0) - frac, axis, anisotropy, lobe);
    float wl = easuWeight(vec2(2.0, 1.0) - frac, axis, anisotropy, lobe);
    float wn = easuWeight(vec2(0.0, 2.0) - frac, axis, anisotropy, lobe);
    float wo = easuWeight(vec2(1.0, 2.0) - frac, axis, anisotropy, lobe);
    vec3 total = pb * wb + pc * wc + pe * we + pf * wf + pg * wg + ph * wh + pi * wi + pj * wj + pk * wk + pl * wl + pn * wn + po * wo;
    float weight = wb + wc + we + wf + wg + wh + wi + wj + wk + wl + wn + wo;
    return clamp(total / max(weight, 0.00001), low, high);
}
