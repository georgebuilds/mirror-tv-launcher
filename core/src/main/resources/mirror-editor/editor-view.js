/*
 * The phone editor's screens. MirrorEditorModel holds the rules. The clock and the request function
 * come from options.env so that tests can control them. All names are written with textContent.
 */
(function (root) {
  'use strict';
  var Model = root.MirrorEditorModel;
  var Seal = root.MirrorSyncSeal || null;
  var STORAGE_KEY = 'mirror-editor';
  var ENDED_STATUSES = [403, 410, 429];
  var REJECTED_STATUSES = [400, 411, 413, 415];
  var TABS = [['apps', 'Apps'], ['look', 'Look'], ['rest', 'Screen rest'], ['sync', 'Profile Sync']];
  var SYNC_PROVIDERS = [['off', 'Off'], ['github', 'GitHub'], ['gitlab', 'GitLab'], ['http', 'HTTPS URL']];
  var SYNC_MODES = [['auto', 'Automatic'], ['review', 'Always review']];
  var HTTP_AUTH_MODES = [['none', 'None'], ['bearer', 'Bearer'], ['header', 'Header']];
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
    layoutNote: 'Grid is three across. List is one column.',
    railNote: 'The column with Device settings and All apps.',
    panelNote: 'Edit them in the profile file.',
    restNote: 'After the remote has been idle on Home, Mirror dims to a resting screen.',
    scheduleNote: 'Switch theme, mode, or screen rest automatically by time of day.',
    sectionLong: 'Use 24 characters or fewer.',
    sectionChar: 'This has a character the TV can\u2019t show.',
    sectionEmpty: 'Enter a section name.',
    maxSections: 'You can add up to 8 sections.',
    thumbFailed: 'Could not upload that image. Use a PNG, WebP, or JPEG image.',
    thumbCount: 'You can set up to 64 custom thumbnails.',
    thumbBg: 'Use a 6-digit hex color like #111827.',
    schedOverlap: 'That window overlaps another schedule window.',
    schedTime: 'Use valid 24-hour times (HH:MM) with different start and end times.',
    schedId: 'Use 1 to 32 lowercase letters, numbers, or hyphens starting with a letter.',
    schedEmpty: 'Choose at least one override (theme, mode, or screen rest).',
    schedMax: 'You can add up to 6 schedule windows.',
    headerTitleLong: 'Use 40 characters or fewer.',
    headerSubtitleLong: 'Use 96 characters or fewer.'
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
    var sealStorageKey = 'mirror-sync-seal:' + base;

    function readInitialFragment() {
      var rawHash = env.hash !== undefined ? env.hash : (win.location && win.location.hash ? win.location.hash : '');
      var parsed = Seal ? Seal.parseFragment(rawHash) : { key: null, tab: null };
      if (win.location && win.location.hash && win.history && typeof win.history.replaceState === 'function') {
        try {
          win.history.replaceState(null, '', win.location.pathname + win.location.search);
        } catch (error) {
          // Ignore in restricted history contexts.
        }
      }
      var key = parsed.key;
      if (key && storage) {
        try {
          storage.setItem(sealStorageKey, key);
        } catch (error) {
          // Keep the seal key in memory when storage is unavailable.
        }
      } else if (!key && storage) {
        try {
          var storedKey = storage.getItem(sealStorageKey);
          if (storedKey && Seal && Seal.decodeKey(storedKey)) key = storedKey;
        } catch (error) {
          key = null;
        }
      }
      return { key: key, tab: parsed.tab || 'apps' };
    }

    var fragment = readInitialFragment();
    var sealKey = fragment.key;

    var state = {
      phase: 'loading',
      tab: fragment.tab,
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
      devices: 0,
      sync: {
        loading: false,
        loaded: false,
        error: null,
        data: null,
        form: null,
        testing: false,
        testResult: null,
        saving: false,
        saveError: null,
        syncingNow: false,
        nowNotice: null,
        disconnecting: false,
        pasteNote: null,
        copyNotice: null
      }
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
      return state.model.limits.columns[Model.look(state.draft, 'layout')] || 3;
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

    function forgetSealKey() {
      sealKey = null;
      try {
        if (storage) storage.removeItem(sealStorageKey);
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

    function resizeImageBlob(file) {
      return new Promise(function (resolve, reject) {
        var url = win.URL.createObjectURL(file);
        var img = new win.Image();
        img.onload = function () {
          win.URL.revokeObjectURL(url);
          var maxW = 480;
          var maxH = 270;
          var w = img.naturalWidth || img.width;
          var h = img.naturalHeight || img.height;
          if (!w || !h) return reject(new Error('invalid'));
          var scale = Math.min(1, maxW / w, maxH / h);
          var tw = Math.max(1, Math.round(w * scale));
          var th = Math.max(1, Math.round(h * scale));
          var canvas = doc.createElement('canvas');
          canvas.width = tw;
          canvas.height = th;
          var ctx = canvas.getContext('2d');
          if (!ctx) return reject(new Error('canvas'));
          ctx.drawImage(img, 0, 0, tw, th);
          canvas.toBlob(function (blob) {
            if (blob && blob.size > 0 && blob.size <= 512 * 1024) {
              resolve(blob);
            } else {
              canvas.toBlob(function (pngBlob) {
                if (pngBlob && pngBlob.size > 0 && pngBlob.size <= 512 * 1024) resolve(pngBlob);
                else reject(new Error('size'));
              }, 'image/png');
            }
          }, 'image/webp', 0.85);
        };
        img.onerror = function () {
          win.URL.revokeObjectURL(url);
          reject(new Error('decode'));
        };
        img.src = url;
      });
    }

    function openRename(id) {
      var entry = entryById(id);
      var itemCfg = Model.effectiveItem(state.draft, entry, entries());
      var thumbState = itemCfg.thumbnail ? {
        source: itemCfg.thumbnail.source,
        fit: itemCfg.thumbnail.fit || 'cover',
        background: itemCfg.thumbnail.background || ''
      } : null;
      var showLabelVal = itemCfg.showLabel === true ? 'show' : itemCfg.showLabel === false ? 'hide' : 'default';
      sheetOpener = 'tile:' + id;
      var input = el('input', {
        'class': 'field', id: 'rename', type: 'text', value: nameOf(entry), autocomplete: 'off',
        'data-focus': 'rename-input', 'aria-describedby': 'rename-message'
      });
      var counter = el('span', { 'class': 'counter' });
      var message = el('p', { 'class': 'message', id: 'rename-message', role: 'alert' });
      var thumbStatus = el('p', { 'class': 'message', id: 'thumb-message', role: 'alert' });
      var thumbPreview = el('div', { 'class': 'thumb-box' });
      var fitSelect = el('div', { 'class': 'seg' });
      var bgInput = el('input', {
        'class': 'field', id: 'thumb-bg', type: 'text', value: thumbState ? thumbState.background : '',
        placeholder: '#111827 (optional)', autocomplete: 'off', 'data-focus': 'thumb-bg'
      });
      var fileInput = el('input', {
        type: 'file', id: 'thumb-file', accept: 'image/png,image/webp,image/jpeg',
        'class': 'sr', 'data-focus': 'thumb-file'
      });
      var removeThumbBtn = button('Remove image', 'thumb-remove', function () {
        thumbState = null;
        bgInput.value = '';
        thumbStatus.textContent = '';
        thumbStatus.className = 'message';
        renderThumbUi();
      }, 'btn quiet');
      var save = button('Save name', 'rename-save', function () { commit(input.value); }, 'btn wide');

      function renderThumbUi() {
        thumbPreview.textContent = '';
        fitSelect.textContent = '';
        if (thumbState) {
          var localId = thumbState.source.indexOf('local:') === 0 ? thumbState.source.slice(6) : null;
          if (localId) {
            thumbPreview.append(el('img', {
              src: base + 'thumbnail/' + localId,
              alt: 'Custom thumbnail preview',
              'class': 'thumb-img ' + (thumbState.fit === 'contain' ? 'contain' : 'cover')
            }));
          } else {
            thumbPreview.append(el('span', { 'class': 'hint', text: 'Source: ' + thumbState.source }));
          }
          ['cover', 'contain'].forEach(function (fit) {
            fitSelect.append(button(fit === 'cover' ? 'Fill (cover)' : 'Fit (contain)', 'thumb-fit:' + fit, function () {
              thumbState.fit = fit;
              renderThumbUi();
            }, 'segment', { 'aria-pressed': thumbState.fit === fit ? 'true' : 'false' }));
          });
          fitSelect.hidden = false;
          bgInput.hidden = false;
          removeThumbBtn.hidden = false;
        } else {
          thumbPreview.append(el('span', { 'class': 'hint', text: 'Uses app icon on the TV.' }));
          fitSelect.hidden = true;
          bgInput.hidden = true;
          removeThumbBtn.hidden = true;
        }
      }

      fileInput.addEventListener('change', function () {
        var file = fileInput.files && fileInput.files[0];
        if (!file) return;
        thumbStatus.textContent = 'Preparing image\u2026';
        thumbStatus.className = 'message';
        resizeImageBlob(file).then(function (blob) {
          return request(base + 'thumbnail', {
            method: 'POST',
            headers: { 'Content-Type': blob.type || 'image/webp' },
            body: blob
          });
        }).then(function (response) {
          if (response.status === 409) return finish('conflict');
          if (ENDED_STATUSES.indexOf(response.status) >= 0) return finish('ended');
          return response.json().catch(function () { return {}; }).then(function (data) {
            if (!response.ok || !data.source) {
              thumbStatus.textContent = data.error || TEXT.thumbFailed;
              thumbStatus.className = 'message err';
              return;
            }
            thumbState = {
              source: data.source,
              fit: thumbState ? thumbState.fit : 'cover',
              background: thumbState ? thumbState.background : ''
            };
            thumbStatus.textContent = 'Image ready. Choose Save name to keep it.';
            thumbStatus.className = 'message';
            renderThumbUi();
          });
        }).catch(function () {
          thumbStatus.textContent = TEXT.thumbFailed;
          thumbStatus.className = 'message err';
        });
      });

      var showLabelRow = el('div', { 'class': 'seg', role: 'group', 'aria-label': 'Tile label override' });
      function renderShowLabelRow() {
        showLabelRow.textContent = '';
        [['default', 'Default'], ['show', 'Show'], ['hide', 'Hide']].forEach(function (pair) {
          showLabelRow.append(button(pair[1], 'item-label:' + pair[0], function () {
            showLabelVal = pair[0];
            renderShowLabelRow();
          }, 'segment', { 'aria-pressed': showLabelVal === pair[0] ? 'true' : 'false' }));
        });
      }
      renderShowLabelRow();
      renderThumbUi();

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
        var nextDraft = result.draft;
        var labelOverride = showLabelVal === 'show' ? true : showLabelVal === 'hide' ? false : null;
        var lblRes = Model.setItemShowLabel(nextDraft, entry, labelOverride, entries());
        if (lblRes.error) {
          thumbStatus.textContent = TEXT[lblRes.error] || TEXT.count;
          thumbStatus.className = 'message err';
          return;
        }
        nextDraft = lblRes.draft;
        var spec = null;
        if (thumbState) {
          var bgTrim = bgInput.value.trim();
          if (bgTrim && !Model.isValidBackground(bgTrim)) {
            thumbStatus.textContent = TEXT.thumbBg;
            thumbStatus.className = 'message err';
            return;
          }
          spec = { source: thumbState.source, fit: thumbState.fit || 'cover', background: bgTrim || null };
        }
        var thumbRes = Model.setItemThumbnail(nextDraft, entry, spec, entries());
        if (thumbRes.error) {
          thumbStatus.textContent = TEXT[thumbRes.error] || TEXT.thumbFailed;
          thumbStatus.className = 'message err';
          return;
        }
        nextDraft = thumbRes.draft;
        apply(nextDraft);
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
        el('div', { 'class': 'group' },
          el('p', { 'class': 'label', text: 'Tile label on Home' }),
          showLabelRow),
        el('div', { 'class': 'group' },
          el('p', { 'class': 'label', text: 'Custom thumbnail' }),
          thumbPreview,
          el('div', { 'class': 'row2' },
            button('Upload image', 'thumb-upload', function () { fileInput.click(); }, 'btn quiet'),
            removeThumbBtn),
          fileInput,
          fitSelect,
          bgInput,
          thumbStatus),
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

    function openAddSection() {
      sheetOpener = 'add-section';
      var input = el('input', {
        'class': 'field', id: 'section-title', type: 'text', placeholder: 'Watch', autocomplete: 'off',
        'data-focus': 'section-title-input'
      });
      var msg = el('p', { 'class': 'message', role: 'alert' });
      var saveBtn = button('Add section', 'section-save', function () {
        var res = Model.addSection(state.draft, input.value, entries());
        if (res.error) {
          msg.textContent = res.error === 'long' ? TEXT.sectionLong
            : res.error === 'char' ? TEXT.sectionChar
            : res.error === 'maxSections' ? TEXT.maxSections
            : TEXT.sectionEmpty;
          msg.className = 'message err';
          return;
        }
        apply(res.draft);
        closeSheet();
        render('add-section');
        announce('Section added.');
      }, 'btn wide');
      openSheet('section', 'Add section', el('div', {},
        el('label', { 'class': 'big', 'for': 'section-title', text: 'New section name' }),
        input,
        msg,
        el('p', { 'class': 'hint', text: 'Each section starts on its own TV page.' }),
        el('div', { 'class': 'stack' },
          saveBtn,
          button('Cancel', 'section-cancel', closeSheet, 'btn quiet wide'))));
      input.focus();
    }

    function openStartFocus() {
      sheetOpener = 'start-focus';
      var current = (state.draft.home && state.draft.home.startFocus) || '';
      var list = el('div', { 'class': 'stack' });
      function choose(value) {
        apply(Model.setStartFocus(state.draft, value || null));
        closeSheet();
        render('start-focus');
      }
      list.append(button('First tile (default)', 'focus-opt:default', function () { choose(''); },
        current === '' ? 'btn wide' : 'btn quiet wide'));
      var secs = (state.draft.home && state.draft.home.sections) || [];
      secs.forEach(function (sec) {
        var ref = 'section:' + sec.id;
        list.append(button('Section: ' + sec.title, 'focus-opt:' + ref, function () { choose(ref); },
          current === ref ? 'btn wide' : 'btn quiet wide'));
      });
      visible().forEach(function (entry) {
        var ref = entry.id;
        list.append(button(nameOf(entry), 'focus-opt:' + ref, function () { choose(ref); },
          current === ref ? 'btn wide' : 'btn quiet wide'));
      });
      openSheet('start-focus', 'Start focus', el('div', {},
        el('p', { 'class': 'big', text: 'Start focus on Home' }),
        el('p', { 'class': 'hint', text: 'Selects which tile or section opens focused when you press Home.' }),
        list,
        button('Cancel', 'focus-cancel', closeSheet, 'btn quiet wide')));
      focusKey('focus-opt:' + (current || 'default'));
    }

    function openHeaderSheet() {
      sheetOpener = 'home-header';
      var cur = Model.headerOf(state.draft);
      var showTitle = cur.showTitle;
      var showSubtitle = cur.showSubtitle;
      var titleInput = el('input', {
        'class': 'field', id: 'hdr-title', type: 'text', value: cur.title || '', placeholder: 'Mirror (default)',
        autocomplete: 'off', 'data-focus': 'hdr-title'
      });
      var subInput = el('input', {
        'class': 'field', id: 'hdr-sub', type: 'text', value: cur.subtitle || '', placeholder: 'Stock remote instructions',
        autocomplete: 'off', 'data-focus': 'hdr-sub'
      });
      var showTitleRow = el('div', { 'class': 'seg', role: 'group', 'aria-label': 'Show Home title' });
      var showSubRow = el('div', { 'class': 'seg', role: 'group', 'aria-label': 'Show Home subtitle' });
      var msg = el('p', { 'class': 'message', role: 'alert' });

      function renderToggles() {
        showTitleRow.textContent = '';
        showSubRow.textContent = '';
        [[true, 'Show'], [false, 'Hide']].forEach(function (pair) {
          showTitleRow.append(button(pair[1], 'hdr-show-title:' + (pair[0] ? 'show' : 'hide'), function () {
            showTitle = pair[0];
            renderToggles();
          }, 'segment', { 'aria-pressed': showTitle === pair[0] ? 'true' : 'false' }));
          showSubRow.append(button(pair[1], 'hdr-show-sub:' + (pair[0] ? 'show' : 'hide'), function () {
            showSubtitle = pair[0];
            renderToggles();
          }, 'segment', { 'aria-pressed': showSubtitle === pair[0] ? 'true' : 'false' }));
        });
      }
      renderToggles();

      var saveBtn = button('Save header', 'hdr-save', function () {
        var r1 = Model.setHeader(state.draft, {
          title: titleInput.value,
          showTitle: showTitle,
          subtitle: subInput.value,
          showSubtitle: showSubtitle
        });
        if (r1.error) {
          msg.textContent = r1.error === 'char' ? TEXT.char
            : (titleInput.value.trim().length > Model.HEADER_TITLE_LENGTH ? TEXT.headerTitleLong : TEXT.headerSubtitleLong);
          msg.className = 'message err';
          return;
        }
        apply(r1.draft);
        closeSheet();
        render('home-header');
      }, 'btn wide');

      openSheet('header', 'Home header', el('div', {},
        el('p', { 'class': 'big', text: 'Home header' }),
        el('label', { 'class': 'label', 'for': 'hdr-title', text: 'Title (leave empty for Mirror)' }),
        titleInput,
        el('div', { 'class': 'group' }, el('p', { 'class': 'label', text: 'Title visibility' }), showTitleRow),
        el('label', { 'class': 'label', 'for': 'hdr-sub', text: 'Subtitle (leave empty for remote hint)' }),
        subInput,
        el('div', { 'class': 'group' }, el('p', { 'class': 'label', text: 'Subtitle visibility' }), showSubRow),
        msg,
        el('div', { 'class': 'stack' },
          saveBtn,
          button('Cancel', 'hdr-cancel', closeSheet, 'btn quiet wide'))));
      titleInput.focus();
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

      var sections = (draft.home && Array.isArray(draft.home.sections)) ? draft.home.sections : [];
      var startFocus = (draft.home && draft.home.startFocus) || null;
      var orgCard = el('section', { 'class': 'sync-card' },
        el('h2', { text: 'Sections & start focus' }));
      if (sections.length) {
        sections.forEach(function (sec) {
          orgCard.append(el('div', { 'class': 'listrow' },
            el('span', { 'class': 'txt' }, el('b', { text: sec.title }), el('small', { text: 'section:' + sec.id })),
            button('Remove', 'rm-section:' + sec.id, function () {
              apply(Model.removeSection(state.draft, sec.id));
              render('add-section');
            }, 'btn quiet')));
        });
      }
      orgCard.append(el('div', { 'class': 'row2' },
        button('Add section', 'add-section', openAddSection, 'btn quiet', { disabled: sections.length >= Model.MAX_SECTIONS }),
        button(startFocus ? 'Focus: ' + startFocus : 'Start focus', 'start-focus', openStartFocus, 'btn quiet')),
        button('Home header', 'home-header', openHeaderSheet, 'btn quiet wide'));
      main.append(orgCard);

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

    function segments(key, title, note, options, style) {
      var buttons = options.map(function (option) {
        return button(option.text, key + ':' + option.value, option.choose, 'segment',
          { 'aria-pressed': option.pressed ? 'true' : 'false', 'aria-label': option.label });
      });
      var layout = style || (buttons.length > 3 && key === 'display' ? 'seg pairs' : 'seg');
      return group(key, title, note, layout, buttons);
    }

    function lookSegments(field, title, note, style) {
      var current = Model.look(state.draft, field);
      var table = Model.NAMES[field] || Model.STYLE_NAMES[field];
      var values = Object.keys(table);
      if (field === 'font' || field === 'tileRadius' || field === 'tileShadow') values.unshift(Model.THEME_DEFAULT);
      return segments(field, title, note, values.map(function (value) {
        return {
          value: value,
          text: Model.lookName(field, value),
          pressed: value === current,
          choose: function () { change(Model.setLook(state.draft, field, value), field + ':' + value); }
        };
      }), style);
    }

    function cardOpacityControl() {
      var field = 'cardOpacityPercent';
      var current = Model.look(state.draft, field);
      var value = el('span', { 'aria-hidden': 'true', text: Model.lookName(field, current) });
      var slider = el('input', {
        'class': 'card-opacity', id: field, type: 'range', min: '0', max: '100', step: '1', value: current,
        'data-focus': field, 'aria-valuetext': value.textContent
      });
      var hint = el('p', { 'class': 'hint', id: 'card-opacity-hint', text: 'For clearer text, raise card opacity or wallpaper dimming.' });
      var wallpaper = state.draft.appearance && state.draft.appearance.wallpaper;
      var guidance = wallpaper && state.model.limits.cardOpacityGuidance.find(function (band) {
        return (wallpaper.dimPercent ?? Model.DEFAULT_WALLPAPER_DIM_PERCENT) >= band.minDimPercent;
      });
      function updateHint(opacity) {
        hint.hidden = !guidance || opacity >= guidance.minCardOpacityPercent;
        if (hint.hidden) slider.removeAttribute('aria-describedby');
        else slider.setAttribute('aria-describedby', hint.id);
      }
      updateHint(current);
      slider.addEventListener('input', function () {
        value.textContent = Model.lookName(field, slider.valueAsNumber);
        slider.setAttribute('aria-valuetext', value.textContent);
        updateHint(slider.valueAsNumber);
      });
      slider.addEventListener('change', function () {
        change(Model.setLook(state.draft, field, slider.valueAsNumber), field);
      });
      return el('div', { 'class': 'group' },
        el('label', { 'class': 'label', for: field }, 'Card opacity ', value), slider, hint);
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

    function lookPreview(palette) {
      var draft = state.draft;
      var titles = panelTitles();
      var inRail = titles.length > 0 && Model.look(draft, 'panelPlacement') === 'rail';
      var radius = Model.effectiveStyle(draft, 'tileRadius', palette);
      var shadow = Model.effectiveStyle(draft, 'tileShadow', palette);
      var opacity = Model.look(draft, 'cardOpacityPercent');
      var radii = state.model.limits.tileRadii.find(function (style) { return style.value === radius; });
      var elevation = state.model.limits.tileShadows.find(function (style) { return style.value === shadow; });
      var home = draft.home || {};
      var pages = Model.boards(draft, entries(), state.model.limits.pageSize);
      var start = home.startFocus || '';
      var startId = start && Model.resolveKeys(draft, entries()).canonical(start);
      var board = pages.find(function (page) {
        return (page.sectionId && start === 'section:' + page.sectionId) || page.items.some(function (item) { return item.entry.id === startId; });
      }) || pages[0];
      var focused = board && (board.items.find(function (item) { return item.entry.id === startId; }) || board.items[0]);
      var section = board && (home.sections || []).find(function (item) { return item.id === board.sectionId; });
      var rail = el('div', { 'class': 'mini-rail' });
      PREVIEW_RAIL.forEach(function (title) { rail.append(el('b', { text: title })); });
      var apps = el('div', { 'class': 'mini-apps' });
      if (board && (board.sectionId || home.sections)) {
        apps.append(el('div', { 'class': 'mini-section', text: board.title }));
      }
      if (titles.length) {
        var panels = el('div', { 'class': 'mini-panels' });
        titles.forEach(function (title) { panels.append(el('i', { text: title })); });
        (inRail ? rail : apps).append(panels);
      }
      var list = columns() === 1;
      var tiles = el('div', { 'class': list ? 'mini-list' : 'mini-grid' });
      var readout = '';
      (board ? board.items : []).forEach(function (item) {
        var settings = Model.effectiveItem(draft, item.entry, entries());
        var labels = settings.showLabel;
        if (labels === null && section && section.showLabels !== undefined) labels = section.showLabels;
        if (labels === null) labels = Model.look(draft, 'tileLabels') === 'show';
        var isFocused = item === focused;
        var name = nameOf(item.entry);
        if (isFocused && !list && !labels) readout = name;
        var node = el('div', { 'class': 'mini-tile' + (isFocused ? ' mini-focused' : '') },
          el('span', { 'class': 'mini-art', 'aria-hidden': 'true', text: item.entry.badge || Model.initials(item.entry.tvName) }),
          (list || labels) && el('span', { 'class': 'mini-name', text: name })
        );
        var depth = isFocused ? elevation.focusDp : elevation.restDp;
        if (opacity === 100 && depth) node.style.setProperty('--mini-shadow', '0 ' + depth / 2 + 'px ' + depth + 'px ' +
          (palette.isDark && isFocused ? palette.ring + '44' : '#00000042'));
        tiles.append(node);
      });
      apps.append(tiles);
      var right = Model.look(draft, 'railPosition') === 'right';
      var header = Model.headerOf(draft);
      var subtitle = readout || (header.showSubtitle && header.subtitle);
      var preview = el('div', {
        'class': 'mini' + (inRail ? ' wide-rail' : ''), role: 'img', 'aria-label': 'Draft Home preview'
      },
        header.showTitle && el('strong', { 'class': 'mini-title', text: header.title || 'Mirror' }),
        subtitle && el('div', { 'class': 'mini-subtitle', text: subtitle }),
        el('div', { 'class': 'mini-body' }, right ? apps : rail, right ? rail : apps));
      preview.style.background = palette.backdrop + ', ' + palette.bg;
      if (opacity < 100) {
        preview.style.setProperty('--mini-card', palette.surface + Math.round(opacity * 255 / 100).toString(16).padStart(2, '0'));
        preview.style.setProperty('--mini-border', 'transparent');
      }
      preview.style.setProperty('--mini-outer', radii.outerDp / 2 + 'px');
      preview.style.setProperty('--mini-inner', radii.innerDp / 2 + 'px');
      if (focused) preview.setAttribute('aria-label', 'Draft Home preview. Focused on ' + nameOf(focused.entry));
      return preview;
    }

    function renderLook() {
      var titles = panelTitles();
      var palette = paletteFor(Model.look(state.draft, 'theme'));
      var font = Model.lookName('font', Model.effectiveStyle(state.draft, 'font', palette));
      var controls = el('div', {},
        themeSwatches(),
        lookSegments('colorMode', 'Mode'),
        lookSegments('layout', 'Layout', TEXT.layoutNote),
        lookSegments('railPosition', 'Rail side', TEXT.railNote),
        lookSegments('font', 'Font', null, 'seg pairs'),
        lookSegments('tileRadius', 'Tile corners', null, 'seg wrap3'),
        lookSegments('tileShadow', 'Tile shadow', null, 'seg pairs'),
        lookSegments('tileLabels', 'Tile labels'),
        cardOpacityControl());
      if (titles.length) {
        var names = el('ul', { 'class': 'panel-names' });
        titles.forEach(function (title) { names.append(el('li', { text: title })); });
        controls.append(
          lookSegments('panelPlacement', 'Panel position'),
          names,
          el('p', { 'class': 'hint', text: TEXT.panelNote }));
      }
      main.append(el('div', { 'class': 'look' },
        el('div', {}, lookPreview(palette), el('p', { 'class': 'hint', text: font + ' on TV. See on Home shows the packaged face and any active schedule.' })),
        controls));
    }

    function openScheduleSheet(existing) {
      sheetOpener = existing ? 'edit-sched:' + existing.id : 'add-schedule';
      var form = {
        id: existing ? existing.id : 'night',
        from: existing ? existing.from : '21:00',
        to: existing ? existing.to : '07:00',
        days: existing && Array.isArray(existing.days) ? existing.days.slice() : [],
        theme: existing && existing.set && existing.set.theme ? existing.set.theme : '',
        colorMode: existing && existing.set && existing.set.colorMode ? existing.set.colorMode : 'dark',
        idleMinutes: existing && existing.set && existing.set.screenRest && existing.set.screenRest.idleMinutes !== undefined
          ? String(existing.set.screenRest.idleMinutes) : ''
      };
      var idInput = el('input', {
        'class': 'field', id: 'sched-id', type: 'text', value: form.id, autocomplete: 'off', 'data-focus': 'sched-id'
      });
      var fromInput = el('input', {
        'class': 'field', id: 'sched-from', type: 'text', value: form.from, placeholder: '21:00', autocomplete: 'off', 'data-focus': 'sched-from'
      });
      var toInput = el('input', {
        'class': 'field', id: 'sched-to', type: 'text', value: form.to, placeholder: '07:00', autocomplete: 'off', 'data-focus': 'sched-to'
      });
      var dayRow = el('div', { 'class': 'seg wrap4' });
      var themeRow = el('div', { 'class': 'seg wrap3' });
      var modeRow = el('div', { 'class': 'seg' });
      var msg = el('p', { 'class': 'message', role: 'alert' });

      function renderDayRow() {
        dayRow.textContent = '';
        Model.SCHEDULE_DAYS.forEach(function (d) {
          var on = form.days.indexOf(d) >= 0;
          dayRow.append(button(d.slice(0, 1).toUpperCase() + d.slice(1), 'sched-day:' + d, function () {
            var idx = form.days.indexOf(d);
            if (idx >= 0) form.days.splice(idx, 1);
            else form.days.push(d);
            renderDayRow();
          }, 'segment', { 'aria-pressed': on ? 'true' : 'false' }));
        });
      }

      function renderThemeRow() {
        themeRow.textContent = '';
        [['', 'Keep']].concat(Object.keys(Model.NAMES.theme).map(function (k) { return [k, Model.NAMES.theme[k]]; })).forEach(function (pair) {
          themeRow.append(button(pair[1], 'sched-theme:' + (pair[0] || 'keep'), function () {
            form.theme = pair[0];
            renderThemeRow();
          }, 'segment', { 'aria-pressed': form.theme === pair[0] ? 'true' : 'false' }));
        });
      }

      function renderModeRow() {
        modeRow.textContent = '';
        [['', 'Keep'], ['dark', 'Dark'], ['light', 'Light']].forEach(function (pair) {
          modeRow.append(button(pair[1], 'sched-mode:' + (pair[0] || 'keep'), function () {
            form.colorMode = pair[0];
            renderModeRow();
          }, 'segment', { 'aria-pressed': form.colorMode === pair[0] ? 'true' : 'false' }));
        });
      }

      renderDayRow();
      renderThemeRow();
      renderModeRow();

      var saveBtn = button('Save window', 'sched-save', function () {
        var setObj = {};
        if (form.theme) setObj.theme = form.theme;
        if (form.colorMode) setObj.colorMode = form.colorMode;
        if (form.idleMinutes !== '') setObj.screenRest = { idleMinutes: Number(form.idleMinutes) };
        var winObj = {
          id: idInput.value.trim(),
          from: fromInput.value.trim(),
          to: toInput.value.trim(),
          set: setObj
        };
        if (form.days.length > 0 && form.days.length < 7) {
          winObj.days = Model.SCHEDULE_DAYS.filter(function (d) { return form.days.indexOf(d) >= 0; });
        }
        var res = Model.saveScheduleWindow(state.draft, winObj);
        if (res.error) {
          msg.textContent = res.error === 'overlap' ? TEXT.schedOverlap
            : res.error === 'time' ? TEXT.schedTime
            : res.error === 'id' ? TEXT.schedId
            : res.error === 'maxWindows' ? TEXT.schedMax
            : TEXT.schedEmpty;
          msg.className = 'message err';
          return;
        }
        apply(res.draft);
        closeSheet();
        render('add-schedule');
      }, 'btn wide');

      openSheet('schedule', existing ? 'Edit schedule window' : 'Add schedule window', el('div', {},
        el('p', { 'class': 'big', text: existing ? 'Edit schedule window' : 'Add schedule window' }),
        el('label', { 'class': 'label', 'for': 'sched-id', text: 'Window ID' }),
        idInput,
        el('div', { 'class': 'row2' },
          el('div', {}, el('label', { 'class': 'label', 'for': 'sched-from', text: 'From (HH:MM)' }), fromInput),
          el('div', {}, el('label', { 'class': 'label', 'for': 'sched-to', text: 'To (HH:MM)' }), toInput)),
        el('div', { 'class': 'group' },
          el('p', { 'class': 'label', text: 'Days (leave all off for every day)' }),
          dayRow),
        el('div', { 'class': 'group' }, el('p', { 'class': 'label', text: 'Theme override' }), themeRow),
        el('div', { 'class': 'group' }, el('p', { 'class': 'label', text: 'Mode override' }), modeRow),
        msg,
        el('div', { 'class': 'stack' },
          saveBtn,
          button('Cancel', 'sched-cancel', closeSheet, 'btn quiet wide'))));
      idInput.focus();
    }

    function renderRest() {
      var rest = Model.restOf(state.draft);
      var shown = Model.restDisplay(rest);
      var displays = ['panels', 'clock', 'blackout'];
      // Only a profile file can choose a rest screen with panels and no clock, so it is offered back.
      if (shown === 'panelsOnly' || Model.restDisplay(Model.restOf(state.model.base)) === 'panelsOnly') {
        displays.push('panelsOnly');
      }
      var windows = Model.scheduleOf(state.draft);
      var schedCard = el('section', { 'class': 'sync-card' },
        el('h2', { text: 'Schedule' }),
        el('p', { 'class': 'hint', text: TEXT.scheduleNote }));
      windows.forEach(function (w) {
        var bits = [w.from + ' - ' + w.to];
        if (w.days && w.days.length) bits.push(w.days.join(', '));
        if (w.set && w.set.theme) bits.push(Model.NAMES.theme[w.set.theme] || w.set.theme);
        if (w.set && w.set.colorMode) bits.push(Model.NAMES.colorMode[w.set.colorMode] || w.set.colorMode);
        schedCard.append(el('div', { 'class': 'listrow' },
          el('span', { 'class': 'txt' }, el('b', { text: w.id }), el('small', { text: bits.join(' \u00b7 ') })),
          button('Remove', 'rm-sched:' + w.id, function () {
            apply(Model.removeScheduleWindow(state.draft, w.id));
            render('add-schedule');
          }, 'btn quiet')));
      });
      schedCard.append(button('Add schedule window', 'add-schedule', function () { openScheduleSheet(null); }, 'btn quiet wide', {
        disabled: windows.length >= Model.MAX_SCHEDULE_WINDOWS
      }));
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
        })),
        schedCard);
    }

    // Profile Sync

    function canSealSync() {
      return !!(Seal && sealKey && state.sync.data && state.sync.data.sealing);
    }

    function formFromSyncData(data) {
      var src = data && data.source ? data.source : null;
      var provider = src ? src.kind : 'off';
      var credState = data && data.credential ? data.credential.state : 'none';
      return {
        provider: provider,
        tvName: (data && data.thisTv && data.thisTv.tvName) || '',
        mode: (data && data.mode) || 'auto',
        intervalMinutes: data && typeof data.intervalMinutes === 'number' ? data.intervalMinutes : 15,
        ghOwner: src && src.kind === 'github' ? (src.owner || '') : '',
        ghRepo: src && src.kind === 'github' ? (src.repo || '') : '',
        ghRef: src && src.kind === 'github' ? (src.ref || 'main') : 'main',
        ghPath: src && src.kind === 'github' ? (src.path || '') : '',
        glBaseUrl: src && src.kind === 'gitlab' ? (src.baseUrl || 'https://gitlab.com') : 'https://gitlab.com',
        glProject: src && src.kind === 'gitlab' ? (src.project || '') : '',
        glRef: src && src.kind === 'gitlab' ? (src.ref || 'main') : 'main',
        glPath: src && src.kind === 'gitlab' ? (src.path || '') : '',
        httpUrl: src && src.kind === 'http' ? (src.url || '') : '',
        httpAuthType: src && src.kind === 'http' && src.auth ? (src.auth.type || 'none') : 'none',
        httpHeaderName: src && src.kind === 'http' && src.auth && src.auth.type === 'header' ? (src.auth.name || '') : '',
        pasteUrl: '',
        tokenMode: credState === 'stored' ? 'keep' : 'enter',
        tokenValue: ''
      };
    }

    function loadProfileSync(resetForm) {
      if (state.phase !== 'editing' && state.phase !== 'loading') return;
      state.sync.loading = true;
      state.sync.error = null;
      if (state.phase === 'editing' && state.tab === 'sync') render();
      request(base + 'profile-sync.json').then(function (response) {
        state.sync.loading = false;
        if (state.phase !== 'editing') return null;
        if (response.status === 409) return finish('conflict');
        if (ENDED_STATUSES.indexOf(response.status) >= 0) return finish('ended');
        if (!response.ok) throw new Error('HTTP ' + response.status);
        return response.json().then(function (data) {
          if (state.phase !== 'editing') return;
          state.sync.data = data;
          state.sync.loaded = true;
          state.sync.error = null;
          if (!state.sync.form || resetForm) state.sync.form = formFromSyncData(data);
          if (state.tab === 'sync') render();
        });
      }).catch(function () {
        state.sync.loading = false;
        if (state.phase !== 'editing') return;
        state.sync.error = 'Couldn\u2019t load Profile Sync settings from the TV.';
        if (state.tab === 'sync') render();
      });
    }

    function syncSourcePayload(form) {
      if (form.provider === 'github') {
        var owner = form.ghOwner.trim();
        var repo = form.ghRepo.trim();
        var ghRef = form.ghRef.trim() || 'main';
        var ghPath = form.ghPath.trim();
        if (!Model.isSyncOwner(owner)) return { error: 'Check the GitHub owner.' };
        if (!Model.isSyncRepo(repo)) return { error: 'Check the repository name.' };
        if (!Model.isSyncRef(ghRef)) return { error: 'Check the branch, tag or commit.' };
        if (!Model.isSyncPath(ghPath)) return { error: 'Use a relative path to a .json file.' };
        return { source: { kind: 'github', owner: owner, repo: repo, ref: ghRef, path: ghPath } };
      }
      if (form.provider === 'gitlab') {
        var baseUrl = (form.glBaseUrl.trim() || 'https://gitlab.com').replace(/\/+$/, '');
        var project = form.glProject.trim();
        var glRef = form.glRef.trim() || 'main';
        var glPath = form.glPath.trim();
        if (!Model.isSyncGitLabProject(project)) return { error: 'Check the GitLab project.' };
        if (!Model.isSyncRef(glRef)) return { error: 'Check the branch, tag or commit.' };
        if (!Model.isSyncPath(glPath)) return { error: 'Use a relative path to a .json file.' };
        return { source: { kind: 'gitlab', baseUrl: baseUrl, project: project, ref: glRef, path: glPath } };
      }
      if (form.provider === 'http') {
        var url = form.httpUrl.trim();
        if (!url) return { error: 'Enter a profile URL.' };
        var auth = { type: form.httpAuthType || 'none' };
        if (auth.type === 'header') {
          var headerName = form.httpHeaderName.trim();
          if (!Model.isAllowedSyncHeaderName(headerName)) return { error: 'Use a valid custom header name.' };
          auth.name = headerName;
        }
        return { source: { kind: 'http', url: url, auth: auth } };
      }
      return { error: 'Choose a sync provider first.' };
    }

    function formSourceSnapshot(form) {
      if (!form) return null;
      if (form.provider === 'github') {
        return { kind: 'github', owner: form.ghOwner, repo: form.ghRepo };
      }
      if (form.provider === 'gitlab') {
        return { kind: 'gitlab', baseUrl: form.glBaseUrl, project: form.glProject };
      }
      if (form.provider === 'http') {
        return { kind: 'http', url: form.httpUrl, auth: { type: form.httpAuthType, name: form.httpHeaderName } };
      }
      return null;
    }

    function syncScopeMatchesSaved(form, data) {
      if (!data || !data.source || !data.credential || data.credential.state !== 'stored') return false;
      var currentScope = Model.syncCredentialScope(formSourceSnapshot(form));
      var savedScope = Model.syncCredentialScope(data.source);
      return !!currentScope && currentScope === savedScope;
    }

    function reconcileTokenModeForScope(form, data) {
      if (!form) return false;
      if (!syncScopeMatchesSaved(form, data) && (form.tokenMode === 'keep' || form.tokenMode === 'clear')) {
        form.tokenMode = 'enter';
        form.tokenValue = '';
        return true;
      }
      return false;
    }

    function clearPasteBannerInDom() {
      state.sync.pasteNote = null;
      if (state.sync.form) state.sync.form.pasteUrl = '';
      var pasteInput = doc.getElementById('sync-paste-input');
      if (pasteInput && pasteInput.value) pasteInput.value = '';
      var pasteNoteNode = doc.getElementById('sync-paste-note');
      if (pasteNoteNode) pasteNoteNode.textContent = '';
    }

    function onSyncProviderFieldInput(focusKeyName, scopeSensitive) {
      clearPasteBannerInDom();
      if (scopeSensitive && reconcileTokenModeForScope(state.sync.form, state.sync.data)) {
        render(focusKeyName);
        var active = find(focusKeyName);
        if (active && typeof active.setSelectionRange === 'function') {
          var end = active.value.length;
          active.setSelectionRange(end, end);
        }
      }
    }

    function syncCredentialPayload(form, forSave) {
      if (form.provider === 'http' && form.httpAuthType === 'none') {
        return { credential: { action: forSave ? 'clear' : 'none' } };
      }
      if (form.tokenMode === 'keep' && syncScopeMatchesSaved(form, state.sync.data)) {
        return { credential: { action: 'keep' } };
      }
      if (form.tokenMode === 'clear') {
        return { credential: { action: forSave ? 'clear' : 'none' } };
      }
      var token = form.tokenValue;
      if (token && token.length > 0) {
        if (!canSealSync()) {
          return { error: 'Scan the QR code on the TV to send a token.' };
        }
        if (token.length > 1024 || !/^[\x21-\x7e]{1,1024}$/.test(token)) {
          return { error: 'Token contains unsupported characters or is too long.' };
        }
        try {
          return { credential: { action: 'replace', sealed: Seal.sealString(sealKey, token) } };
        } catch (error) {
          return { error: 'Token contains unsupported characters or is too long.' };
        }
      }
      if (form.provider === 'http' && form.httpAuthType !== 'none') {
        return { error: 'Enter a read-only access token for this authentication mode.' };
      }
      return { credential: { action: forSave ? 'clear' : 'none' } };
    }

    function syncTvNamePayload(form) {
      var trimmed = form.tvName.trim();
      if (!trimmed) return { tvName: null };
      if (!Model.isValidDeviceId(trimmed)) {
        return { error: 'This TV name must be 1 to 32 lowercase letters, numbers, or hyphens starting with a letter.' };
      }
      return { tvName: trimmed };
    }

    function testProfileSync() {
      var form = state.sync.form;
      if (!form || state.sync.testing) return;
      state.sync.saveError = null;
      state.sync.testResult = null;
      var tvCheck = syncTvNamePayload(form);
      if (tvCheck.error) {
        state.sync.testResult = { ok: false, error: tvCheck.error };
        render('sync-test');
        return;
      }
      var srcCheck = syncSourcePayload(form);
      if (srcCheck.error) {
        state.sync.testResult = { ok: false, error: srcCheck.error };
        render('sync-test');
        return;
      }
      var credCheck = syncCredentialPayload(form, false);
      if (credCheck.error) {
        state.sync.testResult = { ok: false, error: credCheck.error };
        render('sync-test');
        return;
      }
      state.sync.testing = true;
      render('sync-test');
      request(base + 'profile-sync/test', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          source: srcCheck.source,
          credential: credCheck.credential,
          tvName: tvCheck.tvName
        })
      }).then(function (response) {
        state.sync.testing = false;
        if (state.phase !== 'editing') return null;
        if (response.status === 409) return finish('conflict');
        if (ENDED_STATUSES.indexOf(response.status) >= 0) return finish('ended');
        return response.json().catch(function () { return {}; }).then(function (data) {
          if (state.phase !== 'editing') return;
          if (!response.ok) {
            state.sync.testResult = { ok: false, error: data.error || ('Test failed (HTTP ' + response.status + ').') };
          } else {
            state.sync.testResult = data;
          }
          render('sync-test');
        });
      }).catch(function () {
        state.sync.testing = false;
        if (state.phase !== 'editing') return;
        state.sync.testResult = { ok: false, error: 'Could not reach the TV. Check if the session is still open.' };
        render('sync-test');
      });
    }

    function saveProfileSync() {
      var form = state.sync.form;
      if (!form || state.sync.saving) return;
      state.sync.saveError = null;
      var tvCheck = syncTvNamePayload(form);
      if (tvCheck.error) {
        state.sync.saveError = tvCheck.error;
        render('sync-save');
        return;
      }
      var srcCheck = syncSourcePayload(form);
      if (srcCheck.error) {
        state.sync.saveError = srcCheck.error;
        render('sync-save');
        return;
      }
      var credCheck = syncCredentialPayload(form, true);
      if (credCheck.error) {
        state.sync.saveError = credCheck.error;
        render('sync-save');
        return;
      }
      state.sync.saving = true;
      render('sync-save');
      request(base + 'profile-sync/save', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          enabled: true,
          mode: form.mode,
          intervalMinutes: form.intervalMinutes,
          source: srcCheck.source,
          credential: credCheck.credential,
          tvName: tvCheck.tvName
        })
      }).then(function (response) {
        state.sync.saving = false;
        if (state.phase !== 'editing') return null;
        if (response.ok) {
          form.tokenValue = '';
          forgetSealKey();
          return finish('sync-sent');
        }
        if (response.status === 409) return finish('conflict');
        if (ENDED_STATUSES.indexOf(response.status) >= 0) return finish('ended');
        return response.json().catch(function () { return {}; }).then(function (data) {
          if (state.phase !== 'editing') return;
          state.sync.saveError = data.error || ('Could not save (HTTP ' + response.status + ').');
          render('sync-save');
        });
      }).catch(function () {
        state.sync.saving = false;
        if (state.phase !== 'editing') return;
        state.sync.saveError = 'Could not reach the TV. Check if the session is still open.';
        render('sync-save');
      });
    }

    function runSyncNow() {
      if (state.sync.syncingNow) return;
      state.sync.syncingNow = true;
      state.sync.nowNotice = null;
      render('sync-now');
      request(base + 'profile-sync/now', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: '{}'
      }).then(function (response) {
        state.sync.syncingNow = false;
        if (state.phase !== 'editing') return null;
        if (response.status === 409) return finish('conflict');
        if (ENDED_STATUSES.indexOf(response.status) >= 0) return finish('ended');
        return response.json().catch(function () { return {}; }).then(function (data) {
          if (state.phase !== 'editing') return;
          if (!response.ok) {
            state.sync.nowNotice = { ok: false, text: data.error || 'Sync check failed.' };
          } else {
            var label = syncStateLabel(data.state);
            if (data.fingerprintShort) label += ' \u00b7 blob ' + data.fingerprintShort;
            if (data.error) label += ' (' + data.error + ')';
            state.sync.nowNotice = { ok: !data.error, text: label };
          }
          loadProfileSync(false);
          render('sync-now');
        });
      }).catch(function () {
        state.sync.syncingNow = false;
        if (state.phase !== 'editing') return;
        state.sync.nowNotice = { ok: false, text: 'Could not reach the TV.' };
        render('sync-now');
      });
    }

    function openDisconnectSheet() {
      var data = state.sync.data;
      if (!data || !data.configured) return;
      sheetOpener = 'sync-disconnect';
      var unsynced = data.unsyncedKeys || [];
      var buttons = unsynced.length
        ? el('div', { 'class': 'stack' },
            button('Keep changes & disconnect', 'sync-disconnect-keep', function () {
              closeSheet();
              disconnectProfileSync(true);
            }, 'btn wide'),
            button('Discard changes & disconnect', 'sync-disconnect-discard', function () {
              closeSheet();
              disconnectProfileSync(false);
            }, 'btn quiet wide'),
            button('Cancel', 'sync-disconnect-cancel', closeSheet, 'btn quiet wide'))
        : el('div', { 'class': 'stack' },
            button('Disconnect', 'sync-disconnect-confirm', function () {
              closeSheet();
              disconnectProfileSync(true);
            }, 'btn wide'),
            button('Cancel', 'sync-disconnect-cancel', closeSheet, 'btn quiet wide'));
      var bodyText = unsynced.length
        ? 'Your current Home layout stays on this TV and any saved token will be cleared. Unsynced changes: ' + unsynced.join(', ') + '.'
        : 'Your current Home layout stays on this TV and any saved token will be cleared.';
      openSheet('sync-disconnect', 'Disconnect Profile Sync?', el('div', {},
        el('p', { 'class': 'big', text: 'Disconnect Profile Sync?' }),
        el('p', { 'class': 'p', text: bodyText }),
        buttons), 'alertdialog');
      focusKey('sync-disconnect-cancel');
    }

    function disconnectProfileSync(keepChanges) {
      if (state.sync.disconnecting) return;
      state.sync.disconnecting = true;
      state.sync.saveError = null;
      render();
      request(base + 'profile-sync/disconnect', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ keepChanges: !!keepChanges })
      }).then(function (response) {
        state.sync.disconnecting = false;
        if (state.phase !== 'editing') return null;
        if (response.status === 409) return finish('conflict');
        if (ENDED_STATUSES.indexOf(response.status) >= 0) return finish('ended');
        if (!response.ok) {
          state.sync.saveError = 'Could not finish disconnecting Profile Sync. Choose Disconnect to retry.';
          render();
          return null;
        }
        state.sync.testResult = null;
        state.sync.nowNotice = { ok: true, text: 'Profile Sync disconnected. Home layout unchanged.' };
        loadProfileSync(true);
        return null;
      }).catch(function () {
        state.sync.disconnecting = false;
        if (state.phase !== 'editing') return;
        state.sync.saveError = 'Could not reach the TV.';
        render();
      });
    }

    function copyOverlaySnippet(snippet) {
      function done() {
        state.sync.copyNotice = 'Overlay snippet copied.';
        announce('Overlay snippet copied.');
        render('sync-copy-overlay');
      }
      function fallbackCopy() {
        var area = el('textarea', { readonly: true, text: snippet });
        area.value = snippet;
        area.style.position = 'fixed';
        area.style.opacity = '0';
        doc.body.append(area);
        area.select();
        try {
          doc.execCommand('copy');
        } catch (error) {
          // Selection copy best-effort in insecure HTTP contexts.
        }
        area.remove();
        done();
      }
      if (win.navigator && win.navigator.clipboard && typeof win.navigator.clipboard.writeText === 'function') {
        win.navigator.clipboard.writeText(snippet).then(done, fallbackCopy);
      } else {
        fallbackCopy();
      }
    }

    function syncStateLabel(code) {
      var labels = {
        disabled: 'Off',
        checking: 'Checking',
        up_to_date: 'Up to date',
        staged: 'Update waiting on TV',
        diverged: 'Update skipped on TV',
        offline: 'Offline',
        invalid: 'Remote file rejected',
        needs_action: 'Needs attention'
      };
      return labels[code] || code || 'Off';
    }

    function syncSourceSummary(source) {
      if (!source) return 'Not set';
      if (source.kind === 'github') return 'GitHub \u00b7 ' + source.owner + '/' + source.repo + '@' + source.ref + ' \u00b7 ' + source.path;
      if (source.kind === 'gitlab') return 'GitLab \u00b7 ' + source.project + '@' + source.ref + ' \u00b7 ' + source.path;
      return 'HTTPS URL \u00b7 ' + source.url;
    }

    function syncTextField(id, label, value, focusKeyName, onChange, options) {
      var opts = options || {};
      var input = el('input', {
        id: id,
        'class': 'field',
        type: opts.type || 'text',
        value: value,
        placeholder: opts.placeholder || '',
        maxlength: opts.maxlength || null,
        autocomplete: 'off',
        spellcheck: 'false',
        disabled: !!opts.disabled,
        'data-focus': focusKeyName
      });
      input.value = value;
      input.addEventListener('input', function () { onChange(input.value, input); });
      return el('div', { 'class': 'sync-field' },
        el('label', { 'for': id, text: label }),
        input,
        opts.hint && el('p', { 'class': 'hint', text: opts.hint }));
    }

    function renderSync() {
      var sync = state.sync;
      if (sync.loading && !sync.loaded) {
        main.append(el('p', { 'class': 'note', text: 'Reading Profile Sync settings from your TV\u2026' }));
        return;
      }
      if (sync.error && !sync.loaded) {
        main.append(
          el('div', { 'class': 'toast err', role: 'alert', text: sync.error }),
          button('Try again', 'sync-reload', function () { loadProfileSync(true); }, 'btn wide'));
        return;
      }
      var data = sync.data;
      var form = sync.form;
      if (!data || !form) {
        loadProfileSync(true);
        main.append(el('p', { 'class': 'note', text: 'Reading Profile Sync settings from your TV\u2026' }));
        return;
      }

      if (data.configured) {
        var statusBits = [syncStateLabel(data.status && data.status.state)];
        if (data.status && data.status.fingerprintShort) statusBits.push('blob ' + data.status.fingerprintShort);
        if (data.status && data.status.error) statusBits.push(data.status.error);
        main.append(el('section', { 'class': 'sync-card' },
          el('h2', { text: 'Current sync status' }),
          el('p', { 'class': 'sync-meta', text: syncSourceSummary(data.source) }),
          el('p', { 'class': 'sync-meta', text: statusBits.join(' \u00b7 ') }),
          sync.nowNotice && el('div', {
            'class': 'toast ' + (sync.nowNotice.ok ? 'ok' : 'err'),
            role: 'status',
            text: sync.nowNotice.text
          }),
          el('div', { 'class': 'sync-actions' },
            button(sync.syncingNow ? 'Checking\u2026' : 'Sync now', 'sync-now', runSyncNow, 'btn', {
              disabled: sync.syncingNow || state.unreachable
            }),
            button('Disconnect', 'sync-disconnect', openDisconnectSheet, 'btn quiet', {
              disabled: sync.disconnecting || state.unreachable
            }))));
      }

      if (data.overlaySnippet) {
        var keysText = data.unsyncedKeys && data.unsyncedKeys.length
          ? 'Changed on this TV: ' + data.unsyncedKeys.join(', ') + '.'
          : 'This TV has local changes not yet in the synced profile.';
        main.append(el('section', { 'class': 'sync-card' },
          el('h2', { text: 'Unsynced changes on this TV' }),
          el('p', { 'class': 'sync-meta', text: keysText }),
          el('pre', { 'class': 'sync-snippet', 'data-focus': 'sync-overlay-snippet', text: data.overlaySnippet }),
          button('Copy as overlay', 'sync-copy-overlay', function () { copyOverlaySnippet(data.overlaySnippet); }, 'btn wide'),
          sync.copyNotice && el('p', { 'class': 'hint', role: 'status', text: sync.copyNotice })));
      }

      var tvMeta = 'Device codename: ' + ((data.thisTv && data.thisTv.deviceCodename) || 'unknown');
      if (data.thisTv && data.thisTv.matchedOverlay) {
        tvMeta += ' \u00b7 Matched overlay: ' + data.thisTv.matchedOverlay;
      }
      var tvErrorNode = el('p', { 'class': 'message', id: 'sync-tv-name-err', role: 'alert' });
      var tvField = syncTextField('sync-tv-name-input', 'This TV name', form.tvName, 'sync-tv-name', function (val, input) {
        form.tvName = val;
        var trimmed = val.trim();
        var invalid = trimmed.length > 0 && !Model.isValidDeviceId(trimmed);
        input.setAttribute('aria-invalid', invalid ? 'true' : 'false');
        tvErrorNode.className = invalid ? 'message err' : 'message';
        tvErrorNode.textContent = invalid
          ? 'Use 1 to 32 lowercase letters, numbers, or hyphens starting with a letter.'
          : '';
      }, { placeholder: 'office' });
      main.append(el('section', { 'class': 'sync-card' },
        el('h2', { text: 'This TV' }),
        tvField,
        tvErrorNode,
        el('p', { 'class': 'sync-meta', text: tvMeta })));

      var sourceCard = el('section', { 'class': 'sync-card' },
        el('h2', { text: 'Sync source' }),
        segments('sync-provider', 'Provider', 'HTTPS URL also supports a private LAN address (http://192.168.x.x).', SYNC_PROVIDERS.map(function (item) {
          return {
            value: item[0],
            text: item[1],
            pressed: form.provider === item[0],
            choose: function () {
              form.provider = item[0];
              form.pasteUrl = '';
              sync.pasteNote = null;
              sync.testResult = null;
              sync.saveError = null;
              reconcileTokenModeForScope(form, data);
              render('sync-provider:' + item[0]);
            }
          };
        })));

      if (form.provider === 'off' || form.provider === 'github' || form.provider === 'gitlab') {
        var pasteNote = el('p', { 'class': 'hint', id: 'sync-paste-note', role: 'status', text: sync.pasteNote || '' });
        sourceCard.append(syncTextField(
          'sync-paste-input',
          'Paste a GitHub or GitLab file URL',
          form.pasteUrl,
          'sync-paste-url',
          function (val) {
            form.pasteUrl = val;
            var parsed = Model.parseSyncBlobUrl(val);
            if (!parsed) {
              sync.pasteNote = null;
              pasteNote.textContent = '';
              return;
            }
            if (parsed.kind === 'github') {
              form.provider = 'github';
              form.ghOwner = parsed.owner;
              form.ghRepo = parsed.repo;
              form.ghRef = parsed.ref;
              form.ghPath = parsed.path;
              sync.pasteNote = 'Filled from GitHub URL.';
            } else {
              form.provider = 'gitlab';
              form.glBaseUrl = parsed.baseUrl;
              form.glProject = parsed.project;
              form.glRef = parsed.ref;
              form.glPath = parsed.path;
              sync.pasteNote = 'Filled from GitLab URL.';
            }
            reconcileTokenModeForScope(form, data);
            render('sync-paste-url');
          },
          { placeholder: 'https://github.com/owner/repo/blob/main/home.json' }
        ));
        if (sync.pasteNote) sourceCard.append(pasteNote);
      }

      if (form.provider === 'off') {
        sourceCard.append(el('p', {
          'class': 'note',
          text: 'Profile Sync is off. Choose GitHub, GitLab, or HTTPS URL to connect.'
        }));
        if (data.configured) {
          sourceCard.append(button('Disconnect', 'sync-off-disconnect', openDisconnectSheet, 'btn quiet wide', {
            disabled: sync.disconnecting || state.unreachable
          }));
        }
        main.append(sourceCard);
        return;
      }

      if (form.provider === 'github') {
        sourceCard.append(
          syncTextField('sync-gh-owner', 'Owner', form.ghOwner, 'sync-gh-owner', function (v) {
            form.ghOwner = v;
            onSyncProviderFieldInput('sync-gh-owner', true);
          }, { placeholder: 'georgebuilds' }),
          syncTextField('sync-gh-repo', 'Repository', form.ghRepo, 'sync-gh-repo', function (v) {
            form.ghRepo = v;
            onSyncProviderFieldInput('sync-gh-repo', true);
          }, { placeholder: 'home-config' }),
          syncTextField('sync-gh-ref', 'Branch, tag, or commit', form.ghRef, 'sync-gh-ref', function (v) {
            form.ghRef = v;
            onSyncProviderFieldInput('sync-gh-ref', false);
          }, { placeholder: 'main' }),
          syncTextField('sync-gh-path', 'File path', form.ghPath, 'sync-gh-path', function (v) {
            form.ghPath = v;
            onSyncProviderFieldInput('sync-gh-path', false);
          }, { placeholder: 'tvs/office.json' }));
      } else if (form.provider === 'gitlab') {
        sourceCard.append(
          syncTextField('sync-gl-base', 'GitLab address', form.glBaseUrl, 'sync-gl-base', function (v) {
            form.glBaseUrl = v;
            onSyncProviderFieldInput('sync-gl-base', true);
          }, { placeholder: 'https://gitlab.com' }),
          syncTextField('sync-gl-project', 'Project', form.glProject, 'sync-gl-project', function (v) {
            form.glProject = v;
            onSyncProviderFieldInput('sync-gl-project', true);
          }, { placeholder: 'group/project' }),
          syncTextField('sync-gl-ref', 'Branch, tag, or commit', form.glRef, 'sync-gl-ref', function (v) {
            form.glRef = v;
            onSyncProviderFieldInput('sync-gl-ref', false);
          }, { placeholder: 'main' }),
          syncTextField('sync-gl-path', 'File path', form.glPath, 'sync-gl-path', function (v) {
            form.glPath = v;
            onSyncProviderFieldInput('sync-gl-path', false);
          }, { placeholder: 'tvs/office.json' }));
      } else if (form.provider === 'http') {
        sourceCard.append(
          syncTextField('sync-http-url', 'HTTPS URL', form.httpUrl, 'sync-http-url', function (v) {
            form.httpUrl = v;
            onSyncProviderFieldInput('sync-http-url', true);
          }, {
            placeholder: 'https://example.com/home.json',
            hint: 'or a private LAN address (http://192.168.x.x)'
          }),
          segments('sync-http-auth', 'Authentication', null, HTTP_AUTH_MODES.map(function (item) {
            return {
              value: item[0],
              text: item[1],
              pressed: form.httpAuthType === item[0],
              choose: function () {
                form.httpAuthType = item[0];
                reconcileTokenModeForScope(form, data);
                render('sync-http-auth:' + item[0]);
              }
            };
          })));
        if (form.httpAuthType === 'header') {
          sourceCard.append(syncTextField('sync-http-header', 'Header name', form.httpHeaderName, 'sync-http-header', function (v) {
            form.httpHeaderName = v;
            onSyncProviderFieldInput('sync-http-header', true);
          }, { placeholder: 'X-Profile-Token' }));
        }
      }

      var showTokenSection = form.provider !== 'http' || form.httpAuthType !== 'none';
      if (showTokenSection) {
        var cred = data.credential || { state: 'none' };
        var scopeMatches = syncScopeMatchesSaved(form, data);
        var canSeal = canSealSync();
        if (form.tokenMode === 'keep' && scopeMatches && cred.state === 'stored') {
          var savedParts = ['Saved on TV'];
          var dateStr = Model.formatSyncDate(cred.savedAt);
          if (dateStr) savedParts.push(dateStr);
          savedParts.push(Model.formatSyncProtection(cred.protection));
          sourceCard.append(el('div', { 'class': 'sync-field' },
            el('p', { 'class': 'label', text: 'Read-only access token (saved on this TV only)' }),
            el('p', { 'class': 'sync-meta', text: savedParts.join(' \u00b7 ') }),
            el('div', { 'class': 'sync-actions' },
              button('Replace', 'sync-token-replace', function () {
                form.tokenMode = 'enter';
                form.tokenValue = '';
                render('sync-token');
              }, 'btn quiet', { disabled: !canSeal }),
              button('Remove', 'sync-token-remove', function () {
                form.tokenMode = 'clear';
                form.tokenValue = '';
                render('sync-token-keep');
              }, 'btn quiet')),
            !canSeal && el('p', { 'class': 'hint', text: 'Scan the QR code on the TV to send a token' })));
        } else if (form.tokenMode === 'clear' && scopeMatches && cred.state === 'stored') {
          sourceCard.append(el('div', { 'class': 'sync-field' },
            el('p', { 'class': 'label', text: 'Read-only access token (saved on this TV only)' }),
            el('p', { 'class': 'sync-meta', text: 'Saved token will be removed when you save to TV.' }),
            button('Keep saved token', 'sync-token-keep', function () {
              form.tokenMode = 'keep';
              render('sync-token-replace');
            }, 'btn quiet wide')));
        } else {
          if (cred.state === 'needs_reentry') {
            sourceCard.append(el('div', {
              'class': 'toast warn',
              role: 'alert',
              text: 'The saved token could not be read on this TV. Re-enter it here.'
            }));
          }
          var tokenHint = !canSeal
            ? 'Scan the QR code on the TV to send a token'
            : (cred.state === 'stored' && !scopeMatches)
              ? 'Source changed. Enter a read-only access token for this source, or leave empty for a public source.'
              : 'Sealed with the QR key on this phone before sending.';
          sourceCard.append(syncTextField(
            'sync-token-input',
            'Read-only access token (saved on this TV only)',
            form.tokenValue,
            'sync-token',
            function (v) { form.tokenValue = v; },
            {
              type: 'password',
              maxlength: 1024,
              disabled: !canSeal,
              placeholder: canSeal ? 'Optional for public repositories' : 'Scan the QR code on the TV to send a token',
              hint: tokenHint
            }
          ));
          if (cred.state === 'stored' && scopeMatches) {
            sourceCard.append(button('Keep saved token', 'sync-token-keep', function () {
              form.tokenMode = 'keep';
              form.tokenValue = '';
              render('sync-token-replace');
            }, 'btn quiet wide'));
          }
        }
      }

      sourceCard.append(
        segments('sync-mode', 'Mode', null, SYNC_MODES.map(function (item) {
          return {
            value: item[0],
            text: item[1],
            pressed: form.mode === item[0],
            choose: function () {
              form.mode = item[0];
              render('sync-mode:' + item[0]);
            }
          };
        })),
        segments('sync-interval', 'Check every', null, Model.SYNC_INTERVALS.map(function (minutes) {
          return {
            value: minutes,
            text: minutes === 0 ? 'Wake only' : String(minutes) + 'm',
            label: Model.syncIntervalLabel(minutes),
            pressed: form.intervalMinutes === minutes,
            choose: function () {
              form.intervalMinutes = minutes;
              render('sync-interval:' + minutes);
            }
          };
        })));

      if (sync.testResult) {
        if (sync.testResult.ok) {
          var okBanner = el('div', { 'class': 'toast ok', role: 'status' },
            el('span', {
              text: 'Connection OK' +
                (sync.testResult.fingerprintShort ? ' \u00b7 blob ' + sync.testResult.fingerprintShort : '') +
                (sync.testResult.bytes ? ' \u00b7 ' + sync.testResult.bytes + ' B' : '')
            }));
          sourceCard.append(okBanner);
          var diffLines = sync.testResult.changes || [];
          if (diffLines.length) {
            var ul = el('ul', { 'class': 'sync-diff' });
            diffLines.forEach(function (line) { ul.append(el('li', { text: line })); });
            sourceCard.append(ul);
          } else {
            sourceCard.append(el('p', { 'class': 'hint', text: 'Matches the current TV layout.' }));
          }
          if (sync.testResult.unavailable > 0) {
            sourceCard.append(el('p', {
              'class': 'hint',
              text: sync.testResult.unavailable + ' unavailable entries on this TV will be preserved.'
            }));
          }
        } else {
          sourceCard.append(el('div', {
            'class': 'toast err',
            role: 'alert',
            text: sync.testResult.error || 'Connection test failed.'
          }));
        }
      }

      if (sync.saveError) {
        sourceCard.append(el('div', { 'class': 'toast err', role: 'alert', text: sync.saveError }));
      }

      sourceCard.append(
        el('div', { 'class': 'sync-actions' },
          button(sync.testing ? 'Testing\u2026' : 'Test connection', 'sync-test', testProfileSync, 'btn quiet', {
            disabled: sync.testing || sync.saving || state.unreachable
          }),
          button(sync.saving ? 'Sending\u2026' : 'Save to TV', 'sync-save', saveProfileSync, 'btn', {
            disabled: sync.saving || sync.testing || state.unreachable
          })),
        el('p', { 'class': 'hint', text: 'You approve the connection on your TV remote before anything is saved.' }));

      main.append(sourceCard);
    }

    // Tabs

    function showTab(name) {
      state.tab = name;
      deselect();
      setToast(null);
      if (name === 'sync' && !state.sync.loaded && !state.sync.loading) {
        loadProfileSync(true);
      }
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
        else if (state.tab === 'sync') renderSync();
        else renderBoards();
      } else if (state.phase === 'sync-sent') {
        var syncSteps = el('ol', { 'class': 'steps' },
          el('li', { text: 'Pick up the TV remote. Cancel is selected, so nothing changes by accident.' }),
          el('li', { text: 'Review the sync source and layout preview on the TV.' }),
          el('li', { text: 'Choose ' }, el('b', { text: 'Apply' }), ' to connect Profile Sync.'));
        main.append(
          el('p', { 'class': 'big', tabindex: '-1', 'data-focus': 'result', text: 'Sent. Check your TV.' }),
          syncSteps,
          el('p', { 'class': 'hint', text: 'This page is finished. To edit again, choose Edit on your phone on the TV.' }));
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
      dock.hidden = state.phase !== 'editing' || state.tab === 'sync';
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
      chip.hidden = state.phase === 'sent' || state.phase === 'sync-sent';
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
      forgetSealKey();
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
        // Marks an edit of this TV; file uploads from this page leave it out and replace the profile.
        headers: { 'Content-Type': 'application/json', 'X-Mirror-Editor': '1' },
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
      if (state.tab === 'sync' && !state.sync.loaded && !state.sync.loading) {
        loadProfileSync(true);
      }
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
