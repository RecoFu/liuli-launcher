// 片段著色器不做任何幾何運算：照內插好的座標取樣，再做 0..1 範圍內的顏色運算
// （飽和度與染色合成一個矩陣；打光是 顏色 * K + A）。半精度 GPU 也不會失真。
precision mediump float;
uniform sampler2D uWall;
uniform sampler2D uBlur;
uniform mat3 uM;
uniform vec3 uOff;
varying vec2 vUvR;
varying vec2 vUvG;
varying vec2 vUvB;
varying vec2 vUvS;
varying vec4 vOv;
varying vec2 vFc;

void main() {
  vec3 c = vec3(texture2D(uWall, vUvR).r, texture2D(uWall, vUvG).g, texture2D(uWall, vUvB).b);
#ifdef FROST
  c = mix(texture2D(uBlur, vUvS).rgb, c, vFc.x);
#endif
  c = uM * c + uOff;
  c = c * vOv.a + vOv.rgb;
  gl_FragColor = vec4(clamp(c, 0.0, 1.0) * vFc.y, vFc.y);
}
