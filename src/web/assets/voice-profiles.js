/**
 * 语音配置（TTS / ASR）多配置编辑器
 * ------------------------------------------------------------
 * 设置页「语音」区块的共用实现：桌面端与移动端都挂同一套逻辑，避免两边各写一份再走样。
 *
 * 交互约定：
 *  - 「使用配置」下拉：自动选择 / 原厂 / 某一个已保存的配置；
 *  - 自动模式按列表顺序逐个尝试，全失败才回落原厂（由设备端 VoiceProfiles 执行）；
 *  - 试听直接带上页面里还没保存的参数，不需要先点保存；
 *  - 密钥只在输入框里现填现传，留空表示「沿用已保存的那份」。
 *
 * 依赖：window.R1（request / toast），r1-* 样式类。
 */
(function () {
  'use strict';

  var state = {
    root: null,
    mobile: false,
    onChange: function () {},
    tts: { active: 'auto', profiles: [], editing: '' },
    asr: { active: 'auto', profiles: [], editing: '' }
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

  // ---------------------------------------------------------------- 渲染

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

  function field(label, type, id, value, placeholder) {
    return ''
      + '<div class="r1-field">'
      +   '<label class="r1-label" for="' + id + '">' + esc(label) + '</label>'
      +   '<input id="' + id + '" type="' + type + '" class="r1-input r1-mono" value="' + esc(value) + '" placeholder="' + esc(placeholder || '') + '" autocomplete="off">'
      + '</div>';
  }

  function fullField(label, type, id, value, placeholder) {
    return '<div class="r1-field r1-col-full">' +
      '<label class="r1-label" for="' + id + '">' + esc(label) + '</label>' +
      '<input id="' + id + '" type="' + type + '" class="r1-input r1-mono" value="' + esc(value) + '" placeholder="' + esc(placeholder || '') + '" autocomplete="off">' +
      '</div>';
  }

  function ttsFieldsHtml(profile) {
    if (!profile) return '';
    return ''
      + '<div class="r1-form-grid" data-el="ttsFields">'
      +   field('配置名称', 'text', pfx('tts', 'Name'), profile.name, '例如：家里网关')
      +   field('音色', 'text', pfx('tts', 'Voice'), profile.voice, 'default / alloy / nova')
      +   field('语音模型', 'text', pfx('tts', 'Model'), profile.model, 'grok-tts')
      +   fullField('接口地址', 'text', pfx('tts', 'Url'), profile.url, 'http://192.168.1.10:8317/v1/audio/speech')
      +   fullField('语音密钥（可选）', 'password', pfx('tts', 'Key'), '', profile.hasKey ? '已保存，留空不改' : '需要 Bearer 令牌时填写')
      + '</div>';
  }

  function asrFieldsHtml(profile) {
    if (!profile) return '';
    return ''
      + '<div class="r1-form-grid" data-el="asrFields">'
      +   field('配置名称', 'text', pfx('asr', 'Name'), profile.name, '例如：家里网关')
      +   fullField('网关地址', 'text', pfx('asr', 'Url'), profile.url, 'http://192.168.1.10:8720')
      +   fullField('网关令牌', 'password', pfx('asr', 'Token'), '', profile.hasToken ? '已保存，留空不改' : '整合网关的 X-API-Key')
      + '</div>';
  }

  function listHtml(kind, profiles, emptyText) {
    if (!profiles.length) {
      return '<p class="r1-hint">' + esc(emptyText) + '</p>';
    }
    var html = '<div class="r1-voice-list">';
    for (var i = 0; i < profiles.length; i++) {
      var p = profiles[i];
      html += '<div class="r1-voice-row">'
        + '<span class="r1-voice-idx">' + (i + 1) + '</span>'
        + '<span class="r1-voice-name">' + esc(p.name || '未命名配置') + '</span>'
        + '<span class="r1-voice-host r1-mono">' + esc(hostOf(p.url) || '未填地址') + '</span>'
        + '<button type="button" class="r1-btn r1-btn-ghost r1-btn-sm" data-act="' + kind + '-edit" data-id="' + esc(p.id) + '">编辑</button>'
        + '</div>';
    }
    html += '</div>';
    return html;
  }

  function ttsSectionHtml() {
    var s = state.tts;
    var active = s.active;
    var editing = s.profiles.length ? (find(s.profiles, s.editing) || s.profiles[0]) : null;
    var label = active === 'native' ? '原厂语音'
      : active === 'auto' ? '自动选择（推荐）'
      : (find(s.profiles, active) ? (find(s.profiles, active).name || '未命名配置') : '自动选择（推荐）');
    var hint = active === 'native'
      ? '使用原厂离线语音，不经过网络，首音最快；多份自定义配置仍会保留。'
      : active === 'auto'
        ? (s.profiles.length
          ? '按列表顺序自动尝试，前一份失败就换下一份；全部失败时回落到原厂语音。'
          : '还没有自定义配置，当前实际使用原厂语音。')
        : '只用这份配置；它失败时直接回落到原厂语音，不会自动换别的。';

    var html = '<div class="r1-subcard">'
      + '<div class="r1-group-title">合成 · 语音输出</div>'
      + comboHtml('tts', '语音合成引擎 (TTS)', label, hint)
      + '<input type="hidden" data-el="ttsActive" value="' + esc(active) + '">';

    if (active !== 'native') {
      html += '<div class="r1-col-full" data-el="ttsList">'
        + listHtml('tts', s.profiles, '还没有自定义配置，点下面的「新增配置」添加一个。')
        + '</div>';
      if (editing) html += ttsFieldsHtml(editing);
      html += '<div class="r1-row" style="gap:10px;flex-wrap:wrap;">'
        + '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="tts-add">新增配置</button>'
        + (editing ? '<button type="button" class="r1-btn r1-btn-outlined r1-btn-sm" data-act="tts-del">删除当前配置</button>' : '')
        + '</div>'
        + '<div class="r1-field">'
        +   '<label class="r1-label" for="' + pfx('tts', 'Sample') + '">试听文本</label>'
        +   '<div class="r1-row" style="gap:10px;">'
        +     '<input id="' + pfx('tts', 'Sample') + '" type="text" class="r1-input r1-flex-1" value="斐讯 R1 语音合成测试正常。">'
        +     '<button type="button" class="r1-btn r1-btn-tonal" data-act="tts-test">立即试听</button>'
        +   '</div>'
        + '</div>'
        + '<div class="r1-result-box r1-hidden" data-el="ttsResult"></div>';
    } else {
      html += '<div class="r1-col-full" data-el="ttsList">'
        + listHtml('tts', s.profiles, '当前没有自定义配置。')
        + '</div>'
        + '<div class="r1-row" style="gap:10px;flex-wrap:wrap;">'
        + '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="tts-add">添加自定义配置</button>'
        + '</div>'
        + '<div class="r1-field">'
        +   '<label class="r1-label" for="' + pfx('tts', 'Sample') + '">试听文本</label>'
        +   '<div class="r1-row" style="gap:10px;">'
        +     '<input id="' + pfx('tts', 'Sample') + '" type="text" class="r1-input r1-flex-1" value="斐讯 R1 语音合成测试正常。">'
        +     '<button type="button" class="r1-btn r1-btn-tonal" data-act="tts-test">立即试听</button>'
        +   '</div>'
        + '</div>'
        + '<div class="r1-result-box r1-hidden" data-el="ttsResult"></div>';
    }
    html += '</div>';
    return html;
  }

  function asrSectionHtml() {
    var s = state.asr;
    var active = s.active;
    var editing = s.profiles.length ? (find(s.profiles, s.editing) || s.profiles[0]) : null;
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

    var html = '<div class="r1-subcard">'
      + '<div class="r1-group-title">识别 · 语音输入</div>'
      + comboHtml('asr', '语音识别引擎 (ASR)', label, hint)
      + '<input type="hidden" data-el="asrActive" value="' + esc(active) + '">'
      + '<div class="r1-col-full" data-el="asrList">'
      + listHtml('asr', s.profiles, '还没有自定义网关，点下面的「新增配置」添加一个。')
      + '</div>';

    if (active !== 'native' && editing) html += asrFieldsHtml(editing);

    html += '<div class="r1-row" style="gap:10px;flex-wrap:wrap;">'
      + '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="asr-add">新增配置</button>'
      + (active !== 'native' && editing ? '<button type="button" class="r1-btn r1-btn-outlined r1-btn-sm" data-act="asr-del">删除当前配置</button>' : '')
      + '<button type="button" class="r1-btn r1-btn-tonal r1-btn-sm" data-act="asr-health">检查网关</button>'
      + '<button type="button" class="r1-btn r1-btn-outlined r1-btn-sm" data-act="asr-wav">上传 WAV 测试</button>'
      + '</div>'
      + '<input type="file" accept=".wav,audio/wav" data-el="asrFile" class="r1-hidden">'
      + '<div class="r1-result-box r1-hidden" data-el="asrResult"></div>'
      + '</div>';
    return html;
  }

  function render() {
    var root = state.root;
    if (!root) return;
    root.innerHTML = ttsSectionHtml() + asrSectionHtml();
    bindStructure();
  }

  // ---------------------------------------------------------------- 事件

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
    if (value !== 'native') {
      s.editing = find(s.profiles, value) ? value : (s.profiles[0] ? s.profiles[0].id : '');
    } else {
      s.editing = '';
    }
    render();
    changed();
  }

  function addProfile(kind) {
    var s = kind === 'tts' ? state.tts : state.asr;
    var id = uid(kind);
    var n = s.profiles.length + 1;
    if (kind === 'tts') {
      s.profiles.push({ id: id, name: '配置 ' + n, url: '', model: 'grok-tts', voice: 'default', key: '', hasKey: false });
    } else {
      s.profiles.push({ id: id, name: '网关 ' + n, url: '', token: '', hasToken: false });
    }
    s.editing = id;
    if (s.active === 'native') s.active = 'auto';
    render();
    changed();
  }

  function delProfile(kind) {
    var s = kind === 'tts' ? state.tts : state.asr;
    var id = s.editing || (s.active !== 'auto' && s.active !== 'native' ? s.active : '');
    var i = indexOf(s.profiles, id);
    if (i < 0) return;
    var name = s.profiles[i].name || '这份配置';
    if (!window.confirm('删除「' + name + '」？')) return;
    s.profiles.splice(i, 1);
    if (s.active === id) s.active = 'auto';
    s.editing = s.profiles[0] ? s.profiles[0].id : '';
    render();
    changed();
  }

  function editingProfile(kind) {
    var s = kind === 'tts' ? state.tts : state.asr;
    return find(s.profiles, s.editing) || s.profiles[0] || null;
  }

  function payloadOf(kind, p) {
    var o = { id: p.id, name: p.name, url: p.url };
    if (kind === 'tts') {
      o.model = p.model;
      o.voice = p.voice;
      if (p.key) o.key = p.key;
    } else {
      if (p.token) o.token = p.token;
    }
    return o;
  }

  function bindField(kind, name, field, onInput) {
    var input = el(pfx(kind, name));
    if (!input) return;
    input.addEventListener('input', function () {
      var p = editingProfile(kind);
      if (p) {
        p[field] = input.value;
        if (field === 'name' || field === 'url') updateLabel(kind);
      }
      if (onInput) onInput(p);
      changed();
    });
    input.addEventListener('focus', function () { if (input.type === 'password') input.placeholder = ''; });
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

  function bindStructure() {
    var root = state.root;

    var openBtns = root.querySelectorAll('[data-act^="open-"]');
    for (var i = 0; i < openBtns.length; i++) {
      openBtns[i].addEventListener('click', function (e) {
        e.stopPropagation();
        openMenu(this.getAttribute('data-act').indexOf('tts') > 0 ? 'tts' : 'asr');
      });
    }
    var picks = root.querySelectorAll('[data-act^="pick-"]');
    for (var j = 0; j < picks.length; j++) {
      // 菜单项是点开时才生成的，这里绑不上，统一走下面的委托
      picks[j].setAttribute('data-bound', '1');
    }
    if (!root.dataset.pickBound) {
      root.dataset.pickBound = '1';
      root.addEventListener('click', function (e) {
        var node = e.target;
        while (node && node !== root) {
          var act = node.getAttribute ? node.getAttribute('data-act') : null;
          if (act && act.indexOf('pick-') === 0) {
            e.stopPropagation();
            pick(act.indexOf('tts') > 0 ? 'tts' : 'asr', node.getAttribute('data-value'));
            return;
          }
          node = node.parentNode;
        }
      });
    }
    var edits = root.querySelectorAll('[data-act$="-edit"]');
    for (var k = 0; k < edits.length; k++) {
      edits[k].addEventListener('click', function () {
        var kind = this.getAttribute('data-act').indexOf('tts') === 0 ? 'tts' : 'asr';
        var s = kind === 'tts' ? state.tts : state.asr;
        s.editing = this.getAttribute('data-id');
        render();
      });
    }

    bindAct('tts-add', function () { addProfile('tts'); });
    bindAct('tts-del', function () { delProfile('tts'); });
    bindAct('asr-add', function () { addProfile('asr'); });
    bindAct('asr-del', function () { delProfile('asr'); });
    bindAct('tts-test', testTts);
    bindAct('asr-health', testAsrHealth);
    bindAct('asr-wav', function () {
      var f = root.querySelector('[data-el="asrFile"]');
      if (f) f.click();
    });

    bindField('tts', 'Name', 'name');
    bindField('tts', 'Voice', 'voice');
    bindField('tts', 'Model', 'model');
    bindField('tts', 'Url', 'url');
    bindField('tts', 'Key', 'key');
    bindField('asr', 'Name', 'name');
    bindField('asr', 'Url', 'url');
    bindField('asr', 'Token', 'token');

    var file = root.querySelector('[data-el="asrFile"]');
    if (file) file.addEventListener('change', function () { testAsrWav(this); });
  }

  function bindAct(act, fn) {
    var btns = state.root.querySelectorAll('[data-act="' + act + '"]');
    for (var i = 0; i < btns.length; i++) btns[i].addEventListener('click', fn);
  }

  // ---------------------------------------------------------------- 测试

  function testTts() {
    var sampleEl = el(pfx('tts', 'Sample'));
    var box = state.root.querySelector('[data-el="ttsResult"]');
    var text = sampleEl ? sampleEl.value.trim() : '';
    if (!text) text = '斐讯 R1 语音合成测试正常。';
    var payload = { text: text };
    if (state.tts.active === 'native') {
      payload.engine = 'native';
    } else if (state.tts.active === 'auto') {
      payload.engine = 'auto';
    } else {
      payload.engine = state.tts.active;
      var p = find(state.tts.profiles, state.tts.active);
      if (p) payload.profile = payloadOf('tts', p);
    }
    showResult(box, '正在合成并下发音箱播报…', 'info');
    window.R1.request('POST', '/api/v1/tts/test', payload, 25000)
      .then(function (res) {
        var engine = res.engine || '';
        if (engine === 'native') {
          showResult(box, '已用原厂语音播报（本地直出，无首音耗时）', 'ok');
        } else {
          var ms = (typeof res.firstAudioMs === 'number' && res.firstAudioMs >= 0) ? (res.firstAudioMs + 'ms') : '未测到';
          var auto = res.auto && res.chainSize > 1 ? ('（自动从 ' + res.chainSize + ' 份里选中）') : '';
          showResult(box, '已用「' + (res.engineName || engine) + '」播报' + auto + ' · 首音 ' + ms + ' · ' + (res.endpoint || ''), 'ok');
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
    var p = editingProfile('asr') || find(state.asr.profiles, state.asr.active);
    var url = p && p.url ? p.url : '';
    var token = p && p.token ? p.token : '';
    if (!url) { showResult(box, '先填一个网关地址', 'err'); return; }
    showResult(box, '正在读取网关用量 /usage …', 'info');
    window.R1.request('GET', '/api/v1/asr/health?url=' + encodeURIComponent(url) + '&token=' + encodeURIComponent(token), null, 15000)
      .then(function (res) {
        if (res.ok) {
          showResult(box, '网关可用 · ' + res.endpoint + ' · 账单月 ' + (res.billingMonth || '?') + ' · 重置日 ' + (res.resetDate || '?'), 'ok');
        } else {
          showResult(box, (res.error || '用量读取失败') + ' · ' + res.endpoint, 'err');
        }
      })
      .catch(function (e) { showResult(box, e.message, 'err'); });
  }

  function testAsrWav(input) {
    var box = state.root.querySelector('[data-el="asrResult"]');
    var f = input.files && input.files[0];
    if (!f) return;
    var p = editingProfile('asr') || find(state.asr.profiles, state.asr.active);
    var url = p && p.url ? p.url : '';
    var token = p && p.token ? p.token : '';
    if (!url) { showResult(box, '先填一个网关地址', 'err'); return; }
    var reader = new FileReader();
    showResult(box, '正在上传「' + f.name + '」转写…', 'info');
    reader.onload = function () {
      var b64 = String(reader.result).replace(/^data:[^,]*,/, '');
      window.R1.request('POST', '/api/v1/asr/test', { url: url, token: token, audio: b64 }, 30000)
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

  // ---------------------------------------------------------------- 对外接口

  function mount(opts) {
    state.root = el(opts.root);
    state.mobile = !!opts.mobile;
    state.onChange = opts.onChange || function () {};
    document.addEventListener('click', function (e) {
      if (!state.root || !state.root.contains(e.target)) closeMenus();
    });
  }

  function load(config) {
    var c = config || {};
    state.tts.profiles = normalizeProfiles(c.ttsProfiles, false);
    state.tts.active = normActive(c.ttsActive, state.tts.profiles);
    if (state.tts.active !== 'auto' && state.tts.active !== 'native') {
      state.tts.editing = state.tts.active;
    } else {
      state.tts.editing = state.tts.profiles[0] ? state.tts.profiles[0].id : '';
    }

    state.asr.profiles = normalizeProfiles(c.asrProfiles, true);
    state.asr.active = normActive(c.asrActive, state.asr.profiles);
    if (state.asr.active !== 'auto' && state.asr.active !== 'native') {
      state.asr.editing = state.asr.active;
    } else {
      state.asr.editing = state.asr.profiles[0] ? state.asr.profiles[0].id : '';
    }
    render();
  }

  function patch() {
    var tts = [], asr = [];
    for (var i = 0; i < state.tts.profiles.length; i++) tts.push(payloadOf('tts', state.tts.profiles[i]));
    for (var j = 0; j < state.asr.profiles.length; j++) asr.push(payloadOf('asr', state.asr.profiles[j]));
    return {
      ttsActive: state.tts.active,
      ttsProfiles: tts,
      asrActive: state.asr.active,
      asrProfiles: asr
    };
  }

  function afterSave() {
    // 保存成功后把「现填的密钥」标记成已保存，输入框回到掩码提示状态
    var all = state.tts.profiles.concat(state.asr.profiles);
    for (var i = 0; i < all.length; i++) {
      if (all[i].key) { all[i].hasKey = true; all[i].key = ''; }
      if (all[i].token) { all[i].hasToken = true; all[i].token = ''; }
    }
    render();
  }

  window.R1Voice = {
    mount: mount,
    load: load,
    patch: patch,
    afterSave: afterSave
  };
})();
