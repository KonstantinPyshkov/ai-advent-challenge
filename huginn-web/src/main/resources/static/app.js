/* Huginn UI: сводка слева, чат в центре, панель дня и «Ход» справа. */
'use strict';

const $ = (id) => document.getElementById(id);

const state = {
  config: null,
  sessions: [],
  current: null,
  streaming: false,
  requestId: null,
  requestSessionId: null,
  cancelRequested: false,
  phaseLoading: false,
  llmPhase: null,
  sources: {},
  mcp: null,
  feed: [],
  feedMode: 'tools',
  toolCards: new Map(),
  schedules: null,
  pipeline: null,
  pipelineConfig: null,
  rag: null,
  currentStrategy: '',
  taskMemory: null,
  dialogueError: '',
  scheduleOpenId: null,
  scheduleRefresh: null,
  models: null,
  modelsBusy: false,
  modelPoll: null,
  optimization: {
    available: false, active: false, scenario: null, plan: [], index: 0,
    stop: false, error: null, status: 'idle'
  },
  hybrid: {
    available: false, active: false, running: false, completed: false,
    scenario: null, plan: [], index: 0, total: 0, stop: false, error: null,
    status: 'idle', offline: false, cloudAvailable: false, counters: null,
    localModel: '', cloudModel: '', keySource: 'none', keyInClient: false,
    lastRoute: null, poll: null
  },
  day29Error: false,
  hybridError: false,
  stats: { turns: 0, steps: 0, prompt: 0, completion: 0, tps: null, lastTotal: 0,
           cached: 0, cachePercent: null, history: 0,
           loadMs: null, ttftMs: null, numCtx: null },
  contextLimit: 0
};

let activityReasoning = '';

/* ---------------- helpers ---------------- */

function escapeHtml(value) {
  return String(value == null ? '' : value)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function timeNow() {
  return new Date().toLocaleTimeString('ru-RU', {
    hour: '2-digit', minute: '2-digit', second: '2-digit'
  });
}

function messageTime(value) {
  const date = value ? new Date(value) : new Date();
  return date.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
}

function fmtNumber(value) {
  return value == null ? '—' : Number(value).toLocaleString('ru-RU');
}

function fmtMoney(value) {
  return value == null ? '—' : value.toLocaleString('ru-RU', {
    minimumFractionDigits: 2, maximumFractionDigits: 2
  }) + ' ₽';
}

/** Размер в гигабайтах, как в макете: «9.4 ГБ». */
function fmtSize(value) {
  const bytes = Number(value);
  if (!Number.isFinite(bytes) || bytes <= 0) return '—';
  const gb = bytes / (1024 * 1024 * 1024);
  if (gb >= 1) return gb.toFixed(1) + ' ГБ';
  const mb = bytes / (1024 * 1024);
  return Math.round(mb) + ' МБ';
}

/** Миллисекунды в секунды: меньше 100 мс — «<100 мс», иначе «X.X с». */
function fmtSeconds(value) {
  const ms = Number(value);
  if (!Number.isFinite(ms) || ms <= 0) return '—';
  if (ms < 100) return '<100 мс';
  return (ms / 1000).toFixed(1) + ' с';
}

/** Режим провайдера: конфиг — основной источник, ответ /api/models — запасной. */
function currentMode() {
  const mode = state.config?.mode || state.models?.mode || 'LOCAL';
  return String(mode).toUpperCase() === 'API' ? 'API' : 'LOCAL';
}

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
    } catch (e) { /* not json */ }
    throw new Error(message);
  }
  if (response.status === 204) return null;
  return response.json();
}

function isCompatible(session) {
  // Совместимость только по режиму: смена модели внутри режима не блокирует чат.
  return !!session && !!state.config && session.mode === state.config.mode;
}

function sourceOf(name) {
  return state.sources[name] || 'local';
}

/* ---------------- summary ---------------- */

function renderConfig() {
  const mode = currentMode();
  const model = mode === 'API'
    ? (state.config?.model || state.models?.active?.id || '—')
    : (state.models?.active?.id || state.config?.model || '—');
  $('model-line').textContent = `${mode === 'API' ? 'онлайн' : 'офлайн'} · ${model}`;
  renderLlmState();
  renderMetrics();
  updateSummary();
}

/** Точка и слово о состоянии активной модели: загружена / не загружена / облако. */
function renderLlmState() {
  const dot = $('llm-dot');
  const text = $('llm-state-text');
  if (!dot || !text) return;
  if (currentMode() === 'API') {
    dot.className = 'llm-dot cloud';
    text.textContent = 'облако';
    return;
  }
  if (state.phaseLoading) {
    // Пока модель грузится в память, состояние важнее последнего опроса.
    dot.className = 'llm-dot loading';
    text.textContent = 'загружается…';
    return;
  }
  if (state.llmPhase && state.llmPhase !== 'LOADING') {
    // Фаза уже не загрузка: модель в памяти, даже если опрос ещё не пришёл.
    dot.className = 'llm-dot ok';
    text.textContent = 'загружена';
    return;
  }
  if (!state.models) {
    dot.className = 'llm-dot';
    text.textContent = '—';
    return;
  }
  const loaded = !!state.models.active?.loaded;
  dot.className = 'llm-dot ' + (loaded ? 'ok' : 'idle');
  text.textContent = loaded ? 'загружена' : 'не загружена';
}

/** Метрики модели: загрузка, первый токен, скорость и окно контекста. */
function renderMetrics() {
  const loadMs = Number(state.stats.loadMs);
  let load = '—';
  if (state.stats.loadMs != null && Number.isFinite(loadMs)) {
    if (loadMs <= 0) load = 'тёплая';
    else if (loadMs >= 200) load = fmtSeconds(loadMs) + ' · холодная';
    else load = fmtSeconds(loadMs) + ' · тёплая';
  }
  $('m-load').textContent = load;
  $('m-ttft').textContent = state.stats.ttftMs == null
    ? '—' : fmtSeconds(state.stats.ttftMs);
  const tps = Number(state.stats.tps);
  $('m-tps').textContent =
    state.stats.tps == null || !Number.isFinite(tps) ? '—' : String(Math.round(tps));
  const numCtx = Number(state.stats.numCtx) > 0
    ? Number(state.stats.numCtx)
    : (Number(state.models?.active?.numCtx) > 0
        ? Number(state.models.active.numCtx)
        : (Number(state.contextLimit) > 0 ? Number(state.contextLimit) : 0));
  $('m-ctx').textContent = numCtx > 0 ? String(numCtx) : '—';
  const ram = $('m-ram');
  if (ram) ram.textContent = fmtSize(state.models?.active?.ramBytes);
}

/** В LOCAL вместо стоимости — занятая моделью память, в API — стоимость. */
function renderCostStat() {
  const label = $('stat-cost-label');
  const value = $('stat-cost');
  if (!label || !value) return;
  if (currentMode() === 'LOCAL') {
    label.textContent = 'RAM';
    value.textContent = fmtSize(state.models?.active?.ramBytes);
    return;
  }
  label.textContent = 'Стоимость';
  const pricing = state.config?.pricing;
  if (!pricing || !state.stats.prompt) {
    value.textContent = '—';
    return;
  }
  const usd = (state.stats.prompt / 1e6) * pricing.inputPerMillion
    + (state.stats.completion / 1e6) * pricing.outputPerMillion;
  value.textContent = fmtMoney(usd * (state.config.usdRub || 1));
}

function updateSummary() {
  $('stat-turns').textContent = state.stats.turns;
  $('stat-steps').textContent = state.stats.steps;
  const tps = Number(state.stats.tps);
  $('stat-tps').textContent =
    state.stats.tps == null || !Number.isFinite(tps) ? '—' : String(Math.round(tps));
  const limit = state.contextLimit || 0;
  const context = state.stats.prompt || 0;
  $('ctx-bar').classList.toggle('hidden', !limit);
  if (limit) {
    const percent = Math.min(100, context / limit * 100);
    $('ctx-bar-fill').style.width = percent + '%';
    $('ctx-text').textContent = `${fmtNumber(context)} / ${fmtNumber(limit)} · ${percent.toFixed(1)}%`;
  } else {
    $('ctx-text').textContent = context
      ? `контекст ${fmtNumber(context)} токенов`
      : 'контекст —';
  }
  $('stat-totals').textContent = state.stats.history
    ? `${fmtNumber(state.stats.history)} ток · кэш ${state.stats.cachePercent == null
        ? '—' : state.stats.cachePercent + '%'}`
    : '—';
  renderCostStat();
}

/* ---------------- модели: переключатель в шапке чата ---------------- */

/** Причина, по которой переключатель недоступен; пусто — доступен. */
function modelSwitchBlockedReason() {
  if (currentMode() === 'API') return 'в облачном режиме модель не переключается';
  if (state.optimization.active) return 'идёт прогон оптимизации';
  if (state.streaming) return 'дождитесь ответа';
  if (state.modelsBusy) return 'переключаю модель…';
  return '';
}

/** Кнопка шапки: активная модель, размер в title, блокировки по состоянию. */
function renderModelPicker() {
  const button = $('model-picker');
  if (!button) return;
  const active = state.models?.active;
  const label = active?.label || active?.id
    || state.config?.label || state.config?.model || '—';
  const blocked = modelSwitchBlockedReason();
  button.textContent = state.modelsBusy
    ? 'переключаю: выгрузка, затем загрузка…' : label;
  button.disabled = !!blocked;
  const size = fmtSize(active?.sizeBytes || active?.ramBytes);
  button.title = blocked || (size === '—' ? label : `${label} · ${size}`);
}

/** Меню доступных моделей: имя, размер и метка загруженной/активной. */
function renderModelMenu() {
  const menu = $('model-menu');
  if (!menu) return;
  const items = state.models?.available || [];
  const activeId = state.models?.active?.id || state.config?.model;
  if (!items.length) {
    menu.innerHTML = `<div class="model-menu-empty muted">${escapeHtml(
      state.models?.error || 'доступных моделей нет')}</div>`;
    return;
  }
  const blocked = !!modelSwitchBlockedReason();
  menu.innerHTML = items.map(item => {
    const id = item.id == null ? '' : String(item.id);
    const testId = 'model-option-' + id.replace(/[:/]/g, '-');
    const active = id === activeId;
    const loaded = active || !!item.loaded;
    return `<button class="model-option${active ? ' active' : ''}${blocked ? ' disabled' : ''}"
        type="button" data-testid="${escapeHtml(testId)}"
        data-model="${escapeHtml(id)}"${blocked ? ' disabled' : ''}>
      <span class="model-option-name">${escapeHtml(item.label || id || '—')}</span>
      <span class="model-option-size">${fmtSize(item.sizeBytes)}</span>
      ${loaded ? '<span class="model-option-loaded">загружена</span>' : ''}
    </button>`;
  }).join('');
}

function renderModels() {
  renderModelPicker();
  renderModelMenu();
  renderLlmState();
  renderMetrics();
  updateSummary();
}

/** Полная перерисовка панели моделей по ответу GET /api/models. */
async function loadModels() {
  try {
    state.models = await api('/api/models');
  } catch (e) {
    state.models = {
      ...(state.models || {}),
      mode: state.config?.mode || state.models?.mode || 'LOCAL',
      active: state.models?.active || null,
      available: state.models?.available || [],
      error: state.models?.error || ('модели недоступны: ' + e.message)
    };
  }
  renderModels();
}

/**
 * Лёгкое обновление во время генерации: состояние и RAM, без перерисовки
 * меню, чтобы клики по нему не сбивались.
 */
async function refreshModelsLive() {
  try {
    state.models = await api('/api/models');
  } catch (e) {
    return;
  }
  renderLlmState();
  renderConfig();
}

function startModelPolling() {
  stopModelPolling();
  state.modelPoll = setInterval(() => { void refreshModelsLive(); }, 2000);
}

function stopModelPolling() {
  if (state.modelPoll) {
    clearInterval(state.modelPoll);
    state.modelPoll = null;
  }
}

function closeModelMenu() {
  $('model-menu')?.classList.add('hidden');
}

function openModelMenu() {
  renderModelMenu();
  $('model-menu')?.classList.remove('hidden');
}

/** Системная строка в чате: переключение модели и его ошибки. */
function appendSystemLine(text, testId, error) {
  const box = $('messages');
  if (!box) return null;
  box.querySelector('.welcome')?.remove();
  const line = document.createElement('div');
  line.className = 'system-line' + (error ? ' error' : '');
  if (testId) line.setAttribute('data-testid', testId);
  line.textContent = text;
  box.appendChild(line);
  box.scrollTop = box.scrollHeight;
  return line;
}

/** Переключение локальной модели через POST /api/models/active. */
async function switchModel(target) {
  if (!target || state.modelsBusy || state.streaming
      || state.optimization.active) return;
  const oldId = state.models?.active?.id || state.config?.model || '—';
  state.modelsBusy = true;
  closeModelMenu();
  renderModelPicker();
  const started = Date.now();
  try {
    const data = await api('/api/models/active', {
      method: 'POST',
      body: JSON.stringify({ model: target })
    });
    const elapsed = Date.now() - started;
    const loadMs = Number.isFinite(elapsed) && elapsed >= 0 ? elapsed : 0;
    state.models = data;
    // Окно контекста берём у новой модели, пока не пришёл usage.
    state.stats.numCtx = null;
    try {
      state.config = await api('/api/config');
    } catch (e) { /* конфиг не критичен: состояние моделей уже обновлено */ }
    renderConfig();
    renderModels();
    const newId = data?.active?.id || target;
    appendSystemLine(`модель: ${oldId} → ${newId}, загрузка ${loadMs} мс`,
      'model-switch-line');
  } catch (e) {
    appendSystemLine('модель не переключена: ' + e.message, 'model-switch-line', true);
  } finally {
    state.modelsBusy = false;
    renderModelPicker();
  }
}

/* ---------------- День 29: режим оптимизации ---------------- */

const OPTIMIZATION_TITLE = 'Оптимизация локальной LLM';

function sleep(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}

/** Подпись сценария в шапке панели: «полный прогон» или «демо». */
function optimizationScenarioLabel(scenario) {
  return scenario === 'demo' ? 'демо' : 'полный прогон';
}

function setOptimizationStatus(text, kind) {
  const status = $('optimization-status');
  if (!status) return;
  status.textContent = text || '—';
  status.classList.toggle('active', kind === 'active');
  status.classList.toggle('bad', kind === 'error');
}

/** Пока идёт прогон, ввод, отправка и создание чатов заблокированы. */
function syncComposerLock() {
  const locked = !!state.optimization.active || !!state.hybrid.running;
  const compatible = state.current ? isCompatible(state.current) : true;
  const input = $('message-input');
  const send = $('send-button');
  if (input) input.disabled = locked || state.streaming || !compatible;
  if (send) send.disabled = locked || state.streaming || !compatible;
  const newChat = $('new-chat');
  if (newChat) newChat.disabled = locked;
  if (locked) {
    const dialogue = $('dialogue-toggle');
    if (dialogue) dialogue.disabled = true;
  }
  renderModelPicker();
}

