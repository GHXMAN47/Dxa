#!/usr/bin/env python3
"""
Kaggle Cloud Worker for AbsentMotion Video Export

This script runs on Kaggle (or any Python 3.8+ environment) to:
1. Download the cloud-worker tarball from GitHub Releases
2. Expose a local HTTP API via Cloudflare tunnel
3. Accept export jobs via PIN-authenticated endpoints
4. Stream progress and return results via chunked uploads

Requirements: Python 3.8+ standard library only (no pip dependencies)
"""

import os
import sys
import json
import time
import uuid
import hashlib
import base64
import shutil
import subprocess
import threading
import http.server
import socketserver
import urllib.request
import urllib.parse
import urllib.error
import ssl
import tempfile
import tarfile
import logging
from pathlib import Path
from typing import Dict, Optional, Any, Tuple
from http import HTTPStatus
from functools import wraps

# ─── Configuration ──────────────────────────────────────────────────────────
DEFAULT_PORT = 8080
DEFAULT_PIN = "0000"  # Change in production!
CHUNK_SIZE = 1024 * 1024  # 1MB chunks for uploads
MAX_JOB_AGE = 3600  # 1 hour
HEARTBEAT_INTERVAL = 30  # seconds
TUNNEL_TIMEOUT = 300  # 5 minutes

# ─── Logging ────────────────────────────────────────────────────────────────
logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
    handlers=[logging.StreamHandler(sys.stdout)]
)
log = logging.getLogger("kaggle-worker")

# ─── Job Storage ────────────────────────────────────────────────────────────
class JobStore:
    def __init__(self):
        self._jobs: Dict[str, Dict] = {}
        self._lock = threading.Lock()

    def create(self, job_id: str, scene_xml: str, output_name: str, settings: dict) -> Dict:
        with self._lock:
            job = {
                "id": job_id,
                "status": "queued",
                "scene_xml": scene_xml,
                "output_name": output_name,
                "settings": settings,
                "progress": 0.0,
                "encoder": None,
                "output_path": None,
                "error": None,
                "created": time.time(),
                "updated": time.time(),
                "chunks": [],
                "chunk_count": 0,
            }
            self._jobs[job_id] = job
            return job

    def get(self, job_id: str) -> Optional[Dict]:
        with self._lock:
            return self._jobs.get(job_id)

    def update(self, job_id: str, **kwargs) -> bool:
        with self._lock:
            if job_id not in self._jobs:
                return False
            self._jobs[job_id].update(kwargs)
            self._jobs[job_id]["updated"] = time.time()
            return True

    def delete(self, job_id: str) -> bool:
        with self._lock:
            if job_id in self._jobs:
                del self._jobs[job_id]
                return True
            return False

    def cleanup_old(self):
        now = time.time()
        with self._lock:
            for job_id, job in list(self._jobs.items()):
                if now - job["created"] > MAX_JOB_AGE:
                    del self._jobs[job_id]

# ─── Cloudflare Tunnel ──────────────────────────────────────────────────────
class CloudflareTunnel:
    def __init__(self, port: int):
        self.port = port
        self.process: Optional[subprocess.Popen] = None
        self.url: Optional[str] = None
        self._thread: Optional[threading.Thread] = None
        self._stop = threading.Event()

    def start(self) -> str:
        """Start cloudflared tunnel and return public URL."""
        # Check if cloudflared is available
        if not shutil.which("cloudflared"):
            raise RuntimeError("cloudflared not found. Install: curl -L https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64 -o /usr/local/bin/cloudflared && chmod +x /usr/local/bin/cloudflared")

        self.process = subprocess.Popen(
            ["cloudflared", "tunnel", "--url", f"http://localhost:{self.port}", "--no-autoupdate"],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )

        # Read output to find the URL
        start_time = time.time()
        while time.time() - start_time < TUNNEL_TIMEOUT:
            line = self.process.stdout.readline()
            if not line:
                break
            log.debug(f"cloudflared: {line.strip()}")
            # Look for the trycloudflare.com URL
            if "https://" in line and "trycloudflare.com" in line:
                import re
                match = re.search(r"(https://[a-zA-Z0-9-]+\.trycloudflare\.com)", line)
                if match:
                    self.url = match.group(1)
                    log.info(f"Cloudflare tunnel established: {self.url}")
                    return self.url

        raise RuntimeError("Failed to establish Cloudflare tunnel")

    def stop(self):
        self._stop.set()
        if self.process:
            self.process.terminate()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.process.kill()
            self.process = None

