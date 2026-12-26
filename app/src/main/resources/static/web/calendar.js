(function (root) {
  "use strict";

  const defaults = { view: "calendar", account: "all", from: "", through: "", instrument: "", assetClass: "all", status: "all" };
  const views = { calendar: "События", summary: "Дивиденды", history: "История изменений", days: "Выплаты по дням", months: "Выплаты по месяцам" };
  const states = {
    FRESH: "Актуально", PARTIAL: "Данные частичные", UNAVAILABLE: "Данные недоступны", UNCHECKED: "Нет проверки",
    FAILED: "Ошибка проверки", STALE: "Данные устарели", AMBIGUOUS: "Данные противоречивы", EMPTY: "Нет записей",
  };
  const roles = {
    LAST_BUY: "Последний день покупки", RECORD: "Закрытие реестра", PAYMENT: "Выплата", REPORT: "Отчётность",
    COUPON: "Купон", AMORTIZATION: "Амортизация", MATURITY: "Погашение", OFFER: "Оферта",
    DIVIDEND: "Дивиденд", REPAYMENT: "Погашение",
  };
  const revisions = {
    NEW: "Новая запись", CHANGED: "Изменились условия", CANCELLED: "Отмена подтверждена",
    MISSING: "Запись исчезла из расписания, отмена не подтверждена", CONFLICT: "Противоречивые условия",
  };
  const matches = { LIKELY: "Вероятное совпадение", UNRESOLVED: "Связь не подтверждена", NO_LINK: "Зачисление не сопоставлено" };
  const estimates = {
    RETAIN: "При сохранении позиции", HISTORICAL: "По историческому остатку", RECONSTRUCTED: "По восстановленному остатку",
    LEDGER_ONLY: "По операциям", MISSING_SNAPSHOT: "Нет снимка", MOVEMENT: "Изменение позиции",
    INCOMPLETE: "Неполная история", TERMS: "Только условия выплаты",
  };

  function filters(input) {
    const result = { ...defaults };
    for (const key of Object.keys(defaults)) {
      if (typeof input?.[key] === "string") result[key] = input[key].trim();
    }
    if (!Object.hasOwn(views, result.view) && result.view !== "details") result.view = "calendar";
    return result;
  }

  function calendarUrl(input) {
    const state = filters(input);
    const query = new URLSearchParams();
    for (const [key, value] of Object.entries(state)) {
      if (!value || (key === "view" && value === "calendar") || (value === "all" && key !== "instrument")) continue;
      query.set(key, value);
    }
    const path = state.view === "calendar" ? "/api/web/calendar" : "/api/web/dividends";
    const params = query.toString();
    return params ? path + "?" + params : path;
  }

  function day(value) {
    return /^\d{4}-\d{2}-\d{2}$/.test(value) ? value.split("-").reverse().join(".") : "дата неизвестна";
  }

  function detectedAt(value) {
    if (!Number.isFinite(Date.parse(value))) return "время неизвестно";
    return new Date(value).toLocaleString("ru-RU", {
      timeZone: "Europe/Moscow", day: "2-digit", month: "2-digit", year: "numeric", hour: "2-digit", minute: "2-digit",
    }) + " МСК";
  }

  function createCalendar(ui) {
    const { document, panel, text } = ui;
    let state = filters(ui.history?.state?.calendar);
    let accountOptions = {};
    let generation = 0;
    const element = (parent, tag, className) => {
      const node = document.createElement(tag);
      if (className) node.className = className;
      return parent.appendChild(node);
    };
    const amount = value => value?.amount == null ? "сумма неизвестна" :
      ui.formatAmount(value.amount) + (value.currency ? " " + value.currency : "");

    async function load() {
      const request = ++generation;
      const data = await ui.load(calendarUrl(state));
      return { request, data };
    }

    async function apply(input) {
      state = filters(input);
      // Keep just the filters in this tab, without request data, account names or authentication.
      try { ui.history?.replaceState({ ...ui.history.state, calendar: state }, ""); } catch { /* Embedded browser without history writes. */ }
      ui.setBusy(true);
      try { render(await load()); }
      catch { ui.errorState(panel, "Не удалось загрузить календарь"); }
      finally { ui.setBusy(false); }
    }

    function controls(accounts) {
      const bar = element(panel, "div", "filter-bar");
      const draft = { ...state };
      text(bar, "div", "Параметры календаря", "filter-title");
      if (state.account === "all") accountOptions = {};
      for (const item of accounts) accountOptions[item.ref] = item.name || item.ref;
      if (state.account !== "all" && !Object.hasOwn(accountOptions, state.account)) accountOptions[state.account] = state.account;
      function statusOptions(view) {
        const choices = view === "calendar" ? roles : view === "history" ? revisions : { ...matches, ...estimates };
        return { all: "Все", ...choices };
      }
      function setOptions(select, options) {
        select.replaceChildren();
        for (const [id, title] of Object.entries(options)) text(select, "option", title).value = id;
      }
      function field(key, label, options) {
        const wrapper = element(bar, "label", "filter-field");
        text(wrapper, "span", label, "filter-label");
        const input = element(wrapper, options ? "select" : "input", "filter-select");
        input.name = key;
        if (options) setOptions(input, options);
        else input.type = key === "instrument" ? "search" : "date";
        input.value = key === "view" && state.view === "details" ? "summary" : state[key];
        input.addEventListener(key === "instrument" ? "input" : "change", () => {
          draft[key] = input.value;
          if (key === "view") {
            setOptions(status, statusOptions(draft.view));
            draft.status = status.value = "all";
          }
        });
        return input;
      }
      field("from", "С");
      field("through", "По");
      field("view", "Раздел", views);
      field("account", "Счёт", { all: "Все", ...accountOptions });
      field("instrument", "Инструмент");
      field("assetClass", "Класс", { all: "Все", SHARE: "Акции", BOND: "Облигации", ETF: "Фонды" });
      const status = field("status", "Статус", statusOptions(state.view));
      const button = text(bar, "button", "Применить", "action-button compact-button");
      button.type = "button";
      button.addEventListener("click", async () => {
        if (draft.from && draft.through && draft.from > draft.through) {
          ui.errorState(bar, "Начальная дата позже конечной");
          return;
        }
        button.disabled = true;
        await apply(draft);
        button.disabled = false;
      });
    }

    function list(parent, heading, rows, append) {
      if (!rows.length) return;
      text(parent, "h4", heading, "positions-title");
      const body = element(parent, "div");
      const footer = element(parent, "div");
      let offset = 0;
      function more() {
        for (const row of rows.slice(offset, offset + 20)) append(body, row);
        offset += 20;
        footer.replaceChildren();
        if (offset >= rows.length) return;
        const button = text(footer, "button", "Показать ещё · осталось " + (rows.length - offset),
          "action-button secondary compact-button");
        button.type = "button";
        button.addEventListener("click", more);
      }
      more();
    }

    function showRevision(parent, item) {
      const row = element(parent, "div", "income-security-row");
      text(row, "strong", (item.label || "Инструмент не определён") + " · " + (revisions[item.kind] || "Изменение"));
      text(row, "span", "Обнаружено " + detectedAt(item.detectedAt), "income-security-values");
      function terms(label, prefix) {
        let line = label + " · реестр " + day(item[prefix + "Date"]) + " · выплата " + day(item[prefix + "PaymentDate"]) +
          " · на акцию " + amount(item[prefix + "Amount"]);
        if (item[prefix + "LastBuy"]) line += " · последний день покупки " + day(item[prefix + "LastBuy"]);
        text(row, "span", line, "income-security-values");
      }
      if (item.kind !== "NEW") terms("Было", "previous");
      if (item.kind === "CHANGED" || item.kind === "NEW") terms("Стало", "current");
      if (!item.currentDate && !item.previousDate && item.date) text(row, "span", "Строка за " + day(item.date), "muted");
    }

    function showDividend(parent, item) {
      const details = element(parent, "details", "calendar-payout");
      details.open = state.view === "details";
      const unavailable = revisions[item.availability] || states[item.availability];
      const terms = unavailable || "выплата " + day(item.paymentDate) + " · на акцию " + amount(item.amount);
      text(details, "summary", (item.label || "Инструмент") + " · " + terms);
      text(details, "div", "Реестр · " + day(item.recordDate) + " · последний день покупки " + day(item.lastBuy));
      if (unavailable) {
        text(details, "div", "Справочно · на акцию " + amount(item.amount));
        return;
      }
      text(details, "div", "Оценка · " + amount(item.estimate) + " · " + (estimates[item.estimateBasis] || "Основание неизвестно"));
      text(details, "div", matches[item.match] || "Связь с зачислением неизвестна");
      if (item.credit) text(details, "div", "Зачислено " + day(item.creditDate) + " · " + amount(item.credit));
      if (item.earlyCredit) text(details, "div", "Есть раннее зачисление. Связь с этой выплатой не подтверждена.");
    }

    function showAccount(account) {
      const card = element(panel, "article", "card");
      const header = element(card, "div", "card-header-row");
      text(header, "h3", account.name || account.ref || "Счёт", "card-title");
      text(header, "span", account.snapshotAt ? "Снимок · " + ui.dateLabel(account.snapshotAt) : "Снимок отсутствует",
        account.snapshotAt ? "badge" : "badge is-warning");
      const timeline = account.timeline || [];
      const dividends = account.dividends || [];
      const changes = account.revisions || [];
      const credits = (account.booked || []).filter(item => state.view === "calendar" || item.type === "DIVIDEND");
      if (state.view === "history") {
        list(card, "Изменения за последние 14 дней", changes, showRevision);
        if (!changes.length) text(card, "p", "За выбранный период изменений нет.", "muted");
        return;
      }
      if (state.view === "calendar") {
        list(card, "Ближайшие события", timeline, (parent, item) => {
          const row = element(parent, "div", "income-security-row");
          text(row, "strong", day(item.date) + " · " + (item.label || "Инструмент"));
          let info = roles[item.role] || "Событие";
          if (item.amount || item.estimate) info += " · " + amount(item.amount || item.estimate);
          if (item.perShare) info += " · на акцию " + amount(item.perShare);
          if (item.reportPeriod) info += " · " + item.reportPeriod;
          text(row, "span", info, "income-security-values");
        });
        if (!timeline.length && !credits.length) text(card, "p", "За выбранный период событий нет.", "muted");
      } else {
        const grouped = state.view === "days" || state.view === "months";
        const length = state.view === "days" ? 10 : 7;
        const groups = new Map();
        for (const item of dividends) {
          const period = grouped ? item.availability ? "reference" : item.paymentDate?.slice(0, length) || "" : "";
          if (!groups.has(period)) groups.set(period, []);
          groups.get(period).push(item);
        }
        for (const period of Array.from(groups.keys()).sort()) {
          const title = !grouped ? "Дивиденды" : period === "reference" ? "Справочно" :
            period ? period.split("-").reverse().join(".") : "Дата выплаты неизвестна";
          list(card, title, groups.get(period), showDividend);
        }
        if (!dividends.length && !credits.length) text(card, "p", "За выбранный период выплат нет.", "muted");
      }
      list(card, "Зачисления", credits, (parent, item) => text(parent, "div", day(item.date) + " · " +
        (roles[item.type] || "Зачисление") + " · " + (item.label || "Инструмент") + " · " + amount(item.amount), "income-security-values"));
      list(card, "Покрытие источников", account.coverage || [], (parent, item) => {
        const key = item.key.replace(/ · DIVIDEND$/, " · дивиденды").replace(/ · REPORT$/, " · отчётность");
        text(parent, "div", key + " · " + (states[item.state] || "Неизвестно"), item.state === "FRESH" ? "muted" : "notice is-warning");
      });
    }

    function render(result) {
      if (result.request != null && result.request !== generation) return;
      const data = result.data || result;
      const accounts = Array.isArray(data.accounts) ? data.accounts : [];
      panel.replaceChildren();
      ui.sectionHeading(panel, "СОХРАНЁННЫЕ ДАННЫЕ", "Календарь и дивиденды",
        state.view === "history" ? "Период фильтрует даты реестра. Время обнаружения указано по Москве." :
          state.view === "calendar" ? "События и зачисления из последнего сохранённого состояния." :
            "Период фильтрует даты реестра и зачислений. Раскройте выплату, чтобы увидеть условия.", ui.dateLabel(data.asOf));
      ui.manualRefreshControl(panel, "calendar", "календарь");
      controls(accounts);
      const key = state.view === "history" ? "revisions" : state.view === "calendar" ? "timeline" : "dividends";
      ui.metricGrid(panel, [
        { label: "Состояние", value: states[data.state] || "Неизвестно", note: "без нового запроса к брокеру" },
        { label: "Счетов", value: accounts.length },
        { label: { timeline: "Событий", revisions: "Изменений", dividends: "Дивидендов" }[key],
          value: accounts.reduce((count, account) => count + (account[key] || []).length, 0) },
      ]);
      if (data.warnings?.length) {
        const notice = element(panel, "details", "notice is-warning calendar-warning-details");
        text(notice, "summary", "Предупреждения · " + data.warnings.length);
        const warnings = element(notice, "div", "calendar-warning-list");
        for (const warning of data.warnings) text(warnings, "div", warning);
      }
      if (!accounts.length) {
        ui.emptyState(panel, "▣", "Нет данных календаря", "Проверьте выбранный счёт и период.");
      }
      accounts.forEach(showAccount);
    }

    return { load, render, apply };
  }

  const api = { calendarUrl, createCalendar };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.WebCalendar = api;
})(globalThis);
