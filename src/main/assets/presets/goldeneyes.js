// ============================================================================
//  GOLDENEYES MENU v3.4  —  goldeneyes.js
//  Universal in-game menu for Unity IL2CPP games (Meta Quest).
//
//  This is the in-game half of the Goldeneyes game menu. It never uses the
//  Oculus headlock prop, so head tracking and hand tracking stay normal.
//  In Gorilla Tag it never moves the rig or camera transforms: flight becomes
//  body velocity along the right wrist (the gtagmenu.js WRIST FLY idea) and
//  orbit, teleports, flips and spin stay off. Long arms tries the game's own
//  arm length method (PlayerArms), then the real controller transform fields
//  with a LateUpdate hook (the gtagmenu.js method), then hand stretch.
//
//  Features: velocity flight (right hand / left hand / head direction),
//  orbit, teleport up / forward / through walls, noclip, long arms with a
//  length choice, pull players, backflip, frontflip, chaos spin, panic.
//  SPY tab: gameplay hook dump (clipboard + file), copyable reports, and a
//  money spy that hooks and calls currency methods, spies game action calls,
//  locks fields, writes saved currency keys and calls the game save hooks.
//
//  Controls: the menu open key (default A, set in the app) opens a world
//  panel. Look at a button and pull RT (or A when the open key is not A).
//  L-stick scrolls up, R-stick scrolls down. Both sticks at once = panic.
//  The app page writes .ge-menu.json into this game's files folder; this
//  script polls it and applies toggles, values, keybinds and one-shot
//  commands (teleport, flips, reset...).
//
//  The classes are discovered at runtime from the loaded game. No other
//  game's hooks or classes are used.
// ============================================================================

