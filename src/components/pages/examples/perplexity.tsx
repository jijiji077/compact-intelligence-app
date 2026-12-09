"use client";

import { cn } from "@/lib/utils";
import { MarkdownText } from "@/components/assistant-ui/elements/markdown-text";
import { CloneThreadShell } from "./clone-thread-shell";
import {
  ActionBarPrimitive,
  AuiIf,
  AttachmentPrimitive,
  BranchPickerPrimitive,
  ComposerPrimitive,
  ErrorPrimitive,
  MessagePrimitive,
  ThreadListPrimitive,
  ThreadPrimitive,
  useAui,
  useAuiState,
  type ReasoningMessagePartComponent,
} from "@assistant-ui/react";
import {
  ArrowRight,
  AudioLines,
  BookOpenIcon,
  BrainIcon,
  CalendarPlusIcon,
  CheckIcon,
  ChevronDownIcon,
  ChevronLeftIcon,
  ChevronRightIcon,
  CopyIcon,
  FileIcon,
  FileSpreadsheetIcon,
  FileTextIcon,
  FolderKanbanIcon,
  LinkIcon,
  ListChecksIcon,
  Loader2Icon,
  MoonIcon,
  PencilIcon,
  Plus,
  RefreshCwIcon,
  SettingsIcon,
  Square,
  SunIcon,
  Volume2Icon,
  XIcon,
} from "lucide-react";
import { type FC, type ReactNode, useEffect, useState } from "react";
import { useAttachmentSrc } from "./use-attachment-src";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { registerBackDismissHandler } from "@/lib/platform/bridge";
import { LocalModelBanner } from "@/components/LocalModelBanner";
import { formatBytes, type RagMatch, type RagUiState } from "@/lib/ragClient";
import {
  ThinkingIndicator,
  type AssistantPhase,
} from "@/components/assistant-ui/elements/thinking-indicator";
import { WorkspaceDrawer } from "@/components/WorkspaceDrawer";
import { connectorStore, useConnectorStore } from "@/lib/connectors/connectorStore";
import { settingsStore, useSettingsStore } from "@/lib/settingsStore";
import { useTelemetryStore, type TelemetryState } from "@/lib/telemetryStore";
import { useWorkspaceStore, workspaceStore } from "@/lib/workspaceStore";

export type LocalModelId = string;

export interface CompactWorkspaceProps {
  selectedModel: LocalModelId;
  onModelChange: (model: LocalModelId) => void;
  telemetry: TelemetryState;
  thinkingEnabled: boolean;
  onToggleThinking: () => void;
  assistantPhase: AssistantPhase;
  error: string | null;
  onDismissError: () => void;
  ragState: RagUiState;
  onApproveRagDownload: () => void;
  onCancelRagPending: () => void;
  onRetryRagCache: () => void;
  onRemoveRagPdf: (fileName: string) => void;
  onOpenGuide?: () => void;
  onOpenSettings?: () => void;
  sidebarFooter?: (collapsed: boolean, closeMobile: () => void) => ReactNode;
}

const composerPrimaryActionClassName =
  "absolute inset-0 flex items-center justify-center rounded-full transition-all duration-200 ease-out";

const composerPrimaryActionColorsClassName =
  "bg-[#18181b] text-white hover:bg-[#27272a] dark:bg-[#f5f2ed] dark:text-[#1b1713] dark:hover:bg-white";

const messageActionClassName =
  "flex size-8 items-center justify-center rounded-full text-[#71717a] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:text-[#9d968d] dark:hover:bg-[#2a2724] dark:hover:text-[#f5f2ed]";

const GENERAL_GREETINGS = [
  "What can I help you think through?",
  "What are we solving today?",
  "Ready when you are.",
  "Back at it. What's next?",
] as const;

function getTimeAnchoredGreeting(hour: number): string {
  if (hour >= 5 && hour < 12) return "Good morning. What are we working on?";
  if (hour >= 12 && hour < 17) return "Good afternoon. Where should we start?";
  if (hour >= 17 && hour < 22) return "Good evening. What's on your mind?";
  return "Working late? Let's figure it out.";
}

const threadGreetingCache = new Map<string, string>();
let generalRotationIndex = 0;

function getStaticThreadGreeting(threadId: string): string {
  const cached = threadGreetingCache.get(threadId);
  if (cached) return cached;

  const greeting =
    threadGreetingCache.size === 0
      ? getTimeAnchoredGreeting(new Date().getHours())
      : GENERAL_GREETINGS[generalRotationIndex++ % GENERAL_GREETINGS.length]!;

  threadGreetingCache.set(threadId, greeting);
  return greeting;
}

const SidebarBrand: FC = () => (
  <span className="ml-2 flex min-w-0 items-center gap-2 select-none">
    <img
      src="/logo.png"
      alt=""
      className="size-4.5 shrink-0 object-contain"
    />
    <span className="font-display truncate text-[15px] font-semibold tracking-[-0.025em] text-[#18181b] dark:text-[#f5f2ed]">
      Compact Intelligence
    </span>
  </span>
);

const HeaderThemeToggle: FC = () => {
  const settings = useSettingsStore();
  const isDark =
    settings.theme === "dark" ||
    (settings.theme === "system" &&
      typeof window !== "undefined" &&
      window.matchMedia?.("(prefers-color-scheme: dark)").matches);

  return (
    <button
      type="button"
      data-slot="header-theme-toggle"
      onClick={() => settingsStore.setTheme(isDark ? "light" : "dark")}
      aria-label={isDark ? "Switch to light theme" : "Switch to dark theme"}
      title={isDark ? "Switch to light theme" : "Switch to dark theme"}
      className="flex size-7 items-center justify-center rounded-full border border-[#e4e4e7] bg-[#ffffff] text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:border-[#38332e] dark:bg-[#23211f] dark:text-[#c7bfb5] dark:hover:bg-[#2c2925] dark:hover:text-[#f5f2ed]"
    >
      {isDark ? <SunIcon className="size-3.5" /> : <MoonIcon className="size-3.5" />}
    </button>
  );
};

