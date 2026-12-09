import { type ChangeEvent, type FC, useEffect, useMemo, useRef, useState } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import remarkMath from 'remark-math';
import {
  CheckCircle2Icon,
  CheckIcon,
  CircleIcon,
  Code2Icon,
  CopyIcon,
  EyeIcon,
  FileCode2Icon,
  FilePlus2Icon,
  FileSpreadsheetIcon,
  FileTextIcon,
  FolderOpenIcon,
  FolderSyncIcon,
  Loader2Icon,
  PencilIcon,
  PinIcon,
  Share2Icon,
  Trash2Icon,
  UploadIcon,
  XIcon,
} from 'lucide-react';
import { ConnectionsPanel } from '@/components/ConnectionsPanel';
import { connectorStore, useConnectorStore } from '@/lib/connectors/connectorStore';
import { hasMath, loadKatexPlugins } from '@/components/assistant-ui/elements/markdown-text';
import { preprocessMath } from '@/lib/markdown-math';
import { registerBackDismissHandler } from '@/lib/platform/bridge';
import { useExecutionPlan } from '@/lib/planStore';
import { warmLocalPrefixCache } from '@/lib/terminusAdapter';
import {
  parseCsvTable,
  toggleMarkdownChecklistLine,
  useWorkspaceStore,
  workspaceStore,
  type WorkspaceFile,
  type WorkspaceFileKind,
} from '@/lib/workspaceStore';

interface WorkspaceDrawerProps {
  open: boolean;
  onClose: () => void;
  onDraftPrompt?: (promptText: string) => void;
  activeTab?: 'files' | 'connections';
  onTabChange?: (tab: 'files' | 'connections') => void;
}

function FileKindIcon({ kind, className }: { kind: WorkspaceFileKind; className?: string }) {
  if (kind === 'csv') return <FileSpreadsheetIcon className={className} />;
  if (kind === 'html') return <FileCode2Icon className={className} />;
  return <FileTextIcon className={className} />;
}

