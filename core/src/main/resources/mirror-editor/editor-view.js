/*
 * The phone editor's screens. MirrorEditorModel holds the rules. The clock and the request function
 * come from options.env so that tests can control them. All names are written with textContent.
 */
(function (root) {
  'use strict';
  var Model = root.MirrorEditorModel;
  var STORAGE_KEY = 'mirror-editor';
  var ENDED_STATUSES = [403, 410, 429];
  var REJECTED_STATUSES = [400, 411, 413, 415];
  var TABS = [['apps', 'Apps'], ['look', 'Look'], ['rest', 'Screen rest']];
  var PREVIEW_RAIL = ['Device settings', 'All apps', 'Layout profile'];
  var TEXT = {
    note: 'Changes stay on this phone until you send them. You approve them on the TV.',
    loading: 'Reading your TV\u2019s Home\u2026',
    loadFailed: 'Couldn\u2019t load your Home from the TV.',
    empty: 'Nothing on Home. Your apps stay in All apps.',
    tvChanged: 'The TV\u2019s layout changed since then, so those edits were not carried over.',
    unreachable: 'Can\u2019t reach the TV. Your changes are safe on this phone. If the session was stopped on the TV, start a new one there.',
    idle: 'The TV closes this session in 1 minute.',
    cap: 'The TV closes this session in 2 minutes. Send now or save a copy.',
    conflict: 'Another phone sent just before you. Your changes were not sent.',
    rejected: 'The TV could not use these changes. Your changes are still here.',
    noAnswer: 'Couldn\u2019t send. The TV isn\u2019t answering: the session may have ended, or another phone may have sent first. Your changes are still here.',
    secondPhone: 'Another phone is also editing. Whoever sends first wins.',
    replace: 'Opening the saved copy replaces the changes on this phone.',
    opened: 'Saved copy opened. Nothing changes on the TV until you send it.',
    openedSame: 'Saved copy opened. It matches the TV\u2019s layout.',
    openedStatus: 'Opened in the editor above. Nothing is sent until you choose Review & send.',
    openEarly: 'The editor has not loaded your TV\u2019s Home yet.',
    openLate: 'This session is closed. On the TV, choose Edit on your phone, then open the saved copy on the new page.',
    openFormat: 'The editor can\u2019t open this file. Send it to the TV to see what is wrong with it.',
    openOld: 'This file uses an older format, so the editor can\u2019t open it. You can still send it to the TV.',
    emptyWarning: 'Home will be empty. Every app stays in All apps.',
    reviewHint: 'Nothing changes on the TV yet. You will see a preview there and choose Apply.',
    renameHint: 'Leave it empty to use the TV name.',
    long: 'Use 32 characters or fewer (some emoji count as two).',
    char: 'This has a character the TV can\u2019t show. Some combined emoji aren\u2019t supported.',
    count: 'You can rename up to 256 items.',
    roughPreview: 'Rough preview. The TV shows the real one before anything changes.',
    layoutNote: 'Grid is three across. List is one column.',
    railNote: 'The column with Device settings and All apps.',
    panelNote: 'Edit them in the profile file.',
    restNote: 'After the remote has been idle on Home, Mirror dims to a resting screen.'
  };

  function sessionStore(win) {
    try {
      return win.sessionStorage;
    } catch (error) {
      return null;
    }
  }

  function start(options) {
    var env = options.env || {};
    var host = options.root;
    var chip = options.chip;
    var base = options.base;
    var doc = host.ownerDocument;
    var win = doc.defaultView;
    var now = env.now || function () { return Date.now(); };
    var request = env.request || function (url, init) { return win.fetch(url, init); };
    var storage = env.storage || sessionStore(win);

    var state = {
      phase: 'loading',
      tab: 'apps',
      model: null,
      draft: null,
      baseText: '',
      storedChanges: false,
      selected: null,
      moving: false,
      snapshot: null,
      toast: null,
      tvChanged: false,
      unreachable: false,
      limits: null,
      time: { idleWarning: false, capWarning: false },
      sending: false,
      sendError: null,
      devices: 0
    };
    var lastSent = 0;
    var pendingKeepalive = null;
    var toastTimer = null;
    var sheetOpener = null;
    var reviewPhones = null;

    function el(tag, attributes) {
      var node = doc.createElement(tag);
      Object.keys(attributes || {}).forEach(function (key) {
        var value = attributes[key];
        if (value === null || value === undefined || value === false) return;
        if (key === 'onclick') node.addEventListener('click', value);
        else if (key === 'text') node.textContent = value;
        else node.setAttribute(key, value === true ? '' : value);
      });
      for (var i = 2; i < arguments.length; i++) {
        if (arguments[i]) node.append(arguments[i]);
      }
      return node;
    }

    function button(label, key, action, style, attributes) {
      var all = { type: 'button', 'class': style || 'btn', 'data-focus': key, onclick: action, text: label };
      Object.keys(attributes || {}).forEach(function (name) { all[name] = attributes[name]; });
      return el('button', all);
    }

    var notices = el('div', { 'class': 'notices' });
    var tabs = el('div', { 'class': 'tabs', role: 'tablist', 'aria-label': 'Editor sections', hidden: true });
    var main = el('div', { 'class': 'main', id: 'editor-panel' });
    var dock = el('div', { 'class': 'dock' });
    var sheetLayer = el('div', { 'class': 'overlay', hidden: true });
    var alertLayer = el('div', { 'class': 'overlay', hidden: true });
    var live = el('div', { 'class': 'sr', role: 'status', 'aria-live': 'polite' });
    host.append(notices, tabs, main, dock, sheetLayer, alertLayer, live);

    function announce(text) {
      live.textContent = text;
    }

    function find(key) {
      // The whole document: a sheet opened from the file controls returns focus to its button there.
      return key ? doc.querySelector('[data-focus="' + key.replace(/["\\]/g, '\\$&') + '"]') : null;
    }

    function focusKey(key) {
      var target = find(key);
      if (target) target.focus();
    }

    function entries() {
      return state.model.entries;
    }

    function entryById(id) {
      return entries().find(function (entry) { return entry.id === id; });
    }

    function nameOf(entry) {
      return Model.displayName(state.draft, entry, entries());
    }

    function visible() {
      return Model.visibleEntries(state.draft, entries());
    }

    function positionOf(id) {
      return visible().findIndex(function (entry) { return entry.id === id; }) + 1;
    }

    function pageName(position) {
      var page = Math.floor((position - 1) / state.model.limits.pageSize) + 1;
      return page === 1 ? 'First screen' : 'Page ' + page;
    }

    function columns() {
      return state.model.limits.columns[state.draft.layout || 'grid'] || 3;
    }

    function changes() {
      return Model.changes(state.model.base, state.draft, entries());
    }

    function hasChanges() {
      return state.model ? changes().length > 0 : state.storedChanges;
    }

    function persist() {
      if (!storage) return;
      try {
        storage.setItem(STORAGE_KEY, JSON.stringify({ base: state.baseText, draft: state.draft }));
      } catch (error) {
        // The draft stays in memory when the browser refuses storage.
      }
    }

    function stored() {
      try {
        var value = storage && JSON.parse(storage.getItem(STORAGE_KEY));
        return value && value.draft && typeof value.base === 'string' ? value : null;
      } catch (error) {
        return null;
      }
    }

    function forget() {
      try {
        if (storage) storage.removeItem(STORAGE_KEY);
      } catch (error) {
        // Nothing was stored.
      }
    }

    function saveCopy() {
      var blob = new win.Blob([JSON.stringify(state.draft, null, 2) + '\n'], { type: 'application/json' });
      var url = win.URL.createObjectURL(blob);
      var link = el('a', { href: url, download: 'mirror-layout.json' });
      doc.body.append(link);
      link.click();
      link.remove();
      win.setTimeout(function () { win.URL.revokeObjectURL(url); }, 30000);
    }

    function saveCopyButton(style) {
      return button('Save a copy', 'save-copy', saveCopy, style || 'btn quiet wide');
    }

    function setToast(text, undo) {
      win.clearTimeout(toastTimer);
      state.toast = text ? { text: text, undo: undo } : null;
      if (text) {
        announce(text);
        toastTimer = win.setTimeout(function () {
          state.toast = null;
          if (state.phase === 'editing') renderDock();
        }, 8000);
      }
    }

    function deselect() {
      state.selected = null;
      state.moving = false;
      state.snapshot = null;
    }

    function apply(draft) {
      state.draft = draft;
      persist();
    }

    // Selection and moving

    function select(id) {
      state.selected = id;
      state.moving = false;
      state.snapshot = state.draft;
      setToast(null);
      render('tile:' + id);
    }

    function moveSelected(index) {
      var id = state.selected;
      apply(Model.moveTo(state.draft, entries(), id, index));
      announce(nameOf(entryById(id)) + ' moved to position ' + positionOf(id) + '.');
    }

    function drop(index) {
      var id = state.selected;
      moveSelected(index);
      deselect();
      render('tile:' + id);
    }

    function cancelMove() {
      var id = state.selected;
      deselect();
      render('tile:' + id);
    }

    function onTile(id) {
      if (state.moving) {
        if (id === state.selected) cancelMove();
        else drop(positionOf(id) - 1);
      } else if (state.selected === id) {
        deselect();
        render('tile:' + id);
      } else {
        select(id);
      }
    }

    function onTileKey(event) {
      var id = event.currentTarget.getAttribute('data-id');
      if (id !== state.selected) return;
      var step = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -columns(), ArrowDown: columns() }[event.key];
      if (!step) return;
      event.preventDefault();
      moveSelected(positionOf(id) - 1 + step);
      render('tile:' + id);
    }

    function hide(id) {
      var entry = entryById(id);
      var before = state.draft;
      var position = positionOf(id);
      apply(Model.toggle(state.draft, entry, entries()));
      deselect();
      setToast(nameOf(entry) + ' hidden from Home. It is still installed and in All apps.', function () {
        apply(before);
        setToast(null);
        render('tile:' + id);
      });
      var rest = visible();
      var next = rest[Math.min(position, rest.length) - 1];
      render(next ? 'tile:' + next.id : 'add:' + id);
    }

    function add(id) {
      apply(Model.toggle(state.draft, entryById(id), entries()));
      deselect();
      var position = positionOf(id);
      setToast('Added at position ' + position + ' (' + pageName(position) + ').');
      render('tile:' + id);
    }

    // Sheets

    function closeSheet() {
      sheetLayer.hidden = true;
      sheetLayer.textContent = '';
      sheetLayer.removeAttribute('data-kind');
      state.sendError = null;
      focusKey(sheetOpener);
    }

    function openSheet(kind, label, content, role) {
      sheetLayer.textContent = '';
      sheetLayer.setAttribute('data-kind', kind);
      sheetLayer.append(el('div', { 'class': 'sheet', role: role || 'dialog', 'aria-modal': 'true', 'aria-label': label }, content));
      sheetLayer.hidden = false;
    }

    function openRename(id) {
      var entry = entryById(id);
      sheetOpener = 'tile:' + id;
      var input = el('input', {
        'class': 'field', id: 'rename', type: 'text', value: nameOf(entry), autocomplete: 'off',
        'data-focus': 'rename-input', 'aria-describedby': 'rename-message'
      });
      var counter = el('span', { 'class': 'counter' });
      var message = el('p', { 'class': 'message', id: 'rename-message', role: 'alert' });
      var save = button('Save name', 'rename-save', function () { commit(input.value); }, 'btn wide');

      function check() {
        var result = Model.rename(state.draft, entry, input.value, entries());
        var other = result.error ? null : Model.duplicateName(state.draft, entries(), id, input.value);
        var text = result.error ? TEXT[result.error] : other ? 'Another item is also called ' + other + '.' : '';
        counter.textContent = Model.trimLabel(input.value).length + '/' + state.model.limits.labelLength;
        message.textContent = text;
        message.className = 'message' + (result.error ? ' err' : text ? ' warn' : '');
        input.setAttribute('aria-invalid', result.error ? 'true' : 'false');
        save.disabled = !!result.error;
      }

      function commit(value) {
        var result = Model.rename(state.draft, entry, value, entries());
        if (result.error) return check();
        apply(result.draft);
        state.snapshot = state.draft;
        closeSheet();
        render('tile:' + id);
        announce('Name saved: ' + nameOf(entry) + '.');
      }

      input.addEventListener('input', check);
      input.addEventListener('keydown', function (event) {
        if (event.key === 'Enter') {
          event.preventDefault();
          commit(input.value);
        }
      });
      openSheet('rename', 'Rename ' + nameOf(entry), el('div', {},
        el('label', { 'class': 'big', 'for': 'rename', text: 'Name on your TV' }),
        input,
        el('p', { 'class': 'hint row' }, el('span', { text: 'TV name: ' + entry.tvName }), counter),
        message,
        el('p', { 'class': 'hint', text: TEXT.renameHint }),
        el('div', { 'class': 'stack' },
          save,
          el('div', { 'class': 'row2' },
            button('Use TV name', 'rename-default', function () { commit(''); }, 'btn quiet'),
            button('Cancel', 'rename-cancel', closeSheet, 'btn quiet')))));
      check();
      input.focus();
      input.select();
    }

    function changeList(lines) {
      var list = el('ul', { 'class': 'changes' });
      lines.forEach(function (line) {
        list.append(el('li', { text: line.title }, line.detail && el('span', { text: line.detail })));
      });
      return list;
    }

    function renderReview(focus) {
      var sending = state.sending;
      var error = state.sendError;
      var label = sending ? 'Sending to your TV\u2026' : error ? 'Try sending again' : 'Send to TV';
      reviewPhones = el('div', { 'class': 'toast warn', text: TEXT.secondPhone, hidden: state.devices <= 1 });
      openSheet('review', 'Review changes', el('div', {},
        el('p', { 'class': 'big', text: 'Review changes' }),
        changeList(changes()),
        visible().length === 0 && el('div', { 'class': 'toast warn', text: TEXT.emptyWarning }),
        reviewPhones,
        error && el('div', { 'class': 'toast err', role: 'alert', text: error === 'rejected' ? TEXT.rejected : TEXT.noAnswer }),
        error === 'unreachable' && saveCopyButton(),
        el('div', { 'class': 'stack' },
          button(label, 'send', send, 'btn wide', { disabled: sending }),
          el('div', { 'class': 'row2' },
            button('Keep editing', 'keep-editing', closeSheet, 'btn quiet', { disabled: sending }),
            button('Discard changes', 'discard', discard, 'btn quiet', { disabled: sending }))),
        el('p', { 'class': 'hint', text: TEXT.reviewHint })));
      focusKey(focus || 'send');
    }

    function openReview() {
      sheetOpener = 'review';
      state.sendError = null;
      deselect();
      setToast(null);
      render();
      renderReview();
    }

    function discard() {
      apply(Model.copy(state.model.base));
      closeSheet();
      render('review');
      announce('Changes discarded.');
    }

    // Saved copies

    /** Puts a saved copy in the editor, asking first when that would replace other changes. */
    function openCopy(answer) {
      if (state.phase !== 'editing') {
        answer.message = state.phase === 'loading' || state.phase === 'failed' ? TEXT.openEarly : TEXT.openLate;
        return;
      }
      var result = Model.openCopy(answer.text, state.model.base, entries());
      if (result.error) {
        answer.message = result.error === 'old' ? TEXT.openOld : TEXT.openFormat;
        return;
      }
      answer.ok = true;
      sheetOpener = 'open-copy';

      function replace() {
        apply(result.draft);
        state.tab = 'apps';
        deselect();
        setToast(changes().length ? TEXT.opened : TEXT.openedSame);
        render('tab:apps');
      }

      if (changes().length && Model.changes(state.draft, result.draft, entries()).length) {
        openSheet('replace', 'Replace your changes?', el('div', {},
          el('p', { 'class': 'big', text: 'Replace your changes?' }),
          el('p', { 'class': 'p', text: TEXT.replace }),
          el('div', { 'class': 'stack' },
            button('Open saved copy', 'open-replace', function () {
              closeSheet();
              replace();
            }, 'btn wide'),
            button('Keep my changes', 'open-keep', closeSheet, 'btn quiet wide'))), 'alertdialog');
        focusKey('open-keep');
      } else {
        replace();
        answer.message = TEXT.openedStatus;
      }
    }

    // Prompts

    function closeIdle() {
      alertLayer.hidden = true;
      alertLayer.textContent = '';
    }

    /** The idle warning sits above any sheet, so it does not discard what is open. */
    function openStillEditing() {
      var keep = button('Keep editing', 'still-editing', function () {
        closeIdle();
        keepalive();
      }, 'btn wide');
      alertLayer.textContent = '';
      alertLayer.append(el('div', { 'class': 'sheet', role: 'alertdialog', 'aria-modal': 'true', 'aria-label': 'Still editing?' },
        el('p', { 'class': 'big', text: 'Still editing?' }), el('p', { 'class': 'p', text: TEXT.idle }), keep));
      alertLayer.hidden = false;
      keep.focus();
    }

    function openCarried(draft, count) {
      function choose(next) {
        sheetOpener = null;
        closeSheet();
        if (next) apply(Model.copy(next));
        render('review');
      }
      openSheet('carried', 'Pick up where you left off?', el('div', {},
        el('p', { 'class': 'big', text: 'Pick up where you left off?' }),
        el('p', { 'class': 'p', text: 'You sent ' + (count === 1 ? '1 change that was' : count + ' changes that were') + ' not applied.' }),
        el('div', { 'class': 'stack' },
          button('Continue', 'carried-continue', function () { choose(draft); }, 'btn wide'),
          button('Start fresh', 'carried-fresh', function () { choose(null); }, 'btn quiet wide'))), 'alertdialog');
      focusKey('carried-continue');
    }

    // Screens

    function tile(item, total) {
      var entry = item.entry;
      var name = nameOf(entry);
      var selected = state.selected === entry.id;
      var sub = name !== entry.tvName ? entry.tvName : entry.kind === 'input' ? 'Input' : null;
      var node = el('button', {
        type: 'button',
        'class': 'tile' + (selected ? ' on' : '') + (state.moving && !selected ? ' target' : ''),
        'data-focus': 'tile:' + entry.id,
        'data-id': entry.id,
        'aria-pressed': selected ? 'true' : 'false',
        'aria-label': name + ', position ' + item.position + ' of ' + total + ', ' + pageName(item.position).toLowerCase(),
        onclick: function () { onTile(entry.id); }
      },
        el('span', { 'class': 'pos', text: String(item.position) }),
        el('span', { 'class': 'ini', text: Model.initials(name) }),
        el('span', { 'class': 'name', text: name }),
        sub && el('span', { 'class': 'sub', text: sub }));
      node.addEventListener('keydown', onTileKey);
      return node;
    }

    function offRow(entry) {
      var name = nameOf(entry);
      var hidden = Model.isExplicitlyHidden(state.draft, entry, entries());
      var isNew = Model.isNewByPolicy(state.draft, entry, entries());
      var tag = entry.kind === 'standard' ? 'Standard' : entry.kind === 'input' ? 'Input' : isNew ? 'New' : null;
      return el('div', { 'class': 'listrow' },
        el('span', { 'class': 'ini', 'aria-hidden': 'true', text: Model.initials(name) }),
        el('span', { 'class': 'txt' },
          el('b', { text: name }),
          el('small', {}, el('span', { text: hidden ? 'Hidden by you' : 'Hidden until you add it' }),
            tag && el('span', { 'class': 'tag', text: tag }))),
        button('Add to Home', 'add:' + entry.id, function () { add(entry.id); }, 'btn quiet',
          { 'aria-label': 'Add ' + name + ' to Home' }));
    }

    function renderBoards() {
      var draft = state.draft;
      var pages = Model.boards(draft, entries(), state.model.limits.pageSize);
      var total = visible().length;
      main.append(el('p', { 'class': 'note', text: TEXT.note }));
      if (!total) main.append(el('p', { 'class': 'empty', text: TEXT.empty }));
      pages.forEach(function (page) {
        var grid = el('div', { 'class': columns() === 1 ? 'grid1' : 'grid3' });
        page.items.forEach(function (item) { grid.append(tile(item, total)); });
        main.append(el('section', { 'class': 'board' }, el('h2', { text: page.title }), grid));
      });
      var off = Model.offHomeEntries(draft, entries());
      if (off.length) {
        var list = el('section', { 'class': 'board' }, el('h2', { text: 'Not on Home (' + off.length + ')' }));
        off.forEach(function (entry) { list.append(offRow(entry)); });
        main.append(list);
      }
      var missing = Model.unavailableCount(draft, entries());
      if (missing) {
        main.append(el('p', {
          'class': 'hint',
          text: missing === 1
            ? '1 saved entry for an app that is not installed is kept as it is.'
            : missing + ' saved entries for apps that are not installed are kept as they are.'
        }));
      }
    }

    // Look and Screen rest

    function change(draft, key) {
      apply(draft);
      render(key);
    }

    function paletteFor(theme) {
      return state.model.palettes[theme + '-' + Model.look(state.draft, 'colorMode')];
    }

    /** The page takes the draft's theme and mode, so that the choice is seen before it is sent. */
    function restyle() {
      if (!state.model || !state.draft) return;
      var palette = paletteFor(Model.look(state.draft, 'theme'));
      if (!palette) return;
      var variables = Model.themeVariables(palette);
      Object.keys(variables).forEach(function (name) {
        doc.documentElement.style.setProperty(name, variables[name]);
      });
    }

    /** A titled set of buttons of which one is pressed. */
    function group(key, title, note, style, buttons) {
      var set = el('div', {
        'class': style, role: 'group', 'aria-labelledby': 'label-' + key, 'aria-describedby': note && 'note-' + key
      });
      buttons.forEach(function (node) { set.append(node); });
      return el('div', { 'class': 'group' },
        el('p', { 'class': 'label', id: 'label-' + key, text: title }),
        note && el('p', { 'class': 'hint', id: 'note-' + key, text: note }),
        set);
    }

    function segments(key, title, note, options) {
      var buttons = options.map(function (option) {
        return button(option.text, key + ':' + option.value, option.choose, 'segment',
          { 'aria-pressed': option.pressed ? 'true' : 'false', 'aria-label': option.label });
      });
      return group(key, title, note, buttons.length > 3 && key === 'display' ? 'seg pairs' : 'seg', buttons);
    }

    function lookSegments(field, title, note) {
      var current = Model.look(state.draft, field);
      return segments(field, title, note, Object.keys(Model.NAMES[field]).map(function (value) {
        return {
          value: value,
          text: Model.NAMES[field][value],
          pressed: value === current,
          choose: function () { change(Model.setLook(state.draft, field, value), field + ':' + value); }
        };
      }));
    }

    function themeSwatches() {
      var current = Model.look(state.draft, 'theme');
      var buttons = Object.keys(Model.NAMES.theme).map(function (value) {
        var sample = el('span', { 'class': 'sw', 'aria-hidden': 'true' }, el('b'), el('i'));
        var palette = paletteFor(value);
        if (palette) {
          ['bg', 'surface', 'border', 'ring'].forEach(function (name) {
            sample.style.setProperty('--sw-' + name, palette[name]);
          });
        }
        return el('button', {
          type: 'button',
          'class': 'swatch',
          'data-focus': 'theme:' + value,
          'aria-pressed': value === current ? 'true' : 'false',
          onclick: function () { change(Model.setLook(state.draft, 'theme', value), 'theme:' + value); }
        }, sample, el('span', { text: Model.NAMES.theme[value] }));
      });
      return group('theme', 'Theme', null, 'swatches', buttons);
    }

    function panelTitles() {
      return (state.draft.panels || []).map(function (panel) { return panel.title; });
    }

    /** A small sketch of the first screen: where the rail and panels sit, and grid or list. */
    function roughPreview() {
      var draft = state.draft;
      var titles = panelTitles();
      var inRail = titles.length > 0 && Model.look(draft, 'panelPlacement') === 'rail';
      var rail = el('div', { 'class': 'mini-rail' });
      PREVIEW_RAIL.forEach(function (title) { rail.append(el('b', { text: title })); });
      var apps = el('div', { 'class': 'mini-apps' });
      if (titles.length) {
        var panels = el('div', { 'class': 'mini-panels' });
        titles.forEach(function (title) { panels.append(el('i', { text: title })); });
        (inRail ? rail : apps).append(panels);
      }
      var tiles = el('div', { 'class': columns() === 1 ? 'mini-list' : 'mini-grid' });
      var first = Model.boards(draft, entries(), state.model.limits.pageSize)[0];
      (first ? first.items : []).forEach(function (item) {
        tiles.append(el('span', { 'class': 'mini-tile', text: nameOf(item.entry) }));
      });
      apps.append(tiles);
      var right = Model.look(draft, 'railPosition') === 'right';
      return el('div', {
        'class': 'mini' + (inRail ? ' wide-rail' : ''), role: 'img', 'aria-label': 'Rough preview of the first screen'
      }, right ? apps : rail, right ? rail : apps);
    }

    function renderLook() {
      var titles = panelTitles();
      var controls = el('div', {},
        themeSwatches(),
        lookSegments('colorMode', 'Mode'),
        lookSegments('layout', 'Layout', TEXT.layoutNote),
        lookSegments('railPosition', 'Rail side', TEXT.railNote));
      if (titles.length) {
        var names = el('ul', { 'class': 'panel-names' });
        titles.forEach(function (title) { names.append(el('li', { text: title })); });
        controls.append(
          lookSegments('panelPlacement', 'Panel position'),
          names,
          el('p', { 'class': 'hint', text: TEXT.panelNote }));
      }
      main.append(el('div', { 'class': 'look' },
        el('div', {}, roughPreview(), el('p', { 'class': 'hint', text: TEXT.roughPreview })),
        controls));
    }

    function renderRest() {
      var rest = Model.restOf(state.draft);
      var shown = Model.restDisplay(rest);
      var displays = ['panels', 'clock', 'blackout'];
      // Only a profile file can choose a rest screen with panels and no clock, so it is offered back.
      if (shown === 'panelsOnly' || Model.restDisplay(Model.restOf(state.model.base)) === 'panelsOnly') {
        displays.push('panelsOnly');
      }
      main.append(
        el('p', { 'class': 'note', text: TEXT.restNote }),
        segments('timer', 'Start after', null, Model.IDLE_MINUTES.map(function (minutes) {
          return {
            value: minutes,
            // The row is narrow, so only the first time spells out its unit.
            text: minutes === 0 || minutes === 5 ? Model.timerLabel(minutes) : String(minutes),
            label: minutes === 0 ? null : minutes + ' minutes',
            pressed: minutes === rest.idleMinutes,
            choose: function () { change(Model.setRest(state.draft, { idleMinutes: minutes }), 'timer:' + minutes); }
          };
        })),
        segments('display', 'While resting, show', null, displays.map(function (value) {
          var display = Model.REST_DISPLAYS[value];
          return {
            value: value,
            text: value === 'panelsOnly' ? display.label + ' (from your file)' : display.label,
            pressed: value === shown,
            choose: function () {
              change(Model.setRest(state.draft, { showClock: display.showClock, showPanels: display.showPanels }),
                'display:' + value);
            }
          };
        })));
    }

    // Tabs

    function showTab(name) {
      state.tab = name;
      deselect();
      setToast(null);
      render('tab:' + name);
    }

    function onTabKey(event) {
      var at = TABS.findIndex(function (tab) { return tab[0] === state.tab; });
      var to = { ArrowLeft: at - 1, ArrowRight: at + 1, Home: 0, End: TABS.length - 1 }[event.key];
      if (to === undefined) return;
      event.preventDefault();
      showTab(TABS[(to + TABS.length) % TABS.length][0]);
    }

    function renderTabs() {
      tabs.textContent = '';
      tabs.hidden = state.phase !== 'editing';
      if (tabs.hidden) {
        main.removeAttribute('role');
        main.removeAttribute('aria-labelledby');
        return;
      }
      TABS.forEach(function (tab) {
        var selected = state.tab === tab[0];
        var node = button(tab[1], 'tab:' + tab[0], function () { showTab(tab[0]); }, 'tab', {
          id: 'tab-' + tab[0],
          role: 'tab',
          'aria-selected': selected ? 'true' : 'false',
          'aria-controls': 'editor-panel',
          tabindex: selected ? '0' : '-1'
        });
        node.addEventListener('keydown', onTabKey);
        tabs.append(node);
      });
      main.setAttribute('role', 'tabpanel');
      main.setAttribute('aria-labelledby', 'tab-' + state.tab);
    }

    function renderMain() {
      main.textContent = '';
      if (state.phase === 'loading') {
        var skeletons = el('div', { 'class': 'grid3', 'aria-hidden': 'true' });
        for (var i = 0; i < 6; i++) skeletons.append(el('div', { 'class': 'tile skeleton' }));
        main.append(el('p', { 'class': 'note', text: TEXT.loading }), skeletons);
      } else if (state.phase === 'failed') {
        main.append(el('div', { 'class': 'toast err', role: 'alert', text: TEXT.loadFailed }),
          button('Try again', 'reload', load, 'btn wide'));
      } else if (state.phase === 'editing') {
        if (state.tab === 'look') renderLook();
        else if (state.tab === 'rest') renderRest();
        else renderBoards();
      } else if (state.phase === 'sent') {
        var steps = el('ol', { 'class': 'steps' },
          el('li', { text: 'Pick up the TV remote. Cancel is selected, so nothing changes by accident.' }),
          el('li', { text: 'Choose ' }, el('b', { text: 'See on Home' }), ' to look first.'),
          el('li', { text: 'Choose ' }, el('b', { text: 'Apply' }), '.'));
        main.append(
          el('p', { 'class': 'big', tabindex: '-1', 'data-focus': 'result', text: 'Sent. Check your TV.' }),
          steps,
          el('p', { 'class': 'hint', text: 'Changed your mind later? On the TV: Layout profile, then Undo last change.' }),
          el('p', { 'class': 'hint', text: 'This page is finished. To edit again, choose Edit on your phone on the TV.' }));
        if (state.draft) main.append(saveCopyButton());
      } else if (state.phase === 'conflict') {
        main.append(el('div', { 'class': 'toast err', role: 'alert', tabindex: '-1', 'data-focus': 'result', text: TEXT.conflict }));
        if (state.model) main.append(changeList(changes()));
        if (state.draft) main.append(saveCopyButton('btn wide'));
      } else {
        main.append(el('p', { 'class': 'big', tabindex: '-1', 'data-focus': 'result', text: 'This session has ended.' }));
        if (state.draft && hasChanges()) {
          main.append(
            el('p', { 'class': 'p', text: 'Your changes are still on this phone.' }),
            el('p', { 'class': 'p', text: 'To keep going: on the TV, choose Edit on your phone, then open the saved file under Work with the file.' }),
            saveCopyButton('btn wide'));
        } else {
          main.append(el('p', { 'class': 'p', text: 'To edit again, choose Edit on your phone on the TV.' }));
        }
      }
    }

    function renderDock() {
      dock.textContent = '';
      dock.hidden = state.phase !== 'editing';
      if (dock.hidden) return;
      var entry = state.selected && entryById(state.selected);
      if (state.moving) {
        dock.append(el('div', { 'class': 'toast', text: 'Tap where ' + nameOf(entry) + ' should go.' }));
      } else if (state.toast) {
        dock.append(el('div', { 'class': 'toast ok' },
          el('span', { text: state.toast.text }),
          state.toast.undo && button('Undo', 'undo', state.toast.undo, 'btn quiet')));
      }
      var bar = el('div', { 'class': 'bar' });
      if (state.moving) {
        bar.append(
          el('p', { 'class': 'selname', text: 'Moving ' + nameOf(entry) + ' \u00b7 position ' + positionOf(entry.id) }),
          el('div', { 'class': 'row2' },
            button('Move to first', 'move-first', function () { drop(0); }, 'btn'),
            button('Cancel move', 'move-cancel', cancelMove, 'btn quiet')));
      } else if (entry) {
        var description = nameOf(entry) + ' \u00b7 position ' + positionOf(entry.id) + ' of ' + visible().length +
          (entry.kind === 'input' ? ' \u00b7 Input' : '');
        bar.append(
          el('p', { 'class': 'selname', text: description }),
          el('div', { 'class': 'row4' },
            button('Move', 'move', function () {
              state.moving = true;
              render('move-cancel');
              announce('Tap where ' + nameOf(entry) + ' should go.');
            }, 'btn quiet'),
            button('Rename', 'rename', function () { openRename(entry.id); }, 'btn quiet'),
            button('Hide', 'hide', function () { hide(entry.id); }, 'btn quiet'),
            button('Done', 'done', function () {
              deselect();
              render('tile:' + entry.id);
            }, 'btn')));
      } else {
        var count = changes().length;
        bar.append(
          el('span', { 'class': 'count', text: Model.changeCount(count) }),
          button('Review & send', 'review', openReview, 'btn', { disabled: count === 0 || state.unreachable }));
      }
      dock.append(bar);
    }

    function renderNotices() {
      notices.textContent = '';
      if (state.phase !== 'editing') return;
      if (state.unreachable) {
        notices.append(el('div', { 'class': 'toast err', role: 'alert' },
          el('span', { text: TEXT.unreachable }),
          el('div', { 'class': 'row2' },
            button('Try again', 'retry', keepalive, 'btn'),
            saveCopyButton('btn quiet'))));
      }
      if (state.time.capWarning) {
        notices.append(el('div', { 'class': 'toast warn', role: 'alert' },
          el('span', { text: TEXT.cap }), saveCopyButton('btn quiet')));
      }
      if (state.devices > 1) notices.append(el('div', { 'class': 'toast warn', text: TEXT.secondPhone }));
      if (state.tvChanged) notices.append(el('div', { 'class': 'toast warn', role: 'alert', text: TEXT.tvChanged }));
    }

    function renderChip() {
      if (!chip) return;
      var text = 'Session closed';
      var warn = true;
      if (state.phase === 'loading') {
        text = 'Connecting';
        warn = false;
      } else if (state.phase === 'failed') {
        text = 'Not loaded';
      } else if (state.phase === 'editing') {
        var left = Model.timeState(state.limits, now());
        if (state.unreachable) text = 'Not connected';
        else if (left.idleWarning || left.capWarning) text = Model.clockText(left.leftMs) + ' left';
        else {
          text = 'TV connected';
          warn = false;
        }
      }
      chip.hidden = state.phase === 'sent';
      chip.className = 'chip' + (warn ? ' warn' : '');
      chip.querySelector('span').textContent = text;
    }

    /** Redraws the editor and keeps focus on the same control, or moves it to `focus`. */
    function render(focus) {
      var active = doc.activeElement;
      var key = focus || (active && host.contains(active) ? active.getAttribute('data-focus') : null);
      restyle();
      renderChip();
      renderNotices();
      renderTabs();
      renderMain();
      renderDock();
      if (key) focusKey(key);
    }

    // Session

    function finish(phase) {
      if (state.phase === phase) return;
      state.phase = phase;
      win.clearTimeout(pendingKeepalive);
      deselect();
      setToast(null);
      closeIdle();
      sheetOpener = null;
      closeSheet();
      render('result');
    }

    function tick() {
      if (state.phase !== 'editing') return;
      var time = Model.timeState(state.limits, now());
      if (time.ended) {
        finish('ended');
        return;
      }
      var capChanged = time.capWarning !== state.time.capWarning;
      var idleChanged = time.idleWarning !== state.time.idleWarning;
      state.time = time;
      if (capChanged) {
        renderNotices();
        if (time.capWarning) announce(TEXT.cap);
      }
      if (idleChanged) {
        if (time.idleWarning) openStillEditing();
        else closeIdle();
      }
      renderChip();
    }

    /** Takes the number of phones that the TV says have loaded the editor in this session. */
    function setDevices(count) {
      var alone = state.devices <= 1;
      state.devices = count;
      if (!alone || count <= 1) return;
      renderNotices();
      if (reviewPhones) reviewPhones.hidden = false;
      announce(TEXT.secondPhone);
    }

    function setUnreachable(value) {
      if (state.unreachable === value) return;
      state.unreachable = value;
      // Only the notices and the bar change, so a tap on a tile in progress is not lost.
      renderNotices();
      renderDock();
      renderChip();
      if (value) announce(TEXT.unreachable);
    }

    function keepalive() {
      win.clearTimeout(pendingKeepalive);
      pendingKeepalive = null;
      if (state.phase !== 'editing') return;
      lastSent = now();
      request(base + 'keepalive', { method: 'POST' }).then(function (response) {
        if (state.phase !== 'editing') return null;
        if (response.status === 409) return finish('conflict');
        if (ENDED_STATUSES.indexOf(response.status) >= 0) return finish('ended');
        if (!response.ok) return setUnreachable(true);
        return response.json().then(function (status) {
          if (state.phase !== 'editing') return;
          state.limits = Model.deadlines(status, now());
          setUnreachable(false);
          setDevices(status.devices);
          tick();
        });
      }).catch(function () {
        if (state.phase === 'editing') setUnreachable(true);
      });
    }

    function onActivity() {
      if (state.phase !== 'editing') return;
      var delay = Model.keepaliveDelay(lastSent, now());
      // A sleeping phone can hold back the trailing timer, so a due keepalive is sent at once.
      if (delay === 0) keepalive();
      else if (pendingKeepalive === null) pendingKeepalive = win.setTimeout(keepalive, delay);
    }

    function send() {
      state.sending = true;
      renderReview('send');
      request(base + 'profile.json', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(state.draft)
      }).then(function (response) {
        state.sending = false;
        if (state.phase !== 'editing') return;
        if (response.ok) {
          forget();
          finish('sent');
        } else if (response.status === 409) {
          finish('conflict');
        } else if (ENDED_STATUSES.indexOf(response.status) >= 0) {
          finish('ended');
        } else {
          state.sendError = REJECTED_STATUSES.indexOf(response.status) >= 0 ? 'rejected' : 'unreachable';
          renderReview();
        }
      }).catch(function () {
        state.sending = false;
        if (state.phase !== 'editing') return;
        state.sendError = 'unreachable';
        renderReview();
      });
    }

    function ready(model) {
      var saved = stored();
      state.model = model;
      state.baseText = JSON.stringify(model.base);
      var resumed = saved && saved.base === state.baseText;
      state.draft = Model.copy(resumed ? saved.draft : model.base);
      state.limits = Model.deadlines(model.session, now());
      lastSent = now();
      state.phase = 'editing';
      state.tvChanged = !!(model.carried && model.carried.tvChanged);
      state.devices = model.session.devices;
      render();
      tick();
      if (state.devices > 1) announce(TEXT.secondPhone);
      if (!resumed && model.carried && model.carried.draft) {
        var count = Model.changes(model.base, model.carried.draft, model.entries).length;
        if (count) openCarried(model.carried.draft, count);
      }
    }

    function closedBeforeLoad() {
      var saved = stored();
      if (saved) {
        state.draft = saved.draft;
        state.storedChanges = JSON.stringify(saved.draft) !== saved.base;
      }
      finish('ended');
    }

    function load() {
      state.phase = 'loading';
      render();
      request(base + 'editor.json').then(function (response) {
        if (response.status === 409 || ENDED_STATUSES.indexOf(response.status) >= 0) return closedBeforeLoad();
        if (!response.ok) throw new Error('HTTP ' + response.status);
        return response.json().then(ready);
      }).catch(function () {
        state.phase = 'failed';
        render('reload');
      });
    }

    function topSheet() {
      if (!alertLayer.hidden) return alertLayer;
      return sheetLayer.hidden ? null : sheetLayer;
    }

    function onKey(event) {
      var layer = topSheet();
      if (event.key === 'Escape') {
        if (layer === alertLayer) {
          closeIdle();
          keepalive();
        } else if (layer === sheetLayer) {
          if (!state.sending && layer.getAttribute('data-kind') !== 'carried') closeSheet();
        } else if (state.selected) {
          var id = state.selected;
          if (state.snapshot) apply(state.snapshot);
          deselect();
          render('tile:' + id);
        }
      } else if (event.key === 'Tab' && layer) {
        // Keep keyboard focus inside the open sheet.
        var controls = Array.from(layer.querySelectorAll('button:not([disabled]), input'));
        if (!controls.length) return;
        var at = controls.indexOf(doc.activeElement);
        var next = event.shiftKey ? at - 1 : at + 1;
        if (at < 0 || next < 0 || next >= controls.length) {
          event.preventDefault();
          controls[event.shiftKey ? controls.length - 1 : 0].focus();
        }
      }
    }

    doc.addEventListener('keydown', onKey);
    // A tap counts on its click, not on the press: a failed keepalive adds a notice at the top,
    // and a notice that arrived in between would move the control from under the finger.
    ['click', 'keydown', 'input', 'touchmove', 'wheel'].forEach(function (type) {
      doc.addEventListener(type, onActivity, { capture: true, passive: true });
    });
    doc.addEventListener('visibilitychange', function () {
      if (doc.visibilityState !== 'visible') return;
      tick();
      keepalive();
    });
    doc.addEventListener('mirror:file-sent', function () {
      state.draft = null;
      forget();
      finish('sent');
    });
    doc.addEventListener('mirror:send-conflict', function () {
      // A file that lost the race to this page's own send changes nothing about that send.
      if (state.phase !== 'sent') finish('conflict');
    });
    doc.addEventListener('mirror:open-copy', function (event) {
      openCopy(event.detail);
    });
    win.setInterval(tick, 1000);
    load();
  }

  root.MirrorEditorView = { start: start };
}(this));
