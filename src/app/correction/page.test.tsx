// @vitest-environment jsdom

import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiRequestError } from "@/lib/api/client";
import CorrectionPage from "./page";

const mocks = vi.hoisted(() => ({
  replace: vi.fn(),
  useAuthSession: vi.fn(),
  submitCorrection: vi.fn(),
  extractKoreanTextFromImage: vi.fn(),
}));

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: mocks.replace }),
  usePathname: () => "/correction",
}));
vi.mock("@/app/_hooks/use-auth-session", () => ({
  useAuthSession: mocks.useAuthSession,
}));
vi.mock("@/lib/api/corrections", () => ({
  submitCorrection: mocks.submitCorrection,
}));
vi.mock("@/lib/api/ocr", () => ({
  extractKoreanTextFromImage: mocks.extractKoreanTextFromImage,
}));

const originalText = "저는 학교에 공부했어요.";

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((complete) => {
    resolve = complete;
  });
  return { promise, resolve };
}

function chooseLargePhoto() {
  const photo = new File([new Uint8Array(4_000_001)], "writing.jpg", {
    type: "image/jpeg",
  });
  fireEvent.change(screen.getByLabelText("Choose handwriting photo"), {
    target: { files: [photo] },
  });
}

describe("CorrectionPage request transitions", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    Element.prototype.scrollIntoView = vi.fn();
    mocks.useAuthSession.mockReturnValue({
      message: null,
      refresh: vi.fn(),
      signOut: vi.fn(async () => true),
      status: "authenticated",
      user: { id: "42", displayName: "Learner", level: "beginner" },
    });
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("keeps a rejected correction retryable and renders the later success", async () => {
    mocks.submitCorrection
      .mockRejectedValueOnce(new Error("Correction unavailable."))
      .mockResolvedValueOnce({
        correctionId: "91",
        originalText,
        correctedText: "저는 학교에서 공부했어요.",
        explanationEn: "Use 에서 for the action location.",
        mistakes: [],
        recommendedTags: [],
      });
    render(<CorrectionPage />);

    fireEvent.click(screen.getByRole("button", { name: /Review correction/i }));
    expect(await screen.findByText("Correction unavailable.")).toBeTruthy();
    expect(
      screen.getByRole("button", { name: /Review correction/i }),
    ).toHaveProperty("disabled", false);

    fireEvent.click(screen.getByRole("button", { name: /Review correction/i }));
    expect(
      await screen.findByText("Use 에서 for the action location."),
    ).toBeTruthy();
    expect(mocks.submitCorrection).toHaveBeenCalledTimes(2);
  });

  it("labels mistakes by category and falls back to the tag of an older backend", async () => {
    const mistake = {
      originalPart: "먹아요",
      correctedPart: "먹어요",
      explanationEn: "Vowel harmony.",
      severity: "minor",
    };
    mocks.submitCorrection.mockResolvedValueOnce({
      correctionId: "91",
      originalText,
      correctedText: "저는 학교에서 공부했어요.",
      explanationEn: "Several corrections.",
      mistakes: [
        { ...mistake, tag: "verb_conjugation", category: "verb_endings" },
        { ...mistake, tag: "word_choice", category: "spelling_spacing" },
        { ...mistake, tag: "spacing", category: "spelling_spacing" },
        { ...mistake, tag: "honorific" },
      ],
      recommendedTags: [
        "verb_conjugation",
        "word_choice",
        "spacing",
        "honorific",
      ],
    });
    render(<CorrectionPage />);

    fireEvent.click(screen.getByRole("button", { name: /Review correction/i }));

    // Once per mistake, and once in the lesson summary.
    expect(
      await screen.findAllByText("Verb endings & conjugation"),
    ).toHaveLength(2);
    expect(screen.getAllByText("Spelling & spacing")).toHaveLength(3);
    expect(screen.getAllByText("honorific")).toHaveLength(2);
    expect(screen.queryByText("word_choice")).toBeNull();
    expect(
      screen
        .getByRole("link", { name: /Practice related MCQ/ })
        .getAttribute("href"),
    ).toBe(
      "/quizzes?tags=verb_conjugation%2Cword_choice%2Cspacing%2Chonorific",
    );
  });

  it("ignores a late OCR result after logout", async () => {
    const pendingOcr = deferred<{ extractedText: string }>();
    mocks.extractKoreanTextFromImage.mockReturnValue(pendingOcr.promise);
    render(<CorrectionPage />);

    const upload = screen.getByLabelText("Choose handwriting photo");
    fireEvent.change(upload, {
      target: {
        files: [new File(["image"], "writing.jpg", { type: "image/jpeg" })],
      },
    });
    expect(await screen.findByText("Extracting Korean text...")).toBeTruthy();

    fireEvent.click(
      screen.getByRole("button", { name: "Learner account menu" }),
    );
    fireEvent.click(screen.getByRole("button", { name: "Log out" }));
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));

    await act(async () => {
      pendingOcr.resolve({ extractedText: "늦게 도착한 결과" });
      await pendingOcr.promise;
    });
    expect(screen.getByRole("textbox", { name: "Korean text" })).toHaveProperty(
      "value",
      originalText,
    );
  });

  it("does not upload a photo that stays too large", async () => {
    render(<CorrectionPage />);
    // jsdom cannot open images, as a browser cannot open some photo formats.
    chooseLargePhoto();
    expect(
      await screen.findByText(/choose a JPEG, PNG, or WebP smaller than 4 MB/),
    ).toBeTruthy();
    expect(mocks.extractKoreanTextFromImage).not.toHaveBeenCalled();
    expect(screen.getByLabelText("Choose handwriting photo")).toHaveProperty(
      "disabled",
      false,
    );
  });

  it("does not upload a photo after a logout while it was being prepared", async () => {
    const opening = deferred<ImageBitmap>();
    vi.stubGlobal("createImageBitmap", () => opening.promise);
    render(<CorrectionPage />);
    chooseLargePhoto();
    fireEvent.click(
      screen.getByRole("button", { name: "Learner account menu" }),
    );
    fireEvent.click(screen.getByRole("button", { name: "Log out" }));
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));

    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue({
      fillRect: vi.fn(),
      drawImage: vi.fn(),
    } as unknown as CanvasRenderingContext2D);
    const encode = vi
      .spyOn(HTMLCanvasElement.prototype, "toBlob")
      .mockImplementation((callback) => callback(new Blob(["small"])));
    await act(async () => {
      opening.resolve({ width: 10, height: 10, close: vi.fn() } as ImageBitmap);
      await opening.promise;
    });
    await waitFor(() => expect(encode).toHaveBeenCalled());
    await act(async () => {});
    expect(mocks.extractKoreanTextFromImage).not.toHaveBeenCalled();
  });

  it("explains service-wide capacity separately from the learner limit", async () => {
    mocks.submitCorrection
      .mockRejectedValueOnce(
        new ApiRequestError(
          "Daily correction limit reached. Try again tomorrow.",
          429,
          "daily_limit_reached",
        ),
      )
      .mockRejectedValueOnce(
        new ApiRequestError(
          "CherryK has reached today's correction capacity. Please try again later.",
          503,
          "usage_capacity_reached",
        ),
      );
    render(<CorrectionPage />);

    fireEvent.click(screen.getByRole("button", { name: /Review correction/i }));
    expect(
      await screen.findByText(
        "Daily correction limit reached. Try again tomorrow.",
      ),
    ).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: /Review correction/i }));
    expect(
      await screen.findByText(/today's correction capacity for all learners/),
    ).toBeTruthy();
  });

  it("explains OCR capacity with a typing fallback", async () => {
    mocks.extractKoreanTextFromImage.mockRejectedValueOnce(
      new ApiRequestError(
        "CherryK has reached today's photo upload capacity. Please try again later.",
        503,
        "usage_capacity_reached",
      ),
    );
    render(<CorrectionPage />);

    fireEvent.change(screen.getByLabelText("Choose handwriting photo"), {
      target: {
        files: [new File(["image"], "writing.jpg", { type: "image/jpeg" })],
      },
    });
    expect(
      await screen.findByText(/You can still type your Korean text/),
    ).toBeTruthy();
  });

  it("asks the learner to slow down when rate limited", async () => {
    mocks.submitCorrection.mockRejectedValueOnce(
      new ApiRequestError(
        "Too many correction requests. Please wait a moment and try again.",
        429,
        "rate_limited",
      ),
    );
    mocks.extractKoreanTextFromImage.mockRejectedValueOnce(
      new ApiRequestError(
        "Too many photo uploads. Please wait a moment and try again.",
        429,
        "rate_limited",
      ),
    );
    render(<CorrectionPage />);

    fireEvent.click(screen.getByRole("button", { name: /Review correction/i }));
    expect(
      await screen.findByText(/sending corrections a little too quickly/),
    ).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Choose handwriting photo"), {
      target: {
        files: [new File(["image"], "writing.jpg", { type: "image/jpeg" })],
      },
    });
    expect(
      await screen.findByText(/uploading photos a little too quickly/),
    ).toBeTruthy();
  });
});
