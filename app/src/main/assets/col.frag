precision mediump float;
varying vec4 vCol;
#ifdef DITHER
uniform sampler2D uNoise;
varying vec2 vN;
#endif
#if defined(SPRITE) || defined(TEXADD)
uniform sampler2D uTex;   // coordinates come straight from the varying
varying vec2 vUv;
#endif
#ifdef TEXADD
uniform vec3 uAdd;
#endif
void main() {
  vec4 c = vCol;
#ifdef SPRITE
  c *= texture2D(uTex, vUv).a;
#endif
#ifdef TEXADD
  // opaque layer plus a tinted texture; the vertex alpha scales the texture (vignette)
  c.rgb += texture2D(uTex, vUv).rgb * uAdd * c.a;
  c.a = 1.0;
#endif
#ifdef GRAIN
  // film grain: +-20% of the colour
  c.rgb *= 0.8 + 0.4 * texture2D(uNoise, vN).g;
#endif
#ifdef DITHER
  // +-half a level of noise before the 8 bit write: dark gradients do not band
  c.rgb += (texture2D(uNoise, vN).rgb - 0.5) / 255.0;
#endif
  gl_FragColor = c;
}
