#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform sampler2D uTex;
uniform vec4 uColor;
varying vec2 vUv;

void main() {
  float a = texture2D(uTex, vUv).a * uColor.a;
  gl_FragColor = vec4(uColor.rgb * a, a);
}
