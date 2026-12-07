// A smooth scalar field (16 bits in luminance + alpha, computed on the CPU) is looked up, then mapped to colour through a table.
// Two consecutive fields are blended over time, so the field itself may be refreshed less often than the screen.
precision mediump float;
uniform sampler2D uTex;     // colour table
uniform sampler2D uField;   // previous field
uniform sampler2D uField2;  // newest field
uniform float uMix;
uniform sampler2D uNoise;
varying vec2 vUv;
varying vec2 vN;
void main() {
  vec4 f = mix(texture2D(uField, vUv), texture2D(uField2, vUv), uMix);
  vec3 c = texture2D(uTex, vec2(f.r * 0.99609375 + f.a * 0.00389099 + 0.001953125, 0.5)).rgb;
  c += (texture2D(uNoise, vN).rgb - 0.5) / 255.0;
  gl_FragColor = vec4(c, 1.0);
}
