import { useEffect, useState } from "react";
import {
  Check,
  Copy,
  Download,
  Edit3,
  FileCode2,
  FileText,
  Image as ImageIcon,
  Plus,
  Save,
  Share2,
  Sparkles,
  Trash2,
} from "lucide-react";
import {
  ImageGenerationNotice,
  shareWorkspaceItemNatively,
  WorkspaceFileType,
  WorkspaceItem,
} from "../services/workspaceStore";

interface AIWorkspacePanelProps {
  items: WorkspaceItem[];
  activeItemId: string | null;
  onSelectItem: (id: string | null) => void;
  isGenerating: boolean;
  onGenerateContent: (
    request: string,
    title: string,
    fileType: WorkspaceFileType
  ) => Promise<void>;
  onSaveEdits: (
    item: WorkspaceItem,
    newTitle: string,
    newContent: string
  ) => Promise<void>;
  onDeleteItem: (item: WorkspaceItem) => Promise<void>;
  imageNotice: ImageGenerationNotice | null;
  onGenerateImage: (promptRequest: string) => Promise<void>;
}

const FORMAT_OPTIONS: Array<{ id: WorkspaceFileType; label: string }> = [
  { id: "prompt", label: "Prompt (.txt)" },
  { id: "script", label: "Script (.txt)" },
  { id: "html", label: "HTML (.html)" },
  { id: "css", label: "CSS (.css)" },
  { id: "js", label: "JavaScript (.js)" },
  { id: "python", label: "Python (.py)" },
  { id: "kotlin", label: "Kotlin (.kt)" },
  { id: "markdown", label: "Markdown (.md)" },
  { id: "txt", label: "Text (.txt)" },
  { id: "pdf", label: "PDF (.pdf)" },
  { id: "json", label: "JSON (.json)" },
  { id: "image", label: "Image (Provider)" },
];

