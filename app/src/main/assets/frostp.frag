// Frost patch: the blurred backdrop seen through a mask. Mask alpha = coverage, mask red = white wash (premultiplied by coverage).
precision mediump float;
uniform sampler2D uTex;
uniform sampler2D uBlur;
uniform vec3 uFx;         // frost amount, opacity, backdrop gain
varying vec2 vUv;
varying vec2 vUvS;
void main() {
  vec4 m = texture2D(uTex, vUv);
  vec3 b = texture2D(uBlur, vUvS).rgb * uFx.z;
  gl_FragColor = vec4(b * (uFx.x * (m.a - m.r)) + vec3(m.r), m.a * uFx.x + m.r * (1.0 - uFx.x)) * uFx.y;
}
