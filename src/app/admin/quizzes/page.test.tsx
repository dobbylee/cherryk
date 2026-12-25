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
import fixtures from "@/lib/contracts/fixtures/api-v1.json";
import AdminQuizzesPage from "./page";

const mocks = vi.hoisted(() => ({
  getAdminQuizTagCounts: vi.fn(),
  generateAdminQuizDrafts: vi.fn(),
  updateAdminQuiz: vi.fn(),
  deleteAdminQuizDraft: vi.fn(),
  getUnclassifiedAdminQuizzes: vi.fn(),
  classifyAdminQuiz: vi.fn(),
}));

vi.mock("@/lib/api/adminQuizzes", () => mocks);

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: Error) => void;
  const promise = new Promise<T>((complete, fail) => {
    resolve = complete;
    reject = fail;
  });
  return { promise, resolve, reject };
}

describe("AdminQuizzesPage generation transitions", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.getAdminQuizTagCounts.mockResolvedValue({ tagCounts: [] });
    mocks.getUnclassifiedAdminQuizzes.mockResolvedValue({
      quizzes: [],
      nextCursor: null,
    });
  });

  afterEach(cleanup);

  it("prevents a duplicate generation request and permits retry after failure", async () => {
    const first = deferred<{ drafts: [] }>();
    mocks.generateAdminQuizDrafts
      .mockReturnValueOnce(first.promise)
      .mockResolvedValueOnce({ drafts: [] });
    render(<AdminQuizzesPage />);

    const generate = screen.getByRole("button", { name: "Generate" });
    fireEvent.click(generate);
    expect(
      screen.getByRole("button", { name: "Generating..." }),
    ).toHaveProperty("disabled", true);
    fireEvent.click(screen.getByRole("button", { name: "Generating..." }));
    expect(mocks.generateAdminQuizDrafts).toHaveBeenCalledTimes(1);

    await act(async () => {
      first.reject(new Error("Draft generation failed."));
      await first.promise.catch(() => undefined);
    });
    expect(await screen.findByText("Draft generation failed.")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    await waitFor(() =>
      expect(mocks.generateAdminQuizDrafts).toHaveBeenCalledTimes(2),
    );
    expect(await screen.findByText("No drafts were generated.")).toBeTruthy();
  });

  it("approves a reviewed draft and removes it from the queue", async () => {
    mocks.generateAdminQuizDrafts.mockResolvedValue(
      fixtures.adminQuizDraftResponse,
    );
    mocks.updateAdminQuiz.mockResolvedValue(fixtures.adminQuizUpdateResponse);
    render(<AdminQuizzesPage />);

    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    expect(
      (
        await screen.findAllByText(
          "Choose the particle for where an action happens.",
        )
      ).length,
    ).toBe(2);

    fireEvent.click(screen.getByRole("button", { name: "Approve" }));
    expect(await screen.findByText("Quiz approved.")).toBeTruthy();
    expect(mocks.updateAdminQuiz).toHaveBeenCalledWith(
      "3001",
      expect.objectContaining({ status: "approved" }),
    );
    expect(screen.getByText("No generated drafts")).toBeTruthy();
  });

  it.each([
    { label: "Unspecified", reason: undefined },
    { label: "Wrong Answer", reason: "wrong_answer" },
  ])(
    "rejects a draft with reason $label and removes it from the queue",
    async ({ label, reason }) => {
      mocks.generateAdminQuizDrafts.mockResolvedValue(
        fixtures.adminQuizDraftResponse,
      );
      mocks.deleteAdminQuizDraft.mockResolvedValue(
        fixtures.adminQuizDeleteResponse,
      );
      render(<AdminQuizzesPage />);

      fireEvent.click(screen.getByRole("button", { name: "Generate" }));
      const reasonSelect = await screen.findByLabelText("Reject reason");
      expect((reasonSelect as HTMLSelectElement).value).toBe("");
      fireEvent.change(reasonSelect, { target: { value: reason ?? "" } });
      expect(
        (screen.getByRole("option", { name: label }) as HTMLOptionElement)
          .selected,
      ).toBe(true);

      fireEvent.click(screen.getByRole("button", { name: "Reject" }));
      expect(await screen.findByText("Draft rejected.")).toBeTruthy();
      expect(mocks.deleteAdminQuizDraft).toHaveBeenCalledWith("3001", reason);
      expect(screen.getByText("No generated drafts")).toBeTruthy();
    },
  );

  it("keeps a rejection reason with its own draft", async () => {
    const [firstDraft] = fixtures.adminQuizDraftResponse.drafts;
    mocks.generateAdminQuizDrafts.mockResolvedValue({
      drafts: [
        firstDraft,
        { ...firstDraft, id: "3002", questionEn: "Second draft question." },
      ],
    });
    mocks.deleteAdminQuizDraft.mockResolvedValue({ deletedQuizId: "3002" });
    render(<AdminQuizzesPage />);

    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    const reasonSelect = (await screen.findByLabelText(
      "Reject reason",
    )) as HTMLSelectElement;
    fireEvent.change(reasonSelect, { target: { value: "unnatural" } });
    expect(reasonSelect.value).toBe("unnatural");

    fireEvent.click(screen.getByRole("button", { name: /Draft 2/ }));
    expect(
      (screen.getByLabelText("Reject reason") as HTMLSelectElement).value,
    ).toBe("");

    fireEvent.click(screen.getByRole("button", { name: "Reject" }));
    expect(await screen.findByText("Draft rejected.")).toBeTruthy();
    expect(mocks.deleteAdminQuizDraft).toHaveBeenCalledWith("3002", undefined);
    expect(
      (screen.getByLabelText("Reject reason") as HTMLSelectElement).value,
    ).toBe("unnatural");
  });
});

