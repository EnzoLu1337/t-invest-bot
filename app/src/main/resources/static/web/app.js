(function () {
  "use strict";

  var telegram = window.Telegram && window.Telegram.WebApp;
  var status = document.getElementById("status");
  var portfolio = document.getElementById("portfolio");
  var income = document.getElementById("income");
  var evaluation = document.getElementById("evaluation");
  var research = document.getElementById("research");
  var shadow = document.getElementById("shadow");
  var refresh = document.getElementById("refresh");

  if (telegram) {
    telegram.ready();
    telegram.expand();
  }

  function setStatus(message) {
    status.textContent = message;
  }

  function text(parent, tag, value, className) {
    var element = document.createElement(tag);
    element.textContent = value == null ? "—" : String(value);
    if (className) element.className = className;
    parent.appendChild(element);
    return element;
  }

  function money(value) {
    if (!value) return "—";
    return value.amount + " " + value.currency;
  }

  function snapshotMessage(takenAt) {
    if (!takenAt) return "Дата снимка неизвестна";
    var time = Date.parse(takenAt);
    if (!Number.isFinite(time)) return "Дата снимка неизвестна";
    var label = "Снимок: " + new Date(time).toLocaleString("ru-RU");
    return Date.now() - time > 24 * 60 * 60 * 1000 ? label + " · Снимок устарел" : label;
  }

  function render(data) {
    portfolio.replaceChildren();
    if (!data.accounts || data.accounts.length === 0) {
      var empty = document.createElement("p");
      empty.className = "empty muted";
      empty.textContent = "Сохранённых снимков портфеля пока нет.";
      portfolio.appendChild(empty);
      return;
    }

    data.accounts.forEach(function (account) {
      var card = document.createElement("article");
      card.className = "account";
      text(card, "h2", account.name || "Счёт");

      var summary = document.createElement("div");
      summary.className = "summary";
      text(summary, "span", "Стоимость");
      text(summary, "strong", money(account.total), "value");
      card.appendChild(summary);

      var snapshot = document.createElement("div");
      snapshot.className = "muted";
      text(snapshot, "span", snapshotMessage(account.takenAt));
      card.appendChild(snapshot);

      if (!account.total || !account.cash) {
        var incomplete = document.createElement("div");
        incomplete.className = "muted";
        text(incomplete, "span", "Данные неполные: стоимость или денежные остатки не сохранены.");
        card.appendChild(incomplete);
      }

      var cash = document.createElement("div");
      cash.className = "muted";
      text(cash, "span", "Денежные средства: " + money(account.cash));
      card.appendChild(cash);

      (account.positions || []).forEach(function (position) {
        var row = document.createElement("div");
        row.className = "position";
        var head = document.createElement("div");
        head.className = "position-head";
        text(head, "span", position.ticker || position.name || "Позиция");
        text(head, "span", money(position.marketValue), "value");
        row.appendChild(head);
        var meta = document.createElement("div");
        meta.className = "position-meta muted";
        text(meta, "span", "Количество: " + (position.quantity || "—"));
        text(meta, "span", position.name || "");
        row.appendChild(meta);
        card.appendChild(row);
      });
      portfolio.appendChild(card);
    });
  }

  function renderIncome(data) {
    income.replaceChildren();
    text(income, "h2", "Доходы");
    text(income, "p", "Период: " + data.from + " — " + data.through, "muted");
    if (!data.accounts || data.accounts.length === 0) {
      text(income, "p", "Нет сохранённых доходных данных.", "muted");
      return;
    }
    data.accounts.forEach(function (account) {
      var card = document.createElement("article");
      card.className = "account";
      text(card, "h3", account.name || "Счёт");
      if (!account.complete) text(card, "p", "Данные за период неполные.", "muted");
      (account.currencies || []).forEach(function (currency) {
        text(card, "p", currency.currency + " · выплаты " + currency.dividends + " + " + currency.coupons +
          " · налоги " + currency.taxes + " · комиссии " + currency.fees);
        text(card, "p", "Сделки " + (currency.realized || "—") + " · переоценка " +
          (currency.unrealized || "—") + " · итог " + (currency.total || "—"), "muted");
      });
      income.appendChild(card);
    });
  }

  function renderEvaluation(data) {
    evaluation.replaceChildren();
    text(evaluation, "h2", "Качество рекомендаций");
    text(evaluation, "p", "Период: " + data.from + " — " + data.through, "muted");
    text(evaluation, "p", "Выпусков: " + data.total + " · оценено: " + data.ready +
      " · ожидают горизонта: " + data.pending);
    text(evaluation, "p", "Недостаточно данных: " + data.insufficientData +
      " · достигнут триггер: " + data.triggered, "muted");
    if (data.shadowOrders && data.shadowOrders.orders > 0) {
      text(evaluation, "p", "Sandbox shadow orders: " + data.shadowOrders.orders +
        " · filled: " + data.shadowOrders.filled + " · partial: " + data.shadowOrders.partial, "muted");
    }
  }

  function renderResearch(data) {
    research.replaceChildren();
    text(research, "h2", "Новости MOEX");
    if (data.partial) text(research, "p", "Лента загружена частично.", "muted");
    if (!data.items || data.items.length === 0) {
      text(research, "p", "Сохранённых заголовков нет.", "muted");
      return;
    }
    data.items.forEach(function (item) {
      var row = document.createElement("article");
      row.className = "research-item";
      text(row, "h3", item.title || "Без заголовка");
      var published = Date.parse(item.publishedAt);
      text(row, "p", Number.isFinite(published) ? new Date(published).toLocaleString("ru-RU") : "Дата неизвестна", "muted");
      research.appendChild(row);
    });
  }

  function renderShadow(data) {
    shadow.replaceChildren();
    text(shadow, "h2", "Sandbox");
    text(shadow, "p", "Период: " + data.from + " — " + data.through, "muted");
    if (!data.enabled) {
      text(shadow, "p", "Sandbox-исполнитель отключён. Включение выполняется только серверной настройкой.", "muted");
      return;
    }
    text(shadow, "p", "Активных счетов: " + data.activeAccounts +
      " · автоматическая торговля: " + (data.automaticEnabled ? "включена" : "выключена"));
    var execution = data.execution || {};
    text(shadow, "p", "Заявки: " + (execution.orders || 0) +
      " · планируются: " + (execution.planned || 0) +
      " · исполнены: " + (execution.filled || 0) +
      " · частично: " + (execution.partial || 0), "muted");
    text(shadow, "p", "Отклонены: " + (execution.rejected || 0) +
      " · неизвестны: " + (execution.unknown || 0), "muted");

    var actions = document.createElement("div");
    actions.className = "actions";
    var shadowImport = document.createElement("button");
    shadowImport.id = "shadow-import";
    shadowImport.type = "button";
    shadowImport.textContent = "Импортировать счета";
    var shadowReconcile = document.createElement("button");
    shadowReconcile.id = "shadow-reconcile";
    shadowReconcile.type = "button";
    shadowReconcile.textContent = "Сверить заявки";
    actions.appendChild(shadowImport);
    actions.appendChild(shadowReconcile);
    shadow.appendChild(actions);
    shadowImport.addEventListener("click", function () { runShadowAction("/api/web/shadow/import"); });
    shadowReconcile.addEventListener("click", function () { runShadowAction("/api/web/shadow/reconcile"); });
  }

  if (!telegram || !telegram.initData) {
    setStatus("Откройте приложение из Telegram для авторизации.");
    return;
  }

  function load(path) {
    return fetch(path, {
      method: "GET",
      headers: { "X-Telegram-Init-Data": telegram.initData },
      credentials: "same-origin",
    }).then(function (response) {
      if (!response.ok) throw new Error("request failed");
      return response.json();
    });
  }

  function runShadowAction(path) {
    refresh.disabled = true;
    setStatus("Выполняется sandbox-операция…");
    fetch(path, {
      method: "POST",
      headers: { "X-Telegram-Init-Data": telegram.initData },
      credentials: "same-origin",
    }).then(function (response) {
      if (!response.ok) throw new Error("request failed");
      return response.json();
    }).then(function (data) {
      setStatus(data.message || "Sandbox-операция завершена.");
      return loadAll();
    }).catch(function () {
      setStatus("Не удалось выполнить sandbox-операцию.");
    }).finally(function () {
      refresh.disabled = false;
    });
  }

  function loadAll() {
    refresh.disabled = true;
    setStatus("Обновление сохранённого снимка…");
    Promise.all([load("/api/web/portfolio"), load("/api/web/income"), load("/api/web/evaluation"), load("/api/web/research"), load("/api/web/shadow")]).then(function (data) {
      render(data[0]);
      renderIncome(data[1]);
      renderEvaluation(data[2]);
      renderResearch(data[3]);
      renderShadow(data[4]);
      setStatus("Снимок обновлён: " + new Date().toLocaleString("ru-RU"));
    }).catch(function () {
      setStatus("Не удалось загрузить сохранённый снимок.");
    }).finally(function () {
      refresh.disabled = false;
    });
  }

  refresh.addEventListener("click", loadAll);
  loadAll();
})();