/** Панель оптимизации видна только при available; чекбокс — по active. */
function renderOptimizationPanel() {
  const opt = state.optimization;
  const panel = $('optimization-panel');
  const toggle = $('optimization-toggle');
  const scenario = $('optimization-scenario');
  if (panel) panel.classList.toggle('hidden', !opt.available);
  if (scenario) {
    scenario.textContent = opt.available
      ? optimizationScenarioLabel(opt.scenario) : '';
  }
  if (toggle) {
    toggle.checked = !!opt.active;
    toggle.disabled = !opt.available;
  }
  syncComposerLock();
}

/**
 * GET /api/day29/status: доступность, сценарий и текущий статус.
 * Если прогон уже идёт (например, после перезагрузки страницы), второй не
 * запускаем: показываем «Прогон уже идёт» и оставляем возможность остановить.
 */
async function loadDay29Status() {
  const opt = state.optimization;
  let status;
  try {
    status = await api('/api/day29/status');
  } catch (e) {
    opt.available = false;
    opt.active = false;
    opt.status = 'idle';
    renderOptimizationPanel();
    return;
  }
  const wasActive = opt.active;
  opt.available = status.available === true;
  if (status.scenario) opt.scenario = status.scenario;
  opt.status = status.status || 'idle';
  if (!opt.available) {
    opt.active = false;
    renderOptimizationPanel();
    return;
  }
  if (status.active === true) {
    opt.active = true;
    if (!wasActive) {
      opt.stop = false;
      opt.error = null;
      setOptimizationStatus('Прогон уже идёт', 'active');
    }
  } else {
    opt.active = false;
    if (status.status === 'completed') {
      setOptimizationStatus('Прогон завершён');
    } else if (status.status === 'stopped') {
      setOptimizationStatus('Остановлено');
    } else if (status.status === 'failed') {
      setOptimizationStatus('Ошибка: '
        + (opt.error || 'прогон завершился ошибкой'), 'error');
    } else if (status.status === 'running') {
      setOptimizationStatus('идёт', 'active');
    } else {
      setOptimizationStatus('—');
    }
  }
  renderOptimizationPanel();
}

/**
 * Готовит сессию прогона: пустой текущий чат переиспользуем, из чата с
 * историей создаём новый. Заголовок «Оптимизация локальной LLM» нужен
 * истории и автоматизации: backend меняет название только у «Новый чат»,
 * а UI создаёт «Чат HH:MM», поэтому выставляем его через PATCH.
 */
async function ensureOptimizationSession() {
  if (!state.current || !isCompatible(state.current)
      || (state.current.messages || []).length > 0) {
    await createSession();
  }
  if (!state.current) return null;
  if (state.current.title === OPTIMIZATION_TITLE) return state.current;
  try {
    const updated = await api(`/api/sessions/${state.current.id}`, {
      method: 'PATCH',
      body: JSON.stringify({ title: OPTIMIZATION_TITLE })
    });
    if (updated) {
      state.current = updated;
      $('chat-title').textContent = updated.title || OPTIMIZATION_TITLE;
      await loadSessions();
    }
  } catch (e) {
    /* Заголовок не влияет на сам прогон: не блокируем запуск. */
  }
  return state.current;
}

/** Запускает прогон и последовательно отправляет вопросы плана. */
async function startOptimization() {
  const opt = state.optimization;
  const toggle = $('optimization-toggle');
  if (!opt.available) {
    if (toggle) toggle.checked = false;
    return;
  }
  if (opt.active) return;
  if (state.streaming) {
    if (toggle) toggle.checked = false;
    showChatNotice('Дождитесь ответа: прогон нельзя начать во время генерации');
    return;
  }
  hideChatNotice();
  let session;
  try {
    session = await ensureOptimizationSession();
  } catch (e) {
    if (toggle) toggle.checked = false;
    opt.active = false;
    opt.error = e.message;
    opt.status = 'failed';
    setOptimizationStatus('Ошибка: ' + e.message, 'error');
    appendSystemLine('Прогон не запущен: ' + e.message, 'day29-start', true);
    showChatNotice('Режим оптимизации: ' + e.message);
    syncComposerLock();
    return;
  }
  if (!session) {
    if (toggle) toggle.checked = false;
    setOptimizationStatus('Ошибка: нет доступной сессии', 'error');
    return;
  }

  // Прогрев первой модели может занять десятки секунд: блокируем ввод сразу,
  // чтобы в это время не ушёл обычный ход. Отмена во время старта учтётся
  // после ответа /api/day29/start.
  opt.active = true;
  opt.stop = false;
  opt.error = null;
  opt.status = 'starting';
  state.day29Error = false;
  renderOptimizationPanel();
  syncComposerLock();
  setOptimizationStatus('запускаю…', 'active');

  let response;
  try {
    response = await api('/api/day29/start', {
      method: 'POST',
      body: JSON.stringify({ sessionId: session.id })
    });
  } catch (e) {
    if (toggle) toggle.checked = false;
    opt.active = false;
    opt.error = e.message;
    opt.status = 'failed';
    showChatNotice('Режим оптимизации: ' + e.message);
    appendSystemLine('Прогон не запущен: ' + e.message, 'day29-start', true);
    setOptimizationStatus('Ошибка: ' + e.message, 'error');
    syncComposerLock();
    return;
  }
  if (opt.stop || !opt.active) {
    // Пользователь снял режим, пока шёл старт: гасим уже созданный прогон.
    try {
      await api('/api/day29/stop', { method: 'POST' });
    } catch (e) {
      /* Прогон ещё не успел стать активным. */
    }
    opt.active = false;
    opt.stop = false;
    opt.status = 'stopped';
    if (toggle) toggle.checked = false;
    setOptimizationStatus('Остановлено');
    syncComposerLock();
    return;
  }

  const plan = Array.isArray(response?.plan) ? response.plan : [];
  if (!plan.length) {
    if (toggle) toggle.checked = false;
    opt.active = false;
    opt.error = 'backend вернул пустой план';
    opt.status = 'failed';
    setOptimizationStatus('Ошибка: пустой план', 'error');
    appendSystemLine('Прогон не запущен: пустой план', 'day29-start', true);
    syncComposerLock();
    return;
  }

  const variants = Array.isArray(response.variants) && response.variants.length
    ? response.variants.length : 7;
  const perVariant = Number(response.questionCount) > 0
    ? Number(response.questionCount)
    : plan.filter(entry => entry.variantIndex === 0).length;
  opt.plan = plan;
  opt.scenario = response.scenario || opt.scenario;
  opt.index = 0;
  opt.active = true;
  opt.stop = false;
  opt.error = null;
  opt.status = 'running';
  state.day29Error = false;
  renderOptimizationPanel();
  syncComposerLock();

  const totalText = opt.scenario === 'demo'
    ? `Прогон: ${variants} конфигураций × ${perVariant} вопроса (демо)`
    : `Прогон: ${variants} конфигураций × ${perVariant} вопросов`;
  appendSystemLine(totalText, 'day29-start');

  try {
    for (let i = 0; i < plan.length; i++) {
      if (opt.stop || opt.error) break;
      const entry = plan[i];
      opt.index = i;
      if (entry.questionIndex === 0) {
        appendSystemLine(
          `Конфигурация ${entry.variantIndex + 1}/${variants} · ${entry.variantLabel}`,
          'day29-variant');
      }
      const totalForVariant = plan.filter(
        item => item.variantIndex === entry.variantIndex).length;
      setOptimizationStatus(
        `вариант ${entry.variantIndex + 1}/${variants} · `
        + `вопрос ${entry.questionIndex + 1}/${totalForVariant}`, 'active');
      state.day29Error = false;
      await sendMessage(entry.questionText);
      if (state.day29Error || opt.stop) break;
      await sleep(1000);
    }
  } catch (e) {
    opt.error = e.message;
    state.day29Error = true;
  }

  if (opt.stop) {
    try {
      await api('/api/day29/stop', { method: 'POST' });
    } catch (e) {
      /* Прогон уже остановлен/завершён: UI всё равно снимает режим. */
    }
    opt.status = 'stopped';
    setOptimizationStatus('Остановлено');
    appendSystemLine('Прогон остановлен', 'day29-stopped');
  } else if (state.day29Error || opt.error) {
    const reason = opt.error || 'не удалось выполнить ход прогона';
    opt.status = 'failed';
    setOptimizationStatus('Ошибка: ' + reason, 'error');
    appendSystemLine('Прогон прерван: ' + reason, 'day29-failed', true);
  } else {
    opt.status = 'completed';
    setOptimizationStatus('Прогон завершён');
    appendSystemLine('Прогон завершён', 'day29-done');
  }

  opt.active = false;
  if (toggle) toggle.checked = false;
  syncComposerLock();
  renderDialogueMode();
  renderRagStatus();
  await refreshModelsLive();
  await loadSessions();
  await loadDay29Status();
}

/**
 * Останавливает прогон. Во время генерации backend stop не вызываем: цикл
 * дождётся текущего хода и остановит прогон сам.
 */
async function stopOptimization() {
  const opt = state.optimization;
  const toggle = $('optimization-toggle');
  if (!opt.active) {
    if (toggle) toggle.checked = false;
    setOptimizationStatus('выключен');
    syncComposerLock();
    return;
  }
  if (!opt.stop) {
    opt.stop = true;
    setOptimizationStatus('Останавливаю…', 'active');
  }
  if (state.streaming) return;
  try {
    await api('/api/day29/stop', { method: 'POST' });
  } catch (e) {
    /* 409: прогон уже завершился — это не ошибка остановки. */
  }
  opt.active = false;
  opt.status = 'stopped';
  setOptimizationStatus('Остановлено');
  appendSystemLine('Прогон остановлен', 'day29-stopped');
  syncComposerLock();
  renderDialogueMode();
  renderRagStatus();
  await refreshModelsLive();
  await loadSessions();
  await loadDay29Status();
}

/* ---------------- День 30: гибрид «локально + облако» ---------------- */

const HYBRID_TITLE = 'Гибрид: локально + облако';

/** Подпись источника ключа: значение ключа не выводится никогда. */
function hybridKeyLabel(source) {
  if (source === 'keychain') return 'Ключ: на сервере (Keychain)';
  if (source === 'env') return 'Ключ: на сервере (env)';
  if (source === 'config') return 'Ключ: на сервере';
  return 'Ключ: не задан';
}

/** Стоимость ответа: у локального хода ровно «0 ₽». */
function hybridCost(value) {
  const number = Number(value);
  if (!Number.isFinite(number) || number <= 0) return '0 ₽';
  return fmtMoney(number);
}

/** Человекочитаемая причина провала проверки: код остаётся в data-reason. */
function hybridDetailText(code) {
  switch (code) {
    case 'TRUNCATED': return 'ответ обрезан по лимиту токенов';
    case 'INVALID_JSON': return 'ответ не JSON';
    case 'MISSING_KEYS': return 'нет нужных ключей';
    case 'MISSING_FACTS': return 'нет обязательных фактов';
    case 'TOO_SHORT': return 'ответ короче порога';
    case 'REFUSAL': return 'модель отказалась';
    case 'EMPTY': return 'пустой ответ';
    case 'LOOP': return 'ответ зациклился';
    case 'NO_CODE': return 'в ответе нет кода';
    case 'NO_STEPS': return 'не то число шагов';
    case 'OK':
    default: return '';
  }
}

/** Текст бейджа маршрута по данным события hybrid_route. */
function hybridRouteText(payload) {
  const route = payload && payload.route === 'CLOUD' ? 'CLOUD' : 'LOCAL';
  const reason = payload?.reason || '';
  const valid = payload?.localValid;
  const detail = hybridDetailText(payload?.detail);
  const seconds = fmtSeconds(payload?.latencyMs);
  const rub = hybridCost(payload?.costRub);
  if (route === 'LOCAL') {
    if (reason === 'PRIVATE') {
      return 'Локально · приватный запрос: облако запрещено'
        + (valid === false && detail ? ' · проверка не пройдена: ' + detail : '');
    }
    if (reason === 'OFFLINE') return 'Локально · офлайн: облако недоступно';
    if (valid === true) {
      return `Локально · проверка пройдена · ${seconds} · ${rub}`;
    }
    if (payload?.cloudAvailable === true) return 'Локально · облако недоступно';
    return `Локально · проверка не пройдена: ${detail || 'неизвестно'}`;
  }
  if (reason === 'LONG_CONTEXT') {
    return `Облако · длинный контекст (${fmtNumber(payload?.promptTokens)} токенов)`
      + ` · ${seconds} · ${rub}`;
  }
  if (detail) {
    return `Облако · локальный ответ не прошёл проверку: ${detail}`
      + ` · ${seconds} · ${rub}`;
  }
  return `Облако · ${seconds} · ${rub}`;
}

/** Бейдж маршрута под текущим сообщением ассистента. */
function attachRouteBadge(live, payload) {
  if (!live || !live.el) return null;
  live.el.querySelectorAll('[data-testid="message-route"]').forEach(node => node.remove());
  const badge = document.createElement('div');
  const route = payload?.route === 'CLOUD' ? 'CLOUD' : 'LOCAL';
  badge.className = 'message-route ' + (route === 'CLOUD' ? 'cloud' : 'local');
  badge.setAttribute('data-testid', 'message-route');
  badge.setAttribute('data-route', route);
  badge.setAttribute('data-reason', payload?.reason || '');
  badge.setAttribute('data-detail', payload?.detail || '');
  badge.textContent = hybridRouteText(payload || {});
  live.el.insertBefore(badge, live.time);
  live.routeBadge = badge;
  return badge;
}

/** Панель гибрида: режим, прогресс, ключ, офлайн и итоговая строка. */
function renderHybridPanel() {
  const h = state.hybrid;
  const panel = $('hybrid-panel');
  if (panel) panel.classList.toggle('hidden', !h.available);
  const toggle = $('hybrid-toggle');
  if (toggle) {
    toggle.checked = !!h.active;
    toggle.disabled = !h.available;
  }
  const status = $('hybrid-status');
  if (status) {
    let text = 'не запущен';
    let kind = '';
    if (!h.available) {
      text = 'недоступен';
    } else if (h.running) {
      text = 'Прогон идёт';
      kind = 'active';
    } else if (h.status === 'starting') {
      text = 'Запускаю…';
      kind = 'active';
    } else if (h.status === 'completed' || h.completed) {
      text = 'Прогон завершён';
    } else if (h.status === 'stopped') {
      text = 'Остановлено';
    } else if (h.status === 'failed') {
      text = 'Ошибка: ' + (h.error || 'прогон завершился ошибкой');
      kind = 'bad';
    }
    status.textContent = text;
    status.classList.toggle('active', kind === 'active');
    status.classList.toggle('bad', kind === 'bad');
  }
  const progress = $('hybrid-progress');
  if (progress) progress.textContent = `${h.index || 0}/${h.total || 0}`;
  const mode = $('hybrid-mode');
  if (mode) {
    const cloud = h.offline
      ? 'недоступно (офлайн-проверка)'
      : (h.cloudAvailable ? 'доступно' : 'недоступно');
    mode.textContent = `Локальная: ${h.localModel || '—'} · Облако: ${cloud}`;
  }
  const key = $('hybrid-key');
  if (key) {
    if (h.keyInClient === true) {
      key.textContent = 'Ключ найден в браузере — ошибка';
      key.classList.add('bad');
    } else if (h.keyInClient === false) {
      key.textContent = hybridKeyLabel(h.keySource) + ' · в браузере нет';
      key.classList.remove('bad');
    } else {
      key.textContent = hybridKeyLabel(h.keySource);
    }
  }
  const summary = $('hybrid-summary');
  if (summary) {
    const counters = h.counters;
    summary.textContent = counters
      ? `Локально ${counters.local} · Облако ${counters.cloud}`
        + ` · Экономия ${fmtMoney(counters.savedRub)}`
      : '';
  }
  const offline = $('hybrid-offline');
  if (offline) offline.checked = !!h.offline;
  const banner = $('offline-banner');
  if (banner) {
    // Баннер включается и без режима офлайн-проверки: облако может быть
    // недоступно из-за отсутствия ключа или неудачной пробы.
    const offline = !!h.offline;
    banner.classList.toggle('hidden', !offline && h.cloudAvailable !== false);
    banner.textContent = offline
      ? 'Офлайн-проверка: облако недоступно — работаем локально'
      : 'Облако недоступно — работаем локально';
  }
  syncComposerLock();
}

