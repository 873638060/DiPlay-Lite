// Copyright (c) 2017-2019 Advanced Micro Devices, Inc. All rights reserved.
// -------
// Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation
// files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy,
// modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the
// Software is furnished to do so, subject to the following conditions:
// -------
// The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
// Software.
// -------
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
// WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.  IN NO EVENT SHALL THE AUTHORS OR
// COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE,
// ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
//------------------------------------------------------------------------------------------------------------------------------
// ABOUT
// =====
// CAS is a spatial only filter.
// FidelityFX CAS, scaling branch with one shared coefficient from the green channel.
vec2 casSupport(float a, float b, float c, float d, float e) {
    float lo = min(min(a, b), min(c, min(d, e)));
    float hi = max(max(a, b), max(c, max(d, e)));
    return vec2(-sqrt(clamp(min(lo, 1.0 - hi) / max(hi, 0.00001), 0.0, 1.0)) / 7.25,
        1.0 / (1.0 / 32.0 + hi - lo));
}
vec3 scalePixel(vec2 uv) {
    vec2 position = uv * sourceSize - 0.5;
    vec2 base = floor(position);
    vec2 frac = fract(position);
    vec3 pb = loadPixel(base + vec2(0.0, -1.0));
    vec3 pc = loadPixel(base + vec2(1.0, -1.0));
    vec3 pe = loadPixel(base + vec2(-1.0, 0.0));
    vec3 pf = loadPixel(base + vec2(0.0, 0.0));
    vec3 pg = loadPixel(base + vec2(1.0, 0.0));
    vec3 ph = loadPixel(base + vec2(2.0, 0.0));
    vec3 pi = loadPixel(base + vec2(-1.0, 1.0));
    vec3 pj = loadPixel(base + vec2(0.0, 1.0));
    vec3 pk = loadPixel(base + vec2(1.0, 1.0));
    vec3 pl = loadPixel(base + vec2(2.0, 1.0));
    vec3 pn = loadPixel(base + vec2(0.0, 2.0));
    vec3 po = loadPixel(base + vec2(1.0, 2.0));
    vec2 f = casSupport(pb.g, pe.g, pf.g, pg.g, pj.g);
    vec2 g = casSupport(pc.g, pf.g, pg.g, ph.g, pk.g);
    vec2 j = casSupport(pf.g, pi.g, pj.g, pk.g, pn.g);
    vec2 k = casSupport(pg.g, pj.g, pk.g, pl.g, po.g);
    vec4 w = vec4((1.0-frac.x)*(1.0-frac.y), frac.x*(1.0-frac.y),
        (1.0-frac.x)*frac.y, frac.x*frac.y) * vec4(f.y, g.y, j.y, k.y);
    vec4 q = w * vec4(f.x, g.x, j.x, k.x);
    vec4 center = w + vec4(q.y + q.z, q.x + q.w, q.x + q.w, q.y + q.z);
    vec3 color = (pb + pe)*q.x + (pc + ph)*q.y + (pi + pn)*q.z + (pl + po)*q.w
        + pf*center.x + pg*center.y + pj*center.z + pk*center.w;
    return clamp(color / max(2.0 * dot(q, vec4(1.0)) + dot(center, vec4(1.0)), 0.00001), 0.0, 1.0);
}
