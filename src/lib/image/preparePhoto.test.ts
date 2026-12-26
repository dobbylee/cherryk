// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  MAX_PHOTO_BYTES,
  PhotoTooLargeError,
  preparePhoto,
} from "./preparePhoto";

const photo = (size: number, type = "image/png") =>
  new File([new Uint8Array(size)], "writing.png", { type });

describe("preparePhoto", () => {
  const close = vi.fn();
  const context = { fillStyle: "", fillRect: vi.fn(), drawImage: vi.fn() };
  let encoded: Blob | null;

  beforeEach(() => {
    vi.clearAllMocks();
    encoded = new Blob([new Uint8Array(1000)], { type: "image/jpeg" });
    vi.stubGlobal(
      "createImageBitmap",
      vi.fn(async () => ({ width: 3000, height: 4000, close })),
    );
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(
      context as unknown as CanvasRenderingContext2D,
    );
    vi.spyOn(HTMLCanvasElement.prototype, "toBlob").mockImplementation(
      (callback) => callback(encoded),
    );
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("keeps a photo that is small enough", async () => {
    const small = photo(MAX_PHOTO_BYTES);
    expect(await preparePhoto(small)).toBe(small);
    expect(createImageBitmap).not.toHaveBeenCalled();
  });

  it("turns a larger one into an upright JPEG of the size the backend reads", async () => {
    const large = photo(MAX_PHOTO_BYTES + 1);
    const prepared = await preparePhoto(large);
    expect(prepared.type).toBe("image/jpeg");
    expect(prepared.size).toBe(1000);
    expect(createImageBitmap).toHaveBeenCalledWith(large, {
      imageOrientation: "from-image",
    });
    expect(context.drawImage).toHaveBeenCalledWith(
      expect.anything(),
      0,
      0,
      1536,
      2048,
    );
    // The white background comes first, or it would cover the photo.
    expect(context.fillStyle).toBe("#fff");
    expect(context.fillRect).toHaveBeenCalledWith(0, 0, 1536, 2048);
    expect(context.fillRect.mock.invocationCallOrder[0]).toBeLessThan(
      context.drawImage.mock.invocationCallOrder[0],
    );
    expect(HTMLCanvasElement.prototype.toBlob).toHaveBeenCalledWith(
      expect.any(Function),
      "image/jpeg",
      0.9,
    );
    expect(close).toHaveBeenCalledOnce();
  });

  it.each([
    ["cannot be opened", () => vi.stubGlobal("createImageBitmap", undefined)],
    ["cannot be encoded", () => (encoded = null)],
    ["is still too large", () => (encoded = photo(MAX_PHOTO_BYTES + 1))],
  ])("says that a photo is too large when it %s", async (_, prepare) => {
    prepare();
    await expect(preparePhoto(photo(MAX_PHOTO_BYTES + 1))).rejects.toThrow(
      PhotoTooLargeError,
    );
  });
});
