// Textured quad (premultiplied) times a premultiplied colour.
precision mediump float;
uniform sampler2D uTex;
uniform vec4 uColor;
varying vec2 vUv;
void main() {
  gl_FragColor = texture2D(uTex, vUv) * uColor;
}
