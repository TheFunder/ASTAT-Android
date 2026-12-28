package com.remontyash.relay.ui.components

/**
 * AGSL shaders ported from astat-liquid-poc (SkSL -> Android API 33+ RuntimeShader).
 *
 * Key Android adaptation:
 * - RenderEffect.createRuntimeShaderEffect(shader, "uInput") exposes ONE input shader directly
 *   (no multi-input ImageFilter DAG like Skiko).
 * - Fluted glass cards sample `sourceLayer` directly with an inline lightweight 3-tap blur strictly
 *   inside the chamfer band (zero CPU readbacks!).
 * - Crystal switches, node pill, and ConnectOrb sample the shared cascaded `blurredDeepLayer`.
 * - All pow() bases are clamped >= 1e-4 to prevent Adreno/Mali NaN artifacts.
 * - All outputs strictly obey premultiplied alpha (rgb <= a).
 */
object OpticalShaders {
    const val BACKDROP_SCULPTURE_V2_AGSL = """
uniform float2 uRes;
uniform float uTime;
uniform float uConnected;
uniform float uConnecting;
uniform float uDark;
uniform float uIntensity;
uniform float uShapeSeed;
uniform float uShapeId;
uniform float uRgbRibbon;
uniform float2 uRippleOrigin;
uniform float uRippleProg;
uniform float3 uBase;
uniform float3 uCore;
uniform float3 uMid;
uniform float3 uCrown;
uniform float3 uBloom;

float hash12(float2 p) {
    float3 p3 = fract(float3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float2 rot2(float2 p, float a) {
    float c = cos(a);
    float s = sin(a);
    return float2(c * p.x - s * p.y, s * p.x + c * p.y);
}

// Gentle, pearlescent internal RGB light ribbon mixed subtly with the chosen preset colors
float3 rgbRibbonColor(float phase, float3 cPrim, float3 cSec, float strength, float isDark) {
    float3 spectrum = 0.5 + 0.5 * cos(6.28318 * (phase + float3(0.0, 0.333, 0.667)));
    spectrum = mix(spectrum, float3(0.94, 0.96, 1.0), isDark > 0.5 ? 0.18 : 0.24);
    float3 baseTint = mix(cPrim, cSec, 0.5 + 0.5 * sin(phase * 6.28318));
    return mix(baseTint, spectrum, clamp(strength, 0.0, 1.0) * (isDark > 0.5 ? 0.64 : 0.54));
}

float3 evalArc(float2 p, float2 center, float2 axisScale, float rot, float majorR, float tubeW) {
    float2 r = rot2(p - center, rot) * axisScale;
    float distCenter = length(r);
    float dRing = abs(distCenter - majorR) - tubeW;
    float crossTube = (distCenter - majorR) / max(tubeW, 0.0001);
    float ang = atan(r.y, r.x);
    return float3(dRing, crossTube, ang);
}

float sdRoundBox2(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float sdCapsule2(float2 p, float2 a, float2 b, float r) {
    float2 pa = p - a;
    float2 ba = b - a;
    float h = clamp(dot(pa, ba) / max(dot(ba, ba), 0.0001), 0.0, 1.0);
    return length(pa - ba * h) - r;
}

float sdDiamond2(float2 p, float size, float bevel) {
    float2 q = abs(p);
    float d = (q.x + q.y * 0.86) * 0.7071 - size;
    return d + bevel * 0.35;
}

float3 shadeTube(
    float3 arc,
    float3 cPrim,
    float3 cSec,
    float3 cHi,
    float3 Lkey,
    float3 Lrim,
    float phase,
    float sharpness,
    float rgbStr,
    float isDark
) {
    float d = arc.x;
    if (d > 0.22) return float3(0.0);
    float ct = clamp(arc.y, -1.0, 1.0);
    float ang = arc.z;

    float z = sqrt(max(1.0 - ct * ct, 0.01));
    float twist = sin(ang * 2.0 + phase) * 0.42;
    float2 tanDir = float2(cos(ang), sin(ang));
    float3 N = normalize(float3(tanDir * ct + float2(-tanDir.y, tanDir.x) * twist * 0.24, z));
    float3 V = float3(0.0, 0.0, 1.0);

    float coreBand = 1.0 - smoothstep(-0.009, 0.009, d);
    float softHalo = exp(-max(d, 0.0) * 14.5) * (isDark > 0.5 ? 0.28 : 0.18);
    float diffKey = pow(max(clamp(dot(N, Lkey) * 0.55 + 0.45, 0.0, 1.0), 0.0001), 1.35);
    float rim = pow(max(clamp(1.0 - abs(dot(N, V)), 0.0, 1.0), 0.0001), 2.2);
    float specKey = pow(max(clamp(dot(reflect(-Lkey, N), V), 0.0, 1.0), 0.0001), sharpness);
    float specRim = pow(max(clamp(dot(reflect(-Lrim, N), V), 0.0, 1.0), 0.0001), sharpness * 0.65);

    float ribPhase = ang * 0.15915 + phase * 0.18;
    float3 ribbonCol = rgbRibbonColor(ribPhase, cPrim, cSec, rgbStr, isDark);
    float colorFlow = 0.5 + 0.5 * sin(ang * 1.6 + phase * 1.1);
    float3 albedo = mix(cPrim, cSec, smoothstep(0.15, 0.85, colorFlow));
    float ribMod = 0.74 + 0.26 * smoothstep(-0.2, 0.9, sin(ct * 6.0 + ang * 2.0 - phase * 0.8));

    // Delicate glowing internal RGB filament gliding down the core of the frosted tube
    float threadT = (ct + 0.16 * sin(ang * 2.0 - phase * 0.9)) / 0.22;
    float innerRibbon = exp(-(threadT * threadT));

    float3 body = albedo * ((isDark > 0.5 ? 0.18 : 0.34) + (isDark > 0.5 ? 0.76 : 0.62) * diffKey) * ribMod;
    body += ribbonCol * innerRibbon * (isDark > 0.5 ? (0.30 + 0.34 * rgbStr) : (0.20 + 0.26 * rgbStr));
    body += mix(ribbonCol, cHi, 0.45) * rim * (isDark > 0.5 ? 0.54 : 0.38);
    body += cHi * (specKey * (isDark > 0.5 ? 0.56 : 0.50) + specRim * 0.22);

    return body * coreBand + mix(albedo, ribbonCol, 0.35 * rgbStr) * softHalo * (0.45 + 0.35 * colorFlow);
}

float3 shadeGlassVolume(
    float d,
    float2 gradDir,
    float depthFrac,
    float ribbonPos,
    float ribbonPhase,
    float3 cPrim,
    float3 cSec,
    float3 cHi,
    float3 Lkey,
    float3 Lrim,
    float rgbStr,
    float isDark
) {
    if (d > 0.20) return float3(0.0);
    float mask = 1.0 - smoothstep(-0.006, 0.008, d);
    float nz = sqrt(max(1.0 - depthFrac * depthFrac, 0.02));
    float3 N = normalize(float3(gradDir * (0.86 * depthFrac), nz));
    float3 V = float3(0.0, 0.0, 1.0);
    float diff = clamp(dot(N, Lkey) * 0.58 + 0.42, 0.0, 1.0);
    float fres = pow(max(1.0 - nz, 0.0001), 2.5);
    float spec = pow(max(clamp(dot(reflect(-Lkey, N), V), 0.0, 1.0), 0.0001), 30.0);
    float spec2 = pow(max(clamp(dot(reflect(-Lrim, N), V), 0.0, 1.0), 0.0001), 18.0);

    float3 ribCol = rgbRibbonColor(ribbonPhase, cPrim, cSec, rgbStr, isDark);
    float ribGlow = exp(-(ribbonPos * ribbonPos));
    float3 body = mix(cPrim * (isDark > 0.5 ? 0.46 : 0.62), cSec * (isDark > 0.5 ? 0.72 : 0.80), diff * 0.72);
    body += ribCol * ribGlow * (isDark > 0.5 ? (0.48 + 0.44 * rgbStr) : (0.34 + 0.34 * rgbStr));
    body += mix(ribCol, cHi, 0.48) * fres * (isDark > 0.5 ? 0.56 : 0.34);
    body += cHi * (spec * (isDark > 0.5 ? 0.60 : 0.38) + spec2 * 0.22);

    float halo = exp(-max(d, 0.0) * 14.0) * (isDark > 0.5 ? 0.20 : 0.11);
    return body * mask + mix(cPrim, ribCol, 0.4 * rgbStr) * halo;
}

float3 toVividPigment(float3 c, float satBoost, float valScale) {
    float luma = dot(c, float3(0.299, 0.587, 0.114));
    float3 chroma = c - float3(luma);
    float3 sat = clamp(float3(luma) + chroma * satBoost, 0.0, 1.0);
    return clamp(sat * valScale, 0.04, 0.96);
}

half4 main(float2 fragCoord) {
    float2 res = max(uRes, float2(1.0));
    float minDim = max(min(res.x, res.y), 1.0);
    float2 p = (fragCoord - res * 0.5) / minDim;
    float t = uTime;
    float connP = clamp(uConnecting, 0.0, 1.0);
    float connM = clamp(uConnected, 0.0, 1.0);
    float isDark = uDark;
    float rgbStr = clamp(uRgbRibbon, 0.0, 1.0);
    float speed = 0.16 + 0.08 * connP + 0.02 * connM;

    float3 cPrim = mix(uCore, uMid, isDark > 0.5 ? 0.55 : 0.30);
    float3 cSec = mix(uMid, uCrown, 0.45);
    float3 cHi = mix(uCrown, uBloom, 0.65);

    if (isDark > 0.5) {
        cPrim = mix(cPrim, float3(0.06, 0.26, 0.68), connP * 0.42);
        cSec  = mix(cSec,  float3(0.18, 0.48, 0.92), connP * 0.42);
        cHi   = mix(cHi,   float3(0.76, 0.87, 0.99), connP * 0.30);
        cPrim = mix(cPrim, float3(0.06, 0.40, 0.33), connM * 0.35);
        cSec  = mix(cSec,  float3(0.14, 0.64, 0.50), connM * 0.35);
        cHi   = mix(cHi,   float3(0.74, 0.94, 0.87), connM * 0.25);
    } else {
        cPrim = toVividPigment(uMid, 2.75, 0.62);
        cSec  = toVividPigment(uCore, 2.35, 0.72);
        cHi   = mix(toVividPigment(uCrown, 1.45, 0.94), float3(1.0), 0.38);
        cPrim = mix(cPrim, float3(0.10, 0.38, 0.86), connP * 0.42);
        cSec  = mix(cSec,  float3(0.24, 0.58, 0.96), connP * 0.38);
        cPrim = mix(cPrim, float3(0.06, 0.54, 0.42), connM * 0.35);
        cSec  = mix(cSec,  float3(0.16, 0.70, 0.56), connM * 0.35);
    }

    float amp = clamp(uIntensity, 0.35, 1.35) * (0.76 + 0.05 * connM + 0.05 * connP);
    float radial = length(p * float2(0.78, 0.92));
    float3 col = isDark > 0.5
        ? mix(uBase * 1.28, uBase * 0.76, smoothstep(0.0, 1.05, radial))
        : mix(uBase * float3(0.95, 0.96, 0.985), uBase * float3(0.84, 0.87, 0.915), smoothstep(0.0, 1.15, radial));

    float3 Lkey = normalize(float3(0.58 + sin(t * 0.16) * 0.15, -0.54, 0.62));
    float3 Lrim = normalize(float3(-0.72, 0.52, 0.46));

    float3 figure = float3(0.0);
    float solidMask = 0.0;
    float ao = 0.0;
    float sid = uShapeId;

    if (sid < 0.5) {
        // 0: Rings combo — hero torus + cross arc + outer hairline + echoing mini rings & spheres
        float3 arcMain = evalArc(
            p,
            float2(-0.14 + sin(t * 0.14 + uShapeSeed) * 0.05 + 0.03 * connM - 0.02 * connP, 0.04 + cos(t * 0.12) * 0.04 - 0.02 * connM),
            float2(0.84 + 0.04 * connM, 1.24 - 0.05 * connM),
            -0.46 + sin(t * 0.10 + uShapeSeed * 0.4) * 0.06 + 0.12 * connM - 0.08 * connP,
            0.52 + 0.02 * connM,
            0.092
        );
        float3 arcCross = evalArc(
            p,
            float2(0.28 + cos(t * 0.16 - uShapeSeed * 0.6) * 0.05 - 0.03 * connM, -0.10 + sin(t * 0.13 + uShapeSeed) * 0.04 + 0.03 * connP),
            float2(1.06, 0.78 + 0.04 * connP),
            0.58 + cos(t * 0.09) * 0.05 - 0.10 * connM + 0.08 * connP,
            0.44,
            0.066
        );
        float3 arcTop = evalArc(p, float2(-0.34, -0.54 + sin(t * 0.12) * 0.03), float2(1.0, 0.94), 0.36, 0.28, 0.048);
        float3 arcBot = evalArc(p, float2(0.36, 0.56 + cos(t * 0.11) * 0.03), float2(0.92, 1.06), -0.34, 0.26, 0.044);
        float3 arcThin = evalArc(p, float2(-0.02 + sin(t * 0.12) * 0.04, 0.02 + cos(t * 0.13) * 0.03), float2(0.95, 1.05), 0.18, 0.68, 0.012);
        float thinT = max(arcThin.x, 0.0) / 0.016;
        float thinLine = exp(-(thinT * thinT));
        float3 thinCol = rgbRibbonColor(arcThin.z * 0.15915 + t * speed * 0.6, cSec, cHi, rgbStr * 0.9, isDark) * thinLine * (0.30 + 0.16 * sin(arcThin.z * 2.0 + t * 0.35));

        float2 sphC = float2(-0.34 + sin(t * 0.15 + uShapeSeed) * 0.06, -0.24 + cos(t * 0.12) * 0.04);
        float3 colSph = shadeGlassVolume(length(p - sphC) - 0.19, normalize(p - sphC + float2(0.0001)), clamp(length(p - sphC) / 0.19, 0.0, 1.0), rot2(p - sphC, t * 0.2).y / 0.065, t * speed + uShapeSeed, cPrim, cSec, cHi, Lkey, Lrim, rgbStr, isDark);
        float3 colMain = shadeTube(arcMain, cPrim, cSec, cHi, Lkey, Lrim, t * speed + uShapeSeed, 24.0, rgbStr, isDark);
        float3 colCross = shadeTube(arcCross, mix(cPrim, cSec, 0.45), cHi * 0.92, cHi, Lrim, Lkey, -t * speed * 1.15 + uShapeSeed * 1.3, 28.0, rgbStr, isDark);
        float3 colTop = shadeTube(arcTop, cSec, cPrim, cHi, Lkey, Lrim, t * speed * 0.9 + 1.4, 24.0, rgbStr, isDark) * 0.82;
        float3 colBot = shadeTube(arcBot, cPrim, cSec, cHi, Lrim, Lkey, -t * speed * 0.85 + 2.5, 24.0, rgbStr, isDark) * 0.80;
        figure = colTop + colBot + colSph + colCross * 0.90 + colMain + thinCol;
        if (connP > 0.01) {
            float pBandT = abs(arcMain.x) / 0.036;
            float pBand = exp(-(pBandT * pBandT)) * (0.5 + 0.5 * sin(arcMain.z * 3.0 - t * 1.5));
            figure += mix(cSec, float3(0.45, 0.80, 1.0), 0.45) * pBand * connP * 0.28;
        }
        float dMin = min(min(arcMain.x, arcCross.x), min(arcTop.x, arcBot.x));
        solidMask = clamp(max(1.0 - smoothstep(-0.008, 0.012, dMin), 1.0 - smoothstep(-0.006, 0.008, length(p - sphC) - 0.19)) + thinLine * 0.65, 0.0, 1.0);
        ao = clamp((exp(-max(dMin + 0.02, 0.0) * 14.0) * 0.11 + exp(-max(length(p - sphC) - 0.19, 0.0) * 11.0) * 0.12) * amp, 0.0, 0.24);
    } else if (sid < 1.5) {
        // 1: Torus combo — hero torus + top/bottom companion tori + floating accent sphere
        float3 arc = evalArc(p, float2(-0.04 + sin(t * 0.12) * 0.04, 0.0 + cos(t * 0.10) * 0.03), float2(0.92, 1.18 + 0.05 * sin(t * 0.14)), -0.35 + sin(t * 0.08) * 0.18 + 0.12 * connM, 0.42, 0.135);
        float3 arcInner = evalArc(p, float2(-0.04 + sin(t * 0.12) * 0.04, 0.0 + cos(t * 0.10) * 0.03), float2(0.92, 1.18 + 0.05 * sin(t * 0.14)), -0.35 + sin(t * 0.08) * 0.18 + 0.12 * connM, 0.42 + 0.032 * sin(arc.z * 3.0 - t * 0.65), 0.034);
        float innerT = max(arcInner.x, 0.0) / 0.042;
        float3 innerGlow = rgbRibbonColor(arc.z * 0.15915 + t * speed * 1.1 + uShapeSeed, cSec, cHi, max(rgbStr, 0.22), isDark) * exp(-(innerT * innerT)) * (isDark > 0.5 ? 0.58 : 0.40);
        float3 arcT = evalArc(p, float2(-0.34, -0.58 + sin(t * 0.13) * 0.03), float2(1.0, 1.12), 0.42, 0.26, 0.072);
        float3 arcB = evalArc(p, float2(0.34, 0.56 + cos(t * 0.12) * 0.03), float2(1.10, 0.90), -0.45, 0.28, 0.076);
        figure = shadeTube(arcT, cSec, cPrim, cHi, Lrim, Lkey, -t * speed * 0.9 + 1.1, 24.0, rgbStr, isDark) * 0.84
               + shadeTube(arcB, cPrim, cSec, cHi, Lkey, Lrim, t * speed * 1.05 + 2.2, 24.0, rgbStr, isDark) * 0.84
               + shadeTube(arc, cPrim, cSec, cHi, Lkey, Lrim, t * speed + uShapeSeed, 28.0, rgbStr, isDark) + innerGlow;
        float dMin = min(min(arc.x, arcT.x), arcB.x);
        solidMask = 1.0 - smoothstep(-0.008, 0.012, dMin);
        ao = clamp(exp(-max(dMin + 0.015, 0.0) * 12.0) * 0.15 * amp, 0.0, 0.24);
    } else if (sid < 2.5) {
        // 2: Mobius combo — hero infinity braid + companion upper/lower loops
        float2 q = rot2(p, -0.32 + sin(t * 0.09) * 0.10 + 0.10 * connM);
        float3 leftLoop = evalArc(q, float2(-0.29, 0.0), float2(1.02, 1.08), 0.0, 0.28, 0.080);
        float3 rightLoop = evalArc(q, float2(0.29, 0.0), float2(1.02, 1.08), 0.0, 0.28, 0.080);
        float3 cL = shadeTube(leftLoop, cPrim, cSec, cHi, Lkey, Lrim, t * speed + uShapeSeed, 26.0, rgbStr, isDark);
        float3 cR = shadeTube(rightLoop, cSec, cPrim, cHi, Lrim, Lkey, -t * speed * 1.05 + 1.57 + uShapeSeed, 26.0, rgbStr, isDark);
        float twistBlend = smoothstep(-0.18, 0.18, q.x * q.y * 8.0);
        float3 topHalo = evalArc(p, float2(-0.30, -0.56), float2(1.10, 0.86), 0.30, 0.26, 0.044);
        float3 botHalo = evalArc(p, float2(0.32, 0.56), float2(0.92, 1.12), -0.38, 0.25, 0.044);
        figure = shadeTube(topHalo, cSec, cPrim, cHi, Lkey, Lrim, t * speed * 0.8 + 0.7, 22.0, rgbStr, isDark) * 0.78
               + shadeTube(botHalo, cPrim, cSec, cHi, Lrim, Lkey, -t * speed * 0.9 + 2.0, 22.0, rgbStr, isDark) * 0.78
               + mix(cL + cR * 0.85, cR + cL * 0.85, twistBlend);
        float dMin = min(min(leftLoop.x, rightLoop.x), min(topHalo.x, botHalo.x));
        solidMask = 1.0 - smoothstep(-0.008, 0.012, dMin);
        ao = clamp(exp(-max(dMin + 0.015, 0.0) * 13.0) * 0.14 * amp, 0.0, 0.22);
    } else if (sid < 3.5) {
        // 3: Sphere combo — hero orb + 4 satellite spheres + thin wide orbit filling portrait & landscape
        float2 c = float2(sin(t * 0.11) * 0.03, cos(t * 0.09) * 0.025);
        float r = 0.36 + 0.018 * connM;
        float d = length(p - c) - r;
        float2 q = rot2(p - c, 0.42 + t * speed * 0.45);
        float3 innerRing = evalArc(q, float2(0.0), float2(1.0, 2.35), 0.0, 0.26, 0.030);
        float irT = max(innerRing.x, 0.0) / 0.055;
        float irGlow = exp(-(irT * irT)) * (1.0 - smoothstep(-0.01, 0.04, d));
        float3 irCol = rgbRibbonColor(innerRing.z * 0.15915 + t * speed * 0.9, cPrim, cSec, max(rgbStr, 0.28), isDark);
        float3 orb = shadeGlassVolume(d, normalize(p - c + float2(0.0001)), clamp(length(p - c) / r, 0.0, 1.0), 10.0, t * speed, cPrim, cSec, cHi, Lkey, Lrim, rgbStr * 0.55, isDark);

        float2 s1 = float2(-0.34, -0.54 + sin(t * 0.14) * 0.03);
        float2 s2 = float2(0.36, -0.46 + cos(t * 0.13) * 0.03);
        float2 s3 = float2(0.34, 0.54 + sin(t * 0.12) * 0.03);
        float2 s4 = float2(-0.36, 0.48 + cos(t * 0.15) * 0.03);
        float d1 = length(p - s1) - 0.18;
        float d2 = length(p - s2) - 0.15;
        float d3 = length(p - s3) - 0.17;
        float d4 = length(p - s4) - 0.14;
        float3 c1 = shadeGlassVolume(d1, normalize(p - s1 + float2(0.0001)), clamp(length(p - s1) / 0.18, 0.0, 1.0), rot2(p - s1, t * 0.2).y / 0.055, t * speed + 0.5, cSec, cPrim, cHi, Lkey, Lrim, rgbStr, isDark);
        float3 c2 = shadeGlassVolume(d2, normalize(p - s2 + float2(0.0001)), clamp(length(p - s2) / 0.15, 0.0, 1.0), (p.x - s2.x) / 0.05, -t * speed + 1.4, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.9, isDark);
        float3 c3 = shadeGlassVolume(d3, normalize(p - s3 + float2(0.0001)), clamp(length(p - s3) / 0.17, 0.0, 1.0), (p.y - s3.y) / 0.055, t * speed + 2.2, cSec, cPrim, cHi, Lkey, Lrim, rgbStr, isDark);
        float3 c4 = shadeGlassVolume(d4, normalize(p - s4 + float2(0.0001)), clamp(length(p - s4) / 0.14, 0.0, 1.0), (p.x - s4.x) / 0.05, -t * speed + 3.1, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.85, isDark);
        figure = c1 + c2 + c3 + c4 + orb + irCol * irGlow * (isDark > 0.5 ? 0.85 : 0.62);
        float dMin = min(min(d, min(d1, d2)), min(d3, d4));
        solidMask = 1.0 - smoothstep(-0.006, 0.009, dMin);
        ao = clamp(exp(-max(dMin, 0.0) * 11.0) * 0.16 * amp, 0.0, 0.24);
    } else if (sid < 4.5) {
        // 4: Cube combo — hero squircle + 4 floating rotated corner monoliths
        float2 q = rot2(p, 0.36 + sin(t * 0.10) * 0.24 + 0.12 * connM);
        float d = sdRoundBox2(q, float2(0.30, 0.30), 0.10);
        float2 qIn = rot2(p, -0.45 - t * speed * 0.55);
        float ribT = (abs(sdRoundBox2(qIn, float2(0.18, 0.18), 0.065)) - 0.018) / 0.046;
        float3 hero = shadeGlassVolume(d, normalize(q + float2(0.0001)), clamp(length(q) / 0.36, 0.0, 1.0), ribT, atan(q.y, q.x) * 0.15915 + t * speed * 0.85, cPrim, cSec, cHi, Lkey, Lrim, rgbStr, isDark);
        float2 q1 = rot2(p - float2(-0.34, -0.56), -0.28 + cos(t * 0.08) * 0.12);
        float2 q2 = rot2(p - float2(0.36, -0.50), 0.52 + sin(t * 0.09) * 0.14);
        float2 q3 = rot2(p - float2(0.34, 0.56), -0.44 + cos(t * 0.07) * 0.10);
        float2 q4 = rot2(p - float2(-0.36, 0.50), 0.22 + sin(t * 0.08) * 0.10);
        float d1 = sdRoundBox2(q1, float2(0.18, 0.18), 0.06);
        float d2 = sdRoundBox2(q2, float2(0.16, 0.16), 0.055);
        float d3 = sdRoundBox2(q3, float2(0.17, 0.17), 0.058);
        float d4 = sdRoundBox2(q4, float2(0.15, 0.15), 0.052);
        figure = shadeGlassVolume(d1, normalize(q1 + float2(0.0001)), clamp(length(q1) / 0.22, 0.0, 1.0), q1.y / 0.055, t * speed + 0.8, cSec, cPrim, cHi, Lkey, Lrim, rgbStr * 0.9, isDark)
               + shadeGlassVolume(d2, normalize(q2 + float2(0.0001)), clamp(length(q2) / 0.20, 0.0, 1.0), q2.x / 0.052, -t * speed + 1.6, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.9, isDark)
               + shadeGlassVolume(d3, normalize(q3 + float2(0.0001)), clamp(length(q3) / 0.21, 0.0, 1.0), q3.y / 0.052, t * speed + 2.5, cSec, cPrim, cHi, Lkey, Lrim, rgbStr * 0.85, isDark)
               + shadeGlassVolume(d4, normalize(q4 + float2(0.0001)), clamp(length(q4) / 0.19, 0.0, 1.0), q4.x / 0.048, -t * speed + 3.4, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.85, isDark)
               + hero;
        float dMin = min(min(d, min(d1, d2)), min(d3, d4));
        solidMask = 1.0 - smoothstep(-0.006, 0.009, dMin);
        ao = clamp(exp(-max(dMin, 0.0) * 12.0) * 0.16 * amp, 0.0, 0.24);
    } else if (sid < 5.5) {
        // 5: Capsule combo — cascade of 5 angled floating glass pills across the whole screen
        float2 q = rot2(p, -0.34 + sin(t * 0.09) * 0.05);
        float2 c1 = float2(-0.14, 0.10 + sin(t * 0.15) * 0.03);
        float2 c2 = float2(0.18, -0.11 + cos(t * 0.14) * 0.03);
        float2 c3 = float2(-0.22, -0.46 + cos(t * 0.13) * 0.03);
        float2 c4 = float2(0.24, 0.46 + sin(t * 0.12) * 0.03);
        float2 c5 = float2(0.32, -0.68 + cos(t * 0.16) * 0.025);
        float d1 = sdCapsule2(q, c1 + float2(-0.26, 0.0), c1 + float2(0.26, 0.0), 0.112);
        float d2 = sdCapsule2(q, c2 + float2(-0.22, 0.0), c2 + float2(0.22, 0.0), 0.094);
        float d3 = sdCapsule2(q, c3 + float2(-0.22, 0.0), c3 + float2(0.22, 0.0), 0.088);
        float d4 = sdCapsule2(q, c4 + float2(-0.24, 0.0), c4 + float2(0.24, 0.0), 0.090);
        float d5 = sdCapsule2(q, c5 + float2(-0.18, 0.0), c5 + float2(0.18, 0.0), 0.074);
        figure = shadeGlassVolume(d3, float2(0.0, sign(q.y - c3.y)), clamp(abs(q.y - c3.y) / 0.088, 0.0, 1.0), (q.y - c3.y) / 0.040, q.x * 0.9 + t * speed + 1.4, cSec, cPrim, cHi, Lkey, Lrim, rgbStr * 0.9, isDark)
               + shadeGlassVolume(d4, float2(0.0, sign(q.y - c4.y)), clamp(abs(q.y - c4.y) / 0.090, 0.0, 1.0), (q.y - c4.y) / 0.042, -q.x * 0.9 + t * speed + 2.3, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.9, isDark)
               + shadeGlassVolume(d5, float2(0.0, sign(q.y - c5.y)), clamp(abs(q.y - c5.y) / 0.074, 0.0, 1.0), (q.y - c5.y) / 0.036, q.x * 1.1 - t * speed + 3.0, cSec, cPrim, cHi, Lkey, Lrim, rgbStr * 0.85, isDark)
               + shadeGlassVolume(d2, float2(0.0, sign(q.y - c2.y)), clamp(abs(q.y - c2.y) / 0.094, 0.0, 1.0), (q.y - c2.y - 0.022 * sin(q.x * 8.5 + t * 0.8)) / 0.042, -q.x * 1.1 + t * speed * 1.1 + 0.5, cSec, cPrim, cHi, Lrim, Lkey, rgbStr, isDark) * 0.92
               + shadeGlassVolume(d1, float2(0.0, sign(q.y - c1.y)), clamp(abs(q.y - c1.y) / 0.112, 0.0, 1.0), (q.y - c1.y + 0.024 * sin(q.x * 7.5 - t * 0.7)) / 0.048, q.x * 1.0 + t * speed, cPrim, cSec, cHi, Lkey, Lrim, rgbStr, isDark);
        float dMin = min(min(min(d1, d2), min(d3, d4)), d5);
        solidMask = 1.0 - smoothstep(-0.006, 0.009, dMin);
        ao = clamp(exp(-max(dMin, 0.0) * 13.0) * 0.14 * amp, 0.0, 0.22);
    } else if (sid < 6.5) {
        // 6: Wave combo — 4 layered full-canvas flowing glass ribbons
        float2 q = rot2(p, -0.32);
        float w1 = q.y - 0.16 * sin(q.x * 3.1 + t * speed * 1.6 + uShapeSeed) + 0.11;
        float w2 = q.y - 0.14 * cos(q.x * 2.8 - t * speed * 1.3 + uShapeSeed) - 0.13;
        float w3 = q.y - 0.12 * sin(q.x * 2.3 - t * speed * 1.1 + uShapeSeed + 1.4) + 0.42;
        float w4 = q.y - 0.11 * cos(q.x * 2.5 + t * speed * 1.0 + uShapeSeed + 2.2) - 0.44;
        float d1 = abs(w1) - 0.092;
        float d2 = abs(w2) - 0.068;
        float d3 = abs(w3) - 0.056;
        float d4 = abs(w4) - 0.052;
        figure = shadeGlassVolume(d3, float2(0.0, sign(w3)), clamp(abs(w3) / 0.056, 0.0, 1.0), w3 / 0.028, q.x * 0.42 - t * speed * 0.7 + 1.8, cSec, cPrim, cHi, Lkey, Lrim, rgbStr * 0.85, isDark) * 0.80
               + shadeGlassVolume(d4, float2(0.0, sign(w4)), clamp(abs(w4) / 0.052, 0.0, 1.0), w4 / 0.026, -q.x * 0.45 + t * speed * 0.75 + 2.6, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.85, isDark) * 0.78
               + shadeGlassVolume(d2, float2(0.0, sign(w2)), clamp(abs(w2) / 0.068, 0.0, 1.0), w2 / 0.032, -q.x * 0.55 + t * speed * 0.9 + 0.45, cSec, cPrim, cHi, Lrim, Lkey, rgbStr, isDark) * 0.88
               + shadeGlassVolume(d1, float2(0.0, sign(w1)), clamp(abs(w1) / 0.092, 0.0, 1.0), w1 / 0.038, q.x * 0.50 + t * speed * 0.8, cPrim, cSec, cHi, Lkey, Lrim, rgbStr, isDark);
        float dMin = min(min(d1, d2), min(d3, d4));
        solidMask = 1.0 - smoothstep(-0.008, 0.012, dMin);
        ao = clamp(exp(-max(dMin, 0.0) * 14.0) * 0.12 * amp, 0.0, 0.20);
    } else {
        // 7: Crystal combo — hero octahedron + 4 flanking crystal shards
        float2 q = rot2(p, sin(t * 0.09) * 0.14 + 0.08 * connM);
        float d = sdDiamond2(q, 0.34, 0.075);
        float2 fNorm = normalize(float2(mix(-0.75, 0.75, smoothstep(-0.01, 0.01, q.x)), q.y * 0.85) + float2(0.0001));
        float3 hero = shadeGlassVolume(d, fNorm, clamp(length(q) / 0.42, 0.0, 1.0), (q.x * 0.7 + q.y * 0.5 - 0.18 * sin(t * 0.22)) / 0.092, (q.x - q.y) * 0.8 + t * speed * 0.9, cPrim, cSec, cHi, Lkey, Lrim, rgbStr, isDark)
                    + cHi * exp(-abs(q.x) * 32.0) * (1.0 - smoothstep(-0.004, 0.004, d)) * (isDark > 0.5 ? 0.22 : 0.18);
        float2 q1 = rot2(p - float2(-0.34, -0.56), -0.32);
        float2 q2 = rot2(p - float2(0.36, -0.50), 0.38);
        float2 q3 = rot2(p - float2(0.34, 0.56), -0.24);
        float2 q4 = rot2(p - float2(-0.36, 0.50), 0.28);
        float d1 = sdDiamond2(q1, 0.20, 0.048);
        float d2 = sdDiamond2(q2, 0.18, 0.044);
        float d3 = sdDiamond2(q3, 0.19, 0.045);
        float d4 = sdDiamond2(q4, 0.16, 0.04);
        figure = shadeGlassVolume(d1, normalize(float2(mix(-0.7, 0.7, smoothstep(-0.01, 0.01, q1.x)), q1.y * 0.8)), clamp(length(q1) / 0.25, 0.0, 1.0), q1.y / 0.06, t * speed + 0.9, cSec, cPrim, cHi, Lkey, Lrim, rgbStr * 0.9, isDark)
               + shadeGlassVolume(d2, normalize(float2(mix(-0.7, 0.7, smoothstep(-0.01, 0.01, q2.x)), q2.y * 0.8)), clamp(length(q2) / 0.22, 0.0, 1.0), q2.x / 0.06, -t * speed + 1.8, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.9, isDark)
               + shadeGlassVolume(d3, normalize(float2(mix(-0.7, 0.7, smoothstep(-0.01, 0.01, q3.x)), q3.y * 0.8)), clamp(length(q3) / 0.24, 0.0, 1.0), q3.y / 0.058, t * speed + 2.6, cSec, cPrim, cHi, Lkey, Lrim, rgbStr * 0.85, isDark)
               + shadeGlassVolume(d4, normalize(float2(mix(-0.7, 0.7, smoothstep(-0.01, 0.01, q4.x)), q4.y * 0.8)), clamp(length(q4) / 0.20, 0.0, 1.0), q4.x / 0.052, -t * speed + 3.5, cPrim, cSec, cHi, Lrim, Lkey, rgbStr * 0.85, isDark)
               + hero;
        float dMin = min(min(d, min(d1, d2)), min(d3, d4));
        solidMask = 1.0 - smoothstep(-0.006, 0.009, dMin);
        ao = clamp(exp(-max(dMin, 0.0) * 12.0) * 0.16 * amp, 0.0, 0.24);
    }

    if (isDark > 0.5) {
        col += figure * amp;
        col = col / (1.0 + col * 0.62);
    } else {
        col *= (1.0 - ao * float3(0.92, 0.88, 0.82));
        float haloMask = clamp(length(figure) * 0.30 * amp, 0.0, 0.32);
        float3 figTone = figure / (1.0 + figure * 0.26);
        col = mix(col, mix(col, figTone, 0.56), haloMask);
        col = mix(col, clamp(figTone, 0.0, 1.0), solidMask * clamp(0.76 * amp + 0.14, 0.52, 0.90));
    }

    if (uRippleProg > 0.002 && uRippleProg < 0.998) {
        float2 diff = (fragCoord - uRippleOrigin) / minDim;
        float dist = length(diff);
        float maxRad = length(res / minDim) * 0.95;
        float rad = pow(max(uRippleProg, 0.0001), 0.72) * maxRad * 0.76;
        float fade = smoothstep(0.0, 0.16, uRippleProg) * pow(max(1.0 - uRippleProg, 0.0001), 1.5);
        float washT = (dist - rad) / 0.26;
        float wash = exp(-(washT * washT)) * fade;
        col = mix(col, cHi, wash * (isDark > 0.5 ? 0.08 : 0.05));
    }

    float dither = (hash12(fragCoord) + hash12(fragCoord + float2(17.3, 31.7)) - 1.0) / 255.0;
    col = clamp(col + dither, 0.0, 1.0);
    return half4(half3(col), half(1.0));
}
"""