export const Perplexity: FC<CompactWorkspaceProps> = ({
  selectedModel,
  onModelChange,
  telemetry,
  thinkingEnabled,
  onToggleThinking,
  assistantPhase,
  error,
  onDismissError,
  ragState,
  onApproveRagDownload,
  onCancelRagPending,
  onRetryRagCache,
  onRemoveRagPdf,
  onOpenGuide,
  onOpenSettings,
  sidebarFooter,
}) => {
  const { developerMode } = useSettingsStore();
  const workspace = useWorkspaceStore();
  useConnectorStore();
  const [workspaceOpen, setWorkspaceOpen] = useState(false);
  const [drawerTab, setDrawerTab] = useState<"files" | "connections">("files");
  const aui = useAui();

  const googleConnected = connectorStore.isCalendarConnected();
  const activeConnectorCount = googleConnected ? 1 : 0;

  useEffect(() => {
    return workspaceStore.onOpenDrawer((_path, tab) => {
      if (tab) setDrawerTab(tab);
      setWorkspaceOpen(true);
    });
  }, []);

  const pinnedCount = workspace.files.filter((f) => f.pinned).length;
  const handleDraftPrompt = (promptText: string) => {
    aui.composer().setText(promptText);
    const input = document.querySelector<HTMLTextAreaElement>('textarea[placeholder]');
    input?.focus();
  };

  if (import.meta.env.VITE_APP_VARIANT === 'simple') {
    return (
      <CloneThreadShell
        railClassName="border-[#e4e4e7] bg-[#f4f4f5] dark:border-[#332F2A] dark:bg-[#1D1B19]"
        headerContent={<SidebarBrand />}
        sheetTitle={<SidebarBrand />}
        sidebarFooter={sidebarFooter}
      >
        <ThreadPrimitive.Root
          className="flex h-full min-w-0 flex-1 flex-col bg-[#ffffff] text-[#18181b] dark:bg-[#171615] dark:text-[#f5f2ed]"
          style={{ ["--thread-max-width" as string]: "40rem" }}
        >
          {error && (
            <div role="alert" className="mx-4 mt-3 flex items-start justify-between gap-3 rounded-2xl border border-red-200 bg-red-50 px-4 py-2.5 text-xs text-red-700 dark:border-red-900/60 dark:bg-red-950/30 dark:text-red-200">
              <span>{error}</span>
              <button type="button" onClick={onDismissError} aria-label="Dismiss error" className="shrink-0 rounded px-1.5 py-0.5 text-xs opacity-75 hover:opacity-100">✕</button>
            </div>
          )}

          <AuiIf condition={(s) => s.thread.isEmpty}>
            <div className="flex grow flex-col px-4 pb-[calc(1rem+var(--ci-safe-bottom))]">
              <div className="flex grow items-center justify-center">
                <GreetingWordmark />
              </div>
              <div className="mx-auto w-full max-w-(--thread-max-width)">
                <LocalModelBanner />
                <RagStatusPanel
                  ragState={ragState}
                  onApproveDownload={onApproveRagDownload}
                  onCancelPending={onCancelRagPending}
                  onRetryCache={onRetryRagCache}
                  onRemovePdf={onRemoveRagPdf}
                />
                <Composer
                  placeholder="Ask anything..."
                  selectedModel={selectedModel}
                  onModelChange={onModelChange}
                  thinkingEnabled={thinkingEnabled}
                  onToggleThinking={onToggleThinking}
                  onOpenSettings={onOpenSettings}
                />
              </div>
            </div>
          </AuiIf>

          <AuiIf condition={(s) => !s.thread.isEmpty}>
            <ThreadPrimitive.Viewport className="flex grow flex-col overflow-y-auto px-4 pt-4 [overflow-anchor:none] [scrollbar-gutter:stable]">
              <ThreadPrimitive.Messages>
                {() => <ChatMessage assistantPhase={assistantPhase} />}
              </ThreadPrimitive.Messages>
              <div aria-hidden="true" className="grow" />
              <ThreadPrimitive.ViewportFooter className="sticky bottom-0 mx-auto mt-4 w-full max-w-(--thread-max-width) bg-linear-to-b from-transparent via-[#ffffff]/85 to-[#ffffff] pt-6 pb-[calc(1rem+var(--ci-safe-bottom))] dark:via-[#171615]/85 dark:to-[#171615]">
                <LocalModelBanner />
                <RagStatusPanel
                  ragState={ragState}
                  onApproveDownload={onApproveRagDownload}
                  onCancelPending={onCancelRagPending}
                  onRetryCache={onRetryRagCache}
                  onRemovePdf={onRemoveRagPdf}
                />
                <Composer
                  placeholder="Ask a follow-up..."
                  selectedModel={selectedModel}
                  onModelChange={onModelChange}
                  thinkingEnabled={thinkingEnabled}
                  onToggleThinking={onToggleThinking}
                  onOpenSettings={onOpenSettings}
                />
              </ThreadPrimitive.ViewportFooter>
            </ThreadPrimitive.Viewport>
          </AuiIf>
        </ThreadPrimitive.Root>
        <WorkspaceDrawer
          open={workspaceOpen}
          onClose={() => setWorkspaceOpen(false)}
          onDraftPrompt={handleDraftPrompt}
          activeTab={drawerTab}
          onTabChange={setDrawerTab}
        />
      </CloneThreadShell>
    );
  }

  return (
    <CloneThreadShell
      railClassName="border-[#e4e4e7] bg-[#f4f4f5] dark:border-[#332F2A] dark:bg-[#1D1B19]"
      headerContent={<SidebarBrand />}
      sheetTitle={<SidebarBrand />}
      sidebarFooter={sidebarFooter}
    >
      <div className="flex h-full min-w-0">
        <ThreadPrimitive.Root
          className="flex h-full min-w-0 flex-1 flex-col bg-[#ffffff] text-[#18181b] dark:bg-[#171615] dark:text-[#f5f2ed]"
          style={{
            ["--thread-max-width" as string]: "40rem",
          }}
        >
          <header className="flex min-h-11 shrink-0 items-center justify-end gap-2 px-4 pt-[var(--ci-safe-top)] text-xs">
            {developerMode && (
              <div
                data-slot="header-telemetry"
                aria-live="polite"
                className="flex items-center gap-2 rounded-full border border-[#e4e4e7] bg-[#ffffff] px-3 py-1 font-mono text-[11px] tabular-nums text-[#71717a] dark:border-[#38332e] dark:bg-[#23211f]/80 dark:text-[#9d968d]"
              >
                <span>
                  {telemetry.isOffline ? "Offline" : "Online"}
                </span>
                <span className="opacity-40">|</span>
                <span>
                  TTFT:{" "}
                  {telemetry.ttftMs !== null ? `${telemetry.ttftMs} ms` : "-- ms"}
                </span>
                <span className="opacity-40">|</span>
                <span>
                  {telemetry.tokensPerSec > 0
                    ? `${telemetry.tokensPerSec.toFixed(1)} tok/s`
                    : "-- tok/s"}
                </span>
              </div>
            )}
            <button
              type="button"
              data-slot="header-workspace-toggle"
              onClick={() => {
                if (workspaceOpen && drawerTab === "files") {
                  setWorkspaceOpen(false);
                } else {
                  setDrawerTab("files");
                  setWorkspaceOpen(true);
                }
              }}
              aria-pressed={workspaceOpen && drawerTab === "files"}
              className={cn(
                "flex h-7 items-center gap-1.5 rounded-full border px-2.5 text-xs font-medium transition-colors",
                workspaceOpen && drawerTab === "files"
                  ? "border-[#18181b] bg-[#18181b] text-white dark:border-[#f5f2ed] dark:bg-[#f5f2ed] dark:text-[#1b1713]"
                  : "border-[#e4e4e7] bg-[#ffffff] text-[#52525b] hover:bg-[#f4f4f5] hover:text-[#18181b] dark:border-[#38332e] dark:bg-[#23211f] dark:text-[#c7bfb5] dark:hover:bg-[#2c2925] dark:hover:text-[#f5f2ed]",
              )}
            >
              <FolderKanbanIcon className="size-3.5 shrink-0" />
              <span>Workspace</span>
              {workspace.files.length > 0 && (
                <span className="tabular-nums opacity-75">
                  ({workspace.files.length})
                </span>
              )}
              {pinnedCount > 0 && (
                <span
                  aria-label={`${pinnedCount} pinned to chat`}
                  className="size-1.5 rounded-full bg-current opacity-85"
                />
              )}
            </button>
            <button
              type="button"
              data-slot="header-connections-toggle"
              onClick={() => {
                if (workspaceOpen && drawerTab === "connections") {
                  setWorkspaceOpen(false);
                } else {
                  setDrawerTab("connections");
                  setWorkspaceOpen(true);
                }
              }}
              aria-pressed={workspaceOpen && drawerTab === "connections"}
              className={cn(
                "flex h-7 items-center gap-1.5 rounded-full border px-2.5 text-xs font-medium transition-colors",
                workspaceOpen && drawerTab === "connections"
                  ? "border-[#18181b] bg-[#18181b] text-white dark:border-[#f5f2ed] dark:bg-[#f5f2ed] dark:text-[#1b1713]"
                  : "border-[#e4e4e7] bg-[#ffffff] text-[#52525b] hover:bg-[#f4f4f5] hover:text-[#18181b] dark:border-[#38332e] dark:bg-[#23211f] dark:text-[#c7bfb5] dark:hover:bg-[#2c2925] dark:hover:text-[#f5f2ed]",
              )}
            >
              <span
                className={cn(
                  "size-1.5 rounded-full",
                  activeConnectorCount > 0
                    ? "bg-emerald-500"
                    : "bg-[#a1a1aa] dark:bg-[#6b655e]",
                )}
                aria-hidden="true"
              />
              <span>Connect</span>
              {activeConnectorCount > 0 && (
                <span className="tabular-nums opacity-75">
                  ({activeConnectorCount})
                </span>
              )}
            </button>
            {onOpenGuide && (
              <button
                type="button"
                data-slot="header-guide-toggle"
                onClick={onOpenGuide}
                aria-label="Hitchhiker's Guide to Compact"
                title="Hitchhiker's Guide to Compact"
                className="hidden size-7 items-center justify-center rounded-full border border-[#e4e4e7] bg-[#ffffff] text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] sm:flex dark:border-[#38332e] dark:bg-[#23211f] dark:text-[#c7bfb5] dark:hover:bg-[#2c2925] dark:hover:text-[#f5f2ed]"
              >
                <BookOpenIcon className="size-3.5" />
              </button>
            )}
            <HeaderThemeToggle />
            <ModelPicker
              selectedModel={selectedModel}
              onModelChange={onModelChange}
            />
          </header>

        {error && (
          <div
            role="alert"
            className="mx-4 mt-3 flex items-start justify-between gap-3 rounded-2xl border border-red-200 bg-red-50 px-4 py-2.5 text-xs text-red-700 dark:border-red-900/60 dark:bg-red-950/30 dark:text-red-200"
          >
            <span>{error}</span>
            <button
              type="button"
              onClick={onDismissError}
              aria-label="Dismiss error"
              className="shrink-0 rounded px-1.5 py-0.5 text-xs opacity-75 hover:opacity-100"
            >
              ✕
            </button>
          </div>
        )}

        <AuiIf condition={(s) => s.thread.isEmpty}>
          <EmptyState
            selectedModel={selectedModel}
            onModelChange={onModelChange}
            thinkingEnabled={thinkingEnabled}
            onToggleThinking={onToggleThinking}
            ragState={ragState}
            onApproveRagDownload={onApproveRagDownload}
            onCancelRagPending={onCancelRagPending}
            onRetryRagCache={onRetryRagCache}
            onRemoveRagPdf={onRemoveRagPdf}
            onSelectPlaybook={handleDraftPrompt}
            onOpenGuide={onOpenGuide}
          />
        </AuiIf>

        <AuiIf condition={(s) => !s.thread.isEmpty}>
          <ThreadPrimitive.Viewport className="flex grow flex-col overflow-y-auto px-4 pt-12 [overflow-anchor:none] [scrollbar-gutter:stable]">
            <ThreadPrimitive.Messages>
              {() => <ChatMessage assistantPhase={assistantPhase} />}
            </ThreadPrimitive.Messages>

            <div aria-hidden="true" className="grow" />

            <ThreadPrimitive.ViewportFooter className="sticky bottom-0 mx-auto mt-4 w-full max-w-(--thread-max-width) bg-linear-to-b from-transparent via-[#ffffff]/85 to-[#ffffff] pt-6 pb-[calc(1rem+var(--ci-safe-bottom))] dark:via-[#171615]/85 dark:to-[#171615]">
              <LocalModelBanner />
              <RagStatusPanel
                ragState={ragState}
                onApproveDownload={onApproveRagDownload}
                onCancelPending={onCancelRagPending}
                onRetryCache={onRetryRagCache}
                onRemovePdf={onRemoveRagPdf}
              />
              <Composer
                placeholder="Ask a follow-up..."
                selectedModel={selectedModel}
                onModelChange={onModelChange}
                thinkingEnabled={thinkingEnabled}
                onToggleThinking={onToggleThinking}
              />
            </ThreadPrimitive.ViewportFooter>
          </ThreadPrimitive.Viewport>
        </AuiIf>
      </ThreadPrimitive.Root>
      <WorkspaceDrawer
        open={workspaceOpen}
        onClose={() => setWorkspaceOpen(false)}
        onDraftPrompt={handleDraftPrompt}
        activeTab={drawerTab}
        onTabChange={setDrawerTab}
      />
      </div>
    </CloneThreadShell>
  );
};

