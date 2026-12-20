// ============================================================================
//  GOLDENEYES GTAG MENU v2.4  —  gtagmenu.js
//  Yeeps-style world panel layout: 6 category tiles and a SETTINGS bar,
//  hand/head pointer, RT/A click, X/Start open, scroll rows, sliders, panic,
//  unload. Classes and hooks are resolved at runtime.
//  Moves: WRIST FLY follows the right wrist, LONG ARMS stretches the real
//  controller transforms away from the head (no headlock), both frame synced.
//  The Goldeneyes game menu injects this script on Gorilla Tag and drives it
//  through .ge-menu.json: Velocity Flight -> WRIST FLY, Long Arms -> LONG ARMS,
//  Noclip -> NOCLIP, Arm length / Flight speed -> sliders, plus unload and resets.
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
  if (globalThis.__GORILLAMENU) { try { globalThis.__GORILLAMENU.dispose(); } catch (e) {} }

  const PW = 0.40, PH = 0.30, ROW_H = 0.026, ROW_GAP = 0.002;
  const ROWS = 5, VIEW_H = ROWS * ROW_H + (ROWS - 1) * ROW_GAP;
  const STEP = ROW_H + ROW_GAP, CLICK_MS = 130, VERSION = 'v2.4';
  const TOUCH_R = 0.85, TOUCH_CD = 450, AIM_DEG = 13, AIM_MAX = 30, AIM_CD = 350;
  const CHAR_SIZE = 0.0028, LIST_W = PW - 0.06;
  const PTR64 = Process.pointerSize === 8;
  const BOX = PTR64 ? 0x10 : 0x8;
  const STRLEN = PTR64 ? 0x10 : 8, STRCH = STRLEN + 4;
  const ARRLEN = PTR64 ? 0x18 : 0xc, ARR0 = PTR64 ? 0x20 : 0x10;
  const LEGACY = { menu: 357, a: 350, b: 351, lg: 354, rg: 355, lstick: 358, rstick: 359 };

  const THEMES = {
    dark:  { bg: '#141414', card: '#242424', hot: '#333333', line: '#3A3A3A',
             ink: '#F2F2F2', dim: '#8A8A8A', accent: '#D4AF37', danger: '#8E2B2B' },
    light: { bg: '#EDEAE3', card: '#DCD7CC', hot: '#CFC8B9', line: '#BDB6A6',
             ink: '#16130E', dim: '#6B6357', accent: '#8A6D1F', danger: '#A33B3B' }
  };

  // ------------------------------------------------------------------- il2cpp
  function gexp(n) { try { return Module.getGlobalExportByName(n); } catch (e) { try { return Module.getExportByName(null, n); } catch (e2) { return null; } } }
  function nf(n, r, a) { const p = gexp(n); return p ? new NativeFunction(p, r, a) : null; }

  function resolveF() {
  const F = {
    domGet: nf('il2cpp_domain_get', 'pointer', []),
    domAsm: nf('il2cpp_domain_get_assemblies', 'pointer', ['pointer', 'pointer']),
    asmImg: nf('il2cpp_assembly_get_image', 'pointer', ['pointer']),
    clsName: nf('il2cpp_class_from_name', 'pointer', ['pointer', 'pointer', 'pointer']),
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
    tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
    tClass: nf('il2cpp_class_from_il2cpp_type', 'pointer', ['pointer']),
    kName: nf('il2cpp_class_get_name', 'pointer', ['pointer']),
    isAssign: nf('il2cpp_class_is_assignable_from', 'bool', ['pointer', 'pointer'])
  };
  if (!F.clsName || !F.invoke || !F.strNew || !F.clsType || !F.typeObj || !F.threadAttach || !F.objNew) return null;
  return F;
  }

  // On a patched copy the gadget starts before Unity loads libil2cpp.
  let bootTries = 0, initTries = 0, initBusy = false;
  function startInit(F) {
    if (initBusy) return;
    initBusy = true;
    try { init(F); initBusy = false; }
    catch (e) {
      initBusy = false;
      initTries++;
      try { send('[gt] init failed (' + initTries + '): ' + e); } catch (e2) {}
      if (initTries < 5) setTimeout(() => startInit(F), 4000);
    }
  }
  function boot() {
    const F = resolveF();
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
      if (bootTries > 240) throw new Error('il2cpp missing');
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
      const lim = max || 256;
      if (len <= 0 || len > lim) return '';
      return p.add(STRCH).readUtf16String(len) || '';
    } catch (e) { return ''; }
  }

  let IMGS = [];
  function loadImages() {
    const out = [];
    try {
      const dom = DOM || F.domGet(); const n = Memory.alloc(8);
      const arr = F.domAsm(dom, n); const len = n.readU32();
      for (let i = 0; i < len && i < 512; i++) {
        const a = arr.add(i * Process.pointerSize).readPointer();
        if (a.isNull()) continue;
        const im = F.asmImg(a); if (im && !im.isNull()) out.push(im);
      }
    } catch (e) {}
    IMGS = out;
    return out;
  }
  loadImages();

  const CC = new Map();
  function cls(ns, name) {
    const k = ns + '|' + name;
    if (CC.has(k)) return CC.get(k);
    let r = null;
    for (const im of IMGS) { const c = F.clsName(im, cstr(ns), cstr(name)); if (c && !c.isNull()) { r = c; break; } }
    if (r) CC.set(k, r); // missing classes are retried after a rescan
    return r;
  }
  function clsIn(pairs) {
    for (const p of pairs) { const k = cls(p[0], p[1]); if (k) return k; }
    return null;
  }
  function clsLabel(k) {
    try { const n = k && F.kName ? F.kName(k) : null; return n && !n.isNull() ? n.readUtf8String() : '?'; } catch (e) { return '?'; }
  }

  const G = {};
  const SCR = Memory.alloc(1024);
  const EXC = Memory.alloc(Process.pointerSize);
  let LAST_THREW = false;
  let ring = 0;
  const MC = new Map(), TYPES = new Map(), RTC = new Map();
  function slot() { return SCR.add(256 + (ring++ % 48) * 16); }
  G.b8 = (v) => { const p = slot(); p.writeS64(0); p.writeU8(v ? 1 : 0); return p; };
  G.f32 = (v) => { const p = slot(); p.writeS64(0); p.writeFloat(v); return p; };
  G.f64 = (v) => { const p = slot(); p.writeS64(0); p.writeDouble(v); return p; };
  G.i32 = (v) => { const p = slot(); p.writeS64(0); p.writeS32(v); return p; };
  G.i64 = (v) => { const p = slot(); p.writeS64(Math.trunc(v)); return p; };
  G.num = (tc, v) => {
    const p = slot(); const n = Math.trunc(v);
    p.writeS64(0);
    if (tc === 0x03) p.writeU16(n & 0xffff);
    else if (tc === 0x04) p.writeS8(n);
    else if (tc === 0x05) p.writeU8(n & 0xff);
    else if (tc === 0x06) p.writeS16(n);
    else if (tc === 0x07) p.writeU16(n & 0xffff);
    else if (tc === 0x09) p.writeU32(n >>> 0);
    else if (tc === 0x0a || tc === 0x0b || tc === 0x18 || tc === 0x19) p.writeS64(n);
    else p.writeS32(n | 0);
    return p;
  };
  const ZERO64 = Memory.alloc(64);
  ZERO64.writeByteArray(new Array(64).fill(0));
  G.zero64 = () => ZERO64;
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
  G.fld = (k, n) => {
    if (!k || !F.fFrom) return null;
    try { return F.fFrom(k, cstr(n)); } catch (e) { return null; }
  };
  G.off = (f) => {
    if (!f || !F.fOff) return -1;
    try { return F.fOff(f); } catch (e) { return -1; }
  };
  G.type = (k) => {
    if (!k) return ptr(0);
    const key = k.toString();
    if (TYPES.has(key)) return TYPES.get(key);
    let t = null;
    try {
      const ct = F.clsType(k);
      if (ct && !ct.isNull()) t = F.typeObj(ct);
    } catch (e) { t = null; }
    if (!t || t.isNull()) t = ptr(0);
    TYPES.set(key, t);
    return t;
  };
  function lastReturnType(mm) {
    const key = mm.toString();
    if (RTC.has(key)) return RTC.get(key);
    let tc = 0;
    try {
      const t = F.mRet ? F.mRet(mm) : null;
      if (t && !t.isNull() && F.tType) tc = F.tType(t);
    } catch (e) { tc = 0; }
    RTC.set(key, tc);
    return tc;
  }
  function paramType(mm, i) {
    try {
      const p = F.mParam ? F.mParam(mm, i) : null;
      return p && !p.isNull() && F.tType ? F.tType(p) : 0;
    } catch (e) { return 0; }
  }
  function paramClass(mm, i) {
    try {
      const p = F.mParam ? F.mParam(mm, i) : null;
      const k = p && !p.isNull() && F.tClass ? F.tClass(p) : null;
      return k && !k.isNull() ? k : null;
    } catch (e) { return null; }
  }
  function isIntType(tc) {
    return tc === 0x03 || (tc >= 0x04 && tc <= 0x0b) || tc === 0x18 || tc === 0x19 || tc === 0x55;
  }
  function methodsMatching(k, re, maxArgc) {
    const out = [];
    if (!k || !F.meths || !F.mName || !F.mPar) return out;
    const it = Memory.alloc(Process.pointerSize);
    it.writePointer(ptr(0));
    for (let i = 0; i < 512; i++) {
      let mm; try { mm = F.meths(k, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      const np = F.mName(mm); if (!np || np.isNull()) continue;
      const s = np.readUtf8String();
      if (!s || !re.test(s)) continue;
      const argc = F.mPar(mm);
      if (maxArgc !== undefined && argc > maxArgc) continue;
      out.push({ mm: mm, name: s, argc: argc });
    }
    return out;
  }
  function canPassClass(mm, i, clsK) {
    const pk = paramClass(mm, i);
    if (!pk || !clsK) return false;
    if (pk.equals(clsK)) return true;
    try { if (F.isAssign && F.isAssign(pk, clsK)) return true; } catch (e) {}
    try {
      const n = F.kName ? F.kName(pk) : null;
      const s = n && !n.isNull() ? n.readUtf8String() : '';
      return s === 'Object' || s === 'Component' || s === 'MonoBehaviour';
    } catch (e) { return false; }
  }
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
  G.v3 = (r) => {
    if (!r || r.isNull()) return { x: 0, y: 0, z: 0 };
    return { x: r.add(BOX).readFloat(), y: r.add(BOX + 4).readFloat(), z: r.add(BOX + 8).readFloat() };
  };
  G.did = (mm, obj, args) => {
    if (!mm) return false;
    const r = G.callSafe(mm, obj, args);
    if (LAST_THREW) return false;
    const tc = lastReturnType(mm);
    if (tc === 0x01) return true;
    if (!r || r.isNull()) return false;
    if (tc === 0x02) return G.bool(r);
    return true;
  };
  G.flex = function (mm, obj, spec) {
    if (!mm || !F.mPar) return false;
    const n = F.mPar(mm) >>> 0;
    const args = [];
    let used = false;
    const num = spec.num !== undefined ? spec.num : 1;
    const clsK = spec.clsK || null;
    for (let i = 0; i < n && i < 8; i++) {
      const tc = paramType(mm, i);
      if (tc === 0x02) args.push(G.b8(spec.bool !== undefined ? spec.bool : (spec.num !== undefined ? spec.num !== 0 : true)));
      else if (tc === 0x0c) args.push(G.f32(num));
      else if (tc === 0x0d) args.push(G.f64(num));
      else if (isIntType(tc)) args.push(G.num(tc, spec.num !== undefined ? spec.num : 1));
      else if (tc === 0x0e) args.push(ptr(0));
      else if (tc === 0x11) args.push(G.zero64());
      else if (spec.player && !used && clsK && canPassClass(mm, i, clsK)) { args.push(spec.player); used = true; }
      else args.push(ptr(0));
    }
    return G.did(mm, obj, args);
  };
  G.staticObj = function (k, fields, methods) {
    if (!k) return null;
    for (const n of fields || []) {
      const f = G.fld(k, n); if (!f) continue;
      try {
        const buf = Memory.alloc(Process.pointerSize);
        F.fStatic(f, buf);
        const p = buf.readPointer();
        if (p && !p.isNull()) return p;
      } catch (e) {}
    }
    for (const n of methods || []) {
      const mm = G.meth(k, n, 0); if (!mm) continue;
      const r = G.callSafe(mm, null, []);
      if (r && !r.isNull()) return r;
    }
    return null;
  };
  // --------------------------------------------------------------- engine API
  const TR = cls('UnityEngine', 'Transform'), GO = cls('UnityEngine', 'GameObject'),
        UO = cls('UnityEngine', 'Object'), CP = cls('UnityEngine', 'Component'),
        BE = cls('UnityEngine', 'Behaviour'), RN = cls('UnityEngine', 'Renderer'),
        CO = cls('UnityEngine', 'Collider'), RB = cls('UnityEngine', 'Rigidbody'),
        MT = cls('UnityEngine', 'Material'), CM = cls('UnityEngine', 'Camera'),
        FT = cls('UnityEngine', 'Font'), TM = cls('UnityEngine', 'TextMesh'),
        TI = cls('UnityEngine', 'Time'), IN = cls('UnityEngine', 'Input'),
        OVR = cls('', 'OVRInput'), OVRH = cls('', 'OVRHand') || cls('OVR', 'OVRHand');
  if (!TR || !GO || !UO) throw new Error('unity missing');

  const M = {
    find: G.meth(UO, 'FindObjectsOfType', 1), name: G.meth(UO, 'get_name', 0),
    setName: G.meth(UO, 'set_name', 1), destroy: G.meth(UO, 'Destroy', 1),
    go: G.meth(CP, 'get_gameObject', 0), tr: G.meth(CP, 'get_transform', 0),
    goTr: G.meth(GO, 'get_transform', 0),
    childCount: G.meth(TR, 'get_childCount', 0), child: G.meth(TR, 'GetChild', 1),
    comp: G.meth(GO, 'GetComponent', 1), compC: G.meth(CP, 'GetComponent', 1),
    pos: G.meth(TR, 'get_position', 0), setPos: G.meth(TR, 'set_position', 1),
    lpos: G.meth(TR, 'get_localPosition', 0), setLpos: G.meth(TR, 'set_localPosition', 1),
    fwd: G.meth(TR, 'get_forward', 0), setFwd: G.meth(TR, 'set_forward', 1),
    up: G.meth(TR, 'get_up', 0), right: G.meth(TR, 'get_right', 0),
    parent: G.meth(TR, 'get_parent', 0), setParent: G.meth(TR, 'SetParent', 2),
    scale: G.meth(TR, 'set_localScale', 1), getScale: G.meth(TR, 'get_localScale', 0),
    prim: G.meth(GO, 'CreatePrimitive', 1), active: G.meth(GO, 'SetActive', 1),
    addComp: G.meth(GO, 'AddComponent', 1),
    mat: G.meth(RN, 'get_material', 0), col: G.meth(MT, 'set_color', 1),
    rnOn: G.meth(RN, 'set_enabled', 1) || G.meth(BE, 'set_enabled', 1),
    main: G.meth(CM, 'get_main', 0), trig: G.meth(CO, 'set_isTrigger', 1),
    vel: G.meth(RB, 'set_velocity', 1), getVel: G.meth(RB, 'get_velocity', 0),
    kin: G.meth(RB, 'set_isKinematic', 1), grav: G.meth(RB, 'set_useGravity', 1),
    font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
    tText: G.meth(TM, 'set_text', 1), tFont: G.meth(TM, 'set_font', 1),
    tSize: G.meth(TM, 'set_fontSize', 1), tChar: G.meth(TM, 'set_characterSize', 1),
    tAnchor: G.meth(TM, 'set_anchor', 1), tAlign: G.meth(TM, 'set_alignment', 1),
    tCol: G.meth(TM, 'set_color', 1), ts: G.meth(TI, 'set_timeScale', 1),
    key: G.meth(IN, 'GetKey', 1), oGet: null
  };
  const m = M;
  function scanMethod(k, name, argc, check) {
    if (!k || !F.meths || !F.mName || !F.mPar) return null;
    const it = Memory.alloc(Process.pointerSize);
    it.writePointer(ptr(0));
    for (let i = 0; i < 512; i++) {
      let mm; try { mm = F.meths(k, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      const np = F.mName(mm); if (!np || np.isNull()) continue;
      if (np.readUtf8String() !== name) continue;
      if (F.mPar(mm) !== argc) continue;
      if (check && !check(mm)) continue;
      return mm;
    }
    return null;
  }
  function ovrRawGet() {
    if (!OVR || !F.mParam || !F.tClass || !F.kName) return null;
    return scanMethod(OVR, 'Get', 2, (mm) => {
      if (lastReturnType(mm) !== 0x02) return false;
      const pk = paramClass(mm, 0);
      return !!pk && /RawButton$/.test(clsLabel(pk));
    });
  }
  if (F.mParam) {
    m.oGet = ovrRawGet();
    m.font = scanMethod(FT, 'CreateDynamicFontFromOSFont', 2, (mm) => paramType(mm, 0) === 0x0e) ||
             G.meth(FT, 'CreateDynamicFontFromOSFont', 2);
    m.key = scanMethod(IN, 'GetKey', 1, (mm) => paramType(mm, 0) !== 0x0e) ||
            G.meth(IN, 'GetKey', 1);
  }

  // -------------------------------------------------------------------- input
  const B = { menu: 0x00100100, a: 0x00000001, rt: 0x04000000, lt: 0x10000000,
              lg: 0x20000000, rg: 0x08000000, lstick: 0x00000400, rstick: 0x00000004 };
  let BSRC = 'fallback';
  function bindKeys() {
    const raw = m.oGet ? paramClass(m.oGet, 0) : null;
    const read = (name, fallback) => {
      if (!raw) return fallback;
      const f = G.fld(raw, name);
      if (!f) return fallback;
      const buf = Memory.alloc(4);
      try {
        F.fStatic(f, buf);
        const v = buf.readS32();
        if (v) return v;
      } catch (e) {}
      return fallback;
    };
    B.menu = (read('Start', 0x00100000) | read('X', 0x00000100)) >>> 0;
    B.a = read('A', 0x00000001);
    B.rt = read('RIndexTrigger', 0x04000000);
    B.lt = read('LIndexTrigger', 0x10000000);
    B.lg = read('LHandTrigger', 0x20000000);
    B.rg = read('RHandTrigger', 0x08000000);
    B.lstick = read('LThumbstick', 0x00000400);
    B.rstick = read('RThumbstick', 0x00000004);
    if (OVR && m.oGet) BSRC = 'ovr';
    else if (IN && m.key) BSRC = 'legacy';
    else BSRC = 'fallback';
  }
  const OVR_MASKS = [-2147483648, -1, 3];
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

  // -------------------------------------------------------------- game classes
  const GC = { Player: null, Tagger: null, Rig: null, NetPlayer: null, NetSystem: null, Room: null };
  function resolveAll() {
    GC.Player = clsIn([['GorillaLocomotion', 'Player'], ['GorillaLocomotion', 'GTPlayer'],
      ['', 'GorillaPlayer'], ['GorillaGame', 'GorillaPlayer']]) || cls('', 'Player');
    GC.Tagger = clsIn([['', 'GorillaTagger'], ['GorillaGame', 'GorillaTagger']]);
    GC.Rig = clsIn([['', 'VRRig'], ['GorillaGame', 'VRRig']]);
    GC.NetPlayer = clsIn([['', 'NetPlayer'], ['Photon.Realtime', 'Player'], ['Photon.Pun', 'PhotonPlayer']]);
    GC.NetSystem = clsIn([['', 'NetworkSystem'], ['GorillaGame', 'NetworkSystem']]);
    GC.Room = clsIn([['', 'RoomManager'], ['GorillaGame', 'RoomManager']]);
  }
  resolveAll();
  // -------------------------------------------------------------------- state
  const S = {
    open: false, page: 'home', cursor: 'hand', theme: 'dark', dead: false,
    scroll: 0, maxScroll: 0, viewTop: 0, viewBot: 0, rows: [], tracked: [],
    content: null, panel: null, bg: null, hover: -1, clickAt: 0, hold: false, dragKey: null,
    toggles: {}, status: '', statusAt: 0, speed: 1, jump: 1, speedOut: null, speedApplied: 1, lastSpeed: 1, speedKey: '',
    rigScale: 1, lastRigScale: 1, rigScaleKey: '', rigBase: null,
    armReach: 1, armOn: false, armMaxOff: -1, armBaseMax: 1, armSync: {}, armHooked: false,
    armHook: null, armTryAt: 0, armFld: null, armHeadT: null,
    localPtr: null, target: null, pCache: [], pAt: 0, grav: {}, memo: {},
    tick: null, keys: {}, rigNodes: [], rigRends: [], ghostOwner: '', ghostAt: 0,
    platAt: 0, teleAt: 0, cd: {}, cAt: 0, aimAt: 0, aimLatch: false, wasActive: false,
    panelScale: 1, footTx: null, footDefault: '', footShown: '',
    flySpeed: 0, cfgPaths: null, cfgPath: '', cfgRaw: '', cfgAt: 0, cfgLoads: 0, cfgCmdN: 0
  };
  const T = () => THEMES[S.theme];
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

  function say(msg) {
    S.status = String(msg).slice(0, 56);
    S.statusAt = Date.now();
    if (S.open) footText(S.status);
    send('[gt] ' + msg);
  }
  function bad(msg) { say('n/a ' + msg); }
  function footText(txt) {
    if (!S.footTx || !S.footTx.tm) return;
    const t = String(txt);
    if (S.footShown === t) return;
    S.footShown = t;
    G.callSafe(m.tText, S.footTx.tm, [jstr(t)]);
  }

  // ------------------------------------------------------------------ objects
  function hex(c, a) {
    const h = (c || '#FFFFFF').replace('#', '');
    const r = parseInt(h.slice(0, 2), 16) / 255, g = parseInt(h.slice(2, 4), 16) / 255, b = parseInt(h.slice(4, 6), 16) / 255;
    return { r, g, b, a: a === undefined ? 1 : a };
  }
  function tint(h, c, a) {
    if (!h || !h.r) return;
    const col = hex(c, a);
    const mm = G.callSafe(m.mat, h.r, []);
    if (!mm || mm.isNull()) return;
    const cp = SCR.add(240);
    cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(col.a);
    G.callSafe(m.col, mm, [cp]);
  }
  function setActive(h, on) {
    if (!h || !h.o) return;
    G.callSafe(m.active, h.o, [G.b8(on)]);
  }
  function empty(nm) {
    try {
      if (!F.objNew) return null;
      const go = F.objNew(GO);
      if (!go || go.isNull()) return null;
      const ctor = G.meth(GO, '.ctor', 0);
      if (ctor) {
        G.callSafe(ctor, go, []);
        if (LAST_THREW) { G.callSafe(m.destroy, null, [go]); return null; }
      } else if (F.objInit) {
        try { F.objInit(go); } catch (e) { G.callSafe(m.destroy, null, [go]); return null; }
      } else { G.callSafe(m.destroy, null, [go]); return null; }
      if (nm) { const js = jstr(nm); if (js) G.callSafe(m.setName, go, [js]); }
      const t = G.callSafe(m.goTr, go, []);
      if (!t || t.isNull()) { G.callSafe(m.destroy, null, [go]); return null; }
      return { o: go, t: t, r: null };
    } catch (e) { return null; }
  }
  function prim(type, w, h, c, a, nm, solid) {
    const go = G.callSafe(m.prim, null, [G.i32(type)]);
    if (!go || go.isNull()) return null;
    if (nm) { const js = jstr(nm); if (js) G.callSafe(m.setName, go, [js]); }
    const t = G.callSafe(m.goTr, go, []);
    if (!t || t.isNull()) { G.callSafe(m.destroy, null, [go]); return null; }
    G.callSafe(m.scale, t, [G.vec(w, h, 1)]);
    const co = G.callSafe(m.comp, go, [G.type(CO)]);
    if (co && !co.isNull()) G.callSafe(m.trig, co, [G.b8(!solid)]);
    const r = G.callSafe(m.comp, go, [G.type(RN)]);
    const h1 = { o: go, t: t, r: r && !r.isNull() ? r : null };
    tint(h1, c, a);
    return h1;
  }
  const FONTS = new Map();
  function fontFor(size) {
    if (!m.font) return null;
    if (FONTS.has(size)) return FONTS.get(size);
    let f = null;
    for (const n of ['Arial', 'Roboto', 'Noto Sans', 'Droid Sans', 'sans-serif']) {
      const js = jstr(n);
      if (!js) continue;
      f = G.callSafe(m.font, null, [js, G.i32(size)]);
      if (f && !f.isNull()) break;
    }
    if (!f || f.isNull()) f = null;
    FONTS.set(size, f);
    return f;
  }
  function tcol(h, c) {
    if (!h || !h.tm) return;
    const col = hex(c);
    const cp = SCR.add(240);
    cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(1);
    G.callSafe(m.tCol, h.tm, [cp]);
  }
  function text(str, size, c, anchor, align) {
    const go = empty(null);
    if (!go) return null;
    const tm = G.callSafe(m.addComp, go.o, [G.type(TM)]);
    if (!tm || tm.isNull()) { kill1(go); return null; }
    const f = fontFor(size);
    if (f) G.callSafe(m.tFont, tm, [f]);
    G.callSafe(m.tSize, tm, [G.i32(size)]);
    G.callSafe(m.tChar, tm, [G.f32(CHAR_SIZE)]);
    G.callSafe(m.tAnchor, tm, [G.i32(anchor === undefined ? 3 : anchor)]);
    G.callSafe(m.tAlign, tm, [G.i32(align === undefined ? 0 : align)]);
    const js = jstr(String(str));
    if (js) G.callSafe(m.tText, tm, [js]);
    const h = { o: go.o, t: go.t, tm: tm };
    tcol(h, c);
    return h;
  }
  function addText(str, size, c, x, y, z, anchor, align) {
    const h = text(str, size, c, anchor, align);
    if (h) place(h, x, y, z === undefined ? 0.004 : z);
    return h;
  }
  function kill1(h) { if (h && h.o) { try { G.callSafe(m.destroy, null, [h.o]); } catch (e) {} } }
  function clearTracked() {
    for (const h of S.tracked) kill1(h);
    S.tracked = []; S.rows = []; S.hover = -1;
    S.footTx = null; S.footShown = '';
  }
  function place(h, x, y, z) {
    if (!h || !S.content) return;
    const zz = -(z === undefined ? 0.001 : z);
    G.callSafe(m.setParent, h.t, [S.content, G.b8(false)]);
    G.callSafe(m.setLpos, h.t, [G.vec(x, y, zz)]);
    h.x = x; h.y = y; h.w = h.w || 0; h.h = h.h || 0;
    S.tracked.push(h);
  }

  // ------------------------------------------------------------ object helpers
  function instances(k) {
    if (!k || !m.find) return [];
    const r = G.callSafe(m.find, null, [G.type(k)]);
    if (!r || r.isNull()) return [];
    const n = r.add(ARRLEN).readU32();
    const out = [];
    for (let i = 0; i < n && i < 128; i++) {
      const o = r.add(ARR0 + i * Process.pointerSize).readPointer();
      if (o && !o.isNull()) out.push(o);
    }
    return out;
  }
  function tfAny(o) {
    if (!o) return null;
    if (o.t) return o.t;
    let t = G.callSafe(m.tr, o, []);
    if (t && !t.isNull()) return t;
    const go = G.callSafe(m.go, o, []);
    if (go && !go.isNull()) { t = G.callSafe(m.goTr, go, []); if (t && !t.isNull()) return t; }
    return null;
  }
  function posOf(o) { const t = tfAny(o); return t ? G.v3(G.callSafe(m.pos, t, [])) : { x: 0, y: 0, z: 0 }; }
  function fwdOf(o) {
    if (!o) return { x: 0, y: 0, z: 1 };
    let t = tfAny(o);
    if (!t || t.isNull()) t = o;
    const r = G.callSafe(m.fwd, t, []);
    return r && !r.isNull() && !LAST_THREW ? G.v3(r) : { x: 0, y: 0, z: 1 };
  }
  function camT() {
    if (!m.main) return null;
    const c = G.callSafe(m.main, null, []);
    if (!c || c.isNull()) return null;
    const t = G.callSafe(m.tr, c, []);
    return t && !t.isNull() ? t : null;
  }
  function handTs() {
    const out = [];
    if (!OVRH) return out;
    const hs = instances(OVRH);
    if (!hs.length) return out;
    const pose = G.meth(OVRH, 'get_PointerPose', 0);
    for (let i = 0; i < hs.length && i < 4; i++) {
      const h = hs[i];
      let t = null;
      if (pose) { const r = G.callSafe(pose, h, []); if (r && !r.isNull()) t = r; }
      if (!t) { const r = G.callSafe(m.tr, h, []); if (r && !r.isNull()) t = r; }
      if (t) out.push(t);
    }
    return out;
  }
  function readPtrAt(p, off) {
    if (!p || off <= 0) return null;
    try { const q = p.add(off).readPointer(); return q && !q.isNull() ? q : null; } catch (e) { return null; }
  }
  function readPtrField(k, obj, names) {
    if (!k || !obj) return null;
    for (const n of names) { const f = G.fld(k, n); if (!f) continue; const q = readPtrAt(obj, G.off(f)); if (q) return q; }
    return null;
  }
  function readStrField(k, obj, names) {
    const q = readPtrField(k, obj, names);
    return q ? il2Str(q, 48) : '';
  }
  function readBoolField(k, obj, names) {
    if (!k || !obj) return false;
    for (const n of names) {
      const f = G.fld(k, n); if (!f) continue;
      const off = G.off(f); if (off <= 0) continue;
      try { if (obj.add(off).readU8()) return true; } catch (e) {}
    }
    return false;
  }
  function readIntField(k, obj, names, dflt) {
    if (!k || !obj) return dflt || 0;
    for (const n of names) {
      const f = G.fld(k, n); if (!f) continue;
      const off = G.off(f); if (off <= 0) continue;
      try { const v = obj.add(off).readS32(); if (v) return v; } catch (e) {}
    }
    return dflt || 0;
  }
  function staticOf(k) {
    return k ? G.staticObj(k, ['Instance', 'instance'], ['get_Instance', 'get_instance']) : null;
  }
  function gtPlayer() {
    const k = GC.Player;
    if (!k) return null;
    let p = staticOf(k);
    if (p && !p.isNull()) return p;
    const all = instances(k);
    return all.length ? all[0] : null;
  }
  function rbOfObj(o) {
    if (!o) return null;
    let rb = G.callSafe(m.compC, o, [G.type(RB)]);
    if (rb && !rb.isNull()) return rb;
    let cur = tfAny(o);
    for (let i = 0; i < 5 && cur && !cur.isNull(); i++) {
      rb = G.callSafe(m.compC, cur, [G.type(RB)]);
      if (rb && !rb.isNull()) return rb;
      const p = G.callSafe(m.parent, cur, []);
      cur = p && !p.isNull() ? p : null;
    }
    return null;
  }
  function body() {
    const p = S.localPtr || (S.localPtr = gtPlayer());
    if (!p) return null;
    let rb = readPtrField(GC.Player, p, ['rb', 'Rigidbody', 'bodyRb']);
    if (!rb || rb.isNull()) rb = rbOfObj(p);
    return { p: p, rb: rb && !rb.isNull() ? rb : null, t: tfAny(p) };
  }
  function localRigObj() {
    const k = GC.Tagger;
    if (!k) return null;
    const tg = staticOf(k) || (instances(k)[0] || null);
    if (!tg) return null;
    return readPtrField(k, tg, ['offlineVRRig', 'myRig', 'rig', 'VRRig', 'myPlayer']);
  }
  function nameOfTarget(o, K) {
    let s = readStrField(K, o, ['NickName', 'nickName', 'playerName', 'PlayerName', 'displayName', 'DisplayName']);
    if (s) return s;
    const list = methodsMatching(K, /^(get_)?(NickName|PlayerName|DisplayName)$/i, 0);
    for (const c of list) { const r = G.callSafe(c.mm, o, []); s = il2Str(r, 48); if (s) return s; }
    const np = readPtrField(K, o, ['player', 'Player', 'creator', 'Creator', 'owner', 'Owner', 'netPlayer', 'NetPlayer']);
    if (np && GC.NetPlayer) {
      s = readStrField(GC.NetPlayer, np, ['NickName', 'nickName', 'UserName', 'userName', 'playerName', 'PlayerName']);
      if (s) return s;
      const ml = methodsMatching(GC.NetPlayer, /^(get_)?(NickName|UserName|PlayerName)$/i, 0);
      for (const c of ml) { const r = G.callSafe(c.mm, np, []); s = il2Str(r, 48); if (s) return s; }
    }
    return 'player';
  }
  function targetKind() { return GC.Rig || GC.NetPlayer || null; }
  function targets(force) {
    const now = Date.now();
    if (!force && S.pAt && now - S.pAt < 400) return S.pCache;
    S.pAt = now;
    const K = targetKind();
    if (!K) return (S.pCache = []);
    const lp = S.localPtr || gtPlayer();
    const lr = localRigObj();
    if (!lr) return (S.pCache = []);
    const lt = tfAny(lr), lpT = lp ? tfAny(lp) : null;
    const out = [];
    for (const o of instances(K)) {
      if (lr && o.equals(lr)) continue;
      if (readBoolField(K, o, ['isLocal', 'IsLocal', 'isMine', 'IsMine'])) continue;
      const ot = tfAny(o);
      if (lt && ot && ot.equals(lt)) continue;
      if (lpT && ot && ot.equals(lpT)) continue;
      out.push({ p: o, name: nameOfTarget(o, K), clsK: K });
      if (out.length >= 24) break;
    }
    S.pCache = out;
    return out;
  }
  function target() {
    if (S.target && S.pCache.some((x) => x.p.equals(S.target.p))) return S.target;
    S.target = null;
    return null;
  }
  // ------------------------------------------------------------- ghost + mods
  function camChainSet() {
    const set = new Set();
    let c = camT();
    for (let i = 0; i < 12 && c && !c.isNull(); i++) {
      set.add(c.toString());
      const p = G.callSafe(m.parent, c, []);
      c = p && !p.isNull() ? p : null;
    }
    return set;
  }
  function ghostRoot() {
    const lr = localRigObj();
    const rt = lr ? tfAny(lr) : null;
    if (rt) return rt;
    const b = body();
    return (b && b.t) ? b.t : null;
  }
  function rigTargetsFor(root) {
    const blocked = camChainSet();
    const gos = [], rends = [];
    let level = [root];
    for (let d = 0; d < 4 && level.length && gos.length < 8; d++) {
      const next = [];
      for (const tr of level) {
        const cnt = G.int(G.callSafe(m.childCount, tr, []));
        for (let i = 0; i < cnt && i < 24 && gos.length < 8; i++) {
          const ch = G.callSafe(m.child, tr, [G.i32(i)]);
          if (!ch || ch.isNull()) continue;
          const s = il2Str(G.callSafe(m.name, ch, []), 64);
          if (/visual|rig|body|avatar|model|skin/i.test(s) && !blocked.has(ch.toString())) {
            const go = G.callSafe(m.go, ch, []);
            if (go && !go.isNull()) gos.push(go);
            next.push(ch);
          } else next.push(ch);
        }
      }
      level = next;
    }
    if (!gos.length) {
      // Fallback: renderers under the local player, never on the camera chain.
      for (const r of instances(RN)) {
        const t = tfAny(r);
        if (!t || blocked.has(t.toString())) continue;
        let cur = t, inRoot = false;
        for (let d = 0; d < 12 && cur && !cur.isNull(); d++) {
          if (cur.equals(root)) { inRoot = true; break; }
          const p = G.callSafe(m.parent, cur, []);
          cur = p && !p.isNull() ? p : null;
        }
        if (inRoot) { rends.push(r); if (rends.length >= 24) break; }
      }
    }
    return { gos: gos, rends: rends };
  }
  function applyGhost(tg, hide) {
    for (const go of tg.gos) G.callSafe(m.active, go, [G.b8(!hide)]);
    for (const r of tg.rends) G.callSafe(m.rnOn, r, [G.b8(!hide)]);
  }
  function restoreGhostTracked(keepGos, keepRends) {
    const kg = keepGos ? new Set(keepGos.map((o) => o.toString())) : null;
    const kr = keepRends ? new Set(keepRends.map((o) => o.toString())) : null;
    for (const go of S.rigNodes) {
      if (!kg || !kg.has(go.toString())) G.callSafe(m.active, go, [G.b8(true)]);
    }
    for (const r of S.rigRends) {
      if (!kr || !kr.has(r.toString())) G.callSafe(m.rnOn, r, [G.b8(true)]);
    }
    S.rigNodes = keepGos || [];
    S.rigRends = keepRends || [];
  }
  function ghostApply(announce) {
    const root = ghostRoot();
    if (!root) {
      restoreGhostTracked([], []);
      S.ghostOwner = '';
      if (announce) bad('rig');
      return false;
    }
    const tg = rigTargetsFor(root);
    const n = tg.gos.length + tg.rends.length;
    restoreGhostTracked(tg.gos, tg.rends);
    applyGhost(tg, true);
    S.rigNodes = tg.gos; S.rigRends = tg.rends;
    S.ghostOwner = n ? root.toString() : '';
    S.ghostAt = Date.now();
    if (announce) say(n ? 'ghost on' : 'no rig found');
    return n > 0;
  }
  function showGhost(announce) {
    restoreGhostTracked([], []);
    const root = ghostRoot();
    if (root) applyGhost(rigTargetsFor(root), false);
    S.ghostOwner = ''; S.ghostAt = 0;
    if (announce) say('ghost off');
  }
  function hideRig(on) {
    if (on) {
      const root = ghostRoot();
      if (S.toggles.ghost && S.ghostOwner && root && S.ghostOwner === root.toString() &&
          (S.rigNodes.length || S.rigRends.length)) return true;
      S.ghostOwner = '';
      return ghostApply(true);
    }
    showGhost(true);
    return true;
  }
  function ghostSync(now) {
    if (!S.toggles.ghost) return;
    if (now - (S.ghostAt || 0) < 500) return;
    S.ghostAt = now;
    const root = ghostRoot();
    if (!root) { restoreGhostTracked([], []); S.ghostOwner = ''; return; }
    const tg = rigTargetsFor(root);
    if (!tg.gos.length && !tg.rends.length) { restoreGhostTracked([], []); S.ghostOwner = ''; return; }
    restoreGhostTracked(tg.gos, tg.rends);
    applyGhost(tg, true);
    S.rigNodes = tg.gos; S.rigRends = tg.rends; S.ghostOwner = root.toString();
  }
  const PLAT = [];
  function platform() {
    const b = body(); if (!b || !b.p) return;
    const p = posOf(b.p);
    const h = prim(3, 1.2, 0.06, T().line, 1, 'gt_plat', true);
    if (!h) return;
    G.callSafe(m.setPos, h.t, [G.vec(p.x, p.y - 0.55, p.z)]);
    PLAT.push(h);
    if (PLAT.length > 3) kill1(PLAT.shift());
  }
  function dropPlatforms() { while (PLAT.length) kill1(PLAT.pop()); }
  function megaJump() {
    const b = body();
    if (!b || !b.rb) { bad('jump'); return false; }
    G.callSafe(m.vel, b.rb, [G.vec(0, 11 * S.jump, 0)]);
    say('jump');
    return true;
  }
  function speed() {
    if (!m.getVel || !m.vel) return;
    if (S.speed <= 1.001 && S.speedApplied <= 1.001) { S.speedOut = null; return; }
    const b = body();
    if (!b || !b.rb) { S.speedKey = ''; S.speedOut = null; S.speedApplied = 1; return; }
    const rb = b.rb;
    const key = rb.toString();
    if (S.speedKey !== key) { S.speedKey = key; S.speedOut = null; S.speedApplied = 1; }
    const rv = G.callSafe(m.getVel, rb, []);
    if (!rv || rv.isNull() || LAST_THREW) return;
    const v = G.v3(rv);
    const out = S.speedOut;
    const tol = out ? Math.max(0.05, 0.05 * Math.max(Math.hypot(v.x, v.z), Math.hypot(out.x, out.z))) : 0;
    const same = !!out && Math.hypot(v.x - out.x, v.z - out.z) <= tol;
    // The game wrote a new speed (or stopped us): scale that new value once.
    // If the value is still the one we wrote (small drift only), just follow it
    // so the boost is not applied again and again.
    let nx, nz;
    if (same) {
      if (S.speedApplied === S.speed) { S.speedOut = { x: v.x, z: v.z }; return; }
      const ratio = S.speed / (S.speedApplied || 1);
      nx = v.x * ratio; nz = v.z * ratio;
    } else {
      if (S.speed <= 1.001) { S.speedOut = { x: v.x, z: v.z }; S.speedApplied = 1; return; }
      nx = v.x * S.speed; nz = v.z * S.speed;
    }
    if (Math.abs(nx) < 0.01 && Math.abs(nz) < 0.01) {
      S.speedOut = { x: 0, z: 0 };
      S.speedApplied = S.speed;
      return;
    }
    if (!isFinite(nx) || !isFinite(nz)) return;
    G.callSafe(m.vel, rb, [G.vec(nx, v.y, nz)]);
    if (LAST_THREW) return;
    S.speedOut = { x: nx, z: nz };
    S.speedApplied = S.speed;
  }
  // Take the speed boost back out of the current velocity before clearing it.
  function resetSpeed() {
    if (S.speedApplied > 1.001 && S.speedOut && m.getVel && m.vel) {
      const b = body();
      if (b && b.rb) {
        const rv = G.callSafe(m.getVel, b.rb, []);
        if (rv && !rv.isNull() && !LAST_THREW) {
          const v = G.v3(rv);
          const tol = Math.max(0.05, 0.05 * Math.hypot(S.speedOut.x, S.speedOut.z));
          if (Math.hypot(v.x - S.speedOut.x, v.z - S.speedOut.z) <= tol) {
            const inv = 1 / S.speedApplied;
            const nx = v.x * inv, nz = v.z * inv;
            if (isFinite(nx) && isFinite(nz)) G.callSafe(m.vel, b.rb, [G.vec(nx, v.y, nz)]);
          }
        }
      }
    }
    S.speed = 1; S.lastSpeed = 1; S.speedOut = null; S.speedApplied = 1; S.speedKey = '';
  }
  function rigScaleTick(force) {
    const lr = localRigObj(); if (!lr) return false;
    const t = tfAny(lr); if (!t) return false;
    if (!m.scale) return false;
    const key = t.toString();
    if (S.rigScaleKey !== key || !S.rigBase) {
      S.rigScaleKey = key;
      S.lastRigScale = -1;
      let base = null;
      if (m.getScale) {
        const rv = G.callSafe(m.getScale, t, []);
        if (rv && !rv.isNull() && !LAST_THREW) {
          const v = G.v3(rv);
          if (v && isFinite(v.x) && isFinite(v.y) && isFinite(v.z) && v.x !== 0 && v.y !== 0 && v.z !== 0) {
            base = { x: v.x, y: v.y, z: v.z };
          }
        }
      }
      S.rigBase = base || { x: 1, y: 1, z: 1 };
    }
    if (!force && S.rigScale === S.lastRigScale) return true;
    const s = S.rigScale;
    const b = S.rigBase || { x: 1, y: 1, z: 1 };
    G.callSafe(m.scale, t, [G.vec(b.x * s, b.y * s, b.z * s)]);
    if (LAST_THREW) return false;
    S.lastRigScale = s;
    return true;
  }
  function noclip(on) {
    const b = body(); if (!b || !b.rb) return false;
    G.callSafe(m.kin, b.rb, [G.b8(on)]);
    return true;
  }

  // ------------------------------------------------- real long arms + wrist fly
  // Long arms without headlock: the real controller transforms are stretched
  // away from the head, so the game's own hand followers, grabbing, climbing
  // and collision reach further. Tracking and head movement stay normal.
  function armFields() {
    if (S.armFld) return S.armFld;
    const k = GC.Player; if (!k) return null;
    const one = (names) => {
      for (const n of names) { const f = G.fld(k, n); if (!f) continue; const o = G.off(f); if (o > 0) return o; }
      return -1;
    };
    const out = {
      lc: one(['leftControllerTransform', 'LeftControllerTransform']),
      rc: one(['rightControllerTransform', 'RightControllerTransform']),
      hc: one(['headCollider', 'HeadCollider']),
      max: one(['maxArmLength', 'MaxArmLength'])
    };
    if (out.lc <= 0 && out.rc <= 0) return null;
    S.armFld = out;
    return out;
  }
  function posOff(tr) {
    if (!tr) return null;
    const r = G.callSafe(m.pos, tr, []);
    return r && !r.isNull() ? G.v3(r) : null;
  }
  function restoreArm(restoreSize) {
    S.armSync = {};
    S.armOn = false;
    if (restoreSize && S.armMaxOff > 0) {
      const p = S.localPtr || gtPlayer();
      if (p) { try { p.add(S.armMaxOff).writeFloat(S.armBaseMax || 1); } catch (e) {} }
      S.armMaxOff = -1;
    }
  }
  function longArmsTick() {
    const on = !!S.toggles.longarms;
    const reach = S.armReach;
    if (!on || reach <= 1.001) {
      if (S.armOn || S.armMaxOff > 0) restoreArm(true);
      return;
    }
    const p = S.localPtr || (S.localPtr = gtPlayer());
    const fld = armFields();
    if (!p || !fld) return;
    let headT = S.armHeadT;
    if (!headT || headT.isNull()) {
      const hc = fld.hc > 0 ? readPtrAt(p, fld.hc) : null;
      const t = hc ? tfAny(hc) : null;
      if (t) { headT = t; S.armHeadT = t; }
    }
    let head = headT ? posOff(headT) : null;
    if (!head) { const c = camT(); head = c ? posOff(c) : null; }
    if (!head) return;
    if (!S.armOn) {
      S.armOn = true;
      S.armSync = {};
      S.armMaxOff = -1;
      S.armBaseMax = 1;
      if (fld.max > 0) {
        try {
          const v = p.add(fld.max).readFloat();
          if (isFinite(v) && v > 0.05 && v < 100) S.armBaseMax = v;
          S.armMaxOff = fld.max;
        } catch (e) { S.armMaxOff = -1; }
      }
    }
    // Raise the game's arm length clamp so the stretched reach is not cut off.
    if (S.armMaxOff > 0) {
      try { p.add(S.armMaxOff).writeFloat(S.armBaseMax * reach); } catch (e) {}
    }
    const trs = [fld.lc > 0 ? readPtrAt(p, fld.lc) : null, fld.rc > 0 ? readPtrAt(p, fld.rc) : null];
    for (let i = 0; i < 2; i++) {
      const tr = trs[i]; if (!tr) continue;
      const cur = posOff(tr); if (!cur) continue;
      const key = tr.toString();
      const rec = S.armSync[key];
      let rel;
      if (rec && Math.abs(cur.x - rec.lx) < 0.0015 && Math.abs(cur.y - rec.ly) < 0.0015 && Math.abs(cur.z - rec.lz) < 0.0015) {
        // Tracking has not overwritten our write yet: reuse the raw offset (no compounding).
        rel = rec.rel;
      } else {
        rel = { x: cur.x - head.x, y: cur.y - head.y, z: cur.z - head.z };
      }
      const tx = head.x + rel.x * reach;
      const ty = head.y + rel.y * reach;
      const tz = head.z + rel.z * reach;
      G.callSafe(m.setPos, tr, [G.vec(tx, ty, tz)]);
      S.armSync[key] = { rel: rel, lx: tx, ly: ty, lz: tz };
    }
  }
  function wristDir() {
    const p = S.localPtr || (S.localPtr = gtPlayer());
    const fld = armFields();
    if (!p || !fld || fld.rc <= 0) return null;
    const tr = readPtrAt(p, fld.rc);
    if (!tr) return null;
    const r = G.callSafe(m.fwd, tr, []);
    if (!r || r.isNull()) return null;
    const v = G.v3(r);
    if (!isFinite(v.x) || !isFinite(v.y) || !isFinite(v.z)) return null;
    if (Math.abs(v.x) + Math.abs(v.y) + Math.abs(v.z) < 0.01) return null;
    return v;
  }
  function wristFly(b0) {
    if (S.open) return;
    const b = b0 || body();
    if (!b || !b.rb) return;
    const w = wristDir();
    const c = w ? null : camT();
    const f = w || (c ? fwdOf(c) : { x: 0, y: 0, z: 1 });
    const sp = S.flySpeed > 0 ? S.flySpeed : 3.2 * Math.max(1, S.speed || 1);
    G.callSafe(m.vel, b.rb, [G.vec(f.x * sp, f.y * sp, f.z * sp)]);
  }
  function tickGlide() {
    if (!S.toggles.glide || S.toggles.fly || S.toggles.noclip) return;
    const b = body(); if (!b || !b.rb || !m.getVel || !m.vel) return;
    const rv = G.callSafe(m.getVel, b.rb, []);
    if (!rv || rv.isNull() || LAST_THREW) return;
    const v = G.v3(rv);
    if (v.y >= -1.6) return;
    G.callSafe(m.vel, b.rb, [G.vec(v.x, -1.6, v.z)]);
  }
  function dash() {
    const b = body();
    const c = camT();
    if (b && b.rb && m.vel && c) {
      const f = fwdOf(c);
      const fl = Math.hypot(f.x, f.z) || 1;
      const sp = Math.max(1, S.speed || 1), jp = Math.max(1, S.jump || 1);
      G.callSafe(m.vel, b.rb, [G.vec((f.x / fl) * 11 * sp, 3.5 * jp, (f.z / fl) * 11 * sp)]);
      if (!LAST_THREW) { say('dash'); return true; }
    }
    say('no dash'); return false;
  }
  function installArmHook() {
    if (S.armHooked || !GC.Player || typeof Interceptor === 'undefined') return;
    const now = Date.now();
    if (S.armTryAt && now - S.armTryAt < 2000) return;
    S.armTryAt = now;
    let mm = null;
    try { mm = G.meth(GC.Player, 'LateUpdate', 0); } catch (e) { mm = null; }
    if (!mm || mm.isNull()) { try { mm = G.meth(GC.Player, 'Update', 0); } catch (e) { mm = null; } }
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
      S.armHook = Interceptor.attach(mp, {
        onEnter() {
          if (S.dead) return;
          try {
            if (S.toggles.longarms || S.armOn) longArmsTick();
            if (S.toggles.fly) wristFly();
            if (S.toggles.noclip) { const b = body(); if (b && b.rb) G.callSafe(m.kin, b.rb, [G.b8(true)]); }
          } catch (e) {}
        }
      });
      S.armHooked = true;
    } catch (e) { S.armHook = null; }
  }

  function modsOn() {
    if (S.speed !== 1 || S.speedApplied !== 1 || S.rigScale !== 1 || S.armOn) return true;
    for (const k in S.toggles) if (S.toggles[k]) return true;
    return false;
  }
  function mods(now) {
    const b = body();
    if (b && b.rb) {
      if (S.toggles.noclip) G.callSafe(m.kin, b.rb, [G.b8(true)]);
      if (S.toggles.fly && !S.armHooked) wristFly(b);
    }
    if (!S.armHooked) longArmsTick();
    if (S.toggles.plat && now - (S.platAt || 0) > 120) { S.platAt = now; platform(); }
    if (S.toggles.tele && !S.open && now - (S.teleAt || 0) > 420) { S.teleAt = now; teleToAim(); }
    ghostSync(now);
    if (S.toggles.glide) tickGlide();
    speed();
    rigScaleTick(false);
  }

  // ------------------------------------------------------------- aim + target
  function aimTarget() {
    const c = camT(); if (!c) return null;
    const o = posOf(c), f = fwdOf(c);
    const cos = Math.cos(AIM_DEG * Math.PI / 180);
    let best = null, bd = 1e9;
    for (const it of targets()) {
      const q = posOf(it.p);
      const dx = q.x - o.x, dy = q.y - o.y, dz = q.z - o.z;
      const d = Math.hypot(dx, dy, dz);
      if (d < 0.2 || d > AIM_MAX) continue;
      if ((dx * f.x + dy * f.y + dz * f.z) / d < cos) continue;
      if (d < bd) { bd = d; best = it; }
    }
    return best;
  }
  function teleToAim() {
    const it = aimTarget(); if (!it) return false;
    return teleTo(it);
  }
  function contact(now) {
    if (!S.toggles.touchKick && !S.toggles.touchFling && !S.toggles.touchPull) return;
    if (S.open) return;
    if (now - (S.cAt || 0) < 160) return;
    S.cAt = now;
    const b = body(); if (!b || !b.p) return;
    const me = posOf(b.p);
    for (const it of targets()) {
      const k = it.p.toString();
      if (now - (S.cd[k] || 0) < TOUCH_CD) continue;
      const q = posOf(it.p);
      const dx = q.x - me.x, dy = q.y - me.y, dz = q.z - me.z;
      if (dx * dx + dy * dy + dz * dz > TOUCH_R * TOUCH_R) continue;
      S.cd[k] = now;
      if (Object.keys(S.cd).length > 64) S.cd = {};
      if (S.toggles.touchKick) kick(it, true);
      if (S.toggles.touchFling) fling(it, true);
      if (S.toggles.touchPull) pullTo(it, me);
    }
  }
  function aimFire(now) {
    if (!S.toggles.aimKick && !S.toggles.aimFling && !S.toggles.aimPull) {
      S.aimLatch = false;
      return;
    }
    const on = held('rt');
    if (!on) { S.aimLatch = false; return; }
    if (S.open) return;
    if (S.aimLatch) return;
    S.aimLatch = true;
    if (now - (S.aimAt || 0) < AIM_CD) return;
    S.aimAt = now;
    const it = aimTarget(); if (!it) return;
    if (S.toggles.aimKick) kick(it, true);
    if (S.toggles.aimFling) fling(it, true);
    if (S.toggles.aimPull) {
      const b = body(); if (b && b.p) pullTo(it, posOf(b.p));
    }
  }

  // ------------------------------------------------------------------ actions
  function fling(it, quiet) {
    if (!it || !it.p) return false;
    const b = body(); if (!b) { if (!quiet) bad('fling'); return false; }
    const a = posOf(b.p), c = posOf(it.p);
    let dx = c.x - a.x, dz = c.z - a.z;
    const l = Math.hypot(dx, dz) || 1;
    dx /= l; dz /= l;
    const dy = Math.max(0, c.y - a.y);
    const rb = rbOfObj(it.p);
    if (!rb) { if (!quiet) bad('fling'); return false; }
    G.callSafe(m.kin, rb, [G.b8(false)]);
    G.callSafe(m.vel, rb, [G.vec(dx * 13, 7 + dy * 4, dz * 13)]);
    if (LAST_THREW) { if (!quiet) bad('fling'); return false; }
    return true;
  }
  function teleTo(it) {
    if (!it || !it.p) return false;
    const b = body(); if (!b || !b.t) return false;
    const c = posOf(it.p);
    G.callSafe(m.setPos, b.t, [G.vec(c.x, c.y + 0.15, c.z)]);
    return !LAST_THREW;
  }
  function pullTo(it, dest) {
    if (!it || !it.p || !dest) return false;
    const tr = tfAny(it.p); if (!tr) return false;
    G.callSafe(m.setPos, tr, [G.vec(dest.x, dest.y + 0.1, dest.z)]);
    return !LAST_THREW;
  }
  function gravOff(it, on) {
    if (!it || !it.p) return false;
    const rb = rbOfObj(it.p);
    if (!rb) return false;
    G.callSafe(m.grav, rb, [G.b8(!on)]);
    if (LAST_THREW) return false;
    if (on) {
      S.grav[it.p.toString()] = { p: it.p, rb: rb };
      G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    } else delete S.grav[it.p.toString()];
    return true;
  }
  const KICK_RE = /^(kick|kickplayer|kicktarget|removeplayer|ban|banplayer|disconnectplayer)$/i;
  function kick(it, quiet) {
    if (!it || !it.p) { if (!quiet) bad('kick'); return false; }
    for (const pair of [[GC.Room, 'room'], [GC.NetSystem, 'net'], [GC.Tagger, 'tagger'], [GC.Player, 'player']]) {
      const k = pair[0]; if (!k) continue;
      const list = methodsMatching(k, KICK_RE, 2);
      if (!list.length) continue;
      const inst = instances(k)[0] || staticOf(k) || null;
      for (const c of list) {
        // Never call zero-argument kick/close methods: they can target the local player.
        if (c.argc === 0) continue;
        if (c.argc > 1) continue;
        const tc = paramType(c.mm, 0);
        let arg = null;
        if (isIntType(tc)) {
          const np = it.clsK === GC.NetPlayer ? it.p : readPtrField(it.clsK, it.p, ['player', 'Player', 'creator', 'Creator', 'owner', 'Owner', 'netPlayer', 'NetPlayer']);
          const id = readIntField(GC.NetPlayer, np, ['ActorNumber', 'actorNumber', 'PlayerId', 'playerId']);
          if (id) arg = G.num(tc, id);
        } else if (canPassClass(c.mm, 0, it.clsK)) {
          arg = it.p;
        }
        if (!arg) continue;
        if (G.did(c.mm, inst, [arg])) { send('[gt] kick ' + pair[1] + '.' + c.name + '(' + clsLabel(it.clsK) + ')'); return true; }
      }
    }
    if (!quiet) bad('kick');
    return false;
  }
  // ---------------------------------------------------------------------- UI
  function btn(label, x, y, w, h, act, o) {
    o = o || {};
    const T_ = T();
    const base = o.danger ? T_.danger : T_.card;
    const z = o.z === undefined ? 0.002 : o.z;
    const fs = o.fs || 44;
    const h1 = prim(5, w, h, base, 1, 'gt_btn');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, z);
    const small = w < 0.055;
    const fg = o.danger ? '#FFFFFF' : T_.ink;
    const tx = addText(label, fs, fg, small ? x : x - w / 2 + 0.008, y, z + 0.002,
                      small ? 4 : 3, small ? 1 : 0);
    const rec = { o: h1.o, t: h1.t, r: h1.r, x, y, w, h, act, base, label, kind: 'btn', hot: base,
                  lbl: tx, danger: !!o.danger, fg };
    S.rows.push(rec);
    return rec;
  }
  function tog(label, x, y, w, h, id, act) {
    const on = !!S.toggles[id];
    const r = btn(label + (on ? '  [ON]' : ''), x, y, w, h, () => {
      S.toggles[id] = !S.toggles[id];
      if (act) act(S.toggles[id]);
      refresh();
    });
    if (r) {
      r.kind = 'tog'; r.id = id;
      if (on) { r.base = T().accent; tint(r, T().accent, 1); }
    }
    return r;
  }
  function sld(key, label, x, y, w, h, val, act, fmt) {
    const h1 = prim(5, w, h, T().card, 1, 'gt_sld');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, 0.002);
    const barW = w - 0.014;
    const f = clamp(val, 0, 1);
    const fw = Math.max(barW * f, 0.004);
    const fill = prim(5, fw, 0.005, T().accent, 1, 'gt_fill');
    if (fill) place(fill, x - w / 2 + 0.007 + fw / 2, y - 0.007, 0.003);
    const tx = addText(label, 34, T().ink, x - w / 2 + 0.008, y + 0.004, 0.004, 3, 0);
    const rec = { o: h1.o, t: h1.t, r: h1.r, x, y, w, h, act, base: T().card, label, kind: 'sld', hot: T().card,
                  key, fill, barW, tx, fmt };
    S.rows.push(rec);
    return rec;
  }
  function header(title, back) {
    const keep = S.content; S.content = S.panel ? S.panel.t : keep;
    const barY = PH / 2 - 0.021;
    const bar = prim(5, PW, 0.04, T().card, 1, 'gt_bar');
    if (bar) place(bar, 0, barY, 0.003);
    addText(title, 48, T().accent, -PW / 2 + (back ? 0.04 : 0.02), barY, 0.005, 3, 0);
    if (back) {
      const b = btn('<', -PW / 2 + 0.018, barY, 0.028, 0.028, () => go('home'), { z: 0.006, fs: 34 });
      if (b) { b.base = T().line; tint(b, T().line, 1); }
    }
    S.content = keep;
  }
  function footer() {
    const keep = S.content; S.content = S.panel ? S.panel.t : keep;
    const def = S.open ? 'RT click  |  X close  |  both sticks panic' : 'X open';
    const msg = (Date.now() - S.statusAt < 2600 && S.status) ? S.status : def;
    S.footDefault = def;
    S.footShown = msg;
    const t = text(msg, 30, T().dim, 3, 0);
    if (t) { place(t, -PW / 2 + 0.012, -PH / 2 + 0.016, 0.003); S.footTx = t; } else S.footTx = null;
    const v = text(VERSION + '  ' + BSRC, 26, T().dim, 7, 2);
    if (v) place(v, PW / 2 - 0.012, -PH / 2 + 0.016, 0.003);
    S.content = keep;
  }
  function viewport(centerY, h) {
    const vp = prim(5, PW - 0.028, h, T().bg, 1, 'gt_vp');
    if (vp) place(vp, 0, centerY, 0.0005);
    S.content = S.panel ? S.panel.t : S.content;
    S.viewTop = centerY + h / 2;
    S.viewBot = centerY - h / 2;
  }
  function arrows() {
    const keep = S.content;
    S.content = S.panel ? S.panel.t : keep;
    const x = PW / 2 - 0.013;
    const u = btn('^', x, S.viewTop - 0.013, 0.022, 0.026, () => { S.scroll = clamp(S.scroll - STEP, 0, S.maxScroll); refresh(); }, { fs: 34 });
    const d = btn('v', x, S.viewBot + 0.013, 0.022, 0.026, () => { S.scroll = clamp(S.scroll + STEP, 0, S.maxScroll); refresh(); }, { fs: 34 });
    if (u) { u.base = T().line; tint(u, T().line, 1); }
    if (d) { d.base = T().line; tint(d, T().line, 1); }
    S.content = keep;
  }
  function drawRows(defs) {
    if (!defs.length) { S.maxScroll = 0; S.scroll = 0; return; }
    const view = S.viewTop - S.viewBot;
    S.maxScroll = Math.max(0, defs.length * STEP - ROW_GAP - view);
    S.scroll = clamp(S.scroll, 0, S.maxScroll);
    const lastIdx = defs.length - 1;
    const first = Math.min(lastIdx, Math.max(0, Math.round(S.scroll / STEP)));
    const last = Math.min(lastIdx, first + ROWS - 1);
    for (let i = first; i <= last; i++) {
      const d = defs[i];
      const y = S.viewTop - ROW_H / 2 - i * STEP + S.scroll;
      if (d.t === 'tog') tog(d.label, 0, y, LIST_W, ROW_H, d.id, d.act);
      else if (d.t === 'sld') sld(d.key, d.label, 0, y, LIST_W, ROW_H, d.val, d.act, d.fmt);
      else btn(d.label, 0, y, LIST_W, ROW_H, d.act, d);
    }
  }

  // -------------------------------------------------------------------- pages
  const CATS = [
    ['mods', 'MODS', 'movement'], ['players', 'PLAYERS', 'touch + aim'],
    ['chaos', 'CHAOS', 'ruin the lobby'], ['rig', 'RIG', 'ghost + arms'],
    ['custom', 'CUSTOMIZE', 'look'], ['acct', 'ACCOUNT', 'hooks / unload']
  ];
  function pHome() {
    header('GOLDENEYES', false);
    const cw = (PW - 0.03) / 2;
    CATS.forEach(([id, lb, sb], i) => {
      const x = -PW / 2 + 0.014 + (i % 2) * (cw + 0.006) + cw / 2;
      const y = 0.052 - Math.floor(i / 2) * 0.052;
      const b = btn(lb, x, y, cw, 0.044, () => go(id));
      if (b) addText(sb, 28, T().dim, x - cw / 2 + 0.007, y - 0.011, 0.004, 3, 0);
    });
    const g = btn('SETTINGS', 0, -0.112, PW - 0.028, 0.026, () => go('set'));
    if (g) { g.base = T().line; tint(g, T().line, 1); }
  }
  function pMods() {
    header('MODS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { t: 'tog', label: 'WRIST FLY', id: 'fly', act: (on) => {
        if (!on) { const b = body(); if (b && b.rb) G.callSafe(m.vel, b.rb, [G.vec(0, 0, 0)]); }
        else say('fly: point right wrist');
      } },
      { t: 'sld', label: 'SPEED x' + S.speed.toFixed(1), key: 'speed', val: (S.speed - 1) / 3,
        act: (f) => { S.speed = 1 + f * 3; S.flySpeed = 0; }, fmt: (f) => 'SPEED x' + (1 + f * 3).toFixed(1) },
      { t: 'sld', label: 'JUMP x' + S.jump.toFixed(1), key: 'jump', val: (S.jump - 1) / 3,
        act: (f) => { S.jump = 1 + f * 3; }, fmt: (f) => 'JUMP x' + (1 + f * 3).toFixed(1) },
      { t: 'tog', label: 'NOCLIP', id: 'noclip', act: (on) => { if (!on) noclip(false); } },
      { t: 'tog', label: 'GLIDE (SLOW FALL)', id: 'glide' },
      { t: 'tog', label: 'PLATFORM', id: 'plat', act: (on) => { if (!on) dropPlatforms(); } },
      { t: 'tog', label: 'AUTO TELEPORT', id: 'tele' },
      { label: 'MEGA JUMP', act: () => megaJump() },
      { label: 'DASH', act: () => dash() },
      { label: 'RESET SLIDERS', act: () => {
        try { resetSpeed(); } catch (e) {}
        S.jump = 1; refresh();
      } }
    ]);
    arrows();
  }
  function pPlayers() {
    header('PLAYERS', true);
    const ps = targets();
    const tgt = target();
    const rows = [];
    ps.forEach((it) => rows.push({
      label: (tgt && it.p.equals(tgt.p) ? '> ' : '') + it.name,
      act: () => { S.target = it; say('target ' + it.name); refresh(); }
    }));
    if (!ps.length) rows.push({ label: 'nobody else here', act: () => {} });
    rows.push({ t: 'tog', label: 'TOUCH KICK', id: 'touchKick' });
    rows.push({ t: 'tog', label: 'TOUCH FLING', id: 'touchFling' });
    rows.push({ t: 'tog', label: 'TOUCH PULL', id: 'touchPull' });
    rows.push({ t: 'tog', label: 'AIM KICK [RT]', id: 'aimKick' });
    rows.push({ t: 'tog', label: 'AIM FLING [RT]', id: 'aimFling' });
    rows.push({ t: 'tog', label: 'AIM PULL [RT]', id: 'aimPull' });
    if (tgt) {
      rows.push({ label: 'KICK ' + tgt.name, act: () => { kick(tgt); }, danger: true });
      rows.push({ label: 'FLING ' + tgt.name, act: () => (fling(tgt) ? say('flung') : false) });
      rows.push({ label: 'PULL TO ME', act: () => {
        const b = body(); if (!b || !b.p) return bad('pull');
        pullTo(tgt, posOf(b.p)) ? say('pulled') : bad('pull');
      } });
      rows.push({ label: 'TELEPORT TO', act: () => (teleTo(tgt) ? say('tp') : bad('tp')) });
      rows.push({ label: 'GRAVITY OFF', act: () => (gravOff(tgt, true) ? say('grav off') : bad('grav')) });
      rows.push({ label: 'GRAVITY ON', act: () => (gravOff(tgt, false) ? say('grav on') : bad('grav')) });
    }
    viewport(-0.005, VIEW_H);
    drawRows(rows);
    arrows();
  }
  function pChaos() {
    header('CHAOS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'KICK ALL', act: () => { let n = 0; for (const it of targets(true)) if (kick(it, true)) n++; say('kick ' + n); } },
      { label: 'FLING ALL', act: () => { let n = 0; for (const it of targets(true)) if (fling(it, true)) n++; say('fling ' + n); } },
      { label: 'GRAVITY OFF ALL', act: () => { let n = 0; for (const it of targets(true)) if (gravOff(it, true)) n++; say('grav ' + n); } },
      { label: 'GRAVITY ON ALL', act: () => { let n = 0; for (const it of targets(true)) if (gravOff(it, false)) n++; say('grav on ' + n); } },
      { label: 'PULL ALL TO ME', act: () => {
        const b = body(); if (!b || !b.p) return bad('pull');
        const me = posOf(b.p); let n = 0;
        for (const it of targets(true)) if (pullTo(it, me)) n++;
        say('pull ' + n);
      } },
      { label: 'TIME SCALE 0.3', act: () => { G.callSafe(m.ts, null, [G.f32(0.3)]); say('slowmo'); } },
      { label: 'TIME SCALE 1', act: () => { G.callSafe(m.ts, null, [G.f32(1)]); say('normal'); } }
    ]);
    arrows();
  }
  function pRig() {
    header('RIG', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { t: 'tog', label: 'LONG ARMS', id: 'longarms', act: (on) => {
        if (!on) restoreArm(true);
        else say('long arms x' + S.armReach.toFixed(1));
      } },
      { t: 'sld', label: 'ARM REACH x' + S.armReach.toFixed(1), key: 'armreach', val: (S.armReach - 1) / 4,
        act: (f) => { S.armReach = 1 + f * 4; S.armSync = {}; },
        fmt: (f) => 'ARM REACH x' + (1 + f * 4).toFixed(1) },
      { label: 'RESET ARMS', act: () => { S.armReach = 1; restoreArm(true); say('arms normal'); refresh(); } },
      { t: 'tog', label: 'GHOST RIG', id: 'ghost', act: (on) => {
        if (on && !hideRig(true)) S.toggles.ghost = false;
        else if (!on) hideRig(false);
      } },
      { t: 'sld', label: 'RIG x' + S.rigScale.toFixed(1), key: 'rigscale', val: S.rigScale - 1,
        act: (f) => { S.rigScale = 1 + f; S.lastRigScale = -1; },
        fmt: (f) => 'RIG x' + (1 + f).toFixed(1) },
      { label: 'RESET RIG SIZE', act: () => {
        S.rigScale = 1; S.lastRigScale = -1;
        rigScaleTick(true) ? say('rig x1.0') : bad('rig');
        refresh();
      } },
      { label: 'SHOW RIG', act: () => { S.toggles.ghost = false; showGhost(true); refresh(); } }
    ]);
    arrows();
  }
  function pCustom() {
    header('CUSTOMIZE', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'CURSOR: ' + (S.cursor === 'hand' ? 'HAND' : 'HEAD'), act: () => { S.cursor = S.cursor === 'hand' ? 'head' : 'hand'; refresh(); } },
      { label: 'THEME: ' + (S.theme === 'dark' ? 'DARK' : 'LIGHT'), act: () => { S.theme = S.theme === 'dark' ? 'light' : 'dark'; refresh(); } },
      { label: 'PANEL SMALL', act: () => { S.panelScale = 1; if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1, 1, 1)]); say('scale 1.0'); } },
      { label: 'PANEL LARGE', act: () => { S.panelScale = 1.4; if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1.4, 1.4, 1.4)]); say('scale 1.4'); } }
    ]);
    arrows();
  }
  function dumpHooks() {
    for (const pair of [['Player', GC.Player], ['Tagger', GC.Tagger], ['VRRig', GC.Rig],
      ['NetPlayer', GC.NetPlayer], ['Network', GC.NetSystem], ['Room', GC.Room]]) {
      send('[gt:hook] ' + pair[0] + '=' + (pair[1] ? clsLabel(pair[1]) : 'missing'));
    }
    const b = body();
    send('[gt:hook] local body=' + !!(b && b.p) + ' rb=' + !!(b && b.rb) + ' localRig=' + !!(localRigObj()) +
         ' targets=' + targets(true).length);
    for (const pair of [['Room', GC.Room], ['Net', GC.NetSystem], ['Tagger', GC.Tagger], ['Player', GC.Player]]) {
      const k = pair[1]; if (!k) continue;
      const list = methodsMatching(k, KICK_RE, 2);
      if (list.length) send('[gt:hook] kick ' + pair[0] + ': ' + list.map((c) => c.name + '/' + c.argc).join(', '));
    }
    say('dumped');
  }
  function rescanHooks() {
    loadImages();
    resolveAll();
    S.pAt = 0; S.pCache = []; S.target = null; S.localPtr = null; S.ghostAt = 0;
    say('rescanned');
    dumpHooks();
  }
  function pAcct() {
    header('ACCOUNT', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'DUMP HOOKS', act: () => dumpHooks() },
      { label: 'RESCAN HOOKS', act: () => rescanHooks() },
      { label: 'REPORT STATUS', act: () => {
        const b = body();
        const n = targets(true).length;
        send('[gt] status body=' + !!(b && b.p) + ' rb=' + !!(b && b.rb) +
             ' rig=' + !!localRigObj() + ' targets=' + n);
        say('players ' + n + ' rig ' + (localRigObj() ? 'on' : 'no'));
      } },
      { label: 'INPUT: ' + BSRC, act: () => say('input ' + BSRC) },
      { label: 'PANIC', act: () => panic(), danger: true },
      { label: 'UNLOAD MENU', act: () => globalThis.__GORILLAMENU.dispose(), danger: true }
    ]);
    arrows();
  }
  function pSet() {
    header('SETTINGS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'THEME: ' + (S.theme === 'dark' ? 'DARK' : 'LIGHT'), act: () => { S.theme = S.theme === 'dark' ? 'light' : 'dark'; refresh(); } },
      { label: 'CURSOR: ' + (S.cursor === 'hand' ? 'HAND' : 'HEAD'), act: () => { S.cursor = S.cursor === 'hand' ? 'head' : 'hand'; refresh(); } },
      { label: 'INPUT: ' + BSRC, act: () => say('input ' + BSRC) },
      { label: 'REBIND INPUT', act: () => { bindKeys(); refresh(); } },
      { label: 'PANIC', act: () => panic(), danger: true },
      { label: 'UNLOAD', act: () => globalThis.__GORILLAMENU.dispose(), danger: true }
    ]);
    arrows();
  }
  const PAGES = { home: pHome, mods: pMods, players: pPlayers, chaos: pChaos, rig: pRig, custom: pCustom, acct: pAcct, set: pSet };
  function go(p) { S.page = p; S.scroll = 0; refresh(); }
  // ------------------------------------------------------------------- render
  function hoverPaint() {
    for (let i = 0; i < S.rows.length; i++) {
      const r = S.rows[i];
      const want = i === S.hover ? T().hot : r.base;
      if (r.hot !== want) { r.hot = want; tint(r, want, 1); }
      if (r.lbl) {
        const fg = want === T().accent ? T().bg : (r.danger ? '#FFFFFF' : T().ink);
        if (r.fg !== fg) { r.fg = fg; tcol(r.lbl, fg); }
      }
    }
  }
  function render() {
    if (!S.panel || S.dead) return;
    tint(S.bg, T().bg, 0.97);
    clearTracked();
    S.content = S.panel.t;
    (PAGES[S.page] || pHome)();
    S.content = S.panel.t;
    footer();
    hoverPaint();
  }
  function refresh() { if (!S.dead) render(); }

  // --------------------------------------------------------------------- pick
  function pickFrom(src) {
    const o = G.v3(G.callSafe(m.pos, src, [])), f = G.v3(G.callSafe(m.fwd, src, []));
    const pt = S.panel.t;
    const p = G.v3(G.callSafe(m.pos, pt, [])), n = G.v3(G.callSafe(m.fwd, pt, []));
    const den = n.x * f.x + n.y * f.y + n.z * f.z;
    if (Math.abs(den) < 1e-4) return { i: -1, lx: NaN };
    const t = ((p.x - o.x) * n.x + (p.y - o.y) * n.y + (p.z - o.z) * n.z) / den;
    if (t < 0.05 || t > 3) return { i: -1, lx: NaN };
    const rr = G.v3(G.callSafe(m.right, pt, [])), uu = G.v3(G.callSafe(m.up, pt, []));
    const dx = o.x + f.x * t - p.x, dy = o.y + f.y * t - p.y, dz = o.z + f.z * t - p.z;
    const sc = S.panelScale > 0 ? S.panelScale : 1;
    const lx = (dx * rr.x + dy * rr.y + dz * rr.z) / sc;
    const ly = (dx * uu.x + dy * uu.y + dz * uu.z) / sc;
    for (let i = 0; i < S.rows.length; i++) {
      const w = S.rows[i];
      if (Math.abs(lx - w.x) <= w.w / 2 && Math.abs(ly - w.y) <= w.h / 2) return { i, lx };
    }
    return { i: -1, lx };
  }
  function pick() {
    if (!S.panel) return { i: -1, lx: 0 };
    const srcs = [];
    if (S.cursor === 'hand') for (const t of handTs()) srcs.push(t);
    const c = camT();
    if (c) srcs.push(c);
    if (!srcs.length) return { i: -1, lx: 0 };
    let first = null;
    for (const s of srcs) {
      const r = pickFrom(s);
      if (r.i >= 0) return r;
      if (!first) first = r;
    }
    return first || { i: -1, lx: 0 };
  }
  function placePanel() {
    if (!S.panel) return;
    const c = camT(); if (!c) return;
    const o = G.v3(G.callSafe(m.pos, c, [])), f = G.v3(G.callSafe(m.fwd, c, []));
    const x = o.x + f.x * 0.42, y = o.y + f.y * 0.42, z = o.z + f.z * 0.42;
    G.callSafe(m.setPos, S.panel.t, [G.vec(x, y, z)]);
    G.callSafe(m.setFwd, S.panel.t, [G.vec(f.x, f.y, f.z)]);
  }

  // -------------------------------------------------------------------- panic
  function panic() {
    const ghostOn = !!S.toggles.ghost || S.rigNodes.length > 0 || S.rigRends.length > 0;
    S.toggles = {};
    try { if (ghostOn) showGhost(false); } catch (e) {}
    try { dropPlatforms(); } catch (e) {}
    try { noclip(false); } catch (e) {}
    // Restore remote gravity only for targets that still exist.
    try {
      const live = targets(true);
      for (const k of Object.keys(S.grav)) {
        const e = S.grav[k];
        if (!e || !e.p) continue;
        if (!live.some((x) => x.p.equals(e.p))) continue;
        const rb = rbOfObj(e.p);
        if (rb) G.callSafe(m.grav, rb, [G.b8(true)]);
      }
    } catch (e) {}
    S.grav = {}; S.rigNodes = []; S.rigRends = []; S.ghostOwner = ''; S.ghostAt = 0;
    S.target = null; S.pCache = []; S.pAt = 0;
    try { resetSpeed(); } catch (e) {}
    S.jump = 1;
    S.rigScale = 1; S.lastRigScale = -1;
    try { rigScaleTick(true); } catch (e) {}
    S.armReach = 1; S.armSync = {};
    try { restoreArm(true); } catch (e) {}
    S.cd = {}; S.aimLatch = false; S.aimAt = 0; S.teleAt = 0; S.cAt = 0;
    try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    say('panic');
    if (S.open) refresh();
  }

  // --------------------------------------------------------------------- tick
  function tick() {
    if (S.dead) return;
    const now = Date.now();
    try { tickConfig(now); } catch (e) {}
    if (S.dead) return;

    const menu = held('menu');
    if (menu && !S.keys.menu) {
      S.open = !S.open;
      S.scroll = 0;
      S.aimLatch = true;
      if (S.open) {
        if (!ensurePanel()) {
          S.open = false; S.hold = false; S.dragKey = null;
          say('panel not ready');
        } else {
          if (S.toggles.fly) { try { const b = body(); if (b && b.rb) G.callSafe(m.vel, b.rb, [G.vec(0, 0, 0)]); } catch (e) {} }
          S.hold = true; S.dragKey = null; S.pAt = 0; setActive(S.panel, true); placePanel(); render();
        }
      } else { S.hold = false; S.dragKey = null; clearTracked(); setActive(S.panel, false); }
    }
    S.keys.menu = menu;

    const active = S.open || modsOn();
    if (active) {
      S.localPtr = gtPlayer();
      if (!S.armHooked && (S.toggles.longarms || S.toggles.fly || S.toggles.noclip || S.armOn)) installArmHook();
      mods(now);
      contact(now);
      aimFire(now);
    } else if (S.wasActive) {
      S.pCache = []; S.pAt = 0; S.target = null;
    }
    S.wasActive = active;

    if (S.open) {
      const p = pick();
      if (p.i !== S.hover) { S.hover = p.i; hoverPaint(); }
      const click = held('rt') || held('a');
      if (click) S.aimLatch = true;
      if (click && !S.hold && p.i >= 0) {
        const row = S.rows[p.i];
        if (row.kind === 'sld') S.dragKey = row.key;
        else if (now - S.clickAt > CLICK_MS) {
          S.clickAt = now;
          if (row.act) { row.act(); if (S.dead) return; }
        }
      }
      if (click && S.dragKey && !isNaN(p.lx)) {
        const row = S.rows.find((r) => r.kind === 'sld' && r.key === S.dragKey);
        if (row) {
          const frac = clamp((p.lx - (row.x - row.w / 2)) / row.w, 0, 1);
          const fw = Math.max(row.barW * frac, 0.004);
          if (row.fill) {
            G.callSafe(m.scale, row.fill.t, [G.vec(fw, 0.005, 1)]);
            G.callSafe(m.setLpos, row.fill.t, [G.vec(row.x - row.w / 2 + 0.007 + fw / 2, row.y - 0.007, -0.003)]);
          }
          if (row.act) row.act(frac);
          if (row.tx && row.tx.tm && row.fmt) G.callSafe(m.tText, row.tx.tm, [jstr(row.fmt(frac))]);
        }
      }
      if (S.dead) return;
      S.hold = click;
      if (!click) S.dragKey = null;
    } else {
      S.hold = false;
      S.dragKey = null;
    }

    if (S.open && S.status && now - S.statusAt >= 2600 && S.footShown !== S.footDefault) {
      footText(S.footDefault);
    }
    if (now - (S.panicAt || 0) >= 90) {
      S.panicAt = now;
      const ls = held('lstick'), rs = held('rstick');
      if (ls && rs && !S.keys.panic) { S.keys.panic = true; panic(); }
      S.keys.panic = ls && rs ? S.keys.panic : false;
    }
  }

  // ------------------------------------------------------------- app config
  // The Goldeneyes game menu writes .ge-menu.json. Map its switches onto this
  // menu (Velocity Flight -> WRIST FLY, Long Arms -> LONG ARMS, Noclip -> NOCLIP)
  // and honour unload / reset commands so Turn Off stops the script cleanly.
  const CFG_JC = {};
  function cfgJuse(n) {
    if (!CFG_JC[n]) CFG_JC[n] = Java.use(n);
    return CFG_JC[n];
  }
  function cfgPaths() {
    const out = [];
    try {
      const AT = cfgJuse('android.app.ActivityThread');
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
  function cfgRead() {
    const run = function () {
      try {
        if (!S.cfgPaths) S.cfgPaths = cfgPaths();
        const paths = S.cfgPath ? [S.cfgPath] : S.cfgPaths;
        for (let i = 0; i < paths.length; i++) {
          const p = paths[i];
          try {
            const FN = cfgJuse('java.io.File');
            const f = FN.$new(p);
            if (!f.exists() || !f.isFile()) continue;
            const len = Number(f.length());
            if (!(len > 0) || len > 200000) continue;
            if (S.cfgPath !== p) S.cfgPath = p;
            const FIS = cfgJuse('java.io.FileInputStream');
            const BS = cfgJuse('java.io.ByteArrayOutputStream');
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
    // The guard hides .ge-menu.json from the game; read it as guard internal I/O.
    try { if (typeof geWithInternal === 'function') return geWithInternal(run); } catch (e) {}
    return run();
  }
  function applyCfg(cfg, first) {
    if (!cfg || typeof cfg !== 'object') return;
    const md = cfg.mods || {};
    const vals = cfg.vals || {};
    const setTog = function (key, on) {
      if (!!S.toggles[key] === on) return;
      S.toggles[key] = on;
      if (!on && key === 'fly') { try { const b = body(); if (b && b.rb) G.callSafe(m.vel, b.rb, [G.vec(0, 0, 0)]); } catch (e) {} }
      if (!on && key === 'longarms') { try { restoreArm(true); } catch (e) {} }
      if (!on && key === 'noclip') { try { noclip(false); } catch (e) {} }
    };
    if (typeof md.vel_fly === 'boolean') setTog('fly', md.vel_fly);
    if (typeof md.long_arms === 'boolean') setTog('longarms', md.long_arms);
    if (typeof md.noclip === 'boolean') setTog('noclip', md.noclip);
    if (typeof md.glide === 'boolean') setTog('glide', md.glide);
    if (typeof vals.c_arm === 'number' && isFinite(vals.c_arm)) S.armReach = clamp(vals.c_arm, 1, 5);
    if (typeof vals.c_speed === 'number' && isFinite(vals.c_speed)) S.flySpeed = clamp(vals.c_speed, 1, 40);
    const cm = cfg.cmd;
    if (cm && typeof cm.n === 'number') {
      if (first) S.cfgCmdN = cm.n;
      else if (cm.n !== S.cfgCmdN) {
        S.cfgCmdN = cm.n;
        const id = String(cm.id || '');
        if (id === 'unload') { try { dispose(); } catch (e) {} return; }
        if (id === 'reset_move') { setTog('fly', false); setTog('noclip', false); setTog('glide', false); S.toggles.plat = false; try { dropPlatforms(); } catch (e) {} }
        if (id === 'reset_arms') { setTog('longarms', false); S.armReach = 1; try { restoreArm(true); } catch (e) {} }
        if (id === 'reset_rot') { try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {} }
      }
    }
    if (S.open) { try { refresh(); } catch (e) {} }
  }
  function tickConfig(now) {
    const gap = S.cfgRaw ? 420 : 700;
    if (now - S.cfgAt < gap) return;
    S.cfgAt = now;
    const raw = cfgRead();
    if (!raw || raw === S.cfgRaw) return;
    let cfg = null;
    try { cfg = JSON.parse(raw); } catch (e) { return; }
    if (!cfg || typeof cfg !== 'object') return;
    S.cfgRaw = raw;
    const first = S.cfgLoads === 0;
    S.cfgLoads++;
    applyCfg(cfg, first);
  }

  // --------------------------------------------------------------------- boot
  function dispose() {
    S.dead = true;
    try { clearInterval(S.tick); } catch (e) {}
    try { if (S.armHook) S.armHook.detach(); } catch (e) {}
    S.armHook = null; S.armHooked = false;
    try { panic(); } catch (e) {}
    try { restoreArm(true); } catch (e) {}
    try { clearTracked(); } catch (e) {}
    try { if (S.panel) kill1(S.panel); } catch (e) {}
    S.panel = null; S.bg = null; S.content = null; S.footTx = null; S.footShown = '';
    S.localPtr = null; S.pCache = []; S.target = null;
    globalThis.__GORILLAMENU = null;
    send('[gt] unloaded');
  }

  function ensurePanel() {
    if (S.panel && S.bg) return true;
    try {
      if (!S.panel) S.panel = empty('gt_root');
      if (!S.panel) return false;
      S.bg = prim(5, PW, PH, T().bg, 0.97, 'gt_bg');
      if (!S.bg) { kill1(S.panel); S.panel = null; return false; }
      G.callSafe(m.setParent, S.bg.t, [S.panel.t, G.b8(false)]);
      G.callSafe(m.setLpos, S.bg.t, [G.vec(0, 0, 0)]);
      setActive(S.panel, false);
      return true;
    } catch (e) { return false; }
  }

  globalThis.__GORILLAMENU = { dispose, panic, state: S, dump: dumpHooks };
  bindKeys();
  S.tick = setInterval(tick, 33);
  try { tickConfig(Date.now()); } catch (e) {}
  send('[gt] GOLDENEYES ' + VERSION + ' up, input ' + BSRC + ' player=' + (GC.Player ? clsLabel(GC.Player) : 'missing') + ' cfg=' + (S.cfgPath || 'waiting'));
  }

  boot();
})();
