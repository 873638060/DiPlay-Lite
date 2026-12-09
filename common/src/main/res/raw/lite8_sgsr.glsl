// Copyright (c) 2025, Qualcomm Innovation Center, Inc. All rights reserved.
// SPDX-License-Identifier: BSD-3-Clause
// Copyright (c) 2023, Qualcomm Innovation Center, Inc. All rights reserved.
// 
// Redistribution and use in source and binary forms, with or without
// modification, are permitted provided that the following conditions are met:
// 
// 1. Redistributions of source code must retain the above copyright notice,
//    this list of conditions and the following disclaimer.
// 
// 2. Redistributions in binary form must reproduce the above copyright notice,
//    this list of conditions and the following disclaimer in the documentation
//    and/or other materials provided with the distribution.
// 
// 3. Neither the name of the copyright holder nor the names of its contributors
//    may be used to endorse or promote products derived from this software
//    without specific prior written permission.
// 
// THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
// AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
// IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
// ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
// LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
// CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
// SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
// INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
// CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
// ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
// POSSIBILITY OF SUCH DAMAGE.
// 
// SPDX-License-Identifier: BSD-3-Clause
// SGSR 1 RGBA mode adapted from shader_mobile.frag. Explicit taps replace textureGather.
vec2 weightY(vec2 offset, float sampleY, float deviation) {
    float x = dot(offset, offset) * 0.55 + clamp(abs(sampleY) * deviation, 0.0, 1.0);
    float a = x - 4.0;
    float weight = (x * a - a) * a * a;
    return vec2(weight, weight * sampleY);
}
vec3 scalePixel(vec2 uv) {
    vec2 position = uv * sourceSize - 0.5;
    vec2 base = floor(position);
    vec2 frac = fract(position);
    vec3 color = sampleVideo(uv);
    float yf = loadPixel(base).g;
    float yj = loadPixel(base + vec2(0.0, 1.0)).g;
    if (abs(yf-yj) + abs(color.g-yf) + abs(color.g-yj) <= 8.0 / 255.0) return color;
    float yb = loadPixel(base + vec2(0.0, -1.0)).g;
    float yc = loadPixel(base + vec2(1.0, -1.0)).g;
    float ye = loadPixel(base + vec2(-1.0, 0.0)).g;
    float yg = loadPixel(base + vec2(1.0, 0.0)).g;
    float yh = loadPixel(base + vec2(2.0, 0.0)).g;
    float yi = loadPixel(base + vec2(-1.0, 1.0)).g;
    float yk = loadPixel(base + vec2(1.0, 1.0)).g;
    float yl = loadPixel(base + vec2(2.0, 1.0)).g;
    float yn = loadPixel(base + vec2(0.0, 2.0)).g;
    float yo = loadPixel(base + vec2(1.0, 2.0)).g;
    float average = (yf + yg + yj + yk) * 0.25;
    yb -= average;
    yc -= average;
    ye -= average;
    yf -= average;
    yg -= average;
    yh -= average;
    yi -= average;
    yj -= average;
    yk -= average;
    yl -= average;
    yn -= average;
    yo -= average;
    float deviation = 2.181818 / max(abs(yb) + abs(yc) + abs(ye) + abs(yf) + abs(yg) + abs(yh) + abs(yi) + abs(yj) + abs(yk) + abs(yl) + abs(yn) + abs(yo), 0.00001);
    vec2 weighted = weightY(frac - vec2(0.0, -1.0), yb, deviation)
        + weightY(frac - vec2(1.0, -1.0), yc, deviation)
        + weightY(frac - vec2(-1.0, 0.0), ye, deviation)
        + weightY(frac - vec2(0.0, 0.0), yf, deviation)
        + weightY(frac - vec2(1.0, 0.0), yg, deviation)
        + weightY(frac - vec2(2.0, 0.0), yh, deviation)
        + weightY(frac - vec2(-1.0, 1.0), yi, deviation)
        + weightY(frac - vec2(0.0, 1.0), yj, deviation)
        + weightY(frac - vec2(1.0, 1.0), yk, deviation)
        + weightY(frac - vec2(2.0, 1.0), yl, deviation)
        + weightY(frac - vec2(0.0, 2.0), yn, deviation)
        + weightY(frac - vec2(1.0, 2.0), yo, deviation);
    float filtered = abs(weighted.x) > 0.00001 ? 2.0 * weighted.y / weighted.x : color.g - average;
    filtered = clamp(filtered, min(min(yf, yg), min(yj, yk)), max(max(yf, yg), max(yj, yk)));
    float delta = clamp(filtered - (color.g - average), -23.0 / 255.0, 23.0 / 255.0);
    return clamp(color + vec3(delta), 0.0, 1.0);
}
