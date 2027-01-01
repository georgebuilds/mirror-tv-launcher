'use strict';
// Run with: node --test core/src/test/js/editor-model.test.js
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const Model = require('../../main/resources/mirror-editor/editor-model.js');

function rows(name) {
  const file = path.join(__dirname, '../resources/editor-parity', name);
  const result = fs.readFileSync(file, 'utf8').split('\n')
    .filter((line, index, all) => !line.startsWith('#') && !(index === all.length - 1 && line === ''))
    .map((line) => line.split('\t'));
  assert.ok(result.length > 0, name);
  return result;
}

const list = (value) => (value === '-' ? [] : value.split(','));
const unescape = (value) => value.replace(/\\u([0-9a-f]{4})/g, (_, hex) => String.fromCharCode(parseInt(hex, 16)));
const sorted = (value) => [...value].sort();

test('visibility toggle matches the table shared with Kotlin', () => {
  for (const row of rows('visibility.tsv')) {
    const [standard, hidden, shown, id, nextHidden, nextShown] = row;
    const next = Model.toggleVisibility(list(hidden), list(shown), id, standard === '1');
    assert.deepEqual(sorted(next.hidden), sorted(list(nextHidden)), row.join(' '));
    assert.deepEqual(sorted(next.shown), sorted(list(nextShown)), row.join(' '));
  }
});

test('reorder matches the table shared with Kotlin', () => {
  for (const [order, visible, expected] of rows('reorder.tsv')) {
    assert.deepEqual(Model.reorderVisible(list(order), list(visible)), list(expected), order + ' ' + visible);
  }
});

test('label rules match the table shared with Kotlin', () => {
  for (const row of rows('labels.tsv')) {
    const [typed, status, value] = row;
    assert.deepEqual(
      Model.checkLabel(unescape(typed)),
      { status, value: status === 'ok' ? unescape(value) : null },
      JSON.stringify(row),
    );
  }
});

test('look options and their order match the table shared with Kotlin', () => {
  const table = rows('look.tsv');
  const options = Object.entries(Model.NAMES)
    .flatMap(([field, names]) => Object.entries(names).map(([value, label]) => [field, value, label]));
  assert.deepEqual(options, table);
  assert.deepEqual(
    ['theme', 'colorMode', 'layout', 'railPosition', 'panelPlacement', 'font', 'tileRadius', 'tileShadow', 'tileLabels']
      .map((field) => Model.look({}, field)),
    ['lumen', 'dark', 'grid', 'left', 'top', 'theme-default', 'theme-default', 'theme-default', 'show'],
  );
});

test('tile styling and font table matches Kotlin', () => {
  const table = rows('tiles.tsv');
  const actual = [
    ...Object.entries(Model.STYLE_NAMES.font).map(([v, l]) => ['font', v, l, '0', '0']),
    ...Object.entries(Model.STYLE_NAMES.tileRadius).map(([v, l]) => [
      'radius', v, l, String(Model.TILE_RADIUS_SPECS[v][0]), String(Model.TILE_RADIUS_SPECS[v][1]),
    ]),
    ...Object.entries(Model.STYLE_NAMES.tileShadow).map(([v, l]) => [
      'shadow', v, l, String(Model.TILE_SHADOW_SPECS[v][0]), String(Model.TILE_SHADOW_SPECS[v][1]),
    ]),
  ];
  assert.deepEqual(actual, table);
});

test('sections validation matches Kotlin', () => {
  const declared = [{ id: 'watch', title: 'Watch', items: [] }, { id: 'inputs', title: 'Inputs', items: [] }];
  for (const [kind, raw, expected] of rows('sections.tsv')) {
    const val = unescape(raw);
    if (kind === 'id') assert.equal(Model.isValidSectionId(val), expected === '1', raw);
    else if (kind === 'title') assert.equal(Model.checkSectionTitle(val).status, expected, raw);
    else if (kind === 'startFocus') assert.equal(Model.isValidStartFocus(val, declared), expected === '1', raw);
  }
});

test('schedule time parsing and overlap detection match Kotlin', () => {
  for (const [kind, input, expected] of rows('schedule.tsv')) {
    if (kind === 'time') {
      assert.equal(Model.parseScheduleTime(input), Number(expected), input);
    } else if (kind === 'overlap') {
      const windows = input.split(';').map((spec, idx) => {
        const [daysPart, timesPart] = spec.split('@');
        const [from, to] = timesPart.split('-');
        const win = { id: 'w' + idx, from, to, set: { colorMode: 'dark' } };
        if (daysPart !== 'all') win.days = daysPart.split(',');
        return win;
      });
      assert.equal(Model.hasScheduleOverlap(windows), expected === '1', input);
    }
  }
});

