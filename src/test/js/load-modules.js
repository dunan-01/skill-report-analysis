// 测试用零构建加载器：按浏览器 import 顺序拼接 ES modules，去掉 import/export 语法后在 fake DOM 中执行。
// 部署仍由浏览器原生 ES modules 直接加载，测试不需要打包器或额外依赖。
const fs = require('node:fs');
const path = require('node:path');

const resources = path.join(__dirname, '../../main/resources');
const modules = ['state.js', 'api.js', 'progress.js', 'library.js', 'review.js', 'execution.js'];

function strip(source) {
  return source
    .replace(/^import .*?;\s*$/gm, '')
    .replace(/^export\s+/gm, '');
}

function load() {
  let source = '';
  for (const name of modules) {
    source += '\n' + strip(fs.readFileSync(path.join(resources, 'js', name), 'utf8'));
  }
  source += '\n' + strip(fs.readFileSync(path.join(resources, 'app.js'), 'utf8'));
  return source;
}

function progressModel() {
  const source = fs.readFileSync(path.join(resources, 'js', 'progress.js'), 'utf8');
  return source.split('// BEGIN_PROGRESS_MODEL')[1].split('// END_PROGRESS_MODEL')[0];
}

module.exports = { load, progressModel, resources, modules };