const GreetingWordmark: FC = () => {
  const threadId = useAuiState((s) => s.threadListItem.id);
  const greeting = getStaticThreadGreeting(threadId);

  return (
    <p className="font-display text-left text-2xl leading-tight font-medium tracking-[-0.03em] text-[#18181b] sm:text-3xl dark:text-[#f5f2ed]">
      {greeting}
    </p>
  );
};

const RagStatusPanel: FC<{
  ragState: RagUiState;
  onApproveDownload: () => void;
  onCancelPending: () => void;
  onRetryCache: () => void;
  onRemovePdf: (fileName: string) => void;
}> = ({ ragState, onApproveDownload, onCancelPending, onRetryCache, onRemovePdf }) => {
  if (ragState.status === "idle") {
    return null;
  }

  return (
    <div
      data-slot="rag-status-panel"
      className="mb-3 rounded-2xl border border-[#e4e4e7] bg-[#ffffff] px-3.5 py-2.5 text-xs text-[#18181b] dark:border-[#3a342f] dark:bg-[#23211f] dark:text-[#ece7df]"
    >
      {ragState.status === "checking_cache" && (
        <div className="flex items-center gap-2 text-[#52525b] dark:text-[#a59f96]">
          <Loader2Icon className="size-3.5 animate-spin" />
          <span>Checking local document search model…</span>
        </div>
      )}

      {ragState.status === "needs_permission" && ragState.isOffline && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="min-w-0 flex-1">
            <p className="font-medium">Offline — document search model not downloaded</p>
            <p className="mt-0.5 text-[#71717a] dark:text-[#9d968d]">
              A one-time model download ({formatBytes(ragState.estimatedBytes)}) is
              needed so your device can read and search PDFs offline without uploading
              them. Connect to the internet to continue with{" "}
              <span className="font-medium">{ragState.pendingFileName}</span>.
            </p>
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            <button
              type="button"
              onClick={onRetryCache}
              className="rounded-full border border-[#e4e4e7] px-2.5 py-1 text-xs font-medium transition-colors hover:bg-[#f4f4f5] dark:border-[#4a433b] dark:hover:bg-[#2b2825]"
            >
              Retry
            </button>
            <button
              type="button"
              onClick={onCancelPending}
              className="rounded-full px-2.5 py-1 text-xs text-[#71717a] transition-colors hover:bg-[#f4f4f5] dark:text-[#9d968d] dark:hover:bg-[#2b2825]"
            >
              Cancel
            </button>
          </div>
        </div>
      )}

      {ragState.status === "needs_permission" && !ragState.isOffline && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="min-w-0 flex-1">
            <p className="font-medium">
              Download document search model ({formatBytes(ragState.estimatedBytes)})?
            </p>
            <p className="mt-0.5 text-[#71717a] dark:text-[#9d968d]">
              Needed once so the app can read, index, and search your PDFs locally on
              this device (offline and private) before processing{" "}
              <span className="font-medium">{ragState.pendingFileName}</span>.
            </p>
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            <button
              type="button"
              onClick={onApproveDownload}
              className="rounded-full bg-[#18181b] px-3 py-1 text-xs font-medium text-white transition-colors hover:bg-[#27272a] dark:bg-[#f5f2ed] dark:text-[#1b1713] dark:hover:bg-white"
            >
              Download & Index
            </button>
            <button
              type="button"
              onClick={onCancelPending}
              className="rounded-full px-2.5 py-1 text-xs text-[#71717a] transition-colors hover:bg-[#f4f4f5] dark:text-[#9d968d] dark:hover:bg-[#2b2825]"
            >
              Cancel
            </button>
          </div>
        </div>
      )}

      {ragState.status === "downloading" && (
        <div className="space-y-1.5">
          <div className="flex items-center justify-between gap-2">
            <span className="truncate font-medium">
              Downloading document search model…
            </span>
            <span className="tabular-nums text-[#71717a] dark:text-[#9d968d]">
              {ragState.totalBytes > 0
                ? `${ragState.downloadProgress}% (${(ragState.downloadedBytes / (1024 * 1024)).toFixed(1)} / ${(ragState.totalBytes / (1024 * 1024)).toFixed(1)} MB)`
                : `${ragState.downloadProgress}%`}
            </span>
          </div>
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-[#e4e4e7] dark:bg-[#332f2a]">
            <div
              className="h-full rounded-full bg-[#18181b] transition-[width] duration-200 dark:bg-[#f5f2ed]"
              style={{ width: `${ragState.downloadProgress}%` }}
            />
          </div>
        </div>
      )}

      {ragState.status === "indexing" && (
        <div className="flex items-center gap-2 text-[#52525b] dark:text-[#a59f96]">
          <Loader2Icon className="size-3.5 animate-spin" />
          <span className="truncate">
            Parsing the doc (<span className="font-medium">{ragState.pendingFileName}</span>)…
          </span>
        </div>
      )}

      {ragState.status === "ready" && ragState.indexedFiles.length > 0 && (
        <div className="flex flex-wrap items-center gap-1.5">
          <span className="text-[#71717a] dark:text-[#9d968d]">PDF Context:</span>
          {ragState.indexedFiles.map((file) => (
            <span
              key={file.fileName}
              className="inline-flex items-center gap-1.5 rounded-full border border-[#e4e4e7] bg-[#f4f4f5] px-2.5 py-0.5 text-xs dark:border-[#3a342f] dark:bg-[#2a2724]"
            >
              <FileTextIcon className="size-3 shrink-0 opacity-70" />
              <span className="max-w-44 truncate">{file.fileName}</span>
              <span className="text-[#71717a] dark:text-[#9d968d]">
                ({file.pageCount}p)
              </span>
              <button
                type="button"
                onClick={() => onRemovePdf(file.fileName)}
                aria-label={`Remove ${file.fileName}`}
                className="rounded-full p-0.5 text-[#71717a] transition-colors hover:text-[#18181b] dark:text-[#9d968d] dark:hover:text-[#f5f2ed]"
              >
                <XIcon className="size-3" />
              </button>
            </span>
          ))}
        </div>
      )}

      {ragState.status === "error" && (
        <div className="flex flex-wrap items-center justify-between gap-2 text-red-700 dark:text-red-300">
          <span className="min-w-0 flex-1">{ragState.error ?? "RAG error"}</span>
          <div className="flex shrink-0 items-center gap-1.5">
            {ragState.pendingFileName && (
              <button
                type="button"
                onClick={onRetryCache}
                className="rounded-full border border-red-300 px-2.5 py-1 text-xs font-medium dark:border-red-800"
              >
                Retry
              </button>
            )}
            <button
              type="button"
              onClick={onCancelPending}
              className="rounded-full px-2.5 py-1 text-xs opacity-80 hover:opacity-100"
            >
              Dismiss
            </button>
          </div>
        </div>
      )}
    </div>
  );
};

