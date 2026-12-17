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

test('the change list covers what only a profile file can change', () => {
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
    'Screen rest changed',
    'Saved entries for apps that are not installed changed',
  ]);
  assert.equal(Model.changeCount(0), 'No changes yet');
  assert.equal(Model.changeCount(1), '1 change');
  assert.equal(Model.changeCount(3), '3 changes');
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
