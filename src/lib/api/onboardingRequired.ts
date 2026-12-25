const listeners = new Set<() => void>();

/** Runs when an API refuses a request until the learner finishes onboarding. */
export function onOnboardingRequired(listener: () => void) {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

export function reportOnboardingRequired() {
  listeners.forEach((listener) => listener());
}
