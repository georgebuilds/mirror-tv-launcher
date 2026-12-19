/*
 * Interactive Mirror TV home screen specimen.
 * Palette values match app/src/main/kotlin/com/georgebuilds/tvhome/pilot/HomePalette.kt.
 */
(() => {
  const PALETTES = {
    lumen: {
      dark: {
        bg: '#0b0f1a',
        surface: '#141a2a',
        art: '#1f2640',
        surface3: '#2a334a',
        border: '#1f2640',
        text: '#e4e8f2',
        sec: '#8a93a8',
        ter: '#5a6478',
        ring: '#9db2dc',
        accentText: '#0b0f1a',
        ok: '#88b595',
      },
      light: {
        bg: '#f2f4f8',
        surface: '#e6ebf2',
        art: '#ffffff',
        surface3: '#d8dee8',
        border: '#d8dee8',
        text: '#0e1422',
        sec: '#5a6478',
        ter: '#8a93a8',
        ring: '#5b72a8',
        accentText: '#f2f4f8',
        ok: '#5a8a6f',
      },
    },
    hearth: {
      dark: {
        bg: '#131110',
        surface: '#1b1815',
        art: '#221e1a',
        surface3: '#2a2520',
        border: '#2d2722',
        text: '#f2ebe0',
        sec: '#b8afa1',
        ter: '#6f665b',
        ring: '#e8956f',
        accentText: '#1f1a14',
        ok: '#92c47a',
      },
      light: {
        bg: '#faf6ef',
        surface: '#f2ece0',
        art: '#ffffff',
        surface3: '#e9e1d2',
        border: '#e0d6c5',
        text: '#1f1a14',
        sec: '#5c5246',
        ter: '#9a8e7e',
        ring: '#c26241',
        accentText: '#faf6ef',
        ok: '#6f9a56',
      },
    },
    glade: {
      dark: {
        bg: '#0f1612',
        surface: '#18211b',
        art: '#243029',
        surface3: '#2f3d34',
        border: '#243029',
        text: '#e0e8dc',
        sec: '#92a292',
        ter: '#6a776a',
        ring: '#88ac8e',
        accentText: '#0f1612',
        ok: '#88ac8e',
      },
      light: {
        bg: '#f4f2ec',
        surface: '#eae8dd',
        art: '#fbfaf6',
        surface3: '#dddcc9',
        border: '#d5dcc8',
        text: '#1a2418',
        sec: '#5a6a56',
        ter: '#88947d',
        ring: '#4a6b4f',
        accentText: '#f4f2ec',
        ok: '#4a6b4f',
      },
    },
    filament: {
      dark: {
        bg: '#07070a',
        surface: '#0e0e14',
        art: '#1e1e2a',
        surface3: '#2a2a38',
        border: '#1e1e2a',
        text: '#f4f4f6',
        sec: '#8a8a98',
        ter: '#5a5a68',
        ring: '#ff3d8b',
        accentText: '#07070a',
        ok: '#00e5a5',
      },
      light: {
        bg: '#f4f4f6',
        surface: '#e8e8ec',
        art: '#ffffff',
        surface3: '#d8d8e0',
        border: '#d8d8e0',
        text: '#0a0a0f',
        sec: '#5c5c68',
        ter: '#9090a0',
        ring: '#c8175e',
        accentText: '#f4f4f6',
        ok: '#007f8c',
      },
    },
  };

  let currentTheme = 'lumen';
  let currentMode = 'dark';
  let currentLayout = 'grid';
  let lastTileIndex = 0;

  const screen = document.getElementById('tv-screen');
  const grid = document.getElementById('tv-grid');
  const statusLabel = document.getElementById('tv-status-label');
  const liveStatus = document.getElementById('tv-live-status');
  const modeBtn = document.getElementById('toggle-mode');
  const layoutBtn = document.getElementById('toggle-layout');
  const themeButtons = Array.from(document.querySelectorAll('[data-theme]'));
  const railButtons = Array.from(document.querySelectorAll('.tv-rail-btn'));
  const tiles = Array.from(document.querySelectorAll('.tv-tile'));
  const focusables = [...railButtons, ...tiles];

  if (!screen || !grid || !statusLabel || !modeBtn || !layoutBtn) return;

  function applyPalette(announce = false) {
    const p = PALETTES[currentTheme][currentMode];
    screen.style.setProperty('--m-bg', p.bg);
    screen.style.setProperty('--m-surface', p.surface);
    screen.style.setProperty('--m-art', p.art);
    screen.style.setProperty('--m-surface3', p.surface3);
    screen.style.setProperty('--m-border', p.border);
    screen.style.setProperty('--m-text', p.text);
    screen.style.setProperty('--m-sec', p.sec);
    screen.style.setProperty('--m-ter', p.ter);
    screen.style.setProperty('--m-ring', p.ring);
    screen.style.setProperty('--m-accent-text', p.accentText);
    screen.style.setProperty('--m-ok', p.ok);
    screen.dataset.theme = currentTheme;
    screen.dataset.mode = currentMode;
    screen.dataset.layout = currentLayout;

    const summary = `${currentTheme.toUpperCase()} · ${currentMode.toUpperCase()} · ${currentLayout.toUpperCase()}`;
    statusLabel.textContent = summary;
    if (announce && liveStatus) {
      liveStatus.textContent = `Preview updated to ${currentTheme} ${currentMode} ${currentLayout} view.`;
    }
  }

  function setFocusedItem(target, moveDomFocus = false) {
    focusables.forEach((el) => {
      const active = el === target;
      el.classList.toggle('focused', active);
      el.setAttribute('aria-pressed', String(active));
    });
    const tileIdx = tiles.indexOf(target);
    if (tileIdx >= 0) {
      lastTileIndex = tileIdx;
    }
    if (moveDomFocus) {
      target.focus();
    }
  }

  function gridColumns() {
    if (currentLayout === 'list') return 1;
    const cols = getComputedStyle(grid).gridTemplateColumns.split(' ').filter(Boolean).length;
    return Math.max(1, cols);
  }

  themeButtons.forEach((btn) => {
    btn.addEventListener('click', () => {
      const next = btn.dataset.theme;
      if (!next || !PALETTES[next]) return;
      currentTheme = next;
      themeButtons.forEach((b) => b.setAttribute('aria-pressed', String(b === btn)));
      applyPalette(true);
    });
  });

  modeBtn.addEventListener('click', () => {
    currentMode = currentMode === 'dark' ? 'light' : 'dark';
    modeBtn.textContent = currentMode === 'dark' ? 'Dark' : 'Light';
    modeBtn.setAttribute('aria-pressed', String(currentMode === 'dark'));
    modeBtn.setAttribute('aria-label', `Color mode: ${currentMode === 'dark' ? 'Dark' : 'Light'}`);
    applyPalette(true);
  });

  layoutBtn.addEventListener('click', () => {
    currentLayout = currentLayout === 'grid' ? 'list' : 'grid';
    grid.classList.toggle('is-list', currentLayout === 'list');
    layoutBtn.textContent = currentLayout === 'list' ? 'List' : 'Grid';
    layoutBtn.setAttribute('aria-pressed', String(currentLayout === 'list'));
    layoutBtn.setAttribute('aria-label', `Layout: ${currentLayout === 'list' ? 'List' : 'Grid'}`);
    applyPalette(true);
  });

  focusables.forEach((item) => {
    item.addEventListener('click', () => setFocusedItem(item));
    item.addEventListener('focus', () => setFocusedItem(item));
    item.addEventListener('keydown', (event) => {
      const key = event.key;
      if (!['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(key)) return;
      event.preventDefault();

      const railIdx = railButtons.indexOf(item);
      if (railIdx >= 0) {
        if (key === 'ArrowDown' && railIdx < railButtons.length - 1) {
          setFocusedItem(railButtons[railIdx + 1], true);
        } else if (key === 'ArrowUp' && railIdx > 0) {
          setFocusedItem(railButtons[railIdx - 1], true);
        } else if (key === 'ArrowRight' && tiles[lastTileIndex]) {
          setFocusedItem(tiles[lastTileIndex], true);
        }
        return;
      }

      const tileIdx = tiles.indexOf(item);
      if (tileIdx < 0) return;
      const cols = gridColumns();
      const row = Math.floor(tileIdx / cols);
      const col = tileIdx % cols;

      if (key === 'ArrowLeft') {
        if (col === 0) {
          const targetRail = railButtons[Math.min(row, railButtons.length - 1)];
          if (targetRail) setFocusedItem(targetRail, true);
        } else {
          setFocusedItem(tiles[tileIdx - 1], true);
        }
      } else if (key === 'ArrowRight') {
        if (col + 1 < cols && tileIdx + 1 < tiles.length) {
          setFocusedItem(tiles[tileIdx + 1], true);
        }
      } else if (key === 'ArrowUp') {
        if (tileIdx - cols >= 0) {
          setFocusedItem(tiles[tileIdx - cols], true);
        }
      } else if (key === 'ArrowDown') {
        if (tileIdx + cols < tiles.length) {
          setFocusedItem(tiles[tileIdx + cols], true);
        }
      }
    });
  });

  applyPalette(false);

  const copyBtn = document.getElementById('copy-schema-btn');
  const copyStatus = document.getElementById('copy-schema-status');
  if (copyBtn) {
    let resetTimer = null;
    const defaultLabel = copyBtn.textContent || 'Copy URL';

    function fallbackCopy(text) {
      const area = document.createElement('textarea');
      area.value = text;
      area.setAttribute('readonly', '');
      area.style.position = 'fixed';
      area.style.opacity = '0';
      document.body.appendChild(area);
      area.select();
      let copied = false;
      try {
        copied = document.execCommand('copy');
      } catch {
        copied = false;
      }
      document.body.removeChild(area);
      return copied;
    }

    function markCopied(ok) {
      if (resetTimer) clearTimeout(resetTimer);
      copyBtn.classList.toggle('is-copied', ok);
      copyBtn.textContent = ok ? 'Copied' : 'Copy failed';
      if (copyStatus) {
        copyStatus.textContent = ok
          ? 'Schema URL copied to clipboard.'
          : 'Could not copy schema URL. Select the link text manually.';
      }
      resetTimer = setTimeout(() => {
        copyBtn.classList.remove('is-copied');
        copyBtn.textContent = defaultLabel;
      }, 2000);
    }

    copyBtn.addEventListener('click', async () => {
      const text = copyBtn.dataset.copyText || '';
      if (!text) return;
      try {
        if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
          await navigator.clipboard.writeText(text);
          markCopied(true);
          return;
        }
      } catch {
        // Fall through to execCommand fallback for file:// or restricted contexts.
      }
      markCopied(fallbackCopy(text));
    });
  }
})();
