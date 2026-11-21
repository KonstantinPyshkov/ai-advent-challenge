const state = {
  config: null,
  sessions: [],
  current: null,
  streaming: false,
  memory: null,
  task: null,
  invariants: null,
  profiles: [],
  trace: [],
  stats: {
    turns: 0, steps: 0, tps: null,
    requestTokens: 0, lastCallTokens: 0, responseTokens: 0, historyTokens: 0,
    contextTokens: 0, contextLimit: 0, contextPercent: 0,
    requestCostRub: null, chatCostRub: null
  }
};

const $ = (id) => document.getElementById(id);

async function api(path, options = {}) {
  const response = await fetch(path, {
    headers: { 'Content-Type': 'application/json' },
    ...options
  });
  if (!response.ok) {
    let message = `HTTP ${response.status}`;
    try {
      const body = await response.json();
      if (body && body.error) message = body.error;
    } catch (e) { /* non-JSON error */ }
    throw new Error(message);
  }
  if (response.status === 204) return null;
  return response.json();
}

async function loadConfig() {
  try {
    state.config = await api('/api/config');
    $('model-badge').textContent =
      `${state.config.mode.toLowerCase()} · ${state.config.model}`;
    $('brand-sub').textContent = `${state.config.mode.toLowerCase()} agent`;
  } catch (e) {
    state.config = { mode: 'LOCAL', model: 'qwen3.5:9b-mlx', contextLimit: 8192 };
  }
}

function updateContextInfo() {
  const session = state.current;
  if (!session) {
    $('context-info').textContent = '—';
    return;
  }
  if ((session.strategy || 'full') === 'full') {
    $('context-info').textContent = 'Полная история';
  } else if (session.strategy === 'sliding') {
    $('context-info').textContent =
      `Последние ${state.config?.windowSize || 8} сообщений`;
  } else if (session.strategy === 'facts') {
    const count = Object.keys(session.facts || {}).length;
    $('context-info').textContent = `Facts: ${count}`;
  } else if (session.strategy === 'memory') {
    $('context-info').textContent = 'Рабочая + долговременная + последние 8';
  } else {
    const through = session.summaryThrough || 0;
    const summaryTokens = session.summary
      ? Math.ceil(session.summary.length / 3) : 0;
    $('context-info').textContent =
      `Сжато: ${through} · Summary: ${summaryTokens} токенов`;
  }
}

function isCompatible(session) {
  return !!session && !!state.config
    && session.mode === state.config.mode
    && session.modelId === state.config.model;
}

const TASK_NEXT = {
  INTAKE: 'PLANNING',
  PLANNING: 'EXECUTION',
  EXECUTION: 'VALIDATION',
  VALIDATION: 'DONE'
};

function showTaskMessage(text, kind) {
  const box = $('task-message');
  if (!box) return;
  box.textContent = text || '';
  box.className = 'task-message' + (kind ? ' ' + kind : '');
  if (!text) box.classList.add('hidden');
}

function taskShort(value, limit = 90) {
  const text = String(value || '').trim();
  return text.length > limit ? text.slice(0, limit) + '…' : text;
}

function taskSurveyFilled(task) {
  const data = task.data || {};
  return ['goal', 'context', 'constraints', 'doneCriteria']
    .filter(key => String(data[key] || '').trim()).length;
}

function taskBlocker(task) {
  const next = TASK_NEXT[task.stage];
  if (!next) return 'Задача завершена';
  if (next === 'PLANNING' && taskSurveyFilled(task) < 4) {
    return 'Заполните анкету в чате';
  }
  if (next === 'EXECUTION' && !String(task.data?.plan || '').trim()) {
    return 'Сохраните план в чате';
  }
  if (next === 'VALIDATION' && !String(task.data?.result || '').trim()) {
    return 'Сохраните результат в чате';
  }
  if (next === 'DONE' && !task.validationPassed) {
    return 'Сначала пройдите проверку';
  }
  return '';
}

function renderTask(task) {
  state.task = task;
  const data = task.data || {};
  $('task-mode').checked = !!task.enabled;

  let info = `Этап: <b>${escapeHtml(task.stage)}</b><br>`
    + `Шаг: ${escapeHtml(task.step)}<br>`
    + `Ожидается: ${escapeHtml(task.expectedAction)}`;
  info += `<br>Анкета: ${taskSurveyFilled(task)} из 4`;
  if (String(data.plan || '').trim()) {
    info += `<br>План: ${escapeHtml(taskShort(data.plan))}`;
  }
  if (String(data.result || '').trim()) {
    info += `<br>Результат: ${escapeHtml(taskShort(data.result))}`;
  }
  if (task.validationMessage) {
    info += `<br><span class="${task.validationPassed ? 'task-passed' : 'task-failed'}">`
      + `Проверка: ${escapeHtml(task.validationMessage)}</span>`;
  }
  if (task.paused) {
    info += '<br><span class="task-paused">Задача на паузе</span>';
  }
  if (!task.enabled) {
    info += '<br><span class="task-paused">Режим задачи выключен</span>';
  }
  const blocker = taskBlocker(task);
  if (blocker && task.enabled && !task.paused) {
    info += `<br><span class="task-failed">${escapeHtml(blocker)}</span>`;
  }
  $('task-info').innerHTML = info;

  const next = TASK_NEXT[task.stage];
  $('task-next').textContent = next
    ? `Подтвердить переход в ${next}`
    : 'Задача завершена';
  $('task-next').disabled = !next || !task.enabled || task.paused || !!blocker;
  $('task-next').title = blocker || '';
}

async function loadTask() {
  if (!$('task-info')) return;
  if (!state.current) {
    state.task = null;
    $('task-info').textContent = '—';
    $('task-next').disabled = true;
    return;
  }
  try {
    const task = await api(`/api/task?sessionId=${encodeURIComponent(state.current.id)}`);
    renderTask(task);
  } catch (e) {
    $('task-info').textContent = 'Ошибка задачи';
  }
}