test('thumbnail source and background validation match Kotlin', () => {
  for (const [kind, input, expected] of rows('items.tsv')) {
    if (kind === 'source') {
      assert.equal(Model.parseThumbnailSource(input) || 'invalid', expected, input);
    } else if (kind === 'bg') {
      assert.equal(Model.isValidBackground(input), expected === '1', input);
    }
  }
});

test('home header validation matches Kotlin', () => {
  for (const [kind, raw, status, expected] of rows('header.tsv')) {
    const val = unescape(raw);
    const res = kind === 'title' ? Model.checkHeaderTitle(val) : Model.checkHeaderSubtitle(val);
    assert.deepEqual(res, { status, value: expected === '-' ? null : unescape(expected) }, raw);
  }
  const updated = Model.setHeader(base, { title: 'Living Room', showSubtitle: false }).draft;
  assert.deepEqual(updated.home.header, { title: 'Living Room', showSubtitle: false });
  assert.deepEqual(Model.changes(base, updated, entries), [{ title: 'Home header changed', detail: null }]);
  const reset = Model.setHeader(updated, { title: '', showSubtitle: true }).draft;
  assert.equal(reset.home.header, undefined);
});

test('screen rest labels match the table shared with Kotlin', () => {
  const table = rows('rest.tsv');
  for (const [minutes, showClock, showPanels, timer, display] of table) {
    const rest = { idleMinutes: Number(minutes), showClock: showClock === '1', showPanels: showPanels === '1' };
    assert.equal(Model.timerLabel(rest.idleMinutes), timer, minutes);
    assert.equal(Model.REST_DISPLAYS[Model.restDisplay(rest)].label, display, minutes);
  }
  assert.deepEqual(Model.IDLE_MINUTES, table.map((row) => Number(row[0])));
});

test('package target validation matches the table shared with Kotlin', () => {
  for (const [raw, valid] of rows('pkg-targets.tsv')) {
    assert.equal(Model.isPackageTarget(unescape(raw)), valid === '1', raw);
  }
  assert.equal(Model.isPackageTarget('pkg:' + 'a'.repeat(251)), true);
  assert.equal(Model.isPackageTarget('pkg:' + 'a'.repeat(252)), false);
});

test('newApps policy truth table matches the table shared with Kotlin', () => {
  for (const [tvVis, stdVis, position, isDefault, tvHidden, stdHidden] of rows('new-apps.tsv')) {
    const profile = { version: 1, home: { order: [], newApps: { tv: tvVis, standard: stdVis, position } } };
    assert.deepEqual(Model.newAppsOf(profile), { tv: tvVis, standard: stdVis, position });
    assert.equal(Model.isDefaultNewApps(Model.newAppsOf(profile)), isDefault === '1');
    assert.equal(Model.defaultHidden(profile, { id: 'a/.A', kind: 'app' }), tvHidden === '1');
    assert.equal(Model.defaultHidden(profile, { id: 'b/.B', kind: 'standard' }), stdHidden === '1');
    assert.equal(Model.defaultHidden(profile, { id: 'input:hdmi/1', kind: 'input' }), false);
  }
});

const app = (name) => ({ id: 'tv.' + name.replace(/ /g, '') + '/.Main', name, tvName: name, kind: 'app', badge: null });
const movies = app('Movies');
const series = app('Series');
const kids = app('Kids');
const music = app('Music');
const weather = { ...app('Weather'), kind: 'standard' };
const hdmi = { id: 'input:hdmi/1', name: 'HDMI 1', tvName: 'HDMI 1', kind: 'input', badge: 'HDMI 1' };
const entries = [movies, series, kids, hdmi, music, weather];
const base = {
  version: 1,
  home: {
    order: [movies.id, 'gone/.One', series.id, kids.id, hdmi.id, music.id, weather.id],
  },
  appearance: {
    theme: 'lumen',
    colorMode: 'dark',
    layout: 'grid',
    railPosition: 'left',
  },
};
const names = (draft) => Model.visibleEntries(draft, entries).map((entry) => Model.displayName(draft, entry, entries));

