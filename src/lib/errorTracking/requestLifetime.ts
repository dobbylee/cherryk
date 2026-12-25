type RequestContext = {
  get?: () => { waitUntil?: (promise: Promise<unknown>) => void } | undefined;
};

// Next.js documents the first name for any host. Vercel's current Next.js
// adapter provides only the second one.
const REQUEST_CONTEXTS = [
  Symbol.for("@next/request-context"),
  Symbol.for("@vercel/request-context"),
];

/**
 * Asks a serverless host to keep running until the promise settles. Other hosts
 * offer no request context and need none, because their process keeps running.
 */
export function keepAliveUntil(promise: Promise<unknown>) {
  const globals = globalThis as { [name: symbol]: RequestContext | undefined };
  for (const name of REQUEST_CONTEXTS) {
    try {
      const context = globals[name]?.get?.();
      if (context?.waitUntil) {
        context.waitUntil(promise);
        return;
      }
    } catch {
      // Reporting must never change how the original error is handled.
    }
  }
}