function showInvariantMessage(text, kind) {
  const box = $('invariants-message');
  if (!box) return;
  box.textContent = text || '';
  box.className = 'invariants-message' + (kind ? ' ' + kind : '');
  if (!text) box.classList.add('hidden');
}

function renderInvariants(data) {
  state.invariants = data || null;
  const global = data?.global || {};
  const session = data?.session || {};
  $('invariants-version').textContent =
    `глобальные ${global.count || 0} · в чате ${session.count || 0}`
    + ` · v${global.version || 0}/${session.version || 0}`;
  $('invariants-blocked').textContent = String(data?.blocked || 0);
  const list = $('invariants-list');
  const globalItems = global.invariants || [];
  const sessionItems = session.invariants || [];
  if (!globalItems.length && !sessionItems.length) {
    list.innerHTML = '<div class="inspector-muted">Инвариантов нет — политика не задана.</div>';
    return;
  }
  const part = (title, items) => {
    if (!items.length) return '';
    return `<div class="invariants-group-title">${escapeHtml(title)}</div>`
      + items.map(item => `
        <div class="invariant-item ${item.active ? '' : 'inactive'}"
             title="${escapeHtml(item.rule || '')}">
          <span>${escapeHtml(item.title)}
            <div class="invariant-rule">${escapeHtml(item.category || '')}</div>
          </span>
        </div>`).join('');
  };
  list.innerHTML = part('Глобальные', globalItems) + part('В чате', sessionItems);
}

async function loadInvariants() {
  const list = $('invariants-list');
  if (!list) return;
  const id = state.current?.id;
  try {
    const data = await api('/api/invariants'
      + (id ? `?sessionId=${encodeURIComponent(id)}` : ''));
    renderInvariants(data);
  } catch (e) {
    list.innerHTML = '<div class="inspector-muted">Не удалось загрузить инварианты</div>';
  }
}

async function reloadInvariants() {
  const button = $('invariants-reload');
  if (!button) return;
  button.disabled = true;
  try {
    const result = await api('/api/invariants/reload', {
      method: 'POST',
      body: JSON.stringify({ sessionId: state.current?.id || null })
    });
    await loadInvariants();
    const version = state.invariants?.session?.version ?? result.session?.version ?? '—';
    const changes = (result.changes || []).length;
    showInvariantMessage(changes
      ? `Версия ${version} применена · изменений: ${changes}`
      : `Версия ${version} применена · без изменений`, 'ok');
    appendTrace('invariant', `Инварианты перечитаны · версия ${version}`);
  } catch (e) {
    showInvariantMessage('Ошибка перечитывания: ' + e.message, 'error');
  } finally {
    button.disabled = false;
  }
}

function historyValue(value) {
  if (!value) return '—';
  try {
    const parsed = JSON.parse(value);
    if (parsed && typeof parsed === 'object') {
      const parts = [];
      if (parsed.title) parts.push(parsed.title);
      if (parsed.rule) parts.push(parsed.rule);
      if (Array.isArray(parsed.terms) && parsed.terms.length) {
        parts.push('terms: ' + parsed.terms.join(', '));
      }
      if (parsed.maxAmount != null) parts.push('max: ' + parsed.maxAmount);
      if (parsed.active === false) parts.push('active: false');
      return parts.join(' · ') || parsed.id || value;
    }
    return String(parsed);
  } catch (e) {
    return value;
  }
}

function historyScope(change) {
  return change.scope === 'GLOBAL' ? 'global' : 'чат';
}

async function openInvariantHistory() {
  const modal = $('invariants-modal');
  const body = $('invariants-history-body');
  if (!modal || !body) return;
  modal.classList.remove('hidden');
  body.innerHTML = '<div class="inspector-muted">Загрузка…</div>';
  const id = state.current?.id;
  try {
    const data = await api('/api/invariants/history'
      + (id ? `?sessionId=${encodeURIComponent(id)}&limit=100` : '?limit=100'));
    const changes = data.changes || [];
    if (!changes.length) {
      body.innerHTML = '<div class="inspector-muted">Изменений пока нет.</div>';
      return;
    }
    body.innerHTML = `<table class="history-table">
      <thead><tr><th>Время</th><th>Инвариант</th><th>Было</th><th>Стало</th><th>Причина</th></tr></thead>
      <tbody>${changes.map(change => `<tr>
        <td>${escapeHtml(formatMessageTime(change.changedAt))}</td>
        <td>${escapeHtml(change.invariantId || '—')}<br>
          <span class="history-action">${escapeHtml(historyScope(change))} · ${escapeHtml(change.action)}</span>
        </td>
        <td class="history-json">${escapeHtml(historyValue(change.oldJson))}</td>
        <td class="history-json">${escapeHtml(historyValue(change.newJson))}</td>
        <td>${escapeHtml(change.reason || '—')}</td>
      </tr>`).join('')}</tbody></table>`;
  } catch (e) {
    body.innerHTML = `<div class="invariants-message error">Не удалось загрузить историю: ${escapeHtml(e.message)}</div>`;
  }
}

async function loadProfiles() {
  try {
    const data = await api('/api/profiles');
    state.profiles = data.profiles || [];
    const active = data.active;
    const select = $('profile-active');
    select.innerHTML = state.profiles.map(p =>
      `<option value="${escapeHtml(p.id)}">${escapeHtml(p.name)}</option>`
    ).join('');
    if (active) {
      select.value = active.id;
      fillProfile(active);
    }
  } catch (e) {
    // Profile is optional for an empty installation.
  }
}

function fillProfile(profile) {
  $('profile-name').value = profile.name || '';
  $('profile-style').value = profile.style || 'detailed';
  $('profile-format').value = profile.format || 'code';
  $('profile-tone').value = profile.tone || 'formal';
  $('profile-constraints').value = profile.constraints || '';
  $('profile-preferences').value = profile.preferences || '';
  updateProfileTokens();
}