# ─── Export Runner ──────────────────────────────────────────────────────────
class ExportRunner:
    def __init__(self, worker_dir: Path):
        self.worker_dir = worker_dir
        self.run_script = worker_dir / "run-export.sh"
        self.gpu_script = worker_dir / "run-gpu-info.sh"

    def run_export(self, job: Dict, progress_callback) -> Tuple[bool, Optional[str], Optional[str]]:
        """Run the export and return (success, output_path, error)."""
        job_id = job["id"]
        scene_xml = job["scene_xml"]
        output_name = job["output_name"]
        settings = job["settings"]

        # Write scene XML to temp file
        with tempfile.NamedTemporaryFile(mode="w", suffix=".xml", delete=False) as f:
            f.write(scene_xml)
            scene_file = f.name

        try:
            output_dir = self.worker_dir / "outputs" / job_id
            output_dir.mkdir(parents=True, exist_ok=True)
            output_path = output_dir / output_name

            # Build command
            cmd = [
                str(self.run_script),
                scene_file,
                str(output_path),
            ]

            # Add optional settings
            if settings.get("short_side"):
                cmd.extend(["--short-side", str(settings["short_side"])])
            if settings.get("fps"):
                cmd.extend(["--fps", str(settings["fps"])])
            if settings.get("codec"):
                cmd.extend(["--codec", settings["codec"]])
            if settings.get("quality") is not None:
                cmd.extend(["--quality", str(settings["quality"])])
            if settings.get("container"):
                cmd.extend(["--container", settings["container"]])
            if settings.get("bitrate"):
                cmd.extend(["--bitrate", str(settings["bitrate"])])

            log.info(f"Job {job_id}: Starting export: {' '.join(cmd[:3])} ...")

            # Run export
            process = subprocess.Popen(
                cmd,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                bufsize=1,
                cwd=str(self.worker_dir),
            )

            # Parse stdout for progress
            stdout_lines = []
            stderr_lines = []

            def read_stdout():
                for line in process.stdout:
                    stdout_lines.append(line)
                    line = line.strip()
                    if line.startswith("DXA_PROGRESS "):
                        try:
                            frac = float(line.split()[1])
                            progress_callback(job_id, frac)
                        except (ValueError, IndexError):
                            pass
                    elif line.startswith("DXA_ENCODER "):
                        encoder = line.split(maxsplit=1)[1]
                        progress_callback(job_id, -1, encoder=encoder)
                    elif line.startswith("DXA_DONE "):
                        done_path = line.split(maxsplit=1)[1]
                        progress_callback(job_id, 1.0, done_path=done_path)
                    elif line.startswith("DXA_ERROR "):
                        error = line.split(maxsplit=1)[1]
                        progress_callback(job_id, -1, error=error)

            def read_stderr():
                for line in process.stderr:
                    stderr_lines.append(line)

            stdout_thread = threading.Thread(target=read_stdout)
            stderr_thread = threading.Thread(target=read_stderr)
            stdout_thread.start()
            stderr_thread.start()

            process.wait()
            stdout_thread.join()
            stderr_thread.join()

            if process.returncode == 0:
                # Find output file
                for f in output_dir.iterdir():
                    if f.is_file() and f.name != output_name:
                        continue
                    if f.exists():
                        return True, str(f), None
                return True, str(output_path), None
            else:
                error = "\n".join(stderr_lines[-10:]) if stderr_lines else "Export failed"
                return False, None, error

        finally:
            # Cleanup temp scene file
            try:
                os.unlink(scene_file)
            except OSError:
                pass

    def run_gpu_info(self) -> Tuple[bool, Optional[str], Optional[str]]:
        """Run GPU info probe."""
        try:
            result = subprocess.run(
                [str(self.gpu_script)],
                capture_output=True,
                text=True,
                timeout=30,
                cwd=str(self.worker_dir),
            )
            if result.returncode == 0:
                return True, result.stdout.strip(), None
            else:
                return False, None, result.stderr.strip()
        except subprocess.TimeoutExpired:
            return False, None, "GPU info probe timed out"
        except Exception as e:
            return False, None, str(e)

