(() => {
  "use strict";

  const PALETTES = {
    "lumen-dark": {
      bg: "#0B0F1A", surface: "#141A2A", art: "#1F2640", surface3: "#2A334A",
      border: "#1F2640", text: "#E4E8F2", secondary: "#8A93A8", ring: "#9DB2DC",
      accentText: "#0B0F1A", success: "#88B595"
    },
    "lumen-light": {
      bg: "#F2F4F8", surface: "#E6EBF2", art: "#FFFFFF", surface3: "#D8DEE8",
      border: "#D8DEE8", text: "#0E1422", secondary: "#5A6478", ring: "#5B72A8", focusFill: "#2C3E66",
      accentText: "#F2F4F8", success: "#5A8A6F"
    },
    "hearth-dark": {
      bg: "#131110", surface: "#1B1815", art: "#221E1A", surface3: "#2A2520",
      border: "#2D2722", text: "#F2EBE0", secondary: "#B8AFA1", ring: "#E8956F",
      accentText: "#1F1A14", success: "#92C47A"
    },
    "hearth-light": {
      bg: "#FAF6EF", surface: "#F2ECE0", art: "#FFFFFF", surface3: "#E9E1D2",
      border: "#E0D6C5", text: "#1F1A14", secondary: "#5C5246", ring: "#C26241", focusFill: "#A24E32",
      accentText: "#FAF6EF", success: "#6F9A56"
    },
    "glade-dark": {
      bg: "#0F1612", surface: "#18211B", art: "#243029", surface3: "#2F3D34",
      border: "#243029", text: "#E0E8DC", secondary: "#92A292", ring: "#88AC8E",
      accentText: "#0F1612", success: "#88AC8E"
    },
    "glade-light": {
      bg: "#F4F2EC", surface: "#EAE8DD", art: "#FBFAF6", surface3: "#DDDCC9",
      border: "#D5DCC8", text: "#1A2418", secondary: "#5A6A56", ring: "#4A6B4F",
      accentText: "#F4F2EC", success: "#4A6B4F"
    },
    "filament-dark": {
      bg: "#07070A", surface: "#0E0E14", art: "#1E1E2A", surface3: "#2A2A38",
      border: "#1E1E2A", text: "#F4F4F6", secondary: "#8A8A98", ring: "#FF3D8B",
      accentText: "#07070A", success: "#00E5A5"
    },
    "filament-light": {
      bg: "#F4F4F6", surface: "#E8E8EC", art: "#FFFFFF", surface3: "#D8D8E0",
      border: "#D8D8E0", text: "#0A0A0F", secondary: "#5C5C68", ring: "#C8175E",
      accentText: "#F4F4F6", success: "#007F8C"
    }
  };

  const RADII = {
    sharp: { outer: "0px", inner: "0px" },
    subtle: { outer: "4px", inner: "2px" },
    rounded: { outer: "8px", inner: "5px" },
    soft: { outer: "14px", inner: "10px" },
    large: { outer: "20px", inner: "15px" }
  };

  const SHADOWS = {
    none: { rest: "none", focus: "none" },
    subtle: { rest: "0 2px 6px rgba(0,0,0,0.22)", focus: "0 6px 14px rgba(0,0,0,0.34)" },
    medium: { rest: "0 4px 10px rgba(0,0,0,0.3)", focus: "0 10px 20px rgba(0,0,0,0.44)" },
    deep: { rest: "0 8px 16px rgba(0,0,0,0.4)", focus: "0 16px 32px rgba(0,0,0,0.56)" }
  };

  const FONTS = {
    system: '-apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif',
    atkinson: '"Atkinson Hyperlegible Next", sans-serif',
    inter: '"Inter", sans-serif',
    literata: '"Literata", Georgia, serif',
    "plex-mono": '"IBM Plex Mono", monospace'
  };

  const SECTIONS = {
    watch: {
      header: "Watch · 1/2",
      items: [
        { id: "pkg:org.jellyfin.androidtv", name: "Jellyfin", badge: "JF", artMode: "cover", artTag: "cover · 480x270" },
        { id: "pkg:com.plexapp.android", name: "Plex", badge: "PLEX", artMode: "contain", artTag: "contain · #1F2640" },
        { id: "pkg:com.google.android.youtube.tv", name: "YouTube", badge: "YT", artMode: "stock" },
        { id: "pkg:com.netflix.ninja", name: "Netflix", badge: "NF", artMode: "stock" },
        { id: "pkg:com.spotify.tv.android", name: "Spotify", badge: "SP", artMode: "stock" },
        { id: "pkg:org.videolan.vlc", name: "VLC", badge: "VLC", artMode: "stock" }
      ]
    },
    inputs: {
      header: "Inputs · 2/2",
      items: [
        { id: "input:com.mediatek.tvinput/.hdmi.HDMIInputService/HW1", name: "Apple TV (HDMI 1)", badge: "HDMI 1", artMode: "stock" },
        { id: "input:com.mediatek.tvinput/.hdmi.HDMIInputService/HW2", name: "Switch (HDMI 2)", badge: "HDMI 2", artMode: "stock" },
        { id: "input:com.mediatek.tvinput/.hdmi.HDMIInputService/HW3", name: "HDMI 3", badge: "HDMI 3", artMode: "stock" }
      ]
    }
  };

  const THEME_DEFAULTS = {
    lumen: { radius: "rounded", shadow: "none", font: "inter" },
    hearth: { radius: "soft", shadow: "subtle", font: "literata" },
    glade: { radius: "large", shadow: "none", font: "atkinson" },
    filament: { radius: "sharp", shadow: "none", font: "inter" }
  };

  function backdrop(theme, dark, ring) {
    switch (theme) {
      case "lumen":
        return `radial-gradient(ellipse 58% 103% at 78% 1%, ${ring}${dark ? "26" : "14"}, ${ring}00)`;
      case "hearth":
        return `radial-gradient(ellipse 56% 100% at 16% 6%, ${ring}${dark ? "29" : "1a"}, ${ring}00)`;
      case "glade":
        return `linear-gradient(to bottom, ${ring}00 1%, ${ring}${dark ? "1a" : "12"} 31%, ${ring}00 66%)`;
      case "filament": {
        const blue = dark ? "#00E5FF" : "#007F8C";
        return `linear-gradient(to right, ${ring}00, ${ring} 24%, ${blue} 76%, ${blue}00) top / 100% 2px no-repeat`;
      }
    }
  }

  const state = {
    theme: "lumen",
    colorMode: "dark",
    schedule: false,
    layout: "grid",
    radius: "theme-default",
    shadow: "theme-default",
    font: "theme-default",
    showLabels: true,
    showTitle: true,
    showSubtitle: true,
    section: "watch",
    thumbnails: true,
    focusedIndex: 0
  };

  const screenEl = document.getElementById("tv-screen");
  const gridEl = document.getElementById("tv-grid");
  const headerEl = document.getElementById("tv-header");
  const titleEl = document.getElementById("tv-title");
  const subtitleEl = document.getElementById("tv-subtitle");
  const sectionTitleEl = document.getElementById("tv-section-title");
  const modeTagEl = document.getElementById("tv-mode-tag");
  const syncLabelEl = document.getElementById("tv-sync-label");
  const focusSummaryEl = document.getElementById("tv-focus-summary");
  const jsonOutputEl = document.getElementById("studio-json-output");
  const clockEl = document.getElementById("tv-clock");

  function buildStudioProfile() {
    const profile = {
      $schema: "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json",
      version: 1,
      home: {
        sections: [
          {
            id: "watch",
            title: "Watch",
            items: ["pkg:org.jellyfin.androidtv", "pkg:com.plexapp.android", "pkg:com.google.android.youtube.tv"]
          },
          {
            id: "inputs",
            title: "Inputs",
            items: [
              "input:com.mediatek.tvinput/.hdmi.HDMIInputService/HW1",
              "input:com.mediatek.tvinput/.hdmi.HDMIInputService/HW2"
            ]
          }
        ],
        startFocus: state.section === "inputs" ? "section:inputs" : "section:watch"
      },
      appearance: {
        theme: state.theme,
        colorMode: state.colorMode,
        layout: state.layout
      }
    };

    const header = { title: "Living Room" };
    if (!state.showTitle) header.showTitle = false;
    if (!state.showSubtitle) header.showSubtitle = false;
    profile.home.header = header;

    if (state.font !== "theme-default") {
      profile.appearance.font = state.font;
    }

    const tiles = {};
    if (state.radius !== "theme-default") tiles.radius = state.radius;
    if (state.shadow !== "theme-default") tiles.shadow = state.shadow;
    if (!state.showLabels) tiles.showLabels = false;
    if (Object.keys(tiles).length > 0) {
      profile.appearance.tiles = tiles;
    }

    if (state.thumbnails) {
      profile.items = {
        "pkg:org.jellyfin.androidtv": {
          label: "Jellyfin",
          thumbnail: "assets/jellyfin.webp"
        },
        "pkg:com.plexapp.android": {
          thumbnail: {
            source: "assets/plex-mark.png",
            fit: "contain",
            background: "#1F2640"
          }
        }
      };
    }

    if (state.schedule) {
      profile.schedule = [
        {
          id: "daytime",
          from: "07:00",
          to: "18:30",
          set: { colorMode: "light" }
        }
      ];
    }

    return profile;
  }

  function renderStudio() {
    const effectiveMode = state.schedule ? "light" : state.colorMode;
    const pal = PALETTES[`${state.theme}-${effectiveMode}`];
    const defaults = THEME_DEFAULTS[state.theme];
    const style = (key) => state[key] === "theme-default" ? defaults[key] : state[key];
    const rad = RADII[style("radius")];
    const shd = SHADOWS[style("shadow")];

    screenEl.style.setProperty("--tv-bg", pal.bg);
    screenEl.style.setProperty("--tv-backdrop", backdrop(state.theme, effectiveMode === "dark", pal.ring));
    screenEl.style.setProperty("--tv-focus-fill", pal.focusFill || pal.ring);
    screenEl.style.setProperty("--tv-surface", pal.surface);
    screenEl.style.setProperty("--tv-art", pal.art);
    screenEl.style.setProperty("--tv-surface3", pal.surface3);
    screenEl.style.setProperty("--tv-border", pal.border);
    screenEl.style.setProperty("--tv-text", pal.text);
    screenEl.style.setProperty("--tv-secondary", pal.secondary);
    screenEl.style.setProperty("--tv-ring", pal.ring);
    screenEl.style.setProperty("--tv-accent-text", pal.accentText);
    screenEl.style.setProperty("--tv-success", pal.success);
    screenEl.style.setProperty("--tv-radius-outer", rad.outer);
    screenEl.style.setProperty("--tv-radius-inner", rad.inner);
    screenEl.style.setProperty("--tv-shadow-rest", shd.rest);
    screenEl.style.setProperty("--tv-shadow-focus", shd.focus);
    screenEl.style.setProperty("--tv-font", FONTS[style("font")]);

    const sec = SECTIONS[state.section];
    const items = state.layout === "list" ? sec.items.slice(0, 4) : sec.items;
    if (state.focusedIndex >= items.length) state.focusedIndex = 0;

    gridEl.classList.toggle("is-list", state.layout === "list");
    gridEl.classList.toggle("labels-hidden", !state.showLabels);

    gridEl.innerHTML = "";
    items.forEach((item, idx) => {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "tv-tile" + (idx === state.focusedIndex ? " focused" : "");
      btn.setAttribute("aria-pressed", idx === state.focusedIndex ? "true" : "false");
      btn.setAttribute("aria-label", item.name);

      const art = document.createElement("span");
      art.className = "tv-tile-art";
      if (state.thumbnails && item.artMode === "cover") {
        art.classList.add("art-cover");
        art.innerHTML = `<span>${item.badge}</span><span class="tv-art-tag">${item.artTag}</span>`;
      } else if (state.thumbnails && item.artMode === "contain") {
        art.classList.add("art-contain");
        art.innerHTML = `<span class="tv-art-mark">${item.badge}</span><span class="tv-art-tag">${item.artTag}</span>`;
      } else {
        art.textContent = item.badge;
      }

      const label = document.createElement("span");
      label.className = "tv-tile-label";
      label.textContent = item.name;

      btn.appendChild(art);
      btn.appendChild(label);
      btn.addEventListener("click", () => {
        state.focusedIndex = idx;
        renderStudio();
      });
      gridEl.appendChild(btn);
    });

    const focusedItem = items[state.focusedIndex];
    const hiddenLabelReadout = !state.showLabels && state.layout === "grid";

    titleEl.hidden = !state.showTitle;
    if (hiddenLabelReadout) {
      subtitleEl.hidden = false;
      subtitleEl.textContent = `${focusedItem.name} · Hold OK to move`;
      subtitleEl.classList.add("focused-readout");
    } else if (state.showSubtitle) {
      subtitleEl.hidden = false;
      subtitleEl.textContent = "Press OK to open · Hold OK to move";
      subtitleEl.classList.remove("focused-readout");
    } else {
      subtitleEl.hidden = true;
      subtitleEl.classList.remove("focused-readout");
    }
    headerEl.hidden = titleEl.hidden && subtitleEl.hidden;

    sectionTitleEl.textContent = sec.header;
    modeTagEl.textContent = `${state.theme.toUpperCase()} · ${effectiveMode.toUpperCase()}${state.schedule ? " (SCHEDULED)" : ""}`;
    clockEl.textContent = state.schedule ? "13:15" : "19:45";
    syncLabelEl.textContent = state.schedule ? "Daytime until 18:30" : "Offline · v1";
    focusSummaryEl.textContent = `Focused: ${focusedItem.name}`;

    jsonOutputEl.textContent = JSON.stringify(buildStudioProfile(), null, 2);
  }

  document.querySelectorAll("[data-control]").forEach((group) => {
    const key = group.getAttribute("data-control");
    group.querySelectorAll("button[data-value]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const raw = btn.getAttribute("data-value");
        state[key] = raw === "true" ? true : raw === "false" ? false : raw;
        if (key === "colorMode") {
          state.schedule = false;
          document.getElementById("toggle-schedule").setAttribute("aria-pressed", "false");
        }
        group.querySelectorAll("button[data-value]").forEach((b) => {
          b.setAttribute("aria-pressed", b === btn ? "true" : "false");
        });
        renderStudio();
      });
    });
  });

  document.getElementById("toggle-schedule").addEventListener("click", (e) => {
    state.schedule = !state.schedule;
    e.currentTarget.setAttribute("aria-pressed", String(state.schedule));
    renderStudio();
  });

  document.getElementById("toggle-header-title").addEventListener("click", (e) => {
    state.showTitle = !state.showTitle;
    e.currentTarget.setAttribute("aria-pressed", String(state.showTitle));
    renderStudio();
  });

  document.getElementById("toggle-header-subtitle").addEventListener("click", (e) => {
    state.showSubtitle = !state.showSubtitle;
    e.currentTarget.setAttribute("aria-pressed", String(state.showSubtitle));
    renderStudio();
  });

  document.getElementById("toggle-thumbnails").addEventListener("click", (e) => {
    state.thumbnails = !state.thumbnails;
    e.currentTarget.setAttribute("aria-pressed", String(state.thumbnails));
    renderStudio();
  });

  document.querySelectorAll("button[data-section]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.section = btn.getAttribute("data-section");
      state.focusedIndex = 0;
      document.querySelectorAll("button[data-section]").forEach((b) => {
        b.setAttribute("aria-pressed", b === btn ? "true" : "false");
      });
      renderStudio();
    });
  });

  screenEl.addEventListener("keydown", (e) => {
    const sec = SECTIONS[state.section];
    const items = state.layout === "list" ? sec.items.slice(0, 4) : sec.items;
    const cols = state.layout === "list" ? 1 : 3;
    let next = state.focusedIndex;
    if (e.key === "ArrowRight") next = Math.min(items.length - 1, state.focusedIndex + 1);
    else if (e.key === "ArrowLeft") next = Math.max(0, state.focusedIndex - 1);
    else if (e.key === "ArrowDown") {
      if (state.focusedIndex + cols < items.length) {
        next = state.focusedIndex + cols;
      } else if (state.section === "watch") {
        state.section = "inputs";
        state.focusedIndex = 0;
        document.querySelectorAll("button[data-section]").forEach((b) => {
          b.setAttribute("aria-pressed", b.getAttribute("data-section") === "inputs" ? "true" : "false");
        });
        e.preventDefault();
        renderStudio();
        return;
      }
    } else if (e.key === "ArrowUp") {
      if (state.focusedIndex - cols >= 0) {
        next = state.focusedIndex - cols;
      } else if (state.section === "inputs") {
        state.section = "watch";
        state.focusedIndex = 0;
        document.querySelectorAll("button[data-section]").forEach((b) => {
          b.setAttribute("aria-pressed", b.getAttribute("data-section") === "watch" ? "true" : "false");
        });
        e.preventDefault();
        renderStudio();
        return;
      }
    } else {
      return;
    }
    e.preventDefault();
    state.focusedIndex = next;
    renderStudio();
  });

  // Progressive example tabs
  const tabs = Array.from(document.querySelectorAll(".tab-btn"));
  tabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      tabs.forEach((t) => {
        const active = t === tab;
        t.setAttribute("aria-selected", String(active));
        const panel = document.getElementById(t.getAttribute("aria-controls"));
        if (panel) panel.hidden = !active;
      });
    });
  });

  function wireCopy(btn, getText) {
    if (!btn) return;
    btn.addEventListener("click", async () => {
      const original = btn.textContent;
      try {
        await navigator.clipboard.writeText(getText());
        btn.textContent = "Copied";
      } catch {
        btn.textContent = "Copy ready";
      }
      setTimeout(() => {
        btn.textContent = original;
      }, 1500);
    });
  }

  wireCopy(document.getElementById("copy-studio-json"), () => jsonOutputEl.textContent);
  wireCopy(document.getElementById("copy-schema-url"), () => document.getElementById("schema-url-text").textContent.trim());
  document.querySelectorAll("[data-copy-target]").forEach((btn) => {
    const id = btn.getAttribute("data-copy-target");
    wireCopy(btn, () => document.getElementById(id).textContent.trim());
  });

  renderStudio();
})();
