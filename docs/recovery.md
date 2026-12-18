# Backup and recovery

Everything here is for a local deployment with synthetic data. Never use `docker compose down -v`, delete a PVC or recreate the cluster to fix an application problem; those delete the database.

## What should happen

If PostgreSQL goes away, the backend must report it without crashing:

- `/actuator/health/liveness` stays 200 (the process is fine).
- `/actuator/health/readiness` becomes 503, so traffic stops going to it.
- When PostgreSQL returns, the same backend recovers on its own, with no restart.

Readiness checks can take about 30 seconds to fail while the connection pool waits, so use a 40-second timeout.

## Docker Compose

Save a request and note its ID, then:

1. `docker compose restart app` and wait for readiness to return 200. The request should still be there.
2. `docker compose stop postgres`. Check that liveness is 200 and readiness is 503.
3. `docker compose up -d --wait postgres`, wait for readiness 200, and check the request again.

If something fails, look at `docker compose ps -a` and `docker compose logs --tail=100 app postgres`. Connection warnings during the outage are expected.

## Kubernetes

Note the backend pod name, its restart count and the saved request. Then scale the database to zero and back, restoring it even if a check fails:

```powershell
$k = @('--context', 'kind-request-tracker', '-n', 'request-tracker')
try {
    kubectl @k scale statefulset/request-tracker-postgresql --replicas=0
    kubectl @k wait pod/<backend-pod> --for=condition=Ready=false --timeout=180s
    # Port-forward to the pod: readiness should be 503, liveness 200.
} finally {
    kubectl @k scale statefulset/request-tracker-postgresql --replicas=1
    kubectl @k rollout status statefulset/request-tracker-postgresql --timeout=180s
}
```

Forward to the pod rather than the Service, because the Service stops routing to an unready pod. Afterwards the same pod should be Ready again with the same restart count, and all data should be unchanged.

When this was tried on kind, readiness dropped within about 32 seconds, the pod did not restart, and the database volume and all records were unchanged afterwards.

## Bad configuration

A wrong setting should stop the new pods from starting while the old ones keep serving. To test it, set `backend.slowRequestMillis` to a value that is not a number. Spring cannot turn `half-a-second` into a `long`, so the backend exits on startup and the pod goes into CrashLoopBackOff. The setting only affects the backend, so PostgreSQL is not touched.

### Normal install

```sh
helm --kube-context kind-request-tracker -n request-tracker upgrade request-tracker helm/request-tracker \
    --reuse-values --set-string backend.slowRequestMillis=half-a-second --wait --timeout 2m
helm --kube-context kind-request-tracker -n request-tracker rollback request-tracker <last good revision> --wait
```

The Deployment has one replica and the default rolling update, which rounds the unavailable pods down to zero. The old pod therefore stays until the new one is ready, which never happens. `kubectl logs` on the new pod shows the cause: `Failed to convert value of type 'java.lang.String' to required type 'long'; For input string: "half-a-second"`.

Results on kind, 1 November 2026, with a request to `/api/session` through the frontend every second:

- `helm upgrade` gave up after its 2-minute timeout and marked the revision as failed. The new pod had restarted 3 times by then.
- `helm rollback` took about a second and removed the broken pod.
- All 128 checks during the test returned 200.

### Canary

In delivery mode the same value goes through Argo CD and Argo Rollouts. To avoid committing a broken value to `main`, the test pushed it on a short-lived branch, pointed the Argo CD application at that branch, and then pointed it back:

```sh
kubectl --context kind-request-tracker -n argocd patch application request-tracker-delivery --type merge \
    -p '{"spec":{"source":{"targetRevision":"<test branch>"}}}'
# Afterwards, set targetRevision back to main the same way.
```

The canary pod never became ready, so the rollout stayed at its first step and never sent it traffic. With `progressDeadlineSeconds: 300` and `progressDeadlineAbort: true`, the rollout aborted itself.

Results on kind, 1 November 2026:

- Argo CD synced the branch 3 seconds after the patch. The rollout aborted exactly 300 seconds after it started: `ReplicaSet ... has timed out progressing`.
- The 4 stable pods kept serving the whole time. All 300 checks returned 200, and the traffic generator recorded no new failures in about 6,000 rounds.
- After pointing Argo CD back at `main`, the rollout was Healthy again in 5 seconds, because `main` matched the stable pods.

