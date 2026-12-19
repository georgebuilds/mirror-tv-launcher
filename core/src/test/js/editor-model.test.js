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
    ['theme', 'colorMode', 'layout', 'railPosition', 'panelPlacement'].map((field) => Model.look({}, field)),
    ['lumen', 'dark', 'grid', 'left', 'top'],
  );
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
    const profile = { version: 4, order: [], newApps: { tv: tvVis, standard: stdVis, position } };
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
  version: 3,
  order: [movies.id, 'gone/.One', series.id, kids.id, hdmi.id, music.id, weather.id],
  hidden: [],
  theme: 'lumen',
  colorMode: 'dark',
  layout: 'grid',
  railPosition: 'left',
  panels: [],
};
const names = (draft) => Model.visibleEntries(draft, entries).map((entry) => Model.displayName(draft, entry));

test('standard apps are off Home until added, and hidden items keep their slots when others move', () => {
  assert.deepEqual(names(base), ['Movies', 'Series', 'Kids', 'HDMI 1', 'Music']);
  assert.deepEqual(Model.offHomeEntries(base, entries), [weather]);
  const added = Model.toggle(base, weather);
  assert.deepEqual(added.shown, [weather.id]);
  assert.deepEqual(names(added).slice(-1), ['Weather']);
  assert.equal(Model.toggle(added, weather).shown, undefined);

  const hidden = Model.toggle(base, series);
  const moved = Model.moveTo(hidden, entries, hdmi.id, 0);
  assert.deepEqual(names(moved), ['HDMI 1', 'Movies', 'Kids', 'Music']);
  assert.equal(moved.order[1], 'gone/.One');
  assert.equal(moved.order[2], series.id);
  assert.equal(Model.moveTo(base, entries, weather.id, 0), base);
  assert.deepEqual(names(Model.moveTo(base, entries, movies.id, 99)).slice(-1), ['Movies']);
  assert.deepEqual(names(Model.moveTo(base, entries, music.id, -5))[0], 'Music');
  assert.equal(Model.unavailableCount(base, entries), 1);
});

test('rename removes the custom name when it is empty or the TV name, and limits how many there are', () => {
  const renamed = Model.rename(base, hdmi, '  Game console ').draft;
  assert.deepEqual(renamed.labels, { [hdmi.id]: 'Game console' });
  assert.equal(Model.displayName(renamed, hdmi), 'Game console');
  assert.equal(Model.rename(renamed, hdmi, '').draft.labels, undefined);
  assert.equal(Model.rename(renamed, hdmi, 'HDMI 1').draft.labels, undefined);
  assert.equal(Model.rename(base, hdmi, 'HDMI 1').draft, base);
  assert.deepEqual(Model.rename(base, hdmi, 'x'.repeat(33)), { error: 'long' });
  assert.deepEqual(Model.rename(base, hdmi, 'a‍b'), { error: 'char' });

  const full = { ...base, labels: {} };
  for (let i = 0; i < Model.LABEL_COUNT; i++) full.labels['gone/.L' + i] = 'Old';
  assert.deepEqual(Model.rename(full, hdmi, 'Console'), { error: 'count' });
  full.labels[hdmi.id] = full.labels['gone/.L0'];
  delete full.labels['gone/.L0'];
  assert.equal(Model.rename(full, hdmi, 'Console').draft.labels[hdmi.id], 'Console');

  assert.equal(Model.duplicateName(base, entries, hdmi.id, ' music '), 'Music');
  assert.equal(Model.duplicateName(base, entries, music.id, 'Music'), null);
});

test('boards hold one TV page each', () => {
  const pages = Model.boards(base, entries, 2);
  assert.deepEqual(pages.map((page) => page.title), ['First screen', 'Page 2', 'Page 3']);
  assert.deepEqual(pages[2].items.map((item) => item.position), [5]);
  assert.deepEqual(Model.boards({ ...base, hidden: entries.map((entry) => entry.id) }, entries, 6), []);
});

