precision mediump float;
uniform sampler2D uWall;
uniform float uGain;    // 1 = as is; below 1 dims (the scrim behind the settings panel, folded into this pass)
varying vec2 vUv;
#ifdef GRAIN
uniform sampler2D uGrainTex;   // tiled noise, a few levels out of 255 per channel, added on top
varying vec2 vG;
#endif

#ifdef BOX
varying vec2 vB1;
varying vec2 vB2;
varying vec2 vB3;
#endif

#ifdef MIX
uniform sampler2D uOld;        // poster wall in its previous colours, same coordinates; uMix = how much of it is left
uniform float uMix;
#endif

void main() {
#ifdef GRAIN
  gl_FragColor = vec4(texture2D(uWall, vUv).rgb * uGain + texture2D(uGrainTex, vG).rgb, 1.0);
#elif defined(MIX)
  gl_FragColor = vec4(mix(texture2D(uWall, vUv).rgb, texture2D(uOld, vUv).rgb, uMix) * uGain, 1.0);
#elif defined(BOX)
  gl_FragColor = vec4((texture2D(uWall, vUv).rgb + texture2D(uWall, vB1).rgb + texture2D(uWall, vB2).rgb + texture2D(uWall, vB3).rgb) * (0.25 * uGain), 1.0);
#else
  gl_FragColor = vec4(texture2D(uWall, vUv).rgb * uGain, 1.0);
#endif
}
