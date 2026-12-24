TODO:

Vmware, debian, minikube

## Links
Debian arm64 image: https://cdimage.debian.org/debian-cd/current/arm64/iso-cd/

## Frontend
- [] A code editor (Monaco, CodeMirror, or similar)
- [] A pre-loaded code example that demonstrates the language’s capabilities
- [] A prominent "Run" button
- [] Visual feedback during execution (loading spinner, progress indicator)
- [] Clear error display when compilation or execution fails
- [] Beautiful output display when execution succeeds
- [] An IPFS link to share the code and its output with the world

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