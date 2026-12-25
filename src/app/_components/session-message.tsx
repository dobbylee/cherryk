import { useEffect, useRef } from "react";
import type { MessageTone } from "@/app/_hooks/use-auth-session";

/** Takes the focus, because what the person was using may be gone. */
export function SessionMessage({
  message,
  tone,
}: {
  message: string;
  tone: MessageTone;
}) {
  const ref = useRef<HTMLDivElement | null>(null);

  useEffect(() => ref.current?.focus(), []);

  return (
    <div className={`status-${tone}`} ref={ref} role="status" tabIndex={-1}>
      {message}
    </div>
  );
}