/**
 * GET /api/day30/status: доступность, прогресс, счётчики и последний маршрут.
 * Пока режим включён, панель опрашивает статус каждые 2 с.
 */
async function loadHybridStatus() {
  const h = state.hybrid;
  let status;
  try {
    status = await api('/api/day30/status');
  } catch (e) {
    h.available = false;
    renderHybridPanel();
    return;
  }
  h.available = status.enabled === true;
  h.running = status.running === true;
  h.completed = status.completed === true;
  h.total = Number(status.total) || 0;
  h.index = Number(status.index) || 0;
  if (status.scenario) h.scenario = status.scenario;
  h.localModel = status.localModel || '';
  h.cloudModel = status.cloudModel || '';
  h.cloudAvailable = status.cloudAvailable === true;
  h.offline = status.offlineSimulated === true;
  h.keySource = status.keySource || 'none';
  h.keyInClient = status.keyInClient === true;
  h.counters = status.counters || null;
  h.lastRoute = status.lastRoute || h.lastRoute;
  if (h.running) {
    h.status = 'running';
    h.active = true;
  } else if (h.completed) {
    h.status = 'completed';
    h.active = true;
  } else if (h.status !== 'starting' && h.status !== 'failed'
    && h.status !== 'stopped') {
    h.status = 'idle';
  }
  if (h.available && h.active) startHybridPolling();
  else stopHybridPolling();
  renderHybridPanel();
}

function startHybridPolling() {
  if (state.hybrid.poll) return;
  state.hybrid.poll = setInterval(() => { void loadHybridStatus(); }, 2000);
}

function stopHybridPolling() {
  if (state.hybrid.poll) {
    clearInterval(state.hybrid.poll);
    state.hybrid.poll = null;
  }
}

/** Готовит сессию прогона так же, как День 29: пустой чат переиспользуем. */
async function ensureHybridSession() {
  if (!state.current || !isCompatible(state.current)
    || (state.current.messages || []).length > 0) {
    await createSession();
  }
  if (!state.current) return null;
  if (state.current.title === HYBRID_TITLE) return state.current;
  try {
    const updated = await api(`/api/sessions/${state.current.id}`, {
      method: 'PATCH',
      body: JSON.stringify({ title: HYBRID_TITLE })
    });
    if (updated) {
      state.current = updated;
      $('chat-title').textContent = updated.title || HYBRID_TITLE;
      await loadSessions();
    }
  } catch (e) {
    /* Заголовок не влияет на сам прогон: не блокируем запуск. */
  }
  return state.current;
}

/** Запускает режим и последовательно отправляет 20 запросов плана. */
async function startHybrid() {
  const h = state.hybrid;
  const toggle = $('hybrid-toggle');
  if (!h.available) {
    if (toggle) toggle.checked = false;
    return;
  }
  if (h.running || h.status === 'starting') return;
  if (state.streaming) {
    if (toggle) toggle.checked = false;
    showChatNotice('Дождитесь ответа: прогон нельзя начать во время генерации');
    return;
  }
  hideChatNotice();
  let session;
  try {
    session = await ensureHybridSession();
  } catch (e) {
    if (toggle) toggle.checked = false;
    h.active = false;
    h.status = 'failed';
    h.error = e.message;
    setHybridNotice('Прогон не запущен: ' + e.message, 'day30-start', true);
    showChatNotice('Гибрид: ' + e.message);
    renderHybridPanel();
    return;
  }
  if (!session) {
    if (toggle) toggle.checked = false;
    h.status = 'failed';
    h.error = 'нет доступной сессии';
    renderHybridPanel();
    return;
  }

  h.active = true;
  h.running = true;
  h.stop = false;
  h.error = null;
  h.status = 'starting';
  state.hybridError = false;
  renderHybridPanel();
  setHybridNotice('запускаю…', 'day30-start', false);

  let response;
  try {
    response = await api('/api/day30/start', {
      method: 'POST',
      body: JSON.stringify({ sessionId: session.id })
    });
  } catch (e) {
    if (toggle) toggle.checked = false;
    h.active = false;
    h.running = false;
    h.error = e.message;
    h.status = 'failed';
    setHybridNotice('Ошибка: ' + e.message, 'day30-failed', true);
    showChatNotice('Гибрид: ' + e.message);
    renderHybridPanel();
    return;
  }
  if (h.stop || !h.active) {
    try {
      await api('/api/day30/stop', { method: 'POST' });
    } catch (e) {
      /* Прогон ещё не успел стать активным. */
    }
    h.active = false;
    h.running = false;
    h.stop = false;
    h.status = 'stopped';
    if (toggle) toggle.checked = false;
    renderHybridPanel();
    return;
  }

  const plan = Array.isArray(response?.queries) ? response.queries : [];
  if (!plan.length) {
    try {
      await api('/api/day30/stop', { method: 'POST' });
    } catch (e) {
      /* Пустой план уже остановлен. */
    }
    if (toggle) toggle.checked = false;
    h.active = false;
    h.running = false;
    h.error = 'backend вернул пустой план';
    h.status = 'failed';
    renderHybridPanel();
    return;
  }

  h.total = Number(response.total) || plan.length;
  h.index = 0;
  h.plan = plan;
  h.status = 'running';
  h.stop = false;
  state.hybridError = false;
  startHybridPolling();
  renderHybridPanel();
  appendSystemLine(`Гибрид: ${plan.length} запросов`, 'day30-start');

  try {
    for (let i = 0; i < plan.length; i++) {
      if (h.stop || !h.active || state.hybridError) break;
      h.index = i;
      h.status = 'running';
      renderHybridPanel();
      state.hybridError = false;
      await sendMessage(plan[i].text);
      if (state.hybridError || h.stop || !h.active) break;
      await loadHybridStatus();
      await sleep(800);
    }
  } catch (e) {
    h.error = e.message;
    state.hybridError = true;
  }

  if (h.stop) {
    try {
      await api('/api/day30/stop', { method: 'POST' });
    } catch (e) {
      /* Прогон уже остановлен/завершён. */
    }
    h.status = 'stopped';
    appendSystemLine('Прогон остановлен', 'day30-stopped');
  } else if (state.hybridError || h.error) {
    const reason = h.error || 'не удалось выполнить ход прогона';
    try {
      await api('/api/day30/stop', { method: 'POST' });
    } catch (e) {
      /* Остановка после сбоя идемпотентна. */
    }
    h.status = 'failed';
    h.error = reason;
    appendSystemLine('Прогон прерван: ' + reason, 'day30-failed', true);
  } else {
    h.status = 'completed';
    h.index = h.total;
    appendSystemLine('Прогон завершён', 'day30-done');
  }

  h.running = false;
  h.stop = false;
  await loadHybridStatus();
  h.active = h.status === 'completed';
  if (toggle) toggle.checked = h.active;
  if (!h.active) stopHybridPolling();
  renderHybridPanel();
  renderDialogueMode();
  renderRagStatus();
  await refreshModelsLive();
  await loadSessions();
}

/** Снимает режим и останавливает прогон, если он ещё идёт. */
async function stopHybrid() {
  const h = state.hybrid;
  const toggle = $('hybrid-toggle');
  if (!h.active && !h.running) {
    if (toggle) toggle.checked = false;
    stopHybridPolling();
    renderHybridPanel();
    return;
  }
  if (!h.stop) h.stop = true;
  if (h.running && state.streaming) return;
  try {
    await api('/api/day30/stop', { method: 'POST' });
  } catch (e) {
    /* 409/не активен: режим всё равно выключается в UI. */
  }
  // h.stop остаётся включённым до конца цикла прогона: иначе цикл продолжит
  // отправлять запросы после снятия переключателя.
  h.running = false;
  h.active = false;
  h.status = 'stopped';
  stopHybridPolling();
  if (toggle) toggle.checked = false;
  renderHybridPanel();
  renderDialogueMode();
  renderRagStatus();
  await refreshModelsLive();
  await loadSessions();
}

/** Переключатель офлайн-проверки: облако считается недоступным. */
async function toggleHybridOffline() {
  const h = state.hybrid;
  const box = $('hybrid-offline');
  const enabled = !!box?.checked;
  try {
    const response = await api('/api/day30/offline', {
      method: 'POST',
      body: JSON.stringify({ enabled })
    });
    h.offline = response.offlineSimulated === true;
    h.cloudAvailable = response.cloudAvailable === true;
  } catch (e) {
    if (box) box.checked = !enabled;
    showChatNotice('Офлайн-проверка: ' + e.message);
  }
  renderHybridPanel();
}

/** Текст статуса панели без изменения обязательного data-testid. */
function setHybridNotice(text, testId, error) {
  const status = $('hybrid-status');
  if (!status) return;
  status.textContent = text || '—';
  status.classList.toggle('bad', !!error);
  status.classList.remove('active');
  void testId;
}

/* ---------------- sessions ---------------- */

async function loadSessions() {
  try {
    state.sessions = await api('/api/sessions');
  } catch (e) {
    state.sessions = [];
  }
  renderSessions();
}

function renderSessions() {
  const list = $('session-list');
  if (!state.sessions.length) {
    list.innerHTML = '<div class="muted">Пока нет чатов</div>';
    return;
  }
  list.innerHTML = state.sessions.map(session => `
    <div class="session-item ${state.current?.id === session.id ? 'active' : ''}
                ${isCompatible(session) ? '' : 'incompatible'}"
         data-id="${session.id}" title="${escapeHtml(session.modelId)}">
      <div class="session-main">
        <div class="session-title">${escapeHtml(session.title)}</div>
        <div class="session-meta">${escapeHtml(session.mode.toLowerCase())} · ${escapeHtml(session.modelId)}</div>
      </div>
      <button class="session-menu-btn" type="button" title="Удалить">×</button>
    </div>`).join('');

  list.querySelectorAll('.session-item').forEach(item => {
    item.addEventListener('click', () => openSession(item.dataset.id));
    item.querySelector('.session-menu-btn').addEventListener('click', async (event) => {
      event.stopPropagation();
      await deleteSession(item.dataset.id);
    });
  });
}

async function createSession() {
  if (state.optimization.active) {
    showChatNotice('Идёт прогон оптимизации: новый чат недоступен до завершения');
    return null;
  }
  if (state.streaming) await cancelActiveTurn();
  const session = await api('/api/sessions', {
    method: 'POST',
    body: JSON.stringify({
      mode: state.config?.mode || 'LOCAL',
      modelId: state.config?.model || 'qwen3.5:9b-mlx'
    })
  });
  await loadSessions();
  await openSession(session.id);
  return session;
}

async function deleteSession(id) {
  if (state.optimization.active) {
    showChatNotice('Идёт прогон оптимизации: удаление чата недоступно');
    return;
  }
  const session = state.sessions.find(item => item.id === id);
  if (!window.confirm(`Удалить чат «${session?.title || id}»?`)) return;
  await api(`/api/sessions/${id}`, { method: 'DELETE' });
  if (state.current?.id === id) state.current = null;
  await loadSessions();
  if (!state.sessions.length) {
    await createSession();
  } else if (!state.current) {
    await openSession(state.sessions[0].id);
  }
}

async function openSession(id) {
  if (state.optimization.active && state.current
      && id !== state.current.id) {
    showChatNotice('Идёт прогон оптимизации: смена чата недоступна');
    return;
  }
  if (state.streaming) await cancelActiveTurn();
  state.current = await api(`/api/sessions/${id}`);
  state.currentStrategy = normalizeStrategy(state.current?.strategy);
  state.taskMemory = null;
  state.dialogueError = '';
  state.stats = { turns: 0, steps: 0, prompt: 0, completion: 0, tps: null,
                  lastTotal: 0, loadMs: null, ttftMs: null, numCtx: null };
  state.feed = [];
  state.toolCards.clear();
  activityReasoning = '';
  $('activity').classList.add('hidden');
  $('activity').classList.remove('open');
  $('context-warning').classList.add('hidden');
  renderFeed();
  updateSummary();
  renderMetrics();
  renderSessions();
  document.body.dataset.sessionId = state.current.id;
  $('chat-title').textContent = state.current.title;
  $('chat-subtitle').textContent =
    `${state.current.mode.toLowerCase()} · ${state.current.modelId}`;
  const compatible = isCompatible(state.current);
  const busy = state.streaming;
  $('message-input').disabled = !compatible || busy;
  $('send-button').disabled = !compatible || busy;
  if (!compatible) {
    $('chat-subtitle').textContent =
      `чат создан с ${state.current.modelId} · текущая модель ${state.config?.model || '—'}`;
  }
  renderMessages();
  rebuildPipeline();
  renderDialogueMode();
  if (state.rag) renderRagStatus();
  if (dialogueEnabled()) {
    await loadTaskMemory();
  } else {
    renderTaskMemory(null);
  }
  await refreshMetrics();
}

async function refreshMetrics() {
  if (!state.current) return;
  try {
    const [context, stats] = await Promise.all([
      api(`/api/sessions/${state.current.id}/context`),
      api(`/api/sessions/${state.current.id}/stats`)
    ]);
    state.contextLimit = context.contextLimit || 0;
    state.stats.prompt = state.stats.prompt || context.totalTokens || 0;
    state.stats.history = stats.historyTokens || 0;
    $('ctx-breakdown').classList.toggle('hidden', !context.totalTokens);
    $('bd-system').textContent = '≈ ' + fmtNumber(context.systemTokens);
    $('bd-tools').textContent = '≈ ' + fmtNumber(context.toolsTokens);
    $('bd-messages').textContent = '≈ ' + fmtNumber(context.messagesTokens);
    updateSummary();
  } catch (e) {
    /* метрики не критичны */
  }
}

/* ---------------- messages ---------------- */

function userBubble(text) {
  const el = document.createElement('div');
  el.className = 'message user';
  el.innerHTML = `<div class="bubble">${escapeHtml(text)}</div>
    <div class="message-time">${messageTime()}</div>`;
  return el;
}

/** Маленький серый бейдж модели под ответом; без модели — ничего. */
function modelBadge(model) {
  const text = model == null ? '' : String(model).trim();
  if (!text) return null;
  const badge = document.createElement('div');
  badge.className = 'message-model';
  badge.setAttribute('data-testid', 'message-model');
  badge.textContent = text;
  return badge;
}