    const val FLUTED_GLASS_AGSL = """
uniform shader uInput;
uniform float2 uRes;
uniform float uRadius;
uniform float uScale;
uniform float uPitchDp;
uniform float uFluteStrength;
uniform float uDispersion; // 1.0 = HIGH (R/G/B edge fringe), 0.0 = BALANCED (1-tap fast)
uniform float uDark;
uniform float uTintOpacity; // 0.27-0.32 dark quartz absorption
uniform float2 uLightDir;
uniform float uAccentMix;
uniform float3 uAccent;

float smax(float a, float b, float k) {
    if (k <= 0.001) return max(a, b);
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(a, b, h) + k * h * (1.0 - h);
}

float sdSmoothBox(float2 p, float2 halfSize, float radius) {
    if (halfSize.x <= 1.0 || halfSize.y <= 1.0) return 100000.0;
    float r = clamp(radius, 0.0, min(halfSize.x, halfSize.y));
    float2 q = abs(p) - halfSize + r;
    float outside = length(max(q, float2(0.0)));
    float smoothK = max(r * 0.72, 12.0);
    float inside = min(smax(q.x, q.y, smoothK), 0.0);
    return outside + inside - r;
}

float bevelHeight(float d, float bevelW) {
    float x = max(-d / max(bevelW, 1.0), 0.0);
    float smoothExp = 1.0 - exp(-x * 2.15);
    float rim = sqrt(max(1.0 - exp(-x * 3.85), 0.0));
    return mix(rim, smoothExp, 0.62);
}

float3 sampleClamped(float2 coord) {
    float2 c = clamp(coord, float2(1.0), max(uRes - float2(1.0), float2(1.0)));
    return float3(uInput.eval(c).rgb);
}

half4 main(float2 fragCoord) {
    float2 halfSize = uRes * 0.5;
    float2 p = fragCoord - halfSize;
    float d = sdSmoothBox(p, halfSize, uRadius);
    if (d > 1.5) return half4(0.0);

    float s = max(uScale, 1.0);
    float bevelW = clamp(min(halfSize.x, halfSize.y) * 0.24, 16.0 * s, 32.0 * s);
    float eps = 3.0 * s;

    float hL = bevelHeight(sdSmoothBox(p - float2(eps, 0.0), halfSize, uRadius), bevelW);
    float hR = bevelHeight(sdSmoothBox(p + float2(eps, 0.0), halfSize, uRadius), bevelW);
    float hU = bevelHeight(sdSmoothBox(p - float2(0.0, eps), halfSize, uRadius), bevelW);
    float hD = bevelHeight(sdSmoothBox(p + float2(0.0, eps), halfSize, uRadius), bevelW);

    float2 bevelGrad = float2(hL - hR, hU - hD) * (1.8 / eps) * (10.5 * s);
    float bgLen = length(bevelGrad);
    if (bgLen > 0.88) bevelGrad *= (0.88 / bgLen);
    float2 outDir = normalize(bevelGrad * -1.0 + float2(0.0001, -0.0001));

    float xIn = max(-d / bevelW, 0.0);
    float bevelBand = exp(-xIn * 2.35);

    // Broad cylindrical optical glass bars (24-29dp!)
    float fluteAmt = clamp(uFluteStrength, 0.0, 1.0);
    float pitch = max(uPitchDp * s, 14.0);
    float cellU = fract(fragCoord.x / pitch) - 0.5;
    float cylX = cellU * 2.0;
    float cylZ = sqrt(max(1.0 - cylX * cylX * 0.86, 0.10));
    float reedFade = smoothstep(0.0, 8.0 * s, -d);

    float lensCurve = 0.64 * sin(cellU * 3.14159265) + 0.36 * cylX * cylX * cylX;
    float bendX = lensCurve * 36.0 * s * fluteAmt * reedFade;
    float bendY = -cylX * cylX * 6.0 * s * fluteAmt * reedFade;
    float2 sampleBase = fragCoord + float2(bendX, bendY) + bevelGrad * (22.0 * bevelBand * s);

    float3 refracted;
    if (uDispersion > 0.5) {
        float edgeFactor = clamp(0.28 + 0.72 * cylX * cylX + 0.60 * bevelBand, 0.0, 1.25);
        float dispPx = 4.6 * s * fluteAmt * reedFade * edgeFactor + 4.2 * bevelBand * s;
        float rCh = sampleClamped(sampleBase + float2(dispPx, 0.0) - outDir * (2.6 * bevelBand * s)).r;
        float gCh = sampleClamped(sampleBase).g;
        float bCh = sampleClamped(sampleBase - float2(dispPx, 0.0) + outDir * (3.0 * bevelBand * s)).b;
        refracted = float3(rCh, gCh, bCh);
        // Inline lightweight 3-tap blur strictly inside edge bevel (no extra full-screen texture needed!)
        if (bevelBand > 0.18) {
            float3 soft = (sampleClamped(sampleBase + float2(2.4 * s, 0.0)) +
                sampleClamped(sampleBase - float2(2.4 * s, 0.0)) +
                sampleClamped(sampleBase + float2(0.0, 2.4 * s))) * 0.3333;
            refracted = mix(refracted, soft, bevelBand * 0.36);
        }
    } else {
        refracted = sampleClamped(sampleBase);
    }

    float3 tintBase = uDark > 0.5 ? float3(0.012, 0.016, 0.024) : float3(0.96, 0.975, 0.995);
    float tint = uDark > 0.5 ? clamp(uTintOpacity, 0.16, 0.44) : clamp(uTintOpacity, 0.10, 0.32);
    float3 glassCol = refracted * (1.0 - tint) + tintBase * tint;

    // Gentle caustic focus & crisp narrow specular ridge (zero dark cardboard stripes & zero white snow!)
    float lensFocus = pow(max(1.0 - abs(cylX - 0.08), 0.0001), 2.2) * reedFade * fluteAmt;
    glassCol *= (1.0 + (uDark > 0.5 ? 0.12 : 0.04) * lensFocus);

    float tightRidge = pow(max(1.0 - abs(cylX + 0.36) * 2.1, 0.0001), 8.0) * reedFade * fluteAmt;
    float broadSheen = pow(max(1.0 - abs(cylX + 0.18), 0.0001), 3.2) * reedFade * fluteAmt;
    float jointT = (0.5 - abs(cellU)) / 0.032;
    float jointCusp = exp(-(jointT * jointT)) * reedFade * fluteAmt;
    float tinyGroove = pow(max(abs(cylX), 0.0001), 8.0) * reedFade * fluteAmt;

    float3 lightCol = mix(float3(0.94, 0.97, 1.0), uAccent, 0.18 * uAccentMix);
    glassCol *= (1.0 - (uDark > 0.5 ? 0.055 : 0.075) * tinyGroove);
    if (uDark > 0.5) {
        glassCol += lightCol * (tightRidge * 0.11 + broadSheen * 0.020 + jointCusp * 0.068);
    } else {
        // Real architectural reed contrast on light studio glass (subtle slate edge + crisp specular glint)
        glassCol -= float3(0.055, 0.062, 0.078) * jointCusp * 0.72;
        glassCol += float3(1.0) * (tightRidge * 0.065 + broadSheen * 0.015);
    }

    // Flatten cylZ smoothly to 1.0 when fluteAmt -> 0 so zero scalloped Fresnel teeth remain!
    float effCylZ = mix(1.0, cylZ, clamp(fluteAmt * reedFade, 0.0, 1.0));
    float3 N = normalize(float3(bevelGrad + float2(cylX * 0.38 * fluteAmt * reedFade, 0.0), effCylZ));
    float3 V = float3(0.0, 0.0, 1.0);
    float fresnel = 0.03 + 0.97 * pow(max(1.0 - clamp(dot(N, V), 0.0, 1.0), 0.0001), 3.6);
    float3 Ldir = normalize(float3(uLightDir.x, uLightDir.y, 0.85));
    float specTilt = pow(max(clamp(dot(N, normalize(Ldir + V)), 0.0, 1.0), 0.0001), 24.0);
    if (uDark > 0.5) {
        glassCol += lightCol * (specTilt * 0.065 + fresnel * 0.12 * bevelBand);
    } else {
        glassCol += float3(1.0) * (specTilt * 0.045 + fresnel * 0.05 * bevelBand);
    }

    float rimT = d / (1.05 * s);
    float razorRim = exp(-(rimT * rimT));
    float wrapTop = 0.5 + 0.5 * dot(outDir, normalize(float2(-0.35, -0.94)));
    float wrapBot = 0.5 + 0.5 * dot(outDir, normalize(float2(0.35, 0.94)));
    if (uDark > 0.5) {
        glassCol += lightCol * razorRim * (0.09 + 0.13 * wrapTop + 0.08 * wrapBot);
    } else {
        // Crisp cool-slate outer edge + delicate sunlit top glint so glass edges never disappear into light bg
        glassCol = mix(glassCol, float3(0.62, 0.67, 0.76), razorRim * (0.28 + 0.18 * wrapBot));
        glassCol += float3(1.0) * razorRim * 0.10 * wrapTop;
    }

    float cov = 1.0 - smoothstep(-0.85, 0.85, d);
    float3 outRgb = clamp(glassCol, 0.0, 1.0) * cov;
    return half4(half3(outRgb), half(cov));
}
"""

