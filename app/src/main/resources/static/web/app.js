(function () {
  "use strict";

  var telegram = window.Telegram && window.Telegram.WebApp;
  var status = document.getElementById("system-status");
  var statusText = document.getElementById("status-text");
  var refresh = document.getElementById("refresh");
  var tabButtons = document.querySelectorAll("[data-tab]");
  var panels = {
    portfolio: document.getElementById("portfolio"),
    market: document.getElementById("market"),
    calendar: document.getElementById("calendar"),
    ideas: document.getElementById("ideas"),
    review: document.getElementById("review"),
    assistant: document.getElementById("assistant"),
    digest: document.getElementById("digest"),
    income: document.getElementById("income"),
    evaluation: document.getElementById("evaluation"),
    research: document.getElementById("research"),
    shadow: document.getElementById("shadow"),
    status: document.getElementById("status"),
  };
  var tabs = Object.keys(panels);
  var portfolioView = { data: null, account: "all", instrument: "all", assetClass: "all", status: "all" };
  var ideasView = { category: "all", status: "all" };
  var incomeView = { from: "", through: "", view: "summary", page: 1, account: "all", instrument: "", assetClass: "all", status: "all" };
  var evaluationView = { issueDate: "", instrument: "all", action: "all", status: "all" };
  var shadowView = { instrument: "all", status: "all" };
  var parityEndpoints = ["/api/web/calendar", "/api/web/dividends", "/api/web/ideas", "/api/web/watch", "/api/web/position", "/api/web/assistant", "/api/web/why", "/api/web/cost", "/api/web/digest/latest", "/api/web/portfolio/details", "/api/web/portfolio/refresh", "/api/web/review/latest"];

  if (telegram) {
    telegram.ready();
    telegram.expand();
  }

  function text(parent, tag, value, className) {
    var element = document.createElement(tag);
    element.textContent = value == null ? "—" : String(value);
    if (className) element.className = className;
    parent.appendChild(element);
    return element;
  }

  function append(parent, tag, value, className) {
    return text(parent, tag, value, className);
  }

  function money(value) {
    if (!value || value.amount == null) return "—";
    var amount = formatAmount(value.amount);
    return amount + (value.currency ? " " + value.currency : "");
  }

  function formatAmount(value) {
    var amount = Number(String(value).replace(",", "."));
    if (!Number.isFinite(amount)) return String(value);
    return new Intl.NumberFormat("ru-RU", {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(amount);
  }

  function formatPercent(value) {
    if (value == null) return "—";
    var amount = Number(String(value).replace(",", "."));
    if (!Number.isFinite(amount)) return String(value);
    return new Intl.NumberFormat("ru-RU", {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(amount * 100) + "%";
  }

  function dateLabel(value) {
    if (!value) return "Дата неизвестна";
    var time = Date.parse(value);
    return Number.isFinite(time) ? new Date(time).toLocaleString("ru-RU") : "Дата неизвестна";
  }

  function snapshotInfo(takenAt) {
    if (!takenAt) return { label: "Снимок без даты", stale: true };
    var time = Date.parse(takenAt);
    if (!Number.isFinite(time)) return { label: "Дата снимка неизвестна", stale: true };
    var stale = Date.now() - time > 24 * 60 * 60 * 1000;
    return { label: "Снимок: " + new Date(time).toLocaleString("ru-RU") + (stale ? " · Снимок устарел" : ""), stale: stale };
  }

  function setStatus(message, tone) {
    statusText.textContent = message;
    status.classList.remove("is-error", "is-success");
    if (tone) status.classList.add("is-" + tone);
  }

  var busy = false;
  var trackingRefresh = false;
  function updateReloadButton() {
    refresh.disabled = busy || trackingRefresh;
    refresh.classList.toggle("is-loading", refresh.disabled);
  }

  function setBusy(value) {
    busy = value;
    updateReloadButton();
  }

  function activateTab(tab, updateHash) {
    if (tabs.indexOf(tab) === -1) tab = "portfolio";
    tabs.forEach(function (name) {
      var panel = panels[name];
      panel.classList.toggle("is-active", name === tab);
      tabButtons.forEach(function (button) {
        if (button.dataset.tab === name) button.setAttribute("aria-selected", name === tab ? "true" : "false");
      });
    });
    if (updateHash && window.location.hash !== "#" + tab) {
      window.history.replaceState(window.history.state, "", "#" + tab);
    }
  }

  tabButtons.forEach(function (button) {
    button.addEventListener("click", function (event) {
      event.preventDefault();
      activateTab(button.dataset.tab, true);
      window.scrollTo({ top: 0, behavior: "smooth" });
    });
  });
  window.addEventListener("hashchange", function () { activateTab(window.location.hash.slice(1), false); });
  activateTab(window.location.hash.slice(1), false);

  function sectionHeading(container, kicker, title, subtitle, period) {
    var heading = document.createElement("div");
    heading.className = "section-heading";
    var copy = document.createElement("div");
    text(copy, "div", kicker, "section-kicker");
    text(copy, "h2", title);
    if (subtitle) text(copy, "p", subtitle);
    heading.appendChild(copy);
    if (period) text(heading, "span", period, "period-pill");
    container.appendChild(heading);
  }

  function metricGrid(container, metrics, className) {
    var grid = document.createElement("div");
    grid.className = className || "metric-grid";
    metrics.forEach(function (metric) {
      var card = document.createElement("article");
      card.className = "metric-card";
      text(card, "div", metric.label, "metric-label");
      text(card, "div", metric.value, "metric-value");
      if (metric.note) text(card, "div", metric.note, "metric-note");
      grid.appendChild(card);
    });
    container.appendChild(grid);
  }

  function filterBar(container, title, fields) {
    var bar = document.createElement("div");
    bar.className = "filter-bar";
    text(bar, "div", title, "filter-title");
    fields.forEach(function (field) {
      var label = document.createElement("label");
      label.className = "filter-field";
      text(label, "span", field.label, "filter-label");
      var select = document.createElement("select");
      select.id = field.id;
      select.className = "filter-select";
      select.setAttribute("aria-label", field.label);
      (field.options || []).forEach(function (option) {
        var item = document.createElement("option");
        item.value = option.value;
        item.textContent = option.label;
        item.selected = option.value === field.value;
        select.appendChild(item);
      });
      select.addEventListener("change", function () { field.change(select.value); });
      label.appendChild(select);
      bar.appendChild(label);
    });
    container.appendChild(bar);
  }

  function filterOptions(values, emptyLabel) {
    return [{ value: "all", label: "Все" }].concat(Array.from(new Set(values)).sort().map(function (value) {
      return { value: value, label: value || emptyLabel || "Неизвестно" };
    }));
  }

  function chartCard(container, title, items, formatter) {
    var card = document.createElement("article");
    card.className = "chart-card";
    text(card, "h3", title, "card-title");
    if (!items || items.length === 0) {
      text(card, "p", "Нет данных для графика.", "muted");
      container.appendChild(card);
      return;
    }
    var max = Math.max.apply(null, items.map(function (item) { return Math.abs(Number(item.value)) || 0; })) || 1;
    var bars = document.createElement("div");
    bars.className = "chart-bars";
    items.forEach(function (item) {
      var column = document.createElement("div");
      column.className = "chart-column";
      var value = Number(item.value);
      var bar = document.createElement("div");
      bar.className = "chart-bar" + (value < 0 ? " is-negative" : "");
      bar.style.height = Math.max(5, Math.round(Math.abs(value) / max * 100)) + "%";
      bar.title = item.label + " · " + formatter(item.value);
      column.appendChild(bar);
      text(column, "strong", formatter(item.value), "chart-value");
      text(column, "span", item.label, "chart-label");
      bars.appendChild(column);
    });
    card.appendChild(bars);
    container.appendChild(card);
  }

  function emptyState(container, icon, title, message) {
    var card = document.createElement("div");
    card.className = "empty-state";
    text(card, "div", icon, "empty-icon");
    text(card, "h3", title);
    text(card, "p", message);
    container.appendChild(card);
  }

  function errorState(container, title) {
    var notice = document.createElement("div");
    notice.className = "notice is-error";
    text(notice, "strong", title);
    text(notice, "p", "Повторите обновление позже.");
    container.appendChild(notice);
  }

  function loadingState() {
    tabs.forEach(function (name) {
      panels[name].replaceChildren();
      var skeleton = document.createElement("div");
      skeleton.className = "skeleton";
      panels[name].appendChild(skeleton);
    });
  }

  function showInstrumentDetail(position, accountName) {
    var existing = panels.portfolio.querySelector(".instrument-detail");
    if (existing) existing.remove();
    var detail = document.createElement("article");
    detail.className = "card instrument-detail";
    var header = document.createElement("div");
    header.className = "card-header-row";
    text(header, "h3", "Подробнее об инструменте", "card-title");
    var close = document.createElement("button");
    close.className = "action-button secondary compact-button";
    close.type = "button";
    close.textContent = "Закрыть";
    close.addEventListener("click", function () { detail.remove(); });
    header.appendChild(close);
    detail.appendChild(header);
    var fields = [
      ["Инструмент", (position.ticker || "—") + (position.name ? " · " + position.name : "")],
      ["Счёт", accountName || "—"],
      ["Класс", position.assetClass || "Неизвестен"],
      ["Статус", position.status || "HELD"],
      ["Количество", position.quantity || "—"],
      ["Стоимость", money(position.marketValue)],
      ["НКД", position.accruedInterest ? money(position.accruedInterest) : "—"],
    ];
    fields.forEach(function (field) {
      var row = document.createElement("div");
      row.className = "detail-row";
      text(row, "span", field[0], "meta-label");
      text(row, "strong", field[1], "meta-value");
      detail.appendChild(row);
    });
    panels.portfolio.prepend(detail);
    detail.scrollIntoView({ behavior: "smooth", block: "start" });
  }

  function renderPortfolio(data) {
    portfolioView.data = data;
    var container = panels.portfolio;
    container.replaceChildren();
    var accounts = Array.isArray(data.accounts) ? data.accounts : [];
    sectionHeading(container, "СОХРАНЁННЫЕ ДАННЫЕ", "Портфель", "Стоимость и состав по последнему доступному снимку.");
    manualRefreshControl(container, "portfolio", "портфель");
    renderCheckControl(container);
    var lookup = document.createElement("article");
    lookup.className = "card";
    text(lookup, "h3", "Позиция инструмента", "card-title");
    text(lookup, "p", "Поиск выполняется по сохранённым снимкам. Новая синхронизация не запускается.", "card-subtitle");
    var lookupForm = document.createElement("form");
    lookupForm.className = "filter-bar";
    var codeInput = document.createElement("input");
    codeInput.className = "filter-select";
    codeInput.placeholder = "Тикер, например SBER";
    codeInput.maxLength = 32;
    codeInput.setAttribute("aria-label", "Тикер инструмента");
    var boardInput = document.createElement("input");
    boardInput.className = "filter-select";
    boardInput.placeholder = "Board, например TQBR";
    boardInput.maxLength = 16;
    boardInput.setAttribute("aria-label", "Board инструмента");
    var lookupButton = document.createElement("button");
    lookupButton.type = "submit";
    lookupButton.className = "action-button compact-button";
    lookupButton.textContent = "Найти";
    lookupForm.appendChild(codeInput); lookupForm.appendChild(boardInput); lookupForm.appendChild(lookupButton);
    var lookupResult = document.createElement("div");
    lookupResult.className = "position-lookup-result";
    lookupForm.addEventListener("submit", function (event) {
      event.preventDefault();
      var code = codeInput.value.trim();
      if (!code) { lookupResult.replaceChildren(); text(lookupResult, "p", "Укажите тикер.", "muted"); return; }
      lookupButton.disabled = true;
      load("/api/web/position?code=" + encodeURIComponent(code) + (boardInput.value.trim() ? "&board=" + encodeURIComponent(boardInput.value.trim()) : ""))
        .then(function (position) { renderPositionResult(lookupResult, position); })
        .catch(function () { lookupResult.replaceChildren(); text(lookupResult, "p", "Позицию не удалось загрузить.", "muted"); })
        .finally(function () { lookupButton.disabled = false; });
    });
    lookup.appendChild(lookupForm); lookup.appendChild(lookupResult); container.appendChild(lookup);
    if (accounts.length === 0) {
      emptyState(container, "▦", "Снимков пока нет", "Когда бот сохранит портфель, счета и позиции появятся здесь отдельными карточками.");
      return;
    }

    var allPositions = accounts.reduce(function (result, account) {
      return result.concat((account.positions || []).map(function (position) {
        return Object.assign({ accountName: account.name }, position);
      }));
    }, []);
    var accountNames = accounts.map(function (account) { return account.name; });
    var instruments = allPositions.map(function (position) { return position.ticker || position.name || "Неизвестно"; });
    var classes = allPositions.map(function (position) { return position.assetClass || "Неизвестен"; });
    var statuses = allPositions.map(function (position) { return position.status || "HELD"; });
    filterBar(container, "Фильтры портфеля", [
      { id: "account-filter", label: "Счёт", value: portfolioView.account, options: filterOptions(accountNames), change: function (value) { portfolioView.account = value; renderPortfolio(data); } },
      { id: "instrument-filter", label: "Инструмент", value: portfolioView.instrument, options: filterOptions(instruments), change: function (value) { portfolioView.instrument = value; renderPortfolio(data); } },
      { id: "class-filter", label: "Класс", value: portfolioView.assetClass, options: filterOptions(classes), change: function (value) { portfolioView.assetClass = value; renderPortfolio(data); } },
      { id: "status-filter", label: "Статус", value: portfolioView.status, options: filterOptions(statuses), change: function (value) { portfolioView.status = value; renderPortfolio(data); } },
    ]);
    accounts = accounts.map(function (account) {
      return Object.assign({}, account, { positions: (account.positions || []).filter(function (position) {
        var ticker = position.ticker || position.name || "Неизвестно";
        var assetClass = position.assetClass || "Неизвестен";
        var positionStatus = position.status || "HELD";
        return (portfolioView.account === "all" || account.name === portfolioView.account) &&
          (portfolioView.instrument === "all" || ticker === portfolioView.instrument) &&
          (portfolioView.assetClass === "all" || assetClass === portfolioView.assetClass) &&
          (portfolioView.status === "all" || positionStatus === portfolioView.status);
      }) });
    }).filter(function (account) { return portfolioView.account === "all" || account.name === portfolioView.account || account.positions.length > 0; });

    var positionsCount = accounts.reduce(function (sum, account) { return sum + (account.positions || []).length; }, 0);
    var staleCount = accounts.filter(function (account) { return snapshotInfo(account.takenAt).stale; }).length;
    metricGrid(container, [
      { label: "Счетов", value: accounts.length, note: "в сохранённом снимке" },
      { label: "Позиций", value: positionsCount, note: "по всем счетам" },
      { label: "Актуальность", value: staleCount ? "Есть устаревшие" : "Свежий снимок", note: staleCount ? staleCount + " счёт" : "данные до 24 часов" },
      { label: "Режим", value: "Только чтение", note: "операции не выполняются" },
    ]);

    var grid = document.createElement("div");
    grid.className = "account-grid";
    accounts.forEach(function (account) {
      var card = document.createElement("article");
      card.className = "account-card";
      var info = snapshotInfo(account.takenAt);
      var head = document.createElement("div");
      head.className = "account-header";
      text(head, "h3", account.name || "Счёт", "account-name");
      text(head, "span", info.stale ? "Устарел" : "Сохранён", info.stale ? "badge is-warning" : "badge");
      card.appendChild(head);

      var total = document.createElement("div");
      total.className = "account-total";
      text(total, "div", "Стоимость портфеля", "account-total-label");
      text(total, "div", money(account.total), "account-total-value");
      card.appendChild(total);

      var meta = document.createElement("div");
      meta.className = "account-meta";
      var cash = document.createElement("div");
      text(cash, "div", "Деньги", "meta-label");
      text(cash, "div", money(account.cash), "meta-value");
      meta.appendChild(cash);
      var count = document.createElement("div");
      text(count, "div", "Позиций", "meta-label");
      text(count, "div", (account.positions || []).length, "meta-value");
      meta.appendChild(count);
      card.appendChild(meta);
      text(card, "div", info.label, "snapshot");

      if (!account.total || !account.cash) {
        var incomplete = document.createElement("div");
        incomplete.className = "notice is-warning";
        text(incomplete, "strong", "Данные неполные");
        text(incomplete, "span", " Стоимость или денежные остатки не сохранены.");
        card.appendChild(incomplete);
      }

      var positions = account.positions || [];
      if (positions.length > 0) {
        var list = document.createElement("div");
        list.className = "positions";
        text(list, "div", "Позиции", "positions-title");
        positions.forEach(function (position) {
          var row = document.createElement("button");
          row.className = "position-row";
          row.type = "button";
          row.title = "Подробнее об инструменте";
          var main = document.createElement("div");
          main.className = "position-main";
          text(main, "div", position.ticker || position.name || "Позиция", "position-ticker");
          text(main, "div", position.name || ("Количество: " + (position.quantity || "—")), "position-name");
          row.appendChild(main);
          text(row, "div", money(position.marketValue), "position-value");
          row.addEventListener("click", function () { showInstrumentDetail(position, account.name); });
          list.appendChild(row);
        });
        card.appendChild(list);
      }
      grid.appendChild(card);
    });
    container.appendChild(grid);
    var hasPositionFilter = portfolioView.instrument !== "all" || portfolioView.assetClass !== "all" || portfolioView.status !== "all";
    var chartItems = accounts.filter(function (account) { return account.total || hasPositionFilter; }).map(function (account) {
      var value = hasPositionFilter ? (account.positions || []).reduce(function (sum, position) {
        return sum + (Number(position.marketValue && position.marketValue.amount) || 0);
      }, 0) : account.total.amount;
      return { label: account.name || "Счёт", value: value };
    });
    chartCard(container, "График стоимости", chartItems, formatAmount);
  }

  function renderCheckControl(container) {
    var card = document.createElement("article"); card.className = "card";
    text(card, "h3", "Проверка плана сделки", "card-title");
    text(card, "p", "Проверка использует политику и может обновить данные только после явного нажатия. Заявка не выставляется.", "card-subtitle");
    var form = document.createElement("form"); form.className = "filter-bar";
    var side = document.createElement("select"); side.className = "filter-select"; [["BUY", "Покупка"], ["SELL", "Продажа"]].forEach(function (item) { var option = document.createElement("option"); option.value = item[0]; option.textContent = item[1]; side.appendChild(option); });
    var ticker = document.createElement("input"); ticker.className = "filter-select"; ticker.placeholder = "Тикер"; ticker.maxLength = 64;
    var lots = document.createElement("input"); lots.className = "filter-select"; lots.type = "number"; lots.min = "1"; lots.max = "1000000"; lots.value = "1"; lots.placeholder = "Лоты";
    var price = document.createElement("input"); price.className = "filter-select"; price.inputMode = "decimal"; price.placeholder = "Цена, необязательно";
    var button = document.createElement("button"); button.type = "submit"; button.className = "action-button compact-button"; button.textContent = "Проверить";
    form.appendChild(side); form.appendChild(ticker); form.appendChild(lots); form.appendChild(price); form.appendChild(button);
    var result = document.createElement("div"); result.className = "position-lookup-result";
    form.addEventListener("submit", function (event) {
      event.preventDefault();
      if (!ticker.value.trim()) { result.replaceChildren(); text(result, "p", "Укажите тикер.", "muted"); return; }
      if (!window.confirm("Запустить проверку плана? Заявка выставлена не будет.")) return;
      button.disabled = true;
      fetch("/api/web/check", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ side: side.value, ticker: ticker.value.trim(), lots: lots.value, price: price.value.trim() || null }) })
        .then(function (response) { if (!response.ok) throw new Error("check failed"); return response.json(); })
        .then(function (data) {
          result.replaceChildren();
          text(result, "strong", (data.state || "—") + " · " + (data.message || ""));
          text(result, "p", (data.ticker || ticker.value) + " · " + (data.side || side.value) + " · лоты " + (data.allowedLots == null ? "—" : data.allowedLots) + "/" + (data.requestedLots == null ? lots.value : data.requestedLots) + (data.amountRub ? " · " + formatAmount(data.amountRub) + " RUB" : ""), "card-subtitle");
          if (data.policyStatus) text(result, "p", "Политика: " + data.policyStatus + (data.account ? " · счёт " + data.account : ""), "card-subtitle");
          if (data.constraints && data.constraints.length) text(result, "p", "Ограничения: " + data.constraints.join(" · "), "card-subtitle");
          text(result, "p", data.submitted ? "Заявка отправлена" : "Заявка не выставлялась.", "muted");
        }).catch(function () { result.replaceChildren(); text(result, "p", "Проверку не удалось выполнить.", "muted"); }).finally(function () { button.disabled = false; });
    });
    card.appendChild(form); card.appendChild(result); container.appendChild(card);
  }

  function renderPositionResult(container, data) {
    container.replaceChildren();
    var state = data && data.state ? data.state : "UNAVAILABLE";
    var card = document.createElement("div");
    card.className = "notice " + (state === "FRESH" ? "is-success" : "is-warning");
    text(card, "strong", (data.code || "Инструмент") + (data.board ? " · " + data.board : "") + " · " + state);
    if (data.message) text(card, "div", data.message);
    if (data.name) text(card, "div", data.name + " · " + (data.assetClass || "—") + (data.currency || ""));
    (data.holdings || []).forEach(function (holding) {
      var row = document.createElement("div"); row.className = "detail-row";
      text(row, "span", holding.account + " · " + dateLabel(holding.snapshotAt), "meta-label");
      text(row, "strong", "Количество " + (holding.quantity || "—") + " · " + money(holding.marketValue), "meta-value");
      card.appendChild(row);
      text(card, "div", "Цена " + money(holding.currentPrice) + " · средняя " + money(holding.averagePrice) + " · проверка " + (holding.consistency || "—"), "card-subtitle");
    });
    container.appendChild(card);
  }

  function renderMarket(data) {
    var panel = panels.market;
    panel.replaceChildren();
    sectionHeading(panel, "СОХРАНЁННЫЙ СНИМОК", "Рынок", "Индексы, курсы ЦБ и ключевая ставка без запуска синхронизации.", dateLabel(data.takenAt));
    manualRefreshControl(panel, "market", "рынок");
    if (data.warnings && data.warnings.length) {
      var warning = document.createElement("div"); warning.className = "notice is-warning";
      text(warning, "strong", data.state || "Данные неполные");
      data.warnings.forEach(function (item) { text(warning, "div", item); });
      panel.appendChild(warning);
    }
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "—", note: "Источник: сохранённые данные" },
      { label: "Индексы", value: (data.indices || []).length },
      { label: "Курсы ЦБ", value: (data.fx || []).length },
      { label: "Кривая ОФЗ", value: (data.curve || []).length, note: data.curveDate || "Нет даты" },
    ]);
    var grid = document.createElement("div"); grid.className = "account-grid";
    (data.indices || []).concat(data.exchangeCny ? [data.exchangeCny] : []).forEach(function (item) {
      var card = document.createElement("article"); card.className = "account-card";
      text(card, "h3", item.secid || item.market, "card-title");
      text(card, "p", (item.close || "—") + " · " + (item.dayChange == null ? "—" : formatPercent(item.dayChange)), "metric-value");
      text(card, "p", "Наблюдение: " + (item.date || "нет") + " · " + (item.freshness || "NO_DATA"), "muted");
      grid.appendChild(card);
    });
    if (grid.children.length) panel.appendChild(grid);
    var macro = document.createElement("div"); macro.className = "account-grid";
    if (data.keyRate) { var rate = document.createElement("article"); rate.className = "account-card"; text(rate, "h3", "Ключевая ставка", "card-title"); text(rate, "p", data.keyRate.percent + "%", "metric-value"); text(rate, "p", "На дату: " + (data.keyRate.asOf || "нет"), "muted"); macro.appendChild(rate); }
    (data.fx || []).forEach(function (item) { var card = document.createElement("article"); card.className = "account-card"; text(card, "h3", item.currency, "card-title"); text(card, "p", item.rubPerUnit, "metric-value"); text(card, "p", "На дату: " + item.date, "muted"); macro.appendChild(card); });
    if (macro.children.length) panel.appendChild(macro);
  }

  function renderParity(data, panel, title) {
    panel.replaceChildren();
    sectionHeading(panel, "READ-ONLY", title, "Раздел подключён к структурированному API и явно показывает доступность данных.");
    var state = data && data.state ? data.state : "UNAVAILABLE";
    metricGrid(panel, [{ label: "Состояние", value: state }, { label: "Данные", value: state === "FRESH" ? "Доступны" : "Нет сохранённого снимка" }]);
    var notice = document.createElement("div"); notice.className = "notice is-warning";
    text(notice, "strong", data && data.message ? data.message : "Раздел временно недоступен");
    panel.appendChild(notice);
  }

  var refreshGeneration = 0;
  var pendingRefresh = Object.create(null);

  function manualRefreshControl(container, kind, label) {
    var tracker = window.InvestRefresh;
    var bar = document.createElement("div"); bar.className = "filter-bar";
    var button = document.createElement("button"); button.type = "button"; button.className = "action-button secondary compact-button";
    var state = document.createElement("span"); state.className = "muted";
    state.setAttribute("role", "status");
    function resetLabel() {
      button.textContent = pendingRefresh[kind] ? "Проверить обновление · " + label : "Обновить " + label;
    }
    resetLabel();
    button.addEventListener("click", async function () {
      var pending = pendingRefresh[kind];
      if (!pending && !window.confirm("Запустить обновление: " + label + "?")) return;
      var generation = ++refreshGeneration;
      trackingRefresh = true;
      updateReloadButton();
      function current() { return generation === refreshGeneration; }
      async function start() {
        if (pending) return pending;
        var response = await fetch("/api/web/refresh/" + kind, { method: "POST",
          headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" });
        if (!response.ok) throw new Error("refresh failed");
        var job = await response.json();
        if (current() && job.kind === kind && tracker.pending(job)) pendingRefresh[kind] = job;
        return job;
      }
      button.disabled = true;
      state.textContent = pending ? "Проверка…" : "Запуск…";
      try {
        var job = await tracker.trackRefresh(kind, start, function () { return load("/api/web/refresh"); },
          function () { return new Promise(function (resolve) { window.setTimeout(resolve, 1000); }); }, current);
        if (!current()) { state.textContent = "Проверьте статус задачи"; return; }
        if (tracker.pending(job)) pendingRefresh[kind] = job;
        else delete pendingRefresh[kind];
        var message = tracker.describe(job);
        state.textContent = message;
        if (job.state === "SUCCESS" || job.state === "PARTIAL") {
          var loaded = await loadAll();
          if (!current()) return;
          if (!loaded) { setStatus(message + ". Снимок загружен не полностью", "error"); return; }
        }
        setStatus(label + " · " + message, job.state === "SUCCESS" ? "success" : tracker.pending(job) ? null : "error");
      } catch (_) {
        state.textContent = "Не удалось проверить обновление";
        if (current()) setStatus(state.textContent, "error");
      } finally {
        if (current()) {
          trackingRefresh = false;
          updateReloadButton();
        }
        resetLabel();
        button.disabled = false;
      }
    });
    bar.appendChild(button); bar.appendChild(state); container.appendChild(bar);
  }

  function renderBudget(data) {
    var panel = panels.assistant.querySelector(".assistant-budget");
    if (!panel) return;
    panel.replaceChildren();
    sectionHeading(panel, "ЗАПРОСЫ ИИ", "Помощник и расходы", "Лимит на сегодня по московскому времени.", data.state || "UNAVAILABLE");
    metricGrid(panel, [
      { label: "Запросов", value: data.requests == null ? "—" : data.requests, note: "в том числе ревью · " + (data.reviewRequests || 0) },
      { label: "Осталось", value: data.remaining == null ? "—" : data.remaining, note: "дневной лимит" },
      { label: "Известная стоимость", value: data.costUsd == null ? "Нет данных" : data.costUsd + " USD",
        note: data.estimated ? "По тарифу · " + data.estimated : null },
      { label: "Без цены", value: data.unpriced == null ? "—" : data.unpriced, note: "без результата · " + (data.pending || 0) },
    ]);
    if (data.message) text(panel, "p", data.message, "notice is-warning");
  }

  function renderAssistantCost(data) {
    var panel = panels.assistant;
    if (panel.querySelector(".assistant-budget")) { renderBudget(data); return; }
    panel.replaceChildren();
    var budget = document.createElement("div"); budget.className = "assistant-budget"; panel.appendChild(budget);
    renderBudget(data);
    var card = document.createElement("article"); card.className = "card";
    text(card, "h3", "Задать вопрос", "card-title");
    text(card, "p", "Помощник отвечает по сохранённым данным. Вопрос отправляется только по кнопке «Спросить».", "card-subtitle");
    var form = document.createElement("form"); form.className = "filter-bar";
    var input = document.createElement("textarea"); input.className = "filter-select"; input.rows = 3; input.maxLength = 1000; input.placeholder = "Например: что происходит с портфелем?"; input.setAttribute("aria-label", "Вопрос Assistant");
    var deepLabel = document.createElement("label"); deepLabel.className = "filter-field"; var deep = document.createElement("input"); deep.type = "checkbox"; deep.setAttribute("aria-label", "Пояснение ИИ"); deep.title = "Добавить отдельное пояснение ответа моделью"; text(deepLabel, "span", "Пояснение ИИ", "filter-label"); text(deepLabel, "small", "Дополнительное объяснение ответа моделью", "assistant-deep-help"); deepLabel.appendChild(deep);
    var button = document.createElement("button"); button.type = "submit"; button.className = "action-button compact-button"; button.textContent = "Спросить";
    var answer = document.createElement("div"); answer.className = "assistant-answer";
    form.appendChild(input); form.appendChild(deepLabel); form.appendChild(button); card.appendChild(form); card.appendChild(answer); panel.appendChild(card);
    form.addEventListener("submit", function (event) {
      event.preventDefault(); var question = input.value.trim(); if (!question) return;
      button.disabled = true; text(answer, "p", "Запрос выполняется…", "muted");
      fetch("/api/web/assistant", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ question: question, deep: deep.checked }) })
        .then(function (response) { if (!response.ok) throw new Error("request failed"); return response.json(); })
        .then(function (result) { answer.replaceChildren(); var box = document.createElement("div"); box.className = result.state === "FRESH" ? "notice is-success" : "notice is-warning"; text(box, "strong", result.state || "UNAVAILABLE"); text(box, "div", result.answer || result.message || "Ответ отсутствует"); answer.appendChild(box); })
        .catch(function () { answer.replaceChildren(); text(answer, "p", "Assistant недоступен.", "muted"); })
        .finally(function () { button.disabled = false; return reviewState.refresh(); });
    });
  }

  function renderDigest(data) {
    var panel = panels.digest;
    panel.replaceChildren();
    sectionHeading(panel, "СОХРАНЁННАЯ СВОДКА", "Последний digest", "История доставки из локального хранилища. Открытие страницы не отправляет digest.", data.date || "нет даты");
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "UNAVAILABLE" },
      { label: "Статус доставки", value: data.status || "—" },
      { label: "Частей", value: Array.isArray(data.parts) ? data.parts.length : 0 },
      { label: "Создан", value: data.generatedAt ? dateLabel(data.generatedAt) : "—" },
    ]);
    if (data.message) { var notice = document.createElement("div"); notice.className = "notice is-warning"; text(notice, "span", data.message); panel.appendChild(notice); }
    evaluation.renderWhyControl(panel, data.date);
    var parts = Array.isArray(data.parts) ? data.parts : [];
    if (!parts.length) { emptyState(panel, "≋", "Сводка недоступна", "Сохранённые части digest пока отсутствуют."); return; }
    parts.forEach(function (part) {
      var card = document.createElement("article"); card.className = "card";
      var head = document.createElement("div"); head.className = "card-header-row";
      text(head, "h3", "Часть " + part.ordinal, "card-title");
      text(head, "span", part.status || "—", part.status === "SENT" ? "badge" : "badge is-warning");
      card.appendChild(head); text(card, "pre", part.content || "", "digest-content"); panel.appendChild(card);
    });
  }

  function staleStatus() {
    var old = panels.status.querySelector(".status-stale");
    if (old) old.remove();
    var warning = document.createElement("p");
    warning.className = "notice is-warning status-stale";
    warning.textContent = "Статус устарел. Не удалось получить данные последнего ревью. Обновите снимок.";
    panels.status.prepend(warning);
  }

  var reviewState = window.ReviewState.createReviewState(load, renderReview, renderStatus, staleStatus, function (result) {
    var title = result.display && result.display.title || result.message || "Ревью недоступно";
    setStatus(title, result.status === "SUCCEEDED" ? "success" : "error");
  }, renderBudget);

  function reviewReceived(result) {
    if (!result.runId) {
      setStatus(result.display && result.display.reason || result.message || "Ревью недоступно", "error");
      return;
    }
    return reviewState.afterReview(result);
  }

  function renderReview(data) {
    var panel = panels.review;
    var display = data.display || {};
    panel.replaceChildren();
    var reviewCandidates = Array.isArray(data.candidates) ? data.candidates : [];
    var reviewEvidence = Array.isArray(data.evidence) ? data.evidence.slice() : [];
    reviewCandidates.forEach(function (candidate) {
      (candidate.evidence || []).forEach(function (evidence) { reviewEvidence.push(evidence); });
    });
    function appendReviewEvidence(card, ids) {
      var seen = {};
      var rows = ids.filter(function (id) {
        if (seen[id]) return false;
        seen[id] = true;
        return true;
      }).map(function (id) {
        return reviewEvidence.find(function (item) { return item.id === id; });
      }).filter(Boolean);
      if (!rows.length) return;
      var details = document.createElement("details"); details.className = "review-evidence";
      text(details, "summary", "Раскрыть доказательства");
      rows.forEach(function (item) {
        var label = [item.id, item.metric, item.coverage, item.date].filter(Boolean).join(" · ");
        text(details, "p", label, "card-copy");
      });
      card.appendChild(details);
    }
    sectionHeading(panel, "ПОРТФЕЛЬНОЕ РЕВЬЮ", "Проверки и рекомендации", "Свежий локальный снимок, структурированные рыночные факты и новые кандидаты. Заявки не отправляются.", display.title || data.message || "Ревью ещё не запускалось");
    var actions = document.createElement("div"); actions.className = "filter-bar";
    var news = document.createElement("label"); news.className = "filter-field"; text(news, "span", "Рынок и новости", "filter-label");
    var newsInput = document.createElement("input"); newsInput.type = "checkbox"; newsInput.checked = data.marketNewsEnabled !== false; news.appendChild(newsInput); actions.appendChild(news);
    var candidates = document.createElement("label"); candidates.className = "filter-field"; text(candidates, "span", "Новые кандидаты", "filter-label");
    var candidateInput = document.createElement("input"); candidateInput.type = "checkbox"; candidateInput.checked = data.candidatesRequested !== false; candidates.appendChild(candidateInput); actions.appendChild(candidates);
    var run = document.createElement("button"); run.type = "button"; run.className = "action-button compact-button"; run.textContent = "Запустить ревью"; actions.appendChild(run); panel.appendChild(actions);
    run.addEventListener("click", function () {
      run.disabled = true; setStatus("Ревью выполняется…");
      fetch("/api/web/review", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ news: newsInput.checked, candidates: candidateInput.checked, accounts: [] }) })
        .then(function (response) { if (!response.ok) throw new Error("review failed"); return response.json(); })
        .then(reviewReceived)
        .catch(function () { text(panel, "p", "Ревью не удалось запустить.", "muted"); setStatus("Ревью недоступно", "error"); })
        .finally(function () { run.disabled = false; });
    });
    if (data.runId != null) {
      metricGrid(panel, [
        { label: display.time || "Время ревью", value: display.title, note: "Попытка " + (data.attempt || 1) },
        { label: "Показатели рынка", value: display.coverage || "—" },
        { label: "Новые кандидаты", value: new Set(reviewCandidates.filter(function (c) {
          return !c.held;
        }).map(function (c) { return c.code; })).size },
        { label: "Решения", value: display.decisions || "Решений нет" },
      ]);
      if (display.transport) text(panel, "p", display.transport, "card-copy");
      if (display.news) text(panel, "p", display.news, "card-copy");
      if (display.selection) text(panel, "p", display.selection, "card-copy");
      if (display.policy) text(panel, "p", display.policy, "notice is-warning");
      (display.assessment || []).forEach(function (line) { text(panel, "p", line, "card-copy"); });
      if (display.reason) text(panel, "p", display.reason, "notice is-warning");
    }
    if ((data.gaps || []).length) text(panel, "h3", "Ограничения данных", "card-title");
    (data.gaps || []).forEach(function (gap) { var notice = document.createElement("div"); notice.className = "notice is-warning"; text(notice, "span", gap); panel.appendChild(notice); });
    if (data.status === "BLOCKED" && data.blockedReason === "VALIDATION_FAILED" && data.retryAvailable && data.runId) {
      var retry = document.createElement("button"); retry.type = "button"; retry.className = "action-button compact-button"; retry.textContent = "Повторить ревью";
      retry.addEventListener("click", function () {
        retry.disabled = true; setStatus("Повтор ревью выполняется…");
        fetch("/api/web/review/" + encodeURIComponent(data.runId) + "/retry", { method: "POST", headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" })
          .then(function (response) { if (!response.ok) throw new Error("retry failed"); return response.json(); })
          .then(reviewReceived)
          .catch(function () { setStatus("Повтор недоступен. Запустите новое ревью.", "error"); });
      });
      panel.appendChild(retry);
    }
    if (data.reminders && data.reminders.length) {
      text(panel, "h3", "Что проверить по облигациям", "card-title");
      data.reminders.forEach(function (item) { text(panel, "p", item, "card-copy"); });
    }
    if (data.status === "SUCCEEDED" && data.analysis) {
      var analysis = data.analysis;
      function analysisSection(title, points) {
        if (!Array.isArray(points) || !points.length) return;
        var card = document.createElement("article"); card.className = "card";
        text(card, "h3", title, "card-title");
        points.forEach(function (point) { text(card, "p", point.text, "card-copy"); });
        appendReviewEvidence(card, points.flatMap(function (point) { return point.evidence || []; }));
        panel.appendChild(card);
      }
      analysisSection("Выводы", analysis.headline);
      analysisSection("Изменения", analysis.changes);
      (analysis.watch || []).forEach(function (entry) {
        var item = reviewCandidates.find(function (c) { return c.instrumentRef === entry.instrumentRef; });
        var card = document.createElement("article"); card.className = "card";
        text(card, "h3", "На что смотреть" + (item && item.code ? " · " + item.code : ""), "card-title");
        text(card, "p", entry.reason.text, "card-copy");
        text(card, "p", "Контраргумент — " + entry.counterArgument.text, "card-copy");
        text(card, "p", "Что проверить — " + entry.uncertainty.text, "card-copy");
        appendReviewEvidence(card, [entry.reason, entry.counterArgument, entry.uncertainty].flatMap(function (point) {
          return point.evidence || [];
        }));
        panel.appendChild(card);
      });
      if (!(data.decisions || []).length) text(panel, "p", "ИИ не предложил отдельных действий по портфелю.", "muted");
    }
    function reviewCode(account, ref) {
      var candidate = reviewCandidates.find(function (item) {
        return item.accountRef === account && item.instrumentRef === ref;
      });
      return candidate && candidate.code || "Инструмент";
    }
    (data.decisions || []).forEach(function (decision, decisionIndex) {
      var card = document.createElement("article"); card.className = "card";
      var reviewLabel = (display.actionLabels || [])[decisionIndex] || window.InvestEvaluation.actionLabel(decision.action);
      text(card, "h3", reviewLabel + " · " + reviewCode(decision.accountRef, decision.instrumentRef), "card-title");
      if (decision.accountRef) text(card, "p", "Счёт: " + decision.accountRef, "card-subtitle");
      if (decision.reason && decision.reason.text) text(card, "p", "Причина: " + decision.reason.text, "card-copy");
      if (decision.counterArgument && decision.counterArgument.text) text(card, "p", "Контраргумент: " + decision.counterArgument.text, "card-copy");
      if (decision.uncertainty && decision.uncertainty.text) text(card, "p", "Неопределённость: " + decision.uncertainty.text, "card-copy");
      appendReviewEvidence(card, [].concat(
        decision.reason && decision.reason.evidence || [],
        decision.counterArgument && decision.counterArgument.evidence || [],
        decision.uncertainty && decision.uncertainty.evidence || [],
      ));
      if (decision.replacementInstrumentRef) text(card, "p", "Замена на " + reviewCode(decision.accountRef, decision.replacementInstrumentRef), "card-subtitle");
      if ((decision.action === "BUY" || decision.action === "SELL" || decision.action === "REPLACE") && data.runId) {
        var options = (data.checkOptions || []).filter(function (option) {
          if (option.decisionId !== decisionIndex || !option.token || !option.label) return false;
          return decision.action === "REPLACE"
            ? option.leg === "outgoing" || option.leg === "incoming"
            : option.leg == null;
        });
        if (options.length < (decision.action === "REPLACE" ? 2 : 1)) {
          text(card, "p", "Не все параметры подтверждены. Для новой проверки откройте свежее ревью.", "muted");
        }
        options.forEach(function (option) {
          var check = document.createElement("button"); check.type = "button"; check.className = "action-button compact-button";
          check.textContent = option.label;
          var result = document.createElement("div"); result.className = "review-check-result";
          check.addEventListener("click", function () {
            check.disabled = true;
            var suffix = option.leg ? "?leg=" + encodeURIComponent(option.leg) : "";
            fetch("/api/web/review/" + encodeURIComponent(data.runId) + "/check/" + decisionIndex + suffix, { method: "POST", headers: { "X-Telegram-Init-Data": telegram.initData, "X-Review-Check": option.token }, credentials: "same-origin" })
              .then(function (response) { return response.json().then(function (body) { if (!response.ok) throw new Error(body.message || "check failed"); return body; }); })
              .then(function (body) { result.replaceChildren(); text(result, "p", (body.state || "—") + " · " + (body.message || "Проверка завершена"), "card-copy"); if (body.submitted === false) text(result, "p", "Заявка не отправлялась.", "muted"); })
              .catch(function (error) { result.replaceChildren(); text(result, "p", error.message || "Проверка недоступна.", "muted"); });
          });
          card.appendChild(check); card.appendChild(result);
        });
      }
      panel.appendChild(card);
    });
    (data.candidates || []).forEach(function (candidate) {
      var card = document.createElement("article"); card.className = "card";
      text(card, "h3", (candidate.code || candidate.instrumentRef || "Инструмент") + (candidate.held ? " · в портфеле" :
        candidate.buyAdmitted ? " · допущен к оценке покупки" : " · только наблюдение"), "card-title");
      text(card, "p", "Счёт: " + (candidate.accountRef || "—") + " · Доказательства: " + (candidate.coverage || "UNAVAILABLE"), "card-subtitle");
      if (candidate.attributes && typeof candidate.attributes === "object") {
        var attributes = Object.keys(candidate.attributes).map(function (key) {
          var label = { proposedLots: "Лотов в расчёте", exampleLots: "Лотов в примере", checkPrice: "Цена для проверки" }[key];
          return (label || key) + " = " + candidate.attributes[key];
        });
        if (attributes.length) text(card, "p", attributes.join(" · "), "card-copy");
      }
      appendReviewEvidence(card, (candidate.evidence || []).map(function (item) { return item.id; }));
      panel.appendChild(card);
    });
  }

  function renderIdeas(data) {
    var panel = panels.ideas;
    panel.replaceChildren();
    var candidates = Array.isArray(data.candidates) ? data.candidates : [];
    var watchlist = Array.isArray(data.watchlist) ? data.watchlist : [];
    sectionHeading(panel, "СОХРАНЁННЫЙ ОТБОР", "Идеи и Watchlist", "Кандидаты и ручной список из локального хранилища.", data.state || "UNAVAILABLE");
    if (data.weeklySelection) text(panel, "p", "Недельный отбор · " + data.weeklySelection.detail, "card-copy");
    filterBar(panel, "Фильтры идей", [
      { id: "idea-category-filter", label: "Класс", value: ideasView.category, options: filterOptions(candidates.map(function (item) { return item.category; })), change: function (value) { ideasView.category = value; renderIdeas(data); } },
      { id: "idea-status-filter", label: "Статус", value: ideasView.status, options: filterOptions(candidates.map(function (item) { return item.status; })), change: function (value) { ideasView.status = value; renderIdeas(data); } },
    ]);
    var visible = candidates.filter(function (item) {
      return (ideasView.category === "all" || item.category === ideasView.category) &&
        (ideasView.status === "all" || item.status === ideasView.status);
    });
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "UNAVAILABLE" },
      { label: "Кандидаты", value: visible.length, note: "после фильтров" },
      { label: "Watchlist", value: watchlist.length },
      { label: "Режим", value: "Только чтение данных", note: "изменения по явной кнопке" },
    ]);
    if (data.warnings && data.warnings.length) {
      var warning = document.createElement("div"); warning.className = "notice is-warning";
      data.warnings.forEach(function (item) { text(warning, "div", item); }); panel.appendChild(warning);
    }
    var actions = document.createElement("article"); actions.className = "card";
    text(actions, "h3", "Добавить в Watchlist", "card-title");
    var form = document.createElement("form"); form.className = "filter-bar";
    var code = document.createElement("input"); code.className = "filter-select"; code.placeholder = "Тикер"; code.maxLength = 32; code.setAttribute("aria-label", "Тикер для watchlist");
    var board = document.createElement("input"); board.className = "filter-select"; board.placeholder = "Board"; board.maxLength = 16; board.setAttribute("aria-label", "Board для watchlist");
    var add = document.createElement("button"); add.type = "submit"; add.className = "action-button compact-button"; add.textContent = "Добавить";
    form.appendChild(code); form.appendChild(board); form.appendChild(add); actions.appendChild(form); panel.appendChild(actions);
    form.addEventListener("submit", function (event) {
      event.preventDefault(); if (!code.value.trim()) return;
      add.disabled = true;
      fetch("/api/web/watch", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ code: code.value.trim(), board: board.value.trim() || null }) })
        .then(function (response) { if (!response.ok) throw new Error("request failed"); return response.json(); })
        .then(function (result) { setStatus(result.message || "Watchlist обновлён", result.state === "FRESH" ? "success" : "error"); return load("/api/web/ideas"); })
        .then(renderIdeas).catch(function () { setStatus("Watchlist не обновлён", "error"); }).finally(function () { add.disabled = false; });
    });
    var grid = document.createElement("div"); grid.className = "account-grid";
    visible.forEach(function (item) {
      var card = document.createElement("article"); card.className = "account-card";
      text(card, "h3", item.ticker + " · " + item.board, "card-title");
      text(card, "p", (item.category || "—") + " · score " + (item.score == null ? "—" : item.score) + " · " + (item.status || "—"), "metric-value");
      text(card, "p", item.reason || item.need || "Причина не сохранена", "card-subtitle");
      if (item.cooldownUntil) text(card, "p", "До проверки: " + item.cooldownUntil, "muted");
      grid.appendChild(card);
    });
    if (grid.children.length) panel.appendChild(grid); else emptyState(panel, "✧", "Идей нет", "Сохранённых кандидатов с текущими фильтрами нет.");
    var watchCard = document.createElement("article"); watchCard.className = "card"; text(watchCard, "h3", "Watchlist", "card-title");
    if (!watchlist.length) text(watchCard, "p", "Список наблюдения пуст.", "muted");
    watchlist.forEach(function (item) {
      var row = document.createElement("div"); row.className = "shadow-order-row";
      text(row, "strong", item.ticker + " · " + item.board);
      var remove = document.createElement("button"); remove.type = "button"; remove.className = "action-button secondary compact-button"; remove.textContent = "Убрать";
      remove.addEventListener("click", function () {
        remove.disabled = true;
        fetch("/api/web/watch?code=" + encodeURIComponent(item.ticker) + "&board=" + encodeURIComponent(item.board), { method: "DELETE", headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" })
          .then(function (response) { if (!response.ok) throw new Error("request failed"); return response.json(); })
          .then(function (result) { setStatus(result.message || "Watchlist обновлён", "success"); return load("/api/web/ideas"); })
          .then(renderIdeas).catch(function () { setStatus("Watchlist не обновлён", "error"); }).finally(function () { remove.disabled = false; });
      });
      row.appendChild(remove); watchCard.appendChild(row);
    });
    panel.appendChild(watchCard);
  }

  var calendar = window.WebCalendar.createCalendar({
    panel: panels.calendar, document: document, history: window.history,
    text: text, dateLabel: dateLabel, formatAmount: formatAmount, setBusy: setBusy,
    sectionHeading: sectionHeading, manualRefreshControl: manualRefreshControl, metricGrid: metricGrid,
    emptyState: emptyState, errorState: errorState, load: load,
  });

  function loadIncome(filters) {
    var query = window.IncomeRange.incomeQuery(filters);
    return load("/api/web/income" + (query ? "?" + query : ""));
  }

  var incomeUi = {
    container: panels.income, state: incomeView, loadIncome, sectionHeading, text, metricGrid,
    filterOptions, setBusy, setStatus, emptyState, errorState, formatAmount
  };

  var evaluation = window.InvestEvaluation.create({
    panels, evaluationView, activateTab, text, filterBar, filterOptions, formatAmount, formatPercent,
    metricGrid, sectionHeading, emptyState, load,
  });
  var renderEvaluation = evaluation.renderEvaluation;

  function renderStatus(data) {
    var container = panels.status;
    container.replaceChildren();
    sectionHeading(container, "ОПЕРАЦИОННЫЙ КОНТУР", "Состояние системы", "Свежесть данных, синхронизация, лимиты и предупреждения.", dateLabel(data.generatedAt));
    var refreshCard = document.createElement("article"); refreshCard.className = "card"; text(refreshCard, "h3", "Ручное обновление", "card-title"); text(refreshCard, "p", "Запускается только после явного нажатия. Производственный брокер остаётся read-only.", "card-subtitle");
    manualRefreshControl(refreshCard, "portfolio", "портфель");
    manualRefreshControl(refreshCard, "market", "рынок");
    manualRefreshControl(refreshCard, "calendar", "календарь");
    var job = document.createElement("div"); job.className = "card-subtitle"; fetch("/api/web/refresh", { headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" }).then(function (response) { return response.ok ? response.json() : null; }).then(function (latest) { if (latest && latest.state && latest.state !== "IDLE") text(job, "span", "Последняя задача: " + latest.kind + " · " + latest.state + (latest.detail ? " · " + latest.detail : "")); }).catch(function () {}); refreshCard.appendChild(job); container.appendChild(refreshCard);
    metricGrid(container, [
      { label: "Общий статус", value: data.overall || "—", note: "операционный контур" },
      { label: "Портфель", value: data.portfolio && data.portfolio.state || "—", note: data.portfolio && data.portfolio.detail || "" },
      { label: "Рынок", value: data.marketData && data.marketData.state || "—", note: data.marketData && data.marketData.detail || "" },
      { label: "Ревью", value: data.review && (data.review.title || data.review.state) || "—", note: data.review && data.review.detail || "" },
      { label: "AI", value: data.ai && data.ai.state || "—", note: data.ai && data.ai.detail || "" },
    ], "evaluation-grid");
    var card = document.createElement("article");
    card.className = "card";
    text(card, "h3", "Компоненты", "card-title");
    if (data.weeklySelection) text(card, "p", "Недельный отбор · " + data.weeklySelection.detail, "card-copy");
    var components = [
      ["Портфель", data.portfolio], ["Рынок", data.marketData], ["Сводка", data.digest],
      ["Синхронизация", data.synchronization], ["Research", data.research],
      ["Sandbox executor", data.sandboxExecutor], ["AI", data.ai], ["Ревью", data.review],
    ];
    if (data.ratings) components.push(["Рейтинги", data.ratings]);
    components.forEach(function (entry) {
      var component = entry[1] || {};
      var row = document.createElement("div");
      row.className = "shadow-order-row";
      var main = document.createElement("div");
      main.className = "shadow-order-main";
      text(main, "strong", entry[0]);
      text(main, "span", component.detail || "—", "shadow-order-meta");
      row.appendChild(main);
      var details = document.createElement("div");
      details.className = "shadow-order-details";
      text(details, "strong", component.title || component.state || "—");
      if (component.ageSeconds != null) text(details, "span", formatAge(component.ageSeconds), "shadow-order-meta");
      row.appendChild(details);
      card.appendChild(row);
    });
    container.appendChild(card);
    var freshness = document.createElement("article");
    freshness.className = "card source-freshness";
    text(freshness, "h3", "Источники и свежесть", "card-title");
    components.forEach(function (entry) {
      var component = entry[1] || {};
      var row = document.createElement("div");
      row.className = "detail-row";
      text(row, "span", entry[0], "meta-label");
      var value = (component.observedAt ? dateLabel(component.observedAt) : "Наблюдение отсутствует") +
        (component.ageSeconds == null ? "" : " · " + formatAge(component.ageSeconds));
      if (component.ratingCoverage) {
        const coverage = component.ratingCoverage;
        value = "Попытка · " + (coverage.lastAttempt ? dateLabel(coverage.lastAttempt) : "нет данных") +
          " · Успешный поиск · " + (coverage.lastSuccess ? dateLabel(coverage.lastSuccess) : "нет данных");
      }
      text(row, "strong", value, "meta-value");
      freshness.appendChild(row);
      if (Array.isArray(component.warnings)) component.warnings.forEach(function (warning) {
        text(freshness, "div", "⚠ " + warning, "card-subtitle");
      });
    });
    container.appendChild(freshness);
    var warnings = Array.isArray(data.warnings) ? data.warnings : [];
    if (warnings.length > 0) {
      var warning = document.createElement("article");
      warning.className = "notice is-warning";
      text(warning, "strong", "Предупреждения");
      warnings.forEach(function (item) { text(warning, "div", "• " + item); });
      container.appendChild(warning);
    }
  }

  function formatAge(seconds) {
    var value = Number(seconds);
    if (!Number.isFinite(value)) return "—";
    if (value < 60) return Math.round(value) + " с";
    if (value < 3600) return Math.floor(value / 60) + " мин";
    return Math.floor(value / 3600) + " ч";
  }

  function renderResearch(data) {
    var container = panels.research;
    container.replaceChildren();
    var items = Array.isArray(data.items) ? data.items : [];
    sectionHeading(container, "ИССЛЕДОВАНИЕ", data.section === "news" ? "Новости MOEX" : (data.section || "Раздел"), "Только структурированные сохранённые источники. Неподтверждённые тексты не передаются модели.", data.state || "UNAVAILABLE");
    var controls = document.createElement("div"); controls.className = "filter-bar"; text(controls, "div", "Фильтры исследования", "filter-title");
    function selectResearch(label, value, options, key) { var field = document.createElement("label"); field.className = "filter-field"; text(field, "span", label, "filter-label"); var select = document.createElement("select"); select.className = "filter-select"; options.forEach(function (item) { var option = document.createElement("option"); option.value = item.value; option.textContent = item.label; option.selected = value === item.value; select.appendChild(option); }); select.dataset.key = key; field.appendChild(select); controls.appendChild(field); return select; }
    var sectionSelect = selectResearch("Раздел", data.section || "news", [{ value: "news", label: "Новости" }, { value: "fundamentals", label: "Фундаментальные факты" }, { value: "events", label: "Корпоративные события" }, { value: "macro", label: "Макро" }, { value: "rates", label: "Ставки и курсы" }, { value: "financials", label: "Отчётность" }, { value: "changes", label: "Изменения эмитентов" }, { value: "web", label: "Веб-поиск" }], "section");
    var freshnessSelect = selectResearch("Свежесть", "all", [{ value: "all", label: "Все" }, { value: "day", label: "24 часа" }, { value: "week", label: "7 дней" }], "freshness");
    var instrumentInput = document.createElement("input"); instrumentInput.className = "filter-select"; instrumentInput.placeholder = "Инструмент или тема"; controls.appendChild(instrumentInput);
    var apply = document.createElement("button"); apply.type = "button"; apply.className = "action-button compact-button"; apply.textContent = "Применить"; apply.addEventListener("click", function () { var query = new URLSearchParams({ section: sectionSelect.value, freshness: freshnessSelect.value, limit: "50" }); if (instrumentInput.value.trim()) query.set("instrument", instrumentInput.value.trim()); setBusy(true); load("/api/web/research?" + query.toString()).then(renderResearch).catch(function () { errorState(container, "Не удалось загрузить исследование"); }).finally(function () { setBusy(false); }); }); controls.appendChild(apply);
    var run = document.createElement("button"); run.type = "button"; run.className = "action-button secondary compact-button"; run.textContent = "Запустить раздел";
    var actionResult = document.createElement("article"); actionResult.className = "card"; actionResult.hidden = true;
    run.addEventListener("click", function () {
      var action = sectionSelect.value;
      if (action === "news") action = "web";
      if (action === "financials" && !instrumentInput.value.trim()) { actionResult.hidden = false; actionResult.replaceChildren(); text(actionResult, "p", "Укажите тикер отчётности: MGNT, PHOR, PLZL, GMKN, HYDR или YDEX.", "muted"); return; }
      run.disabled = true;
      fetch("/api/web/research/action", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ action: action, instrument: instrumentInput.value.trim() || null }) })
        .then(function (response) { if (!response.ok) throw new Error("research action failed"); return response.json(); })
        .then(function (result) { actionResult.replaceChildren(); actionResult.hidden = false; text(actionResult, "h3", result.state || "Результат", "card-title"); appendSafeTelegramMarkup(actionResult, result.message || "Нет результата"); })
        .catch(function () { actionResult.replaceChildren(); actionResult.hidden = false; text(actionResult, "p", "Раздел не удалось запустить.", "muted"); })
        .finally(function () { run.disabled = false; });
    });
    controls.appendChild(run); container.appendChild(controls); container.appendChild(actionResult);
    if (data.message) { var message = document.createElement("div"); message.className = "notice is-warning"; text(message, "strong", data.state || "UNAVAILABLE"); text(message, "span", " " + data.message); container.appendChild(message); }
    if (data.partial) {
      var partial = document.createElement("div");
      partial.className = "notice is-warning";
      text(partial, "strong", "Лента загружена частично");
      text(partial, "span", " Некоторые источники сейчас недоступны.");
      container.appendChild(partial);
    }
    if (items.length === 0) {
      emptyState(container, "✦", "Заголовков пока нет", "Попробуйте обновить раздел позже.");
      return;
    }
    var list = document.createElement("div");
    list.className = "news-list";
    items.forEach(function (item, index) {
      var card = document.createElement("article");
      card.className = "news-card";
      text(card, "span", index + 1, "news-number");
      var title = document.createElement("h3");
      title.className = "news-title";
      var url = typeof item.url === "string" && /^https:\/\/www\.moex\.com\/n[1-9][0-9]*$/.test(item.url) ? item.url : null;
      if (url) {
        var link = document.createElement("a");
        link.href = url;
        link.target = "_blank";
        link.rel = "noopener noreferrer";
        link.textContent = item.title || "Без заголовка";
        title.appendChild(link);
      } else {
        title.textContent = item.title || "Без заголовка";
      }
      card.appendChild(title);
      text(card, "p", dateLabel(item.publishedAt), "news-date");
      list.appendChild(card);
    });
    container.appendChild(list);
  }

  function appendSafeTelegramMarkup(parent, markup) {
    var parsed = new DOMParser().parseFromString("<div>" + String(markup) + "</div>", "text/html");
    var root = parsed.body.firstElementChild;
    function copy(node, target) {
      if (node.nodeType === 3) { target.appendChild(document.createTextNode(node.nodeValue || "")); return; }
      if (node.nodeType !== 1) return;
      var tag = node.tagName.toLowerCase();
      var allowed = ["b", "strong", "i", "em", "u", "s", "code", "pre", "br", "p", "div", "a"].indexOf(tag) >= 0;
      var child = document.createElement(allowed ? tag : "span");
      if (tag === "a") {
        var href = node.getAttribute("href") || "";
        if (/^https:\/\//i.test(href)) { child.href = href; child.target = "_blank"; child.rel = "noopener noreferrer"; }
        else child = document.createElement("span");
      }
      Array.prototype.forEach.call(node.childNodes, function (nested) { copy(nested, child); });
      target.appendChild(child);
    }
    if (root) Array.prototype.forEach.call(root.childNodes, function (node) { copy(node, parent); });
  }

  function renderShadow(data) {
    var container = panels.shadow;
    container.replaceChildren();
    if (data.unverifiedBonds > 0) text(container, "p", "Заблокировано заявок по облигациям · " +
      data.unverifiedBonds + ". Цена в пунктах не подтверждена.", "notice is-warning");
    var execution = data.execution || {};
    var allHistory = Array.isArray(data.history) ? data.history : [];
    var history = allHistory.filter(function (order) {
      var instrument = order.instrument || "Неизвестно";
      var orderStatus = order.status || "UNKNOWN";
      return (shadowView.instrument === "all" || instrument === shadowView.instrument) &&
        (shadowView.status === "all" || orderStatus === shadowView.status);
    });
    sectionHeading(container, "ТЕСТОВЫЙ КОНТУР", "Sandbox", "Автоматический эксперимент отделён от production-счёта.", data.from + " — " + data.through);
    filterBar(container, "Фильтры Sandbox", [
      { id: "sandbox-instrument-filter", label: "Инструмент", value: shadowView.instrument, options: filterOptions(allHistory.map(function (order) { return order.instrument || "Неизвестно"; })), change: function (value) { shadowView.instrument = value; renderShadow(data); } },
      { id: "sandbox-status-filter", label: "Статус", value: shadowView.status, options: filterOptions(allHistory.map(function (order) { return order.status || "UNKNOWN"; })), change: function (value) { shadowView.status = value; renderShadow(data); } },
    ]);
    var card = document.createElement("article");
    card.className = "sandbox-card";
    var head = document.createElement("div");
    head.className = "sandbox-status";
    var copy = document.createElement("div");
    text(copy, "h3", data.enabled ? "Sandbox активен" : "Sandbox отключён");
    text(copy, "p", data.enabled ? "История, качество исполнения и P&L доступны только из сохранённых данных." : "Включение выполняется только серверной настройкой.");
    head.appendChild(copy);
    var stateLabels = { FRESH: "Свежий", STALE: "Устарел", UNAVAILABLE: "Недоступен", NO_ACCOUNT: "Нет счёта", DISABLED: "Выключен" };
    var portfolioState = data.portfolioState || (data.enabled ? "UNAVAILABLE" : "DISABLED");
    text(head, "span", stateLabels[portfolioState] || portfolioState, portfolioState === "FRESH" ? "badge" : "badge is-warning");
    card.appendChild(head);
    if (!data.enabled) {
      container.appendChild(card);
      return;
    }
    metricGrid(card, [
      { label: "Активных счетов", value: data.activeAccounts || 0, note: "sandbox" },
      { label: "Заявок", value: execution.orders || 0, note: "за период" },
      { label: "Исполнено", value: execution.filled || 0, note: "полностью" },
      { label: "Частично", value: execution.partial || 0, note: "сверка нужна" },
      { label: "Средняя доля исполнения", value: execution.averageFillRatio ? formatPercent(execution.averageFillRatio) : "—", note: "по полученным ответам" },
    ]);
    text(card, "p", "Отклонены: " + (execution.rejected || 0) + " · неизвестны: " + (execution.unknown || 0) + " · планируются: " + (execution.planned || 0), "card-subtitle");
    text(card, "p", "Среднее отклонение цены: " + (execution.averageAdverseSlippage == null ? "—" : formatPercent(execution.averageAdverseSlippage)), "card-subtitle");
    text(card, "p", data.automaticEnabled ? "Автоматический executor включён для Sandbox." : "Автоматический executor выключен.", data.automaticEnabled ? "sandbox-auto is-on" : "sandbox-auto");
    if (portfolioState === "STALE") {
      var stale = document.createElement("div");
      stale.className = "notice is-warning";
      text(stale, "strong", "Портфель Sandbox устарел");
      text(stale, "span", " Последний снимок старше 24 часов. P&L и позиции требуют обновления.");
      card.appendChild(stale);
    } else if (portfolioState === "UNAVAILABLE" || portfolioState === "NO_ACCOUNT") {
      var unavailable = document.createElement("div");
      unavailable.className = "notice is-warning";
      text(unavailable, "strong", "Портфель Sandbox недоступен");
      text(unavailable, "span", " Сводка заявок остаётся доступной, но текущие позиции и P&L не подтверждены.");
      card.appendChild(unavailable);
    }
    var pnl = data.pnl || {};
    var pnlGrid = document.createElement("div");
    pnlGrid.className = "shadow-pnl-grid";
    [["Realized P&L", pnl.realized, pnl.realizedComplete], ["Unrealized P&L", pnl.unrealized, pnl.unrealizedComplete]].forEach(function (item) {
      var pnlCard = document.createElement("div");
      pnlCard.className = "shadow-pnl-card";
      text(pnlCard, "div", item[0], "metric-label");
      text(pnlCard, "strong", item[1] ? money(item[1]) : "—", "shadow-pnl-value");
      text(pnlCard, "div", item[1] && item[2] ? "Покрытие полное" : "Недостаточно подтверждённых данных", item[1] && item[2] ? "shadow-pnl-note is-positive" : "shadow-pnl-note");
      pnlGrid.appendChild(pnlCard);
    });
    card.appendChild(pnlGrid);
    var analytics = document.createElement("article");
    analytics.className = "card sandbox-analytics";
    text(analytics, "h3", "Аналитика Sandbox", "card-title");
    var charts = document.createElement("div");
    charts.className = "chart-grid";
    chartCard(charts, "График P&L", [
      { label: "Realized", value: pnl.realized ? pnl.realized.amount : 0 },
      { label: "Unrealized", value: pnl.unrealized ? pnl.unrealized.amount : 0 },
    ], formatAmount);
    chartCard(charts, "График исполнения", [
      { label: "Filled", value: execution.filled || 0 },
      { label: "Partial", value: execution.partial || 0 },
      { label: "Rejected", value: execution.rejected || 0 },
      { label: "Unknown", value: execution.unknown || 0 },
      { label: "Planned", value: execution.planned || 0 },
    ], function (value) { return String(value); });
    analytics.appendChild(charts);
    card.appendChild(analytics);
    var portfolio = data.portfolio;
    if (portfolio) {
      var portfolioCard = document.createElement("div");
      portfolioCard.className = "sandbox-portfolio";
      var portfolioHeader = document.createElement("div");
      portfolioHeader.className = "card-header-row";
      text(portfolioHeader, "h3", "Портфель Sandbox", "card-title");
      text(portfolioHeader, "span", "Обновлён " + dateLabel(portfolio.takenAt), "snapshot");
      portfolioCard.appendChild(portfolioHeader);
      metricGrid(portfolioCard, [
        { label: "Стоимость", value: money(portfolio.total), note: "текущий снимок" },
        { label: "Деньги", value: money(portfolio.cash), note: "свободный остаток" },
        { label: "Позиций", value: (portfolio.positions || []).length, note: "в портфеле" },
      ]);
      var sandboxPositions = portfolio.positions || [];
      if (sandboxPositions.length === 0) {
        text(portfolioCard, "p", "Открытых позиций пока нет.", "muted");
      } else {
        var positionList = document.createElement("div");
        positionList.className = "positions";
        text(positionList, "div", "Позиции Sandbox", "positions-title");
        sandboxPositions.forEach(function (position) {
          var row = document.createElement("div");
          row.className = "position-row";
          var main = document.createElement("div");
          main.className = "position-main";
          text(main, "div", position.ticker || position.name || "Инструмент", "position-ticker");
          text(main, "div", "Количество: " + (position.quantity || "—"), "position-name");
          row.appendChild(main);
          text(row, "div", money(position.marketValue), "position-value");
          positionList.appendChild(row);
        });
        portfolioCard.appendChild(positionList);
      }
      card.appendChild(portfolioCard);
    } else if (data.portfolioError) {
      var portfolioNotice = document.createElement("div");
      portfolioNotice.className = "notice is-warning";
      text(portfolioNotice, "strong", "Портфель Sandbox недоступен");
      text(portfolioNotice, "span", " Сводка заявок доступна, повторите обновление для чтения портфеля.");
      card.appendChild(portfolioNotice);
    }
    if (history.length > 0) {
      var historyBlock = document.createElement("div");
      historyBlock.className = "shadow-history";
      text(historyBlock, "div", "История заявок", "positions-title");
      history.forEach(function (order) {
        var row = document.createElement("div");
        row.className = "shadow-order-row";
        var main = document.createElement("div");
        main.className = "shadow-order-main";
        text(main, "strong", (order.instrument || "Инструмент") + " · " + (order.side || "—"));
        text(main, "span", "Рекомендация #" + (order.recommendationRunId || "—") + " · " + (order.issuedDate || "—"), "shadow-order-meta");
        text(main, "span", "Лоты: " + (order.executedLots || 0) + "/" + (order.requestedLots || 0) + " · fill " + formatPercent(order.fillRatio), "shadow-order-meta");
        row.appendChild(main);
        var details = document.createElement("div");
        details.className = "shadow-order-details";
        text(details, "span", order.status || "—", order.status === "FILLED" ? "badge" : "badge is-warning");
        text(details, "span", "Цена " + (order.executedPrice ? formatAmount(order.executedPrice) : "—"), "shadow-order-price");
        text(details, "span", "slippage " + formatPercent(order.adverseSlippage), "shadow-order-price");
        row.appendChild(details);
        historyBlock.appendChild(row);
      });
      card.appendChild(historyBlock);
    } else {
      text(card, "p", "История заявок за последние 30 дней пуста.", "muted");
    }
    var actions = document.createElement("div");
    actions.className = "actions";
    var shadowImport = document.createElement("button");
    shadowImport.id = "shadow-import";
    shadowImport.className = "action-button";
    shadowImport.type = "button";
    shadowImport.textContent = "Импортировать счета";
    var shadowReconcile = document.createElement("button");
    shadowReconcile.id = "shadow-reconcile";
    shadowReconcile.className = "action-button secondary";
    shadowReconcile.type = "button";
    shadowReconcile.textContent = "Сверить заявки";
    actions.appendChild(shadowImport);
    actions.appendChild(shadowReconcile);
    card.appendChild(actions);
    container.appendChild(card);
    shadowImport.addEventListener("click", function () { runShadowAction("/api/web/shadow/import"); });
    shadowReconcile.addEventListener("click", function () { runShadowAction("/api/web/shadow/reconcile"); });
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
    setBusy(true);
    setStatus("Выполняется sandbox-операция…");
    fetch(path, {
      method: "POST",
      headers: { "X-Telegram-Init-Data": telegram.initData },
      credentials: "same-origin",
    }).then(function (response) {
      if (!response.ok) throw new Error("request failed");
      return response.json();
    }).then(function (data) {
      setStatus(data.message || "Sandbox-операция завершена.", "success");
      return loadAll();
    }).catch(function () {
      setStatus("Не удалось выполнить sandbox-операцию.", "error");
    }).finally(function () {
      setBusy(false);
    });
  }

  function snapshotError(panel) {
    if (!panel.querySelector(".section-heading")) {
      panel.replaceChildren();
      errorState(panel, "Раздел временно недоступен");
      return;
    }
    if (panel.querySelector(".snapshot-stale")) return;
    var notice = document.createElement("p");
    notice.className = "notice is-warning snapshot-stale";
    notice.textContent = "Не удалось обновить раздел. Показан предыдущий снимок. Данные могли устареть.";
    panel.prepend(notice);
  }

  var snapshotGeneration = 0;
  function loadAll() {
    var snapshotId = ++snapshotGeneration;
    var activeRefresh = refreshGeneration;
    var generation = reviewState.begin();
    setBusy(true);
    setStatus("Обновление сохранённого снимка…");
    var incomeRequest = window.IncomeView.load(incomeUi);
    var requests = [load("/api/web/portfolio"), load("/api/web/market"), calendar.load(), load("/api/web/ideas"), load("/api/web/review/latest"), load("/api/web/cost"), load("/api/web/digest/latest"), incomeRequest.promise, load("/api/web/evaluation"), load("/api/web/research"), load("/api/web/shadow"), load("/api/web/status")];
    return Promise.allSettled(requests).then(function (results) {
      if (snapshotId !== snapshotGeneration) return false;
      var renderers = [renderPortfolio, renderMarket, calendar.render, renderIdeas, renderReview, renderAssistantCost, renderDigest, incomeRequest.render, renderEvaluation, renderResearch, renderShadow, renderStatus];
      var failures = 0;
      results.forEach(function (result, index) {
        var renderer = renderers[index];
        if (renderer === incomeRequest.render && !incomeRequest.current()) return;
        if (!reviewState.isCurrent(generation) && renderer === renderAssistantCost) return;
        if (renderer === renderStatus) {
          if (result.status !== "fulfilled") failures += 1;
          reviewState.acceptStatus(generation, result.value);
          return;
        }
        if (renderer === renderReview) {
          if (result.status !== "fulfilled") failures += 1;
          reviewState.acceptReport(generation, result.value || { message: "Ревью временно недоступно" });
          return;
        }
        if (result.status === "fulfilled") renderer(result.value);
        else {
          failures += 1;
          if (renderer === renderAssistantCost && panels.assistant.querySelector(".assistant-budget")) {
            renderBudget({ state: "UNAVAILABLE", message: "Расходы не обновлены" }); return;
          }
          snapshotError(panels[tabs[index]]);
        }
      });
      if (!reviewState.isCurrent(generation) || activeRefresh !== refreshGeneration) return false;
      if (!incomeRequest.current()) return failures === 0;
      if (failures === 0) setStatus("Снимок обновлён: " + new Date().toLocaleString("ru-RU"), "success");
      else setStatus("Снимок обновлён частично: недоступно разделов — " + failures, "error");
      return failures === 0;
    }).catch(function () {
      if (activeRefresh === refreshGeneration && snapshotId === snapshotGeneration && incomeRequest.current())
        setStatus("Не удалось загрузить сохранённый снимок.", "error");
    }).finally(function () {
      if (snapshotId === snapshotGeneration) setBusy(false);
    });
  }

  refresh.addEventListener("click", function () {
    if (!trackingRefresh) return loadAll();
  });
  loadingState();
  if (!telegram || !telegram.initData) {
    setStatus("Откройте приложение из Telegram для авторизации.", "error");
    panels.portfolio.replaceChildren();
    errorState(panels.portfolio, "Нужна авторизация Telegram");
    return;
  }
  loadAll();
})();