function updateProfileTokens() {
  const text = [
    $('profile-name').value, $('profile-style').value, $('profile-format').value,
    $('profile-tone').value, $('profile-constraints').value,
    $('profile-preferences').value
  ].join(' ');
  $('profile-tokens').textContent = `≈ ${Math.ceil(text.length / 3)} ток.`;
}

async function loadStats(id) {
  if (!id) return;
  try {
    const stats = await api(`/api/sessions/${id}/stats`);
    state.stats.requestTokens = stats.requestTokens || 0;
    state.stats.lastCallTokens = stats.lastCallTokens || 0;
    state.stats.responseTokens = stats.responseTokens || 0;
    state.stats.historyTokens = stats.historyTokens || 0;
    state.stats.contextTokens = stats.contextTokens || 0;
    state.stats.contextLimit = stats.contextLimit || 0;
    state.stats.contextPercent = stats.contextPercent || 0;
    state.stats.requestCostRub = stats.requestCostRub;
    state.stats.chatCostRub = stats.chatCostRub;
    updateStats();
  } catch (e) {
    // Stats are optional for an empty or deleted session.
  }
}

function memoryTime(value) {
  if (!value) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return date.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
}

function memoryKindLabel(kind) {
  if (kind === 'LIST') return 'список';
  if (kind === 'EPHEMERAL') return 'до завершения';
  return 'перезапись';
}

function renderMemoryRules(data) {
  const kinds = data.kinds || {};
  const rules = data.rules || [];
  const source = data.policySource === 'file'
    ? `из файла v${data.policyVersion || 0}`
    : 'по умолчанию';
  $('memory-rules').textContent =
    `Правил ${rules.length} · ${source} · перезапись ${kinds.SINGLE || 0} · `
    + `список ${kinds.LIST || 0} · до завершения ${kinds.EPHEMERAL || 0}`;
}

function memoryFactHtml(record) {
  const kind = memoryKindLabel(record.kind);
  if (record.kind === 'LIST') {
    const items = (record.items || []).map(item =>
      `<li>${escapeHtml(item.v)} <span class="memory-time">${memoryTime(item.at)}</span></li>`
    ).join('');
    return `<div class="memory-fact">`
      + `<div class="memory-fact-head"><span class="memory-key">${escapeHtml(record.key)}</span>`
      + `<span class="memory-kind">${kind}</span></div>`
      + `<ul class="memory-list">${items || '<li>—</li>'}</ul></div>`;
  }
  return `<div class="memory-fact">`
    + `<div class="memory-fact-head"><span class="memory-key">${escapeHtml(record.key)}</span>`
    + `<span class="memory-time">${memoryTime(record.recordedAt)}</span>`
    + `<span class="memory-kind">${kind}</span></div>`
    + `<div class="memory-value">${escapeHtml(record.value)}</div></div>`;
}

function renderMemoryFacts(data) {
  const working = data.working || [];
  const longTerm = data.longTerm || [];
  const box = $('memory-facts');
  if (!working.length && !longTerm.length) {
    box.innerHTML = '<div class="inspector-muted">Фактов пока нет</div>';
    return;
  }
  let html = '';
  if (working.length) {
    html += '<div class="memory-group">Рабочая</div>'
      + working.map(memoryFactHtml).join('');
  }
  if (longTerm.length) {
    html += '<div class="memory-group">Долговременная</div>'
      + longTerm.map(memoryFactHtml).join('');
  }
  box.innerHTML = html;
}

function renderMemoryCleanup(data) {
  const box = $('memory-cleanup');
  const cleanup = data.lastCleanup;
  if (!cleanup) {
    box.textContent = 'Очистка: —';
    box.classList.remove('ok');
    return;
  }
  box.textContent = `Очистка: ${memoryTime(cleanup.changedAt)} · после DONE · `
    + `удалено ${cleanup.oldValue || '0'} · long-term сохранён`;
  box.classList.add('ok');
}

async function loadMemory() {
  if (!state.current) {
    $('memory-info').textContent = '—';
    $('memory-rules').textContent = '—';
    $('memory-facts').innerHTML = '<div class="inspector-muted">Фактов пока нет</div>';
    $('memory-cleanup').textContent = 'Очистка: —';
    return;
  }
  try {
    const data = await api(`/api/memory?sessionId=${encodeURIComponent(state.current.id)}`);
    state.memory = data;
    const working = (data.working || []).length;
    const longTerm = (data.longTerm || []).length;
    $('memory-info').innerHTML =
      `Short: ${data.shortTerm?.count || 0} / ${data.shortTerm?.tokens || 0} ток. · `
      + `Working: ${working} / ${data.workingTokens || 0} ток. · `
      + `Long-term: ${longTerm} / ${data.longTermTokens || 0} ток.`;
    renderMemoryRules(data);
    renderMemoryFacts(data);
    renderMemoryCleanup(data);
    $('memory-prompt-result').classList.add('hidden');
  } catch (e) {
    $('memory-info').textContent = 'Ошибка памяти';
  }
}

const MEMORY_ACTION_LABELS = {
  CREATE: 'создан',
  REPLACE: 'замена',
  APPEND: 'дополнение',
  IGNORE_STALE: 'старый отклонён',
  CLEAR_WORKING: 'очистка'
};

function memoryChangeValue(value) {
  if (!value) return '—';
  const text = String(value);
  return text.length > 120 ? text.slice(0, 120) + '…' : text;
}