test('standard apps are off Home until added, and hidden items keep their slots when others move', () => {
  assert.deepEqual(names(base), ['Movies', 'Series', 'Kids', 'HDMI 1', 'Music']);
  assert.deepEqual(Model.offHomeEntries(base, entries), [weather]);
  const added = Model.toggle(base, weather, entries);
  assert.deepEqual(added.home.shown, [weather.id]);
  assert.deepEqual(names(added).slice(-1), ['Weather']);
  assert.equal(Model.toggle(added, weather, entries).home.shown, undefined);

  const hidden = Model.toggle(base, series, entries);
  const moved = Model.moveTo(hidden, entries, hdmi.id, 0);
  assert.deepEqual(names(moved), ['HDMI 1', 'Movies', 'Kids', 'Music']);
  assert.equal(moved.home.order[1], 'gone/.One');
  assert.equal(moved.home.order[2], series.id);
  assert.equal(Model.moveTo(base, entries, weather.id, 0), base);
  assert.deepEqual(names(Model.moveTo(base, entries, movies.id, 99)).slice(-1), ['Movies']);
  assert.deepEqual(names(Model.moveTo(base, entries, music.id, -5))[0], 'Music');
  assert.equal(Model.unavailableCount(base, entries), 1);
});

test('rename, item thumbnail, and showLabel mutate items cleanly and enforce limits', () => {
  const renamed = Model.rename(base, hdmi, '  Game console ', entries).draft;
  assert.deepEqual(renamed.items, { [hdmi.id]: { label: 'Game console' } });
  assert.equal(Model.displayName(renamed, hdmi, entries), 'Game console');
  assert.equal(Model.rename(renamed, hdmi, '', entries).draft.items, undefined);
  assert.equal(Model.rename(renamed, hdmi, 'HDMI 1', entries).draft.items, undefined);
  assert.equal(Model.rename(base, hdmi, 'HDMI 1', entries).draft, base);
  assert.deepEqual(Model.rename(base, hdmi, 'x'.repeat(33), entries), { error: 'long' });
  assert.deepEqual(Model.rename(base, hdmi, 'a\u200db', entries), { error: 'char' });

  const withThumb = Model.setItemThumbnail(renamed, hdmi, { source: 'local:0123456789abcdef', fit: 'contain', background: '#141414' }, entries).draft;
  assert.deepEqual(withThumb.items[hdmi.id].thumbnail, { source: 'local:0123456789abcdef', fit: 'contain', background: '#141414' });
  const clearedThumb = Model.setItemThumbnail(withThumb, hdmi, null, entries).draft;
  assert.deepEqual(clearedThumb.items, { [hdmi.id]: { label: 'Game console' } });

  const hiddenLabel = Model.setItemShowLabel(base, movies, false, entries).draft;
  assert.equal(hiddenLabel.items[movies.id].showLabel, false);
  assert.equal(Model.setItemShowLabel(hiddenLabel, movies, null, entries).draft.items, undefined);

  const full = { ...base, items: {} };
  for (let i = 0; i < Model.LABEL_COUNT; i++) full.items['gone/.L' + i] = { label: 'Old' };
  assert.deepEqual(Model.rename(full, hdmi, 'Console', entries), { error: 'count' });
  full.items[hdmi.id] = full.items['gone/.L0'];
  delete full.items['gone/.L0'];
  assert.equal(Model.rename(full, hdmi, 'Console', entries).draft.items[hdmi.id].label, 'Console');

  assert.equal(Model.duplicateName(base, entries, hdmi.id, ' music '), 'Music');
  assert.equal(Model.duplicateName(base, entries, music.id, 'Music'), null);
});

test('boards hold one TV page each, including section paging and More bucket', () => {
  const pages = Model.boards(base, entries, 2);
  assert.deepEqual(pages.map((page) => page.title), ['First screen', 'Page 2', 'Page 3']);
  assert.deepEqual(pages[2].items.map((item) => item.position), [5]);
  assert.deepEqual(Model.boards({ ...base, home: { ...base.home, hidden: entries.map((e) => e.id) } }, entries, 6), []);

  const sectioned = {
    version: 1,
    home: {
      sections: [
        { id: 'watch', title: 'Watch', items: [movies.id, series.id, kids.id] },
        { id: 'inputs', title: 'Inputs', items: [hdmi.id] },
      ],
    },
  };
  const secPages = Model.boards(sectioned, entries, 2);
  assert.deepEqual(secPages.map((p) => p.title), ['Watch 1/2', 'Watch 2/2', 'Inputs', 'More']);
});

