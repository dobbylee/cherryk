// @vitest-environment jsdom

import { cleanup, render } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { reportOnboardingRequired } from "@/lib/api/onboardingRequired";
import { OnboardingRedirect } from "./onboarding-redirect";

const mocks = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock("next/navigation", () => {
  const router = { replace: mocks.replace };
  return { useRouter: () => router };
});

afterEach(cleanup);

it("moves to onboarding while it is mounted", () => {
  const view = render(<OnboardingRedirect />);
  reportOnboardingRequired();
  expect(mocks.replace.mock.calls).toEqual([["/onboarding"]]);
  view.unmount();
  reportOnboardingRequired();
  expect(mocks.replace).toHaveBeenCalledOnce();
});
