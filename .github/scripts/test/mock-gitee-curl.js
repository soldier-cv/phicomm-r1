// 仅用于本地测试的 curl.exe 替身：模拟 Gitee 发行版/附件 API。
// 由 .github/scripts/test-gitee-release.ps1 通过 GITEE_CURL_EXE 注入，不参与实际发布。
const fs = require('fs');
const path = require('path');

const args = process.argv.slice(2);
function flag(name) {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : null;
}
const method = (flag('-X') || 'GET').toUpperCase();
const outFile = flag('-o');
const url = args.filter((a) => a.startsWith('http')).pop() || '';
const forms = [];
for (let i = 0; i < args.length; i++) if (args[i] === '-F') forms.push(args[i + 1]);

const statePath = process.env.MOCK_GITEE_STATE;
if (!statePath) {
  console.error('MOCK_GITEE_STATE 未设置');
  process.exit(9);
}
const state = JSON.parse(fs.readFileSync(statePath, 'utf8'));
state.calls = state.calls || [];

const u = new URL(url);
const apiPath = u.pathname.replace(/^\/api\/v5\/repos\/[^/]+\/[^/]+/, '');
const parts = apiPath.split('/').filter(Boolean); // ['releases', ...]

function respond(code, body) {
  state.calls.push({ method, path: apiPath, forms });
  fs.writeFileSync(statePath, JSON.stringify(state, null, 2));
  if (outFile) fs.writeFileSync(outFile, typeof body === 'string' ? body : JSON.stringify(body));
  process.stdout.write(String(code));
}

function releaseById(id) {
  return (state.releases || []).find((r) => String(r.id) === String(id));
}

function formValue(key) {
  const hit = forms.find((f) => f.startsWith(key + '='));
  return hit ? hit.slice(key.length + 1) : null;
}

if (parts[0] !== 'releases') {
  respond(404, { message: 'not found' });
} else if (method === 'GET' && parts.length === 1) {
  respond(200, state.releases || []);
} else if (method === 'POST' && parts.length === 1) {
  const tag = formValue('tag_name');
  const exists = (state.releases || []).some((r) => r.tag_name === tag);
  if (exists) {
    respond(400, { message: 'release already exists' });
  } else {
    const nextId = (state.releases || []).reduce((m, r) => Math.max(m, Number(r.id) || 0), 0) + 1;
    const release = {
      id: nextId,
      tag_name: tag,
      created_at: '2026-12-01T00:00:00Z',
      prerelease: false,
      assets: [],
    };
    state.releases = [release, ...(state.releases || [])];
    respond(201, release);
  }
} else if (method === 'GET' && parts.length === 3 && parts[1] === 'tags') {
  const tag = decodeURIComponent(parts[2] || '');
  const rel = (state.releases || []).find((r) => r.tag_name === tag);
  respond(rel ? 200 : 404, rel || { message: 'not found' });
} else if (method === 'GET' && parts.length === 3 && parts[2] === 'attach_files') {
  const rel = releaseById(parts[1]);
  respond(rel ? 200 : 404, rel ? rel.assets || [] : { message: 'not found' });
} else if (method === 'POST' && parts.length === 3 && parts[2] === 'attach_files') {
  const rel = releaseById(parts[1]);
  if (!rel) {
    respond(404, { message: 'not found' });
  } else {
    const spec = formValue('file') || '';
    const at = spec.indexOf('@');
    const semi = spec.indexOf(';');
    const filePath = spec.slice(at + 1, semi >= 0 ? semi : spec.length);
    const nameMatch = /filename=([^;]+)/.exec(spec);
    const name = nameMatch ? nameMatch[1] : path.basename(filePath);
    if (process.env.MOCK_FAIL_UPLOAD && process.env.MOCK_FAIL_UPLOAD === name) {
      respond(500, { message: 'mock upload failure for ' + name });
    } else {
      const size = fs.statSync(filePath).size;
      const asset = {
        id: 1000 + (rel.assets || []).length,
        name,
        size,
        browser_download_url: `https://gitee.com/o/r/releases/download/${rel.tag_name}/${name}`,
      };
      rel.assets = [...(rel.assets || []), asset];
      respond(201, asset);
    }
  }
} else if (method === 'DELETE' && parts.length === 4 && parts[2] === 'attach_files') {
  const rel = releaseById(parts[1]);
  if (!rel) {
    respond(404, { message: 'not found' });
  } else {
    rel.assets = (rel.assets || []).filter((a) => String(a.id) !== String(parts[3]));
    respond(204, '');
  }
} else {
  respond(404, { message: 'unhandled ' + method + ' ' + apiPath });
}
