#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

// 可分離高斯模糊，取樣範圍 ±2σ、共 13 點（與 snell-glass 相同的權重公式）。
uniform sampler2D uTex;
uniform vec2 uStep;   // 每一點的 uv 間距
varying vec2 vUv;

void main() {
  vec3 acc = vec3(0.0);
  float wsum = 0.0;
  for (int i = -6; i <= 6; i++) {
    float x = float(i);
    float w = exp(-x * x * 0.0555556);
    acc += texture2D(uTex, vUv + uStep * x).rgb * w;
    wsum += w;
  }
  gl_FragColor = vec4(acc / wsum, 1.0);
}
