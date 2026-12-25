import {
  SDK_VERSION,
  type DebugImage,
  type ErrorEvent,
  type StackFrame,
} from "@sentry/core";

const ERROR_TYPE = /^[A-Za-z]{0,60}(?:Error|Exception|Rejection)$/;
const FUNCTION_NAME = /^[\w$.<>()[\]/ -]{1,200}$/;
const DEBUG_ID = /^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i;
const REACT_ERROR = /^Minified React error #(\d{1,4});/;
const NEXT_ERROR_CODE = /^E\d{1,5}$/;
const NETWORK_ERROR_CODE = /^(?:E[A-Z]{3,20}|(?:UND_)?ERR_[A-Z_]{3,40})$/;

export type FrameLocation = { filename: string; inApp: boolean };

export type SafeEventContext = {
  platform: "javascript" | "node";
  release: string | undefined;
  environment: string;
  route: string;
  contexts?: ErrorEvent["contexts"];
  /** Returns null for every file that is not a known build output. */
  locateFrame: (filename: string) => FrameLocation | null;
};

/**
 * Builds the event that leaves the app from an allowlist. Everything that is
 * not copied here (messages, users, requests, breadcrumbs, tags) is dropped.
 */
export function buildSafeEvent(
  event: ErrorEvent,
  originalException: unknown,
  context: SafeEventContext,
): ErrorEvent {
  const { locateFrame } = context;
  const code = diagnosticCode(originalException);

  return {
    type: undefined,
    event_id: event.event_id,
    timestamp: event.timestamp,
    platform: context.platform,
    sdk: {
      name: `sentry.javascript.${context.platform === "node" ? "node" : "browser"}`,
      version: SDK_VERSION,
      settings: { infer_ip: "never" },
    },
    level: "error",
    release: context.release,
    environment: context.environment,
    transaction: context.route,
    contexts: context.contexts,
    exception: {
      values: (event.exception?.values ?? []).map((exception) => ({
        type: ERROR_TYPE.test(exception.type ?? "") ? exception.type : "Error",
        ...(code ? { value: code } : {}),
        stacktrace: {
          frames: (exception.stacktrace?.frames ?? []).flatMap((frame) =>
            safeFrame(frame, locateFrame),
          ),
        },
      })),
    },
    debug_meta: {
      images: (event.debug_meta?.images ?? []).flatMap((image) =>
        safeDebugImage(image, locateFrame),
      ),
    },
  };
}

/**
 * Messages are dropped because they can quote user text. Framework and network
 * errors are unreadable without their code, so only a known code is kept.
 */
function diagnosticCode(error: unknown) {
  if (!(error instanceof Error)) return undefined;

  const reactCode = REACT_ERROR.exec(error.message)?.[1];
  if (reactCode) return `Minified React error #${reactCode}`;

  const nextCode = readCode(error, "__NEXT_ERROR_CODE", NEXT_ERROR_CODE);
  if (nextCode) return `Next.js error ${nextCode}`;

  // A failed fetch has neither a useful stack nor type, only a cause.
  return (
    readCode(error, "code", NETWORK_ERROR_CODE) ??
    readCode(error.cause, "code", NETWORK_ERROR_CODE)
  );
}

function readCode(source: unknown, key: string, pattern: RegExp) {
  if (typeof source !== "object" || source === null) return undefined;
  const code = (source as Record<string, unknown>)[key];
  return typeof code === "string" && pattern.test(code) ? code : undefined;
}

function safeFrame(
  frame: StackFrame,
  locateFrame: SafeEventContext["locateFrame"],
): StackFrame[] {
  const location = frame.filename ? locateFrame(frame.filename) : null;
  if (!location) return [];

  return [
    {
      filename: location.filename,
      in_app: location.inApp,
      function:
        frame.function && FUNCTION_NAME.test(frame.function)
          ? frame.function
          : undefined,
      lineno: safePosition(frame.lineno),
      colno: safePosition(frame.colno),
    },
  ];
}

function safePosition(value: unknown) {
  return typeof value === "number" && Number.isInteger(value)
    ? value
    : undefined;
}

/** Debug ids are random build ids that link a frame to its source map. */
function safeDebugImage(
  image: DebugImage,
  locateFrame: SafeEventContext["locateFrame"],
): DebugImage[] {
  if (image.type !== "sourcemap" || !DEBUG_ID.test(image.debug_id)) return [];
  const location = locateFrame(image.code_file);
  return location
    ? [
        {
          type: "sourcemap",
          code_file: location.filename,
          debug_id: image.debug_id,
        },
      ]
    : [];
}
