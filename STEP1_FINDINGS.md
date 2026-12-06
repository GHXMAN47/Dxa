# STEP 1 Findings: Codebase Inspection for 3 Playback Bugs

## Bug 1: Preview freeze during playback
## Bug 2: Black frames during playback
## Bug 3: Drag lag from interactivePreview flipping during timeline scrub

---

### Q1: Layer render cache key - does it include proxy scale and effective render size?

**YES.** In `effects.cpp` lines 2627-2636:

```cpp
const EffectCacheKey key{
    reinterpret_cast<uintptr_t>(canvas->recordingContext()),
    layer.id,
    pw,           // scaled width (proxy resolution)
    ph,           // scaled height (proxy resolution)
    mediaId,
    hash,         // includes bounds, matrix, effects, etc.
    timedMs,
    evalScale,    // proxy scale (0.25..1.0)
};
```

The cache key **includes both proxy scale (`evalScale`) and effective render size (`pw`, `ph`)**. The hash also includes all effect parameters, layer bounds, and transform matrix.

---

### Q2: Proxied layer surface drawing - scales to full dest rect or 1:1?

**Scales to full dest rect (upscales proxy result to fill layer bounds).**

Two code paths:

**A. Ping-pong path** (effects.cpp lines 2487-2495):
```cpp
if (sk_sp<SkImage> finalImg = ping->makeImageSnapshot()) {
    SkPaint outPaint;
    if (lift >= 0) outPaint.setBlendMode(masked && !spill ? SkBlendMode::kSrcOver : SkBlendMode::kSrc);
    canvas->save();
    canvas->concat(fromDevice);  // map back to device space
    canvas->drawImageRect(finalImg, 
                          SkRect::MakeWH((float)pw, (float)ph),  // source: proxy res
                          SkRect::Make(taken),                    // dest: full device bounds
                          SkSamplingOptions(SkFilterMode::kLinear), 
                          &outPaint, 
                          SkCanvas::kFast_SrcRectConstraint);
    canvas->restore();
    return true;
}
```

**B. Cache path** (effects.cpp lines 2648-2650):
```cpp
canvas->drawImageRect(cached, 
                      SkRect::MakeWH((float)pw, (float)ph),  // source: cached proxy res
                      layerBounds,                            // dest: full layer bounds
                      SkSamplingOptions(SkFilterMode::kLinear), 
                      nullptr, 
                      SkCanvas::kFast_SrcRectConstraint);
```

Both paths **upscale the proxy-resolution result to fill the full destination rectangle**.

---

### Q3: Surface pool lookup - can different size/old proxy be reused without clear?

**NO surface pool exists.** Surfaces are created on-demand:

- `canvas->makeSurface(surfInfo)` — effects.cpp:2325, 2326 (ping-pong)
- `SkSurfaces::RenderTarget(context, kYes, info)` — effects.cpp:2654 (cache miss)
- `SkSurfaces::Raster(info)` — fallback

Each call allocates a **new surface**. There is no pooling/reuse mechanism for render targets of different sizes. The `fBufferSurfaces` map in engine.cpp is **only for AHardwareBuffer wrapping** (encoder), not general render targets.

