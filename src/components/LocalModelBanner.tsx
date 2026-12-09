import type { FC } from 'react';
import {
  TERMINUS_GGUF_PRESETS,
  formatBytesShort,
  formatDownloadEta,
  formatDownloadSpeed,
  localLlm,
  useLocalLlmStore,
} from '@/lib/localLlm';

export const LocalModelBanner: FC = () => {
  const llm = useLocalLlmStore();

  // Hidden on desktop browser / Node SSR, and hidden once on-device model is ready.
  if (!llm.supported || (llm.serverState === 'ready' && !llm.isDownloading)) {
    return null;
  }

  const firstInstalled = llm.installedModels[0] ?? null;
  const speedText = formatDownloadSpeed(llm.downloadSpeedBps);
  const etaText = formatDownloadEta(llm.downloadEtaSeconds);
  const hasPartial = !llm.isDownloading && llm.resumableBytes > 0 && llm.resumableTotalBytes > 0;
  const resumeVariant =
    llm.resumableFileName?.includes('q4_k_m') ? 'q4_k_m' : ('q4_0' as const);

  return (
    <div
      data-slot="local-model-panel"
      className="mb-3 rounded-2xl border border-[#e4e4e7] bg-[#f4f4f5]/85 px-3.5 py-2.5 text-xs text-[#18181b] dark:border-[#38332e] dark:bg-[#23211f]/90 dark:text-[#ece7df]"
    >
      {llm.isDownloading ? (
        <div className="space-y-1.5">
          <div className="flex items-center justify-between gap-2">
            <span className="truncate font-medium">
              {llm.downloadState === 'saving'
                ? 'Saving model to phone…'
                : llm.downloadState === 'importing'
                  ? `Importing ${llm.activeDownloadName ?? 'model'}…`
                  : `Downloading ${llm.activeDownloadName ?? llm.activeModelName ?? 'Terminus 1'}…`}
            </span>
            <div className="flex shrink-0 items-center gap-2">
              <span className="text-[11px] text-[#71717a] tabular-nums dark:text-[#9d968d]">
                {formatBytesShort(llm.downloadedBytes)} / {formatBytesShort(llm.totalBytes)} ·{' '}
                {Math.round(llm.downloadProgress)}%
                {speedText ? ` · ${speedText}` : ''}
                {etaText ? ` · ${etaText}` : ''}
              </span>
              {llm.downloadState === 'downloading' && (
                <button
                  type="button"
                  onClick={() => void localLlm.cancelDownload()}
                  className="rounded-full border border-[#e4e4e7] bg-[#ffffff] px-2.5 py-0.5 text-[11px] font-medium text-[#18181b] transition-colors hover:bg-[#e4e4e7] dark:border-[#38332e] dark:bg-[#1a1816] dark:text-[#ece7df] dark:hover:bg-[#2c2925]"
                >
                  Cancel
                </button>
              )}
            </div>
          </div>
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-[#e4e4e7] dark:bg-[#2c2925]">
            <div
              className="h-full bg-[#18181b] transition-[width] dark:bg-[#f5f2ed]"
              style={{ width: `${Math.min(100, Math.max(0, llm.downloadProgress))}%` }}
            />
          </div>
          <span className="block text-[10px] text-[#71717a] dark:text-[#9d968d]">
            Multi-stream download continues in the background even if you lock the screen or switch apps.
          </span>
        </div>
      ) : llm.serverState === 'loading' ? (
        <div className="flex items-center justify-between gap-2">
          <span className="font-medium">Starting Terminus 1 runtime…</span>
          <span className="text-[11px] text-[#71717a] dark:text-[#9d968d]">Please wait</span>
        </div>
      ) : firstInstalled ? (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="min-w-0">
            <span className="block truncate font-medium">
              Terminus 1 stopped ({firstInstalled.fileName})
            </span>
            {llm.error && (
              <span className="block text-[11px] text-[#71717a] dark:text-[#9d968d]">
                {llm.error}
              </span>
            )}
          </div>
          <button
            type="button"
            onClick={() => void localLlm.startServer(firstInstalled.path)}
            className="shrink-0 rounded-full bg-[#18181b] px-3 py-1 text-[11px] font-medium text-white transition-opacity hover:opacity-90 dark:bg-[#f5f2ed] dark:text-[#1b1713]"
          >
            Start Model
          </button>
        </div>
      ) : (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="min-w-0">
            <span className="block font-medium">
              Terminus 1 ({TERMINUS_GGUF_PRESETS.q4_0.sizeLabel})
            </span>
            <span className="block text-[11px] text-[#71717a] dark:text-[#9d968d]">
              {llm.error
                ? llm.error
                : hasPartial
                  ? `Paused at ${formatBytesShort(llm.resumableBytes)} / ${formatBytesShort(llm.resumableTotalBytes)} — tap Resume to continue in background.`
                  : 'Downloads in background & saves permanently on your phone for offline AI.'}
            </span>
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            <button
              type="button"
              onClick={() => void localLlm.downloadModel(hasPartial ? resumeVariant : 'q4_0')}
              className="rounded-full bg-[#18181b] px-3 py-1 text-[11px] font-medium text-white transition-opacity hover:opacity-90 dark:bg-[#f5f2ed] dark:text-[#1b1713]"
            >
              {hasPartial ? 'Resume Download' : 'Download Q4_0'}
            </button>
            <button
              type="button"
              onClick={() => void localLlm.importModel()}
              className="rounded-full border border-[#e4e4e7] bg-[#ffffff] px-2.5 py-1 text-[11px] font-medium text-[#18181b] transition-colors hover:bg-[#e4e4e7] dark:border-[#38332e] dark:bg-[#1a1816] dark:text-[#ece7df] dark:hover:bg-[#2c2925]"
            >
              Import .gguf
            </button>
          </div>
        </div>
      )}
    </div>
  );
};