async function openMemoryChanges() {
  if (!state.current) return;
  const modal = $('memory-changes-modal');
  const body = $('memory-changes-body');
  modal.classList.remove('hidden');
  body.innerHTML = '<div class="inspector-muted">Загрузка…</div>';
  try {
    const changes = await api(
      `/api/memory/changes?sessionId=${encodeURIComponent(state.current.id)}&limit=100`);
    if (!changes.length) {
      body.innerHTML = '<div class="inspector-muted">Изменений пока нет</div>';
      return;
    }
    const rows = changes.map(change => `
      <tr>
        <td>${memoryTime(change.changedAt)}</td>
        <td>${escapeHtml(change.key)}</td>
        <td><span class="history-action">${MEMORY_ACTION_LABELS[change.action] || change.action}</span></td>
        <td>${escapeHtml(memoryChangeValue(change.oldValue))}</td>
        <td>${escapeHtml(memoryChangeValue(change.newValue))}</td>
        <td>${escapeHtml(change.reason || '')}</td>
      </tr>
    `).join('');
    body.innerHTML = `<table class="history-table">`
      + `<thead><tr><th>Время</th><th>Ключ</th><th>Действие</th>`
      + `<th>Было</th><th>Стало</th><th>Причина</th></tr></thead>`
      + `<tbody>${rows}</tbody></table>`;
  } catch (e) {
    body.innerHTML = `<div class="inspector-muted">Ошибка журнала: ${escapeHtml(e.message)}</div>`;
  }
}

async function checkMemoryPrompt() {
  if (!state.current) return;
  const box = $('memory-prompt-result');
  box.classList.remove('hidden', 'ok', 'bad');
  box.textContent = 'Проверка…';
  try {
    const data = await api(
      `/api/memory/prompt?sessionId=${encodeURIComponent(state.current.id)}`);
    const leaks = data.leaks || [];
    const duplicates = data.duplicates || [];
    const current = Object.keys(data.current || {}).length;
    if (leaks.length || duplicates.length) {
      const parts = [];
      if (leaks.length) {
        parts.push(`Утечек в блоке памяти: ${leaks.length} · `
          + leaks.map(leak => `${leak.key}: ${leak.value}`).join('; '));
      }
      if (duplicates.length) {
        parts.push(`Дублей слоёв: ${duplicates.length} · ${duplicates.join(', ')}`);
      }
      box.textContent = parts.join(' · ');
      box.classList.add('bad');
    } else {
      box.textContent = `Устаревших значений в блоке памяти: 0 · дублей: 0 · `
        + `актуальных фактов: ${current}`;
      box.classList.add('ok');
    }
  } catch (e) {
    box.textContent = 'Ошибка проверки: ' + e.message;
    box.classList.add('bad');
  }
}

async function loadHealth() {
  try {
    const health = await api('/api/health');
    $('health-dot').className = 'dot ok';
    $('health-text').textContent = `${health.name} · ok`;
  } catch (e) {
    $('health-dot').className = 'dot bad';
    $('health-text').textContent = 'backend недоступен';
  }
}

async function loadSessions() {
  try {
    state.sessions = await api('/api/sessions');
    renderSessions();
  } catch (e) {
    $('session-list').innerHTML = '<div class="empty-small">Не удалось загрузить чаты</div>';
  }
}

function renderSessions() {
  const list = $('session-list');
  $('session-scope').textContent = state.config
    ? `Все модели · текущая ${state.config.model}` : 'Все модели';
  if (!state.sessions.length) {
    list.innerHTML = '<div class="empty-small">Пока нет чатов</div>';
    return;
  }
  list.innerHTML = state.sessions.map(session => `
    <div class="session-item ${state.current?.id === session.id ? 'active' : ''} ${isCompatible(session) ? '' : 'incompatible'}" data-id="${session.id}">
      <div class="session-main" data-open="${session.id}">
        <div class="session-title">${escapeHtml(session.title)}</div>
        <div class="session-meta">${session.mode.toLowerCase()} · ${escapeHtml(session.modelId)}</div>
      </div>
      <button class="session-menu-btn" type="button" title="Действия">⋯</button>
      <div class="session-menu">
        <button type="button" data-action="rename">Переименовать</button>
        <button type="button" data-action="delete">Удалить</button>
      </div>
    </div>
  `).join('');
  list.querySelectorAll('.session-item').forEach(item => {
    const id = item.dataset.id;
    const session = state.sessions.find(s => s.id === id);
    item.querySelector('[data-open]').addEventListener('click', () => openSession(id));
    item.querySelector('.session-menu-btn').addEventListener('click', (event) => {
      event.stopPropagation();
      const open = item.classList.contains('menu-open');
      document.querySelectorAll('.session-item.menu-open')
        .forEach(other => other.classList.remove('menu-open'));
      if (!open) item.classList.add('menu-open');
    });
    item.querySelectorAll('.session-menu button').forEach(button => {
      button.addEventListener('click', (event) => {
        event.stopPropagation();
        item.classList.remove('menu-open');
        if (button.dataset.action === 'rename') {
          renameSession(id, session.title);
        } else {
          deleteSession(id, session.title);
        }
      });
    });
  });
}

async function createSession() {
  const session = await api('/api/sessions', {
    method: 'POST',
    body: JSON.stringify({
      mode: state.config?.mode || 'LOCAL',
      modelId: state.config?.model || 'qwen3.5:9b-mlx'
    })
  });
  await loadSessions();
  await openSession(session.id);
  $('message-input').focus();
}

async function openSession(id) {
  state.current = await api(`/api/sessions/${id}`);
  state.stats = {
    turns: 0, steps: 0, tps: null,
    requestTokens: 0, lastCallTokens: 0, responseTokens: 0, historyTokens: 0,
    contextTokens: 0, contextLimit: 0, contextPercent: 0,
    requestCostRub: null, chatCostRub: null
  };
  clearActivity();
  $('context-warning').classList.add('hidden');
  state.trace = [];
  renderTrace();
  renderSessions();
  document.body.dataset.sessionId = state.current.id;
  $('chat-title').textContent = state.current.title;
  $('chat-subtitle').textContent = `${state.current.mode.toLowerCase()} · ${state.current.modelId}`;
  $('inspector-model').textContent = state.current.modelId;
  $('inspector-mode').textContent = state.current.mode.toLowerCase();
  $('context-strategy').value = state.current.strategy || 'full';
  updateContextInfo();
  const compatible = isCompatible(state.current);
  $('message-input').disabled = !compatible;
  $('send-button').disabled = !compatible;
  if (!compatible) {
    $('chat-subtitle').textContent =
      `чат создан с ${state.current.modelId} · текущая модель ${state.config?.model || '—'}`;
  }
  renderMessages();
  await loadMemory();
  await loadTask();
  await loadInvariants();
  await loadStats(state.current.id);
  updateStats();
}