const COWORK_PLAYBOOKS = [
  {
    id: "bookings",
    label: "Check Bookings",
    icon: CalendarPlusIcon,
    prompt:
      "Check my Google Calendar bookings and free slots for tomorrow, and summarize them concisely.",
  },
  {
    id: "email_calendar",
    label: "Email → Calendar",
    icon: ListChecksIcon,
    prompt:
      "Search my Gmail for recent bookings or invitations, check free slots, and add or update the Google Calendar event.",
  },
  {
    id: "csv",
    label: "Expense CSV & GST",
    icon: FileSpreadsheetIcon,
    prompt: "Calculate totals + 18% GST and save an expenses.csv table in workspace for: ",
  },
  {
    id: "url",
    label: "Drive / URL Brief",
    icon: LinkIcon,
    prompt:
      "Read my Drive file or this URL and save an actionable - [ ] brief.md in workspace: ",
  },
] as const;

const EmptyState: FC<{
  selectedModel: LocalModelId;
  onModelChange: (model: LocalModelId) => void;
  thinkingEnabled: boolean;
  onToggleThinking: () => void;
  ragState: RagUiState;
  onApproveRagDownload: () => void;
  onCancelRagPending: () => void;
  onRetryRagCache: () => void;
  onRemoveRagPdf: (fileName: string) => void;
  onSelectPlaybook: (prompt: string) => void;
  onOpenGuide?: () => void;
}> = ({
  selectedModel,
  onModelChange,
  thinkingEnabled,
  onToggleThinking,
  ragState,
  onApproveRagDownload,
  onCancelRagPending,
  onRetryRagCache,
  onRemoveRagPdf,
  onSelectPlaybook,
  onOpenGuide,
}) => {
  return (
    <div className="flex h-full flex-col justify-center px-4 pb-[var(--ci-safe-bottom)]">
      <div className="mx-auto w-full max-w-(--thread-max-width)">
        <div className="mb-8 flex items-center justify-center gap-3.5">
          <img
            src="/logo.png"
            alt="Compact Intelligence"
            className="size-10 shrink-0 object-contain select-none sm:size-11"
          />
          <GreetingWordmark />
        </div>

        <LocalModelBanner />

        <RagStatusPanel
          ragState={ragState}
          onApproveDownload={onApproveRagDownload}
          onCancelPending={onCancelRagPending}
          onRetryCache={onRetryRagCache}
          onRemovePdf={onRemoveRagPdf}
        />

        <Composer
          placeholder="Ask anything..."
          selectedModel={selectedModel}
          onModelChange={onModelChange}
          thinkingEnabled={thinkingEnabled}
          onToggleThinking={onToggleThinking}
        />

        <div className="mt-3 flex flex-wrap items-center justify-center gap-1.5">
          {COWORK_PLAYBOOKS.map((playbook) => {
            const Icon = playbook.icon;
            return (
              <button
                key={playbook.id}
                type="button"
                onClick={() => onSelectPlaybook(playbook.prompt)}
                className="inline-flex items-center gap-1.5 rounded-full border border-[#e4e4e7] bg-[#ffffff] px-3 py-1 text-xs text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:border-[#38332e] dark:bg-[#23211f] dark:text-[#b6afa6] dark:hover:bg-[#2c2925] dark:hover:text-[#f5f2ed]"
              >
                <Icon className="size-3.5 shrink-0" />
                <span>{playbook.label}</span>
              </button>
            );
          })}
        </div>

        {onOpenGuide && (
          <div className="mt-3 flex justify-center">
            <button
              type="button"
              data-slot="empty-guide-button"
              onClick={onOpenGuide}
              className="inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-[11px] font-medium text-[#71717a] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:text-[#9d968d] dark:hover:bg-[#23211f] dark:hover:text-[#f5f2ed]"
            >
              <BookOpenIcon className="size-3.5 shrink-0" />
              <span>Hitchhiker&apos;s Guide to Compact</span>
              <span className="opacity-65">· 8 languages</span>
            </button>
          </div>
        )}
      </div>
    </div>
  );
};