test('sections, startFocus, and schedule helpers update drafts cleanly', () => {
  const s1 = Model.addSection(base, 'Watch', entries);
  assert.equal(s1.sectionId, 'watch');
  assert.equal(s1.draft.home.order, undefined);
  assert.equal(s1.draft.home.sections.length, 1);

  const withFocus = Model.setStartFocus(s1.draft, 'section:watch');
  assert.equal(withFocus.home.startFocus, 'section:watch');

  const removed = Model.removeSection(withFocus, 'watch');
  assert.equal(removed.home.sections, undefined);
  assert.equal(removed.home.startFocus, undefined);

  const w1 = Model.saveScheduleWindow(base, { id: 'night', from: '21:00', to: '07:00', set: { theme: 'hearth', colorMode: 'dark' } });
  assert.equal(w1.draft.schedule.length, 1);
  const overlap = Model.saveScheduleWindow(w1.draft, { id: 'late', from: '22:00', to: '02:00', set: { colorMode: 'dark' } });
  assert.deepEqual(overlap, { error: 'overlap' });
  const cleared = Model.removeScheduleWindow(w1.draft, 'night');
  assert.equal(cleared.schedule, undefined);
});

test('the change list reads one deliberate move as one line', () => {
  assert.deepEqual(Model.changes(base, base, entries), []);
  let draft = Model.rename(base, hdmi, 'Game console', entries).draft;
  draft = Model.moveTo(draft, entries, hdmi.id, 0);
  assert.deepEqual(Model.changes(base, draft, entries), [
    { title: 'Renamed: HDMI 1 → Game console', detail: null },
    { title: 'Moved: Game console to position 1', detail: 'Was 4. Three apps shift down one.' },
  ]);
  assert.deepEqual(Model.changes(base, Model.moveTo(base, entries, movies.id, 1), entries), [
    { title: 'Moved: Movies to position 2', detail: 'Was 1. One app shifts up one.' },
  ]);
  assert.deepEqual(Model.changes(base, Model.moveTo(Model.moveTo(base, entries, hdmi.id, 0), entries, hdmi.id, 3), entries), []);
});

test('the change list covers hiding, adding and moves made together', () => {
  let draft = Model.toggle(base, series, entries);
  draft = Model.toggle(draft, weather, entries);
  draft = Model.moveTo(draft, entries, music.id, 0);
  assert.deepEqual(Model.changes(base, draft, entries), [
    { title: 'Moved: Music to position 1', detail: 'Was 5.' },
    { title: 'Hidden: Series', detail: 'Still installed and in All apps.' },
    { title: 'Added to Home: Weather', detail: 'Position 5.' },
  ]);
});

test('the change list covers look, tiles, font, rest, schedule, and panels', () => {
  const draft = {
    version: 1,
    home: { order: base.home.order.filter((id) => id !== 'gone/.One') },
    appearance: {
      theme: 'glade',
      colorMode: 'light',
      layout: 'list',
      railPosition: 'right',
      panelPlacement: 'rail',
      font: 'inter',
      tiles: { radius: 'soft', shadow: 'medium', showLabels: false },
    },
    panels: [{ id: 'p', title: 'Office' }],
    screenRest: { idleMinutes: 5 },
    schedule: [{ id: 'night', from: '21:00', to: '07:00', set: { colorMode: 'dark' } }],
  };
  assert.deepEqual(Model.changes(base, draft, entries).map((line) => line.title), [
    'Theme: Lumen → Glade',
    'Mode: Dark → Light',
    'Layout: Grid → List',
    'Rail side: Left → Right',
    'Panel position: Top → In rail',
    'Font: Theme default → Inter',
    'Tile corners: Theme default → Soft',
    'Tile shadow: Theme default → Medium',
    'Tile labels: Show → Hide',
    'Panels changed',
    'Start after: Off → 5 min',
    'Schedule updated (1 window)',
    'Saved entries for apps that are not installed changed',
  ]);
  assert.equal(Model.changeCount(0), 'No changes yet');
  assert.equal(Model.changeCount(1), '1 change');
  assert.equal(Model.changeCount(3), '3 changes');
});

test('a look choice is written in grouped appearance and omits defaults', () => {
  const hearth = Model.setLook(base, 'theme', 'hearth');
  assert.equal(hearth.appearance.theme, 'hearth');
  assert.equal(base.appearance.theme, 'lumen');
  const inRail = Model.setLook(base, 'panelPlacement', 'rail');
  assert.equal(inRail.appearance.panelPlacement, 'rail');
  const onTop = Model.setLook(inRail, 'panelPlacement', 'top');
  assert.equal(JSON.stringify(onTop), JSON.stringify(base));

  const styled = Model.setLook(Model.setLook(base, 'tileShadow', 'deep'), 'font', 'atkinson');
  assert.equal(styled.appearance.font, 'atkinson');
  assert.equal(styled.appearance.tiles.shadow, 'deep');
  const explicit = Model.setLook(Model.setLook(Model.setLook(styled, 'tileShadow', 'none'), 'font', 'system'), 'tileRadius', 'rounded');
  assert.deepEqual(explicit.appearance, { ...base.appearance, font: 'system', tiles: { shadow: 'none', radius: 'rounded' } });
  const reset = Model.setLook(Model.setLook(styled, 'tileShadow', Model.THEME_DEFAULT), 'font', Model.THEME_DEFAULT);
  assert.equal(JSON.stringify(reset), JSON.stringify(base));
});