function renderMessages() {
  const box = $('messages');
  const messages = state.current?.messages || [];
  if (!messages.length) {
    box.innerHTML = `
      <div class="welcome">
        <div class="welcome-mark">H</div>
        <h1>Huginn</h1>
        <p>Локальный агент с инструментами и памятью.</p>
        <p class="muted">Задайте вопрос. Модель сама решит, нужен ли инструмент.</p>
      </div>`;
    return;
  }
  box.innerHTML = '';
  if (!isCompatible(state.current)) {
    const warning = document.createElement('div');
    warning.className = 'model-warning';
    warning.textContent =
      `Этот чат создан с моделью ${state.current.modelId}. `
      + `Текущая модель — ${state.config?.model || '—'}. `
      + 'Создайте новый чат, чтобы продолжить.';
    box.appendChild(warning);
  }
  messages.forEach(message => {
    if (message.role === 'USER') {
      box.appendChild(userBubble(message.content, message.createdAt));
    } else if (message.role === 'ASSISTANT') {
      if (message.content && message.content.trim()) {
        box.appendChild(assistantBubble(message.content, message.createdAt));
      }
    }
  });
  scrollBottom();
}

function appendTrace(kind, text) {
  const now = new Date();
  state.trace.push({
    kind,
    text,
    time: now.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', second: '2-digit' })
  });
  if (state.trace.length > 120) state.trace.shift();
  renderTrace();
}

function renderTrace() {
  const list = $('trace-list');
  if (!state.trace.length) {
    list.innerHTML = '<div class="inspector-muted">Пока нет шагов</div>';
    return;
  }
  list.innerHTML = state.trace.map(entry => `
    <div class="trace-row trace-${escapeHtml(entry.kind)}">
      <span class="trace-time">${escapeHtml(entry.time)}</span>
      <span class="trace-text">${escapeHtml(entry.text)}</span>
    </div>
  `).join('');
  list.scrollTop = list.scrollHeight;
}

function formatMessageTime(value) {
  const date = value ? new Date(value) : new Date();
  if (Number.isNaN(date.getTime())) return '';
  const now = new Date();
  const sameDay = date.toDateString() === now.toDateString();
  return sameDay
    ? date.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })
    : date.toLocaleString('ru-RU', {
        day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit'
      });
}

function messageWithTime(role, text, createdAt) {
  const el = document.createElement('div');
  el.className = `message ${role}-message`;
  const bubble = document.createElement('div');
  bubble.className = 'message-bubble';
  bubble.textContent = text;
  const time = document.createElement('div');
  time.className = 'message-time';
  time.textContent = formatMessageTime(createdAt);
  el.append(bubble, time);
  return el;
}

function userBubble(text, createdAt) {
  return messageWithTime('user', text, createdAt);
}

function assistantBubble(text, createdAt) {
  return messageWithTime('assistant', text, createdAt);
}

function createLiveAssistant() {
  const el = document.createElement('div');
  el.className = 'message assistant-message live';
  el.innerHTML = `
    <div class="assistant-text message-bubble"></div>
    <div class="message-time"></div>`;
  $('messages').appendChild(el);
  return {
    el,
    text: el.querySelector('.assistant-text'),
    time: el.querySelector('.message-time')
  };
}

let activityReasoning = '';

function startActivity() {
  activityReasoning = '';
  $('activity').classList.remove('hidden');
  $('activity').classList.remove('open');
  $('activity-preview').textContent = 'Модель думает…';
  $('activity-text').textContent = '';
  $('activity-text').classList.remove('open');
  $('activity-toggle').textContent = '▸ Рассуждение';
  $('activity-dot').className = 'activity-dot active';
}

function appendActivity(text) {
  activityReasoning += text || '';
  const flat = activityReasoning.replace(/\s+/g, ' ').trim();
  $('activity-preview').textContent = flat.length > 160
    ? '…' + flat.slice(-160) : flat;
  $('activity-text').textContent = activityReasoning;
  if ($('activity').classList.contains('open')) {
    $('activity-text').scrollTop = $('activity-text').scrollHeight;
  }
}

function finishActivity(error) {
  $('activity-dot').className = error ? 'activity-dot error' : 'activity-dot done';
  if (!activityReasoning) {
    $('activity-preview').textContent = error ? 'Ошибка' : 'Готово';
  }
}

function clearActivity() {
  activityReasoning = '';
  $('activity').classList.add('hidden');
  $('activity-text').classList.remove('open');
  $('activity').classList.remove('open');
}

function toolCard(name, args, content, error) {
  const el = document.createElement('div');
  el.className = `tool-card ${error ? 'tool-error' : ''}`;
  el.innerHTML = `
    <span class="tool-name">${escapeHtml(name || 'tool')}</span>
    <span class="tool-args">${escapeHtml(args ? JSON.stringify(args) : '{}')}</span>
    <span class="tool-result">${escapeHtml(content || '…')}</span>
    <span class="tool-status">${error ? 'error' : 'ok'}</span>`;
  return el;
}

