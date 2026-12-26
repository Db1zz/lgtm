"use client";

import { createContext, useCallback, useContext, useEffect, useRef, useState, type FormEvent, type ReactNode } from "react";

type User = { username: string; guest: boolean };
type Session = { user: User | null; csrfToken: string; googleEnabled: boolean };
type AccountContextValue = {
  user: User | null;
  csrfToken: string;
  googleEnabled: boolean;
  request: (url: string, init?: RequestInit) => Promise<Response>;
};

const AccountContext = createContext<AccountContextValue | null>(null);

export function useAccount() {
  const context = useContext(AccountContext);
  if (!context) throw new Error("AccountProvider is missing.");
  return context;
}

export function AccountProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Session | null>(null);
  const [loading, setLoading] = useState(true);
  const [username, setUsername] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const lastActivity = useRef(0);

  const refresh = useCallback(async () => {
    const response = await fetch("/api/auth/session", { cache: "no-store" });
    if (!response.ok) throw new Error("Could not load your account session.");
    setSession(await response.json() as Session);
  }, []);

  useEffect(() => {
    let active = true;
    async function initialize() {
      try {
        await refresh();
        if (active && new URLSearchParams(window.location.search).has("loginError")) {
          setError("Google sign-in could not be completed. Please try again.");
        }
      } catch {
        if (active) setError("Could not load your account session. Please retry.");
      } finally {
        if (active) setLoading(false);
      }
    }
    void initialize();
    return () => { active = false; };
  }, [refresh]);

  const request = useCallback((url: string, init: RequestInit = {}) => {
    const headers = new Headers(init.headers);
    if (init.method && !["GET", "HEAD", "OPTIONS"].includes(init.method.toUpperCase())) {
      if (!session?.csrfToken) throw new Error("Your session is not ready.");
      headers.set("X-CSRF-TOKEN", session.csrfToken);
    }
    return fetch(url, { ...init, headers });
  }, [session]);

  useEffect(() => {
    if (!session?.user?.guest) return;
    function activity() {
      if (Date.now() - lastActivity.current < 60_000) return;
      lastActivity.current = Date.now();
      void request("/api/auth/activity", { method: "POST" }).then(async (response) => {
        if (response.status === 401) {
          await refresh();
          setError("Your guest session expired. Choose a username to continue.");
        } else if (!response.ok) {
          setError("Could not keep your guest session active.");
        }
      }).catch(() => setError("Could not keep your guest session active."));
    }
    for (const event of ["pointerdown", "pointermove", "keydown", "wheel", "touchstart"]) {
      window.addEventListener(event, activity, { passive: true, capture: true });
    }
    return () => {
      for (const event of ["pointerdown", "pointermove", "keydown", "wheel", "touchstart"]) {
        window.removeEventListener(event, activity, true);
      }
    };
  }, [session?.user?.guest, request, refresh]);

  async function suggestName() {
    setError("");
    try {
      const response = await fetch("/api/auth/suggest-name");
      if (!response.ok) throw new Error("Could not suggest a username.");
      setUsername(((await response.json()) as { username: string }).username);
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : "Could not suggest a username.");
    }
  }

  async function createGuest(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError("");
    try {
      const response = await request("/api/auth/guest", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username }),
      });
      if (!response.ok) throw new Error("Could not create your guest account. Check your username and retry.");
      lastActivity.current = Date.now();
      await refresh();
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : "Could not create your guest account.");
    } finally {
      setBusy(false);
    }
  }

  return (
    <AccountContext.Provider value={{
      user: session?.user ?? null, csrfToken: session?.csrfToken ?? "",
      googleEnabled: session?.googleEnabled ?? false, request,
    }}>
      {children}
      {!loading && !session?.user ? (
        <div className="account-overlay">
          <section className="account-dialog" role="dialog" aria-modal="true" aria-labelledby="guest-title">
            <p className="eyebrow">Welcome to LGTM</p>
            <h2 id="guest-title">Choose how to continue</h2>
            <p>Sign in with Google or use a guest name. Guest accounts expire after two hours of inactivity.</p>
            <form method="get" action="/api/auth/login/keycloak">
              <GoogleSignInButton enabled={session?.googleEnabled ?? false} />
              {session && !session.googleEnabled ? <small>Google sign-in is not configured for this local run.</small> : null}
            </form>
            <form onSubmit={createGuest}>
              <label htmlFor="guest-name">Guest username</label>
              <div className="account-name-row">
                <input id="guest-name" value={username} onChange={(event) => setUsername(event.target.value)}
                  minLength={3} maxLength={24} pattern="[A-Za-z](?:[A-Za-z0-9_]|-){2,23}" required />
                <button className="panel-button" type="button" onClick={suggestName}>Suggest</button>
              </div>
              <small>3–24 characters: start with a letter; use letters, numbers, underscores or hyphens.</small>
              <button className="run-button" type="submit" disabled={busy || !session}>
                {busy ? "Starting…" : "Continue as guest"}
              </button>
            </form>
            {error ? <p className="share-error" role="alert">{error}</p> : null}
            {!session ? <button className="panel-button" type="button" onClick={() => {
              setLoading(true);
              void refresh().then(() => setError("")).catch(() => setError("Could not load your account session."))
                .finally(() => setLoading(false));
            }}>Retry</button> : null}
          </section>
        </div>
      ) : error && session?.user ? <p className="account-notice" role="alert">{error}</p> : null}
    </AccountContext.Provider>
  );
}

export function AccountControls() {
  const { user, csrfToken, googleEnabled } = useAccount();
  if (!user) return null;
  return (
    <div className="account-controls">
      <span>{user.username}{user.guest ? " (guest)" : ""}</span>
      {user.guest ? <form method="get" action="/api/auth/login/keycloak">
        <GoogleSignInButton enabled={googleEnabled} />
      </form> : null}
      <form method="post" action="/api/auth/logout">
        <input type="hidden" name="_csrf" value={csrfToken} />
        <button type="submit" className="panel-button">Sign out</button>
      </form>
    </div>
  );
}

function GoogleSignInButton({ enabled }: { enabled: boolean }) {
  return (
    <button className="account-google" type="submit" disabled={!enabled}
      aria-label="Sign in with Google" title={enabled ? undefined : "Google sign-in is not configured"}>
      {/* Google's pre-approved button asset preserves the official branding. */}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img src="https://developers.google.com/static/identity/gsi/web/images/standard-button-white.png"
        alt="" width={180} height={40} referrerPolicy="no-referrer" />
    </button>
  );
}
