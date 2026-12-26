import {
  CorrectionDetailResponseSchema,
  CorrectionHistoryResponseSchema,
  CorrectionResponseSchema,
  type CorrectionInput,
} from "@/lib/contracts/correction";
import { fetchJson, fetchNoContent } from "./client";

export function submitCorrection(input: CorrectionInput) {
  return fetchJson("/api/v1/corrections", CorrectionResponseSchema, {
    method: "POST",
    body: JSON.stringify(input),
  });
}

export function fetchCorrectionHistory(cursor: string | null) {
  const query = new URLSearchParams({ limit: "10" });
  if (cursor) query.set("cursor", cursor);
  return fetchJson(
    `/api/v1/corrections?${query}`,
    CorrectionHistoryResponseSchema,
    { cache: "no-store" },
  );
}

export function fetchCorrectionDetail(correctionId: string) {
  return fetchJson(
    `/api/v1/corrections/${encodeURIComponent(correctionId)}`,
    CorrectionDetailResponseSchema,
    { cache: "no-store" },
  );
}

export function deleteCorrection(correctionId: string) {
  return fetchNoContent(
    `/api/v1/corrections/${encodeURIComponent(correctionId)}`,
    { method: "DELETE" },
  );
}