/** Тексты фаз жизненного цикла модели. */
const PHASE_TEXT = {
  LOADING: 'Загружаю модель в память…',
  PROMPT: 'Обрабатываю промпт…',
  GENERATING: 'Генерирую…'
};

/** Тексты бейджей статуса сохранённого сообщения. */
const STATUS_LABELS = {
  CANCELLED_USER: 'остановлено · пользователь',
  CANCELLED_CLIENT: 'остановлено · вкладка закрыта',
  INTERRUPTED: 'прервано · ошибка'
};

function statusLabel(status) {
  return status ? (STATUS_LABELS[status] || '') : '';
}

/** Бейдж статуса для остановленного или прерванного ответа. */
function messageStatusBadge(status) {
  const label = statusLabel(status);
  if (!label) return null;
  const badge = document.createElement('div');
  badge.className = 'message-status';
  badge.setAttribute('data-testid', 'message-status');
  badge.textContent = label;
  return badge;
}

/** Короткое уведомление над композером: не красная ошибка. */
function showChatNotice(text) {
  const notice = $('chat-notice');
  if (!notice) return;
  notice.textContent = text || '';
  notice.classList.toggle('hidden', !text);
}

function hideChatNotice() {
  const notice = $('chat-notice');
  if (!notice) return;
  notice.textContent = '';
  notice.classList.add('hidden');
}

/** Автоскролл не чаще одного кадра: без «дёрганья». */
let scrollPending = false;

function scheduleScroll() {
  if (scrollPending) return;
  scrollPending = true;
  requestAnimationFrame(() => {
    scrollPending = false;
    const box = $('messages');
    if (box) box.scrollTop = box.scrollHeight;
  });
}

/** Дописывает часть ответа в текущий пузырь и включает каретку. */
function appendAssistantText(live, text) {
  const delta = String(text == null ? '' : text);
  if (!delta) return;
  if (live.placeholder) {
    live.text.textContent = '';
    live.placeholder = false;
  }
  live.text.classList.add('streaming');
  live.text.textContent += delta;
  scheduleScroll();
}

/** Строка фазы под ответом: спиннер, текст и счётчик секунд. */
function updatePhaseLine(live, payload) {
  if (!live.phase) return;
  const phase = String(payload.phase || '');
  const seconds = Number(payload.phaseElapsedMs || 0) / 1000;
  const counter = Number.isFinite(seconds) && seconds >= 0
    ? seconds.toFixed(1).replace('.', ',') + ' с' : '';
  live.phase.classList.remove('hidden');
  live.phase.dataset.phase = phase;
  live.phaseText.textContent = (PHASE_TEXT[phase] || phase || 'Работаю…')
    + (counter ? ' ' + counter : '');
  state.llmPhase = phase || null;
  state.phaseLoading = phase === 'LOADING';
  renderLlmState();
  scheduleScroll();
}

function hidePhaseLine(live) {
  if (live && live.phase) live.phase.classList.add('hidden');
  state.phaseLoading = false;
  state.llmPhase = null;
  renderLlmState();
}

/** Строка причины под текстом ответа при ошибке. */
function messageReason(live, text) {
  let node = live.el.querySelector('.message-reason');
  if (!node) {
    node = document.createElement('div');
    node.className = 'message-reason';
    node.setAttribute('data-testid', 'message-reason');
    live.el.insertBefore(node, live.time);
  }
  node.textContent = text || '';
}

/** Кнопка «Стоп» видна только во время генерации. */
function setStopVisible(visible) {
  const button = $('stop-button');
  if (!button) return;
  button.classList.toggle('hidden', !visible);
  if (visible) button.disabled = false;
}

/**
 * Отменяет активный ход по сохранённым sessionId/requestId. Сессия хода может
 * отличаться от открытой: пользователь мог переключить чат во время генерации.
 */
async function cancelActiveTurn() {
  if (!state.streaming || !state.requestId || !state.requestSessionId) return;
  if (state.cancelRequested) return;
  state.cancelRequested = true;
  try {
    await fetch(`/api/sessions/${state.requestSessionId}/messages/${state.requestId}/cancel`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ reason: 'user' })
    });
  } catch (e) {
    /* Ждём события cancelled/final/agent_error: кнопка уже заблокирована. */
  }
}

async function stopGeneration() {
  if (!state.streaming || !state.requestId || !state.requestSessionId) return;
  if (state.cancelRequested) return;
  const button = $('stop-button');
  if (button) button.disabled = true;
  await cancelActiveTurn();
}

function assistantBubble(text, createdAt, model) {
  const el = document.createElement('div');
  el.className = 'message assistant';
  el.innerHTML = `<div class="bubble">${escapeHtml(text)}</div>`;
  const badge = modelBadge(model);
  if (badge) el.appendChild(badge);
  const time = document.createElement('div');
  time.className = 'message-time';
  time.textContent = messageTime(createdAt);
  el.appendChild(time);
  return el;
}

function createLiveAssistant() {
  const el = document.createElement('div');
  el.className = 'message assistant';
  el.setAttribute('data-testid', 'live-answer');
  el.innerHTML = `<div class="bubble"></div>
    <div class="phase-line hidden" data-testid="phase-line">
      <span class="phase-spinner"></span><span class="phase-text"></span>
    </div>
    <div class="message-time">${messageTime()}</div>`;
  $('messages').appendChild(el);
  return {
    el,
    text: el.querySelector('.bubble'),
    phase: el.querySelector('.phase-line'),
    phaseText: el.querySelector('.phase-text'),
    time: el.querySelector('.message-time'),
    placeholder: false
  };
}

function renderMessages() {
  const box = $('messages');
  const messages = state.current?.messages || [];
  box.innerHTML = '';
  if (!messages.length) {
    box.innerHTML = `<div class="welcome">
      <div class="welcome-mark">H</div>
      <h1>Huginn</h1>
      <p class="muted">Агент с инструментами: время, расчёты, курсы валют.</p>
      <p class="muted">Напишите вопрос — в «Ходе» справа видно, что он вызвал.</p>
    </div>`;
    return;
  }
  messages.forEach(message => {
    if (message.role === 'USER') {
      box.appendChild(userBubble(message.content));
    } else if (message.role === 'ASSISTANT') {
      (message.toolCalls || []).forEach(call =>
        toolCardElement(call.id, call.name, call.arguments));
      if ((message.content && message.content.trim()) || message.status) {
        const bubble = assistantBubble(message.content, message.createdAt,
          message.usage?.metrics?.model);
        const badge = messageStatusBadge(message.status);
        if (badge) bubble.insertBefore(badge, bubble.querySelector('.message-time'));
        if (message.status === 'INTERRUPTED') bubble.classList.add('message-error');
        box.appendChild(bubble);
      }
    } else if (message.role === 'TOOL') {
      const card = state.toolCards.get(message.toolCallId);
      if (card) {
        card.querySelector('.tool-result').textContent =
          String(message.content || '').replace(/\s+/g, ' ').slice(0, 180);
        card.querySelector('.tool-status').textContent = 'ok';
      }
    }
  });
  box.scrollTop = box.scrollHeight;
}

function toolCardElement(id, name, args) {
  const el = document.createElement('div');
  el.className = 'tool-card';
  el.innerHTML = `<span class="tool-name">${escapeHtml(name)}</span>
    <span class="tool-args">${escapeHtml(JSON.stringify(args || {}))}</span>
    <span class="tool-result">…</span>
    <span class="tool-status">…</span>`;
  state.toolCards.set(id, el);
  $('messages').appendChild(el);
  return el;
}

/* ---------------- activity ---------------- */

function startActivity() {
  activityReasoning = '';
  $('activity').classList.remove('hidden');
  $('activity').classList.remove('open');
  $('activity-preview').textContent = 'Модель думает…';
  $('activity-text').textContent = '';
  $('activity-dot').className = 'activity-dot active';
}

function appendActivity(text) {
  activityReasoning += text || '';
  const flat = activityReasoning.replace(/\s+/g, ' ').trim();
  $('activity-preview').textContent = flat.length > 150 ? '…' + flat.slice(-150) : flat;
  $('activity-text').textContent = activityReasoning;
  if ($('activity').classList.contains('open')) {
    $('activity-text').scrollTop = $('activity-text').scrollHeight;
  }
}

function finishActivity(error) {
  $('activity-dot').className = error ? 'activity-dot error' : 'activity-dot done';
  if (!activityReasoning) {
    // Рассуждений не было: панель не должна выглядеть работающей.
    $('activity').classList.add('hidden');
    $('activity').classList.remove('open');
    $('activity-toggle').textContent = '▸ Рассуждение';
    $('activity-preview').textContent = '';
    $('activity-text').textContent = '';
  }
}

/* ---------------- feed ---------------- */

function pushFeed(entry) {
  state.feed.push(entry);
  if (state.feed.length > 200) state.feed.shift();
  renderFeed();
}

function renderFeed() {
  const box = $('feed');
  const rows = state.feed.filter(entry =>
    state.feedMode === 'all' || entry.kind === 'tool' || entry.kind === 'error' || entry.kind === 'final');
  if (!rows.length) {
    box.innerHTML = '<div class="muted">Пока тихо</div>';
    return;
  }
  box.innerHTML = rows.map(entry => `
    <div class="feed-row ${entry.kind}">
      <span class="feed-time">${entry.time}</span>
      <span class="feed-text">${entry.html || escapeHtml(entry.text)}${entry.source
        ? `<span class="badge ${entry.source === 'local' ? '' : 'mcp'}">${escapeHtml(entry.source)}</span>` : ''}</span>
      <span class="feed-meta">${escapeHtml(entry.meta || '')}</span>
    </div>`).join('');
  box.scrollTop = box.scrollHeight;
}

/* ---------------- MCP panel ---------------- */

async function loadMcp() {
  try {
    state.mcp = await api('/api/mcp/servers');
    state.sources = (await api('/api/tool-sources')).sources || {};
  } catch (e) {
    $('mcp-info').textContent = 'MCP недоступен: ' + e.message;
    return;
  }
  renderMcp();
}

function renderMcp() {
  const data = state.mcp;
  const servers = data.servers || [];
  const connected = servers.filter(server => server.state === 'connected').length;
  $('mcp-panel').classList.toggle('hidden', servers.length === 0);
  $('mcp-info').textContent = servers.length
    ? `подключено ${connected} из ${servers.length} · методов ${data.toolCount}`
    : 'серверы не настроены';
  $('mcp-servers').innerHTML = servers.map(server => `
    <div class="server-row" title="${escapeHtml(server.error || '')}">
      <span class="name">${escapeHtml(server.name)}</span>
      <span class="muted">${escapeHtml(server.runner)}</span>
      <span class="state ${server.state}">${server.state === 'connected' ? '● connected' : '● unavailable'}</span>
      <span class="muted">методов ${server.toolCount}</span>
    </div>`).join('');
  const tools = servers.flatMap(server =>
    (server.tools || []).map(tool => ({ ...tool, server: server.name })));
  $('mcp-tool-count').textContent = tools.length;
  $('mcp-tools').innerHTML = tools.map(tool => `
    <div class="tool-row" title="${escapeHtml(tool.description || '')}">
      <span>${escapeHtml(tool.exposedName || tool.name)}</span> <span class="src">${escapeHtml(tool.server)}</span>
    </div>`).join('');
}


/* ---------------- request body ---------------- */

/* ---------------- цепочка ---------------- */

async function loadPipelines() {
  try {
    state.pipelineConfig = await api('/api/pipelines');
  } catch (e) {
    state.pipelineConfig = null;
  }
}

function pipelineStateLabel(value) {
  return { RUNNING: 'идёт', DONE: 'завершена', STOPPED: 'остановлена',
           INCOMPLETE: 'не завершена', BLOCKED: 'не выполнена' }[value] || '';
}

function pipelineStepLabel(value) {
  return { PENDING: 'ожидает', OK: 'OK', EMPTY: 'пусто', ERROR: 'ошибка',
           SKIPPED: 'пропущен', BLOCKED: 'заблокирован' }[value] || String(value || '');
}

function pipelineStepClass(value) {
  if (value === 'ERROR') return 'bad';
  if (value === 'EMPTY' || value === 'BLOCKED') return 'warn';
  if (value === 'SKIPPED') return 'skip';
  return '';
}

function pipelineConfigured() {
  const config = state.pipelineConfig;
  if (!config) return false;
  const processes = config.processes || [];
  if (!processes.length) return false;
  const processId = config.default || processes[0]?.id;
  return processes.some(item => item.id === processId);
}

function renderPipeline(data) {
  state.pipeline = data || null;
  const box = $('pipeline');
  if (!box) return;
  if (!data || !data.state || data.state === 'NOT_STARTED') {
    // Скрываем только не настроенную цепочку: настроенная, но ещё не
    // запущенная панель остаётся видимой в других днях.
    box.classList.toggle('hidden', !pipelineConfigured());
    $('pipeline-title').textContent = '—';
    $('pipeline-state').textContent = '';
    $('pipeline-steps').innerHTML = '<div class="muted">цепочка не запускалась</div>';
    $('pipeline-comment').textContent = '';
    return;
  }
  box.classList.remove('hidden');
  $('pipeline-title').textContent = data.title || data.processId || '';
  $('pipeline-state').textContent = pipelineStateLabel(data.state);
  $('pipeline-steps').innerHTML = (data.steps || []).map(step => `
    <div class="pipeline-step ${pipelineStepClass(step.status)}">
      <span class="pipeline-index">${step.index + 1}</span>
      <span class="pipeline-tool">${escapeHtml(step.tool)}</span>
      <span class="pipeline-status">${pipelineStepLabel(step.status)}</span>
      <span class="pipeline-time">${step.durationMs ? step.durationMs + ' мс' : ''}</span>
    </div>
    ${step.comment ? `<div class="pipeline-step-comment muted">${escapeHtml(step.comment)}</div>` : ''}`
  ).join('');
  $('pipeline-comment').textContent = data.line || '';
}

