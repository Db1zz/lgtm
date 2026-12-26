#!/usr/bin/env python3
import json
import ctypes
import os
from pathlib import Path
import resource
import shutil
import signal
import subprocess
import sys
import time


JOBS = Path("/jobs")
MAX_DIAGNOSTIC_BYTES = 1024 * 1024
MAX_FILE_BYTES = 32 * 1024 * 1024
LANDLOCK_CREATE_RULESET = 444
LANDLOCK_ADD_RULE = 445
LANDLOCK_RESTRICT_SELF = 446
READ = (1 << 0) | (1 << 2) | (1 << 3)
WRITE = sum(1 << bit for bit in (1, 4, 5, 6, 7, 8, 9, 10, 11, 12))


class Ruleset(ctypes.Structure):
    _fields_ = [("handled_access_fs", ctypes.c_uint64)]


class PathBeneath(ctypes.Structure):
    _fields_ = [("allowed_access", ctypes.c_uint64), ("parent_fd", ctypes.c_int)]


libc = ctypes.CDLL(None, use_errno=True)


def syscall(number, *args):
    result = libc.syscall(number, *args)
    if result < 0:
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error))
    return result


def restrict_filesystem(working_directory):
    abi = syscall(LANDLOCK_CREATE_RULESET, 0, 0, 1)
    access = READ | WRITE
    if abi >= 2:
        access |= 1 << 13
    if abi >= 3:
        access |= 1 << 14
    ruleset = Ruleset(access)
    ruleset_fd = syscall(LANDLOCK_CREATE_RULESET, ctypes.byref(ruleset), ctypes.sizeof(ruleset), 0)
    try:
        def allow(path, permissions):
            if not path.exists():
                return
            fd = os.open(path, os.O_PATH | os.O_CLOEXEC)
            try:
                # Directory access flags are invalid for regular files.
                if not path.is_dir():
                    permissions &= (1 << 0) | (1 << 1) | (1 << 2) | (1 << 14)
                rule = PathBeneath(permissions, fd)
                syscall(LANDLOCK_ADD_RULE, ruleset_fd, 1, ctypes.byref(rule), 0)
            finally:
                os.close(fd)

        for path in ("/emsdk", "/usr", "/bin", "/lib", "/lib64", "/etc/ld.so.cache", "/dev/urandom"):
            allow(Path(path), READ)
        allow(Path("/dev/null"), READ | (1 << 1))
        allow(working_directory, access)
        if libc.prctl(38, 1, 0, 0, 0) != 0:
            raise OSError(ctypes.get_errno(), "Could not enable no-new-privileges")
        syscall(LANDLOCK_RESTRICT_SELF, ruleset_fd, 0)
    finally:
        os.close(ruleset_fd)


def compiler_limits(working_directory):
    os.setsid()
    resource.setrlimit(resource.RLIMIT_FSIZE, (MAX_FILE_BYTES, MAX_FILE_BYTES))
    restrict_filesystem(working_directory)


def read_diagnostic(path):
    with path.open("rb") as stream:
        content = stream.read(MAX_DIAGNOSTIC_BYTES + 1)
    truncated = len(content) > MAX_DIAGNOSTIC_BYTES
    result = content[:MAX_DIAGNOSTIC_BYTES].decode("utf-8", errors="replace")
    return result + ("\n[Compiler output truncated.]" if truncated else "")


def process_job(job):
    request = json.loads((job / "request.json").read_text(encoding="utf-8"))
    pages = request["memoryPages"]
    if not isinstance(pages, int) or isinstance(pages, bool) or not 1 <= pages <= 32768:
        raise ValueError("Invalid WASM memory limit.")
    timeout_millis = request["timeoutMillis"]
    if not isinstance(timeout_millis, int) or isinstance(timeout_millis, bool) or timeout_millis < 1:
        raise ValueError("Invalid compiler timeout.")

    working_directory = Path("/tmp") / job.name
    working_directory.mkdir()
    shutil.copytree("/opt/compiler-cache", working_directory / "cache",
                    ignore=shutil.ignore_patterns("node_compile_cache"))
    output = working_directory / "result.wasm"
    command = [
        "/emsdk/upstream/emscripten/em++", "-O2", "-sSTANDALONE_WASM=1",
        f"-sINITIAL_MEMORY={pages * 65536}", "-sALLOW_MEMORY_GROWTH=1",
        "-x", "c++", "-o", str(output), "-",
    ]
    environment = {
        "PATH": "/usr/local/bin:/usr/bin:/bin",
        "HOME": str(working_directory),
        "TMPDIR": str(working_directory),
        "EM_CACHE": str(working_directory / "cache"),
        "EM_CONFIG": "/emsdk/.emscripten",
        "OPENSSL_CONF": "/dev/null",
    }
    with (job / "input.cpp").open("rb") as source, \
            (job / "stdout").open("wb") as stdout, (job / "stderr").open("wb") as stderr:
        process = subprocess.Popen(command, stdin=source, stdout=stdout, stderr=stderr,
                                   env=environment, preexec_fn=lambda: compiler_limits(working_directory))
        try:
            returncode = process.wait(timeout=timeout_millis / 1000)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait()
            returncode = None

    if returncode == 0:
        shutil.copyfile(output, job / "result.wasm")
    shutil.rmtree(working_directory)
    result = {
        "status": "timeout" if returncode is None else "ok" if returncode == 0 else "error",
        "stdout": read_diagnostic(job / "stdout"),
        "stderr": read_diagnostic(job / "stderr"),
    }
    temporary = job / "response.tmp"
    temporary.write_text(json.dumps(result), encoding="utf-8")
    temporary.replace(job / "response.json")


def main():
    if not JOBS.is_dir():
        raise RuntimeError("Compiler job directory is unavailable.")
    if os.getuid() == 0:
        raise RuntimeError("Compiler sandbox must not run as root.")
    if syscall(LANDLOCK_CREATE_RULESET, 0, 0, 1) < 3:
        raise RuntimeError("Compiler sandbox requires Landlock ABI 3 or newer.")
    (JOBS / ".worker-ready").touch()
    while True:
        for job in sorted(JOBS.glob("job-*")):
            if not (job / "ready").is_file() or (job / "response.json").exists():
                continue
            try:
                process_job(job)
            except Exception as error:
                print(f"Compiler worker failed: {error}", file=sys.stderr, flush=True)
                try:
                    work = Path("/tmp") / job.name
                    if work.exists():
                        shutil.rmtree(work)
                except OSError as cleanup_error:
                    print(f"Could not clean compiler temporary files: {cleanup_error}", file=sys.stderr, flush=True)
                try:
                    temporary = job / "response.tmp"
                    temporary.write_text(json.dumps({"status": "worker-error", "stdout": "", "stderr": str(error)}),
                                         encoding="utf-8")
                    temporary.replace(job / "response.json")
                except OSError as write_error:
                    print(f"Could not report compiler worker failure: {write_error}", file=sys.stderr, flush=True)
        time.sleep(0.1)


if __name__ == "__main__":
    main()