const ThinkingToggle: FC<{
  enabled: boolean;
  onToggle: () => void;
}> = ({ enabled, onToggle }) => {
  const isRunning = useAuiState((s) => s.thread.isRunning);

  return (
    <button
      type="button"
      disabled={isRunning}
      aria-pressed={enabled}
      onClick={onToggle}
      title={enabled ? "Thinking enabled" : "Thinking disabled"}
      className={cn(
        "flex h-8 shrink-0 items-center gap-1.5 rounded-full border px-3 text-sm transition-colors disabled:cursor-not-allowed disabled:opacity-60",
        enabled
          ? "border-[#18181b] bg-[#18181b] text-white hover:bg-[#27272a] dark:border-[#e6dfd5] dark:bg-[#f5f2ed] dark:text-[#1b1713] dark:hover:bg-white"
          : "border-[#e4e4e7] bg-[#f4f4f5] text-[#52525b] hover:bg-[#e4e4e7] dark:border-[#3a342f] dark:bg-[#2a2724] dark:text-[#9d968d] dark:hover:bg-[#332f2c]",
      )}
    >
      <BrainIcon className="size-3.5 shrink-0" />
      <span className="hidden sm:inline">Thinking</span>
    </button>
  );
};

const Composer: FC<{
  placeholder: string;
  selectedModel: LocalModelId;
  onModelChange: (model: LocalModelId) => void;
  thinkingEnabled: boolean;
  onToggleThinking: () => void;
  onOpenSettings?: () => void;
}> = ({
  placeholder,
  selectedModel,
  onModelChange,
  thinkingEnabled,
  onToggleThinking,
  onOpenSettings,
}) => {
  return (
    <ComposerPrimitive.Root className="group/composer mx-auto flex w-full max-w-(--thread-max-width) flex-col rounded-3xl border border-[#e4e4e7] bg-[#ffffff] shadow-xs transition-colors focus-within:border-[#a1a1aa] dark:border-[#4a433b] dark:bg-[#23211f] dark:focus-within:border-[#6a6258]">
      <AuiIf condition={(s) => !onOpenSettings && s.composer.attachments.length > 0}>
        <div className="flex flex-wrap gap-2 px-4 pt-4">
          <ComposerPrimitive.Attachments>
            {() => <AttachmentPreview removable />}
          </ComposerPrimitive.Attachments>
        </div>
      </AuiIf>

      <ComposerPrimitive.Input
        rows={2}
        placeholder={placeholder}
        className="min-h-20 w-full resize-none bg-transparent px-5 pt-4 pb-0 text-[1.05rem] leading-7 outline-none placeholder:text-[#71717a] dark:placeholder:text-[#918a82]"
      />

      <div className="flex items-center justify-between gap-2 px-3 pt-0.5 pb-3">
        <div className="flex min-w-0 items-center gap-1.5">
          {!onOpenSettings && (
            <ComposerPrimitive.AddAttachment asChild>
              <button
                type="button"
                className="flex size-9 shrink-0 items-center justify-center rounded-full text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:text-[#a39c93] dark:hover:bg-[#2b2825] dark:hover:text-[#f5f2ed]"
                aria-label="Add attachment"
              >
                <Plus className="size-4.5" />
              </button>
            </ComposerPrimitive.AddAttachment>
          )}
          <ThinkingToggle enabled={thinkingEnabled} onToggle={onToggleThinking} />
          {onOpenSettings && (
            <>
              <ThreadListPrimitive.New
                aria-label="New chat"
                className="flex size-9 shrink-0 items-center justify-center rounded-full text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:text-[#a39c93] dark:hover:bg-[#2b2825] dark:hover:text-[#f5f2ed]"
              >
                <Plus className="size-4.5" />
              </ThreadListPrimitive.New>
              <button
                type="button"
                onClick={onOpenSettings}
                aria-label="Open settings"
                className="flex size-9 shrink-0 items-center justify-center rounded-full text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] dark:text-[#a39c93] dark:hover:bg-[#2b2825] dark:hover:text-[#f5f2ed]"
              >
                <SettingsIcon className="size-4" />
              </button>
            </>
          )}
        </div>

        <div className="flex min-w-0 items-center gap-1">
          <ModelPicker
            selectedModel={selectedModel}
            onModelChange={onModelChange}
          />
          <ComposerPrimaryAction />
        </div>
      </div>
    </ComposerPrimitive.Root>
  );
};

