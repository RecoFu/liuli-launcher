// Vertices carry their own coverage (alpha); used for the screen frame (black, feathered inwards).
attribute vec2 aPos;      // screen pixels, top-down
attribute float aA;
uniform vec4 uView;
varying float vA;
void main() {
  vA = aA;
  vec2 n = (aPos - uView.xy) / uView.zw;
  gl_Position = vec4(n.x * 2.0 - 1.0, 1.0 - n.y * 2.0, 0.0, 1.0);
}
