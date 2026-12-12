import assert from 'node:assert/strict';
import test from 'node:test';
import { InlineThinkSplitter } from '../src/lib/reasoningStream.ts';

function collect(chunks: string[], prefilled = false) {
  const splitter = new InlineThinkSplitter(prefilled);
  const total = { reasoning: '', content: '' };
  for (const part of [...chunks.map(c => splitter.push(c)), splitter.flush()]) {
    total.reasoning += part.reasoning;
    total.content += part.content;
  }
  return total;
}

test('a prompt-prefilled opening tag does not leak thinking into the answer', () => {
  const raw = 'Check the calculation.</think>The answer is 391.';
  for (let at = 0; at <= raw.length; at += 1) {
    assert.deepEqual(collect([raw.slice(0, at), raw.slice(at)], true), {
      reasoning: 'Check the calculation.', content: 'The answer is 391.',
    });
  }
});

test('explicit thinking tags work even with one character per SSE chunk', () => {
  assert.deepEqual(collect([...'<think>Analysis.</think>Final.']), {
    reasoning: 'Analysis.', content: 'Final.',
  });
});

test('orphan closing markers are consumed in the answer channel', () => {
  assert.deepEqual(collect(['Answer.</thi', 'nk>']), { reasoning: '', content: 'Answer.' });
});

test('structured reasoning fields switch subsequent content to the answer channel', () => {
  const splitter = new InlineThinkSplitter(true);
  splitter.useStructuredReasoning();
  assert.deepEqual(splitter.push('391</think>'), { reasoning: '', content: '391' });
});

test('thinking off preserves normal text, HTML and comparison operators', () => {
  const text = 'Use <div>hello</div>; 2 < 3 and x > 1.';
  assert.deepEqual(collect([...text]), { reasoning: '', content: text });
});
