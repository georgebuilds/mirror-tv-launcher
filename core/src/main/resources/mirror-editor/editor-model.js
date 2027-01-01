/*
 * Rules for the phone editor (unified Mirror v1 schema). This file does not touch the DOM, a clock
 * or randomness. The rules mirror core's Kotlin rules; the shared tables in
 * core/src/test/resources/editor-parity/ keep both sides in lockstep.
 */
(function (root, factory) {
  'use strict';
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.MirrorEditorModel = factory();
}(this, function () {
  'use strict';

  var CANONICAL_VERSION = 1;
  var LABEL_LENGTH = 32;
  var LABEL_COUNT = 256;
  var HEADER_TITLE_LENGTH = 40;
  var HEADER_SUBTITLE_LENGTH = 96;
  var MAX_SECTIONS = 8;
  var SECTION_TITLE_LENGTH = 24;
  var MAX_THUMBNAILS = 64;
  var MAX_THUMBNAIL_SOURCE_LENGTH = 256;
  var MAX_SCHEDULE_WINDOWS = 6;
  var MINUTES_PER_DAY = 1440;
  var MINUTES_PER_WEEK = 7 * MINUTES_PER_DAY;
  var IDLE_WARNING_MS = 60000;
  var CAP_WARNING_MS = 120000;
  var KEEPALIVE_GAP_MS = 20000;
  var COPY_LENGTH = 512 * 1024;
  var MAX_PACKAGE_TARGET_LENGTH = 255;
  var MAX_INPUT_RAW_LENGTH = 250;
  var MAX_OVERLAYS = 8;
  var MAX_META_LENGTH = 64;
  var MAX_SCHEMA_URL_LENGTH = 256;

  var TOP_FIELDS = ['$schema', 'version', 'meta', 'home', 'items', 'appearance', 'panels', 'screenRest', 'schedule', 'devices'];
  var PATCH_FIELDS = ['home', 'items', 'appearance', 'panels', 'screenRest', 'schedule'];
  var HOME_FIELDS = ['order', 'sections', 'startFocus', 'header', 'hidden', 'shown', 'newApps'];
  var HEADER_FIELDS = ['title', 'showTitle', 'subtitle', 'showSubtitle'];
  var SECTION_FIELDS = ['id', 'title', 'showLabels', 'items'];
  var ITEM_FIELDS = ['label', 'thumbnail', 'showLabel'];
  var THUMB_FIELDS = ['source', 'fit', 'background'];
  var APPEARANCE_FIELDS = ['theme', 'colorMode', 'layout', 'railPosition', 'panelPlacement', 'font', 'tiles', 'wallpaper', 'cardOpacityPercent'];
  var DEFAULT_WALLPAPER_DIM_PERCENT = 55;
  var TILES_FIELDS = ['radius', 'shadow', 'showLabels'];
  var REST_FIELDS = ['idleMinutes', 'showClock', 'showPanels'];
  var SCHEDULE_FIELDS = ['id', 'days', 'from', 'to', 'set'];
  var SCHEDULE_SET_FIELDS = ['theme', 'colorMode', 'screenRest'];
  var SCHEDULE_DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];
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
  var INPUT_RAW_RE = /^[A-Za-z0-9._/$:@+-]+$/;
  var BANNED = /[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/u;
  var TIME_RE = /^([01][0-9]|2[0-3]):([0-5][0-9])$/;
  var HEX_COLOR_RE = /^#[0-9A-Fa-f]{6}$/;
  var REPO_ASSET_RE = /^[A-Za-z0-9][A-Za-z0-9._/-]*\.(?:png|webp|jpg|jpeg)$/i;
  var LOCAL_ASSET_RE = /^local:([0-9a-f]{16,64})$/;
  var IMAGE_EXT_RE = /\.(?:png|webp|jpg|jpeg)$/i;
  var PANEL_PATH_RE = /^(\/[a-zA-Z0-9._~-]+)*\/?$/;
  var NUMBER_WORDS = ['Zero', 'One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven', 'Eight', 'Nine'];

  var NAMES = {
    theme: { lumen: 'Lumen', hearth: 'Hearth', glade: 'Glade', filament: 'Filament' },
    colorMode: { dark: 'Dark', light: 'Light' },
    layout: { grid: 'Grid', list: 'List' },
    railPosition: { left: 'Left', right: 'Right' },
    panelPlacement: { top: 'Top', rail: 'In rail' }
  };
  var THEME_DEFAULT = 'theme-default';
  var STYLE_NAMES = {
    font: { system: 'System', atkinson: 'Atkinson Hyperlegible Next', inter: 'Inter', literata: 'Literata', 'plex-mono': 'IBM Plex Mono' },
    tileRadius: { sharp: 'Sharp', subtle: 'Subtle', rounded: 'Rounded', soft: 'Soft', large: 'Large' },
    tileShadow: { none: 'None', subtle: 'Subtle', medium: 'Medium', deep: 'Deep' },
    tileLabels: { show: 'Show', hide: 'Hide' }
  };
  var TILE_RADIUS_SPECS = {
    sharp: [0, 0],
    subtle: [4, 2],
    rounded: [8, 5],
    soft: [14, 10],
    large: [20, 15]
  };
  var TILE_SHADOW_SPECS = {
    none: [0, 0],
    subtle: [2, 6],
    medium: [4, 10],
    deep: [8, 16]
  };
  var LOOK_DEFAULTS = {
    theme: 'lumen',
    colorMode: 'dark',
    layout: 'grid',
    railPosition: 'left',
    panelPlacement: 'top',
    font: THEME_DEFAULT,
    tileRadius: THEME_DEFAULT,
    tileShadow: THEME_DEFAULT,
    tileLabels: 'show',
    cardOpacityPercent: 100
  };
  var LOOK_TITLES = {
    theme: 'Theme',
    colorMode: 'Mode',
    layout: 'Layout',
    railPosition: 'Rail side',
    panelPlacement: 'Panel position',
    font: 'Font',
    tileRadius: 'Tile corners',
    tileShadow: 'Tile shadow',
    tileLabels: 'Tile labels',
    cardOpacityPercent: 'Card opacity'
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

  function isObject(value) {
    return !!value && typeof value === 'object' && !Array.isArray(value);
  }

  function hasOnly(object, keys) {
    return Object.keys(object).every(function (key) { return has(keys, key); });
  }

  function homeOf(profile) {
    return (profile && isObject(profile.home)) ? profile.home : {};
  }

  function appearanceOf(profile) {
    return (profile && isObject(profile.appearance)) ? profile.appearance : {};
  }

  function itemsOf(profile) {
    return (profile && isObject(profile.items)) ? profile.items : {};
  }

  function isDottedName(part) {
    return !!part && part.split('.').every(function (segment) { return ID_SEGMENT.test(segment); });
  }

  function isComponent(id) {
    if (typeof id !== 'string') return false;
    var parts = id.split('/');
    if (parts.length !== 2) return false;
    var cls = parts[1].charAt(0) === '.' ? parts[1].slice(1) : parts[1];
    return isDottedName(parts[0]) && isDottedName(cls);
  }

  function isInputId(id) {
    if (typeof id !== 'string' || id.indexOf('input:') !== 0) return false;
    var raw = id.slice(6);
    return raw.length >= 1 && raw.length <= MAX_INPUT_RAW_LENGTH && INPUT_RAW_RE.test(raw);
  }

  /** Mirrors TargetId.isPackageTarget. */
  function isPackageTarget(id) {
    return typeof id === 'string' &&
      id.indexOf('pkg:') === 0 &&
      id.length <= MAX_PACKAGE_TARGET_LENGTH &&
      isDottedName(id.slice(4));
  }

  function isValidTarget(id) {
    return isComponent(id) || isInputId(id) || isPackageTarget(id);
  }

  function checkHeaderText(raw, maxLen) {
    if (typeof raw !== 'string' || BANNED.test(raw)) return { status: 'char', value: null };
    var value = raw.trim();
    if (!value) return { status: 'empty', value: null };
    if (value.length > maxLen) return { status: 'long', value: null };
    return { status: 'ok', value: value };
  }

  function checkHeaderTitle(raw) {
    return checkHeaderText(raw, HEADER_TITLE_LENGTH);
  }

  function checkHeaderSubtitle(raw) {
    return checkHeaderText(raw, HEADER_SUBTITLE_LENGTH);
  }

  function headerOf(profile) {
    var hdr = homeOf(profile).header;
    if (!isObject(hdr)) return { title: null, showTitle: true, subtitle: null, showSubtitle: true };
    return {
      title: typeof hdr.title === 'string' ? hdr.title : null,
      showTitle: hdr.showTitle !== false,
      subtitle: typeof hdr.subtitle === 'string' ? hdr.subtitle : null,
      showSubtitle: hdr.showSubtitle !== false
    };
  }

  function setHeader(draft, patch) {
    var next = copy(draft);
    var home = ensureHome(next);
    var cur = headerOf(next);
    var nextTitle = cur.title;
    var nextSubtitle = cur.subtitle;
    if (own(patch, 'title')) {
      if (patch.title === null || patch.title === '') {
        nextTitle = null;
      } else {
        var tc = checkHeaderTitle(patch.title);
        if (tc.status === 'long' || tc.status === 'char') return { error: tc.status };
        nextTitle = tc.value;
      }
    }
    if (own(patch, 'subtitle')) {
      if (patch.subtitle === null || patch.subtitle === '') {
        nextSubtitle = null;
      } else {
        var sc = checkHeaderSubtitle(patch.subtitle);
        if (sc.status === 'long' || sc.status === 'char') return { error: sc.status };
        nextSubtitle = sc.value;
      }
    }
    var hdr = {
      title: nextTitle,
      showTitle: own(patch, 'showTitle') ? !!patch.showTitle : cur.showTitle,
      subtitle: nextSubtitle,
      showSubtitle: own(patch, 'showSubtitle') ? !!patch.showSubtitle : cur.showSubtitle
    };
    home.header = hdr;
    return { draft: tidy(next) };
  }

  function isValidHeader(hdr, allowNull) {
    if (!isObject(hdr) || !hasOnly(hdr, HEADER_FIELDS)) return false;
    if (hdr.title !== undefined) {
      if (hdr.title === null) {
        if (!allowNull) return false;
      } else if (checkHeaderTitle(hdr.title).status !== 'ok') {
        return false;
      }
    }
    if (hdr.showTitle !== undefined && typeof hdr.showTitle !== 'boolean') return false;
    if (hdr.subtitle !== undefined) {
      if (hdr.subtitle === null) {
        if (!allowNull) return false;
      } else if (checkHeaderSubtitle(hdr.subtitle).status !== 'ok') {
        return false;
      }
    }
    if (hdr.showSubtitle !== undefined && typeof hdr.showSubtitle !== 'boolean') return false;
    return true;
  }

  function isValidSectionId(id) {
    return typeof id === 'string' && DEVICE_ID_RE.test(id);
  }

  function checkSectionTitle(raw) {
    if (typeof raw !== 'string' || BANNED.test(raw)) return { status: 'char', value: null };
    var value = raw.trim();
    if (!value) return { status: 'empty', value: null };
    if (value.length > SECTION_TITLE_LENGTH) return { status: 'long', value: null };
    return { status: 'ok', value: value };
  }

  function isValidStartFocus(value, sections) {
    if (typeof value !== 'string') return false;
    if (isValidTarget(value)) return true;
    if (value.indexOf('section:') !== 0) return false;
    var sid = value.slice(8);
    if (!isValidSectionId(sid)) return false;
    return Array.isArray(sections) && sections.some(function (sec) { return sec && sec.id === sid; });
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

  /** Mirrors ThumbnailRules.parseSource -> 'repo' | 'lan' | 'local' | null. */
  function parseThumbnailSource(raw) {
    if (typeof raw !== 'string' || raw.length === 0 || raw.length > MAX_THUMBNAIL_SOURCE_LENGTH) return null;
    if (LOCAL_ASSET_RE.test(raw)) return 'local';
    if (raw.indexOf('http://') === 0 || raw.indexOf('https://') === 0) {
      if (raw.length > 180 || !IMAGE_EXT_RE.test(raw)) return null;
      var parsed;
      try {
        parsed = new URL(raw);
      } catch (error) {
        return null;
      }
      if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null;
      if (parsed.username || parsed.password || parsed.search || parsed.hash) return null;
      var host = parsed.hostname;
      if (!isCanonicalRfc1918(host)) return null;
      var authority = parsed.port ? host + ':' + parsed.port : host;
      var rawAfterScheme = raw.slice(parsed.protocol.length + 2);
      var slash = rawAfterScheme.indexOf('/');
      var rawAuth = slash < 0 ? rawAfterScheme : rawAfterScheme.slice(0, slash);
      var rawPath = slash < 0 ? '' : rawAfterScheme.slice(slash);
      if (rawAuth !== authority) return null;
      if (!PANEL_PATH_RE.test(rawPath)) return null;
      if (rawPath.split('/').some(function (seg) { return seg === '.' || seg === '..'; })) return null;
      return 'lan';
    }
    if (!REPO_ASSET_RE.test(raw)) return null;
    if (raw.split('/').some(function (seg) { return seg.length === 0 || seg === '.' || seg === '..'; })) return null;
    return 'repo';
  }

  function isCanonicalRfc1918(host) {
    if (typeof host !== 'string') return false;
    var parts = host.split('.');
    if (parts.length !== 4) return false;
    var nums = [];
    for (var i = 0; i < 4; i++) {
      var p = parts[i];
      if (!/^(?:0|[1-9][0-9]{0,2})$/.test(p)) return false;
      var n = Number(p);
      if (n < 0 || n > 255) return false;
      nums.push(n);
    }
    if (nums[0] === 10) return true;
    if (nums[0] === 172 && nums[1] >= 16 && nums[1] <= 31) return true;
    if (nums[0] === 192 && nums[1] === 168) return true;
    return false;
  }

  function isValidBackground(hex) {
    return typeof hex === 'string' && HEX_COLOR_RE.test(hex);
  }

  function parseScheduleTime(raw) {
    if (typeof raw !== 'string') return -1;
    var m = TIME_RE.exec(raw);
    if (!m) return -1;
    return Number(m[1]) * 60 + Number(m[2]);
  }

  /** Mirrors AppearanceSchedule.hasOverlap on the 7-day weekly ring (0..10079). */
  function hasScheduleOverlap(windows) {
    if (!Array.isArray(windows) || windows.length === 0) return false;
    var occupied = new Uint8Array(MINUTES_PER_WEEK);
    for (var i = 0; i < windows.length; i++) {
      var w = windows[i];
      var fromMin = parseScheduleTime(w.from);
      var toMin = parseScheduleTime(w.to);
      if (fromMin < 0 || toMin < 0 || fromMin === toMin) return true;
      var days = Array.isArray(w.days) && w.days.length ? w.days : SCHEDULE_DAYS;
      var dur = toMin > fromMin ? (toMin - fromMin) : (MINUTES_PER_DAY - fromMin + toMin);
      for (var d = 0; d < days.length; d++) {
        var dayIdx = SCHEDULE_DAYS.indexOf(days[d]);
        if (dayIdx < 0) return true;
        var start = dayIdx * MINUTES_PER_DAY + fromMin;
        for (var offset = 0; offset < dur; offset++) {
          var slot = (start + offset) % MINUTES_PER_WEEK;
          if (occupied[slot]) return true;
          occupied[slot] = 1;
        }
      }
    }
    return false;
  }

  /** Mirrors NewAppsPolicy defaults. */
  function newAppsOf(profile) {
    var policy = homeOf(profile).newApps || {};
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

  function savedIds(profile) {
    var home = homeOf(profile);
    var list = [].concat(home.order || [], home.hidden || [], home.shown || [], Object.keys(itemsOf(profile)));
    (home.sections || []).forEach(function (sec) {
      if (sec && Array.isArray(sec.items)) list = list.concat(sec.items);
    });
    if (typeof home.startFocus === 'string' && home.startFocus.indexOf('section:') !== 0) {
      list.push(home.startFocus);
    }
    return list;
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

    function preferredKey(component) {
      if (own(componentToKey, component)) return componentToKey[component];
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
    return keys.matches(homeOf(draft).hidden || [], entry.id);
  }

  function isNewByPolicy(draft, entry, entries) {
    if (entry.kind !== 'app') return false;
    if (!defaultHidden(draft, entry)) return false;
    var home = homeOf(draft);
    var keys = resolveKeys(draft, entries || [entry]);
    return !keys.matches(home.hidden || [], entry.id) && !keys.matches(home.shown || [], entry.id);
  }

  function isVisible(draft, entry, entries) {
    var home = homeOf(draft);
    var keys = resolveKeys(draft, entries || [entry]);
    if (keys.matches(home.hidden || [], entry.id)) return false;
    return !defaultHidden(draft, entry) || keys.matches(home.shown || [], entry.id);
  }

  function ordered(draft, entries) {
    var home = homeOf(draft);
    var keys = resolveKeys(draft, entries);
    var sections = Array.isArray(home.sections) && home.sections.length > 0 ? home.sections : null;
    var rank = new Map();
    var list = sections
      ? sections.reduce(function (acc, sec) { return acc.concat(sec.items || []); }, [])
      : (home.order || []);
    list.forEach(function (key, index) {
      if (!isPackageTarget(key) && !rank.has(key)) rank.set(key, index);
    });
    list.forEach(function (key, index) {
      if (isPackageTarget(key)) {
        var canonical = keys.canonical(key);
        if (!rank.has(canonical)) rank.set(canonical, index);
      }
    });
    var unnamedRank = newAppsOf(draft).position === 'start' ? -1 : list.length;
    return entries.map(function (entry, index) {
      return {
        entry: entry,
        rank: rank.has(entry.id) ? rank.get(entry.id) : unnamedRank,
        index: index
      };
    }).sort(function (a, b) { return (a.rank - b.rank) || (a.index - b.index); }).map(function (item) { return item.entry; });
  }

  function visibleEntries(draft, entries) {
    var home = homeOf(draft);
    var sections = Array.isArray(home.sections) && home.sections.length > 0 ? home.sections : null;
    if (!sections) {
      return ordered(draft, entries).filter(function (entry) { return isVisible(draft, entry, entries); });
    }
    var pages = boards(draft, entries, 6);
    var result = [];
    pages.forEach(function (page) {
      page.items.forEach(function (item) { result.push(item.entry); });
    });
    return result;
  }

  function offHomeEntries(draft, entries) {
    return ordered(draft, entries).filter(function (entry) { return !isVisible(draft, entry, entries); });
  }

  function ids(entries) {
    return entries.map(function (entry) { return entry.id; });
  }

  function normalizeThumbnail(raw) {
    if (!raw) return null;
    if (typeof raw === 'string') return { source: raw, fit: 'cover', background: null };
    if (!isObject(raw) || typeof raw.source !== 'string') return null;
    return {
      source: raw.source,
      fit: raw.fit || 'cover',
      background: raw.background || null
    };
  }

  function encodeThumbnail(spec) {
    if (!spec) return null;
    if ((!spec.fit || spec.fit === 'cover') && !spec.background) return spec.source;
    var obj = { source: spec.source, fit: spec.fit || 'cover' };
    if (spec.background) obj.background = spec.background;
    return obj;
  }

  function effectiveItem(draft, entry, entries) {
    var items = itemsOf(draft);
    var exact = own(items, entry.id) && isObject(items[entry.id]) ? items[entry.id] : null;
    var keys = resolveKeys(draft, entries || [entry]);
    var pkgKey = keys.packageKeyFor(entry.id);
    var pkg = pkgKey && own(items, pkgKey) && isObject(items[pkgKey]) ? items[pkgKey] : null;
    return {
      label: (exact && exact.label !== undefined) ? exact.label : (pkg && pkg.label !== undefined ? pkg.label : null),
      thumbnail: normalizeThumbnail((exact && exact.thumbnail !== undefined) ? exact.thumbnail : (pkg ? pkg.thumbnail : null)),
      showLabel: (exact && exact.showLabel !== undefined) ? exact.showLabel : (pkg && pkg.showLabel !== undefined ? pkg.showLabel : null)
    };
  }

  function displayName(draft, entry, entries) {
    var item = effectiveItem(draft, entry, entries);
    return item.label || entry.tvName;
  }

  function boards(draft, entries, pageSize) {
    var home = homeOf(draft);
    var sections = Array.isArray(home.sections) && home.sections.length > 0 ? home.sections : null;
    if (!sections) {
      var visible = ordered(draft, entries).filter(function (entry) { return isVisible(draft, entry, entries); });
      var flatPages = [];
      for (var start = 0; start < visible.length; start += pageSize) {
        flatPages.push({
          sectionId: null,
          title: start === 0 ? 'First screen' : 'Page ' + (flatPages.length + 1),
          items: visible.slice(start, start + pageSize).map(function (entry, index) {
            return { entry: entry, position: start + index + 1 };
          })
        });
      }
      return flatPages;
    }

    var visList = entries.filter(function (entry) { return isVisible(draft, entry, entries); });
    var byId = new Map(visList.map(function (entry) { return [entry.id, entry]; }));
    var keys = resolveKeys(draft, entries);
    var claimed = new Map();
    sections.forEach(function (sec) {
      (sec.items || []).forEach(function (key) {
        if (!isPackageTarget(key) && byId.has(key) && !claimed.has(key)) claimed.set(key, sec.id);
      });
    });
    sections.forEach(function (sec) {
      (sec.items || []).forEach(function (key) {
        if (isPackageTarget(key)) {
          var comp = keys.canonical(key);
          if (byId.has(comp) && !claimed.has(comp)) claimed.set(comp, sec.id);
        }
      });
    });

    var buckets = [];
    sections.forEach(function (sec) {
      var seen = new Set();
      var bucket = [];
      (sec.items || []).forEach(function (key) {
        var comp = keys.canonical(key);
        if (claimed.get(comp) === sec.id && !seen.has(comp)) {
          seen.add(comp);
          bucket.push(byId.get(comp));
        }
      });
      if (bucket.length) buckets.push({ sectionId: sec.id, title: sec.title, items: bucket });
    });

    var unnamed = visList.filter(function (entry) { return !claimed.has(entry.id); });
    if (unnamed.length) {
      var moreBucket = { sectionId: null, title: 'More', items: unnamed };
      if (newAppsOf(draft).position === 'start') buckets.unshift(moreBucket);
      else buckets.push(moreBucket);
    }

    var pages = [];
    var pos = 0;
    buckets.forEach(function (bucket) {
      var totalSub = Math.ceil(bucket.items.length / pageSize);
      for (var sub = 0; sub < totalSub; sub++) {
        var slice = bucket.items.slice(sub * pageSize, (sub + 1) * pageSize);
        pages.push({
          sectionId: bucket.sectionId,
          title: totalSub > 1 ? bucket.title + ' ' + (sub + 1) + '/' + totalSub : bucket.title,
          items: slice.map(function (entry) {
            pos += 1;
            return { entry: entry, position: pos };
          })
        });
      }
    });
    return pages;
  }

  function unavailableCount(draft, entries) {
    var installed = new Set(ids(entries));
    var keys = resolveKeys(draft, entries);
    return new Set(savedIds(draft).filter(function (id) { return !installed.has(keys.canonical(id)); })).size;
  }

  /** Returns a canonical unified v1 draft with empty/default blocks omitted. */
  function tidy(draft) {
    draft.version = CANONICAL_VERSION;
    if (isObject(draft.home)) {
      var h = draft.home;
      if (Array.isArray(h.sections) && h.sections.length > 0) {
        delete h.order;
      } else {
        delete h.sections;
        if (Array.isArray(h.order) && h.order.length === 0) delete h.order;
      }
      if (!h.startFocus) delete h.startFocus;
      if (isObject(h.header)) {
        var hdr = h.header;
        if (hdr.title === null || hdr.title === undefined) delete hdr.title;
        if (hdr.showTitle === true || hdr.showTitle === undefined) delete hdr.showTitle;
        if (hdr.subtitle === null || hdr.subtitle === undefined) delete hdr.subtitle;
        if (hdr.showSubtitle === true || hdr.showSubtitle === undefined) delete hdr.showSubtitle;
        if (Object.keys(hdr).length === 0) delete h.header;
      }
      if (Array.isArray(h.hidden) && h.hidden.length === 0) delete h.hidden;
      if (Array.isArray(h.shown) && h.shown.length === 0) delete h.shown;
      if (h.newApps && isDefaultNewApps(newAppsOf(draft))) delete h.newApps;
      if (Object.keys(h).length === 0) delete draft.home;
    }
    if (isObject(draft.items)) {
      Object.keys(draft.items).forEach(function (k) {
        var cfg = draft.items[k];
        if (!isObject(cfg)) {
          delete draft.items[k];
          return;
        }
        if (cfg.label === undefined || cfg.label === null) delete cfg.label;
        if (cfg.thumbnail === undefined || cfg.thumbnail === null) delete cfg.thumbnail;
        if (cfg.showLabel === undefined || cfg.showLabel === null) delete cfg.showLabel;
        if (Object.keys(cfg).length === 0) delete draft.items[k];
      });
      if (Object.keys(draft.items).length === 0) delete draft.items;
    }
    if (isObject(draft.appearance)) {
      var a = draft.appearance;
      if (a.panelPlacement === LOOK_DEFAULTS.panelPlacement) delete a.panelPlacement;
      if (a.cardOpacityPercent === LOOK_DEFAULTS.cardOpacityPercent) delete a.cardOpacityPercent;
      if (a.font === LOOK_DEFAULTS.font) delete a.font;
      if (isObject(a.tiles)) {
        if (a.tiles.radius === LOOK_DEFAULTS.tileRadius) delete a.tiles.radius;
        if (a.tiles.shadow === LOOK_DEFAULTS.tileShadow) delete a.tiles.shadow;
        if (a.tiles.showLabels === true) delete a.tiles.showLabels;
        if (Object.keys(a.tiles).length === 0) delete a.tiles;
      }
      if (Object.keys(a).length === 0) delete draft.appearance;
    }
    if (Array.isArray(draft.panels) && draft.panels.length === 0) delete draft.panels;
    if (isObject(draft.screenRest)) {
      var r = restOf(draft);
      if (r.idleMinutes === 0 && r.showClock && r.showPanels) delete draft.screenRest;
    }
    if (Array.isArray(draft.schedule) && draft.schedule.length === 0) delete draft.schedule;
    if (Array.isArray(draft.devices) && draft.devices.length === 0) delete draft.devices;
    return draft;
  }

  function ensureHome(draft) {
    if (!isObject(draft.home)) draft.home = {};
    return draft.home;
  }

  function toggle(draft, entry, entries) {
    var next = copy(draft);
    var home = ensureHome(next);
    var keys = resolveKeys(draft, entries || [entry]);
    var writeKey = keys.preferredKey(entry.id);
    var lists = toggleVisibility(
      home.hidden || [],
      home.shown || [],
      entry.id,
      defaultHidden(draft, entry),
      writeKey,
      keys.aliases(entry.id)
    );
    home.hidden = lists.hidden;
    home.shown = lists.shown;
    return tidy(next);
  }

  /** Moves a visible item to a zero-based position among the visible items. */
  function moveTo(draft, entries, id, index) {
    var visible = ids(visibleEntries(draft, entries));
    if (visible.indexOf(id) < 0) return draft;
    var next = copy(draft);
    var home = ensureHome(next);
    var keys = resolveKeys(draft, entries);
    if (Array.isArray(home.sections) && home.sections.length > 0) {
      var pages = boards(draft, entries, 6);
      var fromIdx = visible.indexOf(id);
      var toIdx = Math.max(0, Math.min(index, visible.length - 1));
      if (fromIdx === toIdx) return draft;
      var destSectionId = null;
      var sourceSectionId = null;
      var bySection = {};
      pages.forEach(function (page) {
        var sid = page.sectionId === null ? '__more__' : page.sectionId;
        if (!bySection[sid]) bySection[sid] = [];
        page.items.forEach(function (item) {
          bySection[sid].push(item.entry.id);
          if (item.position - 1 === fromIdx) sourceSectionId = sid;
          if (item.position - 1 === toIdx) destSectionId = sid;
        });
      });
      var destLocal = 0;
      for (var p = 0; p < pages.length; p++) {
        var psid = pages[p].sectionId === null ? '__more__' : pages[p].sectionId;
        if (psid !== destSectionId) continue;
        var found = false;
        for (var k = 0; k < pages[p].items.length; k++) {
          if (pages[p].items[k].position - 1 === toIdx) {
            found = true;
            break;
          }
          destLocal += 1;
        }
        if (found) break;
      }
      bySection[sourceSectionId] = without(bySection[sourceSectionId], id);
      if (!bySection[destSectionId]) bySection[destSectionId] = [];
      var insertAt = Math.max(0, Math.min(destLocal, bySection[destSectionId].length));
      bySection[destSectionId].splice(insertAt, 0, id);
      home.sections = home.sections.map(function (sec) {
        var desired = bySection[sec.id] || [];
        var desiredKeys = desired.map(function (comp) { return keys.preferredKey(comp); });
        var removedComp = (sourceSectionId === sec.id && destSectionId !== sec.id) ? id : null;
        var filtered = removedComp
          ? (sec.items || []).filter(function (k) { return keys.canonical(k) !== removedComp; })
          : (sec.items || []);
        sec.items = mergeOrderWithKeys(filtered, desiredKeys, new Set(desired), keys);
        return sec;
      });
      return tidy(next);
    }
    var rest = without(visible, id);
    var target = Math.max(0, Math.min(index, rest.length));
    rest.splice(target, 0, id);
    var movedKeys = rest.map(function (component) { return keys.preferredKey(component); });
    home.order = mergeOrderWithKeys(home.order, movedKeys, new Set(rest), keys);
    return tidy(next);
  }

  function mutateItem(draft, entry, entries, mutator) {
    var next = copy(draft);
    if (!isObject(next.items)) next.items = {};
    var keys = resolveKeys(draft, entries || [entry]);
    var aliases = keys.aliases(entry.id);
    var existingKey = aliases.find(function (alias) { return own(next.items, alias); });
    var writeKey = existingKey || keys.preferredKey(entry.id);
    var err = mutator(next.items, writeKey, aliases);
    if (err) return { error: err };
    return { draft: tidy(next) };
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
    return mutateItem(draft, entry, entries, function (items, writeKey, aliases) {
      if (value === null || value === entry.tvName) {
        aliases.forEach(function (alias) {
          if (own(items, alias) && isObject(items[alias])) delete items[alias].label;
        });
      } else {
        if (!own(items, writeKey) && Object.keys(items).length >= LABEL_COUNT) return 'count';
        if (!isObject(items[writeKey])) items[writeKey] = {};
        items[writeKey].label = value;
      }
      return null;
    });
  }

  function setItemThumbnail(draft, entry, spec, entries) {
    return mutateItem(draft, entry, entries, function (items, writeKey, aliases) {
      if (!spec) {
        aliases.forEach(function (alias) {
          if (own(items, alias) && isObject(items[alias])) delete items[alias].thumbnail;
        });
        return null;
      }
      if (!parseThumbnailSource(spec.source)) return 'thumb';
      if (spec.background && !isValidBackground(spec.background)) return 'bg';
      if (!own(items, writeKey) && Object.keys(items).length >= LABEL_COUNT) return 'count';
      var currentThumbCount = Object.keys(items).filter(function (k) { return isObject(items[k]) && items[k].thumbnail; }).length;
      var alreadyHas = isObject(items[writeKey]) && !!items[writeKey].thumbnail;
      if (!alreadyHas && currentThumbCount >= MAX_THUMBNAILS) return 'thumbCount';
      if (!isObject(items[writeKey])) items[writeKey] = {};
      items[writeKey].thumbnail = encodeThumbnail(spec);
      return null;
    });
  }

  function setItemShowLabel(draft, entry, value, entries) {
    return mutateItem(draft, entry, entries, function (items, writeKey, aliases) {
      if (value === null || value === undefined) {
        aliases.forEach(function (alias) {
          if (own(items, alias) && isObject(items[alias])) delete items[alias].showLabel;
        });
        return null;
      }
      if (!own(items, writeKey) && Object.keys(items).length >= LABEL_COUNT) return 'count';
      if (!isObject(items[writeKey])) items[writeKey] = {};
      items[writeKey].showLabel = !!value;
      return null;
    });
  }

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

  function look(profile, field) {
    var app = appearanceOf(profile);
    var tiles = isObject(app.tiles) ? app.tiles : {};
    if (field === 'tileRadius') return tiles.radius || LOOK_DEFAULTS.tileRadius;
    if (field === 'tileShadow') return tiles.shadow || LOOK_DEFAULTS.tileShadow;
    if (field === 'tileLabels') return tiles.showLabels === false ? 'hide' : 'show';
    if (field === 'cardOpacityPercent') return app.cardOpacityPercent ?? LOOK_DEFAULTS.cardOpacityPercent;
    return app[field] || LOOK_DEFAULTS[field];
  }

  function setLook(draft, field, value) {
    var next = copy(draft);
    if (!isObject(next.appearance)) next.appearance = {};
    if (field === 'tileRadius' || field === 'tileShadow' || field === 'tileLabels') {
      if (!isObject(next.appearance.tiles)) next.appearance.tiles = {};
      if (field === 'tileRadius') next.appearance.tiles.radius = value;
      else if (field === 'tileShadow') next.appearance.tiles.shadow = value;
      else next.appearance.tiles.showLabels = value !== 'hide';
    } else {
      next.appearance[field] = value;
    }
    return tidy(next);
  }

  function lookName(field, value) {
    if (field === 'cardOpacityPercent') return value + '%';
    return value === THEME_DEFAULT ? 'Theme default' : (NAMES[field] || STYLE_NAMES[field])[value];
  }

  function effectiveStyle(profile, field, palette) {
    var choice = look(profile, field);
    return choice === THEME_DEFAULT ? palette[field] : choice;
  }

  function restOf(profile) {
    var rest = (profile && isObject(profile.screenRest)) ? profile.screenRest : {};
    return {
      idleMinutes: rest.idleMinutes || 0,
      showClock: rest.showClock !== false,
      showPanels: rest.showPanels !== false
    };
  }

  function setRest(draft, changed) {
    var next = copy(draft);
    var rest = restOf(draft);
    Object.keys(changed).forEach(function (key) { rest[key] = changed[key]; });
    next.screenRest = rest;
    return tidy(next);
  }

  function restDisplay(rest) {
    return Object.keys(REST_DISPLAYS).find(function (key) {
      return REST_DISPLAYS[key].showClock === rest.showClock && REST_DISPLAYS[key].showPanels === rest.showPanels;
    });
  }

  function timerLabel(minutes) {
    return minutes === 0 ? 'Off' : minutes + ' min';
  }

  function themeVariables(palette) {
    return {
      '--bg': palette.bg,
      '--surface': palette.surface,
      '--art': palette.art,
      '--border': palette.border,
      '--text': palette.text,
      '--secondary': palette.secondary,
      '--ring': palette.ring,
      '--focus-fill': palette.focusFill,
      '--btn': palette.isDark ? palette.ring : palette.accentDeep,
      '--accent-text': palette.accentText,
      '--success': palette.success,
      '--warning': palette.warning,
      '--danger': palette.danger
    };
  }

  function slugSectionId(title, existing) {
    var base = title.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 28);
    if (!base || !/^[a-z]/.test(base)) base = 'sec-' + (base || 'group');
    var candidate = base.slice(0, 32);
    var suffix = 2;
    while (existing.indexOf(candidate) >= 0) {
      candidate = base.slice(0, 29) + '-' + suffix;
      suffix += 1;
    }
    return candidate;
  }

  function addSection(draft, rawTitle, entries) {
    var checked = checkSectionTitle(rawTitle);
    if (checked.status !== 'ok') return { error: checked.status };
    var next = copy(draft);
    var home = ensureHome(next);
    var sections = Array.isArray(home.sections) ? home.sections.slice() : [];
    if (sections.length >= MAX_SECTIONS) return { error: 'maxSections' };
    var existingIds = sections.map(function (s) { return s.id; });
    var id = slugSectionId(checked.value, existingIds);
    // When switching from flat order to sections for the first time, preserve current visible order in the first section.
    var initialItems = [];
    if (sections.length === 0 && Array.isArray(home.order) && home.order.length > 0) {
      initialItems = home.order.slice();
    } else if (sections.length === 0 && entries && entries.length) {
      var keys = resolveKeys(draft, entries);
      initialItems = visibleEntries(draft, entries).map(function (e) { return keys.preferredKey(e.id); });
    }
    sections.push({ id: id, title: checked.value, items: initialItems });
    home.sections = sections;
    delete home.order;
    return { draft: tidy(next), sectionId: id };
  }

  function removeSection(draft, sectionId) {
    var next = copy(draft);
    var home = ensureHome(next);
    if (!Array.isArray(home.sections)) return draft;
    var removed = home.sections.find(function (s) { return s.id === sectionId; });
    var remaining = home.sections.filter(function (s) { return s.id !== sectionId; });
    if (remaining.length === 0) {
      home.order = removed ? (removed.items || []) : [];
      delete home.sections;
    } else {
      home.sections = remaining;
    }
    if (home.startFocus === 'section:' + sectionId) delete home.startFocus;
    return tidy(next);
  }

  function setStartFocus(draft, value) {
    var next = copy(draft);
    var home = ensureHome(next);
    if (!value) delete home.startFocus;
    else home.startFocus = value;
    return tidy(next);
  }

  function scheduleOf(profile) {
    return Array.isArray(profile && profile.schedule) ? profile.schedule : [];
  }

  function saveScheduleWindow(draft, win) {
    if (!isObject(win) || !isValidSectionId(win.id)) return { error: 'id' };
    if (parseScheduleTime(win.from) < 0 || parseScheduleTime(win.to) < 0 || win.from === win.to) return { error: 'time' };
    if (!isObject(win.set) || Object.keys(win.set).length === 0) return { error: 'emptySet' };
    var next = copy(draft);
    var list = scheduleOf(next).slice();
    var idx = list.findIndex(function (w) { return w.id === win.id; });
    if (idx >= 0) list[idx] = win;
    else {
      if (list.length >= MAX_SCHEDULE_WINDOWS) return { error: 'maxWindows' };
      list.push(win);
    }
    if (hasScheduleOverlap(list)) return { error: 'overlap' };
    next.schedule = list;
    return { draft: tidy(next) };
  }

  function removeScheduleWindow(draft, id) {
    var next = copy(draft);
    next.schedule = scheduleOf(next).filter(function (w) { return w.id !== id; });
    return tidy(next);
  }

  function savedFor(profile, installed, entries) {
    var keys = resolveKeys(profile, entries);
    var home = homeOf(profile);
    function missing(list) {
      return (list || []).filter(function (id) { return !installed.has(keys.canonical(id)); });
    }
    var items = itemsOf(profile);
    var missingItems = Object.keys(items).filter(function (id) { return !installed.has(keys.canonical(id)); }).sort()
      .map(function (id) { return [id, items[id]]; });
    var orderIds = home.sections
      ? home.sections.reduce(function (acc, s) { return acc.concat(s.items || []); }, [])
      : (home.order || []);
    return JSON.stringify([missing(orderIds), missing(home.hidden).sort(), missing(home.shown).sort(), missingItems]);
  }

  function isIdList(value, allowInput) {
    return Array.isArray(value) && new Set(value).size === value.length &&
      value.every(function (id) {
        if (typeof id !== 'string') return false;
        return allowInput ? isValidTarget(id) : (isComponent(id) || isPackageTarget(id));
      });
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
    if (value.slice(0, 8) !== 'https://') return false;
    if (BANNED.test(value) || /\s/.test(value) || hasUrlUserInfo(value)) return false;
    var rest = value.slice(8);
    var end = rest.search(/[/?#]/);
    var host = end < 0 ? rest : rest.slice(0, end);
    return host.length > 0;
  }

  function hasCredentialKey(value, insideItemsMap) {
    if (Array.isArray(value)) return value.some(function (item) { return hasCredentialKey(item, false); });
    if (!isObject(value)) return false;
    return Object.keys(value).some(function (key) {
      if (!insideItemsMap && has(CREDENTIAL_KEYS, key.toLowerCase())) return true;
      return hasCredentialKey(value[key], !insideItemsMap && key === 'items');
    });
  }

  function isValidNewApps(policy) {
    return isObject(policy) && hasOnly(policy, NEW_APPS_FIELDS) &&
      (policy.tv === undefined || has(NEW_APPS_VISIBILITY, policy.tv)) &&
      (policy.standard === undefined || has(NEW_APPS_VISIBILITY, policy.standard)) &&
      (policy.position === undefined || has(NEW_APPS_POSITION, policy.position));
  }

  function isValidThumbnailValue(value, allowNull) {
    if (value === null) return !!allowNull;
    if (typeof value === 'string') return !!parseThumbnailSource(value);
    if (!isObject(value) || !hasOnly(value, THUMB_FIELDS)) return false;
    if (!parseThumbnailSource(value.source)) return false;
    if (value.fit !== undefined && value.fit !== 'cover' && value.fit !== 'contain') return false;
    if (value.background !== undefined && !isValidBackground(value.background)) return false;
    return true;
  }

  function isValidItems(items, allowNull) {
    if (!isObject(items)) return false;
    var keys = Object.keys(items);
    if (keys.length > LABEL_COUNT) return false;
    var thumbCount = 0;
    return keys.every(function (id) {
      if (!isValidTarget(id)) return false;
      var entry = items[id];
      if (entry === null) return !!allowNull;
      if (!isObject(entry) || !hasOnly(entry, ITEM_FIELDS) || Object.keys(entry).length === 0) return false;
      if (entry.label !== undefined) {
        if (entry.label === null) {
          if (!allowNull) return false;
        } else if (typeof entry.label !== 'string' || checkLabel(entry.label).status !== 'ok') {
          return false;
        }
      }
      if (entry.thumbnail !== undefined) {
        if (!isValidThumbnailValue(entry.thumbnail, allowNull)) return false;
        if (entry.thumbnail !== null) thumbCount += 1;
      }
      if (entry.showLabel !== undefined) {
        if (entry.showLabel === null) {
          if (!allowNull) return false;
        } else if (typeof entry.showLabel !== 'boolean') {
          return false;
        }
      }
      return thumbCount <= MAX_THUMBNAILS;
    });
  }

  function isValidSections(sections) {
    if (!Array.isArray(sections) || sections.length < 1 || sections.length > MAX_SECTIONS) return false;
    var seenIds = new Set();
    var seenItems = new Set();
    return sections.every(function (sec) {
      if (!isObject(sec) || !hasOnly(sec, SECTION_FIELDS)) return false;
      if (!isValidSectionId(sec.id) || seenIds.has(sec.id)) return false;
      seenIds.add(sec.id);
      if (typeof sec.title !== 'string' || checkSectionTitle(sec.title).status !== 'ok') return false;
      if (sec.showLabels !== undefined && typeof sec.showLabels !== 'boolean') return false;
      if (!isIdList(sec.items, true)) return false;
      for (var i = 0; i < sec.items.length; i++) {
        if (seenItems.has(sec.items[i])) return false;
        seenItems.add(sec.items[i]);
      }
      return true;
    });
  }

  function isValidHome(home, allowNull) {
    if (!isObject(home) || !hasOnly(home, HOME_FIELDS)) return false;
    if (home.order !== undefined && home.sections !== undefined) return false;
    if (home.order !== undefined && !isIdList(home.order, true)) return false;
    if (home.sections !== undefined && !isValidSections(home.sections)) return false;
    if (home.startFocus !== undefined) {
      if (home.startFocus === null) {
        if (!allowNull) return false;
      } else if (!allowNull) {
        if (!isValidStartFocus(home.startFocus, home.sections || [])) return false;
      } else {
        var validRef = isValidTarget(home.startFocus) ||
          (typeof home.startFocus === 'string' && home.startFocus.indexOf('section:') === 0 && isValidSectionId(home.startFocus.slice(8)));
        if (!validRef) return false;
      }
    }
    if (home.header !== undefined && !isValidHeader(home.header, allowNull)) return false;
    if (home.hidden !== undefined && !isIdList(home.hidden, true)) return false;
    if (home.shown !== undefined && !isIdList(home.shown, false)) return false;
    if ((home.hidden || []).some(function (id) { return has(home.shown, id); })) return false;
    if (hasPackageConflict(home.hidden, home.shown)) return false;
    if (home.newApps !== undefined && !isValidNewApps(home.newApps)) return false;
    return true;
  }

  function isValidAppearance(app, allowReset) {
    if (!isObject(app) || !hasOnly(app, APPEARANCE_FIELDS)) return false;
    if (!Object.keys(NAMES).every(function (field) {
      return app[field] === undefined || own(NAMES[field], app[field]);
    })) return false;
    if (app.font !== undefined && !(allowReset && app.font === null) && !own(STYLE_NAMES.font, app.font)) return false;
    var opacity = app.cardOpacityPercent;
    if (opacity !== undefined && (!Number.isInteger(opacity) || opacity < 0 || opacity > 100)) return false;
    if (app.wallpaper !== undefined && !(allowReset && app.wallpaper === null)) {
      var wallpaper = app.wallpaper;
      if (!isObject(wallpaper) || !hasOnly(wallpaper, ['source', 'dimPercent']) ||
          parseThumbnailSource(wallpaper.source) !== 'repo' || !wallpaper.source.startsWith('assets/')) return false;
      var dim = wallpaper.dimPercent;
      if (dim !== undefined && (!Number.isInteger(dim) || dim < 0 || dim > 100)) return false;
    }
    if (app.tiles !== undefined) {
      var tiles = app.tiles;
      if (!isObject(tiles) || !hasOnly(tiles, TILES_FIELDS)) return false;
      if (tiles.radius !== undefined && !(allowReset && tiles.radius === null) && !own(STYLE_NAMES.tileRadius, tiles.radius)) return false;
      if (tiles.shadow !== undefined && !(allowReset && tiles.shadow === null) && !own(STYLE_NAMES.tileShadow, tiles.shadow)) return false;
      if (tiles.showLabels !== undefined && typeof tiles.showLabels !== 'boolean') return false;
    }
    return true;
  }

  function isValidScreenRest(rest) {
    return isObject(rest) && hasOnly(rest, REST_FIELDS) &&
      (rest.idleMinutes === undefined || has(IDLE_MINUTES, rest.idleMinutes)) &&
      [rest.showClock, rest.showPanels].every(function (value) {
        return value === undefined || typeof value === 'boolean';
      });
  }

  function isValidSchedule(windows) {
    if (!Array.isArray(windows) || windows.length > MAX_SCHEDULE_WINDOWS) return false;
    var seen = new Set();
    for (var i = 0; i < windows.length; i++) {
      var w = windows[i];
      if (!isObject(w) || !hasOnly(w, SCHEDULE_FIELDS)) return false;
      if (!isValidSectionId(w.id) || seen.has(w.id)) return false;
      seen.add(w.id);
      if (w.days !== undefined) {
        if (!Array.isArray(w.days) || w.days.length < 1 || new Set(w.days).size !== w.days.length) return false;
        if (!w.days.every(function (d) { return has(SCHEDULE_DAYS, d); })) return false;
      }
      var f = parseScheduleTime(w.from);
      var t = parseScheduleTime(w.to);
      if (f < 0 || t < 0 || f === t) return false;
      if (!isObject(w.set) || !hasOnly(w.set, SCHEDULE_SET_FIELDS) || Object.keys(w.set).length === 0) return false;
      if (w.set.theme !== undefined && !own(NAMES.theme, w.set.theme)) return false;
      if (w.set.colorMode !== undefined && !own(NAMES.colorMode, w.set.colorMode)) return false;
      if (w.set.screenRest !== undefined) {
        if (!isValidScreenRest(w.set.screenRest) || Object.keys(w.set.screenRest).length === 0) return false;
      }
    }
    return !hasScheduleOverlap(windows);
  }

  function isValidDomainFields(obj, allowNull) {
    if (obj.home !== undefined && !isValidHome(obj.home, allowNull)) return false;
    if (obj.items !== undefined && !isValidItems(obj.items, allowNull)) return false;
    if (obj.appearance !== undefined && !isValidAppearance(obj.appearance, allowNull)) return false;
    if (obj.panels !== undefined && (!Array.isArray(obj.panels) || obj.panels.length > 2 || !obj.panels.every(function (panel) {
      return isObject(panel) && typeof panel.title === 'string';
    }))) return false;
    if (obj.screenRest !== undefined && !isValidScreenRest(obj.screenRest)) return false;
    if (obj.schedule !== undefined && !isValidSchedule(obj.schedule)) return false;
    return true;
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
      if (!isValidSectionId(overlay.id) || seen.has(overlay.id)) return false;
      seen.add(overlay.id);
      var match = overlay.match;
      if (!isObject(match) || !hasOnly(match, MATCH_FIELDS)) return false;
      if (match.tvName === undefined && match.deviceCodename === undefined) return false;
      if (match.tvName !== undefined && !isValidSectionId(match.tvName)) return false;
      if (match.deviceCodename !== undefined && (!isValidMetaText(match.deviceCodename) || match.deviceCodename !== match.deviceCodename.trim())) {
        return false;
      }
      return isObject(overlay.set) && hasOnly(overlay.set, PATCH_FIELDS) && isValidDomainFields(overlay.set, true);
    });
  }

  function isProfile(file) {
    if (!hasOnly(file, TOP_FIELDS) || hasCredentialKey(file, false)) return false;
    if (file.version !== CANONICAL_VERSION) return false;
    if (!isValidDomainFields(file, false)) return false;
    if (file.$schema !== undefined && !isValidSchemaUrl(file.$schema)) return false;
    if (file.meta !== undefined && !isValidMeta(file.meta)) return false;
    if (file.devices !== undefined && !isValidDevices(file.devices)) return false;
    return true;
  }

  function looksLikePreLaunchFormat(file) {
    if (file.version === 2 || file.version === 3 || file.version === 4) return true;
    if (file.version === 1 && (file.order !== undefined || file.ambient !== undefined || file.labels !== undefined)) return true;
    return false;
  }

  function hasPlainAppearancePercents(text) {
    // JSON.parse discards number spelling. Scan its valid input as strings with optional numeric values.
    // Consuming whole strings first keeps property-like text inside a string from being interpreted as a key.
    var property = /("(?:[^"\\]|\\.)*")(?:\s*:\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?))?/g;
    var match;
    while ((match = property.exec(text)) !== null) {
      if (match[2] === undefined || !/[.eE]/.test(match[2])) continue;
      var key = JSON.parse(match[1]);
      if (key === 'cardOpacityPercent' || key === 'dimPercent') return false;
    }
    return true;
  }

  /**
   * Reads a saved unified v1 profile copy into a draft.
   * Returns { draft }, or { error: 'format' | 'old' }.
   */
  function openCopy(text, base, entries) {
    var file;
    try {
      file = text.length <= COPY_LENGTH ? JSON.parse(text) : null;
    } catch (error) {
      file = null;
    }
    if (!isObject(file)) return { error: 'format' };
    if (looksLikePreLaunchFormat(file)) return { error: 'old' };
    if (!isProfile(file) || !hasPlainAppearancePercents(text)) return { error: 'format' };
    if (isObject(file.items)) {
      Object.keys(file.items).forEach(function (id) {
        if (isObject(file.items[id]) && typeof file.items[id].label === 'string') {
          file.items[id].label = trimLabel(file.items[id].label);
        }
      });
    }
    if (isObject(file.home) && isObject(file.home.header)) {
      if (typeof file.home.header.title === 'string') file.home.header.title = file.home.header.title.trim();
      if (typeof file.home.header.subtitle === 'string') file.home.header.subtitle = file.home.header.subtitle.trim();
    }
    if (isObject(file.home) && Array.isArray(file.home.sections)) {
      file.home.sections.forEach(function (s) { s.title = s.title.trim(); });
    }
    if (!hasFleetFields(file) && (!file.home || !Array.isArray(file.home.sections))) {
      var home = ensureHome(file);
      var reqOrder = home.order || [];
      if (reqOrder.length > 0 || (homeOf(base).order || []).length > 0) {
        var keys = resolveKeys(file, entries);
        var named = new Set(reqOrder.map(keys.canonical));
        var unnamed = ids(ordered(base, entries)).filter(function (id) { return !named.has(id); });
        var visible = newAppsOf(file).position === 'start' ? unnamed.concat(reqOrder) : reqOrder.concat(unnamed);
        home.order = mergeOrderWithKeys(homeOf(base).order, visible, new Set(visible.map(keys.canonical)), keys);
      }
    }
    return { draft: tidy(file) };
  }

  function panelsText(profile) {
    return JSON.stringify((profile.panels || []).map(function (panel) {
      return Object.keys(panel).sort().map(function (key) { return [key, panel[key]]; });
    }));
  }

  function fleetText(profile) {
    return JSON.stringify([profile.$schema || null, profile.meta || null, profile.devices || []]);
  }

  function sectionsText(profile) {
    return JSON.stringify(homeOf(profile).sections || []);
  }

  function scheduleText(profile) {
    return JSON.stringify(scheduleOf(profile));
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

      var itemBefore = effectiveItem(base, entry, entries);
      var itemAfter = effectiveItem(draft, entry, entries);
      var thumbBefore = JSON.stringify(itemBefore.thumbnail);
      var thumbAfter = JSON.stringify(itemAfter.thumbnail);
      if (thumbBefore !== thumbAfter) {
        if (!itemBefore.thumbnail) lines.push({ title: 'Thumbnail added: ' + now, detail: null });
        else if (!itemAfter.thumbnail) lines.push({ title: 'Thumbnail removed: ' + now, detail: null });
        else lines.push({ title: 'Thumbnail updated: ' + now, detail: null });
      }
      if (itemBefore.showLabel !== itemAfter.showLabel) {
        lines.push({ title: 'Tile label visibility changed: ' + now, detail: null });
      }
    });

    if (sectionsText(base) !== sectionsText(draft)) {
      var secCount = (homeOf(draft).sections || []).length;
      lines.push({
        title: secCount > 0 ? 'Sections updated (' + secCount + ')' : 'Switched to flat order',
        detail: null
      });
    } else {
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
    }

    if ((homeOf(base).startFocus || null) !== (homeOf(draft).startFocus || null)) {
      lines.push({
        title: 'Start focus: ' + (homeOf(draft).startFocus || 'Default'),
        detail: null
      });
    }

    var hdrBefore = headerOf(base);
    var hdrAfter = headerOf(draft);
    if (JSON.stringify(hdrBefore) !== JSON.stringify(hdrAfter)) {
      lines.push({ title: 'Home header changed', detail: null });
    }

    var inBeforeAll = new Set(before);
    var inAfterAll = new Set(after);
    before.forEach(function (id) {
      if (inAfterAll.has(id)) return;
      lines.push({ title: 'Hidden: ' + displayName(draft, byId.get(id), entries), detail: 'Still installed and in All apps.' });
    });
    after.forEach(function (id, index) {
      if (inBeforeAll.has(id)) return;
      lines.push({ title: 'Added to Home: ' + displayName(draft, byId.get(id), entries), detail: 'Position ' + (index + 1) + '.' });
    });

    Object.keys(LOOK_TITLES).forEach(function (field) {
      var was = look(base, field);
      var now = look(draft, field);
      if (was !== now) {
        lines.push({ title: LOOK_TITLES[field] + ': ' + lookName(field, was) + ' → ' + lookName(field, now), detail: null });
      }
    });
    var wallpaperBefore = appearanceOf(base).wallpaper || {};
    var wallpaperAfter = appearanceOf(draft).wallpaper || {};
    if (wallpaperBefore.source !== wallpaperAfter.source ||
        (wallpaperBefore.dimPercent ?? DEFAULT_WALLPAPER_DIM_PERCENT) !==
        (wallpaperAfter.dimPercent ?? DEFAULT_WALLPAPER_DIM_PERCENT)) {
      lines.push({
        title: wallpaperAfter.source ? 'Home wallpaper changed' : 'Home wallpaper removed',
        detail: wallpaperAfter.source || null
      });
    }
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
    if (scheduleText(base) !== scheduleText(draft)) {
      var winCount = scheduleOf(draft).length;
      lines.push({
        title: winCount > 0 ? 'Schedule updated (' + winCount + (winCount === 1 ? ' window)' : ' windows)') : 'Schedule cleared',
        detail: null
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

  function deadlines(status, now) {
    return { idleAt: now + status.remainingMs, capAt: now + status.capMs };
  }

  function timeState(limits, now) {
    var left = Math.max(0, limits.idleAt - now);
    var cap = limits.capAt - now <= CAP_WARNING_MS;
    var idle = !cap && left <= IDLE_WARNING_MS && limits.idleAt + 1000 < limits.capAt;
    return { ended: left === 0, idleWarning: idle, capWarning: cap, leftMs: left };
  }

  function clockText(ms) {
    var seconds = Math.ceil(ms / 1000);
    var rest = seconds % 60;
    return Math.floor(seconds / 60) + ':' + (rest < 10 ? '0' : '') + rest;
  }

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
        // Keep normalized raw string while typing.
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
    CANONICAL_VERSION: CANONICAL_VERSION,
    LABEL_LENGTH: LABEL_LENGTH,
    LABEL_COUNT: LABEL_COUNT,
    HEADER_TITLE_LENGTH: HEADER_TITLE_LENGTH,
    HEADER_SUBTITLE_LENGTH: HEADER_SUBTITLE_LENGTH,
    MAX_SECTIONS: MAX_SECTIONS,
    SECTION_TITLE_LENGTH: SECTION_TITLE_LENGTH,
    MAX_THUMBNAILS: MAX_THUMBNAILS,
    MAX_SCHEDULE_WINDOWS: MAX_SCHEDULE_WINDOWS,
    SCHEDULE_DAYS: SCHEDULE_DAYS,
    NAMES: NAMES,
    STYLE_NAMES: STYLE_NAMES,
    TILE_RADIUS_SPECS: TILE_RADIUS_SPECS,
    TILE_SHADOW_SPECS: TILE_SHADOW_SPECS,
    IDLE_MINUTES: IDLE_MINUTES,
    SYNC_INTERVALS: SYNC_INTERVALS,
    REST_DISPLAYS: REST_DISPLAYS,
    look: look,
    lookName: lookName,
    THEME_DEFAULT: THEME_DEFAULT,
    DEFAULT_WALLPAPER_DIM_PERCENT: DEFAULT_WALLPAPER_DIM_PERCENT,
    effectiveStyle: effectiveStyle,
    setLook: setLook,
    restOf: restOf,
    setRest: setRest,
    restDisplay: restDisplay,
    timerLabel: timerLabel,
    themeVariables: themeVariables,
    copy: copy,
    trimLabel: trimLabel,
    checkLabel: checkLabel,
    checkHeaderTitle: checkHeaderTitle,
    checkHeaderSubtitle: checkHeaderSubtitle,
    headerOf: headerOf,
    setHeader: setHeader,
    toggleVisibility: toggleVisibility,
    reorderVisible: reorderVisible,
    isPackageTarget: isPackageTarget,
    isValidTarget: isValidTarget,
    isValidSectionId: isValidSectionId,
    checkSectionTitle: checkSectionTitle,
    isValidStartFocus: isValidStartFocus,
    parseThumbnailSource: parseThumbnailSource,
    isValidBackground: isValidBackground,
    parseScheduleTime: parseScheduleTime,
    hasScheduleOverlap: hasScheduleOverlap,
    newAppsOf: newAppsOf,
    isDefaultNewApps: isDefaultNewApps,
    defaultHidden: defaultHidden,
    isExplicitlyHidden: isExplicitlyHidden,
    isNewByPolicy: isNewByPolicy,
    isVisible: isVisible,
    visibleEntries: visibleEntries,
    offHomeEntries: offHomeEntries,
    effectiveItem: effectiveItem,
    displayName: displayName,
    boards: boards,
    resolveKeys: resolveKeys,
    unavailableCount: unavailableCount,
    toggle: toggle,
    moveTo: moveTo,
    rename: rename,
    setItemThumbnail: setItemThumbnail,
    setItemShowLabel: setItemShowLabel,
    addSection: addSection,
    removeSection: removeSection,
    setStartFocus: setStartFocus,
    scheduleOf: scheduleOf,
    saveScheduleWindow: saveScheduleWindow,
    removeScheduleWindow: removeScheduleWindow,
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
