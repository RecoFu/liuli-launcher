// Background quad: positions (with the perspective w) and uvs are computed on the CPU; this only passes them on.
// With GRAIN the screen position is also turned into the uv of the tiled grain texture.
attribute vec3 aPos;   // x*w', y*w', w'
attribute vec2 aUv;
varying vec2 vUv;
#ifdef GRAIN
uniform vec4 uGrain;   // scale.xy, offset.xy
varying vec2 vG;
#endif

void main() {
  vUv = aUv;
#ifdef GRAIN
  vG = (aPos.xy / aPos.z) * uGrain.xy + uGrain.zw;
#endif
  gl_Position = vec4(aPos.xy, 0.0, aPos.z);
}
