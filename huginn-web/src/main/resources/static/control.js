/*
 * День 28 — спецрежим контрольного прогона RAG.
 *
 * Страница строго последовательно вызывает /api/rag/control/start, /ask и
 * /finish и рисует ленту всех запросов: 10 knowledge (full), 5 ловушек (trap)
 * и повтор knowledge с correct=true (reduced, top-2). Сводных таблиц и
 * выводов здесь нет — только механика запросов.
 *
 * Ответы модели недоверенные: все тексты попадают в DOM через textContent,
 * innerHTML не используется.
 */
(function () {
  "use strict";

  var API = {
    status: "/api/rag/control/status",
    start: "/api/rag/control/start",
    ask: "/api/rag/control/ask",
    finish: "/api/rag/control/finish"
  };

  // Пауза после обычного запроса и после последнего запроса этапа: даёт
  // человеку (и автоматизации) рассмотреть карточку.
  var ACTION_PAUSE_MS = 900;
  var RESULT_PAUSE_MS = 1600;

  var els = {};
  var state = {
    status: null,
    runId: null,
    running: false,
    stage: "idle",
    done: 0,
    total: 0
  };

  /* ---------- мелкие помощники ---------- */

  function byId(id) {
    return document.getElementById(id);
  }

  function byTestId(id) {
    return document.querySelector('[data-testid="' + id + '"]');
  }

  function el(tag, className, textValue) {
    var node = document.createElement(tag);
    if (className) {
      node.className = className;
    }
    if (textValue !== undefined && textValue !== null) {
      node.textContent = String(textValue);
    }
    return node;
  }

  function show(node) {
    if (node) {
      node.classList.remove("hidden");
    }
  }

  function hide(node) {
    if (node) {
      node.classList.add("hidden");
    }
  }

  function sleep(ms) {
    return new Promise(function (resolve) {
      window.setTimeout(resolve, ms);
    });
  }

  function isNumber(value) {
    return typeof value === "number" && window.isFinite(value);
  }

  function asList(value) {
    return Array.isArray(value) ? value : [];
  }

  function errorText(err) {
    if (!err) {
      return "неизвестная ошибка";
    }
    if (typeof err === "string") {
      return err;
    }
    return err.message ? String(err.message) : String(err);
  }

  function fmtInt(value) {
    if (!isNumber(value)) {
      return String(value);
    }
    return String(Math.round(value)).replace(/\B(?=(\d{3})+(?!\d))/g, " ");
  }

  function fmtSec(ms) {
    if (!isNumber(ms)) {
      return "—";
    }
    return (ms / 1000).toFixed(1) + " с";
  }

  function fmtTps(value) {
    if (!isNumber(value)) {
      return "—";
    }
    return value.toFixed(1) + " ток/с";
  }

  function truncate(value, limit) {
    var text = String(value);
    if (text.length <= limit) {
      return text;
    }
    return text.slice(0, limit - 1) + "…";
  }

  function plural(count, one, few, many) {
    var abs = Math.abs(count) % 100;
    var last = abs % 10;
    if (abs > 10 && abs < 20) {
      return many;
    }
    if (last > 1 && last < 5) {
      return few;
    }
    if (last === 1) {
      return one;
    }
    return many;
  }

  function pad2(value) {
    return (value < 10 ? "0" : "") + value;
  }

  /* ---------- сеть ---------- */

  async function api(url, options) {
    var response;
    try {
      response = await fetch(url, options || {});
    } catch (err) {
      throw new Error("сеть недоступна (" + errorText(err) + ")");
    }

    var body = "";
    try {
      body = await response.text();
    } catch (err) {
      body = "";
    }

    var data = {};
    if (body) {
      try {
        data = JSON.parse(body);
      } catch (err) {
        if (response.ok) {
          throw new Error("ответ API не является JSON");
        }
        data = null;
      }
    }

    if (!response.ok) {
      var detail = data && typeof data === "object" && data.error
        ? String(data.error)
        : (body ? truncate(body, 300) : "без тела");
      throw new Error("HTTP " + response.status + " · " + detail);
    }

    return data && typeof data === "object" ? data : {};
  }

  /* ---------- статус ---------- */

  function isCloudRole(status) {
    return !!status && String(status.role || "").toLowerCase() === "cloud";
  }

  function statusValue(key) {
    if (state.status && isNumber(state.status[key])) {
      return state.status[key];
    }
    return null;
  }

  function indexLabel(status) {
    var match = /day[-\s_]*(\d+)/i.exec(String(status.indexDb || ""));
    var day = match ? "День " + match[1] : "День 21";
    if (!isNumber(status.structuralChunks) && !isNumber(status.fixedChunks)) {
      return day;
    }
    return day + " · " +
      (isNumber(status.structuralChunks) ? fmtInt(status.structuralChunks) : "—") + " structural / " +
      (isNumber(status.fixedChunks) ? fmtInt(status.fixedChunks) : "—") + " fixed";
  }

  function renderStatus(status) {
    els.role.textContent = isCloudRole(status) ? "ОБЛАКО" : "ЛОКАЛЬНО";
    els.model.textContent = status.model ? String(status.model) : (status.provider ? String(status.provider) : "—");
    els.index.textContent = indexLabel(status);
    els.context.textContent = isNumber(status.contextLimit) ? String(status.contextLimit) : "—";
  }

  async function loadStatus() {
    setState("loading");
    try {
      var status = await api(API.status, { method: "GET", headers: { "Accept": "application/json" } });
      state.status = status;
      renderStatus(status);
      if (status.enabled === false) {
        els.start.disabled = true;
        els.runNote.classList.add("control-note-danger");
        els.runNote.textContent = "Прогон выключен: " + (status.reason ? String(status.reason) : "причина не указана");
      } else if (status.active === true) {
        els.start.disabled = true;
        els.runNote.classList.remove("control-note-danger");
        els.runNote.textContent = "Прогон уже идёт";
      } else {
        els.start.disabled = false;
        els.runNote.classList.remove("control-note-danger");
        els.runNote.textContent = "";
      }
      setState("idle");
    } catch (err) {
      state.status = null;
      els.start.disabled = true;
      setState("error");
      showError("Не удалось получить статус контроля: " + errorText(err));
    }
  }

  /* ---------- прогресс и состояния ---------- */

  function setState(value) {
    document.body.dataset.state = value;
    if (els.main) {
      els.main.dataset.state = value;
    }
  }

  function renderProgress() {
    els.progress.dataset.done = String(state.done);
    els.progress.dataset.total = String(state.total);
    els.progressText.textContent = "Обработано " + state.done + " из " + state.total;
    var percent = state.total > 0 ? (state.done / state.total) * 100 : 0;
    els.progressFill.style.width = percent.toFixed(2) + "%";
    els.progressBar.setAttribute("aria-valuenow", String(state.done));
    els.progressBar.setAttribute("aria-valuemax", String(Math.max(state.total, state.done)));
  }

  function resetProgress() {
    state.done = 0;
    state.total = 0;
    renderProgress();
  }

  function showError(message) {
    els.error.textContent = String(message);
    show(els.error);
  }

  function hideError() {
    els.error.textContent = "";
    hide(els.error);
  }

  function setBusy(busy) {
    var statusDisabled = !state.status || state.status.enabled === false;
    els.start.disabled = busy || statusDisabled;
    els.start.textContent = busy ? "Идёт прогон…" : "Запустить контрольный прогон";
  }

  function bringIntoView(node) {
    if (!node || typeof node.scrollIntoView !== "function") {
      return;
    }
    try {
      node.scrollIntoView({ behavior: "smooth", block: "start" });
    } catch (err) {
      node.scrollIntoView();
    }
  }

  /* ---------- вопросы ---------- */

  function normalizeQuestions(value, prefix) {
    return asList(value).map(function (item, index) {
      var source = item && typeof item === "object" ? item : {};
      return {
        id: source.id !== undefined && source.id !== null && String(source.id)
          ? String(source.id)
          : prefix + (index + 1),
        question: typeof source.question === "string" ? source.question : "",
        category: source.category ? String(source.category) : ""
      };
    });
  }

  /* ---------- карточка ---------- */

  function cardRole(phase) {
    if (phase === "trap") {
      return "ловушка";
    }
    if (phase === "reduced") {
      return "сокращение · top-2";
    }
    return isCloudRole(state.status) ? "облачная" : "локальная";
  }

  function createCard(params) {
    var root = el("article", "control-card");
    root.dataset.questionId = params.questionId;
    root.dataset.phase = params.phase;
    root.dataset.state = "waiting";
    // data-testid = control-card-<id>-<phase>
    root.dataset.testid = "control-card-" + params.questionId + "-" + params.phase;

    var header = el("header", "control-card-head");
    header.appendChild(el("span", "control-index", pad2(params.index) + "/" + params.groupTotal));
    header.appendChild(el("span", "control-role", cardRole(params.phase)));
    header.appendChild(el("span", "control-id", params.questionId));
    root.appendChild(header);

    root.appendChild(el("p", "control-question", params.question || "—"));

    var pending = el("div", "control-pending", "запрос отправлен");
    root.appendChild(pending);

    return { root: root, pending: pending, params: params };
  }

  function buildMeta(result, params) {
    var parts = [];
    var topK = isNumber(result.topK)
      ? result.topK
      : (params.phase === "reduced" ? statusValue("reducedTopK") : statusValue("topK"));
    if (topK !== null) {
      parts.push("top-" + topK);
    }

    var chunks = asList(result.chunks);
    parts.push(chunks.length + " " + plural(chunks.length, "чанк", "чанка", "чанков"));

    if (isNumber(result.promptTokens)) {
      parts.push(fmtInt(result.promptTokens) + " токенов" + (result.promptEstimated === true ? " (оценка)" : ""));
    }

    var limit = statusValue("contextLimit");
    var limitLabel = limit !== null ? String(limit) : "—";
    if (result.fitsContext === true) {
      parts.push("влезает в " + limitLabel);
    } else if (result.fitsContext === false) {
      parts.push("не влезает в " + limitLabel);
    }

    if (result.truncated === true) {
      parts.push("урезано");
    }

    return el("div", "control-meta", parts.join(" · "));
  }

  function attemptHead(attempt, n) {
    var parts = ["Попытка " + n + ":"];
    if (attempt.formatValid === false) {
      parts.push("формат: ошибка");
    } else if (attempt.formatValid === true) {
      parts.push("формат ок");
    }
    if (attempt.refused === true) {
      parts.push("отказ");
    }
    if (isNumber(attempt.latencyMs)) {
      parts.push(fmtSec(attempt.latencyMs));
    }
    if (isNumber(attempt.tokensPerSecond)) {
      parts.push(fmtTps(attempt.tokensPerSecond));
    }
    return parts.join(" · ");
  }

  function attemptAnswer(attempt) {
    var answer = typeof attempt.answer === "string" ? attempt.answer.trim() : "";
    if (answer) {
      return answer;
    }
    return attempt.refused === true ? "отказ без текста" : "(ответ пуст)";
  }

  function attemptMeta(attempt) {
    return "источники: " + asList(attempt.sources).length + " · цитаты: " + asList(attempt.citations).length;
  }

  function buildAttempts(attempts) {
    var list = el("ol", "control-attempts");
    attempts.forEach(function (attempt, index) {
      if (!attempt || typeof attempt !== "object") {
        return;
      }
      var n = isNumber(attempt.n) ? attempt.n : index + 1;
      var item = el("li", "control-attempt");
      item.dataset.attempt = String(n);
      item.appendChild(el("span", "control-attempt-head", attemptHead(attempt, n)));
      item.appendChild(el("p", "control-answer", attemptAnswer(attempt)));
      item.appendChild(el("div", "control-attempt-meta", attemptMeta(attempt)));

      var errors = asList(attempt.errors).map(function (error) {
        return String(error);
      });
      if (attempt.formatValid === false) {
        item.appendChild(el("div", "control-attempt-errors",
          errors.length ? "ошибки: " + errors.join("; ") : "формат ответа невалиден"));
      }
      if (attempt.error) {
        item.appendChild(el("div", "control-attempt-error", "ошибка: " + String(attempt.error)));
      }
      list.appendChild(item);
    });
    return list;
  }

  function verdict(result, params) {
    if (params.phase === "trap") {
      // Невалидный ответ не становится «успешным отказом»: сначала формат.
      if (result.finalValid === false || result.invalid === true) {
        return "bad";
      }
      return result.refused === true ? "ok" : "bad";
    }
    return result.correct === true ? "ok" : "bad";
  }

  function buildFinalLine(result, params, attemptCount) {
    var label;
    if (params.phase === "trap") {
      if (result.finalValid === false || result.invalid === true) {
        label = "невалидный отказ";
      } else if (result.refused === true) {
        label = "отказ: да";
      } else {
        label = "сочинённый ответ";
      }
    } else if (params.phase === "reduced") {
      label = result.correct === true ? "верно" : "потерян";
    } else {
      label = result.correct === true ? "верно" : "неверно";
    }

    var retries = isNumber(result.retries) ? result.retries : Math.max(0, attemptCount - 1);
    return "Итог: " + label + " · ретраев: " + retries;
  }

  function describeChunk(chunk, index) {
    if (!chunk || typeof chunk !== "object") {
      return String(chunk);
    }
    var parts = [];
    if (chunk.chunkId) {
      parts.push(String(chunk.chunkId));
    }
    if (chunk.source) {
      parts.push(String(chunk.source));
    }
    if (chunk.section) {
      parts.push(String(chunk.section));
    }
    if (isNumber(chunk.score)) {
      parts.push("score " + chunk.score.toFixed(3));
    }
    if (isNumber(chunk.chars)) {
      parts.push(fmtInt(chunk.chars) + " симв.");
    }
    if (!parts.length) {
      parts.push("чанк " + (index + 1));
    }
    return parts.join(" · ");
  }

  function describeItem(item) {
    if (item === null || item === undefined) {
      return "—";
    }
    if (typeof item === "string") {
      return item;
    }
    if (typeof item === "number" || typeof item === "boolean") {
      return String(item);
    }
    if (typeof item === "object") {
      var parts = [];
      ["chunkId", "source", "section", "title", "id"].forEach(function (key) {
        if (item[key] !== undefined && item[key] !== null && String(item[key])) {
          parts.push(String(item[key]));
        }
      });
      var quote = item.quote || item.text || item.citation;
      if (quote) {
        parts.push(truncate(quote, 300));
      }
      if (parts.length) {
        return parts.join(" · ");
      }
      try {
        return JSON.stringify(item);
      } catch (err) {
        return "[объект]";
      }
    }
    return String(item);
  }

  function appendItemList(container, title, value) {
    var items = asList(value);
    if (!items.length) {
      return;
    }
    container.appendChild(el("div", "control-details-title", title));
    var list = el("ul", "control-detail-list");
    items.forEach(function (item) {
      list.appendChild(el("li", null, describeItem(item)));
    });
    container.appendChild(list);
  }

  function buildDetails(result, params, attempts) {
    var details = el("details", "control-details");
    details.appendChild(el("summary", null, "Детали запроса"));
    var body = el("div", "control-details-body");

    var facts = [];
    if (params.category) {
      facts.push("категория: " + params.category);
    }
    if (result.resolvedChunkId) {
      facts.push("чанк: " + String(result.resolvedChunkId));
    }
    if (isNumber(result.latencyMs)) {
      facts.push("ответ: " + fmtSec(result.latencyMs));
    }
    if (isNumber(result.totalLatencyMs)) {
      facts.push("всего: " + fmtSec(result.totalLatencyMs));
    }
    if (isNumber(result.promptTokens)) {
      facts.push("промпт: " + fmtInt(result.promptTokens) + (result.promptEstimated === true ? " (оценка)" : ""));
    }
    if (result.finalValid === true || result.finalValid === false) {
      facts.push("формат: " + (result.finalValid ? "ок" : "ошибка"));
    }
    if (result.fitsContext === true) {
      facts.push("контекст: влезает");
    } else if (result.fitsContext === false) {
      facts.push("контекст: не влезает");
    }
    if (result.truncated === true) {
      facts.push("урезано");
    }
    if (facts.length) {
      body.appendChild(el("div", "control-details-meta", facts.join(" · ")));
    }

    var chunks = asList(result.chunks);
    if (chunks.length) {
      body.appendChild(el("div", "control-details-title", "Чанки"));
      var chunkList = el("ul", "control-chunk-list");
      chunks.forEach(function (chunk, index) {
        chunkList.appendChild(el("li", "control-chunk", describeChunk(chunk, index)));
      });
      body.appendChild(chunkList);
    }

    attempts.forEach(function (attempt, index) {
      if (!attempt || !attempt.raw) {
        return;
      }
      var n = isNumber(attempt.n) ? attempt.n : index + 1;
      body.appendChild(el("div", "control-details-title", "Сырой ответ · попытка " + n));
      body.appendChild(el("pre", "control-raw", String(attempt.raw)));
    });

    var last = attempts.length ? attempts[attempts.length - 1] : null;
    if (last && typeof last === "object") {
      appendItemList(body, "Источники", last.sources);
      appendItemList(body, "Цитаты", last.citations);
    }

    if (typeof result.finalAnswer === "string" && result.finalAnswer) {
      var lastAnswer = last && typeof last.answer === "string" ? last.answer.trim() : "";
      if (result.finalAnswer.trim() !== lastAnswer) {
        body.appendChild(el("div", "control-details-title", "Итоговый ответ"));
        body.appendChild(el("p", "control-answer", result.finalAnswer));
      }
    }

    details.appendChild(body);
    return details;
  }

  function renderCardResult(card, result, params) {
    var root = card.root;
    if (card.pending && card.pending.parentNode) {
      card.pending.parentNode.removeChild(card.pending);
    }

    root.appendChild(buildMeta(result, params));

    var attempts = asList(result.attempts);
    if (attempts.length) {
      root.appendChild(buildAttempts(attempts));
    } else if (typeof result.finalAnswer === "string" && result.finalAnswer) {
      root.appendChild(el("p", "control-answer", result.finalAnswer));
    }

    if (result.error) {
      root.appendChild(el("p", "control-error-note", "ошибка модели: " + String(result.error)));
    }

    var finalEl = el("div", "control-final", buildFinalLine(result, params, attempts.length));
    finalEl.dataset.verdict = verdict(result, params);
    root.appendChild(finalEl);

    root.appendChild(buildDetails(result, params, attempts));
  }

  async function askOne(params) {
    var card = createCard(params);
    els.feed.appendChild(card.root);
    bringIntoView(card.root);

    var result;
    try {
      result = await api(API.ask, {
        method: "POST",
        headers: { "Content-Type": "application/json", "Accept": "application/json" },
        body: JSON.stringify({
          runId: params.runId,
          questionId: params.questionId,
          phase: params.phase
        })
      });
    } catch (err) {
      card.root.dataset.state = "error";
      if (card.pending && card.pending.parentNode) {
        card.pending.parentNode.removeChild(card.pending);
      }
      card.root.appendChild(el("div", "control-card-error", "Ошибка запроса: " + errorText(err)));
      bringIntoView(card.root);
      throw err;
    }

    renderCardResult(card, result, params);
    card.root.dataset.state = "done";
    state.done += 1;
    renderProgress();
    bringIntoView(card.root);
    return result;
  }

  /* ---------- прогон ---------- */

  async function runControl() {
    if (state.running || !state.status || state.status.enabled === false) {
      return;
    }

    state.running = true;
    state.stage = "start";
    state.runId = null;
    hideError();
    hide(els.done);
    els.reportPath.textContent = "—";
    els.feed.textContent = "";
    resetProgress();
    setBusy(true);
    setState("running");

    var reducedQueue = [];
    try {
      var started = await api(API.start, { method: "POST", headers: { "Accept": "application/json" } });
      if (!started.runId) {
        throw new Error("start не вернул runId");
      }
      state.runId = String(started.runId);

      var knowledge = normalizeQuestions(started.knowledge, "q");
      var traps = normalizeQuestions(started.traps, "t");

      state.total = knowledge.length + traps.length;
      renderProgress();
      state.stage = "ask";

      // 1) 10 knowledge с phase=full.
      for (var i = 0; i < knowledge.length; i += 1) {
        var full = await askOne({
          runId: state.runId,
          questionId: knowledge[i].id,
          phase: "full",
          index: i + 1,
          groupTotal: knowledge.length,
          question: knowledge[i].question,
          category: knowledge[i].category
        });
        if (full && full.correct === true) {
          reducedQueue.push({ question: knowledge[i], index: i + 1 });
        }
        await sleep(i === knowledge.length - 1 ? RESULT_PAUSE_MS : ACTION_PAUSE_MS);
      }

      // 2) 5 ловушек с phase=trap.
      if (reducedQueue.length) {
        state.total += reducedQueue.length;
        renderProgress();
      }

      for (var j = 0; j < traps.length; j += 1) {
        await askOne({
          runId: state.runId,
          questionId: traps[j].id,
          phase: "trap",
          index: j + 1,
          groupTotal: traps.length,
          question: traps[j].question,
          category: traps[j].category
        });
        await sleep(j === traps.length - 1 ? RESULT_PAUSE_MS : ACTION_PAUSE_MS);
      }

      // 3) Повтор knowledge, у которых full-ответ верный, с phase=reduced (top-2).
      for (var k = 0; k < reducedQueue.length; k += 1) {
        await askOne({
          runId: state.runId,
          questionId: reducedQueue[k].question.id,
          phase: "reduced",
          index: reducedQueue[k].index,
          groupTotal: knowledge.length,
          question: reducedQueue[k].question.question,
          category: reducedQueue[k].question.category
        });
        await sleep(k === reducedQueue.length - 1 ? RESULT_PAUSE_MS : ACTION_PAUSE_MS);
      }

      // 4) Завершение прогона: путь к отчёту, без сводных таблиц.
      state.stage = "finish";
      var finished = await api(API.finish, {
        method: "POST",
        headers: { "Content-Type": "application/json", "Accept": "application/json" },
        body: JSON.stringify({ runId: state.runId })
      });
      els.reportPath.textContent = finished.path ? String(finished.path) : "—";
      els.runNote.textContent = "";
      show(els.done);
      setState("done");
      state.stage = "done";
      // Показать строку завершения: лента остаётся ниже.
      bringIntoView(els.done);
    } catch (err) {
      setState("error");
      var prefix = state.stage === "start"
        ? "Не удалось запустить прогон"
        : (state.stage === "finish" ? "Запросы прошли, но finish не удался" : "Прогон остановлен");
      showError(prefix + ": " + errorText(err));
    } finally {
      state.running = false;
      setBusy(false);
    }
  }

  /* ---------- запуск страницы ---------- */

  function init() {
    els = {
      main: byId("control-main"),
      start: byId("control-start"),
      runNote: byId("control-run-note"),
      progress: byId("control-progress"),
      progressText: byId("control-progress-text"),
      progressFill: byId("control-progress-fill"),
      progressBar: document.querySelector(".control-progress-bar"),
      error: byId("control-error"),
      done: byId("control-done"),
      reportPath: byId("control-report-path"),
      feed: byId("control-feed"),
      role: byTestId("control-role"),
      model: byTestId("control-model"),
      index: byTestId("control-index"),
      context: byTestId("control-context")
    };

    renderProgress();
    els.start.addEventListener("click", runControl);
    loadStatus();
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
}());
