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
- []  Upload code and output to IPFS
- []  Return results to frontend

## Security
The beauty of WASM/WASI is its capability-based security model. Your implementation
must enforce these restrictions:

- [] No network access (or whitelist only)
- [] No filesystem access (or whitelist only)
- [] Memory limit (e.g., 10MB)
- [] Time limit (e.g., 5 seconds)
- [] Output size limit (e.g., 10kB)

## Observability
TODO

## Frontend configuration

- `BACKEND_URL`: Backend origin used for `/api/code/*` rewrites. Defaults to `http://localhost:8080`.
- `PINATA_JWT`: Optional Pinata JWT used to publish executions to IPFS. When unset, Share creates a link containing the code and output in the URL fragment.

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

If a container is needed and Docker is stopped, the script starts Docker Desktop or the available Docker runtime. If Docker is missing or cannot be started, the script exits with an error.