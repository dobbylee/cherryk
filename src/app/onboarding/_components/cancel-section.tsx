import { useEffect, useRef } from "react";

export function CancelSection({
  disabled,
  focusOnMount,
  onCancel,
}: {
  disabled: boolean;
  focusOnMount: boolean;
  onCancel: () => void;
}) {
  const buttonRef = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    if (focusOnMount) {
      buttonRef.current?.focus();
    }
  }, [focusOnMount]);

  return (
    <section
      aria-labelledby="cancel-title"
      className="surface-card grid gap-3 p-5 sm:p-6"
    >
      <div>
        <h2 className="text-sm font-bold" id="cancel-title">
          Don’t want to continue?
        </h2>
        <p className="mt-1 text-sm leading-6 text-[var(--muted)]">
          Logging out doesn’t delete your account right away. To remove it and
          all of your records now, cancel here.
        </p>
      </div>
      <button
        className="button-danger w-full sm:w-fit"
        disabled={disabled}
        onClick={onCancel}
        ref={buttonRef}
        type="button"
      >
        Cancel and delete account
      </button>
    </section>
  );
}
