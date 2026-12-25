import { execFile } from "node:child_process";
import { readdir, readFile, rm, writeFile } from "node:fs/promises";
import path from "node:path";
import { promisify } from "node:util";

const UPLOAD_TIMEOUT_MS = 120_000;
const SOURCE_MAP_COMMENT =
  /(?:^|\n)(?:\/\/[#@] sourceMappingURL=\S+|\/\*[#@] sourceMappingURL=[^\s*]+\s*\*\/)[ \t]*(?=\n|$)/g;

type SourceMapOptions = {
  projectDir: string;
  distDir: string;
  release: string;
};

type Upload = (directory: string, options: SourceMapOptions) => Promise<void>;

/**
 * Uploads the source maps, then removes them from the public files. A failed
 * upload only makes stack traces harder to read, so it does not stop the
 * deployment. A failed removal would publish the source, so it fails the build.
 */
export async function uploadAndRemoveSourceMaps(
  options: SourceMapOptions,
  upload: Upload = uploadWithSentryCli,
) {
  const publicDirectory = path.join(options.distDir, "static");
  try {
    await upload(publicDirectory, options);
    await upload(path.join(options.distDir, "server"), options);
  } catch (error) {
    console.warn(
      "Source map upload failed. The build continues without readable stack traces.",
      (error as { stderr?: string }).stderr?.trim() || error,
    );
  }
  await removeSourceMaps(publicDirectory);
}

async function removeSourceMaps(directory: string) {
  const entries = await readdir(directory, { recursive: true });
  await Promise.all(
    entries.map(async (entry) => {
      const file = path.join(directory, entry);
      if (file.endsWith(".map")) {
        await rm(file);
      } else if (/\.(?:js|css)$/.test(file)) {
        const content = await readFile(file, "utf8");
        const stripped = content.replace(SOURCE_MAP_COMMENT, "");
        if (stripped !== content) await writeFile(file, stripped);
      }
    }),
  );
}

async function uploadWithSentryCli(
  directory: string,
  { projectDir, release }: SourceMapOptions,
) {
  await promisify(execFile)(
    process.execPath,
    [
      path.join(projectDir, "node_modules/@sentry/cli/dist/bin.cjs"),
      "sourcemap",
      "upload",
      directory,
      ...(release ? ["--release", release] : []),
      "--no-wait",
    ],
    {
      timeout: UPLOAD_TIMEOUT_MS,
      env: {
        ...process.env,
        // Use the build's token, and send Sentry nothing about the build itself.
        SENTRY_FORCE_ENV_TOKEN: "1",
        SENTRY_CLI_NO_TELEMETRY: "1",
        SENTRY_CLI_NO_UPDATE_CHECK: "1",
      },
    },
  );
}
