precision mediump float;
varying vec4 vCol;
#ifdef DITHER
uniform sampler2D uNoise;
varying vec2 vN;
#endif
void main() {
  vec4 c = vCol;
#ifdef DITHER
  // +-half a level of noise before the 8 bit write: dark gradients do not band
  c.rgb += (texture2D(uNoise, vN).rgb - 0.5) / 255.0;
#endif
  gl_FragColor = c;
}
