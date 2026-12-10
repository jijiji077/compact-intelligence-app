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
      className="ci-glass mb-3 rounded-2xl border border-[#e8e7e7] bg-[#f0eff2]/85 px-3.5 py-2.5 text-xs text-[#24232b] dark:border-[#343438] dark:bg-[#19191b]/90 dark:text-[#ebe9ee]"
    >
      {llm.isDownloading ? (
        <div className="space-y-1.5">
          <div className="flex min-w-0 flex-wrap items-start justify-between gap-x-2 gap-y-1">
            <span className="min-w-0 flex-[1_1_12rem] truncate font-medium">
              {llm.downloadState === 'saving'
                ? 'Saving model to phone…'
                : llm.downloadState === 'importing'
                  ? `Importing ${llm.activeDownloadName ?? 'model'}…`
                  : `Downloading ${llm.activeDownloadName ?? llm.activeModelName ?? 'Terminus 1'}…`}
            </span>
            <div className="flex min-w-0 flex-[1_1_100%] flex-wrap items-center justify-between gap-1.5 sm:flex-initial sm:justify-end">
              <span className="min-w-0 flex-1 break-words text-[11px] text-[#7d7c82] tabular-nums dark:text-[#9e9e9e] sm:flex-initial sm:text-right">
                {formatBytesShort(llm.downloadedBytes)} / {formatBytesShort(llm.totalBytes)} ·{' '}
                {Math.round(llm.downloadProgress)}%
                {speedText ? ` · ${speedText}` : ''}
                {etaText ? ` · ${etaText}` : ''}
              </span>
              {llm.downloadState === 'downloading' && (
                <button
                  type="button"
                  onClick={() => void localLlm.cancelDownload()}
                  className="inline-flex min-h-9 shrink-0 items-center justify-center rounded-full border border-[#e8e7e7] bg-[#ffffff] px-3 py-1 text-[11px] font-medium text-[#24232b] transition-colors hover:bg-[#e8e7e7] dark:border-[#343438] dark:bg-[#141416] dark:text-[#ebe9ee] dark:hover:bg-[#25232c]"
                >
                  Cancel
                </button>
              )}
            </div>
          </div>
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-[#e8e7e7] dark:bg-[#25232c]">
            <div
              className="h-full bg-[#007fff] transition-[width] dark:bg-[#007fff]"
              style={{ width: `${Math.min(100, Math.max(0, llm.downloadProgress))}%` }}
            />
          </div>
          <span className="block text-[10px] text-[#7d7c82] dark:text-[#9e9e9e]">
            Multi-stream download continues in the background even if you lock the screen or switch apps.
          </span>
        </div>
      ) : llm.serverState === 'loading' ? (
        <div className="flex items-center justify-between gap-2">
          <span className="font-medium">Starting Terminus 1 runtime…</span>
          <span className="text-[11px] text-[#7d7c82] dark:text-[#9e9e9e]">Please wait</span>
        </div>
      ) : firstInstalled ? (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="min-w-0">
            <span className="block truncate font-medium">
              Terminus 1 stopped ({firstInstalled.fileName})
            </span>
            {llm.error && (
              <span className="block text-[11px] text-[#7d7c82] dark:text-[#9e9e9e]">
                {llm.error}
              </span>
            )}
          </div>
          <button
            type="button"
            onClick={() => void localLlm.startServer(firstInstalled.path)}
            className="shrink-0 rounded-full bg-[#007fff] px-3 py-1 text-[11px] font-medium text-white transition-opacity hover:opacity-90 dark:bg-[#007fff] dark:text-white"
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
            <span className="block text-[11px] text-[#7d7c82] dark:text-[#9e9e9e]">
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
              className="rounded-full bg-[#007fff] px-3 py-1 text-[11px] font-medium text-white transition-opacity hover:opacity-90 dark:bg-[#007fff] dark:text-white"
            >
              {hasPartial ? 'Resume Download' : 'Download Q4_0'}
            </button>
            <button
              type="button"
              onClick={() => void localLlm.importModel()}
              className="rounded-full border border-[#e8e7e7] bg-[#ffffff] px-2.5 py-1 text-[11px] font-medium text-[#24232b] transition-colors hover:bg-[#e8e7e7] dark:border-[#343438] dark:bg-[#141416] dark:text-[#ebe9ee] dark:hover:bg-[#25232c]"
            >
              Import .gguf
            </button>
          </div>
        </div>
      )}
    </div>
  );
};
