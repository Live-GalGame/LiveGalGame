// Provider-aware "thinking" parameters for OpenAI-compatible chat APIs.
//
// Different providers accept different knobs, and strict ones reject the
// whole request (HTTP 400) on unknown values -- e.g. DeepSeek rejects
// reasoning_effort: "disabled" (only high/low/medium/max/xhigh exist),
// while GLM/Zhipu uses thinking: { type: "disabled" | "enabled" }.
// Sending both unconditionally therefore breaks every provider that does
// not recognise one of them. Only send what the configured provider
// understands; unknown OpenAI-compatible endpoints get no extra params.

export function buildThinkingParams(config = {}, modelName = '', mode = 'off') {
  const base = String(config?.base_url || '').toLowerCase();
  const model = String(modelName || config?.model_name || '').toLowerCase();
  const on = mode === 'on';

  const isDeepSeek = base.includes('deepseek') || model.startsWith('deepseek');
  const isGLM =
    base.includes('bigmodel') || base.includes('zhipu') || model.startsWith('glm');
  if (isDeepSeek || isGLM) {
    return { thinking: { type: on ? 'enabled' : 'disabled' } };
  }

  const isOpenAI = !base || base.includes('api.openai.com');
  const isReasoningModel = /^(o1|o3|o4|gpt-5)/.test(model);
  if (isOpenAI && isReasoningModel) {
    return { reasoning_effort: on ? 'medium' : 'low' };
  }

  return {};
}