test('screen rest keeps the settings that are not changed and leaves defaults out', () => {
  const timed = Model.setRest(base, { idleMinutes: 10 });
  assert.deepEqual(timed.screenRest, { idleMinutes: 10, showClock: true, showPanels: true });
  const dimmed = Model.setRest(timed, { showClock: true, showPanels: false });
  assert.deepEqual(dimmed.screenRest, { idleMinutes: 10, showClock: true, showPanels: false });
  assert.equal(Model.setRest(timed, { idleMinutes: 0 }).screenRest, undefined);
  assert.deepEqual(Model.setRest(dimmed, { idleMinutes: 0 }).screenRest, { idleMinutes: 0, showClock: true, showPanels: false });
  assert.deepEqual(Model.restOf({ screenRest: { showClock: false } }), { idleMinutes: 0, showClock: false, showPanels: true });

  assert.deepEqual(Model.changes(base, dimmed, entries), [
    { title: 'Start after: Off → 10 min', detail: 'Screen rest.' },
    { title: 'While resting, show: Clock & panels → Clock only', detail: 'Screen rest.' },
  ]);
  const fromFile = { ...base, screenRest: { idleMinutes: 0, showClock: false, showPanels: true } };
  assert.deepEqual(Model.changes(fromFile, Model.setRest(fromFile, { showPanels: false }), entries), [
    { title: 'While resting, show: Panels only → Blackout', detail: 'Screen rest.' },
  ]);
  assert.deepEqual(Model.changes(base, { ...base, screenRest: { idleMinutes: 0 }, appearance: { ...base.appearance, panelPlacement: 'top' } }, entries), []);
});

test('light palettes put button text on the deeper accent', () => {
  const palette = { isDark: false, ring: '#ring', accentDeep: '#deep', bg: '#bg', accentText: '#on' };
  assert.equal(Model.themeVariables(palette)['--btn'], '#deep');
  assert.equal(Model.themeVariables({ ...palette, isDark: true })['--btn'], '#ring');
  assert.equal(Model.themeVariables(palette)['--accent-text'], '#on');
  assert.equal(Model.themeVariables(palette)['--bg'], '#bg');
});

test('tiles use initials', () => {
  assert.equal(Model.initials('Movies'), 'Mo');
  assert.equal(Model.initials('Kids Videos'), 'KV');
  assert.equal(Model.initials('hdmi 1'), 'H1');
  assert.equal(Model.initials('😀x'), '😀x');
  assert.equal(Model.initials(''), '');
});

test('warnings follow the time the TV last reported', () => {
  const limits = Model.deadlines({ remainingMs: 300000, capMs: 1200000 }, 1000);
  assert.deepEqual(limits, { idleAt: 301000, capAt: 1201000 });
  assert.deepEqual(Model.timeState(limits, 1000), { ended: false, idleWarning: false, capWarning: false, leftMs: 300000 });
  assert.equal(Model.timeState(limits, 241000).idleWarning, true);
  assert.equal(Model.timeState(limits, 301000).ended, true);
  const capped = Model.deadlines({ remainingMs: 100000, capMs: 100000 }, 0);
  assert.deepEqual(Model.timeState(capped, 50000), { ended: false, idleWarning: false, capWarning: true, leftMs: 50000 });
  assert.equal(Model.clockText(118000), '1:58');
  assert.equal(Model.clockText(60001), '1:01');
  assert.equal(Model.clockText(9000), '0:09');
  assert.equal(Model.keepaliveDelay(0, 5000), 15000);
  assert.equal(Model.keepaliveDelay(0, 25000), 0);
});

// Saved copies

const open = (copy, from = base) => Model.openCopy(typeof copy === 'string' ? copy : JSON.stringify(copy), from, entries);

