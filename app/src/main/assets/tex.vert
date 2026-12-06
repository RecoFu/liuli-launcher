// 背景海報牆：頂點位置（含透視用的 w）與貼圖座標都由 CPU 算好，這裡只是轉交。
attribute vec3 aPos;   // x*w', y*w', w'
attribute vec2 aUv;
varying vec2 vUv;

void main() {
  vUv = aUv;
  gl_Position = vec4(aPos.xy, 0.0, aPos.z);
}
