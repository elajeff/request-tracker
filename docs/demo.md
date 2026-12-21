# Public demo

The [live demo](https://request-tracker-iota.vercel.app) runs on Vercel's free Hobby plan with a Neon Postgres database. [`vercel.json`](../vercel.json) splits it in two on one address: Vercel serves the dashboard as static files, and `/api` and `/actuator` go to a container built from `Dockerfile.vercel`. The sign-in page therefore opens while the container is still starting. That image also has the dashboard built into the Spring Boot jar, so it can run on its own, as it does [on Azure](azure.md). The image build starts the application once and saves the loaded classes ([class data sharing](https://docs.spring.io/spring-boot/reference/packaging/class-data-sharing.html)), which shortens a cold start. Of the actuator endpoints, only health is exposed. No mail server is configured, so it queues and sends no [email](email.md).

## Deploying a copy

You need a fork of this repository, a Vercel account and an empty PostgreSQL database.

1. Create the database and note its host, name, user and password.
2. In Vercel, import the fork as a new project. `vercel.json` tells Vercel to build the dashboard and the container.
3. Add these environment variables:

| Variable | Value |
| --- | --- |
| `PORT` | `8080`. Without it Vercel expects port 80 |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://HOST/DBNAME?sslmode=require`, with no user or password in it |
| `SPRING_DATASOURCE_USERNAME` | The database user |
| `SPRING_DATASOURCE_PASSWORD` | That user's password |
| `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE` | `3`, the connection pool size of each instance |
| `DEMO_PASSWORD` | Only for a public demo: it makes the app delete data, see [demo mode](#demo-mode) |
| `DEMO_OWNER` | Optional in a public demo: the username of your own account. Add it right after creating the account, see [demo mode](#demo-mode) |

4. Deploy and open the site. The app creates its tables when it first starts.

A changed variable only applies to new deployments, so redeploy after editing one. In production Vercel scales the container down after 5 minutes without traffic, and the next API request waits for it to start again. Overdue requests aren't raised while it's down.

Unless the copy is a public demo, leave `DEMO_PASSWORD` unset and [create the first support account](authentication.md#creating-accounts) from your own machine, with the `SPRING_DATASOURCE_*` variables pointing at the same database.

## Demo mode

Set `DEMO_PASSWORD` to at least 12 characters (at most 72 bytes). This makes the app [delete data](#data-reset), so only set it where the database holds nothing but the demo. On startup the app creates the `demo-requester` and `demo-support` accounts with that password, or puts their password, role and enabled flag back, and the sign-in page shows **Try as requester** and **Try as support**. Neither account can be disabled, given another role or have its password reset, and the same goes for the account named by `DEMO_OWNER`. **Manage accounts** shows the demo accounts as locked, with no controls to change them, and leaves out the owner's account.

`GET /api/session` sends the password to every visitor, so don't reuse one from anywhere else, and keep real data out of that database.

To have an account of your own on the demo, [create it from the command line](authentication.md#creating-accounts) against the deployed database, then right away set `DEMO_OWNER` to its username in Vercel and redeploy. Until the running app has `DEMO_OWNER`, a [reset](#data-reset) that comes due deletes the new account, and anyone signed in as demo support can take a free username with their own password. So sign in with it after the redeploy. If that fails, run the create command again. If it says the account already exists, someone else has taken the name, so start over with another one. The app never creates or changes that account at startup. The command line can't reset passwords, so to change this one, run the app against the same database without `DEMO_PASSWORD` and reset it through the [account API](authentication.md#managing-accounts).

## Data reset

In demo mode the app resets its own data. It checks when it starts and on every `GET /api/session`, which the page calls when it opens. If there hasn't been a reset yet, or the last one was over an hour ago, it runs [`reset.sql`](../src/main/resources/demo/reset.sql) before answering. The reset doesn't run on a timer, so an idle demo isn't reset until the next visit or start.

In one transaction the script deletes all requests, comments, history and staff, and every account except the two demo ones and the owner's. It then adds 10 sample requests with history and comments, 3 staff, and two more requester accounts that nobody can sign in to. People signed in to the accounts it keeps stay signed in, and anyone else is signed out. The time of the last reset is stored in the database, so a restart within the hour keeps the data.

None of that can be undone.
