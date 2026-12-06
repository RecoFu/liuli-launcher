precision mediump float;
uniform sampler2D uWall;
uniform float uGain;    // 1 = as is; below 1 dims (the scrim behind the settings panel, folded into this pass)
varying vec2 vUv;

void main() {
  gl_FragColor = vec4(texture2D(uWall, vUv).rgb * uGain, 1.0);
}
