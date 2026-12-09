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

export interface WorkspaceItem {
  id: string;
  title: string;
  content: string;
  fileType: WorkspaceFileType;
  extension: string;
  mimeType: string;
  description: string;
  fileName: string;
  sizeBytes: number;
  downloadUrl: string;
  createdAt: number;
  updatedAt: number;
}

export interface ImageGenerationNotice {
  configured: boolean;
  providerName: string;
  refinedPrompt: string;
  message: string;
  item?: WorkspaceItem;
}

const WORKSPACE_STORAGE_KEY = "sd_assistant_workspace_v1";

export function loadWorkspaceItems(): WorkspaceItem[] {
  try {
    const raw = localStorage.getItem(WORKSPACE_STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? (parsed as WorkspaceItem[]) : [];
  } catch {
    return [];
  }
}

export function saveWorkspaceItems(items: WorkspaceItem[]) {
  try {
    localStorage.setItem(WORKSPACE_STORAGE_KEY, JSON.stringify(items));
  } catch {
    // ignore storage quota errors
  }
}

export async function generateWorkspaceItemViaApi(params: {
  request: string;
  title: string;
  fileType: string;
  description?: string;
}): Promise<WorkspaceItem> {
  const res = await fetch("/api/workspace/generate", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(params),
  });
  const data = await res.json();
  if (!res.ok) {
    throw new Error(data.error || "Failed to generate workspace output.");
  }
  return data as WorkspaceItem;
}

export async function saveManualWorkspaceFileViaApi(params: {
  id?: string;
  title: string;
  content: string;
  fileType: string;
  description?: string;
  previousFileName?: string;
}): Promise<WorkspaceItem> {
  const res = await fetch("/api/workspace/save-file", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(params),
  });
  const data = await res.json();
  if (!res.ok) {
    throw new Error(data.error || "Failed to save workspace file.");
  }
  return {
    ...(data as WorkspaceItem),
    description: params.description || `Saved .${data.extension} file`,
    createdAt: Date.now(),
  };
}

export async function deleteWorkspaceFileOnServer(fileName: string) {
  if (!fileName) return;
  try {
    await fetch(`/api/workspace/files/${encodeURIComponent(fileName)}`, {
      method: "DELETE",
    });
  } catch {
    // ignore cleanup error
  }
}

export async function requestImageGenerationViaApi(
  promptRequest: string
): Promise<ImageGenerationNotice> {
  const res = await fetch("/api/workspace/generate-image", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ promptRequest }),
  });
  const data = await res.json();
  if (!res.ok) {
    throw new Error(data.error || "Image generation request failed.");
  }
  if (!data.configured) {
    return {
      configured: false,
      providerName: data.providerName || "Unconfigured",
      refinedPrompt: data.refinedPrompt || promptRequest,
      message: data.message,
    };
  }
  const item: WorkspaceItem = {
    id: data.id,
    title: data.title,
    content: data.refinedPrompt,
    fileType: "image",
    extension: data.fileName.endsWith(".jpg") ? "jpg" : "png",
    mimeType: data.mimeType || "image/png",
    description: `Generated via ${data.providerName}`,
    fileName: data.fileName,
    sizeBytes: data.sizeBytes,
    downloadUrl: data.downloadUrl,
    createdAt: data.createdAt || Date.now(),
    updatedAt: data.createdAt || Date.now(),
  };
  return {
    configured: true,
    providerName: data.providerName,
    refinedPrompt: data.refinedPrompt,
    message: data.message,
    item,
  };
}

export async function shareWorkspaceItemNatively(
  item: WorkspaceItem
): Promise<{ ok: boolean; message: string }> {
  try {
    const nav = navigator as Navigator & {
      canShare?: (data: ShareData) => boolean;
    };

    // Attempt real File share first via Web Share API Level 2 (works on Android Chrome / mobile)
    if (typeof nav.share === "function" && item.downloadUrl) {
      try {
        const resp = await fetch(item.downloadUrl);
        if (resp.ok) {
          const blob = await resp.blob();
          const file = new File([blob], item.fileName, { type: item.mimeType });
          if (nav.canShare && nav.canShare({ files: [file] })) {
            await nav.share({
              title: item.title,
              text: item.description,
              files: [file],
            });
            return { ok: true, message: `Shared ${item.fileName}.` };
          }
        }
      } catch {
        // fall through to text share
      }

      if (item.fileType !== "image") {
        try {
          await nav.share({
            title: item.title,
            text: item.content,
          });
          return { ok: true, message: `Shared "${item.title}" via Sharesheet.` };
        } catch (err) {
          if (err instanceof DOMException && err.name === "AbortError") {
            return { ok: false, message: "Share cancelled." };
          }
        }
      }
    }

    // Fallback on desktop browsers without Web Share: copy selectable text or trigger file download
    if (item.fileType !== "image" && navigator.clipboard) {
      await navigator.clipboard.writeText(item.content);
      return {
        ok: true,
        message: "Copied content to clipboard (native Sharesheet is available on Android).",
      };
    }

    const link = document.createElement("a");
    link.href = `${item.downloadUrl}?download=1`;
    link.download = item.fileName;
    link.click();
    return {
      ok: true,
      message: `Downloaded ${item.fileName} for sharing.`,
    };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : "Unable to share item.",
    };
  }
}
