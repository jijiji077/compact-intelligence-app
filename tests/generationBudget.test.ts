import assert from 'node:assert/strict';
import test from 'node:test';
import { generationBudget } from '../src/lib/generationBudget.ts';

test('automatic output uses available context instead of stopping at 1024', () => {
  assert.deepEqual(generationBudget(500, null, 2048), { maxTokens: 3468, thinkingTokens: 2048 });
});

test('explicit limits are respected and thinking leaves space for an answer', () => {
  assert.deepEqual(generationBudget(500, 1024, 2048), { maxTokens: 1024, thinkingTokens: 512 });
  assert.deepEqual(generationBudget(3500, null, 2048), { maxTokens: 468, thinkingTokens: 0 });
});

test('recovery remains bounded and oversized prompts fail clearly', () => {
  assert.equal(generationBudget(500, null, 2048, true).maxTokens, 768);
  assert.throws(() => generationBudget(3950, null, 256), /local context/);
});

const desktop32k = { contextWindow: 40960, maxGenerationTokens: 32768 };
test('32K desktop generation retains prompt headroom and applies to direct recovery', () => {
  assert.equal(generationBudget(500, null, 2048, false, desktop32k).maxTokens, 32768);
  assert.equal(generationBudget(500, null, 2048, true, desktop32k).maxTokens, 32768);
  assert.equal(generationBudget(500, 65536, 2048, false, desktop32k).maxTokens, 32768);
});

test('a long desktop prompt still fits the actual context window', () => {
  assert.equal(generationBudget(10000, null, 2048, false, desktop32k).maxTokens, 30832);
});
