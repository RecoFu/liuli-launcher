// No geometry here: sample at the interpolated coordinates, then colour maths within 0..1.
// Saturation and tint are one matrix; lighting is colour * K + A. The frosted (blurred) texture is already colour-graded.
precision mediump float;
uniform sampler2D uWall;
uniform sampler2D uBlur;
uniform mat3 uM;
uniform vec3 uOff;
uniform vec2 uFx;     // focus haze, opacity
varying vec2 vUvR;
varying vec2 vUvG;
varying vec2 vUvB;
varying vec2 vUvS;
varying vec4 vOv;
varying vec2 vFc;

void main() {
#ifdef INNER
  // flat interior: no refraction, so the three colour lookups coincide; fully frosted needs the blur only
#ifdef FROST
  vec3 c = texture2D(uBlur, vUvS).rgb;
#ifdef MIX
  c = mix(c, uM * texture2D(uWall, vUvG).rgb + uOff, vFc.x);
#endif
#else
  vec3 c = uM * texture2D(uWall, vUvG).rgb + uOff;
#endif
#else
  vec3 c = uM * vec3(texture2D(uWall, vUvR).r, texture2D(uWall, vUvG).g, texture2D(uWall, vUvB).b) + uOff;
#ifdef FROST
  c = mix(texture2D(uBlur, vUvS).rgb, c, vFc.x);
#endif
#endif
  c = c * vOv.a + vOv.rgb;
#ifdef FAST
  gl_FragColor = vec4(c, 1.0);
#else
  c = clamp(c, 0.0, 1.0);
  c += (1.0 - c) * uFx.x;
  float a = vFc.y * uFx.y;
  gl_FragColor = vec4(c * a, a);
#endif
}
