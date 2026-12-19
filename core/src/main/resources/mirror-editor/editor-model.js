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
  var MAX_PACKAGE_TARGET_LENGTH = 255;
  var MAX_OVERLAYS = 8;
  var MAX_META_LENGTH = 64;
  var MAX_SCHEMA_URL_LENGTH = 256;
  var COPY_FIELDS = ['$schema', 'version', 'meta', 'order', 'hidden', 'shown', 'labels', 'newApps', 'theme',
    'colorMode', 'layout', 'railPosition', 'panelPlacement', 'panels', 'ambient', 'devices'];
  var PATCH_FIELDS = ['order', 'hidden', 'shown', 'labels', 'newApps', 'theme', 'colorMode', 'layout',
    'railPosition', 'panelPlacement', 'panels', 'ambient'];
  var REST_FIELDS = ['idleMinutes', 'showClock', 'showPanels'];
  var NEW_APPS_FIELDS = ['tv', 'standard', 'position'];
  var NEW_APPS_VISIBILITY = ['show', 'hide'];
  var NEW_APPS_POSITION = ['end', 'start'];
  var NEW_APPS_LABELS = { show: 'Show', hide: 'Hide' };
  var NEW_APPS_POS_LABELS = { end: 'End', start: 'Start' };
  var META_FIELDS = ['name', 'revision', 'source'];
  var MATCH_FIELDS = ['tvName', 'deviceCodename'];
  var OVERLAY_FIELDS = ['id', 'match', 'set'];
  var CREDENTIAL_KEYS = ['token', 'pat', 'secret', 'password', 'apikey', 'api_key', 'authorization', 'bearer'];
  var DEVICE_ID_RE = /^[a-z][a-z0-9-]{0,31}$/;
  var ID_SEGMENT = /^[\p{L}\p{Nl}\p{Sc}\p{Pc}][\p{L}\p{Nl}\p{Sc}\p{Pc}\p{Nd}\p{Mn}\p{Mc}]*$/u;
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
  var SYNC_INTERVALS = [0, 5, 15, 30, 60];
  var SYNC_OWNER_RE = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$/;
  var SYNC_REPO_RE = /^[A-Za-z0-9._-]{1,100}$/;
  var SYNC_PROJECT_ID_RE = /^[1-9][0-9]{0,18}$/;
  var SYNC_PROJECT_SEG_RE = /^[A-Za-z0-9_](?:[A-Za-z0-9_.-]{0,254})$/;
  var SYNC_REF_FORBIDDEN_RE = /[\s\u0000-\u001f\u007f-\u009f~^:?*[\\]/;
  var SYNC_CONTROL_RE = /[\u0000-\u001f\u007f-\u009f]/;
  var SYNC_HEADER_TOKEN_RE = /^[A-Za-z0-9!#$%&'*+\-.^_`|~]{1,64}$/;
  var SYNC_DENIED_HEADERS = ['host', 'cookie', 'content-length', 'transfer-encoding', 'connection', 'accept-encoding', 'user-agent'];
  var SHORT_MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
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

  function withoutAll(list, drop) {
    var removed = new Set(drop);
    return (list || []).filter(function (item) { return !removed.has(item); });
  }

  function has(list, id) {
    return !!list && list.indexOf(id) >= 0;
  }

  function isDottedName(part) {
    return !!part && part.split('.').every(function (segment) { return ID_SEGMENT.test(segment); });
  }

  /** Mirrors TargetId.isPackageTarget. */
  function isPackageTarget(id) {
    return typeof id === 'string' &&
      id.indexOf('pkg:') === 0 &&
      id.length <= MAX_PACKAGE_TARGET_LENGTH &&
      isDottedName(id.slice(4));
  }

  function packageOf(id) {
    if (isPackageTarget(id)) return id.slice(4);
    if (typeof id === 'string' && id.indexOf('input:') !== 0 && id.indexOf('pkg:') !== 0) {
      var slash = id.indexOf('/');
      if (slash > 0 && id.indexOf('/', slash + 1) < 0) return id.slice(0, slash);
    }
    return null;
  }

  function crossesPackage(targets, others) {
    var packages = new Set();
    (targets || []).forEach(function (id) {
      if (isPackageTarget(id)) packages.add(packageOf(id));
    });
    if (packages.size === 0) return false;
    return (others || []).some(function (id) {
      var pkg = packageOf(id);
      return pkg !== null && packages.has(pkg);
    });
  }

  function hasPackageConflict(hidden, shown) {
    return crossesPackage(hidden, shown) || crossesPackage(shown, hidden);
  }

  /** Mirrors NewAppsPolicy defaults. */
  function newAppsOf(profile) {
    var policy = (profile && profile.newApps) || {};
    return {
      tv: policy.tv || 'show',
      standard: policy.standard || 'hide',
      position: policy.position || 'end'
    };
  }

  function isDefaultNewApps(policy) {
    return policy.tv === 'show' && policy.standard === 'hide' && policy.position === 'end';
  }

  function defaultHidden(profile, entry) {
    if (entry.kind === 'input') return false;
    var policy = newAppsOf(profile);
    return entry.kind === 'app' ? policy.tv === 'hide' : policy.standard === 'hide';
  }

  /** Mirrors TargetResolver.resolve against the TV's installed entries. */
  function resolveKeys(profile, entries) {
    var homeByPkg = {};
    (entries || []).forEach(function (entry) {
      if (entry.kind === 'input') return;
      var pkg = packageOf(entry.id);
      if (!pkg) return;
      var prior = homeByPkg[pkg];
      var better = !prior ||
        (entry.kind !== prior.kind ? entry.kind === 'app' : entry.id < prior.id);
      if (better) homeByPkg[pkg] = entry;
    });
    var packageHome = {};
    Object.keys(homeByPkg).forEach(function (pkg) { packageHome[pkg] = homeByPkg[pkg].id; });

    var componentToKey = {};
    var pkgKeys = [];
    savedIds(profile || {}).forEach(function (key) {
      if (isPackageTarget(key)) pkgKeys.push(key);
      else if (!own(componentToKey, key)) componentToKey[key] = key;
    });
    pkgKeys.forEach(function (key) {
      var comp = packageHome[key.slice(4)];
      if (comp && !own(componentToKey, comp)) componentToKey[comp] = key;
    });

    function canonical(key) {
      if (!isPackageTarget(key)) return key;
      var pkg = key.slice(4);
      return own(packageHome, pkg) ? packageHome[pkg] : key;
    }

    function packageKeyFor(component) {
      var pkg = packageOf(component);
      return pkg && packageHome[pkg] === component ? 'pkg:' + pkg : null;
    }

    function aliases(component) {
      var pkgKey = packageKeyFor(component);
      return pkgKey ? [component, pkgKey] : [component];
    }

    function matches(list, component) {
      if (has(list, component)) return true;
      var pkgKey = packageKeyFor(component);
      return !!pkgKey && has(list, pkgKey);
    }

    function preferredKey(component, version) {
      if (own(componentToKey, component)) return componentToKey[component];
      if (version < 4) return component;
      return packageKeyFor(component) || component;
    }

    return {
      canonical: canonical,
      packageKeyFor: packageKeyFor,
      aliases: aliases,
      matches: matches,
      preferredKey: preferredKey
    };
  }

  function hasFleetFields(profile) {
    if (!profile) return false;
    if (profile.$schema !== undefined) return true;
    if (profile.meta && (profile.meta.name !== undefined || profile.meta.revision !== undefined || profile.meta.source !== undefined)) {
      return true;
    }
    return Array.isArray(profile.devices) && profile.devices.length > 0;
  }

  /** Mirrors ProfileVersion.lowest. */
  function profileVersion(profile) {
    if (hasFleetFields(profile)) return 4;
    if (!isDefaultNewApps(newAppsOf(profile))) return 4;
    if (savedIds(profile).some(isPackageTarget)) return 4;
    return 3;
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
  function toggleVisibility(hidden, shown, id, defaultHiddenFlag, writeKey, aliases) {
    var drop = aliases || [id];
    var target = writeKey || id;
    var inHidden = drop.some(function (key) { return has(hidden, key); });
    var inShown = drop.some(function (key) { return has(shown, key); });
    var visible = !inHidden && (!defaultHiddenFlag || inShown);
    if (defaultHiddenFlag) {
      return {
        hidden: withoutAll(hidden, drop),
        shown: visible ? withoutAll(shown, drop) : withoutAll(shown, drop).concat(target)
      };
    }
    return {
      hidden: visible ? withoutAll(hidden, drop).concat(target) : withoutAll(hidden, drop),
      shown: withoutAll(shown, drop)
    };
  }

  /** Mirrors the TV's move: visible items take the visible slots in their new order. */
  function reorderVisible(order, visible) {
    var moving = new Set(visible);
    var next = 0;
    var result = order.map(function (id) { return moving.has(id) ? visible[next++] : id; });
    return result.concat(visible.slice(next));
  }

  function mergeOrderWithKeys(order, visibleKeys, movingComponents, keys) {
    var filled = new Set();
    var next = 0;
    var result = [];
    (order || []).forEach(function (key) {
      var component = keys.canonical(key);
      if (!movingComponents.has(component)) {
        result.push(key);
      } else if (!filled.has(component)) {
        filled.add(component);
        result.push(visibleKeys[next++]);
      }
    });
    return result.concat(visibleKeys.slice(next));
  }

  function isExplicitlyHidden(draft, entry, entries) {
    var keys = resolveKeys(draft, entries || [entry]);
    return keys.matches(draft.hidden || [], entry.id);
  }

  function isNewByPolicy(draft, entry, entries) {
    if (entry.kind !== 'app') return false;
    if (!defaultHidden(draft, entry)) return false;
    var keys = resolveKeys(draft, entries || [entry]);
    return !keys.matches(draft.hidden || [], entry.id) && !keys.matches(draft.shown || [], entry.id);
  }

  function isVisible(draft, entry, entries) {
    var keys = resolveKeys(draft, entries || [entry]);
    if (keys.matches(draft.hidden || [], entry.id)) return false;
    return !defaultHidden(draft, entry) || keys.matches(draft.shown || [], entry.id);
  }

  function ordered(draft, entries) {
    var keys = resolveKeys(draft, entries);
    var rank = new Map();
    var orderList = draft.order || [];
    orderList.forEach(function (key, index) {
      if (!isPackageTarget(key) && !rank.has(key)) rank.set(key, index);
    });
    orderList.forEach(function (key, index) {
      if (isPackageTarget(key)) {
        var canonical = keys.canonical(key);
        if (!rank.has(canonical)) rank.set(canonical, index);
      }
    });
    var unnamedRank = newAppsOf(draft).position === 'start' ? -1 : orderList.length;
    return entries.map(function (entry, index) {
      return {
        entry: entry,
        rank: rank.has(entry.id) ? rank.get(entry.id) : unnamedRank,
        index: index
      };
    }).sort(function (a, b) { return (a.rank - b.rank) || (a.index - b.index); }).map(function (item) { return item.entry; });
  }

  function visibleEntries(draft, entries) {
    return ordered(draft, entries).filter(function (entry) { return isVisible(draft, entry, entries); });
  }

  function offHomeEntries(draft, entries) {
    return ordered(draft, entries).filter(function (entry) { return !isVisible(draft, entry, entries); });
  }

  function ids(entries) {
    return entries.map(function (entry) { return entry.id; });
  }

  function displayName(draft, entry, entries) {
    if (own(draft.labels, entry.id)) return draft.labels[entry.id];
    var keys = resolveKeys(draft, entries || [entry]);
    var pkgKey = keys.packageKeyFor(entry.id);
    return pkgKey && own(draft.labels, pkgKey) ? draft.labels[pkgKey] : entry.tvName;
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
    return [].concat(profile.order || [], profile.hidden || [], profile.shown || [], Object.keys(profile.labels || {}));
  }

  function unavailableCount(draft, entries) {
    var installed = new Set(ids(entries));
    var keys = resolveKeys(draft, entries);
    return new Set(savedIds(draft).filter(function (id) { return !installed.has(keys.canonical(id)); })).size;
  }

  /** Returns a draft with the lists the profile format leaves out when empty removed. */
  function tidy(draft) {
    if (draft.shown && draft.shown.length === 0) delete draft.shown;
    if (draft.labels && Object.keys(draft.labels).length === 0) delete draft.labels;
    if (draft.newApps && isDefaultNewApps(newAppsOf(draft))) delete draft.newApps;
    if (draft.version === 3 || draft.version === 4) draft.version = profileVersion(draft);
    return draft;
  }

  function toggle(draft, entry, entries) {
    var next = copy(draft);
    var keys = resolveKeys(draft, entries || [entry]);
    var version = Math.max(draft.version || 3, profileVersion(draft));
    var writeKey = keys.preferredKey(entry.id, version);
    var lists = toggleVisibility(
      next.hidden || [],
      next.shown || [],
      entry.id,
      defaultHidden(draft, entry),
      writeKey,
      keys.aliases(entry.id)
    );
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
    var keys = resolveKeys(draft, entries);
    var version = Math.max(draft.version || 3, profileVersion(draft));
    var movedKeys = rest.map(function (component) { return keys.preferredKey(component, version); });
    next.order = mergeOrderWithKeys(next.order, movedKeys, new Set(rest), keys);
    return tidy(next);
  }

  /**
   * Applies the rename sheet's text. An empty name and the TV's own name remove the custom name.
   * Returns { draft } or { error: 'long' | 'char' | 'count' }.
   */
  function rename(draft, entry, raw, entries) {
    var checked = checkLabel(raw);
    if (checked.status === 'long' || checked.status === 'char') return { error: checked.status };
    var value = checked.value;
    if (value === displayName(draft, entry, entries)) return { draft: draft };
    var next = copy(draft);
    var labels = next.labels || {};
    var keys = resolveKeys(draft, entries || [entry]);
    var aliases = keys.aliases(entry.id);
    if (value === null || value === entry.tvName) {
      aliases.forEach(function (alias) { delete labels[alias]; });
    } else {
      var existingKey = aliases.find(function (alias) { return own(labels, alias); });
      var version = Math.max(draft.version || 3, profileVersion(draft));
      var writeKey = existingKey || keys.preferredKey(entry.id, version);
      if (!own(labels, writeKey) && Object.keys(labels).length >= LABEL_COUNT) return { error: 'count' };
      labels[writeKey] = value;
    }
    next.labels = labels;
    return { draft: tidy(next) };
  }

  /** Another item's name that matches, ignoring case, or null. */
  function duplicateName(draft, entries, id, raw) {
    var wanted = trimLabel(raw).toLowerCase();
    for (var i = 0; i < entries.length; i++) {
      var name = displayName(draft, entries[i], entries);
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

  function savedFor(profile, installed, entries) {
    var keys = resolveKeys(profile, entries);
    function missing(list) {
      return (list || []).filter(function (id) { return !installed.has(keys.canonical(id)); });
    }
    var labels = Object.keys(profile.labels || {}).filter(function (id) { return !installed.has(keys.canonical(id)); }).sort()
      .map(function (id) { return [id, profile.labels[id]]; });
    return JSON.stringify([missing(profile.order), missing(profile.hidden).sort(), missing(profile.shown).sort(), labels]);
  }

  function isObject(value) {
    return !!value && typeof value === 'object' && !Array.isArray(value);
  }

  function hasOnly(object, keys) {
    return Object.keys(object).every(function (key) { return has(keys, key); });
  }

  function isIdList(value, allowPkg, allowInput) {
    return Array.isArray(value) && new Set(value).size === value.length &&
      value.every(function (id) { return isValidTargetKey(id, allowPkg, allowInput); });
  }

  function isValidTargetKey(id, allowPkg, allowInput) {
    if (typeof id !== 'string') return false;
    if (id.indexOf('pkg:') === 0) return allowPkg && isPackageTarget(id);
    if (id.indexOf('input:') === 0) return allowInput;
    return true;
  }

  function hasUrlUserInfo(value) {
    var schemeEnd = value.indexOf('://');
    if (schemeEnd < 0) return false;
    var afterScheme = value.slice(schemeEnd + 3);
    var end = afterScheme.search(/[/?#]/);
    var authority = end < 0 ? afterScheme : afterScheme.slice(0, end);
    return authority.indexOf('@') >= 0;
  }

  function isValidMetaText(value) {
    return typeof value === 'string' && value.trim().length > 0 && value.length <= MAX_META_LENGTH && !BANNED.test(value);
  }

  function isValidSchemaUrl(value) {
    if (typeof value !== 'string' || value.length > MAX_SCHEMA_URL_LENGTH) return false;
    if (value.slice(0, 6) !== 'https:' || value.slice(6, 8) !== '//') return false;
    if (BANNED.test(value) || /\s/.test(value) || hasUrlUserInfo(value)) return false;
    var rest = value.slice(8);
    var end = rest.search(/[/?#]/);
    var host = end < 0 ? rest : rest.slice(0, end);
    return host.length > 0;
  }

  function hasCredentialKey(value) {
    if (Array.isArray(value)) return value.some(hasCredentialKey);
    if (!isObject(value)) return false;
    return Object.keys(value).some(function (key) {
      if (has(CREDENTIAL_KEYS, key.toLowerCase())) return true;
      return key !== 'labels' && hasCredentialKey(value[key]);
    });
  }

  function isValidNewApps(policy) {
    return isObject(policy) && hasOnly(policy, NEW_APPS_FIELDS) &&
      (policy.tv === undefined || has(NEW_APPS_VISIBILITY, policy.tv)) &&
      (policy.standard === undefined || has(NEW_APPS_VISIBILITY, policy.standard)) &&
      (policy.position === undefined || has(NEW_APPS_POSITION, policy.position));
  }

  function isValidBodyFields(obj, allowPkg) {
    if (obj.order !== undefined && !isIdList(obj.order, allowPkg, true)) return false;
    if (obj.hidden !== undefined && !isIdList(obj.hidden, allowPkg, true)) return false;
    if (obj.shown !== undefined && !isIdList(obj.shown, allowPkg, false)) return false;
    if ((obj.hidden || []).some(function (id) { return has(obj.shown, id); })) return false;
    if (hasPackageConflict(obj.hidden, obj.shown)) return false;
    var labels = obj.labels;
    if (labels !== undefined && (!isObject(labels) || Object.keys(labels).length > LABEL_COUNT ||
        !Object.keys(labels).every(function (id) {
          return isValidTargetKey(id, allowPkg, true) &&
            typeof labels[id] === 'string' && checkLabel(labels[id]).status === 'ok';
        }))) return false;
    if (!Object.keys(NAMES).every(function (field) {
      return obj[field] === undefined || own(NAMES[field], obj[field]);
    })) return false;
    if (obj.panels !== undefined && (!Array.isArray(obj.panels) || !obj.panels.every(function (panel) {
      return isObject(panel) && typeof panel.title === 'string';
    }))) return false;
    if (obj.newApps !== undefined && (!allowPkg || !isValidNewApps(obj.newApps))) return false;
    var rest = obj.ambient;
    return rest === undefined || (isObject(rest) && hasOnly(rest, REST_FIELDS) &&
      (rest.idleMinutes === undefined || has(IDLE_MINUTES, rest.idleMinutes)) &&
      [rest.showClock, rest.showPanels].every(function (value) {
        return value === undefined || typeof value === 'boolean';
      }));
  }

  function isValidMeta(meta) {
    return isObject(meta) && hasOnly(meta, META_FIELDS) &&
      (meta.name === undefined || isValidMetaText(meta.name)) &&
      (meta.revision === undefined || isValidMetaText(meta.revision)) &&
      (meta.source === undefined || (isValidMetaText(meta.source) && !hasUrlUserInfo(meta.source)));
  }

  function isValidDevices(devices) {
    if (!Array.isArray(devices) || devices.length > MAX_OVERLAYS) return false;
    var seen = new Set();
    return devices.every(function (overlay) {
      if (!isObject(overlay) || !hasOnly(overlay, OVERLAY_FIELDS)) return false;
      if (typeof overlay.id !== 'string' || !DEVICE_ID_RE.test(overlay.id) || seen.has(overlay.id)) return false;
      seen.add(overlay.id);
      var match = overlay.match;
      if (!isObject(match) || !hasOnly(match, MATCH_FIELDS)) return false;
      if (match.tvName === undefined && match.deviceCodename === undefined) return false;
      if (match.tvName !== undefined && (typeof match.tvName !== 'string' || !DEVICE_ID_RE.test(match.tvName))) return false;
      if (match.deviceCodename !== undefined && (!isValidMetaText(match.deviceCodename) || match.deviceCodename !== match.deviceCodename.trim())) {
        return false;
      }
      return isObject(overlay.set) && hasOnly(overlay.set, PATCH_FIELDS) && isValidBodyFields(overlay.set, true);
    });
  }

  /**
   * Whether a parsed file has the shape of a version 3 or 4 profile, so that the editor can show it
   * as the TV would read it. The TV still checks everything that is sent.
   */
  function isProfile(file) {
    if (!hasOnly(file, COPY_FIELDS) || hasCredentialKey(file)) return false;
    var allowV4 = file.version === 4;
    if (!allowV4 && (file.$schema !== undefined || file.meta !== undefined || file.devices !== undefined || file.newApps !== undefined)) {
      return false;
    }
    if (file.order === undefined) return false;
    if (!isValidBodyFields(file, allowV4)) return false;
    if (file.$schema !== undefined && !isValidSchemaUrl(file.$schema)) return false;
    if (file.meta !== undefined && !isValidMeta(file.meta)) return false;
    if (file.devices !== undefined && !isValidDevices(file.devices)) return false;
    return true;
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
    if ((file.version !== 3 && file.version !== 4) || !isProfile(file)) return { error: 'format' };
    Object.keys(file.labels || {}).forEach(function (id) { file.labels[id] = trimLabel(file.labels[id]); });
    if (!hasFleetFields(file)) {
      var keys = resolveKeys(file, entries);
      var named = new Set(file.order.map(keys.canonical));
      var unnamed = ids(ordered(base, entries)).filter(function (id) { return !named.has(id); });
      var visible = newAppsOf(file).position === 'start' ? unnamed.concat(file.order) : file.order.concat(unnamed);
      file.order = mergeOrderWithKeys(base.order, visible, new Set(visible.map(keys.canonical)), keys);
    }
    return { draft: tidy(file) };
  }

  /** The panels of a profile as text that does not depend on the order of each panel's fields. */
  function panelsText(profile) {
    return JSON.stringify((profile.panels || []).map(function (panel) {
      return Object.keys(panel).sort().map(function (key) { return [key, panel[key]]; });
    }));
  }

  function fleetText(profile) {
    return JSON.stringify([profile.$schema || null, profile.meta || null, profile.devices || []]);
  }

  /** What Preview layout on the TV will differ by, as lines of { title, detail }. */
  function changes(base, draft, entries) {
    var lines = [];
    var before = ids(visibleEntries(base, entries));
    var after = ids(visibleEntries(draft, entries));
    var byId = new Map(entries.map(function (entry) { return [entry.id, entry]; }));

    ordered(draft, entries).forEach(function (entry) {
      var was = displayName(base, entry, entries);
      var now = displayName(draft, entry, entries);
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
      lines.push({ title: 'Moved: ' + displayName(draft, byId.get(id), entries) + ' to position ' + to, detail: detail });
    });

    before.forEach(function (id) {
      if (inAfter.has(id)) return;
      lines.push({ title: 'Hidden: ' + displayName(draft, byId.get(id), entries), detail: 'Still installed and in All apps.' });
    });
    after.forEach(function (id, index) {
      if (inBefore.has(id)) return;
      lines.push({ title: 'Added to Home: ' + displayName(draft, byId.get(id), entries), detail: 'Position ' + (index + 1) + '.' });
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
    var newBefore = newAppsOf(base);
    var newAfter = newAppsOf(draft);
    if (newBefore.tv !== newAfter.tv) {
      lines.push({ title: 'New TV apps: ' + NEW_APPS_LABELS[newBefore.tv] + ' → ' + NEW_APPS_LABELS[newAfter.tv], detail: null });
    }
    if (newBefore.standard !== newAfter.standard) {
      lines.push({ title: 'New standard apps: ' + NEW_APPS_LABELS[newBefore.standard] + ' → ' + NEW_APPS_LABELS[newAfter.standard], detail: null });
    }
    if (newBefore.position !== newAfter.position) {
      lines.push({ title: 'New apps position: ' + NEW_APPS_POS_LABELS[newBefore.position] + ' → ' + NEW_APPS_POS_LABELS[newAfter.position], detail: null });
    }
    if (fleetText(base) !== fleetText(draft)) {
      lines.push({ title: 'Fleet profile details changed', detail: null });
    }
    var installed = new Set(ids(entries));
    if (savedFor(base, installed, entries) !== savedFor(draft, installed, entries)) {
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

  function isValidDeviceId(value) {
    return typeof value === 'string' && DEVICE_ID_RE.test(value);
  }

  function syncIntervalLabel(minutes) {
    return minutes === 0 ? 'Wake only' : minutes + ' min';
  }

  function isSyncOwner(value) {
    return typeof value === 'string' && SYNC_OWNER_RE.test(value);
  }

  function isSyncRepo(value) {
    return typeof value === 'string' && SYNC_REPO_RE.test(value) && value !== '.' && value !== '..';
  }

  function isSyncRef(value) {
    return typeof value === 'string' &&
      value.length >= 1 && value.length <= 255 &&
      value.charAt(0) !== '-' &&
      value.indexOf('..') < 0 &&
      !SYNC_REF_FORBIDDEN_RE.test(value);
  }

  function isSyncPath(value) {
    if (typeof value !== 'string' || value.length < 1 || value.length > 512) return false;
    if (value.slice(-5) !== '.json') return false;
    if (SYNC_CONTROL_RE.test(value) || value.indexOf('\\') >= 0) return false;
    return value.split('/').every(function (segment) {
      return segment.length > 0 && segment !== '.' && segment !== '..';
    });
  }

  function isSyncGitLabProject(value) {
    if (typeof value !== 'string') return false;
    if (SYNC_PROJECT_ID_RE.test(value)) return true;
    if (value.length > 255) return false;
    var segments = value.split('/');
    return segments.length >= 2 && segments.every(function (segment) {
      return SYNC_PROJECT_SEG_RE.test(segment) && segment.indexOf('..') < 0;
    });
  }

  function isAllowedSyncHeaderName(name) {
    if (typeof name !== 'string' || !SYNC_HEADER_TOKEN_RE.test(name)) return false;
    var lower = name.toLowerCase();
    return !has(SYNC_DENIED_HEADERS, lower) && lower.indexOf('if-') !== 0;
  }

  function isPublicHttpsHost(host) {
    if (!host || host.length > 253) return false;
    var lower = host.toLowerCase();
    if (lower === 'localhost' || lower.slice(-10) === '.localhost') return false;
    if (/^\d+\.\d+\.\d+\.\d+$/.test(lower)) {
      var parts = lower.split('.').map(Number);
      if (parts.some(function (n) { return n < 0 || n > 255; })) return false;
      if (parts[0] === 0 || parts[0] === 127 || parts[0] >= 224) return false;
      if (parts[0] === 169 && parts[1] === 254) return false;
      return true;
    }
    var labels = lower.split('.');
    if (labels.length < 2) return false;
    if (/^\d+$/.test(labels[labels.length - 1])) return false;
    return labels.every(function (label) {
      return label.length >= 1 && label.length <= 63 && /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/.test(label);
    });
  }

  /**
   * Parses a pasted GitHub or GitLab blob URL into provider fields, mirroring SyncSourceRules.parseBlobUrl.
   * Returns null when the input is not a valid HTTPS blob URL pointing to a .json file.
   */
  function parseSyncBlobUrl(raw) {
    if (typeof raw !== 'string') return null;
    var trimmed = raw.trim();
    if (!trimmed || trimmed.indexOf('https://') !== 0) return null;
    var parsed;
    try {
      parsed = new URL(trimmed);
    } catch (error) {
      return null;
    }
    if (parsed.protocol !== 'https:' || !parsed.hostname || parsed.username || parsed.password) return null;
    var host = parsed.hostname;
    if (!isPublicHttpsHost(host)) return null;
    var rawSegments = parsed.pathname.split('/').slice(1);
    var segments = [];
    for (var i = 0; i < rawSegments.length; i++) {
      try {
        segments.push(decodeURIComponent(rawSegments[i]));
      } catch (error) {
        return null;
      }
    }
    var lowerHost = host.toLowerCase();
    if (lowerHost === 'github.com' || lowerHost === 'www.github.com') {
      if (segments.length < 5 || segments[2] !== 'blob') return null;
      var owner = segments[0];
      var repo = segments[1];
      var ghRef = segments[3];
      var ghPath = segments.slice(4).join('/');
      if (!isSyncOwner(owner) || !isSyncRepo(repo) || !isSyncRef(ghRef) || !isSyncPath(ghPath)) return null;
      return { kind: 'github', owner: owner, repo: repo, ref: ghRef, path: ghPath };
    }
    var marker = segments.indexOf('-');
    if (marker < 2 || segments.length < marker + 4 || segments[marker + 1] !== 'blob') return null;
    var project = segments.slice(0, marker).join('/');
    var glRef = segments[marker + 2];
    var glPath = segments.slice(marker + 3).join('/');
    if (!isSyncGitLabProject(project) || !isSyncRef(glRef) || !isSyncPath(glPath)) return null;
    var baseUrl = parsed.port ? 'https://' + host + ':' + parsed.port : 'https://' + host;
    return { kind: 'gitlab', baseUrl: baseUrl, project: project, ref: glRef, path: glPath };
  }

  function formatSyncProtection(protection) {
    if (protection === 'hardware') return 'hardware keystore';
    if (protection === 'software') return 'software keystore';
    return 'keystore';
  }

  function formatSyncDate(savedAt) {
    if (typeof savedAt !== 'number' || !isFinite(savedAt) || savedAt <= 0) return '';
    var d = new Date(savedAt);
    return SHORT_MONTHS[d.getUTCMonth()] + ' ' + d.getUTCDate();
  }

  /** Mirrors SyncSource.credentialScope() so the phone UI detects when a saved token no longer matches. */
  function syncCredentialScope(source) {
    if (!source || typeof source !== 'object') return null;
    if (source.kind === 'github') {
      return 'github|api.github.com|' + String(source.owner || '').trim().toLowerCase() + '/' +
        String(source.repo || '').trim().toLowerCase();
    }
    if (source.kind === 'gitlab') {
      var base = String(source.baseUrl || 'https://gitlab.com').trim().replace(/\/+$/, '').toLowerCase();
      return 'gitlab|' + base + '|' + String(source.project || '').trim();
    }
    if (source.kind === 'http') {
      var rawUrl = String(source.url || '').trim();
      var origin = rawUrl.toLowerCase();
      try {
        origin = new URL(rawUrl).origin.toLowerCase();
      } catch (error) {
        // Keep normalized raw string when URL is incomplete while typing.
      }
      var auth = source.auth || { type: 'none' };
      var authScope = auth.type === 'header'
        ? 'header:' + String(auth.name || '').trim().toLowerCase()
        : (auth.type || 'none');
      return 'http|' + origin + '|' + authScope;
    }
    return null;
  }

  return {
    LABEL_LENGTH: LABEL_LENGTH,
    LABEL_COUNT: LABEL_COUNT,
    NAMES: NAMES,
    IDLE_MINUTES: IDLE_MINUTES,
    SYNC_INTERVALS: SYNC_INTERVALS,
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
    isPackageTarget: isPackageTarget,
    newAppsOf: newAppsOf,
    isDefaultNewApps: isDefaultNewApps,
    defaultHidden: defaultHidden,
    profileVersion: profileVersion,
    isExplicitlyHidden: isExplicitlyHidden,
    isNewByPolicy: isNewByPolicy,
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
    keepaliveDelay: keepaliveDelay,
    isValidDeviceId: isValidDeviceId,
    syncIntervalLabel: syncIntervalLabel,
    isSyncOwner: isSyncOwner,
    isSyncRepo: isSyncRepo,
    isSyncRef: isSyncRef,
    isSyncPath: isSyncPath,
    isSyncGitLabProject: isSyncGitLabProject,
    isAllowedSyncHeaderName: isAllowedSyncHeaderName,
    parseSyncBlobUrl: parseSyncBlobUrl,
    formatSyncProtection: formatSyncProtection,
    formatSyncDate: formatSyncDate,
    syncCredentialScope: syncCredentialScope
  };
}));