async function renameSession(id, currentTitle) {
  const title = window.prompt('Новое имя чата', currentTitle);
  if (title === null) return;
  const trimmed = title.trim();
  if (!trimmed) return;
  if (trimmed.length > 80) {
    window.alert('Имя должно быть не длиннее 80 символов.');
    return;
  }
  try {
    const updated = await api(`/api/sessions/${id}`, {
      method: 'PATCH',
      body: JSON.stringify({ title: trimmed })
    });
    if (state.current?.id === id) {
      state.current.title = updated.title;
      $('chat-title').textContent = updated.title;
    }
    await loadSessions();
  } catch (e) {
    window.alert('Не удалось переименовать чат: ' + e.message);
  }
}

async function deleteSession(id, title) {
  if (!window.confirm(`Удалить чат «${title}»?\nИстория будет удалена.`)) return;
  try {
    await api(`/api/sessions/${id}`, { method: 'DELETE' });
    if (state.current?.id === id) {
      state.current = null;
    }
    await loadSessions();
    if (!state.sessions.length) {
      await createSession();
    } else if (!state.current) {
      const compatible = state.sessions.find(isCompatible);
      if (compatible) {
        await openSession(compatible.id);
      } else {
        await createSession();
      }
    }
  } catch (e) {
    window.alert('Не удалось удалить чат: ' + e.message);
  }
}

