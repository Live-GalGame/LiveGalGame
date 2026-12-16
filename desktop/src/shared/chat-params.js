// Chat Completions only. A proxy can expose the same model IDs with a different API.
export function chatParams(baseURL, { model, maxTokens, temperature, review = false }) {
  const host = new URL(baseURL).hostname;
  const id = model.toLowerCase();

  if (host === 'api.openai.com' && /^(?:o[134]|gpt-[56])\b/.test(id)) {
    // Omit sampling parameters when reasoning is active. Only some models accept "none".
    const params = { model, max_completion_tokens: maxTokens };
    const family = id.replace(/-\d{4}-\d{2}-\d{2}$/, '');
    let effort;
    if (/^gpt-5\.(?:1|2|4|5|6)(?:-mini|-nano)?$/.test(family)) effort = 'none';
    else if (/^gpt-5(?:-mini|-nano)?$/.test(family)) effort = 'minimal';
    else if (/^(?:o1|o3|o3-mini|o4-mini|gpt-6-astra)$/.test(family)) effort = 'low';
    if (effort) params.reasoning_effort = review ? 'medium' : effort;
    return params;
  }

  const params = { model, max_tokens: maxTokens };
  // Claude's OpenAI compatibility layer rejects custom sampling on newer models.
  if (host === 'api.anthropic.com') return params;
  if (temperature !== undefined) params.temperature = temperature;

  // GLM-5.3 and later can reject attempts to disable thinking.
  const switchableGLM = (host === 'open.bigmodel.cn' || host === 'api.z.ai') &&
    /^glm-(?:4\.[567]|5(?:\.[12])?)(?:-|$)/.test(id);
  if (host === 'api.deepseek.com' || switchableGLM) {
    params.thinking = { type: review ? 'enabled' : 'disabled' };
  }
  return params;
}