function rebuildPipeline() {
  const config = state.pipelineConfig;
  const messages = state.current?.messages || [];
  if (!config || !messages.length) { renderPipeline(null); return; }

  const processId = config.default || (config.processes?.[0]?.id);
  const process = (config.processes || []).find(item => item.id === processId);
  const stepsDef = process ? process.steps : [];
  const found = [];
  let blocked = null;
  let line = '';

  for (const message of messages) {
    if (message.role === 'ASSISTANT' && message.content
        && message.content.startsWith('Цепочка')) {
      line = message.content.split('\n')[0].trim();
      continue;
    }
    if (message.role !== 'TOOL' || !message.content) continue;
    let data = null;
    try {
      data = JSON.parse(message.content);
    } catch (e) {
      data = null;
    }
    if (data && data.stepId && data.process === processId) {
      const index = stepsDef.findIndex(step => step.tool === data.tool);
      if (index === 0) {
        found.length = 0;
        found.push(data);
      } else if (index === found.length) {
        found.push(data);
      }
      continue;
    }
    if (message.toolName && (message.content.startsWith('вызов ')
        || message.content.startsWith('На один запрос'))) {
      blocked = { tool: message.toolName, comment: message.content };
    }
  }
  if (!found.length && !blocked && !line) { renderPipeline(null); return; }

  const steps = stepsDef.map((step, index) => {
    const hit = found.find(item => item.tool === step.tool);
    const isBlocked = !hit && blocked && blocked.tool === step.tool;
    return {
      index: step.index == null ? index : step.index,
      tool: step.tool,
      status: hit ? hit.status : (isBlocked ? 'BLOCKED' : 'PENDING'),
      canProceed: hit ? !!hit.canProceed : false,
      comment: hit ? (hit.comment || '') : (isBlocked ? blocked.comment : ''),
      durationMs: hit ? (hit.durationMs || 0) : 0,
      hit: !!hit
    };
  });
  const stopAt = steps.findIndex(step => step.status === 'EMPTY' || step.status === 'ERROR');
  steps.forEach((step, index) => {
    if (!step.hit && step.status === 'PENDING') {
      step.status = (stopAt >= 0 && index > stopAt) ? 'SKIPPED' : 'PENDING';
    }
    delete step.hit;
  });
  const allOk = steps.length > 0 && steps.every(step => step.status === 'OK');
  let stateName;
  if (allOk) stateName = 'DONE';
  else if (stopAt >= 0 || line.includes('остановлена')) stateName = 'STOPPED';
  else if ((!found.length && blocked) || line.includes('не выполнена')) stateName = 'BLOCKED';
  else if (line.includes('не завершена')) stateName = 'INCOMPLETE';
  else stateName = found.length ? 'INCOMPLETE' : 'NOT_STARTED';
  renderPipeline({
    processId,
    title: process ? process.title : processId,
    state: stateName,
    steps,
    line
  });
}

async function openRequest() {
  if (!state.current) return;
  try {
    const data = await api(`/api/sessions/${state.current.id}/requests/last`);
    const request = data.request;
    $('request-hint').textContent =
      `purpose: ${request.purpose} · модель: ${request.model} · инструментов: ${request.toolCount}`
      + ` · сообщений: ${(request.messages || []).length}`;
    $('request-body').textContent = JSON.stringify(request, null, 2);
    $('request-modal').classList.remove('hidden');
  } catch (e) {
    $('request-hint').textContent = 'Тело запроса недоступно: ' + e.message;
    $('request-body').textContent = '';
    $('request-modal').classList.remove('hidden');
  }
}

/* ---------------- RAG ---------------- */