describe("AdminQuizzesPage classification", () => {
  const [unclassifiedQuiz] = fixtures.adminUnclassifiedQuizzesResponse.quizzes;

  beforeEach(() => {
    vi.clearAllMocks();
    mocks.getAdminQuizTagCounts.mockResolvedValue({ tagCounts: [] });
    mocks.getUnclassifiedAdminQuizzes.mockResolvedValue({
      quizzes: [],
      nextCursor: null,
    });
    mocks.updateAdminQuiz.mockResolvedValue(fixtures.adminQuizUpdateResponse);
  });

  afterEach(cleanup);

  function select(label: string, value: string, index = 0) {
    fireEvent.change(screen.getAllByLabelText(label)[index], {
      target: { value },
    });
  }

  function optionsOf(label: string, index = 0) {
    const field = screen.getAllByLabelText(label)[index] as HTMLSelectElement;
    return [...field.options].map((option) => option.value);
  }

  it("generates by detail tag and drops a pattern that does not apply", async () => {
    mocks.generateAdminQuizDrafts.mockResolvedValue({ drafts: [] });
    render(<AdminQuizzesPage />);

    expect(optionsOf("Detail tag")).toHaveLength(18);
    select("Detail tag", "word_collocation");
    select("Error pattern", "omission");
    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    await screen.findByText("No drafts were generated.");
    expect(mocks.generateAdminQuizDrafts).toHaveBeenLastCalledWith({
      quizType: "grammar",
      detailTag: "word_collocation",
      errorPattern: "omission",
      difficulty: "beginner",
      count: 3,
    });

    select("Detail tag", "spacing");
    expect(screen.getByLabelText("Error pattern")).toHaveProperty(
      "disabled",
      true,
    );
    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    await waitFor(() =>
      expect(mocks.generateAdminQuizDrafts).toHaveBeenLastCalledWith({
        quizType: "grammar",
        detailTag: "spacing",
        difficulty: "beginner",
        count: 3,
      }),
    );

    await screen.findByRole("button", { name: "Generate" });
    select("Quiz type", "vocabulary");
    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    await waitFor(() =>
      expect(mocks.generateAdminQuizDrafts).toHaveBeenLastCalledWith({
        quizType: "vocabulary",
        detailTag: "word_meaning",
        difficulty: "beginner",
        count: 3,
      }),
    );
  });

  it("shows a migrated detail tag and lets an admin correct it with the answer", async () => {
    const [draft] = fixtures.adminQuizDraftResponse.drafts;
    mocks.generateAdminQuizDrafts.mockResolvedValue({
      drafts: [
        {
          ...draft,
          tag: "missing_word",
          detailTag: "particle_object",
          errorPattern: "omission",
        },
      ],
    });
    render(<AdminQuizzesPage />);
    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    fireEvent.click(await screen.findByRole("button", { name: "Edit" }));

    // Changing only the answer keeps the stored classification.
    fireEvent.click(screen.getByLabelText("Correct choice 4"));
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
    await screen.findByText("Changes saved.");
    const firstUpdate = mocks.updateAdminQuiz.mock.calls[0][1];
    expect(firstUpdate).toMatchObject({
      detailTag: "particle_object",
      errorPattern: "omission",
    });
    expect(firstUpdate).not.toHaveProperty("tag");
    expect(screen.getAllByText("Object particle (을/를)").length).toBe(2);

    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    expect(optionsOf("Detail tag", 1)).not.toContain("");
    select("Detail tag", "particle_topic", 1);
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
    await screen.findByText("Changes saved.");
    expect(mocks.updateAdminQuiz.mock.calls[1][1]).toMatchObject({
      detailTag: "particle_topic",
      errorPattern: "omission",
    });
  });

  it("keeps sending the tag for a draft without a detail tag", async () => {
    const draft = {
      ...fixtures.adminQuizDraftResponse.drafts[0],
      tag: "missing_word",
      detailTag: undefined,
      errorPattern: "omission",
    };
    mocks.generateAdminQuizDrafts.mockResolvedValue({ drafts: [draft] });
    render(<AdminQuizzesPage />);
    fireEvent.click(screen.getByRole("button", { name: "Generate" }));
    expect(
      await screen.findByText("Missing Word · No detail tag"),
    ).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    expect(optionsOf("Detail tag", 1)).toContain("");

    fireEvent.click(screen.getByRole("button", { name: "Approve" }));
    await screen.findByText("Quiz approved.");
    const update = mocks.updateAdminQuiz.mock.calls[0][1];
    expect(update).toMatchObject({ tag: "missing_word", status: "approved" });
    expect(update).not.toHaveProperty("detailTag");
    expect(update).not.toHaveProperty("errorPattern");
  });

  it("fills an unclassified quiz with a compatible detail tag", async () => {
    mocks.getUnclassifiedAdminQuizzes.mockResolvedValue({
      quizzes: [unclassifiedQuiz],
      nextCursor: null,
    });
    mocks.classifyAdminQuiz.mockResolvedValue(
      fixtures.adminQuizClassificationResponse,
    );
    render(<AdminQuizzesPage />);

    const save = await screen.findByRole("button", { name: "Save detail tag" });
    expect(save).toHaveProperty("disabled", true);
    expect(optionsOf("Detail tag", 1)).toEqual([
      "",
      "word_meaning",
      "word_collocation",
    ]);
    select("Detail tag", "word_collocation", 1);
    expect(optionsOf("Error pattern", 1)).toEqual(["omission"]);
    fireEvent.click(save);

    expect(
      await screen.findByText("Quiz 3002: Detail tag saved."),
    ).toBeTruthy();
    expect(mocks.classifyAdminQuiz).toHaveBeenCalledWith("3002", {
      detailTag: "word_collocation",
      errorPattern: "omission",
    });
    expect(
      screen.getByText("Every approved quiz has a detail tag."),
    ).toBeTruthy();
  });

  it("offers patterns that keep the approved tag", async () => {
    mocks.getUnclassifiedAdminQuizzes.mockResolvedValue({
      quizzes: [
        { ...unclassifiedQuiz, tag: "word_choice", errorPattern: undefined },
        { ...unclassifiedQuiz, id: "3003", errorPattern: undefined },
        { ...unclassifiedQuiz, id: "3004", tag: "spacing" },
      ],
      nextCursor: null,
    });
    render(<AdminQuizzesPage />);
    await screen.findByText("Quiz 3003");

    select("Detail tag", "word_meaning", 1);
    expect(optionsOf("Error pattern", 1)).toEqual([
      "",
      "addition",
      "substitution",
      "misformation",
    ]);
    select("Detail tag", "word_meaning", 2);
    expect(optionsOf("Error pattern", 2)).toEqual(["omission"]);
    expect(screen.getByText(/needs a new revision/)).toBeTruthy();
  });

  it("keeps a quiz after a failure and removes one that is already classified", async () => {
    mocks.getUnclassifiedAdminQuizzes.mockResolvedValue({
      quizzes: [unclassifiedQuiz],
      nextCursor: null,
    });
    mocks.classifyAdminQuiz
      .mockRejectedValueOnce(new Error("Quiz classification is unavailable."))
      .mockRejectedValueOnce(
        new ApiRequestError(
          "Quiz already has a detail tag.",
          409,
          "classification_already_set",
        ),
      );
    render(<AdminQuizzesPage />);
    const save = await screen.findByRole("button", { name: "Save detail tag" });
    select("Detail tag", "word_meaning", 1);
    fireEvent.click(save);
    expect((await screen.findByRole("alert")).textContent).toBe(
      "Quiz classification is unavailable.",
    );

    fireEvent.click(screen.getByRole("button", { name: "Save detail tag" }));
    expect(
      await screen.findByText("Quiz 3002: Quiz already has a detail tag."),
    ).toBeTruthy();
    expect(screen.queryByText("Quiz 3002")).toBeNull();
  });

  it("moves focus and the result to the next quiz, then to the heading", async () => {
    mocks.getUnclassifiedAdminQuizzes.mockResolvedValue({
      quizzes: [unclassifiedQuiz, { ...unclassifiedQuiz, id: "3003" }],
      nextCursor: null,
    });
    mocks.classifyAdminQuiz.mockResolvedValue(
      fixtures.adminQuizClassificationResponse,
    );
    render(<AdminQuizzesPage />);
    await screen.findByText("Quiz 3003");

    async function saveFirst(result: string) {
      select("Detail tag", "word_meaning", 1);
      const [save] = screen.getAllByRole("button", { name: "Save detail tag" });
      save.focus();
      fireEvent.click(save);
      return screen.findByText(result);
    }

    const result = await saveFirst("Quiz 3002: Detail tag saved.");
    const nextField = screen.getAllByLabelText("Detail tag")[1];
    expect(nextField.id).toBe("unclassified-3003-detail-tag");
    await waitFor(() => expect(document.activeElement).toBe(nextField));
    expect(nextField.closest("form")?.contains(result)).toBe(true);

    await saveFirst("Quiz 3003: Detail tag saved.");
    await waitFor(() =>
      expect(document.activeElement).toBe(
        screen.getByRole("heading", { name: "Unclassified" }),
      ),
    );
  });

  it("does not take focus from a field the admin moved to while saving", async () => {
    const saving = deferred<typeof fixtures.adminQuizClassificationResponse>();
    mocks.getUnclassifiedAdminQuizzes.mockResolvedValue({
      quizzes: [unclassifiedQuiz],
      nextCursor: null,
    });
    mocks.classifyAdminQuiz.mockReturnValue(saving.promise);
    render(<AdminQuizzesPage />);
    const save = await screen.findByRole("button", { name: "Save detail tag" });
    select("Detail tag", "word_meaning", 1);
    fireEvent.click(save);
    const instruction = screen.getByLabelText("Instruction");
    instruction.focus();

    await act(async () => {
      saving.resolve(fixtures.adminQuizClassificationResponse);
      await saving.promise;
    });
    expect(screen.getByText("Quiz 3002: Detail tag saved.")).toBeTruthy();
    expect(document.activeElement).toBe(instruction);
  });

  it("reports a load failure, retries, and appends the next page", async () => {
    mocks.getUnclassifiedAdminQuizzes
      .mockRejectedValueOnce(new Error("Unclassified quizzes are unavailable."))
      .mockResolvedValueOnce({
        quizzes: [unclassifiedQuiz],
        nextCursor: "next",
      })
      .mockResolvedValueOnce({
        quizzes: [{ ...unclassifiedQuiz, id: "3003" }],
        nextCursor: null,
      });
    render(<AdminQuizzesPage />);
    expect(
      await screen.findByText("Unclassified quizzes are unavailable."),
    ).toBeTruthy();
    expect(
      screen.queryByText("Every approved quiz has a detail tag."),
    ).toBeNull();

    fireEvent.click(
      screen.getByRole("button", { name: "Refresh unclassified quizzes" }),
    );
    fireEvent.click(await screen.findByRole("button", { name: "Load more" }));
    expect(await screen.findByText("Quiz 3003")).toBeTruthy();
    expect(screen.getByText("Quiz 3002")).toBeTruthy();
    expect(mocks.getUnclassifiedAdminQuizzes).toHaveBeenLastCalledWith("next");
    expect(screen.queryByRole("button", { name: "Load more" })).toBeNull();
  });
});
