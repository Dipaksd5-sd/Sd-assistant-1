import fs from "fs";
import path from "path";
import { fileURLToPath } from "url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
export const GENERATED_FILES_DIR = path.resolve(
  __dirname,
  "../../generated-workspace-files"
);

export type WorkspaceFileType =
  | "prompt"
  | "script"
  | "html"
  | "css"
  | "js"
  | "python"
  | "kotlin"
  | "txt"
  | "markdown"
  | "pdf"
  | "json"
  | "image";

export interface FileTypeSpec {
  extension: string;
  mimeType: string;
  label: string;
}

export const FILE_TYPE_SPECS: Record<WorkspaceFileType, FileTypeSpec> = {
  prompt: { extension: "txt", mimeType: "text/plain", label: "Prompt (.txt)" },
  script: { extension: "txt", mimeType: "text/plain", label: "Script (.txt)" },
  html: { extension: "html", mimeType: "text/html", label: "HTML (.html)" },
  css: { extension: "css", mimeType: "text/css", label: "CSS (.css)" },
  js: {
    extension: "js",
    mimeType: "application/javascript",
    label: "JavaScript (.js)",
  },
  python: { extension: "py", mimeType: "text/x-python", label: "Python (.py)" },
  kotlin: { extension: "kt", mimeType: "text/x-kotlin", label: "Kotlin (.kt)" },
  txt: { extension: "txt", mimeType: "text/plain", label: "Text (.txt)" },
  markdown: {
    extension: "md",
    mimeType: "text/markdown",
    label: "Markdown (.md)",
  },
  pdf: {
    extension: "pdf",
    mimeType: "application/pdf",
    label: "PDF Document (.pdf)",
  },
  json: {
    extension: "json",
    mimeType: "application/json",
    label: "JSON (.json)",
  },
  image: { extension: "png", mimeType: "image/png", label: "Image (.png)" },
};

export function normalizeFileType(raw?: string): WorkspaceFileType {
  const val = (raw ?? "txt").toLowerCase().trim();
  if (val in FILE_TYPE_SPECS) return val as WorkspaceFileType;
  if (val === "javascript" || val === "ts") return "js";
  if (val === "py") return "python";
  if (val === "kt") return "kotlin";
  if (val === "md") return "markdown";
  if (val === "code") return "txt";
  return "txt";
}

function sanitizeFileSlug(input: string): string {
  const slug = input
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "")
    .slice(0, 48);
  return slug || "sd-output";
}

function escapePdfText(text: string): string {
  return text
    .replace(/\\/g, "\\\\")
    .replace(/\(/g, "\\(")
    .replace(/\)/g, "\\)")
    .replace(/[^\x20-\x7E]/g, " ");
}

/**
 * Generates a real, spec-compliant PDF 1.4 binary buffer from text content
 * with multi-page wrapping so downloaded .pdf files open cleanly in any PDF viewer.
 */
