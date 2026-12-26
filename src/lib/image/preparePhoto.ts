// Vercel refuses request bodies over about 4.5 MB before they reach the backend.
// The rest is room for the multipart form around the photo.
export const MAX_PHOTO_BYTES = 4_000_000;
// The backend shrinks every photo to this before reading it, so nothing more is lost.
const MAX_PHOTO_DIMENSION = 2048;
const JPEG_QUALITY = 0.9;

export class PhotoTooLargeError extends Error {
  constructor() {
    super(
      "This photo is too large. Please choose a JPEG, PNG, or WebP smaller than 4 MB.",
    );
    this.name = "PhotoTooLargeError";
  }
}

/** Returns the photo as it is, or a smaller JPEG if it is too large to upload. */
export async function preparePhoto(photo: File): Promise<File> {
  if (photo.size <= MAX_PHOTO_BYTES) {
    return photo;
  }
  const smaller = await shrink(photo).catch(() => null);
  if (!smaller || smaller.size > MAX_PHOTO_BYTES) {
    throw new PhotoTooLargeError();
  }
  return new File([smaller], "photo.jpg", { type: "image/jpeg" });
}

async function shrink(photo: File): Promise<Blob | null> {
  // The JPEG has no EXIF data, so the rotation must be applied here.
  const bitmap = await createImageBitmap(photo, {
    imageOrientation: "from-image",
  });
  try {
    const scale = Math.min(
      1,
      MAX_PHOTO_DIMENSION / Math.max(bitmap.width, bitmap.height),
    );
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(bitmap.width * scale));
    canvas.height = Math.max(1, Math.round(bitmap.height * scale));
    const context = canvas.getContext("2d");
    if (!context) {
      return null;
    }
    // JPEG has no transparency; without this, writing on it could turn black on black.
    context.fillStyle = "#fff";
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.imageSmoothingQuality = "high";
    context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    return await new Promise((resolve) =>
      canvas.toBlob(resolve, "image/jpeg", JPEG_QUALITY),
    );
  } finally {
    bitmap.close();
  }
}
