/* Isolated read-only Q&A UI: no writes to investigation state or report DOM. */
(() => {
  const el = id => document.getElementById(id);
  const launcher = el('qa-launcher'), panel = el('qa-panel'), input = el('qa-question');
  const chats = new Map();
  let task = null, context = null, open = false, contextLoading = false;
  const current = () => globalThis.getCurrentInvestigationId?.() || null;
  const chat = () => { if (!chats.has(task)) chats.set(task, {messages: [], busy: false}); return chats.get(task); };
  const make = (tag, className, text) => { const n = document.createElement(tag); n.className = className; if (text !== undefined) n.textContent = text; return n; };
  function controls() {
    const disabled = !task || chat().busy;
    input.disabled = disabled; el('qa-send').disabled = disabled;
    el('qa-send').textContent = task && chat().busy ? '…' : '↑';
    el('qa-suggestions').querySelectorAll('button').forEach(b => b.disabled = disabled);
  }
  function render() {
    const log = el('qa-messages'); log.replaceChildren();
    if (!task || !chat().messages.length) {
      log.append(make('div', 'qa-welcome', task ? '可以跨技能询问本次调查的结论、风险和资料缺口。回答附原文出处；未完成、模拟数据和待核实项目会保留说明。' : '开始或打开一项调查后，即可围绕本次已有结果提问。'));
    }
    if (task) for (const m of chat().messages) {
      const block = make('article', 'qa-message qa-' + m.role);
      block.append(make('span', 'qa-role', m.role === 'user' ? '你' : '调查问答'));
      if (m.role === 'assistant' && typeof m.html === 'string') {
        const body = make('div', 'qa-answer qa-markdown');
        // Only the server's CommonMark output is HTML; model text and raw HTML are never injected.
        body.innerHTML = m.html;
        block.append(body);
      } else block.append(make('p', 'qa-answer', m.content));
      if (m.notice) block.append(make('p', 'qa-notice', m.notice));
      for (const [i, ref] of (m.citations || []).entries()) {
        const details = make('details', 'qa-citation');
        details.append(make('summary', '', `${i + 1}. ${ref.label}`));
        details.append(make('blockquote', '', ref.quote));
        // Never trust a model-generated URL. Only allow this task's source route.
        if (new RegExp('^/api/jobs/' + task + '/qa/sources/[0-9a-f]{24}$').test(ref.url)) {
          const link = make('a', '', '查看原文片段 ↗'); link.href = ref.url; link.target = '_blank'; link.rel = 'noopener'; details.append(link);
        }
        block.append(details);
      }
      log.append(block);
    }
    if (task && chat().busy) log.append(make('p', 'qa-waiting', '正在依据本次已有结果回答…'));
    controls(); log.scrollTop = log.scrollHeight;
  }
  function updateCoverage(c) {
    context = c;
    el('qa-coverage').textContent = `${c.company_name || '当前企业'} · ${c.partial ? '已生成的部分结果' : '本次结果'}：${c.report_count} 份报告 · ${c.step_count} 个步骤 · ${c.redline_count} 条红线${c.diagnostic_count ? ` · ${c.diagnostic_count} 项诊断` : ''}`;
    el('qa-coverage').title = `调查编号：${c.job_id}。提问时重新读取已落盘结果。`;
  }
  async function fetchJson(url, options = {}, timeout = 15000) {
    const controller = new AbortController(); const tid = setTimeout(() => controller.abort(), timeout);
    let response; try { response = await fetch(url, {...options, signal: controller.signal}); } finally { clearTimeout(tid); }
    const data = await response.json(); if (!response.ok) throw Error(data.error || '问答请求失败，请重试。'); return data;
  }
  async function refresh() {
    const next = current();
    if (next !== task) { task = next; context = null; input.value = ''; el('qa-error').textContent = ''; el('qa-coverage').textContent = task ? '读取当前调查范围…' : '尚未选择调查 · 只读解读已有结果'; render(); }
    if (!task) { el('qa-coverage').textContent = '尚未选择调查 · 只读解读已有结果'; controls(); return; }
    if (!open || contextLoading) return;
    const id = task; contextLoading = true;
    try { const c = await fetchJson(`/api/jobs/${id}/qa/context`); if (task === id) updateCoverage(c); }
    catch (error) { if (task === id) el('qa-coverage').textContent = error.message; }
    finally { contextLoading = false; }
  }
  function show(value) {
    open = value; panel.hidden = !value; launcher.hidden = value; launcher.setAttribute('aria-expanded', String(value));
    if (value) { refresh(); render(); clamp(panel); if (task && !chat().busy) input.focus(); else el('qa-close').focus(); }
    else launcher.focus();
  }
  launcher.addEventListener('click', () => show(true));
  el('qa-close').addEventListener('click', () => show(false));
  panel.addEventListener('keydown', e => { if (e.key === 'Escape') { show(false); e.preventDefault(); } });
  el('qa-form').addEventListener('submit', async e => {
    e.preventDefault(); await refresh();
    const question = input.value.trim(); if (!task || chat().busy || !question) return;
    if ([...question].length > 2000) { el('qa-error').textContent = '问题请控制在2000字以内。'; return; }
    const id = task, state = chat();
    const history = state.messages.filter(m => !m.error).slice(-6).map(m => ({role:m.role, content:[...m.content].slice(0,1500).join('')}));
    state.messages.push({role:'user',content:question}); state.busy = true; input.value = ''; el('qa-error').textContent = ''; render();
    try {
      const data = await fetchJson(`/api/jobs/${id}/qa`, {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({question, history})}, 150000);
      if (data.job_id !== id || data.read_only !== true) throw Error('回答与当前调查不匹配，请重试。');
      state.messages.push({role:'assistant',content:data.answer,html:data.answer_html,notice:data.notice,citations:data.citations});
      if (task === id) updateCoverage(data.context);
    } catch (error) {
      state.messages.push({role:'assistant',content: error.name === 'TimeoutError' ? '问答等待超时，请稍后重试。后台调查继续执行。' : error.message, error:true});
    } finally { state.busy = false; if (task === id) { render(); if (open) input.focus(); } }
  });
  input.addEventListener('keydown', e => { if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); el('qa-form').requestSubmit(); } });
  for (const question of ['当前主要风险是什么？','还缺哪些调查材料？','D1—D7哪些待核实？','调查失败的原因是什么？']) {
    const button = make('button', '', question); button.type = 'button'; button.onclick = () => { input.value = question; input.focus(); }; el('qa-suggestions').append(button);
  }
  function clamp(target) {
    const r = target.getBoundingClientRect();
    target.style.left = `${Math.max(12, Math.min(r.left, innerWidth - r.width - 12))}px`;
    target.style.top = `${Math.max(12, Math.min(r.top, innerHeight - r.height - 12))}px`;
    target.style.right = 'auto'; target.style.bottom = 'auto';
  }
  function draggable(handle, target) {
    let drag = null, suppressClick = false;
    handle.addEventListener('pointerdown', e => {
      if (e.button !== 0 || e.target.closest('#qa-close')) return;
      const r = target.getBoundingClientRect(); drag = {x:e.clientX,y:e.clientY,left:r.left,top:r.top,moved:false}; handle.setPointerCapture(e.pointerId);
    });
    handle.addEventListener('pointermove', e => {
      if (!drag) return;
      const dx = e.clientX - drag.x, dy = e.clientY - drag.y;
      if (Math.abs(dx) + Math.abs(dy) > 5) drag.moved = true;
      if (!drag.moved) return;
      target.style.left = `${drag.left + dx}px`; target.style.top = `${drag.top + dy}px`; target.style.bottom = 'auto'; target.style.right = 'auto'; clamp(target);
    });
    const end = () => { if (drag) { suppressClick = drag.moved; drag = null; } };
    handle.addEventListener('pointerup',end); handle.addEventListener('pointercancel',end);
    handle.addEventListener('click',e => { if (suppressClick) { e.stopImmediatePropagation(); e.preventDefault(); suppressClick = false; } },true);
    handle.addEventListener('keydown', e => {
      if (e.target !== handle || !e.altKey || !['ArrowLeft','ArrowRight','ArrowUp','ArrowDown'].includes(e.key)) return;
      const r = target.getBoundingClientRect(); target.style.left = `${r.left + (e.key === 'ArrowRight'?20:e.key === 'ArrowLeft'?-20:0)}px`; target.style.top = `${r.top + (e.key === 'ArrowDown'?20:e.key === 'ArrowUp'?-20:0)}px`; clamp(target); e.preventDefault();
    });
  }
  draggable(launcher, launcher); draggable(el('qa-drag'), panel);
  addEventListener('resize', () => clamp(open ? panel : launcher));
  addEventListener('investigation-change', () => refresh());
  setInterval(() => { if (open || task !== current()) refresh(); },5000);
  refresh(); render();
})();
