(function (root) {
  "use strict";

  function acceptsStatus(generation, latest, observedAt, reviewAt) {
    return generation === latest && (!reviewAt || (Number.isFinite(observedAt) && observedAt >= reviewAt));
  }

  function createReviewState(load, renderReport, renderStatus, stale, onAccepted, renderBudget) {
    var generation = 0;
    var current = null;

    function begin() { return ++generation; }
    function isCurrent(id) { return id === generation; }

    function superseded(report) {
      return current && (!report.runId || report.runId < current.runId ||
          Date.parse(report.capturedAt) < Date.parse(current.capturedAt));
    }

    function acceptReport(id, report) {
      if (!isCurrent(id) || superseded(report)) return false;
      if (report.runId) current = report;
      renderReport(report);
      return true;
    }

    function acceptStatus(id, status) {
      if (!isCurrent(id)) return;
      var review = status && status.review;
      if (!status || !acceptsStatus(id, generation, Date.parse(review && review.observedAt),
          current && Date.parse(current.capturedAt)) ||
          (current && (!review || !review.runId || review.runId < current.runId))) {
        stale();
        return;
      }
      renderStatus(status);
    }

    async function refresh() {
      var id = begin();
      const status = load("/api/web/status").then(value => acceptStatus(id, value))
        .catch(() => { if (isCurrent(id)) stale(); });
      if (!renderBudget) return status;
      const budget = load("/api/web/cost")
        .then(value => { if (isCurrent(id)) renderBudget(value); })
        .catch(() => { if (isCurrent(id)) renderBudget({ state: "UNAVAILABLE", message: "Расходы не обновлены" }); });
      await Promise.all([status, budget]);
    }

    function afterReview(report) {
      if (superseded(report)) return;
      if (acceptReport(begin(), report)) {
        if (onAccepted) onAccepted(report);
        return refresh();
      }
    }

    return { begin: begin, isCurrent: isCurrent, acceptReport: acceptReport, acceptStatus: acceptStatus,
      refresh: refresh, afterReview: afterReview };
  }

  var api = { acceptsStatus: acceptsStatus, createReviewState: createReviewState };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.ReviewState = api;
})(globalThis);
