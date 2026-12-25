import { createTransport, type BaseTransportOptions } from "@sentry/core";

export const DSN = "https://public@errors.example.test/1";

export const SECRETS = {
  email: "learner@example.com",
  sentence: "저는 어제 학교에 갔어요",
  cookie: "CHERRYK_SESSION=cookie-secret",
  token: "bearer-secret-token",
  query: "query-secret",
  body: "request-body-secret",
  message: "message-secret",
};

export const SECRET_MESSAGE = Object.values(SECRETS).join(" ");

/** Records the serialized envelopes exactly as they would leave the app. */
export function createRecordingTransport() {
  const sent: string[] = [];
  const makeTransport = (options: BaseTransportOptions) =>
    createTransport(options, async ({ body }) => {
      sent.push(
        typeof body === "string" ? body : new TextDecoder().decode(body),
      );
      return { statusCode: 200 };
    });
  return { sent, makeTransport };
}

export function parseEnvelope(envelope: string) {
  return envelope
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
}

export function findSecrets(text: string) {
  return Object.values(SECRETS).filter((secret) => text.includes(secret));
}

/** The SDK keeps its scopes and current client on one global object. */
export function resetSdkState() {
  Reflect.deleteProperty(globalThis, "__SENTRY__");
}
