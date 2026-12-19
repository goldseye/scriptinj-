#!/usr/bin/env node
// Keep the embedded anti-ban block in every preset equal to the canonical file.
// Usage: node scripts/check-antiban.js [--check] [--sync]
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const CANONICAL = path.join(ROOT, 'src', 'main', 'assets', 'antiban.js');
const PRESETS = path.join(ROOT, 'src', 'main', 'assets', 'presets');
const START = '// GE-ANTIBAN-START';
const END = '// GE-ANTIBAN-END';
const REQUIRED_PRESETS = [
  'AnimalCompany.js', 'Capuchin.js', 'LethalApe.js', 'MBG.js',
  'MonkRot.js', 'ScaryBaboon.js', 'UG.js', 'Wardraft.js',
  'Yeeps.js', 'dump-hooks.js', 'gilla.js', 'goldeneyes.js',
  'gtagmenu.js', 'menu.js', 'tomahawk.js', 'unban.js'
];

function rel(p) {
  return path.relative(ROOT, p).split(path.sep).join('/');
}

function readText(p) {
  // Line endings are not drift; compare and sync with LF block text.
  return fs.readFileSync(p, 'utf8').replace(/\r\n/g, '\n');
}

function count(text, needle) {
  let n = 0, at = 0;
  for (;;) {
    const i = text.indexOf(needle, at);
    if (i < 0) return n;
    n++;
    at = i + needle.length;
  }
}

function blockIn(text) {
  const starts = count(text, START), ends = count(text, END);
  if (starts !== 1 || ends !== 1) {
    const bad = starts === 0 || ends === 0
      ? 'missing anti-ban block markers'
      : 'duplicate anti-ban markers (start=' + starts + ', end=' + ends + ')';
    return { error: bad };
  }
  const s = text.indexOf(START), e = text.indexOf(END);
  if (e < s) return { error: 'GE-ANTIBAN-END comes before GE-ANTIBAN-START' };
  return { s, e: e + END.length, block: text.slice(s, e + END.length) };
}

function firstDiff(a, b) {
  const al = a.split('\n'), bl = b.split('\n');
  const max = Math.max(al.length, bl.length);
  for (let i = 0; i < max; i++) {
    if (al[i] !== bl[i]) {
      return 'block line ' + (i + 1) + ' differs\n    expected: ' + JSON.stringify(al[i] === undefined ? '<missing>' : al[i]) +
             '\n    found:    ' + JSON.stringify(bl[i] === undefined ? '<missing>' : bl[i]);
    }
  }
  return 'block differs';
}

function main() {
  const args = process.argv.slice(2);
  let sync = false;
  for (const a of args) {
    if (a === '--sync') sync = true;
    else if (a === '--check') sync = false;
    else if (a === '--help' || a === '-h') {
      console.log('usage: node scripts/check-antiban.js [--check] [--sync]');
      console.log('  --check  verify every preset matches src/main/assets/antiban.js (default)');
      console.log('  --sync   replace drifted embedded blocks with the canonical block');
      return 0;
    } else {
      console.error('unknown argument: ' + a);
      return 2;
    }
  }

  let canonical;
  try {
    const found = blockIn(readText(CANONICAL));
    if (found.error) throw new Error(found.error);
    canonical = found.block;
  } catch (e) {
    console.error('anti-ban check failed: ' + rel(CANONICAL) + ': ' + e.message);
    return 1;
  }

  const names = fs.readdirSync(PRESETS).filter((n) => n.endsWith('.js')).sort();
  const missing = REQUIRED_PRESETS.filter((n) => !names.includes(n));
  if (missing.length) {
    console.error('anti-ban check failed: missing preset(s): ' + missing.join(', '));
    return 1;
  }

  const failures = [];
  let driftCount = 0;
  let fixed = 0;
  for (const name of names) {
    const file = path.join(PRESETS, name);
    const raw = fs.readFileSync(file, 'utf8');
    const found = blockIn(raw.replace(/\r\n/g, '\n'));
    if (found.error) {
      failures.push(rel(file) + ': ' + found.error);
      continue;
    }
    if (found.block === canonical) continue;
    if (!sync) {
      driftCount++;
      failures.push(rel(file) + ': ' + firstDiff(canonical, found.block));
      continue;
    }
    // Keep the preset's own line endings when syncing a drifted block.
    const eol = raw.includes('\r\n') ? '\r\n' : '\n';
    const block = eol === '\r\n' ? canonical.replace(/\n/g, '\r\n') : canonical;
    const rs = raw.indexOf(START), re = raw.indexOf(END);
    const next = raw.slice(0, rs) + block + raw.slice(re + END.length);
    const check = blockIn(next.replace(/\r\n/g, '\n'));
    if (check.error || check.block !== canonical) {
      failures.push(rel(file) + ': could not sync block');
      continue;
    }
    fs.writeFileSync(file, next);
    fixed++;
    console.log('synced ' + rel(file));
  }

  if (failures.length) {
    for (const f of failures) console.error(f);
    console.error('anti-ban check failed: ' + failures.length + ' of ' + names.length + ' preset(s) need attention' +
                  (!sync && driftCount ? ' (run --sync for drifted blocks)' : ''));
    return 1;
  }

  console.log('anti-ban check passed: ' + names.length + ' presets match ' + rel(CANONICAL) +
              (fixed ? ' (' + fixed + ' synced)' : ''));
  return 0;
}

process.exitCode = main();
