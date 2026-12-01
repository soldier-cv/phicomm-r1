/**
 * 语音配置（TTS / ASR）多配置编辑器
 * ------------------------------------------------------------
 * 设置页「语音」区块的共用实现：桌面端与移动端挂同一套逻辑，避免两边各写一份再走样。
 *
 * 交互约定：
 *  - 页面只放「使用配置」下拉 + 配置清单 + 试听，新增/编辑走弹出层，页面保持清爽；
 *  - 「自动选择」按列表顺序逐个尝试，全失败才回落原厂（设备端 VoiceProfiles 执行）；
 *  - 弹出层里的试听用的就是当前草稿，不需要先保存；
 *  - 密钥只在输入框里现填现传，留空表示「沿用已保存的那份」。
 *
 * 依赖：window.R1（request / toast）、r1-* 样式类。
 */
(function () {
  'use strict';

  var state = {
    root: null,
    mobile: false,
    onChange: function () {},
    tts: { active: 'auto', profiles: [] },
    asr: { active: 'auto', profiles: [] },
    /** 当前打开编辑器的草稿：{ kind, draft, isNew } */
    editor: null
  };

  function el(id) { return document.getElementById(id); }
  function pfx(kind, name) { return (state.mobile ? 'm' : 'cfg') + (kind === 'tts' ? 'Tts' : 'Asr') + name; }

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  function uid(prefix) {
    return prefix + '-' + Date.now().toString(36) + Math.floor(Math.random() * 1296).toString(36);
  }

  function hostOf(url) {
    var s = String(url || '');
    s = s.replace(/^https?:\/\//i, '');
    var slash = s.indexOf('/');
    return slash > 0 ? s.substring(0, slash) : s;
  }

  function isHttpUrl(url) {
    var u = String(url || '').trim().toLowerCase();
    return u.indexOf('http://') === 0 || u.indexOf('https://') === 0;
  }

  function find(arr, id) {
    for (var i = 0; i < arr.length; i++) { if (arr[i].id === id) return arr[i]; }
    return null;
  }
  function indexOf(arr, id) {
    for (var i = 0; i < arr.length; i++) { if (arr[i].id === id) return i; }
    return -1;
  }

  function normalizeProfiles(list, isAsr) {
    var out = [];
    if (!list || !list.length) return out;
    for (var i = 0; i < list.length; i++) {
      var p = list[i] || {};
      out.push({
        id: p.id || uid(isAsr ? 'asr' : 'tts'),
        name: p.name || '',
        url: p.url || '',
        model: p.model || '',
        voice: p.voice || '',
        key: '',
        token: '',
        hasKey: !!p.hasKey,
        hasToken: !!p.hasToken
      });
    }
    return out;
  }

  function normActive(active, profiles) {
    if (active === 'native') return 'native';
    if (active && active !== 'auto' && find(profiles, active)) return active;
    return 'auto';
  }

  // ---------------------------------------------------------------- 页面区块

  function comboHtml(kind, title, label, hint) {
    return ''
      + '<div class="r1-field">'
      +   '<label class="r1-label">' + esc(title) + '</label>'
      +   '<div class="r1-combo">'
      +     '<button type="button" class="r1-select r1-select-btn" data-act="open-' + kind + '" aria-haspopup="listbox" aria-expanded="false">'
      +       '<span data-el="' + kind + 'Label">' + esc(label) + '</span>'
      +     '</button>'
      +     '<div class="r1-combo-menu r1-hidden" data-el="' + kind + 'Menu" role="listbox"></div>'
      +   '</div>'
      +   '<p class="r1-hint" data-el="' + kind + 'Hint">' + esc(hint || '') + '</p>'
      + '</div>';
  }

  function listHtml(kind, profiles) {
    if (!profiles.length) {
      return '<p class="r1-hint">' + (kind === 'tts'
        ? '还没有自定义配置，点「新增配置」添加一个。'
        : '还没有自定义网关，点「新增配置」添加一个。') + '</p>';
    }
    var html = '';
    for (var i = 0; i < profiles.length; i++) {
      var p = profiles[i];
      html += '<div class="r1-voice-row" data-act="' + kind + '-edit" data-id="' + esc(p.id) + '" role="button" tabindex="0">'
        + '<span class="r1-voice-idx">' + (i + 1) + '</span>'
        + '<span class="r1-voice-name">' + esc(p.name || '未命名配置') + '</span>'
        + '<span class="r1-voice-host r1-mono">' + esc(hostOf(p.url) || '未填地址') + '</span>'
        + '<span class="r1-voice-go" aria-hidden="true">编辑</span>'
        + '</div>';
    }
    return html;
  }

  function ttsSectionHtml() {
    var s = state.tts;
    var active = s.active;
    var activeProfile = find(s.profiles, active);
    var label = active === 'native' ? '原厂语音'
      : active === 'auto' ? '自动选择（推荐）'
      : (activeProfile ? (activeProfile.name || '未命名配置') : '自动选择（推荐）');
    var hint = active === 'native'
      ? '使用原厂离线语音，不经过网络，首音最快；自定义配置仍会保留，随时切回。'
      : active === 'auto'
        ? (s.profiles.length
          ? '按列表顺序自动尝试，前一份失败就换下一份；全部失败时回落到原厂语音。'
          : '还没有可用的自定义配置，当前实际使用原厂语音。')
        : '只用这份配置；它失败时直接回落到原厂语音，不会自动换别的。';

    return '<div class="r1-subcard">'
      + '<div class="r1-group-title">合成 · 语音输出</div>'
      + '<div class="r1-voice-stack" style="margin-top:10px;">'
      +   comboHtml('tts', '语音合成引擎 (TTS)', label, hint)
      +   '<div class="r1-voice-list" data-el="ttsList">' + listHtml('tts', s.profiles) + '</div>'
      +   '<div class="r1-row" style="gap:10px;flex-wrap:wrap;">'
      +     '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="tts-add">新增配置</button>'
      +   '</div>'
      +   '<div class="r1-field">'
      +     '<label class="r1-label" for="' + pfx('tts', 'Sample') + '">试听文本</label>'
      +     '<div class="r1-row" style="gap:10px;">'
      +       '<input id="' + pfx('tts', 'Sample') + '" type="text" class="r1-input r1-flex-1" value="斐讯 R1 语音合成测试正常。">'
      +       '<button type="button" class="r1-btn r1-btn-tonal" data-act="tts-test">立即试听</button>'
      +     '</div>'
      +   '</div>'
      +   '<div class="r1-result-box r1-hidden" data-el="ttsResult"></div>'
      + '</div>'
      + '</div>';
  }

  function asrSectionHtml() {
    var s = state.asr;
    var active = s.active;
    var activeProfile = find(s.profiles, active);
    var label = active === 'native' ? '原厂识别（已停服）'
      : active === 'auto' ? '自动选择（推荐）'
      : (activeProfile ? (activeProfile.name || '未命名配置') : '自动选择（推荐）');
    var hint = active === 'native'
      ? '原厂云端识别已于 2026-11 停止服务，选它等于没有语音输入。'
      : active === 'auto'
        ? (s.profiles.length
          ? '按列表顺序自动尝试，前一份失败就换下一份。'
          : '还没有可用的识别配置，语音输入不可用。')
        : '只用这份配置，不做自动切换。';

    return '<div class="r1-subcard">'
      + '<div class="r1-group-title">识别 · 语音输入</div>'
      + '<div class="r1-voice-stack" style="margin-top:10px;">'
      +   comboHtml('asr', '语音识别引擎 (ASR)', label, hint)
      +   '<div class="r1-voice-list" data-el="asrList">' + listHtml('asr', s.profiles) + '</div>'
      +   '<div class="r1-row" style="gap:10px;flex-wrap:wrap;">'
      +     '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="asr-add">新增配置</button>'
      +     '<button type="button" class="r1-btn r1-btn-outlined r1-btn-sm" data-act="asr-health">检查网关</button>'
      +     '<button type="button" class="r1-btn r1-btn-outlined r1-btn-sm" data-act="asr-wav">上传 WAV 测试</button>'
      +   '</div>'
      +   '<input type="file" accept=".wav,audio/wav" data-el="asrFile" class="r1-hidden">'
      +   '<div class="r1-result-box r1-hidden" data-el="asrResult"></div>'
      + '</div>'
      + '</div>';
  }

  // ---------------------------------------------------------------- 弹出层

  function editorShell() {
    return ''
      + '<div class="r1-sheet r1-hidden" data-el="editor" role="dialog" aria-modal="true" aria-labelledby="vpEditorTitle">'
      +   '<div class="r1-sheet-card">'
      +     '<div class="r1-sheet-head">'
      +       '<span id="vpEditorTitle" data-el="editorTitle">编辑配置</span>'
      +       '<button type="button" class="r1-btn r1-btn-ghost r1-btn-sm" data-act="editor-close" aria-label="关闭">关闭</button>'
      +     '</div>'
      +     '<div class="r1-sheet-body" data-el="editorBody"></div>'
      +     '<div class="r1-sheet-foot">'
      +       '<button type="button" class="r1-btn r1-btn-danger r1-btn-sm r1-hidden" data-act="editor-delete">删除</button>'
      +       '<span class="r1-flex-1"></span>'
      +       '<button type="button" class="r1-btn r1-btn-outlined r1-btn-sm" data-act="editor-cancel">取消</button>'
      +       '<button type="button" class="r1-btn r1-btn-primary r1-btn-sm" data-act="editor-save">保存</button>'
      +     '</div>'
      +   '</div>'
      + '</div>';
  }

  function fieldHtml(label, type, id, value, placeholder) {
    return '<div class="r1-field">'
      + '<label class="r1-label" for="' + id + '">' + esc(label) + '</label>'
      + '<input id="' + id + '" type="' + type + '" class="r1-input r1-mono" value="' + esc(value) + '" placeholder="' + esc(placeholder || '') + '" autocomplete="off">'
      + '</div>';
  }

  function wideFieldHtml(label, type, id, value, placeholder) {
    return '<div class="r1-field r1-col-full">'
      + '<label class="r1-label" for="' + id + '">' + esc(label) + '</label>'
      + '<input id="' + id + '" type="' + type + '" class="r1-input r1-mono" value="' + esc(value) + '" placeholder="' + esc(placeholder || '') + '" autocomplete="off">'
      + '</div>';
  }

  function editorBodyHtml(e) {
    var d = e.draft;
    var html = '<div class="r1-form-grid">';
    if (e.kind === 'tts') {
      html += wideFieldHtml('配置名称', 'text', 'vpName', d.name, '例如：家里网关')
        + fieldHtml('语音模型', 'text', 'vpModel', d.model, 'grok-tts')
        + fieldHtml('音色', 'text', 'vpVoice', d.voice, 'default / alloy / nova')
        + wideFieldHtml('接口地址', 'text', 'vpUrl', d.url, 'http://192.168.1.10:8317/v1/audio/speech')
        + wideFieldHtml('语音密钥（可选）', 'password', 'vpKey', '', d.hasKey ? '已保存，留空不改' : '需要 Bearer 令牌时填写')
        + '</div>'
        + '<div class="r1-row" style="gap:10px;flex-wrap:wrap;">'
        +   '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="editor-test-tts">用这份配置试听</button>'
        +   '<span class="r1-hint" style="align-self:center;">试听用的是当前填写的参数，不必先保存</span>'
        + '</div>';
    } else {
      html += wideFieldHtml('配置名称', 'text', 'vpName', d.name, '例如：家里网关')
        + wideFieldHtml('网关地址', 'text', 'vpUrl', d.url, 'http://192.168.1.10:8720')
        + wideFieldHtml('网关令牌 (X-API-Key)', 'password', 'vpToken', '', d.hasToken ? '已保存，留空不改' : '整合网关发放的调用令牌')
        + '</div>'
        + '<div class="r1-row" style="gap:10px;flex-wrap:wrap;">'
        +   '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="editor-test-asr">检查这个网关</button>'
        + '</div>';
    }
    html += '<div class="r1-result-box r1-hidden" data-el="editorResult"></div>';
    return html;
  }

  // ---------------------------------------------------------------- 渲染

  function renderSections() {
    var box = state.root.querySelector('[data-el="sections"]');
    if (!box) return;
    box.innerHTML = ttsSectionHtml() + asrSectionHtml();
    bindSectionActs();
  }

  function updateLabel(kind) {
    var lbl = state.root.querySelector('[data-el="' + kind + 'Label"]');
    if (!lbl) return;
    var s = kind === 'tts' ? state.tts : state.asr;
    var p = find(s.profiles, s.active);
    if (s.active === 'native') lbl.textContent = kind === 'tts' ? '原厂语音' : '原厂识别（已停服）';
    else if (s.active === 'auto') lbl.textContent = '自动选择（推荐）';
    else lbl.textContent = p ? (p.name || '未命名配置') : '自动选择（推荐）';
  }

  function showResult(box, text, kind) {
    if (!box) return;
    box.className = 'r1-result-box ' + (kind === 'ok' ? 'is-ok' : kind === 'err' ? 'is-err' : 'is-info');
    box.textContent = text;
  }

  function changed() {
    try { state.onChange(); } catch (e) { }
  }

  function closeMenus() {
    var menus = state.root.querySelectorAll('.r1-combo-menu');
    for (var i = 0; i < menus.length; i++) menus[i].classList.add('r1-hidden');
    var btns = state.root.querySelectorAll('[data-act^="open-"]');
    for (var j = 0; j < btns.length; j++) btns[j].setAttribute('aria-expanded', 'false');
  }

  function menuItems(kind) {
    var items = [
      { value: 'auto', label: '自动选择（推荐）', sub: '按顺序尝试所有自定义配置' },
      { value: 'native', label: kind === 'tts' ? '原厂语音' : '原厂识别（已停服）', sub: kind === 'tts' ? '本地直出，不经过网络' : '云端已停止服务' }
    ];
    var arr = kind === 'tts' ? state.tts.profiles : state.asr.profiles;
    for (var i = 0; i < arr.length; i++) {
      items.push({ value: arr[i].id, label: arr[i].name || '未命名配置', sub: hostOf(arr[i].url) || '未填地址' });
    }
    return items;
  }

  function openMenu(kind) {
    var menu = state.root.querySelector('[data-el="' + kind + 'Menu"]');
    var btn = state.root.querySelector('[data-act="open-' + kind + '"]');
    if (!menu) return;
    if (!menu.classList.contains('r1-hidden')) { closeMenus(); return; }
    closeMenus();
    var items = menuItems(kind);
    var html = '';
    var active = kind === 'tts' ? state.tts.active : state.asr.active;
    for (var i = 0; i < items.length; i++) {
      var it = items[i];
      html += '<button type="button" role="option" class="r1-combo-item' + (it.value === active ? ' is-active' : '') + '" data-act="pick-' + kind + '" data-value="' + esc(it.value) + '">'
        + '<span class="r1-combo-item-main">' + esc(it.label) + '</span>'
        + '<span class="r1-combo-item-sub">' + esc(it.sub) + '</span>'
        + '</button>';
    }
    menu.innerHTML = html;
    menu.classList.remove('r1-hidden');
    if (btn) btn.setAttribute('aria-expanded', 'true');
  }

  function pick(kind, value) {
    var s = kind === 'tts' ? state.tts : state.asr;
    s.active = value === '' ? 'auto' : value;
    renderSections();
    changed();
  }

  // ---------------------------------------------------------------- 编辑器

  function newDraft(kind) {
    var n = (kind === 'tts' ? state.tts.profiles.length : state.asr.profiles.length) + 1;
    if (kind === 'tts') {
      return { id: uid('tts'), name: '配置 ' + n, url: '', model: 'grok-tts', voice: 'default', key: '', hasKey: false };
    }
    return { id: uid('asr'), name: '网关 ' + n, url: '', token: '', hasToken: false };
  }

  function openEditor(kind, id) {
    var s = kind === 'tts' ? state.tts : state.asr;
    var src = id ? find(s.profiles, id) : null;
    var draft = src
      ? { id: src.id, name: src.name, url: src.url, model: src.model, voice: src.voice, key: '', hasKey: src.hasKey, token: '', hasToken: src.hasToken }
      : newDraft(kind);
    state.editor = { kind: kind, draft: draft, isNew: !src };

    var box = state.root.querySelector('[data-el="editor"]');
    var title = state.root.querySelector('[data-el="editorTitle"]');
    var body = state.root.querySelector('[data-el="editorBody"]');
    var del = state.root.querySelector('[data-act="editor-delete"]');
    if (!box || !body) return;

    title.textContent = (src ? '编辑' : '新增') + (kind === 'tts' ? '语音合成配置' : '语音识别配置');
    body.innerHTML = editorBodyHtml(state.editor);
    if (del) del.classList.toggle('r1-hidden', !src);

    bindEditorFields();
    // 「试听 / 检查网关」按钮是随草稿渲染的，无法在 mount 时一次绑定
    var testBtn = body.querySelector('[data-act="editor-test-tts"]');
    if (testBtn) testBtn.addEventListener('click', testDraftTts);
    var asrBtn = body.querySelector('[data-act="editor-test-asr"]');
    if (asrBtn) asrBtn.addEventListener('click', testDraftAsr);
    box.classList.remove('r1-hidden');
    document.body.classList.add('r1-sheet-open');
    var first = el('vpName');
    if (first && !state.mobile) first.focus();
  }

  function closeEditor() {
    var box = state.root.querySelector('[data-el="editor"]');
    if (box) box.classList.add('r1-hidden');
    document.body.classList.remove('r1-sheet-open');
    state.editor = null;
  }

  function editorInput(id, key) {
    var input = el(id);
    if (!input || !state.editor) return;
    input.addEventListener('input', function () {
      state.editor.draft[key] = input.value;
    });
  }

  function bindEditorFields() {
    if (!state.editor) return;
    var kind = state.editor.kind;
    editorInput('vpName', 'name');
    editorInput('vpUrl', 'url');
    if (kind === 'tts') {
      editorInput('vpVoice', 'voice');
      editorInput('vpModel', 'model');
      editorInput('vpKey', 'key');
    } else {
      editorInput('vpToken', 'token');
    }
  }

  function editorPayload() {
    var d = state.editor.draft;
    var o = { id: d.id, name: d.name, url: d.url };
    if (state.editor.kind === 'tts') {
      o.model = d.model;
      o.voice = d.voice;
      if (d.key) o.key = d.key;
    } else if (d.token) {
      o.token = d.token;
    }
    return o;
  }

  function saveDraft() {
    if (!state.editor) return;
    var d = state.editor.draft;
    var kind = state.editor.kind;
    var box = state.root.querySelector('[data-el="editorResult"]');
    var url = String(d.url || '').trim();
    if (url && !isHttpUrl(url)) {
      showResult(box, '接口地址要以 http:// 或 https:// 开头', 'err');
      return;
    }
    d.url = url;
    d.name = String(d.name || '').trim();
    if (!d.name) d.name = kind === 'tts' ? '未命名配置' : '未命名网关';

    var s = kind === 'tts' ? state.tts : state.asr;
    var i = indexOf(s.profiles, d.id);
    if (i >= 0) {
      s.profiles[i] = d;
    } else {
      s.profiles.push(d);
      // 新增后从原厂切到自动，避免「加了配置却还在用原厂」
      if (s.active === 'native') s.active = 'auto';
    }
    closeEditor();
    renderSections();
    changed();
  }

  function deleteDraft() {
    if (!state.editor) return;
    var d = state.editor.draft;
    var kind = state.editor.kind;
    var s = kind === 'tts' ? state.tts : state.asr;
    var i = indexOf(s.profiles, d.id);
    if (i < 0) { closeEditor(); return; }
    var name = s.profiles[i].name || '这份配置';
    if (!window.confirm('删除「' + name + '」？删除后不可恢复。')) return;
    s.profiles.splice(i, 1);
    if (s.active === d.id) s.active = 'auto';
    closeEditor();
    renderSections();
    changed();
  }

  function testDraftTts() {
    if (!state.editor) return;
    var box = state.root.querySelector('[data-el="editorResult"]');
    var sampleEl = el(pfx('tts', 'Sample'));
    var text = sampleEl && sampleEl.value.trim() ? sampleEl.value.trim() : '斐讯 R1 语音合成测试正常。';
    var payload = editorPayload();
    if (!payload.url) { showResult(box, '先填接口地址再试听', 'err'); return; }
    showResult(box, '正在合成并下发音箱播报…', 'info');
    window.R1.request('POST', '/api/v1/tts/test', { text: text, engine: payload.id, profile: payload }, 25000)
      .then(function (res) {
        if (res.engine === 'native') {
          showResult(box, '已用原厂语音播报（本地直出，无首音耗时）', 'ok');
        } else {
          var ms = (typeof res.firstAudioMs === 'number' && res.firstAudioMs >= 0) ? (res.firstAudioMs + 'ms') : '未测到';
          showResult(box, '已用「' + (res.engineName || res.engine) + '」播报 · 首音 ' + ms + ' · ' + (res.endpoint || ''), 'ok');
        }
        window.R1.toast('语音试听正常', 'ok');
      })
      .catch(function (e) {
        showResult(box, '试听失败：' + e.message, 'err');
      });
  }

  function testDraftAsr() {
    if (!state.editor) return;
    var d = state.editor.draft;
    var box = state.root.querySelector('[data-el="editorResult"]');
    if (!d.url) { showResult(box, '先填网关地址', 'err'); return; }
    showResult(box, '正在读取网关用量 /usage …', 'info');
    window.R1.request('GET', '/api/v1/asr/health?url=' + encodeURIComponent(d.url) + '&token=' + encodeURIComponent(d.token || ''), null, 15000)
      .then(function (res) {
        if (res.ok) showResult(box, '网关可用 · ' + res.endpoint + ' · 账单月 ' + (res.billingMonth || '?') + ' · 重置日 ' + (res.resetDate || '?'), 'ok');
        else showResult(box, (res.error || '用量读取失败') + ' · ' + res.endpoint, 'err');
      })
      .catch(function (e) { showResult(box, e.message, 'err'); });
  }

  // ---------------------------------------------------------------- 页面级测试

  function activeTarget(kind) {
    var s = kind === 'tts' ? state.tts : state.asr;
    return find(s.profiles, s.active);
  }

  function testTts() {
    var sampleEl = el(pfx('tts', 'Sample'));
    var box = state.root.querySelector('[data-el="ttsResult"]');
    var text = sampleEl && sampleEl.value.trim() ? sampleEl.value.trim() : '斐讯 R1 语音合成测试正常。';
    var payload = { text: text };
    if (state.tts.active === 'native') {
      payload.engine = 'native';
    } else if (state.tts.active === 'auto') {
      payload.engine = 'auto';
    } else {
      payload.engine = state.tts.active;
      var p = activeTarget('tts');
      if (p) payload.profile = { id: p.id, name: p.name, url: p.url, model: p.model, voice: p.voice, key: p.key };
    }
    showResult(box, '正在合成并下发音箱播报…', 'info');
    window.R1.request('POST', '/api/v1/tts/test', payload, 25000)
      .then(function (res) {
        if (res.engine === 'native') {
          showResult(box, '已用原厂语音播报（本地直出，无首音耗时）', 'ok');
        } else {
          var ms = (typeof res.firstAudioMs === 'number' && res.firstAudioMs >= 0) ? (res.firstAudioMs + 'ms') : '未测到';
          var auto = res.auto && res.chainSize > 1 ? ('（自动从 ' + res.chainSize + ' 份里选中）') : '';
          showResult(box, '已用「' + (res.engineName || res.engine) + '」播报' + auto + ' · 首音 ' + ms + ' · ' + (res.endpoint || ''), 'ok');
        }
        window.R1.toast('语音试听正常', 'ok');
      })
      .catch(function (e) {
        showResult(box, '试听失败：' + e.message, 'err');
        window.R1.toast('TTS 测试失败：' + e.message, 'err');
      });
  }

  function testAsrHealth() {
    var box = state.root.querySelector('[data-el="asrResult"]');
    var p = activeTarget('asr') || state.asr.profiles[0];
    if (!p || !p.url) { showResult(box, '先新增一个网关配置', 'err'); return; }
    showResult(box, '正在读取网关用量 /usage …', 'info');
    window.R1.request('GET', '/api/v1/asr/health?url=' + encodeURIComponent(p.url) + '&token=' + encodeURIComponent(p.token || ''), null, 15000)
      .then(function (res) {
        if (res.ok) showResult(box, '网关可用 · ' + res.endpoint + ' · 账单月 ' + (res.billingMonth || '?') + ' · 重置日 ' + (res.resetDate || '?'), 'ok');
        else showResult(box, (res.error || '用量读取失败') + ' · ' + res.endpoint, 'err');
      })
      .catch(function (e) { showResult(box, e.message, 'err'); });
  }

  function testAsrWav(input) {
    var box = state.root.querySelector('[data-el="asrResult"]');
    var f = input.files && input.files[0];
    var p = activeTarget('asr') || state.asr.profiles[0];
    if (!p || !p.url) { showResult(box, '先新增一个网关配置', 'err'); return; }
    if (!f) return;
    var reader = new FileReader();
    showResult(box, '正在上传「' + f.name + '」转写…', 'info');
    reader.onload = function () {
      var b64 = String(reader.result || '').replace(/^data:[^,]*,/, '');
      window.R1.request('POST', '/api/v1/asr/test', { url: p.url, token: p.token || '', audio: b64 }, 30000)
        .then(function (res) {
          if (res.ok) showResult(box, '转写成功：「' + res.text + '」 · ' + (res.durationMs || 0) + 'ms · ' + (res.via || res.endpoint), 'ok');
          else showResult(box, '转写失败：' + (res.error || '没有返回文本'), 'err');
        })
        .catch(function (e) { showResult(box, '转写失败：' + e.message, 'err'); });
    };
    reader.onerror = function () { showResult(box, '读取文件失败', 'err'); };
    reader.readAsDataURL(f);
    input.value = '';
  }

  // ---------------------------------------------------------------- 事件绑定

  function bindSectionActs() {
    bindAct('tts-add', function () { openEditor('tts', null); });
    bindAct('asr-add', function () { openEditor('asr', null); });
    bindAct('tts-test', testTts);
    bindAct('asr-health', testAsrHealth);
    bindAct('asr-wav', function () {
      var f = state.root.querySelector('[data-el="asrFile"]');
      if (f) f.click();
    });
    var file = state.root.querySelector('[data-el="asrFile"]');
    if (file) file.addEventListener('change', function () { testAsrWav(this); });
  }

  function bindAct(act, fn) {
    var btns = state.root.querySelectorAll('[data-act="' + act + '"]');
    for (var i = 0; i < btns.length; i++) btns[i].addEventListener('click', fn);
  }

  function bindDelegation() {
    var root = state.root;
    root.addEventListener('keydown', function (e) {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      var node = e.target;
      var act = node && node.getAttribute ? node.getAttribute('data-act') : null;
      if (act === 'tts-edit' || act === 'asr-edit') {
        e.preventDefault();
        openEditor(act === 'tts-edit' ? 'tts' : 'asr', node.getAttribute('data-id'));
      }
    });
    root.addEventListener('click', function (e) {
      var node = e.target;
      while (node && node !== root) {
        var act = node.getAttribute ? node.getAttribute('data-act') : null;
        if (act) {
          if (act.indexOf('pick-') === 0) {
            e.stopPropagation();
            pick(act.indexOf('tts') > 0 ? 'tts' : 'asr', node.getAttribute('data-value'));
            return;
          }
          if (act === 'tts-edit' || act === 'asr-edit') {
            e.stopPropagation();
            openEditor(act === 'tts-edit' ? 'tts' : 'asr', node.getAttribute('data-id'));
            return;
          }
          if (act === 'open-tts' || act === 'open-asr') {
            e.stopPropagation();
            openMenu(act === 'open-tts' ? 'tts' : 'asr');
            return;
          }
        }
        node = node.parentNode;
      }
      closeMenus();
    });
  }

  function bindEditor() {
    bindAct('editor-close', closeEditor);
    bindAct('editor-cancel', closeEditor);
    bindAct('editor-save', saveDraft);
    bindAct('editor-delete', deleteDraft);

    var mask = state.root.querySelector('[data-el="editor"]');
    if (mask) {
      mask.addEventListener('click', function (e) {
        if (e.target === mask) closeEditor();
      });
    }
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape' && state.editor) closeEditor();
    });
  }

  // ---------------------------------------------------------------- 对外接口

  function mount(opts) {
    state.root = el(opts.root);
    state.mobile = !!opts.mobile;
    state.onChange = opts.onChange || function () {};
    if (!state.root) return;
    state.root.innerHTML = '<div class="r1-voice-stack" data-el="sections"></div>' + editorShell();
    bindEditor();
    bindDelegation();
    renderSections();
  }

  function load(config) {
    var c = config || {};
    state.tts.profiles = normalizeProfiles(c.ttsProfiles, false);
    state.tts.active = normActive(c.ttsActive, state.tts.profiles);
    state.asr.profiles = normalizeProfiles(c.asrProfiles, true);
    state.asr.active = normActive(c.asrActive, state.asr.profiles);
    if (state.editor) closeEditor();
    renderSections();
  }

  function patch() {
    var tts = [], asr = [];
    for (var i = 0; i < state.tts.profiles.length; i++) {
      var p = state.tts.profiles[i];
      var o = { id: p.id, name: p.name, url: p.url, model: p.model, voice: p.voice };
      if (p.key) o.key = p.key;
      tts.push(o);
    }
    for (var j = 0; j < state.asr.profiles.length; j++) {
      var a = state.asr.profiles[j];
      var o2 = { id: a.id, name: a.name, url: a.url };
      if (a.token) o2.token = a.token;
      asr.push(o2);
    }
    return {
      ttsActive: state.tts.active,
      ttsProfiles: tts,
      asrActive: state.asr.active,
      asrProfiles: asr
    };
  }

  function afterSave() {
    var all = state.tts.profiles.concat(state.asr.profiles);
    for (var i = 0; i < all.length; i++) {
      if (all[i].key) { all[i].hasKey = true; all[i].key = ''; }
      if (all[i].token) { all[i].hasToken = true; all[i].token = ''; }
    }
    renderSections();
  }

  window.R1Voice = {
    mount: mount,
    load: load,
    patch: patch,
    afterSave: afterSave
  };
})();