**Implication:** Proxy scale changes (0.25 ↔ 1.0) cause new surface allocations every frame. Old surfaces are abandoned (GC'd by Skia).

---

### Q4: Proxy change behavior (1.00↔0.25: cached result/snapshot reuse?)

**NO reuse.** When proxy scale changes:

1. **Cache key changes** — `evalScale`, `pw`, `ph` all differ → cache miss
2. **Ping-pong surfaces recreated** — new `downScale` → new `pw`, `ph` → new surfaces
3. **No upscaling of previous proxy frame** — no mechanism to reuse/upscale last proxy render

The cache lookup (effects.cpp:2640-2646) will miss because `key != cached.key`.

---

### Q5: Where interactivePreview/fInteractivePreview set false during drag/scrub (Kotlin & C++)?

**Kotlin (EngineThread.kt):**

```kotlin
// Line 706-708: renderNow()
val interactive = playing || scrubbing
val proxyScale = if (interactive) v.scale else 1.0f
native.setInteractivePreview(interactive)

// Lines 95-104: settleScrubRender (runs 100ms after last input)
private val settleScrubRender = Runnable {
    if (scrubbing) {
        scrubbing = false
        // ...
        requestRender()
    }
}

// Lines 106-116: markInteractiveInput() called on touch/drag
private fun markInteractiveInput() {
    if (playing) return
    val rapid = now - lastInteractiveInputMs in 1L..160L
    lastInteractiveInputMs = now
    if (rapid) {
        scrubbing = true
        handler.removeCallbacks(settleScrubRender)
        handler.postDelayed(settleScrubRender, 100L)
    }
}
```

**C++ (engine.cpp):**

```cpp
// Line 228: JNI setter
void setInteractivePreview(bool active) override { fActivePreview = active; }

// Lines 1311-1317: renderScene()
fInteractivePreview = fActivePreview;  // true during play/scrub
const LayerEffects fx = this->layerEffects();  // captures interactive + proxyScale
RenderPreview(...);
fInteractivePreview = false;  // reset after frame
```

**The flipping pattern:** During rapid timeline scrub:
1. Touch → `markInteractiveInput()` → `scrubbing = true` → `interactive = true` → `proxyScale = 0.25`
2. 100ms later → `settleScrubRender` → `scrubbing = false` → `interactive = false` → `proxyScale = 1.0`
3. Next touch → `scrubbing = true` again...

This causes **proxy scale to toggle 0.25 ↔ 1.0 every ~100-160ms**, invalidating caches, reallocating surfaces, and causing drag lag (Bug 3).

---

### Q6: Blocking waits between frames (glFinish, fence waits, flushAndSubmit with sync, readback)

| Location | Call | Sync Mode | Purpose |
|----------|------|-----------|---------|
| `encoder_copy.cpp:170` | `glFinish()` | Full GPU sync | Export only |
| `interpolation.cpp:318,383` | `flushAndSubmit(GrSyncCpu::kYes)` | Blocking | Video frame interpolation |
| `engine.cpp:685` | `flushAndSubmit(GrSyncCpu::kYes)` | Blocking | Init/frame setup |
| `engine.cpp:1013` | `flushAndSubmit(surface, GrSyncCpu::kYes)` | Blocking | Frame present |
| `engine.cpp:1418` | `flushAndSubmit(surface, GrSyncCpu::kYes)` | Blocking | Buffer export |
| `engine.cpp:1656` | `surface->readPixels()` | **Blocking GPU→CPU** | Grab/previewStill |
| `engine.cpp:1860` | `flushAndSubmit(surface, sync?kYes:kNo)` | Conditional | Frame submit |
| `effects.cpp:2109` | `surface->readPixels()` | **Blocking GPU→CPU** | 3D effects capture |
| `gl_effects.cpp:1165,1472` | `flushAndSubmit(GrSyncCpu::kNo)` | Non-blocking | sglow/ssharken |
| `effects.cpp:2477-2479` | `grCtx->flush()` | Periodic (every 3 passes) | Ping-pong intermediate |

**During preview playback:** The `frame()` function (called by `renderScene`) likely ends with a blocking `flushAndSubmit(GrSyncCpu::kYes)` to present. The ping-pong path does periodic non-blocking `flush()` every 3 passes.

---

## Root Cause Hypotheses

### Bug 1: Preview freeze during playback
- **Likely cause:** Blocking `flushAndSubmit(GrSyncCpu::kYes)` or `readPixels()` in the render path stalls the GPU pipeline, causing frame drops that appear as "freeze"
- **Contributing:** Proxy scale toggling (Q5) causes cache thrashing + surface reallocation, increasing frame time

### Bug 2: Black frames during playback
- **Likely cause:** Ping-pong surface initialization failure (effects.cpp:2336-2357) — if `initOk = false`, the ping-pong path aborts and falls through to non-proxied path, but may leave canvas in inconsistent state
- **Alternative:** `drawImageRect` with `kFast_SrcRectConstraint` when source rect doesn't match — Skia may skip drawing

### Bug 3: Drag lag from interactivePreview flipping
- **Confirmed cause:** `scrubbing` toggles true/false every 100-160ms (Q5) → `proxyScale` toggles 0.25↔1.0 → cache invalidation + surface reallocation + full re-render each flip
- **Fix:** Debounce `interactivePreview` / `proxyScale` changes; keep proxy active during drag session
