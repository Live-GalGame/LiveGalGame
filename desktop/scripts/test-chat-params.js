import assert from 'node:assert/strict';
import test from 'node:test';
import { chatParams } from '../src/shared/chat-params.js';

const fast = (host, model) =>
  chatParams(`https://${host}/v1`, { model, maxTokens: 120, temperature: 0 });

test('DeepSeek and switchable GLMs use thinking.type, not reasoning_effort (#60)', () => {
  for (const [host, model] of [['api.deepseek.com', 'deepseek-flash'], ['open.bigmodel.cn', 'glm-4.7']]) {
    assert.deepEqual(fast(host, model), {
      model, max_tokens: 120, temperature: 0, thinking: { type: 'disabled' }
    });
    assert.deepEqual(chatParams(`https://${host}`, { model, maxTokens: 20000, review: true }), {
      model, max_tokens: 20000, thinking: { type: 'enabled' }
    });
  }
  assert.equal('thinking' in fast('open.bigmodel.cn', 'glm-5.3-flash'), false);
});

test('OpenAI reasoning models use a completion budget and compatible effort without temperature', () => {
  for (const [model, effort] of [['gpt-5.2', 'none'], ['gpt-5-mini', 'minimal'], ['o3', 'low']]) {
    assert.deepEqual(fast('api.openai.com', model), {
      model, max_completion_tokens: 120, reasoning_effort: effort
    });
  }
});

test('Claude compatibility and custom endpoints do not receive unrelated thinking flags', () => {
  assert.deepEqual(fast('api.anthropic.com', 'claude-opus-4-7'), {
    model: 'claude-opus-4-7', max_tokens: 120
  });
  for (const host of ['api.deepseek.com.example.org', 'gateway.example.org']) {
    assert.deepEqual(fast(host, 'deepseek-chat'), {
      model: 'deepseek-chat', max_tokens: 120, temperature: 0
    });
  }
});