A bad value that does reach `main` is fixed the same way as a broken image: revert the commit and let Argo CD sync it.

## Backup and restore

Stream a dump to a binary file outside the repository. Avoid PowerShell's text redirection, which corrupts binary output:

```sh
kubectl --context kind-request-tracker -n request-tracker exec request-tracker-postgresql-0 -- \
    pg_dump -U request_tracker -d request_tracker -Fc --no-owner --no-acl > backup.dump
```

Restore into a separate temporary database with `pg_restore --exit-on-error --no-owner --no-acl`, and run the new image against it before upgrading the real one.

## Losing the whole cluster

If the cluster is gone, the dump is the only copy of the data, so keep it somewhere outside the cluster. To rebuild:

1. Create a new cluster, load the images, and create the namespace and a database Secret as in [Running on Kubernetes](kubernetes.md). Run the namespace, Secret, Helm and restore commands against the new cluster. The password does not have to match the old one, because the dump carries no owners or grants.
2. Install the chart with the same image tags as the backup. The backend creates an empty schema on its first start.
3. Stop the backend, restore the dump over the empty schema, and start it again. A running backend raises overdue requests, so if you're going to compare the data (below), remove the script's last `k scale` line before you run it. After the query, start the backend with `kubectl --context <new context> -n request-tracker scale deploy/request-tracker --replicas=1`. The restore script:

```sh
(
    set -e
    restore_context=kind-request-tracker-restore # Replace with the new cluster's context.
    k() { kubectl --context "$restore_context" -n request-tracker "$@"; }

    k scale deploy/request-tracker --replicas=0
    k wait --for=delete pod -l app.kubernetes.io/name=request-tracker,app.kubernetes.io/component=backend --timeout=180s
    k exec -i request-tracker-postgresql-0 -- pg_restore -U request_tracker -d request_tracker \
        --clean --if-exists --no-owner --no-acl --single-transaction --exit-on-error < backup.dump
    k scale deploy/request-tracker --replicas=1
)
```

On startup Flyway should report `No migration necessary`. The latest successful migration should match the backup (V13 for backups made by the current version).

To compare the application data, run this on the old database before the backup and on the new one after the restore. The two outputs should be identical. Omit the `request_comments` line for backups taken before V7. Take the first output and the backup with the old backend stopped, because a running one raises overdue requests.

```sql
select 'service_requests', count(*), md5(coalesce(string_agg(t::text, '|' order by t.id), '')) from service_requests t
union all select 'support_staff', count(*), md5(coalesce(string_agg(t::text, '|' order by t.id), '')) from support_staff t
union all select 'request_history', count(*), md5(coalesce(string_agg(t::text, '|' order by t.id), '')) from request_history t
union all select 'request_comments', count(*), md5(coalesce(string_agg(t::text, '|' order by t.id), '')) from request_comments t
union all select 'login_accounts', count(*), md5(coalesce(string_agg(t::text, '|' order by t.id), '')) from login_accounts t
union all select 'flyway_schema_history', count(*), (array_agg(version order by installed_rank desc))[1]
    from flyway_schema_history where success and version is not null;
```

The query hashes the rows in each listed application table so a changed value shows up even when the row count stays the same.

### What was tested

On 1 November 2026 this was simulated on kind. The real cluster was not deleted. Instead, the backup was restored into a second, throwaway kind cluster, which was deleted afterwards.

- The backup took about a second and was 73 KB. The table checksums were the same before and after it.
- Creating the cluster and loading the app images took about 1.5 minutes. `kind load` failed for `postgres:17-alpine` (a known problem with multi-platform images), so the new cluster pulled it from Docker Hub instead.
- `helm install --wait` took 46 seconds. The backend restarted twice while PostgreSQL was still starting, then became ready.
- Stopping the backend, restoring and starting it again took 8 seconds.
- The check matched exactly: 21 requests, 13 staff, 92 history entries, 5 accounts and migration V6.
- An existing support account signed in through the new frontend and saw all 21 requests.

From a fresh cluster to a working, restored app took about 3 minutes. Anything written after the backup would be lost, so how often you take backups decides how much data you can lose.

## Rolling back

Schema migrations only go forward. V5 replaced the free-text assignee column, so an older Helm revision will not run against it, and V6 added accounts. Prefer a fix-forward or an image that is compatible with the current schema. Restoring an old backup loses everything written since, so treat it as a planned decision, never an automatic rollback.