function cleanSection(value) {
  return String(value == null ? '' : value).replace(/^#+\s*/, '').trim();
}

function formatScore(value) {
  const number = Number(value);
  return Number.isFinite(number) ? number.toFixed(2) : '—';
}

/* ---------------- День 25: режим диалога и память задачи ---------------- */

/** Стратегия сессии; неизвестное значение считается обычным чатом. */
function normalizeStrategy(value) {
  const text = String(value == null ? '' : value).trim().toLowerCase();
  return text || 'full';
}

/** Режим диалога Дня 25 включён у текущей сессии. */
function dialogueEnabled() {
  return state.currentStrategy === 'dialogue';
}

/** Состояние тумблера режима: только пустой чат, после включения — закреплён. */
function renderDialogueMode() {
  const toggle = $('dialogue-toggle');
  if (!toggle) return;
  const enabled = dialogueEnabled();
  // История в state может отставать от DOM до перезагрузки сессии.
  const hasMessages = (state.current?.messages || []).length > 0
    || ($('messages')?.querySelectorAll('.message').length > 0);
  toggle.checked = enabled;
  toggle.disabled = enabled || hasMessages || state.streaming
    || state.optimization.active;

  const lock = $('dialogue-lock-state');
  if (lock) {
    lock.classList.remove('active', 'bad');
    if (enabled) {
      lock.textContent = 'включён и закреплён';
      lock.classList.add('active');
    } else if (state.dialogueError) {
      lock.textContent = state.dialogueError;
      lock.classList.add('bad');
    } else if (hasMessages) {
      lock.textContent = 'включается в начале чата';
    } else {
      lock.textContent = 'выключен';
    }
  }

  const hint = $('dialogue-hint');
  if (hint) {
    if (enabled) {
      hint.textContent = 'Восстановление вопроса, сверка поиска и память задачи. '
        + 'Режим закреплён до конца чата.';
    } else if (hasMessages) {
      hint.textContent = 'Включить режим диалога можно только в начале чата, до первого сообщения.';
    } else if (state.dialogueError) {
      hint.textContent = 'Восстановление вопроса, сверка поиска и память задачи. '
        + 'Включается до первого сообщения и не выключается.';
    } else {
      hint.textContent = 'Восстановление вопроса, сверка поиска и память задачи. '
        + 'Включается до первого сообщения и не выключается.';
    }
    hint.title = hint.textContent;
  }

  const ragToggle = $('rag-toggle');
  if (enabled && ragToggle) {
    ragToggle.checked = true;
    ragToggle.disabled = true;
    ragToggle.title = 'В режиме диалога поиск по локальной базе включён и закреплён';
  }

  const panel = $('task-memory-panel');
  if (panel) panel.classList.toggle('hidden', !enabled);
}

/** Включает режим диалога через PATCH; после успеха тумблер закреплён. */
async function enableDialogueMode() {
  const toggle = $('dialogue-toggle');
  if (!toggle || !toggle.checked || dialogueEnabled()) {
    renderDialogueMode();
    return;
  }
  if (!state.current) {
    toggle.checked = false;
    renderDialogueMode();
    return;
  }
  state.dialogueError = '';
  toggle.disabled = true;
  const lock = $('dialogue-lock-state');
  if (lock) lock.textContent = 'включаем…';
  try {
    const updated = await api(`/api/sessions/${state.current.id}`, {
      method: 'PATCH',
      body: JSON.stringify({ strategy: 'dialogue' })
    });
    state.current = {
      ...state.current,
      ...(updated || {}),
      strategy: (updated && updated.strategy) || 'dialogue'
    };
    state.currentStrategy = 'dialogue';
    renderDialogueMode();
    renderRagStatus();
    renderMessages();
    renderSessions();
    await loadTaskMemory();
    pushFeed({ kind: 'muted', time: timeNow(), text: 'режим диалога включён', meta: '' });
  } catch (e) {
    if (toggle) toggle.checked = false;
    state.currentStrategy = normalizeStrategy(state.current?.strategy);
    state.dialogueError = 'не удалось включить режим: ' + e.message;
    renderDialogueMode();
    renderRagStatus();
  }
}

function memoryKey(value) {
  const text = String(value == null ? '' : value).trim().toLowerCase().replace(/ё/g, 'е');
  const aliases = {
    'цель': 'цель', 'цели': 'цель', 'задача': 'цель',
    'ограничение': 'ограничение', 'ограничения': 'ограничение',
    'уточнено': 'уточнено', 'уточнение': 'уточнено', 'уточнения': 'уточнено'
  };
  return aliases[text] || text;
}

/** Значение записи памяти: LIST-массивы — через «; ». */
function memoryDisplay(record) {
  if (!record) return '';
  const items = Array.isArray(record.items) ? record.items : null;
  if (items && items.length) {
    return items
      .map(item => (item && typeof item === 'object' ? (item.v || item.value || '') : item))
      .filter(text => String(text == null ? '' : text).trim())
      .join('; ');
  }
  const raw = record.value == null ? '' : String(record.value);
  if (record.kind === 'LIST' || String(record.kind || '').toUpperCase() === 'LIST') {
    try {
      const parsed = JSON.parse(raw);
      if (Array.isArray(parsed)) {
        return parsed
          .map(item => (item && typeof item === 'object' ? (item.v || item.value || '') : item))
          .filter(text => String(text == null ? '' : text).trim())
          .join('; ');
      }
    } catch (e) { /* legacy-значение строкой */ }
  }
  return raw;
}

/** Записи памяти задачи: сначала longTerm, затем рабочая память сессии. */
function collectMemoryRecords(data) {
  const records = new Map();
  [data?.longTerm, data?.working].forEach(list => {
    (Array.isArray(list) ? list : []).forEach(record => {
      if (!record || record.key == null) return;
      records.set(memoryKey(record.key), record);
    });
  });
  return records;
}

function renderTaskMemory(data) {
  const panel = $('task-memory-panel');
  if (!panel) return;
  panel.classList.toggle('hidden', !dialogueEnabled());
  const records = collectMemoryRecords(data || {});
  const goal = memoryDisplay(records.get('цель'));
  const constraints = memoryDisplay(records.get('ограничение'));
  const clarified = memoryDisplay(records.get('уточнено'));
  const goalEl = $('task-memory-goal');
  const constraintsEl = $('task-memory-constraints');
  const clarifiedEl = $('task-memory-clarified');
  const statusEl = $('task-memory-status');
  if (goalEl) goalEl.textContent = goal || '—';
  if (constraintsEl) constraintsEl.textContent = constraints || '—';
  if (clarifiedEl) clarifiedEl.textContent = clarified || '—';
  if (statusEl) {
    const active = !!(goal || constraints || clarified);
    statusEl.textContent = active ? 'память активна' : 'память пуста';
    statusEl.classList.toggle('active', active);
  }
}

/** Обновляет панель памяти по GET /api/memory после хода и при открытии сессии. */
async function loadTaskMemory() {
  if (!state.current) {
    renderTaskMemory(null);
    return;
  }
  if (!dialogueEnabled()) {
    state.taskMemory = null;
    renderTaskMemory(null);
    return;
  }
  const statusEl = $('task-memory-status');
  try {
    state.taskMemory = await api(`/api/memory?sessionId=${encodeURIComponent(state.current.id)}`);
    renderTaskMemory(state.taskMemory);
  } catch (e) {
    state.taskMemory = null;
    renderTaskMemory(null);
    if (statusEl) {
      statusEl.textContent = 'память недоступна: ' + e.message;
      statusEl.classList.remove('active');
    }
  }
}

async function loadRagStatus() {
  try {
    state.rag = await api('/api/rag/status');
  } catch (e) {
    state.rag = { enabled: false, available: false,
                  reason: 'статус недоступен: ' + e.message };
  }
  renderRagStatus();
}

function renderRagStatus() {
  const rag = state.rag || {};
  const toggle = $('rag-toggle');
  const status = $('rag-status');
  if (!status || !toggle) return;
  let text;
  if (!rag.enabled) {
    const reason = rag.reason || '';
    text = reason.startsWith('RAG выключен')
      ? reason : 'RAG выключен' + (reason ? ': ' + reason : '');
  } else if (!rag.available) {
    text = 'RAG недоступен: ' + (rag.reason || 'неизвестная причина');
  } else {
    const parts = [];
    if (rag.qdrantUp) parts.push('Qdrant ✓');
    if (rag.structuralChunks != null) parts.push('structural ' + fmtNumber(rag.structuralChunks));
    if (rag.fixedChunks != null) parts.push('fixed ' + fmtNumber(rag.fixedChunks));
    if (rag.structuralChunks == null && rag.fixedChunks == null && rag.indexChunks != null) {
      parts.push('индекс ' + fmtNumber(rag.indexChunks) + ' чанков');
    }
    if (rag.retrieveTopK && rag.topK) parts.push('topK ' + rag.retrieveTopK + '→' + rag.topK);
    if (rag.threshold != null) parts.push('порог ' + formatScore(rag.threshold));
    if (rag.points != null) parts.push('точек ' + fmtNumber(rag.points));
    text = parts.join(' · ') || 'RAG готов';
  }
  status.textContent = text;
  status.classList.toggle('bad', !!rag.enabled && !rag.available);
  const usable = !!rag.enabled && !!rag.available;
  const dialogue = dialogueEnabled();
  const mode = $('rag-mode');
  const index = $('rag-index');
  if (state.optimization.active) {
    // На время прогона поиск и нарезку задаёт backend Дня 29.
    toggle.disabled = true;
    if (mode) mode.disabled = true;
    if (index) index.disabled = true;
    return;
  }
  if (!state.streaming) {
    if (dialogue) {
      // Режим диалога принудительно включает локальную базу и закрепляет её.
      toggle.checked = true;
      toggle.disabled = true;
      toggle.title = 'В режиме диалога поиск по локальной базе включён и закреплён';
    } else {
      toggle.disabled = !usable;
      if (!usable) toggle.checked = false;
      toggle.title = usable
        ? 'Ответ только по найденным фрагментам'
        : (rag.reason || 'RAG недоступен');
    }
    if (mode) {
      mode.disabled = !usable;
      mode.title = usable ? 'Какие этапы выполняет поиск' : (rag.reason || 'RAG недоступен');
    }
    if (index) {
      index.disabled = !usable;
      index.title = usable ? 'По какой нарезке искать' : (rag.reason || 'RAG недоступен');
    }
  }
}

function originLabel(origin) {
  if (origin === 'memory') return 'память задачи';
  if (origin === 'lexical') return 'лексика';
  if (origin === 'both') return 'оба';
  return 'вектор';
}

function candidateStatusLabel(status, topK) {
  if (status === 'context') return 'в контексте';
  if (status === 'below-threshold') return 'ниже порога';
  if (status === 'not-selected') return 'не вошёл в top-' + (topK || 5);
  return status || '—';
}

function candidateScore(candidate) {
  const vector = Number(candidate.vectorScore);
  const lexical = Number(candidate.lexicalScore);
  if (candidate.origin === 'lexical' && Number.isFinite(lexical)) return lexical;
  if (Number.isFinite(vector) && vector > 0) return vector;
  return Number.isFinite(lexical) ? lexical : 0;
}

function ragTraceText(payload) {
  const stats = payload.stats || {};
  const strategy = payload.strategy || '';
  const vector = stats.vectorFound || 0;
  const passed = stats.vectorPassed || 0;
  const dropped = stats.vectorDropped || 0;
  const lexical = stats.lexicalFound || 0;
  const fused = stats.fused || 0;
  const context = stats.context || 0;
  const threshold = formatScore(payload.threshold);
  if (payload.mode === 'vector') {
    return `Только вектор · ${strategy} · вектор ${vector} → в контекст ${context}`;
  }
  if (payload.mode === 'vector-threshold') {
    return `Вектор + порог · ${strategy} · вектор ${vector} → порог ${threshold}: ${passed}`
      + ` → в контекст ${context} · отброшено ${dropped}`;
  }
  return `Вектор + лексика · ${strategy} · вектор ${vector} → порог ${threshold}: ${passed}`
    + ` · лексика ${lexical} → объединено ${fused} → в контекст ${context}`;
}

function appendSourceRow(box, chunk, index) {
  const data = chunk || {};
  const origin = data.origin || 'vector';
  const section = cleanSection(data.section);
  const chunkId = data.chunkId == null ? '' : String(data.chunkId);
  const row = document.createElement('div');
  row.className = 'rag-source';
  row.dataset.index = index == null ? '' : String(index);
  row.dataset.source = data.source || '';
  row.dataset.chunkId = chunkId;
  row.dataset.section = section;
  row.dataset.score = formatScore(data.score);
  row.dataset.origin = origin;
  if (data.title) row.title = String(data.title);
  row.innerHTML = `<span class="rag-source-index">[${index == null ? '?' : index}]</span>
    <span class="rag-source-title">${escapeHtml(data.source || data.title || '—')}</span>
    <span class="rag-source-section">· ${escapeHtml(section || '—')}</span>
    <span class="rag-source-chunk">· chunk ${escapeHtml(chunkId || '—')}</span>
    <span class="rag-source-score">· ${formatScore(data.score)}</span>`;
  const badge = document.createElement('span');
  badge.className = 'rag-badge rag-badge-' + origin;
  badge.textContent = originLabel(origin);
  row.appendChild(badge);
  box.appendChild(row);
}

/** Источник, который вернула модель: score/origin подставляются по chunkId. */
function appendEvidenceSourceRow(box, source, chunkIndex) {
  const data = source || {};
  const chunkId = data.chunkId == null ? '' : String(data.chunkId);
  const known = chunkId ? chunkIndex.get(chunkId) : null;
  const origin = (known && known.origin) || data.origin || '';
  const score = known && Number.isFinite(Number(known.score)) ? known.score : data.score;
  const index = data.index == null || data.index === 0
    ? (known ? known.index : (data.index || '')) : data.index;
  const section = cleanSection(data.section);
  const row = document.createElement('div');
  row.className = 'rag-source';
  row.dataset.index = index == null ? '' : String(index);
  row.dataset.source = data.source || '';
  row.dataset.chunkId = chunkId;
  row.dataset.section = section;
  row.dataset.score = formatScore(score);
  row.dataset.origin = origin;
  row.innerHTML = `<span class="rag-source-index">[${index || '?'}]</span>
    <span class="rag-source-title">${escapeHtml(data.source || '—')}</span>
    <span class="rag-source-section">· ${escapeHtml(section || '—')}</span>
    <span class="rag-source-chunk">· chunk ${escapeHtml(chunkId || '—')}</span>
    <span class="rag-source-score">· ${formatScore(score)}</span>`;
  if (origin) {
    const badge = document.createElement('span');
    badge.className = 'rag-badge rag-badge-' + origin;
    badge.textContent = originLabel(origin);
    row.appendChild(badge);
  }
  box.appendChild(row);
}

function appendCandidateRow(details, candidate, topK) {
  const score = candidateScore(candidate);
  const row = document.createElement('div');
  row.className = 'rag-candidate';
  row.dataset.chunkId = candidate.chunkId == null ? '' : candidate.chunkId;
  row.dataset.origin = candidate.origin || 'vector';
  row.dataset.status = candidate.status || '';
  row.dataset.score = formatScore(score);
  row.innerHTML = `<span class="rag-candidate-title">${escapeHtml(candidate.title || '—')}</span>
    <span class="rag-candidate-section">· ${escapeHtml(cleanSection(candidate.section) || '—')}</span>
    <span class="rag-candidate-score">· ${formatScore(score)}</span>
    <span class="rag-candidate-status">· ${candidateStatusLabel(candidate.status, topK)}</span>`;
  details.appendChild(row);
}

function attachSearchBlock(live, payload) {
  if (!live || !live.el || !live.text) return;
  const data = payload || {};
  const stats = data.stats || {};
  const chunks = data.chunks || [];
  const candidates = data.candidates || [];
  const topK = data.topK || 5;
  live.ragChunks = chunks;

  const box = document.createElement('div');
  box.className = 'rag-sources rag-search';

  const trace = document.createElement('div');
  trace.className = 'rag-trace';
  trace.dataset.mode = data.mode || '';
  trace.dataset.strategy = data.strategy || '';
  trace.dataset.vector = stats.vectorFound == null ? '' : String(stats.vectorFound);
  trace.dataset.passed = stats.vectorPassed == null ? '' : String(stats.vectorPassed);
  trace.dataset.dropped = stats.vectorDropped == null ? '' : String(stats.vectorDropped);
  trace.dataset.lexical = stats.lexicalFound == null ? '' : String(stats.lexicalFound);
  trace.dataset.fused = stats.fused == null ? '' : String(stats.fused);
  trace.dataset.context = stats.context == null ? '' : String(stats.context);
  const memoryOnly = data.memoryOnly === true;
  trace.dataset.memoryOnly = memoryOnly ? 'true' : '';
  if (memoryOnly) {
    // Пустой контекст, но ответ строится по памяти задачи: это не отказ.
    trace.setAttribute('data-testid', 'memory-only-trace');
    trace.textContent = 'фрагментов нет, ответ из памяти задачи';
  } else {
    trace.textContent = (!stats.context && data.mode !== 'vector')
      ? `порог ${formatScore(data.threshold)}: 0 из ${stats.vectorFound == null ? 0 : stats.vectorFound} → отказ`
      : ragTraceText(data);
  }
  box.appendChild(trace);

  // В режиме диалога старый блок «поисковый запрос» не рисуется: его роль
  // выполняет строка восстановления из rag_restore.
  if (data.mode === 'full' && !dialogueEnabled()) {
    const query = document.createElement('div');
    query.className = 'rag-query';
    query.textContent = data.rewriteChanged
      ? 'поисковый запрос: ' + (data.query || '')
      : 'запрос не изменён';
    if (data.rewriteError) query.title = data.rewriteError;
    box.appendChild(query);
  }

  const head = document.createElement('div');
  head.className = 'rag-sources-head';
  head.textContent = `Источники (${chunks.length})`;
  box.appendChild(head);

  if (!chunks.length) {
    const empty = document.createElement('div');
    empty.className = 'rag-source rag-empty muted';
    if (data.mode === 'vector') {
      empty.textContent = (stats.vectorDropped || 0) > 0
        ? 'в контекст не вошло ни одного фрагмента: бюджет промпта'
        : 'фрагментов нет';
    } else {
      empty.textContent = 'по порогу ничего не прошло';
    }
    box.appendChild(empty);
  }
  chunks.forEach((chunk, position) => appendSourceRow(box, chunk || {}, position + 1));

  const details = document.createElement('details');
  details.className = 'rag-candidates';
  const summary = document.createElement('summary');
  summary.textContent = `Кандидаты (${candidates.length})`;
  details.appendChild(summary);
  candidates.forEach(candidate => appendCandidateRow(details, candidate || {}, topK));
  box.appendChild(details);

  live.el.querySelector('.rag-search')?.remove();
  live.el.insertBefore(box, live.text);
  // rag_restore может прийти раньше rag_context: восстанавливаем блок сверки.
  if (live.ragRestore) attachRestore(live, live.ragRestore);
}

/* ---------------- День 25: строка восстановления и сверка поиска ---------------- */

function chunkTail(value) {
  const text = String(value == null ? '' : value);
  return text ? (text.length > 14 ? '…' + text.slice(-14) : text) : '—';
}

/** Ключ чанка для сравнения top-5: chunkId, иначе source+section. */
function topItemKey(item) {
  const data = item || {};
  const chunkId = data.chunkId == null ? '' : String(data.chunkId);
  if (chunkId) return chunkId;
  return String(data.source || '') + '|' + cleanSection(data.section);
}

/** Короткая метка чанка: source/section либо хвост chunkId. */
function topItemLabel(item) {
  const data = item || {};
  const source = data.source == null ? '' : String(data.source);
  const section = cleanSection(data.section);
  if (source || section) return [source, section].filter(Boolean).join(' · ');
  return chunkTail(data.chunkId);
}

function insertAfterSearchTrace(box, node) {
  const trace = box.querySelector('.rag-trace');
  if (trace) trace.insertAdjacentElement('afterend', node);
  else box.insertBefore(node, box.firstChild);
}

/** Строка «Вопрос: исходная фраза → восстановленный вопрос». */
function attachRestore(live, payload) {
  if (!live || !live.el || !dialogueEnabled()) return;
  const data = payload || {};
  const box = ensureSearchBox(live);
  box.querySelectorAll('.rag-restore-line').forEach(node => node.remove());

  const original = data.original == null ? '' : String(data.original);
  const restored = data.restored == null ? '' : String(data.restored);
  const error = String(data.error == null ? '' : data.error).trim();
  const changed = data.changed !== false;

  const line = document.createElement('div');
  line.className = 'rag-restore-line';
  line.dataset.changed = changed ? 'true' : 'false';
  const top = document.createElement('div');
  top.className = 'rag-restore-top';
  const label = document.createElement('span');
  label.className = 'rag-restore-label';
  label.textContent = 'Вопрос:';
  const originalEl = document.createElement('span');
  originalEl.className = 'rag-restore-original';
  originalEl.setAttribute('data-testid', 'restore-original');
  originalEl.textContent = original || '—';
  top.appendChild(label);
  top.appendChild(originalEl);

  const arrow = document.createElement('span');
  arrow.className = 'rag-restore-arrow';
  arrow.textContent = '→';
  const restoredEl = document.createElement('span');
  restoredEl.className = 'rag-restore-restored';
  restoredEl.setAttribute('data-testid', 'restore-restored');
  restoredEl.textContent = restored || original || '—';
  top.appendChild(arrow);
  top.appendChild(restoredEl);

  const badge = document.createElement('span');
  badge.setAttribute('data-testid', 'restore-badge');
  if (error) {
    // Ошибка восстановления: показываем исходную и подставленную фразы,
    // причину пишем вместо бейджа «восстановлен из истории».
    line.dataset.error = 'true';
    badge.className = 'rag-restore-error';
    badge.textContent = 'восстановление не удалось: ' + error;
    badge.title = error;
  } else {
    badge.className = 'rag-restore-badge ' + (changed ? 'changed' : 'complete');
    badge.textContent = changed ? 'восстановлен из истории' : 'уже полный';
  }
  top.appendChild(badge);
  line.appendChild(top);
  insertAfterSearchTrace(box, line);
  attachCompare(live, box, data);
}

/** Строка top-5 одного поиска с пометками «общий» / «только …». */
function compareRow(heading, items, otherKeys, side) {
  const row = document.createElement('div');
  row.className = 'rag-compare-row';
  row.setAttribute('data-testid', side === 'raw' ? 'compare-raw' : 'compare-restored');
  row.dataset.side = side;

  const head = document.createElement('div');
  head.className = 'rag-compare-head';
  head.textContent = heading;
  row.appendChild(head);

  if (!items.length) {
    const empty = document.createElement('div');
    empty.className = 'rag-compare-empty muted';
    empty.textContent = 'кандидатов нет';
    row.appendChild(empty);
    return row;
  }

  const list = document.createElement('ol');
  list.className = 'rag-compare-list';
  items.forEach((item, position) => {
    const data = item || {};
    const common = otherKeys.has(topItemKey(data));
    const markClass = common ? 'common' : (side === 'raw' ? 'raw-only' : 'restored-only');
    const markText = common
      ? 'общий'
      : (side === 'raw' ? 'только в исходной' : 'только после восстановления');
    const element = document.createElement('li');
    element.className = 'rag-compare-item';
    element.dataset.rank = data.rank == null ? String(position + 1) : String(data.rank);
    element.dataset.chunkId = data.chunkId == null ? '' : String(data.chunkId);
    element.dataset.chunk = data.chunkId == null ? '' : String(data.chunkId);
    element.dataset.source = data.source || '';
    element.dataset.section = cleanSection(data.section);
    element.dataset.common = common ? 'true' : 'false';
    element.title = topItemLabel(data);
    const label = document.createElement('span');
    label.className = 'rag-compare-label';
    label.textContent = topItemLabel(data);
    const mark = document.createElement('span');
    mark.className = 'rag-compare-mark ' + markClass;
    mark.setAttribute('data-testid', side === 'raw' ? 'compare-mark-raw' : 'compare-mark-restored');
    mark.dataset.mark = markClass;
    mark.textContent = markText;
    element.appendChild(label);
    element.appendChild(mark);
    list.appendChild(element);
  });
  row.appendChild(list);
  return row;
}

/** Компактный блок «Сверка поиска» по rag_restore. */
function attachCompare(live, box, data) {
  box.querySelectorAll('.rag-compare').forEach(node => node.remove());
  if (String(data.error == null ? '' : data.error).trim()) return;
  const changed = data.changed !== false;
  const rawTop = Array.isArray(data.rawTop) ? data.rawTop : [];
  const restoredTop = Array.isArray(data.restoredTop) ? data.restoredTop : [];

  const block = document.createElement('div');
  block.className = 'rag-compare';
  block.setAttribute('data-testid', 'compare-block');
  block.dataset.changed = changed ? 'true' : 'false';
  const title = document.createElement('div');
  title.className = 'rag-compare-title';
  title.textContent = 'Сверка поиска';
  block.appendChild(title);

  if (!changed) {
    const note = document.createElement('div');
    note.className = 'rag-compare-note muted';
    note.textContent = 'вопрос не менялся, сверка не требуется';
    block.appendChild(note);
  } else {
    const rawKeys = new Set(rawTop.map(topItemKey));
    const restoredKeys = new Set(restoredTop.map(topItemKey));
    block.appendChild(compareRow('Исходная фраза', rawTop, restoredKeys, 'raw'));
    block.appendChild(compareRow('Восстановленный вопрос', restoredTop, rawKeys, 'restored'));
  }

  const line = box.querySelector('.rag-restore-line');
  if (line) line.insertAdjacentElement('afterend', block);
  else box.appendChild(block);
}

/* ---------------- RAG: источники и цитаты из ответа модели ---------------- */

function ragChunkIndex(live) {
  const index = new Map();
  (live.ragChunks || []).forEach((chunk, position) => {
    if (!chunk) return;
    const id = chunk.chunkId == null ? '' : String(chunk.chunkId);
    if (!id) return;
    index.set(id, {
      index: position + 1,
      origin: chunk.origin || '',
      score: chunk.score
    });
  });
  return index;
}

function refusalReasonLabel(reason) {
  if (reason === 'threshold') return 'порог релевантности';
  if (reason === 'no-answer') return 'нет прямого ответа во фрагментах';
  return 'отказ';
}

function ensureSearchBox(live) {
  let box = live.el.querySelector('.rag-search');
  if (box) return box;
  box = document.createElement('div');
  box.className = 'rag-sources rag-search';
  const head = document.createElement('div');
  head.className = 'rag-sources-head';
  head.textContent = 'Источники (0)';
  box.appendChild(head);
  live.el.insertBefore(box, live.text);
  return box;
}

function clearSourceRows(box) {
  box.querySelectorAll('.rag-source, .rag-empty, .rag-parse-error, .rag-memory-source')
    .forEach(row => row.remove());
}

/** Источник из блока «Память задачи»: [M] память задачи · <ключ>, без chunk и score. */
function appendMemorySourceRow(box, source, index) {
  const data = source || {};
  const section = cleanSection(data.section);
  const row = document.createElement('div');
  row.className = 'rag-memory-source';
  row.dataset.source = data.source || 'память задачи';
  row.dataset.section = section;
  row.dataset.origin = 'memory';
  row.dataset.index = index == null ? '' : String(index);
  // Совместимость с чтением источников как .rag-source: chunk/score пустые.
  row.dataset.chunkId = '';
  row.dataset.score = '';
  const badge = document.createElement('span');
  badge.className = 'rag-memory-index';
  badge.textContent = '[M]';
  const title = document.createElement('span');
  title.className = 'rag-memory-title';
  title.textContent = 'память задачи';
  const sectionEl = document.createElement('span');
  sectionEl.className = 'rag-memory-section';
  sectionEl.textContent = '· ' + (section || '—');
  row.appendChild(badge);
  row.appendChild(title);
  row.appendChild(sectionEl);
  box.appendChild(row);
}

/** Все непустые источники ответа пришли из памяти задачи. */
function memoryOnlySources(evidence) {
  const sources = (evidence && evidence.sources) || [];
  return sources.length > 0
    && sources.every(source => source && source.origin === 'memory');
}

function attachEvidenceSources(live, box, payload) {
  const ctx = live.ragContext || {};
  const stats = ctx.stats || {};
  const sources = payload.refusal ? [] : (payload.sources || []);
  clearSourceRows(box);
  const head = box.querySelector('.rag-sources-head');
  if (head) head.textContent = `Источники (${sources.length})`;
  if (!sources.length) {
    const empty = document.createElement('div');
    empty.className = 'rag-empty muted';
    if (payload.refusal) {
      if (ctx.mode === 'vector' && (stats.vectorDropped || 0) > 0) {
        empty.textContent = 'в контекст не вошло ни одного фрагмента: бюджет промпта';
      } else if (payload.refusalReason === 'threshold'
                 || !(live.ragChunks || []).length) {
        empty.textContent = 'по порогу ничего не прошло';
      } else {
        empty.textContent = 'источники не указаны';
      }
    } else {
      empty.textContent = 'источники не указаны';
    }
    box.appendChild(empty);
    return;
  }
  const chunkIndex = ragChunkIndex(live);
  let memoryPosition = 0;
  sources.forEach(source => {
    if (source && source.origin === 'memory') {
      memoryPosition += 1;
      appendMemorySourceRow(box, source, memoryPosition);
    } else {
      appendEvidenceSourceRow(box, source, chunkIndex);
    }
  });
}

function attachParseError(box, evidence) {
  if (!evidence.parseError) return;
  const note = document.createElement('div');
  note.className = 'rag-parse-error muted';
  note.textContent = 'ответ разобран не полностью: ' + evidence.parseError;
  box.appendChild(note);
}

function attachRefusal(live, evidence) {
  const reason = String(evidence.refusalReason || '');
  const refusal = document.createElement('div');
  refusal.className = 'rag-refusal';
  refusal.dataset.refusal = 'true';
  refusal.dataset.reason = reason;
  // Полный текст отказа уже в .bubble из final: здесь только причина и пометка.
  const note = reason === 'threshold' ? 'источники не использованы' : 'ответ не сформирован';
  refusal.innerHTML = `<span class="rag-refusal-reason">${escapeHtml(refusalReasonLabel(reason))}</span>
    <span class="rag-refusal-text">${escapeHtml(note)}</span>`;
  live.el.insertBefore(refusal, live.time);
}

function attachCitations(live, evidence) {
  const quotes = evidence.quotes || [];
  const total = quotes.length;
  const verified = Number(evidence.verifiedCount) || 0;
  const unverified = evidence.unverifiedCount == null
    ? Math.max(0, total - verified) : Number(evidence.unverifiedCount) || 0;

  const box = document.createElement('div');
  box.className = 'rag-citations';
  box.dataset.total = String(total);
  box.dataset.verified = String(verified);
  box.dataset.unverified = String(unverified);

  const head = document.createElement('div');
  head.className = 'rag-citations-head';
  head.textContent = `Цитаты (${total})`;
  box.appendChild(head);

  if (!quotes.length) {
    const empty = document.createElement('div');
    empty.className = 'rag-empty muted';
    empty.textContent = 'цитаты не найдены';
    box.appendChild(empty);
  } else {
    quotes.forEach((quote, position) => {
      const data = quote || {};
      const sourceIndex = data.sourceIndex == null ? 0 : Number(data.sourceIndex);
      const number = sourceIndex > 0 ? sourceIndex : (data.index || position + 1);
      const row = document.createElement('div');
      row.className = 'rag-quote';
      row.dataset.index = data.index == null ? String(position + 1) : String(data.index);
      row.dataset.verified = data.verified ? 'true' : 'false';
      row.dataset.sourceIndex = String(sourceIndex || '');
      row.dataset.source = data.source || '';
      row.dataset.chunkId = data.chunkId == null ? '' : String(data.chunkId);
      row.dataset.reason = data.reason || '';
      row.innerHTML = `<span class="rag-quote-text"><span class="rag-quote-index">[${number}]</span>
        «${escapeHtml(data.text || '')}»</span>
        <span class="rag-quote-badge ${data.verified ? 'ok' : 'bad'}">${data.verified
          ? 'подтверждена' : 'не найдена в источнике'}</span>`;
      if (!data.verified && data.reason) row.title = data.reason;
      box.appendChild(row);
    });

    const summary = document.createElement('div');
    summary.className = 'rag-citations-summary';
    summary.textContent = `Подтверждено ${verified} из ${total}`;
    box.appendChild(summary);
  }
  live.el.insertBefore(box, live.time);
}

/** Ответ построен по памяти задачи: цитаты из фрагментов не требуются. */
function attachMemoryAnswer(live) {
  const box = document.createElement('div');
  box.className = 'rag-memory-answer';
  box.setAttribute('data-testid', 'memory-answer');
  box.textContent = 'ответ из памяти задачи, цитаты не требуются';
  live.el.insertBefore(box, live.time);
}

/**
 * Показывает evidence: обязательные источники модели, цитаты со статусами или
 * детерминированный отказ. Повторное событие заменяет блоки, а не дублирует.
 */
function attachEvidence(live, payload) {
  if (!live || !live.el || !live.text) return;
  const evidence = payload || {};
  live.ragEvidence = evidence;
  const box = ensureSearchBox(live);
  live.el.querySelectorAll('.rag-citations, .rag-refusal, .rag-memory-answer')
    .forEach(node => node.remove());
  attachEvidenceSources(live, box, evidence);
  if (evidence.refusal) {
    attachRefusal(live, evidence);
    return;
  }
  attachParseError(box, evidence);
  const quotes = evidence.quotes || [];
  if (!quotes.length && memoryOnlySources(evidence)) {
    // Все утверждения из памяти задачи: вместо пустого блока цитат — строка.
    attachMemoryAnswer(live);
    return;
  }
  attachCitations(live, evidence);
}

/* ---------------- send ---------------- */

function handleSse(block, onEvent) {
  let name = 'message';
  const data = [];
  block.split('\n').forEach(line => {
    if (line.startsWith('event:')) name = line.slice(6).trim();
    else if (line.startsWith('data:')) data.push(line.slice(5).trim());
  });
  if (!data.length) return;
  let payload = {};
  try { payload = JSON.parse(data.join('\n')); } catch (e) { return; }
  onEvent(name, payload);
}

/** Отмечает сбой хода для цикла Дня 29; вне режима ничего не делает. */
function markDay29Error(message) {
  if (!state.optimization.active) return;
  state.day29Error = true;
  if (message) state.optimization.error = String(message);
}

/** Отмечает сбой хода для цикла Дня 30; вне режима ничего не делает. */
function markHybridError(message) {
  if (!state.hybrid.active && !state.hybrid.running) return;
  state.hybridError = true;
  if (message) state.hybrid.error = String(message);
}

async function sendMessage(contentOverride) {
  if (state.streaming) return;
  if (state.current && !isCompatible(state.current)) return;
  const input = $('message-input');
  if (contentOverride != null) input.value = String(contentOverride);
  const content = input.value.trim();
  if (!content) return;
  if (!state.current) await createSession();
  if (!state.current) return;

  // В режиме оптимизации поиск и нарезку задаёт backend (rag: true), а
  // вопросы берутся только из плана прогона.
  const useRag = state.optimization.active || dialogueEnabled()
    || !!$('rag-toggle')?.checked;
  const ragMode = $('rag-mode')?.value || 'full';
  const ragStrategy = $('rag-index')?.value || 'structural';
  state.streaming = true;
  state.cancelRequested = false;
  state.phaseLoading = false;
  state.llmPhase = null;
  state.requestId = crypto.randomUUID();
  state.requestSessionId = state.current.id;
  hideChatNotice();
  input.value = '';
  input.disabled = true;
  $('send-button').disabled = true;
  setStopVisible(true);
  if ($('rag-toggle')) $('rag-toggle').disabled = true;
  renderDialogueMode();
  closeModelMenu();
  renderModelPicker();
  startModelPolling();
  $('messages').querySelector('.welcome')?.remove();
  const userEl = userBubble(content);
  $('messages').appendChild(userEl);
  const live = createLiveAssistant();
  live.text.textContent = '…';
  live.placeholder = true;
  startActivity();
  scheduleScroll();

  let finalText = '';
  let errorText = '';
  let cancelled = false;

  try {
    const response = await fetch(`/api/sessions/${state.current.id}/messages`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ content, rag: useRag, ragMode, ragStrategy,
        requestId: state.requestId })
    });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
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
        handleSse(block, (kind, payload) => {
          handleEvent(kind, payload, live, {
            onFinal: (text) => { finalText = text; },
            onError: (text) => { errorText = text; markDay29Error(text); markHybridError(text); },
            onCancelled: () => {
              cancelled = true;
              markDay29Error('ответ отменён');
              markHybridError('ответ отменён');
            },
            onBusy: (text) => {
              // Модель занята: это не ошибка. Убираем пузыри и возвращаем текст.
              userEl.remove();
              live.el.remove();
              input.value = content;
              showChatNotice(text);
              errorText = text;
              markDay29Error(text);
              markHybridError(text);
            }
          });
        });
      }
    }
    if (finalText) live.text.textContent = finalText;
    else if (!cancelled && !errorText && !(live.text.textContent || '').trim()) {
      live.text.textContent = 'Пустой ответ';
    }
  } catch (e) {
    live.placeholder = false;
    live.text.classList.remove('streaming');
    hidePhaseLine(live);
    live.el.classList.add('message-error');
    markDay29Error('Ошибка соединения: ' + e.message);
    markHybridError('Ошибка соединения: ' + e.message);
    if ((live.text.textContent || '').trim()) {
      // Частичный ответ уже накоплен: оставляем его и показываем причину.
      messageReason(live, 'Ошибка соединения: ' + e.message);
    } else {
      live.text.textContent = 'Ошибка: ' + e.message;
    }
    finishActivity(true);
  } finally {
    // Страховка: даже при оборванном потоке каретка и строка фазы не висят.
    if (live && live.el) {
      live.placeholder = false;
      live.text.classList.remove('streaming');
      hidePhaseLine(live);
    }
    state.streaming = false;
    state.cancelRequested = false;
    state.requestId = null;
    state.requestSessionId = null;
    setStopVisible(false);
    stopModelPolling();
    // Состояние могло смениться переключением чата во время генерации.
    renderDialogueMode();
    renderRagStatus();
    syncComposerLock();
    if (dialogueEnabled()) void loadTaskMemory();
    input.focus();
    // Последний опрос после генерации: RAM и состояние модели.
    await refreshModelsLive();
    await loadSessions();
  }
}

