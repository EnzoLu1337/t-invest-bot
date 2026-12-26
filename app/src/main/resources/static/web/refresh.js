(function (root) {
  "use strict";

  function pending(job) {
    return job.state === "QUEUED" || job.state === "RUNNING";
  }

  // A busy server can return an existing job, even for a different source.
  async function trackRefresh(kind, start, poll, wait, current) {
    const job = await start();
    if (!job || !job.id || job.kind !== kind) return { state: "BUSY" };
    let latest = job;
    for (let attempt = 0; pending(latest) && attempt < 30; attempt++) {
      await wait();
      if (current && !current()) return { state: "SUPERSEDED" };
      latest = await poll();
      if (!latest || latest.id !== job.id || latest.kind !== kind) return { state: "SUPERSEDED" };
    }
    return latest;
  }

  function describe(job) {
    switch (job.state) {
      case "SUCCESS": return "Обновление завершено";
      case "PARTIAL": return "Обновлено частично";
      case "BUSY": return "Выполняется другое обновление";
      case "SUPERSEDED": return "Появилась другая задача. Проверьте статус";
      case "RUNNING":
      case "QUEUED": return "Обновление продолжается";
      case "UNAVAILABLE": return job.detail || "Источник недоступен";
      case "FAILED": return job.id === "cooldown" ? "Слишком частые обновления. Подождите 30 секунд" : "Обновление не удалось";
      default: return "Состояние обновления неизвестно";
    }
  }

  const api = { trackRefresh, pending, describe };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.InvestRefresh = api;
})(globalThis);
