// A smooth scalar field (16 bits in luminance + alpha, computed on the CPU) is looked up, then mapped to colour through a table.
precision mediump float;
uniform sampler2D uTex;     // colour table
uniform sampler2D uField;
uniform sampler2D uNoise;
varying vec2 vUv;
varying vec2 vN;
void main() {
  vec4 f = texture2D(uField, vUv);
  vec3 c = texture2D(uTex, vec2(f.r * 0.99609375 + f.a * 0.00389099 + 0.001953125, 0.5)).rgb;
  c += (texture2D(uNoise, vN).rgb - 0.5) / 255.0;
  gl_FragColor = vec4(c, 1.0);
}
