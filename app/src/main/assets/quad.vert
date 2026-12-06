// 模糊與標籤用的通用頂點著色器。座標一律用「由上往下」的螢幕像素 (td)。
attribute vec2 aPos;      // 0..1
uniform vec4 uQuad;       // 這個四邊形涵蓋的 td 矩形 (x, y, w, h)
uniform vec4 uView;       // viewport 對應的 td 矩形
uniform float uYSign;     // +1 畫到螢幕；-1 畫到 FBO（紋理第 0 列 = 畫面頂端）
varying vec2 vUv;

void main() {
  vec2 td = uQuad.xy + aPos * uQuad.zw;
  vUv = aPos;
  vec2 n = (td - uView.xy) / uView.zw;
  gl_Position = vec4(n.x * 2.0 - 1.0, (1.0 - n.y * 2.0) * uYSign, 0.0, 1.0);
}