async function sendMessage() {
  if (state.streaming) return;
  if (state.current && !isCompatible(state.current)) return;
  const input = $('message-input');
  const content = input.value.trim();
  if (!content) return;

  if (!state.current) {
    try {
      await createSession();
    } catch (e) {
      $('messages').innerHTML = `<div class="message message-error">Не удалось создать чат: ${escapeHtml(e.message)}</div>`;
      return;
    }
  }
  if (!state.current) return;

  state.streaming = true;
  input.value = '';
  input.disabled = true;
  $('send-button').disabled = true;
  $('messages').querySelector('.welcome')?.remove();
  $('messages').appendChild(userBubble(content, new Date().toISOString()));

  const live = createLiveAssistant();
  live.text.textContent = '…';
  startActivity();
  scrollBottom();

  let reasoning = '';
  let finalText = '';
  let errorText = '';

  try {
    const response = await fetch(`/api/sessions/${state.current.id}/messages`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ content })
    });
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`);
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      let index;
      while ((index = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, index);
        buffer = buffer.slice(index + 2);
        handleSse(block, live, (kind, payload) => {
          if (kind === 'reasoning') {
            reasoning += payload.text || '';
            appendActivity(payload.text || '');
          } else if (kind === 'tool_call') {
            appendTrace('tool', `${payload.name} ${JSON.stringify(payload.arguments || {})}`);
          } else if (kind === 'tool_result') {
            const result = String(payload.content || '').replace(/\s+/g, ' ').trim();
            appendTrace(payload.error ? 'error' : 'tool-result',
              `${payload.name || 'tool'} → ${result.length > 100 ? result.slice(0, 100) + '…' : result}`);
          } else if (kind === 'summary_updated') {
            if (state.current) {
              state.current.summaryThrough = payload.through;
              state.current.summary = payload.summary || state.current.summary;
              updateContextInfo();
            }
            appendTrace('summary',
              `Summary · ${payload.from}–${payload.through} · ${payload.summaryTokens} токенов`);
          } else if (kind === 'facts_updated') {
            if (state.current) {
              state.current.facts = payload.facts || state.current.facts || {};
              updateContextInfo();
            }
            appendTrace('facts', `Facts · ${payload.count || 0}`);
          } else if (kind === 'facts_warning') {
            appendTrace('warning', payload.message || 'Facts warning');
          } else if (kind === 'summary_warning') {
            appendTrace('warning', payload.message || 'Summary warning');
          } else if (kind === 'context_warning') {
            const warning = $('context-warning');
            warning.textContent =
              `Контекст ~${payload.estimatedTokens} токенов при лимите ${payload.limit}. `
              + 'Запрос отправлен, но модель может обрезать историю или вернуть ошибку.';
            warning.classList.remove('hidden');
            appendTrace('warning',
              `Контекст ~${payload.estimatedTokens} / ${payload.limit}`);
          } else if (kind === 'usage') {
            state.stats.steps += 1;
            state.stats.requestTokens += payload.totalTokens || 0;
            state.stats.lastCallTokens = payload.totalTokens || 0;
            state.stats.responseTokens = payload.completionTokens || 0;
            state.stats.contextTokens = payload.promptTokens || 0;
            state.stats.tps = payload.tokensPerSecond;
            updateStats();
            appendTrace('model',
              `Модель · ${payload.promptTokens || 0} → ${payload.completionTokens || 0} токенов`);
          } else if (kind === 'final') {
            finalText = payload.content || '';
            live.time.textContent = formatMessageTime(new Date().toISOString());
            finishActivity(false);
            appendTrace('final', 'Ответ готов');
          } else if (kind === 'agent_error') {
            errorText = payload.message || 'неизвестная';
            live.text.textContent = 'Ошибка: ' + errorText;
            live.el.classList.add('message-error');
            live.time.textContent = formatMessageTime(new Date().toISOString());
            finishActivity(true);
            appendTrace('error', 'Ошибка: ' + errorText);
          } else if (kind === 'memory_changed') {
            const label = MEMORY_ACTION_LABELS[payload.action] || payload.action || '';
            const change = payload.oldValue
              ? `${payload.oldValue} → ${payload.newValue || ''}`
              : `${payload.newValue || ''}`;
            appendTrace('memory', `Память · ${payload.key}: ${change} (${label})`);
          } else if (kind === 'invariant_blocked') {
            const titles = (payload.titles || []).join(', ');
            appendTrace('invariant', `Инвариант нарушен: ${titles || '—'}`);
            showInvariantMessage(
              `Ответ заменён отказом: ${titles || 'нарушен инвариант'}`, 'error');
          } else if (kind === 'turn_started') {
            state.stats.turns += 1;
            $('context-warning').classList.add('hidden');
            updateStats();
            appendTrace('turn', 'Ход начат');
          }
        });
      }
    }
    if (finalText) {
      live.text.textContent = finalText;
    } else if (!errorText && !reasoning) {
      live.text.textContent = 'Пустой ответ';
    }
  } catch (e) {
    live.text.textContent = 'Ошибка: ' + e.message;
    live.el.classList.add('message-error');
    finishActivity(true);
  } finally {
    state.streaming = false;
    input.disabled = false;
    $('send-button').disabled = false;
    input.focus();
    await loadSessions();
    await loadProfiles();
    await loadMemory();
    await loadTask();
    await loadInvariants();
    await loadStats(state.current?.id);
    scrollBottom();
  }
}

function handleSse(block, live, onEvent) {
  let event = 'message';
  let data = '';
  for (const line of block.split('\n')) {
    if (line.startsWith('event:')) event = line.slice(6).trim();
    else if (line.startsWith('data:')) data += line.slice(5).trim();
  }
  if (!data) return;
  let payload = {};
  try { payload = JSON.parse(data); } catch (e) { return; }
  onEvent(event, payload);
}

function formatNumber(value) {
  return value == null ? '—' : Number(value).toLocaleString('ru-RU');
}

function formatRub(value) {
  if (value == null) return '—';
  return Number(value).toLocaleString('ru-RU', {
    minimumFractionDigits: 4,
    maximumFractionDigits: 4
  }) + ' ₽';
}

function updateStats() {
  $('stat-request').textContent = formatNumber(state.stats.lastCallTokens);
  $('stat-response').textContent = formatNumber(state.stats.responseTokens);
  $('stat-history').textContent = formatNumber(state.stats.historyTokens);
  $('stat-context').textContent = state.stats.contextLimit
    ? `${state.stats.contextPercent || 0}%`
    : (state.stats.contextTokens
        ? `${formatNumber(state.stats.contextTokens)} токенов` : '—');
  $('stat-request-cost').textContent = formatRub(state.stats.requestCostRub);
  $('stat-chat-cost').textContent = formatRub(state.stats.chatCostRub);
  $('stat-turns').textContent = String(state.stats.turns);
  $('stat-steps').textContent = String(state.stats.steps);
  $('stat-tps').textContent = state.stats.tps
    ? `${Math.round(state.stats.tps)}` : '—';
  const pct = Math.max(0, Math.min(100, state.stats.contextPercent || 0));
  $('context-fill').style.width = state.stats.contextLimit ? `${pct}%` : '0%';
  $('context-fill').classList.toggle('danger', pct >= 90);
  $('context-fill').parentElement.style.visibility =
    state.stats.contextLimit ? 'visible' : 'hidden';
}

function scrollBottom() {
  const box = $('messages');
  box.scrollTop = box.scrollHeight;
}

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, ch => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
  }[ch]));
}

$('activity-toggle').addEventListener('click', () => {
  const open = $('activity').classList.toggle('open');
  $('activity-text').classList.toggle('open', open);
  $('activity-toggle').textContent = open ? '▾ Рассуждение' : '▸ Рассуждение';
  if (open) $('activity-text').scrollTop = $('activity-text').scrollHeight;
});

document.addEventListener('click', () => {
  document.querySelectorAll('.session-item.menu-open')
    .forEach(item => item.classList.remove('menu-open'));
});

$('branch-button').addEventListener('click', async () => {
  if (!state.current) return;
  if (!isCompatible(state.current)) return;
  const title = window.prompt('Имя ветки', 'Ветка');
  if (title === null) return;
  try {
    const fresh = await api(`/api/sessions/${state.current.id}`);
    if (!fresh.messages?.length) {
      window.alert('В чате пока нет сообщений для ветки.');
      return;
    }
    const last = fresh.messages[fresh.messages.length - 1];
    const branch = await api(`/api/sessions/${state.current.id}/branches`, {
      method: 'POST',
      body: JSON.stringify({
        messageId: last.id,
        title: title.trim() || 'Ветка'
      })
    });
    await loadSessions();
    await openSession(branch.id);
    appendTrace('branch', `Создана ветка: ${branch.title}`);
  } catch (e) {
    window.alert('Не удалось создать ветку: ' + e.message);
  }
});

$('context-strategy').addEventListener('change', async (event) => {
  if (!state.current) return;
  const strategy = event.target.value;
  try {
    const updated = await api(`/api/sessions/${state.current.id}`, {
      method: 'PATCH',
      body: JSON.stringify({ strategy })
    });
    state.current.strategy = updated.strategy;
    updateContextInfo();
    appendTrace('turn', `Стратегия контекста: ${updated.strategy}`);
  } catch (e) {
    window.alert('Не удалось изменить стратегию: ' + e.message);
    event.target.value = state.current.strategy || 'full';
  }
});

$('profile-new').addEventListener('click', async () => {
  try {
    await api('/api/profiles', {
      method: 'POST',
      body: JSON.stringify({
        name: 'Новый профиль', style: 'detailed', format: 'code',
        tone: 'formal', constraints: '', preferences: '',
        autoUpdate: true, active: true
      })
    });
    await loadProfiles();
  } catch (e) {
    window.alert('Не удалось создать профиль: ' + e.message);
  }
});

if ($('task-mode')) $('task-mode').addEventListener('change', async () => {
  if (!state.current) return;
  try {
    const task = await api('/api/task/mode', { method:'POST', body: JSON.stringify({
      sessionId: state.current.id, enabled: $('task-mode').checked
    })});
    renderTask(task);
    await loadMemory();
    showTaskMessage(task.enabled ? 'Режим задачи включён' : 'Режим задачи выключен', 'ok');
  } catch (e) {
    $('task-mode').checked = !$('task-mode').checked;
    showTaskMessage('Не удалось переключить режим: ' + e.message, 'error');
  }
});

if ($('task-next')) $('task-next').addEventListener('click', async () => {
  if (!state.current || !state.task) return;
  const next = TASK_NEXT[state.task.stage];
  if (!next) return;
  try {
    const task = await api('/api/task/confirm', {
      method:'POST', body: JSON.stringify({sessionId: state.current.id})
    });
    renderTask(task);
    await loadMemory();
    if (task.stage === 'DONE') {
      showTaskMessage('Задача завершена: рабочая память очищена, '
        + 'долговременная сохранена', 'ok');
    } else {
      showTaskMessage('Переход выполнен: этап ' + task.stage, 'ok');
    }
  } catch (e) {
    showTaskMessage('Переход отклонён: ' + e.message, 'error');
  }
});

$('profile-active').addEventListener('change', async () => {
  const id = $('profile-active').value;
  if (!id) return;
  await api(`/api/profiles/${encodeURIComponent(id)}/activate`, { method: 'POST' });
  await loadProfiles();
});

$('profile-save').addEventListener('click', async () => {
  const active = state.profiles.find(p => p.id === $('profile-active').value);
  if (!active) return;
  try {
    await api('/api/profiles', {
      method: 'POST',
      body: JSON.stringify({
        id: active.id,
        name: $('profile-name').value.trim() || 'Профиль',
        style: $('profile-style').value,
        format: $('profile-format').value,
        tone: $('profile-tone').value,
        constraints: $('profile-constraints').value.trim(),
        preferences: $('profile-preferences').value.trim(),
        autoUpdate: true,
        active: true,
        createdAt: active.createdAt
      })
    });
    await loadProfiles();
  } catch (e) {
    window.alert('Не удалось сохранить профиль: ' + e.message);
  }
});

$('profile-test').addEventListener('click', () => {
  fillProfile({
    name: 'Профиль тестовый', style: 'concise', format: 'no_code',
    tone: 'informal', constraints: 'без эмодзи',
    preferences: 'короткие ответы'
  });
});

['profile-name', 'profile-style', 'profile-format', 'profile-tone',
 'profile-constraints', 'profile-preferences'].forEach(id => {
  $(id).addEventListener('input', updateProfileTokens);
});

$('memory-refresh').addEventListener('click', () => loadMemory());
if ($('memory-prompt-check')) {
  $('memory-prompt-check').addEventListener('click', () => checkMemoryPrompt());
}
if ($('memory-changes-open')) {
  $('memory-changes-open').addEventListener('click', () => openMemoryChanges());
}
if ($('memory-changes-close')) {
  $('memory-changes-close').addEventListener('click',
    () => $('memory-changes-modal').classList.add('hidden'));
}
if ($('memory-changes-modal')) {
  $('memory-changes-modal').addEventListener('click', (event) => {
    if (event.target === $('memory-changes-modal')) {
      $('memory-changes-modal').classList.add('hidden');
    }
  });
}

$('memory-add').addEventListener('click', async () => {
  if (!state.current) return;
  const key = $('memory-key').value.trim();
  const value = $('memory-value').value.trim();
  const layer = $('memory-layer').value;
  if (!key || !value) return;
  try {
    await api('/api/memory', {
      method: 'POST',
      body: JSON.stringify({
        layer, sessionId: state.current.id, key, value, source: 'manual'
      })
    });
    $('memory-key').value = '';
    $('memory-value').value = '';
    await loadMemory();
  } catch (e) {
    window.alert('Не удалось сохранить память: ' + e.message);
  }
});

document.querySelectorAll('[data-memory-clear]').forEach(button => {
  button.addEventListener('click', async () => {
    if (!state.current) return;
    const layer = button.dataset.memoryClear;
    if (!window.confirm(`Очистить слой ${layer}?`)) return;
    try {
      await api(`/api/memory/${layer}?sessionId=${encodeURIComponent(state.current.id)}`, {
        method: 'DELETE'
      });
      if (layer === 'SHORT_TERM') {
        await openSession(state.current.id);
      } else {
        await loadMemory();
      }
    } catch (e) {
      window.alert('Не удалось очистить память: ' + e.message);
    }
  });
});

if ($('invariants-reload')) {
  $('invariants-reload').addEventListener('click', () => reloadInvariants());
}
if ($('invariants-history')) {
  $('invariants-history').addEventListener('click', () => openInvariantHistory());
}
if ($('invariants-modal-close')) {
  $('invariants-modal-close').addEventListener('click',
    () => $('invariants-modal').classList.add('hidden'));
}
if ($('invariants-modal')) {
  $('invariants-modal').addEventListener('click', (event) => {
    if (event.target === $('invariants-modal')) {
      $('invariants-modal').classList.add('hidden');
    }
  });
}
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') {
    $('invariants-modal')?.classList.add('hidden');
    $('memory-changes-modal')?.classList.add('hidden');
  }
});

$('new-session').addEventListener('click', () => createSession().catch(console.error));
$('send-button').addEventListener('click', sendMessage);
$('message-input').addEventListener('keydown', (event) => {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault();
    sendMessage();
  }
});

const sidebarToggle = $('sidebar-toggle');
const appElement = document.querySelector('.app');
const savedCollapsed = localStorage.getItem('huginn.sidebarCollapsed') === '1';
appElement.classList.toggle('sidebar-collapsed', savedCollapsed);
sidebarToggle?.addEventListener('click', () => {
  const collapsed = appElement.classList.toggle('sidebar-collapsed');
  localStorage.setItem('huginn.sidebarCollapsed', collapsed ? '1' : '0');
});

(async () => {
  await loadConfig();
  await loadHealth();
  await loadProfiles();
  await loadSessions();

  // Every UI launch starts with a fresh chat for the current model.
  try {
    await createSession();
  } catch (e) {
    $('messages').innerHTML =
      `<div class="message message-error">Не удалось открыть чат: ${escapeHtml(e.message)}</div>`;
  }
  $('message-input').disabled = false;
  $('send-button').disabled = false;
  $('message-input').focus();
})();
