# AbsentMotion Cloud Worker

Free cloud video export using Kaggle's NVIDIA T4 GPUs (or any Linux machine with Python 3.8+).

## Architecture

```
┌─────────────┐     ┌──────────────────┐     ┌─────────────────┐
│   Client    │────▶│  Cloudflare      │────▶│  Kaggle Worker  │
│  (Browser)  │     │  Tunnel (HTTPS)  │     │  (Python stdlib)│
└─────────────┘     └──────────────────┘     └────────┬────────┘
                                                      │
                        ┌─────────────────────────────┘
                        ▼
              ┌─────────────────┐
              │  Cloud Worker   │
              │  Tarball        │
              │  (JRE + native  │
              │   libs + FFmpeg)│
              └─────────────────┘
```

## Quick Start (Kaggle)

1. **Open a new Kaggle Notebook**
   - Go to [kaggle.com/code](https://kaggle.com/code)
   - Click "New Notebook"
   - Enable GPU: Settings → Accelerator → **GPU T4 x2**

2. **Run the worker**
   ```python
   # In a notebook cell
   import urllib.request
   url = "https://raw.githubusercontent.com/absentmotion/absentmotion/main/cloud/kaggle_worker.py"
   urllib.request.urlretrieve(url, "kaggle_worker.py")
   ```

   ```python
   # In another cell - run the worker
   import subprocess, sys
   # Use a secure PIN (change this!)
   subprocess.run([sys.executable, "kaggle_worker.py", "--pin", "your-secret-pin", "--port", "8080"])
   ```

3. **Get the public URL**
   The worker will print a Cloudflare tunnel URL like:
   ```
   Public URL: https://random-name.trycloudflare.com
   ```

4. **Use from your local machine**
   ```bash
   # Export a scene
   curl -X POST "https://random-name.trycloudflare.com/job/create" \
     -H "X-PIN: your-secret-pin" \
     -H "Content-Type: application/json" \
     -d '{
       "scene_xml": "<scene>...</scene>",
       "output_name": "output.mp4",
       "settings": {"short_side": 1080, "fps": 30, "codec": "h264"}
     }'
   ```
   Response: `{"job_id": "abc12345"}`

   ```bash
   # Start the job
   curl -X POST "https://random-name.trycloudflare.com/job/abc12345/start" \
     -H "X-PIN: your-secret-pin"
   ```

   ```bash
   # Poll status
   curl "https://random-name.trycloudflare.com/job/abc12345/status" \
     -H "X-PIN: your-secret-pin"
   ```
   Response: `{"status": "running", "progress": 0.45, "encoder": "h264_nvenc"}`

   ```bash
   # Download result (when status == "done")
   curl "https://random-name.trycloudflare.com/job/abc12345/download" \
     -H "X-PIN: your-secret-pin" \
     -o output.mp4
   ```

## API Reference

### Headers
All requests require: `X-PIN: <your-pin>`

### Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/job/create` | Create export job |
| `POST` | `/job/{id}/start` | Start export job |
| `GET` | `/job/{id}/status` | Get job status & progress |
| `GET` | `/job/{id}/download` | Download result (streaming) |
| `POST` | `/job/{id}/cancel` | Cancel running job |
| `GET` | `/health` | Health check |
| `GET` | `/gpu-info` | GPU availability info |

### Create Job Request
```json
{
  "scene_xml": "<scene>...</scene>",
  "output_name": "output.mp4",
  "settings": {
    "short_side": 1080,      // optional, defaults to scene
    "fps": 30,               // optional, defaults to scene
    "codec": "h264",         // optional: h264, hevc
    "quality": 0.5,          // optional: 0.0-1.0
    "container": "mp4",      // optional: mp4, mkv, webm
    "bitrate": 8000000       // optional, bits/sec
  }
}
```

### Status Response
```json
{
  "id": "abc12345",
  "status": "running",       // queued, running, done, error, cancelled
  "progress": 0.45,          // 0.0-1.0
  "encoder": "h264_nvenc",   // current encoder
  "error": null              // error message if failed
}
```

## Building the Cloud Worker Tarball

The tarball is built automatically via GitHub Actions:

```bash
# Trigger manually
gh workflow run cloud-worker.yml -f version=v1.0.0 -f upload=true
```

Or it builds on every tag push matching `v*`.

### Contents of Tarball
```
AbsentMotion/
├── bin/
│   └── AbsentMotion          # Java launcher
├── lib/
│   ├── app/
│   │   ├── *.jar             # Application jars
│   │   └── resources/
│   │       ├── ffmpeg        # Bundled FFmpeg
│   │       └── ffprobe
│   └── *.so                  # Native libraries (Skia, etc.)
├── effects/                  # Effect definitions
├── fonts/                    # Font files
├── run-export.sh             # Export launcher
└── run-gpu-info.sh           # GPU info launcher
```

### Requirements for CI Build
- Ubuntu 22.04 (glibc 2.35) for Kaggle compatibility
- JDK 21 (Temurin)
- Skia built from source (cached by hash)
- FFmpeg from BtbN releases (cached by version)

## Local Testing

```bash
# Download latest release tarball
wget https://github.com/absentmotion/absentmotion/releases/latest/download/AbsentMotion-cloud-worker-*-linux-x86_64.tar.gz
tar -xzf AbsentMotion-cloud-worker-*.tar.gz
cd AbsentMotion

# Test export
./run-export.sh /path/to/scene.xml output.mp4 --short-side 1080 --fps 30

# Test GPU info
./run-gpu-info.sh
```

## Security Notes

- **Change the default PIN** (`0000`) before exposing publicly
- Cloudflare tunnels are temporary and rotate on restart
- Jobs auto-expire after 1 hour
- Output files are cleaned up 5 minutes after download
- No persistent storage - all data in memory/temp files

## Troubleshooting

### "cloudflared not found"
```bash
# Install cloudflared
curl -L https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64 \
  -o /usr/local/bin/cloudflared
chmod +x /usr/local/bin/cloudflared
```

### "GPU not available"
- Ensure Kaggle notebook has GPU enabled
- Check `nvidia-smi` in a notebook cell
- The worker will fall back to CPU encoding (libx264)

### "Export fails with GLIBC error"
- The CI builds on Ubuntu 22.04 (glibc 2.35)
- Kaggle uses Ubuntu 22.04 base images
- Don't use Ubuntu 24.04+ builds

### Large file downloads
- Uses chunked streaming (1MB chunks)
- No size limits in the worker
- Browser may timeout on very large files (>2GB)

## Environment Variables

| Variable | Default | Description |
|----------|---------|-------------|
| `PORT` | 8080 | HTTP server port |
| `PIN` | 0000 | API authentication PIN |
| `CACHE_DIR` | /tmp/absentmotion-worker | Worker tarball cache |
| `NO_TUNNEL` | false | Disable Cloudflare tunnel |

## License

Part of AbsentMotion - see main repository license.