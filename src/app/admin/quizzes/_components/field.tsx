import type { ReactNode } from "react";

export function Field({
  children,
  htmlFor,
  label,
}: {
  children: ReactNode;
  htmlFor: string;
  label: string;
}) {
  return (
    <label
      className="grid min-w-0 gap-2 text-sm font-semibold"
      htmlFor={htmlFor}
    >
      {label}
      {children}
    </label>
  );
}