test('the change list reads one deliberate move as one line', () => {
  assert.deepEqual(Model.changes(base, base, entries), []);
  let draft = Model.rename(base, hdmi, 'Game console').draft;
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
  let draft = Model.toggle(base, series);
  draft = Model.toggle(draft, weather);
  draft = Model.moveTo(draft, entries, music.id, 0);
  assert.deepEqual(Model.changes(base, draft, entries), [
    { title: 'Moved: Music to position 1', detail: 'Was 5.' },
    { title: 'Hidden: Series', detail: 'Still installed and in All apps.' },
    { title: 'Added to Home: Weather', detail: 'Position 5.' },
  ]);
});

test('the change list covers look, rest and what only a profile file can change', () => {
  const draft = {
    ...base,
    order: base.order.filter((id) => id !== 'gone/.One'),
    theme: 'glade',
    colorMode: 'light',
    layout: 'list',
    railPosition: 'right',
    panelPlacement: 'rail',
    panels: [{ id: 'p' }],
    ambient: { idleMinutes: 5 },
  };
  assert.deepEqual(Model.changes(base, draft, entries).map((line) => line.title), [
    'Theme: Lumen → Glade',
    'Mode: Dark → Light',
    'Layout: Grid → List',
    'Rail side: Left → Right',
    'Panel position: Top → In rail',
    'Panels changed',
    'Start after: Off → 5 min',
    'Saved entries for apps that are not installed changed',
  ]);
  assert.equal(Model.changeCount(0), 'No changes yet');
  assert.equal(Model.changeCount(1), '1 change');
  assert.equal(Model.changeCount(3), '3 changes');
});

test('a look choice is written the way the TV writes a profile', () => {
  assert.deepEqual(Model.setLook(base, 'theme', 'hearth'), { ...base, theme: 'hearth' });
  assert.equal(base.theme, 'lumen', 'the draft it was made from stays');
  const inRail = Model.setLook(base, 'panelPlacement', 'rail');
  assert.equal(inRail.panelPlacement, 'rail');
  const onTop = Model.setLook(inRail, 'panelPlacement', 'top');
  assert.equal(JSON.stringify(onTop), JSON.stringify(base), 'the TV leaves out a top placement');
});

