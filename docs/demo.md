# Public demo

The [live demo](https://request-tracker-iota.vercel.app) runs on Vercel's free Hobby plan with a Neon Postgres database. `Dockerfile.vercel` builds the dashboard into the Spring Boot jar, so one image serves both the page and the API, with no nginx in front. Of the actuator endpoints, only health is exposed.

## Deploying a copy

You need a fork of this repository, a Vercel account and an empty PostgreSQL database.

1. Create the database and note its host, name, user and password.
2. In Vercel, import the fork as a new project. Because of `Dockerfile.vercel`, Vercel builds it as a container.
3. Add these environment variables:

| Variable | Value |
| --- | --- |
| `PORT` | `8080`. Without it Vercel expects port 80 |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://HOST/DBNAME?sslmode=require`, with no user or password in it |
| `SPRING_DATASOURCE_USERNAME` | The database user |
| `SPRING_DATASOURCE_PASSWORD` | That user's password |
| `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE` | `3`, the connection pool size of each instance |
| `DEMO_PASSWORD` | Only for a public demo, see [demo mode](#demo-mode) |
| `DEMO_OWNER` | Optional in a public demo: the username of your own account. Add it after creating the account, see [demo mode](#demo-mode) |

4. Deploy and open the site. The app creates its tables when it first starts.

A changed variable only applies to new deployments, so redeploy after editing one. In production Vercel scales the container down after 5 minutes without traffic, and the next request waits for it to start again.

Unless the copy is a public demo, leave `DEMO_PASSWORD` unset and [create the first support account](authentication.md#creating-accounts) from your own machine, with the `SPRING_DATASOURCE_*` variables pointing at the same database.

## Demo mode

Set `DEMO_PASSWORD` to at least 12 characters (at most 72 bytes). On startup the app creates the `demo-requester` and `demo-support` accounts with that password, or puts their password, role and enabled flag back, and the sign-in page shows **Try as requester** and **Try as support**. Neither account can be disabled, given another role or have its password reset, and the same goes for the account named by `DEMO_OWNER`. **Manage accounts** shows the demo accounts as locked, with no controls to change them, and leaves out the owner's account.

`GET /api/session` sends the password to every visitor, so don't reuse one from anywhere else, and keep real data out of that database.

To have an account of your own on the demo, [create it from the command line](authentication.md#creating-accounts) against the deployed database, then set `DEMO_OWNER` to its username in Vercel and redeploy. If the [hourly reset](#hourly-reset) is already on, add its `DEMO_OWNER` repository variable before creating the account. Create the account before setting the Vercel variable: if the name is still free, anyone signed in as demo support can take it with their own password. The app never creates or changes that account at startup. The command line can't reset passwords, so to change this one, run the app against the same database without `DEMO_PASSWORD` and reset it through the [account API](authentication.md#managing-accounts).

## Hourly reset

The `Demo reset` workflow (`.github/workflows/demo-reset.yml`) runs `demo/reset.sql` with `psql` once an hour. In one transaction the script deletes all requests, comments, history and staff, and every account except the two demo ones and the owner's. It then adds 10 sample requests with history and comments, 3 staff, and two more requester accounts that nobody can sign in to. People signed in to the accounts it keeps stay signed in.

None of that can be undone, so only ever point the script at a demo database.

To use it on your copy:

1. Open the deployed site once, so the tables and demo accounts exist.
2. In the fork's settings, under **Secrets and variables > Actions**, add a repository secret named `DEMO_DATABASE_URL` with the connection string in `psql` form: `postgresql://USER:PASSWORD@HOST/DBNAME?sslmode=require`, not the `jdbc:` URL. If you use `DEMO_OWNER`, also add a repository variable with that name and username on the **Variables** tab, or the next reset deletes the account.
3. On the **Actions** tab, enable workflows (they don't run on a new fork) and select **Demo reset**. Press **Enable workflow** if it's shown, because a fork also starts with scheduled workflows disabled. Then press **Run workflow** to load the sample data straight away.

GitHub also disables scheduled workflows in a public repository after 60 days without repository activity. The same **Enable workflow** button turns the reset back on.

To run the script by hand, use `psql` 15 or newer: `psql "$DEMO_DATABASE_URL" -v ON_ERROR_STOP=1 -f demo/reset.sql`, with `DEMO_OWNER` in the environment if you use it.
