type Mistake = {
  originalPart: string | null;
  correctedPart: string | null;
  explanationEn: string | null;
};

export function MistakeNote({
  caption,
  mistake: { correctedPart, explanationEn, originalPart },
}: {
  caption: string;
  mistake: Mistake;
}) {
  return (
    <div className="rounded-xl border border-[var(--line)] bg-[var(--panel-soft)] p-3">
      <p className="text-xs font-semibold text-[var(--muted)]">{caption}</p>
      {originalPart || correctedPart ? (
        <dl className="mt-1 grid gap-0.5 text-sm font-medium">
          <Part label="You wrote" value={originalPart} />
          <Part label="Better" value={correctedPart} />
        </dl>
      ) : explanationEn ? null : (
        <p className="mt-1 text-sm text-[var(--muted)]">
          No details were saved for this one.
        </p>
      )}
      {explanationEn ? (
        <p className="mt-1 text-sm leading-6 break-words text-[var(--muted)]">
          {explanationEn}
        </p>
      ) : null}
    </div>
  );
}

function Part({ label, value }: { label: string; value: string | null }) {
  return value ? (
    <div className="flex gap-2">
      <dt className="w-20 shrink-0 text-[var(--muted)]">{label}</dt>
      <dd className="min-w-0 break-words">{value}</dd>
    </div>
  ) : null;
}
