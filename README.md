*This project has been created as part of the 42 curriculum by mchatzip, gonische.*

## Description

LGTM is a C++ playground that compiles submissions to WebAssembly, executes them
with WASI, and displays their output. Successful runs can be published to IPFS
and viewed through a gateway. Guests and Google users can browse public snippet
history. Grafana provides execution metrics, traces and correlated logs.

The frontend uses Next.js and Monaco; the Spring Boot backend uses Emscripten,
Chicory, PostgreSQL, Keycloak and Kubo. The local observability stack combines
OpenTelemetry Collector, Prometheus, Tempo, Loki and Grafana.

## Instructions

Install Docker with Compose and OpenSSL. From the repository root, run:

```sh
make check   # inspect dependencies without starting services
make         # start the local stack
```

Open [the playground](http://localhost:3000). Google credentials are optional;
without them, choose a guest name. See [Run locally](#run-locally) for host
dependency selection, ports, shutdown, tests and data persistence. The Makefile
currently starts the **local** stack only; the subject's deployment on a VM
and its installation requirements remain to be completed.

## Security
The beauty of WASM/WASI is its capability-based security model. Your implementation
must enforce these restrictions:

- [] No network access (or whitelist only)
- [] No filesystem access (or whitelist only)
- [x] Memory limit (e.g., 10MB)
- [x] Time limit (e.g., 5 seconds)
- [x] Output size limit (e.g., 10kB)

A program that exceeds one of these limits gets `422 Unprocessable Content` with an `application/problem+json` body. Its `code` property is `TIME_LIMIT_EXCEEDED`, `MEMORY_LIMIT_EXCEEDED` or `OUTPUT_LIMIT_EXCEEDED`, and `detail` is a readable message. The output limit applies to stdout and to stderr separately.

Compilation runs in a separate container with no network, a read-only root filesystem, a 1 GiB
container memory limit, and a 60-second default timeout. Linux Landlock confines the compiler's
filesystem access to its toolchain and per-job temporary directory; Landlock ABI 3 or newer is
required, and compilation fails closed if it is unavailable. The compiler can use up to 1 MiB of
captured diagnostics per stream; longer diagnostics are explicitly truncated. Compiler and runtime
errors show captured stdout and stderr separately in the frontend.

## Observability
See [Browsing Grafana](observability/README.md#browsing-grafana) for dashboard,
trace and log navigation. The [observability README](observability/README.md)
also describes the local stack and backend instrumentation.

## Configuration

### Accounts and Google sign-in

The backend uses PostgreSQL for accounts, sessions and snippet history, and Keycloak to federate
Google sign-in. Start the local stack with `./run-local-stack.sh`. It generates and reuses local
database and Keycloak credentials in the ignored `.env.local-stack` file (permissions `0600`).
Creating this file requires OpenSSL. The launcher generates each database password and Keycloak
client secret independently with `openssl rand -hex 32` (32 random bytes, encoded as 64 hex characters).
If the file is deleted, the launcher generates new credentials and resets the local application and
Keycloak databases to match. **This deletes local accounts, sessions and snippet history**; IPFS
data is retained. Back up the credential file and Compose volumes together if that data matters.
Environment variables override the generated values; keep supplying the same overrides on later runs.

The local launcher starts in guest-only mode when Google credentials are absent. To enable
Google sign-in, create a Google OAuth **web application**,
configure its consent screen and test users as necessary, and add this authorized redirect URI:

```
http://localhost:8082/realms/lgtm/broker/google/endpoint
```

Create a Git-ignored `.env.google` in the repository root with `GOOGLE_CLIENT_ID` and
`GOOGLE_CLIENT_SECRET` shell assignments, and restrict it with `chmod 600 .env.google`. The
launcher loads this file automatically and rejects malformed or incomplete credentials before
starting services. Alternatively, export both variables. Set `AUTH_GOOGLE_ENABLED=false` to
start in guest-only mode even if the file exists.
The backend updates the Keycloak Google provider on startup, including when enabling sign-in after
an earlier guest-only run. Never commit credentials or put them in `NEXT_PUBLIC_*` variables.
Google sign-in itself requires access to Google.

Open `http://localhost:3000`. If changing the public frontend or Keycloak URLs, also update the
Google redirect URI to `<AUTH_KEYCLOAK_PUBLIC_URL>/realms/lgtm/broker/google/endpoint`.
The launcher fixes the local Keycloak port at `8082` by default; export `KEYCLOAK_PORT` to change it.
Its public URL defaults to `http://localhost:<KEYCLOAK_PORT>` and can be overridden separately
with `AUTH_KEYCLOAK_PUBLIC_URL`.
Keycloak imports [the realm](infra/keycloak/lgtm-realm.json) only on first initialization of its
database. Existing realms created before provider synchronization must grant the `lgtm-cleaner`
service account the `realm-management` role `manage-identity-providers`; realm-file changes do
not update existing realms. Existing databases and realms must also retain their original
passwords and client secrets: export those values when first switching to this launcher.

Guests choose a validated name or generate a suggestion. Their account expires after two hours
without activity; their unexpired snippets transfer when they sign in with Google. Registered
accounts are deleted after 365 days without signing in; sign-in dates are recorded at most once
per UTC day. Expiration is checked periodically and may be delayed if Keycloak is unavailable.
All snippets are public, including after an account expires; deleted owners become anonymous.
IPFS does not enforce private access. Never publish secrets or sensitive code.

The history page shows owned or all public snippets, with owned entries first in the public view.
It supports date and CID filters, sorting, pagination and loading a snippet into the editor.
Owners can delete their own entries. When no other history entry references the same CID, the
application unpins it from its local IPFS node; other references keep it pinned. Deletion does
not remove copies from other IPFS nodes, and unpinned local data may remain until garbage collection.
Existing compatible IPFS pins are imported anonymously with unknown dates; date filters exclude
them. Import checks the node periodically when history is requested and can take time on a node
with many pins. Shared source and output files are limited to 10 MiB each.

The supplied Keycloak `start-dev` configuration is **local development only**, not a production
deployment. Production needs HTTPS, secure cookies, suitable Keycloak and proxy
configuration, and independently managed secrets. For local backend development, Kubo RPC and
PostgreSQL are published only on host loopback. Kubo RPC is unauthenticated and any local process
can access it; never expose it publicly. Container-mode Kubo RPC remains on the private network.

All service URLs are read server-side at runtime, so the same frontend build can be used in different environments. Next.js loads `app/frontend/.env.local` for local development; see [the frontend example](app/frontend/.env.example). OS environment variables take precedence. `PORT` must be set in the process environment before starting Next.js, not in `.env.local`.

| Variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `3000` | Next.js listening port and launcher host port. |
| `BACKEND_URL` | `http://localhost:8080` | Backend origin used by the server-side API proxy. The launcher uses the backend container's network address for a containerized frontend. |
| `MONACO_VS_URL` | `/monaco/vs` | Browser-accessible base URL for Monaco's `vs` assets. Override with a compatible asset directory if needed. This URL is sent to browsers and must not contain credentials. |
| `AUTH_GOOGLE_ENABLED` | Automatic | Set to `false` to disable Google sign-in locally, even when credentials exist. |
| `IPFS_API_URL` | `http://127.0.0.1:5001` | Kubo RPC origin used by the backend. The launcher uses loopback for a local backend and `http://ipfs:5001` for a containerized backend. Never expose RPC publicly. |
| `IPFS_API_PORT`, `DATABASE_PORT` | `5001`, `5432` | Loopback host ports for Kubo RPC and PostgreSQL when the backend runs locally. |
| `IPFS_API_TIMEOUT` | `10s` | Spring Boot duration allowed for an IPFS upload. |
| `IPFS_GATEWAY_URL` | `http://localhost:8081` | Browser-accessible gateway base URL, used by the backend to build links. For the required deployment, set `http://ipfs.lgtm.local` and route that hostname to the gateway. This URL is sent to browsers. |
| `SERVER_PORT` | `8080` | Spring Boot listening port and launcher host port. Other standard Spring Boot environment variables, such as `SERVER_ADDRESS`, also work. |
| `WASM_EMXX` | `em++` | Emscripten C++ compiler executable or path used only with `--native-compiler`. |
| `WASM_COMPILATION_TIMEOUT` | `60s` | Spring Boot duration for the compiler timeout, e.g. `500ms` or `2m`. Must be at least `1ms`. |
| `WASM_EXECUTION_TIMEOUT` | `5s` | Maximum run time of a submitted program. |
| `WASM_MEMORY_LIMIT` | `10MB` | Maximum WebAssembly memory of a submitted program (code data, stack and heap), rounded down to 64KB. Between `64KB` and `2GB`; very small values leave no room for the C++ standard library. |
| `WASM_OUTPUT_LIMIT` | `10KB` | Maximum size of stdout, and separately of stderr (`1KB` is 1024 bytes). |
| `JAVA_TOOL_OPTIONS` | JVM default locally; `-XX:MaxRAMPercentage=75` in the backend image | JVM options; for example, `-Djava.io.tmpdir=/writable/path` changes where temporary WASM files are created. |
| `KEYCLOAK_PORT` | `8082` | Local browser-facing Keycloak port. |
| `AUTH_FRONTEND_URL` | `http://localhost:3000` | Browser-facing frontend origin used for OAuth redirects. |
| `AUTH_KEYCLOAK_PUBLIC_URL` | `http://localhost:8082` | Browser-facing Keycloak origin. |
| `AUTH_KEYCLOAK_INTERNAL_URL` | `http://keycloak:8080` | Keycloak origin reachable by the backend container. A local backend uses `http://127.0.0.1:<KEYCLOAK_PORT>`. |
| `AUTH_COOKIE_SECURE` | `true` | Requires HTTPS for session cookies. The local launcher defaults it to `false` only for `http://localhost` or `http://127.0.0.1`; an explicit override takes precedence. |
| `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD` | Compose PostgreSQL, user `lgtm`, no default password | Backend PostgreSQL connection. A local backend uses `jdbc:postgresql://127.0.0.1:<DATABASE_PORT>/lgtm`. |

Spring Boot binds `WASM_EMXX` and `WASM_COMPILATION_TIMEOUT` to `wasm.emxx` and `wasm.compilation-timeout`. Do not put secrets in `NEXT_PUBLIC_*` variables or commit them to the repository.

Docker Compose also accepts `IPFS_IMAGE` (default `ipfs/kubo:v0.35.0`), `IPFS_SWARM_PORT` (`4001`), `IPFS_GATEWAY_BIND_ADDRESS` (`127.0.0.1`), `IPFS_GATEWAY_PORT` (`8081`), and `LGTM_DOCKER_NETWORK` (`lgtm-local`). Changing the externally exposed swarm port may require appropriate Kubo announce/NAT configuration for public reachability.

The [root example](.env.example) lists optional environment overrides. Export any overrides before
launching; the launcher discovers Compose's gateway port and network. `BACKEND_DOCKER_PLATFORM`
overrides its backend container platform (default `linux/amd64`). `FRONTEND_ENV_FILE` and
`BACKEND_ENV_FILE` can provide additional container settings; setting it selects the container backend.
Set `PORT` and `SERVER_PORT` in the
launcher environment so host port mappings match.

IPFS upload is enabled by default and can be turned off with the Code sharing toggle before running. The backend accepts `uploadToIpfs=true` or `false` as a query parameter on `/api/code/execute` (omitting it defaults to `true`). When enabled, successful executions are published as pinned IPFS directories containing `main.cpp` and `output.txt`; publishing can make both public. The response contains `output`, `cid`, `gatewayUrl` and `ipfsError`. The Share button copies the link and confirms the copy. When upload is disabled, all three IPFS fields are null; if an upload fails, the output is still returned and `ipfsError` describes the problem.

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

The backend runs locally when JDK 25 or newer and the Maven wrapper are available;
otherwise it runs in a container on the private IPFS network. Compilation uses the isolated
compiler container in both cases; Emscripten is not installed in the backend image. The frontend
runs locally when Node 26 and dependencies are available, or in a container otherwise. Install or
refresh local frontend dependencies with `npm ci --prefix app/frontend` after updating the project.
The first dependency install or container build needs access to its package and image registries;
the browser loads the editor and fonts locally afterward. When only the frontend is containerized,
the local backend listens on all interfaces by default so the container can reach it; use this
development setup only on a trusted machine.

On macOS, `./run-local-stack.sh --native-compiler` explicitly opts into the locally installed
Emscripten compiler instead. It uses `sandbox-exec` to restrict filesystem and network access,
but **cannot enforce a hard compiler memory limit**. Use this weaker mode only for trusted local
development; it requires a local backend, Python, Node.js and Emscripten on the host. Native mode
uses a fresh temporary compiler cache for each compilation, so compilation can be slower.

Docker and Docker Compose are required. The launcher starts Kubo, PostgreSQL, Keycloak and
observability, and enables backend telemetry. Grafana is available at `http://localhost:3300`;
its generated admin password is stored in the ignored `.env.grafana` file. Pressing Ctrl+C
stops the Compose containers without removing them or their data. To stop the infrastructure manually:

```bash
docker compose stop ipfs postgres keycloak keycloak-db
docker compose --env-file .env.grafana -f observability/compose.yaml stop observability
```

By default the gateway listens locally on port 8081; swarm TCP and UDP port 4001 are exposed for peer connectivity. The local-backend Compose override binds Kubo RPC and PostgreSQL to host loopback only; the base Compose configuration does not publish either port.

The account integration tests run only when `ACCOUNT_TEST_DATABASE_URL` points to a dedicated disposable PostgreSQL database. Supply the test database credentials and synthetic Keycloak secrets through the environment; never point them at production data. The optional `IPFS_TEST_API_URL` test publishes synthetic content to a dedicated test node and removes its pin afterward.
Run `bash infra/local-config.test.sh` to test local credential generation and guest-only defaults.
After a frontend production build, run `node --test app/frontend/tests/runtime-config.test.mjs` to verify runtime configuration against local mock services.

### Local evaluation checklist

- Start with `make`; enter a guest name and run the supplied example with code sharing off.
- Run invalid C++ and a program that exceeds a configured execution limit; check the error shown.
- Enable sharing for a successful run, open the returned IPFS gateway link, and inspect public history.
  Public availability from a separate network still requires an independent connectivity check.
- In Grafana, inspect execution counts, the slowest-execution table, a trace and its related logs
  using the [browsing guide](observability/README.md#browsing-grafana).
- Run `make test-local`, `npm --prefix app/frontend run build`, and
  `node --test app/frontend/tests/runtime-config.test.mjs`.

The local checks do not certify the subject's eventual deployment or acceptance on a clean VM.

Backend and frontend CI build on native ARM64 runners and publish `linux/arm64`-only images.
These images are intended for ARM64 deployments, not AMD64 nodes. Existing release images
retain their original architecture until rebuilt using the updated workflows.

On a published release, the backend workflow publishes `ghcr.io/<owner>/lgtm-compiler` for
`linux/amd64` and `linux/arm64` when the compiler Dockerfile, worker, or backend Docker build
ignore file differs from the preceding release tag. The new image receives the release tag and
`latest`; unchanged releases do not receive a new compiler image tag. Manual backend workflow
runs do not publish the compiler image unless `publish_compiler` or `compiler_only` is explicitly
enabled with an existing release tag. `publish_compiler` publishes only when the compiler inputs
changed; `compiler_only` always publishes the compiler and does not publish the backend image.

To recover the missed compiler image for release `0.0.5`, first merge these workflow changes to
`main`, then dispatch a new run (rerunning the old job uses the old workflow):

```bash
gh workflow run ci-backend.yaml --ref main \
  -f release_tag=0.0.5 -f compiler_only=true
```

This may move the compiler `latest` tag back to `0.0.5` if a newer compiler image already exists.

If Docker is stopped, the script starts Docker Desktop or the available Docker runtime. If Docker is missing or cannot be started, the script exits with an error.

## Resources

- [WebAssembly](https://webassembly.org/) and [WASI](https://wasi.dev/)
- [IPFS documentation](https://docs.ipfs.tech/)
- [OpenTelemetry documentation](https://opentelemetry.io/docs/) and
  [Grafana documentation](https://grafana.com/docs/)
- AI assistance was used to research implementation options and assist with implementation,
  tests and documentation.