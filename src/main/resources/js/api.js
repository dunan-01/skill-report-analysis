// 统一 HTTP 出口：超时、错误文案与 JSON 解析只在这里处理。
export async function request(url, options = {}) {
  const controller = typeof AbortController === 'function' ? new AbortController() : null;
  const timer = controller ? setTimeout(() => controller.abort(), 15000) : null;
  let response, data;
  try {
    const signal = controller?.signal ?? globalThis.AbortSignal?.timeout?.(15000);
    response = await fetch(url, {...options, signal});
    data = await response.json();
  } finally {
    if (timer !== null) clearTimeout(timer);
  }
  if (!response.ok) { const error = new Error(data.error || '请求未成功，请稍后重试。'); error.status = response.status; throw error; }
  return data;
}

/** 任务创建时把授信展示字段登记到服务端资料库；失败不阻塞调查。 */
export async function registerLibraryFields(jobId, fields) {
  if (!jobId || !Object.keys(fields).length) return;
  try {
    await request('/api/library/fields', {
      method: 'POST', headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({job_id: jobId, fields}),
    });
  } catch (_) { /* 服务端成功归档报告时仍会补齐基础字段 */ }
}