test('card opacity keeps zero, omits the solid default and validates overlays', () => {
  assert.equal(Model.look(base, 'cardOpacityPercent'), 100);
  for (const value of [0, 60, 100]) {
    const opened = open({ version: 1, appearance: { cardOpacityPercent: value } });
    assert.equal(opened.error, undefined);
    assert.equal(Model.look(opened.draft, 'cardOpacityPercent'), value);
    const changed = Model.setLook(opened.draft, 'theme', 'hearth');
    assert.equal(Model.look(changed, 'cardOpacityPercent'), value);
  }
  for (const value of [-1, 101, 60.5, '60', null]) {
    const appearance = { cardOpacityPercent: value };
    assert.ok(open({ version: 1, appearance }).error);
    assert.ok(open({ version: 1, devices: [{ id: 'den', match: { tvName: 'den' }, set: { appearance } }] }).error);
  }
  const opaqueOverlay = { id: 'den', match: { tvName: 'den' }, set: { appearance: { cardOpacityPercent: 100 } } };
  const fleet = { version: 1, appearance: { cardOpacityPercent: 60 }, devices: [opaqueOverlay] };
  const openedFleet = open(fleet, fleet);
  assert.deepEqual(openedFleet.draft.devices, [opaqueOverlay]);
  const transparent = Model.setLook(base, 'cardOpacityPercent', 0);
  assert.deepEqual(Model.changes(base, transparent, entries), [{ title: 'Card opacity: 100% → 0%', detail: null }]);
  assert.equal(Model.setLook(transparent, 'cardOpacityPercent', 100).appearance.cardOpacityPercent, undefined);
});

test('wallpaper validation matches Kotlin and the editor preserves the field', () => {
  for (const [scope, raw, valid] of rows('wallpaper.tsv')) {
    const appearance = `"appearance":{"wallpaper":${raw}}`;
    const document = scope === 'base'
      ? `{"version":1,${appearance}}`
      : `{"version":1,"devices":[{"id":"den","match":{"tvName":"den"},"set":{${appearance}}}]}`;
    const opened = open(document);
    assert.equal(!opened.error, valid === '1', raw);
    if (valid === '1' && scope === 'base') {
      const changed = Model.setLook(opened.draft, 'theme', 'hearth');
      assert.deepEqual(changed.appearance.wallpaper, JSON.parse(raw));
    }
  }
});

test('raw appearance percentages require plain integer tokens', () => {
  for (const value of ['60', '60.0', '6e1', '6E+1']) {
    const appearance = String.raw`"appearance":{"\u0063ardOpacityPercent":${value}}`;
    const expectError = value === '60' ? undefined : 'format';
    assert.equal(open(`{"version":1,${appearance}}`).error, expectError);
    assert.equal(open(`{"version":1,"devices":[{"id":"den","match":{"tvName":"den"},"set":{${appearance}}}]}`).error, expectError);
  }
  assert.equal(open(String.raw`{"version":1,"appearance":{"wallpaper":{"source":"assets/pic.png","\u0064imPercent":6e1}}}`).error, 'format');
  const title = '"dimPercent": 6e1';
  const subtitle = '"cardOpacityPercent": 60.0';
  assert.deepEqual(open({ version: 1, home: { header: { title, subtitle } } }).draft.home.header, { title, subtitle });
});

test('a saved v1 copy opens as a draft that Review can send', () => {
  const draft = Model.setLook(Model.rename(Model.toggle(base, movies, entries), hdmi, 'Console', entries).draft, 'theme', 'hearth');
  const opened = open(JSON.stringify(draft, null, 2) + '\n');
  assert.deepEqual(opened, { draft });
  assert.deepEqual(open(base), { draft: base });
  assert.deepEqual(Model.changes(base, open(base).draft, entries), []);
});

test('a saved copy takes the order the TV would merge it into', () => {
  const copy = { version: 1, home: { order: [music.id, movies.id, 'gone/.Two'] } };
  const { draft } = open(copy);
  assert.deepEqual(draft.home.order, [
    music.id, 'gone/.One', movies.id, 'gone/.Two', series.id, kids.id, hdmi.id, weather.id,
  ]);
});

test('fields that a saved copy leaves out take the TV defaults', () => {
  const full = Model.setRest(
    Model.setLook(Model.setLook(base, 'theme', 'glade'), 'railPosition', 'right'),
    { idleMinutes: 10 },
  );
  const { draft } = open({ version: 1, home: { order: full.home.order } }, full);
  assert.deepEqual(Model.changes(full, draft, entries).map((line) => line.title), [
    'Theme: Glade → Lumen',
    'Rail side: Right → Left',
    'Start after: 10 min → Off',
  ]);
});

test('a saved copy trims names and drops empty lists', () => {
  const { draft } = open({ version: 1, home: { order: base.home.order, shown: [] }, items: { [hdmi.id]: { label: '  Console  ' } } });
  assert.deepEqual(draft.items, { [hdmi.id]: { label: 'Console' } });
  assert.ok(!('shown' in draft.home));
  assert.ok(!('items' in open({ version: 1, home: { order: base.home.order }, items: {} }).draft));
});

