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
// FSR 1 RCAS. Runs on the native-size EASU result with a conservative sharpening strength.
vec3 scalePixel(vec2 uv) {
    vec2 p = floor(uv * sourceSize);
    vec3 e = loadPixel(p);
    vec3 b = loadPixel(p + vec2(0.0, -1.0));
    vec3 d = loadPixel(p + vec2(-1.0, 0.0));
    vec3 f = loadPixel(p + vec2(1.0, 0.0));
    vec3 h = loadPixel(p + vec2(0.0, 1.0));
    vec3 lo = min(min(b, d), min(f, h));
    vec3 hi = max(max(b, d), max(f, h));
    vec3 minAll = min(lo, e);
    vec3 maxAll = max(hi, e);
    vec3 diff = maxAll - minAll;
    if (max(diff.r, max(diff.g, diff.b)) <= 4.0 / 255.0) return e;
    vec3 hitMin = minAll / max(4.0 * hi, vec3(0.00001));
    vec3 hitMax = (1.0 - maxAll) / min(4.0 * lo - 4.0, vec3(-0.00001));
    vec3 lobes = max(-hitMin, hitMax);
    float lobe = clamp(max(lobes.r, max(lobes.g, lobes.b)), -0.1875, 0.0) * 0.5;
    return clamp((e + lobe * (b + d + f + h)) / (1.0 + 4.0 * lobe), 0.0, 1.0);
}
