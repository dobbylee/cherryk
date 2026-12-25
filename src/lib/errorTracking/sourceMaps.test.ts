import {
  mkdir,
  mkdtemp,
  readdir,
  readFile,
  rm,
  writeFile,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { uploadAndRemoveSourceMaps } from "./sourceMaps";

let distDir: string;

beforeEach(async () => {
  distDir = await mkdtemp(path.join(tmpdir(), "cherryk-source-maps-"));
  const chunks = path.join(distDir, "static/chunks");
  await mkdir(chunks, { recursive: true });
  await writeFile(
    path.join(chunks, "a.js"),
    'const s="//# sourceMappingURL=x";\n\n//# debugId=1\n//# sourceMappingURL=a.js.map',
  );
  await writeFile(path.join(chunks, "a.js.map"), "{}");
  await writeFile(
    path.join(chunks, "b.css"),
    "a{color:red}\n/*# sourceMappingURL=b.css.map*/",
  );
  await writeFile(path.join(chunks, "b.css.map"), "{}");
});

afterEach(async () => {
  vi.restoreAllMocks();
  await rm(distDir, { recursive: true });
});

describe("uploadAndRemoveSourceMaps", () => {
  it("removes public source maps after the upload", async () => {
    const mapsAtUpload: string[] = [];
    await run(async (directory) => {
      if (directory.endsWith("static")) {
        mapsAtUpload.push(...(await readdir(path.join(directory, "chunks"))));
      }
    });

    expect(mapsAtUpload).toContain("a.js.map");
    await expectNoPublicSourceMaps();
  });

  it("removes public source maps and continues when the upload fails", async () => {
    const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
    await run(async () => {
      throw new Error("upload failed");
    });

    expect(warn).toHaveBeenCalledOnce();
    await expectNoPublicSourceMaps();
  });

  it("fails the build when the maps cannot be removed", async () => {
    await rm(path.join(distDir, "static"), { recursive: true });

    await expect(run(async () => {})).rejects.toThrow();
  });
});

function run(upload: (directory: string) => Promise<void>) {
  return uploadAndRemoveSourceMaps(
    { projectDir: distDir, distDir, release: "abc123" },
    upload,
  );
}

async function expectNoPublicSourceMaps() {
  const chunks = path.join(distDir, "static/chunks");
  expect((await readdir(chunks)).sort()).toEqual(["a.js", "b.css"]);
  expect(await readFile(path.join(chunks, "a.js"), "utf8")).toBe(
    'const s="//# sourceMappingURL=x";\n\n//# debugId=1',
  );
  expect(await readFile(path.join(chunks, "b.css"), "utf8")).toBe(
    "a{color:red}",
  );
}
