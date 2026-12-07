precision mediump float;
uniform sampler2D uWall;
uniform float uGain;    // 1 = as is; below 1 dims (the scrim behind the settings panel, folded into this pass)
varying vec2 vUv;
#ifdef GRAIN
uniform sampler2D uGrainTex;   // tiled noise, a few levels out of 255 per channel, added on top
varying vec2 vG;
#endif

void main() {
#ifdef GRAIN
  gl_FragColor = vec4(texture2D(uWall, vUv).rgb * uGain + texture2D(uGrainTex, vG).rgb, 1.0);
#else
  gl_FragColor = vec4(texture2D(uWall, vUv).rgb * uGain, 1.0);
#endif
}