    const val CRYSTAL_LENS_AGSL = """
uniform shader uInput;
uniform float2 uRes;
uniform float uScale;
uniform float uIsOrb; // 1.0 = circular ConnectOrb, 0.0 = stadium pill / switch
uniform float uDark;
uniform float uTime;
uniform float uConnectMix;
uniform float uConnectingPulse;
uniform float4 uThumb; // cx, cy, halfW, halfH in local px (halfW <= 1 -> no thumb)

float sdPill(float2 p, float2 halfSize) {
    float r = min(halfSize.x, halfSize.y);
    float2 q = abs(p) - halfSize + r;
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float bevelHeight(float d, float bevelW) {
    float x = max(-d / max(bevelW, 1.0), 0.0);
    return mix(sqrt(max(1.0 - exp(-x * 3.8), 0.0)), 1.0 - exp(-x * 2.15), 0.62);
}

float3 sampleClamped(float2 coord) {
    float2 c = clamp(coord, float2(1.0), max(uRes - float2(1.0), float2(1.0)));
    return float3(uInput.eval(c).rgb);
}

half4 main(float2 fragCoord) {
    float2 halfSize = uRes * 0.5;
    float2 p = fragCoord - halfSize;
    float d = uIsOrb > 0.5
        ? (length(p) - min(halfSize.x, halfSize.y))
        : sdPill(p, halfSize);
    if (d > 1.5) return half4(0.0);

    float s = max(uScale, 1.0);
    float bevelW = uIsOrb > 0.5 ? min(halfSize.x, halfSize.y) * 0.68 : 15.0 * s;
    float eps = 2.6 * s;

    float dL = uIsOrb > 0.5 ? (length(p - float2(eps, 0.0)) - min(halfSize.x, halfSize.y)) : sdPill(p - float2(eps, 0.0), halfSize);
    float dR = uIsOrb > 0.5 ? (length(p + float2(eps, 0.0)) - min(halfSize.x, halfSize.y)) : sdPill(p + float2(eps, 0.0), halfSize);
    float dU = uIsOrb > 0.5 ? (length(p - float2(0.0, eps)) - min(halfSize.x, halfSize.y)) : sdPill(p - float2(0.0, eps), halfSize);
    float dD = uIsOrb > 0.5 ? (length(p + float2(0.0, eps)) - min(halfSize.x, halfSize.y)) : sdPill(p + float2(0.0, eps), halfSize);

    float hL = bevelHeight(dL, bevelW);
    float hR = bevelHeight(dR, bevelW);
    float hU = bevelHeight(dU, bevelW);
    float hD = bevelHeight(dD, bevelW);
    float2 grad = float2(hL - hR, hU - hD) * (1.42 / eps) * (uIsOrb > 0.5 ? 9.0 * s : 6.0 * s);
    float gLen = length(grad);
    if (gLen > 0.90) grad *= (0.90 / gLen);
    float2 outDir = normalize(float2(dR - dL, dD - dU) + float2(0.0001, -0.0001));

    float xIn = max(-d / max(bevelW, 1.0), 0.0);
    float bevelBand = exp(-xIn * 2.25);
    float dispPx = (uIsOrb > 0.5 ? 5.2 : 3.2) * s * bevelBand;

    float2 sampleBase = fragCoord + grad * (16.0 * bevelBand * s);
    float rCh = sampleClamped(sampleBase - outDir * dispPx).r;
    float gCh = sampleClamped(sampleBase).g;
    float bCh = sampleClamped(sampleBase + outDir * (dispPx * 1.1)).b;
    float3 refracted = float3(rCh, gCh, bCh);

    float smoke = uDark > 0.5
        ? (uIsOrb > 0.5 ? mix(0.42, 0.30, uConnectMix) : 0.56)
        : (uIsOrb > 0.5 ? 0.24 : 0.34);
    float3 tintCol = uDark > 0.5 ? float3(0.016, 0.020, 0.030) : float3(0.84, 0.875, 0.93);
    float3 col = refracted * (1.0 - smoke) + tintCol * smoke;

    float3 accent = mix(float3(0.86, 0.90, 0.98), float3(0.36, 0.72, 1.0), uConnectingPulse);
    accent = mix(accent, float3(0.26, 0.88, 0.72), uConnectMix);

    float3 N = normalize(float3(grad, 1.0));
    float fresnel = 0.03 + 0.97 * pow(max(1.0 - clamp(N.z, 0.0, 1.0), 0.0001), 3.8);
    float3 rimTint = mix(
        uDark > 0.5 ? float3(0.94, 0.96, 1.0) : float3(0.56, 0.62, 0.72),
        accent,
        clamp(uConnectMix * 0.35 + uConnectingPulse * 0.35, 0.0, 0.45)
    );
    col += (uDark > 0.5 ? rimTint : float3(1.0)) * fresnel * (uDark > 0.5 ? 0.14 : 0.08) * bevelBand;

    float rimT = d / (1.05 * s);
    float razorRim = exp(-(rimT * rimT));
    float wrapTop = 0.5 + 0.5 * dot(outDir, normalize(float2(-0.35, -0.94)));
    float wrapBot = 0.5 + 0.5 * dot(outDir, normalize(float2(0.35, 0.94)));
    if (uDark > 0.5) {
        col += rimTint * razorRim * (0.08 + 0.13 * wrapTop + 0.08 * wrapBot);
    } else {
        col = mix(col, rimTint, razorRim * (0.28 + 0.14 * wrapBot));
        col += float3(1.0) * razorRim * 0.14 * wrapTop;
    }

    // Optional lifted smooth thumb inside segmented switch track (zero flutes! shadow ONLY outside thumb!)
    if (uThumb.z > 1.0 && uThumb.w > 1.0 && d < 0.5) {
        float dK = sdPill(fragCoord - uThumb.xy, uThumb.zw);
        if (dK > 0.0 && dK < 8.0 * s) {
            float sh = 1.0 - smoothstep(0.0, 8.0 * s, dK);
            col *= (1.0 - (uDark > 0.5 ? 0.24 : 0.12) * sh);
        }
        if (dK < 1.2) {
            float3 thumbCol = uDark > 0.5
                ? (col * 1.20 + float3(0.055, 0.065, 0.088))
                : mix(col, float3(0.99, 0.995, 1.0), 0.86);
            float rimKT = dK / (0.95 * s);
            float rimK = exp(-(rimKT * rimKT));
            float2 dirK = normalize(fragCoord - uThumb.xy + float2(0.0001, -0.0001));
            float topK = 0.5 + 0.5 * dot(dirK, normalize(float2(-0.25, -0.97)));
            if (uDark > 0.5) {
                thumbCol += rimTint * rimK * (0.10 + 0.14 * topK);
            } else {
                thumbCol = mix(thumbCol, float3(0.68, 0.74, 0.83), rimK * 0.24);
                thumbCol += float3(1.0) * rimK * (0.10 + 0.10 * topK);
            }
            float covK = 1.0 - smoothstep(-0.75, 0.75, dK);
            col = mix(col, thumbCol, covK);
        }
    }

    // Slow meditative ConnectOrb inner iris ring (uTime * 1.25 -> ~2.9x slower!)
    if (uIsOrb > 0.5 && d < 0.0) {
        float innerR = abs(d + 9.0 * s);
        float irisT = innerR / (1.8 * s);
        float iris = exp(-(irisT * irisT));
        float ang = atan(p.y, p.x);
        float sweep = mix(1.0, 0.24 + 0.76 * pow(max(0.5 + 0.5 * cos(ang - uTime * 1.25), 0.0001), 2.5), uConnectingPulse);
        float irisStrength = (0.08 + 0.22 * uConnectMix + 0.24 * uConnectingPulse) * sweep;
        col += mix(float3(0.88, 0.92, 0.98), accent, clamp(uConnectMix + uConnectingPulse, 0.0, 1.0)) * iris * irisStrength;
    }

    float cov = 1.0 - smoothstep(-0.85, 0.85, d);
    float3 outRgb = clamp(col, 0.0, 1.0) * cov;
    return half4(half3(outRgb), half(cov));
}
"""
}
