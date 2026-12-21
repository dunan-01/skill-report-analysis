// 阶段四：项目资料库，只读展示服务端归档索引，不参与调查执行。
import { $, store, node } from './state.js';
import { request } from './api.js';

export function reportCount(run) { return run && run.reports !== undefined ? run.reports : (run && run.report_count) || 0; }

export function libraryTime(value) {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '—';
  const pad = n => String(n).padStart(2,'0');
  return `${pad(date.getMonth()+1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function libraryLink(text, url, className) {
  const link = node('a', text, className);
  if (url) { link.setAttribute('href', url); link.setAttribute('target', '_blank'); link.setAttribute('rel', 'noopener'); }
  return link;
}

export function renderLibrary() {
  const projects = store.libraryProjects.filter(item => item && typeof item === 'object' && Array.isArray(item.runs));
  const select = $('library-product-filter');
  const products = [...new Set(projects.map(item => item.product).filter(Boolean))].sort((a,b) => a.localeCompare(b, 'zh-CN'));
  const selected = products.includes(select.value) ? select.value : '';
  const allOption = node('option','全部产品'); allOption.value = '';
  select.replaceChildren(allOption);
  for (const product of products) { const option = node('option',product); option.value = product; select.append(option); }
  select.value = selected;
  const keyword = String($('library-search').value || '').trim().toLowerCase();
  const visible = projects.filter(item =>
    (!selected || item.product === selected) &&
    (!keyword || String(item.companyName || '').toLowerCase().includes(keyword)));
  const runs = visible.reduce((sum,item) => sum + item.runs.length, 0);
  const reports = visible.reduce((sum,item) => sum + item.runs.reduce((count,run) => count + (Number(reportCount(run)) || 0), 0), 0);
  $('library-count').textContent = `共 ${visible.length} 个项目 · ${runs} 次运行 · ${reports} 份报告`;
  const rows = $('library-rows'); rows.replaceChildren();
  for (const item of visible) {
    const row = node('tr');
    const latest = item.runs[0] || {};
    const totalReports = item.runs.reduce((count,run)=>count+(Number(reportCount(run))||0),0);
    const textCells = [item.amount || '—', item.term || '—', item.purpose || '—',
      libraryTime(item.updatedAt), `${item.runs.length}次`, item.dataScope || '—'];
    const companyCell = node('td'); companyCell.append(libraryLink(item.companyName || '—', latest.workbenchUrl)); row.append(companyCell);
    row.append(node('td', item.product || '—'));
    for (const text of textCells.slice(0,3)) row.append(node('td', text));
    row.append(node('td', textCells[3]));
    row.append(node('td', textCells[4]));
    const reportCell = node('td'); reportCell.append(libraryLink(`${totalReports}份`, latest.reportUrl, 'library-report-link')); row.append(reportCell);
    row.append(node('td', textCells[5]));
    const statusCell = node('td'); const pill = node('span','已归档','library-status'); statusCell.append(pill); row.append(statusCell);
    rows.append(row);
  }
  $('library-empty').hidden = visible.length > 0;
}

/** 打开资料库时从服务端拉取聚合后的项目列表。 */
export async function loadLibrary(force = false) {
  if (store.libraryLoading) return;
  if (store.libraryLoaded && !force) { renderLibrary(); return; }
  store.libraryLoading = true;
  $('library-error').hidden = true;
  try {
    const data = await request('/api/library');
    store.libraryProjects = Array.isArray(data.projects) ? data.projects : [];
    store.libraryLoaded = true;
    renderLibrary();
  } catch (error) {
    $('library-error').textContent = `读取项目资料库失败：${error.message}`;
    $('library-error').hidden = false;
  } finally { store.libraryLoading = false; }
}

export function openLibrary() {
  $('library-page').hidden = false;
  document.body.classList.add('is-library-view');
  loadLibrary();
  globalThis.scrollTo?.({top:0,behavior:'auto'});
  $('library-close').focus?.();
}

export function closeLibrary() {
  $('library-page').hidden = true;
  document.body.classList.remove('is-library-view');
  globalThis.scrollTo?.({top:0,behavior:'auto'});
}
