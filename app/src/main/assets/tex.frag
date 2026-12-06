precision mediump float;
uniform sampler2D uWall;
varying vec2 vUv;

void main() {
  gl_FragColor = vec4(texture2D(uWall, vUv).rgb, 1.0);
}
