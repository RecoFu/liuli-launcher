// Warped bands: a sin*cos pattern pushed around by noise and then swirled four times.
// The method follows Paper Shaders' warp (https://shaders.paper.design, Apache License 2.0).
// Everything is evaluated per vertex (full precision); the fragment stage only interpolates and dithers.
attribute vec2 aPos;    // 0..1, y down
uniform vec3 uView;     // W/64, H/64, ySign
uniform vec4 uT;        // noise shift (mod 64), swirl phase, distortion, swirl
uniform vec3 uC[4];
varying vec4 vCol;
varying vec2 vN;

float hv(vec2 i) {
  i = mod(i, 64.0);
  return fract(sin(dot(i, vec2(127.1, 311.7))) * 43758.5453);
}

float gv(vec2 p) {
  vec2 i = floor(p);
  vec2 f = p - i;
  f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hv(i), hv(i + vec2(1.0, 0.0)), f.x), mix(hv(i + vec2(0.0, 1.0)), hv(i + vec2(1.0, 1.0)), f.x), f.y);
}

void main() {
  vec2 uv = (aPos - 0.5) * vec2(3.9111, 2.2);
  float n1 = gv(uv + uT.x);
  float n2 = gv(uv * 2.0 - uT.x);
  float a = n1 * 6.2831853;
  uv += 3.0 * uT.z * n2 * vec2(cos(a), sin(a));
  for (int i = 1; i < 5; i++) {
    float fi = float(i);
    uv.x += uT.w / fi * cos(uT.y + fi * 1.5 * uv.y);
    uv.y += uT.w / fi * cos(uT.y + fi * uv.x);
  }
  vec2 cs = uv * 0.85;
  float m = (0.3927 + 0.5 * sin(cs.x) * cos(cs.y)) * 3.0;
  vec3 col = mix(uC[0], uC[1], smoothstep(0.0, 1.0, m));
  col = mix(col, uC[2], smoothstep(1.0, 2.0, m));
  col = mix(col, uC[3], smoothstep(2.0, 3.0, m));
  float tl = dot(col, vec3(0.299, 0.587, 0.114));
  if (tl > 0.55) col *= (0.55 + (tl - 0.55) * 0.45) / tl;

  vCol = vec4(col, 1.0);
  vN = aPos * uView.xy;
  gl_Position = vec4(aPos.x * 2.0 - 1.0, (1.0 - aPos.y * 2.0) * uView.z, 0.0, 1.0);
}
