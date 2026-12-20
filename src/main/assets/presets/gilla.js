// ============================================================================
//  GOLDEN CLIENT v3.0  —  gilla.js
//  WVR mod menu port for GILLA (Play Gilla, Meta Quest).
//  The panel uses the Golden Eyes app look: top bar, cards and bottom nav.
//  Uses confirmed Gilla hooks from the decrypted APK metadata. Runtime class
//  scan stays as a fallback for older or changed builds.
//  World panel: point at a card and press RT / A. Both sticks panic.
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
  if (globalThis.__GILLAMENU) { try { globalThis.__GILLAMENU.dispose(); } catch (e) {} }

  const PW = 0.58, PH = 0.46, ROW_H = 0.042, ROW_GAP = 0.004;
  const ROWS = 6;
  const STEP = ROW_H + ROW_GAP, CLICK_MS = 130, VERSION = 'v3.0';
  const ESP_COLS = [
    { name: 'PINK', hex: '#FF1AD9', r: 1, g: 0.1, b: 0.85 },
    { name: 'CYAN', hex: '#00F0FF', r: 0, g: 0.94, b: 1 },
    { name: 'LIME', hex: '#7CFF00', r: 0.49, g: 1, b: 0 },
    { name: 'GOLD', hex: '#FFD400', r: 1, g: 0.83, b: 0 }
  ];
  const CHAR_SIZE = 0.0028, LIST_W = PW - 0.060;
  const PTR64 = Process.pointerSize === 8;
  const BOX = PTR64 ? 0x10 : 0x8;
  const STRLEN = PTR64 ? 0x10 : 0x8, STRCH = STRLEN + 4;
  const ARRLEN = PTR64 ? 0x18 : 0xc, ARR0 = PTR64 ? 0x20 : 0x10;
  const GRAV = {
    normal: { x: 0, y: -9.81, z: 0 },
    low: { x: 0, y: -2.5, z: 0 },
    zero: { x: 0, y: 0, z: 0 }
  };
  const LEGACY = { menu: 357, a: 350, b: 351, lg: 354, rg: 355, lstick: 358, rstick: 359 };

  // Golden Eyes app look: same colours as Theme.kt.
  const APP_DARK = { bg: '#0B0B0C', panel: '#15151A', line: '#26262C', hot: '#23232B',
                     ink: '#F4EFE4', muted: '#8B8678', bad: '#C1553F', good: '#5FA36F' };
  const APP_LIGHT = { bg: '#F7F3EA', panel: '#FFFDF7', line: '#E2D9C6', hot: '#EFE8D9',
                      ink: '#1A1712', muted: '#6E6759', bad: '#A8452F', good: '#3F7D4E' };
  const ACCENTS = [
    { name: 'GOLD', dark: '#E8B44A', light: '#A9791F' },
    { name: 'ICE', dark: '#5CC8FF', light: '#0D6EA8' },
    { name: 'JADE', dark: '#78D98A', light: '#2B7A3D' },
    { name: 'ROSE', dark: '#F58BA6', light: '#AD2A50' },
    { name: 'VIOLET', dark: '#B79CFF', light: '#5B3BB5' }
  ];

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
    fSSet: nf('il2cpp_field_static_set_value', 'void', ['pointer', 'pointer']),
    oClass: nf('il2cpp_object_get_class', 'pointer', ['pointer'])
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
  G.quat = (x, y, z, w) => { const p = slot(); p.writeFloat(x || 0); p.add(4).writeFloat(y || 0); p.add(8).writeFloat(z || 0); p.add(12).writeFloat(w === undefined ? 1 : w); return p; };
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
  G.col = (r, g, b, a) => { const p = slot(); p.writeFloat(r); p.add(4).writeFloat(g); p.add(8).writeFloat(b); p.add(12).writeFloat(a === undefined ? 1 : a); return p; };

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
  function paramTypeName(mm, i) {
    try {
      const p = F.mParam ? F.mParam(mm, i) : null;
      if (!p || p.isNull() || !F.tName) return '';
      const sp = F.tName(p);
      return sp && !sp.isNull() ? (sp.readUtf8String() || '') : '';
    } catch (e) { return ''; }
  }
  function objClassName(o) {
    try {
      if (!o || !F.oClass || !F.kName) return '';
      const k = F.oClass(o);
      if (!k || k.isNull()) return '';
      const sp = F.kName(k);
      return sp && !sp.isNull() ? (sp.readUtf8String() || '') : '';
    } catch (e) { return ''; }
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
              cls('Oculus.VR', 'OVRInput') || cls('Meta', 'OVRInput'),
        LIGHT = cls('UnityEngine', 'Light'), RS = cls('UnityEngine', 'RenderSettings');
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
    lscale: G.meth(TR, 'get_localScale', 0),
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
  m.rotate3 = scanMethod(TR, 'Rotate', 3, (mm) => paramType(mm, 0) === 0x0c && paramType(mm, 1) === 0x0c && paramType(mm, 2) === 0x0c);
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

  // -------------------------------------------------------------------- state
  const S = {
    open: false, page: 'home', theme: 'dark', accent: 0, tsize: 0, dead: false,
    scroll: 0, maxScroll: 0, viewTop: 0, viewBot: 0, rows: [], tracked: [],
    content: null, panel: null, bg: null, hover: -1, clickAt: 0, hold: false, dragKey: null,
    toggles: { antioom: true }, status: '', statusAt: 0, keys: {}, errAt: 0,
    root: null, rootAt: 0, rootRb: null, rootRbAt: 0,
    speed: 1, flySpeed: 11, armReach: 2.5, speedKey: '', speedOut: null, speedApplied: 1,
    gravMode: 'normal', gravApplied: '', gravAt: 0,
    noclipKey: '', noclipCols: [], platAt: 0, plats: [],
    tgts: [], tgtAt: 0, espAt: 0, espCol: 0, tinted: new Map(), itRends: new Map(), tags: new Map(),
    checkpoint: null, panelScale: 1, aimPitch: 0, aimYaw: 0, itemSel: 0, propSel: -1,
    lastHooks: '', lastHooksAt: 0,
    portal: null, supermode: false,
    hands: null, handsKey: '', handsAt: 0, armSync: {}, armOn: false, armKey: '', armAt: 0, armWarned: false,
    apeBase: null,
    antiPos: null, antiAt: 0,
    rsBase: null, rsM: null, lightOn: false, lightAt: 0,
    lampSaved: new Map(), lampAt: 0, lightFindAt: 0,
    frozen: new Map(), freezeAt: 0,
    orbitAt: 0, spinAt: 0,
    lines: { mon: [], rig: [], ore: [], sonar: [] }, linesAt: {}, pillars: [], pillarsAt: 0,
    fxAt: 0, oreAt: 0, orePts: [], sonarNext: 0, sonarUntil: 0,
    dynField: null, dynSaved: new Map(), dynAt: 0,
    oneHitFd: null, oneHitAt: 0, oneHitSave: new Map(), grabSave: new Map(),
    pvpSave: null, voiceSave: null, spawned: [], gunHold: null, swimAt: 0, sjSave: null,
    punchWas: undefined, freecam: false, reAt: 0,
    scrollAt: 0, statusTickAt: 0,
    statusTop: null, statusShown: '', statusCol: ''
  };
  const T = () => {
    const base = S.theme === 'light' ? APP_LIGHT : APP_DARK;
    const a = ACCENTS[S.accent] || ACCENTS[0];
    return {
      bg: base.bg, panel: base.panel, line: base.line, hot: base.hot,
      ink: base.ink, muted: base.muted, bad: base.bad, good: base.good,
      accent: S.theme === 'light' ? a.light : a.dark,
      card: base.panel, dim: base.muted, danger: base.bad
    };
  };
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

  function say(msg) {
    S.status = String(msg).slice(0, 72);
    S.statusAt = Date.now();
    if (S.open) { try { topStatusNow(); } catch (e) {} }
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
  const FS = { was: undefined, god: undefined };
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
    if (DOOR_F) return DOOR_F;
    if (!k || !F.fFrom) return null;
    const modF = fieldDesc(k, 'moderatorsOnly');
    if (!modF || !modF.off) return null;
    if (modF.tn && !/Boolean$/i.test(modF.tn)) return null;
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
      if (/^(max|min|maximum|minimum|price|cost|bonus|mult|multiplier|rate|spent|earned|lifetime|daily|last|owed|free|limit|cap|tier|level|xp|text|shown|icon|per|pct|percent|claimed|purchased|bought|fee|tax|goal|target|required|needed|best|record|total|starting|initial|current|balance|base|default|highest|lowest|debt|pending|anim\w*|popup|toast|sprite|ui|hud|label|format|display|visible|enabled|active|bank|purse|pack|bundle|offer|sale|deal|sound|vfx|sfx)$/.test(ws[i])) return false;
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
  function grantDev(method, label, amount) {
    const kd = kcls('GillaDevTools');
    const mm = kd ? G.meth(kd, method, 1) : null;
    if (!mm) { say(label + ' hook missing'); return false; }
    const amt = (Number(amount) > 0) ? Math.trunc(Number(amount)) : 1000000000;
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
    const kdR = kcls('GillaDevTools');
    if (FS.was !== undefined) ssetBool(kdR, 'FreeShop', !!FS.was);
    FS.was = undefined;
    if (FS.god !== undefined) ssetBool(kdR, 'GodMode', !!FS.god);
    FS.god = undefined;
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
    if (LAST_THREW) return false;
    S.gravApplied = S.gravMode;
    S.gravAt = now;
    return true;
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
    if (!S.toggles.glide || S.open || S.toggles.jetpack || S.toggles.fly6 || S.toggles.noclip) return;
    const rb = playerRb();
    if (!rb || !m.getVel || !m.vel) return;
    const rv = G.callSafe(m.getVel, rb, []);
    if (!rv || rv.isNull() || LAST_THREW) return;
    const v = G.v3(rv);
    if (v.y >= -1.6) return;
    G.callSafe(m.vel, rb, [G.vec(v.x, -1.6, v.z)]);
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
  function timeScale(v) {
    if (!m.ts) { bad('time'); return; }
    G.callSafe(m.ts, null, [G.f32(v)]);
    say('time ' + v);
  }
  function resetMove() {
    try { applyNoclip(false); } catch (e) {}
    dropPlatforms();
    try { restoreArmStretch(); } catch (e) {}
    S.toggles.fly6 = false;
    S.toggles.jetpack = false;
    S.toggles.grapple = false;
    S.toggles.portals = false;
    S.toggles.noclip = false;
    S.toggles.plat = false;
    S.toggles.glide = false;
    S.toggles.speedboost = false;
    S.toggles.mega = false;
    S.toggles.superjump = false;
    S.toggles.gravlow = false;
    S.toggles.gravzero = false;
    S.toggles.longarms = false;
    S.portal = null;
    resetSpeed();
    try { restoreSuperJump(); } catch (e) {}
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

  // --------------------------------------------------- Golden Client features
  const MCACHE = new Map();
  function classMethodList(k) {
    if (!k) return [];
    const key = k.toString();
    if (MCACHE.has(key)) return MCACHE.get(key);
    const out = [];
    if (F.meths && F.mName) {
      const it = Memory.alloc(Process.pointerSize);
      it.writePointer(ptr(0));
      for (let i = 0; i < 600; i++) {
        let mm = null;
        try { mm = F.meths(k, it); } catch (e) { break; }
        if (!mm || mm.isNull()) break;
        let nm = '';
        try { const np = F.mName(mm); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
        if (!nm || nm === '.ctor' || nm === '.cctor') continue;
        let argc = 0;
        try { argc = F.mPar ? (F.mPar(mm) >>> 0) : 0; } catch (e) { argc = 0; }
        const pts = [];
        for (let j = 0; j < argc && j < 8; j++) pts.push(paramType(mm, j));
        out.push({ mm: mm, name: nm, argc: argc, pts: pts });
      }
    }
    MCACHE.set(key, out);
    return out;
  }
  function callNamed(k, obj, name, defBool) {
    const list = classMethodList(k);
    for (let i = 0; i < list.length; i++) {
      const c = list[i];
      if (c.name !== name) continue;
      let args = null;
      if (c.argc === 0) args = [];
      else if (c.argc <= 4) {
        args = [];
        let ok = true;
        for (let j = 0; j < c.argc; j++) {
          const t = c.pts[j];
          if (t === 0x02) args.push(G.b8(defBool === undefined ? true : defBool));
          else if ((t >= 0x03 && t <= 0x0d) || t === 0x55) args.push(G.i32(0));
          else { ok = false; break; }
        }
        if (!ok) continue;
      } else continue;
      const r = G.callSafe(c.mm, obj || ptr(0), args);
      if (!LAST_THREW) return { ok: true, r: r, argc: c.argc };
    }
    return { ok: false };
  }
  function nameOfTf(t) {
    try {
      if (!t) return '';
      const go = G.callSafe(m.go, t, []);
      if (go && !go.isNull() && !LAST_THREW && m.name) {
        const sp = G.callSafe(m.name, go, []);
        const s = il2Str(sp, 48);
        if (s) return s;
      }
    } catch (e) {}
    return '';
  }
  function camRig() {
    const c = camT();
    if (!c) return null;
    let cur = c;
    for (let i = 0; i < 24; i++) {
      const p = G.callSafe(m.parent, cur, []);
      if (!p || p.isNull() || LAST_THREW) break;
      let kids = 0;
      if (m.childCount) {
        const cc = G.callSafe(m.childCount, p, []);
        if (cc && !cc.isNull() && !LAST_THREW) kids = G.int(cc);
      }
      if (kids > 64) return cur;
      cur = p;
    }
    return cur;
  }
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
  function scanHands(base) {
    let bestR = null, bestL = null, scR = 0, scL = 0;
    if (!base || !m.childCount || !m.child) return { r: null, l: null };
    const queue = [{ t: base, d: 0 }];
    const seen = new Set();
    let nodes = 0;
    while (queue.length && nodes < 160) {
      const cur = queue.shift(); nodes++;
      const t = cur.t;
      const key = t.toString();
      if (seen.has(key)) continue;
      seen.add(key);
      const nm = nameOfTf(t);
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
      if (cur.d < 6) {
        const cn = G.callSafe(m.childCount, t, []);
        let n = 0;
        if (cn && !cn.isNull() && !LAST_THREW) n = G.int(cn);
        for (let i = 0; i < n && i < 24; i++) {
          const ch = G.callSafe(m.child, t, [G.i32(i)]);
          if (ch && !ch.isNull() && !LAST_THREW) queue.push({ t: ch, d: cur.d + 1 });
        }
      }
    }
    return { r: bestR, l: bestL };
  }
  function findHands(force) {
    const now = Date.now();
    const base = ensureRoot();
    const rk = base ? base.toString() : '';
    if (!force && S.hands && S.handsKey === rk && now - (S.handsAt || 0) < 2500) return S.hands;
    S.handsAt = now;
    S.handsKey = rk;
    const hs = scanHands(base);
    if (!hs.r || !hs.l) {
      const rig = camRig();
      if (rig && (!base || rig.toString() !== rk)) {
        const hs2 = scanHands(rig);
        if (!hs.r && hs2.r) hs.r = hs2.r;
        if (!hs.l && hs2.l) hs.l = hs2.l;
      }
    }
    S.hands = hs;
    return hs;
  }
  function restoreArmStretch() {
    const keys = Object.keys(S.armSync);
    for (let i = 0; i < keys.length; i++) {
      const rec = S.armSync[keys[i]];
      if (!rec || !rec.t || !rec.orig) continue;
      try {
        const cur = posOfT(rec.t);
        const near = Math.abs(cur.x - rec.lx) < 0.002 && Math.abs(cur.y - rec.ly) < 0.002 && Math.abs(cur.z - rec.lz) < 0.002;
        if (near) G.callSafe(m.setPos, rec.t, [G.vec(rec.orig.x, rec.orig.y, rec.orig.z)]);
      } catch (e) {}
    }
    S.armSync = {};
    S.armKey = '';
    S.armOn = false;
  }
  function tickLongArms(now) {
    if (!S.toggles.longarms) {
      if (S.armOn || S.armKey) restoreArmStretch();
      return;
    }
    if (S.open) return;
    if (now - (S.armAt || 0) < 33) return;
    S.armAt = now;
    const reach = clamp(Number(S.armReach) || 2.5, 1.2, 6);
    const cam = camT();
    if (!cam) return;
    const head = posOfT(cam);
    if (!isFinite(head.x) || !isFinite(head.y) || !isFinite(head.z)) return;
    const hs = findHands();
    const hk = (hs.l ? hs.l.toString() : '') + '|' + (hs.r ? hs.r.toString() : '');
    if (S.armKey !== hk) {
      if (S.armKey) restoreArmStretch();
      S.armKey = hk;
    }
    const list = [hs.l, hs.r];
    let moved = 0;
    for (let i = 0; i < 2; i++) {
      const tr = list[i];
      if (!tr) continue;
      const cur = posOfT(tr);
      const key = tr.toString();
      let rec = S.armSync[key];
      let rel = null;
      if (rec && Math.abs(cur.x - rec.lx) < 0.0015 && Math.abs(cur.y - rec.ly) < 0.0015 && Math.abs(cur.z - rec.lz) < 0.0015) {
        rel = rec.rel;
      } else {
        rel = { x: cur.x - head.x, y: cur.y - head.y, z: cur.z - head.z };
        if (!rec) {
          rec = { t: tr, orig: { x: cur.x, y: cur.y, z: cur.z }, rel: rel, lx: 0, ly: 0, lz: 0 };
          S.armSync[key] = rec;
        }
        rec.rel = rel;
      }
      const tx = head.x + rel.x * reach, ty = head.y + rel.y * reach, tz = head.z + rel.z * reach;
      G.callSafe(m.setPos, tr, [G.vec(tx, ty, tz)]);
      if (!LAST_THREW) { rec.lx = tx; rec.ly = ty; rec.lz = tz; moved++; }
    }
    S.armOn = moved > 0;
    if (!S.armOn && !S.armWarned && hk === '|') {
      S.armWarned = true;
      say('long arms: hands not found');
    }
  }
  function monsterList() {
    const out = [];
    const seenO = new Set(), seenT = new Set();
    const root = ensureRoot();
    const names = ['MonsterPlayer', 'MonsterAvatar'];
    for (let ni = 0; ni < names.length; ni++) {
      const k = kcls(names[ni]);
      if (!k) continue;
      const lm = G.meth(k, 'get_Local', 0);
      let local = null;
      if (lm) { const lr = G.callSafe(lm, null, []); if (lr && !lr.isNull() && !LAST_THREW) local = lr; }
      const list = instancesOf(k);
      for (let i = 0; i < list.length; i++) {
        const o = list[i];
        const ok = o.toString();
        if (seenO.has(ok)) continue;
        if (local && local.equals(o)) continue;
        const t = tfAny(o);
        if (!t) continue;
        const tk = t.toString();
        if (seenT.has(tk)) continue;
        if (root && (isUnder(t, root) || isUnder(root, t))) continue;
        let dup = false;
        for (let j = 0; j < out.length; j++) {
          if (isUnder(t, out[j].t) || isUnder(out[j].t, t)) { dup = true; break; }
        }
        if (dup) continue;
        seenO.add(ok); seenT.add(tk);
        out.push({ o: o, t: t, k: k, cn: names[ni] });
        if (out.length >= 40) return out;
      }
    }
    return out;
  }
  function monsterPoints() {
    const out = [];
    const list = monsterList();
    for (let i = 0; i < list.length; i++) {
      const p = posOfT(list[i].t);
      if (isFinite(p.x) && isFinite(p.y) && isFinite(p.z)) out.push({ x: p.x, y: p.y + 0.6, z: p.z });
    }
    return out;
  }
  function rigList() {
    const out = [];
    const list = targets();
    for (let i = 0; i < list.length; i++) {
      const it = list[i];
      if (it.cn === 'MonsterPlayer' || it.cn === 'MonsterAvatar') continue;
      out.push(it);
      if (out.length >= 32) break;
    }
    return out;
  }
  function rigPoints() {
    const out = [];
    const list = rigList();
    for (let i = 0; i < list.length; i++) {
      const p = posOfT(list[i].t);
      if (isFinite(p.x) && isFinite(p.y) && isFinite(p.z)) out.push({ x: p.x, y: p.y + 0.5, z: p.z });
    }
    return out;
  }
  function orePoints() {
    const out = [];
    const seen = new Set();
    const names = ['GillaOre', 'GillaOreField'];
    for (let ni = 0; ni < names.length; ni++) {
      const k = kcls(names[ni]);
      if (!k) continue;
      const list = instancesOf(k);
      for (let i = 0; i < list.length && out.length < 28; i++) {
        const t = tfAny(list[i]);
        if (!t) continue;
        const tk = t.toString();
        if (seen.has(tk)) continue;
        seen.add(tk);
        const p = posOfT(t);
        if (isFinite(p.x) && isFinite(p.y) && isFinite(p.z)) out.push({ x: p.x, y: p.y + 0.2, z: p.z });
      }
    }
    return out;
  }
  function orePointsCached(now) {
    if (!S.oreAt || now - S.oreAt > 1200) { S.oreAt = now; S.orePts = orePoints(); }
    return S.orePts || [];
  }
  function clearLines(name) {
    const pool = S.lines[name];
    if (!pool) return;
    for (let i = 0; i < pool.length; i++) kill1(pool[i]);
    S.lines[name] = [];
  }
  function clearAllLines() {
    const names = Object.keys(S.lines);
    for (let i = 0; i < names.length; i++) clearLines(names[i]);
    clearPillars();
  }
  function clearPillars() {
    for (let i = 0; i < S.pillars.length; i++) kill1(S.pillars[i]);
    S.pillars = [];
  }
  function updateLines(name, items, color, now, every) {
    if (now - (S.linesAt[name] || 0) < (every || 150)) return;
    S.linesAt[name] = now;
    const cam = camT();
    if (!cam) return;
    const cp = posOfT(cam), cf = fwdOf(cam);
    const ox = cp.x + cf.x * 0.35, oy = cp.y - 0.32, oz = cp.z + cf.z * 0.35;
    const pool = S.lines[name] || (S.lines[name] = []);
    const n = Math.min(items.length, 24);
    while (pool.length > n) kill1(pool.pop());
    for (let i = 0; i < n; i++) {
      const p = items[i];
      let h = pool[i];
      if (!h) {
        h = prim(3, 0.012, 0.012, color, 0.85, 'gc_line', false);
        if (!h) continue;
        pool[i] = h;
      }
      const dx = p.x - ox, dy = p.y - oy, dz = p.z - oz;
      const len = Math.hypot(dx, dy, dz);
      if (!(len > 0.08) || !isFinite(len)) { G.callSafe(m.scale, h.t, [G.vec(0.0001, 0.0001, 0.0001)]); continue; }
      G.callSafe(m.setPos, h.t, [G.vec((ox + p.x) / 2, (oy + p.y) / 2, (oz + p.z) / 2)]);
      G.callSafe(m.scale, h.t, [G.vec(0.012, 0.012, len)]);
      G.callSafe(m.setFwd, h.t, [G.vec(dx / len, dy / len, dz / len)]);
    }
  }
  function updatePillars(items, color, now) {
    if (now - (S.pillarsAt || 0) < 140) return;
    S.pillarsAt = now;
    const pool = S.pillars;
    const n = Math.min(items.length, 24);
    while (pool.length > n) kill1(pool.pop());
    for (let i = 0; i < n; i++) {
      const p = items[i];
      let h = pool[i];
      if (!h) {
        h = prim(3, 0.07, 2.4, color, 0.8, 'gc_pillar', false);
        if (!h) continue;
        pool[i] = h;
      }
      G.callSafe(m.setPos, h.t, [G.vec(p.x, p.y + 0.9, p.z)]);
      G.callSafe(m.scale, h.t, [G.vec(0.07, 2.4, 0.07)]);
    }
  }
  function tickWorldFx(now) {
    const monTr = !!S.toggles.montracers, rigTr = !!S.toggles.rigtracers, oreTr = !!S.toggles.oretracers;
    const pill = !!S.toggles.monpillars, sonar = !!S.toggles.sonar;
    if (!monTr && S.lines.mon.length) clearLines('mon');
    if (!rigTr && S.lines.rig.length) clearLines('rig');
    if (!oreTr && S.lines.ore.length) clearLines('ore');
    if (!pill && S.pillars.length) clearPillars();
    if (!sonar) { S.sonarNext = 0; S.sonarUntil = 0; if (S.lines.sonar.length) clearLines('sonar'); }
    if (!monTr && !rigTr && !oreTr && !pill && !sonar) return;
    if (now - (S.fxAt || 0) < 140) return;
    S.fxAt = now;
    const mons = (monTr || pill || sonar) ? monsterPoints() : [];
    if (monTr) updateLines('mon', mons, '#FF4040', now, 140);
    if (pill) updatePillars(mons, '#FF4040', now);
    if (rigTr) updateLines('rig', rigPoints(), '#00F0FF', now, 140);
    if (oreTr) updateLines('ore', orePointsCached(now), '#FFB020', now, 140);
    if (sonar) {
      if (!S.sonarNext || now >= S.sonarNext) { S.sonarNext = now + 1800; S.sonarUntil = now + 800; }
      if (now < S.sonarUntil) updateLines('sonar', mons.concat(rigPoints(), orePointsCached(now)), '#FFFFFF', now, 180);
      else if (S.lines.sonar.length) clearLines('sonar');
    }
  }
  function monsterRb(mo) {
    const t = mo && mo.t ? mo.t : null;
    if (!t || !RB || !m.compInChild) return null;
    const r = G.callSafe(m.compInChild, t, [G.type(RB)]);
    if (r && !r.isNull() && !LAST_THREW) return r;
    return null;
  }
  function restoreFrozen() {
    const list = Array.from(S.frozen.values());
    S.frozen.clear();
    for (let i = 0; i < list.length; i++) {
      const rec = list[i];
      try {
        if (m.kin) G.callSafe(m.kin, rec.rb, [G.b8(!!rec.kin)]);
        if (m.vel && rec.vel && !rec.kin) G.callSafe(m.vel, rec.rb, [G.vec(rec.vel.x, rec.vel.y, rec.vel.z)]);
      } catch (e) {}
    }
  }
  function monsterFreezeTick(now) {
    if (!S.toggles.freezemon) return;
    if (now - (S.freezeAt || 0) < 600) return;
    S.freezeAt = now;
    const list = monsterList();
    if (!list.length) return;
    const kinGet = RB ? G.meth(RB, 'get_isKinematic', 0) : null;
    for (let i = 0; i < list.length; i++) {
      const mo = list[i];
      const key = mo.o.toString();
      if (S.frozen.has(key)) {
        const rec = S.frozen.get(key);
        if (m.vel) G.callSafe(m.vel, rec.rb, [G.vec(0, 0, 0)]);
        continue;
      }
      const rb = monsterRb(mo);
      if (!rb) continue;
      let kin = false;
      if (kinGet) { const kr = G.callSafe(kinGet, rb, []); if (kr && !kr.isNull() && !LAST_THREW) kin = G.bool(kr); }
      let vel = null;
      if (m.getVel) {
        const vr = G.callSafe(m.getVel, rb, []);
        if (vr && !vr.isNull() && !LAST_THREW) vel = G.v3(vr);
      }
      if (m.kin) { G.callSafe(m.kin, rb, [G.b8(true)]); if (LAST_THREW) continue; }
      if (m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
      S.frozen.set(key, { rb: rb, kin: kin, vel: vel });
    }
  }
  function playerFrame() {
    const cam = camT();
    if (!cam) return null;
    const c = posOfT(cam), f = fwdOf(cam);
    const fl = Math.hypot(f.x, f.z) || 1;
    const fx = f.x / fl, fz = f.z / fl;
    return { x: c.x, y: c.y, z: c.z, fx: fx, fz: fz, rx: -fz, rz: fx };
  }
  function zeroRbOf(mo) {
    const rb = monsterRb(mo);
    if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    return rb;
  }
  function moveMonster(mo, x, y, z) {
    zeroRbOf(mo);
    G.callSafe(m.setPos, mo.t, [G.vec(x, y, z)]);
    return !LAST_THREW;
  }
  function flingMonster(mo, vx, vy, vz) {
    const rb = monsterRb(mo);
    if (rb && m.vel) {
      G.callSafe(m.vel, rb, [G.vec(vx, vy, vz)]);
      if (!LAST_THREW) return true;
    }
    const p = posOfT(mo.t);
    return moveMonster(mo, p.x, p.y + 4, p.z);
  }
  function actBringMonsters() {
    const list = monsterList(), fr = playerFrame();
    if (!list.length || !fr) { bad('monsters'); return; }
    for (let i = 0; i < list.length; i++) {
      const off = (i - (list.length - 1) / 2) * 0.55;
      moveMonster(list[i], fr.x + fr.fx * 1.9 + fr.rx * off, fr.y - 0.6, fr.z + fr.fz * 1.9 + fr.rz * off);
    }
    say('brought ' + list.length);
  }
  function actLineMonsters() {
    const list = monsterList(), fr = playerFrame();
    if (!list.length || !fr) { bad('monsters'); return; }
    for (let i = 0; i < list.length; i++) {
      const off = (i - (list.length - 1) / 2) * 0.75;
      moveMonster(list[i], fr.x + fr.fx * 2.4 + fr.rx * off, fr.y - 0.9, fr.z + fr.fz * 2.4 + fr.rz * off);
    }
    say('lined ' + list.length);
  }
  function actStackMonsters() {
    const list = monsterList(), fr = playerFrame();
    if (!list.length || !fr) { bad('monsters'); return; }
    for (let i = 0; i < list.length; i++) moveMonster(list[i], fr.x + fr.fx * 2.4, fr.y - 0.9 + i * 1.1, fr.z + fr.fz * 2.4);
    say('stacked ' + list.length);
  }
  function actRainMonsters() {
    const list = monsterList(), fr = playerFrame();
    if (!list.length || !fr) { bad('monsters'); return; }
    for (let i = 0; i < list.length; i++) {
      const a = i * 1.9;
      const r = 0.4 + (i % 3) * 0.5;
      moveMonster(list[i], fr.x + fr.fx * 1.4 + Math.cos(a) * r, fr.y + 9 + (i % 5) * 1.1, fr.z + fr.fz * 1.4 + Math.sin(a) * r);
    }
    say('monster rain');
  }
  function actFlingUp() {
    const list = monsterList();
    if (!list.length) { bad('monsters'); return; }
    for (let i = 0; i < list.length; i++) flingMonster(list[i], ((i % 3) - 1) * 2, 26 + (i % 3) * 4, (i % 2 ? 1 : -1) * 2);
    say('flung ' + list.length);
  }
  function actYeetForward() {
    const list = monsterList(), fr = playerFrame();
    if (!list.length || !fr) { bad('monsters'); return; }
    for (let i = 0; i < list.length; i++) flingMonster(list[i], fr.fx * 26, 3.5, fr.fz * 26);
    say('yeeted ' + list.length);
  }
  function actStagger() {
    const list = monsterList();
    if (!list.length) { bad('monsters'); return; }
    for (let i = 0; i < list.length; i++) flingMonster(list[i], (Math.random() - 0.5) * 12, 6 + Math.random() * 10, (Math.random() - 0.5) * 12);
    say('staggered ' + list.length);
  }
  function actKillMonsters() {
    const list = monsterList();
    if (!list.length) { bad('monsters'); return; }
    let n = 0;
    for (let i = 0; i < list.length; i++) if (killEntity(list[i].o, list[i].k)) n++;
    if (n) say('killed ' + n + '/' + list.length);
    else bad('kill monsters');
  }
  function tickOrbit(now) {
    const monOn = !!S.toggles.orbitmon, tornOn = !!S.toggles.tornado, rigOn = !!S.toggles.orbitrigs;
    if (!monOn && !tornOn && !rigOn) return;
    if (now - (S.orbitAt || 0) < 33) return;
    S.orbitAt = now;
    const cam = camT();
    if (!cam) return;
    const c = posOfT(cam);
    const t = now / 1000;
    if (monOn || tornOn) {
      const list = monsterList();
      const cnt = Math.max(1, list.length);
      for (let i = 0; i < list.length; i++) {
        const a = t * (tornOn ? 2.8 : 1.2) + i * (Math.PI * 2 / cnt);
        const r = tornOn ? 1.9 + (i % 3) * 0.4 : 2.3;
        const y = tornOn ? (c.y - 0.5 + (i % 4) * 0.42 + Math.sin(t * 3 + i) * 0.25) : (c.y - 0.4 + Math.sin(a * 2 + i) * 0.3);
        G.callSafe(m.setPos, list[i].t, [G.vec(c.x + Math.cos(a) * r, y, c.z + Math.sin(a) * r)]);
      }
    }
    if (rigOn) {
      const list = rigList();
      const cnt = Math.max(1, list.length);
      for (let i = 0; i < list.length; i++) {
        const a = -t * 1.0 + i * (Math.PI * 2 / cnt);
        G.callSafe(m.setPos, list[i].t, [G.vec(c.x + Math.cos(a) * 2.9, c.y - 0.5 + Math.sin(a * 2) * 0.35, c.z + Math.sin(a) * 2.9)]);
      }
    }
  }
  function tickSpin(now) {
    if (!S.toggles.spinmon || !m.rotate3) return;
    if (now - (S.spinAt || 0) < 33) return;
    S.spinAt = now;
    const list = monsterList();
    if (!list.length) return;
    const dt = deltaTime();
    for (let i = 0; i < list.length; i++) G.callSafe(m.rotate3, list[i].t, [G.f32(0), G.f32(240 * dt), G.f32(0)]);
  }
  function rsStateGet() {
    if (!RS) return null;
    const R = {
      gf: G.meth(RS, 'get_fog', 0), sf: G.meth(RS, 'set_fog', 1),
      gm: G.meth(RS, 'get_ambientMode', 0), sm: G.meth(RS, 'set_ambientMode', 1),
      gi: G.meth(RS, 'get_ambientIntensity', 0), si: G.meth(RS, 'set_ambientIntensity', 1),
      ga: G.meth(RS, 'get_ambientLight', 0), sa: G.meth(RS, 'set_ambientLight', 1)
    };
    return R;
  }
  function applyLightState(on, force) {
    const R = S.rsM || (S.rsM = rsStateGet());
    if (!R || !R.sf || !R.sa) return false;
    const now = Date.now();
    if (!force && S.lightOn === !!on && now - (S.lightAt || 0) < 1200) return true;
    S.lightAt = now;
    if (on) {
      if (!S.rsBase) {
        const base = { fog: true, mode: 3, inten: 1, col: { r: 0.21, g: 0.21, b: 0.21, a: 1 } };
        if (R.gf) { const r = G.callSafe(R.gf, null, []); if (r && !r.isNull() && !LAST_THREW) base.fog = G.bool(r); }
        if (R.gm) { const r = G.callSafe(R.gm, null, []); if (r && !r.isNull() && !LAST_THREW) base.mode = G.int(r); }
        if (R.gi) { const r = G.callSafe(R.gi, null, []); if (r && !r.isNull() && !LAST_THREW) base.inten = G.flt(r); }
        if (R.ga) {
          const r = G.callSafe(R.ga, null, []);
          if (r && !r.isNull() && !LAST_THREW) {
            try { base.col = { r: r.add(BOX).readFloat(), g: r.add(BOX + 4).readFloat(), b: r.add(BOX + 8).readFloat(), a: r.add(BOX + 12).readFloat() }; } catch (e) {}
          }
        }
        S.rsBase = base;
      }
      G.callSafe(R.sf, null, [G.b8(false)]);
      if (R.sm) G.callSafe(R.sm, null, [G.i32(0)]);
      if (R.si) G.callSafe(R.si, null, [G.f32(1.35)]);
      G.callSafe(R.sa, null, [G.col(0.82, 0.82, 0.82, 1)]);
      S.lightOn = true;
      return !LAST_THREW;
    }
    const base = S.rsBase;
    if (base) {
      G.callSafe(R.sf, null, [G.b8(base.fog)]);
      if (R.sm) G.callSafe(R.sm, null, [G.i32(base.mode)]);
      if (R.si) G.callSafe(R.si, null, [G.f32(base.inten)]);
      G.callSafe(R.sa, null, [G.col(base.col.r, base.col.g, base.col.b, base.col.a)]);
    }
    S.rsBase = null;
    S.lightOn = false;
    return true;
  }
  function toggleLightAct() {
    const want = !!(S.toggles.cavedark || S.toggles.fullbright);
    if (want) {
      if (!applyLightState(true, true)) {
        S.toggles.cavedark = false; S.toggles.fullbright = false;
        bad('light');
      } else say('lights on');
    } else {
      applyLightState(false, true);
      say('lights off');
    }
  }
  function tickLight(now) {
    const want = !!(S.toggles.cavedark || S.toggles.fullbright);
    if (!want && !S.lightOn) return;
    if (now - (S.lightAt || 0) < 1200) return;
    applyLightState(want, false);
  }
  function collectLights() {
    const out = [];
    const seen = new Set();
    if (!LIGHT || !m.compsInChild) return out;
    const addFrom = function (obj) {
      if (!obj) return;
      const arr = G.callSafe(m.compsInChild, obj, [G.type(LIGHT)]);
      if (!arr || arr.isNull() || LAST_THREW) return;
      let n = 0;
      try { n = arr.add(ARRLEN).readU32(); } catch (e) { return; }
      for (let i = 0; i < n && i < 16; i++) {
        let p = null;
        try { p = arr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { p = null; }
        if (p && !p.isNull() && !seen.has(p.toString())) { seen.add(p.toString()); out.push(p); }
      }
    };
    addFrom(ensureRoot());
    addFrom(camT());
    if (!out.length) {
      const now = Date.now();
      if (now - (S.lightFindAt || 0) > 1600) {
        S.lightFindAt = now;
        const cam = camT();
        const cp = cam ? posOfT(cam) : null;
        if (cp) {
          const arr = instancesOf(LIGHT);
          for (let i = 0; i < arr.length && out.length < 4; i++) {
            const t = tfAny(arr[i]);
            if (!t) continue;
            const p = posOfT(t);
            if (Math.hypot(p.x - cp.x, p.y - cp.y, p.z - cp.z) < 3.5 && !seen.has(arr[i].toString())) { seen.add(arr[i].toString()); out.push(arr[i]); }
          }
        }
      }
    }
    return out;
  }
  function headLampTick(now) {
    if (!S.toggles.headlamp || !LIGHT) return;
    if (now - (S.lampAt || 0) < 900) return;
    S.lampAt = now;
    const gr = G.meth(LIGHT, 'get_range', 0), sr = G.meth(LIGHT, 'set_range', 1);
    const gi = G.meth(LIGHT, 'get_intensity', 0), si = G.meth(LIGHT, 'set_intensity', 1);
    if (!gr || !sr || !gi || !si) return;
    const ls = collectLights();
    for (let i = 0; i < ls.length; i++) {
      const l = ls[i];
      const key = l.toString();
      let rec = S.lampSaved.get(key);
      if (!rec) {
        const rr = G.callSafe(gr, l, []);
        const ri = G.callSafe(gi, l, []);
        if (!rr || rr.isNull() || LAST_THREW || !ri || ri.isNull()) continue;
        rec = { l: l, range: G.flt(rr), inten: G.flt(ri), didR: false, didI: false };
        S.lampSaved.set(key, rec);
      }
      if (rec.range < 90) { G.callSafe(sr, l, [G.f32(90)]); if (!LAST_THREW) rec.didR = true; }
      if (rec.inten < 5) { G.callSafe(si, l, [G.f32(5)]); if (!LAST_THREW) rec.didI = true; }
    }
  }
  function restoreHeadlamp() {
    if (!LIGHT) { S.lampSaved.clear(); return; }
    const sr = G.meth(LIGHT, 'set_range', 1), si = G.meth(LIGHT, 'set_intensity', 1);
    const vals = Array.from(S.lampSaved.values());
    for (let i = 0; i < vals.length; i++) {
      const rec = vals[i];
      if (rec.didR && sr) G.callSafe(sr, rec.l, [G.f32(rec.range)]);
      if (rec.didI && si) G.callSafe(si, rec.l, [G.f32(rec.inten)]);
    }
    S.lampSaved.clear();
  }
  function tickAntiPit(now) {
    if (!S.toggles.antioom) { S.antiPos = null; return; }
    if (now - (S.antiAt || 0) < 450) return;
    S.antiAt = now;
    const root = ensureRoot();
    if (!root) return;
    const p = posOfT(root);
    if (!isFinite(p.x) || !isFinite(p.y) || !isFinite(p.z)) return;
    if (!S.antiPos) { S.antiPos = { x: p.x, y: p.y, z: p.z }; return; }
    const rb = playerRb();
    let vy = 0;
    if (rb && m.getVel) {
      const rv = G.callSafe(m.getVel, rb, []);
      if (rv && !rv.isNull() && !LAST_THREW) vy = G.v3(rv).y;
    }
    const farXZ = Math.abs(p.x - S.antiPos.x) > 40 || Math.abs(p.z - S.antiPos.z) > 40;
    if (farXZ) { S.antiPos = { x: p.x, y: p.y, z: p.z }; return; }
    const oom = p.y < -600 || Math.abs(p.x) > 5000 || Math.abs(p.z) > 5000;
    const low = p.y < S.antiPos.y - 60 && vy < -20;
    if ((oom || low) && now - (S.antiSaveAt || 0) > 2500) {
      S.antiSaveAt = now;
      if (moveRootTo(S.antiPos.x, S.antiPos.y + 0.15, S.antiPos.z)) say('anti-pit saved');
      return;
    }
    if (vy > -12 && !low) S.antiPos = { x: p.x, y: p.y, z: p.z };
  }
  function fieldNumInfo(k, name) {
    const fd = fieldDesc(k, name);
    if (!fd || !fd.off) return null;
    const tn = fd.tn || '';
    if (tn && !/(Single|Float|Double|Int32|Int64)$/i.test(tn)) return null;
    return fd;
  }
  function instFloatGet(o, fd) {
    try {
      if (F.fGet) { FBUF.writeS64(0); F.fGet(o, fd.f, FBUF); return FBUF.readFloat(); }
      return fd.off ? o.add(fd.off).readFloat() : null;
    } catch (e) { return null; }
  }
  function instFloatSet(o, fd, v) {
    try {
      if (F.fSet) { FBUF.writeS64(0); FBUF.writeFloat(v); F.fSet(o, fd.f, FBUF); return true; }
      if (!fd.off) return false;
      o.add(fd.off).writeFloat(v);
      return true;
    } catch (e) { return false; }
  }
  function restoreDynamite() {
    if (!S.dynField) { S.dynSaved.clear(); return; }
    const vals = Array.from(S.dynSaved.values());
    for (let i = 0; i < vals.length; i++) {
      const rec = vals[i];
      const cur = instFloatGet(rec.o, S.dynField);
      if (cur !== null && Math.abs(cur - rec.last) < 0.01) instFloatSet(rec.o, S.dynField, rec.orig);
    }
    S.dynSaved.clear();
  }
  function tickDynamite(now) {
    if (!S.toggles.dynfast) return;
    const k = kcls('GillaDynamite');
    if (!k) { S.toggles.dynfast = false; bad('dynamite'); return; }
    if (!S.dynField) {
      S.dynField = fieldNumInfo(k, 'fuseSeconds');
      if (!S.dynField) { S.toggles.dynfast = false; bad('dynamite'); return; }
    }
    if (now - (S.dynAt || 0) < 250) return;
    S.dynAt = now;
    const list = instancesOf(k);
    for (let i = 0; i < list.length; i++) {
      const o = list[i];
      const key = o.toString();
      const cur = instFloatGet(o, S.dynField);
      if (cur === null) continue;
      let rec = S.dynSaved.get(key);
      if (!rec) {
        if (cur <= 0.45) continue;
        rec = { o: o, orig: cur, last: cur };
        S.dynSaved.set(key, rec);
      }
      if (cur > 0.45 && instFloatSet(o, S.dynField, 0.3)) rec.last = 0.3;
    }
  }
  function punchToggle(on) {
    const ka = kcls('ModMenuAccess');
    S.toggles.punch = !!on;
    if (!ka) { S.toggles.punch = false; bad('punch'); return; }
    if (S.toggles.punch) {
      if (S.punchWas === undefined) { const w = gbool(ka, 'get_HasPunch'); S.punchWas = w === undefined ? null : w; }
      const ok = gset(ka, 'set_HasPunch', true);
      if (!ok) { S.toggles.punch = false; S.punchWas = undefined; bad('punch'); return; }
      say('punch everywhere on');
    } else {
      restorePunch();
      say('punch off');
    }
  }
  function restorePunch() {
    if (S.punchWas !== undefined && S.punchWas !== null) {
      const ka = kcls('ModMenuAccess');
      if (ka) gset(ka, 'set_HasPunch', !!S.punchWas);
    }
    S.punchWas = undefined;
  }
  function muteBoomboxes() {
    const k = kcls('GillaBoombox');
    if (!k) { bad('boombox'); return; }
    const list = instancesOf(k);
    if (!list.length) { bad('no boombox'); return; }
    const gm = G.meth(k, 'get_Muted', 0);
    const sm = scanMethod(k, 'SetMuted', undefined);
    let sArgc = -1;
    if (sm) { try { sArgc = F.mPar ? (F.mPar(sm) >>> 0) : 0; } catch (e) { sArgc = 0; } }
    const fd = fieldDesc(k, 'muted');
    const fdBool = fd && fd.off && (!fd.tn || /Boolean/i.test(fd.tn)) ? fd : null;
    let n = 0;
    for (let i = 0; i < list.length; i++) {
      const o = list[i];
      let ok = false;
      if (gm) {
        const r = G.callSafe(gm, o, []);
        if (r && !r.isNull() && !LAST_THREW && G.bool(r)) { n++; continue; }
      }
      if (sm && sArgc === 1) {
        const pt = paramType(sm, 0);
        if (pt === 0x02) { G.callSafe(sm, o, [G.b8(true)]); if (!LAST_THREW) ok = true; }
        else if ((pt >= 0x03 && pt <= 0x0d) || pt === 0x55) { G.callSafe(sm, o, [G.i32(0)]); if (!LAST_THREW) ok = true; }
      } else if (sm && sArgc === 0) { G.callSafe(sm, o, []); if (!LAST_THREW) ok = true; }
      if (!ok && fdBool) ok = fieldBoolSet(o, fdBool, true);
      if (ok) n++;
    }
    say(n ? ('muted ' + n + '/' + list.length) : 'n/a boombox');
  }
  function freecamCall(k, name) {
    const ins = instancesOf(k);
    let res = { ok: false };
    if (ins.length) res = callNamed(k, ins[0], name);
    if (!res.ok) res = callNamed(k, null, name);
    return !!res.ok;
  }
  function freecamLeave(quiet) {
    if (!S.freecam) return true;
    S.freecam = false;
    const k = kcls('GillaFreecam');
    if (!k) return true;
    const ok = freecamCall(k, 'Leave');
    if (!ok && !quiet) bad('freecam off');
    return ok || !!quiet;
  }
  function freecamToggle() {
    const k = kcls('GillaFreecam');
    if (!k) { bad('freecam'); return; }
    if (S.freecam) {
      S.freecam = false;
      if (freecamCall(k, 'Leave')) say('freecam off'); else bad('freecam off');
      return;
    }
    if (freecamCall(k, 'Enter')) { S.freecam = true; say('freecam on'); }
    else bad('freecam');
  }
  function unlockCosmetics(on) {
    S.toggles.unlockcos = !!on;
    if (!S.toggles.unlockcos) { say('cosmetics off'); return; }
    const r = gcall(kcls('GillaDevTools'), 'UnlockAllSkins', 0);
    if (!r || !r.ok) { S.toggles.unlockcos = false; bad('cosmetics'); return; }
    say('cosmetics unlocked');
  }
  function godModeToggle(on) {
    const kd = kcls('GillaDevTools');
    S.toggles.godmode = !!on;
    if (!kd || !hasField(kd, 'GodMode')) { S.toggles.godmode = false; bad('godmode'); return; }
    if (S.toggles.godmode) {
      if (FS.god === undefined) FS.god = sgetBool(kd, 'GodMode');
      if (!ssetBool(kd, 'GodMode', true)) { S.toggles.godmode = false; FS.god = undefined; bad('godmode'); return; }
      say('godmode on');
    } else {
      if (FS.god !== undefined) ssetBool(kd, 'GodMode', !!FS.god);
      FS.god = undefined;
      say('godmode off');
    }
  }
  function applyApeScale(v) {
    const root = ensureRoot();
    if (!root) { bad('ape'); return { ok: false }; }
    if (!m.lscale || !m.scale) { bad('ape scale'); return { ok: false }; }
    let base = S.apeBase;
    if (!base) {
      const cur = G.callSafe(m.lscale, root, []);
      if (!cur || cur.isNull() || LAST_THREW) { bad('ape scale'); return { ok: false }; }
      base = G.v3(cur);
      if (!(base.x > 0.01 && base.y > 0.01 && base.z > 0.01)) { bad('ape scale'); return { ok: false }; }
    }
    const tx = base.x * v, ty = base.y * v, tz = base.z * v;
    G.callSafe(m.scale, root, [G.vec(tx, ty, tz)]);
    if (LAST_THREW) return { ok: false };
    S.apeBase = base;
    const cur2 = G.callSafe(m.lscale, root, []);
    const got = cur2 && !cur2.isNull() && !LAST_THREW ? G.v3(cur2) : null;
    const ok = got ? Math.abs(got.x - tx) <= Math.max(0.05, tx * 0.3) : true;
    return { ok: ok, base: base };
  }
  function apeScale(v) {
    const r = applyApeScale(v);
    if (!r.ok) {
      if (r.base && m.scale) { const root = ensureRoot(); if (root) G.callSafe(m.scale, root, [G.vec(r.base.x, r.base.y, r.base.z)]); }
      bad('ape scale');
    } else say('ape size x' + v);
    if (S.open) refresh();
  }
  function restoreApeScale() {
    if (!S.apeBase) return;
    const root = ensureRoot();
    if (root && m.scale) G.callSafe(m.scale, root, [G.vec(S.apeBase.x, S.apeBase.y, S.apeBase.z)]);
    S.apeBase = null;
  }
  let flyLt = false, flyRg = false;
  function flyTick(trigger) {
    const root = ensureRoot();
    const cam = camT();
    if (!root || !cam) return;
    const on = held(trigger);
    if (trigger === 'lt') flyLt = on; else flyRg = on;
    if (!on) return;
    const dt = deltaTime();
    if (!(dt > 0)) return;
    const sp = (Number(S.flySpeed) || 11) * dt;
    const f = fwdOf(cam), p = posOfT(root);
    G.callSafe(m.setPos, root, [G.vec(p.x + f.x * sp, p.y + f.y * sp, p.z + f.z * sp)]);
    const rb = playerRb();
    if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    S.speedOut = null;
  }
  function tickGrapple() {
    if (!held('lt') || flyLt) return;
    const root = ensureRoot(), cam = camT();
    if (!root || !cam) return;
    const dt = deltaTime();
    if (!(dt > 0)) return;
    const sp = 18 * dt;
    const f = fwdOf(cam), p = posOfT(root);
    G.callSafe(m.setPos, root, [G.vec(p.x + f.x * sp, p.y + f.y * sp * 0.25 + 1.1 * dt, p.z + f.z * sp)]);
    const rb = playerRb();
    if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    S.speedOut = null;
  }
  function tickPortals() {
    const rt = held('rt'), lt = held('lt');
    if (lt && !S.keys.portL) {
      const root = ensureRoot();
      if (root) { const p = posOfT(root); S.portal = { x: p.x, y: p.y + 0.1, z: p.z }; say('portal saved'); }
    }
    if (rt && !S.keys.portR && S.portal) {
      if (moveRootTo(S.portal.x, S.portal.y, S.portal.z)) say('portal tp');
    }
    S.keys.portL = lt; S.keys.portR = rt;
  }
  function tpNearestMonster() {
    const root = ensureRoot();
    if (!root) { bad('player'); return; }
    const me = posOfT(root);
    const list = monsterList();
    if (!list.length) { bad('no monster'); return; }
    let best = null, bd = 1e9;
    for (let i = 0; i < list.length; i++) {
      const p = posOfT(list[i].t);
      const d = Math.hypot(p.x - me.x, p.y - me.y, p.z - me.z);
      if (isFinite(d) && d < bd) { bd = d; best = p; }
    }
    if (!best) { bad('monster'); return; }
    const f = fwdOf(camT() || root);
    const fl = Math.hypot(f.x, f.z) || 1;
    if (moveRootTo(best.x - (f.x / fl) * 0.7, best.y + 0.3, best.z - (f.z / fl) * 0.7)) say('tp monster ' + Math.round(bd) + 'm');
    else bad('tp');
  }
  function setSpeedPreset(mode) {
    if (mode === 'mega') { S.toggles.speedboost = false; S.toggles.mega = true; S.speed = 4.2; say('mega speed x4.2'); }
    else if (mode === 'boost') { S.toggles.speedboost = true; S.toggles.mega = false; S.speed = 2; say('speed boost x2'); }
    else { S.toggles.speedboost = false; S.toggles.mega = false; S.speed = 1; say('speed normal'); }
    if (S.open) refresh();
  }
  function gravLowAct(on) {
    S.toggles.gravlow = !!on;
    if (on) S.toggles.gravzero = false;
    S.gravMode = on ? 'low' : (S.toggles.gravzero ? 'zero' : 'normal');
    applyGravity(true);
    say('gravity ' + S.gravMode);
  }
  function gravZeroAct(on) {
    S.toggles.gravzero = !!on;
    if (on) S.toggles.gravlow = false;
    S.gravMode = on ? 'zero' : (S.toggles.gravlow ? 'low' : 'normal');
    applyGravity(true);
    say('gravity ' + S.gravMode);
  }
  function applySuperMode(on) {
    S.toggles.supermode = !!on;
    if (on) {
      godModeToggle(true);
      S.toggles.antioom = true;
      S.toggles.noclip = true;
      if (!applyNoclip(true)) S.toggles.noclip = false;
      setSpeedPreset('boost');
      superJumpToggle(true);
      S.toggles.infcoins = true;
      grantDev('AddCoins', 'coins');
      grantDev('AddBolts', 'bolts');
      if (!S.toggles.ownmenu) ownerMenuToggle(true);
      say('super mode on');
    } else {
      if (S.toggles.ownroom) ownerRoomToggle(false);
      if (S.toggles.ownmenu) ownerMenuToggle(false);
      godModeToggle(false);
      S.toggles.antioom = false;
      S.toggles.noclip = false;
      applyNoclip(false);
      setSpeedPreset('normal');
      S.toggles.superjump = false;
      try { restoreSuperJump(); } catch (e) {}
      S.toggles.infcoins = false;
      S.toggles.unlockcos = false;
      say('super mode off');
    }
    S.toggles.supermode = !!on;
    if (S.open) refresh();
  }
  function tickReapply(now) {
    if (now - (S.reAt || 0) < 1000) return;
    S.reAt = now;
    if (S.toggles.godmode) { const kd = kcls('GillaDevTools'); if (kd) ssetBool(kd, 'GodMode', true); }
    if (S.toggles.punch) { const ka = kcls('ModMenuAccess'); if (ka) gset(ka, 'set_HasPunch', true); }
  }

  // ------------------------------------------- Golden Client game-hook bridges
  // WVR ports that use Gilla methods, properties and fields found by name at
  // runtime. Every call is guarded; a missing hook gives a clear message.
  const ITEM_CYCLE = [
    { label: 'Dynamite', field: 'dynamite', alts: ['dynamite', 'Dynamite', 'DYNAMITE'] },
    { label: 'Metal Pickaxe', field: 'metalPickaxe', alts: ['metalPickaxe', 'Metal Pickaxe', 'METAL PICKAXE'] },
    { label: 'Wood Pickaxe', field: 'woodPickaxe', alts: ['woodPickaxe', 'Wood Pickaxe', 'WOOD PICKAXE'] },
    { label: 'Minimap Tablet', field: 'tablet', alts: ['tablet', 'Tablet', 'TABLET'] },
    { label: 'Backpack', field: 'backpack', alts: ['backpack', 'Backpack', 'BACKPACK'] },
    { label: 'Bear Trap', field: 'bearTrap', alts: ['bearTrap', 'Bear Trap', 'BEAR TRAP'] },
    { label: 'Monster Egg', field: '', alts: ['egg', 'Egg', 'EGG', 'monsterEgg', 'Monster Egg', 'MONSTER EGG'] }
  ];
  const PROP_CYCLE = [
    ['SandboxProp', 'Sandbox Prop'], ['dynamite', 'Dynamite'], ['bearTrap', 'Bear Trap'], ['pickaxe', 'Pickaxe'],
    ['woodPickaxe', 'Wood Pickaxe'], ['metalPickaxe', 'Metal Pickaxe'], ['obsidianPickaxe', 'Obsidian Pickaxe'],
    ['tablet', 'Tablet'], ['backpack', 'Backpack'], ['tacticalBackpack', 'Tactical Backpack'], ['monsterPick', 'Monster Pick']
  ];
  const GUN_IDS = ['apegun', 'itemgun', 'mongrab', 'riggrab', 'tpgun', 'smitegun', 'flinggun'];

  function fieldIsStatic(fd) {
    try { return !!(F.fFlags && fd && fd.f && (F.fFlags(fd.f) & 0x10)); } catch (e) { return false; }
  }
  function sgetObj(fd) {
    if (!fd || !F.fSGet) return null;
    try {
      FBUF.writeS64(0); FBUF.add(8).writeS64(0);
      F.fSGet(fd.f, FBUF);
      const p = FBUF.readPointer();
      return p && !p.isNull() ? p : null;
    } catch (e) { return null; }
  }
  function igetObj(o, fd) {
    if (!fd || !F.fGet) return null;
    try {
      FBUF.writeS64(0); FBUF.add(8).writeS64(0);
      F.fGet(o, fd.f, FBUF);
      const p = FBUF.readPointer();
      return p && !p.isNull() ? p : null;
    } catch (e) { return null; }
  }
  // Read an object reference from the right storage class for this field.
  function readObjField(k, name) {
    if (!k) return null;
    const fd = fieldDesc(k, name);
    if (!fd) return null;
    if (fieldIsStatic(fd)) return sgetObj(fd);
    const ins = instancesOf(k);
    for (let i = 0; i < ins.length && i < 4; i++) {
      const p = igetObj(ins[i], fd);
      if (p) return p;
    }
    return null;
  }
  function prefabOf(field) { return readObjField(kcls('GillaSpawnables'), field); }
  function prefabOfClass(clsName, field) { return readObjField(kcls(clsName), field); }
  function sFloatGet(fd) {
    try { FBUF.writeS64(0); FBUF.add(8).writeS64(0); F.fSGet(fd.f, FBUF); return FBUF.readFloat(); } catch (e) { return null; }
  }
  function sFloatSet(fd, v) {
    try { FBUF.writeS64(0); FBUF.add(8).writeS64(0); FBUF.writeFloat(v); F.fSSet(fd.f, FBUF); return true; } catch (e) { return false; }
  }
  function fieldIntGet(o, fd) {
    try {
      FBUF.writeS64(0); FBUF.add(8).writeS64(0);
      if (F.fGet) { F.fGet(o, fd.f, FBUF); return FBUF.readS32(); }
      return fd.off ? o.add(fd.off).readS32() : null;
    } catch (e) { return null; }
  }
  function fieldIntSet(o, fd, v) {
    try {
      if (F.fSet) { FBUF.writeS64(0); FBUF.add(8).writeS64(0); FBUF.writeS32(v | 0); F.fSet(o, fd.f, FBUF); return true; }
      if (!fd.off) return false;
      o.add(fd.off).writeS32(v | 0);
      return true;
    } catch (e) { return false; }
  }
  function instVec3Get(o, fd) {
    try {
      if (F.fGet) {
        FBUF.writeS64(0); FBUF.add(8).writeS64(0);
        F.fGet(o, fd.f, FBUF);
        return { x: FBUF.readFloat(), y: FBUF.add(4).readFloat(), z: FBUF.add(8).readFloat() };
      }
      if (!fd.off) return null;
      const p = o.add(fd.off);
      return { x: p.readFloat(), y: p.add(4).readFloat(), z: p.add(8).readFloat() };
    } catch (e) { return null; }
  }
  function instVec3Set(o, fd, v) {
    try {
      if (F.fSet) {
        FBUF.writeS64(0); FBUF.add(8).writeS64(0);
        FBUF.writeFloat(v.x); FBUF.add(4).writeFloat(v.y); FBUF.add(8).writeFloat(v.z);
        F.fSet(o, fd.f, FBUF);
        return true;
      }
      if (!fd.off) return false;
      const p = o.add(fd.off);
      p.writeFloat(v.x); p.add(4).writeFloat(v.y); p.add(8).writeFloat(v.z);
      return true;
    } catch (e) { return false; }
  }

  // Build one argument for a method parameter from its runtime type.
  function classArg(mm, i, hint) {
    const tc = paramType(mm, i);
    if (tc === 2) return G.b8(hint && hint.bool !== undefined ? !!hint.bool : true);
    if (tc >= 3 && tc <= 13) {
      const hv = hint && hint.num !== undefined ? hint.num : (hint && hint.anyNum ? 0 : undefined);
      if (hv === undefined) return null;
      return numArg(mm, i, hv);
    }
    if (tc === 0x55) {
      const hv = hint && hint.num !== undefined ? hint.num : (hint && hint.anyNum ? 0 : undefined);
      if (hv === undefined) return null;
      return G.i32(hv | 0);
    }
    if (tc === 14) return jstr(String(hint && hint.str !== undefined ? hint.str : ''));
    const tn = paramTypeName(mm, i);
    if (/Quaternion$/.test(tn)) return G.quat();
    if (tc === 11 || tc === 17 || /Vector3$|Vector2$/.test(tn)) {
      if (!/Vector[23]$/.test(tn)) return null;
      const p = hint && hint.pos ? hint.pos : { x: 0, y: 0, z: 0 };
      return G.vec(p.x, p.y, p.z);
    }
    if (tc === 0x12 || tc === 0x1c || tc === 0x15) {
      if (!hint) return null;
      const want = String(tn || '').split('.').pop();
      const objs = [];
      if (hint.objs && hint.objs.length) for (let q = 0; q < hint.objs.length; q++) if (hint.objs[q]) objs.push(hint.objs[q]);
      if (hint.obj) objs.push(hint.obj);
      for (let q = 0; q < objs.length; q++) {
        const o = objs[q];
        const cn = objClassName(o);
        if (!want || cn === want) return o;
        if (want === 'GameObject' && m.go) {
          const g = G.callSafe(m.go, o, []);
          if (g && !g.isNull() && !LAST_THREW) return g;
        }
        if (want === 'Transform') { const t = tfAny(o); if (t) return t; }
        const kw = kcls(want);
        if (kw && m.comp) {
          let go = o;
          if (cn !== 'GameObject' && m.go) {
            const g2 = G.callSafe(m.go, o, []);
            if (g2 && !g2.isNull() && !LAST_THREW) go = g2;
          }
          const c = G.callSafe(m.comp, go, [G.type(kw)]);
          if (c && !c.isNull() && !LAST_THREW) return c;
        }
      }
      return null;
    }
    return null;
  }

  // Call a method by name on the given objects, then as a static method.
  // Overloads whose parameter types cannot be filled safely are skipped.
  function invokeOn(k, name, objs, hint) {
    if (!k) return { ok: false, why: 'no class' };
    const list = classMethodList(k);
    const real = [];
    for (let i = 0; i < list.length; i++) if (list[i].name === name) real.push(list[i]);
    if (!real.length) return { ok: false, why: 'no method', missing: true };
    const targets = [];
    if (objs) for (let i = 0; i < objs.length && i < 24; i++) if (objs[i]) targets.push(objs[i]);
    targets.push(null);
    for (let ci = 0; ci < real.length; ci++) {
      const c = real[ci];
      if (c.argc > 6) continue;
      const args = [];
      let ok = true;
      for (let j = 0; j < c.argc; j++) {
        const a = classArg(c.mm, j, hint);
        if (a === null) { ok = false; break; }
        args.push(a);
      }
      if (!ok) continue;
      for (let ti = 0; ti < targets.length; ti++) {
        const r = G.callSafe(c.mm, targets[ti] || ptr(0), args);
        if (!LAST_THREW) return { ok: true, r: r, argc: c.argc, mm: c.mm };
      }
    }
    return { ok: false, why: 'call failed' };
  }
  function menuObj() {
    const ka = kcls('ModMenuAccess');
    if (ka) {
      const mr = gcall(ka, 'get_Menu', 0);
      if (mr && mr.ok && mr.r && !mr.r.isNull()) return mr.r;
    }
    const ins = instancesOf(kcls('ModMenu'));
    return ins.length ? ins[0] : null;
  }
  function menuCall(name, hint) {
    const km = kcls('ModMenu');
    if (!km) return { ok: false, why: 'no ModMenu' };
    const o = menuObj();
    return invokeOn(km, name, o ? [o] : [], hint);
  }
  function instCall(k, name, hint) {
    if (!k) return { ok: false, why: 'no class' };
    return invokeOn(k, name, instancesOf(k), hint);
  }
  function menuFieldSetBool(name, v) {
    const km = kcls('ModMenu');
    if (!km) return false;
    const fd = fieldDesc(km, name);
    if (!fd || !fd.off || (fd.tn && !/Boolean/i.test(fd.tn))) return false;
    const o = menuObj();
    if (!o) return false;
    return fieldBoolSet(o, fd, !!v);
  }
  function menuFieldBoolGet(name) {
    const km = kcls('ModMenu');
    if (!km) return null;
    const fd = fieldDesc(km, name);
    if (!fd || !fd.off || (fd.tn && !/Boolean/i.test(fd.tn))) return null;
    const o = menuObj();
    if (!o) return null;
    const v = fieldBoolGet(o, fd);
    return v === null ? null : !!v;
  }
  function menuFieldNum(name, v) {
    const km = kcls('ModMenu');
    if (!km) return false;
    const fd = fieldNumInfo(km, name);
    const o = menuObj();
    if (!fd || !o) return false;
    if (/Int32/i.test(fd.tn || '')) return fieldIntSet(o, fd, v);
    return instFloatSet(o, fd, v);
  }
  function menuFieldNumGet(name) {
    const km = kcls('ModMenu');
    if (!km) return null;
    const fd = fieldNumInfo(km, name);
    const o = menuObj();
    if (!fd || !o) return null;
    if (/Int32/i.test(fd.tn || '')) return fieldIntGet(o, fd);
    return instFloatGet(o, fd);
  }
  function menuApplyJump() {
    const r = menuCall('ApplyJump', { anyNum: true, bool: true, str: '', pos: dropSpot(1.2, -0.3) || { x: 0, y: 0, z: 0 } });
    return !!r.ok;
  }
  // Super Jump: set the ModMenu super fields, then call ApplyJump.
  function restoreSuperJump() {
    const sv = S.sjSave;
    S.sjSave = null;
    let ok = false;
    if (sv) {
      if (sv.on0 !== null && sv.on0 !== undefined) ok = menuFieldSetBool('superJumpOn', !!sv.on0) || ok;
      if (sv.m0 !== null && sv.m0 !== undefined) ok = menuFieldNum('superJump', sv.m0) || ok;
    } else {
      ok = menuFieldSetBool('superJumpOn', false) || menuFieldSetBool('superJump', false);
    }
    if (ok) menuApplyJump();
    return ok;
  }
  function superJumpToggle(on) {
    if (!on) {
      const had = !!S.sjSave;
      S.toggles.superjump = false;
      if (restoreSuperJump() || had) say('super jump off'); else bad('super jump');
      return;
    }
    const km = kcls('ModMenu');
    if (!km || !menuObj()) { S.toggles.superjump = false; bad('super jump'); return; }
    if (!S.sjSave) S.sjSave = { on0: menuFieldBoolGet('superJumpOn'), m0: menuFieldNumGet('superJump') };
    let ok = menuFieldSetBool('superJumpOn', true);
    const fdSJ = fieldDesc(km, 'superJump');
    if (fdSJ && fdSJ.off && fdSJ.tn && /Boolean/i.test(fdSJ.tn)) ok = menuFieldSetBool('superJump', true) || ok;
    else {
      const cur = menuFieldNumGet('superJump');
      if (cur !== null) ok = menuFieldNum('superJump', Math.max(3.5, Math.abs(cur))) || ok;
    }
    if (!ok) { S.sjSave = null; S.toggles.superjump = false; bad('super jump'); return; }
    if (menuApplyJump()) ok = true;
    S.toggles.superjump = true;
    say('super jump on');
  }
  function dropSpot(dist, dy) {
    const cam = camT();
    if (!cam) return null;
    const c = posOfT(cam), f = fwdOf(cam);
    const fl = Math.hypot(f.x, f.z) || 1;
    return { x: c.x + (f.x / fl) * (dist || 1.25), y: c.y + (dy === undefined ? -0.3 : dy), z: c.z + (f.z / fl) * (dist || 1.25) };
  }
  function unityInstantiate(prefab, pos) {
    if (!prefab || !pos) return false;
    let go = prefab;
    if (objClassName(prefab) !== 'GameObject' && m.go) {
      const g = G.callSafe(m.go, prefab, []);
      if (g && !g.isNull() && !LAST_THREW) go = g;
    }
    const inst = scanMethod(UO, 'Instantiate', 3, (mm) => /Vector3$/.test(paramTypeName(mm, 1)) && /Quaternion$/.test(paramTypeName(mm, 2)));
    if (!inst) return false;
    const r = G.callSafe(inst, null, [go, G.vec(pos.x, pos.y, pos.z), G.quat()]);
    if (!r || r.isNull() || LAST_THREW) return false;
    S.spawned.push(r);
    while (S.spawned.length > 40) {
      const old = S.spawned.shift();
      try { G.callSafe(m.destroy, null, [old]); } catch (e) {}
    }
    return true;
  }
  function clearSpawned() {
    let n = 0;
    for (let i = 0; i < S.spawned.length; i++) { G.callSafe(m.destroy, null, [S.spawned[i]]); if (!LAST_THREW) n++; }
    S.spawned = [];
    return n;
  }

  // ------------------------------------------------------------- spawn hooks
  function sandboxSpawn(prefab, pos, field) {
    if (!prefab) return false;
    const ks = kcls('GillaSandbox');
    if (!ks) return false;
    const res = instCall(ks, 'SpawnProp', { objs: [prefab], obj: prefab, pos: pos || { x: 0, y: 0, z: 0 }, str: field || '', bool: true });
    return !!res.ok;
  }
  function menuSpawnItemObj(prefab, pos) {
    const km = kcls('ModMenu');
    if (!km || !prefab) return false;
    const ms = classMethodList(km);
    for (let i = 0; i < ms.length; i++) {
      const c = ms[i];
      if (c.name !== 'SpawnItem' || c.argc < 1 || c.argc > 3) continue;
      const p0 = c.pts[0];
      if (p0 !== 0x12 && p0 !== 0x1c && p0 !== 0x15) continue;
      const args = [];
      let ok = true;
      for (let j = 0; j < c.argc; j++) {
        const a = classArg(c.mm, j, { objs: [prefab], obj: prefab, pos: pos, str: '', num: 1, anyNum: true, bool: false });
        if (a === null) { ok = false; break; }
        args.push(a);
      }
      if (!ok) continue;
      const o = menuObj();
      if (o) { G.callSafe(c.mm, o, args); if (!LAST_THREW) return true; }
      G.callSafe(c.mm, ptr(0), args);
      if (!LAST_THREW) return true;
    }
    return false;
  }
  function spawnByMenuStrings(names, pos) {
    const list = (names && names.length) ? names : [];
    for (let ci = 0; ci < 2; ci++) {
      const clsName = ci === 0 ? 'ModMenu' : 'GillaDevTools';
      const k = kcls(clsName);
      if (!k) continue;
      const ms = classMethodList(k);
      let cand = null;
      for (let i = 0; i < ms.length; i++) {
        const c = ms[i];
        if (c.name !== 'SpawnItem' || c.argc < 1 || c.argc > 3 || c.pts[0] !== 14) continue;
        cand = c; break;
      }
      if (!cand) continue;
      let ins = [];
      if (clsName === 'ModMenu') { const o = menuObj(); if (o) ins = [o]; }
      for (let ni = 0; ni < list.length; ni++) {
        const nm = String(list[ni]);
        const args = [];
        let ok = true;
        for (let j = 0; j < cand.argc; j++) {
          const a = classArg(cand.mm, j, { str: nm, pos: pos || { x: 0, y: 0, z: 0 }, num: 1, anyNum: true, bool: false });
          if (a === null) { ok = false; break; }
          args.push(a);
        }
        if (!ok) break;
        let done = false;
        for (let ii = 0; ii < ins.length && !done; ii++) { G.callSafe(cand.mm, ins[ii], args); if (!LAST_THREW) done = true; }
        if (!done) { G.callSafe(cand.mm, ptr(0), args); if (!LAST_THREW) done = true; }
        if (done) return true;
      }
    }
    return false;
  }
  function spawnThing(label, prefab, alts) {
    const spot = dropSpot(1.25, -0.3) || { x: 0, y: 0, z: 0 };
    const names = (alts && alts.length) ? alts : [];
    if (prefab) {
      if (sandboxSpawn(prefab, spot, names[0] || '') || menuSpawnItemObj(prefab, spot)) {
        say('spawn sent: ' + label); return true;
      }
      if (unityInstantiate(prefab, spot)) { say('spawned ' + label); return true; }
    }
    if (spawnByMenuStrings(names, spot)) { say('spawn sent: ' + label); return true; }
    bad('spawn ' + label);
    return false;
  }
  function spawnItemSmart(field, label, alts) {
    const prefab = field ? prefabOf(field) : null;
    return spawnThing(label, prefab, alts || (field ? [field] : []));
  }
  function spawnSpecial(label, prefab, alts) { return spawnThing(label, prefab, alts); }
  function dummyOnce(i, total) {
    const n = total || 1;
    const pf = playerFrame();
    let spot = dropSpot(1.7, -1.2);
    if (pf) {
      const off = (i - (n - 1) / 2) * 0.85;
      spot = { x: pf.x + pf.fx * 1.9 + pf.rx * off, y: pf.y - 1.2, z: pf.z + pf.fz * 1.9 + pf.rz * off };
    }
    if (!spot) spot = { x: 0, y: 0, z: 0 };
    let r = menuCall('SpawnDummy', { pos: spot });
    if (!r.ok) r = instCall(kcls('GillaSandbox'), 'SpawnDummy', { pos: spot });
    if (!r.ok) r = menuCall('PutDummy', { pos: spot });
    return !!r.ok;
  }
  function spawnDummies(n) {
    let c = 0;
    for (let i = 0; i < n; i++) if (dummyOnce(i, n)) c++;
    if (c) say(c === 1 ? 'ape rig spawned' : 'spawned ' + c + ' ape rigs');
    else bad('ape rig spawn');
    return c;
  }
  function spawnFuse() {
    const kf = kcls('GillaFuseBox');
    if (kf) {
      const r = instCall(kf, 'MakeFuse', { pos: dropSpot(1.2, -0.4) || { x: 0, y: 0, z: 0 } });
      if (r.ok) { say('fuse request sent'); return true; }
    }
    if (spawnByMenuStrings(['fuse', 'Fuse', 'FUSE'], dropSpot(1.2, -0.3))) { say('spawn sent: fuse'); return true; }
    bad('spawn fuse');
    return false;
  }
  function actMorph() {
    const k = kcls('ModMenu');
    if (!k) { bad('morph'); return; }
    const cam = camT();
    let near = null, nd = 1e9;
    if (cam) {
      const c = posOfT(cam);
      const list = monsterList();
      for (let i = 0; i < list.length; i++) {
        const p = posOfT(list[i].t);
        const d = Math.hypot(p.x - c.x, p.y - c.y, p.z - c.z);
        if (isFinite(d) && d < nd) { nd = d; near = list[i]; }
      }
    }
    const objs = near ? [near.o, near.t] : [];
    const res = menuCall('BecomeMonster', { objs: objs, anyNum: true, bool: true, str: '' });
    if (res.ok) say('morph sent'); else bad('morph');
  }

  // ------------------------------------------------------------------- guns
  function camAim() {
    const cam = camT();
    if (!cam) return null;
    const c = posOfT(cam), f = fwdOf(cam);
    const fl = Math.hypot(f.x, f.z) || 1;
    return { x: c.x, y: c.y, z: c.z, fx: f.x, fy: f.y, fz: f.z, hx: f.x / fl, hz: f.z / fl };
  }
  function aimPick(list, aim) {
    let best = null, bestD = 1e9;
    for (let i = 0; i < list.length; i++) {
      const it = list[i];
      const p = posOfT(it.t);
      const dx = p.x - aim.x, dy = p.y + 0.5 - aim.y, dz = p.z - aim.z;
      const d = Math.hypot(dx, dy, dz);
      if (!(d > 0.3) || d > 55) continue;
      const dot = (dx * aim.fx + dy * aim.fy + dz * aim.fz) / d;
      if (dot < 0.9) continue;
      if (d < bestD) { bestD = d; best = it; }
    }
    return best;
  }
  function tfRbOf(t) {
    if (!t || !RB || !m.compInChild) return null;
    const r = G.callSafe(m.compInChild, t, [G.type(RB)]);
    return (r && !r.isNull() && !LAST_THREW) ? r : null;
  }
  function stopTf(t) {
    const rb = tfRbOf(t);
    if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
  }
  function killEntity(o, k) {
    const RE = /^(?:Die|Kill|KillServer|DieServer|ServerDie|RpcDie|KillNow|Smite)$/i;
    const ms = classMethodList(k);
    for (let j = 0; j < ms.length; j++) {
      const c = ms[j];
      if (!RE.test(c.name)) continue;
      let args = null;
      if (c.argc === 0) args = [];
      else if (c.argc <= 3) {
        args = [];
        let ok = true;
        for (let q = 0; q < c.argc; q++) {
          const t = c.pts[q];
          if (t === 0x02) args.push(G.b8(false));
          else if ((t >= 0x03 && t <= 0x0d) || t === 0x55) args.push(G.i32(0));
          else { ok = false; break; }
        }
        if (!ok) continue;
      } else continue;
      G.callSafe(c.mm, o, args);
      if (!LAST_THREW) return true;
    }
    return false;
  }
  function gunOn() {
    for (let i = 0; i < GUN_IDS.length; i++) if (S.toggles[GUN_IDS[i]]) return true;
    return false;
  }
  function gunToggle(id, on) {
    S.toggles[id] = !!on;
    if (on) {
      for (let i = 0; i < GUN_IDS.length; i++) if (GUN_IDS[i] !== id) S.toggles[GUN_IDS[i]] = false;
      S.keys.gunR = held('rt');
      S.gunHold = null;
      say((TOG_LABEL[id] || 'gun') + ' on');
    } else {
      S.gunHold = null;
      say((TOG_LABEL[id] || 'gun') + ' off');
    }
  }
  function itemLabel() { return (ITEM_CYCLE[S.itemSel] || ITEM_CYCLE[0]).label; }
  function cycleItem() {
    S.itemSel = (S.itemSel + 1) % ITEM_CYCLE.length;
    say('item ' + itemLabel().toLowerCase());
    if (S.open) refresh();
  }
  function propName() { return S.propSel < 0 ? 'None' : PROP_CYCLE[S.propSel][1]; }
  function nextProp() {
    S.propSel = S.propSel >= PROP_CYCLE.length - 1 ? -1 : S.propSel + 1;
    say('prop ' + propName().toLowerCase());
    if (S.open) refresh();
  }
  function actSpawnProp() {
    if (S.propSel < 0) { say('pick a prop first'); return; }
    const pr = PROP_CYCLE[S.propSel];
    spawnItemSmart(pr[0], pr[1], [pr[0], pr[1], pr[1].toUpperCase()]);
  }
  function holdGunTarget() {
    const h = S.gunHold;
    if (!h || !h.it) { S.gunHold = null; return; }
    const aim = camAim();
    if (!aim) return;
    const tx = aim.x + aim.fx * 1.8, ty = aim.y + aim.fy * 1.8 - 0.25, tz = aim.z + aim.fz * 1.8;
    if (h.mode === 'mon') {
      if (!moveMonster(h.it, tx, ty, tz)) S.gunHold = null;
    } else {
      stopTf(h.it.t);
      G.callSafe(m.setPos, h.it.t, [G.vec(tx, ty, tz)]);
      if (LAST_THREW) S.gunHold = null;
    }
  }
  function fireGuns() {
    const aim = camAim();
    if (!aim) { bad('camera'); return; }
    if (S.toggles.apegun) { spawnDummies(1); return; }
    if (S.toggles.tpgun) {
      const it = aimPick(monsterList().concat(rigList()), aim);
      if (it) {
        const p = posOfT(it.t);
        if (moveRootTo(p.x + aim.hx * 0.9, p.y + 0.35, p.z + aim.hz * 0.9)) say('tp gun'); else bad('tp');
      } else if (moveRootTo(aim.x + aim.fx * 7, aim.y + aim.fy * 7 + 0.25, aim.z + aim.fz * 7)) say('tp gun');
      else bad('tp');
      return;
    }
    if (S.toggles.smitegun) {
      const it = aimPick(monsterList(), aim);
      if (!it) { bad('aim at a monster'); return; }
      if (killEntity(it.o, it.k)) say('smite'); else bad('smite');
      return;
    }
    if (S.toggles.flinggun) {
      const it = aimPick(monsterList(), aim);
      if (!it) { bad('aim at a monster'); return; }
      flingMonster(it, aim.fx * 24, aim.fy * 24 + 5, aim.fz * 24);
      say('flung');
      return;
    }
    if (S.toggles.mongrab) {
      const it = aimPick(monsterList(), aim);
      if (!it) { bad('aim at a monster'); return; }
      S.gunHold = { mode: 'mon', it: it };
      holdGunTarget();
      return;
    }
    if (S.toggles.riggrab) {
      const it = aimPick(rigList(), aim);
      if (!it) { bad('aim at a rig'); return; }
      S.gunHold = { mode: 'rig', it: it };
      holdGunTarget();
      return;
    }
    if (S.toggles.itemgun) {
      const c = ITEM_CYCLE[S.itemSel] || ITEM_CYCLE[0];
      spawnItemSmart(c.field, c.label, c.alts);
    }
  }
  function tickGuns(now, closed) {
    const rt = closed && held('rt');
    if (closed && gunOn()) {
      if (rt && !S.keys.gunR) fireGuns();
      else if (S.gunHold) { if (rt) holdGunTarget(); else S.gunHold = null; }
    } else if (S.gunHold) S.gunHold = null;
    S.keys.gunR = rt;
  }

  // --------------------------------------------------------- mining and items
  function restoreOneHit() {
    const vals = Array.from(S.oneHitSave.values());
    for (let i = 0; i < vals.length; i++) fieldIntSet(vals[i].o, vals[i].fd, vals[i].orig);
    S.oneHitSave.clear();
  }
  function tickOneHit(now) {
    const want = !!(S.toggles.ore1hit || S.toggles.superpick);
    if (!want) { if (S.oneHitSave.size) restoreOneHit(); return; }
    if (now - (S.oneHitAt || 0) < 400) return;
    S.oneHitAt = now;
    const k = kcls('GillaMinePick');
    if (!k) return;
    if (!S.oneHitFd) {
      const fd = fieldDesc(k, 'hitsPerOre');
      if (!fd || (fd.tn && !/Int32/i.test(fd.tn))) {
        S.toggles.ore1hit = false; S.toggles.superpick = false;
        bad('pickaxe');
        return;
      }
      S.oneHitFd = fd;
    }
    const list = instancesOf(k);
    for (let i = 0; i < list.length; i++) {
      const o = list[i];
      const key = o.toString();
      const cur = fieldIntGet(o, S.oneHitFd);
      if (cur === null) continue;
      let rec = S.oneHitSave.get(key);
      if (!rec) {
        if (cur <= 1) continue;
        rec = { o: o, fd: S.oneHitFd, orig: cur };
        S.oneHitSave.set(key, rec);
      }
      if (cur > 1) fieldIntSet(o, S.oneHitFd, 1);
    }
  }
  function actMineAll() {
    const ko = kcls('GillaOre');
    if (!ko) { bad('ores'); return; }
    const list = instancesOf(ko);
    if (!list.length) { bad('no ores'); return; }
    const hitNames = ['Break', 'Shatter', 'Smash', 'Mine', 'Crack', 'Drop', 'Pop', 'Hit', 'Blast', 'Damage'];
    let n = 0;
    for (let i = 0; i < list.length; i++) {
      for (let h = 0; h < hitNames.length; h++) {
        const r = invokeOn(ko, hitNames[h], [list[i]], { num: 9999, anyNum: true, bool: true });
        if (r.ok) { n++; break; }
      }
    }
    if (!n) {
      for (let i = 0; i < list.length; i++) {
        let did = false;
        const r1 = invokeOn(ko, 'set_HitsTaken', [list[i]], { num: 99999 });
        if (r1.ok) did = true;
        const r2 = invokeOn(ko, 'set_BrokeHere', [list[i]], { bool: true });
        if (r2.ok) did = true;
        if (did) n++;
      }
    }
    if (!n) {
      const kv = kcls('GillaOreVeins');
      if (kv) {
        const vs = instancesOf(kv);
        for (let i = 0; i < vs.length; i++) {
          const r = invokeOn(kv, 'Blast', [vs[i]], { anyNum: true, bool: true, num: 9999 });
          if (r.ok) n++;
        }
      }
    }
    if (n) say('ore hits sent ' + n); else bad('mine ores');
  }
  function actVacuum() {
    const cam = camT();
    if (!cam) { bad('camera'); return; }
    const c = posOfT(cam), f = fwdOf(cam);
    const fl = Math.hypot(f.x, f.z) || 1, fx = f.x / fl, fz = f.z / fl;
    const names = ['GillaItem', 'GillaItemNet', 'GillaShard'];
    let n = 0;
    for (let ni = 0; ni < names.length && n < 24; ni++) {
      const k = kcls(names[ni]);
      if (!k) continue;
      const list = instancesOf(k);
      for (let i = 0; i < list.length && n < 24; i++) {
        const t = tfAny(list[i]);
        if (!t) continue;
        const p = posOfT(t);
        const d = Math.hypot(p.x - c.x, p.y - c.y, p.z - c.z);
        if (!isFinite(d) || d < 0.35 || d > 20) continue;
        const side = ((n % 5) - 2) * 0.3;
        const ahead = 1.1 + Math.floor(n / 5) * 0.32;
        const tx = c.x + fx * ahead - fz * side, tz = c.z + fz * ahead + fx * side;
        G.callSafe(m.setPos, t, [G.vec(tx, c.y - 0.55, tz)]);
        if (!LAST_THREW) n++;
      }
    }
    if (n) say('pulled ' + n + ' items'); else bad('no items near');
  }

  // ------------------------------------------------------- quests, water, misc
  function actQuests() {
    const k = kcls('GillaQuests');
    if (!k) { bad('quests'); return; }
    const ms = classMethodList(k);
    const ins = instancesOf(k);
    const targetsQ = ins.length ? ins : [];
    const callQ = function (c, args) {
      for (let i = 0; i < targetsQ.length; i++) { G.callSafe(c.mm, targetsQ[i], args); if (!LAST_THREW) return true; }
      G.callSafe(c.mm, ptr(0), args);
      return !LAST_THREW;
    };
    const findBy = function (name) {
      const out = [];
      for (let i = 0; i < ms.length; i++) if (ms[i].name === name) out.push(ms[i]);
      return out;
    };
    let count = 0;
    const probes = ['ProgressAt', 'DoneAt', 'ClaimedAt'];
    for (let pi = 0; pi < probes.length && !count; pi++) {
      const cands = findBy(probes[pi]).filter(function (c) {
        return c.argc === 1 && ((c.pts[0] >= 3 && c.pts[0] <= 13) || c.pts[0] === 0x55);
      });
      if (!cands.length) continue;
      const c = cands[0];
      for (let i = 0; i < 12; i++) {
        const args = [numArg(c.mm, 0, i)];
        if (!callQ(c, args)) break;
        count = i + 1;
      }
    }
    const claims = findBy('Claim');
    let sent = 0;
    for (let ci = 0; ci < claims.length; ci++) {
      const c = claims[ci];
      if (c.argc === 0) {
        if (callQ(c, [])) sent++;
      } else if (c.argc <= 2) {
        const p0 = c.pts[0];
        const p0num = (p0 >= 3 && p0 <= 13) || p0 === 0x55;
        if (!p0num) continue;
        const lim = count || 1;
        for (let i = 0; i < lim; i++) {
          const args = [];
          let ok = true;
          for (let j = 0; j < c.argc; j++) {
            const t = c.pts[j];
            if (j === 0) args.push(numArg(c.mm, 0, i));
            else if (t === 2) args.push(G.b8(true));
            else if ((t >= 3 && t <= 13) || t === 0x55) args.push(numArg(c.mm, j, 1));
            else { ok = false; break; }
          }
          if (!ok) break;
          if (callQ(c, args)) sent++;
        }
      }
    }
    if (sent > 0) say('claims sent ' + sent);
    else bad('quests');
  }
  function propBoolAny(k, ins, name) {
    const mm = G.meth(k, name, 0);
    if (!mm) return undefined;
    if (ins && ins.length) {
      for (let i = 0; i < ins.length && i < 8; i++) {
        const r = G.callSafe(mm, ins[i], []);
        if (!LAST_THREW && r && !r.isNull()) return G.bool(r);
      }
    }
    const r2 = G.callSafe(mm, null, []);
    if (!LAST_THREW && r2 && !r2.isNull()) return G.bool(r2);
    return undefined;
  }
  function tickSwim(now) {
    if (!S.toggles.swimb || S.open) return;
    if (now - (S.swimAt || 0) < 60) return;
    S.swimAt = now;
    const k = kcls('GillaCaveWater');
    if (!k) return;
    const ins = instancesOf(k);
    let wet = propBoolAny(k, ins, 'get_InWater');
    if (wet !== true) wet = propBoolAny(k, ins, 'get_Swimming');
    if (wet !== true) return;
    const root = ensureRoot();
    if (!root) return;
    const p = posOfT(root);
    if (!isFinite(p.x) || !isFinite(p.y) || !isFinite(p.z)) return;
    G.callSafe(m.setPos, root, [G.vec(p.x, p.y + 0.06, p.z)]);
  }
  function restoreGrabReach() {
    const vals = Array.from(S.grabSave.values());
    for (let i = 0; i < vals.length; i++) if (vals[i].sr) G.callSafe(vals[i].sr, vals[i].c, [G.f32(vals[i].r)]);
    S.grabSave.clear();
  }
  function grabReachToggle(on) {
    S.toggles.grabreach = !!on;
    if (!on) { restoreGrabReach(); say('grab reach off'); return; }
    const SC = cls('UnityEngine', 'SphereCollider');
    if (!SC || !m.compsInChild) { S.toggles.grabreach = false; bad('grab reach'); return; }
    const gr = G.meth(SC, 'get_radius', 0), sr = G.meth(SC, 'set_radius', 1);
    if (!gr || !sr) { S.toggles.grabreach = false; bad('grab reach'); return; }
    const hs = findHands(true);
    const hands = [hs.l, hs.r].filter(Boolean);
    let n = 0;
    for (let hi = 0; hi < hands.length; hi++) {
      const arr = G.callSafe(m.compsInChild, hands[hi], [G.type(SC)]);
      if (!arr || arr.isNull() || LAST_THREW) continue;
      let len = 0;
      try { len = arr.add(ARRLEN).readU32(); } catch (e) { continue; }
      for (let i = 0; i < len && i < 24; i++) {
        let c = null;
        try { c = arr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { c = null; }
        if (!c || c.isNull()) continue;
        const key = c.toString();
        if (S.grabSave.has(key)) continue;
        if (S.grabSave.size >= 32) break;
        const rr = G.callSafe(gr, c, []);
        if (!rr || rr.isNull() || LAST_THREW) continue;
        const rad = G.flt(rr);
        if (!(rad > 0.01) || rad > 5) continue;
        G.callSafe(sr, c, [G.f32(rad * 4)]);
        if (!LAST_THREW) { S.grabSave.set(key, { c: c, r: rad, sr: sr }); n++; }
      }
    }
    if (!n) { S.toggles.grabreach = false; bad('grab reach'); return; }
    say('grab reach x4 (' + n + ')');
  }
  function restorePvp() {
    const sv = S.pvpSave;
    if (!sv) return;
    S.pvpSave = null;
    try {
      if (sv.centreFd) instVec3Set(sv.o, sv.centreFd, sv.centre);
      if (sv.sizeFd) instFloatSet(sv.o, sv.sizeFd, sv.size);
    } catch (e) {}
  }
  function pvpToggle(on) {
    S.toggles.pvp = !!on;
    if (!on) { restorePvp(); say('pvp off'); return; }
    if (S.pvpSave) restorePvp();
    const k = kcls('GillaSandbox');
    if (!k) { S.toggles.pvp = false; bad('pvp'); return; }
    const ins = instancesOf(k);
    const root = ensureRoot();
    const cfd = fieldDesc(k, 'pvpCentre'), sfd = fieldNumInfo(k, 'pvpSize');
    if (!ins.length || !root || !cfd || !cfd.off || (cfd.tn && !/Vector3/i.test(cfd.tn)) || !sfd) { S.toggles.pvp = false; bad('pvp'); return; }
    const o = ins[0], p = posOfT(root);
    const c0 = instVec3Get(o, cfd), s0 = instFloatGet(o, sfd);
    if (!c0 || s0 === null) { S.toggles.pvp = false; bad('pvp'); return; }
    if (!instVec3Set(o, cfd, p) || !instFloatSet(o, sfd, 99999)) {
      instVec3Set(o, cfd, c0); instFloatSet(o, sfd, s0);
      S.toggles.pvp = false; bad('pvp'); return;
    }
    S.pvpSave = { o: o, centreFd: cfd, sizeFd: sfd, centre: c0, size: s0 };
    say('pvp zone is the map');
  }
  function restoreVoice() {
    const sv = S.voiceSave;
    if (!sv) return;
    S.voiceSave = null;
    try {
      const k = kcls('GillaVoiceVolume');
      if (!k) return;
      if (sv.mode === 'pct') invokeOn(k, 'set_Percent', sv.objs, { num: sv.val, anyNum: true });
      else if (sv.mode === 'sf') sFloatSet(sv.fd, sv.val);
      else if (sv.mode === 'if') instFloatSet(sv.o, sv.fd, sv.val);
    } catch (e) {}
  }
  function retNum(res) {
    if (!res || !res.ok || !res.r || res.r.isNull()) return null;
    const tc = lastReturnType(res.mm);
    if (tc === 0x0c) return G.flt(res.r);
    if (tc === 0x0d) { try { return res.r.add(BOX).readDouble(); } catch (e) { return null; } }
    return G.int(res.r);
  }
  function voiceBoost(on) {
    S.toggles.voice = !!on;
    if (!on) { restoreVoice(); say('voice off'); return; }
    if (S.voiceSave) restoreVoice();
    const k = kcls('GillaVoiceVolume');
    if (!k) { S.toggles.voice = false; bad('voice'); return; }
    const ins = instancesOf(k);
    const rg = invokeOn(k, 'get_Percent', ins, {});
    if (rg.ok) {
      const cur = retNum(rg);
      if (cur !== null && isFinite(cur) && cur > 0 && cur < 2000) {
        const rs = invokeOn(k, 'set_Percent', ins, { num: 350, anyNum: true });
        if (rs.ok) { S.voiceSave = { mode: 'pct', objs: ins, val: cur }; say('voice x3.5'); return; }
      }
    }
    const fd = fieldNumInfo(k, 'factor');
    if (fd) {
      if (fieldIsStatic(fd)) {
        const c1 = sFloatGet(fd);
        if (c1 !== null && c1 > 0 && c1 < 1000 && sFloatSet(fd, 3.5)) {
          S.voiceSave = { mode: 'sf', fd: fd, val: c1 };
          say('voice x3.5'); return;
        }
      } else if (ins.length) {
        const o0 = ins[0];
        const c0 = instFloatGet(o0, fd);
        if (c0 !== null && c0 > 0 && c0 < 1000 && instFloatSet(o0, fd, 3.5)) {
          S.voiceSave = { mode: 'if', o: o0, fd: fd, val: c0 };
          say('voice x3.5'); return;
        }
      }
    }
    S.toggles.voice = false; bad('voice');
  }

  // ----------------------------------------------------------- pointer offsets
  function aimedDir(src) {
    const f = fwdOf(src);
    let x = f.x, y = f.y, z = f.z;
    const yaw = (Number(S.aimYaw) || 0) * Math.PI / 180;
    const pitch = (Number(S.aimPitch) || 0) * Math.PI / 180;
    if (yaw) {
      const c = Math.cos(yaw), s = Math.sin(yaw);
      const nx = x * c + z * s, nz = -x * s + z * c;
      x = nx; z = nz;
    }
    if (pitch) {
      const rl = Math.hypot(z, x) || 1;
      const rx = z / rl, rz = -x / rl;
      const c = Math.cos(pitch), s = Math.sin(pitch);
      const cx = rz * y, cy = -(rz * x - rx * z), cz = -rx * y;
      const nx = x * c + cx * s, ny = y * c + cy * s, nz = z * c + cz * s;
      x = nx; y = ny; z = nz;
    }
    return { x: x, y: y, z: z };
  }
  function aimNudge(p, y) {
    S.aimPitch = clamp((Number(S.aimPitch) || 0) + p, -40, 40);
    S.aimYaw = clamp((Number(S.aimYaw) || 0) + y, -40, 40);
    const fmtA = (v) => (v > 0 ? '+' : '') + v;
    say('aim P' + fmtA(S.aimPitch) + ' Y' + fmtA(S.aimYaw));
    if (S.open) refresh();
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
    if (!f || f.isNull() || LAST_THREW) return null;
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
    if (!h || h.dead) return;
    h.dead = true;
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
  }
  function place(h, x, y, z) {
    if (!h || !S.content) return;
    const zz = -(z === undefined ? 0.001 : z);
    G.callSafe(m.setParent, h.t, [S.content, G.b8(false)]);
    G.callSafe(m.setLpos, h.t, [G.vec(x, y, zz)]);
    h.x = x; h.y = y; h.w = h.w || 0; h.h = h.h || 0;
    S.tracked.push(h);
  }

  // ------------------------------------------------------------------- UI kit
  const CARD_CX = -PW / 2 + 0.012 + LIST_W / 2;
  function tfs(n) { return S.tsize ? Math.round(n * 1.16) : n; }
  function uBar(x, y, w, h, c, a, z, nm) {
    const r = prim(5, w, h, c, a === undefined ? 1 : a, nm || 'gc_bar');
    if (!r) return null;
    place(r, x, y, z === undefined ? 0.002 : z);
    return r;
  }
  function uText(str, size, c, x, y, z, anchor, align) {
    return addText(str, size, c, x, y, z === undefined ? 0.0045 : z, anchor === undefined ? 3 : anchor, align === undefined ? 0 : align);
  }
  function sectionRow(label, y) {
    uText(label, tfs(23), T().muted, CARD_CX - LIST_W / 2 + 0.014, y, 0.002, 3, 0);
  }
  function addCard(def, y) {
    const T_ = T();
    const tile = def.t === 'tile';
    const h = ROW_H;
    const cx = CARD_CX;
    const left = cx - LIST_W / 2;
    const border = uBar(cx, y, LIST_W, h, tile ? T_.accent : T_.line, 1, 0.002, 'gc_border');
    const inner = uBar(cx, y, LIST_W - 0.004, h - 0.004, T_.panel, 1, 0.0035, def.danger ? 'gc_card_bad' : 'gc_card');
    const rec = { o: inner ? inner.o : null, t: inner ? inner.t : null, r: inner ? inner.r : null, inner: inner,
                  border: border, x: cx, y: y, w: LIST_W, h: h, kind: def.t, def: def,
                  base: T_.panel, hot: T_.hot, act: null, sld: null, vtx: null };
    const txt = function (str, size, c, x, yy, z, anchor, align) {
      return uText(str, tfs(size), c, x, yy, z, anchor, align);
    };
    if (tile) {
      const icx = left + 0.026;
      uBar(icx, y, 0.028, 0.028, T_.accent, 0.16, 0.0042, 'gc_ico');
      txt(def.icon || '>', 26, T_.accent, icx, y, 0.005, 4, 1);
      txt(def.label, 30, T_.ink, left + 0.050, y + 0.008, 0.005, 3, 0);
      if (def.sub) txt(def.sub, 19, T_.muted, left + 0.050, y - 0.010, 0.005, 3, 0);
      txt('>', 30, T_.accent, cx + LIST_W / 2 - 0.016, y, 0.005, 4, 1);
    } else {
      const tx = left + 0.014;
      const two = !!def.sub || def.t === 'sld';
      txt(def.label, 28, T_.ink, tx, y + (two ? 0.008 : 0), 0.005, 3, 0);
      if (def.sub) txt(String(def.sub).slice(0, 48), 19, T_.muted, tx, y - 0.010, 0.005, 3, 0);
      if (def.t === 'sld') {
        const f = clamp(Number(def.val) || 0, 0, 1);
        const barW = LIST_W - 0.028 - 0.090;
        const bx = tx;
        const by = y - 0.012;
        uBar(bx + barW / 2, by, barW, 0.006, T_.line, 1, 0.0042, 'gc_track');
        const fw = Math.max(barW * f, 0.004);
        const fill = uBar(bx + fw / 2, by, fw, 0.006, T_.accent, 1, 0.005, 'gc_fill');
        rec.sld = { barW: barW, x0: bx, y: by, fill: fill };
        const vt = def.fmt ? def.fmt(f) : Math.round(f * 100) + '%';
        rec.vtx = txt(String(vt), 20, T_.accent, cx + LIST_W / 2 - 0.012, y + 0.008, 0.005, 5, 2);
      } else {
        let ptxt = '', pbg = null, pfg = T_.bg;
        if (def.t === 'tog') {
          if (def.na) { ptxt = 'N/A'; pbg = T_.line; pfg = T_.muted; }
          else if (S.toggles[def.id]) { ptxt = 'ON'; pbg = T_.accent; pfg = T_.bg; }
          else { ptxt = 'OFF'; pbg = T_.line; pfg = T_.muted; }
        } else if (def.pill) {
          ptxt = String(def.pill).slice(0, 8); pbg = T_.line; pfg = T_.accent;
        } else {
          ptxt = 'RUN'; pbg = T_.line; pfg = T_.accent;
        }
        const pw = Math.min(0.070, 0.020 + ptxt.length * 0.0095);
        const px = cx + LIST_W / 2 - 0.010 - pw / 2;
        uBar(px, y, pw, 0.021, pbg, 1, 0.0044, 'gc_pill');
        txt(ptxt, 19, pfg, px, y, 0.0052, 4, 1);
      }
    }
    const d = def;
    if (d.t === 'tog') {
      if (d.na) rec.act = () => bad(d.label);
      else rec.act = () => {
        S.toggles[d.id] = !S.toggles[d.id];
        const on = !!S.toggles[d.id];
        if (d.act) { try { d.act(on); } catch (e) { reportErr(e); } }
        if (S.open && !S.dead) refresh();
      };
    } else if (d.t === 'act') {
      if (d.na) rec.act = () => bad(d.label);
      else if (d.act) rec.act = d.act;
    } else if (d.act) rec.act = d.act;
    S.rows.push(rec);
    return rec;
  }
  function topStatusNow() {
    if (!S.statusTop || !S.statusTop.tx || !S.statusTop.tx.tm) return;
    const T_ = T();
    const live = !!S.status && Date.now() - (S.statusAt || 0) < 2600;
    const txt = (live ? S.status : (S.open ? 'RT/A pick  Start close  Grip scroll' : 'Start open')).slice(0, 34);
    if (S.statusShown !== txt) {
      S.statusShown = txt;
      G.callSafe(m.tText, S.statusTop.tx.tm, [jstr(txt)]);
    }
    const col = live ? T_.accent : T_.good;
    if (S.statusCol !== col) {
      S.statusCol = col;
      tcol(S.statusTop.tx, col);
      if (S.statusTop.dot) tint(S.statusTop.dot, col, 1);
    }
  }
  function drawTopBar() {
    const T_ = T();
    const bw = PW - 0.004, bh = 0.036, by = PH / 2 - 0.020;
    uBar(0, by, bw, bh, T_.panel, 1, 0.0025, 'gc_topbar');
    uBar(0, by - bh / 2 - 0.0006, bw, 0.0012, T_.line, 1, 0.0028, 'gc_topline');
    uBar(-bw / 2 + 0.014, by, 0.024, 0.024, T_.accent, 1, 0.004, 'gc_badge');
    uText('G', tfs(24), T_.bg, -bw / 2 + 0.014, by, 0.0048, 4, 1);
    uText('GOLDEN CLIENT', tfs(25), T_.ink, -bw / 2 + 0.032, by, 0.0045, 3, 0);
    const live = Date.now() - (S.statusAt || 0) < 2600;
    const col = live ? T_.accent : T_.good;
    const dot = uBar(-0.160, by, 0.008, 0.008, col, 1, 0.0045, 'gc_dot');
    const st = uText('', tfs(19), T_.muted, -0.150, by, 0.0045, 3, 0);
    uText(VERSION, tfs(19), T_.muted, bw / 2 - 0.010, by, 0.0045, 5, 2);
    S.statusTop = { dot: dot, tx: st };
    S.statusShown = ''; S.statusCol = '';
    topStatusNow();
  }
  function drawNav() {
    const T_ = T();
    const nw = PW - 0.004, nh = 0.030, ny = -PH / 2 + 0.018;
    uBar(0, ny, nw, nh, T_.panel, 1, 0.0025, 'gc_nav');
    uBar(0, ny + nh / 2 + 0.0006, nw, 0.0012, T_.line, 1, 0.0028, 'gc_navline');
    const act = navActive(S.page);
    const cw = nw / NAV.length;
    for (let i = 0; i < NAV.length; i++) {
      const id = NAV[i][0], lb = NAV[i][1];
      const x = -nw / 2 + cw * i + cw / 2;
      const on = id === act;
      if (on) {
        uBar(x, ny, cw - 0.006, nh - 0.006, T_.hot, 1, 0.0034, 'gc_navhot');
        uBar(x, ny - nh / 2 + 0.0035, cw - 0.060, 0.002, T_.accent, 1, 0.0046, 'gc_navunder');
      }
      uText(lb, tfs(21), on ? T_.accent : T_.muted, x, ny, 0.0048, 4, 1);
      S.rows.push({ o: null, t: null, r: null, inner: null, x: x, y: ny, w: cw - 0.006, h: nh, kind: 'nav', act: () => go(id) });
    }
  }
  function arrows() {
    const T_ = T();
    const x = PW / 2 - 0.012 - 0.011;
    const upOK = S.scroll > STEP * 0.5, dnOK = S.scroll < S.maxScroll - STEP * 0.5;
    const mk = (ch, cy, on, dir) => {
      const b = uBar(x, cy, 0.022, 0.026, on ? T_.accent : T_.line, 1, 0.004, 'gc_arrow');
      uText(ch, tfs(25), on ? T_.bg : T_.muted, x, cy, 0.0048, 4, 1);
      S.rows.push({ o: b ? b.o : null, t: b ? b.t : null, r: b ? b.r : null, inner: null, x: x, y: cy, w: 0.022, h: 0.026, kind: 'arrow',
        act: () => { if (!on) return; const ns = clamp(S.scroll + dir * STEP, 0, S.maxScroll); if (ns !== S.scroll) { S.scroll = ns; refresh(); } } });
    };
    mk('^', S.viewTop - 0.014, upOK, -1);
    mk('v', S.viewBot + 0.014, dnOK, 1);
  }
  function drawRows(defs) {
    if (!defs || !defs.length) { S.maxScroll = 0; S.scroll = 0; return; }
    S.maxScroll = Math.max(0, (defs.length - ROWS) * STEP);
    S.scroll = clamp(S.scroll, 0, S.maxScroll);
    const lastIdx = defs.length - 1;
    const first = Math.min(lastIdx, Math.max(0, Math.round(S.scroll / STEP)));
    const last = Math.min(lastIdx, first + ROWS - 1);
    for (let i = first; i <= last; i++) {
      const d = defs[i];
      const y = S.viewTop - ROW_H / 2 - i * STEP + S.scroll;
      if (d.t === 'sec') sectionRow(d.label, y);
      else if (d.t === 'note') uText(String(d.label).slice(0, 64), tfs(20), T().muted, CARD_CX - LIST_W / 2 + 0.016, y, 0.002, 3, 0);
      else addCard(d, y);
    }
  }

  // -------------------------------------------------------------------- pages
  const CATS = [
    ['move', 'M', 'Movement Mods', 'Fly, speed, gravity, size'],
    ['morph', 'O', 'Morph Mods', 'Item and monster guns'],
    ['visual', 'V', 'Visual Mods', 'Monster control and fx'],
    ['lab', 'L', 'Super Lab', 'Coins, cave light, spawns'],
    ['physics', 'P', 'Physics Mods', 'Tracers, pillars, fullbright'],
    ['player', 'I', 'Player Mods', 'Godmode, doors, unlock'],
    ['items', 'S', 'Item Mods', 'Client, pointer and action mods'],
    ['active', 'A', 'Enabled Mods', 'Every mod that is on']
  ];
  const NAV = [
    ['home', 'HOME'], ['move', 'MOVE'], ['visual', 'VISUAL'], ['player', 'PLAYER'], ['set', 'SETTINGS']
  ];
  const TOG_LABEL = {
    antioom: 'Anti-OOM / Anti-Pit', fly6: '6DoF Fly', jetpack: 'Iron Man Jetpack', noclip: 'Noclip',
    plat: 'Grip Platforms', grapple: 'Grappling Hook', portals: 'Dual Portals', glide: 'Glide',
    speedboost: 'Speed Boost', mega: 'Mega Speed', superjump: 'Super Jump', longarms: 'Long Arms',
    gravlow: 'Low Gravity', gravzero: 'Zero Gravity', godmode: 'Godmode', ownmenu: 'Unlock Built-In Menu',
    ownroom: 'Bypass Staff / Key Doors', unlockcos: 'Unlock All Cosmetics', dynfast: 'Fast Dynamite',
    punch: 'Punch Everywhere', freezemon: 'Freeze All Monsters', orbitmon: 'Orbit All Monsters',
    tornado: 'Monster Tornado', orbitrigs: 'Orbit All Ape Rigs', spinmon: 'Spin All Monsters',
    esp: 'ESP Tint', nametags: 'Nametags', montracers: 'Monster Tracers', monpillars: 'Monster ESP Pillars',
    rigtracers: 'Player & Rig Tracers', oretracers: 'Ore & Crystal Tracers', cavedark: 'Remove Cave Darkness',
    fullbright: 'Fullbright + No Fog', sonar: 'Sonar Pulse', headlamp: 'Super Headlamp',
    freeshop: 'Free Shop', infcoins: 'Infinite Coins & Bolts', supermode: 'Super Mode',
    apegun: 'Ape Rig Spawner Gun', itemgun: 'Item Gun', mongrab: 'Monster Grab Gun', riggrab: 'Person / Rig Grab Gun',
    tpgun: 'Teleport Gun', smitegun: 'Kill / Smite Gun', flinggun: 'Fling Monster Gun',
    ore1hit: '1-Hit Shatter All Ore', superpick: 'Super Pickaxe & 1-Hit', grabreach: 'Big Grab Reach (4x)',
    swimb: 'Clear Water & Swim Boost', pvp: 'Sandbox PvP Everywhere', voice: 'Voice Boost (3.5x)'
  };
  function navActive(page) {
    if (page === 'move' || page === 'visual' || page === 'player' || page === 'set') return page;
    return 'home';
  }
  function pHome() {
    const rows = [{ t: 'sec', label: 'CATEGORIES' }];
    for (let i = 0; i < CATS.length; i++) {
      const c = CATS[i];
      rows.push({ t: 'tile', icon: c[1], label: c[2], sub: c[3], act: () => go(c[0]) });
    }
    rows.push({ t: 'sec', label: 'TOOLS' });
    rows.push({ t: 'tile', icon: 'S', label: 'Settings', sub: 'Theme, panel, input, diagnostics', act: () => go('set') });
    rows.push({ t: 'tile', icon: '!', label: 'Panic', sub: 'Turn every mod off and restore', danger: true, act: () => panic() });
    rows.push({ t: 'tile', icon: '?', label: 'Help', sub: 'How Golden Client works', act: () => go('help') });
    return { title: 'What do you want to do?', rows: rows };
  }
  function pMove() {
    return {
      title: 'Movement Mods',
      rows: [
        { t: 'sec', label: 'FLIGHT' },
        { t: 'tog', id: 'fly6', label: '6DoF Fly (Stick / L-Trig)', sub: 'Hold LT to fly where you look' },
        { t: 'tog', id: 'jetpack', label: 'Iron Man Jetpack (Grip)', sub: 'Hold right grip to fly forward' },
        { t: 'tog', id: 'noclip', label: 'Noclip (Through Walls)', sub: 'Turn off your body colliders', act: (on) => {
          if (on) { if (!applyNoclip(true)) { S.toggles.noclip = false; bad('noclip'); } }
          else applyNoclip(false);
        } },
        { t: 'tog', id: 'plat', label: 'Grip Platforms (L / R)', sub: 'Hold a grip to make a platform in front', act: (on) => { if (!on) dropPlatforms(); } },
        { t: 'tog', id: 'grapple', label: 'Grappling Hook (L-Trig)', sub: 'Hold LT to pull yourself forward' },
        { t: 'tog', id: 'portals', label: 'Dual Portals (L & R Trig)', sub: 'LT saves a spot, RT teleports back' },
        { t: 'sec', label: 'SPEED AND JUMP' },
        { t: 'tog', id: 'speedboost', label: 'Speed Boost (Uncapped)', sub: 'Run at x2 speed', act: (on) => { if (on) setSpeedPreset('boost'); else setSpeedPreset('normal'); } },
        { t: 'tog', id: 'mega', label: 'Mega Speed (4.2x Turbo)', sub: 'Run at x4.2 speed', act: (on) => { if (on) setSpeedPreset('mega'); else setSpeedPreset('normal'); } },
        { t: 'tog', id: 'superjump', label: 'Super Jump (3.5x)', sub: 'Set the ModMenu superJump field', act: (on) => superJumpToggle(on) },
        { t: 'sld', key: 'speed', label: 'Speed', val: clamp((S.speed - 1) / 4.2, 0, 1), act: (f) => {
          S.toggles.speedboost = false; S.toggles.mega = false; S.speed = 1 + f * 4.2;
        }, fmt: (f) => 'x' + (1 + f * 4.2).toFixed(1) },
        { t: 'sec', label: 'GRAVITY' },
        { t: 'tog', id: 'gravlow', label: 'Low Gravity (Moon)', sub: 'Light gravity, big jumps', act: (on) => gravLowAct(on) },
        { t: 'tog', id: 'gravzero', label: 'Zero Gravity', sub: 'Float in place', act: (on) => gravZeroAct(on) },
        { t: 'tog', id: 'glide', label: 'Glide (Slow Fall)', sub: 'Fall slowly in the air' },
        { t: 'sec', label: 'ARMS' },
        { t: 'tog', id: 'longarms', label: 'Long Arms (Safe Restore)', sub: 'Stretch your hands out from your head', act: (on) => {
          S.armAt = 0; S.armWarned = false;
          if (!on) restoreArmStretch();
          say(on ? 'long arms on' : 'long arms off');
        } },
        { t: 'sld', key: 'arm', label: 'Arm Reach', val: clamp(((Number(S.armReach) || 2.5) - 1.2) / 4.8, 0, 1), act: (f) => {
          S.armReach = 1.2 + f * 4.8;
        }, fmt: (f) => 'x' + (1.2 + f * 4.8).toFixed(1) },
        { t: 'tog', na: true, label: 'Wall Walk / Sticky', sub: 'Not available in script form' },
        { t: 'tog', na: true, label: 'Slippery Ice Mode', sub: 'Not available in script form' },
        { t: 'sec', label: 'SIZE' },
        { t: 'act', label: 'Giant Ape (2.5x)', sub: 'Scale your ape up', act: () => apeScale(2.5) },
        { t: 'act', label: 'Tiny Ape (0.45x)', sub: 'Scale your ape down', act: () => apeScale(0.45) },
        { t: 'act', label: 'Reset Ape Size (1.0x)', sub: 'Back to normal size', act: () => { restoreApeScale(); say('ape size x1'); if (S.open) refresh(); } },
        { t: 'sec', label: 'TELEPORT' },
        { t: 'act', label: 'TP To Nearest Monster', sub: 'Move next to the closest monster', act: () => tpNearestMonster() },
        { t: 'act', label: 'Set Checkpoint', sub: 'Save this spot', act: () => setCheckpoint() },
        { t: 'act', label: 'Go To Checkpoint', sub: 'Return to your saved spot', act: () => goCheckpoint() },
        { t: 'act', label: 'Reset Move', sub: 'Turn movement mods off', act: () => resetMove() }
      ]
    };
  }
  function pMorph() {
    const itn = itemLabel();
    return {
      title: 'Morph Mods',
      rows: [
        { t: 'sec', label: 'GUNS' },
        { t: 'tog', na: true, label: 'Trigger Hand Item Dupe', sub: 'Needs native item code' },
        { t: 'tog', na: true, label: 'Monster Gun: Default', sub: 'Needs a native monster morph hook' },
        { t: 'act', na: true, label: 'Monster: Default', sub: 'Needs a native monster morph hook' },
        { t: 'tog', id: 'apegun', label: 'Ape Rig Spawner Gun', sub: 'Press RT to spawn an ape rig where you look', act: (on) => gunToggle('apegun', on) },
        { t: 'tog', id: 'itemgun', label: 'Item Gun: ' + itn, sub: 'Press RT to spawn the selected item in front', act: (on) => gunToggle('itemgun', on) },
        { t: 'cyc', label: 'Item: ' + itn, pill: itn.slice(0, 8).toUpperCase(), sub: 'Pick the item for the Item Gun', act: () => cycleItem() },
        { t: 'tog', id: 'mongrab', label: 'Monster Grab Gun', sub: 'Hold RT to pull the monster you aim at', act: (on) => gunToggle('mongrab', on) },
        { t: 'tog', id: 'riggrab', label: 'Person / Rig Grab Gun', sub: 'Hold RT to pull the rig you aim at', act: (on) => gunToggle('riggrab', on) },
        { t: 'tog', na: true, label: 'Map Part Grab Gun', sub: 'Needs native map-part movement' },
        { t: 'tog', na: true, label: 'Map Clone [None]', sub: 'Needs a native map clone hook' },
        { t: 'tog', id: 'tpgun', label: 'Teleport Gun', sub: 'Press RT to teleport to the target or 7m ahead', act: (on) => gunToggle('tpgun', on) },
        { t: 'tog', id: 'smitegun', label: 'Kill / Smite Gun', sub: 'Press RT to smite the monster you aim at', act: (on) => gunToggle('smitegun', on) },
        { t: 'tog', id: 'flinggun', label: 'Fling Monster Gun', sub: 'Press RT to fling the monster you aim at', act: (on) => gunToggle('flinggun', on) },
        { t: 'sec', label: 'SPAWN' },
        { t: 'act', label: 'Clear Spawned Objects', sub: 'Remove rigs, props, platforms and lines this menu made', act: () => {
          dropPlatforms(); clearAllLines();
          const nd = clearSpawned();
          const dc = menuCall('ClearDummies');
          say('cleared ' + nd + ' local' + (dc.ok ? ' + dummies' : ''));
        } }
      ]
    };
  }
  function pVisual() {
    return {
      title: 'Visual Mods',
      rows: [
        { t: 'sec', label: 'MORPH' },
        { t: 'act', label: 'Morph -> Default', sub: 'Call ModMenu.BecomeMonster on the nearest monster', act: () => actMorph() },
        { t: 'act', na: true, label: 'Monster: Default', sub: 'Needs a native monster morph hook' },
        { t: 'act', na: true, label: 'Back To Ape', sub: 'Needs a native ape morph hook' },
        { t: 'sec', label: 'MONSTER CONTROL' },
        { t: 'tog', id: 'orbitmon', label: 'Orbit All Monsters', sub: 'Make monsters circle around you' },
        { t: 'tog', id: 'tornado', label: 'Monster Tornado', sub: 'Spin monsters in a tall swirl' },
        { t: 'act', label: 'Spawn 6 Ape Rigs', sub: 'Call the ModMenu SpawnDummy hook 6 times', act: () => spawnDummies(6) },
        { t: 'tog', id: 'orbitrigs', label: 'Orbit All Ape Rigs', sub: 'Make other apes circle around you' },
        { t: 'tog', id: 'spinmon', label: 'Spin All Monsters', sub: 'Spin every monster in place' },
        { t: 'tog', id: 'freezemon', label: 'Freeze All Monsters', sub: 'Stop monster bodies', act: (on) => { S.freezeAt = 0; if (!on) restoreFrozen(); } },
        { t: 'tog', na: true, label: 'Ghost Mode (Ignore Me)', sub: 'Needs native monster AI code' },
        { t: 'tog', na: true, label: 'Blind / Deaf Monsters', sub: 'Needs native monster AI code' },
        { t: 'tog', na: true, label: 'Slow-Mo Monsters', sub: 'Needs native monster AI code' },
        { t: 'sec', label: 'MONSTER ACTIONS' },
        { t: 'act', label: 'Kill All Monsters', sub: 'Try the game kill hooks', act: () => actKillMonsters() },
        { t: 'act', label: 'Bring All Monsters', sub: 'Move monsters in front of you', act: () => actBringMonsters() },
        { t: 'act', label: 'Fling All Sky High', sub: 'Throw monsters up', act: () => actFlingUp() },
        { t: 'act', label: 'Monster Rain (Sky)', sub: 'Drop monsters from above', act: () => actRainMonsters() },
        { t: 'act', label: 'Line Up Monsters', sub: 'Put monsters in a row', act: () => actLineMonsters() },
        { t: 'act', label: 'Stack Monster Tower', sub: 'Stack monsters up high', act: () => actStackMonsters() },
        { t: 'act', label: 'Yeet Monsters Forward', sub: 'Throw monsters where you look', act: () => actYeetForward() },
        { t: 'act', label: 'Stagger All Monsters', sub: 'Shove monsters in random ways', act: () => actStagger() },
        { t: 'act', label: 'Snare / Trap All', sub: 'Freeze every monster in place', act: () => {
          S.toggles.freezemon = true; S.freezeAt = 0; monsterFreezeTick(Date.now()); say('monsters snared'); if (S.open) refresh();
        } },
        { t: 'sec', label: 'ESP' },
        { t: 'tog', id: 'esp', label: 'ESP Tint', sub: 'Color players through walls', act: (on) => { if (on) S.espAt = 0; else restoreEsp(); } },
        { t: 'tog', id: 'nametags', label: 'Nametags', sub: 'Show names and distance', act: (on) => { if (on) S.espAt = 0; else clearTags(); } },
        { t: 'act', label: 'ESP Color: ' + (ESP_COLS[S.espCol] || ESP_COLS[0]).name, sub: 'Change the ESP and tag color', act: () => {
          S.espCol = (S.espCol + 1) % ESP_COLS.length;
          recolorEsp();
          say('color ' + (ESP_COLS[S.espCol] || ESP_COLS[0]).name.toLowerCase());
          refresh();
        } }
      ]
    };
  }
  function pLab() {
    return {
      title: 'Super Lab',
      rows: [
        { t: 'sec', label: 'MINING' },
        { t: 'act', label: 'Mine All Ores (Instant)', sub: 'Call the ore hit and break hooks', act: () => actMineAll() },
        { t: 'tog', id: 'ore1hit', label: '1-Hit Shatter All Ore', sub: 'Set the pickaxe hitsPerOre field to 1', act: (on) => { S.oneHitAt = 0; if (!on && !S.toggles.superpick) restoreOneHit(); } },
        { t: 'act', label: 'Vacuum Shards & Items', sub: 'Pull nearby items and shards in front of you', act: () => actVacuum() },
        { t: 'sec', label: 'ECONOMY' },
        { t: 'tog', id: 'infcoins', label: 'Infinite Coins & Bolts', sub: 'Add a huge amount of coins and bolts', act: (on) => {
          if (on) { grantDev('AddCoins', 'coins'); grantDev('AddBolts', 'bolts'); }
        } },
        { t: 'act', label: '+10,000 Coins & Bolts', sub: 'Add 10,000 of each', act: () => {
          grantDev('AddCoins', 'coins', 10000); grantDev('AddBolts', 'bolts', 10000);
        } },
        { t: 'sec', label: 'CAVE' },
        { t: 'tog', id: 'cavedark', label: 'Remove Cave Darkness', sub: 'Bright light, no fog', act: () => toggleLightAct() },
        { t: 'tog', id: 'headlamp', label: 'Super Headlamp (90m)', sub: 'Make your lamp 90 meters long', act: (on) => {
          S.lampAt = 0; if (!on) restoreHeadlamp(); say(on ? 'headlamp on' : 'headlamp off');
        } },
        { t: 'tog', id: 'oretracers', label: 'Ore & Crystal Tracers', sub: 'Lines to ore and crystal nodes' },
        { t: 'sec', label: 'SPAWN' },
        { t: 'act', label: 'Spawn Pocket Black Hole', sub: 'Use the PocketBlackHole prefab or SpawnItem hooks', act: () => spawnSpecial('Pocket Black Hole', prefabOfClass('PocketBlackHole', 'Prefab'), ['PocketBlackHole', 'Pocket Black Hole', 'pocketBlackHole']) },
        { t: 'act', label: 'Spawn Soul Scythe', sub: 'Use the SpawnItem hooks', act: () => spawnSpecial('Soul Scythe', prefabOfClass('SoulScythe', 'Prefab'), ['SoulScythe', 'Soul Scythe', 'scythe', 'Scythe']) },
        { t: 'act', label: 'Spawn Owner Ban Hammer', sub: 'Use the SpawnItem hooks', act: () => spawnSpecial('Owner Ban Hammer', prefabOfClass('GillaBanHammer', 'Prefab'), ['OwnerBanHammer', 'BanHammer', 'Ban Hammer', 'GillaBanHammer']) },
        { t: 'act', label: 'Spawn Crush Hammer', sub: 'Use the SpawnItem hooks', act: () => spawnSpecial('Crush Hammer', prefabOfClass('CrushHammer', 'Prefab'), ['CrushHammer', 'Crush Hammer']) },
        { t: 'act', label: 'Spawn Hot Dog Toy', sub: 'Use the SpawnItem hooks', act: () => spawnSpecial('Hot Dog Toy', prefabOfClass('GillaHotDog', 'Prefab'), ['HotDog', 'Hot Dog', 'HotDogToy', 'GillaHotDog']) },
        { t: 'act', label: 'Spawn Prop: ' + propName(), sub: 'Spawn the selected sandbox prop', act: () => actSpawnProp() },
        { t: 'act', label: 'Next Sandbox Prop', sub: 'Pick the next sandbox prop', act: () => nextProp() },
        { t: 'act', label: 'Spawn Metal Pickaxe', sub: 'Spawn a metal pickaxe in front', act: () => spawnItemSmart('metalPickaxe', 'Metal Pickaxe', ['metalPickaxe', 'Metal Pickaxe', 'METAL PICKAXE']) },
        { t: 'act', label: 'Spawn Wood Pickaxe', sub: 'Spawn a wood pickaxe in front', act: () => spawnItemSmart('woodPickaxe', 'Wood Pickaxe', ['woodPickaxe', 'Wood Pickaxe', 'WOOD PICKAXE']) },
        { t: 'act', label: 'Spawn Minimap Tablet', sub: 'Spawn a minimap tablet in front', act: () => spawnItemSmart('tablet', 'Minimap Tablet', ['tablet', 'Tablet', 'TABLET', 'Minimap Tablet']) },
        { t: 'act', label: 'Spawn Backpack', sub: 'Spawn a backpack in front', act: () => spawnItemSmart('backpack', 'Backpack', ['backpack', 'Backpack', 'BACKPACK']) },
        { t: 'act', label: 'Spawn Bear Trap', sub: 'Spawn a bear trap in front', act: () => spawnItemSmart('bearTrap', 'Bear Trap', ['bearTrap', 'Bear Trap', 'BEAR TRAP']) },
        { t: 'act', label: 'Spawn Monster Egg', sub: 'Use the SpawnItem hooks for an egg', act: () => spawnItemSmart('', 'Monster Egg', ['egg', 'Egg', 'EGG', 'monsterEgg', 'Monster Egg', 'MONSTER EGG']) },
        { t: 'act', label: 'Spawn Fuse at FuseBox', sub: 'Call GillaFuseBox.MakeFuse on the fuse boxes', act: () => spawnFuse() },
        { t: 'act', na: true, label: 'Load Cave & Backrooms', sub: 'Needs native scene loading' }
      ]
    };
  }
  function pPhysics() {
    return {
      title: 'Physics Mods',
      rows: [
        { t: 'sec', label: 'TRACERS' },
        { t: 'tog', id: 'montracers', label: 'Monster Tracers (Red)', sub: 'Red lines to every monster' },
        { t: 'tog', id: 'monpillars', label: 'Monster ESP Pillars', sub: 'Red pillars above monsters' },
        { t: 'tog', id: 'rigtracers', label: 'Player & Rig Tracers', sub: 'Cyan lines to players and rigs' },
        { t: 'tog', id: 'oretracers', label: 'Ore & Crystal Tracers', sub: 'Orange lines to ore nodes' },
        { t: 'sec', label: 'LIGHT' },
        { t: 'tog', id: 'fullbright', label: 'Fullbright + No Fog', sub: 'Bright light and no fog', act: () => toggleLightAct() },
        { t: 'tog', id: 'sonar', label: 'Sonar Wallhack Pulse', sub: 'White pulse lines to every target', act: () => { S.sonarNext = 0; S.sonarUntil = 0; } },
        { t: 'sec', label: 'WORLD' },
        { t: 'act', label: 'Time Slow 0.3', sub: 'Slow the game clock', act: () => timeScale(0.3) },
        { t: 'act', label: 'Time Fast 2.0', sub: 'Speed up the game clock', act: () => timeScale(2.0) },
        { t: 'act', label: 'Time Normal 1.0', sub: 'Reset the game clock', act: () => timeScale(1.0) }
      ]
    };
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
  function turnOff(id) {
    const offAct = {
      noclip: () => { S.toggles.noclip = false; applyNoclip(false); },
      plat: () => { S.toggles.plat = false; dropPlatforms(); },
      longarms: () => { S.toggles.longarms = false; restoreArmStretch(); },
      gravlow: () => gravLowAct(false),
      gravzero: () => gravZeroAct(false),
      speedboost: () => setSpeedPreset('normal'),
      mega: () => setSpeedPreset('normal'),
      supermode: () => applySuperMode(false),
      superjump: () => superJumpToggle(false),
      ore1hit: () => { S.toggles.ore1hit = false; if (!S.toggles.superpick) restoreOneHit(); },
      superpick: () => { S.toggles.superpick = false; if (!S.toggles.ore1hit) restoreOneHit(); },
      grabreach: () => grabReachToggle(false),
      pvp: () => pvpToggle(false),
      voice: () => voiceBoost(false),
      godmode: () => godModeToggle(false),
      ownmenu: () => ownerMenuToggle(false),
      ownroom: () => ownerRoomToggle(false),
      unlockcos: () => unlockCosmetics(false),
      freeshop: () => freeShopToggle(false),
      dynfast: () => { S.toggles.dynfast = false; restoreDynamite(); },
      punch: () => punchToggle(false),
      freezemon: () => { S.toggles.freezemon = false; restoreFrozen(); },
      esp: () => { S.toggles.esp = false; restoreEsp(); },
      nametags: () => { S.toggles.nametags = false; clearTags(); },
      cavedark: () => { S.toggles.cavedark = false; toggleLightAct(); },
      fullbright: () => { S.toggles.fullbright = false; toggleLightAct(); },
      headlamp: () => { S.toggles.headlamp = false; restoreHeadlamp(); }
    };
    if (offAct[id]) { offAct[id](); say('off ' + (TOG_LABEL[id] || id)); if (S.open && !S.dead) refresh(); return; }
    if (S.toggles[id]) {
      S.toggles[id] = false;
      if (GUN_IDS.indexOf(id) >= 0) S.gunHold = null;
      say('off ' + (TOG_LABEL[id] || id));
      if (S.open && !S.dead) refresh();
    }
  }
  function pPlayer() {
    return {
      title: 'Player Mods',
      rows: [
        { t: 'sec', label: 'SURVIVAL' },
        { t: 'tog', id: 'godmode', label: 'Godmode (No Death)', sub: 'Set the GillaDevTools GodMode field', act: (on) => godModeToggle(on) },
        { t: 'tog', id: 'antioom', label: 'Anti-OOM / Anti-Pit', sub: 'Return to your last safe spot on a deep fall' },
        { t: 'tog', id: 'ownmenu', label: 'Unlock Built-In Menu', sub: 'Grant owner tools and open the owner menu', act: (on) => ownerMenuToggle(on) },
        { t: 'tog', id: 'unlockcos', label: 'Unlock All Cosmetics', sub: 'Call the game UnlockAllSkins hook', act: (on) => unlockCosmetics(on) },
        { t: 'act', label: '+10,000 Level XP', sub: 'Call GillaDevTools.SetLevel', act: () => {
          const kd = kcls('GillaDevTools');
          const mm = kd ? G.meth(kd, 'SetLevel', 1) : null;
          if (!mm) { bad('level xp'); return; }
          const cur = gcall(kd, 'get_Level', 0);
          const lv = (cur && cur.ok && cur.r && !cur.r.isNull()) ? G.int(cur.r) : 0;
          G.callSafe(mm, null, [numArg(mm, 0, lv + 10000)]);
          if (LAST_THREW) { const ins = instancesOf(kd); if (ins.length) G.callSafe(mm, ins[0], [numArg(mm, 0, lv + 10000)]); }
          if (LAST_THREW) bad('level xp'); else say('level +10000');
        } },
        { t: 'act', label: 'Complete & Claim Quests', sub: 'Call the GillaQuests Claim hooks', act: () => actQuests() },
        { t: 'tog', id: 'ownroom', label: 'Bypass Staff / Key Doors', sub: 'Open staff-only proximity doors', act: (on) => ownerRoomToggle(on) },
        { t: 'tog', id: 'superpick', label: 'Super Pickaxe & 1-Hit', sub: 'Set the pickaxe hitsPerOre field to 1', act: (on) => { S.oneHitAt = 0; if (!on && !S.toggles.ore1hit) restoreOneHit(); } },
        { t: 'tog', id: 'dynfast', label: 'Infinite / Fast Dynamite', sub: 'Short dynamite fuse time', act: (on) => {
          S.dynAt = 0; if (!on) restoreDynamite(); say(on ? 'fast dynamite on' : 'fast dynamite off');
        } },
        { t: 'tog', id: 'grabreach', label: 'Big Grab Reach (4x)', sub: 'Make the hand grab colliders 4x bigger', act: (on) => grabReachToggle(on) },
        { t: 'tog', id: 'punch', label: 'Punch Everywhere', sub: 'Grant the punch power everywhere', act: (on) => punchToggle(on) },
        { t: 'tog', id: 'swimb', label: 'Clear Water & Swim Boost', sub: 'Float up while GillaCaveWater says you are in water', act: (on) => { S.swimAt = 0; say(on ? 'swim boost on' : 'swim boost off'); } },
        { t: 'act', label: 'Shatter All Glass', sub: 'Call DropShards on every glass pane', act: () => {
          const kg = kcls('GillaGlass');
          if (!kg) { bad('glass'); return; }
          const list = instancesOf(kg);
          const ms = classMethodList(kg);
          let mm = null;
          for (let i = 0; i < ms.length; i++) {
            const c = ms[i];
            if (c.argc === 0 && /^(DropShards|Break|Shatter|Smash)$/i.test(c.name)) { mm = c.mm; break; }
          }
          if (!list.length || !mm) { bad('glass'); return; }
          let n = 0;
          for (let i = 0; i < list.length; i++) { G.callSafe(mm, list[i], []); if (!LAST_THREW) n++; }
          say(n ? ('shattered ' + n) : 'n/a glass');
        } },
        { t: 'act', label: 'Toggle Native Freecam', sub: 'Enter or leave the game freecam', act: () => freecamToggle() },
        { t: 'act', label: 'Mute All Boomboxes', sub: 'Mute every GillaBoombox in the map', act: () => muteBoomboxes() },
        { t: 'tog', id: 'pvp', label: 'Sandbox PvP Everywhere', sub: 'Move and enlarge the GillaSandbox PvP zone', act: (on) => pvpToggle(on) },
        { t: 'tog', id: 'voice', label: 'Voice Boost (3.5x)', sub: 'Raise GillaVoiceVolume percent to 350', act: (on) => voiceBoost(on) },
        { t: 'sec', label: 'HOST' },
        { t: 'tog', id: 'freeshop', label: 'Free Shop', sub: 'Set the FreeShop field', act: (on) => freeShopToggle(on) },
        { t: 'act', label: 'Restore Owner + Prefs', sub: 'Undo owner grants and saved coin edits', act: () => {
          const pn = resetOwner(); say('owner reset' + (pn ? ' p' + pn : '')); refresh();
        } }
      ]
    };
  }
  function pItems() {
    const pa = Number(S.aimPitch) || 0, ya = Number(S.aimYaw) || 0;
    return {
      title: 'Item Mods',
      rows: [
        { t: 'sec', label: 'CLIENT' },
        { t: 'act', label: 'Super Mode: ' + (S.supermode ? 'ON' : 'OFF'), sub: 'Turn on the main cheats together', act: () => applySuperMode(!S.supermode) },
        { t: 'cyc', label: 'Fly Speed: ' + (Number(S.flySpeed) || 11), pill: String(Number(S.flySpeed) || 11), sub: 'Speed for 6DoF fly and jetpack', act: () => {
          const opts = [6, 11, 18, 26];
          const i = opts.indexOf(Number(S.flySpeed) || 11);
          S.flySpeed = opts[(i + 1) % opts.length];
          say('fly speed ' + S.flySpeed);
          refresh();
        } },
        { t: 'sec', label: 'POINTER' },
        { t: 'act', label: 'Pointer Pitch Up (+4)', sub: 'Tilt the menu pointer up 4 degrees', act: () => aimNudge(4, 0) },
        { t: 'act', label: 'Pointer Pitch Dn (-4)', sub: 'Tilt the menu pointer down 4 degrees', act: () => aimNudge(-4, 0) },
        { t: 'act', label: 'Pointer Yaw Left (-4)', sub: 'Turn the menu pointer left 4 degrees', act: () => aimNudge(0, -4) },
        { t: 'act', label: 'Pointer Yaw Right (+4)', sub: 'Turn the menu pointer right 4 degrees', act: () => aimNudge(0, 4) },
        { t: 'act', label: 'Reset Aim (P:' + pa + ' Y:' + ya + ')', sub: 'Reset the pointer aim and recenter the panel', act: () => {
          S.aimPitch = 0; S.aimYaw = 0;
          if (placePanel()) say('aim reset'); else bad('camera');
          refresh();
        } },
        { t: 'act', na: true, label: 'Mount: Left Wrist', sub: 'Panel stays fixed in world space' },
        { t: 'sec', label: 'HELP' },
        { t: 'act', label: 'Replay Tutorial / Help', sub: 'How Golden Client works', act: () => go('help') },
        { t: 'act', label: 'Open Settings', sub: 'Theme, panel size, input and diagnostics', act: () => go('set') }
      ]
    };
  }
  function pSet() {
    const acc = ACCENTS[S.accent] || ACCENTS[0];
    return {
      title: 'Settings',
      rows: [
        { t: 'sec', label: 'LOOK' },
        { t: 'cyc', label: 'Theme: ' + (S.theme === 'dark' ? 'Dark' : 'Light'), pill: S.theme === 'dark' ? 'DARK' : 'LIGHT', sub: 'Matches the Golden Eyes app', act: () => { S.theme = S.theme === 'dark' ? 'light' : 'dark'; refresh(); } },
        { t: 'cyc', label: 'Accent: ' + acc.name, pill: acc.name, sub: 'App accent color', act: () => { S.accent = (S.accent + 1) % ACCENTS.length; refresh(); } },
        { t: 'cyc', label: 'Text Size: ' + (S.tsize ? 'Large' : 'Normal'), pill: S.tsize ? 'LARGE' : 'NORMAL', sub: 'Menu text size', act: () => { S.tsize = S.tsize ? 0 : 1; refresh(); } },
        { t: 'cyc', label: 'Panel Size: ' + (S.panelScale > 1.1 ? 'Large' : 'Standard'), pill: S.panelScale > 1.1 ? 'LARGE' : 'STD', sub: 'World panel scale', act: () => { setPanelScale(S.panelScale > 1.1 ? 1 : 1.4); refresh(); } },
        { t: 'act', label: 'Recenter Panel', sub: 'Put the panel back in front of you', act: () => { if (placePanel()) say('recentered'); else bad('camera'); refresh(); } },
        { t: 'sec', label: 'INPUT' },
        { t: 'act', label: 'Input: ' + BSRC, sub: 'Controller input source', act: () => say('input ' + BSRC) },
        { t: 'sec', label: 'DIAGNOSTICS' },
        { t: 'act', label: 'Dump Hooks', sub: 'Save game classes and hooks to a file', act: () => dumpHooks() },
        { t: 'act', label: 'Copy Last Hooks', sub: 'Copy the last hook dump', act: () => copyLastHooks() },
        { t: 'act', label: 'Dump Classes', sub: 'Send class names to the log', act: () => dumpClasses() },
        { t: 'act', label: 'Dump Targets', sub: 'List current target players', act: () => {
          const list = targets(true);
          send('[gilla] targets=' + list.length);
          for (const it of list.slice(0, 12)) send('[gilla:target] ' + it.name + ' class=' + it.cn);
          say('targets ' + list.length);
        } },
        { t: 'act', label: 'Report Status', sub: 'Send menu state to the log', act: () => {
          const cs = candidates();
          send('[gilla] status input=' + BSRC + ' classes=' + cs.length + ' root=' + !!ensureRoot() + ' rb=' + !!playerRb() + ' targets=' + targets(true).length + ' esp=' + (S.tinted.size) + ' tags=' + S.tags.size + ' noclip=' + S.noclipCols.length + ' state=' + hookState());
          say('reported');
        } },
        { t: 'act', label: 'Rescan Classes', sub: 'Reload the game class list', act: () => { refreshImages(); S.tgtAt = 0; const c = candidates().length; say('classes ' + c); refresh(); } },
        { t: 'sec', label: 'DANGER' },
        { t: 'act', danger: true, label: 'Panic', sub: 'Turn every mod off and restore', act: () => panic() },
        { t: 'act', danger: true, label: 'Unload', sub: 'Remove Golden Client from the game', act: () => globalThis.__GILLAMENU.dispose() },
        { t: 'note', label: 'Golden Client ' + VERSION + ' · WVR menu port for Gilla' }
      ]
    };
  }
  function pActive() {
    const rows = [{ t: 'sec', label: 'ENABLED MODS' }];
    const ids = Object.keys(S.toggles);
    let n = 0;
    for (let i = 0; i < ids.length; i++) {
      const id = ids[i];
      if (!S.toggles[id]) continue;
      n++;
      rows.push({ t: 'act', label: TOG_LABEL[id] || id, sub: 'Tap to turn off', pill: 'OFF', act: () => turnOff(id) });
    }
    if (!n) rows.push({ t: 'note', label: 'No mods are on. Open a category and turn some on.' });
    return { title: 'Enabled Mods', rows: rows };
  }
  function pHelp() {
    return {
      title: 'Help',
      rows: [
        { t: 'sec', label: 'HOW TO USE' },
        { t: 'note', label: 'Start / X opens and closes Golden Client.' },
        { t: 'note', label: 'Point at a card and press RT / A to use it.' },
        { t: 'note', label: 'Hold LG or RG to scroll the list.' },
        { t: 'note', label: 'Press both sticks together to panic.' },
        { t: 'sec', label: 'PAGES' },
        { t: 'note', label: 'HOME has every mod category.' },
        { t: 'note', label: 'MOVE, VISUAL, PLAYER and SETTINGS are on the bottom bar.' },
        { t: 'note', label: 'ENABLED MODS shows every mod that is on.' },
        { t: 'note', label: 'Rows with N/A are WVR mods that are not available yet.' },
        { t: 'sec', label: 'NOTES' },
        { t: 'note', label: 'Golden Client ' + VERSION + ' · WVR menu port for Gilla.' },
        { t: 'note', label: 'All hooks use Gilla game classes and redraw each tick.' }
      ]
    };
  }
  const PAGES = { home: pHome, move: pMove, morph: pMorph, visual: pVisual, lab: pLab, physics: pPhysics, player: pPlayer, items: pItems, set: pSet, active: pActive, help: pHelp };
  function go(p) { S.page = p; S.scroll = 0; S.hover = -1; refresh(); }

  // ------------------------------------------------------------------- render
  function hoverPaint() {
    for (let i = 0; i < S.rows.length; i++) {
      const r = S.rows[i];
      if (!r.inner) continue;
      const want = i === S.hover ? r.hot : r.base;
      if (r.hotNow !== want) { r.hotNow = want; tint(r.inner, want, 1); }
    }
  }
  function render() {
    if (!S.panel || S.dead) return;
    tint(S.bg, T().bg, 0.97);
    clearTracked();
    S.content = S.panel.t;
    S.viewTop = PH / 2 - 0.106;
    S.viewBot = -PH / 2 + 0.066;
    const T_ = T();
    const page = (PAGES[S.page] || pHome)();
    uText(String(page.title || '').slice(0, 34), tfs(30), T_.ink, -PW / 2 + 0.012, 0.156, 0.003, 3, 0);
    uBar(-PW / 2 + 0.012, 0.132, 0.034, 0.002, T_.accent, 1, 0.003, 'gc_headline');
    drawNav();
    drawRows(page.rows || []);
    arrows();
    drawTopBar();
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
    const o = posOfT(src), f = aimedDir(src);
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
      if (!(w.w > 0) || !(w.h > 0)) continue;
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
    G.callSafe(m.setPos, S.panel.t, [G.vec(o.x + f.x * 0.62, o.y + f.y * 0.62, o.z + f.z * 0.62)]);
    if (LAST_THREW) return false;
    G.callSafe(m.setFwd, S.panel.t, [G.vec(f.x, f.y, f.z)]);
    return !LAST_THREW;
  }

  // -------------------------------------------------------------------- panic
  function panic() {
    try { applyNoclip(false); } catch (e) {}
    try { dropPlatforms(); } catch (e) {}
    try { restoreArmStretch(); } catch (e) {}
    try { restoreApeScale(); } catch (e) {}
    try { restoreFrozen(); } catch (e) {}
    try { restoreDynamite(); } catch (e) {}
    try { restoreHeadlamp(); } catch (e) {}
    try { applyLightState(false, true); } catch (e) {}
    try { clearAllLines(); } catch (e) {}
    try { freecamLeave(true); } catch (e) {}
    try { if (m.ts) G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    try { restoreEsp(); } catch (e) {}
    try { clearTags(); } catch (e) {}
    try { resetOwner(); } catch (e) {}
    try { restorePunch(); } catch (e) {}
    try { restoreOneHit(); } catch (e) {}
    try { restoreGrabReach(); } catch (e) {}
    try { restorePvp(); } catch (e) {}
    try { restoreVoice(); } catch (e) {}
    try { clearSpawned(); } catch (e) {}
    try { restoreSuperJump(); } catch (e) {}
    S.toggles = { antioom: false };
    try { resetSpeed(); } catch (e) {}
    try { resetMove(); } catch (e) {}
    S.toggles = { antioom: false };
    S.portal = null;
    S.flySpeed = 11; S.armReach = 2.5; S.armWarned = false;
    S.antiPos = null; S.antiAt = 0; S.fxAt = 0; S.sonarNext = 0; S.sonarUntil = 0; S.linesAt = {};
    S.hands = null; S.handsKey = ''; S.handsAt = 0; S.armSync = {}; S.armOn = false; S.armKey = ''; S.armAt = 0;
    S.gunHold = null; S.aimPitch = 0; S.aimYaw = 0; S.oneHitFd = null; S.oneHitAt = 0; S.swimAt = 0;
    S.checkpoint = null; S.noclipKey = ''; S.noclipCols = []; S.platAt = 0; S.tgtAt = 0;
    S.supermode = false; S.speedOut = null;
    say('panic');
    if (S.open && !S.dead) refresh();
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
      S.hover = -1;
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
        S.statusTop = null;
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
          if (row.kind === 'sld' && row.def) S.dragKey = row.def.key;
          else if (row.act && now - S.clickAt > CLICK_MS) {
            S.clickAt = now;
            try { row.act(); } catch (e) { reportErr(e); }
            if (S.dead) return;
          }
        }
      }
      if (click && S.dragKey && !isNaN(p.lx)) {
        let row = null;
        for (const r of S.rows) if (r.kind === 'sld' && r.def && r.def.key === S.dragKey) { row = r; break; }
        if (row && row.sld) {
          const frac = clamp((p.lx - row.sld.x0) / row.sld.barW, 0, 1);
          const fw = Math.max(row.sld.barW * frac, 0.004);
          if (row.sld.fill) {
            G.callSafe(m.scale, row.sld.fill.t, [G.vec(fw, 0.006, 1)]);
            G.callSafe(m.setLpos, row.sld.fill.t, [G.vec(row.sld.x0 + fw / 2, row.sld.y, -0.005)]);
          }
          if (row.def.act) { try { row.def.act(frac); } catch (e) { reportErr(e); } }
          if (row.vtx && row.vtx.tm) G.callSafe(m.tText, row.vtx.tm, [jstr(row.def.fmt ? row.def.fmt(frac) : Math.round(frac * 100) + '%')]);
          if (!S.open || S.dead) return;
        }
      }
      S.hold = click;
      if (!click) {
        if (S.dragKey) { S.dragKey = null; if (S.open && !S.dead) refresh(); }
      }

      if (!click && now - (S.scrollAt || 0) >= 140) {
        const up = held('lg'), dn = held('rg');
        if (up || dn) {
          S.scrollAt = now;
          const ns = clamp(S.scroll + (dn ? STEP : -STEP), 0, S.maxScroll);
          if (ns !== S.scroll) { S.scroll = ns; refresh(); }
        }
      }
      if (now - (S.statusTickAt || 0) >= 350) {
        S.statusTickAt = now;
        topStatusNow();
      }
    } else {
      S.hold = false;
      S.dragKey = null;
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
    const closed = !S.open;
    if (closed) {
      if (S.toggles.fly6) flyTick('lt'); else flyLt = false;
      if (S.toggles.jetpack) flyTick('rg'); else flyRg = false;
      if (S.toggles.grapple && !(S.toggles.fly6 && held('lt'))) tickGrapple();
      if (S.toggles.portals) tickPortals();
    } else {
      S.keys.portL = held('lt');
      S.keys.portR = held('rt');
      flyLt = false; flyRg = false;
    }
    try { tickGuns(now, closed); } catch (e) { reportErr(e); }
    if (S.gravMode !== 'normal' || (S.gravApplied && S.gravApplied !== 'normal')) applyGravity(false);
    tickNoclip();
    try { tickOwner(now); } catch (e) { reportErr(e); }
    if (S.toggles.glide && closed) tickGlide();
    if (S.speed > 1.001 || S.speedApplied > 1.001) tickSpeed();
    if (S.toggles.plat && closed && (held('lg') || held('rg'))) platformTick(now);
    try { tickLongArms(now); } catch (e) { reportErr(e); }
    try { tickLight(now); } catch (e) { reportErr(e); }
    try { headLampTick(now); } catch (e) { reportErr(e); }
    try { monsterFreezeTick(now); } catch (e) { reportErr(e); }
    try { tickOrbit(now); } catch (e) { reportErr(e); }
    try { tickSpin(now); } catch (e) { reportErr(e); }
    try { tickWorldFx(now); } catch (e) { reportErr(e); }
    try { tickAntiPit(now); } catch (e) { reportErr(e); }
    try { tickDynamite(now); } catch (e) { reportErr(e); }
    try { tickSwim(now); } catch (e) { reportErr(e); }
    try { tickOneHit(now); } catch (e) { reportErr(e); }
    try { tickReapply(now); } catch (e) { reportErr(e); }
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
    for (const f of FONTS.values()) { try { G.callSafe(m.destroy, null, [f]); } catch (e) {} }
    FONTS.clear();
    try { if (S.bg) kill1(S.bg); } catch (e) {}
    try { if (S.panel) kill1(S.panel); } catch (e) {}
    S.panel = null; S.bg = null; S.content = null; S.statusTop = null;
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
  send('[gilla] GOLDEN CLIENT ' + VERSION + ' up, input ' + BSRC + ' classes=' + cs0.length + ' ownerHooks=' + (kcls('GillaOwnerTools') ? 'yes' : 'no'));
  }

  boot();
})();