const ComposerPrimaryAction: FC = () => {
  return (
    <div className="relative size-10 shrink-0">
      <AuiIf condition={(s) => s.thread.isRunning}>
        <ComposerPrimitive.Cancel
          className={cn(
            composerPrimaryActionClassName,
            composerPrimaryActionColorsClassName,
          )}
        >
          <Square className="size-3.5 fill-current" />
        </ComposerPrimitive.Cancel>
      </AuiIf>

      <AuiIf
        condition={(s) => !s.thread.isRunning && s.composer.dictation != null}
      >
        <ComposerPrimitive.StopDictation
          className={cn(
            composerPrimaryActionClassName,
            composerPrimaryActionColorsClassName,
          )}
        >
          <Square className="size-3.5 animate-pulse fill-current" />
        </ComposerPrimitive.StopDictation>
      </AuiIf>

      <AuiIf
        condition={(s) =>
          !s.thread.isRunning &&
          s.composer.dictation == null &&
          !s.composer.isEmpty
        }
      >
        <ComposerPrimitive.Send
          className={cn(
            composerPrimaryActionClassName,
            composerPrimaryActionColorsClassName,
          )}
        >
          <ArrowRight className="size-5" />
        </ComposerPrimitive.Send>
      </AuiIf>

      <AuiIf
        condition={(s) =>
          !s.thread.isRunning &&
          s.composer.dictation == null &&
          s.composer.isEmpty
        }
      >
        <ComposerPrimitive.Dictate
          className={cn(
            composerPrimaryActionClassName,
            composerPrimaryActionColorsClassName,
          )}
        >
          <AudioLines className="size-5" />
        </ComposerPrimitive.Dictate>
      </AuiIf>
    </div>
  );
};

function describeModel(id: string, developerMode: boolean): {
  id: string;
  name: string;
  shortName: string;
  description: string;
} {
  const lower = id.toLowerCase();
  if (lower.includes("terminus") || lower.includes("opd-dense") || lower.includes("spark")) {
    const quant = lower.includes("q4_0") ? "Q4_0" : "Q4_K_M";
    return {
      id,
      name: quant === "Q4_K_M" ? "Terminus 1 (Q4_K_M)" : "Terminus 1",
      shortName: "Terminus 1",
      description: developerMode
        ? `On-device 1.57B · ${quant} · Hybrid SWA · English & 7 Indic`
        : "Private on-device assistant",
    };
  }
  if (lower.startsWith("lfm3")) {
    return {
      id,
      name: id,
      shortName: "lfm3",
      description: developerMode
        ? "On-device 1.7B · nvfp4 · 256K ctx · Tools & Thinking"
        : "Private on-device assistant",
    };
  }
  return {
    id,
    name: id,
    shortName: id.split(":")[0] || id,
    description: developerMode ? "Local OpenAI-compatible runtime model" : "Local model",
  };
}

const ModelPicker: FC<{
  selectedModel: LocalModelId;
  onModelChange: (model: LocalModelId) => void;
}> = ({ selectedModel, onModelChange }) => {
  const [menuOpen, setMenuOpen] = useState(false);
  const isRunning = useAuiState((s) => s.thread.isRunning);
  const { availableModels } = useTelemetryStore();
  const { developerMode } = useSettingsStore();
  const modelIds = availableModels.includes(selectedModel)
    ? availableModels
    : [selectedModel, ...availableModels];
  const models = modelIds.map((id) => describeModel(id, developerMode));
  const current = models.find((m) => m.id === selectedModel) ?? models[0]!;

  useEffect(() => {
    if (!menuOpen) return;
    return registerBackDismissHandler(() => {
      setMenuOpen(false);
      return true;
    });
  }, [menuOpen]);

  return (
    <DropdownMenu open={menuOpen} onOpenChange={setMenuOpen}>
      <DropdownMenuTrigger
        disabled={isRunning}
        aria-label="Select model"
        className="flex h-8 min-w-0 items-center gap-1 rounded-full px-2.5 text-xs text-[#52525b] transition-colors hover:bg-[#f4f4f5] hover:text-[#18181b] disabled:cursor-not-allowed disabled:opacity-60 sm:text-sm dark:text-[#a19a91] dark:hover:bg-[#2b2825] dark:hover:text-[#f5f2ed]"
      >
        <span className="max-w-36 truncate sm:max-w-none">
          <span className="sm:hidden">{current.shortName}</span>
          <span className="hidden sm:inline">{current.name}</span>
        </span>
        <ChevronDownIcon className="size-4 shrink-0 opacity-70" />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="min-w-64">
        {models.map((m) => (
          <DropdownMenuItem
            key={m.id}
            onClick={() => onModelChange(m.id)}
            className="flex items-start gap-3"
          >
            <span className="mt-0.5 flex size-4 items-center justify-center text-[#18181b] dark:text-[#f5f2ed]">
              {m.id === selectedModel ? <CheckIcon /> : null}
            </span>
            <span className="flex flex-1 flex-col">
              <span className="text-foreground font-mono text-xs">{m.name}</span>
              <span className="text-muted-foreground text-xs">
                {m.description}
              </span>
            </span>
          </DropdownMenuItem>
        ))}
      </DropdownMenuContent>
    </DropdownMenu>
  );
};

