// ============================================================================
//  GILLA MENU v2.0  —  gilla.js
//  Built for GILLA (Play Gilla, Meta Quest) only.
//  Uses confirmed Gilla hooks from the decrypted APK metadata. Runtime class
//  scan stays as a fallback for older or changed builds. OWNER adds dev tools
//  (coins, bolts, free shop); OWNER/DIAG dump gameplay hooks and copy them.
//  World panel: look at a button and press RT / A. Both sticks panic.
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
    // NoBans, NoStrikes, IsNotBanned and IsUnbanned must answer true.
    if (negated(prev) && (has(NEG, last) || has(COUNT, last) || has(POS, last))) return has(POS, last) ? 0 : 1;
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
  if (globalThis.__GILLAMENU) { try { globalThis.__GILLAMENU.dispose(); } catch (e) {} }

  const PW = 0.40, PH = 0.30, ROW_H = 0.026, ROW_GAP = 0.002;
  const ROWS = 5, VIEW_H = ROWS * ROW_H + (ROWS - 1) * ROW_GAP;
  const STEP = ROW_H + ROW_GAP, CLICK_MS = 130, VERSION = 'v2.0';
  const ESP_COLS = [
    { name: 'PINK', hex: '#FF1AD9', r: 1, g: 0.1, b: 0.85 },
    { name: 'CYAN', hex: '#00F0FF', r: 0, g: 0.94, b: 1 },
    { name: 'LIME', hex: '#7CFF00', r: 0.49, g: 1, b: 0 },
    { name: 'GOLD', hex: '#FFD400', r: 1, g: 0.83, b: 0 }
  ];
  const CHAR_SIZE = 0.0028, LIST_W = PW - 0.06;
  const PTR64 = Process.pointerSize === 8;
  const BOX = PTR64 ? 0x10 : 0x8;
  const STRLEN = PTR64 ? 0x10 : 0x8, STRCH = STRLEN + 4;
  const ARRLEN = PTR64 ? 0x18 : 0xc, ARR0 = PTR64 ? 0x20 : 0x10;
  const FLY_SPEED = 5.5;
  const GRAV = {
    normal: { x: 0, y: -9.81, z: 0 },
    low: { x: 0, y: -2.5, z: 0 },
    high: { x: 0, y: -30, z: 0 },
    zero: { x: 0, y: 0, z: 0 }
  };
  const LEGACY = { menu: 357, a: 350, b: 351, lg: 354, rg: 355, lstick: 358, rstick: 359 };

  const THEMES = {
    dark: { bg: '#141414', card: '#242424', hot: '#333333', line: '#3A3A3A',
            ink: '#F2F2F2', dim: '#8A8A8A', accent: '#D4AF37', danger: '#8E2B2B' },
    light: { bg: '#EDEAE3', card: '#DCD7CC', hot: '#CFC8B9', line: '#BDB6A6',
             ink: '#16130E', dim: '#6B6357', accent: '#8A6D1F', danger: '#A33B3B' }
  };

  // ------------------------------------------------------------------- il2cpp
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
    mFlags: nf('il2cpp_method_get_flags', 'uint32', ['pointer', 'pointer']),
    fFrom: nf('il2cpp_class_get_field_from_name', 'pointer', ['pointer', 'pointer']),
    flds: nf('il2cpp_class_get_fields', 'pointer', ['pointer', 'pointer']),
    fName: nf('il2cpp_field_get_name', 'pointer', ['pointer']),
    fFlags: nf('il2cpp_field_get_flags', 'uint32', ['pointer']),
    fOff: nf('il2cpp_field_get_offset', 'int32', ['pointer']),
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
    fType: nf('il2cpp_field_get_type', 'pointer', ['pointer']),
    tName: nf('il2cpp_type_get_name', 'pointer', ['pointer']),
    fGet: nf('il2cpp_field_get_value', 'void', ['pointer', 'pointer', 'pointer']),
    fSet: nf('il2cpp_field_set_value', 'void', ['pointer', 'pointer', 'pointer']),
    fSGet: nf('il2cpp_field_static_get_value', 'void', ['pointer', 'pointer']),
    fSSet: nf('il2cpp_field_static_set_value', 'void', ['pointer', 'pointer'])
  };
  if (!F.clsName || !F.invoke || !F.strNew || !F.clsType || !F.typeObj || !F.threadAttach || !F.objNew) return null;
  return F;
  }

  // On a patched copy the gadget starts before Unity loads libil2cpp.
  // Wait for the library and its domain, then start the menu.
  let bootTries = 0, initTries = 0, initBusy = false;
  function startInit(F) {
    if (initBusy) return;
    initBusy = true;
    try { init(F); initBusy = false; }
    catch (e) {
      initBusy = false;
      initTries++;
      try { console.log('[gilla] init failed (' + initTries + '): ' + e); } catch (e2) {}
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
      if (bootTries === 1) { try { console.log('[gilla] waiting for il2cpp'); } catch (e) {} }
      if (bootTries > 240) {
        try { console.log('[gilla] il2cpp exports missing, menu not started'); } catch (e) {}
        throw new Error('il2cpp missing');
      }
      setTimeout(boot, 500);
      return;
    }
    // A patched copy starts before Unity finishes loading its first scene.
    // Let the scene settle before starting the menu, so tracking stays free.
    setTimeout(() => startInit(F), bootTries > 0 ? 5000 : 200);
  }

  function init(F) {
  try { console.log('[gilla] il2cpp ready, starting menu'); } catch (e) {}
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
  let lastImgCheck = 0;
  let K = {};
  let DOOR_F;
  function clearClassCache() {
    CC.clear();
    K = {};
    DOOR_F = undefined;
    CAND = null;
  }
  function refreshImages() {
    const fresh = loadImages();
    if (fresh.length >= IMGS.length) IMGS = fresh;
    clearClassCache();
    lastImgCheck = Date.now();
  }

  const CC = new Map();
  function cls(ns, name) {
    const k = ns + '|' + name;
    if (CC.has(k)) return CC.get(k);
    let r = null;
    for (const im of IMGS) {
      const c = F.clsName(im, cstr(ns), cstr(name));
      if (c && !c.isNull()) { r = c; break; }
    }
    if (r) CC.set(k, r);
    return r;
  }
  function clsIn(pairs) {
    for (const p of pairs) { const k = cls(p[0], p[1]); if (k) return k; }
    return null;
  }
  function clsLabel(k) {
    try { const n = k && F.kName ? F.kName(k) : null; return n && !n.isNull() ? n.readUtf8String() : '?'; }
    catch (e) { return '?'; }
  }

  // ------------------------------------------------------------------ helpers
  const G = {};
  const SCR = Memory.alloc(1024);
  const EXC = Memory.alloc(Process.pointerSize);
  let LAST_THREW = false;
  let ring = 0;
  const MC = new Map(), TYPES = new Map(), RTC = new Map();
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
    try {
      const ct = F.clsType(k);
      if (ct && !ct.isNull()) t = F.typeObj(ct);
    } catch (e) { t = null; }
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

  // ------------------------------------------------------------- game classes
  // Find the Gilla player / ape / monster classes at runtime instead of
  // guessing from another game.
  const NOISE_NS = /^(UnityEngine|Unity|System|mscorlib|Mono|Microsoft|Windows|Photon|Fusion|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|DOTween|Newtonsoft|Il2Cpp|Interop|Firebase|Google|PlayFab|Pico|OpenXR|Mirror|FishNet|Steamworks|Cinemachine|Spatial|Nakama|BepInEx|MelonLoader|MelonCoroutines|JetBrains|Sirenix|DG|Cysharp|UniTask|Audio|Render|UI)/i;
  const BAD_NAME = /rigidbody|ragdoll|rigbuilder|rigging|rigsettings|config|setting|button|menu|canvas|input|handler|spawn|damage|health|anim|locomotion|movement|audio|sound|hud|networkrunner|networkobject|networkbehaviour|networktransform|networkinput|playerref|playerloop|charactercontroller|monobehaviour|manager|director|catalog|factory|factories|cache|save|steam|playfab|auth|gameobject|collider|renderer|material|shader|texture|mesh|bone|skeleton|footstep|voice|chat|microphone|inventory|shop|quest|cosmetic|leaderboard|server|session|login|account|title|screen|panel|frame|fade|loading|effect|particle|flare|spawner|board|door|glass|corpse|sonar|wound|pickup|item|weapon|gun|tool|grab|rigid|structure|layout|style|property|event/i;
  const CAND_RE = /player|ape|avatar|rig|character|monster|creature|gilla/i;
  // Confirmed target classes from the decrypted Gilla metadata.
  const CONFIRMED_TARGETS = ['NetworkApe', 'MonsterPlayer', 'MonsterAvatar'];
  const FALLBACK = [
    ['', 'NetworkApe'], ['', 'MonsterPlayer'], ['', 'MonsterAvatar'],
    ['', 'ApeAvatarDriver'], ['', 'GillaPlayer'], ['', 'GillaApe'], ['', 'GillaRig'], ['', 'GillaAvatar'],
    ['Gilla', 'Player'], ['Gilla', 'GillaPlayer'], ['', 'ApePlayer'], ['', 'ApeAvatar'],
    ['', 'Player'], ['', 'PlayerController'], ['', 'GillaCharacter'],
    ['', 'GillaController'], ['', 'GillaDriver'], ['', 'GillaCreature'],
    ['', 'GillaEntity'], ['', 'GillaUnit'], ['', 'ApeController'], ['', 'MonsterController']
  ];
  function kcls(name) {
    if (!(name in K)) K[name] = cls('', name);
    return K[name] || null;
  }

  function classTokens(name) {
    return name.replace(/([a-z0-9])([A-Z])/g, '$1 $2')
      .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
      .split(/[^A-Za-z0-9]+/).filter(Boolean).map((x) => x.toLowerCase());
  }
  function classScore(name, ns) {
    if (!name || !CAND_RE.test(name)) return 0;
    if (BAD_NAME.test(name)) return 0;
    if (ns && NOISE_NS.test(ns)) return 0;
    const toks = classTokens(name);
    const has = (w) => toks.indexOf(w) >= 0;
    const isApe = has('ape') || has('apes') || has('monkey');
    const role = has('player') || has('character') || has('monster') || has('creature') ||
                 has('pawn') || has('unit') || has('entity') || has('controller') || has('driver');
    const shape = has('avatar') || has('rig') || has('body') || has('network') || has('net');
    if (!isApe && !role && !shape) return 0;
    if (isApe && !role && !shape && !/^(gilla|network)?apes?$/i.test(name)) return 0;
    let s = 1;
    if (/^gilla/i.test(name)) s += 5;
    if (ns && /gilla/i.test(ns)) s += 4;
    if (has('monster')) s += 3;
    if (has('player')) s += 3;
    if (has('character')) s += 2;
    if (has('avatar') || has('rig')) s += 2;
    if (has('network')) s += 1;
    if (isApe) s += 4;
    if (/^(player|playercontroller)$/i.test(name)) s -= 1;
    return Math.max(0, s);
  }

  let CAND = null;
  function candidates() {
    if (CAND) return CAND;
    const out = [];
    const seen = new Set();
    function consider(k, nm, ns, fixed) {
      if (!k) return;
      const s = fixed || classScore(nm, ns);
      if (s <= 0) return;
      const key = k.toString();
      if (seen.has(key)) return;
      seen.add(key);
      out.push({ k: k, name: nm, ns: ns, score: s });
    }
    // Confirmed game classes from the decrypted metadata come first.
    for (let i = 0; i < CONFIRMED_TARGETS.length; i++) {
      const nm = CONFIRMED_TARGETS[i];
      consider(kcls(nm), nm, '', 100 - i);
    }
    // An older build may not match the metadata: fall back to a full scan.
    if (out.length < CONFIRMED_TARGETS.length) {
      if (F.imgCount && F.imgClass && F.kName) {
        let total = 0;
        for (const im of IMGS) {
          let n = 0;
          try { n = F.imgCount(im) >>> 0; } catch (e) { n = 0; }
          const lim = Math.min(n, 30000);
          for (let i = 0; i < lim && total < 120000; i++) {
            total++;
            let k = null;
            try { k = F.imgClass(im, i); } catch (e) { continue; }
            if (!k || k.isNull()) continue;
            let nm = '';
            try { const np = F.kName(k); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
            if (!nm || !CAND_RE.test(nm)) continue;
            let ns = '';
            try { const sp = F.kNs ? F.kNs(k) : null; if (sp && !sp.isNull()) ns = sp.readUtf8String() || ''; } catch (e) { ns = ''; }
            consider(k, nm, ns);
          }
        }
      }
      for (const pair of FALLBACK) {
        const k = cls(pair[0], pair[1]);
        if (k) consider(k, pair[1], pair[0]);
      }
    }
    out.sort((a, b) => b.score - a.score || a.name.localeCompare(b.name));
    CAND = out.slice(0, 36);
    return CAND;
  }

  // ---------------------------------------------------------------- unity API
  const TR = cls('UnityEngine', 'Transform'), GO = cls('UnityEngine', 'GameObject'),
        UO = cls('UnityEngine', 'Object'), CP = cls('UnityEngine', 'Component'),
        RN = cls('UnityEngine', 'Renderer'), CO = cls('UnityEngine', 'Collider'),
        RB = cls('UnityEngine', 'Rigidbody'), MT = cls('UnityEngine', 'Material'),
        CM = cls('UnityEngine', 'Camera'), FT = cls('UnityEngine', 'Font'),
        TM = cls('UnityEngine', 'TextMesh'), TI = cls('UnityEngine', 'Time'),
        IN = cls('UnityEngine', 'Input'), PHY = cls('UnityEngine', 'Physics'),
        OVR = cls('', 'OVRInput') || cls('OVR', 'OVRInput') || cls('Oculus', 'OVRInput') ||
              cls('Oculus.VR', 'OVRInput') || cls('Meta', 'OVRInput');
  if (!TR || !GO || !UO) throw new Error('unity missing');

  const M = {
    find: G.meth(UO, 'FindObjectsOfType', 1),
    find2: G.meth(UO, 'FindObjectsByType', 2),
    find3: G.meth(UO, 'FindObjectsByType', 3),
    name: G.meth(UO, 'get_name', 0),
    setName: G.meth(UO, 'set_name', 1),
    destroy: G.meth(UO, 'Destroy', 1),
    go: G.meth(CP, 'get_gameObject', 0),
    tr: G.meth(CP, 'get_transform', 0),
    goTr: G.meth(GO, 'get_transform', 0),
    childCount: G.meth(TR, 'get_childCount', 0),
    child: G.meth(TR, 'GetChild', 1),
    comp: G.meth(GO, 'GetComponent', 1),
    pos: G.meth(TR, 'get_position', 0),
    setPos: G.meth(TR, 'set_position', 1),
    lpos: G.meth(TR, 'get_localPosition', 0),
    setLpos: G.meth(TR, 'set_localPosition', 1),
    fwd: G.meth(TR, 'get_forward', 0),
    setFwd: G.meth(TR, 'set_forward', 1),
    up: G.meth(TR, 'get_up', 0),
    right: G.meth(TR, 'get_right', 0),
    parent: G.meth(TR, 'get_parent', 0),
    setParent: G.meth(TR, 'SetParent', 2),
    scale: G.meth(TR, 'set_localScale', 1),
    prim: G.meth(GO, 'CreatePrimitive', 1),
    active: G.meth(GO, 'SetActive', 1),
    addComp: G.meth(GO, 'AddComponent', 1),
    mat: G.meth(RN, 'get_material', 0),
    mats: G.meth(RN, 'get_materials', 0),
    col: G.meth(MT, 'set_color', 1),
    rnOn: G.meth(RN, 'set_enabled', 1),
    main: G.meth(CM, 'get_main', 0),
    trig: G.meth(CO, 'set_isTrigger', 1),
    collOn: G.meth(CO, 'set_enabled', 1) || G.meth(CP, 'set_enabled', 1),
    collEnabled: G.meth(CO, 'get_enabled', 0) || G.meth(CP, 'get_enabled', 0),
    kin: G.meth(RB, 'set_isKinematic', 1),
    grav: G.meth(RB, 'set_useGravity', 1),
    font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
    tText: G.meth(TM, 'set_text', 1),
    tFont: G.meth(TM, 'set_font', 1),
    tSize: G.meth(TM, 'set_fontSize', 1),
    tChar: G.meth(TM, 'set_characterSize', 1),
    tAnchor: G.meth(TM, 'set_anchor', 1),
    tAlign: G.meth(TM, 'set_alignment', 1),
    tCol: G.meth(TM, 'set_color', 1),
    ts: G.meth(TI, 'set_timeScale', 1),
    delta: G.meth(TI, 'get_deltaTime', 0),
    physGrav: G.meth(PHY, 'set_gravity', 1),
    key: G.meth(IN, 'GetKey', 1),
    getVel: G.meth(RB, 'get_velocity', 0) || G.meth(RB, 'get_linearVelocity', 0),
    vel: G.meth(RB, 'set_velocity', 1) || G.meth(RB, 'set_linearVelocity', 1),
    colGet: G.meth(MT, 'get_color', 0),
    colGetName: G.meth(MT, 'GetColor', 1),
    hasProp: G.meth(MT, 'HasProperty', 1),
    compsInChild: G.meth(CP, 'GetComponentsInChildren', 1) || G.meth(GO, 'GetComponentsInChildren', 1),
    compInChild: G.meth(CP, 'GetComponentInChildren', 1) || G.meth(GO, 'GetComponentInChildren', 1),
    oGet: G.meth(OVR, 'Get', 2)
  };
  const m = M;
  // InputDevice / OVRInput.Get(RawButton, Controller) returns bool with a
  // RawButton first parameter. Keep the probe optional.
  function ovrRawGet() {
    if (!OVR || !F.mParam || !F.tClass || !F.kName) return null;
    return scanMethod(OVR, 'Get', 2, (mm) => {
      if (lastReturnType(mm) !== 0x02) return false;
      const pk = paramClass(mm, 0);
      return !!pk && /RawButton$/.test(clsLabel(pk));
    });
  }
  if (F.mParam) {
    const sc = scanMethod(MT, 'SetColor', 2, (mm) => paramType(mm, 0) === 0x0e);
    if (sc) m.colName = sc;
    const gcn = scanMethod(MT, 'GetColor', 1, (mm) => paramType(mm, 0) === 0x0e);
    if (gcn) m.colGetName = gcn;
    const hp = scanMethod(MT, 'HasProperty', 1, (mm) => paramType(mm, 0) === 0x0e);
    if (hp) m.hasProp = hp;
    const gc = scanMethod(CP, 'GetComponentsInChildren', 1, (mm) => paramType(mm, 0) !== 0x02);
    if (gc) m.compsInChild = gc;
    const g1 = scanMethod(CP, 'GetComponentInChildren', 1, (mm) => paramType(mm, 0) !== 0x02);
    if (g1) m.compInChild = g1;
    const fs = scanMethod(FT, 'CreateDynamicFontFromOSFont', 2, (mm) => paramType(mm, 0) === 0x0e);
    if (fs) m.font = fs;
    const ky = scanMethod(IN, 'GetKey', 1, (mm) => paramType(mm, 0) !== 0x0e);
    if (ky) m.key = ky;
    const og = ovrRawGet();
    if (og) m.oGet = og;
  }
  m.goCtor = G.meth(GO, '.ctor', 0);

  // -------------------------------------------------------------------- input
  const B = {
    menu: 0x00100100, a: 0x00000001, rt: 0x04000000, lt: 0x10000000,
    lg: 0x20000000, rg: 0x08000000, lstick: 0x00000400, rstick: 0x00000004
  };
  let BSRC = 'none';
  if (OVR && m.oGet) BSRC = 'ovr';
  else if (IN && m.key) BSRC = 'legacy';
  // Active is the normal mask. All / Touch are fallbacks for builds that do
  // not report the active controller. The mask that works is tried first.
  const OVR_MASKS = [-2147483648, -1, 3];
  function held(k) {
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
    }
    return false;
  }

  // -------------------------------------------------------------------- state
  const S = {
    open: false, page: 'home', theme: 'dark', dead: false,
    scroll: 0, maxScroll: 0, viewTop: 0, viewBot: 0, rows: [], tracked: [],
    content: null, panel: null, bg: null, hover: -1, clickAt: 0, hold: false, dragKey: null,
    toggles: {}, status: '', statusAt: 0, keys: {}, errAt: 0,
    root: null, rootAt: 0, rootRb: null, rootRbAt: 0,
    speed: 1, jump: 1, speedKey: '', speedOut: null, speedApplied: 1,
    gravMode: 'normal', gravApplied: '', gravAt: 0,
    noclipKey: '', noclipCols: [], platAt: 0, plats: [],
    tgts: [], tgtAt: 0, sel: '', espAt: 0, espCol: 0, tinted: new Map(), itRends: new Map(), tags: new Map(),
    checkpoint: null, panelScale: 1, footTx: null, footShown: '', footDefault: '',
    lastHooks: '', lastHooksAt: 0
  };
  const T = () => THEMES[S.theme];
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

  function say(msg) {
    S.status = String(msg).slice(0, 56);
    S.statusAt = Date.now();
    if (S.open) footText(S.status);
    send('[gilla] ' + msg);
  }
  function bad(msg) { say('n/a ' + msg); }
  function appPkg() {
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
          cm.setPrimaryClip(CD.newPlainText('gilla', JStr.$new(clip)));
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
  function numKind(mm, i) {
    const tc = paramType(mm, i);
    if (tc === 8 || tc === 9) return 'Int32';
    if (tc === 10 || tc === 11) return 'Int64';
    if (tc === 12) return 'Single';
    if (tc === 13) return 'Double';
    return '';
  }
  function numArg(mm, i, val) {
    const k = numKind(mm, i);
    if (k === 'Int32') return G.i32(val);
    if (k === 'Int64') return G.i64(val);
    if (k === 'Single') return G.f32(val);
    if (k === 'Double') return G.f64(val);
    return G.i32(val);
  }
  function footText(txt) {
    if (!S.footTx || !S.footTx.tm) return;
    const t = String(txt);
    if (S.footShown === t) return;
    S.footShown = t;
    G.callSafe(m.tText, S.footTx.tm, [jstr(t)]);
  }

  // ------------------------------------------------------------------ objects
  let camFindAt = 0, camFindT = null;
  function camT() {
    if (m.main) {
      const c = G.callSafe(m.main, null, []);
      if (c && !c.isNull() && !LAST_THREW) {
        const t = G.callSafe(m.tr, c, []);
        if (t && !t.isNull()) return t;
      }
    }
    const now = Date.now();
    if (now - camFindAt < 1000) return camFindT;
    camFindAt = now;
    camFindT = null;
    if (m.find && CM) {
      const arr = G.callSafe(m.find, null, [G.type(CM)]);
      if (arr && !arr.isNull() && !LAST_THREW) {
        let n = 0;
        try { n = arr.add(ARRLEN).readU32(); } catch (e) { n = 0; }
        for (let i = 0; i < n && i < 8 && !camFindT; i++) {
          let c = null;
          try { c = arr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { c = null; }
          if (!c || c.isNull()) continue;
          const t = G.callSafe(m.tr, c, []);
          if (t && !t.isNull()) camFindT = t;
        }
      }
    }
    return camFindT;
  }
  function tfAny(o) {
    if (!o) return null;
    if (o.t) return o.t;
    const t = G.callSafe(m.tr, o, []);
    if (t && !t.isNull()) return t;
    const go = G.callSafe(m.go, o, []);
    if (go && !go.isNull()) {
      const t2 = G.callSafe(m.goTr, go, []);
      if (t2 && !t2.isNull()) return t2;
    }
    return null;
  }
  function posOfT(t) { return t ? G.v3(G.callSafe(m.pos, t, [])) : { x: 0, y: 0, z: 0 }; }
  function posOf(o) { const t = tfAny(o); return posOfT(t); }
  function fwdOf(t) { return t ? G.v3(G.callSafe(m.fwd, t, [])) : { x: 0, y: 0, z: 1 }; }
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
  function confirmedLocalApe() {
    const k = kcls('NetworkApe');
    const mm = G.meth(k, 'get_Local', 0);
    if (!mm) return null;
    const r = G.callSafe(mm, null, []);
    if (LAST_THREW || !r || r.isNull()) return null;
    return r;
  }
  function localRoot() {
    // Confirmed hook: NetworkApe.get_Local() returns the local player.
    const ape = confirmedLocalApe();
    if (ape) {
      const at = tfAny(ape);
      if (at) return at;
    }
    const c = camT();
    if (!c) return null;
    let cur = c;
    for (let i = 0; i < 24; i++) {
      const p = G.callSafe(m.parent, cur, []);
      if (!p || p.isNull()) break;
      // Do not climb into a scene-wide parent that holds many objects.
      if (m.childCount) {
        const cc = G.callSafe(m.childCount, p, []);
        if (cc && !cc.isNull() && !LAST_THREW && G.int(cc) > 64) break;
      }
      cur = p;
    }
    return cur;
  }
  function ensureRoot(force) {
    const now = Date.now();
    if (!force && S.root && now - S.rootAt < 1000) return S.root;
    const prev = S.root ? S.root.toString() : '';
    let next = null;
    try { next = localRoot(); } catch (e) { next = null; }
    if (next && next.isNull()) next = null;
    const nextKey = next ? next.toString() : '';
    S.root = next;
    S.rootAt = now;
    if (nextKey !== prev) { S.rootRb = null; S.rootRbAt = 0; }
    return S.root;
  }
  function playerRb(force) {
    const now = Date.now();
    if (!force && now - (S.rootRbAt || 0) < 900) return S.rootRb;
    S.rootRbAt = now;
    let rb = null;
    const root = ensureRoot();
    if (root && RB && m.compInChild) {
      try {
        const r = G.callSafe(m.compInChild, root, [G.type(RB)]);
        if (r && !r.isNull()) rb = r;
      } catch (e) { rb = null; }
    }
    S.rootRb = rb;
    return rb;
  }
  function deltaTime() {
    if (!m.delta) return 0.033;
    const r = G.callSafe(m.delta, null, []);
    if (!r || r.isNull() || LAST_THREW) return 0.033;
    let v = 0;
    try { v = r.add(BOX).readFloat(); } catch (e) { v = 0; }
    if (!isFinite(v) || v <= 0) return 0.033;
    return clamp(v, 0.001, 0.1);
  }

  // ------------------------------------------------------------------ targets
  function instancesOf(k) {
    if (!k) return [];
    let r = null;
    if (m.find) r = G.callSafe(m.find, null, [G.type(k)]);
    else if (m.find2) r = G.callSafe(m.find2, null, [G.type(k), G.i32(0)]);
    else if (m.find3) r = G.callSafe(m.find3, null, [G.type(k), G.i32(0), G.i32(0)]);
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
  function confirmedName(o, c) {
    if (!c || c.name !== 'NetworkApe') return '';
    const mm = G.meth(kcls('NetworkApe'), 'get_PlayerName', 0);
    if (!mm) return '';
    const r = G.callSafe(mm, o, []);
    if (LAST_THREW || !r || r.isNull()) return '';
    return il2Str(r, 32);
  }
  function nameOf(o, c) {
    try {
      const go = G.callSafe(m.go, o, []);
      if (go && !go.isNull()) {
        const sp = G.callSafe(m.name, go, []);
        const s = il2Str(sp, 32);
        if (s) return s;
      }
    } catch (e) {}
    return c ? c.name : 'target';
  }
  function targets(force) {
    const now = Date.now();
    if (!force && S.tgtAt && now - S.tgtAt < 700) return S.tgts;
    S.tgtAt = now;
    // Hot update or late-loaded assemblies add images after boot. If no
    // target was found yet, pick them up instead of staying empty.
    if ((!S.tgts || S.tgts.length === 0) && now - lastImgCheck > 3000) {
      lastImgCheck = now;
      try {
        const fresh = loadImages();
        if (fresh.length > IMGS.length) { IMGS = fresh; clearClassCache(); }
      } catch (e) {}
    }
    const root = ensureRoot();
    const panelT = S.panel ? S.panel.t : null;
    const out = [];
    const seen = new Set(), seenT = new Set();
    for (const c of candidates()) {
      const arr = instancesOf(c.k);
      for (const o of arr) {
        const ok = o.toString();
        if (seen.has(ok)) continue;
        const t = tfAny(o);
        if (!t) continue;
        const tk = t.toString();
        if (seenT.has(tk)) continue;
        if (root && isUnder(t, root)) continue;
        if (panelT && isUnder(t, panelT)) continue;
        let dup = false;
        for (const prev of out) {
          if (isUnder(t, prev.t) || isUnder(prev.t, t)) { dup = true; break; }
        }
        if (dup) continue;
        seen.add(ok);
        seenT.add(tk);
        out.push({ p: o, t: t, name: confirmedName(o, c) || nameOf(o, c), k: c.k, cn: c.name });
        if (out.length >= 40) { S.tgts = out; return out; }
      }
    }
    S.tgts = out;
    return out;
  }
  function selected() {
    if (!S.sel) return null;
    const list = S.tgts || [];
    for (const it of list) if (it.p.toString() === S.sel) return it;
    return null;
  }

  // --------------------------------------------------------- confirmed hooks
  // Names, argument counts and fields confirmed in the decrypted Gilla
  // metadata. Optional hooks still resolve at runtime so an older build does
  // not break the menu.
  const HOOKS = [
    { name: 'GillaOwnerTools',
      methods: [['get_IsOwner', 0], ['set_IsOwner', 1], ['get_IsModerator', 0], ['set_IsModerator', 1],
                ['get_IsAdmin', 0], ['set_IsAdmin', 1], ['OpenMenu', 0], ['BanPlayer', 2], ['KickAll', 0]],
      fields: ['ForceOwner', 'ForceModerator', 'MenuUnlocked'] },
    { name: 'GillaDevTools',
      methods: [['UnlockEverything', 0], ['GrantOwner', 1], ['AddBolts', 1], ['AddCoins', 1],
                ['SetLevel', 1], ['UnlockAllSkins', 0], ['SpawnItem', 2], ['SetSpeed', 1]],
      fields: ['OwnerOverride', 'FreeShop', 'GodMode', 'NoClip', 'SpeedScale', 'BoltsBonus'] },
    { name: 'ModMenuAccess',
      methods: [['get_IsOwner', 0], ['get_IsModerator', 0], ['get_IsRealOwner', 0], ['get_OwnerHere', 0],
                ['get_OwnerInStore', 0], ['get_HasOwnerMenu', 0], ['get_MenuWorksHere', 0], ['get_ModeratorHere', 0],
                ['get_HasModerator', 0], ['set_HasModerator', 1], ['get_Granted', 0], ['set_Granted', 1],
                ['get_HasOp', 0], ['set_HasOp', 1], ['get_HasPunch', 0], ['set_HasPunch', 1],
                ['get_HasSize', 0], ['set_HasSize', 1], ['get_HasTeleport', 0], ['set_HasTeleport', 1], ['get_Menu', 0]],
      fields: [] },
    { name: 'ModMenu',
      methods: [['AttachIfOwner', 0], ['PlayersInRoom', 0], ['ModeratorPage', 0], ['ModGo', 1],
                ['KickFromLobby', 0], ['ReportOwnerMenu', 0], ['ModOpened', 0], ['ModTick', 0], ['ModSendNow', 0], ['ModBack', 0]],
      fields: ['modRoom', 'modRoomCode'] },
    { name: 'GillaProximityDoor',
      methods: [['get_StaffOnlyWall', 0], ['InStaffRoom', 1], ['KeepOut', 0]],
      fields: ['moderatorsOnly', 'YouModerate'] },
    { name: 'GillaParty',
      methods: [['get_WantsOwnRoom', 0], ['RoomFor', 4], ['get_InParty', 0], ['get_Leading', 0],
                ['get_WithLeader', 0], ['Leave', 0], ['Invite', 2], ['Answer', 3], ['Kick', 2], ['LeadForTest', 7]],
      fields: ['leadRoom'] },
    { name: 'GillaMenuStand',
      methods: [['get_Live', 0], ['set_Live', 1], ['get_ForModerators', 0], ['MakeModerators', 0], ['OnEnable', 0]],
      fields: ['menuName'] },
    { name: 'GillaAntiCheat',
      methods: [['get_Enabled', 0], ['set_Enabled', 1], ['Disable', 0], ['SkipChecks', 1],
                ['TrustLibrary', 1], ['IsTampered', 0], ['ClearFlags', 0]],
      fields: ['ReportsEnabled', 'KickOnDetect', 'Strikes'] },
    { name: 'NetworkApe',
      methods: [['get_Local', 0], ['get_IsLocal', 0], ['get_PlayerName', 0], ['get_IsMonster', 0], ['get_Unseen', 0]],
      fields: [] },
    { name: 'MonsterPlayer',
      methods: [['get_Local', 0], ['get_IsMonster', 0]],
      fields: [] }
  ];
  const OWN = { saved: null, doors: new Map(), prefs: new Map(), doorAt: 0, applyAt: 0, openAt: 0, opened: false };
  const FS = { was: undefined };
  const FBUF = Memory.alloc(16);
  const GRANT_PROPS = [
    ['GillaOwnerTools', 'IsOwner'], ['GillaOwnerTools', 'IsModerator'], ['GillaOwnerTools', 'IsAdmin'],
    ['ModMenuAccess', 'Granted'], ['ModMenuAccess', 'HasModerator'], ['ModMenuAccess', 'HasOp'],
    ['ModMenuAccess', 'HasPunch'], ['ModMenuAccess', 'HasSize'], ['ModMenuAccess', 'HasTeleport']
  ];
  const GRANT_FIELDS = [
    ['GillaOwnerTools', 'ForceOwner'], ['GillaOwnerTools', 'ForceModerator'], ['GillaOwnerTools', 'MenuUnlocked'],
    ['GillaDevTools', 'OwnerOverride']
  ];

  function gcall(k, n, argc, args) {
    if (!k) return null;
    const mm = G.meth(k, n, argc);
    if (!mm) return null;
    LAST_THREW = false;
    const r = G.callSafe(mm, null, args || []);
    return { ok: !LAST_THREW, r: r };
  }
  function gbool(k, n) {
    const x = gcall(k, n, 0);
    return x && x.ok ? G.bool(x.r) : undefined;
  }
  function gset(k, n, v) {
    const x = gcall(k, n, 1, [G.b8(!!v)]);
    return !!(x && x.ok);
  }
  function sgetBool(k, n) {
    if (!k || !F.fFrom || !F.fSGet) return undefined;
    try {
      const f = F.fFrom(k, cstr(n));
      if (!f || f.isNull()) return undefined;
      FBUF.writeS64(0);
      F.fSGet(f, FBUF);
      return FBUF.readU8() !== 0;
    } catch (e) { return undefined; }
  }
  function ssetBool(k, n, v) {
    if (!k || !F.fFrom || !F.fSSet) return false;
    try {
      const f = F.fFrom(k, cstr(n));
      if (!f || f.isNull()) return false;
      FBUF.writeS64(0);
      FBUF.writeU8(v ? 1 : 0);
      F.fSSet(f, FBUF);
      return true;
    } catch (e) { return false; }
  }
  function hasField(k, n) {
    if (!k || !F.fFrom) return false;
    try { const f = F.fFrom(k, cstr(n)); return !!(f && !f.isNull()); }
    catch (e) { return false; }
  }
  function fieldDesc(k, name) {
    if (!k || !F.fFrom) return null;
    try {
      const f = F.fFrom(k, cstr(name));
      if (!f || f.isNull()) return null;
      let off = 0;
      try { off = F.fOff ? F.fOff(f) : 0; } catch (e) { off = 0; }
      let tn = '';
      try {
        const t = F.fType ? F.fType(f) : null;
        if (t && !t.isNull() && F.tName) {
          const sp = F.tName(t);
          if (sp && !sp.isNull()) tn = sp.readUtf8String() || '';
        }
      } catch (e) { tn = ''; }
      return { f: f, off: off, tn: tn };
    } catch (e) { return null; }
  }
  function doorFields(k) {
    if (DOOR_F !== undefined) return DOOR_F;
    DOOR_F = null;
    if (!k || !F.fFrom) return DOOR_F;
    const modF = fieldDesc(k, 'moderatorsOnly');
    if (!modF || !modF.off) return DOOR_F;
    if (modF.tn && !/Boolean$/i.test(modF.tn)) return DOOR_F;
    let youF = fieldDesc(k, 'YouModerate');
    if (youF && (!youF.off || !/Boolean$/i.test(youF.tn))) youF = null;
    DOOR_F = { modF: modF, youF: youF };
    return DOOR_F;
  }
  function fieldBoolGet(o, fd) {
    try {
      if (F.fGet) {
        FBUF.writeS64(0);
        F.fGet(o, fd.f, FBUF);
        return FBUF.readU8() !== 0;
      }
      return fd.off ? o.add(fd.off).readU8() !== 0 : null;
    } catch (e) { return null; }
  }
  function fieldBoolSet(o, fd, v) {
    try {
      if (F.fSet) {
        FBUF.writeS64(0);
        FBUF.writeU8(v ? 1 : 0);
        F.fSet(o, fd.f, FBUF);
        return true;
      }
      if (!fd.off) return false;
      o.add(fd.off).writeU8(v ? 1 : 0);
      return true;
    } catch (e) { return false; }
  }
  function ownerSnapshot() {
    if (OWN.saved) return;
    const props = {}, fields = {};
    for (const p of GRANT_PROPS) props[p[0] + '.' + p[1]] = gbool(kcls(p[0]), 'get_' + p[1]);
    for (const f of GRANT_FIELDS) fields[f[0] + '.' + f[1]] = sgetBool(kcls(f[0]), f[1]);
    OWN.saved = { props: props, fields: fields };
  }
  function applyGrants() {
    ownerSnapshot();
    let ok = 0, all = 0;
    for (const p of GRANT_PROPS) { all++; if (gset(kcls(p[0]), 'set_' + p[1], true)) ok++; }
    for (const f of GRANT_FIELDS) { all++; if (ssetBool(kcls(f[0]), f[1], true)) ok++; }
    return { ok: ok, all: all };
  }
  function restoreOwnerGrants() {
    const sv = OWN.saved;
    if (!sv) return;
    OWN.saved = null;
    for (const p of GRANT_PROPS) {
      const v = sv.props[p[0] + '.' + p[1]];
      if (v !== undefined) gset(kcls(p[0]), 'set_' + p[1], !!v);
    }
    for (const f of GRANT_FIELDS) {
      const v = sv.fields[f[0] + '.' + f[1]];
      if (v !== undefined) ssetBool(kcls(f[0]), f[1], !!v);
    }
  }
  function menuPresent() {
    const ka = kcls('ModMenuAccess');
    if (!ka) return false;
    const mr = gcall(ka, 'get_Menu', 0);
    if (mr && mr.ok && mr.r && !mr.r.isNull()) return true;
    return gbool(ka, 'get_HasOwnerMenu') === true;
  }
  function openOwnerMenu(quiet) {
    applyGrants();
    const ko = kcls('GillaOwnerTools'), km = kcls('ModMenu'), ka = kcls('ModMenuAccess');
    const was = OWN.opened;
    const canOpen = !!(ko && G.meth(ko, 'OpenMenu', 0));
    const checkable = !!(ka && (G.meth(ka, 'get_Menu', 0) || G.meth(ka, 'get_HasOwnerMenu', 0)));
    const att = gcall(km, 'AttachIfOwner', 0);
    const open = gcall(ko, 'OpenMenu', 0);
    const attached = !!(att && att.ok);
    const called = !!(open && open.ok);
    const present = checkable ? menuPresent() : true;
    if ((called || (attached && !canOpen)) && present) OWN.opened = true;
    if (!quiet) say(OWN.opened ? 'owner menu opened' : called ? 'owner menu pending' : attached ? 'owner menu attached' : 'owner menu missing');
    else if (OWN.opened && !was) say('owner menu ready');
    return OWN.opened;
  }
  function patchDoors(force) {
    const out = { seen: 0, patched: OWN.doors.size, state: 'off' };
    if (!S.toggles.ownroom) return out;
    const now = Date.now();
    if (!force && now - (OWN.doorAt || 0) < 700) { out.state = 'cached'; return out; }
    OWN.doorAt = now;
    const k = kcls('GillaProximityDoor');
    if (!k) { out.state = 'no class'; out.patched = 0; return out; }
    const flds = doorFields(k);
    if (!flds) { out.state = 'no field'; out.patched = 0; return out; }
    const list = instancesOf(k);
    out.seen = list.length;
    for (const o of list) {
      const key = o.toString();
      let ent = OWN.doors.get(key);
      if (!ent) {
        const mw = fieldBoolGet(o, flds.modF);
        if (mw === null) continue;
        let yw = null;
        if (flds.youF) yw = fieldBoolGet(o, flds.youF);
        ent = { o: o, modF: flds.modF, modWas: mw, youF: flds.youF, youWas: yw };
        OWN.doors.set(key, ent);
      }
      fieldBoolSet(o, ent.modF, false);
      if (ent.youF) fieldBoolSet(o, ent.youF, true);
    }
    out.patched = OWN.doors.size;
    out.state = 'ok';
    return out;
  }
  function restoreDoors() {
    for (const ent of Array.from(OWN.doors.values())) {
      try {
        fieldBoolSet(ent.o, ent.modF, ent.modWas);
        if (ent.youF && ent.youWas !== null) fieldBoolSet(ent.o, ent.youF, ent.youWas);
      } catch (e) {}
    }
    OWN.doors.clear();
    OWN.doorAt = 0;
  }
  function ownerMenuToggle(on) {
    S.toggles.ownmenu = !!on;
    if (S.toggles.ownmenu) {
      const r = applyGrants();
      OWN.opened = false;
      OWN.openAt = 0;
      const ok = openOwnerMenu(true);
      say(ok ? 'owner menu on' : (r.ok ? 'owner menu pending' : 'owner hooks missing'));
    } else {
      OWN.opened = false;
      if (!S.toggles.ownroom) restoreOwnerGrants();
      say('owner menu off');
    }
  }
  function ownerRoomToggle(on) {
    S.toggles.ownroom = !!on;
    if (S.toggles.ownroom) {
      applyGrants();
      const r = patchDoors(true);
      say(r.state === 'no class' ? 'owner room hook missing' : r.state === 'no field' ? 'owner room field missing' : r.seen ? ('owner room doors ' + r.patched + '/' + r.seen) : 'owner room waiting');
    } else {
      restoreDoors();
      if (!S.toggles.ownmenu) restoreOwnerGrants();
      say('owner room off');
    }
  }
  function gillaPrefKeyOk(key, label) {
    const ws = String(key || '').replace(/([a-z0-9])([A-Z])/g, '$1 $2')
      .split(/[^A-Za-z0-9]+/).filter(Boolean).map(function (w) { return w.toLowerCase(); });
    const want = label === 'bolts' ? /^bolts?$/ : /^coins?$/;
    let has = false;
    for (let i = 0; i < ws.length; i++) {
      if (want.test(ws[i])) has = true;
      if (/^(max|min|maximum|minimum|price|cost|bonus|mult|multiplier|rate|spent|earned|lifetime|daily|last|owed|free|limit|cap|tier|level|xp|text|shown|icon|per|pct|percent|claimed|purchased|bought|fee|tax|goal|target|required|needed|best|record)$/.test(ws[i])) return false;
    }
    return has;
  }
  function gillaPrefList(label) {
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
              if (!key || seen[key] || !gillaPrefKeyOk(key, label)) continue;
              const v = ent.getValue();
              let orig = '';
              try { orig = String(v); } catch (e) { orig = ''; }
              let cn = '';
              try { cn = String(v.getClass().getName()); } catch (e) { cn = ''; }
              let kind = '';
              if (cn === 'java.lang.Integer') kind = 'Int';
              else if (cn === 'java.lang.Float') kind = 'Float';
              else if (cn === 'java.lang.Long') kind = 'Long';
              else if (cn === 'java.lang.Double') kind = 'Double';
              else if (cn === 'java.lang.String' && /^-?[0-9]+(\.[0-9]+)?$/.test(String(v))) kind = 'String';
              if (!kind) continue;
              seen[key] = 1;
              out.push({ key: key, kind: kind, file: names[ni], orig: orig });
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
  function persistDevPrefs(label) {
    const list = gillaPrefList(label);
    if (!list.length) return 0;
    for (let i = 0; i < list.length; i++) {
      const p = list[i];
      const mk = (p.file || '') + ':' + p.key;
      if (!OWN.prefs.has(mk)) OWN.prefs.set(mk, { key: p.key, kind: p.kind, file: p.file, orig: p.orig });
    }
    let n = 0;
    const left = [];
    const pk = cls('UnityEngine', 'PlayerPrefs');
    for (let i = 0; i < list.length; i++) {
      const p = list[i];
      let ok = false;
      if (pk && p.kind === 'Int') {
        const mm = G.meth(pk, 'SetInt', 2);
        if (mm) { G.callSafe(mm, null, [jstr(p.key), G.i32(999999999)]); ok = !LAST_THREW; }
      } else if (pk && p.kind === 'Float') {
        const mm = G.meth(pk, 'SetFloat', 2);
        if (mm) { G.callSafe(mm, null, [jstr(p.key), G.f32(999999999)]); ok = !LAST_THREW; }
      } else if (pk && p.kind === 'String') {
        const mm = G.meth(pk, 'SetString', 2);
        if (mm) { G.callSafe(mm, null, [jstr(p.key), jstr('999999999')]); ok = !LAST_THREW; }
      }
      if (ok) n++; else left.push(p);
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
              const p = left[i];
              const fk = p.file || '';
              if (!fk) continue;
              let ed = edits[fk];
              if (!ed) {
                try { ed = app.getSharedPreferences(p.file, 0).edit(); edits[fk] = ed; } catch (e) { ed = null; }
              }
              if (!ed || ed === null) continue;
              try {
                if (p.kind === 'Int') ed.putInt(p.key, 999999999);
                else if (p.kind === 'Long') ed.putLong(p.key, 999999999);
                else if (p.kind === 'Float') ed.putFloat(p.key, 999999999.0);
                else if (p.kind === 'Double') ed.putDouble(p.key, 999999999.0);
                else if (p.kind === 'String') ed.putString(p.key, '999999999');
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
    return n;
  }
  function restoreDevPrefs() {
    const list = Array.from(OWN.prefs.values());
    OWN.prefs.clear();
    if (!list.length) return 0;
    let n = 0;
    const left = [];
    const pk = cls('UnityEngine', 'PlayerPrefs');
    for (let i = 0; i < list.length; i++) {
      const p = list[i];
      let ok = false;
      try {
        if (pk && p.kind === 'Int') {
          const mm = G.meth(pk, 'SetInt', 2);
          if (mm) { G.callSafe(mm, null, [jstr(p.key), G.i32(Math.trunc(Number(p.orig) || 0))]); ok = !LAST_THREW; }
        } else if (pk && p.kind === 'Float') {
          const mm = G.meth(pk, 'SetFloat', 2);
          if (mm) { G.callSafe(mm, null, [jstr(p.key), G.f32(Number(p.orig) || 0)]); ok = !LAST_THREW; }
        } else if (pk && p.kind === 'String') {
          const mm = G.meth(pk, 'SetString', 2);
          if (mm) { G.callSafe(mm, null, [jstr(p.key), jstr(String(p.orig))]); ok = !LAST_THREW; }
        }
      } catch (e) { ok = false; }
      if (ok) n++; else left.push(p);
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
              const p = left[i];
              const fk = p.file || '';
              if (!fk) continue;
              let ed = edits[fk];
              if (!ed) {
                try { ed = app.getSharedPreferences(p.file, 0).edit(); edits[fk] = ed; } catch (e) { ed = null; }
              }
              if (!ed || ed === null) continue;
              try {
                if (p.kind === 'Int') ed.putInt(p.key, Math.trunc(Number(p.orig) || 0));
                else if (p.kind === 'Long') ed.putLong(p.key, Math.trunc(Number(p.orig) || 0));
                else if (p.kind === 'Float') ed.putFloat(p.key, Number(p.orig) || 0);
                else if (p.kind === 'Double') ed.putDouble(p.key, Number(p.orig) || 0);
                else if (p.kind === 'String') ed.putString(p.key, String(p.orig));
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
    return n;
  }
  function grantDev(method, label) {
    const kd = kcls('GillaDevTools');
    const mm = kd ? G.meth(kd, method, 1) : null;
    if (!mm) { say(label + ' hook missing'); return false; }
    const amt = 1000000000;
    G.callSafe(mm, null, [numArg(mm, 0, amt)]);
    if (LAST_THREW) {
      const ins = instancesOf(kd);
      if (ins.length) G.callSafe(mm, ins[0], [numArg(mm, 0, amt)]);
    }
    if (LAST_THREW) { say(label + ' failed'); return false; }
    let saved = 0;
    try { saved = persistDevPrefs(label); } catch (e) { saved = 0; }
    say(label + ' +' + amt + (saved ? ' p' + saved : ''));
    return true;
  }
  function freeShopToggle(on) {
    S.toggles.freeshop = !!on;
    const kd = kcls('GillaDevTools');
    if (S.toggles.freeshop) {
      if (FS.was === undefined) FS.was = sgetBool(kd, 'FreeShop');
      const ok = ssetBool(kd, 'FreeShop', true);
      if (!ok) S.toggles.freeshop = false;
      say(ok ? 'free shop on' : 'free shop hook missing');
    } else {
      if (FS.was !== undefined) ssetBool(kd, 'FreeShop', !!FS.was);
      FS.was = undefined;
      say('free shop off');
    }
  }
  function resetOwner() {
    S.toggles.ownmenu = false;
    S.toggles.ownroom = false;
    S.toggles.freeshop = false;
    if (FS.was !== undefined) ssetBool(kcls('GillaDevTools'), 'FreeShop', !!FS.was);
    FS.was = undefined;
    restoreDoors();
    restoreOwnerGrants();
    let pn = 0;
    try { pn = restoreDevPrefs(); } catch (e) { pn = 0; }
    OWN.opened = false; OWN.applyAt = 0; OWN.openAt = 0;
    return pn;
  }
  function tickOwner(now) {
    const menuOn = !!S.toggles.ownmenu, roomOn = !!S.toggles.ownroom, shopOn = !!S.toggles.freeshop;
    if (!menuOn && !roomOn && !shopOn) return;
    if (now - (OWN.applyAt || 0) > 1200) {
      OWN.applyAt = now;
      if (menuOn || roomOn) applyGrants();
      if (shopOn) ssetBool(kcls('GillaDevTools'), 'FreeShop', true);
    }
    if (roomOn) {
      const before = OWN.doors.size;
      patchDoors(false);
      if (before === 0 && OWN.doors.size > 0) say('owner room ready');
    }
    if (menuOn && !OWN.opened && now - (OWN.openAt || 0) > 2000) { OWN.openAt = now; openOwnerMenu(true); }
  }
  function hookState() {
    const ko = kcls('GillaOwnerTools'), kd = kcls('GillaDevTools'), ka = kcls('ModMenuAccess'), kp = kcls('GillaParty');
    const b = (v) => (v === undefined ? '?' : (v ? '1' : '0'));
    const parts = [];
    parts.push('owner=' + b(gbool(ko, 'get_IsOwner')) + ' mod=' + b(gbool(ko, 'get_IsModerator')) + ' admin=' + b(gbool(ko, 'get_IsAdmin')));
    parts.push('forceOwner=' + b(sgetBool(ko, 'ForceOwner')) + ' forceMod=' + b(sgetBool(ko, 'ForceModerator')) + ' menuUnlocked=' + b(sgetBool(ko, 'MenuUnlocked')) + ' override=' + b(sgetBool(kd, 'OwnerOverride')));
    parts.push('realOwner=' + b(gbool(ka, 'get_IsRealOwner')) + ' ownerHere=' + b(gbool(ka, 'get_OwnerHere')) + ' inStore=' + b(gbool(ka, 'get_OwnerInStore')) + ' hasOwnerMenu=' + b(gbool(ka, 'get_HasOwnerMenu')) + ' menuWorks=' + b(gbool(ka, 'get_MenuWorksHere')));
    parts.push('moderatorHere=' + b(gbool(ka, 'get_ModeratorHere')) + ' hasModerator=' + b(gbool(ka, 'get_HasModerator')) + ' granted=' + b(gbool(ka, 'get_Granted')) + ' op=' + b(gbool(ka, 'get_HasOp')) + ' punch=' + b(gbool(ka, 'get_HasPunch')) + ' size=' + b(gbool(ka, 'get_HasSize')) + ' tele=' + b(gbool(ka, 'get_HasTeleport')));
    parts.push('party=' + b(gbool(kp, 'get_InParty')) + ' leading=' + b(gbool(kp, 'get_Leading')) + ' withLeader=' + b(gbool(kp, 'get_WithLeader')) + ' wantsOwnRoom=' + b(gbool(kp, 'get_WantsOwnRoom')));
    const mr = gcall(ka, 'get_Menu', 0);
    const menu = !!(mr && mr.ok && mr.r && !mr.r.isNull());
    const kdoor = kcls('GillaProximityDoor');
    const df = kdoor ? doorFields(kdoor) : null;
    let doors = 0;
    try { if (kdoor) doors = instancesOf(kdoor).length; } catch (e) { doors = 0; }
    parts.push('doorCls=' + (kdoor ? 1 : 0) + ' doorField=' + (df ? 1 : 0) + ' doors=' + doors + ' patchedDoors=' + OWN.doors.size + ' menu=' + (menu ? 1 : 0));
    return parts.join(' ');
  }
  const DUMP_MAX_CLASSES = 1500, DUMP_MAX_CHARS = 2000000;
  const DUMP_NOISE_NS = /^(UnityEngine|Unity|System|mscorlib|Mono|Microsoft|Windows|Photon|Fusion|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|DOTween|Newtonsoft|Il2Cpp|Interop|Firebase|Google|PlayFab|Pico|OpenXR|Mirror|FishNet|Steamworks|Cinemachine|Spatial|Nakama|BepInEx|MelonLoader|JetBrains|Sirenix|DG|Cysharp|UniTask|Audio|Render|UI|MessagePack|YamlDotNet|BouncyCastle|ICSharpCode|Sentry|LiteDB|SQLite|CsvHelper|GLTF|MagicLeap|Huawei|Vive|Valve|Purchasing|Localization|Addressables|Burst|Collections|Mathematics|Rendering|ShaderGraph|VisualScripting|Timeline|Tilemap|Video|Analytics|InputSystem|Accessibility)/i;
  const DUMP_GP_CLASS = /coin|money|cash|currency|wallet|balance|bolt|shop|store|price|cost|buy|purchase|reward|earn|grant|owner|moderator|modmenu|room|party|player|ape|monster|avatar|network|rpc|remote|save|profile|progress|level|rank|score|item|inventory|skin|spawn|door|ban|kick|anticheat|integrity|devtool|unlock|upgrade|trade|gift|bonus|gem|gold|token|credit|economy|quest|data|stats/i;
  const DUMP_CORE = /coin|money|currency|wallet|shop|store|grant|owner|modmenu|room|party|network|rpc|save|profile|devtool|anticheat|ban|door/i;
  function gillaDumpFieldType(f) {
    try {
      if (!F.fType || !F.tName) return '?';
      const t = F.fType(f);
      if (!t || t.isNull()) return '?';
      const sp = F.tName(t);
      if (!sp || sp.isNull()) return '?';
      return sp.readUtf8String() || '?';
    } catch (e) { return '?'; }
  }
  function gillaDumpClassOk(name, ns) {
    if (!name || name.length > 96) return false;
    if (/[<>`@$]/.test(name)) return false;
    if (/^(U3D|.*Delegate$|.*EventArgs$|.*Exception$|.*Attribute$|.*Comparer$|.*Builder$|.*Factory$|.*Pool$)/.test(name)) return false;
    if (ns && DUMP_NOISE_NS.test(ns)) return false;
    return true;
  }
  function gillaCollectClasses() {
    const out = [], seen = new Set();
    let total = 0;
    try { refreshImages(); } catch (e) {}
    if (!F.imgCount || !F.imgClass || !F.kName) return out;
    const hookNames = {};
    for (const h of HOOKS) hookNames[h.name] = 1;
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
        if (!gillaDumpClassOk(nm, ns)) continue;
        const key = k.toString();
        if (seen.has(key)) continue;
        seen.add(key);
        let sc = 0;
        if (hookNames[nm]) sc += 12;
        if (/^gilla/i.test(nm) || /^gilla/i.test(ns)) sc += 6;
        if (!ns) sc += 2;
        if (DUMP_GP_CLASS.test(nm)) sc += 3;
        if (DUMP_CORE.test(nm)) sc += 4;
        out.push({ k: k, name: nm, ns: ns, score: sc });
      }
    }
    out.sort(function (a, b) { return b.score - a.score || a.name.localeCompare(b.name); });
    return out;
  }
  const G_M_TYPE = { 2: 'B', 3: 'C', 4: 'I', 5: 'I', 6: 'I', 7: 'I', 8: 'I', 9: 'I', 10: 'J', 11: 'J', 12: 'F', 13: 'D', 14: 'S' };
  function gillaMType(mm, i) {
    try {
      const t = F.mParam ? F.mParam(mm, i) : null;
      if (!t || t.isNull()) return 'O';
      const c = F.tType ? F.tType(t) : 0;
      return G_M_TYPE[c] || 'O';
    } catch (e) { return 'O'; }
  }
  function gillaMethodSig(mm, nm, argc) {
    let sig = '';
    if (argc > 0) {
      let codes = '';
      const lim = Math.min(argc, 4);
      for (let a = 0; a < lim; a++) codes += gillaMType(mm, a);
      if (argc > 4) codes += '+';
      sig = ':' + codes;
    }
    let st = '';
    try {
      if (F.mFlags) {
        const fp = Memory.alloc(4); fp.writeU32(0);
        if (((F.mFlags(mm, fp) >>> 0) & 0x10) !== 0) st = '*';
      }
    } catch (e) {}
    return st + nm + '/' + argc + sig;
  }
  function gillaClassMembers(k, maxM, maxF) {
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
          out.m.push(gillaMethodSig(m, nm, argc));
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
        if (out.f.length < mf) out.f.push(nm + ':' + gillaDumpFieldType(f));
        else out.fMore++;
      }
    }
    return out;
  }
  function buildGameplayDump() {
    const list = gillaCollectClasses();
    const lines = [];
    let shown = 0, chars = 0, cut = false;
    lines.push('# [hook] class ns=... fields=Name:Type,... methods=[*]Name/argc[:types] (B bool,I int,J long,F float,D double,C char,S string,O other; * static; + more params)');
    for (let i = 0; i < list.length && shown < DUMP_MAX_CLASSES; i++) {
      const c = list[i];
      const mem = gillaClassMembers(c.k, 260, 160);
      if (!mem.m.length && !mem.f.length) continue;
      const fs = mem.f.length ? mem.f.join(',') + (mem.fMore ? ',+' + mem.fMore : '') : '-';
      const ms = mem.m.length ? mem.m.join(',') + (mem.mMore ? ',+' + mem.mMore : '') : '-';
      const line = '[hook] ' + c.name + ' ns=' + (c.ns || '-') + ' fields=' + fs + ' methods=' + ms;
      if (chars + line.length + 1 > DUMP_MAX_CHARS) { cut = true; break; }
      lines.push(line); chars += line.length + 1; shown++;
    }
    if (cut || list.length > shown) lines.push('# truncated: shown ' + shown + ' of ' + list.length + ' classes');
    return { lines: lines, scanned: list.length, shown: shown, images: IMGS.length };
  }
  function copyLastHooks() {
    if (!S.lastHooks) { say('dump hooks first'); return; }
    const del = deliverText(S.lastHooks, 'gilla-hooks.txt');
    say(del.copied ? 'hooks copied' : del.dl ? 'hooks saved Download' : del.path ? 'hooks saved' : 'copy failed');
  }
  function dumpHooks() {
    const lines = [];
    lines.push('GILLA HOOK DUMP v1');
    lines.push('pkg=' + (appPkg() || '?') + ' input=' + BSRC + ' version=' + VERSION);
    let present = 0, okM = 0, totalM = 0, okF = 0, totalF = 0;
    for (const h of HOOKS) {
      const k = kcls(h.name);
      if (!k) {
        totalM += h.methods.length; totalF += h.fields.length;
        send('[gilla:hooks] ' + h.name + ' MISSING');
        lines.push('[confirmed] ' + h.name + ' MISSING');
        continue;
      }
      present++;
      const missM = [], missF = [];
      let hm = 0, hf = 0;
      for (const mm of h.methods) {
        totalM++;
        if (G.meth(k, mm[0], mm[1])) { okM++; hm++; } else missM.push(mm[0] + '/' + mm[1]);
      }
      for (const fn of h.fields) {
        totalF++;
        if (hasField(k, fn)) { okF++; hf++; } else missF.push(fn);
      }
      let msg = h.name + ' FOUND methods=' + hm + '/' + h.methods.length + ' fields=' + hf + '/' + h.fields.length;
      if (missM.length) msg += ' missM=' + missM.join(',');
      if (missF.length) msg += ' missF=' + missF.join(',');
      send('[gilla:hooks] ' + msg);
      lines.push('[confirmed] ' + msg);
    }
    const tot = 'total classes=' + present + '/' + HOOKS.length + ' methods=' + okM + '/' + totalM + ' fields=' + okF + '/' + totalF;
    const st = hookState();
    send('[gilla:hooks] ' + tot);
    send('[gilla:hooks] state ' + st);
    lines.push('[confirmed] ' + tot);
    lines.push('[state] ' + st);
    let gd = { lines: [], scanned: 0, shown: 0, images: IMGS.length };
    try { gd = buildGameplayDump(); } catch (e) { lines.push('# gameplay dump failed: ' + e); }
    for (const ln of gd.lines) lines.push(ln);
    lines.push('# gameplay classes=' + gd.shown + '/' + gd.scanned + ' images=' + gd.images);
    const text = lines.join('\n');
    S.lastHooks = text; S.lastHooksAt = Date.now();
    const del = deliverText(text, 'gilla-hooks.txt');
    if (!del.copied && !del.path && !del.dl) sendChunks('[gilla:dump]', text, 40);
    try {
      send('[gilla:dump] classes=' + gd.shown + '/' + gd.scanned + ' copied=' + (del.copied ? 1 : 0) +
        ' file=' + (del.path || '-') + ' download=' + (del.dl || '-'));
    } catch (e) {}
    const tail = del.copied && (del.path || del.dl) ? ' copied+file' : del.copied ? ' copied' : (del.path || del.dl) ? ' saved' : ' logged';
    say('hooks ' + gd.shown + tail);
  }

  // --------------------------------------------------------------- world mods
  function applyGravity(force) {
    if (!m.physGrav) { S.gravApplied = S.gravMode; return false; }
    const now = Date.now();
    if (!force && S.gravApplied === S.gravMode && now - S.gravAt < 900) return true;
    const g = GRAV[S.gravMode] || GRAV.normal;
    G.callSafe(m.physGrav, null, [G.vec(g.x, g.y, g.z)]);
    S.gravApplied = S.gravMode;
    S.gravAt = now;
    return true;
  }
  function cycleGravity() {
    if (!m.physGrav) { bad('gravity'); return; }
    const seq = ['normal', 'low', 'high', 'zero'];
    const i = seq.indexOf(S.gravMode);
    S.gravMode = seq[(i + 1) % seq.length];
    applyGravity(true);
    say('gravity ' + S.gravMode);
    refresh();
  }
  function disableColliders(root) {
    if (!root || !m.collOn || !CO || !m.compsInChild) return null;
    const arr = G.callSafe(m.compsInChild, root, [G.type(CO)]);
    if (!arr || arr.isNull() || LAST_THREW) return null;
    let n = 0;
    try { n = arr.add(ARRLEN).readU32(); } catch (e) { return null; }
    const saved = [];
    for (let i = 0; i < n && i < 48; i++) {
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
  function restoreNoclip() {
    for (const s of S.noclipCols) G.callSafe(m.collOn, s.c, [G.b8(!!s.was)]);
    S.noclipCols = [];
    S.noclipKey = '';
  }
  function applyNoclip(on) {
    if (!on) { restoreNoclip(); return true; }
    if (!m.collOn) return false;
    const root = ensureRoot(true);
    if (!root) return false;
    const key = root.toString();
    if (S.noclipKey === key && S.noclipCols.length) return true;
    restoreNoclip();
    const saved = disableColliders(root);
    if (!saved) return false;
    S.noclipCols = saved;
    S.noclipKey = key;
    return true;
  }
  function tickNoclip() {
    if (!S.toggles.noclip) {
      if (S.noclipCols.length || S.noclipKey) restoreNoclip();
      return;
    }
    const root = ensureRoot();
    if (!root) return;
    if (S.noclipKey !== root.toString()) { applyNoclip(true); return; }
    // The game can turn colliders back on (respawn, ragdoll reset).
    if (m.collEnabled) {
      for (const s of S.noclipCols) {
        const r = G.callSafe(m.collEnabled, s.c, []);
        if (r && !r.isNull() && !LAST_THREW && G.bool(r)) G.callSafe(m.collOn, s.c, [G.b8(false)]);
      }
    }
  }
  function tickSpeed() {
    if (!m.getVel || !m.vel) return;
    if (S.speed <= 1.001 && S.speedApplied <= 1.001) { S.speedOut = null; return; }
    const rb = playerRb();
    if (!rb) { S.speedKey = ''; S.speedOut = null; S.speedApplied = 1; return; }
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
  function zeroPlayerVelocity() {
    const rb = playerRb();
    if (rb && m.vel) {
      G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
      if (!LAST_THREW) S.speedOut = null;
    }
  }
  function tickGlide() {
    if (!S.toggles.glide || S.toggles.fly || S.toggles.noclip) return;
    const rb = playerRb();
    if (!rb || !m.getVel || !m.vel) return;
    const rv = G.callSafe(m.getVel, rb, []);
    if (!rv || rv.isNull() || LAST_THREW) return;
    const v = G.v3(rv);
    if (v.y >= -1.6) return;
    G.callSafe(m.vel, rb, [G.vec(v.x, -1.6, v.z)]);
  }
  function dash() {
    const rb = playerRb();
    const cam = camT();
    if (rb && m.vel && cam) {
      const f = fwdOf(cam);
      const fl = Math.hypot(f.x, f.z) || 1;
      const sp = Math.max(1, S.speed || 1);
      const vx = (f.x / fl) * 11 * sp, vz = (f.z / fl) * 11 * sp;
      G.callSafe(m.vel, rb, [G.vec(vx, 3.5 * (S.jump || 1), vz)]);
      if (!LAST_THREW) { S.speedKey = rb.toString(); S.speedOut = { x: vx, z: vz }; S.speedApplied = sp; say('dash'); return true; }
    }
    const root = ensureRoot();
    if (root && cam && m.setPos) {
      const p = posOfT(root), f = fwdOf(cam);
      const fl = Math.hypot(f.x, f.z) || 1;
      if (moveRootTo(p.x + (f.x / fl) * 1.5, p.y + 0.15, p.z + (f.z / fl) * 1.5)) { say('dash'); return true; }
    }
    bad('dash');
    return false;
  }
  // Take the speed boost back out of the current velocity before clearing it.
  function resetSpeed() {
    if (S.speedApplied > 1.001 && S.speedOut && m.getVel && m.vel) {
      const rb = playerRb();
      if (rb) {
        const rv = G.callSafe(m.getVel, rb, []);
        if (rv && !rv.isNull() && !LAST_THREW) {
          const v = G.v3(rv);
          const tol = Math.max(0.05, 0.05 * Math.hypot(S.speedOut.x, S.speedOut.z));
          if (Math.hypot(v.x - S.speedOut.x, v.z - S.speedOut.z) <= tol) {
            const inv = 1 / S.speedApplied;
            const nx = v.x * inv, nz = v.z * inv;
            if (isFinite(nx) && isFinite(nz)) G.callSafe(m.vel, rb, [G.vec(nx, v.y, nz)]);
          }
        }
      }
    }
    S.speed = 1; S.speedOut = null; S.speedApplied = 1; S.speedKey = '';
  }
  function moveRootTo(x, y, z) {
    const root = ensureRoot();
    if (!root || !m.setPos) return false;
    G.callSafe(m.setPos, root, [G.vec(x, y, z)]);
    if (LAST_THREW) return false;
    zeroPlayerVelocity();
    return true;
  }
  function jump() {
    const rb = playerRb();
    if (rb && m.vel) {
      let vx = 0, vz = 0;
      if (m.getVel) {
        const rv = G.callSafe(m.getVel, rb, []);
        if (rv && !rv.isNull() && !LAST_THREW) { const v = G.v3(rv); vx = v.x; vz = v.z; }
      }
      G.callSafe(m.vel, rb, [G.vec(vx, 7.5 * S.jump, vz)]);
      if (!LAST_THREW) S.speedOut = null;
      say('jump');
      return true;
    }
    const root = ensureRoot();
    if (root && m.setPos) {
      const p = posOfT(root);
      G.callSafe(m.setPos, root, [G.vec(p.x, p.y + 1.2 * S.jump, p.z)]);
      zeroPlayerVelocity();
      say('jump');
      return true;
    }
    bad('jump');
    return false;
  }
  function platformTick(now) {
    if (now - (S.platAt || 0) < 400) return;
    S.platAt = now;
    const cam = camT();
    if (!cam) return;
    const cp = posOfT(cam);
    const cf = fwdOf(cam);
    const h = prim(3, 0.8, 0.05, T().line, 1, 'gilla_plat', true);
    if (!h) return;
    G.callSafe(m.setPos, h.t, [G.vec(cp.x + cf.x * 0.8, cp.y - 0.7, cp.z + cf.z * 0.8)]);
    S.plats.push(h);
    while (S.plats.length > 3) kill1(S.plats.shift());
  }
  function dropPlatforms() {
    while (S.plats.length) kill1(S.plats.pop());
    S.platAt = 0;
  }
  function setCheckpoint() {
    const root = ensureRoot();
    if (!root) { bad('checkpoint'); return; }
    const p = posOfT(root);
    S.checkpoint = { x: p.x, y: p.y, z: p.z };
    say('checkpoint set');
  }
  function goCheckpoint() {
    if (!S.checkpoint) { bad('no checkpoint'); return; }
    if (!moveRootTo(S.checkpoint.x, S.checkpoint.y, S.checkpoint.z)) { bad('checkpoint'); return; }
    say('checkpoint');
  }
  function tpSelected() {
    const it = selected();
    if (!it) { bad('target'); return; }
    const p = posOfT(it.t);
    if (!moveRootTo(p.x, p.y + 0.2, p.z)) { bad('player'); return; }
    say('tp ' + it.name);
  }
  function timeScale(v) {
    if (!m.ts) { bad('time'); return; }
    G.callSafe(m.ts, null, [G.f32(v)]);
    say('time ' + v);
  }
  function resetMove() {
    try { applyNoclip(false); } catch (e) {}
    dropPlatforms();
    S.toggles.fly = false;
    S.toggles.noclip = false;
    S.toggles.plat = false;
    S.toggles.glide = false;
    resetSpeed();
    S.jump = 1;
    S.gravMode = 'normal';
    applyGravity(true);
    if (m.ts) G.callSafe(m.ts, null, [G.f32(1)]);
    say('move reset');
    if (S.open) refresh();
  }

  // -------------------------------------------------------------------- ESP
  function readColor(mm) {
    if (m.hasProp && m.colGetName) {
      const nm = jstr('_BaseColor');
      if (nm) {
        const h = G.callSafe(m.hasProp, mm, [nm]);
        if (h && !h.isNull() && !LAST_THREW && G.bool(h)) {
          const br = G.callSafe(m.colGetName, mm, [nm]);
          if (br && !br.isNull() && !LAST_THREW) {
            try {
              return {
                r: br.add(BOX).readFloat(),
                g: br.add(BOX + 4).readFloat(),
                b: br.add(BOX + 8).readFloat(),
                a: br.add(BOX + 12).readFloat()
              };
            } catch (e) {}
          }
        }
      }
    }
    if (!m.colGet) return null;
    const r = G.callSafe(m.colGet, mm, []);
    if (!r || r.isNull() || LAST_THREW) return null;
    try {
      return {
        r: r.add(BOX).readFloat(),
        g: r.add(BOX + 4).readFloat(),
        b: r.add(BOX + 8).readFloat(),
        a: r.add(BOX + 12).readFloat()
      };
    } catch (e) { return null; }
  }
  function writeColor(mm, c) {
    if (!mm || !c) return;
    const cp = SCR.add(240);
    cp.writeFloat(c.r); cp.add(4).writeFloat(c.g); cp.add(8).writeFloat(c.b); cp.add(12).writeFloat(c.a);
    G.callSafe(m.col, mm, [cp]);
    if (m.colName && m.hasProp) {
      const nm = jstr('_BaseColor');
      if (nm) {
        const h = G.callSafe(m.hasProp, mm, [nm]);
        if (h && !h.isNull() && !LAST_THREW && G.bool(h)) {
          G.callSafe(m.colName, mm, [nm, SCR.add(240)]);
        }
      }
    }
  }
  function rendererMaterials(rp) {
    const out = [];
    if (m.mats) {
      const arr = G.callSafe(m.mats, rp, []);
      if (arr && !arr.isNull() && !LAST_THREW) {
        let n = 0;
        try { n = arr.add(ARRLEN).readU32(); } catch (e) { n = 0; }
        for (let i = 0; i < n && i < 8; i++) {
          let mp = null;
          try { mp = arr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { mp = null; }
          if (mp && !mp.isNull()) out.push(mp);
        }
      }
    }
    if (!out.length && m.mat) {
      const mm = G.callSafe(m.mat, rp, []);
      if (mm && !mm.isNull() && !LAST_THREW) out.push(mm);
    }
    return out;
  }
  function espRgb() { const c = ESP_COLS[S.espCol] || ESP_COLS[0]; return { r: c.r, g: c.g, b: c.b, a: 1 }; }
  function espHex() { return (ESP_COLS[S.espCol] || ESP_COLS[0]).hex; }
  function recolorEsp() {
    const c = espRgb();
    for (const entry of Array.from(S.tinted.values())) writeColor(entry.m, c);
    const hx = espHex();
    for (const entry of Array.from(S.tags.values())) tcol(entry.h, hx);
  }
  function tintTarget(it) {
    if (!m.compsInChild || !RN) return;
    let arr = null;
    try { arr = G.callSafe(m.compsInChild, it.p, [G.type(RN)]); } catch (e) { arr = null; }
    if (!arr || arr.isNull() || LAST_THREW) return;
    let n = 0;
    try { n = arr.add(ARRLEN).readU32(); } catch (e) { return; }
    const key = it.p.toString();
    const rends = S.itRends.get(key) || [];
    for (let i = 0; i < n && i < 24; i++) {
      let rp = null;
      try { rp = arr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { rp = null; }
      if (!rp || rp.isNull()) continue;
      const rk = rp.toString();
      if (!renderListHas(rends, rk)) rends.push(rp);
      for (const mp of rendererMaterials(rp)) {
        const mk = mp.toString();
        const want = espRgb();
        if (S.tinted.has(mk)) {
          // The game can rewrite material colors (skin changes, respawn).
          // Put the ESP color back; the saved original stays unchanged.
          const cur = readColor(mp);
          if (cur && (Math.abs(cur.r - want.r) > 0.02 || Math.abs(cur.g - want.g) > 0.02 ||
                      Math.abs(cur.b - want.b) > 0.02 || Math.abs(cur.a - want.a) > 0.02)) {
            writeColor(mp, want);
          }
          continue;
        }
        const orig = readColor(mp);
        if (!orig) continue;
        S.tinted.set(mk, { m: mp, c: orig, r: rk });
        writeColor(mp, want);
      }
    }
    S.itRends.set(key, rends);
  }
  function renderListHas(list, key) {
    for (const r of list) if (r.toString() === key) return true;
    return false;
  }
  function restoreEsp() {
    if (!S.tinted.size) { S.itRends.clear(); return; }
    // Keep every saved color until here, so a target that goes inactive and
    // comes back never has its pink color saved as the original.
    for (const entry of Array.from(S.tinted.entries())) {
      writeColor(entry[1].m, entry[1].c);
      S.tinted.delete(entry[0]);
    }
    S.itRends.clear();
  }
  function applyEsp(list) {
    for (const it of list) tintTarget(it);
  }
  function clearTags() {
    for (const entry of Array.from(S.tags.entries())) kill1(entry[1].h);
    S.tags.clear();
  }
  function applyTags(list) {
    const cam = camT();
    const camP = cam ? posOfT(cam) : null;
    const camF = cam ? fwdOf(cam) : null;
    const alive = new Set();
    let idx = 0;
    for (const it of list) {
      if (idx >= 12) break;
      idx++;
      const key = it.p.toString();
      alive.add(key);
      const p = posOfT(it.t);
      let label = it.name;
      if (camP) {
        const d = Math.hypot(p.x - camP.x, p.y - camP.y, p.z - camP.z);
        if (isFinite(d)) label = it.name + '  ' + Math.round(d) + 'm';
      }
      let tag = S.tags.get(key);
      if (!tag) {
        const h = text(label, 44, espHex(), 4, 1, 0.0045);
        if (!h) continue;
        tag = { h: h, txt: label };
        S.tags.set(key, tag);
      } else if (tag.txt !== label) {
        tag.txt = label;
        G.callSafe(m.tText, tag.h.tm, [jstr(label)]);
      }
      G.callSafe(m.setPos, tag.h.t, [G.vec(p.x, p.y + 1.9, p.z)]);
      if (camF) G.callSafe(m.setFwd, tag.h.t, [G.vec(camF.x, camF.y, camF.z)]);
    }
    for (const entry of Array.from(S.tags.entries())) {
      if (alive.has(entry[0])) continue;
      kill1(entry[1].h);
      S.tags.delete(entry[0]);
    }
  }
  function tickVisuals(now) {
    const esp = !!S.toggles.esp;
    const tags = !!S.toggles.nametags;
    if (!esp && S.tinted.size) restoreEsp();
    if (!tags && S.tags.size) clearTags();
    if (!esp && !tags) return;
    if (now - (S.espAt || 0) < 700) return;
    S.espAt = now;
    const list = targets();
    if (esp) applyEsp(list);
    if (tags) applyTags(list);
  }

  // ------------------------------------------------------------------- UI bits
  function hex(c, a) {
    const h = (c || '#FFFFFF').replace('#', '');
    const r = parseInt(h.slice(0, 2), 16) / 255, g = parseInt(h.slice(2, 4), 16) / 255, b = parseInt(h.slice(4, 6), 16) / 255;
    return { r: r, g: g, b: b, a: a === undefined ? 1 : a };
  }
  function tint(h, c, a) {
    if (!h || !h.r) return;
    const col = hex(c, a);
    const mm = G.callSafe(m.mat, h.r, []);
    if (!mm || mm.isNull() || LAST_THREW) return;
    if (!h.mat) h.mat = mm;
    const cp = SCR.add(240);
    cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(col.a);
    G.callSafe(m.col, mm, [cp]);
  }
  function tcol(h, c) {
    if (!h || !h.tm) return;
    const col = hex(c);
    const cp = SCR.add(240);
    cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(1);
    G.callSafe(m.tCol, h.tm, [cp]);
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
      let ok = false;
      if (m.goCtor) { G.callSafe(m.goCtor, go, []); ok = !LAST_THREW; }
      if (!ok && F.objInit) {
        try { F.objInit(go); ok = true; } catch (e) { ok = false; }
      }
      if (!ok) { G.callSafe(m.destroy, null, [go]); return null; }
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
    for (const n of ['Roboto', 'Noto Sans', 'Droid Sans', 'Arial', 'sans-serif']) {
      const js = jstr(n);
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
    if (!tm || tm.isNull()) { kill1(go); return null; }
    const f = fontFor(size);
    if (f) G.callSafe(m.tFont, tm, [f]);
    G.callSafe(m.tSize, tm, [G.i32(size)]);
    G.callSafe(m.tChar, tm, [G.f32(charSize === undefined ? CHAR_SIZE : charSize)]);
    G.callSafe(m.tAnchor, tm, [G.i32(anchor === undefined ? 3 : anchor)]);
    G.callSafe(m.tAlign, tm, [G.i32(align === undefined ? 0 : align)]);
    const js = jstr(String(str));
    if (js) G.callSafe(m.tText, tm, [js]);
    const h = { o: go.o, t: go.t, tm: tm, r: null };
    tcol(h, c);
    return h;
  }
  function addText(str, size, c, x, y, z, anchor, align) {
    const h = text(str, size, c, anchor, align);
    if (h) place(h, x, y, z === undefined ? 0.004 : z);
    return h;
  }
  function kill1(h) {
    if (!h) return;
    if (h.o) { try { G.callSafe(m.destroy, null, [h.o]); } catch (e) {} }
    if (h.mat) {
      const mm = h.mat;
      h.mat = null;
      try { G.callSafe(m.destroy, null, [mm]); } catch (e) {}
    }
  }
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

  function btn(label, x, y, w, h, act, o) {
    o = o || {};
    const T_ = T();
    const base = o.danger ? T_.danger : T_.card;
    const z = o.z === undefined ? 0.002 : o.z;
    const fs = o.fs || 44;
    const h1 = prim(5, w, h, base, 1, 'gilla_btn');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, z);
    const small = w < 0.055;
    const fg = o.danger ? '#FFFFFF' : T_.ink;
    const tx = addText(label, fs, fg, small ? x : x - w / 2 + 0.008, y, z + 0.002,
                       small ? 4 : 3, small ? 1 : 0);
    const rec = { o: h1.o, t: h1.t, r: h1.r, x: x, y: y, w: w, h: h, act: act, base: base, label: label,
                  kind: 'btn', hot: base, lbl: tx, danger: !!o.danger, fg: fg };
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
    const h1 = prim(5, w, h, T().card, 1, 'gilla_sld');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, 0.002);
    const barW = w - 0.014;
    const f = clamp(val, 0, 1);
    const fw = Math.max(barW * f, 0.004);
    const fill = prim(5, fw, 0.005, T().accent, 1, 'gilla_fill');
    if (fill) place(fill, x - w / 2 + 0.007 + fw / 2, y - 0.007, 0.003);
    const tx = addText(label, 34, T().ink, x - w / 2 + 0.008, y + 0.004, 0.004, 3, 0);
    const rec = { o: h1.o, t: h1.t, r: h1.r, x: x, y: y, w: w, h: h, act: act, base: T().card, label: label,
                  kind: 'sld', hot: T().card, key: key, fill: fill, barW: barW, tx: tx, fmt: fmt };
    S.rows.push(rec);
    return rec;
  }
  function header(title, back) {
    const keep = S.content; S.content = S.panel ? S.panel.t : keep;
    const barY = PH / 2 - 0.021;
    const bar = prim(5, PW, 0.04, T().card, 1, 'gilla_bar');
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
    const def = S.open ? 'RT/A click  |  Start/X close  |  both sticks panic' : 'Start/X open';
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
    const vp = prim(5, PW - 0.028, h, T().bg, 1, 'gilla_vp');
    if (vp) place(vp, 0, centerY, 0.0005);
    S.content = S.panel ? S.panel.t : S.content;
    S.viewTop = centerY + h / 2;
    S.viewBot = centerY - h / 2;
  }
  function arrows() {
    const keep = S.content;
    S.content = S.panel ? S.panel.t : keep;
    const x = PW / 2 - 0.013;
    const upOk = S.scroll > 0, dnOk = S.scroll < S.maxScroll;
    const u = btn('^', x, S.viewTop - 0.013, 0.022, 0.026, () => { S.scroll = clamp(S.scroll - STEP, 0, S.maxScroll); refresh(); }, { fs: 34 });
    const d = btn('v', x, S.viewBot + 0.013, 0.022, 0.026, () => { S.scroll = clamp(S.scroll + STEP, 0, S.maxScroll); refresh(); }, { fs: 34 });
    if (u) {
      u.base = upOk ? T().accent : T().line; u.hot = u.base;
      tint(u, u.base, 1);
      if (u.lbl) { u.fg = upOk ? T().bg : T().dim; tcol(u.lbl, u.fg); }
    }
    if (d) {
      d.base = dnOk ? T().accent : T().line; d.hot = d.base;
      tint(d, d.base, 1);
      if (d.lbl) { d.fg = dnOk ? T().bg : T().dim; tcol(d.lbl, d.fg); }
    }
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
    ['move', 'MOVE', 'fly / jump / gravity'], ['esp', 'ESP', 'tint + nametags'],
    ['players', 'PLAYERS', 'tp to a target'], ['world', 'WORLD', 'time + checkpoint'],
    ['owner', 'OWNER', 'room + menu'],
    ['set', 'SETTINGS', 'look + input'], ['diag', 'DIAG', 'hooks + panic']
  ];
  function pHome() {
    header('GILLA', false);
    const cw = (PW - 0.03) / 2;
    CATS.forEach(([id, lb, sb], i) => {
      const x = -PW / 2 + 0.014 + (i % 2) * (cw + 0.006) + cw / 2;
      const y = 0.062 - Math.floor(i / 2) * 0.052;
      const b = btn(lb, x, y, cw, 0.044, () => go(id));
      if (b) addText(sb, 28, T().dim, x - cw / 2 + 0.007, y - 0.011, 0.004, 3, 0);
    });
  }
  function pMove() {
    header('MOVE', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { t: 'tog', label: 'FLY [HOLD GRIP]', id: 'fly' },
      { t: 'sld', label: 'SPEED x' + S.speed.toFixed(1), key: 'speed', val: (S.speed - 1) / 3,
        act: (f) => { S.speed = 1 + f * 3; }, fmt: (f) => 'SPEED x' + (1 + f * 3).toFixed(1) },
      { t: 'sld', label: 'JUMP x' + S.jump.toFixed(1), key: 'jump', val: (S.jump - 1) / 3,
        act: (f) => { S.jump = 1 + f * 3; }, fmt: (f) => 'JUMP x' + (1 + f * 3).toFixed(1) },
      { t: 'tog', label: 'NOCLIP', id: 'noclip', act: (on) => {
        if (on && !applyNoclip(true)) { S.toggles.noclip = false; bad('noclip'); }
        else if (!on) applyNoclip(false);
      } },
      { t: 'tog', label: 'PLATFORM', id: 'plat', act: (on) => { if (!on) dropPlatforms(); } },
      { t: 'tog', label: 'GLIDE (SLOW FALL)', id: 'glide' },
      { label: 'JUMP', act: () => jump() },
      { label: 'DASH', act: () => dash() },
      { label: 'GRAVITY: ' + S.gravMode.toUpperCase(), act: () => cycleGravity() },
      { label: 'SET CHECKPOINT', act: () => setCheckpoint() },
      { label: 'GO TO CHECKPOINT', act: () => goCheckpoint() },
      { label: 'RESET MOVE', act: () => resetMove() }
    ]);
    arrows();
  }
  function pEsp() {
    header('ESP', true);
    viewport(-0.005, VIEW_H);
    const n = targets().length;
    drawRows([
      { t: 'tog', label: 'ESP TINT', id: 'esp', act: (on) => { if (on) S.espAt = 0; else restoreEsp(); } },
      { t: 'tog', label: 'NAMETAGS', id: 'nametags', act: (on) => { if (on) S.espAt = 0; else clearTags(); } },
      { label: 'ESP COLOR: ' + (ESP_COLS[S.espCol] || ESP_COLS[0]).name, act: () => {
        S.espCol = (S.espCol + 1) % ESP_COLS.length;
        recolorEsp();
        say('color ' + (ESP_COLS[S.espCol] || ESP_COLS[0]).name.toLowerCase());
        refresh();
      } },
      { label: 'TARGETS: ' + n, act: () => { const c = targets(true).length; say('targets ' + c); refresh(); } },
      { label: 'RESCAN CLASSES', act: () => { refreshImages(); S.tgtAt = 0; S.sel = ''; const c = candidates().length; say('classes ' + c); refresh(); } },
      { label: 'DUMP CLASSES', act: () => dumpClasses() }
    ]);
    arrows();
  }
  function pPlayers() {
    header('PLAYERS', true);
    const rootT = ensureRoot();
    const rp = rootT ? posOfT(rootT) : null;
    const ps = targets().slice();
    if (rp) {
      for (const it of ps) {
        const p = posOfT(it.t);
        const d = Math.hypot(p.x - rp.x, p.y - rp.y, p.z - rp.z);
        it.dist = isFinite(d) ? d : -1;
      }
      ps.sort((a, b) => a.dist - b.dist);
    }
    const rows = [];
    ps.slice(0, 24).forEach((it) => rows.push({
      label: (S.sel === it.p.toString() ? '> ' : '') + it.name + ' [' + it.cn + ']' + (it.dist >= 0 ? ' ' + Math.round(it.dist) + 'm' : ''),
      act: () => { S.sel = it.p.toString(); say('target ' + it.name); refresh(); }
    }));
    if (!ps.length) rows.push({ label: 'no targets found', act: () => {} });
    rows.push({ label: 'TP TO SELECTED', act: () => tpSelected() });
    rows.push({ label: 'TP TO NEAREST', act: () => {
      const it = ps[0];
      if (!it) { bad('target'); return; }
      const p = posOfT(it.t);
      if (!moveRootTo(p.x, p.y + 0.2, p.z)) { bad('player'); return; }
      say('tp ' + it.name);
    } });
    rows.push({ label: 'INFO: ' + (selected() ? selected().cn : 'none'), act: () => {
      const t = selected();
      if (!t) { bad('target'); return; }
      send('[gilla] target ' + t.name + ' class=' + t.cn + ' ptr=' + t.p);
      say('logged');
    } });
    viewport(-0.005, VIEW_H);
    drawRows(rows);
    arrows();
  }
  function pWorld() {
    header('WORLD', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'TIME SLOW 0.3', act: () => timeScale(0.3) },
      { label: 'TIME FAST 2.0', act: () => timeScale(2.0) },
      { label: 'TIME NORMAL 1.0', act: () => timeScale(1.0) },
      { label: 'SET CHECKPOINT', act: () => setCheckpoint() },
      { label: 'GO TO CHECKPOINT', act: () => goCheckpoint() },
      { label: 'CLEAR PLATFORMS', act: () => { dropPlatforms(); say('platforms cleared'); } },
      { label: 'PANIC', act: () => panic(), danger: true }
    ]);
    arrows();
  }
  function pSet() {
    header('SETTINGS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'THEME: ' + (S.theme === 'dark' ? 'DARK' : 'LIGHT'), act: () => { S.theme = S.theme === 'dark' ? 'light' : 'dark'; refresh(); } },
      { label: 'PANEL SMALL', act: () => { setPanelScale(1); } },
      { label: 'PANEL LARGE', act: () => { setPanelScale(1.4); } },
      { label: 'RECENTER PANEL', act: () => { if (placePanel()) say('recentered'); else bad('camera'); refresh(); } },
      { label: 'INPUT: ' + BSRC, act: () => say('input ' + BSRC) },
      { label: 'RESCAN CLASSES', act: () => { refreshImages(); say('classes ' + candidates().length); refresh(); } },
      { label: 'PANIC', act: () => panic(), danger: true },
      { label: 'UNLOAD', act: () => globalThis.__GILLAMENU.dispose(), danger: true }
    ]);
    arrows();
  }
  function dumpClasses() {
    const cs = candidates();
    const t = targets(true).length;
    send('[gilla:hook] classes=' + cs.length + ' input=' + BSRC + ' root=' + !!ensureRoot() + ' rb=' + !!playerRb() + ' targets=' + t);
    for (const c of cs.slice(0, 20)) {
      send('[gilla:class] ' + c.name + ' ns=' + (c.ns || '-') + ' score=' + c.score);
    }
    say('dumped ' + cs.length);
  }
  function pOwner() {
    header('OWNER', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { t: 'tog', label: 'OWNER MENU', id: 'ownmenu', act: (on) => ownerMenuToggle(on) },
      { t: 'tog', label: 'OWNER ROOM', id: 'ownroom', act: (on) => ownerRoomToggle(on) },
      { label: 'OPEN OWNER MENU', act: () => { ownerMenuToggle(true); refresh(); } },
      { label: 'REFRESH OWNER ROOM', act: () => { ownerRoomToggle(true); refresh(); } },
      { label: 'ADD COINS', act: () => { grantDev('AddCoins', 'coins'); refresh(); } },
      { label: 'ADD BOLTS', act: () => { grantDev('AddBolts', 'bolts'); refresh(); } },
      { t: 'tog', label: 'FREE SHOP', id: 'freeshop', act: (on) => freeShopToggle(on) },
      { label: 'RESTORE OWNER+PREFS', act: () => { const pn = resetOwner(); say('owner reset' + (pn ? ' p' + pn : '')); refresh(); } },
      { label: 'DUMP HOOKS', act: () => dumpHooks() },
      { label: 'COPY LAST HOOKS', act: () => copyLastHooks() },
      { label: 'PANIC', act: () => panic(), danger: true }
    ]);
    arrows();
  }
  function pDiag() {
    header('DIAG', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'DUMP HOOKS', act: () => dumpHooks() },
      { label: 'COPY LAST HOOKS', act: () => copyLastHooks() },
      { label: 'DUMP CLASSES', act: () => dumpClasses() },
      { label: 'DUMP TARGETS', act: () => {
        const list = targets(true);
        send('[gilla] targets=' + list.length);
        for (const it of list.slice(0, 12)) send('[gilla:target] ' + it.name + ' class=' + it.cn);
        say('targets ' + list.length);
      } },
      { label: 'REPORT STATUS', act: () => {
        const cs = candidates();
        send('[gilla] status input=' + BSRC + ' classes=' + cs.length + ' root=' + !!ensureRoot() + ' rb=' + !!playerRb() + ' targets=' + targets(true).length + ' esp=' + (S.tinted.size) + ' tags=' + S.tags.size + ' noclip=' + S.noclipCols.length);
        say('reported');
      } },
      { label: 'RESCAN CLASSES', act: () => { refreshImages(); S.tgtAt = 0; const c = candidates().length; say('classes ' + c); refresh(); } },
      { label: 'PANIC', act: () => panic(), danger: true },
      { label: 'UNLOAD', act: () => globalThis.__GILLAMENU.dispose(), danger: true }
    ]);
    arrows();
  }
  const PAGES = { home: pHome, move: pMove, esp: pEsp, players: pPlayers, world: pWorld, owner: pOwner, set: pSet, diag: pDiag };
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
  function setPanelScale(v) {
    S.panelScale = v;
    if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(v, v, v)]);
    say('panel ' + v);
  }

  // --------------------------------------------------------------------- pick
  function pickFrom(src) {
    const o = posOfT(src), f = fwdOf(src);
    const pt = S.panel.t;
    const p = posOfT(pt), n = fwdOf(pt);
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
    const o = posOfT(c), f = fwdOf(c);
    G.callSafe(m.setPos, S.panel.t, [G.vec(o.x + f.x * 0.42, o.y + f.y * 0.42, o.z + f.z * 0.42)]);
    if (LAST_THREW) return false;
    G.callSafe(m.setFwd, S.panel.t, [G.vec(f.x, f.y, f.z)]);
    return !LAST_THREW;
  }

  // -------------------------------------------------------------------- panic
  function panic() {
    try { applyNoclip(false); } catch (e) {}
    try { dropPlatforms(); } catch (e) {}
    try { if (m.ts) G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    S.toggles = {};
    S.gravMode = 'normal';
    try { applyGravity(true); } catch (e) {}
    try { restoreEsp(); } catch (e) {}
    try { clearTags(); } catch (e) {}
    try { resetOwner(); } catch (e) {}
    try { resetSpeed(); } catch (e) {}
    S.jump = 1;
    S.sel = ''; S.checkpoint = null; S.noclipKey = ''; S.noclipCols = []; S.platAt = 0; S.tgtAt = 0;
    say('panic');
    if (S.open) refresh();
  }

  // --------------------------------------------------------------------- tick
  function reportErr(e) {
    const now = Date.now();
    if (now - (S.errAt || 0) > 4000) { S.errAt = now; send('[gilla] error: ' + e); }
  }
  function tickMenu() {
    const now = Date.now();
    const menu = held('menu');
    if (menu && !S.keys.menu) {
      S.open = !S.open;
      S.scroll = 0;
      S.clickAt = 0;
      if (S.open) {
        if (!ensurePanel()) {
          S.open = false;
          S.hold = false; S.dragKey = null;
          say('panel not ready');
        } else {
          S.hold = true; S.dragKey = null; S.tgtAt = 0;
          S.page = 'home';
          setActive(S.panel, true);
          placePanel();
          render();
        }
      } else {
        S.hold = false; S.dragKey = null;
        clearTracked();
        setActive(S.panel, false);
      }
    }
    S.keys.menu = menu;

    if (S.open) {
      const p = pick();
      if (p.i !== S.hover) { S.hover = p.i; hoverPaint(); }
      const click = held('rt') || held('a');
      if (click && !S.hold && p.i >= 0) {
        const row = S.rows[p.i];
        if (row) {
          if (row.kind === 'sld') S.dragKey = row.key;
          else if (now - S.clickAt > CLICK_MS) {
            S.clickAt = now;
            if (row.act) { try { row.act(); } catch (e) { reportErr(e); } }
            if (S.dead) return;
          }
        }
      }
      if (click && S.dragKey && !isNaN(p.lx)) {
        let row = null;
        for (const r of S.rows) if (r.kind === 'sld' && r.key === S.dragKey) { row = r; break; }
        if (row) {
          const frac = clamp((p.lx - (row.x - row.w / 2)) / row.w, 0, 1);
          const fw = Math.max(row.barW * frac, 0.004);
          if (row.fill) {
            G.callSafe(m.scale, row.fill.t, [G.vec(fw, 0.005, 1)]);
            G.callSafe(m.setLpos, row.fill.t, [G.vec(row.x - row.w / 2 + 0.007 + fw / 2, row.y - 0.007, -0.003)]);
          }
          if (row.act) { try { row.act(frac); } catch (e) { reportErr(e); } }
          if (row.tx && row.tx.tm && row.fmt) G.callSafe(m.tText, row.tx.tm, [jstr(row.fmt(frac))]);
        }
      }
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
      if (!ls || !rs) S.keys.panic = false;
    }
  }
  function tickMods() {
    const now = Date.now();
    if (S.toggles.fly && !S.open) {
      const root = ensureRoot();
      if (root && held('rg')) {
        const cam = camT();
        if (cam) {
          const dt = deltaTime();
          const f = fwdOf(cam), p = posOfT(root);
          const sp = FLY_SPEED * (1 + (S.speed - 1) * 0.5) * dt;
          G.callSafe(m.setPos, root, [G.vec(p.x + f.x * sp, p.y + f.y * sp, p.z + f.z * sp)]);
          const rb = playerRb();
          if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
        }
      }
    }
    if (S.gravMode !== 'normal' || (S.gravApplied && S.gravApplied !== 'normal')) applyGravity(false);
    tickNoclip();
    try { tickOwner(now); } catch (e) { reportErr(e); }
    if (S.toggles.glide) tickGlide();
    if (S.speed > 1.001 || S.speedApplied > 1.001) tickSpeed();
    if (S.toggles.plat) platformTick(now);
  }
  function tick() {
    if (S.dead) return;
    try { tickMenu(); } catch (e) { reportErr(e); }
    if (S.dead) return;
    try { tickMods(); } catch (e) { reportErr(e); }
    if (S.dead) return;
    try { tickVisuals(Date.now()); } catch (e) { reportErr(e); }
  }

  // --------------------------------------------------------------------- boot
  function dispose() {
    if (S.dead) return;
    S.dead = true;
    try { clearInterval(S.tick); } catch (e) {}
    try { panic(); } catch (e) {}
    try { clearTracked(); } catch (e) {}
    try { if (S.bg) kill1(S.bg); } catch (e) {}
    try { if (S.panel) kill1(S.panel); } catch (e) {}
    S.panel = null; S.bg = null; S.content = null; S.footTx = null;
    globalThis.__GILLAMENU = null;
    send('[gilla] unloaded');
  }

  function ensurePanel() {
    if (S.panel && S.bg) return true;
    try {
      if (!S.panel) S.panel = empty('gilla_root');
      if (!S.panel) return false;
      S.bg = prim(5, PW, PH, T().bg, 0.97, 'gilla_bg');
      if (!S.bg) { kill1(S.panel); S.panel = null; return false; }
      G.callSafe(m.setParent, S.bg.t, [S.panel.t, G.b8(false)]);
      G.callSafe(m.setLpos, S.bg.t, [G.vec(0, 0, 0)]);
      setActive(S.panel, false);
      return true;
    } catch (e) { return false; }
  }

  globalThis.__GILLAMENU = { dispose: dispose, panic: panic, state: S, dump: dumpClasses, hooks: dumpHooks, targets: () => targets(true) };
  S.tick = setInterval(tick, 33);
  let cs0 = [];
  try { cs0 = candidates(); } catch (e) {}
  send('[gilla] GILLA ' + VERSION + ' up, input ' + BSRC + ' classes=' + cs0.length + ' ownerHooks=' + (kcls('GillaOwnerTools') ? 'yes' : 'no'));
  }

  boot();
})();