function handleEvent(kind, payload, live, hooks) {
  if (kind === 'turn_started') {
    state.stats.turns += 1;
    updateSummary();
    pushFeed({ kind: 'turn', time: timeNow(), text: 'ход начат', meta: '' });
    $('context-warning').classList.add('hidden');
  } else if (kind === 'phase') {
    updatePhaseLine(live, payload);
  } else if (kind === 'model_delta') {
    appendAssistantText(live, payload.text);
  } else if (kind === 'reasoning') {
    appendActivity(payload.text || '');
  } else if (kind === 'tool_call') {
    toolCardElement(payload.id, payload.name, payload.arguments);
    // ответ модели должен оказаться ниже карточки инструмента
    $('messages').appendChild(live.el);
    pushFeed({
      kind: 'tool', time: timeNow(),
      text: payload.name, source: sourceOf(payload.name),
      meta: '…', startedAt: Date.now(), id: payload.id
    });
    markPending(payload.id, true);
  } else if (kind === 'tool_result') {
    const card = state.toolCards.get(payload.id);
    if (card) {
      card.querySelector('.tool-result').textContent =
        String(payload.content || '').replace(/\s+/g, ' ').slice(0, 180);
      card.querySelector('.tool-status').textContent = payload.error ? 'error' : 'ok';
      if (payload.error) card.classList.add('tool-error');
    }
    const entry = state.feed.find(item => item.id === payload.id);
    if (entry) {
      entry.meta = (Date.now() - entry.startedAt) + ' мс';
      entry.kind = payload.error ? 'error' : 'tool';
    }
    renderFeed();
    markPending(payload.id, false);
  } else if (kind === 'pipeline') {
    renderPipeline(payload);
  } else if (kind === 'usage') {
    state.stats.steps += 1;
    state.stats.prompt = payload.promptTokens || state.stats.prompt;
    state.stats.completion += payload.completionTokens || 0;
    state.stats.tps = payload.tokensPerSecond;
    state.stats.cached = payload.cachedTokens || 0;
    state.stats.cachePercent = payload.cacheHitPercent;
    // Метрики генерации есть только у провайдера, который их сообщил.
    if (payload.loadMs != null) {
      const loadMs = Number(payload.loadMs);
      if (Number.isFinite(loadMs)) state.stats.loadMs = loadMs;
    }
    if (payload.firstTokenMs != null) {
      const ttft = Number(payload.firstTokenMs);
      state.stats.ttftMs = ttft > 0 ? ttft : null;
    }
    if (payload.numCtx != null) {
      const numCtx = Number(payload.numCtx);
      state.stats.numCtx = numCtx > 0 ? numCtx : null;
    }
    updateSummary();
    renderMetrics();
    pushFeed({
      kind: 'muted', time: timeNow(),
      text: `модель · ${payload.promptTokens || 0} → ${payload.completionTokens || 0}`,
      meta: payload.tokensPerSecond ? Math.round(payload.tokensPerSecond) + ' т/с' : ''
    });
  } else if (kind === 'context_warning') {
    const warning = $('context-warning');
    warning.textContent = `Контекст ~${payload.estimatedTokens} при лимите ${payload.limit}`;
    warning.classList.remove('hidden');
    pushFeed({ kind: 'error', time: timeNow(), text: 'контекст близок к лимиту', meta: '' });
  } else if (kind === 'rag_context') {
    live.ragContext = payload;
    live.ragChunks = payload.chunks || [];
    attachSearchBlock(live, payload);
    const count = (payload.chunks || []).length;
    pushFeed({
      kind: 'muted', time: timeNow(),
      text: payload.memoryOnly === true
        ? 'RAG · фрагментов нет, ответ из памяти задачи'
        : `RAG · источников ${count}`,
      meta: ''
    });
    live.text.textContent = '…';
  } else if (kind === 'rag_restore') {
    live.ragRestore = payload;
    attachRestore(live, payload);
    const changed = payload && payload.changed !== false;
    pushFeed({
      kind: 'muted', time: timeNow(),
      text: payload && payload.error
        ? 'RAG · восстановление не удалось'
        : (changed ? 'RAG · сверка top-5' : 'RAG · вопрос не менялся'),
      meta: ''
    });
  } else if (kind === 'rag_evidence') {
    attachEvidence(live, payload);
    const count = (payload.quotes || []).length;
    pushFeed({
      kind: 'muted', time: timeNow(),
      text: payload.refusal ? 'RAG · отказ' : `RAG · цитат ${count}`,
      meta: payload.refusal ? (payload.refusalReason || '') : ''
    });
  } else if (kind === 'rag_error') {
    const message = String(payload.message || 'RAG-поиск не удался');
    hidePhaseLine(live);
    live.text.textContent = 'Ошибка RAG: '
      + (message.length > 400 ? message.slice(0, 400) + '…' : message);
    live.el.classList.add('message-error');
    finishActivity(true);
    hooks.onError(message);
    pushFeed({ kind: 'error', time: timeNow(), text: message, meta: '' });
  } else if (kind === 'hybrid_route') {
    attachRouteBadge(live, payload);
    state.hybrid.lastRoute = payload;
    if (payload && payload.offline === true) state.hybrid.offline = true;
    pushFeed({
      kind: 'muted', time: timeNow(),
      text: payload && payload.route === 'CLOUD' ? 'гибрид · облако' : 'гибрид · локально',
      meta: (payload && payload.reason) || ''
    });
  } else if (kind === 'final') {
    const evidence = live.ragEvidence;
    const content = payload.content || (evidence && evidence.answer) || '';
    live.text.textContent = content;
    live.placeholder = false;
    live.text.classList.remove('streaming');
    hidePhaseLine(live);
    live.time.textContent = messageTime();
    live.el.querySelectorAll('.message-model').forEach(node => node.remove());
    const badge = modelBadge(payload.model);
    if (badge) live.el.insertBefore(badge, live.time);
    finishActivity(false);
    hooks.onFinal(content);
    pushFeed({ kind: 'final', time: timeNow(), text: 'ответ готов', meta: '' });
    refreshMetrics();
    if (state.hybrid.active) void loadHybridStatus();
    if (dialogueEnabled()) void loadTaskMemory();
  } else if (kind === 'cancelled') {
    const reason = payload.reason === 'client' ? 'client' : 'user';
    const text = String(payload.content || '');
    live.placeholder = false;
    live.text.classList.remove('streaming');
    hidePhaseLine(live);
    if (text) live.text.textContent = text;
    if (!(live.text.textContent || '').trim()) {
      live.text.textContent = 'Ответ остановлен.';
    }
    live.el.querySelectorAll('.message-status').forEach(node => node.remove());
    const badge = messageStatusBadge(reason === 'user' ? 'CANCELLED_USER'
      : 'CANCELLED_CLIENT');
    if (badge) live.el.insertBefore(badge, live.time);
    finishActivity(false);
    if (hooks.onCancelled) hooks.onCancelled(text);
    pushFeed({ kind: 'muted', time: timeNow(), text: 'генерация остановлена',
      meta: reason === 'user' ? 'пользователь' : 'вкладка закрыта' });
  } else if (kind === 'agent_error' && payload.code === 'BUSY') {
    // Занято, а не ошибка: короткое уведомление над композером.
    const message = String(payload.message || 'Модель занята: идёт генерация.');
    if (hooks.onBusy) hooks.onBusy(message);
    finishActivity(false);
    pushFeed({ kind: 'muted', time: timeNow(), text: 'модель занята', meta: 'BUSY' });
    scheduleScroll();
    return;
  } else if (kind === 'agent_error') {
    const message = String(payload.message || '');
    const short = message.length > 400 ? message.slice(0, 400) + '…' : message;
    live.placeholder = false;
    live.text.classList.remove('streaming');
    hidePhaseLine(live);
    live.el.classList.add('message-error');
    if ((live.text.textContent || '').trim()) {
      // Текст сохраняется: причина уходит отдельной строкой под ним.
      messageReason(live, short || 'Ошибка модели');
    } else {
      live.text.textContent = short || 'Ошибка модели';
    }
    finishActivity(true);
    hooks.onError(message);
    pushFeed({ kind: 'error', time: timeNow(), text: payload.message,
      meta: payload.code || '' });
  }
  scheduleScroll();
}

