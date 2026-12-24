import { useState } from "react";
import { useSession } from "./useSession";
import { keepDraftsFor } from "./useDraft";
import { errorMessage } from "./helpers";
import { Dashboard } from "./Dashboard";

export function App() {
  const auth = useSession();
  const [connected, setConnected] = useState(true);
  const [busy, setBusy] = useState(false);
  const demoPassword = auth.session?.demoPassword;

  async function signIn(username: string, password: string) {
    if (busy) return;
    setBusy(true);
    try {
      // The session this page loaded with can have expired, and its CSRF token with it.
      if (!(await auth.connect())) return;
      auth.setNotice("Signing in…");
      await auth.api<void>("/api/session/login", {
        method: "POST",
        headers: {
          "Content-Type": "application/x-www-form-urlencoded",
        },
        body: new URLSearchParams({ username, password }),
      });
      auth.clear("");
      await auth.refresh();
    } catch (error) {
      auth.setNotice(errorMessage(error));
      await auth.refresh();
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="app-shell">
      <header className="topbar">
        <a className="brand" href="/" aria-label="Request Tracker home">
          <img
            className="brand-mark"
            src="/apple-touch-icon.png"
            alt=""
            width="36"
            height="36"
          />
          <span>Request Tracker</span>
        </a>
        <div className="connection-status">
          <span
            className={`connection-indicator ${connected && auth.session ? "connected" : "disconnected"}`}
          />
          {auth.session
            ? connected
              ? "API connected"
              : "API unavailable"
            : "Connecting to API"}
        </div>
      </header>
      {auth.session?.user ? (
        <Dashboard
          key={`${auth.generation}-${auth.session.user.id}`}
          api={auth.api}
          onConnection={setConnected}
          support={auth.session.user.role === "SUPPORT"}
          username={auth.session.user.username}
          onSessionEnded={() => void auth.refresh()}
          logout={async () => {
            await auth.api<void>("/api/session/logout", { method: "POST" });
            keepDraftsFor(null);
            auth.clear("Signed out.");
            await auth.refresh();
          }}
        />
      ) : (
        <section className="panel login-panel" aria-labelledby="login-heading">
          <h1 id="login-heading">Sign in</h1>
          <p>Sign in to see your requests.</p>
          <form
            onSubmit={async (event) => {
              event.preventDefault();
              if (busy) return;
              const form = event.currentTarget;
              const data = new FormData(form);
              (form.elements.namedItem("password") as HTMLInputElement).value = "";
              await signIn(
                String(data.get("username")),
                String(data.get("password")),
              );
            }}
          >
            <label className="form-field">
              <span>Username</span>
              <input
                name="username"
                autoComplete="username"
                required
                maxLength={64}
              />
            </label>
            <label className="form-field">
              <span>Password</span>
              <input
                name="password"
                type="password"
                autoComplete="current-password"
                required
              />
            </label>
            {/* The password is cleared on submit, so skip validation while busy and let the busy guard stop the press. */}
            <button
              className="button button-primary"
              disabled={!auth.session}
              aria-disabled={busy}
              formNoValidate={busy}
            >
              Sign in
            </button>
          </form>
          {demoPassword && (
            <div className="edit-actions login-demo">
              <button
                className="button button-secondary"
                aria-disabled={busy}
                onClick={() => void signIn("demo-requester", demoPassword)}
              >
                Try as requester
              </button>
              <button
                className="button button-secondary"
                aria-disabled={busy}
                onClick={() => void signIn("demo-support", demoPassword)}
              >
                Try as support
              </button>
            </div>
          )}
          <p className="login-status" role="status">
            {auth.notice}
          </p>
          {!auth.session && (
            <button
              className="button button-secondary"
              onClick={() => void auth.connect()}
            >
              Retry connection
            </button>
          )}
        </section>
      )}
    </div>
  );
}
