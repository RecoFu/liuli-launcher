// Background quad: positions (with the perspective w) and uvs are computed on the CPU; this only passes them on.
// With GRAIN the screen position is also turned into the uv of the tiled grain texture.
attribute vec3 aPos;   // x*w', y*w', w'
attribute vec2 aUv;
varying vec2 vUv;
#ifdef GRAIN
uniform vec4 uGrain;   // scale.xy, offset.xy
varying vec2 vG;
#endif
#ifdef BOX
// 4x downsample: four bilinear taps one source pixel off-centre each way, so all 16 source pixels count.
// Offsets are added here (full precision) rather than in the fragment shader.
uniform vec2 uTexel;
varying vec2 vB1;
varying vec2 vB2;
varying vec2 vB3;
#endif

void main() {
#ifdef BOX
  vUv = aUv - uTexel;
  vB1 = aUv + vec2(uTexel.x, -uTexel.y);
  vB2 = aUv + vec2(-uTexel.x, uTexel.y);
  vB3 = aUv + uTexel;
#else
  vUv = aUv;
#endif
#ifdef GRAIN
  vG = (aPos.xy / aPos.z) * uGrain.xy + uGrain.zw;
#endif
  gl_Position = vec4(aPos.xy, 0.0, aPos.z);
}
