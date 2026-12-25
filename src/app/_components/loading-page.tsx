export function LoadingPage({ message }: { message: string }) {
  return (
    <main className="app-shell grid min-h-screen place-items-center px-4">
      <div
        className="surface-card flex items-center gap-3 px-5 py-4"
        role="status"
      >
        <span
          aria-hidden="true"
          className="h-4 w-4 animate-spin rounded-full border-2 border-[var(--accent)] border-t-transparent"
        />
        <p className="text-sm font-semibold text-[var(--muted)]">{message}</p>
      </div>
    </main>
  );
}