test('panels that differ only in field order are the same panels', () => {
  const panel = { id: 'office', title: 'Office', template: 'chips', source: 'http://192.168.1.2/c', refreshSeconds: 60 };
  const from = { ...base, panels: [panel] };
  const reordered = Object.fromEntries(Object.entries(panel).reverse());
  assert.deepEqual(Model.changes(from, open({ ...from, panels: [reordered] }, from).draft, entries), []);
  assert.deepEqual(
    Model.changes(from, open({ ...from, panels: [{ ...panel, title: 'Den' }] }, from).draft, entries),
    [{ title: 'Panels changed', detail: null }],
  );
});

test('pre-launch profile formats (v2/v3/v4 or flat v1) return old error', () => {
  for (const copy of [
    { version: 1, order: [] },
    { version: 2, order: [], theme: 'lumen' },
    { version: 3, order: [], theme: 'spruce-night' },
    { version: 4, order: [] },
  ]) {
    assert.deepEqual(open(copy), { error: 'old' }, JSON.stringify(copy));
  }
});

test('a file that is not a valid unified v1 profile does not open', () => {
  const ok = { version: 1 };
  const tooManyItems = Object.fromEntries(Array.from({ length: 257 }, (_, i) => ['tv.a' + i + '/.Main', { label: 'A' }]));
  const bad = [
    'not json', '', 'null', '[]', '"version"', '{"version":1} trailing',
    {}, { version: '1' }, { version: 5 },
    { ...ok, extra: true },
    { ...ok, home: { order: ['pkg:'] } },
    { ...ok, home: { order: ['pkg:com..bad'] } },
    { ...ok, home: { order: ['pkg:1bad'] } },
    { ...ok, home: { order: [], sections: [{ id: 'w', title: 'W', items: [] }] } },
    { ...ok, home: { hidden: ['pkg:tv.Movies'], shown: ['tv.Movies/.Main'] } },
    { ...ok, home: { shown: ['input:hdmi/1'] } },
    { ...ok, home: { startFocus: 'section:missing' } },
    { ...ok, items: { 'pkg:1bad': { label: 'Bad' } } },
    { ...ok, items: { [hdmi.id]: {} } },
    { ...ok, items: { [hdmi.id]: { thumbnail: 'https://cdn.example.com/a.webp' } } },
    { ...ok, items: { [hdmi.id]: { thumbnail: { source: 'assets/a.png', background: 'red' } } } },
    { ...ok, items: tooManyItems },
    { ...ok, home: { newApps: null } },
    { ...ok, home: { newApps: { tv: 'always' } } },
    { ...ok, token: 'secret' },
    { ...ok, $schema: 'http://example.com/s.json' },
    { ...ok, meta: { source: 'https://user:pass@example.com/r' } },
    { ...ok, devices: [{ id: 'Bad_Id', match: { tvName: 'office' }, set: {} }] },
    { ...ok, devices: [{ id: 'office', match: {}, set: {} }] },
    { ...ok, appearance: { theme: 'spruce-night' } },
    { ...ok, appearance: { font: 'comic' } },
    { ...ok, appearance: { tiles: { radius: 'huge' } } },
    { ...ok, appearance: { tiles: { shadow: 'heavy' } } },
    { ...ok, screenRest: { idleMinutes: 7 } },
    { ...ok, schedule: [{ id: 'a', from: '07:00', to: '07:00', set: { colorMode: 'light' } }] },
    { ...ok, schedule: [
      { id: 'a', from: '07:00', to: '12:00', set: { colorMode: 'light' } },
      { id: 'b', from: '11:00', to: '15:00', set: { colorMode: 'dark' } },
    ] },
    JSON.stringify(ok) + ' '.repeat(512 * 1024),
  ];
  for (const copy of bad) {
    const text = typeof copy === 'string' ? copy : JSON.stringify(copy);
    assert.deepEqual(open(text), { error: 'format' }, text.slice(0, 80));
  }
});