# ─── HTTP Server ────────────────────────────────────────────────────────────
class WorkerHandler(http.server.BaseHTTPRequestHandler):
    store: JobStore = None
    runner: ExportRunner = None
    pin: str = DEFAULT_PIN

    def do_OPTIONS(self):
        self.send_cors_headers()
        self.send_response(HTTPStatus.NO_CONTENT)
        self.end_headers()

    def send_cors_headers(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, X-PIN")
        self.send_header("Access-Control-Max-Age", "86400")

    def check_pin(self) -> bool:
        provided = self.headers.get("X-PIN", "")
        return provided == self.pin

    def require_pin(self):
        self.send_response(HTTPStatus.UNAUTHORIZED)
        self.send_cors_headers()
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps({"error": "Invalid or missing PIN"}).encode())

    def send_json(self, status: int, data: dict):
        self.send_response(status)
        self.send_cors_headers()
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def parse_json_body(self) -> Optional[dict]:
        content_length = int(self.headers.get("Content-Length", 0))
        if content_length == 0:
            return None
        body = self.rfile.read(content_length)
        try:
            return json.loads(body.decode())
        except json.JSONDecodeError:
            return None

    def do_GET(self):
        if not self.check_pin():
            self.require_pin()
            return

        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path

        if path == "/health":
            self.send_json(HTTPStatus.OK, {"status": "ok", "jobs": len(self.store._jobs)})
        elif path == "/gpu-info":
            success, output, error = self.runner.run_gpu_info()
            if success:
                self.send_json(HTTPStatus.OK, {"gpu_info": output})
            else:
                self.send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": error})
        elif path.startswith("/job/"):
            job_id = path.split("/")[2]
            job = self.store.get(job_id)
            if not job:
                self.send_json(HTTPStatus.NOT_FOUND, {"error": "Job not found"})
                return

            if path.endswith("/status"):
                self.send_json(HTTPStatus.OK, {
                    "id": job["id"],
                    "status": job["status"],
                    "progress": job["progress"],
                    "encoder": job["encoder"],
                    "error": job["error"],
                })
            elif path.endswith("/download"):
                if job["status"] != "done" or not job["output_path"]:
                    self.send_json(HTTPStatus.BAD_REQUEST, {"error": "Job not completed"})
                    return

                # Stream file in chunks
                output_path = Path(job["output_path"])
                if not output_path.exists():
                    self.send_json(HTTPStatus.NOT_FOUND, {"error": "Output file not found"})
                    return

                file_size = output_path.stat().st_size
                self.send_response(HTTPStatus.OK)
                self.send_cors_headers()
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(file_size))
                self.send_header("Content-Disposition", f'attachment; filename="{output_path.name}"')
                self.end_headers()

                with open(output_path, "rb") as f:
                    while True:
                        chunk = f.read(CHUNK_SIZE)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
            else:
                self.send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
        else:
            self.send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})

    def do_POST(self):
        if not self.check_pin():
            self.require_pin()
            return

        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path

        if path == "/job/create":
            data = self.parse_json_body()
            if not data:
                self.send_json(HTTPStatus.BAD_REQUEST, {"error": "Invalid JSON"})
                return

            required = ["scene_xml", "output_name"]
            for field in required:
                if field not in data:
                    self.send_json(HTTPStatus.BAD_REQUEST, {"error": f"Missing field: {field}"})
                    return

            job_id = str(uuid.uuid4())[:8]
            settings = data.get("settings", {})

            job = self.store.create(job_id, data["scene_xml"], data["output_name"], settings)
            self.send_json(HTTPStatus.CREATED, {"job_id": job_id})

        elif path.startswith("/job/") and path.endswith("/start"):
            job_id = path.split("/")[2]
            job = self.store.get(job_id)
            if not job:
                self.send_json(HTTPStatus.NOT_FOUND, {"error": "Job not found"})
                return

            if job["status"] != "queued":
                self.send_json(HTTPStatus.BAD_REQUEST, {"error": f"Job already {job['status']}"})
                return

            self.store.update(job_id, status="running")

            def progress_cb(jid, frac, encoder=None, done_path=None, error=None):
                updates = {"progress": frac}
                if encoder:
                    updates["encoder"] = encoder
                if done_path:
                    updates["status"] = "done"
                    updates["output_path"] = done_path
                if error:
                    updates["status"] = "error"
                    updates["error"] = error
                self.store.update(jid, **updates)

            # Run export in background
            thread = threading.Thread(
                target=self._run_export_thread,
                args=(job_id, progress_cb),
                daemon=True,
            )
            thread.start()

            self.send_json(HTTPStatus.OK, {"job_id": job_id, "status": "running"})

        elif path.startswith("/job/") and path.endswith("/cancel"):
            job_id = path.split("/")[2]
            job = self.store.get(job_id)
            if not job:
                self.send_json(HTTPStatus.NOT_FOUND, {"error": "Job not found"})
                return

            if job["status"] in ("done", "error"):
                self.send_json(HTTPStatus.BAD_REQUEST, {"error": f"Job already {job['status']}"})
                return

            self.store.update(job_id, status="cancelled", error="Cancelled by user")
            self.send_json(HTTPStatus.OK, {"job_id": job_id, "status": "cancelled"})

        else:
            self.send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})

    def _run_export_thread(self, job_id: str, progress_cb):
        job = self.store.get(job_id)
        if not job:
            return

        success, output_path, error = self.runner.run_export(job, progress_cb)

        if success:
            self.store.update(job_id, status="done", output_path=output_path, progress=1.0)
        else:
            self.store.update(job_id, status="error", error=error)

        # Cleanup after delay
        def delayed_cleanup():
            time.sleep(300)  # 5 minutes
            self.store.delete(job_id)

        threading.Thread(target=delayed_cleanup, daemon=True).start()

    def log_message(self, format, *args):
        log.info("%s - %s", self.address_string(), format % args)


class ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


# ─── Main ───────────────────────────────────────────────────────────────────
def download_worker_tarball(version: str, arch: str, dest: Path) -> Path:
    """Download cloud-worker tarball from GitHub Releases."""
    url = f"https://github.com/absentmotion/absentmotion/releases/download/{version}/AbsentMotion-cloud-worker-{version.lstrip('v')}-linux-{arch}.tar.gz"
    log.info(f"Downloading worker from {url}")

    dest.parent.mkdir(parents=True, exist_ok=True)
    urllib.request.urlretrieve(url, dest)
    log.info(f"Downloaded to {dest}")
    return dest


def extract_tarball(tarball: Path, dest: Path) -> Path:
    """Extract tarball and return worker directory."""
    log.info(f"Extracting {tarball} to {dest}")
    with tarfile.open(tarball, "r:gz") as tf:
        tf.extractall(dest)
    worker_dir = dest / "AbsentMotion"
    if not worker_dir.exists():
        raise RuntimeError(f"Worker directory not found at {worker_dir}")
    log.info(f"Worker extracted to {worker_dir}")
    return worker_dir


def get_arch() -> str:
    """Get normalized architecture."""
    arch = os.uname().machine
    if arch in ("x86_64", "amd64"):
        return "x86_64"
    elif arch in ("aarch64", "arm64"):
        return "arm64"
    else:
        raise RuntimeError(f"Unsupported architecture: {arch}")


