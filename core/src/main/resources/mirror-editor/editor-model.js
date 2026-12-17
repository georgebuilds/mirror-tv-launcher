/*
 * Rules for the phone editor. This file does not touch the DOM, a clock or randomness.
 * The visibility, reorder, label, look and screen rest rules repeat core's Kotlin rules; the shared
 * tables in core/src/test/resources/editor-parity/ keep the two sides the same.
 */
(function (root, factory) {
  'use strict';
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.MirrorEditorModel = factory();
}(this, function () {
  'use strict';

  var LABEL_LENGTH = 32;
  var LABEL_COUNT = 256;
  var IDLE_WARNING_MS = 60000;
  var CAP_WARNING_MS = 120000;
  var KEEPALIVE_GAP_MS = 20000;
  var COPY_LENGTH = 512 * 1024;
  var COPY_FIELDS = ['version', 'order', 'hidden', 'shown', 'labels', 'theme', 'colorMode', 'layout',
    'railPosition', 'panelPlacement', 'panels', 'ambient'];
  var REST_FIELDS = ['idleMinutes', 'showClock', 'showPanels'];
  var BANNED = /[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/u;
  var NUMBER_WORDS = ['Zero', 'One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven', 'Eight', 'Nine'];
  var NAMES = {
    theme: { lumen: 'Lumen', hearth: 'Hearth', glade: 'Glade', filament: 'Filament' },
    colorMode: { dark: 'Dark', light: 'Light' },
    layout: { grid: 'Grid', list: 'List' },
    railPosition: { left: 'Left', right: 'Right' },
    panelPlacement: { top: 'Top', rail: 'In rail' }
  };
  var LOOK_DEFAULTS = { theme: 'lumen', colorMode: 'dark', layout: 'grid', railPosition: 'left', panelPlacement: 'top' };
  var LOOK_TITLES = {
    theme: 'Theme', colorMode: 'Mode', layout: 'Layout', railPosition: 'Rail side', panelPlacement: 'Panel position'
  };
  var IDLE_MINUTES = [0, 5, 10, 15, 30];
  var REST_DISPLAYS = {
    panels: { label: 'Clock & panels', showClock: true, showPanels: true },
    clock: { label: 'Clock only', showClock: true, showPanels: false },
    blackout: { label: 'Blackout', showClock: false, showPanels: false },
    panelsOnly: { label: 'Panels only', showClock: false, showPanels: true }
  };

  function own(object, key) {
    return !!object && Object.prototype.hasOwnProperty.call(object, key);
  }

  function copy(value) {
    return JSON.parse(JSON.stringify(value));
  }

  function without(list, id) {
    return (list || []).filter(function (item) { return item !== id; });
  }

  function has(list, id) {
    return !!list && list.indexOf(id) >= 0;
  }

  // Once control, format and line separator characters are rejected, trim() removes the same
  // spaces as Kotlin's trim, including the no-break spaces.
  function trimLabel(raw) {
    return raw.trim();
  }

  /** Mirrors ProfileLabels.sanitize, with the reason a name is refused. */
  function checkLabel(raw) {
    if (BANNED.test(raw)) return { status: 'char', value: null };
    var value = trimLabel(raw);
    if (!value) return { status: 'empty', value: null };
    if (value.length > LABEL_LENGTH) return { status: 'long', value: null };
    return { status: 'ok', value: value };
  }

  /** Mirrors HomeProfile.toggleVisibility. */
  function toggleVisibility(hidden, shown, id, standard) {
    var visible = !has(hidden, id) && (!standard || has(shown, id));
    if (standard) {
      return { hidden: without(hidden, id), shown: visible ? without(shown, id) : without(shown, id).concat(id) };
    }
    return { hidden: visible ? without(hidden, id).concat(id) : without(hidden, id), shown: without(shown, id) };
  }

  /** Mirrors the TV's move: visible items take the visible slots in their new order. */
  function reorderVisible(order, visible) {
    var moving = new Set(visible);
    var next = 0;
    var result = order.map(function (id) { return moving.has(id) ? visible[next++] : id; });
    return result.concat(visible.slice(next));
  }

  function isVisible(draft, entry) {
    if (has(draft.hidden, entry.id)) return false;
    return entry.kind !== 'standard' || has(draft.shown, entry.id);
  }

  function ordered(draft, entries) {
    var rank = new Map();
    draft.order.forEach(function (id, index) { rank.set(id, index); });
    return entries.map(function (entry, index) {
      return { entry: entry, rank: rank.has(entry.id) ? rank.get(entry.id) : draft.order.length + index };
    }).sort(function (a, b) { return a.rank - b.rank; }).map(function (item) { return item.entry; });
  }

  function visibleEntries(draft, entries) {
    return ordered(draft, entries).filter(function (entry) { return isVisible(draft, entry); });
  }

  function offHomeEntries(draft, entries) {
    return ordered(draft, entries).filter(function (entry) { return !isVisible(draft, entry); });
  }

  function ids(entries) {
    return entries.map(function (entry) { return entry.id; });
  }

  function displayName(draft, entry) {
    return own(draft.labels, entry.id) ? draft.labels[entry.id] : entry.tvName;
  }

  function boards(draft, entries, pageSize) {
    var visible = visibleEntries(draft, entries);
    var pages = [];
    for (var start = 0; start < visible.length; start += pageSize) {
      pages.push({
        title: start === 0 ? 'First screen' : 'Page ' + (pages.length + 1),
        items: visible.slice(start, start + pageSize).map(function (entry, index) {
          return { entry: entry, position: start + index + 1 };
        })
      });
    }
    return pages;
  }

  function savedIds(profile) {
    return [].concat(profile.order, profile.hidden || [], profile.shown || [], Object.keys(profile.labels || {}));
  }

  function unavailableCount(draft, entries) {
    var installed = new Set(ids(entries));
    return new Set(savedIds(draft).filter(function (id) { return !installed.has(id); })).size;
  }

  /** Returns a draft with the lists the profile format leaves out when empty removed. */
  function tidy(draft) {
    if (draft.shown && draft.shown.length === 0) delete draft.shown;
    if (draft.labels && Object.keys(draft.labels).length === 0) delete draft.labels;
    return draft;
  }

  function toggle(draft, entry) {
    var next = copy(draft);
    var lists = toggleVisibility(next.hidden || [], next.shown || [], entry.id, entry.kind === 'standard');
    next.hidden = lists.hidden;
    next.shown = lists.shown;
    return tidy(next);
  }

  /** Moves a visible item to a zero-based position among the visible items. */
  function moveTo(draft, entries, id, index) {
    var visible = ids(visibleEntries(draft, entries));
    if (visible.indexOf(id) < 0) return draft;
    var rest = without(visible, id);
    var target = Math.max(0, Math.min(index, rest.length));
    rest.splice(target, 0, id);
    var next = copy(draft);
    next.order = reorderVisible(next.order, rest);
    return next;
  }

  /**
   * Applies the rename sheet's text. An empty name and the TV's own name remove the custom name.
   * Returns { draft } or { error: 'long' | 'char' | 'count' }.
   */
  function rename(draft, entry, raw) {
    var checked = checkLabel(raw);
    if (checked.status === 'long' || checked.status === 'char') return { error: checked.status };
    var value = checked.value;
    if (value === displayName(draft, entry)) return { draft: draft };
    var next = copy(draft);
    var labels = next.labels || {};
    if (value === null || value === entry.tvName) {
      delete labels[entry.id];
    } else {
      if (!own(labels, entry.id) && Object.keys(labels).length >= LABEL_COUNT) return { error: 'count' };
      labels[entry.id] = value;
    }
    next.labels = labels;
    return { draft: tidy(next) };
  }

  /** Another item's name that matches, ignoring case, or null. */
  function duplicateName(draft, entries, id, raw) {
    var wanted = trimLabel(raw).toLowerCase();
    for (var i = 0; i < entries.length; i++) {
      var name = displayName(draft, entries[i]);
      if (entries[i].id !== id && name.toLowerCase() === wanted) return name;
    }
    return null;
  }

  function initials(name) {
    var words = name.split(/\s+/).filter(Boolean);
    if (!words.length) return '';
    var first = Array.from(words[0]);
    if (words.length === 1) return first[0].toUpperCase() + (first[1] || '');
    return (first[0] + Array.from(words[words.length - 1])[0]).toUpperCase();
  }

  /** The positions in `values` that form a longest increasing run; the rest were moved. */
  function longestRun(values) {
    var length = [];
    var previous = [];
    var best = -1;
    for (var i = 0; i < values.length; i++) {
      length[i] = 1;
      previous[i] = -1;
      for (var j = 0; j < i; j++) {
        if (values[j] < values[i] && length[j] + 1 > length[i]) {
          length[i] = length[j] + 1;
          previous[i] = j;
        }
      }
      if (best < 0 || length[i] >= length[best]) best = i;
    }
    var kept = new Set();
    for (var at = best; at >= 0; at = previous[at]) kept.add(at);
    return kept;
  }

  function shiftText(count, direction) {
    var amount = count < NUMBER_WORDS.length ? NUMBER_WORDS[count] : String(count);
    return amount + (count === 1 ? ' app shifts ' : ' apps shift ') + direction + ' one.';
  }

  /** The value a profile has for a look field, or the TV's default when the field is left out. */
  function look(profile, field) {
    return profile[field] || LOOK_DEFAULTS[field];
  }

  /** Returns a draft with one look field set, written the way the TV writes a profile. */
  function setLook(draft, field, value) {
    var next = copy(draft);
    if (field === 'panelPlacement' && value === LOOK_DEFAULTS.panelPlacement) delete next.panelPlacement;
    else next[field] = value;
    return next;
  }

  /** The screen rest settings of a profile, with the TV's defaults for what is left out. */
  function restOf(profile) {
    var ambient = profile.ambient || {};
    return {
      idleMinutes: ambient.idleMinutes || 0,
      showClock: ambient.showClock !== false,
      showPanels: ambient.showPanels !== false
    };
  }

  /** Returns a draft with some screen rest settings changed. The TV leaves the defaults out. */
  function setRest(draft, changed) {
    var next = copy(draft);
    var rest = restOf(draft);
    Object.keys(changed).forEach(function (key) { rest[key] = changed[key]; });
    if (rest.idleMinutes === 0 && rest.showClock && rest.showPanels) delete next.ambient;
    else next.ambient = rest;
    return next;
  }

  /** Which of the REST_DISPLAYS a resting screen shows. */
  function restDisplay(rest) {
    return Object.keys(REST_DISPLAYS).find(function (key) {
      return REST_DISPLAYS[key].showClock === rest.showClock && REST_DISPLAYS[key].showPanels === rest.showPanels;
    });
  }

  /** Mirrors AmbientConfig.timerLabel. */
  function timerLabel(minutes) {
    return minutes === 0 ? 'Off' : minutes + ' min';
  }

  /** The page's CSS variables for one of the TV's palettes. Text on --btn stays readable in light themes. */
  function themeVariables(palette) {
    return {
      '--bg': palette.bg,
      '--surface': palette.surface,
      '--art': palette.art,
      '--border': palette.border,
      '--text': palette.text,
      '--secondary': palette.secondary,
      '--ring': palette.ring,
      '--btn': palette.isDark ? palette.ring : palette.accentDeep,
      '--accent-text': palette.accentText,
      '--success': palette.success,
      '--warning': palette.warning,
      '--danger': palette.danger
    };
  }

  function savedFor(profile, installed) {
    function missing(list) {
      return (list || []).filter(function (id) { return !installed.has(id); });
    }
    var labels = Object.keys(profile.labels || {}).filter(function (id) { return !installed.has(id); }).sort()
      .map(function (id) { return [id, profile.labels[id]]; });
    return JSON.stringify([missing(profile.order), missing(profile.hidden).sort(), missing(profile.shown).sort(), labels]);
  }

  function isObject(value) {
    return !!value && typeof value === 'object' && !Array.isArray(value);
  }

  function hasOnly(object, keys) {
    return Object.keys(object).every(function (key) { return has(keys, key); });
  }

  function isIdList(value) {
    return Array.isArray(value) && new Set(value).size === value.length &&
      value.every(function (id) { return typeof id === 'string'; });
  }

  /**
   * Whether a parsed file has the shape of a version 3 profile, so that the editor can show it as the
   * TV would read it. The TV still checks everything that is sent.
   */
  function isProfile(file) {
    if (!hasOnly(file, COPY_FIELDS) || !isIdList(file.order)) return false;
    var lists = [file.hidden, file.shown].filter(function (list) { return list !== undefined; });
    if (!lists.every(isIdList)) return false;
    if ((file.hidden || []).some(function (id) { return has(file.shown, id); })) return false;
    var labels = file.labels;
    if (labels !== undefined && (!isObject(labels) || Object.keys(labels).length > LABEL_COUNT ||
        !Object.keys(labels).every(function (id) {
          return typeof labels[id] === 'string' && checkLabel(labels[id]).status === 'ok';
        }))) return false;
    if (!Object.keys(NAMES).every(function (field) {
      return file[field] === undefined || own(NAMES[field], file[field]);
    })) return false;
    if (file.panels !== undefined && (!Array.isArray(file.panels) || !file.panels.every(function (panel) {
      return isObject(panel) && typeof panel.title === 'string';
    }))) return false;
    var rest = file.ambient;
    return rest === undefined || (isObject(rest) && hasOnly(rest, REST_FIELDS) &&
      (rest.idleMinutes === undefined || has(IDLE_MINUTES, rest.idleMinutes)) &&
      [rest.showClock, rest.showPanels].every(function (value) {
        return value === undefined || typeof value === 'boolean';
      }));
  }

  /**
   * Reads a saved profile copy into a draft. The order is merged with the TV's as the TV merges an
   * uploaded file, so the editor shows what Preview layout would. Returns { draft }, or
   * { error: 'format' | 'old' }: older formats open only on the TV.
   */
  function openCopy(text, base, entries) {
    var file;
    try {
      file = text.length <= COPY_LENGTH ? JSON.parse(text) : null;
    } catch (error) {
      file = null;
    }
    if (!isObject(file)) return { error: 'format' };
    if (file.version === 1 || file.version === 2 || file.theme === 'spruce-night' || file.theme === 'warm-paper') {
      return { error: 'old' };
    }
    if (file.version !== 3 || !isProfile(file)) return { error: 'format' };
    Object.keys(file.labels || {}).forEach(function (id) { file.labels[id] = trimLabel(file.labels[id]); });
    var named = new Set(file.order);
    var unnamed = ids(ordered(base, entries)).filter(function (id) { return !named.has(id); });
    file.order = reorderVisible(base.order, file.order.concat(unnamed));
    return { draft: tidy(file) };
  }

  /** The panels of a profile as text that does not depend on the order of each panel's fields. */
  function panelsText(profile) {
    return JSON.stringify((profile.panels || []).map(function (panel) {
      return Object.keys(panel).sort().map(function (key) { return [key, panel[key]]; });
    }));
  }

  /** What Preview layout on the TV will differ by, as lines of { title, detail }. */
  function changes(base, draft, entries) {
    var lines = [];
    var before = ids(visibleEntries(base, entries));
    var after = ids(visibleEntries(draft, entries));
    var byId = new Map(entries.map(function (entry) { return [entry.id, entry]; }));

    ordered(draft, entries).forEach(function (entry) {
      var was = displayName(base, entry);
      var now = displayName(draft, entry);
      if (was !== now) lines.push({ title: 'Renamed: ' + was + ' → ' + now, detail: null });
    });

    var inBefore = new Set(before);
    var inAfter = new Set(after);
    var common = after.filter(function (id) { return inBefore.has(id); });
    var commonBefore = before.filter(function (id) { return inAfter.has(id); });
    var kept = longestRun(common.map(function (id) { return commonBefore.indexOf(id); }));
    var moved = common.filter(function (id, index) { return !kept.has(index); });
    var onlyMove = moved.length === 1 && before.length === after.length && common.length === after.length;
    moved.forEach(function (id) {
      var from = before.indexOf(id) + 1;
      var to = after.indexOf(id) + 1;
      var detail = 'Was ' + from + '.';
      if (onlyMove) detail += ' ' + shiftText(Math.abs(from - to), to < from ? 'down' : 'up');
      lines.push({ title: 'Moved: ' + displayName(draft, byId.get(id)) + ' to position ' + to, detail: detail });
    });

    before.forEach(function (id) {
      if (inAfter.has(id)) return;
      lines.push({ title: 'Hidden: ' + displayName(draft, byId.get(id)), detail: 'Still installed and in All apps.' });
    });
    after.forEach(function (id, index) {
      if (inBefore.has(id)) return;
      lines.push({ title: 'Added to Home: ' + displayName(draft, byId.get(id)), detail: 'Position ' + (index + 1) + '.' });
    });

    Object.keys(LOOK_TITLES).forEach(function (field) {
      var was = look(base, field);
      var now = look(draft, field);
      if (was !== now) {
        lines.push({ title: LOOK_TITLES[field] + ': ' + NAMES[field][was] + ' → ' + NAMES[field][now], detail: null });
      }
    });
    // Only a profile file can change the panels themselves.
    if (panelsText(base) !== panelsText(draft)) {
      lines.push({ title: 'Panels changed', detail: null });
    }
    var restBefore = restOf(base);
    var restAfter = restOf(draft);
    if (restBefore.idleMinutes !== restAfter.idleMinutes) {
      lines.push({
        title: 'Start after: ' + timerLabel(restBefore.idleMinutes) + ' → ' + timerLabel(restAfter.idleMinutes),
        detail: 'Screen rest.'
      });
    }
    var showed = restDisplay(restBefore);
    var shows = restDisplay(restAfter);
    if (showed !== shows) {
      lines.push({
        title: 'While resting, show: ' + REST_DISPLAYS[showed].label + ' → ' + REST_DISPLAYS[shows].label,
        detail: 'Screen rest.'
      });
    }
    var installed = new Set(ids(entries));
    if (savedFor(base, installed) !== savedFor(draft, installed)) {
      lines.push({ title: 'Saved entries for apps that are not installed changed', detail: null });
    }
    return lines;
  }

  function changeCount(count) {
    if (count === 0) return 'No changes yet';
    return count === 1 ? '1 change' : count + ' changes';
  }

  /** Turns the TV's time-left answer into deadlines on the phone's clock. */
  function deadlines(status, now) {
    return { idleAt: now + status.remainingMs, capAt: now + status.capMs };
  }

  function timeState(limits, now) {
    var left = Math.max(0, limits.idleAt - now);
    var cap = limits.capAt - now <= CAP_WARNING_MS;
    // Near the cap the idle window cannot be extended, so only the cap warning applies.
    var idle = !cap && left <= IDLE_WARNING_MS && limits.idleAt + 1000 < limits.capAt;
    return { ended: left === 0, idleWarning: idle, capWarning: cap, leftMs: left };
  }

  function clockText(ms) {
    var seconds = Math.ceil(ms / 1000);
    var rest = seconds % 60;
    return Math.floor(seconds / 60) + ':' + (rest < 10 ? '0' : '') + rest;
  }

  /** How long to wait before the next keepalive so that interaction sends at most one per gap. */
  function keepaliveDelay(lastSentAt, now) {
    return Math.max(0, lastSentAt + KEEPALIVE_GAP_MS - now);
  }

  return {
    LABEL_LENGTH: LABEL_LENGTH,
    LABEL_COUNT: LABEL_COUNT,
    NAMES: NAMES,
    IDLE_MINUTES: IDLE_MINUTES,
    REST_DISPLAYS: REST_DISPLAYS,
    look: look,
    setLook: setLook,
    restOf: restOf,
    setRest: setRest,
    restDisplay: restDisplay,
    timerLabel: timerLabel,
    themeVariables: themeVariables,
    copy: copy,
    trimLabel: trimLabel,
    checkLabel: checkLabel,
    toggleVisibility: toggleVisibility,
    reorderVisible: reorderVisible,
    isVisible: isVisible,
    visibleEntries: visibleEntries,
    offHomeEntries: offHomeEntries,
    displayName: displayName,
    boards: boards,
    unavailableCount: unavailableCount,
    toggle: toggle,
    moveTo: moveTo,
    rename: rename,
    duplicateName: duplicateName,
    initials: initials,
    openCopy: openCopy,
    changes: changes,
    changeCount: changeCount,
    deadlines: deadlines,
    timeState: timeState,
    clockText: clockText,
    keepaliveDelay: keepaliveDelay
  };
}));
