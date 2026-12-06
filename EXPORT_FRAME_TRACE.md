# Complete Export Frame Trace

## Overview
This document traces the complete path of a single exported frame from Kotlin orchestration through native rendering to encoder submission.

---

## 1. Kotlin Orchestration (VideoExport.kt:177-319)

### `encode()` function
| Line | Operation |
|------|-----------|
| 198 | `encoder.createInputSurface()` - Creates MediaCodec input Surface (zero-copy encoder path) |
| 199 | `encoder.start()` - Starts MediaCodec encoder |
| 210 | `engine.exportSession(xml, smoothing, fps)` - Creates native export session |
| 218-301 | `eachFrame()` loop - Renders each frame sequentially |

### Frame Rendering Paths (lines 249-301)
Three paths selected based on device capabilities:

#### Path A: ImageWriter + HardwareBuffer (API 33+) - lines 263-282
```
264: ImageWriter.Builder(input).setMaxImages(2).setHardwareBufferFormat(RGBA_8888).build()
268: writer.dequeueInputImage()
270: renderInto(buffer, frameTimeMs)  ← Native render to AHardwareBuffer
272: image.timestamp = presentNs
273: writer.queueInputImage(image)
```

#### Path B: EncoderFeed Buffer Queue (legacy) - lines 283-294
```
284: EncoderFeed(input, width, height, turn)
286: feed.ready() → blocks for available buffer
288: renderInto(feed.next, frameTimeMs)  ← Native render to AHardwareBuffer
289: feed.send(presentNs) → queues to encoder
```

#### Path C: Direct Swapchain (zero-copy) - lines 295-300
```
251: attach(input) → engine().attach(surface, forEncoder=true) → creates Vulkan swapchain on encoder surface
297: render(target, frameTimeMs, presentNs) → engine().renderFrame() → direct GPU→encoder
```

---

## 2. EngineThread.kt Export Session (lines 858-929)

### `ExportSession` inner class (lines 858-880)
| Method | Native Call | Line |
|--------|-------------|------|
| `still()` | `engine().still(timeMs, width, height)` | 860 |
| `previewStill()` | `engine().previewStill(timeMs, width, height, accurateBlur)` | 863 |
| `attach()` | `engine().attach(surface, forEncoder=true)` | 865 |
| `detach()` | `engine().detach(target)` | 867 |
| `render()` | `engine().renderFrame(target, timeMs, bg, presentTimeNs)` | 870 |
| `renderInto()` | `engine().renderBuffer(buffer, timeMs, bg)` | 877 |
| `releaseBuffers()` | `engine().releaseBuffers()` | 879 |

### `exportSession()` setup (lines 887-929)
- 892: Parse scene XML on Dispatchers.Default
- 901-902: `media?.pinned = document; media?.prepare(document)` - pins video frames
- 910: `setEngineScene(xml, 0)` - uploads scene to native engine
- 912: `ExportSession(...).block()` - runs render loop

---

## 3. Native Engine Rendering (engine.cpp)

### `renderFrame()` (lines 1327-1347)
```cpp
1327: int EngineImpl::renderFrame(Target* target, double timeMs, uint32_t background, int64_t presentTimeNs) {
1334:     SetCameraView(true);
1335:     return this->frame(target, presentTimeNs, false, [&](SkCanvas* canvas) {
1336:         canvas->clear(background);
1337:         canvas->scale((float)target->width / fScene.width, (float)target->height / fScene.height);
1338:         const LayerEffects fx = this->layerEffects();
1339:         DrawScene(canvas, fScene, timeMs, this->pictures(), &fx);
1340:     });
```

