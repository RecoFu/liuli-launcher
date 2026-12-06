// Colour lookup: the vertex stage interpolates smooth quantities, the colour steps happen here per pixel.
precision mediump float;
uniform sampler2D uTex;     // coordinates come straight from the varying
uniform sampler2D uNoise;
varying vec2 vUv;
varying vec2 vN;
void main() {
  vec3 c = texture2D(uTex, vUv).rgb;
  c += (texture2D(uNoise, vN).rgb - 0.5) / 255.0;
  gl_FragColor = vec4(c, 1.0);
}