export function buildRealPdfBuffer(title: string, content: string): Buffer {
  const maxCharsPerLine = 84;
  const rawLines = `${title}\n${"=".repeat(Math.min(title.length, 50))}\n\n${content}`.split(
    /\r?\n/
  );
  const wrappedLines: string[] = [];
  for (const raw of rawLines) {
    if (raw.length <= maxCharsPerLine) {
      wrappedLines.push(raw);
    } else {
      let remaining = raw;
      while (remaining.length > maxCharsPerLine) {
        wrappedLines.push(remaining.slice(0, maxCharsPerLine));
        remaining = remaining.slice(maxCharsPerLine);
      }
      if (remaining.length > 0) wrappedLines.push(remaining);
    }
  }

  const linesPerPage = 46;
  const pages: string[][] = [];
  for (let i = 0; i < wrappedLines.length; i += linesPerPage) {
    pages.push(wrappedLines.slice(i, i + linesPerPage));
  }
  if (pages.length === 0) pages.push([title || "SD Assistant Document"]);

  // Object 1: Catalog, Object 2: Pages, Object 3: Font
  // Then pairs of (Page object, Content stream object)
  const objects: string[] = [];
  const pageObjectIds: number[] = [];

  objects.push("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
  objects.push(""); // placeholder for Pages object 2
  objects.push(
    "3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n"
  );

  let nextObjId = 4;
  for (const pageLines of pages) {
    const pageId = nextObjId++;
    const contentId = nextObjId++;
    pageObjectIds.push(pageId);

    const streamLines: string[] = [
      "BT",
      "/F1 11 Tf",
      "48 750 Td",
      "15 TL",
    ];
    for (let idx = 0; idx < pageLines.length; idx++) {
      const escaped = escapePdfText(pageLines[idx]);
      streamLines.push(idx === 0 ? `(${escaped}) Tj` : `T* (${escaped}) Tj`);
    }
    streamLines.push("ET");
    const streamBody = streamLines.join("\n");

    objects.push(
      `${pageId} 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents ${contentId} 0 R >>\nendobj\n`
    );
    objects.push(
      `${contentId} 0 obj\n<< /Length ${Buffer.byteLength(streamBody, "utf8")} >>\nstream\n${streamBody}\nendstream\nendobj\n`
    );
  }

  const kidsRef = pageObjectIds.map((id) => `${id} 0 R`).join(" ");
  objects[1] = `2 0 obj\n<< /Type /Pages /Kids [ ${kidsRef} ] /Count ${pageObjectIds.length} >>\nendobj\n`;

  const chunks: Buffer[] = [Buffer.from("%PDF-1.4\n", "utf8")];
  const offsets: number[] = [0];
  let byteOffset = chunks[0].length;

  for (const obj of objects) {
    offsets.push(byteOffset);
    const buf = Buffer.from(obj, "utf8");
    chunks.push(buf);
    byteOffset += buf.length;
  }

  const xrefOffset = byteOffset;
  let xref = `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n`;
  for (let i = 1; i <= objects.length; i++) {
    xref += `${String(offsets[i]).padStart(10, "0")} 00000 n \n`;
  }
  xref += `trailer\n<< /Size ${objects.length + 1} /Root 1 0 R >>\nstartxref\n${xrefOffset}\n%%EOF\n`;
  chunks.push(Buffer.from(xref, "utf8"));

  return Buffer.concat(chunks);
}

export interface WrittenWorkspaceFile {
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  downloadUrl: string;
}

export function writeRealWorkspaceFile(
  id: string,
  title: string,
  fileType: WorkspaceFileType,
  content: string
): WrittenWorkspaceFile {
  fs.mkdirSync(GENERATED_FILES_DIR, { recursive: true });
  const spec = FILE_TYPE_SPECS[fileType] ?? FILE_TYPE_SPECS.txt;
  const safeId = id.replace(/[^a-zA-Z0-9_-]/g, "").slice(0, 24) || "file";
  const slug = sanitizeFileSlug(title);
  const fileName = `${slug}-${safeId}.${spec.extension}`;
  const fullPath = path.join(GENERATED_FILES_DIR, fileName);

  const payload: Buffer =
    fileType === "pdf"
      ? buildRealPdfBuffer(title, content)
      : Buffer.from(content, "utf8");

  fs.writeFileSync(fullPath, payload);

  return {
    fileName,
    mimeType: spec.mimeType,
    sizeBytes: payload.length,
    downloadUrl: `/api/workspace/files/${encodeURIComponent(fileName)}`,
  };
}

export function deleteRealWorkspaceFile(fileName?: string | null): boolean {
  if (!fileName || fileName.includes("..") || fileName.includes("/") || fileName.includes("\\")) {
    return false;
  }
  const fullPath = path.resolve(GENERATED_FILES_DIR, fileName);
  if (!fullPath.startsWith(GENERATED_FILES_DIR + path.sep)) return false;
  if (fs.existsSync(fullPath)) {
    fs.unlinkSync(fullPath);
    return true;
  }
  return false;
}

export function resolveSafeWorkspaceFilePath(fileName: string): string | null {
  if (!fileName || fileName.includes("..") || fileName.includes("/") || fileName.includes("\\")) {
    return null;
  }
  const fullPath = path.resolve(GENERATED_FILES_DIR, fileName);
  if (!fullPath.startsWith(GENERATED_FILES_DIR + path.sep)) return null;
  if (!fs.existsSync(fullPath) || !fs.statSync(fullPath).isFile()) return null;
  return fullPath;
}
