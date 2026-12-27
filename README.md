# Request Tracker

A small support-request tracker. Requesters file requests; support staff triage, assign and resolve them.

Built with Java 21, Spring Boot, PostgreSQL, React and TypeScript. It started as a way to learn how a real project is built and shipped, so it also includes the deployment side: Docker, Helm, Prometheus/Grafana and canary releases on a local Kubernetes cluster.

![The dashboard signed in as a support user, with request counts, the request queue and the create form](docs/images/dashboard.png)

The screenshot uses made-up example data.

## Live demo

<https://request-tracker-iota.vercel.app>

Click **Try as requester** or **Try as support** on the sign-in page.

Everyone shares the same data. If the last reset was over an hour ago when someone opens the page or the app starts, the app puts the data back to a small sample set. The reset doesn't run on a timer, so an idle demo isn't reset until then. The demo runs on free plans and shuts down when idle, so after a quiet spell the sign-in page has to wait some seconds for the backend to start.

## What it does

- Create, edit, search and filter requests, with status (New, In progress, Resolved) and priority. Each one is a short row in the queue that opens in place. The queue updates itself every 30 seconds, and waits while a request is open.
- Two roles. Requesters see only their own requests. Support sees everything, manages the staff list and accounts, and assigns work.
- Comments on each request, and a history of every change.
- Cursor pagination for requests, comments, history, staff and accounts.
- Session login with CSRF protection.

## Respond-by times and email

A new request has a respond-by time: 6 hours for High, 24 for Medium, 72 for Low. If support hasn't commented on it or moved it out of New by then, its priority goes up a step and the clock restarts. An overdue High request is marked urgent and moves to the top of the queue. The requester or support can reopen a resolved request, which makes it new again and restarts the clock. Requesters with an email address get mail when support comments or changes the status.

The hard parts:

- **Several backends.** Each one runs the escalation job and the mail sender. They lock rows with `FOR UPDATE SKIP LOCKED`, so they share the work without a leader.
- **Not losing mail.** The email is written to an outbox table in the same transaction as the change, and sent afterwards with retries.
- **At-least-once.** A backend that stops right after the mail server accepted an email sends it again.
- **Rolling updates.** Old backends keep writing while new ones start, so database triggers fill and clear the new columns for them.

More in [email notifications](docs/email.md), [request history](docs/staff-management.md#history) and the [decision record](docs/decisions/0002-background-job-and-email-outbox.md).

## Running it

You need Java 21, Node.js 24 and Docker. The Maven wrapper is included.

Start PostgreSQL and the backend:

```sh
docker compose up --build -d --wait
```

Compose can finish while the API is still starting. Wait for [API readiness](http://localhost:8080/actuator/health/readiness) to return HTTP 200 before using the frontend.

To run the backend from source instead, start only the database and use `SESSION_COOKIE_SECURE=false` for plain HTTP:

```sh
docker compose up -d --wait postgres
SESSION_COOKIE_SECURE=false ./mvnw spring-boot:run
```

Then start the frontend:

```sh
cd frontend
npm ci
npm run dev
```

Open `http://127.0.0.1:5173`. A local setup has no default login; [create the first support account](docs/authentication.md#creating-accounts) from the command line, then manage the rest from the dashboard.

On Windows PowerShell use `.\mvnw.cmd` and `$env:SESSION_COOKIE_SECURE = "false"`.

## Tests

```sh
./mvnw verify                 # backend; needs a disposable PostgreSQL, see below
node e2e/run.mjs              # browser tests in a throwaway Docker stack
pip install -r preview-controller/requirements.txt -c preview-controller/constraints.txt
python -m unittest discover -s preview-controller -p 'test_*.py'
```

Backend tests read `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD`. Point them at a separate database, never your development one. GitHub Actions runs the backend, frontend, browser, container, Helm, Prometheus rule and preview controller checks.

## Project layout

| Path | Contents |
| --- | --- |
| `src/` | Spring Boot backend (modular monolith, plain JDBC, Flyway migrations) |
| `frontend/` | React + Vite dashboard, served by nginx |
| `e2e/` | Playwright browser tests |
| `helm/` | Helm chart for Kubernetes |
| `monitoring/` | Prometheus rules and Grafana dashboard |
| `delivery/` | Argo CD / Argo Rollouts canary setup; its checks are in the Helm chart |
| `preview-controller/` | A small Kubernetes controller for short-lived preview environments |
| `docs/` | Guides and design decisions |

## Deployment

Docker Compose runs PostgreSQL and the backend for local development; the dashboard runs through the Vite dev server. On Kubernetes (kind and k3s) the Helm chart deploys all three pieces, with nginx serving the dashboard. The chart has a normal mode and a delivery mode where Argo Rollouts promotes a new backend in steps (25%, 50%, 100%). Prometheus checks the error rate and latency at the 25% and 50% steps, and a bad release is aborted and rolled back automatically.

The live demo doesn't use Kubernetes. Vercel serves the dashboard as static files and runs the backend from `Dockerfile.vercel`, with the database on Neon. To deploy your own copy, see [the public demo guide](docs/demo.md). The same image, which has the dashboard built in, is published to GitHub's container registry and also [runs on Azure Container Apps](docs/azure.md).

- [Kubernetes setup](docs/kubernetes.md)
- [Canary delivery](docs/canary-delivery.md)
- [Monitoring](docs/monitoring.md)
- [Backup and recovery](docs/recovery.md)
- [Preview controller](preview-controller/README.md)

## More docs

- [Authentication and permissions](docs/authentication.md)
- [Staff and request history](docs/staff-management.md)
- [Email notifications](docs/email.md)
- [Design decisions](docs/decisions/)
- [Service-level objectives](docs/slos.md)
- [Roadmap](docs/project-plan.md)

## Limitations

This is a learning project, not a production service. Its Kubernetes setup runs on a single node with one database, its [service-level objectives](docs/slos.md) are only examples, and it makes no zero-downtime claim. The `/actuator/prometheus` metrics endpoint needs no login, so keep it on localhost or inside the cluster; the Vercel image doesn't expose it. Slow requests right after a backend pod starts were traced to a tight CPU limit; see [canary delivery](docs/canary-delivery.md#known-limits).

## License

MIT. See [LICENSE](LICENSE).
