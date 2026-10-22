package com.notebook.parchmentai.shader

import org.intellij.lang.annotations.Language

/**
 * Android 13+ (API 33) AGSL 墨水消散着色器
 * 通过分形噪声模拟墨水渗透纸张纤维并挥发消失的过程
 */
@Language("AGSL")
const val INK_DISSOLVE_SHADER = """
    uniform shader compositedContent;
    uniform float progress; // 0.0 (清晰墨水) -> 1.0 (完全消失)
    uniform float2 resolution;

    float hash(float2 p) {
        p = fract(p * float2(123.34, 456.21));
        p += dot(p, p + 45.32);
        return fract(p.x * p.y);
    }

    float valueNoise(float2 st) {
        float2 i = floor(st);
        float2 f = fract(st);
        float a = hash(i);
        float b = hash(i + float2(1.0, 0.0));
        float c = hash(i + float2(0.0, 1.0));
        float d = hash(i + float2(1.0, 1.0));
        float2 u = f * f * (3.0 - 2.0 * f);
        return mix(a, b, u.x) + (c - a) * u.y * (1.0 - u.x) + (d - b) * u.x * u.y;
    }

    float fbm(float2 st) {
        return 0.65 * valueNoise(st * 0.045) + 0.35 * valueNoise(st * 0.13);
    }

    half4 main(float2 fragCoord) {
        half4 color = compositedContent.eval(fragCoord);
        if (color.a <= 0.001) {
            return color;
        }

        float n = fbm(fragCoord);
        float threshold = progress * 1.22;
        float edge = smoothstep(threshold - 0.14, threshold + 0.14, n);
        
        // 墨水消散时边缘呈现铁胆墨水氧化深褐色泽，随后随 alpha 归零
        color.rgb = mix(color.rgb, half3(0.28, 0.18, 0.10), progress * 0.65);
        color.a *= (1.0 - edge);
        
        return color;
    }
"""
