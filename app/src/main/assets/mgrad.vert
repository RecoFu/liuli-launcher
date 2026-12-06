// Mesh gradient: five colour spots blended by inverse distance, with an organic warp and a swirl.
// The method follows Paper Shaders' mesh-gradient (https://shaders.paper.design, Apache License 2.0).
// Everything is evaluated per vertex (full precision); the fragment stage only interpolates and dithers.
attribute vec2 aPos;    // 0..1, y down
uniform vec3 uView;     // W/64, H/64, ySign
uniform vec4 uT;        // phase t, phase 0.2t, swirl, distortion
uniform vec2 uP[5];
uniform vec3 uC[5];
varying vec4 vCol;
varying vec2 vN;

float wt(vec2 d) {
  return 1.0 / (pow(max(dot(d, d), 0.0001), 1.75) + 0.001);
}

void main() {
  vec2 uv = aPos;
  float radius = smoothstep(0.0, 1.0, length(uv - 0.5));
  float center = 1.0 - radius;
  float k = uT.w * center;

  float sy = smoothstep(0.0, 1.0, uv.y);
  uv.x += k * sin(uT.x + 0.4 * sy) * cos(uT.y + 2.4 * sy);
  float sx = smoothstep(0.0, 1.0, uv.x);
  uv.y += k * cos(uT.x + 2.0 * sx);
  sy = smoothstep(0.0, 1.0, uv.y);
  uv.x += k * 0.5 * sin(uT.x + 0.8 * sy) * cos(uT.y + 4.8 * sy);
  sx = smoothstep(0.0, 1.0, uv.x);
  uv.y += k * 0.5 * cos(uT.x + 4.0 * sx);

  float a = -3.0 * uT.z * radius;
  float s = sin(a);
  float c = cos(a);
  vec2 q = uv - 0.5;
  vec2 r = vec2(c * q.x - s * q.y, s * q.x + c * q.y) + 0.5;

  float w0 = wt(r - uP[0]);
  float w1 = wt(r - uP[1]);
  float w2 = wt(r - uP[2]);
  float w3 = wt(r - uP[3]);
  float w4 = wt(r - uP[4]);
  vec3 col = (uC[0] * w0 + uC[1] * w1 + uC[2] * w2 + uC[3] * w3 + uC[4] * w4) / (w0 + w1 + w2 + w3 + w4);
  // soft highlight compression: a backdrop should not out-shine what sits on top of it
  float tl = dot(col, vec3(0.299, 0.587, 0.114));
  if (tl > 0.55) col *= (0.55 + (tl - 0.55) * 0.45) / tl;

  vCol = vec4(col, 1.0);
  vN = aPos * uView.xy;
  gl_Position = vec4(aPos.x * 2.0 - 1.0, (1.0 - aPos.y * 2.0) * uView.z, 0.0, 1.0);
}
