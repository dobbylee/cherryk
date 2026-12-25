import type { ReactNode, Ref } from "react";

export function SettingsSection({
  children,
  description,
  headingRef,
  id,
  title,
}: {
  children: ReactNode;
  description: ReactNode;
  headingRef?: Ref<HTMLHeadingElement>;
  id: string;
  title: string;
}) {
  return (
    <section
      aria-labelledby={id}
      className="surface-card grid gap-5 p-5 sm:p-7"
    >
      <div>
        <h2
          className="text-lg font-bold tracking-[-0.02em] outline-none"
          id={id}
          ref={headingRef}
          tabIndex={headingRef ? -1 : undefined}
        >
          {title}
        </h2>
        <p className="mt-1 text-sm leading-6 text-[var(--muted)]">
          {description}
        </p>
      </div>
      {children}
    </section>
  );
}

export function SectionLoading({ message }: { message: string }) {
  return (
    <p className="text-sm text-[var(--muted)]" role="status">
      {message}
    </p>
  );
}

export function SectionError({
  message,
  onRetry,
}: {
  message: string;
  onRetry: () => void;
}) {
  return (
    <div className="grid justify-items-start gap-3">
      <p className="text-sm text-[var(--muted)]" role="alert">
        {message}
      </p>
      <button className="button-secondary" onClick={onRetry} type="button">
        Try again
      </button>
    </div>
  );
}
