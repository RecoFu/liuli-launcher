// Flat-shaded geometry: every colour is computed on the CPU, the fragment stage only interpolates.
attribute vec2 aPos;    // pixels, y down
attribute vec4 aCol;    // premultiplied
uniform vec4 uXf;       // 2x2 transform rows
uniform vec2 uOfs;
uniform vec3 uView;     // 2/W, 2/H, ySign
uniform vec4 uTint;
varying vec4 vCol;
varying vec2 vN;
#if defined(SPRITE) || defined(TEXADD)
attribute vec2 aUv;
varying vec2 vUv;
#endif
void main() {
  vec2 p = vec2(dot(uXf.xy, aPos), dot(uXf.zw, aPos)) + uOfs;
  vCol = aCol * uTint;
  vN = p / 64.0;
#if defined(SPRITE) || defined(TEXADD)
  vUv = aUv;
#endif
  gl_Position = vec4(p.x * uView.x - 1.0, (1.0 - p.y * uView.y) * uView.z, 0.0, 1.0);
}