def main():
    import argparse

    parser = argparse.ArgumentParser(description="Kaggle Cloud Worker for AbsentMotion")
    parser.add_argument("--version", default="latest", help="Worker version (tag) to use")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help="Local HTTP port")
    parser.add_argument("--pin", default=DEFAULT_PIN, help="PIN for API authentication")
    parser.add_argument("--no-tunnel", action="store_true", help="Disable Cloudflare tunnel")
    parser.add_argument("--worker-dir", help="Path to existing worker directory (skip download)")
    parser.add_argument("--cache-dir", default="/tmp/absentmotion-worker", help="Cache directory for downloads")
    args = parser.parse_args()

    # Set PIN
    WorkerHandler.pin = args.pin
    log.info(f"API PIN set to: {args.pin}")

    # Initialize job store
    WorkerHandler.store = JobStore()

    # Setup worker directory
    if args.worker_dir:
        worker_dir = Path(args.worker_dir)
        log.info(f"Using existing worker at {worker_dir}")
    else:
        cache_dir = Path(args.cache_dir)
        arch = get_arch()

        # Resolve version
        if args.version == "latest":
            # Try to fetch latest release tag
            try:
                with urllib.request.urlopen("https://api.github.com/repos/absentmotion/absentmotion/releases/latest") as resp:
                    data = json.load(resp)
                    version = data["tag_name"]
            except Exception as e:
                log.warning(f"Failed to fetch latest release: {e}, using 'main'")
                version = "main"
        else:
            version = args.version

        tarball = cache_dir / f"worker-{version}-{arch}.tar.gz"
        if not tarball.exists():
            download_worker_tarball(version, arch, tarball)

        worker_dir = extract_tarball(tarball, cache_dir / f"worker-{version}-{arch}")

    # Initialize export runner
    WorkerHandler.runner = ExportRunner(worker_dir)

    # Start Cloudflare tunnel
    tunnel = None
    public_url = f"http://localhost:{args.port}"
    if not args.no_tunnel:
        try:
            tunnel = CloudflareTunnel(args.port)
            public_url = tunnel.start()
            log.info(f"Public URL: {public_url}")
        except Exception as e:
            log.warning(f"Failed to start tunnel: {e}. Using local only.")

    # Start HTTP server
    server = ThreadedHTTPServer(("0.0.0.0", args.port), WorkerHandler)
    log.info(f"Starting HTTP server on port {args.port}")
    log.info(f"API endpoints:")
    log.info(f"  POST   {public_url}/job/create     - Create export job")
    log.info(f"  POST   {public_url}/job/<id>/start - Start export job")
    log.info(f"  GET    {public_url}/job/<id>/status - Get job status")
    log.info(f"  GET    {public_url}/job/<id>/download - Download result")
    log.info(f"  POST   {public_url}/job/<id>/cancel - Cancel job")
    log.info(f"  GET    {public_url}/health         - Health check")
    log.info(f"  GET    {public_url}/gpu-info       - GPU info")
    log.info(f"Header: X-PIN: {args.pin}")

    # Start cleanup thread
    def cleanup_loop():
        while True:
            time.sleep(60)
            WorkerHandler.store.cleanup_old()

    threading.Thread(target=cleanup_loop, daemon=True).start()

    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log.info("Shutting down...")
    finally:
        server.shutdown()
        if tunnel:
            tunnel.stop()


if __name__ == "__main__":
    main()