function markPending(id, pending) {
  const card = state.toolCards.get(id);
  if (card && pending) card.querySelector('.tool-status').textContent = '…';
}

/* ---------------- планировщик ---------------- */

function clockTime(value) {
  return value ? new Date(value).toLocaleTimeString('ru-RU', {
    hour: '2-digit', minute: '2-digit', second: '2-digit'
  }) : '—';
}

function nextLabel(value) {
  if (!value) return 'запуск…';
  const left = Math.max(0, Math.round((new Date(value).getTime() - Date.now()) / 1000));
  return `через ${left} с`;
}

function parseDetail(run) {
  if (!run || !run.detailJson) return {};
  try {
    return JSON.parse(run.detailJson);
  } catch (e) {
    return {};
  }
}

async function loadSchedules() {
  try {
    state.schedules = await api('/api/schedules');
    renderSchedules();
  } catch (e) {
    $('schedule-state').textContent = 'нет связи';
  }
}

function renderSchedules() {
  const data = state.schedules;
  if (!data) return;
  $('schedule-state').textContent = data.enabled ? 'работает' : 'выключен';
  const tasks = data.tasks || [];
  $('schedule').classList.toggle('hidden', !data.enabled || tasks.length === 0);
  $('schedule-empty').classList.toggle('hidden', tasks.length > 0);
  const list = $('schedule-list');
  list.innerHTML = '';
  let latest = null;
  for (const task of tasks) {
    const last = task.lastRun ? parseDetail(task.lastRun) : {};
    const summary = task.lastSummary ? parseDetail(task.lastSummary) : null;
    const row = document.createElement('button');
    row.type = 'button';
    row.className = 'schedule-row';
    row.dataset.id = task.id;
    const failed = task.lastRun && task.lastRun.status === 'ERROR';
    row.innerHTML = `
      <span class="schedule-row-top">
        <span class="schedule-title">${escapeHtml(task.title || task.pairLabel || task.pair)}</span>
        <span class="schedule-next">${task.nextRunAt ? clockTime(task.nextRunAt) + ' · ' + nextLabel(task.nextRunAt) : 'запуск…'}</span>
      </span>
      <span class="schedule-meta">каждые ${task.collectIntervalSeconds} с · сборов ${task.collectCount} · сводок ${task.summaryCount}${task.errorCount ? ' · ошибок ' + task.errorCount : ''}</span>
      <span class="schedule-last ${failed ? 'error' : ''}">${escapeHtml(failed ? (last.error || 'ошибка запуска') : (summary && summary.text ? summary.text : 'сводки ещё нет'))}</span>`;
    row.addEventListener('click', () => openScheduleRuns(task.id));
    list.appendChild(row);
    if (task.lastSummary && (!latest || task.lastSummary.id > latest.lastSummary.id)) latest = task;
  }
  const line = $('schedule-summary');
  if (latest) {
    const summary = parseDetail(latest.lastSummary);
    line.textContent = summary.text || '';
  } else {
    line.textContent = tasks.length ? 'сводка появится по расписанию' : '';
  }
}

function openScheduleForm() {
  const defaults = (state.schedules && state.schedules.defaults) || {};
  $('schedule-title').value = '';
  $('schedule-pair').value = defaults.pair || 'ETHUSD';
  $('schedule-collect').value = defaults.collectSeconds || 30;
  $('schedule-summary-seconds').value = defaults.summarySeconds || 120;
  $('schedule-error').textContent = '';
  $('schedule-form-modal').classList.remove('hidden');
  $('schedule-title').focus();
}

async function saveSchedule() {
  const body = {
    title: $('schedule-title').value.trim(),
    pair: $('schedule-pair').value.trim(),
    collectIntervalSeconds: Number($('schedule-collect').value),
    summaryIntervalSeconds: Number($('schedule-summary-seconds').value)
  };
  try {
    await api('/api/schedules', { method: 'POST', body: JSON.stringify(body) });
    $('schedule-form-modal').classList.add('hidden');
    await loadSchedules();
  } catch (e) {
    $('schedule-error').textContent = e.message;
  }
}

async function openScheduleRuns(id) {
  state.scheduleOpenId = id;
  $('schedule-runs-modal').classList.remove('hidden');
  await refreshScheduleRuns();
  if (state.scheduleRefresh) clearInterval(state.scheduleRefresh);
  state.scheduleRefresh = setInterval(refreshScheduleRuns, 2000);
}

function closeScheduleRuns() {
  state.scheduleOpenId = null;
  $('schedule-runs-modal').classList.add('hidden');
  if (state.scheduleRefresh) {
    clearInterval(state.scheduleRefresh);
    state.scheduleRefresh = null;
  }
}

async function refreshScheduleRuns() {
  const id = state.scheduleOpenId;
  if (!id) return;
  let runs = [];
  try {
    runs = await api(`/api/schedules/${id}/runs?limit=20`);
  } catch (e) {
    runs = [];
  }
  const task = ((state.schedules && state.schedules.tasks) || []).find((item) => item.id === id);
  $('schedule-runs-title').textContent = task
    ? `Журнал · ${task.pairLabel || task.pair}` : 'Журнал планировщика';
  const box = $('schedule-run-rows');
  box.innerHTML = '';
  if (!runs.length) {
    box.textContent = 'запусков ещё нет';
    return;
  }
  for (const run of runs) {
    const detail = parseDetail(run);
    if (run.kind === 'SUMMARY' && detail.text) {
      const summary = document.createElement('div');
      summary.className = 'run-summary';
      summary.textContent = `${clockTime(run.finishedAt)} · ${detail.text}`;
      box.appendChild(summary);
      continue;
    }
    const row = document.createElement('div');
    row.className = 'run-row';
    const line = run.kind === 'COLLECT'
      ? `monitor · ${run.toolName} → save_quote · ${detail.last || '—'} · total ${detail.total == null ? '—' : detail.total}`
      : (detail.error || 'сводка');
    row.innerHTML = `<span>${clockTime(run.finishedAt)}</span>
      <span>${run.kind === 'COLLECT' ? 'сбор' : 'сводка'}</span>
      <span class="${run.status === 'OK' ? 'ok' : 'error'}">${run.status === 'OK' ? 'ok' : 'ошибка'}</span>
      <span class="run-detail">${escapeHtml(line)}</span>`;
    box.appendChild(row);
  }
}

async function deleteSchedule() {
  const id = state.scheduleOpenId;
  if (!id) return;
  try {
    await api(`/api/schedules/${id}`, { method: 'DELETE' });
    closeScheduleRuns();
    await loadSchedules();
  } catch (e) {
    $('schedule-runs-title').textContent = 'Не удалось удалить: ' + e.message;
  }
}

/* ---------------- boot ---------------- */

async function loadHealth() {
  try {
    const health = await api('/api/health');
    $('health-dot').className = 'dot ok';
    $('health-text').textContent = 'ok';
    void health;
  } catch (e) {
    $('health-dot').className = 'dot bad';
    $('health-text').textContent = 'нет связи';
  }
}

function bind() {
  $('new-chat').addEventListener('click', () => createSession());
  $('send-button').addEventListener('click', () => sendMessage());
  $('stop-button').addEventListener('click', () => {
    if (state.hybrid.running) {
      void stopHybrid();
      return;
    }
    if (state.optimization.active) {
      void stopOptimization();
      return;
    }
    void stopGeneration();
  });
  $('message-input').addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      sendMessage();
    }
  });
  $('model-picker').addEventListener('click', (event) => {
    event.stopPropagation();
    if ($('model-picker').disabled) return;
    if ($('model-menu').classList.contains('hidden')) openModelMenu();
    else closeModelMenu();
  });
  $('model-menu').addEventListener('click', (event) => {
    const option = event.target instanceof Element
      ? event.target.closest('.model-option') : null;
    if (!option || option.disabled) return;
    const model = option.dataset.model;
    if (!model) return;
    const activeId = state.models?.active?.id || state.config?.model;
    if (model === activeId) {
      closeModelMenu();
      return;
    }
    void switchModel(model);
  });
  document.addEventListener('click', (event) => {
    if (event.target instanceof Element && event.target.closest('.model-picker')) return;
    closeModelMenu();
  });
  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape') closeModelMenu();
  });
  $('activity-toggle').addEventListener('click', () => {
    $('activity').classList.toggle('open');
    const open = $('activity').classList.contains('open');
    $('activity-toggle').textContent = open ? '▾ Рассуждение' : '▸ Рассуждение';
    if (open) $('activity-text').scrollTop = $('activity-text').scrollHeight;
  });
  $('feed-mode').addEventListener('click', () => {
    state.feedMode = state.feedMode === 'tools' ? 'all' : 'tools';
    $('feed-mode').textContent = state.feedMode === 'tools' ? 'инструменты' : 'всё';
    renderFeed();
  });
  $('feed-request').addEventListener('click', openRequest);
  $('request-close').addEventListener('click', () => $('request-modal').classList.add('hidden'));
  $('request-modal').addEventListener('click', (event) => {
    if (event.target === $('request-modal')) $('request-modal').classList.add('hidden');
  });
  $('mcp-reconnect').addEventListener('click', async () => {
    if (!state.mcp?.servers?.length) return;
    const name = state.mcp.servers[0].name;
    await api(`/api/mcp/${name}/reconnect`, { method: 'POST' });
    await loadMcp();
  });
  $('schedule-add').addEventListener('click', openScheduleForm);
  $('schedule-form-close').addEventListener('click', () => $('schedule-form-modal').classList.add('hidden'));
  $('schedule-cancel').addEventListener('click', () => $('schedule-form-modal').classList.add('hidden'));
  $('schedule-save').addEventListener('click', saveSchedule);
  $('schedule-form-modal').addEventListener('click', (event) => {
    if (event.target === $('schedule-form-modal')) $('schedule-form-modal').classList.add('hidden');
  });
  $('schedule-runs-close').addEventListener('click', closeScheduleRuns);
  $('schedule-delete').addEventListener('click', deleteSchedule);
  $('schedule-runs-modal').addEventListener('click', (event) => {
    if (event.target === $('schedule-runs-modal')) closeScheduleRuns();
  });
  $('dialogue-toggle').addEventListener('change', () => {
    if ($('dialogue-toggle').checked) enableDialogueMode();
    else renderDialogueMode();
  });
  $('rag-toggle').addEventListener('change', () => {
    if ($('rag-toggle').checked && !(state.rag && state.rag.available)) {
      $('rag-toggle').checked = false;
    }
  });
  $('optimization-toggle').addEventListener('change', () => {
    if ($('optimization-toggle').checked) void startOptimization();
    else void stopOptimization();
  });
  $('hybrid-toggle').addEventListener('change', () => {
    if ($('hybrid-toggle').checked) void startHybrid();
    else void stopHybrid();
  });
  $('hybrid-offline').addEventListener('change', () => {
    void toggleHybridOffline();
  });
}

async function boot() {
  bind();
  try {
    state.config = await api('/api/config');
  } catch (e) {
    state.config = { mode: 'LOCAL', model: 'qwen3.5:9b-mlx', contextLimit: null };
  }
  renderConfig();
  updateSummary();
  await loadModels();
  await loadMcp();
  await loadSchedules();
  await loadPipelines();
  await loadSessions();
  await loadHealth();
  const compatible = state.sessions.find(isCompatible);
  if (compatible) {
    await openSession(compatible.id);
  } else {
    await createSession();
  }
  void loadRagStatus();
  await loadDay29Status();
  await loadHybridStatus();
  setInterval(loadHealth, 20000);
  setInterval(loadSchedules, 1000);
}

document.addEventListener('DOMContentLoaded', boot);