function formatUpdatedLabel(iso: string): string {
  const ts = Date.parse(iso);
  if (!Number.isFinite(ts)) return '';
  return new Date(ts).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

const CsvViewer: FC<{ content: string }> = ({ content }) => {
  const table = useMemo(() => parseCsvTable(content), [content]);
  if (table.headers.length === 0) {
    return (
      <p className="text-xs text-[#71717a] dark:text-[#9d968d]">
        Empty CSV file. Switch to Edit to add rows.
      </p>
    );
  }

  const hasNumericSummary = table.numericSummaries.some((s) => s !== null);

  return (
    <div className="space-y-2">
      <div className="overflow-x-auto rounded-xl border border-[#e4e4e7] dark:border-[#332f2a]">
        <table className="w-full border-collapse text-left text-xs">
          <thead className="bg-[#f4f4f5] text-[#18181b] dark:bg-[#1a1816] dark:text-[#f5f2ed]">
            <tr>
              <th className="border-b border-[#e4e4e7] px-2.5 py-1.5 font-mono text-[10px] text-[#71717a] dark:border-[#332f2a] dark:text-[#9d968d]">
                #
              </th>
              {table.headers.map((header, idx) => (
                <th
                  key={`${header}-${idx}`}
                  className="border-b border-[#e4e4e7] px-2.5 py-1.5 font-semibold whitespace-nowrap dark:border-[#332f2a]"
                >
                  {header}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {table.rows.map((row, rowIdx) => (
              <tr
                key={rowIdx}
                className="odd:bg-[#ffffff] even:bg-[#fafafa] dark:odd:bg-[#23211f] dark:even:bg-[#1e1c1a]"
              >
                <td className="border-b border-[#e4e4e7]/70 px-2.5 py-1.5 font-mono text-[10px] text-[#71717a] tabular-nums dark:border-[#332f2a]/70 dark:text-[#9d968d]">
                  {rowIdx + 1}
                </td>
                {row.map((cell, colIdx) => {
                  const isNumeric = table.numericSummaries[colIdx] !== null;
                  return (
                    <td
                      key={colIdx}
                      className={`border-b border-[#e4e4e7]/70 px-2.5 py-1.5 whitespace-nowrap dark:border-[#332f2a]/70 ${
                        isNumeric ? 'text-right font-mono tabular-nums' : ''
                      }`}
                    >
                      {cell}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
          {hasNumericSummary && (
            <tfoot className="bg-[#f4f4f5] font-medium text-[#18181b] dark:bg-[#1a1816] dark:text-[#f5f2ed]">
              <tr>
                <td className="px-2.5 py-1.5 font-mono text-[10px] text-[#71717a] dark:text-[#9d968d]">
                  Sum
                </td>
                {table.numericSummaries.map((summary, idx) => (
                  <td
                    key={idx}
                    className="px-2.5 py-1.5 text-right font-mono text-[11px] whitespace-nowrap tabular-nums"
                  >
                    {summary ? summary.sum.toLocaleString() : ''}
                  </td>
                ))}
              </tr>
            </tfoot>
          )}
        </table>
      </div>
      <p className="text-[11px] text-[#71717a] dark:text-[#9d968d]">
        {table.rows.length} row{table.rows.length === 1 ? '' : 's'} · {table.headers.length} column
        {table.headers.length === 1 ? '' : 's'}
      </p>
    </div>
  );
};

const InteractiveMarkdownViewer: FC<{ file: WorkspaceFile }> = ({ file }) => {
  const [katexPlugins, setKatexPlugins] = useState<Awaited<ReturnType<typeof loadKatexPlugins>>>([]);

  useEffect(() => {
    if (!hasMath(file.content) || katexPlugins.length > 0) return;
    let active = true;
    void loadKatexPlugins().then((plugins) => {
      if (active) setKatexPlugins(plugins);
    });
    return () => {
      active = false;
    };
  }, [file.content, katexPlugins.length]);

  const checklistItems = useMemo(() => {
    const lines = file.content.split('\n');
    const found: Array<{ lineIndex: number; checked: boolean; text: string }> = [];
    lines.forEach((line, lineIndex) => {
      const match = line.match(/^\s*[-*]\s+\[([ xX])\]\s+(.*)$/);
      if (match) {
        found.push({
          lineIndex,
          checked: match[1]!.toLowerCase() === 'x',
          text: match[2]!.trim(),
        });
      }
    });
    return found;
  }, [file.content]);

  return (
    <div className="space-y-3">
      {checklistItems.length > 0 && (
        <div className="rounded-xl border border-[#e4e4e7] bg-[#f4f4f5]/70 p-2.5 dark:border-[#332f2a] dark:bg-[#1a1816]">
          <div className="mb-1.5 flex items-center justify-between text-[11px] font-medium text-[#52525b] dark:text-[#a59f96]">
            <span>Interactive Checklist</span>
            <span className="tabular-nums">
              {checklistItems.filter((i) => i.checked).length}/{checklistItems.length} done
            </span>
          </div>
          <div className="space-y-1">
            {checklistItems.map((item) => (
              <button
                key={item.lineIndex}
                type="button"
                onClick={() => {
                  const updated = toggleMarkdownChecklistLine(file.content, item.lineIndex);
                  workspaceStore.saveFile(file.path, updated);
                  void warmLocalPrefixCache();
                }}
                className="flex w-full items-start gap-2 rounded-lg px-2 py-1 text-left text-xs transition-colors hover:bg-[#ffffff] dark:hover:bg-[#23211f]"
              >
                {item.checked ? (
                  <CheckCircle2Icon className="mt-0.5 size-3.5 shrink-0 text-[#18181b] dark:text-[#f5f2ed]" />
                ) : (
                  <CircleIcon className="mt-0.5 size-3.5 shrink-0 text-[#71717a] dark:text-[#9d968d]" />
                )}
                <span
                  className={
                    item.checked
                      ? 'text-[#71717a] line-through dark:text-[#8c857c]'
                      : 'text-[#18181b] dark:text-[#f1ede7]'
                  }
                >
                  {item.text}
                </span>
              </button>
            ))}
          </div>
        </div>
      )}

      <div className="prose prose-sm dark:prose-invert max-w-none wrap-break-word text-[#18181b] dark:text-[#ece7df]">
        <ReactMarkdown remarkPlugins={[remarkGfm, remarkMath]} rehypePlugins={katexPlugins}>
          {preprocessMath(file.content)}
        </ReactMarkdown>
      </div>
    </div>
  );
};

export const WorkspaceDrawer: FC<WorkspaceDrawerProps> = ({
  open,
  onClose,
  onDraftPrompt,
  activeTab,
  onTabChange,
}) => {
  const workspace = useWorkspaceStore();
  useConnectorStore();
  const activePlan = useExecutionPlan();
  const [localTab, setLocalTab] = useState<'files' | 'connections'>('files');
  const [viewMode, setViewMode] = useState<'preview' | 'edit' | 'source'>('preview');

  const currentTab = activeTab ?? localTab;
  const setTab = (next: 'files' | 'connections') => {
    setLocalTab(next);
    onTabChange?.(next);
  };
  const googleConnected = connectorStore.isCalendarConnected();
  const activeConnectorCount = googleConnected ? 1 : 0;
  const [draftState, setDraftState] = useState<{ path: string; text: string } | null>(null);
  const [creatingNew, setCreatingNew] = useState(false);
  const [newFileName, setNewFileName] = useState('');
  const [copiedPath, setCopiedPath] = useState<string | null>(null);
  const [statusNote, setStatusNote] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const activeFile = useMemo(
    () =>
      workspace.files.find((f) => f.path === workspace.activePath) ?? workspace.files[0] ?? null,
    [workspace.files, workspace.activePath],
  );

  const isEditingActive = Boolean(activeFile && viewMode === 'edit' && draftState?.path === activeFile.path);
  const effectiveViewMode = viewMode === 'edit' && !isEditingActive ? 'preview' : viewMode;
  const draftText =
    activeFile && draftState?.path === activeFile.path ? draftState.text : (activeFile?.content ?? '');

  useEffect(() => {
    if (!open) return;
    return registerBackDismissHandler(() => {
      onClose();
      return true;
    });
  }, [open, onClose]);

  if (!open) return null;

  const showNotice = (msg: string) => {
    setStatusNote(msg);
    setTimeout(() => setStatusNote((prev) => (prev === msg ? null : prev)), 2500);
  };

  const handleImportFiles = async (e: ChangeEvent<HTMLInputElement>) => {
    const files = e.target.files;
    if (!files || files.length === 0) return;
    const count = await workspaceStore.importBrowserFiles(files);
    e.target.value = '';
    showNotice(count > 0 ? `Imported ${count} file${count === 1 ? '' : 's'}` : 'No supported text files selected');
  };

  const handleCreateFile = () => {
    const clean = newFileName.trim();
    if (!clean) return;
    const isCsv = clean.toLowerCase().endsWith('.csv');
    const isHtml = clean.toLowerCase().endsWith('.html');
    const starter = isCsv
      ? 'Item,Amount\nSample,100\n'
      : isHtml
        ? '<!doctype html>\n<html><body style="font-family:system-ui;padding:16px"><h2>Artifact</h2></body></html>'
        : `# ${clean.replace(/\.[^.]+$/, '')}\n\n`;
    const saved = workspaceStore.saveFile(clean, starter);
    setNewFileName('');
    setCreatingNew(false);
    setDraftState({ path: saved.path, text: starter });
    setViewMode('edit');
  };

  const handleSaveEdit = () => {
    if (!activeFile) return;
    workspaceStore.saveFile(activeFile.path, draftText);
    void warmLocalPrefixCache();
    setDraftState(null);
    setViewMode('preview');
    showNotice(`Saved ${activeFile.path}`);
  };

  const handleCopy = async () => {
    if (!activeFile || typeof navigator === 'undefined' || !navigator.clipboard) return;
    await navigator.clipboard.writeText(activeFile.content);
    setCopiedPath(activeFile.path);
    setTimeout(() => setCopiedPath((prev) => (prev === activeFile.path ? null : prev)), 1800);
  };

  const handleShareOrExport = async () => {
    if (!activeFile) return;
    const outcome = await workspaceStore.exportOrShareFile(activeFile.path);
    if (outcome === 'downloaded') showNotice(`Downloaded ${activeFile.path}`);
    else if (outcome === 'shared') showNotice('Ready to share');
  };

  const pillBtn =
    'inline-flex items-center gap-1 rounded-full border border-[#e4e4e7] bg-[#ffffff] px-2.5 py-1 text-[11px] font-medium text-[#18181b] transition-colors hover:bg-[#f4f4f5] dark:border-[#38332e] dark:bg-[#1a1816] dark:text-[#ece7df] dark:hover:bg-[#2c2925]';

  return (
    <aside
      data-slot="workspace-drawer"
      className="fixed inset-0 z-40 flex flex-col bg-[#ffffff] pt-[var(--ci-safe-top)] pb-[var(--ci-safe-bottom)] text-[#18181b] lg:static lg:z-auto lg:h-full lg:w-[440px] lg:shrink-0 lg:border-l lg:border-[#e4e4e7] lg:pt-0 lg:pb-0 xl:w-[500px] dark:bg-[#171615] dark:text-[#f5f2ed] dark:lg:border-[#38332e]"
    >
      {/* Top Bar */}
      <header className="flex items-center justify-between gap-2 border-b border-[#e4e4e7] px-3.5 py-2.5 dark:border-[#38332e]">
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-1.5">
            <div
              role="tablist"
              aria-label="Workspace views"
              className="inline-flex rounded-full border border-[#e4e4e7] bg-[#f4f4f5] p-0.5 dark:border-[#38332e] dark:bg-[#24211d]"
            >
              <button
                type="button"
                role="tab"
                aria-selected={currentTab === 'files'}
                onClick={() => setTab('files')}
                className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium transition-colors ${
                  currentTab === 'files'
                    ? 'bg-[#ffffff] text-[#18181b] shadow-xs dark:bg-[#1a1816] dark:text-[#f5f2ed]'
                    : 'text-[#71717a] hover:text-[#18181b] dark:text-[#9d968d] dark:hover:text-[#ece7df]'
                }`}
              >
                <span>Workspace</span>
                <span className="rounded-full bg-[#e4e4e7] px-1.5 py-0.25 text-[10px] text-[#52525b] tabular-nums dark:bg-[#38332e] dark:text-[#d5cec2]">
                  {workspace.files.length}
                </span>
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={currentTab === 'connections'}
                onClick={() => setTab('connections')}
                className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium transition-colors ${
                  currentTab === 'connections'
                    ? 'bg-[#ffffff] text-[#18181b] shadow-xs dark:bg-[#1a1816] dark:text-[#f5f2ed]'
                    : 'text-[#71717a] hover:text-[#18181b] dark:text-[#9d968d] dark:hover:text-[#ece7df]'
                }`}
              >
                <span
                  className={`size-1.5 rounded-full ${
                    activeConnectorCount > 0 ? 'bg-emerald-500' : 'bg-[#a1a1aa] dark:bg-[#6b655e]'
                  }`}
                  aria-hidden="true"
                />
                <span>Connections</span>
                {activeConnectorCount > 0 && (
                  <span className="rounded-full bg-emerald-500/15 px-1.5 py-0.25 text-[10px] font-medium text-emerald-700 tabular-nums dark:text-emerald-300">
                    {activeConnectorCount}
                  </span>
                )}
              </button>
            </div>
          </div>
          {currentTab === 'files' && workspace.linkedFolderName && (
            <p className="mt-1 truncate text-[10px] text-[#71717a] dark:text-[#9d968d]">
              Linked folder: {workspace.linkedFolderName}
            </p>
          )}
        </div>

        <button
          type="button"
          onClick={onClose}
          aria-label="Close workspace"
          className="flex size-8 items-center justify-center rounded-full text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:text-[#a59f96] dark:hover:bg-[#2c2925] dark:hover:text-[#f5f2ed]"
        >
          <XIcon className="size-4" />
        </button>
      </header>

      {currentTab === 'connections' ? (
        <div className="min-h-0 flex-1 overflow-y-auto px-3.5 py-3">
          <ConnectionsPanel />
        </div>
      ) : (
        <>

      {/* Toolbar: New, Import (Phone+Mac), Link Local Folder (Desktop Chromium) */}
      <div className="flex flex-wrap items-center gap-1.5 border-b border-[#e4e4e7] bg-[#fafafa] px-3.5 py-2 dark:border-[#38332e] dark:bg-[#1d1b19]">
        <button
          type="button"
          onClick={() => setCreatingNew((v) => !v)}
          className={pillBtn}
        >
          <FilePlus2Icon className="size-3.5" />
          New
        </button>
        <button
          type="button"
          onClick={() => fileInputRef.current?.click()}
          className={pillBtn}
        >
          <UploadIcon className="size-3.5" />
          Import
        </button>
        <input
          ref={fileInputRef}
          type="file"
          multiple
          accept=".md,.markdown,.txt,.csv,.json,.html,.htm,.log,.ics"
          onChange={(e) => void handleImportFiles(e)}
          className="hidden"
        />
        {workspace.folderSyncSupported && !workspace.linkedFolderName && (
          <button
            type="button"
            onClick={() => void workspaceStore.connectLocalFolder()}
            className={pillBtn}
          >
            <FolderOpenIcon className="size-3.5" />
            Link Mac Folder
          </button>
        )}
        {workspace.linkedFolderName && (
          <>
            <button
              type="button"
              onClick={() =>
                void workspaceStore.syncFromLinkedFolder().then((n) => showNotice(`Synced ${n} files`))
              }
              className={pillBtn}
            >
              <FolderSyncIcon className="size-3.5" />
              Sync
            </button>
            <button
              type="button"
              onClick={() => workspaceStore.disconnectLocalFolder()}
              className="rounded-full px-2 py-0.5 text-[10px] text-[#71717a] hover:underline dark:text-[#9d968d]"
            >
              Unlink
            </button>
          </>
        )}
        {(statusNote || workspace.lastError) && (
          <span className="ml-auto text-[11px] text-[#52525b] dark:text-[#c7bfb5]">
            {statusNote ?? workspace.lastError}
          </span>
        )}
      </div>

      {/* Quick Inline File Creator */}
      {creatingNew && (
        <div className="flex items-center gap-2 border-b border-[#e4e4e7] bg-[#f4f4f5] px-3.5 py-2 dark:border-[#38332e] dark:bg-[#23211f]">
          <input
            type="text"
            value={newFileName}
            onChange={(e) => setNewFileName(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') handleCreateFile();
            }}
            placeholder="brief.md, expenses.csv, or widget.html"
            className="min-w-0 flex-1 rounded-xl border border-[#e4e4e7] bg-[#ffffff] px-2.5 py-1 text-xs outline-none dark:border-[#38332e] dark:bg-[#171615]"
          />
          <button
            type="button"
            onClick={handleCreateFile}
            className="rounded-full bg-[#18181b] px-3 py-1 text-xs font-medium text-white dark:bg-[#f5f2ed] dark:text-[#1b1713]"
          >
            Create
          </button>
        </div>
      )}

      {/* Live Active Cowork Plan Strip */}
      {activePlan && activePlan.steps.length > 0 && (
        <div className="border-b border-[#e4e4e7] bg-[#fafafa] px-3.5 py-2 dark:border-[#38332e] dark:bg-[#1a1816]">
          <div className="flex items-center justify-between gap-2">
            <span className="truncate text-xs font-semibold">{activePlan.goal}</span>
            <span className="shrink-0 text-[10px] text-[#71717a] tabular-nums dark:text-[#9d968d]">
              {activePlan.steps.filter((s) => s.status === 'done').length}/{activePlan.steps.length}
            </span>
          </div>
          <div className="mt-1.5 flex flex-wrap gap-1.5">
            {activePlan.steps.map((step, idx) => (
              <span
                key={`${step.title}-${idx}`}
                className="inline-flex items-center gap-1 rounded-full border border-[#e4e4e7] bg-[#ffffff] px-2 py-0.5 text-[10px] dark:border-[#332f2a] dark:bg-[#23211f]"
              >
                {step.status === 'done' ? (
                  <CheckCircle2Icon className="size-2.5 text-[#18181b] dark:text-[#f5f2ed]" />
                ) : step.status === 'active' ? (
                  <Loader2Icon className="size-2.5 animate-spin text-[#18181b] dark:text-[#f5f2ed]" />
                ) : (
                  <CircleIcon className="size-2.5 text-[#71717a] dark:text-[#9d968d]" />
                )}
                <span className={step.status === 'done' ? 'line-through opacity-70' : ''}>
                  {step.title}
                </span>
              </span>
            ))}
          </div>
        </div>
      )}

      {/* File Selector Chips */}
      {workspace.files.length > 0 && (
        <div className="flex gap-1.5 overflow-x-auto border-b border-[#e4e4e7] px-3.5 py-2 dark:border-[#38332e]">
          {workspace.files.map((file) => {
            const selected = activeFile?.path === file.path;
            return (
              <button
                key={file.path}
                type="button"
                onClick={() => {
                  workspaceStore.selectFile(file.path);
                  setViewMode((prev) => (prev === 'edit' ? 'preview' : prev));
                }}
                className={`inline-flex shrink-0 items-center gap-1.5 rounded-full border px-2.5 py-1 text-[11px] transition-colors ${
                  selected
                    ? 'border-[#18181b] bg-[#18181b] text-white dark:border-[#f5f2ed] dark:bg-[#f5f2ed] dark:text-[#1b1713]'
                    : 'border-[#e4e4e7] bg-[#f4f4f5] text-[#52525b] hover:bg-[#e4e4e7] dark:border-[#38332e] dark:bg-[#23211f] dark:text-[#c7bfb5]'
                }`}
              >
                <FileKindIcon kind={file.kind} className="size-3 shrink-0" />
                <span className="max-w-36 truncate">{file.path}</span>
                {file.pinned && <PinIcon className="size-2.5 shrink-0" />}
              </button>
            );
          })}
        </div>
      )}

      {/* Artifact Body */}
      <div className="min-h-0 flex-1 overflow-y-auto p-3.5">
        {!activeFile ? (
          <div className="flex h-full flex-col items-center justify-center px-4 text-center">
            <p className="text-sm font-medium">No deliverables or workspace files yet</p>
            <p className="mt-1.5 max-w-xs text-xs leading-relaxed text-[#71717a] dark:text-[#9d968d]">
              Ask Terminus 1 to create a Markdown brief, CSV expense table, checklist, or interactive HTML artifact — or import local files above to work offline.
            </p>
          </div>
        ) : (
          <div className="space-y-3">
            {/* Artifact Header + Mode Switcher */}
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="min-w-0">
                <div className="flex items-center gap-1.5">
                  <span className="truncate font-mono text-xs font-semibold">
                    {activeFile.path}
                  </span>
                  <span className="rounded-full border border-[#e4e4e7] px-2 py-0.5 text-[10px] uppercase text-[#71717a] dark:border-[#38332e] dark:text-[#9d968d]">
                    {activeFile.kind}
                  </span>
                </div>
                <span className="text-[10px] text-[#71717a] dark:text-[#9d968d]">
                  Updated {formatUpdatedLabel(activeFile.updatedAt)} · {activeFile.content.length} chars
                </span>
              </div>

              <div className="flex items-center gap-1 rounded-full border border-[#e4e4e7] p-0.5 dark:border-[#38332e]">
                <button
                  type="button"
                  onClick={() => setViewMode('preview')}
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-medium ${
                    effectiveViewMode === 'preview'
                      ? 'bg-[#18181b] text-white dark:bg-[#f5f2ed] dark:text-[#1b1713]'
                      : 'text-[#71717a] dark:text-[#9d968d]'
                  }`}
                >
                  <EyeIcon className="size-3" />
                  Preview
                </button>
                <button
                  type="button"
                  onClick={() => setViewMode('source')}
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-medium ${
                    effectiveViewMode === 'source'
                      ? 'bg-[#18181b] text-white dark:bg-[#f5f2ed] dark:text-[#1b1713]'
                      : 'text-[#71717a] dark:text-[#9d968d]'
                  }`}
                >
                  <Code2Icon className="size-3" />
                  Raw
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setDraftState({ path: activeFile.path, text: activeFile.content });
                    setViewMode('edit');
                  }}
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-medium ${
                    effectiveViewMode === 'edit'
                      ? 'bg-[#18181b] text-white dark:bg-[#f5f2ed] dark:text-[#1b1713]'
                      : 'text-[#71717a] dark:text-[#9d968d]'
                  }`}
                >
                  <PencilIcon className="size-3" />
                  Edit
                </button>
              </div>
            </div>

            {effectiveViewMode === 'edit' ? (
              <div className="space-y-2">
                <textarea
                  value={draftText}
                  onChange={(e) => setDraftState({ path: activeFile.path, text: e.target.value })}
                  rows={16}
                  className="w-full rounded-xl border border-[#e4e4e7] bg-[#ffffff] p-3 font-mono text-xs leading-relaxed outline-none focus:border-[#a1a1aa] dark:border-[#38332e] dark:bg-[#23211f]"
                />
                <div className="flex items-center justify-end gap-2">
                  <button
                    type="button"
                    onClick={() => {
                      setDraftState(null);
                      setViewMode('preview');
                    }}
                    className={pillBtn}
                  >
                    Cancel
                  </button>
                  <button
                    type="button"
                    onClick={handleSaveEdit}
                    className="rounded-full bg-[#18181b] px-3.5 py-1 text-xs font-medium text-white dark:bg-[#f5f2ed] dark:text-[#1b1713]"
                  >
                    Save File
                  </button>
                </div>
              </div>
            ) : effectiveViewMode === 'source' ? (
              <pre className="overflow-x-auto rounded-xl border border-[#e4e4e7] bg-[#f4f4f5] p-3 font-mono text-xs leading-relaxed whitespace-pre-wrap dark:border-[#332f2a] dark:bg-[#23211f]">
                {activeFile.content}
              </pre>
            ) : activeFile.kind === 'csv' ? (
              <CsvViewer content={activeFile.content} />
            ) : activeFile.kind === 'html' ? (
              <iframe
                sandbox="allow-scripts"
                srcDoc={activeFile.content}
                title={activeFile.path}
                className="h-[420px] w-full rounded-xl border border-[#e4e4e7] bg-white dark:border-[#38332e]"
              />
            ) : activeFile.kind === 'markdown' ? (
              <InteractiveMarkdownViewer file={activeFile} />
            ) : (
              <pre className="overflow-x-auto rounded-xl border border-[#e4e4e7] bg-[#f4f4f5] p-3 font-mono text-xs leading-relaxed whitespace-pre-wrap dark:border-[#332f2a] dark:bg-[#23211f]">
                {activeFile.content}
              </pre>
            )}
          </div>
        )}
      </div>

      {/* Bottom File Actions */}
      {activeFile && (
        <footer className="flex flex-wrap items-center justify-between gap-2 border-t border-[#e4e4e7] bg-[#fafafa] px-3.5 py-2.5 dark:border-[#38332e] dark:bg-[#1d1b19]">
          <div className="flex flex-wrap items-center gap-1.5">
            <button
              type="button"
              onClick={() => {
                workspaceStore.togglePinned(activeFile.path);
                void warmLocalPrefixCache();
              }}
              className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-1 text-[11px] font-medium transition-colors ${
                activeFile.pinned
                  ? 'border-[#18181b] bg-[#18181b] text-white dark:border-[#f5f2ed] dark:bg-[#f5f2ed] dark:text-[#1b1713]'
                  : 'border-[#e4e4e7] bg-[#ffffff] text-[#18181b] hover:bg-[#f4f4f5] dark:border-[#38332e] dark:bg-[#1a1816] dark:text-[#ece7df]'
              }`}
            >
              <PinIcon className="size-3" />
              {activeFile.pinned ? 'Pinned to Chat' : 'Pin to Chat'}
            </button>
            {onDraftPrompt && (
              <button
                type="button"
                onClick={() => {
                  onDraftPrompt(`Read "${activeFile.path}" from workspace and `);
                  if (typeof window !== 'undefined' && window.innerWidth < 1024) {
                    onClose();
                  }
                }}
                className={pillBtn}
              >
                Use in Chat
              </button>
            )}
          </div>

          <div className="flex items-center gap-1.5">
            <button type="button" onClick={() => void handleCopy()} className={pillBtn}>
              {copiedPath === activeFile.path ? (
                <CheckIcon className="size-3" />
              ) : (
                <CopyIcon className="size-3" />
              )}
              {copiedPath === activeFile.path ? 'Copied' : 'Copy'}
            </button>
            <button type="button" onClick={() => void handleShareOrExport()} className={pillBtn}>
              <Share2Icon className="size-3" />
              Export
            </button>
            <button
              type="button"
              onClick={() => {
                workspaceStore.deleteFile(activeFile.path);
                void warmLocalPrefixCache();
              }}
              aria-label={`Delete ${activeFile.path}`}
              className="inline-flex items-center justify-center rounded-full border border-[#e4e4e7] p-1.5 text-[#71717a] transition-colors hover:border-red-300 hover:text-red-600 dark:border-[#38332e] dark:text-[#9d968d] dark:hover:border-red-900 dark:hover:text-red-300"
            >
              <Trash2Icon className="size-3.5" />
            </button>
          </div>
        </footer>
      )}
        </>
      )}
    </aside>
  );
};
