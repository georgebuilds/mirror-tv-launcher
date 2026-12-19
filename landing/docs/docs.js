(() => {
  "use strict";

  const input = document.getElementById("key-search");
  const statusEl = document.getElementById("search-status");
  const resultsEl = document.getElementById("search-results");
  const cards = Array.from(document.querySelectorAll(".ref-card"));
  const groups = Array.from(document.querySelectorAll(".ref-group"));
  let activeIdx = -1;
  let visibleCards = cards;

  function renderSearch(query) {
    const q = query.trim().toLowerCase();
    activeIdx = -1;
    resultsEl.innerHTML = "";

    if (!q) {
      cards.forEach((c) => { c.hidden = false; });
      groups.forEach((g) => { g.hidden = false; });
      visibleCards = cards;
      statusEl.textContent = `${cards.length} schema keys indexed (press / to search)`;
      return;
    }

    const terms = q.split(/\s+/).filter(Boolean);
    visibleCards = [];
    cards.forEach((card) => {
      const hay = card.getAttribute("data-search") || "";
      const match = terms.every((t) => hay.includes(t));
      card.hidden = !match;
      if (match) visibleCards.push(card);
    });

    groups.forEach((group) => {
      const anyVisible = Array.from(group.querySelectorAll(".ref-card")).some((c) => !c.hidden);
      group.hidden = !anyVisible;
    });

    statusEl.textContent = visibleCards.length === 0
      ? `No keys match "${query.trim()}".`
      : `${visibleCards.length} matching key${visibleCards.length === 1 ? "" : "s"}`;

    visibleCards.slice(0, 8).forEach((card, idx) => {
      const li = document.createElement("li");
      const a = document.createElement("a");
      a.href = `#${card.id}`;
      a.textContent = card.getAttribute("data-key-path");
      a.addEventListener("click", () => {
        activeIdx = idx;
      });
      li.appendChild(a);
      resultsEl.appendChild(li);
    });
  }

  function highlightResult() {
    const links = Array.from(resultsEl.querySelectorAll("a"));
    links.forEach((a, idx) => a.classList.toggle("active", idx === activeIdx));
  }

  if (input) {
    input.addEventListener("input", () => renderSearch(input.value));
    input.addEventListener("keydown", (e) => {
      const links = Array.from(resultsEl.querySelectorAll("a"));
      if (e.key === "Escape") {
        input.value = "";
        renderSearch("");
        input.blur();
      } else if (e.key === "ArrowDown" && links.length > 0) {
        e.preventDefault();
        activeIdx = (activeIdx + 1) % links.length;
        highlightResult();
      } else if (e.key === "ArrowUp" && links.length > 0) {
        e.preventDefault();
        activeIdx = activeIdx <= 0 ? links.length - 1 : activeIdx - 1;
        highlightResult();
      } else if (e.key === "Enter" && links.length > 0) {
        e.preventDefault();
        const target = links[activeIdx >= 0 ? activeIdx : 0];
        if (target) {
          window.location.hash = target.getAttribute("href");
          const el = document.getElementById(target.getAttribute("href").slice(1));
          if (el) el.scrollIntoView({ behavior: "smooth", block: "start" });
        }
      }
    });
  }

  document.addEventListener("keydown", (e) => {
    if (e.key === "/" && document.activeElement !== input &&
        !/INPUT|TEXTAREA|SELECT/.test(document.activeElement?.tagName || "")) {
      e.preventDefault();
      if (input) {
        input.focus();
        input.select();
      }
    }
  });

  renderSearch("");
})();
