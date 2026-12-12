/** Reserve template overhead and an answer inside the 4K local runtime context. */
export function generationBudget(
  promptTokens: number,
  requestedMaxTokens: number | null,
  thinkingBudgetTokens: number,
  directRecovery = false,
): { maxTokens: number; thinkingTokens: number } {
  const headroom = Math.floor(4096 - 128 - promptTokens);
  if (headroom < 64) {
    throw new Error('Conversation exceeds the local context. Start a new chat or shorten the message.');
  }
  const requested = requestedMaxTokens ?? headroom;
  const maxTokens = Math.max(1, Math.min(headroom, Math.floor(requested), directRecovery ? 768 : headroom));
  return {
    maxTokens,
    thinkingTokens: Math.max(0, Math.min(thinkingBudgetTokens, maxTokens - 512)),
  };
}
