const state = {
  config: null,
  sessions: [],
  current: null,
  streaming: false,
  tools: [],
  toolUsage: {},
  stats: { turns: 0, steps: 0, tokens: 0, tps: null, context: null }
};

const $ = (id) => document.getElementById(id);

async function api(path, options = {}) {
  const response = await fetch(path, {
    headers: { 'Content-Type': 'application/json' },
    ...options
  });
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  if (response.status === 204) return null;
  return response.json();
}

async function loadConfig() {
  try {
    state.config = await api('/api/config');
    $('model-badge').textContent =
      `${state.config.mode.toLowerCase()} · ${state.config.model}`;
  } catch (e) {
    state.config = { mode: 'LOCAL', model: 'qwen3.5:9b-mlx', contextLimit: 8192 };
  }
}

async function loadTools() {
  try {
    state.tools = await api('/api/tools');
    renderTools();
  } catch (e) {
    $('tools-list').innerHTML = '<div class="inspector-muted">Не удалось загрузить инструменты</div>';
  }
}

function renderTools() {
  const list = $('tools-list');
  if (!state.tools.length) {
    list.innerHTML = '<div class="inspector-muted">Инструменты не подключены</div>';
    return;
  }
  list.innerHTML = state.tools.map(tool => `
    <div class="tool-row">
      <div class="tool-row-main">
        <div class="tool-row-name">${escapeHtml(tool.name)}</div>
        <div class="tool-row-desc">${escapeHtml(tool.description || '')}</div>
      </div>
      <span class="tool-row-count">${state.toolUsage[tool.name] || 0}</span>
    </div>
  `).join('');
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
  if (!state.sessions.length) {
    list.innerHTML = '<div class="empty-small">Пока нет чатов</div>';
    return;
  }
  list.innerHTML = state.sessions.map(session => `
    <div class="session-item ${state.current?.id === session.id ? 'active' : ''}" data-id="${session.id}">
      <div class="session-title">${escapeHtml(session.title)}</div>
      <div class="session-meta">${session.mode.toLowerCase()} · ${escapeHtml(session.modelId)}</div>
    </div>
  `).join('');
  list.querySelectorAll('.session-item').forEach(item => {
    item.addEventListener('click', () => openSession(item.dataset.id));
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
  state.stats = { turns: 0, steps: 0, tokens: 0, tps: null, context: null };
  state.toolUsage = {};
  clearActivity();
  renderTools();
  renderSessions();
  $('chat-title').textContent = state.current.title;
  $('chat-subtitle').textContent = `${state.current.mode.toLowerCase()} · ${state.current.modelId}`;
  $('inspector-model').textContent = state.current.modelId;
  $('inspector-mode').textContent = state.current.mode.toLowerCase();
  $('message-input').disabled = false;
  $('send-button').disabled = false;
  renderMessages();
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
  const calls = new Map();
  messages.forEach(message => (message.toolCalls || []).forEach(call => calls.set(call.id, call)));
  messages.forEach(message => {
    if (message.role === 'USER') {
      box.appendChild(userBubble(message.content));
    } else if (message.role === 'ASSISTANT') {
      if (message.content && message.content.trim()) {
        box.appendChild(assistantBubble(message.content));
      }
    } else if (message.role === 'TOOL') {
      const call = calls.get(message.toolCallId);
      box.appendChild(toolCard(
        message.toolName || call?.name || 'tool',
        call?.arguments,
        message.content,
        false
      ));
    }
  });
  scrollBottom();
}

function userBubble(text) {
  const el = document.createElement('div');
  el.className = 'message user-message';
  el.textContent = text;
  return el;
}

function assistantBubble(text) {
  const el = document.createElement('div');
  el.className = 'message assistant-message';
  el.textContent = text;
  return el;
}

function createLiveAssistant() {
  const el = document.createElement('div');
  el.className = 'message assistant-message live';
  el.innerHTML = `
    <div class="assistant-text"></div>
    <div class="tool-list"></div>`;
  $('messages').appendChild(el);
  return { el, text: el.querySelector('.assistant-text') };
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

async function sendMessage() {
  if (state.streaming) return;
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
  $('messages').appendChild(userBubble(content));

  const live = createLiveAssistant();
  live.text.textContent = '…';
  startActivity();
  scrollBottom();

  let reasoning = '';
  let finalText = '';
  let errorText = '';
  let toolCards = new Map();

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
            const card = toolCard(payload.name, payload.arguments, '…', false);
            live.el.querySelector('.tool-list').appendChild(card);
            toolCards.set(payload.id, card);
            state.toolUsage[payload.name] = (state.toolUsage[payload.name] || 0) + 1;
            renderTools();
          } else if (kind === 'tool_result') {
            const card = toolCards.get(payload.id);
            if (card) {
              card.classList.toggle('tool-error', !!payload.error);
              card.querySelector('.tool-status').textContent = payload.error ? 'error' : 'ok';
              card.querySelector('.tool-result').textContent = payload.content || '';
            }
          } else if (kind === 'usage') {
            state.stats.steps += 1;
            state.stats.tokens += payload.totalTokens || 0;
            state.stats.tps = payload.tokensPerSecond;
            state.stats.context = state.config?.contextLimit
              ? Math.round(100 * state.stats.tokens / state.config.contextLimit) : null;
            updateStats();
          } else if (kind === 'final') {
            finalText = payload.content || '';
            finishActivity(false);
          } else if (kind === 'agent_error') {
            errorText = payload.message || 'неизвестная';
            live.text.textContent = 'Ошибка: ' + errorText;
            live.el.classList.add('message-error');
            finishActivity(true);
          } else if (kind === 'turn_started') {
            state.stats.turns += 1;
            updateStats();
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

function updateStats() {
  $('stat-turns').textContent = String(state.stats.turns);
  $('stat-steps').textContent = String(state.stats.steps);
  $('stat-tokens').textContent = state.stats.tokens ? state.stats.tokens : '—';
  $('stat-tps').textContent = state.stats.tps
    ? `${Math.round(state.stats.tps)}` : '—';
  $('stat-context').textContent = state.stats.context != null
    ? `${state.stats.context}%` : '—';
  $('stat-cost').textContent = '—';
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

$('new-session').addEventListener('click', () => createSession().catch(console.error));
$('send-button').addEventListener('click', sendMessage);
$('message-input').addEventListener('keydown', (event) => {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault();
    sendMessage();
  }
});

(async () => {
  await loadConfig();
  await loadHealth();
  await loadTools();
  await loadSessions();

  // The user should be able to type immediately. Open the latest chat,
  // or create an empty one on first visit.
  try {
    if (state.sessions.length) {
      await openSession(state.sessions[0].id);
    } else {
      await createSession();
    }
  } catch (e) {
    $('messages').innerHTML =
      `<div class="message message-error">Не удалось открыть чат: ${escapeHtml(e.message)}</div>`;
  }
  $('message-input').disabled = false;
  $('send-button').disabled = false;
  $('message-input').focus();
})();
