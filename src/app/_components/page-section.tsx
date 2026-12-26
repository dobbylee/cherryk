import type { ReactNode, Ref } from "react";

export function PageSection({
  children,
  description,
  headingRef,
  id,
  isCompact = false,
  title,
}: {
  children: ReactNode;
  description?: ReactNode;
  headingRef?: Ref<HTMLHeadingElement>;
  id: string;
  isCompact?: boolean;
  title: string;
}) {
  return (
    <section
      aria-labelledby={id}
      className={`surface-card min-w-0 ${
        isCompact ? "flex flex-col gap-3 p-4 sm:p-5" : "grid gap-5 p-5 sm:p-7"
      }`}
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
        {description ? (
          <p
            className={`mt-1 text-[var(--muted)] ${
              isCompact ? "text-xs leading-5" : "text-sm leading-6"
            }`}
          >
            {description}
          </p>
        ) : null}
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
