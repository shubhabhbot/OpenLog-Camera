#version 300 es
precision highp float;

// Input Bayer / Demosaiced linear texture from camera
in vec2 vTexCoord;
out vec4 fragColor;

uniform sampler2D uCameraTexture;
uniform sampler2D uLogLutTexture; // 1D/2D Transfer function LUT

// Sensor calibration matrix & White balance multipliers
uniform mat3 uColorMatrix;
uniform vec3 uWhitePoint;
uniform float uExposureMultiplier;

// S-Log3 / LogC formula implemented in shader (fallback if LUT not bound)
float applySLog3(float x) {
    float linear = max(0.0, x);
    if (linear >= 0.01125000) {
        return (420.0 + log(max(1e-6, (linear + 0.01) / 0.19)) / log(10.0) * 261.5) / 1023.0;
    } else {
        return (linear * (171.2102946929 / 0.01125000) + 95.0) / 1023.0;
    }
}

void main() {
    // 1. Sample linear sensor values
    vec4 rawColor = texture(uCameraTexture, vTexCoord);

    // 2. Apply White Balance gains
    vec3 linearColor = rawColor.rgb * uWhitePoint * uExposureMultiplier;

    // 3. Color Space Transformation (Sensor RGB -> Rec.2020 / Cinema Gamut)
    vec3 gamutColor = uColorMatrix * linearColor;

    // 4. Transfer Function (Apply Log curve either via LUT or formula)
    vec3 logColor;
    logColor.r = texture(uLogLutTexture, vec2(clamp(gamutColor.r, 0.0, 1.0), 0.5)).r;
    logColor.g = texture(uLogLutTexture, vec2(clamp(gamutColor.g, 0.0, 1.0), 0.5)).r;
    logColor.b = texture(uLogLutTexture, vec2(clamp(gamutColor.b, 0.0, 1.0), 0.5)).r;

    // Fallback if LUT texture is uninitialized:
    // logColor = vec3(applySLog3(gamutColor.r), applySLog3(gamutColor.g), applySLog3(gamutColor.b));

    // 5. Output to 10-bit MediaCodec surface
    fragColor = vec4(logColor, 1.0);
}
