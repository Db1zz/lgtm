# Local observability

The pinned `grafana/otel-lgtm` image runs Grafana, Loki, Tempo, Prometheus and
the OpenTelemetry Collector in one container. It also includes Pyroscope.
It is for local development and evaluation, not production. The image's
preconfigured data sources connect traces, logs and Prometheus exemplars.
Grafana update checks and the bundled components' anonymous usage reporting are
disabled in the supplied configuration.

The backend Java agent creates HTTP spans and exports telemetry over OTLP/HTTP.
Application instrumentation adds `code.compile`, `code.execute` and, when
sharing is enabled, `ipfs.upload` spans. It counts completed code executions by
`success` or `failure` and records their duration. A successful code execution
whose IPFS upload fails still counts as a successful execution, but its upload
span and request trace are marked as errors. Failed history persistence also
marks the request trace as an error. Rejected requests that never execute code
are not counted. Each operation logs while its span is active, allowing
Grafana's trace-to-logs link to show its events.

Traces identify source by SHA-256 and, after publication, CID. Neither the source
nor program output is deliberately included in telemetry. A hash can still
identify known source code; protect access to Grafana and its data accordingly.

## Local launcher

From the repository root, start the application and observability together:

```sh
./run-local-stack.sh
```

The launcher generates a password in the ignored `.env.grafana` file with
permissions `0600` and reuses it on later runs. Visit `http://localhost:3300`
and sign in as `admin` using the value in that file. Keep the file private and
back it up with the observability volume. Alternatively, set
`GRAFANA_ADMIN_PASSWORD` in the environment on every launch.

Grafana initializes its password only when its data volume is first created.
Changing or deleting the credential file does not reset an existing password;
if reusing a volume created with a different password, keep using that password.
Generating Grafana credentials never resets the application databases.

The launcher enables the Java agent for either backend mode, preserves
`JAVA_TOOL_OPTIONS`, and connects the collector to the backend network. Do not
add the same agent separately in `JAVA_TOOL_OPTIONS`. Local Maven runs download
the agent if necessary; container runs use the agent in the backend image.
The OTLP endpoint defaults to `http://127.0.0.1:4318` for a local backend and
`http://observability:4318` for a container backend. Standard OpenTelemetry
environment variables can override the launcher defaults.
For a container backend, `BACKEND_ENV_FILE` overrides those defaults, and
exported environment variables take precedence over the file.

Grafana and the OTLP/HTTP port are bound to loopback only. Set `GRAFANA_PORT`
or `OTEL_PORT` before launching to change their host ports. Ctrl+C stops the
observability container along with the application, preserving its volume.
To stop it separately, run
`docker compose --env-file .env.grafana -f observability/compose.yaml stop`.
If using an environment-supplied password instead, omit `--env-file` and supply
`GRAFANA_ADMIN_PASSWORD` in the environment.

## Browsing Grafana

1. Start the local stack and open [Grafana](http://localhost:3300). If prompted,
   sign in as `admin` with the password described above. Use your configured
   `GRAFANA_PORT` instead of `3300` if you changed it.
2. Run a snippet in the playground. Turn **Code sharing** off if you do not
   want to publish it to IPFS. Run an invalid snippet to generate a failed
   execution.
3. Open [Code executions](http://localhost:3300/d/lgtm-executions) to see
   success, failure and total counters, or
   [Execution traces](http://localhost:3300/d/lgtm-traces) to inspect durations.
   Use the time selector at the top to change the displayed range; if data has
   just been generated, wait briefly and refresh.
4. On **Execution traces**, click a trace ID in the slow-executions table, or
   click a diamond exemplar on the duration graph and choose **View trace**.
   Exemplars link particular samples to traces; not every graph point has one.
5. In the trace view, select a span such as `code.compile`, `code.execute` or
   `ipfs.upload`, then click **Related logs** to open its logs in Loki. The IPFS
   span is present only when sharing is enabled.

The log link filters by both trace and span ID and extends the selected span's
time range by two seconds on each side to include boundary logs. Logs without
the selected span ID are not included.

## Dashboards and data

The **Code executions** dashboard shows cumulative counts since process start.
The **Execution traces** dashboard shows the maximum duration per interval and
the longest duration in the selected range. Its mean is cumulative since process
start. The table uses an instant TraceQL metrics query to rank execution spans
by duration across the selected range, grouped by trace ID; it does not depend
on the limited trace-search results. A trace with multiple execution spans is
represented by its longest one.
To observe an upload failure, run a snippet with sharing enabled while IPFS is
unavailable.

The supplied data-source provisioning preserves the image's Prometheus, Tempo,
Loki and Pyroscope links and configures span-specific log correlation. Changes
to provisioning require recreating the observability container; its volume
persists separately.

Prometheus retention is limited to 24 hours; other components use image defaults.
The Compose volume is retained when the container stops. This single container
has no high availability and is not intended for public deployment.