### `renderBuffer()` (lines 1393-1442)
```cpp
1393: int EngineImpl::renderBuffer(AHardwareBuffer* buffer, double timeMs, uint32_t background) {
1399:     SkSurface* surface = this->bufferSurface(buffer);  // Wraps AHardwareBuffer
1403:     SetCameraView(true);
1405:     SkCanvas* canvas = surface->getCanvas();
1408:         canvas->clear(background);
1409:         canvas->scale((float)surface->width() / fScene.width, (float)surface->height() / fScene.height);
1410:         const LayerEffects fx = this->layerEffects();
1411:         const std::function<void()> flush = [this] { this->flushPartial(); };
1412:         SetLayerBreak(&flush);  // ← Partial flush per layer break!
1413:         DrawScene(canvas, fScene, timeMs, this->pictures(), &fx);
1414:         SetLayerBreak(nullptr);
1417:     fGanesh->flushAndSubmit(surface, GrSyncCpu::kYes);  // ← FORCED CPU SYNC
```

### `bufferSurface()` (lines 1349-1391)
- Creates/caches `SkSurface` wrapping `AHardwareBuffer`
- Ganesh path: `SkSurfaces::WrapAndroidHardwareBuffer()`
- Graphite path: `fRecorder->createBackendTexture()` + `SkSurfaces::WrapBackendTexture()`

### `frame()` - Core Rendering Loop (lines 1710-1829)
```cpp
1710: int EngineImpl::frame(Target* target, int64_t presentTimeNs, bool sync, paint) {
1718:     if (this->gl()) return this->glFrame(target, presentTimeNs, sync, paint);  // OpenGL/Ganesh
1721-1796: Vulkan/Graphite path:
1732:         vkAcquireNextImageKHR()  // Acquire swapchain image
1747-1761:     Paint with optional intermediate layer:
1748:         sk_sp<SkSurface> layer = target->encoder || grabbing || fAccurateBlur 
1749:             ? SkSurfaces::RenderTarget(fRecorder.get(), surface->imageInfo()) : nullptr;
1763:         recording = fRecorder->snap();
1786:         fGraphite->insertRecording(info);  // with wait/signal semaphores
1792:         fGraphite->submit(sync ? SyncToCpu::kYes : SyncToCpu::kNo);  // ← FORCED SYNC when sync=true
1815-1824:     vkQueuePresentKHR() with VK_GOOGLE_display_timing
```

### `glFrame()` - OpenGL/Ganesh Path (lines 1834-1871)
```cpp
1835:     eglMakeCurrent(fDisplay, target->eglSurface, target->eglSurface, fContext);
1847:     surface = SkSurfaces::WrapBackendRenderTarget(fGanesh, GL_FBO, ...);
1857:     paint(surface->getCanvas());
1859:     fGanesh->flushAndSubmit(surface, sync ? GrSyncCpu::kYes : GrSyncCpu::kNo);
1862:     eglSwapBuffers(fDisplay, target->eglSurface);
```

---

## 4. Effect Execution (effects.cpp)

### `layerEffects()` (engine.cpp:292-316)
```cpp
306: fx.draw = [this, interactive, proxyScale](canvas, scene, layer, time, area, placed, source, below) {
310:     return fEffects.draw(canvas, scene, layer, time, area, placed, source, below,
311:         grab_callback, upload_callback, 0, mediaId, interactive, proxyScale);
```

### `EffectRuntime::draw()` (effects.h:38-41, effects.cpp)
Main effect rendering entry point. For specific effects:

#### `absent.sglow` (effects.cpp:2383-2426)
```cpp
2384: if (auto* grCtx = GrAsDirectContext(ping->recordingContext())) {
2411:     if (sk_sp<SkImage> glowOut = gl_effects::runSGlow(grCtx, srcImg, gp)) {
2412:         qc->drawImage(glowOut, 0, 0, ..., &copyPaint);  // Copy back to ping-pong surface
```

#### `absent.ssharpen` (effects.cpp:2428-2464)
```cpp
2429: if (auto* grCtx = GrAsDirectContext(ping->recordingContext())) {
2446:     if (sk_sp<SkImage> sharpOut = gl_effects::runSSharpen(grCtx, srcImg, sp)) {
2448:         qc->drawImage(sharpOut, 0, 0, ..., &copyPaint);
```