const AssistantAvatar: FC<{ phase: AssistantPhase }> = ({ phase }) => {
  const isGenerating = useAuiState(
    (s) => s.thread.isRunning && s.message.isLast,
  );

  return <ThinkingIndicator phase={phase} isActive={isGenerating} />;
};

const AssistantPhaseLabel: FC<{ phase: AssistantPhase }> = ({ phase }) => {
  const isGenerating = useAuiState(
    (s) => s.thread.isRunning && s.message.isLast,
  );
  const hasContent = useAuiState((s) => s.message.content.length > 0);

  if (!isGenerating || hasContent) {
    return null;
  }

  const label =
    phase === "searching_docs"
      ? "Parsing the doc..."
      : phase === "generating"
        ? "Generating..."
        : "Thinking...";

  return (
    <p className="mt-1.5 text-xs text-[#71717a] dark:text-[#9d968d]">
      {label}
    </p>
  );
};

const AssistantPendingPart: FC<{ status: { type: string } }> = ({ status }) => {
  const hasToolCall = useAuiState((s) =>
    s.message.content.some((part) => part.type === "tool-call"),
  );

  if (status.type !== "running" || !hasToolCall) {
    return null;
  }

  return (
    <p
      data-slot="assistant-pending-part"
      className="mt-1.5 flex items-center gap-1.5 text-xs text-[#71717a] dark:text-[#9d968d]"
    >
      <Loader2Icon className="size-3 animate-spin" />
      <span>Reading tool output...</span>
    </p>
  );
};

const RagSources: FC = () => {
  const ragSources = useAuiState(
    (s) => s.message.metadata?.custom?.ragSources as RagMatch[] | undefined,
  );

  if (!ragSources || ragSources.length === 0) {
    return null;
  }

  const isFullContext = ragSources.every((src) => src.score === 1);

  return (
    <div
      data-slot="rag-sources"
      className="mt-3 space-y-1.5 rounded-2xl border border-[#e4e4e7] bg-[#ffffff] p-3 text-xs dark:border-[#38332e] dark:bg-[#23211f]"
    >
      <p className="font-medium text-[#52525b] dark:text-[#a59f96]">
        {isFullContext ? "Document Context" : "Retrieved Sources"}
      </p>
      <div className="space-y-1.5">
        {ragSources.map((src, idx) => (
          <div
            key={`${src.fileName}-${src.pageNumber}-${idx}`}
            className="rounded-xl border border-[#e4e4e7] bg-[#f4f4f5] px-2.5 py-2 dark:border-[#332f2a] dark:bg-[#1d1b19]"
          >
            <div className="flex items-center justify-between gap-2 font-medium text-[#18181b] dark:text-[#f1ede7]">
              <span className="truncate">
                [{idx + 1}] {src.fileName} · p. {src.pageNumber}
              </span>
              {!isFullContext && (
                <span className="shrink-0 tabular-nums text-[#71717a] dark:text-[#9d968d]">
                  {(src.score * 100).toFixed(0)}%
                </span>
              )}
            </div>
            <p className="mt-1 line-clamp-2 text-[#52525b] dark:text-[#a59f96]">
              {src.text}
            </p>
          </div>
        ))}
      </div>
    </div>
  );
};

const ReasoningBlock: ReasoningMessagePartComponent = ({ text, status }) => {
  const [userExpanded, setUserExpanded] = useState<boolean | null>(null);
  const hasAnswerStarted = useAuiState((s) =>
    s.message.content.some(
      (part) => part.type === "text" && part.text.length > 0,
    ),
  );
  const isThinkingComplete = status.type !== "running" || hasAnswerStarted;
  const isOpen = userExpanded ?? true;

  if (!text) return null;

  return (
    <div
      data-slot="reasoning-block"
      className="mb-3 rounded-2xl border border-[#e4e4e7] bg-[#f4f4f5]/60 px-3.5 py-2.5 text-xs dark:border-[#38332e] dark:bg-[#1d1b19]/85"
    >
      <button
        type="button"
        onClick={() => setUserExpanded(!isOpen)}
        className="flex w-full items-center justify-between gap-2 text-left font-medium text-[#52525b] transition-colors hover:text-[#18181b] dark:text-[#a59f96] dark:hover:text-[#ece7df]"
      >
        <span className="flex items-center gap-1.5">
          {isOpen ? (
            <ChevronDownIcon className="size-3.5 shrink-0" />
          ) : (
            <ChevronRightIcon className="size-3.5 shrink-0" />
          )}
          <span>{isThinkingComplete ? "Completed thinking" : "Thinking…"}</span>
        </span>
      </button>
      {isOpen && (
        <div className="mt-2 max-h-60 overflow-y-auto whitespace-pre-wrap border-t border-[#e4e4e7] pt-2 leading-relaxed text-[#52525b] dark:border-[#332f2a] dark:text-[#a59f96]">
          {text}
        </div>
      )}
    </div>
  );
};

