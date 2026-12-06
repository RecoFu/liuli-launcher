// 玻璃網格：折射後的貼圖座標（紅綠藍各一組）與打光係數都由 CPU 算好，這裡只是轉交。
attribute vec3 aPos;    // x*w', y*w', w'
attribute vec2 aUvR;
attribute vec2 aUvG;
attribute vec2 aUvB;
attribute vec2 aUvS;    // 霧面模糊貼圖的座標
attribute vec4 aOv;     // 打光：加色 rgb、乘數 K
attribute vec2 aFc;     // 清晰比例、覆蓋率
varying vec2 vUvR;
varying vec2 vUvG;
varying vec2 vUvB;
varying vec2 vUvS;
varying vec4 vOv;
varying vec2 vFc;

void main() {
  vUvR = aUvR;
  vUvG = aUvG;
  vUvB = aUvB;
  vUvS = aUvS;
  vOv = aOv;
  vFc = aFc;
  gl_Position = vec4(aPos.xy, 0.0, aPos.z);
}
