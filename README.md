TODO:

Vmware, debian, minikube

## Links
Debian arm64 image: https://cdimage.debian.org/debian-cd/current/arm64/iso-cd/

## Frontend
- [x] A code editor (Monaco, CodeMirror, or similar)
- [x] A pre-loaded code example that demonstrates the language’s capabilities
- [x] A prominent "Run" button
- [x] Visual feedback during execution (loading spinner, progress indicator)
- [x] Clear error display when compilation or execution fails
- [x] Beautiful output display when execution succeeds
- [x] An IPFS link to share the code and its output with the world

## Backend
- []  Receive code via API
- []  Compile code to WebAssembly (WASM)
- []  Execute WASM in a WASI runtime
- []  Capture execution output
- [x] Upload code and output to IPFS (via the frontend's server-side API)
- []  Return results to frontend

## Security
The beauty of WASM/WASI is its capability-based security model. Your implementation
must enforce these restrictions:

- [] No network access (or whitelist only)
- [] No filesystem access (or whitelist only)
- [x] Memory limit (e.g., 10MB)
- [x] Time limit (e.g., 5 seconds)
- [x] Output size limit (e.g., 10kB)

A program that exceeds one of these limits gets `422 Unprocessable Content` with an `application/problem+json` body. Its `code` property is `TIME_LIMIT_EXCEEDED`, `MEMORY_LIMIT_EXCEEDED` or `OUTPUT_LIMIT_EXCEEDED`, and `detail` is a readable message. The output limit applies to stdout and to stderr separately.

## Observability
TODO

## Configuration

All service URLs are read server-side at runtime, so the same frontend build can be used in different environments. Next.js loads `app/frontend/.env.local` for local development; see [the frontend example](app/frontend/.env.example). OS environment variables take precedence. `PORT` must be set in the process environment before starting Next.js, not in `.env.local`.

| Variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `3000` | Next.js listening port and launcher host port. |
| `BACKEND_URL` | `http://localhost:8080` | Backend origin or base URL used by the server-side `/api/code/*` proxy. The launcher defaults to `http://host.docker.internal:<SERVER_PORT>` for a containerized frontend. |
| `KUBO_API_URL` | `http://127.0.0.1:5001` | Server-side Kubo RPC origin. The launcher uses `http://ipfs:5001` for a containerized frontend. Never expose RPC publicly. |
| `KUBO_API_TIMEOUT_MS` | `30000` | IPFS upload timeout in milliseconds, a positive integer. |
| `IPFS_GATEWAY_URL` | `http://localhost:8081` | Browser-accessible gateway base URL. For the required deployment, set `http://ipfs.lgtm.local` and route that hostname to the gateway. This URL is sent to browsers. |
| `MONACO_VS_URL` | `https://cdn.jsdelivr.net/npm/monaco-editor@0.55.1/min/vs` | Browser-accessible base URL for Monaco's `vs` assets. Set it to an internally hosted, compatible Monaco asset directory for offline environments. This URL is sent to browsers and must not contain credentials. |
| `SERVER_PORT` | `8080` | Spring Boot listening port and launcher host port. Other standard Spring Boot environment variables, such as `SERVER_ADDRESS`, also work. |
| `WASM_EMXX` | `em++` locally; Emscripten image path in the backend container | Emscripten C++ compiler executable or path. Paths supplied for containers must exist inside the container. |
| `WASM_COMPILATION_TIMEOUT` | `60s` | Spring Boot duration for the compiler timeout, e.g. `500ms` or `2m`. Must be at least `1ms`. |
| `WASM_EXECUTION_TIMEOUT` | `5s` | Maximum run time of a submitted program. |
| `WASM_MEMORY_LIMIT` | `10MB` | Maximum WebAssembly memory of a submitted program (code data, stack and heap), rounded down to 64KB. Between `64KB` and `2GB`; very small values leave no room for the C++ standard library. |
| `WASM_OUTPUT_LIMIT` | `10KB` | Maximum size of stdout, and separately of stderr (`1KB` is 1024 bytes). |
| `JAVA_TOOL_OPTIONS` | JVM default locally; `-XX:MaxRAMPercentage=75` in the backend image | JVM options; for example, `-Djava.io.tmpdir=/writable/path` changes where temporary WASM files are created. |

Spring Boot binds `WASM_EMXX` and `WASM_COMPILATION_TIMEOUT` to `wasm.emxx` and `wasm.compilation-timeout`. No service credentials are currently required; do not put secrets in `NEXT_PUBLIC_*` variables or commit them to the repository.

Docker Compose also accepts `IPFS_IMAGE` (default `ipfs/kubo:v0.35.0`), `IPFS_SWARM_PORT` (`4001`), `IPFS_RPC_BIND_ADDRESS` (`127.0.0.1`), `IPFS_RPC_PORT` (`5001`), `IPFS_GATEWAY_BIND_ADDRESS` (`127.0.0.1`), `IPFS_GATEWAY_PORT` (`8081`), and `LGTM_DOCKER_NETWORK` (`lgtm-local`). These are host-side settings; internal container ports remain unchanged. Changing the externally exposed swarm port may require appropriate Kubo announce/NAT configuration for public reachability.

For the launcher, copy the [root example](.env.example) to `.env` and export its values in your shell before starting:

```bash
set -a
source .env
set +a
```

Compose reads the root `.env` itself, but Spring Boot and the launcher do not. The launcher discovers Compose's actual RPC and gateway ports and network. `BACKEND_DOCKER_PLATFORM` overrides its backend container platform (default `linux/amd64`). When a frontend or backend runs in a container, `FRONTEND_ENV_FILE` or `BACKEND_ENV_FILE` may point to a Docker-compatible env file for additional settings. The launcher forwards the listed frontend variables and `WASM_EMXX`, `WASM_COMPILATION_TIMEOUT`, `WASM_EXECUTION_TIMEOUT`, `WASM_MEMORY_LIMIT`, `WASM_OUTPUT_LIMIT`, `SERVER_ADDRESS`, `SPRING_PROFILES_ACTIVE`, `JAVA_TOOL_OPTIONS`, and `EM_CACHE` from the shell; use the corresponding env file for other container settings. These explicitly exported variables take precedence over env-file values. Set `PORT` and `SERVER_PORT` in the launcher environment rather than only in these files so the host port mappings match.

Successful executions are automatically published as a pinned IPFS directory containing `main.cpp` and `output.txt`. The link below the output points to that directory; the Share button copies it. Publishing can make code and output public. If IPFS is unavailable, the output remains visible and the publishing error is shown instead of a non-IPFS fallback.

The Kubo repository is stored in the Compose `ipfs-data` volume. Pinning keeps content on this node but does not guarantee permanent availability: the node must remain online and reachable, or another node must pin the content. Verify public availability on another device or network through a public gateway using the same CID. NAT, firewall settings, or Docker networking can prevent peer connectivity.

## Run locally

Use the dependency-aware launcher from the repository root:

```bash
./run-local-stack.sh
```

To evaluate dependencies and show exactly why components would run locally or in containers without starting anything:

```bash
./run-local-stack.sh --check
```

The script runs the frontend and backend locally when Java 25, Node 26, dependencies, and Emscripten are available. It uses containers for either component that cannot run locally.

Docker and Docker Compose are required for IPFS. The launcher starts Kubo with `docker compose up -d ipfs`; it leaves Kubo running on exit so pinned content stays available. To start or stop it separately:

```bash
docker compose up -d ipfs
docker compose stop ipfs
```

By default the gateway listens locally on port 8081 and the RPC API on loopback port 5001; swarm TCP and UDP port 4001 are exposed for peer connectivity. For a containerized frontend started outside the launcher, connect it to the Compose network and set `KUBO_API_URL=http://ipfs:5001` and `BACKEND_URL` to an address reachable from the container.

With the frontend and Kubo running, `node --test app/frontend/tests/ipfs.test.mjs` verifies an upload using synthetic public test content and removes its pin afterward.
After a frontend production build, run `node --test app/frontend/tests/runtime-config.test.mjs` to verify runtime configuration against local mock services.

If Docker is stopped, the script starts Docker Desktop or the available Docker runtime. If Docker is missing or cannot be started, the script exits with an error.