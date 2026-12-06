// Separable gaussian, 13 taps folded into 7 bilinear fetches. All tap coordinates are computed here,
// so the fragment stage reads the texture with coordinates straight from varyings.
attribute vec2 aPos;      // 0..1 over the whole target
uniform float uYSign;
uniform vec2 uStep;       // one tap in uv
uniform vec3 uOffs;       // offsets of the three folded pairs, in taps
varying vec2 v0;
varying vec2 v1;
varying vec2 v2;
varying vec2 v3;
varying vec2 v4;
varying vec2 v5;
varying vec2 v6;
void main() {
  v0 = aPos;
  v1 = aPos + uStep * uOffs.x;
  v2 = aPos - uStep * uOffs.x;
  v3 = aPos + uStep * uOffs.y;
  v4 = aPos - uStep * uOffs.y;
  v5 = aPos + uStep * uOffs.z;
  v6 = aPos - uStep * uOffs.z;
  gl_Position = vec4(aPos.x * 2.0 - 1.0, (1.0 - aPos.y * 2.0) * uYSign, 0.0, 1.0);
}
