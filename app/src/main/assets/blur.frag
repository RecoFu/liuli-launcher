precision mediump float;
uniform sampler2D uTex;
uniform vec4 uW;          // centre weight, then the three pairs
uniform mat3 uM;          // colour grade (identity on the first pass)
uniform vec3 uOff;
varying vec2 v0;
varying vec2 v1;
varying vec2 v2;
varying vec2 v3;
varying vec2 v4;
varying vec2 v5;
varying vec2 v6;
void main() {
  vec3 c = texture2D(uTex, v0).rgb * uW.x;
  c += (texture2D(uTex, v1).rgb + texture2D(uTex, v2).rgb) * uW.y;
  c += (texture2D(uTex, v3).rgb + texture2D(uTex, v4).rgb) * uW.z;
  c += (texture2D(uTex, v5).rgb + texture2D(uTex, v6).rgb) * uW.w;
  gl_FragColor = vec4(uM * c + uOff, 1.0);
}