test('unified v1 resolves pkg: targets, newApps policy, and fleet overlays cleanly', () => {
  const v1Base = {
    version: 1,
    home: {
      order: ['pkg:tv.Movies', 'gone/.One', series.id, 'pkg:gone.app'],
      shown: ['pkg:tv.Movies', series.id],
      newApps: { tv: 'hide', standard: 'hide', position: 'end' },
    },
    items: { 'pkg:tv.Movies': { label: 'Cinema' } },
    appearance: { theme: 'lumen', colorMode: 'dark', layout: 'grid', railPosition: 'left' },
  };
  assert.deepEqual(names(v1Base), ['Cinema', 'Series', 'HDMI 1']);
  assert.equal(Model.displayName(v1Base, movies, entries), 'Cinema');
  assert.equal(Model.isNewByPolicy(v1Base, kids, entries), true);
  assert.equal(Model.isNewByPolicy(v1Base, movies, entries), false);
  assert.equal(Model.isNewByPolicy(v1Base, weather, entries), false);
  assert.equal(Model.isNewByPolicy(v1Base, hdmi, entries), false);
  assert.equal(Model.unavailableCount(v1Base, entries), 2);

  const promotedKids = Model.toggle(v1Base, kids, entries);
  assert.equal(promotedKids.version, 1);
  assert.ok(promotedKids.home.shown.includes('pkg:tv.Kids'));
  assert.equal(Model.isNewByPolicy(promotedKids, kids, entries), false);

  const moved = Model.moveTo(promotedKids, entries, series.id, 0);
  assert.equal(moved.home.order[0], series.id);
  assert.equal(moved.home.order[2], 'pkg:tv.Movies');
  assert.equal(moved.home.order[1], 'gone/.One');
  assert.equal(moved.home.order[3], 'pkg:gone.app');

  const renamedMovies = Model.rename(v1Base, movies, 'Films', entries).draft;
  assert.deepEqual(renamedMovies.items, { 'pkg:tv.Movies': { label: 'Films' } });
  const clearedMovies = Model.rename(renamedMovies, movies, '', entries).draft;
  assert.equal(clearedMovies.items, undefined);

  const renamedKids = Model.rename(v1Base, kids, 'Cartoons', entries).draft;
  assert.equal(renamedKids.items['pkg:tv.Kids'].label, 'Cartoons');

  const fleet = {
    $schema: 'https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json',
    version: 1,
    meta: { name: 'household', revision: '2026-12-19.1' },
    home: { order: ['pkg:tv.Movies'] },
    devices: [{ id: 'office', match: { tvName: 'office' }, set: { appearance: { theme: 'hearth' } } }],
  };
  const openedFleet = open(fleet, base);
  assert.equal(openedFleet.draft.version, 1);
  assert.equal(openedFleet.draft.$schema, fleet.$schema);
  assert.deepEqual(openedFleet.draft.meta, fleet.meta);
  assert.deepEqual(openedFleet.draft.devices, fleet.devices);
});

test('parses GitHub and GitLab blob URLs and validates Profile Sync fields', () => {
  assert.deepEqual(
    Model.parseSyncBlobUrl('https://github.com/georgebuilds/home-config/blob/main/tvs/office.json'),
    { kind: 'github', owner: 'georgebuilds', repo: 'home-config', ref: 'main', path: 'tvs/office.json' },
  );
  assert.deepEqual(
    Model.parseSyncBlobUrl('https://gitlab.com/group/sub/proj/-/blob/main/tvs/office.json'),
    { kind: 'gitlab', baseUrl: 'https://gitlab.com', project: 'group/sub/proj', ref: 'main', path: 'tvs/office.json' },
  );
  for (const bad of [
    '',
    'http://github.com/o/r/blob/main/home.json',
    'https://user@github.com/o/r/blob/main/home.json',
    'https://github.com/o/r/raw/main/home.json',
    'https://github.com/o/r/blob/main/home.txt',
    'https://github.com/o/r/blob/main/../home.json',
    'https://gitlab.com/onlyone/-/blob/main/home.json',
    'https://localhost/g/p/-/blob/main/home.json',
    'https://127.0.0.1/g/p/-/blob/main/home.json',
  ]) {
    assert.equal(Model.parseSyncBlobUrl(bad), null, bad);
  }
  assert.equal(Model.isValidDeviceId('office'), true);
  assert.equal(Model.isValidDeviceId('Office'), false);
  assert.equal(Model.syncIntervalLabel(0), 'Wake only');
  assert.equal(Model.syncIntervalLabel(15), '15 min');
  assert.equal(Model.isAllowedSyncHeaderName('X-Profile-Token'), true);
  assert.equal(Model.isAllowedSyncHeaderName('Host'), false);
  assert.equal(Model.formatSyncProtection('hardware'), 'hardware keystore');
  assert.equal(Model.formatSyncDate(Date.UTC(2026, 11, 18, 12, 0, 0)), 'Dec 18');
  assert.equal(
    Model.syncCredentialScope({ kind: 'github', owner: 'GeorgeBuilds', repo: 'Home-Config' }),
    'github|api.github.com|georgebuilds/home-config',
  );
});
