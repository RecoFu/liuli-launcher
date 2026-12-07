// Frost patch: a quad in screen pixels (y down); also hands on where it sits on screen, to look up the blurred backdrop.
attribute vec2 aPos;      // 0..1
uniform vec4 uQuad;       // x, y, w, h in pixels
uniform vec4 uView;       // 0, 0, W, H
varying vec2 vUv;
varying vec2 vUvS;

void main() {
  vec2 td = uQuad.xy + aPos * uQuad.zw;
  vUv = aPos;
  vUvS = td / uView.zw;
  gl_Position = vec4(vUvS.x * 2.0 - 1.0, 1.0 - vUvS.y * 2.0, 0.0, 1.0);
}