// GE-ANTIBAN-START
// Goldeneyes anti-ban layer.
//
// Runs before every script on top of the guard. It hooks IL2CPP ban, kick,
// moderation, report and anti-cheat verdict checks so they answer "clean" or
// "not banned". It only scans classes with anti-cheat, report or moderation
// names (plus late classes with unmistakable verdict names), so gameplay
// checks such as Valid, PlayFabId or color masks are never forced. It changes
// check answers only: it does not block player actions or mod kick, and it
// cannot overrule a ban decided by the game server.
(function () {
  'use strict';
  var old = globalThis.__GE_ANTIBAN;
  if (old && old.on) return;
  var A = {
    on: true, classes: 0, hooked: 0, hooks: [],
    seenPtr: new Set(), seenMethod: new Set(), seenClass: new Set(), seenImage: new Set(),
    fromHooked: false, tries: 0, logs: 0
  };
  globalThis.__GE_ANTIBAN = A;

  function log(m) {
    if (A.logs++ >= 30) return;
    try { send('[antiban] ' + m); } catch (e) {}
    try { console.log('[antiban] ' + m); } catch (e) {}
  }

  function gexp(n) {
    try {
      if (typeof Module.getGlobalExportByName === 'function') {
        var p = Module.getGlobalExportByName(n);
        if (p) return p;
      }
    } catch (e) {}
    try { return Module.findExportByName(null, n); } catch (e) { return null; }
  }

  function nf(n, r, a) {
    var p = gexp(n);
    return p ? new NativeFunction(p, r, a) : null;
  }

  function readC(p) {
    try { return p && !p.isNull() ? (p.readUtf8String() || '') : ''; } catch (e) { return ''; }
  }

  function getF() {
    var F = {
      domGet: nf('il2cpp_domain_get', 'pointer', []),
      domAsm: nf('il2cpp_domain_get_assemblies', 'pointer', ['pointer', 'pointer']),
      asmImg: nf('il2cpp_assembly_get_image', 'pointer', ['pointer']),
      imgCount: nf('il2cpp_image_get_class_count', 'uint32', ['pointer']),
      imgClass: nf('il2cpp_image_get_class', 'pointer', ['pointer', 'uint32']),
      clsName: nf('il2cpp_class_get_name', 'pointer', ['pointer']),
      kNs: nf('il2cpp_class_get_namespace', 'pointer', ['pointer']),
      meths: nf('il2cpp_class_get_methods', 'pointer', ['pointer', 'pointer']),
      mName: nf('il2cpp_method_get_name', 'pointer', ['pointer']),
      mRet: nf('il2cpp_method_get_return_type', 'pointer', ['pointer']),
      tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
      tName: nf('il2cpp_type_get_name', 'pointer', ['pointer']),
      fromName: gexp('il2cpp_class_from_name')
    };
    if (!F.domGet || !F.domAsm || !F.asmImg || !F.imgCount || !F.imgClass || !F.clsName || !F.meths || !F.mName || !F.mRet) return null;
    if (!F.tType && !F.tName) return null;
    return F;
  }

  // Word-aware class matching. Names are split at CamelCase and dots first,
  // so "NetDeadband" or "Bandwidth" never matches "ban".
  function classNorm(s) {
    return String(s || '')
      .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
      .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
      .replace(/[^A-Za-z0-9]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim()
      .toLowerCase();
  }
  // Classes that can hold ban, moderation, report or anti-cheat checks.
  // Gameplay classes (player, account, session, profile, client) are
  // deliberately not matched: forcing their checks breaks game state.
  var ANTI_WORDS = 'ban(?:s|ned|ning)?|moderat\\w*|suspend\\w*|block ?list|black ?list|penal\\w*|' +
    'anti ?cheat\\w*|cheat(?:s|ing|er)?|cheat ?detect\\w*|hack(?:s|ed|ing|er)?|fair ?play|tomahawk|' +
    'integrity|attest\\w*|tamper\\w*|anti ?root|root ?detect\\w*|root ?check\\w*|rooted|frida\\w*|' +
    'magisk|xposed|emulator\\w*|debugger\\w*|security|trust|safety|abuse|enforce\\w*|verdict\\w*|' +
    'restrict\\w*|report\\w*|kick\\w*|vote\\w*|sanction\\w*|punish\\w*|violation\\w*';
  var CLASS_RE = new RegExp('\\b(?:' + ANTI_WORDS + ')\\b', 'i');
  // Boot, backend, gate and watch classes are also scanned, but with
  // unmistakable verdict names only.
  var LATE_RE = new RegExp('\\b(?:' + ANTI_WORDS +
    '|backend\\w*|boot|login\\w*|gate|rule\\w*|watch\\w*|device ?check\\w*|environment ?check\\w*|client ?check\\w*|session ?check\\w*)\\b', 'i');
  // For names outside CLASS_RE: only unmistakable verdict names. Generic
  // names like Valid, Allowed, Ok or Failures belong to gameplay code and
  // must not be forced.
  var STRICT_QUAL = '(?:user|player|account|device|client|app|game|system|runtime|environment|integrity|security|active|recent|local|remote|server|bootloader|anti\\s*cheat|cheat|root|hack|debug|emulator)\\s+';
  var STRICT_NOUN = '(?:(?:any\\s+)?ban(?:s|ned)?|suspended|suspension|blocked|blacklist(?:ed)?|kicked|flagged|reported|' +
    'detected|detection|cheat(?:ing|er)|hack(?:ed|ing|er)|root(?:ed)?|root\\s+free|rootless|unrooted|frida(?:\\s+(?:detected|found|server|agent))?|' +
    'magisk|xposed|emulat(?:or|ed|ion)|debugger|debuggable|debugged|jailbreak(?:en|ed)?|bootloader\\s+unlocked|' +
    'tamper(?:ed|ing|\\s+detected)|inject(?:ed|ion)|hook(?:ed|ing)|patch(?:ed|ing)|modif(?:ied|ication)|' +
    'compromis(?:ed)|spoof(?:ed|ing)|sideloaded|cloned|exploit(?:ed)|malware|' +
    'integrity(?:\\s+(?:fail(?:ed)?|broken|violation))?|attest(?:ation)|untrusted|unsafe|excluded|denied|violation|' +
    'sanction(?:ed)|restricted|penal(?:ized|ised)|(?:security|safety|environment|device)\\s+check|' +
    'unhook(?:ed)|unpatch(?:ed)|untamper(?:ed))';
  var STRICT_RE = new RegExp(
    '^(?:(?:is|are|was|were|has|have|am|get|check|verify|validate|did|does|will|can)\\s+)?(?:(?:not|no|zero|un)\\s*)?' +
    '(?:' + STRICT_QUAL + '){0,2}' + STRICT_NOUN +
    '(?:\\s+(?:by|from|on|in|status|state|check|flag|device|found|detected|attached|permanent(?:ly)?|temporar(?:y|ily)|forever)){0,3}' +
    '(?:\\s+(?:by|from)\\s+[a-z]+)?$', 'i');
  var STRICT_COUNT_RE = new RegExp(
    '^(?:(?:is|are|was|were|has|have|am|get|check|verify|validate|count)\\s+)?(?:(?:not|no|zero)\\s*)?' +
    '(?:(?:[a-z]+\\s+){0,2}(?:bans?|strikes?|reports?|kicks?|suspensions?|violations?|detections?)(?:\\s+(?:count|total))?' +
    '|(?:[a-z]+\\s+){0,2}(?:errors?|warnings?|failures?|flags?|cheats?|roots?|hooks?)\\s+(?:count|total))$', 'i');

  function makeMap(s) {
    var m = {}, a = s.split(' ');
    for (var i = 0; i < a.length; i++) if (a[i]) m[a[i]] = true;
    return m;
  }
  function has(map, x) {
    if (!x) return false;
    if (map[x]) return true;
    return x.length > 3 && x.charAt(x.length - 1) === 's' && !!map[x.slice(0, -1)];
  }
  function negated(x) {
    return x === 'not' || x === 'no' || x === 'never' || x === 'without' || x === 'non' || x === 'zero';
  }

  var NEG = makeMap(
    'banned ban suspended suspension blocked block blacklisted blacklist kicked kick flagged flag ' +
    'reported report marked detected detection detect cheating cheat hacked hack hacking rooted root ' +
    'emulator emulated debugger debuggable debugged traced tracer hijacked tampered tamper injected modified compromised spoofed invalid bad ' +
    'violation violations strike strikes warning warnings restricted penalized penalised excluded denied deny ' +
    'failed failure suspicious untrusted distrusted terminated terminate termination moderated moderation anticheat unsafe ' +
    'hooked hooking hook patched patching cracked crack pirated pirate sideloaded sideloading virtual xposed magisk frida ' +
    'jailbroken jailbreak unlocked bootloader cloned virtualized sandboxed mock mocked'
  );
  var POS = makeMap(
    'valid validated validate clean trusted trust trustworthy legit legitimate genuine ok good allowed verified ' +
    'pass passed safe secure healthy eligible permitted authorized authorised whitelisted integrity ' +
    'unbanned unblocked unsuspended unkicked unflagged unreported unmarked undetected untampered ' +
    'unhooked unpatched unmodified unspoofed notbanned noban unrooted rootless rootfree unjailbroken'
  );
  var COUNT = makeMap(
    'bans suspension suspensions strikes strike warnings warning violations violation reports report flags flag ' +
    'detections detection errors error failures failure kicks kick cheats cheat infractions infraction penalties penalty risk threat suspicion'
  );
  var ACTION = makeMap('play join access connect enter continue proceed run load launch');
  var QUERY = makeMap('is are was were has have can should check verify validate did does will any get');

  // Returns 1 to force true, 0 to force false or zero, or null to leave alone.
  function verdictOf(name, strictOnly) {
    if (!name || name.charAt(0) === '.' || /^set_/i.test(name)) return null;
    var raw = name.replace(/^get_/i, '');
    var norm = raw.replace(/([a-z0-9])([A-Z])/g, '$1 $2').replace(/_/g, ' ').toLowerCase();
    var w = norm.split(/\s+/).filter(Boolean);
    if (!w.length) return null;
    if (strictOnly && !STRICT_RE.test(norm) && !STRICT_COUNT_RE.test(norm)) return null;
    var last = w[w.length - 1];
    var prev = w.length > 1 ? w[w.length - 2] : '';

    // RootFree, BanFree and HackFree mean clean, not flagged.
    for (var f = 1; f < w.length; f++) {
      if ((w[f] === 'free' || w[f] === 'less') && (has(NEG, w[f - 1]) || has(COUNT, w[f - 1]))) return 1;
    }
    // NoBans, NoStrikes, NoActiveBan, IsNotPlayerBanned and IsUnbanned must answer true.
    var negNear = negated(prev) || (w.length > 2 && negated(w[w.length - 3]));
    if (negNear && (has(NEG, last) || has(COUNT, last) || has(POS, last))) return has(POS, last) ? 0 : 1;
    if (has(COUNT, last)) return 0;
    if (last === 'count' || last === 'total' || last === 'score' || last === 'level' || last === 'points') {
      for (var c = 0; c < w.length - 1; c++) if (has(COUNT, w[c]) || has(NEG, w[c])) return 0;
    }
    if (has(NEG, last)) return 0;
    if (has(POS, last)) return 1;

    var query = false;
    for (var q = 0; q < w.length; q++) if (QUERY[w[q]]) query = true;
    if (query && has(ACTION, last)) return 1;

    for (var n = 0; n < w.length; n++) {
      if (has(NEG, w[n])) return negated(n > 0 ? w[n - 1] : '') ? 1 : 0;
    }
    for (var p = 0; p < w.length; p++) {
      if (has(POS, w[p])) return negated(p > 0 ? w[p - 1] : '') ? 0 : 1;
    }
    if (query) {
      for (var a = 0; a < w.length; a++) if (has(ACTION, w[a])) return 1;
    }
    return null;
  }

  function typeOf(F, mm) {
    if (F.tType && F.mRet) {
      try {
        var t = F.mRet(mm);
        if (t && !t.isNull()) {
          var c = F.tType(t);
          if (c === 0x02) return 'b';
          if (c >= 0x03 && c <= 0x0b) return 'n';
          return '';
        }
      } catch (e) {}
    }
    try {
      if (F.tName && F.mRet) {
        var nm = readC(F.tName(F.mRet(mm)));
        if (nm === 'System.Boolean') return 'b';
        if (nm === 'System.Byte' || nm === 'System.SByte' || nm === 'System.Char' ||
            nm === 'System.Int16' || nm === 'System.UInt16' || nm === 'System.Int32' || nm === 'System.UInt32' ||
            nm === 'System.Int64' || nm === 'System.UInt64') return 'n';
      }
    } catch (e) {}
    return '';
  }

  function hookOne(mm, label, val, ty) {
    if (A.hooked >= 900) return false;
    try {
      var mp = mm.readPointer();
      if (!mp || mp.isNull()) return false;
      var key = mp.toString();
      if (A.seenPtr.has(key)) return false;
      var range = Process.findRangeByAddress(mp);
      if (!range || !/x/.test(range.protection || '')) return false;
      A.seenPtr.add(key);
      Interceptor.attach(mp, {
        onLeave: function (retval) {
          try { retval.replace(ptr(val)); } catch (e) {}
        }
      });
      A.hooked++;
      A.hooks.push(label + ' -> ' + (ty === 'b' ? (val ? 'true' : 'false') : String(val)));
      log('hook ' + label + ' -> ' + val);
      return true;
    } catch (e) { return false; }
  }

  function hookClass(F, k, label, strictOnly) {
    if (!k || k.isNull()) return 0;
    var kk = k.toString();
    if (A.seenClass.has(kk)) return 0;
    A.seenClass.add(kk);
    var added = 0;
    var it = Memory.alloc(Process.pointerSize);
    it.writePointer(ptr(0));
    for (var j = 0; j < 700; j++) {
      var mm = null;
      try { mm = F.meths(k, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      var mn = readC(F.mName(mm));
      if (!mn) continue;
      var v = verdictOf(mn, strictOnly);
      if (v === null) continue;
      var mk = mm.toString();
      if (A.seenMethod.has(mk)) continue;
      A.seenMethod.add(mk);
      var ty = typeOf(F, mm);
      if (ty !== 'b' && ty !== 'n') continue;
      if (hookOne(mm, label + '.' + mn, v, ty)) added++;
    }
    A.classes++;
    if (added) log('hooked ' + added + ' checks on ' + label + ' (total ' + A.hooked + ')');
    return added;
  }

  function imagesOf(F) {
    var images = [];
    try {
      var dom = F.domGet();
      if (dom && !dom.isNull()) {
        var n = Memory.alloc(8);
        n.writeU32(0);
        var arr = F.domAsm(dom, n);
        var len = n.readU32();
        if (len > 1024) len = 1024;
        for (var i = 0; i < len; i++) {
          var a = arr.add(i * Process.pointerSize).readPointer();
          if (!a || a.isNull()) continue;
          var im = F.asmImg(a);
          if (im && !im.isNull()) images.push(im);
        }
      }
    } catch (e) {}
    return images;
  }

  function scan(F, images) {
    var checked = 0;
    for (var ii = 0; ii < images.length; ii++) {
      var im = images[ii];
      var ik = im.toString();
      if (A.seenImage.has(ik)) continue;
      A.seenImage.add(ik);
      var count = 0;
      try { count = F.imgCount(im) >>> 0; } catch (e) { continue; }
      var lim = Math.min(count, 80000);
      for (var i = 0; i < lim; i++) {
        var k = null;
        try { k = F.imgClass(im, i); } catch (e) { continue; }
        if (!k || k.isNull()) continue;
        var kk = k.toString();
        if (A.seenClass.has(kk)) continue;
        var nm = readC(F.clsName(k));
        var ns = F.kNs ? readC(F.kNs(k)) : '';
        var full = ns ? ns + '.' + nm : nm;
        var norm = classNorm(full);
        var trusted = CLASS_RE.test(norm);
        if (!trusted && !LATE_RE.test(norm)) continue;
        hookClass(F, k, full, !trusted);
        checked++;
      }
    }
    return checked;
  }

  function hookFromName(F) {
    if (A.fromHooked || !F.fromName) return;
    try {
      Interceptor.attach(F.fromName, {
        onEnter: function (args) {
          try {
            var ns = readC(args[1]);
            var nm = readC(args[2]);
            this.label = ns ? ns + '.' + nm : nm;
          } catch (e) { this.label = ''; }
        },
        onLeave: function (rv) {
          try {
            if (!this.label || !rv || rv.isNull()) return;
            var norm = classNorm(this.label);
            if (!LATE_RE.test(norm)) return;
            hookClass(F, rv, this.label, !CLASS_RE.test(norm));
          } catch (e) {}
        }
      });
      A.fromHooked = true;
      log('watching anti-cheat classes loaded by name');
    } catch (e) {}
  }

  function step() {
    if (!A.on) return;
    A.tries++;
    var F = null;
    try { F = getF(); } catch (e) { F = null; }
    if (!F) {
      if (A.tries < 100) setTimeout(step, 1000);
      else log('il2cpp did not appear');
      return;
    }
    hookFromName(F);
    var images = imagesOf(F);
    if (images.length) {
      try { scan(F, images); } catch (e) { log('scan error: ' + e); }
    }
    if (A.tries === 1) log('watching ' + images.length + ' images, ' + A.hooked + ' hooks');
    if (A.tries < 80) {
      setTimeout(step, images.length ? 2000 : 1000);
    } else if (images.length === 0) {
      log('no il2cpp images after retries, stopping');
    } else {
      setTimeout(step, 5000);
    }
  }

  setTimeout(step, 800);
})();
// GE-ANTIBAN-END

(function () {
  'use strict';
  if (globalThis.__GOLDENEYES_MENU) { try { globalThis.__GOLDENEYES_MENU.dispose(); } catch (e) {} }

  const VERSION = 'v3.4';
  const PW = 0.46, PH = 0.37, VIS = 6, STEP = 0.036;
  const ROW_W = PW - 0.06, ROW_H = 0.030, ROW0_Y = 0.077;
  const TAB_W = (PW - 0.06 - 5 * 0.004) / 6;
  const TAB_NAMES = ['MOVE', 'ARMS', 'PULL', 'STUNTS', 'SPY', 'INFO'];
  const CLICK_MS = 140;
  const PTR64 = Process.pointerSize === 8;
  const BOX = PTR64 ? 0x10 : 0x8;
  const STRLEN = PTR64 ? 0x10 : 0x8, STRCH = STRLEN + 4;
  const ARRLEN = PTR64 ? 0x18 : 0xc, ARR0 = PTR64 ? 0x20 : 0x10;
  const COL = { bg: '#141414', card: '#242424', hot: '#404040', line: '#3A3A3A', ink: '#F2F2F2', dim: '#9A9A9A', accent: '#D4AF37', accentHot: '#F0D060', danger: '#8E2B2B', foot: '#1B1B1B' };
  const OVR_MASKS = [-2147483648, -1, 3];
  const LEGACY = { menu: 357, a: 350, b: 351, x: 352, y: 353, lg: 354, rg: 355, lstick: 358, rstick: 359 };
  const CODE_BTN = { 1: 'rt', 2: 'lt', 3: 'rg', 4: 'lg', 5: 'a', 6: 'b', 7: 'x', 8: 'y', 9: 'rstick', 10: 'lstick' };
  const CODE_TAG = { 0: '-', 1: 'RT', 2: 'LT', 3: 'RG', 4: 'LG', 5: 'A', 6: 'B', 7: 'X', 8: 'Y', 9: 'RS', 10: 'LS', 11: 'RT+LT' };

  // Feature ids match AdbMenu.kt / goldeneyes.js.
  const MOD_KEYS = ['vel_fly', 'orbit', 'noclip', 'glide', 'long_arms', 'pull', 'chaos_spin'];
  const VAL_KEYS = ['c_dir', 'c_speed', 'c_orbit', 'c_tp', 'c_arm', 'c_pull', 'c_spin'];
  const KEY_KEYS = ['vel_fly', 'orbit', 'tp_up', 'tp_fwd', 'tp_wall', 'noclip', 'long_arms', 'pull', 'pull_all', 'backflip', 'frontflip', 'chaos_spin', 'reset_move', 'reset_arms', 'reset_rot'];
  const DEF_KEY = { vel_fly: 1, orbit: 0, tp_up: 2, tp_fwd: 3, tp_wall: 4, noclip: 0, long_arms: 0, pull: 0, pull_all: 8, backflip: 7, frontflip: 6, chaos_spin: 0, reset_move: 0, reset_arms: 0, reset_rot: 0 };
  const DIRS = ['Right Hand', 'Left Hand', 'Head'];
  // Slider ranges, same as the app page. The in-game panel lets you drag them.
  const SLIDERS = {
    c_speed: { min: 2, max: 40, step: 1, unit: ' m/s', dec: 0 },
    c_orbit: { min: 1, max: 10, step: 0.5, unit: ' m', dec: 1 },
    c_tp: { min: 1, max: 40, step: 1, unit: ' m', dec: 0 },
    c_arm: { min: 1, max: 5, step: 0.25, unit: 'x', dec: 2 },
    c_pull: { min: 2, max: 30, step: 1, unit: '', dec: 0 },
    c_spin: { min: 90, max: 1080, step: 30, unit: ' deg/s', dec: 0 }
  };

  const JC = {};
  function juse(n) {
    if (!JC[n]) JC[n] = Java.use(n);
    return JC[n];
  }

  const S = {
    dead: false, open: false, tab: 0, scroll: 0, maxScroll: 0, hover: -1, hold: false, clickAt: 0, scrollAt: 0, dragId: '',
    rows: [], tracked: [], panel: null, bg: null, footTx: null, footShown: '', footDefault: '',
    keys: {}, openKey: 5,
    tog: { vel_fly: false, orbit: false, noclip: false, glide: false, long_arms: false, pull: false, chaos_spin: false, money_lock: false },
    val: { c_dir: 0, c_speed: 8, c_orbit: 2.5, c_tp: 5, c_arm: 2, c_pull: 8, c_spin: 360 },
    key: { vel_fly: 1, orbit: 0, tp_up: 2, tp_fwd: 3, tp_wall: 4, noclip: 0, long_arms: 0, pull: 0, pull_all: 8, backflip: 7, frontflip: 6, chaos_spin: 0, reset_move: 0, reset_arms: 0, reset_rot: 0 },
    cfgPaths: null, cfgPath: '', cfgRaw: '', cfgAt: 0, cfgLoads: 0, cfgCmdN: 0, cfgErrAt: 0,
    root: null, rootAt: 0, rb: null, rbAt: 0, hands: null, handsAt: 0,
    orbitC: null, noclipCols: [], noclipKey: '', wall: null,
    armSync: {}, armOn: false, handErrAt: 0, armApi: null, armSearched: false, armApplied: 0, armOkAt: 0, armFailAt: 0, armSource: '',
    isGtag: false, gtFld: null, gtFldAt: 0, gtObj: null, gtObjAt: 0, gtArm: {}, gtArmOn: false, gtMaxOff: -1, gtBaseMax: 1,
    gtHeadT: null, gtHook: null, gtHooked: false, gtHookAt: 0, gtFlyOn: false, gtFlyHeld: false,
    tgts: [], tgtAt: 0, cand: null, imgCheckAt: 0, rbCache: {}, pullAt: 0, pullBurstUntil: 0, pullN: 0,
    flip: null, flipSaveRot: null, spin: null,
    status: '', statusAt: 0, errAt: 0, input: 'none', tickId: 0, lastTick: 0,
    camT: null, camAt: 0,
    lastDump: '', lastDumpAt: 0,
    spy: { scanDone: false, scanAt: 0, classes: 0, grant: [], fields: [], saves: [], net: [], netLog: [], netCalls: 0, prefs: [], prefsAt: 0, prefsDirty: false, holders: [], hooks: [], calls: 0, last: '', lastAt: 0, events: [], lockAt: 0, saveAt: 0, lastReport: '', lastGrant: null, lastSave: null }
  };
  function say(m) {
    S.status = String(m).slice(0, 60);
    S.statusAt = Date.now();
    if (S.open) footText(S.status);
    try { send('[goldeneyes] ' + m); } catch (e) {}
  }
  function reportErr(e) {
    const now = Date.now();
    if (now - S.errAt > 4000) { S.errAt = now; try { send('[goldeneyes] error: ' + e); } catch (e2) {} }
  }
  function clamp(v, a, b) { return v < a ? a : (v > b ? b : v); }
  function clampI(v, a, b) { v = Math.round(v); return v < a ? a : (v > b ? b : v); }
  function keyTag(c) { return CODE_TAG[c] || '-'; }
  function fmtVal(id) {
    const v = Number(S.val[id]) || 0;
    const sl = SLIDERS[id];
    if (!sl) return String(v);
    let s;
    if (sl.dec === 0) s = String(Math.round(v));
    else s = v.toFixed(sl.dec).replace(/0+$/, '').replace(/\.$/, '');
    return s + sl.unit;
  }
  function setSlider(id, frac) {
    const sl = SLIDERS[id];
    if (!sl) return;
    const raw = sl.min + clamp(frac, 0, 1) * (sl.max - sl.min);
    const steps = Math.round((raw - sl.min) / sl.step);
    S.val[id] = Math.round((sl.min + steps * sl.step) * 1000) / 1000;
  }

  // ---------------------------------------------------------------- il2cpp
  function gexp(n) {
    try { return Module.getGlobalExportByName(n); }
    catch (e) { try { return Module.getExportByName(null, n); } catch (e2) { return null; } }
  }
  function nf(n, r, a) { const p = gexp(n); return p ? new NativeFunction(p, r, a) : null; }

  function resolveF() {
    const F = {
      domGet: nf('il2cpp_domain_get', 'pointer', []),
      domAsm: nf('il2cpp_domain_get_assemblies', 'pointer', ['pointer', 'pointer']),
      asmImg: nf('il2cpp_assembly_get_image', 'pointer', ['pointer']),
      imgCount: nf('il2cpp_image_get_class_count', 'uint32', ['pointer']),
      imgClass: nf('il2cpp_image_get_class', 'pointer', ['pointer', 'uint32']),
      clsName: nf('il2cpp_class_from_name', 'pointer', ['pointer', 'pointer', 'pointer']),
      kName: nf('il2cpp_class_get_name', 'pointer', ['pointer']),
      kNs: nf('il2cpp_class_get_namespace', 'pointer', ['pointer']),
      mFrom: nf('il2cpp_class_get_method_from_name', 'pointer', ['pointer', 'pointer', 'int']),
      meths: nf('il2cpp_class_get_methods', 'pointer', ['pointer', 'pointer']),
      mName: nf('il2cpp_method_get_name', 'pointer', ['pointer']),
      mPar: nf('il2cpp_method_get_param_count', 'uint32', ['pointer']),
      fFrom: nf('il2cpp_class_get_field_from_name', 'pointer', ['pointer', 'pointer']),
      fOff: nf('il2cpp_field_get_offset', 'int32', ['pointer']),
      fStatic: nf('il2cpp_field_static_get_value', 'void', ['pointer', 'pointer']),
      invoke: nf('il2cpp_runtime_invoke', 'pointer', ['pointer', 'pointer', 'pointer', 'pointer']),
      clsType: nf('il2cpp_class_get_type', 'pointer', ['pointer']),
      typeObj: nf('il2cpp_type_get_object', 'pointer', ['pointer']),
      strNew: nf('il2cpp_string_new', 'pointer', ['pointer']),
      threadAttach: nf('il2cpp_thread_attach', 'pointer', ['pointer']),
      objNew: nf('il2cpp_object_new', 'pointer', ['pointer']),
      objInit: nf('il2cpp_runtime_object_init', 'void', ['pointer']),
      mRet: nf('il2cpp_method_get_return_type', 'pointer', ['pointer']),
      mParam: nf('il2cpp_method_get_param', 'pointer', ['pointer', 'uint32']),
      mFlags: nf('il2cpp_method_get_flags', 'uint32', ['pointer', 'pointer']),
      tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
      tClass: nf('il2cpp_class_from_il2cpp_type', 'pointer', ['pointer']),
      kVal: nf('il2cpp_class_is_valuetype', 'uint8', ['pointer']),
      flds: nf('il2cpp_class_get_fields', 'pointer', ['pointer', 'pointer']),
      fName: nf('il2cpp_field_get_name', 'pointer', ['pointer']),
      fType: nf('il2cpp_field_get_type', 'pointer', ['pointer']),
      tName: nf('il2cpp_type_get_name', 'pointer', ['pointer']),
      fGet: nf('il2cpp_field_get_value', 'void', ['pointer', 'pointer', 'pointer']),
      fSet: nf('il2cpp_field_set_value', 'void', ['pointer', 'pointer', 'pointer']),
      fSGet: nf('il2cpp_field_static_get_value', 'void', ['pointer', 'pointer']),
      fSSet: nf('il2cpp_field_static_set_value', 'void', ['pointer', 'pointer']),
      fFlags: nf('il2cpp_field_get_flags', 'uint32', ['pointer'])
    };
    if (!F.clsName || !F.invoke || !F.strNew || !F.clsType || !F.typeObj || !F.threadAttach || !F.objNew) return null;
    return F;
  }

  let bootTries = 0, initTries = 0, initBusy = false;
  function startInit(F) {
    if (initBusy) return;
    initBusy = true;
    try { init(F); initBusy = false; }
    catch (e) {
      initBusy = false;
      initTries++;
      try { send('[goldeneyes] init failed (' + initTries + '): ' + e); } catch (e2) {}
      if (initTries < 5) setTimeout(() => startInit(F), 4000);
    }
  }
  function boot() {
    let F = null;
    try { F = resolveF(); } catch (e) { F = null; }
    let ready = false;
    if (F) {
      try {
        const dom = F.domGet ? F.domGet() : null;
        if (dom && !dom.isNull() && F.domAsm) {
          const n = Memory.alloc(8);
          F.domAsm(dom, n);
          ready = n.readU32() > 0;
        }
      } catch (e) { ready = false; }
    }
    if (!ready) {
      bootTries++;
      if (bootTries > 240) { try { send('[goldeneyes] il2cpp missing, cannot start'); } catch (e) {} return; }
      setTimeout(boot, 500);
      return;
    }
    // A patched copy starts before Unity finishes loading its first scene.
    // Let the scene settle before starting the menu, so tracking stays free.
    setTimeout(() => startInit(F), bootTries > 0 ? 5000 : 200);
  }

  function init(F) {
    const DOM = (() => { try { return F.domGet ? F.domGet() : null; } catch (e) { return null; } })();
    if (DOM && F.threadAttach) { try { F.threadAttach(DOM); } catch (e) {} }

    const SSTR = new Map();
    function cstr(s) {
      let p = SSTR.get(s);
      if (!p) {
        if (SSTR.size > 4096) SSTR.clear();
        p = Memory.allocUtf8String(String(s));
        SSTR.set(s, p);
      }
      return p;
    }
    function jstr(s) { try { const p = F.strNew(cstr(s)); return p && !p.isNull() ? p : null; } catch (e) { return null; } }
    function il2Str(p, max) {
      try {
        if (!p || p.isNull()) return '';
        const len = p.add(STRLEN).readS32();
        const lim = max || 64;
        if (len <= 0 || len > lim) return '';
        return p.add(STRCH).readUtf16String(len) || '';
      } catch (e) { return ''; }
    }

    function loadImages() {
      const out = [];
      try {
        const dom = DOM || (F.domGet ? F.domGet() : null);
        if (!dom || !F.domAsm || !F.asmImg) return out;
        const n = Memory.alloc(8);
        const arr = F.domAsm(dom, n);
        const len = n.readU32();
        for (let i = 0; i < len && i < 512; i++) {
          const a = arr.add(i * Process.pointerSize).readPointer();
          if (a.isNull()) continue;
          const im = F.asmImg(a);
          if (im && !im.isNull()) out.push(im);
        }
      } catch (e) {}
      return out;
    }
    let IMGS = loadImages();
    const CC = new Map();
    function cls(ns, name) {
      const k = ns + '|' + name;
      if (CC.has(k)) return CC.get(k);
      let r = null;
      for (const im of IMGS) {
        const c = F.clsName(im, cstr(ns), cstr(name));
        if (c && !c.isNull()) { r = c; break; }
      }
      CC.set(k, r);
      return r;
    }
    function refreshImages() {
      const fresh = loadImages();
      if (fresh.length > IMGS.length) { IMGS = fresh; CC.clear(); S.cand = null; S.rbCache = {}; }
      S.imgCheckAt = Date.now();
    }

    // ---------------------------------------------------------- call helpers
    const G = {};
    const SCR = Memory.alloc(1024);
    const EXC = Memory.alloc(Process.pointerSize);
    let LAST_THREW = false;
    let ring = 0;
    const MC = new Map(), TYPES = new Map();
    function slot() { return SCR.add(256 + (ring++ % 48) * 16); }
    G.b8 = (v) => { const p = slot(); p.writeS64(0); p.writeU8(v ? 1 : 0); return p; };
    G.f32 = (v) => { const p = slot(); p.writeS64(0); p.writeFloat(v); return p; };
    G.i64 = (v) => { const p = slot(); p.writeS64(v); return p; };
    G.f64 = (v) => { const p = slot(); p.writeDouble(v); return p; };
    G.i32 = (v) => { const p = slot(); p.writeS64(0); p.writeS32(v); return p; };
    G.vec = (x, y, z) => { const p = slot(); p.writeFloat(x); p.add(4).writeFloat(y); p.add(8).writeFloat(z); return p; };
    G.meth = (k, n, argc) => {
      if (!k || !F.mFrom) return null;
      const key = k.toString() + '|' + n + '|' + argc;
      if (MC.has(key)) return MC.get(key);
      let mm = null;
      try { mm = F.mFrom(k, cstr(n), argc); } catch (e) { mm = null; }
      MC.set(key, mm);
      return mm;
    };
    G.type = (k) => {
      if (!k) return ptr(0);
      const key = k.toString();
      if (TYPES.has(key)) return TYPES.get(key);
      let t = null;
      try { const ct = F.clsType(k); if (ct && !ct.isNull()) t = F.typeObj(ct); } catch (e) { t = null; }
      if (!t || t.isNull()) t = ptr(0);
      TYPES.set(key, t);
      return t;
    };
    G.call = (mm, obj, args) => {
      if (!mm) return null;
      let ap = ptr(0);
      if (args && args.length) {
        ap = SCR;
        args.forEach((v, i) => { if (i < 17) ap.add(i * Process.pointerSize).writePointer(v || ptr(0)); });
      }
      try {
        EXC.writePointer(ptr(0));
        const r = F.invoke(mm, obj || ptr(0), ap, EXC);
        if (!EXC.readPointer().isNull()) { LAST_THREW = true; return null; }
        return r;
      } catch (e) { LAST_THREW = true; return null; }
    };
    G.callSafe = (mm, obj, args) => {
      if (!mm) return null;
      LAST_THREW = false;
      try { return G.call(mm, obj, args); } catch (e) { LAST_THREW = true; return null; }
    };
    G.bool = (r) => (r && !r.isNull()) ? r.add(BOX).readU8() !== 0 : false;
    G.int = (r) => (r && !r.isNull()) ? r.add(BOX).readS32() : 0;
    G.flt = (r) => (r && !r.isNull()) ? r.add(BOX).readFloat() : 0;
    G.v3 = (r) => {
      if (!r || r.isNull()) return { x: 0, y: 0, z: 0 };
      return { x: r.add(BOX).readFloat(), y: r.add(BOX + 4).readFloat(), z: r.add(BOX + 8).readFloat() };
    };
    function lastReturnType(mm) {
      try { const t = F.mRet ? F.mRet(mm) : null; return t && !t.isNull() && F.tType ? F.tType(t) : 0; } catch (e) { return 0; }
    }
    function paramType(mm, i) {
      try { const p = F.mParam ? F.mParam(mm, i) : null; return p && !p.isNull() && F.tType ? F.tType(p) : 0; } catch (e) { return 0; }
    }
    function paramClass(mm, i) {
      try {
        const p = F.mParam ? F.mParam(mm, i) : null;
        const k = p && !p.isNull() && F.tClass ? F.tClass(p) : null;
        return k && !k.isNull() ? k : null;
      } catch (e) { return null; }
    }
    function paramIsValueArg(mm, i, pt) {
      // IL2CPP: 0x11 value type, 0x16 typed by ref, 0x55 enum, 0x15 generic instance.
      if (pt === 0x11 || pt === 0x16 || pt === 0x55) return true;
      if (pt !== 0x15 || !F.kVal) return false;
      try {
        const k = paramClass(mm, i);
        return !!(k && F.kVal(k));
      } catch (e) { return false; }
    }
    function scanMethod(k, name, argc, check) {
      if (!k || !F.meths || !F.mName || !F.mPar) return null;
      const it = Memory.alloc(Process.pointerSize);
      it.writePointer(ptr(0));
      for (let i = 0; i < 512; i++) {
        let mm;
        try { mm = F.meths(k, it); } catch (e) { break; }
        if (!mm || mm.isNull()) break;
        const np = F.mName(mm);
        if (!np || np.isNull()) continue;
        let nm = '';
        try { nm = np.readUtf8String(); } catch (e) { nm = ''; }
        if (nm !== name) continue;
        let n = 0;
        try { n = F.mPar(mm) >>> 0; } catch (e) { n = 0; }
        if (argc !== undefined && n !== argc) continue;
        if (check && !check(mm)) continue;
        return mm;
      }
      return null;
    }
    function clsLabel(k) {
      try { const n = k && F.kName ? F.kName(k) : null; return n && !n.isNull() ? n.readUtf8String() : '?'; }
      catch (e) { return '?'; }
    }

    // ------------------------------------------------------------ unity api
    const TR = cls('UnityEngine', 'Transform'), GO = cls('UnityEngine', 'GameObject'),
          UO = cls('UnityEngine', 'Object'), CP = cls('UnityEngine', 'Component'),
          CM = cls('UnityEngine', 'Camera'), CO = cls('UnityEngine', 'Collider'),
          RB = cls('UnityEngine', 'Rigidbody'), TI = cls('UnityEngine', 'Time'),
          IN = cls('UnityEngine', 'Input'), TM = cls('UnityEngine', 'TextMesh'),
          FT = cls('UnityEngine', 'Font'), RN = cls('UnityEngine', 'Renderer'),
          MT = cls('UnityEngine', 'Material'),
          OVR = cls('', 'OVRInput') || cls('OVR', 'OVRInput') || cls('Oculus', 'OVRInput') ||
                cls('Oculus.VR', 'OVRInput') || cls('Meta', 'OVRInput'),
          OVRH = cls('', 'OVRHand') || cls('OVR', 'OVRHand') || cls('Oculus', 'OVRHand');
    if (!TR || !GO || !UO) throw new Error('unity classes missing');

    const m = {
      find: G.meth(UO, 'FindObjectsOfType', 1),
      find2: G.meth(UO, 'FindObjectsByType', 2),
      find3: G.meth(UO, 'FindObjectsByType', 3),
      uName: G.meth(UO, 'get_name', 0),
      destroy: G.meth(UO, 'Destroy', 1),
      go: G.meth(CP, 'get_gameObject', 0),
      tr: G.meth(CP, 'get_transform', 0),
      compC: G.meth(CP, 'GetComponent', 1),
      goTr: G.meth(GO, 'get_transform', 0),
      childCount: G.meth(TR, 'get_childCount', 0),
      child: G.meth(TR, 'GetChild', 1),
      comp: G.meth(GO, 'GetComponent', 1),
      pos: G.meth(TR, 'get_position', 0),
      setPos: G.meth(TR, 'set_position', 1),
      lpos: G.meth(TR, 'get_localPosition', 0),
      setLpos: G.meth(TR, 'set_localPosition', 1),
      fwd: G.meth(TR, 'get_forward', 0),
      up: G.meth(TR, 'get_up', 0),
      right: G.meth(TR, 'get_right', 0),
      parent: G.meth(TR, 'get_parent', 0),
      setParent: G.meth(TR, 'SetParent', 2),
      setFwd: G.meth(TR, 'set_forward', 1),
      uSetName: G.meth(UO, 'set_name', 1),
      scale: G.meth(TR, 'set_localScale', 1),
      rot: G.meth(TR, 'get_rotation', 0),
      setRot: G.meth(TR, 'set_rotation', 1),
      rotateAround: G.meth(TR, 'RotateAround', 3),
      rotate: G.meth(TR, 'Rotate', 2),
      prim: G.meth(GO, 'CreatePrimitive', 1),
      active: G.meth(GO, 'SetActive', 1),
      addComp: G.meth(GO, 'AddComponent', 1),
      col: G.meth(MT, 'set_color', 1),
      rnOn: G.meth(RN, 'set_enabled', 1),
      main: G.meth(CM, 'get_main', 0),
      collOn: G.meth(CO, 'set_enabled', 1) || G.meth(CP, 'set_enabled', 1),
      collEnabled: G.meth(CO, 'get_enabled', 0) || G.meth(CP, 'get_enabled', 0),
      vel: G.meth(RB, 'set_velocity', 1) || G.meth(RB, 'set_linearVelocity', 1),
      getVel: G.meth(RB, 'get_velocity', 0) || G.meth(RB, 'get_linearVelocity', 0),
      kin: G.meth(RB, 'set_isKinematic', 1),
      trigger: G.meth(CO, 'set_isTrigger', 1),
      font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
      tText: G.meth(TM, 'set_text', 1),
      tFont: G.meth(TM, 'set_font', 1),
      tSize: G.meth(TM, 'set_fontSize', 1),
      tChar: G.meth(TM, 'set_characterSize', 1),
      tAnchor: G.meth(TM, 'set_anchor', 1),
      tAlign: G.meth(TM, 'set_alignment', 1),
      tCol: G.meth(TM, 'set_color', 1),
      delta: G.meth(TI, 'get_deltaTime', 0),
      key: G.meth(IN, 'GetKey', 1),
      compsInChild: G.meth(CP, 'GetComponentsInChildren', 1) || G.meth(GO, 'GetComponentsInChildren', 1),
      compInChild: G.meth(CP, 'GetComponentInChildren', 1) || G.meth(GO, 'GetComponentInChildren', 1),
      oGet: G.meth(OVR, 'Get', 2),
      ovrPose: G.meth(OVRH, 'get_PointerPose', 0)
    };
    m.goCtor = G.meth(GO, '.ctor', 0);
    if (F.mParam) {
      const og = scanMethod(OVR, 'Get', 2, (mm) => {
        if (lastReturnType(mm) !== 0x02) return false;
        const pk = paramClass(mm, 0);
        return !!pk && /RawButton$/.test(clsLabel(pk));
      });
      if (og) m.oGet = og;
      const g1 = scanMethod(CP, 'GetComponentInChildren', 1, (mm) => paramType(mm, 0) !== 0x02);
      if (g1) m.compInChild = g1;
      const g2 = scanMethod(CP, 'GetComponentsInChildren', 1, (mm) => paramType(mm, 0) !== 0x02);
      if (g2) m.compsInChild = g2;
      const fs = scanMethod(FT, 'CreateDynamicFontFromOSFont', 2, (mm) => paramType(mm, 0) === 0x0e);
      if (fs) m.font = fs;
      const ky = scanMethod(IN, 'GetKey', 1, (mm) => paramType(mm, 0) !== 0x0e);
      if (ky) m.key = ky;
    }

    // ---------------------------------------------------------------- input
    const B = { menu: 0x00100100, a: 0x00000001, b: 0x00000002, x: 0x00000100, y: 0x00000200,
                rt: 0x04000000, lt: 0x10000000, lg: 0x20000000, rg: 0x08000000,
                lstick: 0x00000400, rstick: 0x00000004 };
    function bindKeys() {
      const raw = m.oGet ? paramClass(m.oGet, 0) : (OVR || null);
      const read = (name, fallback) => {
        if (!raw || !F.fFrom || !F.fStatic) return fallback;
        try {
          const f = F.fFrom(raw, cstr(name));
          if (!f) return fallback;
          const buf = Memory.alloc(8);
          F.fStatic(f, buf);
          const v = buf.readS32();
          return v ? v : fallback;
        } catch (e) { return fallback; }
      };
      const a0 = read('A', 0x00000001);
      const b0 = read('B', 0x00000002);
      const x0 = read('X', 0x00000100);
      const y0 = read('Y', 0x00000200);
      B.menu = ((read('Start', 0x00100000) | read('X', 0x00000100)) >>> 0) || 0x00100100;
      if (a0) B.a = a0;
      if (b0) B.b = b0;
      if (x0) B.x = x0;
      if (y0) B.y = y0;
      const rt = read('RIndexTrigger', 0x04000000); if (rt) B.rt = rt;
      const lt = read('LIndexTrigger', 0x10000000); if (lt) B.lt = lt;
      const lg = read('LHandTrigger', 0x20000000); if (lg) B.lg = lg;
      const rg = read('RHandTrigger', 0x08000000); if (rg) B.rg = rg;
      const ls = read('LThumbstick', 0x00000400); if (ls) B.lstick = ls;
      const rs = read('RThumbstick', 0x00000004); if (rs) B.rstick = rs;
      if (OVR && m.oGet) S.input = 'ovr';
      else if (IN && m.key) S.input = 'legacy';
      else S.input = 'none';
    }
    let heldAt = 0, heldMap = new Map();
    function held(k) {
      const t = Date.now();
      if (t !== heldAt) { heldAt = t; heldMap.clear(); }
      if (heldMap.has(k)) return heldMap.get(k);
      const v = heldRaw(k);
      heldMap.set(k, v);
      return v;
    }
    function heldRaw(k) {
      const bit = B[k];
      if (!bit) return false;
      if (m.oGet) {
        for (let i = 0; i < OVR_MASKS.length; i++) {
          const mask = OVR_MASKS[i];
          const r = G.callSafe(m.oGet, null, [G.i32(bit), G.i32(mask)]);
          if (r && !r.isNull() && !LAST_THREW && G.bool(r)) {
            if (i > 0) { OVR_MASKS.splice(i, 1); OVR_MASKS.unshift(mask); }
            return true;
          }
        }
      }
      if (IN && m.key && LEGACY[k] !== undefined) {
        const r = G.callSafe(m.key, null, [G.i32(LEGACY[k])]);
        if (r && !r.isNull() && !LAST_THREW && G.bool(r)) return true;
        if (k === 'menu') {
          const rx = G.callSafe(m.key, null, [G.i32(352)]);
          if (rx && !rx.isNull() && !LAST_THREW && G.bool(rx)) return true;
        }
      }
      return false;
    }
    function heldCode(c) {
      c = Math.round(Number(c) || 0);
      if (c <= 0) return false;
      if (c === 11) return held('rt') && held('lt');
      const k = CODE_BTN[c];
      return k ? held(k) : false;
    }

    // -------------------------------------------------------------- objects
    function deltaTime() {
      if (!m.delta) return 0.033;
      const r = G.callSafe(m.delta, null, []);
      if (!r || r.isNull() || LAST_THREW) return 0.033;
      let v = 0;
      try { v = r.add(BOX).readFloat(); } catch (e) { v = 0; }
      if (!isFinite(v) || v <= 0) return 0.033;
      return clamp(v, 0.001, 0.1);
    }
    function tfAny(o) {
      if (!o) return null;
      const t = G.callSafe(m.tr, o, []);
      if (t && !t.isNull() && !LAST_THREW) return t;
      const go = G.callSafe(m.go, o, []);
      if (go && !go.isNull() && !LAST_THREW) {
        const t2 = G.callSafe(m.goTr, go, []);
        if (t2 && !t2.isNull() && !LAST_THREW) return t2;
      }
      return null;
    }
    function posOfT(t) { return t ? G.v3(G.callSafe(m.pos, t, [])) : { x: 0, y: 0, z: 0 }; }
    function fwdOf(t) { return t ? G.v3(G.callSafe(m.fwd, t, [])) : { x: 0, y: 0, z: 1 }; }
    function upOf(t) { return t ? G.v3(G.callSafe(m.up, t, [])) : { x: 0, y: 1, z: 0 }; }
    function rightOf(t) { return t ? G.v3(G.callSafe(m.right, t, [])) : { x: 1, y: 0, z: 0 }; }
    function nameOfT(t) {
      try {
        if (!t) return '';
        const go = G.callSafe(m.go, t, []);
        if (go && !go.isNull() && !LAST_THREW && m.uName) {
          const sp = G.callSafe(m.uName, go, []);
          const s = il2Str(sp, 64);
          if (s) return s;
        }
      } catch (e) {}
      return '';
    }
    function isUnder(t, anc) {
      if (!t || !anc) return false;
      let cur = t;
      for (let i = 0; i < 24; i++) {
        if (!cur || cur.isNull()) return false;
        if (cur.equals(anc)) return true;
        const p = G.callSafe(m.parent, cur, []);
        if (!p || p.isNull()) return false;
        cur = p;
      }
      return false;
    }
    function camT() {
      const now = Date.now();
      if (S.camT && now - S.camAt < 800) return S.camT;
      S.camAt = now;
      let t = null;
      if (m.main) {
        const c = G.callSafe(m.main, null, []);
        if (c && !c.isNull() && !LAST_THREW) t = G.callSafe(m.tr, c, []);
      }
      if ((!t || t.isNull()) && CM) {
        const arr = instancesOf(CM);
        if (arr.length) t = tfAny(arr[0]);
      }
      if (t && t.isNull()) t = null;
      S.camT = t;
      return t;
    }
    // Finds the player rig root above the camera. It must never return the
    // camera itself or a tracked head node: writing those each frame fights
    // head tracking and feels like a headlock while flying.
    function localRoot() {
      const c = camT();
      if (!c) return null;
      const chain = [];
      let cur = c;
      for (let i = 0; i < 24; i++) {
        const p = G.callSafe(m.parent, cur, []);
        if (!p || p.isNull() || LAST_THREW) break;
        let kids = 0;
        if (m.childCount) {
          const cc = G.callSafe(m.childCount, p, []);
          if (cc && !cc.isNull() && !LAST_THREW) kids = G.int(cc);
        }
        let nm = '';
        try { nm = nameOfT(p); } catch (e) { nm = ''; }
        chain.push({ t: p, kids: kids, nm: nm });
        cur = p;
      }
      if (!chain.length) return null;
      const bad = /^(?:head|main ?camera|camera|eye|neck|face|tracked.*|world.*|scene.*|map|level.*|environment.*|game)$/i;
      // Prefer a named player rig above the camera (XR Origin, Player, Rig...).
      for (let i = chain.length - 1; i >= 0; i--) {
        const nm = chain[i].nm;
        if (!nm || bad.test(nm)) continue;
        if (/player|origin|rig|avatar|character/i.test(nm)) return chain[i].t;
      }
      // No named rig: stop directly below the first container with many children.
      for (let i = 0; i < chain.length; i++) {
        if (chain[i].kids > 64) {
          if (i === 0) return null;
          const t = chain[i - 1].t;
          const nm = chain[i - 1].nm;
          if (t.equals(c) || (nm && bad.test(nm))) return null;
          return t;
        }
      }
      // Small hierarchy: use the parent unless it looks like a head or world node.
      const p0 = chain[0];
      if (p0 && !p0.t.equals(c) && !(p0.nm && bad.test(p0.nm))) return p0.t;
      return null;
    }
    function ensureRoot(force) {
      const now = Date.now();
      if (!force && S.root && now - S.rootAt < 900) return S.root;
      let next = null;
      try { next = localRoot(); } catch (e) { next = null; }
      try { const cam = camT(); if (next && cam && next.equals(cam)) next = null; } catch (e) {}
      if (next && next.isNull()) next = null;
      if (!next || S.root !== next) { S.rbAt = 0; }
      S.root = next;
      S.rootAt = now;
      return S.root;
    }
    function playerRb(force) {
      const now = Date.now();
      if (!force && now - S.rbAt < 900) return S.rb;
      S.rbAt = now;
      let rb = null;
      const root = ensureRoot();
      if (root && RB && m.compInChild) {
        const r = G.callSafe(m.compInChild, root, [G.type(RB)]);
        if (r && !r.isNull() && !LAST_THREW) rb = r;
      }
      S.rb = rb;
      return rb;
    }
    function zeroVel(force) {
      const rb = playerRb(force);
      if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    }

    // --------------------------------------------------------------- hands
    function handSide(name) {
      const s = String(name || '');
      if (!s) return '';
      if (/camera|eye|shoulder|neck|head|ui|canvas|menu|panel|line|laser|mesh|collider|model/i.test(s)) return '';
      if (!/hand|controller|wrist|palm/i.test(s)) return '';
      const r = /right|rhand|r_hand|hand_r|handright|rcontroller|controller_r/i.test(s);
      const l = /left|lhand|l_hand|hand_l|handleft|lcontroller|controller_l/i.test(s);
      if (r && !l) return 'r';
      if (l && !r) return 'l';
      return '';
    }
    function findHands(force) {
      const now = Date.now();
      const base = ensureRoot() || localRoot();
      const rk = base ? base.toString() : '';
      if (!force && S.hands && S.handsRoot === rk && now - S.handsAt < 2500) return S.hands;
      S.handsAt = now;
      S.handsRoot = rk;
      let bestR = null, bestL = null, scR = 0, scL = 0;
      if (base) {
        const queue = [{ t: base, d: 0 }];
        const seen = new Set();
        let nodes = 0;
        while (queue.length && nodes < 140) {
          const cur = queue.shift(); nodes++;
          const t = cur.t;
          const key = t.toString();
          if (seen.has(key)) continue;
          seen.add(key);
          const nm = nameOfT(t);
          const side = handSide(nm);
          if (side) {
            let sc = 1;
            if (/anchor/i.test(nm)) sc += 2;
            if (/hand/i.test(nm)) sc += 2;
            if (/detached/i.test(nm)) sc -= 2;
            if (/wrist|palm/i.test(nm)) sc += 1;
            if (side === 'r' && sc > scR) { scR = sc; bestR = t; }
            if (side === 'l' && sc > scL) { scL = sc; bestL = t; }
          }
          if (cur.d < 6 && m.childCount && m.child) {
            const cn = G.callSafe(m.childCount, t, []);
            let n = 0;
            if (cn && !cn.isNull() && !LAST_THREW) n = G.int(cn);
            for (let i = 0; i < n && i < 24; i++) {
              const ch = G.callSafe(m.child, t, [G.i32(i)]);
              if (ch && !ch.isNull() && !LAST_THREW) queue.push({ t: ch, d: cur.d + 1 });
            }
          }
        }
      }
      if ((!bestR || !bestL) && OVRH) {
        const arr = instancesOf(OVRH);
        for (let i = 0; i < arr.length && i < 4; i++) {
          const h = arr[i];
          let tr = null;
          if (m.ovrPose) { const r = G.callSafe(m.ovrPose, h, []); if (r && !r.isNull() && !LAST_THREW) tr = r; }
          if (!tr) tr = tfAny(h);
          if (!tr) continue;
          const g = G.callSafe(m.go, h, []);
          const nm = nameOfT(tr) + ' ' + (g ? nameOfT(tfAny(h)) : '');
          const side = handSide(nm) || (bestR ? 'l' : 'r');
          if (side === 'r' && !bestR) bestR = tr;
          if (side === 'l' && !bestL) bestL = tr;
        }
      }
      if (!bestR && !bestL && now - (S.handErrAt || 0) > 8000) {
        S.handErrAt = now;
        try { send('[goldeneyes] no hand anchors found under the player rig'); } catch (e) {}
      }
      S.hands = { r: bestR, l: bestL };
      return S.hands;
    }

    // ------------------------------------------------------------ config io
    function cfgPaths() {
      const out = [];
      try {
        const AT = juse('android.app.ActivityThread');
        const app = AT.currentApplication();
        if (app !== null && app !== undefined) {
          const d = app.getExternalFilesDir(null);
          if (d !== null && d !== undefined) out.push(String(d.getAbsolutePath()) + '/.ge-menu.json');
        }
      } catch (e) {}
      try {
        const pk = (typeof GE_PKG === 'string' && GE_PKG) ? GE_PKG : '';
        if (pk) out.push('/sdcard/Android/data/' + pk + '/files/.ge-menu.json');
        if (pk !== 'golds.script.inj') out.push('/sdcard/Android/data/golds.script.inj/files/.ge-menu.json');
      } catch (e) {}
      return out;
    }
    function readCfgText() {
      const run = function () {
        try {
          if (!S.cfgPaths) S.cfgPaths = cfgPaths();
          const paths = S.cfgPath ? [S.cfgPath] : S.cfgPaths;
          for (let i = 0; i < paths.length; i++) {
            const p = paths[i];
            try {
              const F_ = juse('java.io.File');
              const f = F_.$new(p);
              if (!f.exists() || !f.isFile()) continue;
              const len = Number(f.length());
              if (!(len > 0) || len > 200000) continue;
              if (S.cfgPath !== p) S.cfgPath = p;
              const FIS = juse('java.io.FileInputStream');
              const BS = juse('java.io.ByteArrayOutputStream');
              const input = FIS.$new(f);
              const buf = Java.array('byte', new Array(4096).fill(0));
              const out = BS.$new();
              let total = 0;
              while (total < 200000) {
                const r = input.read(buf);
                if (r <= 0) break;
                out.write(buf, 0, r);
                total += r;
              }
              input.close();
              const bytes = out.toByteArray();
              const n = Math.min(bytes.length, 200000);
              let s = '';
              for (let k = 0; k < n; k++) s += String.fromCharCode(bytes[k] & 0xff);
              return s;
            } catch (e) {}
          }
        } catch (e) {}
        return null;
      };
      // The guard hides .ge-menu.json from the game. Run this read as guard
      // internal I/O so the menu itself can still open its own config.
      try { if (typeof geWithInternal === 'function') return geWithInternal(run); } catch (e) {}
      return run();
    }
    function applyCfg(cfg, first) {
      if (!cfg || typeof cfg !== 'object') return;
      if (typeof cfg.open_key === 'number') S.openKey = clampI(cfg.open_key, 0, 11);
      if (cfg.mods) for (let i = 0; i < MOD_KEYS.length; i++) {
        const k = MOD_KEYS[i];
        if (typeof cfg.mods[k] === 'boolean') S.tog[k] = cfg.mods[k];
      }
      if (cfg.vals) for (let i = 0; i < VAL_KEYS.length; i++) {
        const k = VAL_KEYS[i];
        if (typeof cfg.vals[k] === 'number' && isFinite(cfg.vals[k])) S.val[k] = cfg.vals[k];
      }
      S.val.c_dir = clampI(S.val.c_dir, 0, 2);
      // Gorilla Tag owns its rig with physics; transform moves stay off there.
      if (S.isGtag) { S.tog.orbit = false; S.tog.chaos_spin = false; }
      if (cfg.keys) for (let i = 0; i < KEY_KEYS.length; i++) {
        const k = KEY_KEYS[i];
        if (typeof cfg.keys[k] === 'number') S.key[k] = clampI(cfg.keys[k], 0, 11);
      }
      const cm = cfg.cmd;
      if (cm && typeof cm.n === 'number') {
        if (first) S.cfgCmdN = cm.n;
        else if (cm.n !== S.cfgCmdN) {
          S.cfgCmdN = cm.n;
          try { runAction(String(cm.id || '')); } catch (e) { reportErr(e); }
        }
      }
      // Turning features off from the app must restore the rig right away.
      if (!S.tog.long_arms && S.armOn) restoreArms();
      if (!S.tog.noclip && (S.noclipCols.length || S.noclipKey)) restoreNoclip();
      if (!S.tog.chaos_spin && S.spin) stopSpin(true);
      if (!S.tog.orbit) S.orbitC = null;
      if (S.open) refresh();
    }
    function tickConfig(now) {
      const gap = S.cfgRaw ? 420 : 700;
      if (now - S.cfgAt < gap) return;
      S.cfgAt = now;
      const raw = readCfgText();
      if (!raw || raw === S.cfgRaw) return;
      let cfg = null;
      try { cfg = JSON.parse(raw); } catch (e) { return; }
      if (!cfg || typeof cfg !== 'object') return;
      S.cfgRaw = raw;
      const first = S.cfgLoads === 0;
      S.cfgLoads++;
      applyCfg(cfg, first);
    }

    // ------------------------------------------------- Gorilla Tag mode
    // Gorilla Tag owns the rig with physics and gorilla hands. Moving the rig
    // or camera transforms there fights head tracking (feels like a headlock),
    // so on Gorilla Tag this script uses no transform flight: flight becomes
    // body velocity along the right wrist (gtagmenu.js WRIST FLY) and long arms
    // uses the real controller transforms (gtagmenu.js method).
    function detectGtag() {
      try {
        const pk = (typeof GE_PKG === 'string' ? GE_PKG : '').toLowerCase();
        if (/gorilla|gtag|anotheraxiom/.test(pk)) return true;
      } catch (e) {}
      try {
        if (cls('GorillaLocomotion', 'Player') || cls('GorillaLocomotion', 'GTPlayer') ||
            cls('', 'GorillaTagger') || cls('', 'VRRig')) return true;
      } catch (e) {}
      return false;
    }
    function fldOff(k, names) {
      if (!k || !F.fFrom || !F.fOff) return -1;
      for (let i = 0; i < names.length; i++) {
        let f = null;
        try { f = F.fFrom(k, cstr(names[i])); } catch (e) { f = null; }
        if (!f || f.isNull()) continue;
        let o = 0;
        try { o = F.fOff(f) | 0; } catch (e) { o = 0; }
        if (o > 0) return o;
      }
      return -1;
    }
    function gtFields() {
      if (S.gtFld) return S.gtFld;
      const now = Date.now();
      if (S.gtFldAt && now - S.gtFldAt < 3000) return null;
      S.gtFldAt = now;
      const list = [['GorillaLocomotion', 'GTPlayer'], ['GorillaLocomotion', 'Player'], ['', 'GorillaPlayer'], ['GorillaGame', 'GorillaPlayer'], ['', 'Player'], ['', 'PlayerController']];
      for (let i = 0; i < list.length; i++) {
        const k = cls(list[i][0], list[i][1]);
        if (!k || k.isNull()) continue;
        const lc = fldOff(k, ['leftControllerTransform', 'LeftControllerTransform']);
        const rc = fldOff(k, ['rightControllerTransform', 'RightControllerTransform']);
        if (lc <= 0 && rc <= 0) continue;
        S.gtFld = {
          k: k, lc: lc, rc: rc,
          hc: fldOff(k, ['headCollider', 'HeadCollider']),
          max: fldOff(k, ['maxArmLength', 'MaxArmLength']),
          rb: fldOff(k, ['rb', 'Rigidbody', 'bodyRb'])
        };
        try { send('[goldeneyes] controller arm fields on ' + clsLabel(k) + ' (lc=' + lc + ' rc=' + rc + ' max=' + S.gtFld.max + ')'); } catch (e) {}
        return S.gtFld;
      }
      return null;
    }
    function ptrAt(obj, off) {
      if (!obj || off <= 0) return null;
      try { const p = obj.add(off).readPointer(); return p && !p.isNull() ? p : null; } catch (e) { return null; }
    }
    function gtPlayerObj(force) {
      const now = Date.now();
      if (!force && S.gtObj && !S.gtObj.isNull() && now - S.gtObjAt < 3000) return S.gtObj;
      S.gtObjAt = now;
      let k = S.gtFld ? S.gtFld.k : null;
      if (!k) {
        const list = [['GorillaLocomotion', 'GTPlayer'], ['GorillaLocomotion', 'Player'], ['', 'GorillaPlayer'], ['GorillaGame', 'GorillaPlayer']];
        for (let i = 0; i < list.length && !k; i++) k = cls(list[i][0], list[i][1]);
      }
      if (!k) { S.gtObj = null; return null; }
      let p = null;
      // Static Instance field.
      if (F.fFrom && F.fStatic) {
        const buf = Memory.alloc(Process.pointerSize);
        const names = ['Instance', 'instance'];
        for (let i = 0; i < names.length && !p; i++) {
          let f = null;
          try { f = F.fFrom(k, cstr(names[i])); } catch (e) { f = null; }
          if (!f || f.isNull()) continue;
          try { F.fStatic(f, buf); p = buf.readPointer(); } catch (e) { p = null; }
          if (p && p.isNull()) p = null;
        }
      }
      // Static getter.
      if (!p) {
        const getts = ['get_Instance', 'get_instance'];
        for (let i = 0; i < getts.length && !p; i++) {
          const mm = G.meth(k, getts[i], 0);
          if (!mm || mm.isNull()) continue;
          const r = G.callSafe(mm, null, []);
          if (r && !r.isNull() && !LAST_THREW) p = r;
        }
      }
      if (!p) { const arr = instancesOf(k); if (arr.length) p = arr[0]; }
      S.gtObj = p && !p.isNull() ? p : null;
      return S.gtObj;
    }
    function rbOn(o) {
      if (!o || !RB) return null;
      const mm = m.compC || G.meth(CP, 'GetComponent', 1);
      if (!mm) return null;
      let rb = G.callSafe(mm, o, [G.type(RB)]);
      if (rb && !rb.isNull() && !LAST_THREW) return rb;
      let cur = tfAny(o);
      for (let i = 0; i < 5 && cur && !cur.isNull(); i++) {
        rb = G.callSafe(mm, cur, [G.type(RB)]);
        if (rb && !rb.isNull() && !LAST_THREW) return rb;
        const p = G.callSafe(m.parent, cur, []);
        cur = p && !p.isNull() && !LAST_THREW ? p : null;
      }
      return null;
    }
    function gtRb() {
      const f = gtFields();
      const p = gtPlayerObj();
      if (f && p && f.rb > 0) { const rb = ptrAt(p, f.rb); if (rb) return rb; }
      const rb = p ? rbOn(p) : null;
      if (rb) return rb;
      return playerRb();
    }
    function gtWristDir() {
      const f = gtFields();
      const p = gtPlayerObj();
      if (!f || !p) return null;
      const rcTr = f.rc > 0 ? ptrAt(p, f.rc) : null;
      if (rcTr) {
        const d = fwdOf(rcTr);
        if (isFinite(d.x) && isFinite(d.y) && isFinite(d.z) && Math.hypot(d.x, d.y, d.z) > 0.01) return d;
      }
      const hs = findHands();
      if (hs.r) {
        const d = fwdOf(hs.r);
        if (isFinite(d.x) && isFinite(d.y) && isFinite(d.z) && Math.hypot(d.x, d.y, d.z) > 0.01) return d;
      }
      return null;
    }
    function gtWristFly() {
      if (!S.isGtag || !S.tog.vel_fly || S.open || !S.gtFlyOn) return;
      const rb = gtRb();
      if (!rb || !m.vel) return;
      let d = gtWristDir();
      if (!d) { const c = camT(); if (c) d = fwdOf(c); }
      if (!d) return;
      const len = Math.hypot(d.x, d.y, d.z);
      if (!isFinite(len) || len < 0.01) return;
      const sp = Math.max(0.5, Number(S.val.c_speed) || 8);
      G.callSafe(m.vel, rb, [G.vec((d.x / len) * sp, (d.y / len) * sp, (d.z / len) * sp)]);
    }
    function gtZeroVel() {
      const rb = gtRb();
      if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    }

    // ------------------------------------------------------------ movement
    function tickFly(dt) {
      if (S.isGtag || !S.tog.vel_fly || S.open) return;
      const k = S.key.vel_fly;
      if (k > 0 && !heldCode(k)) return;
      const root = ensureRoot();
      if (!root) return;
      let d = null;
      const dir = clampI(S.val.c_dir, 0, 2);
      if (dir === 2) {
        const c = camT();
        if (c) d = fwdOf(c);
      } else {
        const hs = findHands();
        const h = dir === 1 ? hs.l : hs.r;
        if (h) d = fwdOf(h);
        if (!d || Math.hypot(d.x, d.y, d.z) < 0.01) {
          const c = camT();
          if (c) d = fwdOf(c);
        }
      }
      if (!d) return;
      const len = Math.hypot(d.x, d.y, d.z);
      if (!isFinite(len) || len < 0.01) return;
      const sp = Math.max(0.5, Number(S.val.c_speed) || 8);
      const p = posOfT(root);
      G.callSafe(m.setPos, root, [G.vec(p.x + (d.x / len) * sp * dt, p.y + (d.y / len) * sp * dt, p.z + (d.z / len) * sp * dt)]);
      if (!LAST_THREW) zeroVel(false);
    }
    function tickOrbit(dt) {
      if (!S.tog.orbit || S.open || S.isGtag) { S.orbitC = null; return; }
      const root = ensureRoot(); const cam = camT();
      if (!root || !cam) return;
      const cp = posOfT(cam);
      if (!S.orbitC || S.orbitC.root !== root.toString()) {
        S.orbitC = { root: root.toString(), x: cp.x, y: cp.y, z: cp.z, a: 0 };
      }
      S.orbitC.a += 1.9 * dt;
      const r = Math.max(0.5, Number(S.val.c_orbit) || 2.5);
      const tx = S.orbitC.x + Math.sin(S.orbitC.a) * r;
      const tz = S.orbitC.z + Math.cos(S.orbitC.a) * r;
      const rp = posOfT(root);
      G.callSafe(m.setPos, root, [G.vec(rp.x + (tx - cp.x), rp.y, rp.z + (tz - cp.z))]);
      if (!LAST_THREW) zeroVel(false);
    }
    function disableCols(root) {
      if (!root || !m.collOn || !m.compsInChild || !CO) return null;
      const arr = G.callSafe(m.compsInChild, root, [G.type(CO)]);
      if (!arr || arr.isNull() || LAST_THREW) return null;
      let n = 0;
      try { n = arr.add(ARRLEN).readU32(); } catch (e) { return null; }
      const saved = [];
      for (let i = 0; i < n && i < 64; i++) {
        let c = null;
        try { c = arr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { c = null; }
        if (!c || c.isNull()) continue;
        let was = true;
        if (m.collEnabled) {
          const r = G.callSafe(m.collEnabled, c, []);
          if (r && !r.isNull() && !LAST_THREW) was = G.bool(r);
        }
        G.callSafe(m.collOn, c, [G.b8(false)]);
        if (!LAST_THREW) saved.push({ c: c, was: was });
      }
      return saved.length ? saved : null;
    }
    function setCol(c, on) { if (m.collOn) G.callSafe(m.collOn, c, [G.b8(on)]); }
    function noclipHas(c) {
      const k = c.toString();
      for (let i = 0; i < S.noclipCols.length; i++) if (S.noclipCols[i].c.toString() === k) return true;
      return false;
    }
    function restoreNoclip() {
      const list = S.noclipCols;
      S.noclipCols = []; S.noclipKey = '';
      for (let i = 0; i < list.length; i++) setCol(list[i].c, !!list[i].was);
    }
    function restoreWall() {
      if (!S.wall) return;
      const list = S.wall.cols;
      S.wall = null;
      for (let i = 0; i < list.length; i++) if (!noclipHas(list[i].c)) setCol(list[i].c, !!list[i].was);
    }
    function tickNoclip(now) {
      if (!S.tog.noclip) { if (S.noclipCols.length || S.noclipKey) restoreNoclip(); return; }
      const root = ensureRoot(); if (!root || !m.collOn) return;
      const key = root.toString();
      if (S.noclipKey !== key) {
        restoreNoclip();
        const saved = disableCols(root);
        if (saved) { S.noclipCols = saved; S.noclipKey = key; }
        return;
      }
      if (S.wall && now >= S.wall.at) restoreWall();
      if (m.collEnabled) {
        for (let i = 0; i < S.noclipCols.length; i++) {
          const s = S.noclipCols[i];
          const r = G.callSafe(m.collEnabled, s.c, []);
          if (r && !r.isNull() && !LAST_THREW && G.bool(r)) setCol(s.c, false);
        }
      }
    }
    function tickWall(now) {
      if (S.wall && now >= S.wall.at) restoreWall();
    }
    function tpMove(dx, dy, dz, wall) {
      if (S.isGtag) { say('Gorilla Tag: teleports off, use gtagmenu wrist fly'); return false; }
      const root = ensureRoot(true);
      if (!root) { say('no player rig'); return false; }
      const p = posOfT(root);
      G.callSafe(m.setPos, root, [G.vec(p.x + dx, p.y + dy, p.z + dz)]);
      if (LAST_THREW) { say('teleport blocked'); return false; }
      zeroVel(true);
      if (wall && m.collOn && CO && m.compsInChild) {
        restoreWall();
        const saved = disableCols(root);
        if (saved) S.wall = { cols: saved, at: Date.now() + 450 };
      }
      say(wall ? 'teleported through wall' : 'teleported');
      return true;
    }
    function tpUp() {
      const a = Math.max(0.5, Number(S.val.c_tp) || 5);
      tpMove(0, a, 0, false);
    }
    function tpFwd() {
      const c = camT(); if (!c) { say('no camera'); return; }
      const f = fwdOf(c); const len = Math.hypot(f.x, f.y, f.z);
      if (!isFinite(len) || len < 0.01) { say('no direction'); return; }
      const a = Math.max(0.5, Number(S.val.c_tp) || 5);
      tpMove((f.x / len) * a, (f.y / len) * a, (f.z / len) * a, false);
    }
    function tpWall() {
      const c = camT(); if (!c) { say('no camera'); return; }
      const f = fwdOf(c); const len = Math.hypot(f.x, f.y, f.z);
      if (!isFinite(len) || len < 0.01) { say('no direction'); return; }
      const a = Math.max(0.5, Number(S.val.c_tp) || 5);
      tpMove((f.x / len) * a, (f.y / len) * a, (f.z / len) * a, true);
    }
    function resetMove() {
      S.tog.vel_fly = false; S.tog.orbit = false; S.tog.noclip = false; S.tog.glide = false;
      S.orbitC = null;
      restoreWall();
      restoreNoclip();
      zeroVel(true);
      if (S.isGtag) { S.gtFlyOn = false; S.gtFlyHeld = false; try { gtZeroVel(); } catch (e) {} }
      say('movement reset');
      if (S.open) refresh();
    }

    // --------------------------------------------------------------- arms
    function armFloatArg(mm) {
      try {
        const t = paramType(mm, 0);
        return t === 0x0c || t === 0x0d;
      } catch (e) { return false; }
    }
    function armIsStatic(mm) {
      try {
        if (!F.mFlags) return true;
        const buf = Memory.alloc(4);
        const fl = F.mFlags(mm, buf) >>> 0;
        return (fl & 0x0010) !== 0;
      } catch (e) { return true; }
    }
    function scanArmSetter(k) {
      if (!k) return null;
      const names = ['set_armLength', 'SetArmLength', 'set_ArmLength', 'set_armReach', 'SetArmReach', 'set_ArmsLength'];
      for (let i = 0; i < names.length; i++) {
        const mm = G.meth(k, names[i], 1);
        if (mm && !mm.isNull() && armFloatArg(mm)) return mm;
      }
      if (!F.meths || !F.mName || !F.mPar) return null;
      const it = Memory.alloc(Process.pointerSize);
      it.writePointer(ptr(0));
      for (let i = 0; i < 512; i++) {
        let mm;
        try { mm = F.meths(k, it); } catch (e) { break; }
        if (!mm || mm.isNull()) break;
        const np = F.mName(mm);
        if (!np || np.isNull()) continue;
        let nm = '';
        try { nm = np.readUtf8String() || ''; } catch (e) { continue; }
        if (!/^set_?arm_?s?_?(?:length|reach|scale)$/i.test(nm)) continue;
        let argc = 0;
        try { argc = F.mPar(mm) >>> 0; } catch (e) { continue; }
        if (argc === 1 && armFloatArg(mm)) return mm;
      }
      return null;
    }
    function armAddClass(out, seen, k) {
      if (!k || k.isNull()) return;
      const key = k.toString();
      if (seen.has(key)) return;
      seen.add(key); out.push(k);
    }
    function directArmClasses() {
      const out = [];
      const seen = new Set();
      const names = ['PlayerArms', 'PlayerArm', 'Arms', 'ArmController', 'ArmLength', 'ArmsController'];
      const nss = ['', 'Yeeps', 'Game', 'Player', 'Characters'];
      for (let i = 0; i < names.length; i++) for (let j = 0; j < nss.length; j++) armAddClass(out, seen, cls(nss[j], names[i]));
      const fb = ['PlayerArms', 'Player', 'PlayerController', 'PlayerCharacter'];
      for (let i = 0; i < fb.length; i++) armAddClass(out, seen, cls('', fb[i]));
      return out;
    }
    function scannedArmClasses() {
      const out = [];
      if (!F.imgCount || !F.imgClass || !F.kName) return out;
      const seen = new Set();
      let total = 0;
      for (let ii = 0; ii < IMGS.length && out.length < 4; ii++) {
        let n = 0;
        try { n = F.imgCount(IMGS[ii]) >>> 0; } catch (e) { n = 0; }
        const lim = Math.min(n, 30000);
        for (let i = 0; i < lim && total < 40000 && out.length < 4; i++) {
          total++;
          let k = null;
          try { k = F.imgClass(IMGS[ii], i); } catch (e) { continue; }
          if (!k || k.isNull()) continue;
          let nm = '';
          try { const sp = F.kName(k); if (sp && !sp.isNull()) nm = sp.readUtf8String() || ''; } catch (e) { continue; }
          if (/^(?:player)?arms?(?:controller|manager|length)?$/i.test(nm)) armAddClass(out, seen, k);
        }
      }
      return out;
    }
    function armApi() {
      if (S.armSearched) return S.armApi;
      S.armSearched = true;
      S.armApi = null;
      try {
        const pick = function (list) {
          for (let i = 0; i < list.length; i++) {
            const mm = scanArmSetter(list[i]);
            if (mm) return { k: list[i], m: mm, cls: clsLabel(list[i]), static: armIsStatic(mm) };
          }
          return null;
        };
        S.armApi = pick(directArmClasses());
        if (!S.armApi && !S.isGtag) S.armApi = pick(scannedArmClasses());
      } catch (e) { S.armApi = null; }
      try { send('[goldeneyes] arms: ' + (S.armApi ? 'game method ' + S.armApi.cls : (gtFields() ? 'controller fields ' + clsLabel(S.gtFld.k) : 'hand stretch fallback'))); } catch (e) {}
      return S.armApi;
    }
    function armLocalObject(k) {
      const root = ensureRoot();
      const arr = instancesOf(k);
      if (root) {
        for (let i = 0; i < arr.length && i < 24; i++) {
          const t = tfAny(arr[i]);
          if (t && isUnder(t, root)) return arr[i];
        }
      }
      // Not parented under the rig: ask for the singleton / local instance.
      const getters = ['get_Instance', 'get_instance', 'get_LocalPlayer', 'get_localPlayer', 'get_Local', 'get_Player', 'get_Arms', 'get_PlayerArms', 'get_Current'];
      for (let i = 0; i < getters.length; i++) {
        const mm = G.meth(k, getters[i], 0);
        if (!mm || mm.isNull()) continue;
        const r = G.callSafe(mm, null, []);
        if (r && !r.isNull() && !LAST_THREW) return r;
      }
      if (arr.length && /arm/i.test(clsLabel(k))) return arr[0];
      return null;
    }
    function invokeArm(reach) {
      const api = S.armApi || armApi();
      if (!api) return false;
      let obj = null;
      if (!api.static) {
        obj = armLocalObject(api.k);
        if (!obj) return false;
      }
      G.callSafe(api.m, obj, [G.f32(reach)]);
      if (LAST_THREW) return false;
      S.armApplied = reach;
      return true;
    }
    function restoreArmsStretch() {
      const keys = Object.keys(S.armSync);
      for (let i = 0; i < keys.length; i++) {
        const rec = S.armSync[keys[i]];
        if (!rec || !rec.t) continue;
        try {
          const cur = posOfT(rec.t);
          const near = Math.abs(cur.x - rec.lx) < 0.002 && Math.abs(cur.y - rec.ly) < 0.002 && Math.abs(cur.z - rec.lz) < 0.002;
          if (near && rec.orig) G.callSafe(m.setPos, rec.t, [G.vec(rec.orig.x, rec.orig.y, rec.orig.z)]);
        } catch (e) {}
      }
      S.armSync = {};
    }
    function restoreArms() {
      if (S.armOkAt) {
        invokeArm(1);
        S.armOkAt = 0;
        S.armApplied = 1;
      }
      restoreArmsStretch();
      if (S.gtArmOn || Object.keys(S.gtArm).length || S.gtMaxOff > 0) restoreGtArms();
      S.armOn = false;
      S.armSource = '';
    }
    // Real controller transforms (the gtagmenu.js long arms method): stretch
    // left/right controller transforms away from the head and raise the game's
    // arm length clamp. Called every tick and from the Player.LateUpdate hook.
    function gtArmTick(reach) {
      if (!S.tog.long_arms) return false;
      const f = gtFields();
      const p = gtPlayerObj();
      if (!f || !p) return false;
      const lc = f.lc > 0 ? ptrAt(p, f.lc) : null;
      const rc = f.rc > 0 ? ptrAt(p, f.rc) : null;
      if (!lc && !rc) return false;
      const hc = f.hc > 0 ? ptrAt(p, f.hc) : null;
      let headT = hc ? tfAny(hc) : null;
      if (!headT) { if (!S.gtHeadT || S.gtHeadT.isNull()) S.gtHeadT = camT(); headT = S.gtHeadT; }
      if (!headT) return false;
      const head = posOfT(headT);
      if (!isFinite(head.x) || !isFinite(head.y) || !isFinite(head.z)) return false;
      if (!S.gtArmOn) {
        S.gtArmOn = true;
        S.gtArm = {};
        S.gtMaxOff = -1;
        if (f.max > 0) {
          try {
            const v = p.add(f.max).readFloat();
            S.gtBaseMax = (isFinite(v) && v > 0.05 && v < 100) ? v : 1;
            S.gtMaxOff = f.max;
          } catch (e) { S.gtMaxOff = -1; }
        }
      }
      // Raise the game's arm length clamp so stretched reach is not cut off.
      if (S.gtMaxOff > 0) { try { p.add(S.gtMaxOff).writeFloat(S.gtBaseMax * reach); } catch (e) {} }
      const trs = [lc, rc];
      let moved = 0;
      for (let i = 0; i < 2; i++) {
        const tr = trs[i];
        if (!tr) continue;
        const cur = posOfT(tr);
        const key = tr.toString();
        const rec = S.gtArm[key];
        let rel = null;
        if (rec && Math.abs(cur.x - rec.lx) < 0.0015 && Math.abs(cur.y - rec.ly) < 0.0015 && Math.abs(cur.z - rec.lz) < 0.0015) {
          // Tracking has not overwritten our write yet: reuse the raw offset (no compounding).
          rel = rec.rel;
        } else {
          rel = { x: cur.x - head.x, y: cur.y - head.y, z: cur.z - head.z };
        }
        const tx = head.x + rel.x * reach, ty = head.y + rel.y * reach, tz = head.z + rel.z * reach;
        G.callSafe(m.setPos, tr, [G.vec(tx, ty, tz)]);
        if (!LAST_THREW) {
          S.gtArm[key] = { t: tr, rel: rel, lx: tx, ly: ty, lz: tz, orig: rec ? rec.orig : { x: cur.x, y: cur.y, z: cur.z } };
          moved++;
        }
      }
      return moved > 0;
    }
    function restoreGtArms() {
      const p = gtPlayerObj();
      if (p && S.gtMaxOff > 0) {
        try { p.add(S.gtMaxOff).writeFloat(S.gtBaseMax || 1); } catch (e) {}
      }
      // Put the hands back if the game has not overwritten our write yet.
      const keys = Object.keys(S.gtArm);
      for (let i = 0; i < keys.length; i++) {
        const rec = S.gtArm[keys[i]];
        if (!rec || !rec.t || !rec.orig) continue;
        try {
          const cur = posOfT(rec.t);
          if (Math.abs(cur.x - rec.lx) < 0.002 && Math.abs(cur.y - rec.ly) < 0.002 && Math.abs(cur.z - rec.lz) < 0.002) {
            G.callSafe(m.setPos, rec.t, [G.vec(rec.orig.x, rec.orig.y, rec.orig.z)]);
          }
        } catch (e) {}
      }
      S.gtArm = {};
      S.gtMaxOff = -1;
      S.gtArmOn = false;
    }
    // Frame sync: run controller arms and Gorilla Tag wrist fly inside the
    // game's own Player LateUpdate / Update (gtagmenu.js does the same).
    function installGtHook() {
      if (S.gtHooked || typeof Interceptor === 'undefined') return;
      const now = Date.now();
      if (S.gtHookAt && now - S.gtHookAt < 2000) return;
      S.gtHookAt = now;
      const f = gtFields();
      let k = f ? f.k : null;
      if (!k) {
        const list = [['GorillaLocomotion', 'GTPlayer'], ['GorillaLocomotion', 'Player'], ['', 'GorillaPlayer']];
        for (let i = 0; i < list.length && !k; i++) k = cls(list[i][0], list[i][1]);
      }
      if (!k) return;
      let mm = null;
      try { mm = G.meth(k, 'LateUpdate', 0); } catch (e) { mm = null; }
      if (!mm || mm.isNull()) { try { mm = G.meth(k, 'Update', 0); } catch (e) { mm = null; } }
      if (!mm || mm.isNull()) return;
      let mp = null;
      try { mp = mm.readPointer(); } catch (e) { mp = null; }
      if (!mp || mp.isNull()) return;
      try {
        if (typeof Process.findRangeByAddress === 'function') {
          const range = Process.findRangeByAddress(mp);
          if (!range || !/x/.test(range.protection || '')) return;
        }
      } catch (e) {}
      try {
        S.gtHook = Interceptor.attach(mp, {
          onEnter: function () {
            if (S.dead) return;
            try { if (S.tog.long_arms) gtArmTick(Number(S.val.c_arm) || 2); } catch (e) {}
            try { if (S.isGtag && S.tog.vel_fly && !S.open) gtWristFly(); } catch (e) {}
          }
        });
        S.gtHooked = true;
        try { send('[goldeneyes] frame hook on ' + clsLabel(k) + ' (controller arms + wrist fly)'); } catch (e) {}
      } catch (e) { S.gtHook = null; }
    }
    function armSrcShort() {
      if (S.armSource === 'api') return 'game';
      if (S.armSource === 'fields') return 'fields';
      if (S.armSource === 'stretch') return 'stretch';
      if (S.armApi) return 'game';
      try { if (gtFields()) return 'fields'; } catch (e) {}
      return 'stretch';
    }
    function tickArms() {
      if (!S.gtHooked && (S.isGtag || S.tog.long_arms)) { try { installGtHook(); } catch (e) {} }
      const on = !!S.tog.long_arms;
      const reach = Number(S.val.c_arm) || 2;
      if (on && reach > 1.001) {
        const now = Date.now();
        const api = armApi();
        if (api) {
          if (S.armOkAt && S.armApplied === reach && now - S.armOkAt < 700) { S.armOn = true; S.armSource = 'api'; return; }
          if (now - (S.armFailAt || 0) > 2500) {
            if (invokeArm(reach)) {
              S.armOkAt = now;
              S.armOn = true;
              S.armSource = 'api';
              restoreArmsStretch();
              if (S.gtArmOn) restoreGtArms();
              return;
            }
            S.armFailAt = now;
            S.armOkAt = 0;
          }
          if (S.armOkAt) { S.armOn = true; S.armSource = 'api'; return; }
        } else if (S.armOkAt) { S.armOkAt = 0; }
        // Second path: real controller transforms (Gorilla Tag / gtagmenu way).
        if (gtArmTick(reach)) {
          restoreArmsStretch();
          S.armOn = true;
          S.armSource = 'fields';
          return;
        }
        if (S.gtArmOn) restoreGtArms();
        // Last path: stretch the real hand transforms.
        const root = ensureRoot(); const cam = camT();
        if (!root || !cam) return;
        const rk = root.toString();
        if (S.armRoot !== rk) {
          if (S.armRoot) restoreArmsStretch();
          S.armRoot = rk;
        }
        const head = posOfT(cam);
        const hs = findHands();
        const list = [hs.l, hs.r];
        let moved = 0;
        for (let i = 0; i < 2; i++) {
          const tr = list[i];
          if (!tr) continue;
          const cur = posOfT(tr);
          const key = tr.toString();
          let rec = S.armSync[key];
          if (!rec) {
            rec = { t: tr, orig: { x: cur.x, y: cur.y, z: cur.z }, rel: null, lx: 0, ly: 0, lz: 0 };
            S.armSync[key] = rec;
          }
          let rel;
          if (rec.rel && Math.abs(cur.x - rec.lx) < 0.0015 && Math.abs(cur.y - rec.ly) < 0.0015 && Math.abs(cur.z - rec.lz) < 0.0015) {
            // Tracking has not overwritten our write yet: reuse the raw offset (no compounding).
            rel = rec.rel;
          } else {
            rel = { x: cur.x - head.x, y: cur.y - head.y, z: cur.z - head.z };
            rec.rel = rel;
          }
          const tx = head.x + rel.x * reach;
          const ty = head.y + rel.y * reach;
          const tz = head.z + rel.z * reach;
          G.callSafe(m.setPos, tr, [G.vec(tx, ty, tz)]);
          if (!LAST_THREW) { rec.lx = tx; rec.ly = ty; rec.lz = tz; moved++; }
        }
        S.armOn = moved > 0;
        S.armSource = moved > 0 ? 'stretch' : '';
      } else {
        if (S.armOkAt) {
          invokeArm(1);
          S.armOkAt = 0;
          S.armApplied = 1;
          S.armOn = false;
        }
        if (S.armOn || Object.keys(S.armSync).length) restoreArmsStretch();
        if (S.gtArmOn || Object.keys(S.gtArm).length || S.gtMaxOff > 0) restoreGtArms();
        S.armOn = false;
        S.armSource = '';
      }
    }

    // ------------------------------------------------------------- targets
    function instancesOf(k) {
      if (!k) return [];
      const t = G.type(k);
      if (!t || t.isNull()) return [];
      let r = null;
      if (m.find) r = G.callSafe(m.find, null, [t]);
      if ((!r || r.isNull() || LAST_THREW) && m.find2) r = G.callSafe(m.find2, null, [t, G.i32(0)]);
      if ((!r || r.isNull() || LAST_THREW) && m.find3) r = G.callSafe(m.find3, null, [t, G.i32(0), G.i32(0)]);
      if (!r || r.isNull() || LAST_THREW) return [];
      let n = 0;
      try { n = r.add(ARRLEN).readU32(); } catch (e) { return []; }
      const out = [];
      for (let i = 0; i < n && i < 128; i++) {
        let o = null;
        try { o = r.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { o = null; }
        if (o && !o.isNull()) out.push(o);
      }
      return out;
    }

    // ------------------------------------------------------------ spy tools
    const FBUF = Memory.alloc(16);
    const SPY_OBJ = new Map();
    const SPY_HOLD = new Map();
    const FIELD_BAD = { price: 1, cost: 1, max: 1, maximum: 1, min: 1, minimum: 1, cap: 1, limit: 1, rate: 1, mult: 1, multiplier: 1, bonus: 1, icon: 1, text: 1, label: 1, ui: 1, id: 1, tier: 1, percent: 1, pct: 1, reward: 1, per: 1, time: 1, expires: 1, earned: 1, spent: 1, lifetime: 1, claimed: 1, purchased: 1, bought: 1, fee: 1, fees: 1, tax: 1, income: 1, gain: 1, sale: 1, discount: 1, goal: 1, target: 1, required: 1, needed: 1, best: 1, record: 1 };
    const SPY_MAX_CLASSES = 1500;
    const SPY_MAX_CHARS = 2000000;
    const SPY_TARGET = 1000000000;
    const SPY_CALL_MAX = 36;
    const SPY_CALL_MAX_ARGS = 6;
    const SPY_CALL_LOG = 24;
    const SPY_CALL_STR = 60;
    const DUMP_NOISE_NS = /^(UnityEngine|Unity|System|mscorlib|Mono|Microsoft|Windows|Photon|Fusion|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|DOTween|Newtonsoft|Il2Cpp|Interop|Firebase|Google|PlayFab|Pico|OpenXR|Mirror|FishNet|Steamworks|Cinemachine|Spatial|Nakama|BepInEx|MelonLoader|JetBrains|Sirenix|DG|Cysharp|UniTask|Audio|Render|UI|MessagePack|YamlDotNet|BouncyCastle|ICSharpCode|Sentry|LiteDB|SQLite|CsvHelper|GLTF|MagicLeap|Huawei|Vive|Valve|Purchasing|Localization|Addressables|Burst|Collections|Mathematics|Rendering|ShaderGraph|VisualScripting|Timeline|Tilemap|Video|Analytics|InputSystem|Accessibility)/i;
    const DUMP_GP_CLASS = /coin|money|cash|currency|wallet|balance|bolt|shop|store|price|cost|buy|purchase|reward|earn|grant|owner|moderator|modmenu|room|party|player|ape|monster|avatar|network|rpc|remote|save|profile|progress|level|rank|score|item|inventory|skin|spawn|door|ban|kick|anticheat|integrity|devtool|unlock|upgrade|trade|gift|bonus|gem|gold|token|credit|economy|quest|data|stats/i;
    const DUMP_CORE = /coin|money|currency|wallet|shop|store|grant|owner|modmenu|room|party|network|rpc|save|profile|devtool|anticheat|ban|door/i;
    const STRONG_MONEY = { coin: 1, coins: 1, money: 1, cash: 1, credit: 1, credits: 1, gold: 1, gem: 1, gems: 1, bolt: 1, bolts: 1, buck: 1, bucks: 1, wallet: 1, currency: 1, currencies: 1, dollar: 1, dollars: 1 };
    const TYPE_KIND = {
      int32: 'Int32', int: 'Int32', uint32: 'UInt32', uint: 'UInt32',
      int16: 'Int16', short: 'Int16', uint16: 'UInt16', ushort: 'UInt16',
      int64: 'Int64', long: 'Int64', uint64: 'UInt64', ulong: 'UInt64',
      byte: 'Byte', sbyte: 'SByte', single: 'Single', float: 'Single', double: 'Double'
    };
    function flatWords(name) {
      return String(name || '').replace(/([a-z0-9])([A-Z])/g, '$1 $2')
        .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
        .split(/[^A-Za-z0-9]+/).filter(Boolean).map(function (w) { return w.toLowerCase(); });
    }
    function fieldTypeName(f) {
      try {
        if (!F.fType || !F.tName) return '';
        const t = F.fType(f);
        if (!t || t.isNull()) return '';
        const sp = F.tName(t);
        if (!sp || sp.isNull()) return '';
        return sp.readUtf8String() || '';
      } catch (e) { return ''; }
    }
    function typeKind(tn) {
      const s = String(tn || '').replace(/^System\./, '');
      return TYPE_KIND[s.toLowerCase()] || '';
    }
    function fieldStatic(f) {
      try { if (F.fFlags) return ((F.fFlags(f) >>> 0) & 0x10) !== 0; } catch (e) {}
      try { return (F.fOff ? F.fOff(f) : 0) <= 0; } catch (e) { return false; }
    }
    function methodStatic(mm) {
      try {
        if (F.mFlags) {
          const p = Memory.alloc(4); p.writeU32(0);
          return ((F.mFlags(mm, p) >>> 0) & 0x10) !== 0;
        }
      } catch (e) {}
      return false;
    }
    function dumpClassOk(name, ns) {
      if (!name || name.length > 96) return false;
      if (/[<>`@$]/.test(name)) return false;
      if (/^(U3D|.*Delegate$|.*EventArgs$|.*Exception$|.*Attribute$|.*Comparer$|.*Builder$|.*Factory$|.*Pool$)/.test(name)) return false;
      if (ns && DUMP_NOISE_NS.test(ns)) return false;
      return true;
    }
    function collectGameClasses() {
      const out = [];
      const seen = new Set();
      let total = 0;
      try { refreshImages(); } catch (e) {}
      if (!F.imgCount || !F.imgClass || !F.kName) return out;
      for (let ii = 0; ii < IMGS.length; ii++) {
        let n = 0;
        try { n = F.imgCount(IMGS[ii]) >>> 0; } catch (e) { n = 0; }
        const lim = Math.min(n, 30000);
        for (let i = 0; i < lim && total < 120000; i++) {
          total++;
          let k = null;
          try { k = F.imgClass(IMGS[ii], i); } catch (e) { continue; }
          if (!k || k.isNull()) continue;
          let nm = '';
          try { const np = F.kName(k); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
          let ns = '';
          try { const sp = F.kNs ? F.kNs(k) : null; if (sp && !sp.isNull()) ns = sp.readUtf8String() || ''; } catch (e) { ns = ''; }
          if (!dumpClassOk(nm, ns)) continue;
          const key = k.toString();
          if (seen.has(key)) continue;
          seen.add(key);
          let sc = 0;
          if (!ns || /gilla/i.test(ns)) sc += 2;
          if (DUMP_GP_CLASS.test(nm)) sc += 3;
          if (DUMP_CORE.test(nm)) sc += 4;
          if (ns && DUMP_GP_CLASS.test(ns)) sc += 2;
          out.push({ k: k, name: nm, ns: ns, score: sc });
        }
      }
      out.sort(function (a, b) { return b.score - a.score || a.name.localeCompare(b.name); });
      return out;
    }
    const M_TYPE_CODE = { 2: 'B', 3: 'C', 4: 'I', 5: 'I', 6: 'I', 7: 'I', 8: 'I', 9: 'I', 10: 'J', 11: 'J', 12: 'F', 13: 'D', 14: 'S' };
    function mTypeCode(mm, i) {
      try {
        const t = F.mParam ? F.mParam(mm, i) : null;
        if (!t || t.isNull()) return 'O';
        const c = F.tType ? F.tType(t) : 0;
        return M_TYPE_CODE[c] || 'O';
      } catch (e) { return 'O'; }
    }
    function methodSig(mm, nm, argc) {
      let sig = '';
      if (argc > 0) {
        let codes = '';
        const lim = Math.min(argc, 4);
        for (let a = 0; a < lim; a++) codes += mTypeCode(mm, a);
        if (argc > 4) codes += '+';
        sig = ':' + codes;
      }
      return (methodStatic(mm) ? '*' : '') + nm + '/' + argc + sig;
    }
    function classMembers(k, maxM, maxF) {
      const out = { m: [], f: [], mMore: 0, fMore: 0 };
      const mm = maxM || 48, mf = maxF || 48;
      if (F.meths && F.mName && F.mPar) {
        const it = Memory.alloc(Process.pointerSize);
        it.writePointer(ptr(0));
        for (let i = 0; i < 600; i++) {
          let m = null;
          try { m = F.meths(k, it); } catch (e) { break; }
          if (!m || m.isNull()) break;
          let nm = '';
          try { const np = F.mName(m); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
          if (!nm || nm === '.ctor' || nm === '.cctor' || /^<|[@`]/.test(nm)) continue;
          if (out.m.length < mm) {
            let argc = 0;
            try { argc = F.mPar(m) >>> 0; } catch (e) {}
            out.m.push(methodSig(m, nm, argc));
          } else out.mMore++;
        }
      }
      if (F.flds && F.fName) {
        const it = Memory.alloc(Process.pointerSize);
        it.writePointer(ptr(0));
        for (let i = 0; i < 400; i++) {
          let f = null;
          try { f = F.flds(k, it); } catch (e) { break; }
          if (!f || f.isNull()) break;
          let nm = '';
          try { const np = F.fName(f); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
          if (!nm) continue;
          if (out.f.length < mf) out.f.push(nm + ':' + (fieldTypeName(f) || '?'));
          else out.fMore++;
        }
      }
      return out;
    }
    function gamePkg() {
      try { if (typeof GE_PKG === 'string' && GE_PKG) return GE_PKG; } catch (e) {}
      try {
        if (typeof Java !== 'undefined' && Java.available) {
          let p = '';
          const readPkg = function () {
            try {
              const a = Java.use('android.app.ActivityThread').currentApplication();
              if (a && a !== null) p = String(a.getPackageName());
            } catch (e) {}
          };
          if (typeof geWithInternal === 'function') geWithInternal(function () { Java.perform(readPkg); });
          else Java.perform(readPkg);
          return p;
        }
      } catch (e) {}
      return '';
    }
    function deliverText(text, name) {
      const out = { copied: false, path: '', dl: '' };
      try {
        if (typeof Java === 'undefined' || !Java.available) return out;
        const run = function () {
          let app = null;
          try { app = Java.use('android.app.ActivityThread').currentApplication(); } catch (e) { app = null; }
          if (!app || app === null) return;
          const JStr = Java.use('java.lang.String');
          const bytes = JStr.$new(String(text)).getBytes('UTF-8');
          try {
            const dir = app.getExternalFilesDir(null);
            const base = (dir && dir !== null) ? String(dir.getAbsolutePath()) : String(app.getApplicationContext().getFilesDir().getAbsolutePath());
            const file = Java.use('java.io.File').$new(base + '/' + name);
            const fos = Java.use('java.io.FileOutputStream').$new(file);
            try { fos.write(bytes); } finally { try { fos.close(); } catch (e2) {} }
            out.path = String(file.getAbsolutePath());
          } catch (e) {}
          try {
            const stamp = new Date().toISOString().replace(/[-:T]/g, '').slice(0, 14) + String(Math.floor(Math.random() * 900) + 100);
            const dlName = name.replace(/\.txt$/, '') + '-' + stamp + '.txt';
            const cv = Java.use('android.content.ContentValues').$new();
            cv.put('_display_name', dlName);
            cv.put('mime_type', 'text/plain');
            cv.put('relative_path', 'Download');
            const md = Java.use('android.provider.MediaStore$Downloads');
            const resolver = app.getContentResolver();
            const uri = resolver.insert(md.EXTERNAL_CONTENT_URI.value, cv);
            if (uri && uri !== null) {
              const os = resolver.openOutputStream(uri);
              if (os && os !== null) {
                try { os.write(bytes); } finally { try { os.close(); } catch (e2) {} }
                out.dl = 'Download/' + dlName;
              }
            }
          } catch (e) {}
          let clip = String(text);
          const CLIP_MAX = 160000;
          if (clip.length > CLIP_MAX) {
            const raw = CLIP_MAX - 1200;
            let cutAt = clip.lastIndexOf('\n', raw);
            if (cutAt < 1000) cutAt = raw;
            const tailAt = clip.indexOf('\n', clip.length - 1100);
            let tail = tailAt >= 0 ? clip.slice(tailAt + 1) : clip.slice(clip.length - 1000);
            if (!tail) tail = clip.slice(clip.length - 1000);
            const where = out.dl ? out.dl : out.path ? out.path : 'the game files folder';
            clip = clip.slice(0, cutAt) +
              '\n# clipboard cut at ' + cutAt + ' chars; full dump: ' + where + '\n# end of dump:\n' + tail;
          }
          const putClip = function () {
            const ctx = app.getApplicationContext();
            const cm = ctx.getSystemService('clipboard');
            if (!cm || cm === null) return false;
            const CD = Java.use('android.content.ClipData');
            cm.setPrimaryClip(CD.newPlainText('goldeneyes', JStr.$new(clip)));
            return true;
          };
          try { out.copied = putClip(); } catch (e) {
            try {
              Java.scheduleOnMainThread(function () {
                try { out.copied = putClip(); } catch (e2) {}
              });
            } catch (e2) {}
          }
        };
        try {
          if (typeof geWithInternal === 'function') geWithInternal(function () { Java.perform(run); });
          else Java.perform(run);
        } catch (e) {}
      } catch (e) {}
      return out;
    }
    function sendChunks(tag, text, maxChunks) {
      try {
        const lines = String(text).split('\n');
        let buf = '', sent = 0;
        const lim = maxChunks || 40;
        for (let i = 0; i < lines.length; i++) {
          const line = lines[i];
          if (buf && buf.length + line.length + 1 > 3400) {
            send(tag + ' ' + buf);
            sent++;
            if (sent >= lim) return;
            buf = '';
          }
          buf += (buf ? '\n' : '') + line;
        }
        if (buf && sent < lim) send(tag + ' ' + buf);
      } catch (e) {}
    }
    function buildHooksDump() {
      const list = collectGameClasses();
      const lines = [];
      lines.push('GE HOOK DUMP v1');
      lines.push('pkg=' + (gamePkg() || '?') + ' images=' + IMGS.length + ' game_classes=' + list.length);
      lines.push('# [hook] class ns=... fields=Name:Type,... methods=[*]Name/argc[:types] (B bool,I int,J long,F float,D double,C char,S string,O other; * static; + more params)');
      let shown = 0, chars = lines.join('\n').length, cut = false;
      for (let i = 0; i < list.length && shown < SPY_MAX_CLASSES; i++) {
        const c = list[i];
        const mem = classMembers(c.k, 260, 160);
        if (!mem.m.length && !mem.f.length) continue;
        const fs = mem.f.length ? mem.f.join(',') + (mem.fMore ? ',+' + mem.fMore : '') : '-';
        const ms = mem.m.length ? mem.m.join(',') + (mem.mMore ? ',+' + mem.mMore : '') : '-';
        const line = '[hook] ' + c.name + ' ns=' + (c.ns || '-') + ' fields=' + fs + ' methods=' + ms;
        if (chars + line.length + 1 > SPY_MAX_CHARS) { cut = true; break; }
        lines.push(line); chars += line.length + 1; shown++;
      }
      if (cut || list.length > shown) lines.push('# truncated: shown ' + shown + ' of ' + list.length + ' classes');
      return { text: lines.join('\n'), scanned: list.length, shown: shown, images: IMGS.length };
    }
    function dumpGameHooksNow() {
      let r = null;
      try { r = buildHooksDump(); } catch (e) { say('dump failed'); try { send('[goldeneyes] dump failed ' + e); } catch (e2) {} return null; }
      S.lastDump = r.text; S.lastDumpAt = Date.now();
      const del = deliverText(r.text, 'hooks-dump.txt');
      if (!del.copied && !del.path) sendChunks('[hooks:dump]', r.text, 40);
      try {
        send('[goldeneyes:hooks] classes=' + r.shown + '/' + r.scanned + ' images=' + r.images +
          ' copied=' + (del.copied ? 1 : 0) + ' file=' + (del.path || '-') + ' download=' + (del.dl || '-'));
      } catch (e) {}
      const tail = del.copied && (del.path || del.dl) ? ' copied+file' : del.copied ? ' copied' : (del.path || del.dl) ? ' saved' : ' logged';
      say('hooks ' + r.shown + tail);
      return r;
    }
    function copyLastDump() {
      if (!S.lastDump) { say('dump hooks first'); return; }
      const del = deliverText(S.lastDump, 'hooks-dump.txt');
      say(del.copied ? 'dump copied' : del.dl ? 'dump saved Download' : del.path ? 'dump saved' : 'copy failed');
    }
    function moneyName(name) {
      const words = flatWords(name);
      if (!words.length) return false;
      const flat = words.join('');
      if (flat.length > 56) return false;
      const bad = /^(get|is|has|can|find|count|format|parse|show|hide|display|refresh|request|response|send|log|remove|spend|deduct|subtract|withdraw|consume|purchase|buy|pay|reset|clear|wipe|save|load|read|write|sync|ui|text|label|icon|anim|sound|audio|vfx|fx|color|colour|alpha|fill|bar|panel|button|bonus|mult|multiplier|rate|price|cost|cap|limit|max|min|maximum|minimum)$/;
      for (let i = 0; i < words.length; i++) if (bad.test(words[i])) return false;
      const verbs = { add: 1, give: 1, grant: 1, award: 1, reward: 1, earn: 1, increase: 1, deposit: 1, credit: 1, change: 1, modify: 1, set: 1, update: 1, bonus: 1, free: 1 };
      const nouns = { coin: 1, coins: 1, money: 1, cash: 1, credit: 1, credits: 1, gold: 1, gem: 1, gems: 1, bolt: 1, bolts: 1, buck: 1, bucks: 1, wallet: 1, currency: 1, currencies: 1, balance: 1, balances: 1, dollar: 1, dollars: 1 };
      let verb = false;
      for (let i = 0; i < words.length && i < 5; i++) {
        if (verbs[words[i]]) { verb = true; continue; }
        if (verb && nouns[words[i]]) return true;
      }
      return false;
    }
    function saveName(name) {
      const flat = String(name || '').replace(/_/g, '').toLowerCase();
      if (!flat || flat.length > 48) return false;
      if (!/^(save|persist|commit|flush|sync|store|write|checkpoint|autosave)/.test(flat)) return false;
      return !/reset|delete|remove|clear|wipe|logout|quit|exit|load|close|shutdown|restore|cancel|discard|default|setting|config|window|layout|prefab|asset|bundle/.test(flat);
    }
    function saveClassOk(cls) {
      if (/ui|menu|screen|widget|panel|prefab|layout|button|config|setting|input|language|audio|video|graphic|render|shader|texture|anim|slot|icon/i.test(cls)) return false;
      return /save|persist|data|profile|player|progress|account|wallet|currency|economy|cloud|store|game|world|stats/i.test(cls);
    }
    const CALL_HEAD = /^(rpc|cmd|server|client|remote|net|send|request|invoke|call|grant|award|give|reward|add|deposit|credit|earn|purchase|buy|spend|unlock|trade|gift|claim|collect|apply|sync|save|persist|commit|do|exec)$/;
    const CALL_RPC = /^(rpc|cmd|server|client|remote|net|send|request|invoke|call|sync|save|persist|commit)$/;
    const CALL_BAD = /^(get|set|is|has|can|find|count|format|parse|show|hide|display|refresh|log|remove|reset|clear|wipe|load|read|write|ui|text|label|icon|anim|sound|audio|vfx|fx|color|colour|alpha|fill|bar|panel|button|bonus|mult|multiplier|rate|price|cost|cap|limit|max|min|maximum|minimum|position|rotation|velocity|speed|health|damage|jump|move|input|state|timer|time|index|id|name|type|slot|level|xp|prefab|layout|asset|bundle)$/;
    const CALL_TOPIC = /coin|money|cash|currency|wallet|balance|bolt|shop|store|inventory|reward|economy|trade|gift|bank|account|save|persist|network|rpc|remote|room|party|server|client|sync|grant|unlock|purchase|spend|deposit|credit|earn|buy/;
    const CALL_CLS = /coin|money|cash|currency|wallet|balance|bolt|shop|store|inventory|reward|economy|trade|gift|bank|account|profile|save|network|rpc|remote|room|party|player|game|data|stats|dev|tool/i;
    function gameCallName(name, cls) {
      const ws = flatWords(name);
      if (ws.length < 2) return false;
      if (!CALL_HEAD.test(ws[0])) return false;
      for (let i = 0; i < ws.length; i++) if (CALL_BAD.test(ws[i])) return false;
      if (!CALL_CLS.test(String(cls || ''))) return false;
      if (CALL_TOPIC.test(ws.join(''))) return true;
      return CALL_RPC.test(ws[0]);
    }
    function moneyWord(name, cls) {
      const ws = flatWords(name);
      for (let i = 0; i < ws.length; i++) if (FIELD_BAD[ws[i]]) return false;
      for (let i = 0; i < ws.length; i++) if (STRONG_MONEY[ws[i]]) return true;
      if (!/wallet|currency|economy|shop|store|save|profile|player|account|bank|money|coin|cash|credit|gold|gem|bolt|buck|stats/i.test(String(cls || ''))) return false;
      for (let i = 0; i < ws.length; i++) {
        if (ws[i] === 'balance' || ws[i] === 'balances' || ws[i] === 'token' || ws[i] === 'tokens') return true;
      }
      return false;
    }
    function colName(v) { try { return String(v.getClass().getName()); } catch (e) { return ''; } }
    function prefsScan() {
      const out = [];
      try {
        if (typeof Java === 'undefined' || !Java.available) return out;
        const run = function () {
          let app = null;
          try { app = Java.use('android.app.ActivityThread').currentApplication(); } catch (e) { app = null; }
          if (!app || app === null) return;
          let pkg = '';
          try { pkg = String(app.getPackageName()); } catch (e) { pkg = ''; }
          if (!pkg) return;
          const names = [pkg + '.v2.playerprefs', pkg + '.playerprefs'];
          const seen = {};
          for (let ni = 0; ni < names.length; ni++) {
            try {
              const fp = String(app.getApplicationInfo().dataDir) + '/shared_prefs/' + names[ni] + '.xml';
              if (!Java.use('java.io.File').$new(fp).exists()) continue;
            } catch (e) { continue; }
            let map = null;
            try { map = app.getSharedPreferences(names[ni], 0).getAll(); } catch (e) { map = null; }
            if (!map || map === null) continue;
            try {
              const it = map.entrySet().iterator();
              let guard = 0;
              while (it.hasNext() && guard++ < 4000) {
                const ent = it.next();
                const key = String(ent.getKey());
                if (!key || seen[key]) continue;
                const v = ent.getValue();
                const cn = v ? colName(v) : '';
                let kind = '';
                if (cn === 'java.lang.Integer') kind = 'Int';
                else if (cn === 'java.lang.Float') kind = 'Float';
                else if (cn === 'java.lang.Long') kind = 'Long';
                else if (cn === 'java.lang.Double') kind = 'Double';
                else if (cn === 'java.lang.String' && /^-?[0-9]+(\.[0-9]+)?$/.test(String(v))) kind = 'String';
                if (!kind || !moneyWord(key, 'PlayerPrefs')) continue;
                seen[key] = 1;
                out.push({ key: key, kind: kind, file: names[ni], orig: String(v) });
              }
            } catch (e) {}
          }
        };
        try {
          if (typeof geWithInternal === 'function') geWithInternal(function () { Java.perform(run); });
          else Java.perform(run);
        } catch (e) {}
      } catch (e) {}
      return out;
    }
    function ensurePrefs(force) {
      const now = Date.now();
      if (!force && S.spy.prefsAt && now - S.spy.prefsAt < 4000) return S.spy.prefs || [];
      const prev = S.spy.prefs || [];
      const next = prefsScan();
      // While the lock is on, disk holds the locked values, not the originals.
      // Keep the original values already saved so restore writes the real ones.
      if (S.spy.prefsDirty && prev.length) {
        for (let i = 0; i < next.length; i++) {
          for (let j = 0; j < prev.length; j++) {
            if (prev[j].file === next[i].file && prev[j].key === next[i].key) {
              next[i].orig = prev[j].orig;
              break;
            }
          }
        }
      }
      S.spy.prefs = next;
      S.spy.prefsAt = now;
      return S.spy.prefs;
    }
    function prefTarget(p, restore) {
      if (!restore) return p.kind === 'String' ? '999999999' : 999999999;
      if (p.orig === undefined || p.orig === null) return null;
      if (p.kind === 'String') return String(p.orig);
      const n = Number(p.orig);
      if (!isFinite(n)) return null;
      if (p.kind === 'Int' || p.kind === 'Long') return Math.trunc(n);
      return n;
    }
    function prefsWrite(restore) {
      if (restore && !S.spy.prefsDirty) return 0;
      const list = ensurePrefs(false);
      if (!list.length) return 0;
      let n = 0;
      const left = [];
      const pk = cls('UnityEngine', 'PlayerPrefs');
      for (let i = 0; i < list.length; i++) {
        const p = list[i];
        const val = prefTarget(p, !!restore);
        if (val === null) continue;
        let ok = false;
        if (pk && p.kind === 'Int') {
          const mm = G.meth(pk, 'SetInt', 2);
          if (mm) { G.callSafe(mm, null, [jstr(p.key), G.i32(val)]); ok = !LAST_THREW; }
        } else if (pk && p.kind === 'Float') {
          const mm = G.meth(pk, 'SetFloat', 2);
          if (mm) { G.callSafe(mm, null, [jstr(p.key), G.f32(val)]); ok = !LAST_THREW; }
        } else if (pk && p.kind === 'String') {
          const mm = G.meth(pk, 'SetString', 2);
          if (mm) { G.callSafe(mm, null, [jstr(p.key), jstr(String(val))]); ok = !LAST_THREW; }
        }
        if (ok) n++; else left.push({ p: p, v: val });
      }
      if (n > 0 && pk) {
        const sm = G.meth(pk, 'Save', 0);
        if (sm) G.callSafe(sm, null, []);
      }
      if (left.length) {
        let jn = 0;
        try {
          if (typeof Java !== 'undefined' && Java.available) {
            const run = function () {
              let app = null;
              try { app = Java.use('android.app.ActivityThread').currentApplication(); } catch (e) { app = null; }
              if (!app || app === null) return;
              const edits = {};
              for (let i = 0; i < left.length; i++) {
                const p = left[i].p, v = left[i].v;
                const fk = p.file || '';
                if (!fk) continue;
                let ed = edits[fk];
                if (!ed) {
                  try { ed = app.getSharedPreferences(p.file, 0).edit(); edits[fk] = ed; } catch (e) { ed = null; }
                }
                if (!ed || ed === null) continue;
                try {
                  if (p.kind === 'Int') ed.putInt(p.key, v);
                  else if (p.kind === 'Long') ed.putLong(p.key, v);
                  else if (p.kind === 'Float') ed.putFloat(p.key, v);
                  else if (p.kind === 'Double') ed.putDouble(p.key, v);
                  else if (p.kind === 'String') ed.putString(p.key, String(v));
                  else continue;
                  jn++;
                } catch (e) {}
              }
              for (const fk in edits) { try { edits[fk].commit(); } catch (e) {} }
            };
            try {
              if (typeof geWithInternal === 'function') geWithInternal(function () { Java.perform(run); });
              else Java.perform(run);
            } catch (e) {}
          }
        } catch (e) {}
        n += jn;
      }
      if (restore) { if (list.length && n >= list.length) S.spy.prefsDirty = false; }
      else if (n > 0) S.spy.prefsDirty = true;
      return n;
    }
    function putNum(kind, val) {
      FBUF.writeS64(0); FBUF.add(8).writeS64(0);
      const v = Number(val) || 0;
      if (kind === 'Int32') FBUF.writeS32(v | 0);
      else if (kind === 'UInt32') FBUF.writeU32(v >>> 0);
      else if (kind === 'Int16') FBUF.writeS16(v);
      else if (kind === 'UInt16') FBUF.writeU16(v);
      else if (kind === 'Byte') FBUF.writeU8(v & 255);
      else if (kind === 'SByte') FBUF.writeS8(v);
      else if (kind === 'Int64') FBUF.writeS64(v);
      else if (kind === 'UInt64') FBUF.writeU64(v);
      else if (kind === 'Single') FBUF.writeFloat(v);
      else if (kind === 'Double') FBUF.writeDouble(v);
      else return false;
      return true;
    }
    function getNum(kind) {
      if (kind === 'Int32') return FBUF.readS32();
      if (kind === 'UInt32') return FBUF.readU32();
      if (kind === 'Int16') return FBUF.readS16();
      if (kind === 'UInt16') return FBUF.readU16();
      if (kind === 'Byte') return FBUF.readU8();
      if (kind === 'SByte') return FBUF.readS8();
      if (kind === 'Int64' || kind === 'UInt64') { try { return FBUF.readS64().toNumber(); } catch (e) { return 0; } }
      if (kind === 'Single') return FBUF.readFloat();
      if (kind === 'Double') return FBUF.readDouble();
      return 0;
    }
    function targetFor(kind) {
      if (kind === 'Int16') return 32000;
      if (kind === 'UInt16') return 65000;
      if (kind === 'Byte') return 255;
      if (kind === 'SByte') return 120;
      return SPY_TARGET;
    }
    function fieldRead(fd) {
      if (!putNum(fd.kind, 0)) return null;
      try {
        if (fd.static) { if (!F.fSGet) return null; F.fSGet(fd.f, FBUF); }
        else { if (!F.fGet || !fd.obj) return null; F.fGet(fd.obj, fd.f, FBUF); }
        return getNum(fd.kind);
      } catch (e) { return null; }
    }
    function fieldWrite(fd, val) {
      if (!putNum(fd.kind, val)) return false;
      try {
        if (fd.static) { if (!F.fSSet) return false; F.fSSet(fd.f, FBUF); return true; }
        if (!F.fSet || !fd.obj) return false;
        F.fSet(fd.obj, fd.f, FBUF);
        return true;
      } catch (e) { return false; }
    }
    function directInstanceFor(k) {
      try { const a = instancesOf(k); if (a.length) return a[0]; } catch (e) {}
      const fnames = ['Instance', 'instance', '_instance', 'Current', 'current', 'Local', 'local', 'Main', 'main', 'Singleton', '_singleton'];
      if (F.fFrom && F.fSGet) {
        for (let i = 0; i < fnames.length; i++) {
          try {
            const f = F.fFrom(k, cstr(fnames[i]));
            if (!f || f.isNull()) continue;
            FBUF.writeS64(0); FBUF.add(8).writeS64(0);
            F.fSGet(f, FBUF);
            const p = FBUF.readPointer();
            if (p && !p.isNull()) return p;
          } catch (e) {}
        }
      }
      const gnames = ['get_Instance', 'get_instance', 'get_Current', 'get_current', 'get_Local', 'get_local', 'get_Main', 'get_main'];
      for (let i = 0; i < gnames.length; i++) {
        const mm = G.meth(k, gnames[i], 0);
        if (!mm) continue;
        const r = G.callSafe(mm, null, []);
        if (r && !r.isNull() && !LAST_THREW) return r;
      }
      return null;
    }
    function fieldTypeClass(f) {
      try {
        if (!F.fType || !F.tClass) return null;
        const t = F.fType(f);
        if (!t || t.isNull()) return null;
        const c = F.tClass(t);
        return c && !c.isNull() ? c : null;
      } catch (e) { return null; }
    }
    function holderInstance(hk) {
      const key = hk.toString();
      const now = Date.now();
      const hit = SPY_HOLD.get(key);
      if (hit && now - hit.at < 4000) return hit.o;
      const o = directInstanceFor(hk);
      SPY_HOLD.set(key, { o: o, at: now });
      return o;
    }
    function findHolderRef(k) {
      const list = S.spy.holders || [];
      if (!F.flds || !F.fName || !F.fType || !F.tClass) return null;
      for (let hi = 0; hi < list.length && hi < 32; hi++) {
        const hk = list[hi].k;
        if (!hk || hk.equals(k)) continue;
        const ho = holderInstance(hk);
        const it = Memory.alloc(Process.pointerSize);
        it.writePointer(ptr(0));
        for (let i = 0; i < 120; i++) {
          let f = null;
          try { f = F.flds(hk, it); } catch (e) { break; }
          if (!f || f.isNull()) break;
          const tc = fieldTypeClass(f);
          if (!tc || !tc.equals(k)) continue;
          const st = fieldStatic(f);
          if (!st && !ho) continue;
          try {
            FBUF.writeS64(0); FBUF.add(8).writeS64(0);
            if (st) { if (!F.fSGet) continue; F.fSGet(f, FBUF); }
            else { if (!F.fGet) continue; F.fGet(ho, f, FBUF); }
            const p = FBUF.readPointer();
            if (p && !p.isNull()) return p;
          } catch (e) {}
        }
      }
      return null;
    }
    function instanceFor(k) {
      const direct = directInstanceFor(k);
      if (direct) return direct;
      try { return findHolderRef(k); } catch (e) { return null; }
    }
    function objFor(k, force) {
      const key = k ? k.toString() : '';
      if (!key) return null;
      const now = Date.now();
      const hit = SPY_OBJ.get(key);
      if (!force && hit && now - hit.at < 3000) return hit.o;
      const o = instanceFor(k);
      SPY_OBJ.set(key, { o: o, at: now });
      return o;
    }
    function numArgOf(pt, val) {
      if (pt === 8 || pt === 9) return G.i32(val);
      if (pt === 10 || pt === 11) return (G.i64 ? G.i64(val) : G.i32(val));
      if (pt === 12) return G.f32(val);
      if (pt === 13) return (G.f64 ? G.f64(val) : null);
      return null;
    }
    function paramKind(pt) {
      if (pt === 8 || pt === 9) return 'Int32';
      if (pt === 10 || pt === 11) return 'Int64';
      if (pt === 12) return 'Single';
      if (pt === 13) return 'Double';
      return '';
    }
    function callTypeName(pt) {
      if (pt === 2) return 'bool';
      if (pt === 3) return 'char';
      if (pt === 4) return 'i8';
      if (pt === 5) return 'u8';
      if (pt === 6) return 'i16';
      if (pt === 7) return 'u16';
      if (pt === 8) return 'int';
      if (pt === 9) return 'uint';
      if (pt === 10) return 'long';
      if (pt === 11) return 'ulong';
      if (pt === 12) return 'float';
      if (pt === 13) return 'double';
      if (pt === 14) return 'string';
      return 'obj';
    }
    function gameCallTypeList(nn) {
      if (!nn || !nn.argc) return '-';
      const arr = nn.ptypes || [];
      let s = '';
      for (let i = 0; i < arr.length; i++) s += (s ? ',' : '') + callTypeName(arr[i]);
      if (nn.argc > arr.length) s += (s ? ',+' : '+');
      return s || '-';
    }
    function ensureSpyScan(force) {
      const now = Date.now();
      if (!force && S.spy.scanDone && (S.spy.grant.length || S.spy.fields.length || S.spy.saves.length || (S.spy.net && S.spy.net.length) || (S.spy.prefs && S.spy.prefs.length))) return S.spy;
      if (!force && S.spy.scanAt && now - S.spy.scanAt < 4000) return S.spy;
      if (force) detachSpyHooks();
      S.spy.scanAt = now;
      const list = collectGameClasses();
      const grants = [], fields = [], saves = [], net = [], moneyCls = {};
      const holders = [];
      for (let hi = 0; hi < list.length && hi < SPY_MAX_CLASSES && holders.length < 32; hi++) {
        const hc = list[hi];
        if (/manager|player|profile|wallet|save|data|game|inventory|stats|economy|shop|store|local|main|controller|system|account|bank/i.test(hc.name) &&
            !/ui|menu|screen|widget|panel|prefab|layout|button|config|setting/i.test(hc.name)) {
          holders.push({ k: hc.k, name: hc.name });
        }
      }
      let scanned = 0;
      for (let ci = 0; ci < list.length && ci < SPY_MAX_CLASSES && scanned < 900; ci++) {
        const c = list[ci];
        scanned++;
        const k = c.k;
        const clsBad = /ui|widget|tooltip|icon|anim|sound|audio|prefab|layout|button|panel|screen/i.test(c.name);
        if (F.meths && F.mName && F.mPar) {
          const it = Memory.alloc(Process.pointerSize);
          it.writePointer(ptr(0));
          for (let i = 0; i < 800; i++) {
            let mm = null;
            try { mm = F.meths(k, it); } catch (e) { break; }
            if (!mm || mm.isNull()) break;
            let nm = '';
            try { const np = F.mName(mm); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
            if (!nm || /^<|[@`]/.test(nm) || nm === '.ctor' || nm === '.cctor') continue;
            let argc = 0;
            try { argc = F.mPar(mm) >>> 0; } catch (e) { argc = 0; }
            if (!clsBad && argc === 1 && moneyName(nm) && grants.length < 80) {
              const pt = paramType(mm, 0);
              const pk = paramKind(pt);
              if (pk) {
                grants.push({ k: k, cls: c.name, mm: mm, name: nm, ptype: pt, pkind: pk, static: methodStatic(mm), hooked: false, hook: null });
                moneyCls[c.name] = 1;
              }
            }
            if (argc === 0 && saveName(nm) && saves.length < 120) {
              saves.push({ k: k, cls: c.name, mm: mm, name: nm, static: methodStatic(mm) });
            }
            if (!clsBad && net.length < SPY_CALL_MAX && gameCallName(nm, c.name)) {
              const pts = [];
              const lim = Math.min(argc, SPY_CALL_MAX_ARGS);
              let valueArg = false;
              for (let a = 0; a < lim; a++) {
                const pt = paramType(mm, a);
                if (paramIsValueArg(mm, a, pt)) { valueArg = true; break; }
                pts.push(pt);
              }
              if (!valueArg) net.push({ k: k, cls: c.name, mm: mm, name: nm, argc: argc, ptypes: pts, static: methodStatic(mm), hooked: false, hook: null });
            }
          }
        }
        if (F.flds && F.fName && fields.length < 120) {
          const it = Memory.alloc(Process.pointerSize);
          it.writePointer(ptr(0));
          for (let i = 0; i < 500 && fields.length < 120; i++) {
            let f = null;
            try { f = F.flds(k, it); } catch (e) { break; }
            if (!f || f.isNull()) break;
            let nm = '';
            try { const np = F.fName(f); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
            if (!nm || !moneyWord(nm, c.name)) continue;
            const kind = typeKind(fieldTypeName(f));
            if (!kind) continue;
            fields.push({ k: k, cls: c.name, f: f, name: nm, kind: kind, static: fieldStatic(f), obj: null, orig: undefined, value: undefined, ok: false });
            moneyCls[c.name] = 1;
          }
        }
      }
      const finals = [];
      for (let i = 0; i < saves.length && finals.length < 60; i++) {
        const s = saves[i];
        if (moneyCls[s.cls] || saveClassOk(s.cls)) finals.push(s);
      }
      S.spy.classes = scanned;
      S.spy.grant = grants;
      S.spy.fields = fields;
      S.spy.saves = finals;
      S.spy.net = net;
      S.spy.netLog = [];
      S.spy.netCalls = 0;
      S.spy.holders = holders;
      S.spy.prefs = ensurePrefs(true);
      S.spy.scanDone = true;
      S.spy.calls = 0;
      S.spy.last = '';
      return S.spy;
    }
    function applyMoneyFields() {
      let n = 0;
      for (let i = 0; i < S.spy.fields.length; i++) {
        const fd = S.spy.fields[i];
        if (!fd.static) {
          fd.obj = objFor(fd.k);
          if (!fd.obj) { fd.ok = false; continue; }
        } else fd.obj = null;
        if (fd.orig === undefined) {
          const cur = fieldRead(fd);
          if (cur !== null) fd.orig = cur;
        }
        const tv = targetFor(fd.kind);
        if (fieldWrite(fd, tv)) { fd.ok = true; fd.value = tv; n++; } else fd.ok = false;
      }
      return n;
    }
    function moneySave(quiet) {
      ensureSpyScan();
      let ok = 0;
      for (let i = 0; i < S.spy.saves.length; i++) {
        const s = S.spy.saves[i];
        let obj = null;
        if (!s.static) { obj = objFor(s.k); if (!obj) continue; }
        G.callSafe(s.mm, obj, []);
        if (!LAST_THREW) ok++;
      }
      let prefs = false;
      try {
        const pk = cls('UnityEngine', 'PlayerPrefs');
        const pm = pk ? G.meth(pk, 'Save', 0) : null;
        if (pm) { G.callSafe(pm, null, []); if (!LAST_THREW) prefs = true; }
      } catch (e) {}
      let pp = 0;
      try { pp = prefsWrite(false); } catch (e) { pp = 0; }
      S.spy.lastSave = { ok: ok, prefs: prefs, prefsSet: pp, at: Date.now() };
      S.spy.saveAt = S.spy.lastSave.at;
      if (!quiet) say(ok || pp ? ('save h' + ok + ' p' + pp) : prefs ? 'prefs saved' : 'no save hook');
      return ok;
    }
    function moneyGrant(quiet) {
      ensureSpyScan();
      let mok = 0;
      for (let i = 0; i < S.spy.grant.length; i++) {
        const g = S.spy.grant[i];
        let obj = null;
        if (!g.static) { obj = objFor(g.k); if (!obj) continue; }
        const arg = numArgOf(g.ptype, targetFor(g.pkind));
        if (!arg) continue;
        G.callSafe(g.mm, obj, [arg]);
        if (!LAST_THREW) mok++;
      }
      const fset = applyMoneyFields();
      const sv = moneySave(true);
      const pp = S.spy.lastSave ? (S.spy.lastSave.prefsSet || 0) : 0;
      S.spy.lastGrant = { m: mok, f: fset, s: sv, p: pp, at: Date.now() };
      if (!quiet) say('money m' + mok + ' f' + fset + ' s' + sv + ' p' + pp);
      return S.spy.lastGrant;
    }
    function detachSpyHooks() {
      if (!S.spy) return;
      const hs = S.spy.hooks || [];
      for (let i = 0; i < hs.length; i++) { try { hs[i].detach(); } catch (e) {} }
      S.spy.hooks = [];
      const gs = S.spy.grant || [];
      for (let i = 0; i < gs.length; i++) { gs[i].hooked = false; gs[i].hook = null; }
      const ns = S.spy.net || [];
      for (let i = 0; i < ns.length; i++) { ns[i].hooked = false; ns[i].hook = null; }
    }
    function int64ArgStr(arg) {
      let s = '';
      try { s = arg.toString(10); } catch (e) { return '?'; }
      try {
        if (typeof BigInt === 'function' && /^\d+$/.test(s)) {
          let v = BigInt(s);
          if (v >= BigInt('0x8000000000000000')) v -= BigInt('0x10000000000000000');
          return v.toString();
        }
      } catch (e) {}
      return s;
    }
    function uint64ArgStr(arg) {
      let s = '';
      try { s = arg.toString(10); } catch (e) { return '?'; }
      try {
        if (typeof BigInt === 'function' && /^-?\d+$/.test(s)) {
          let v = BigInt(s);
          const mod = BigInt('0x10000000000000000');
          if (v < BigInt('0')) v += mod;
          if (v < BigInt('0') || v >= mod) v %= mod;
          if (v < BigInt('0')) v += mod;
          return v.toString();
        }
      } catch (e) {}
      return s;
    }
    function fpArgStr(ctx, pt, fi) {
      try {
        if (!ctx) return '?';
        const direct = ctx[pt === 12 ? ('s' + fi) : ('d' + fi)];
        if (typeof direct === 'number') return String(direct);
        const q = ctx['q' + fi] || ctx['xmm' + fi];
        if (q) {
          const dv = new DataView(q);
          return String(pt === 12 ? dv.getFloat32(0, true) : dv.getFloat64(0, true));
        }
      } catch (e) {}
      return '?';
    }
    function spyPtrStr(arg) {
      try {
        if (!arg) return '?';
        if (typeof arg.isNull === 'function' && arg.isNull()) return 'null';
        const s = String(arg);
        return s || '?';
      } catch (e) { return '?'; }
    }
    function spyStrArg(arg, max) {
      try {
        if (!arg) return '?';
        if (typeof arg.isNull === 'function' && arg.isNull()) return 'null';
        const lim = max || SPY_CALL_STR;
        let len = 0;
        try { len = arg.add(STRLEN).readS32(); } catch (e) { return '?'; }
        if (!(len >= 0)) return '?';
        const take = Math.min(len, lim);
        let s = '';
        if (take > 0) {
          try { s = arg.add(STRCH).readUtf16String(take) || ''; } catch (e) { return '?'; }
        }
        if (len > take) s += '...';
        try { return JSON.stringify(s); } catch (e) { return '"?"'; }
      } catch (e) { return '?'; }
    }
    function readHookArg(pt, arg, ctx, fpIdx) {
      try {
        if (pt === 2) {
          if (!arg) return '?';
          return (arg.toInt32() & 0xff) !== 0 ? 'true' : 'false';
        }
        if (pt === 3) {
          if (!arg) return '?';
          return JSON.stringify(String.fromCharCode(arg.toInt32() & 0xffff));
        }
        if (pt === 4) return arg ? String((arg.toInt32() << 24) >> 24) : '?';
        if (pt === 5) return arg ? String(arg.toInt32() & 0xff) : '?';
        if (pt === 6) return arg ? String((arg.toInt32() << 16) >> 16) : '?';
        if (pt === 7) return arg ? String(arg.toInt32() & 0xffff) : '?';
        if (pt === 8) return arg ? String(arg.toInt32()) : '?';
        if (pt === 9) return arg ? String(arg.toInt32() >>> 0) : '?';
        if (pt === 10) return arg ? int64ArgStr(arg) : '?';
        if (pt === 11) return arg ? uint64ArgStr(arg) : '?';
        if (pt === 12 || pt === 13) return fpArgStr(ctx, pt, fpIdx || 0);
        if (pt === 14) return spyStrArg(arg, SPY_CALL_STR);
        return spyPtrStr(arg);
      } catch (e) { return '?'; }
    }
    function spyHookMoney() {
      ensureSpyScan();
      if (typeof Interceptor === 'undefined') return -1;
      let total = 0;
      for (let i = 0; i < S.spy.grant.length; i++) {
        const g = S.spy.grant[i];
        if (g.hooked) { total++; continue; }
        let mp = null;
        try { mp = g.mm.readPointer(); } catch (e) { mp = null; }
        if (!mp || mp.isNull()) continue;
        let executable = true;
        try {
          if (typeof Process.findRangeByAddress === 'function') {
            const rg = Process.findRangeByAddress(mp);
            if (!rg || !/x/.test(rg.protection || '')) executable = false;
          }
        } catch (e) {}
        if (!executable) continue;
        try {
          const idx = g.static ? 0 : 1;
          const pt = g.ptype;
          const label = g.cls + '.' + g.name;
          const h = Interceptor.attach(mp, {
            onEnter: function (args) {
              try {
                S.spy.calls++;
                let val = '';
                try {
                  if (pt === 8 || pt === 9) val = String(args[idx].toInt32());
                  else if (pt === 10 || pt === 11) val = int64ArgStr(args[idx]);
                  else if (pt === 12 || pt === 13) val = fpArgStr(this.context, pt, 0);
                } catch (e) { val = '?'; }
                S.spy.last = label + '(' + val + ')';
                S.spy.lastAt = Date.now();
                const ev = S.spy.events || (S.spy.events = []);
                ev.push(S.spy.last);
                if (ev.length > 16) ev.shift();
                if (S.spy.calls <= 12 || S.spy.calls % 50 === 0) {
                  try { send('[goldeneyes:spy] ' + S.spy.last); } catch (e) {}
                }
              } catch (e) {}
            }
          });
          S.spy.hooks.push(h);
          g.hook = h; g.hooked = true; total++;
        } catch (e) { g.hook = null; }
      }
      return total;
    }
    function spyHookNet() {
      ensureSpyScan();
      if (typeof Interceptor === 'undefined') return -1;
      const list = S.spy.net || [];
      let total = 0;
      for (let i = 0; i < list.length; i++) {
        const n = list[i];
        if (n.hooked) { total++; continue; }
        let mp = null;
        try { mp = n.mm.readPointer(); } catch (e) { mp = null; }
        if (!mp || mp.isNull()) continue;
        let executable = true;
        try {
          if (typeof Process.findRangeByAddress === 'function') {
            const rg = Process.findRangeByAddress(mp);
            if (!rg || !/x/.test(rg.protection || '')) executable = false;
          }
        } catch (e) {}
        if (!executable) continue;
        try {
          const ptypes = n.ptypes || [];
          const argc = n.argc || 0;
          const base = n.static ? 0 : 1;
          const label = n.cls + '.' + n.name;
          const h = Interceptor.attach(mp, {
            onEnter: function (args) {
              try {
                const vals = [];
                let gp = base, fp = 0;
                for (let a = 0; a < ptypes.length; a++) {
                  const pt = ptypes[a];
                  if (pt === 12 || pt === 13) {
                    vals.push(readHookArg(pt, null, this.context, fp));
                    fp++;
                  } else {
                    vals.push(readHookArg(pt, args[gp], this.context, fp));
                    gp++;
                  }
                }
                if (argc > ptypes.length) vals.push('...');
                S.spy.netCalls = (S.spy.netCalls || 0) + 1;
                const ev = S.spy.netLog || (S.spy.netLog = []);
                ev.push(label + '(' + vals.join(',') + ')');
                if (ev.length > SPY_CALL_LOG) ev.shift();
                if (S.spy.netCalls <= 12 || S.spy.netCalls % 50 === 0) {
                  try { send('[goldeneyes:calls] ' + ev[ev.length - 1]); } catch (e) {}
                }
              } catch (e) {}
            }
          });
          S.spy.hooks.push(h);
          n.hook = h; n.hooked = true; total++;
        } catch (e) { n.hook = null; }
      }
      return total;
    }
    function spyReportText() {
      ensureSpyScan();
      const lines = [];
      lines.push('GE MONEY SPY v1');
      lines.push('pkg=' + (gamePkg() || '?') + ' scanned=' + (S.spy.classes || 0) + ' grant=' + S.spy.grant.length + ' fields=' + S.spy.fields.length + ' save=' + S.spy.saves.length + ' game=' + (S.spy.net ? S.spy.net.length : 0) + ' prefs=' + (S.spy.prefs ? S.spy.prefs.length : 0));
      lines.push('# local best-effort scan; server-side currencies may reject or not save');
      lines.push('# [money-method] Class.Method/1 type=... static=... hooked=...');
      for (let i = 0; i < S.spy.grant.length; i++) {
        const g = S.spy.grant[i];
        lines.push('[money-method] ' + g.cls + '.' + g.name + '/1 type=' + g.pkind + ' static=' + (g.static ? 'yes' : 'no') + ' hooked=' + (g.hooked ? 'yes' : 'no'));
      }
      lines.push('# [money-field] Class.field:Type static=... value=... orig=...');
      for (let i = 0; i < S.spy.fields.length; i++) {
        const fd = S.spy.fields[i];
        let cur = '';
        if (fd.static || fd.obj) cur = String(fieldRead(fd));
        lines.push('[money-field] ' + fd.cls + '.' + fd.name + ':' + fd.kind + ' static=' + (fd.static ? 'yes' : 'no') + ' value=' + (cur === '' ? '?' : cur) + ' orig=' + (fd.orig === undefined ? '?' : String(fd.orig)) + ' set=' + (fd.ok ? 'yes' : 'no'));
      }
      for (let i = 0; i < S.spy.saves.length; i++) {
        const s = S.spy.saves[i];
        lines.push('[save-method] ' + s.cls + '.' + s.name + '/0 static=' + (s.static ? 'yes' : 'no'));
      }
      const pl = S.spy.prefs || [];
      lines.push('# [money-pref] Key:Kind (saved game currency keys)');
      for (let i = 0; i < pl.length; i++) lines.push('[money-pref] ' + pl[i].key + ':' + pl[i].kind + ' orig=' + (pl[i].orig === undefined ? '?' : pl[i].orig));
      const nv = S.spy.net || [];
      lines.push('# game-call spy hooks up to ' + SPY_CALL_MAX + ' matched action methods (0, 1, 2, 3+ args) with bool/char/int/float/double/string/object/pointer args; methods with by-value struct/enum args in the first ' + SPY_CALL_MAX_ARGS + ' args are skipped; other methods are not hooked');
      lines.push('# [game-call] logs up to the first ' + SPY_CALL_MAX_ARGS + ' args per call and keeps the last ' + SPY_CALL_LOG + ' calls; ... marks args not shown; ? = value not readable; calls= counts all hooked calls');
      lines.push('# values: bool=true/false; char="c"; string="text" (cut at ' + SPY_CALL_STR + ' chars); object=0x... or null; numbers are decimal');
      lines.push('# [game-method] Class.Method/argc type=t1,t2,... static=... hooked=...; type=- means no args; + means more args after ' + SPY_CALL_MAX_ARGS);
      lines.push('# types: bool, char, i8, u8, i16, u16, int, uint, long, ulong, float, double, string, obj (object pointer/other)');
      for (let i = 0; i < nv.length; i++) {
        const nn = nv[i];
        lines.push('[game-method] ' + nn.cls + '.' + nn.name + '/' + nn.argc + ' type=' + gameCallTypeList(nn) + ' static=' + (nn.static ? 'yes' : 'no') + ' hooked=' + (nn.hooked ? 'yes' : 'no'));
      }
      const nl = S.spy.netLog || [];
      let nh = 0;
      for (let i = 0; i < nv.length; i++) if (nv[i].hooked) nh++;
      lines.push('[game-calls] hooked=' + nh + ' calls=' + (S.spy.netCalls || 0));
      for (let i = 0; i < nl.length; i++) lines.push('[game-call] ' + nl[i]);
      const ev = S.spy.events || [];
      if (ev.length) lines.push('[call-log] ' + ev.join(' | '));
      lines.push('[spy] calls=' + (S.spy.calls || 0) + ' last=' + (S.spy.last || '-') + ' locked=' + (S.tog.money_lock ? 'yes' : 'no'));
      return lines.join('\n');
    }
    function copySpyReport() {
      let text = '';
      try { text = spyReportText(); } catch (e) { say('spy report failed'); return; }
      S.spy.lastReport = text;
      const del = deliverText(text, 'money-spy.txt');
      if (!del.copied && !del.path && !del.dl) sendChunks('[spy:report]', text, 40);
      say('spy m' + S.spy.grant.length + ' f' + S.spy.fields.length + ' s' + S.spy.saves.length + ' g' + (S.spy.net ? S.spy.net.length : 0) + ' c' + (S.spy.netCalls || 0) + ' p' + (S.spy.prefs ? S.spy.prefs.length : 0) + (del.copied ? ' copied' : (del.dl || del.path) ? ' saved' : ' logged'));
    }
    function restoreMoney(quiet) {
      detachSpyHooks();
      let n = 0;
      for (let i = 0; i < S.spy.fields.length; i++) {
        const fd = S.spy.fields[i];
        if (fd.orig === undefined) continue;
        if (!fd.static) { fd.obj = objFor(fd.k, true); if (!fd.obj) continue; }
        if (fieldWrite(fd, fd.orig)) n++;
        fd.value = fd.orig; fd.ok = false;
      }
      let pn = 0;
      try { pn = prefsWrite(true); } catch (e) { pn = 0; }
      const pl = S.spy.prefs || [];
      const pMiss = !!S.spy.prefsDirty && pl.length > 0 && pn < pl.length;
      S.tog.money_lock = false;
      SPY_OBJ.clear();
      SPY_HOLD.clear();
      if (!quiet) { say('restored f' + n + ' p' + pn + (pMiss ? ' prefs partial' : '')); if (S.open) refresh(); }
      return n;
    }
    function tickMoneySpy(now) {
      if (!S.tog.money_lock) return;
      if (now - (S.spy.lockAt || 0) < 700) return;
      S.spy.lockAt = now;
      ensureSpyScan();
      applyMoneyFields();
      if (now - (S.spy.saveAt || 0) > 8000 && (S.spy.fields.length || S.spy.saves.length || (S.spy.prefs && S.spy.prefs.length))) {
        try { moneySave(true); } catch (e) {}
      }
    }
    const NOISE_NS = /^(UnityEngine|Unity|System|mscorlib|Mono|Microsoft|Windows|Photon|Fusion|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|DOTween|Newtonsoft|Il2Cpp|Interop|Firebase|Google|PlayFab|Pico|OpenXR|Mirror|FishNet|Steamworks|Cinemachine|Spatial|Nakama|BepInEx|MelonLoader|JetBrains|Sirenix|DG|Cysharp|UniTask|Audio|Render|UI)/i;
    const BAD_NAME = /rigidbody|ragdoll|rigbuilder|rigging|rigsettings|config|setting|button|menu|canvas|input|handler|spawn|damage|health|animator|animation|locomotion|movement|audio|sound|hud|networkrunner|networkobject|networkbehaviour|networktransform|networkinput|playerref|playerloop|charactercontroller|monobehaviour|manager|director|catalog|factory|cache|save|steam|playfab|auth|gameobject|collider|renderer|material|shader|texture|mesh|bone|skeleton|footstep|voice|chat|microphone|inventory|shop|quest|cosmetic|leaderboard|server|session|login|account|title|screen|panel|frame|fade|loading|effect|particle|flare|spawner|board|door|glass|corpse|sonar|wound|pickup|item|weapon|gun|tool|grab|rigid|structure|layout|style|property|event|data|info|zone|area|trigger|label|text|icon|slot|preview|template|dummy/i;
    const CAND_RE = /player|character|avatar|creature|monster|entity|pawn|gorilla|ape|zombie|npc|animal|rig/i;
    function candidates() {
      if (S.cand) return S.cand;
      const out = [];
      const seen = new Set();
      function consider(k, nm, ns) {
        if (!k || !nm) return;
        if (!CAND_RE.test(nm) || BAD_NAME.test(nm)) return;
        if (ns && NOISE_NS.test(ns)) return;
        const key = k.toString();
        if (seen.has(key)) return;
        seen.add(key);
        let sc = 1;
        if (/player/i.test(nm)) sc += 4;
        if (/networkplayer|playercharacter|playercontroller|playerrig|playeravatar/i.test(nm)) sc += 2;
        if (/^(player|character)$/i.test(nm)) sc += 1;
        if (/monster|enemy|npc/i.test(nm)) sc += 1;
        out.push({ k: k, name: nm, ns: ns || '', score: sc });
      }
      if (F.imgCount && F.imgClass && F.kName) {
        let total = 0;
        for (let ii = 0; ii < IMGS.length; ii++) {
          let n = 0;
          try { n = F.imgCount(IMGS[ii]) >>> 0; } catch (e) { n = 0; }
          const lim = Math.min(n, 30000);
          for (let i = 0; i < lim && total < 100000; i++) {
            total++;
            let k = null;
            try { k = F.imgClass(IMGS[ii], i); } catch (e) { continue; }
            if (!k || k.isNull()) continue;
            let nm = '';
            try { const np = F.kName(k); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
            if (!nm || !CAND_RE.test(nm) || BAD_NAME.test(nm)) continue;
            let ns = '';
            try { const sp = F.kNs ? F.kNs(k) : null; if (sp && !sp.isNull()) ns = sp.readUtf8String() || ''; } catch (e) { ns = ''; }
            consider(k, nm, ns);
          }
        }
      }
      const fb = [['', 'Player'], ['', 'PlayerController'], ['', 'PlayerCharacter'], ['', 'NetworkPlayer'], ['', 'PlayerAvatar'], ['', 'Character']];
      for (let i = 0; i < fb.length; i++) { const k = cls(fb[i][0], fb[i][1]); if (k) consider(k, fb[i][1], fb[i][0]); }
      out.sort((a, b) => b.score - a.score || a.name.localeCompare(b.name));
      S.cand = out.slice(0, 32);
      return S.cand;
    }
    function targets(force) {
      const now = Date.now();
      if (!force && S.tgtAt && now - S.tgtAt < 700) return S.tgts;
      S.tgtAt = now;
      if ((!S.tgts || S.tgts.length === 0) && now - S.imgCheckAt > 3000) refreshImages();
      const root = ensureRoot();
      const panelT = S.panel ? S.panel.t : null;
      const out = [];
      const seenO = new Set(), seenT = new Set();
      const list = candidates();
      for (let ci = 0; ci < list.length && out.length < 24; ci++) {
        const c = list[ci];
        const arr = instancesOf(c.k);
        for (let i = 0; i < arr.length && out.length < 24; i++) {
          const o = arr[i];
          const ok = o.toString();
          if (seenO.has(ok)) continue;
          const t = tfAny(o);
          if (!t) continue;
          const tk = t.toString();
          if (seenT.has(tk)) continue;
          if (root && isUnder(t, root)) continue;
          if (panelT && isUnder(t, panelT)) continue;
          let dup = false;
          for (let j = 0; j < out.length; j++) {
            if (isUnder(t, out[j].t) || isUnder(out[j].t, t)) { dup = true; break; }
          }
          if (dup) continue;
          seenO.add(ok); seenT.add(tk);
          let nm = nameOfT(t);
          if (!nm) nm = c.name;
          out.push({ p: o, t: t, name: nm });
        }
      }
      S.tgts = out;
      return out;
    }
    function rbOfObj(o) {
      if (!o || !RB || !m.compInChild) return null;
      const k = o.toString();
      if (S.rbCache[k] !== undefined) return S.rbCache[k];
      let rb = null;
      const r = G.callSafe(m.compInChild, o, [G.type(RB)]);
      if (r && !r.isNull() && !LAST_THREW) rb = r;
      if (Object.keys(S.rbCache).length > 128) S.rbCache = {};
      S.rbCache[k] = rb;
      return rb;
    }
    function doPull(now, mult) {
      const cam = camT();
      if (!cam) return;
      const me = posOfT(cam);
      const list = targets(false);
      const base = Math.max(1, Number(S.val.c_pull) || 8) * (mult || 1);
      let n = 0;
      for (let i = 0; i < list.length; i++) {
        const it = list[i];
        const tp = posOfT(it.t);
        let dx = me.x - tp.x, dy = (me.y - 0.25) - tp.y, dz = me.z - tp.z;
        const dist = Math.hypot(dx, dy, dz);
        if (!isFinite(dist) || dist < 0.35 || dist > 90) continue;
        dx /= dist; dy /= dist; dz /= dist;
        const sp = Math.min(base, dist * 3.0 + 1.0);
        const rb = rbOfObj(it.p);
        if (rb && m.vel) {
          if (m.kin) G.callSafe(m.kin, rb, [G.b8(false)]);
          G.callSafe(m.vel, rb, [G.vec(dx * sp, dy * sp, dz * sp)]);
          if (!LAST_THREW) n++;
        } else {
          G.callSafe(m.setPos, it.t, [G.vec(tp.x + dx * sp * 0.05, tp.y + dy * sp * 0.05, tp.z + dz * sp * 0.05)]);
          if (!LAST_THREW) n++;
        }
      }
      S.pullN = n;
    }
    function tickPull(now) {
      if (now < S.pullBurstUntil) {
        if (now - S.pullAt > 45) { S.pullAt = now; doPull(now, 1.7); }
        return;
      }
      if (!S.tog.pull || S.open) return;
      const k = S.key.pull;
      if (k > 0 && !heldCode(k)) return;
      if (now - S.pullAt > 45) { S.pullAt = now; doPull(now, 1); }
    }

    // -------------------------------------------------------- flips and spin
    function copyRot(t, dst) {
      if (!m.rot) return false;
      const r = G.callSafe(m.rot, t, []);
      if (!r || r.isNull() || LAST_THREW) return false;
      try {
        for (let i = 0; i < 16; i++) dst.add(i).writeU8(r.add(BOX + i).readU8());
        return true;
      } catch (e) { return false; }
    }
    function startFlip(sign) {
      if (S.isGtag) { say('Gorilla Tag: flips off, head stays free'); return; }
      const root = ensureRoot(); const cam = camT();
      if (!root || !cam) { say('no player rig'); return; }
      if (!m.rot || !m.setRot) { say('rotation not found'); return; }
      if (S.flip) finishFlip(true);
      if (!S.flipSaveRot) S.flipSaveRot = Memory.alloc(16);
      if (!copyRot(root, S.flipSaveRot)) { say('rotation not found'); return; }
      const p = posOfT(root);
      const hp = posOfT(cam);
      const rv = rightOf(cam);
      const len = Math.hypot(rv.x, rv.y, rv.z);
      if (!isFinite(len) || len < 0.01) { say('no axis'); return; }
      S.flip = { root: root, t0: Date.now(), dur: 380, axis: { x: rv.x / len, y: rv.y / len, z: rv.z / len }, sign: sign, done: 0,
                 ox: p.x - hp.x, oy: p.y - hp.y, oz: p.z - hp.z };
      say(sign < 0 ? 'backflip' : 'frontflip');
    }
    function finishFlip(restore) {
      const f = S.flip;
      if (!f) return;
      S.flip = null;
      if (restore && S.flipSaveRot && m.setRot) {
        G.callSafe(m.setRot, f.root, [S.flipSaveRot]);
        // Put the rig back at its normal offset from the head where the head
        // is now, so a flip never teleports the player back to an old spot.
        const cam = camT();
        if (cam) {
          const cp = posOfT(cam);
          G.callSafe(m.setPos, f.root, [G.vec(cp.x + f.ox, cp.y + f.oy, cp.z + f.oz)]);
        }
      }
    }
    function tickFlip(now) {
      const f = S.flip;
      if (!f) return;
      const curRoot = ensureRoot();
      if (!curRoot || curRoot.toString() !== f.root.toString()) { S.flip = null; return; }
      if (!m.rotateAround && !m.rotate) { finishFlip(true); return; }
      const p = clamp((now - f.t0) / f.dur, 0, 1);
      const e = p < 0.5 ? 2 * p * p : 1 - 2 * (1 - p) * (1 - p);
      const want = 360 * e;
      const delta = want - f.done;
      if (delta > 0.001) {
        const cam = camT();
        const hp = cam ? posOfT(cam) : posOfT(f.root);
        if (m.rotateAround) {
          G.callSafe(m.rotateAround, f.root, [G.vec(hp.x, hp.y, hp.z), G.vec(f.axis.x, f.axis.y, f.axis.z), G.f32(f.sign * delta)]);
        } else {
          G.callSafe(m.rotate, f.root, [G.vec(f.axis.x, f.axis.y, f.axis.z), G.f32(f.sign * delta)]);
        }
        if (!LAST_THREW) f.done = want;
      }
      if (p >= 1) finishFlip(true);
    }
    function stopSpin(restore) {
      const sp = S.spin;
      S.spin = null;
      if (!sp) return;
      if (restore && sp.root && sp.saveRot && m.setRot) {
        G.callSafe(m.setRot, sp.root, [sp.saveRot]);
        // Keep the player where they are now: restore the rig offset relative
        // to the current head position instead of the old world position.
        const cam = camT();
        if (cam) {
          const cp = posOfT(cam);
          G.callSafe(m.setPos, sp.root, [G.vec(cp.x + sp.ox, cp.y + sp.oy, cp.z + sp.oz)]);
        }
      }
    }
    function tickSpin(dt) {
      if (S.isGtag || !S.tog.chaos_spin || S.open) { if (S.spin) stopSpin(true); return; }
      const root = ensureRoot(); const cam = camT();
      if (!root || !cam || !m.setRot || !m.rot || !m.rotateAround) return;
      if (!S.spin || S.spin.root.toString() !== root.toString()) {
        if (S.spin) S.spin = null;
        const save = Memory.alloc(16);
        if (!copyRot(root, save)) return;
        const p = posOfT(root);
        const hp0 = posOfT(cam);
        S.spin = { root: root, saveRot: save, ox: p.x - hp0.x, oy: p.y - hp0.y, oz: p.z - hp0.z };
      }
      if (S.flip) return;
      const hp = posOfT(cam);
      const axes = [rightOf(cam), upOf(cam), fwdOf(cam)];
      const mult = [1.0, 0.8, 0.6];
      const spd = Math.max(60, Number(S.val.c_spin) || 360);
      for (let i = 0; i < 3; i++) {
        const a = axes[i];
        const len = Math.hypot(a.x, a.y, a.z);
        if (!isFinite(len) || len < 0.01) continue;
        G.callSafe(m.rotateAround, root, [G.vec(hp.x, hp.y, hp.z), G.vec(a.x / len, a.y / len, a.z / len), G.f32(spd * mult[i] * dt)]);
      }
    }
    function resetRot() {
      S.tog.chaos_spin = false;
      finishFlip(true);
      stopSpin(true);
      say('rotation reset');
      if (S.open) refresh();
    }

    // ---------------------------------------------------------------- UI
    function hex(c, a) {
      const h = (c || '#FFFFFF').replace('#', '');
      return { r: parseInt(h.slice(0, 2), 16) / 255, g: parseInt(h.slice(2, 4), 16) / 255, b: parseInt(h.slice(4, 6), 16) / 255, a: a === undefined ? 1 : a };
    }
    function tint(h, c, a) {
      if (!h || !h.r || !m.mat || !m.col) return;
      const col = hex(c, a);
      const mm = G.callSafe(m.mat, h.r, []);
      if (!mm || mm.isNull() || LAST_THREW) return;
      if (!h.mat) h.mat = mm;
      const cp = SCR.add(240);
      cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(col.a);
      G.callSafe(m.col, mm, [cp]);
    }
    function tcol(h, c) {
      if (!h || !h.tm || !m.tCol) return;
      const col = hex(c);
      const cp = SCR.add(240);
      cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(1);
      G.callSafe(m.tCol, h.tm, [cp]);
    }
    function setActive(h, on) {
      if (!h || !h.o || !m.active) return;
      G.callSafe(m.active, h.o, [G.b8(on)]);
    }
    function empty(nm) {
      try {
        if (!F.objNew) return null;
        const go = F.objNew(GO);
        if (!go || go.isNull()) return null;
        let ok = false;
        if (m.goCtor) { G.callSafe(m.goCtor, go, []); ok = !LAST_THREW; }
        if (!ok && F.objInit) { try { F.objInit(go); ok = true; } catch (e) { ok = false; } }
        if (!ok) { G.callSafe(m.destroy, null, [go]); return null; }
        if (nm) { const js = jstr(nm); if (js) G.callSafe(m.uSetName, go, [js]); }
        const t = G.callSafe(m.goTr, go, []);
        if (!t || t.isNull()) { G.callSafe(m.destroy, null, [go]); return null; }
        return { o: go, t: t, r: null };
      } catch (e) { return null; }
    }
    function prim(type, w, h, c, a, nm) {
      if (!m.prim) return null;
      const go = G.callSafe(m.prim, null, [G.i32(type)]);
      if (!go || go.isNull() || LAST_THREW) return null;
      if (nm) { const js = jstr(nm); if (js) G.callSafe(m.uSetName, go, [js]); }
      const t = G.callSafe(m.goTr, go, []);
      if (!t || t.isNull()) { G.callSafe(m.destroy, null, [go]); return null; }
      G.callSafe(m.scale, t, [G.vec(w, h, 1)]);
      const r = m.comp ? G.callSafe(m.comp, go, [G.type(RN)]) : null;
      const rr = (r && !r.isNull() && !LAST_THREW) ? r : null;
      const h1 = { o: go, t: t, r: rr };
      tint(h1, c, a);
      return h1;
    }
    const FONTS = new Map();
    function fontFor(size) {
      if (!m.font) return null;
      if (FONTS.has(size)) return FONTS.get(size);
      let f = null;
      const names = ['Roboto', 'Noto Sans', 'Droid Sans', 'Arial', 'sans-serif'];
      for (let i = 0; i < names.length; i++) {
        const js = jstr(names[i]);
        if (!js) continue;
        f = G.callSafe(m.font, null, [js, G.i32(size)]);
        if (f && !f.isNull() && !LAST_THREW) break;
      }
      if (!f || f.isNull()) f = null;
      FONTS.set(size, f);
      return f;
    }
    function text(str, size, c, anchor, align, charSize) {
      if (!TM || !m.addComp) return null;
      const go = empty(null);
      if (!go) return null;
      const tm = G.callSafe(m.addComp, go.o, [G.type(TM)]);
      if (!tm || tm.isNull() || LAST_THREW) { kill1(go); return null; }
      const f = fontFor(size);
      if (f) G.callSafe(m.tFont, tm, [f]);
      G.callSafe(m.tSize, tm, [G.i32(size)]);
      G.callSafe(m.tChar, tm, [G.f32(charSize === undefined ? 0.002 : charSize)]);
      G.callSafe(m.tAnchor, tm, [G.i32(anchor === undefined ? 3 : anchor)]);
      G.callSafe(m.tAlign, tm, [G.i32(align === undefined ? 0 : align)]);
      const js = jstr(String(str));
      if (js) G.callSafe(m.tText, tm, [js]);
      const h1 = { o: go.o, t: go.t, tm: tm, r: null };
      tcol(h1, c);
      return h1;
    }
    function kill1(h) {
      if (!h) return;
      if (h.o) { try { G.callSafe(m.destroy, null, [h.o]); } catch (e) {} }
      if (h.mat) { const mm = h.mat; h.mat = null; try { G.callSafe(m.destroy, null, [mm]); } catch (e) {} }
    }
    function place(h, x, y, z) {
      if (!h || !S.panel) return;
      const zz = -(z === undefined ? 0.001 : z);
      G.callSafe(m.setParent, h.t, [S.panel.t, G.b8(false)]);
      G.callSafe(m.setLpos, h.t, [G.vec(x, y, zz)]);
      S.tracked.push(h);
    }
    function addText(str, size, c, x, y, z, anchor, align, charSize) {
      const h1 = text(str, size, c, anchor, align, charSize);
      if (h1) place(h1, x, y, z === undefined ? 0.004 : z);
      return h1;
    }
    function clearTracked() {
      for (let i = 0; i < S.tracked.length; i++) kill1(S.tracked[i]);
      S.tracked = [];
      S.rows = [];
      S.hover = -1;
      S.footTx = null;
      S.footShown = '';
    }
    function btn(label, x, y, w, h, act, o) {
      o = o || {};
      const base = o.danger ? COL.danger : (o.on ? COL.accent : COL.card);
      const z = o.z === undefined ? 0.004 : o.z;
      const fs = o.fs || 30;
      const h1 = prim(5, w, h, base, 1, 'ge_btn');
      if (!h1) return null;
      h1.w = w; h1.h = h;
      place(h1, x, y, z);
      let fill = null;
      const fillW = w - 0.008;
      const fillX = x - w / 2 + 0.004;
      const fillH = h - 0.008;
      if (o.frac !== undefined) {
        const fw = Math.max(0.004, fillW * clamp(o.frac, 0, 1));
        fill = prim(5, fw, fillH, COL.accent, 0.55, 'ge_fill');
        if (fill) place(fill, fillX + fw / 2, y, z + 0.001);
      }
      const small = !!o.center || w < 0.06;
      const fg = o.on ? COL.bg : (o.danger ? '#FFFFFF' : COL.ink);
      const tx = small
        ? addText(label, fs, fg, x, y, z + 0.002, 4, 1, o.cs === undefined ? 0.0015 : o.cs)
        : addText(label, fs, fg, x - w / 2 + 0.009, y, z + 0.002, 3, 0, o.cs === undefined ? 0.0019 : o.cs);
      const rec = { o: h1.o, t: h1.t, r: h1.r, x: x, y: y, w: w, h: h, act: act, base: base, on: !!o.on, danger: !!o.danger,
                    label: label, kind: 'btn', hotColor: base, lbl: tx, fg: fg,
                    slider: o.sliderId || '', fill: fill, fillW: fillW, fillX: fillX, fillH: fillH, fillZ: z + 0.001 };
      S.rows.push(rec);
      return rec;
    }
    function tabBtn(label, x, y, active, act) {
      return btn(label, x, y, TAB_W, 0.026, act, { on: active, center: true, fs: 22, cs: 0.0014, z: 0.004 });
    }

    // ---------------------------------------------------------- menu state
    function valText(id) {
      if (id === 'c_dir') return DIRS[clampI(Number(S.val.c_dir), 0, 2)];
      return fmtVal(id);
    }
    function tglRow(name, id) {
      const on = !!S.tog[id];
      const tag = keyTag(S.key[id]);
      return {
        label: name + ': ' + (on ? 'ON' : 'OFF') + (tag !== '-' ? '   [' + tag + ']' : ''),
        on: on,
        act: function () { toggle(id); }
      };
    }
    function cycleRow(name, id, arr, extra) {
      return {
        label: name + ': ' + valText(id) + (extra ? '   ' + extra : ''),
        act: function () {
          if (id === 'c_dir') S.val.c_dir = (clampI(S.val.c_dir, 0, 2) + 1) % 3;
          else if (arr) {
            let best = 0, bd = 1e9;
            const cur = Number(S.val[id]) || 0;
            for (let i = 0; i < arr.length; i++) { const d = Math.abs(arr[i] - cur); if (d < bd) { bd = d; best = i; } }
            S.val[id] = arr[(best + 1) % arr.length];
          }
          if (S.open) refresh();
        }
      };
    }
    function sliderRow(name, id) {
      return { label: name + ': ' + fmtVal(id), slider: id, act: function () {}, on: false };
    }
    function actRow(name, fn, extra) {
      return { label: name + (extra ? '   ' + extra : ''), act: fn };
    }
    function keyTagFor(id) { const t = keyTag(S.key[id]); return t === '-' ? '' : '[' + t + ']'; }
    function rowsFor(tab) {
      if (tab === 0) {
        if (S.isGtag) {
          return [
            tglRow('WRIST FLY', 'vel_fly'),
            sliderRow('FLY SPEED', 'c_speed'),
            actRow('GT MODE', function () { say('Gorilla Tag: body velocity only, head stays free'); }),
            tglRow('NOCLIP', 'noclip'),
            actRow('RESET MOVEMENT', resetMove),
            actRow('FULL GT MENU', function () { say('gtagmenu.js has wrist fly, long arms, rig and player mods'); })
          ];
        }
        return [
          tglRow('VELOCITY FLIGHT', 'vel_fly'),
          cycleRow('FLY DIRECTION', 'c_dir', null),
          sliderRow('FLY SPEED', 'c_speed'),
          tglRow('ORBIT', 'orbit'),
          sliderRow('ORBIT RADIUS', 'c_orbit'),
          actRow('TELEPORT UP', tpUp, keyTagFor('tp_up')),
          actRow('TELEPORT FORWARD', tpFwd, keyTagFor('tp_fwd')),
          actRow('TELEPORT THROUGH WALLS', tpWall, keyTagFor('tp_wall')),
          sliderRow('TELEPORT AMOUNT', 'c_tp'),
          tglRow('NOCLIP', 'noclip'),
          tglRow('GLIDE', 'glide'),
          actRow('DASH', dash),
          actRow('RESET MOVEMENT', resetMove)
        ];
      }
      if (tab === 1) {
        return [
          tglRow('LONG ARMS', 'long_arms'),
          sliderRow('ARM LENGTH', 'c_arm'),
          actRow('RESET ARMS', function () { S.tog.long_arms = false; restoreArms(); say('arms reset'); if (S.open) refresh(); }),
          actRow('ARM SOURCE', function () {
            const a = armApi();
            if (a) { say('game method: ' + a.cls); return; }
            const gf = gtFields();
            if (gf) { say('controller fields: ' + clsLabel(gf.k)); return; }
            say('hand stretch fallback');
          }),
          actRow('HANDS FOUND', function () { S.handsAt = 0; const hs = findHands(true); say('right ' + (hs.r ? 'ok' : 'no') + ', left ' + (hs.l ? 'ok' : 'no')); }),
          actRow('HOW IT WORKS', function () { say('game method, then controller fields, then hand stretch'); })
        ];
      }
      if (tab === 2) {
        return [
          tglRow('PULL PLAYERS', 'pull'),
          sliderRow('PULL STRENGTH', 'c_pull'),
          actRow('PULL EVERYONE NOW', function () { S.pullBurstUntil = Date.now() + 1400; doPull(Date.now(), 1.6); say('pulling ' + S.pullN); }),
          actRow('PLAYERS SEEN', function () { const n = targets(true).length; say(n + ' players seen'); }),
          actRow('NOTE', function () { say('pull is best effort, server can snap back'); })
        ];
      }
      if (tab === 3) {
        return [
          actRow('BACKFLIP', function () { startFlip(-1); }, keyTagFor('backflip')),
          actRow('FRONTFLIP', function () { startFlip(1); }, keyTagFor('frontflip')),
          tglRow('CHAOS SPIN', 'chaos_spin'),
          sliderRow('SPIN SPEED', 'c_spin'),
          actRow('RESET ROTATION', resetRot),
          actRow('NOTE', function () { say('flips and spin are smooth and fast'); })
        ];
      }
      if (tab === 4) {
        return [
          tglRow('LOCK MONEY', 'money_lock'),
          actRow('GRANT MONEY + SAVE', function () { moneyGrant(); }),
          actRow('SAVE GAME', function () { moneySave(); }),
          actRow('SPY MONEY CALLS', function () {
            const n = spyHookMoney();
            say(n < 0 ? 'spy unavailable' : 'spy hooked ' + n);
          }),
          actRow('SPY GAME CALLS', function () {
            const n = spyHookNet();
            say(n < 0 ? 'spy unavailable' : 'game calls hooked ' + n);
          }),
          actRow('SPY REPORT', copySpyReport),
          actRow('DUMP GAME HOOKS', function () { dumpGameHooksNow(); }),
          actRow('COPY LAST DUMP', copyLastDump),
          actRow('RESTORE FIELDS+PREFS', function () { restoreMoney(); })
        ];
      }
      return [
        actRow('RECENTER PANEL', function () { if (placePanel()) { say('recentered'); refresh(); } }),
        actRow('PANIC / STOP ALL', function () { panic(); refresh(); }, '[LS+RS]'),
        actRow('CONFIG LINK', function () { say(S.cfgRaw ? 'linked to app config' : 'waiting for app config'); }),
        actRow('INPUT', function () { say('input ' + S.input); }),
        actRow('60 HZ / OCULAR', function () { say('60 Hz, recording and Ocular Migraine are in the app page'); }),
        actRow('STATUS', function () {
          const hs = findHands();
          say('rig ' + (ensureRoot() ? 'ok' : 'no') + ' hands ' + ((hs.r || hs.l) ? 'ok' : 'no') + ' arms ' + armSrcShort() + ' tgts ' + (S.tgts ? S.tgts.length : 0));
        }),
        actRow('VERSION', function () { say('GOLDENEYES ' + VERSION); }, VERSION),
        actRow('UNLOAD MENU', function () { dispose(); }, '')
      ];
    }
    function footDefault() {
      return 'RT click   L-stick up / R-stick down   ' + (S.tab + 1) + '/' + TAB_NAMES.length;
    }
    function footText(txt) {
      const t = String(txt);
      if (S.footShown === t) return;
      S.footShown = t;
      if (S.footTx && S.footTx.tm && m.tText) { const js = jstr(t); if (js) G.callSafe(m.tText, S.footTx.tm, [js]); }
    }
    function hoverPaint() {
      for (let i = 0; i < S.rows.length; i++) {
        const r = S.rows[i];
        const hovered = i === S.hover;
        const want = hovered ? (r.on ? COL.accentHot : COL.hot) : r.base;
        if (r.hotColor !== want) { r.hotColor = want; tint(r, want, 1); }
      }
    }
    function render() {
      if (!S.panel || S.dead) return;
      clearTracked();
      addText('GOLDENEYES', 46, COL.accent, -PW / 2 + 0.03, 0.155, 0.004, 3, 0, 0.0032);
      addText(S.isGtag ? ('GAME MENU ' + VERSION + '  -  GT wrist fly') : ('GAME MENU ' + VERSION + '  -  no headlock'), 22, COL.dim, PW / 2 - 0.03, 0.155, 0.004, 5, 2, 0.0014);
      for (let i = 0; i < TAB_NAMES.length; i++) {
        (function (idx) {
          tabBtn(TAB_NAMES[idx], -PW / 2 + 0.03 + TAB_W / 2 + idx * (TAB_W + 0.004), 0.117, idx === S.tab, function () {
            S.tab = idx; S.scroll = 0; refresh();
          });
        })(i);
      }
      const list = rowsFor(S.tab);
      S.maxScroll = Math.max(0, list.length - VIS);
      if (S.scroll > S.maxScroll) S.scroll = S.maxScroll;
      if (S.scroll < 0) S.scroll = 0;
      const shown = Math.min(list.length, S.scroll + VIS);
      for (let i = S.scroll; i < shown; i++) {
        const d = list[i];
        const o = { on: !!d.on, danger: !!d.danger, fs: 30, cs: 0.0019, z: 0.004 };
        if (d.slider) {
          const sl = SLIDERS[d.slider];
          o.sliderId = d.slider;
          o.frac = sl ? (Number(S.val[d.slider]) - sl.min) / (sl.max - sl.min) : 0;
        }
        btn(d.label, 0, ROW0_Y - (i - S.scroll) * STEP, ROW_W, ROW_H, d.act, o);
      }
      const fb = prim(5, PW - 0.04, 0.032, COL.foot, 1, 'ge_foot');
      if (fb) place(fb, 0, -0.155, 0.003);
      S.footTx = addText(S.status && Date.now() - S.statusAt < 2600 ? S.status : footDefault(), 24, COL.accent, -PW / 2 + 0.03, -0.155, 0.005, 3, 0, 0.0016);
      S.footShown = S.footTx ? (S.status && Date.now() - S.statusAt < 2600 ? S.status : footDefault()) : '';
      hoverPaint();
    }
    function refresh() { if (!S.dead) { try { render(); } catch (e) { reportErr(e); } } }
    function pickFrom(src) {
      const o = posOfT(src), f = fwdOf(src);
      const pt = S.panel.t;
      const p = posOfT(pt), n = fwdOf(pt);
      const den = n.x * f.x + n.y * f.y + n.z * f.z;
      if (Math.abs(den) < 1e-4) return { i: -1, lx: NaN };
      const t = ((p.x - o.x) * n.x + (p.y - o.y) * n.y + (p.z - o.z) * n.z) / den;
      if (t < 0.05 || t > 3) return { i: -1, lx: NaN };
      const rr = rightOf(pt), uu = upOf(pt);
      const dx = o.x + f.x * t - p.x, dy = o.y + f.y * t - p.y, dz = o.z + f.z * t - p.z;
      const lx = dx * rr.x + dy * rr.y + dz * rr.z;
      const ly = dx * uu.x + dy * uu.y + dz * uu.z;
      for (let i = 0; i < S.rows.length; i++) {
        const w = S.rows[i];
        if (Math.abs(lx - w.x) <= w.w / 2 && Math.abs(ly - w.y) <= w.h / 2) return { i: i, lx: lx };
      }
      return { i: -1, lx: lx };
    }
    function pick() {
      if (!S.panel) return { i: -1, lx: 0 };
      const c = camT();
      if (!c) return { i: -1, lx: 0 };
      return pickFrom(c);
    }
    function placePanel() {
      if (!S.panel) return false;
      const c = camT();
      if (!c) return false;
      const o = posOfT(c), f = fwdOf(c), u = upOf(c);
      const dist = 0.58;
      G.callSafe(m.setPos, S.panel.t, [G.vec(o.x + f.x * dist - u.x * 0.02, o.y + f.y * dist - u.y * 0.02, o.z + f.z * dist - u.z * 0.02)]);
      if (LAST_THREW) return false;
      if (m.rot && m.setRot) {
        const qr = G.callSafe(m.rot, c, []);
        if (qr && !qr.isNull() && !LAST_THREW) G.callSafe(m.setRot, S.panel.t, [qr.add(BOX)]);
      } else {
        G.callSafe(m.setFwd, S.panel.t, [G.vec(f.x, f.y, f.z)]);
      }
      return true;
    }

    // -------------------------------------------------------------- actions
    function toggle(id) {
      if (id === 'money_lock') {
        S.tog.money_lock = !S.tog.money_lock;
        if (S.tog.money_lock) {
          const r = moneyGrant(true);
          const useful = (r.f + (r.p || 0)) > 0 || (r.m > 0 && r.s > 0);
          if (!useful) S.tog.money_lock = false;
          say(useful ? ('lock on m' + r.m + ' f' + r.f + ' p' + (r.p || 0)) : (r.m ? 'granted; no lock hooks' : 'lock off: no hooks'));
          S.spy.lockAt = 0;
        } else say('money lock off');
        if (S.open) refresh();
        return;
      }
      if (S.isGtag && (id === 'orbit' || id === 'chaos_spin')) {
        S.tog[id] = false;
        say('Gorilla Tag: ' + id.replace(/_/g, ' ') + ' off, use gtagmenu.js');
        if (S.open) refresh();
        return;
      }
      S.tog[id] = !S.tog[id];
      if (id === 'vel_fly' && !S.tog.vel_fly && S.isGtag) { S.gtFlyOn = false; S.gtFlyHeld = false; try { gtZeroVel(); } catch (e) {} }
      if (id === 'long_arms' && !S.tog.long_arms) restoreArms();
      if (id === 'noclip' && !S.tog.noclip) restoreNoclip();
      if (id === 'chaos_spin' && !S.tog.chaos_spin) stopSpin(true);
      if (id === 'orbit' && !S.tog.orbit) S.orbitC = null;
      if (id === 'orbit' && S.tog.orbit) S.orbitC = null;
      say(id.replace(/_/g, ' ') + (S.tog[id] ? ' on' : ' off'));
      if (S.open) refresh();
    }
    function runAction(id) {
      if (id === 'tp_up') { tpUp(); return; }
      if (id === 'tp_fwd') { tpFwd(); return; }
      if (id === 'tp_wall') { tpWall(); return; }
      if (id === 'reset_move') { resetMove(); return; }
      if (id === 'reset_arms') { S.tog.long_arms = false; restoreArms(); say('arms reset'); if (S.open) refresh(); return; }
      if (id === 'pull_all') { S.pullBurstUntil = Date.now() + 1400; doPull(Date.now(), 1.6); say('pulling ' + S.pullN); return; }
      if (id === 'backflip') { startFlip(-1); return; }
      if (id === 'frontflip') { startFlip(1); return; }
      if (id === 'reset_rot') { resetRot(); return; }
      if (id === 'unload') { dispose(); return; }
    }
    function panic() {
      S.tog.vel_fly = false; S.tog.orbit = false; S.tog.noclip = false; S.tog.glide = false;
      S.tog.long_arms = false; S.tog.pull = false; S.tog.chaos_spin = false;
      S.orbitC = null; S.pullBurstUntil = 0;
      try { restoreArms(); } catch (e) {}
      try { finishFlip(true); } catch (e) {}
      try { stopSpin(true); } catch (e) {}
      try { restoreWall(); } catch (e) {}
      try { restoreNoclip(); } catch (e) {}
      S.tog.money_lock = false;
      try { restoreMoney(true); } catch (e) {}
      try { zeroVel(true); } catch (e) {}
      if (S.isGtag) { try { gtZeroVel(); } catch (e) {} }
      S.gtFlyOn = false; S.gtFlyHeld = false;
      say('panic: all mods off');
      if (S.open) refresh();
    }

    function dragSlider(row, lx) {
      const sl = SLIDERS[row.slider];
      if (!sl) return;
      const frac = clamp((lx - (row.x - row.w / 2)) / row.w, 0, 1);
      setSlider(row.slider, frac);
      const fw = Math.max(0.004, row.fillW * frac);
      if (row.fill) {
        G.callSafe(m.scale, row.fill.t, [G.vec(fw, row.fillH, 1)]);
        G.callSafe(m.setLpos, row.fill.t, [G.vec(row.fillX + fw / 2, row.y, -row.fillZ)]);
      }
      if (row.lbl && row.lbl.tm && m.tText) {
        const txt = row.label.split(':')[0] + ': ' + fmtVal(row.slider);
        const js = jstr(txt);
        if (js) G.callSafe(m.tText, row.lbl.tm, [js]);
      }
    }

    // ----------------------------------------------------------------- tick
    function tickMenu(now) {
      const ok = S.openKey > 0 ? heldCode(S.openKey) : false;
      if (ok && !S.keys.openKey) {
        S.open = !S.open;
        S.clickAt = 0; S.hold = false; S.dragId = '';
        if (S.open) {
          S.tab = 0; S.scroll = 0; S.status = '';
          if (!ensurePanel()) {
            S.open = false; S.hold = false; S.dragId = '';
            say('panel not ready');
          } else {
            placePanel();
            setActive(S.panel, true);
            render();
          }
        } else {
          clearTracked();
          setActive(S.panel, false);
        }
      }
      S.keys.openKey = ok;
      if (S.open) {
        const p = pick();
        if (p.i !== S.hover) { S.hover = p.i; hoverPaint(); }
        const clickNow = held('rt') || (held('a') && S.openKey !== 5);
        if (clickNow && !S.hold && p.i >= 0 && now - S.clickAt > CLICK_MS) {
          const row = S.rows[p.i];
          if (row && row.act) {
            S.clickAt = now;
            S.hold = true;
            if (row.slider) {
              S.dragId = row.slider;
              dragSlider(row, p.lx);
            } else {
              S.dragId = '';
              try { row.act(); } catch (e) { reportErr(e); }
              return;
            }
          }
        }
        if (clickNow && S.dragId) {
          let drow = null;
          for (let i = 0; i < S.rows.length; i++) if (S.rows[i].slider === S.dragId) { drow = S.rows[i]; break; }
          if (drow && !isNaN(p.lx)) dragSlider(drow, p.lx);
        }
        if (!clickNow) S.dragId = '';
        S.hold = clickNow;
        const ls = held('lstick'), rs = held('rstick');
        if (now - (S.scrollAt || 0) > 190) {
          if (ls && S.scroll > 0) { S.scroll--; S.scrollAt = now; refresh(); }
          else if (rs && S.scroll < S.maxScroll) { S.scroll++; S.scrollAt = now; refresh(); }
        }
        S.keys.panic = false;
      } else {
        S.hold = false; S.keys.openKey = ok;
        const ls = held('lstick'), rs = held('rstick');
        if (ls && rs && !S.keys.panic) { S.keys.panic = true; panic(); }
        if (!ls || !rs) S.keys.panic = false;
      }
    }
    function tickGlide() {
      if (!S.tog.glide || S.isGtag || S.tog.vel_fly || S.tog.noclip) return;
      const rb = playerRb();
      if (!rb || !m.getVel || !m.vel) return;
      const rv = G.callSafe(m.getVel, rb, []);
      if (!rv || rv.isNull() || LAST_THREW) return;
      const v = G.v3(rv);
      if (v.y >= -1.6) return;
      G.callSafe(m.vel, rb, [G.vec(v.x, -1.6, v.z)]);
    }
    function dash() {
      if (S.isGtag) { say('Gorilla Tag: use gtagmenu.js wrist fly'); return false; }
      const rb = playerRb();
      const c = camT();
      if (rb && m.vel && c) {
        const f = fwdOf(c);
        const fl = Math.hypot(f.x, f.z) || 1;
        G.callSafe(m.vel, rb, [G.vec((f.x / fl) * 11, 3.5, (f.z / fl) * 11)]);
        if (!LAST_THREW) { say('dash'); return true; }
      }
      const root = ensureRoot();
      if (root && c && m.setPos) {
        const p = posOfT(root), f = fwdOf(c);
        const fl = Math.hypot(f.x, f.z) || 1;
        G.callSafe(m.setPos, root, [G.vec(p.x + (f.x / fl) * 1.5, p.y + 0.15, p.z + (f.z / fl) * 1.5)]);
        if (!LAST_THREW) { zeroVel(true); say('dash'); return true; }
      }
      say('no dash');
      return false;
    }
    function tickMods(now) {
      const dt = deltaTime();
      // Key edges for one-shot actions and toggle keys when the panel is closed.
      if (!S.open) {
        const acts = [['tp_up', tpUp], ['tp_fwd', tpFwd], ['tp_wall', tpWall], ['backflip', function () { startFlip(-1); }], ['frontflip', function () { startFlip(1); }], ['pull_all', function () { S.pullBurstUntil = Date.now() + 1400; doPull(Date.now(), 1.6); say('pulling ' + S.pullN); }], ['reset_move', resetMove], ['reset_arms', function () { S.tog.long_arms = false; restoreArms(); say('arms reset'); }], ['reset_rot', resetRot]];
        for (let i = 0; i < acts.length; i++) {
          const id = acts[i][0];
          const k = S.key[id];
          const on = k > 0 ? heldCode(k) : false;
          if (on && !S.keys['a_' + id]) {
            S.keys['a_' + id] = true;
            try { acts[i][1](); } catch (e) { reportErr(e); }
          }
          if (!on) S.keys['a_' + id] = false;
        }
        const tgls = ['orbit', 'noclip', 'long_arms', 'chaos_spin'];
        for (let i = 0; i < tgls.length; i++) {
          const id = tgls[i];
          const k = S.key[id];
          const on = k > 0 ? heldCode(k) : false;
          if (on && !S.keys['a_' + id]) {
            S.keys['a_' + id] = true;
            if (!S.open) toggle(id);
          }
          if (!on) S.keys['a_' + id] = false;
        }
      } else {
        // Clear action and toggle key edges while the panel is open so
        // closing it does not fire a buffered button.
        const ids = ['tp_up', 'tp_fwd', 'tp_wall', 'backflip', 'frontflip', 'pull_all', 'reset_move', 'reset_arms', 'reset_rot', 'orbit', 'noclip', 'long_arms', 'chaos_spin'];
        for (let i = 0; i < ids.length; i++) S.keys['a_' + ids[i]] = true;
      }
      if (S.isGtag) {
        // Gorilla Tag: no transform flight. Wrist fly sets body velocity
        // (gtagmenu.js style) so the head and camera stay fully free.
        const fk = S.key.vel_fly;
        const keyOk = fk <= 0 || heldCode(fk);
        S.gtFlyOn = !!S.tog.vel_fly && !S.open && keyOk;
        if (S.gtFlyOn) { try { gtWristFly(); } catch (e) { reportErr(e); } }
        else if (S.gtFlyHeld) { try { gtZeroVel(); } catch (e) {} }
        S.gtFlyHeld = S.gtFlyOn;
      } else {
        S.gtFlyOn = false;
        tickFly(dt);
        tickOrbit(dt);
        tickFlip(now);
        tickSpin(dt);
      }
      tickArms();
      tickGlide();
      tickNoclip(now);
      tickWall(now);
      tickPull(now);
      tickMoneySpy(now);
    }
    function tick() {
      if (S.dead) return;
      const now = Date.now();
      try { tickConfig(now); } catch (e) { reportErr(e); }
      if (S.dead) return;
      try { tickMenu(now); } catch (e) { reportErr(e); }
      if (S.dead) return;
      try { tickMods(now); } catch (e) { reportErr(e); }
      if (S.dead) return;
      if (S.open && S.status && now - S.statusAt > 2600 && S.footShown !== footDefault()) footText(footDefault());
      S.lastTick = now;
    }

    // --------------------------------------------------------------- boot
    function dispose() {
      if (S.dead) return;
      S.dead = true;
      try { clearInterval(S.tickId); } catch (e) {}
      try { if (S.gtHook) S.gtHook.detach(); } catch (e) {}
      S.gtHook = null; S.gtHooked = false;
      try { panic(); } catch (e) {}
      try { clearTracked(); } catch (e) {}
      try { if (S.bg) kill1(S.bg); } catch (e) {}
      try { if (S.panel) kill1(S.panel); } catch (e) {}
      S.panel = null; S.bg = null; S.footTx = null;
      globalThis.__GOLDENEYES_MENU = null;
      try { send('[goldeneyes] unloaded'); } catch (e) {}
    }

    try {
      S.isGtag = detectGtag();
      if (S.isGtag) {
        gtFields();
        gtPlayerObj();
        try { send('[goldeneyes] Gorilla Tag mode: no transform flight, wrist fly via body velocity, controller arms'); } catch (e2) {}
      }
    } catch (e) {}
    bindKeys();
    function ensurePanel() {
      if (S.panel && S.bg) return true;
      try {
        if (!S.panel) S.panel = empty('goldeneyes_root');
        if (!S.panel) return false;
        S.panel.t = S.panel.t || G.callSafe(m.goTr, S.panel.o, []);
        S.bg = prim(5, PW, PH, COL.bg, 0.98, 'goldeneyes_bg');
        if (!S.bg) { kill1(S.panel); S.panel = null; return false; }
        G.callSafe(m.setParent, S.bg.t, [S.panel.t, G.b8(false)]);
        G.callSafe(m.setLpos, S.bg.t, [G.vec(0, 0, 0)]);
        setActive(S.panel, false);
        return true;
      } catch (e) { return false; }
    }

    globalThis.__GOLDENEYES_MENU = { dispose: dispose, panic: panic, state: S };
    tickConfig(Date.now());
    S.tickId = setInterval(tick, 33);
    let imgN = 0, candN = 0;
    try { imgN = IMGS.length; candN = candidates().length; } catch (e) {}
    try { send('[goldeneyes] ' + VERSION + ' up, input=' + S.input + ' images=' + imgN + ' classes=' + candN + ' cfg=' + (S.cfgPath || 'waiting') + ' gt=' + (S.isGtag ? 'yes' : 'no')); } catch (e) {}
  }

  boot();
})();
