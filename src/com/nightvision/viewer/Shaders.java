package com.nightvision.viewer;

final class Shaders {
    private Shaders() {}

    static final String VERTEX =
            "attribute vec2 aPosition;\n"
          + "varying vec2 vUv;\n"
          + "void main() {\n"
          + "  vUv = aPosition * 0.5 + 0.5;\n"
          + "  gl_Position = vec4(aPosition, 0.0, 1.0);\n"
          + "}\n";

    static final String ACCUMULATE =
            "#extension GL_OES_EGL_image_external : require\n"
          + "precision mediump float;\n"
          + "uniform samplerExternalOES uCamera;\n"
          + "uniform sampler2D uHistory;\n"
          + "uniform mat4 uTexMatrix;\n"
          + "uniform vec2 uTexel;\n"
          + "uniform float uGain, uSmoothing, uReset;\n"
          + "varying vec2 vUv;\n"
          + "vec3 tap(vec2 uv, float x, float y) {\n"
          + "  return texture2D(uCamera, uv + vec2(x, y) * uTexel).rgb;\n"
          + "}\n"
          + "void main() {\n"
          + "  vec2 uv = (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy;\n"
          + "  vec3 centre = tap(uv, 0.0, 0.0);\n"
          + "  float r = 1.0 + uSmoothing;\n"
          + "  vec3 blur = centre * 4.0\n"
          + "    + (tap(uv, r, 0.0) + tap(uv, -r, 0.0) + tap(uv, 0.0, r) + tap(uv, 0.0, -r)) * 2.0\n"
          + "    + tap(uv, r, r) + tap(uv, -r, r) + tap(uv, r, -r) + tap(uv, -r, -r);\n"
          + "  blur /= 16.0;\n"
          + "  vec3 now = clamp(mix(centre, blur, uSmoothing) * uGain, 0.0, 1.0);\n"
          + "  vec3 before = texture2D(uHistory, vUv).rgb;\n"
          // Keep less history where the picture changed, to limit ghost trails.
          + "  float motion = smoothstep(0.08, 0.30, abs(dot(now - before, vec3(0.333))));\n"
          + "  float keep = uSmoothing * 0.9 * (1.0 - motion) * (1.0 - uReset);\n"
          + "  gl_FragColor = vec4(mix(now, before, keep), 1.0);\n"
          + "}\n";

    static final String DISPLAY =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
          + "precision highp float;\n"
          + "#else\n"
          + "precision mediump float;\n"
          + "#endif\n"
          + "uniform sampler2D uImage;\n"
          + "uniform vec2 uCrop, uView;\n"
          + "uniform float uBrightness, uContrast, uShadows, uGrain, uMode, uGoggles, uTime;\n"
          + "varying vec2 vUv;\n"
          + "float noise(vec2 p) {\n"
          + "  return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);\n"
          + "}\n"
          + "void main() {\n"
          + "  vec3 c = texture2D(uImage, (vUv - 0.5) * uCrop + 0.5).rgb;\n"
          // Gamma curve: lifts dark areas far more than bright ones.
          + "  c = pow(max(c, 0.0), vec3(1.0 / (1.0 + uShadows * 2.0)));\n"
          + "  c = clamp((c - 0.5) * uContrast + 0.5 + uBrightness, 0.0, 1.0);\n"
          + "  float l = dot(c, vec3(0.299, 0.587, 0.114));\n"
          + "  vec3 o;\n"
          + "  if (uMode < 0.5)      o = vec3(l * 0.18, l, l * 0.22);\n"
          + "  else if (uMode < 1.5) o = vec3(l * 0.82, l * 0.94, l);\n"
          + "  else if (uMode < 2.5) o = vec3(l, l * 0.69, l * 0.10);\n"
          + "  else                  o = c;\n"
          + "  vec2 px = floor(vUv * uView / 2.0);\n"
          + "  o *= 1.0 + (noise(px + uTime * 37.0) - 0.5) * uGrain * 0.5;\n"
          + "  if (uGoggles > 0.5) {\n"
          + "    vec2 p = (vUv - 0.5) * uView / min(uView.x, uView.y);\n"
          + "    float d = length(p);\n"
          + "    o *= 1.0 - smoothstep(0.47, 0.52, d);\n"
          + "    o *= 1.0 - 0.35 * d * d * 4.0;\n"
          + "  }\n"
          + "  gl_FragColor = vec4(clamp(o, 0.0, 1.0), 1.0);\n"
          + "}\n";
}