#### Fallback: SkSL Image Filter Chain (effects.cpp:2466-2496)
- Creates `SkImageFilter` chain via `chain()`
- Renders via `saveLayer()` with image filter

---

## 5. Native GLES Effects (gl_effects.cpp)

### `runSGlow()` (lines 1052-1335) - 7 Compute Passes
| Pass | Shader | Dispatch |
|------|--------|----------|
| 0 | Bright-pass (+ optional 2×2 downsample) | (gw+15)/16 × (gh+15)/16 |
| 1-3 | Horizontal box blur (3 passes, different radii) | gh/32 × 1 |
| 4-6 | Vertical box blur (3 passes) | gw/32 × 1 |
| 7 | Combine (graphics) | 4 vertices |

**Per-frame allocations**: 3 textures (texA, texB, texOut) + FBO

### `runSSharpen()` (lines 1340-1635) - Up to 25 Compute Passes
| Stage | Passes |
|-------|--------|
| Per level (up to 4): Horizontal + Vertical × iters (1-3) | Up to 24 |
| Combine (graphics) | 1 |

**Per-frame allocations**: 2-3 ping-pong textures + 4 level textures + output texture

### Texture Pool (lines 963-997)
- `acquireTextureLocked()` / `releaseTextureLocked()` with LRU pool (max 24 textures)
- Pooled by (width, height, format)

---

## 6. Identified Overhead Sources

| # | Location | Overhead | Impact |
|---|----------|----------|--------|
| 1 | `renderBuffer()`:1417 | `GrSyncCpu::kYes` forces CPU wait after every frame | ~2-5ms/frame |
| 2 | `frame()`:1792 | `SyncToCpu::kYes` for encoder frames | ~2-5ms/frame |
| 3 | `frame()`:1748 | Intermediate `SkSurface` allocation when `target->encoder` | GPU memory + submit overhead |
| 4 | `renderBuffer()`:1411-1412 | `SetLayerBreak(&flushPartial)` per layer | Multiple GPU submits/frame |
| 5 | `frame()`:1815-1824 | `vkQueuePresentKHR` with display timing for encoder | Unnecessary presentation overhead |
| 6 | `bufferSurface()`:1349-1391 | New SkSurface wrapper per AHardwareBuffer | CPU allocation + GPU resource create |
| 7 | `gl_effects`:1124-1133 | Texture allocation per effect per frame (pool helps but churn exists) | GPU memory pressure |
| 8 | `renderFrame()`:1334, `renderBuffer()`:1403 | `SetCameraView(true)` every frame | Redundant state setup |
| 9 | `frame()`:1747 | `fEffects.grabs(fScene.layers)` every frame | Scene traversal |
| 10 | No pipelining | Each frame waits for previous `submit(SyncToCpu::kYes)` | Serializes CPU-GPU |

---

## 7. Optimization Opportunities (Quality-Preserving)

1. **Remove forced CPU sync for export frames**
   - `renderBuffer()`: Use `GrSyncCpu::kNo`
   - `frame()`: Pass `sync=false` for encoder targets
   - Only sync at export end

2. **Eliminate intermediate surface for encoder**
   - In `frame()`: Skip `SkSurfaces::RenderTarget` when `target->encoder && !grabbing`
   - Encoder path doesn't need grab/readback

3. **Disable partial flushes during export**
   - `renderBuffer()`: Don't call `SetLayerBreak(&flushPartial)` for export
   - Single `flushAndSubmit` per frame

4. **Reuse SkSurface wrappers for encoder buffers**
   - `bufferSurface()`: Already caches by buffer ID - verify reuse works

5. **Skip presentation timing for encoder**
   - `frame()`: Don't use `VK_GOOGLE_display_timing` when `target->encoder`
   - Just `vkQueuePresentKHR` without timing extension

6. **Pre-warm effect texture pools**
   - On export start, allocate expected texture sizes for glow/sharpen

7. **Batch frame submissions**
   - Submit N frames before waiting (requires encoder buffer queue depth ≥ N)

8. **Cache `grabs()` result**
   - Compute once per scene, not per frame