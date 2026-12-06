// Warped bands: the band shape sin*cos lives in a repeating texture, the colours in a ramp texture.
// The vertex stage only interpolates the (smooth) warped coordinate, so band edges are not faceted.
precision mediump float;
uniform sampler2D uM;       // band value over one period; coordinates come straight from the varying
uniform sampler2D uTex;     // colour ramp
uniform sampler2D uNoise;
varying vec2 vUv;
varying vec2 vN;
void main() {
  float m = texture2D(uM, vUv).r;
  vec3 c = texture2D(uTex, vec2(m, 0.5)).rgb;
  c += (texture2D(uNoise, vN).rgb - 0.5) / 255.0;
  gl_FragColor = vec4(c, 1.0);
}