export function AIWorkspacePanel({
  items,
  activeItemId,
  onSelectItem,
  isGenerating,
  onGenerateContent,
  onSaveEdits,
  onDeleteItem,
  imageNotice,
  onGenerateImage,
}: AIWorkspacePanelProps) {
  const [requestInput, setRequestInput] = useState("");
  const [format, setFormat] = useState<WorkspaceFileType>("prompt");
  const [isEditing, setIsEditing] = useState(false);
  const [editTitle, setEditTitle] = useState("");
  const [editContent, setEditContent] = useState("");
  const [copied, setCopied] = useState(false);
  const [statusNote, setStatusNote] = useState<string | null>(null);

  const activeItem =
    items.find((i) => i.id === activeItemId) ?? items[0] ?? null;

  useEffect(() => {
    if (activeItem) {
      setEditTitle(activeItem.title);
      setEditContent(activeItem.content);
      setIsEditing(false);
    }
  }, [activeItem?.id]);

  const showToast = (msg: string) => {
    setStatusNote(msg);
    window.setTimeout(() => setStatusNote(null), 2800);
  };

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    const q = requestInput.trim();
    if (!q || isGenerating) return;
    if (format === "image") {
      await onGenerateImage(q);
      setRequestInput("");
      return;
    }
    const autoTitle = q.slice(0, 42);
    await onGenerateContent(q, autoTitle, format);
    setRequestInput("");
  };

  const handleCopy = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      showToast("Copied to clipboard.");
      window.setTimeout(() => setCopied(false), 1600);
    } catch {
      showToast("Select text directly to copy.");
    }
  };

  const handleShare = async (item: WorkspaceItem) => {
    const res = await shareWorkspaceItemNatively(item);
    showToast(res.message);
  };

  const handleSaveChanges = async () => {
    if (!activeItem) return;
    await onSaveEdits(activeItem, editTitle, editContent);
    setIsEditing(false);
    showToast("Saved & updated real file.");
  };

  return (
    <div className="space-y-3">
      {/* Quick Generator Bar */}
      <form
        onSubmit={(e) => void handleCreate(e)}
        className="space-y-2 rounded-2xl border border-[#d6e2f5] bg-white p-3"
      >
        <div className="flex items-center justify-between">
          <span className="text-[11px] font-semibold tracking-wide text-[#1d6fdc] uppercase">
            AI Workspace Generator
          </span>
          <select
            value={format}
            onChange={(e) => setFormat(e.target.value as WorkspaceFileType)}
            aria-label="Output format"
            className="rounded-lg border border-[#d6e2f5] bg-[#f4f7fc] px-2 py-1 text-[11px] font-medium text-[#17212e] outline-none"
          >
            {FORMAT_OPTIONS.map((opt) => (
              <option key={opt.id} value={opt.id}>
                {opt.label}
              </option>
            ))}
          </select>
        </div>

        <div className="flex gap-1.5">
          <input
            type="text"
            value={requestInput}
            onChange={(e) => setRequestInput(e.target.value)}
            placeholder={
              format === "image"
                ? 'Describe image (e.g. "Neon blue orb logo")'
                : 'Ask SD (e.g. "YouTube script" or "HTML portfolio")'
            }
            className="flex-1 rounded-xl border border-[#d6e2f5] bg-[#f8faff] px-2.5 py-2 text-[11.5px] text-[#17212e] outline-none focus:border-[#1d6fdc]"
          />
          <button
            type="submit"
            disabled={isGenerating || !requestInput.trim()}
            className="flex cursor-pointer items-center gap-1 rounded-xl bg-[#1d6fdc] px-3 py-2 text-[11px] font-semibold text-white transition hover:bg-[#175ec0] disabled:opacity-40"
          >
            {isGenerating ? (
              <Sparkles className="h-3.5 w-3.5 animate-pulse" />
            ) : (
              <Plus className="h-3.5 w-3.5" />
            )}
            {isGenerating ? "..." : "Create"}
          </button>
        </div>
      </form>

      {/* Honest ImageGenerationProvider Notice (never fakes images) */}
      {imageNotice && !imageNotice.configured && (
        <div className="rounded-2xl border border-[#f0c78a] bg-[#fff9ef] p-3 text-[#634312]">
          <div className="flex items-center gap-1.5 text-[11px] font-semibold">
            <ImageIcon className="h-3.5 w-3.5" />
            Image Provider Configuration Required ({imageNotice.providerName})
          </div>
          <p className="mt-1 text-[11px] leading-relaxed">
            {imageNotice.message}
          </p>
          {imageNotice.refinedPrompt && (
            <div className="mt-2 rounded-xl bg-white/80 p-2">
              <div className="flex items-center justify-between">
                <span className="text-[10px] font-semibold uppercase text-[#8a611f]">
                  Prepared Image Prompt
                </span>
                <button
                  type="button"
                  onClick={() => void handleCopy(imageNotice.refinedPrompt)}
                  className="cursor-pointer text-[10px] font-semibold text-[#1d6fdc]"
                >
                  Copy Prompt
                </button>
              </div>
              <p className="mt-1 select-text text-[11px] text-[#25364d]">
                {imageNotice.refinedPrompt}
              </p>
            </div>
          )}
        </div>
      )}

      {statusNote && (
        <div className="rounded-xl bg-[#e7f1ff] px-3 py-1.5 text-center text-[11px] font-medium text-[#1d6fdc]">
          {statusNote}
        </div>
      )}

      {/* Active Selectable Output Viewer & Editor */}
      {activeItem ? (
        <div className="space-y-2 rounded-2xl border border-[#d6e2f5] bg-white p-3 shadow-xs">
          <div className="flex items-start justify-between gap-2">
            <div className="min-w-0 flex-1">
              {isEditing ? (
                <input
                  type="text"
                  value={editTitle}
                  onChange={(e) => setEditTitle(e.target.value)}
                  aria-label="Edit item title"
                  className="w-full rounded-lg border border-[#4aaef2] px-2 py-1 text-[12px] font-semibold text-[#17212e] outline-none"
                />
              ) : (
                <h3 className="truncate text-[13px] font-semibold text-[#17212e]">
                  {activeItem.title}
                </h3>
              )}
              <p className="mt-0.5 truncate text-[10px] text-[#667892]">
                {activeItem.fileName} • {(activeItem.sizeBytes / 1024).toFixed(1)} KB •{" "}
                {new Date(activeItem.createdAt).toLocaleDateString()}
              </p>
            </div>
            <span className="shrink-0 rounded-lg bg-[#e7f1ff] px-2 py-0.5 text-[10px] font-semibold uppercase text-[#1d6fdc]">
              .{activeItem.extension}
            </span>
          </div>

          {/* Selectable Content / Image Preview */}
          {activeItem.fileType === "image" ? (
            <div className="space-y-2">
              <img
                src={activeItem.downloadUrl}
                alt={activeItem.title}
                className="max-h-[220px] w-full rounded-xl border border-[#e0e8f5] object-contain bg-[#f4f7fc]"
              />
              <p className="select-text text-[11px] text-[#4f607a]">
                {activeItem.content}
              </p>
            </div>
          ) : isEditing ? (
            <textarea
              value={editContent}
              onChange={(e) => setEditContent(e.target.value)}
              rows={9}
              className="w-full resize-y rounded-xl border border-[#4aaef2] bg-[#f8faff] p-2.5 font-mono text-[11px] leading-relaxed text-[#17212e] outline-none"
            />
          ) : (
            <pre className="max-h-[210px] overflow-auto rounded-xl border border-[#e2e9f5] bg-[#141a26] p-3 font-mono text-[11px] leading-relaxed whitespace-pre-wrap select-text text-[#e6efff]">
              {activeItem.content}
            </pre>
          )}

          {/* Action Bar: Copy, Edit/Save, Download, Share, Delete */}
          <div className="flex flex-wrap gap-1.5">
            {activeItem.fileType !== "image" && (
              <button
                type="button"
                onClick={() => void handleCopy(activeItem.content)}
                className="flex cursor-pointer items-center gap-1 rounded-lg bg-[#eef4ff] px-2.5 py-1.5 text-[11px] font-semibold text-[#1d6fdc] hover:bg-[#dfeaff]"
              >
                {copied ? (
                  <Check className="h-3 w-3" />
                ) : (
                  <Copy className="h-3 w-3" />
                )}
                {copied ? "Copied" : "Copy"}
              </button>
            )}

            {activeItem.fileType !== "image" &&
              (isEditing ? (
                <button
                  type="button"
                  onClick={() => void handleSaveChanges()}
                  className="flex cursor-pointer items-center gap-1 rounded-lg bg-[#1d6fdc] px-2.5 py-1.5 text-[11px] font-semibold text-white"
                >
                  <Save className="h-3 w-3" />
                  Save
                </button>
              ) : (
                <button
                  type="button"
                  onClick={() => setIsEditing(true)}
                  className="flex cursor-pointer items-center gap-1 rounded-lg bg-[#eef1f7] px-2.5 py-1.5 text-[11px] font-semibold text-[#33445c] hover:bg-[#e2e8f2]"
                >
                  <Edit3 className="h-3 w-3" />
                  Edit / Rename
                </button>
              ))}

            <a
              href={`${activeItem.downloadUrl}?download=1`}
              download={activeItem.fileName}
              className="flex items-center gap-1 rounded-lg bg-[#eef1f7] px-2.5 py-1.5 text-[11px] font-semibold text-[#33445c] hover:bg-[#e2e8f2]"
            >
              <Download className="h-3 w-3" />
              Save File
            </a>

            <button
              type="button"
              onClick={() => void handleShare(activeItem)}
              className="flex cursor-pointer items-center gap-1 rounded-lg bg-[#eef1f7] px-2.5 py-1.5 text-[11px] font-semibold text-[#33445c] hover:bg-[#e2e8f2]"
            >
              <Share2 className="h-3 w-3" />
              Share
            </button>

            <button
              type="button"
              onClick={() => void onDeleteItem(activeItem)}
              aria-label="Delete workspace item"
              className="ml-auto flex cursor-pointer items-center gap-1 rounded-lg bg-[#fdecee] px-2 py-1.5 text-[11px] font-semibold text-[#d94857] hover:bg-[#fbd7dc]"
            >
              <Trash2 className="h-3 w-3" />
            </button>
          </div>
        </div>
      ) : (
        <div className="rounded-2xl border border-dashed border-[#cbd5e1] bg-white/70 p-4 text-center text-[11px] text-[#5e718c]">
          Ask SD Assistant by voice (&ldquo;SD, ek prompt likho&rdquo; /
          &ldquo;SD, mere liye HTML file banao&rdquo;) or create one above. Real
          files and selectable text appear here.
        </div>
      )}

      {/* Saved Generated Files History (Separate from User Memory) */}
      {items.length > 0 && (
        <div className="space-y-1.5">
          <p className="text-[10.5px] font-semibold tracking-wide text-[#5e718c] uppercase">
            Saved Workspace Files ({items.length})
          </p>
          {items.map((item) => {
            const isSelected = activeItem?.id === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => onSelectItem(item.id)}
                className={`flex w-full cursor-pointer items-center justify-between rounded-xl border px-3 py-2 text-left transition ${
                  isSelected
                    ? "border-[#1d6fdc] bg-[#e7f1ff]"
                    : "border-[#e0e8f5] bg-white hover:border-[#86b8f5]"
                }`}
              >
                <span className="flex min-w-0 items-center gap-2">
                  {item.fileType === "image" ? (
                    <ImageIcon className="h-3.5 w-3.5 shrink-0 text-[#1d6fdc]" />
                  ) : ["html", "css", "js", "python", "kotlin", "json"].includes(
                      item.fileType
                    ) ? (
                    <FileCode2 className="h-3.5 w-3.5 shrink-0 text-[#1d6fdc]" />
                  ) : (
                    <FileText className="h-3.5 w-3.5 shrink-0 text-[#1d6fdc]" />
                  )}
                  <span className="min-w-0">
                    <span className="block truncate text-[11.5px] font-semibold text-[#17212e]">
                      {item.title}
                    </span>
                    <span className="block truncate text-[10px] text-[#667892]">
                      {item.fileName}
                    </span>
                  </span>
                </span>
                <span className="ml-2 shrink-0 text-[10px] font-medium uppercase text-[#1d6fdc]">
                  .{item.extension}
                </span>
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
