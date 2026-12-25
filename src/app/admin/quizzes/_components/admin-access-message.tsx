import Link from "next/link";
import type { ReactNode } from "react";

export const SIGN_IN_MESSAGE =
  "Sign in with an approved Google account to continue.";
export const SIGN_IN_LABEL = "Go to sign in";

export function AdminAccessMessage({
  action,
  homeLabel = "Back to app",
  message,
}: {
  action?: ReactNode;
  homeLabel?: string;
  message: string;
}) {
  return (
    <main className="app-shell grid min-h-screen place-items-center px-4 py-10">
      <section className="surface-card-elevated grid w-full max-w-lg gap-4 p-6 sm:p-8">
        <p className="section-eyebrow">Operator workspace</p>
        <h1 className="text-2xl font-bold tracking-[-0.03em]">Admin access</h1>
        <p className="text-sm leading-6 text-[var(--muted)]" role="status">
          {message}
        </p>
        {action}
        <Link
          className={`${action ? "button-secondary" : "button-primary"} w-full`}
          href="/"
        >
          {homeLabel}
        </Link>
      </section>
    </main>
  );
}