test('screen rest keeps the settings that are not changed and leaves the defaults out', () => {
  const timed = Model.setRest(base, { idleMinutes: 10 });
  assert.deepEqual(timed.ambient, { idleMinutes: 10, showClock: true, showPanels: true });
  const dimmed = Model.setRest(timed, { showClock: true, showPanels: false });
  assert.deepEqual(dimmed.ambient, { idleMinutes: 10, showClock: true, showPanels: false });
  assert.equal(Model.setRest(timed, { idleMinutes: 0 }).ambient, undefined);
  assert.deepEqual(Model.setRest(dimmed, { idleMinutes: 0 }).ambient, { idleMinutes: 0, showClock: true, showPanels: false });
  assert.deepEqual(Model.restOf({ ambient: { showClock: false } }), { idleMinutes: 0, showClock: false, showPanels: true });

  assert.deepEqual(Model.changes(base, dimmed, entries), [
    { title: 'Start after: Off → 10 min', detail: 'Screen rest.' },
    { title: 'While resting, show: Clock & panels → Clock only', detail: 'Screen rest.' },
  ]);
  const fromFile = { ...base, ambient: { idleMinutes: 0, showClock: false, showPanels: true } };
  assert.deepEqual(Model.changes(fromFile, Model.setRest(fromFile, { showPanels: false }), entries), [
    { title: 'While resting, show: Panels only → Blackout', detail: 'Screen rest.' },
  ]);
  // Spelling out the defaults is not a change.
  assert.deepEqual(Model.changes(base, { ...base, ambient: { idleMinutes: 0 }, panelPlacement: 'top' }, entries), []);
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
  // Close to the cap the window cannot be extended, so only the cap warning shows.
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

test('a saved copy opens as a draft that Review can send', () => {
  const draft = Model.setLook(Model.rename(Model.toggle(base, movies), hdmi, 'Console').draft, 'theme', 'hearth');
  const opened = open(JSON.stringify(draft, null, 2) + '\n');
  assert.deepEqual(opened, { draft });
  assert.deepEqual(open(base), { draft: base });
  assert.deepEqual(Model.changes(base, open(base).draft, entries), []);
});

test('a saved copy takes the order the TV would merge it into', () => {
  const copy = { version: 3, order: [music.id, movies.id, 'gone/.Two'] };
  const { draft } = open(copy);
  // As ProfileImport.mergeOrder does: the copy's items, then the installed items it leaves out in the
  // TV's order, take the TV's slots for them. An entry that only the TV names keeps its slot.
  assert.deepEqual(draft.order, [
    music.id, 'gone/.One', movies.id, 'gone/.Two', series.id, kids.id, hdmi.id, weather.id,
  ]);
});

test('fields that a saved copy leaves out take the TV defaults', () => {
  const full = Model.setRest(
    Model.setLook(Model.setLook(base, 'theme', 'glade'), 'railPosition', 'right'),
    { idleMinutes: 10 },
  );
  const { draft } = open({ version: 3, order: full.order }, full);
  assert.deepEqual(Model.changes(full, draft, entries).map((line) => line.title), [
    'Theme: Glade → Lumen',
    'Rail side: Right → Left',
    'Start after: 10 min → Off',
  ]);
});

test('a saved copy trims names and drops empty lists', () => {
  const { draft } = open({ version: 3, order: base.order, shown: [], labels: { [hdmi.id]: '  Console  ' } });
  assert.deepEqual(draft.labels, { [hdmi.id]: 'Console' });
  assert.ok(!('shown' in draft));
  assert.ok(!('labels' in open({ version: 3, order: base.order, labels: {} }).draft));
});

test('panels that differ only in the order of their fields are the same panels', () => {
  const panel = { id: 'office', title: 'Office', template: 'chips', source: 'http://192.168.1.2/c', refreshSeconds: 60 };
  const from = { ...base, panels: [panel] };
  const reordered = Object.fromEntries(Object.entries(panel).reverse());
  assert.deepEqual(Model.changes(from, open({ ...from, panels: [reordered] }, from).draft, entries), []);
  assert.deepEqual(
    Model.changes(from, open({ ...from, panels: [{ ...panel, title: 'Den' }] }, from).draft, entries),
    [{ title: 'Panels changed', detail: null }],
  );
});

test('older profile formats are left to the TV', () => {
  for (const copy of [
    { version: 1, order: [] },
    { version: 2, order: [], theme: 'lumen' },
    { version: 3, order: [], theme: 'spruce-night' },
    { version: 3, order: [], theme: 'warm-paper' },
  ]) {
    assert.deepEqual(open(copy), { error: 'old' }, JSON.stringify(copy));
  }
});

test('a file that is not a profile does not open', () => {
  const ok = { version: 3, order: [] };
  const labels = Object.fromEntries(Array.from({ length: 257 }, (_, index) => ['tv.a' + index + '/.Main', 'A']));
  const bad = [
    'not json', '', 'null', '[]', '"version"', '{"version":3,"order":[]} trailing',
    { order: [] }, { version: '3', order: [] }, { version: 5, order: [] }, { version: 3 },
    { ...ok, extra: true },
    { ...ok, order: ['pkg:tv.Movies'] },
    { ...ok, newApps: { tv: 'hide' } },
    { ...ok, $schema: 'https://example.com/s.json' },
    { ...ok, meta: { name: 'home' } },
    { ...ok, devices: [] },
    { version: 4, order: ['pkg:'] },
    { version: 4, order: ['pkg:com..bad'] },
    { version: 4, order: ['pkg:1bad'] },
    { version: 4, order: [], hidden: ['pkg:tv.Movies'], shown: ['tv.Movies/.Main'] },
    { version: 4, order: [], shown: ['input:hdmi/1'] },
    { version: 4, order: [], labels: { 'pkg:1bad': 'Bad' } },
    { version: 4, order: [], newApps: null },
    { version: 4, order: [], newApps: { tv: 'always' } },
    { version: 4, order: [], newApps: { extra: 'show' } },
    { version: 4, order: [], token: 'secret' },
    { version: 4, order: [], $schema: 'http://example.com/s.json' },
    { version: 4, order: [], meta: { source: 'https://user:pass@example.com/r' } },
    { version: 4, order: [], devices: [{ id: 'Bad_Id', match: { tvName: 'office' }, set: {} }] },
    { version: 4, order: [], devices: [{ id: 'office', match: {}, set: {} }] },
    { ...ok, order: 'a' }, { ...ok, order: [1] }, { ...ok, order: ['a', 'a'] },
    { ...ok, hidden: {} }, { ...ok, shown: [null] }, { ...ok, hidden: ['a'], shown: ['a'] },
    { ...ok, labels: [] }, { ...ok, labels: { a: 1 } }, { ...ok, labels: { a: ' ' } },
    { ...ok, labels: { a: 'x'.repeat(33) } }, { ...ok, labels: { a: 'two\nlines' } }, { ...ok, labels },
    { ...ok, theme: 'neon' }, { ...ok, theme: 'constructor' }, { ...ok, colorMode: 1 }, { ...ok, layout: null },
    { ...ok, panels: {} }, { ...ok, panels: [null] }, { ...ok, panels: [{ id: 'a' }] },
    { ...ok, ambient: [] }, { ...ok, ambient: { idleMinutes: 7 } }, { ...ok, ambient: { showClock: 1 } },
    { ...ok, ambient: { dim: true } },
    JSON.stringify(ok) + ' '.repeat(512 * 1024),
  ];
  for (const copy of bad) {
    const text = typeof copy === 'string' ? copy : JSON.stringify(copy);
    assert.deepEqual(open(text), { error: 'format' }, text.slice(0, 80));
  }
});

test('v4 profiles resolve pkg: targets, apply newApps policy, and preserve key styles on edit', () => {
  const v4Base = {
    version: 4,
    order: ['pkg:tv.Movies', 'gone/.One', series.id, 'pkg:gone.app'],
    hidden: [],
    shown: ['pkg:tv.Movies', series.id],
    labels: { 'pkg:tv.Movies': 'Cinema' },
    newApps: { tv: 'hide', standard: 'hide', position: 'end' },
    theme: 'lumen',
    colorMode: 'dark',
    layout: 'grid',
    railPosition: 'left',
    panels: [],
  };
  assert.deepEqual(names(v4Base), ['Cinema', 'Series', 'HDMI 1']);
  assert.equal(Model.displayName(v4Base, movies, entries), 'Cinema');
  assert.equal(Model.isNewByPolicy(v4Base, kids, entries), true);
  assert.equal(Model.isNewByPolicy(v4Base, movies, entries), false);
  assert.equal(Model.isNewByPolicy(v4Base, weather, entries), false);
  assert.equal(Model.isNewByPolicy(v4Base, hdmi, entries), false);
  assert.equal(Model.unavailableCount(v4Base, entries), 2);

  // Promoting a policy-hidden TV app in v4 writes pkg: key; existing exact key stays exact; pkg: stays pkg:.
  const promotedKids = Model.toggle(v4Base, kids, entries);
  assert.equal(promotedKids.version, 4);
  assert.ok(promotedKids.shown.includes('pkg:tv.Kids'));
  assert.equal(Model.isNewByPolicy(promotedKids, kids, entries), false);

  const moved = Model.moveTo(promotedKids, entries, series.id, 0);
  assert.equal(moved.order[0], series.id);
  assert.equal(moved.order[2], 'pkg:tv.Movies');
  assert.equal(moved.order[1], 'gone/.One');
  assert.equal(moved.order[3], 'pkg:gone.app');

  const renamedMovies = Model.rename(v4Base, movies, 'Films', entries).draft;
  assert.deepEqual(renamedMovies.labels, { 'pkg:tv.Movies': 'Films' });
  const clearedMovies = Model.rename(renamedMovies, movies, '', entries).draft;
  assert.equal(clearedMovies.labels, undefined);

  const renamedKids = Model.rename(v4Base, kids, 'Cartoons', entries).draft;
  assert.equal(renamedKids.labels['pkg:tv.Kids'], 'Cartoons');

  // Opening a v4 copy with pkg: + newApps + position: start merges cleanly and reports policy diffs.
  const v4Copy = {
    version: 4,
    order: ['pkg:tv.Movies'],
    shown: ['pkg:tv.Movies'],
    newApps: { tv: 'hide', position: 'start' },
  };
  const opened = open(v4Copy, base);
  assert.equal(opened.draft.version, 4);
  assert.deepEqual(opened.draft.newApps, { tv: 'hide', position: 'start' });
  assert.ok(opened.draft.order.includes('pkg:tv.Movies'));
  assert.ok(!opened.draft.order.includes(movies.id));
  const diffTitles = Model.changes(base, opened.draft, entries).map((line) => line.title);
  assert.ok(diffTitles.includes('New TV apps: Show → Hide'), diffTitles.join('\n'));
  assert.ok(diffTitles.includes('New apps position: End → Start'), diffTitles.join('\n'));

  // A v4 file with only default newApps and no pkg:/fleet fields tidies back to version 3.
  const downgraded = open({ version: 4, order: base.order, newApps: { tv: 'show', standard: 'hide', position: 'end' } }, base);
  assert.equal(downgraded.draft.version, 3);
  assert.equal(downgraded.draft.newApps, undefined);

  // Fleet fields ($schema, meta, devices) are accepted and preserved intact in v4 copies.
  const fleet = {
    $schema: 'https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json',
    version: 4,
    meta: { name: 'household', revision: '2026-12-18.1' },
    order: ['pkg:tv.Movies'],
    devices: [{ id: 'office', match: { tvName: 'office' }, set: { theme: 'hearth' } }],
  };
  const openedFleet = open(fleet, base);
  assert.equal(openedFleet.draft.version, 4);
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
    Model.parseSyncBlobUrl('  https://www.github.com/o/r.tv/blob/v1.0/home.json?plain=1  '),
    { kind: 'github', owner: 'o', repo: 'r.tv', ref: 'v1.0', path: 'home.json' },
  );
  assert.deepEqual(
    Model.parseSyncBlobUrl('https://gitlab.com/group/sub/proj/-/blob/main/tvs/office.json'),
    { kind: 'gitlab', baseUrl: 'https://gitlab.com', project: 'group/sub/proj', ref: 'main', path: 'tvs/office.json' },
  );
  assert.deepEqual(
    Model.parseSyncBlobUrl('https://git.example.com:8443/team/tv/-/blob/release/home.json'),
    { kind: 'gitlab', baseUrl: 'https://git.example.com:8443', project: 'team/tv', ref: 'release', path: 'home.json' },
  );

  // Rejects non-https, userinfo, non-blob, non-json, traversal, localhost, or invalid owners/refs.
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
  assert.equal(Model.isValidDeviceId('living-room-2'), true);
  assert.equal(Model.isValidDeviceId('Office'), false);
  assert.equal(Model.isValidDeviceId('2tv'), false);
  assert.equal(Model.isValidDeviceId(''), false);

  assert.equal(Model.syncIntervalLabel(0), 'Wake only');
  assert.equal(Model.syncIntervalLabel(15), '15 min');
  assert.deepEqual(Model.SYNC_INTERVALS, [0, 5, 15, 30, 60]);

  assert.equal(Model.isAllowedSyncHeaderName('X-Profile-Token'), true);
  assert.equal(Model.isAllowedSyncHeaderName('Host'), false);
  assert.equal(Model.isAllowedSyncHeaderName('If-None-Match'), false);
  assert.equal(Model.isAllowedSyncHeaderName('Bad Header'), false);

  assert.equal(Model.formatSyncProtection('hardware'), 'hardware keystore');
  assert.equal(Model.formatSyncProtection('software'), 'software keystore');
  assert.equal(Model.formatSyncProtection('unknown'), 'keystore');
  assert.equal(Model.formatSyncDate(Date.UTC(2026, 11, 18, 12, 0, 0)), 'Dec 18');
  assert.equal(Model.formatSyncDate(null), '');

  assert.equal(
    Model.syncCredentialScope({ kind: 'github', owner: 'GeorgeBuilds', repo: 'Home-Config' }),
    'github|api.github.com|georgebuilds/home-config',
  );
  assert.equal(
    Model.syncCredentialScope({ kind: 'gitlab', baseUrl: 'https://GITLAB.com/', project: 'group/proj' }),
    'gitlab|https://gitlab.com|group/proj',
  );
  assert.equal(
    Model.syncCredentialScope({ kind: 'http', url: 'https://Example.COM:8443/a/b.json?sig=1', auth: { type: 'header', name: 'X-Token' } }),
    'http|https://example.com:8443|header:x-token',
  );
});