const ChatMessage: FC<{ assistantPhase: AssistantPhase }> = ({
  assistantPhase,
}) => {
  return (
    <MessagePrimitive.Root className="group/message mx-auto flex w-full max-w-(--thread-max-width) flex-col gap-2 py-4">
      <AuiIf condition={(s) => s.message.role === "user"}>
        <div className="flex flex-col items-end gap-2">
          {import.meta.env.VITE_APP_VARIANT !== 'simple' && (
            <div className="flex max-w-full flex-wrap justify-end gap-2">
              <MessagePrimitive.Attachments>
                {() => <AttachmentPreview removable={false} />}
              </MessagePrimitive.Attachments>
            </div>
          )}

          <div className="flex items-start gap-2">
            <ActionBarPrimitive.Root className="mt-1 flex items-center gap-0.5 opacity-0 transition-opacity group-focus-within/message:opacity-100 group-hover/message:opacity-100">
              <ActionBarPrimitive.Copy className={messageActionClassName}>
                <CopyIcon className="size-4" />
              </ActionBarPrimitive.Copy>
              <ActionBarPrimitive.Edit className={messageActionClassName}>
                <PencilIcon className="size-4" />
              </ActionBarPrimitive.Edit>
            </ActionBarPrimitive.Root>

            <div className="max-w-[85%] rounded-3xl rounded-tr-md border border-[#e4e4e7] bg-[#f4f4f5] px-4 py-3 text-[#18181b] dark:border-[#38332e] dark:bg-[#23211f] dark:text-[#f1ede7]">
              <div className="prose prose-sm dark:prose-invert prose-p:my-0 wrap-break-word">
                <MessagePrimitive.Parts
                  components={{ Text: MarkdownText, Reasoning: ReasoningBlock }}
                />
              </div>
            </div>
          </div>

          <BranchPicker className="mr-3" />
        </div>
      </AuiIf>

      <AuiIf condition={(s) => s.message.role === "assistant"}>
        <div className="flex items-start gap-3">
          <AssistantAvatar phase={assistantPhase} />

          <div className="min-w-0 flex-1">
            <AssistantPhaseLabel phase={assistantPhase} />
            <div className="prose prose-sm dark:prose-invert prose-li:my-1 prose-p:my-2 prose-ul:my-2 wrap-break-word text-[#18181b] dark:text-[#ece7df]">
              <MessagePrimitive.Parts
                components={{
                  Text: MarkdownText,
                  Reasoning: ReasoningBlock,
                  Empty: AssistantPendingPart,
                }}
              />
            </div>
            <RagSources />
            <MessagePrimitive.Error>
              <ErrorPrimitive.Root className="mt-2 rounded-md border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-700 dark:border-red-900/60 dark:bg-red-950/30 dark:text-red-200">
                <ErrorPrimitive.Message className="line-clamp-3" />
              </ErrorPrimitive.Root>
            </MessagePrimitive.Error>

            <div className="mt-2 flex min-h-8 items-center gap-2">
              <AuiIf
                condition={(s) =>
                  !(s.thread.isRunning && s.message.isLast) &&
                  s.message.status?.type !== "running"
                }
              >
                <BranchPicker />
                <ActionBarPrimitive.Root className="flex items-center gap-0.5 opacity-0 transition-opacity group-focus-within/message:opacity-100 group-hover/message:opacity-100">
                  <ActionBarPrimitive.Reload className={messageActionClassName}>
                    <RefreshCwIcon className="size-4" />
                  </ActionBarPrimitive.Reload>
                  <ActionBarPrimitive.Copy className={messageActionClassName}>
                    <AuiIf condition={(s) => s.message.isCopied}>
                      <CheckIcon className="size-4" />
                    </AuiIf>
                    <AuiIf condition={(s) => !s.message.isCopied}>
                      <CopyIcon className="size-4" />
                    </AuiIf>
                  </ActionBarPrimitive.Copy>
                  <AuiIf condition={(s) => s.message.speech == null}>
                    <ActionBarPrimitive.Speak
                      title="Read aloud"
                      className={messageActionClassName}
                    >
                      <Volume2Icon className="size-4" />
                    </ActionBarPrimitive.Speak>
                  </AuiIf>
                  <AuiIf condition={(s) => s.message.speech != null}>
                    <ActionBarPrimitive.StopSpeaking
                      title="Stop speaking"
                      className={messageActionClassName}
                    >
                      <Square className="size-3.5 fill-current" />
                    </ActionBarPrimitive.StopSpeaking>
                  </AuiIf>
                </ActionBarPrimitive.Root>
              </AuiIf>
            </div>
          </div>
        </div>
      </AuiIf>
    </MessagePrimitive.Root>
  );
};

const BranchPicker: FC<BranchPickerPrimitive.Root.Props> = ({
  className,
  ...props
}) => {
  return (
    <BranchPickerPrimitive.Root
      hideWhenSingleBranch
      className={cn(
        "inline-flex items-center gap-1 text-xs text-[#71717a] dark:text-[#9f978e]",
        className,
      )}
      {...props}
    >
      <BranchPickerPrimitive.Previous className={messageActionClassName}>
        <ChevronLeftIcon className="size-4" />
      </BranchPickerPrimitive.Previous>
      <span className="min-w-9 text-center">
        <BranchPickerPrimitive.Number /> / <BranchPickerPrimitive.Count />
      </span>
      <BranchPickerPrimitive.Next className={messageActionClassName}>
        <ChevronRightIcon className="size-4" />
      </BranchPickerPrimitive.Next>
    </BranchPickerPrimitive.Root>
  );
};

const AttachmentTypeLabel: FC = () => {
  const typeLabel = useAuiState((s) => {
    switch (s.attachment.type) {
      case "image":
        return "Image";
      case "document":
        return "Document";
      case "file":
        return "File";
      default:
        return s.attachment.type;
    }
  });

  return <span>{typeLabel}</span>;
};

const AttachmentPreview: FC<{ removable: boolean }> = ({ removable }) => {
  const src = useAttachmentSrc();

  return (
    <AttachmentPrimitive.Root className="group/attachment relative">
      <div className="flex max-w-65 items-center gap-3 rounded-2xl border border-[#e4e4e7] bg-[#f4f4f5] py-2 pr-3 pl-2 transition-colors hover:bg-[#e4e4e7] dark:border-[#3a342f] dark:bg-[#2a2724] dark:hover:bg-[#302c29]">
        <div className="flex size-10 shrink-0 items-center justify-center overflow-hidden rounded-xl bg-[#ffffff] text-[#52525b] dark:bg-[#201d1b] dark:text-[#a59f96]">
          {src ? (
            <img
              src={src}
              alt="Attachment"
              className="size-full object-cover"
            />
          ) : (
            <FileIcon className="size-4" />
          )}
        </div>
        <div className="min-w-0">
          <p className="truncate text-sm leading-5 text-[#18181b] dark:text-[#f3efe9]">
            <AttachmentPrimitive.Name />
          </p>
          <p className="text-xs text-[#71717a] dark:text-[#9d968d]">
            <AttachmentTypeLabel />
          </p>
        </div>
      </div>

      {removable ? (
        <AttachmentPrimitive.Remove className="absolute -top-1 -right-1 flex size-5 items-center justify-center rounded-full bg-[#e4e4e7] text-[#52525b] opacity-0 transition-all group-hover/attachment:opacity-100 hover:bg-[#d4d4d8] dark:bg-[#3a342f] dark:text-[#d4ccc2] dark:hover:bg-[#4a433b]">
          <XIcon className="size-3.5" />
        </AttachmentPrimitive.Remove>
      ) : null}
    </AttachmentPrimitive.Root>
  );
};
