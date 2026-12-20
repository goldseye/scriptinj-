// ============================================================================
//  WARDRAFT v1.5  —  adaptive VR panel + metadata-verified IL2CPP hooks
//  loader: goldseye/scriptinj-    install: src/main/assets/presets/Wardraft.js
// ============================================================================
//  Hook classes and signatures below were verified from the WARDRAFT 1.0.0
//  APK global-metadata.dat (IL2CPP v31): PlayerCombatState, GunData, GunRecoil,
//  Magazine, TubeMagazine, ItemNetwork/ItemPrefabLibrary, ArsenalStore,
//  HubVerdicts and related classes. Runtime scans only supply catalog/prefab
//  fallbacks. WARDRAFT 1.0.0 has no client-side kick method in its metadata.
//  Movement, rig and ESP toggles are restored by PANIC. Weapon writes stop on panic.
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
  if (globalThis.__WARDRAFT) { try { globalThis.__WARDRAFT.dispose(); } catch (e) {} }

  const PW = 0.40, PH = 0.30, ROW_H = 0.026, ROW_GAP = 0.002;
  const ROWS = 5, VIEW_H = ROWS * ROW_H + (ROWS - 1) * ROW_GAP;
  const STEP = ROW_H + ROW_GAP, CLICK_MS = 130, VERSION = 'v1.5';
  const CHAR_SIZE = 0.0028;
  const PTR64 = Process.pointerSize === 8;
  const BOX = PTR64 ? 0x10 : 0x8;
  const STRLEN = PTR64 ? 0x10 : 0x8, STRCH = STRLEN + 4;
  const ARRLEN = PTR64 ? 0x18 : 0xc, ARR0 = PTR64 ? 0x20 : 0x10;
  const LIST_W = PW - 0.06;
  const TOUCH_R = 0.85, TOUCH_CD = 450, AIM_DEG = 13, AIM_MAX = 30, AIM_CD = 350;
  const ESP_COLS = [
    { name: 'PINK', hex: '#FF1AD9', r: 1, g: 0.1, b: 0.85 },
    { name: 'CYAN', hex: '#00F0FF', r: 0, g: 0.94, b: 1 },
    { name: 'LIME', hex: '#7CFF00', r: 0.49, g: 1, b: 0 },
    { name: 'GOLD', hex: '#FFD400', r: 1, g: 0.83, b: 0 }
  ];
  // Unity KeyCode.JoystickButton0 is 350; 357 is Start on Oculus Touch.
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
    imgCount: nf('il2cpp_image_get_class_count', 'uint32', ['pointer']),
    imgClass: nf('il2cpp_image_get_class', 'pointer', ['pointer', 'uint32']),
    imgName: nf('il2cpp_image_get_name', 'pointer', ['pointer']),
    clsName: nf('il2cpp_class_from_name', 'pointer', ['pointer', 'pointer', 'pointer']),
    kName: nf('il2cpp_class_get_name', 'pointer', ['pointer']),
    kNs: nf('il2cpp_class_get_namespace', 'pointer', ['pointer']),
    kParent: nf('il2cpp_class_get_parent', 'pointer', ['pointer']),
    mFrom: nf('il2cpp_class_get_method_from_name', 'pointer', ['pointer', 'pointer', 'int']),
    meths: nf('il2cpp_class_get_methods', 'pointer', ['pointer', 'pointer']),
    mName: nf('il2cpp_method_get_name', 'pointer', ['pointer']),
    mPar: nf('il2cpp_method_get_param_count', 'uint32', ['pointer']),
    mParam: nf('il2cpp_method_get_param', 'pointer', ['pointer', 'uint32']),
    mRet: nf('il2cpp_method_get_return_type', 'pointer', ['pointer']),
    mFlags: nf('il2cpp_method_get_flags', 'uint32', ['pointer', 'pointer']),
    fFrom: nf('il2cpp_class_get_field_from_name', 'pointer', ['pointer', 'pointer']),
    fOff: nf('il2cpp_field_get_offset', 'int32', ['pointer']),
    fName: nf('il2cpp_field_get_name', 'pointer', ['pointer']),
    fType: nf('il2cpp_field_get_type', 'pointer', ['pointer']),
    fFlags: nf('il2cpp_field_get_flags', 'int32', ['pointer']),
    fStatic: nf('il2cpp_field_static_get_value', 'void', ['pointer', 'pointer']),
    flds: nf('il2cpp_class_get_fields', 'pointer', ['pointer', 'pointer']),
    invoke: nf('il2cpp_runtime_invoke', 'pointer', ['pointer', 'pointer', 'pointer', 'pointer']),
    clsType: nf('il2cpp_class_get_type', 'pointer', ['pointer']),
    typeObj: nf('il2cpp_type_get_object', 'pointer', ['pointer']),
    strNew: nf('il2cpp_string_new', 'pointer', ['pointer']),
    threadAttach: nf('il2cpp_thread_attach', 'pointer', ['pointer']),
    objNew: nf('il2cpp_object_new', 'pointer', ['pointer']),
    objInit: nf('il2cpp_runtime_object_init', 'void', ['pointer']),
    arrNew: nf('il2cpp_array_new', 'pointer', ['pointer', 'size_t']),
    tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
    tClass: nf('il2cpp_class_from_il2cpp_type', 'pointer', ['pointer']),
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
      try { send('[wd] init failed (' + initTries + '): ' + e); } catch (e2) {}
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
  // Frida callbacks run on a native thread that is not known to IL2CPP yet.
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
  function cRead(p) {
    try { return p && !p.isNull() ? (p.readUtf8String() || '') : ''; } catch (e) { return ''; }
  }
  // Unity methods take managed System.String objects, not C strings.
  function jstr(s) {
    try {
      const p = F.strNew(cstr(s));
      return p && !p.isNull() ? p : null;
    } catch (e) { return null; }
  }
  function il2Str(p, max) {
    try {
      if (!p || p.isNull()) return '';
      const len = p.add(STRLEN).readS32();
      const lim = max || 256;
      if (len <= 0 || len > lim) return '';
      return p.add(STRCH).readUtf16String(len) || '';
    } catch (e) { return ''; }
  }

  const IMGS = (() => {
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
    return out;
  })();

  const CC = new Map();
  function cls(ns, name) {
    const k = ns + '|' + name;
    if (CC.has(k)) return CC.get(k);
    let r = null;
    for (const im of IMGS) {
      let c = null;
      try { c = F.clsName(im, cstr(ns), cstr(name)); } catch (e) { c = null; }
      if (c && !c.isNull()) { r = c; break; }
    }
    CC.set(k, r);
    return r;
  }
  function kNameOf(k) { try { return k && F.kName ? cRead(F.kName(k)) : ''; } catch (e) { return ''; } }
  function kNsOf(k) { try { return k && F.kNs ? cRead(F.kNs(k)) : ''; } catch (e) { return ''; } }

  const G = {};
  const SCR = Memory.alloc(1024);
  const EXC = Memory.alloc(Process.pointerSize);
  let LAST_THREW = false;
  let ring = 0;
  const MC = new Map(), TYPES = new Map(), RTC = new Map();
  // A fresh 16-byte slot for each value argument, so two arguments in one call
  // never share the same scratch memory.
  function slot() { return SCR.add(256 + (ring++ % 48) * 16); }
  G.b8 = (v) => { const p = slot(); p.writeU32(0); p.writeU8(v ? 1 : 0); return p; };
  G.f32 = (v) => { const p = slot(); p.writeFloat(v); return p; };
  G.f64 = (v) => { const p = slot(); p.writeDouble(v); return p; };
  G.i32 = (v) => { const p = slot(); p.writeS32(v); return p; };
  G.i64 = (v) => { const p = slot(); p.writeS64(Math.trunc(v)); return p; };
  const ZERO64 = Memory.alloc(64);
  ZERO64.writeByteArray(new Array(64).fill(0));
  G.zero64 = () => ZERO64;
  G.vec = (x, y, z) => { const p = slot(); p.writeFloat(x); p.add(4).writeFloat(y); p.add(8).writeFloat(z); return p; };
  G.quat = (x, y, z, w) => { const p = slot(); p.writeFloat(x); p.add(4).writeFloat(y); p.add(8).writeFloat(z); p.add(12).writeFloat(w); return p; };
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
  // Unity APIs such as FindObjectsOfType and GetComponent take a System.Type object.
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
      if (!p || p.isNull() || !F.tClass) return '';
      const k = F.tClass(p);
      return k && !k.isNull() ? kNameOf(k) : '';
    } catch (e) { return ''; }
  }
  function isIntType(tc) {
    return tc === 0x03 || (tc >= 0x04 && tc <= 0x0b) || tc === 0x18 || tc === 0x19 || tc === 0x55;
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

  const TR = cls('UnityEngine', 'Transform'), GO = cls('UnityEngine', 'GameObject'),
        UO = cls('UnityEngine', 'Object'), RN = cls('UnityEngine', 'Renderer'),
        MT = cls('UnityEngine', 'Material'), CM = cls('UnityEngine', 'Camera'),
        RB = cls('UnityEngine', 'Rigidbody'), CO = cls('UnityEngine', 'Collider'),
        CCc = cls('UnityEngine', 'CharacterController'),
        FT = cls('UnityEngine', 'Font'), TM = cls('UnityEngine', 'TextMesh'),
        TI = cls('UnityEngine', 'Time'), IN = cls('UnityEngine', 'Input'),
        CP = cls('UnityEngine', 'Component'),
        OVR = cls('', 'OVRInput'),
        OVRH = cls('', 'OVRHand') || cls('OVR', 'OVRHand');

  if (!TR || !GO || !UO) throw new Error('unity missing');

  const M = {
    find: G.meth(UO, 'FindObjectsOfType', 1), name: G.meth(UO, 'get_name', 0),
    setName: G.meth(UO, 'set_name', 1), destroy: G.meth(UO, 'Destroy', 1),
    go: G.meth(CP, 'get_gameObject', 0), tr: G.meth(CP, 'get_transform', 0),
    goTr: G.meth(GO, 'get_transform', 0),
    childCount: G.meth(TR, 'get_childCount', 0), child: G.meth(TR, 'GetChild', 1),
    comp: G.meth(GO, 'GetComponent', 1), compC: G.meth(CP, 'GetComponent', 1),
    compChild: G.meth(CP, 'GetComponentInChildren', 1),
    pos: G.meth(TR, 'get_position', 0), setPos: G.meth(TR, 'set_position', 1),
    lpos: G.meth(TR, 'get_localPosition', 0), setLpos: G.meth(TR, 'set_localPosition', 1),
    fwd: G.meth(TR, 'get_forward', 0), setFwd: G.meth(TR, 'set_forward', 1),
    up: G.meth(TR, 'get_up', 0), right: G.meth(TR, 'get_right', 0),
    parent: G.meth(TR, 'get_parent', 0), setParent: G.meth(TR, 'SetParent', 2),
    scale: G.meth(TR, 'set_localScale', 1),
    prim: G.meth(GO, 'CreatePrimitive', 1), active: G.meth(GO, 'SetActive', 1),
    addComp: G.meth(GO, 'AddComponent', 1),
    mat: G.meth(RN, 'get_material', 0), mats: G.meth(RN, 'get_materials', 0),
    col: G.meth(MT, 'set_color', 1), colGet: G.meth(MT, 'get_color', 0),
    colGetName: G.meth(MT, 'GetColor', 1), hasProp: G.meth(MT, 'HasProperty', 1), colName: null,
    compsInChild: G.meth(CP, 'GetComponentsInChildren', 1) || G.meth(GO, 'GetComponentsInChildren', 1),
    main: G.meth(CM, 'get_main', 0), trig: G.meth(CO, 'set_isTrigger', 1),
    vel: G.meth(RB, 'set_velocity', 1), getVel: G.meth(RB, 'get_velocity', 0), kin: G.meth(RB, 'set_isKinematic', 1),
    grav: G.meth(RB, 'set_useGravity', 1),
    font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
    tText: G.meth(TM, 'set_text', 1), tFont: G.meth(TM, 'set_font', 1),
    tSize: G.meth(TM, 'set_fontSize', 1), tChar: G.meth(TM, 'set_characterSize', 1),
    tAnchor: G.meth(TM, 'set_anchor', 1), tAlign: G.meth(TM, 'set_alignment', 1),
    tCol: G.meth(TM, 'set_color', 1), ts: G.meth(TI, 'set_timeScale', 1),
    key: G.meth(IN, 'GetKey', 1), setLrot: null, setRot: null, inst1: null, inst2: null, oGet: null
  };
  const m = M;
  // Classes and members verified from WARDRAFT 1.0.0 global-metadata.dat.
  const V = {};
  const VSPEC = {
    pcs: ['Wardraft.Combat', 'PlayerCombatState'],
    combatNet: ['Wardraft.Combat', 'CombatNetwork'],
    playerNames: ['Wardraft.Combat', 'PlayerNames'],
    profile: ['Wardraft.Player', 'PlayerProfile'],
    localLife: ['Wardraft.Combat', 'LocalPlayerLife'],
    playerModelNet: ['Wardraft.Network', 'PlayerModelNetwork'],
    fusionCombatNet: ['Wardraft.Network', 'FusionCombatNetwork'],
    gun: ['Wardraft.Weapons', 'Gun'],
    gunData: ['Wardraft.Weapons', 'GunData'],
    recoil: ['Wardraft.Weapons', 'GunRecoil'],
    magazine: ['Wardraft.Weapons', 'Magazine'],
    tubeMag: ['Wardraft.Weapons', 'TubeMagazine'],
    grenade: ['Wardraft.Weapons', 'Grenade'],
    itemNetwork: ['Wardraft.Network.Items', 'ItemNetwork'],
    itemLibrary: ['Wardraft.Network.Items', 'ItemPrefabLibrary'],
    networkedGun: ['Wardraft.Network.Items', 'NetworkedGun'],
    deathmatchItems: ['Wardraft.Match', 'DeathmatchItems'],
    arsenalCatalog: ['Wardraft.Arsenal', 'ArsenalCatalog'],
    arsenalStore: ['Wardraft.Arsenal', 'ArsenalStore'],
    arsenalItem: ['Wardraft.Arsenal', 'ArsenalItemDefinition'],
    bundleGrants: ['Wardraft.Arsenal', 'BundleGrants'],
    dmgProfile: ['Wardraft.Combat', 'DamageProfile'],
    hubVerdicts: ['Wardraft.Player', 'HubVerdicts'],
    backendBoot: ['Wardraft.Backend', 'BackendBoot'],
    hubVerdictLink: ['Wardraft.Network', 'HubVerdictLink']
  };
  function vcls(id) {
    if (V[id]) return V[id];
    const sp = VSPEC[id]; if (!sp) return null;
    let k = cls(sp[0], sp[1]);
    if (!k) {
      // Do not keep a negative class cache result; the game may still be loading.
      CC.delete(sp[0] + '|' + sp[1]);
      return null;
    }
    V[id] = k;
    return k;
  }
  function vm(id, name, argc) { return G.meth(vcls(id), name, argc); }
  function vf(id, name) { return G.fld(vcls(id), name); }
  // Pick overloads by name, parameter count and parameter type. Unity also has
  // string/array overloads with the same argument count.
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
  // OVRInput.Get takes (mask, controllerMask). Pick the bool Get(RawButton, Controller)
  // overload so left and right triggers, grips and sticks keep their real bit values.
  function ovrRawGet() {
    if (!OVR || !F.mParam || !F.tClass || !F.kName) return null;
    return scanMethod(OVR, 'Get', 2, (mm) => {
      if (lastReturnType(mm) !== 0x02) return false;
      let k = null; try { k = F.tClass(F.mParam(mm, 0)); } catch (e) { k = null; }
      if (!k || k.isNull()) return false;
      const cn = F.kName(k); if (!cn || cn.isNull()) return false;
      return /RawButton$/.test(cn.readUtf8String());
    });
  }
  function instMethod(argc) {
    if (!UO || !F.meths || !F.mName || !F.mPar) return null;
    const it = Memory.alloc(Process.pointerSize); it.writePointer(ptr(0));
    let fallback = null;
    for (let i = 0; i < 512; i++) {
      let mm = null; try { mm = F.meths(UO, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      let nm = ''; try { const np = F.mName(mm); nm = np && !np.isNull() ? np.readUtf8String() : ''; } catch (e) { nm = ''; }
      if (nm !== 'Instantiate') continue;
      if ((F.mPar(mm) >>> 0) !== argc) continue;
      if (!fallback) fallback = mm;
      if (!F.mParam) return mm;
      const p0 = paramClass(mm, 0);
      if (!/^(Object|GameObject|Component|MonoBehaviour)$/.test(p0)) continue;
      if (argc === 1) return mm;
      if (argc === 2 && /^Transform$/.test(paramClass(mm, 1))) return mm;
    }
    return fallback;
  }
  m.oGet = ovrRawGet();
  if (F.mParam) {
    // Font has both string and string[] overloads; Input.GetKey has KeyCode and string.
    m.font = scanMethod(FT, 'CreateDynamicFontFromOSFont', 2, (mm) => paramType(mm, 0) === 0x0e) ||
             G.meth(FT, 'CreateDynamicFontFromOSFont', 2);
    m.key = scanMethod(IN, 'GetKey', 1, (mm) => paramType(mm, 0) !== 0x0e) ||
            G.meth(IN, 'GetKey', 1);
    const sc = scanMethod(MT, 'SetColor', 2, (mm) => paramType(mm, 0) === 0x0e);
    if (sc) m.colName = sc;
    const gcn = scanMethod(MT, 'GetColor', 1, (mm) => paramType(mm, 0) === 0x0e);
    if (gcn) m.colGetName = gcn;
    const hp = scanMethod(MT, 'HasProperty', 1, (mm) => paramType(mm, 0) === 0x0e);
    if (hp) m.hasProp = hp;
    const gc = scanMethod(CP, 'GetComponentsInChildren', 1, (mm) => paramType(mm, 0) !== 0x02);
    if (gc) m.compsInChild = gc;
  }
  m.inst1 = instMethod(1);
  m.inst2 = instMethod(2);
  m.setLrot = G.meth(TR, 'set_localRotation', 1) || scanMethod(TR, 'set_localRotation', 1);
  m.setRot = G.meth(TR, 'set_rotation', 1) || scanMethod(TR, 'set_rotation', 1);

  const S = {
    open: false, page: 'home', cursor: 'hand', theme: 'dark', dead: false,
    scroll: 0, maxScroll: 0, viewTop: 0, viewBot: 0, rows: [], tracked: [],
    content: null, panel: null, bg: null, hover: -1, clickAt: 0, hold: false, dragKey: null,
    toggles: {}, status: '', statusAt: 0,
    speed: 1, jump: 1, scale: 1, lastSpeed: 1, speedOut: null, speedApplied: 1, lastScale: 1, speedKey: '', scaleKey: '',
    localPtr: null, target: null, pCache: [], pAt: 0, cd: {}, grav: {},
    aimLatch: false, aimAt: 0, cAt: 0, tick: null, keys: {},
    rigNodes: [], ghostOwner: '', ghostAt: 0, panelScale: 1, selfGrav: false, platAt: 0,
    footTx: null, footDefault: '', footShown: '',
    espAt: 0, espCol: 0, tinted: new Map(), tags: new Map(), wasActive: false, healthMax: 0
  };
  const T = () => THEMES[S.theme];
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

  // A modded copy is not a store install, so the Meta entitlement and quit
  // checks must answer "entitled" and must never quit the game. These hooks
  // use the classes verified from WARDRAFT 1.0.0 global-metadata.dat.
  const ENT = { hooks: [], names: [], tries: 0, seen: new Set(), done: false };
  const ENT_HOOKS = [
    ['EntitlementGate', 'ShouldQuit', 2, 0],
    ['EntitlementGate', 'SaysNotEntitled', 1, 0],
    ['EntitlementGate', 'Classify', 3, 0],
    ['MetaPlatform', 'get_ExplicitlyNotEntitled', 0, 0],
    ['MetaPlatform', 'get_Available', 0, 1],
    ['EntitlementPolicy', 'get_OnlineAllowed', 0, 1],
    ['EntitlementPolicy', 'Classify', 4, 0],
    ['EntitlementPolicy', 'OnAnswer', 4, 1],
    ['EntitlementPolicy', 'get_State', 0, 1],
    ['OnlineGate', 'get_Allowed', 0, 1],
    ['OnlineGate', 'get_Waiting', 0, 0],
    ['OnlineGate', 'Has', 1, 0],
    ['BackendConfig', 'get_QuitOnEntitlementFail', 0, 0],
    ['BackendBoot', 'get_QuitRequested', 0, 0],
    ['BackendBoot', 'get_Entitled', 0, 0],
    ['BackendBoot', 'get_UpdateRequired', 0, 0],
    ['BackendBoot', 'get_Banned', 0, 0]
  ];
  function entRefresh() {
    try {
      const dom = DOM || F.domGet();
      if (!dom || dom.isNull()) return;
      const n = Memory.alloc(8); n.writeU32(0);
      const arr = F.domAsm(dom, n); const len = n.readU32();
      const known = new Set(IMGS.map((x) => x.toString()));
      for (let i = 0; i < len && i < 512; i++) {
        const a = arr.add(i * Process.pointerSize).readPointer();
        if (a.isNull()) continue;
        const im = F.asmImg(a);
        if (im && !im.isNull() && !known.has(im.toString())) { known.add(im.toString()); IMGS.push(im); }
      }
    } catch (e) {}
  }
  function entCls(name) {
    const key = 'Wardraft.Backend|' + name;
    let k = CC.get(key);
    if (k && !k.isNull()) return k;
    CC.delete(key);
    k = cls('Wardraft.Backend', name);
    return k && !k.isNull() ? k : null;
  }
  function entArm() {
    if (ENT.done) return true;
    entRefresh();
    for (const spec of ENT_HOOKS) {
      const label = spec[0] + '.' + spec[1];
      if (ENT.names.indexOf(label) >= 0) continue;
      const k = entCls(spec[0]);
      if (!k) continue;
      let mm = null;
      try { mm = F.mFrom ? F.mFrom(k, cstr(spec[1]), spec[2]) : null; } catch (e) { mm = null; }
      if (!mm || mm.isNull()) continue;
      let code = null; try { code = mm.readPointer(); } catch (e) { code = null; }
      if (!code || code.isNull()) continue;
      const key = code.toString();
      if (!ENT.seen.has(key)) {
        let range = null; try { range = Process.findRangeByAddress(code); } catch (e) { range = null; }
        if (!range || !range.protection.includes('x')) continue;
        try {
          const val = spec[3];
          const l = Interceptor.attach(code, { onLeave(v) { try { v.replace(ptr(val)); } catch (e) {} } });
          ENT.hooks.push(l);
          ENT.seen.add(key);
        } catch (e) { continue; }
      }
      ENT.names.push(label);
    }
    if (ENT.names.length === ENT_HOOKS.length) {
      ENT.done = true;
      send('[wd:ent] entitlement and quit checks bypassed (' + ENT.hooks.length + ' hooks)');
      return true;
    }
    return false;
  }
  function entStep() {
    if (S.dead) return;
    if (entArm()) return;
    ENT.tries++;
    if (ENT.tries < 80) setTimeout(entStep, 400);
  }
  entArm();
  setTimeout(entStep, 400);

  function say(msg) {
    S.status = String(msg).slice(0, 56);
    S.statusAt = Date.now();
    if (S.open) footText(S.status);
    send('[wd] ' + msg);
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
  G.tint = tint;

  function setActive(h, on) {
    if (!h || !h.o) return;
    G.callSafe(m.active, h.o, [G.b8(on)]);
  }

  // An empty GameObject with scale 1. Parent UI never sits under a scaled quad,
  // because Unity multiplies child positions and sizes by the parent scale.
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
      } else {
        G.callSafe(m.destroy, null, [go]);
        return null;
      }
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

  function text(str, size, c, anchor, align, charSize) {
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
    // Unity Quads/TextMesh face local -Z, so the panel's forward matches the camera
    // forward. Local +Z then points away from the viewer, so depth is negated here.
    const zz = -(z === undefined ? 0.001 : z);
    G.callSafe(m.setParent, h.t, [S.content, G.b8(false)]);
    G.callSafe(m.setLpos, h.t, [G.vec(x, y, zz)]);
    h.x = x; h.y = y; h.w = h.w || 0; h.h = h.h || 0;
    S.tracked.push(h);
  }

  // -------------------------------------------------------------------- input
  // OVRInput.RawButton values. Menu = Start (left menu button) or X.
  const B = { menu: 0x00100100, a: 0x00000001, rt: 0x04000000, lt: 0x10000000,
              lg: 0x20000000, rg: 0x08000000, lstick: 0x00000400, rstick: 0x00000004 };
  let BSRC = 'fallback';
  function readEnum(name, dst) {
    if (!OVR) return;
    const f = G.fld(OVR, name);
    if (!f) return;
    const buf = Memory.alloc(4);
    try { F.fStatic(f, buf); const v = buf.readS32(); if (v) { dst[name] = v; BSRC = 'ovr'; } } catch (e) {}
  }
  function bindKeys() {
    ['One', 'Two', 'Three', 'Four', 'PrimaryIndexTrigger', 'SecondaryIndexTrigger',
     'PrimaryHandTrigger', 'SecondaryHandTrigger', 'PrimaryThumbstick', 'SecondaryThumbstick'].forEach((n) => readEnum(n, B));
    B.menu = (B.Three || B.One || 0x100) | 0x00100000;
    B.a = B.One || B.a;
    B.rt = B.PrimaryIndexTrigger || B.rt;
    B.lt = B.SecondaryIndexTrigger || B.lt;
    B.lg = B.PrimaryHandTrigger || B.lg;
    B.rg = B.SecondaryHandTrigger || B.rg;
    B.lstick = B.PrimaryThumbstick || B.lstick;
    B.rstick = B.SecondaryThumbstick || B.rstick;
    if (OVR && m.oGet) BSRC = 'ovr';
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

  // ------------------------------------------------------------------ players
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
    const t = G.callSafe(m.tr, o, []);
    return t && !t.isNull() ? t : null;
  }
  function posOf(o) { const t = tfAny(o); return t ? G.v3(G.callSafe(m.pos, t, [])) : { x: 0, y: 0, z: 0 }; }
  function fwdOf(o) { const t = tfAny(o); return t ? G.v3(G.callSafe(m.fwd, t, [])) : { x: 0, y: 0, z: 1 }; }
  function strAt(p, off) {
    try {
      const sp = p.add(off).readPointer();
      if (!sp || sp.isNull()) return null;
      return il2Str(sp, 32) || null;
    } catch (e) { return null; }
  }
  function camComp() {
    if (!m.main) return null;
    const c = G.callSafe(m.main, null, []);
    return c && !c.isNull() ? c : null;
  }
  function camT() {
    const c = camComp(); if (!c) return null;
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
      if (pose) {
        const r = G.callSafe(pose, h, []);
        if (r && !r.isNull()) t = r;
      }
      if (!t) {
        const r = G.callSafe(m.tr, h, []);
        if (r && !r.isNull()) t = r;
      }
      if (t) out.push(t);
    }
    return out;
  }

  // ------------------------------------------------------------- wrist aim
  function findObjs(k, cap) {
    if (!k || !m.find) return [];
    const r = G.callSafe(m.find, null, [G.type(k)]);
    if (!r || r.isNull()) return [];
    let n = 0; try { n = r.add(ARRLEN).readU32(); } catch (e) { return []; }
    const lim = Math.min(n, cap || 256);
    const out = [];
    for (let i = 0; i < lim; i++) {
      let o = null; try { o = r.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { break; }
      if (o && !o.isNull()) out.push(o);
    }
    return out;
  }
  function validPtr(p) {
    if (!p || p.isNull()) return false;
    try { return !!Process.findRangeByAddress(p); } catch (e) { return false; }
  }
  function objName(o) {
    if (!validPtr(o)) return '';
    const r = G.callSafe(m.name, o, []);
    if (r && !r.isNull() && !LAST_THREW) { const s = il2Str(r, 80); if (s) return s; }
    return '';
  }
  function isTransformPtr(p) {
    if (!p || p.isNull()) return false;
    const r = G.callSafe(m.pos, p, []);
    return !!(r && !r.isNull() && !LAST_THREW);
  }
  function unitVec(v) {
    if (!v) return null;
    const l = Math.hypot(v.x, v.y, v.z);
    return l > 1e-4 ? { x: v.x / l, y: v.y / l, z: v.z / l } : null;
  }
  function rigAnchor() {
    for (const nm of ['OVRCameraRig']) {
      const k = cls('', nm) || cls('OVR', nm);
      if (!k) continue;
      const list = findObjs(k, 4);
      if (!list.length) continue;
      const fields = ['rightHandAnchor', 'rightHandAnchorDetached', 'leftHandAnchor', 'leftHandAnchorDetached'];
      for (const fn of fields) {
        const f = G.fld(k, fn); if (!f) continue;
        const off = G.off(f); if (off <= 0) continue;
        for (const r of list) {
          let tr = null; try { tr = r.add(off).readPointer(); } catch (e) { tr = null; }
          if (isTransformPtr(tr)) return tr;
        }
      }
    }
    return null;
  }
  function namedHandTs() {
    const out = [];
    if (!TR || !m.find) return out;
    for (const t of findObjs(TR, 320)) {
      const nm = objName(t); if (!nm) continue;
      if (!/(hand|controller|wrist|palm)/i.test(nm)) continue;
      if (/head|camera|ui|menu|panel|pointer|ray|line|hud|canvas/i.test(nm)) continue;
      out.push({ t, nm });
    }
    return out;
  }
  function pickRightHand(ts) {
    if (!ts.length) return null;
    if (ts.length === 1) return ts[0];
    const c = camT();
    const cp = c ? posOf(c) : null;
    const cr = c ? G.v3(G.callSafe(m.right, c, [])) : null;
    let best = ts[0], bs = -1e9;
    for (const t of ts) {
      let s = 0;
      if (cp && cr) {
        const q = posOf(t);
        s = (q.x - cp.x) * cr.x + (q.y - cp.y) * cr.y + (q.z - cp.z) * cr.z;
      }
      const nm = objName(t);
      if (/right|rhand|r_hand/i.test(nm)) s += 10;
      else if (/left|lhand|l_hand/i.test(nm)) s -= 10;
      if (s > bs) { bs = s; best = t; }
    }
    return best;
  }
  function wristPose() {
    let t = pickRightHand(handTs());
    if (!t) t = rigAnchor();
    if (!t) {
      const hs = namedHandTs();
      if (hs.length) {
        const right = hs.find((x) => /right|rhand|r_hand/i.test(x.nm)) ||
          hs.find((x) => !/left|lhand|l_hand/i.test(x.nm)) || hs[0];
        t = right.t;
      }
    }
    if (t) return { t, pos: posOf(t), fwd: fwdOf(t) };
    const c = camT();
    if (c) return { t: c, pos: posOf(c), fwd: fwdOf(c), fallback: true };
    return null;
  }
  function wristRay() {
    const w = wristPose(); if (!w) return null;
    let f = unitVec(w.fwd);
    if (!f) {
      const c = camT();
      f = c ? (unitVec(fwdOf(c)) || { x: 0, y: 0, z: 1 }) : { x: 0, y: 0, z: 1 };
    }
    return { t: w.t, o: w.pos, f, fallback: !!w.fallback };
  }
  // Target from the right wrist ray. A player near the ray is picked first;
  // otherwise the point sits a fixed distance along the wrist direction.
  function wristAimPoint(dist) {
    const ray = wristRay(); if (!ray) return null;
    const o = ray.o, f = ray.f;
    let best = null, bd = 1e9;
    for (const p of players()) {
      const q = posOf(p);
      const dx = q.x - o.x, dy = q.y - o.y, dz = q.z - o.z;
      const along = dx * f.x + dy * f.y + dz * f.z;
      if (along < 0.25 || along > 45) continue;
      const d2 = dx * dx + dy * dy + dz * dz;
      const perp = Math.sqrt(Math.max(0, d2 - along * along));
      if (perp < 0.85 && along < bd) { bd = along; best = { x: q.x, y: q.y, z: q.z, player: p }; }
    }
    if (best) return best;
    const d = dist || 7;
    return { x: o.x + f.x * d, y: o.y + f.y * d, z: o.z + f.z * d, player: null };
  }

  function combatMain() {
    const mm = vm('combatNet', 'get_Main', 0);
    if (!mm) return null;
    const r = G.callSafe(mm, null, []);
    return r && !r.isNull() && !LAST_THREW ? r : null;
  }
  function actorOfPCS(p) {
    const k = vcls('pcs'); if (!k || !p) return null;
    const gm = G.meth(k, 'get_Actor', 0);
    if (gm) { const r = G.callSafe(gm, p, []); if (r && !r.isNull() && !LAST_THREW) return G.int(r); }
    const f = G.fld(k, '<Actor>k__BackingField');
    if (f) { const off = G.off(f); if (off > 0) { try { return p.add(off).readS32(); } catch (e) {} } }
    return null;
  }
  function localActor() {
    const main = combatMain();
    if (main) {
      const mm = vm('combatNet', 'get_LocalActor', 0);
      if (mm) { const r = G.callSafe(mm, main, []); if (r && !r.isNull() && !LAST_THREW) return G.int(r); }
    }
    const pcs = vcls('pcs');
    const lp = S.localPtr || (pcs ? localPlayer() : null);
    if (lp) { const a = actorOfPCS(lp); if (a !== null) return a; }
    return null;
  }
  function localName() {
    const mm = vm('profile', 'get_Name', 0);
    if (mm) { const r = G.callSafe(mm, null, []); const s = il2Str(r, 48); if (s) return s; }
    return '';
  }
  function actorName(a) {
    if (a === null || a === undefined) return '';
    const pn = vm('playerNames', 'Of', 1);
    if (pn) { const r = G.callSafe(pn, null, [G.i32(a)]); const s = il2Str(r, 48); if (s) return s; }
    const main = combatMain();
    if (main) {
      const pm = vm('combatNet', 'PlayerName', 1);
      if (pm) { const r = G.callSafe(pm, main, [G.i32(a)]); const s = il2Str(r, 48); if (s) return s; }
    }
    const fk = vcls('fusionCombatNet');
    if (fk) {
      const fm = G.meth(fk, 'GetPlayerName', 1);
      if (fm) for (const o of instances(fk)) {
        const r = G.callSafe(fm, o, [G.i32(a)]); const s = il2Str(r, 48); if (s) return s;
      }
    }
    return '';
  }
  function verifiedLocal() {
    const k = vcls('pcs'); if (!k) return null;
    const mm = G.meth(k, 'get_LocalMain', 0);
    if (mm) {
      const r = G.callSafe(mm, null, []);
      if (r && !r.isNull() && !LAST_THREW) return r;
    }
    return null;
  }
  function localPlayer() {
    const pi = D.player; if (!pi || !pi.k) return null;
    const pcs = vcls('pcs');
    if (pcs && pi.k.equals(pcs)) {
      const vl = verifiedLocal();
      if (vl) return vl;
    }
    const all = instances(pi.k);
    if (!all.length) return null;
    for (const lf of D.localFields) {
      for (const p of all) {
        try {
          const v = lf.tc === 0x02 ? p.add(lf.off).readU8() : p.add(lf.off).readS32();
          if (v) return p;
        } catch (e) {}
      }
    }
    for (const lm of D.localMethods) {
      for (const p of all) {
        const r = G.callSafe(lm.mm, p, []);
        if (r && !r.isNull() && !LAST_THREW && G.bool(r)) return p;
      }
    }
    const c = camT();
    if (!c) return all.length === 1 ? all[0] : null;
    const hp = G.v3(G.callSafe(m.pos, c, []));
    let best = null, bd = 1e9;
    for (const p of all) {
      const v = posOf(p);
      const d = Math.hypot(v.x - hp.x, v.y - hp.y, v.z - hp.z);
      if (d < bd) { bd = d; best = p; }
    }
    return (bd < 3 || all.length === 1) ? best : null;
  }
  function players() {
    if (S.pAt && Date.now() - S.pAt < 500) return S.pCache;
    S.pAt = Date.now();
    const pi = D.player;
    if (!pi || !pi.k) return (S.pCache = []);
    const lp = S.localPtr || localPlayer();
    if (!lp) return (S.pCache = []);
    S.localPtr = lp;
    S.pCache = instances(pi.k).filter((p) => !p.equals(lp));
    return S.pCache;
  }
  function nameOf(p) {
    const isLocal = !!(p && S.localPtr && p.equals(S.localPtr));
    if (isLocal) { const ln = localName(); if (ln) return ln; }
    const pcs = vcls('pcs');
    if (p && pcs && D.player && D.player.k && D.player.k.equals(pcs)) {
      const a = actorOfPCS(p);
      if (a !== null) {
        const s = actorName(a);
        if (s) return s;
      }
      const pmn = componentOnPlayer(p, vcls('playerModelNet'));
      if (pmn) {
        const f = vf('playerModelNet', 'lastName');
        if (f) { const off = G.off(f); if (off > 0) { const s = strAt(pmn, off); if (s) return s; } }
      }
    }
    for (const nf of D.nameFields) {
      const s = strAt(p, nf.off);
      if (s) return s;
    }
    for (const nm of D.nameMethods) {
      const r = G.callSafe(nm.mm, p, []);
      const s = il2Str(r, 32);
      if (s) return s;
    }
    return 'player';
  }
  function componentOnPlayer(t, k) {
    if (!t || !k) return null;
    if (D.player && D.player.k && k.equals(D.player.k)) return t;
    try {
      const go = G.callSafe(m.go, t, []);
      if (go && !go.isNull()) {
        let c = G.callSafe(m.comp, go, [G.type(k)]);
        if (c && !c.isNull()) return c;
        c = G.callSafe(m.compChild, t, [G.type(k)]);
        if (c && !c.isNull()) return c;
      }
    } catch (e) {}
    return null;
  }
  function body() {
    const p = S.localPtr || localPlayer();
    if (p && D.player && D.player.component) {
      const rb = G.callSafe(m.compC, p, [G.type(RB)]);
      if (rb && !rb.isNull()) return { p: p, rb: rb };
      if (CCc) {
        const cc = G.callSafe(m.compC, p, [G.type(CCc)]);
        if (cc && !cc.isNull()) return { p: p, rb: null, cc: cc };
      }
    }
    const c = camComp();
    if (c) {
      let tr = G.callSafe(m.tr, c, []);
      for (let i = 0; i < 10 && tr && !tr.isNull(); i++) {
        const go = G.callSafe(m.go, tr, []);
        if (go && !go.isNull()) {
          const rb = G.callSafe(m.comp, go, [G.type(RB)]);
          if (rb && !rb.isNull()) return { p: p, rb: rb };
        }
        const up = G.callSafe(m.parent, tr, []);
        tr = up && !up.isNull() ? up : null;
      }
    }
    return p ? { p: p, rb: null } : null;
  }

  // ------------------------------------------------------------------ actions
  function fling(t, quiet) {
    if (!t) { if (!quiet) bad('fling'); return false; }
    const b = body(); if (!b) { if (!quiet) bad('fling'); return false; }
    const rb = componentOnPlayer(t, RB) || G.callSafe(m.compC, t, [G.type(RB)]);
    if (!rb || rb.isNull()) { if (!quiet) bad('fling'); return false; }
    const a = b.p ? posOf(b.p) : posOf(camT()), c = posOf(t);
    let dx = c.x - a.x, dz = c.z - a.z;
    const l = Math.hypot(dx, dz) || 1;
    dx /= l; dz /= l;
    const dy = Math.max(0, c.y - a.y);
    G.callSafe(m.kin, rb, [G.b8(false)]);
    G.callSafe(m.vel, rb, [G.vec(dx * 13, 7 + dy * 4, dz * 13)]);
    if (LAST_THREW) { if (!quiet) bad('fling'); return false; }
    return true;
  }
  function teleTo(t) {
    if (!t) return false;
    const b = body(); if (!b) return false;
    const c = posOf(t);
    const tr = b.p ? tfAny(b.p) : null; if (!tr) return false;
    G.callSafe(m.setPos, tr, [G.vec(c.x, c.y + 0.15, c.z)]);
    return !LAST_THREW;
  }
  function pullTo(t, dest) {
    if (!t || !dest) return false;
    const tr = tfAny(t); if (!tr) return false;
    G.callSafe(m.setPos, tr, [G.vec(dest.x, dest.y + 0.1, dest.z)]);
    return !LAST_THREW;
  }
  function gravOff(t, on) {
    if (!t) return false;
    const rb = componentOnPlayer(t, RB) || G.callSafe(m.compC, t, [G.type(RB)]);
    if (!rb || rb.isNull()) return false;
    G.callSafe(m.grav, rb, [G.b8(!on)]);
    if (LAST_THREW) return false;
    if (on) {
      S.grav[t.toString()] = { p: t, rb: rb };
      G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    } else delete S.grav[t.toString()];
    return true;
  }
  function verifiedKill(t, quiet) {
    const k = vcls('pcs');
    if (!k || !t) { if (!quiet) bad('kill: no API'); return false; }
    let pcs = (D.player && D.player.k && D.player.k.equals(k)) ? t : componentOnPlayer(t, k);
    if (!pcs || pcs.isNull()) { if (!quiet) bad('kill: no target'); return false; }
    const kaRaw = localActor();
    const ka = (kaRaw === null || kaRaw === undefined) ? 0 : kaRaw;
    let did = false;
    // Verified state transition: ApplyState(hp, dead, killer, protection, headMask).
    const ap = G.meth(k, 'ApplyState', 5);
    if (ap) {
      G.callSafe(ap, pcs, [G.i32(0), G.b8(true), G.i32(ka), G.f32(0), G.i64(0)]);
      if (!LAST_THREW) did = true;
    }
    if (!did) {
      const sh = G.meth(k, 'SetHealth', 1);
      if (sh) { G.callSafe(sh, pcs, [G.i32(0)]); if (!LAST_THREW) did = true; }
    }
    // Verified death trigger: Die(killer, bodyVelocity).
    const die = G.meth(k, 'Die', 2);
    if (die) {
      G.callSafe(die, pcs, [G.i32(ka), G.vec(0, 3, 0)]);
      if (!LAST_THREW) did = true;
    }
    if (did) return true;
    if (!quiet) bad('kill failed');
    return false;
  }
  function kill(t, quiet) {
    if (!t) { if (!quiet) bad('kill'); return false; }
    return verifiedKill(t, quiet);
  }
  function kick(t, quiet) {
    // WARDRAFT 1.0.0 has no client-side kick method in its IL2CPP metadata.
    if (!quiet) bad('kick: no game API');
    return false;
  }
  function collItems(obj, cap) {
    const out = [];
    if (!obj || obj.isNull() || !validPtr(obj)) return out;
    let klass = null; try { klass = obj.readPointer(); } catch (e) { klass = null; }
    if (!klass || klass.isNull()) return out;
    const kn = kNameOf(klass);
    if (/\[\]$/.test(kn)) return readArray(obj, cap || 512) || out;
    const gc = G.meth(klass, 'get_Count', 0);
    const gi = G.meth(klass, 'get_Item', 1);
    if (gc && gi && paramType(gi, 0) === 0x08) {
      const rc = G.callSafe(gc, obj, []);
      if (rc && !rc.isNull() && !LAST_THREW) {
        const n = Math.min(G.int(rc), cap || 512);
        for (let i = 0; i < n; i++) {
          const r = G.callSafe(gi, obj, [G.i32(i)]);
          if (r && !r.isNull() && !LAST_THREW) out.push(r);
        }
        return out;
      }
    }
    for (const rf of rawFields(klass)) {
      if (rf.static || !/_items$/.test(rf.name)) continue;
      let p = null; try { p = obj.add(rf.off).readPointer(); } catch (e) { p = null; }
      const arr = readArray(p, cap || 512);
      if (arr) return arr;
    }
    return out;
  }
  function makeStringArray(ids) {
    if (!F.arrNew) return null;
    try {
      const sample = jstr('x'); if (!sample) return null;
      const strK = sample.readPointer();
      if (!strK || strK.isNull()) return null;
      const arr = F.arrNew(strK, ids.length);
      if (!arr || arr.isNull()) return null;
      for (let i = 0; i < ids.length; i++) {
        const js = jstr(ids[i]); if (!js) return null;
        arr.add(ARR0 + i * Process.pointerSize).writePointer(js);
      }
      return arr;
    } catch (e) { return null; }
  }
  function catalogIds() {
    const ids = [], seen = new Set();
    const catK = vcls('arsenalCatalog'), itemK = vcls('arsenalItem');
    if (!catK || !itemK) return { ids, catalog: null };
    let cat = null;
    const get = G.meth(catK, 'Get', 0);
    if (get) { const r = G.callSafe(get, null, []); if (r && !r.isNull() && !LAST_THREW) cat = r; }
    if (!cat) { const a = instances(catK); if (a.length) cat = a[0]; }
    if (!cat) return { ids, catalog: null };
    const f = G.fld(catK, 'items'); const off = f ? G.off(f) : -1;
    if (off <= 0) return { ids, catalog: cat };
    let coll = null; try { coll = cat.add(off).readPointer(); } catch (e) { coll = null; }
    const list = collItems(coll, 512);
    const idf = G.fld(itemK, 'id'); const idOff = idf ? G.off(idf) : -1;
    if (idOff <= 0) return { ids, catalog: cat };
    for (const it of list) {
      let sp = null; try { sp = it.add(idOff).readPointer(); } catch (e) { sp = null; }
      const sid = validPtr(sp) ? il2Str(sp, 96) : '';
      if (!sid || seen.has(sid)) continue;
      seen.add(sid); ids.push(sid);
    }
    return { ids, catalog: cat };
  }
  function unlockAll() {
    const storeK = vcls('arsenalStore');
    const got = catalogIds();
    const ids = got.ids;
    let n = 0, applied = false, bundles = false;
    if (storeK && ids.length) {
      const apply = G.meth(storeK, 'ApplyServerInventory', 2);
      const arr = makeStringArray(ids);
      if (apply && arr) {
        G.callSafe(apply, null, [G.i32(999999), arr]);
        if (!LAST_THREW) {
          applied = true; n = ids.length;
          send('[wd:unlock] ArsenalStore.ApplyServerInventory items=' + ids.length + ' drafts=999999');
        }
      }
      if (!applied) {
        const gp = G.meth(storeK, 'GrantPending', 1);
        if (gp) {
          for (const id of ids) {
            const r = G.callSafe(gp, null, [jstr(id)]);
            if (!LAST_THREW && r && !r.isNull() && G.bool(r)) n++;
          }
          if (n) send('[wd:unlock] ArsenalStore.GrantPending items=' + n + '/' + ids.length);
        }
      }
      const save = G.meth(storeK, 'Save', 0);
      if (save) G.callSafe(save, null, []);
    } else if (!ids.length) {
      send('[wd:unlock] catalog ids unavailable (ArsenalCatalog.Get/items empty)');
    }
    const bgK = vcls('bundleGrants');
    if (bgK) {
      const all = G.meth(bgK, 'ApplyAllOwned', 0);
      if (all) { G.callSafe(all, null, []); if (!LAST_THREW) { bundles = true; send('[wd:unlock] BundleGrants.ApplyAllOwned'); } }
    }
    if (n > 0) say('unlock ' + n); else if (bundles) say('unlock bundles'); else bad('unlock hook');
    return n;
  }

  // ------------------------------------------------------------------ weapons
  function isFieldNum(tc) { return tc === 0x0c || tc === 0x0d || (tc >= 0x04 && tc <= 0x0b); }
  function isFieldInt(tc) { return tc >= 0x04 && tc <= 0x0b; }
  function writeNum(p, off, tc, val) {
    try {
      const q = p.add(off), n = Math.trunc(val);
      if (tc === 0x0c) q.writeFloat(val);
      else if (tc === 0x0d) q.writeDouble(val);
      else if (tc === 0x04) q.writeS8(n);
      else if (tc === 0x05) q.writeU8(n);
      else if (tc === 0x06) q.writeS16(n);
      else if (tc === 0x07) q.writeU16(n);
      else if (tc === 0x02) q.writeU8(val ? 1 : 0);
      else if (tc === 0x08) q.writeS32(n);
      else if (tc === 0x09) q.writeU32(n);
      else if (tc === 0x0a || tc === 0x0b) q.writeS64(n);
    } catch (e) {}
  }
  function addVHook(kind, clsId, fieldName, cap) {
    const k = vcls(clsId); if (!k) return;
    const f = G.fld(k, fieldName); if (!f) return;
    const off = G.off(f); if (off <= 0) return;
    const arr = D.weaponHooks[kind];
    if (arr.length >= cap) return;
    if (arr.some((h) => h.k.equals(k) && h.off === off && h.name === fieldName)) return;
    const sp = VSPEC[clsId];
    const full = (sp[0] ? sp[0] + '.' : '') + sp[1];
    arr.push({ k, cls: sp[1], full, name: fieldName, off, tc: fieldType(f).tc || 0 });
  }
  function buildVerifiedWeaponHooks() {
    D.weaponHooks = { recoil: [], spread: [], ammo: [] };
    for (const fn of ['kick', 'pitch', 'yaw', 'roll']) addVHook('recoil', 'recoil', fn, 24);
    for (const fn of ['recoilKickBack', 'recoilPitch', 'recoilPitchVariance', 'recoilYawRandom',
      'recoilRollRandom', 'recoilMaxPitch', 'recoilMaxYaw', 'recoilRecoverySpeed',
      'twoHandPitchMultiplier', 'twoHandYawMultiplier', 'twoHandKickMultiplier',
      'twoHandRecoveryMultiplier', 'aimInertia']) addVHook('recoil', 'gunData', fn, 24);
    addVHook('spread', 'gunData', 'pelletSpread', 16);
    for (const fn of ['<SpareRounds>k__BackingField', '<HasRoundChambered>k__BackingField']) addVHook('ammo', 'gun', fn, 16);
    for (const fn of ['<Rounds>k__BackingField', 'capacity']) addVHook('ammo', 'magazine', fn, 16);
    for (const fn of ['<Rounds>k__BackingField', 'capacity']) addVHook('ammo', 'tubeMag', fn, 16);
  }
  function gunDataTargets() {
    const out = [], seen = new Set();
    const kg = vcls('gun'); if (!kg) return out;
    const add = (o) => {
      if (!o || o.isNull() || !validPtr(o)) return;
      const s = o.toString(); if (seen.has(s)) return;
      seen.add(s); out.push(o);
    };
    const guns = instances(kg);
    for (const fname of ['data', 'baseData']) {
      const f = G.fld(kg, fname); const off = f ? G.off(f) : -1;
      if (off <= 0) continue;
      for (const g of guns) { try { add(g.add(off).readPointer()); } catch (e) {} }
    }
    return out;
  }
  function wGroups() {
    const map = new Map();
    for (const kind of ['recoil', 'spread', 'ammo']) {
      for (const h of D.weaponHooks[kind]) {
        const key = h.k.toString();
        let g = map.get(key);
        if (!g) {
          g = { k: h.k, cls: h.full || h.cls, hooks: { recoil: [], spread: [], ammo: [] } };
          map.set(key, g);
        }
        g.hooks[kind].push(h);
      }
    }
    return Array.from(map.values());
  }
  function wTargets(g, local) {
    const gd = vcls('gunData');
    if (gd && g.k.equals(gd)) return gunDataTargets();
    if (D.player && g.k.equals(D.player.k)) return local ? [local] : [];
    if (local && D.player && D.player.component && m.compChild) {
      const c = G.callSafe(m.compChild, local, [G.type(g.k)]);
      if (c && !c.isNull()) return [c];
    }
    // Fallback scan is fresh each tick and limited to this exact class.
    return instances(g.k);
  }
  function wInstances() {
    const out = [];
    const local = S.localPtr || localPlayer();
    for (const g of wGroups()) {
      for (const o of wTargets(g, local)) out.push(o);
    }
    return out;
  }
  function applyWHooks(p, hooks, tr, ts, ta) {
    if (tr) for (const h of hooks.recoil) writeNum(p, h.off, h.tc, 0);
    if (ts) for (const h of hooks.spread) writeNum(p, h.off, h.tc, 0);
    if (ta) for (const h of hooks.ammo) writeNum(p, h.off, h.tc, 99);
  }
  function applyWeaponMods() {
    const tr = !!S.toggles.recoil, ts = !!S.toggles.spread, ta = !!S.toggles.ammo;
    if (!tr && !ts && !ta) return;
    const groups = wGroups(); if (!groups.length) return;
    const local = S.localPtr || localPlayer();
    for (const g of groups) {
      for (const p of wTargets(g, local)) applyWHooks(p, g.hooks, tr, ts, ta);
    }
  }

  // ------------------------------------------------------------------ spawner
  const GUN_WORD = /gun|rifle|pistol|shotgun|sniper|smg|dmr|lmg|revolver|magnum|glock|beretta|deagle|m4|m16|m14|m60|m9\b|m17|m18|g17|g19|g36|ak47|akm|ak74|an94|mp5|mp7|mp40|uzi|vector|scar|famas|aug|galil|p90|m249|rpk|pkm|sks|svd|vss|pps|stg|mosin|kar98|awp|awm|barrett|remington|benelli|spas|nova|1911|p226|p320|thompson|launcher|bazooka|firearm|colt|ruger|tikka|sako/i;
  const NADE_WORD = /grenade|nade|frag|satchel|explosive charge|detonator|c4|claymore/i;
  const GENERIC_NAME = /^(none|default|unknown|any|all|null|empty|invalid|max|min|count|total|length|size|number|index|id|name|type|kind|weapon|weapons|gun|guns|firearm|firearms|item|items|prefab|prefabs|catalog|database|data|holder|spawner|pickup|icon|image|text|label|button|canvas|panel|slot|mesh|material|model|object|asset|template|prototype|base|generic|test|dummy|debug|backup|projectile|bullet|bullets|ammo|magazine|mag|muzzle|barrel|grip|stock|scope|sight|skin|skins|reticle|crosshair|rig|hand|hands|left|right|primary|secondary)$/i;
  const NOISE_NAME = /icon|hud|canvas|button|label|marker|indicator|highlight|outline|preview|hologram|slot|socket|holder|anchor|spawner|pickup|trigger|audio|sound|sfx|effect|particle|muzzle|trail|ghost|tooltip/i;
  const NOISE_VALUE = /\b(menu|screen|hud|ui|button|label|title|text|icon|image|preview|select|selected|equipped|locked|unlocked|level|shop|store|inventory|stats|loading|error|warning|success|failed|press|click|tap|buy|sell|owned|new|placeholder|coming soon|comingsoon|not set|no weapon|no gun|weapon menu|weapons list)\b/i;

  function cleanName(raw) {
    let s = String(raw || '').replace(/\u0000/g, '').trim();
    for (let i = 0; i < 3; i++) s = s.replace(/\s*\((?:Clone|Instance|\d+)\)\s*$/i, '').trim();
    for (let i = 0; i < 2; i++) {
      const t = s.replace(/[\s_\-]+(prefab|template|prototype)$/i, '').trim();
      if (t === s || t.length < 2) break;
      s = t;
    }
    if (s.length < 2 || s.length > 40) return '';
    if (!/[A-Za-z]/.test(s)) return '';
    if (/[<>{}\\]/.test(s)) return '';
    if (GENERIC_NAME.test(s)) return '';
    return s;
  }
  function isGunName(s, broad) {
    if (!s || GENERIC_NAME.test(s) || NADE_WORD.test(s) || NOISE_VALUE.test(s)) return false;
    if (GUN_WORD.test(s)) return true;
    return !!broad && /^[A-Za-z][A-Za-z0-9 _\-+.]{1,31}$/.test(s);
  }
  function readArray(ptr, cap) {
    if (!ptr || ptr.isNull()) return null;
    try {
      const rng = Process.findRangeByAddress(ptr);
      if (!rng || !rng.protection.includes('r')) return null;
      const n = ptr.add(ARRLEN).readU32();
      const lim = cap || 64;
      if (n < 1 || n > lim) return null;
      const out = [];
      for (let i = 0; i < n && i < lim; i++) {
        let el = null; try { el = ptr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { break; }
        if (!el || el.isNull()) continue;
        let r2 = null; try { r2 = Process.findRangeByAddress(el); } catch (e) { r2 = null; }
        if (r2) out.push(el);
      }
      return out.length ? out : null;
    } catch (e) { return null; }
  }
  function rawFields(k) {
    const out = [];
    if (!k || !F.flds || !F.fName) return out;
    const it = Memory.alloc(Process.pointerSize); it.writePointer(ptr(0));
    for (let i = 0; i < 240; i++) {
      let f = null; try { f = F.flds(k, it); } catch (e) { break; }
      if (!f || f.isNull()) break;
      let nm = ''; try { nm = cRead(F.fName(f)); } catch (e) { nm = ''; }
      if (!nm || nm.indexOf('<') >= 0) continue;
      let flags = 0; try { flags = F.fFlags ? F.fFlags(f) : 0; } catch (e) {}
      const ft = fieldType(f);
      out.push({ f, name: nm, tc: ft.tc, type: ft.label, tk: ft.k || null, static: !!(flags & 0x10), off: G.off(f) });
    }
    return out;
  }
  function rawMethods(k) {
    const out = [];
    if (!k || !F.meths || !F.mName) return out;
    const it = Memory.alloc(Process.pointerSize); it.writePointer(ptr(0));
    for (let i = 0; i < 300; i++) {
      let mm = null; try { mm = F.meths(k, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      let nm = ''; try { const np = F.mName(mm); nm = np && !np.isNull() ? np.readUtf8String() : ''; } catch (e) { nm = ''; }
      if (!nm || nm.indexOf('<') >= 0 || nm.indexOf('>') >= 0) continue;
      const argc = F.mPar ? (F.mPar(mm) >>> 0) : 0;
      const params = []; const lim = Math.min(argc, 6);
      for (let j = 0; j < lim; j++) params.push(paramType(mm, j));
      out.push({ mm, name: nm, argc, params, ret: lastReturnType(mm), static: methodStatic(mm) });
    }
    return out;
  }
  function gunClassList() {
    const out = [], seen = new Set();
    const want = /gun|weapon|firearm|rifle|pistol|shotgun|sniper|smg|launcher|grenade|explosive|throwable|prefab|catalog|loadout|inventory/i;
    const add = (k, name, ns) => {
      if (!k || seen.has(k.toString()) || !name || out.length >= 96) return;
      if (!want.test(name) && !(/(weapon|gun|item)/i.test(name) && /(catalog|database|registry|list|data|info|definition|prefab|spawn)/i.test(name))) return;
      if (/(ui|hud|panel|button|icon|text|font|anim|audio|sound|effect|particle|preview|display|view|slot|marker|material|shader|mesh|rpc|sync)/i.test(name)) return;
      seen.add(k.toString());
      out.push({ k, name, ns: ns || '' });
    };
    for (const n of D.names) add(n.k, n.name, n.ns);
    for (const ci of D.list) add(ci.k, ci.name, ci.ns);
    for (const nm of ['Grenade', 'FragGrenade', 'GrenadeController', 'WeaponCatalog', 'GunCatalog',
      'WeaponDatabase', 'GunDatabase', 'ItemDatabase', 'ItemCatalog', 'WeaponList', 'GunList',
      'WeaponManager', 'GunManager', 'LoadoutManager', 'PlayerInventory', 'InventoryManager',
      'WeaponSpawner', 'GunSpawner', 'ItemSpawner']) {
      const k = cls('', nm); if (k) add(k, nm, '');
    }
    return out;
  }
  function itemLibraryEntries() {
    const out = [];
    const libK = vcls('itemLibrary'); if (!libK) return out;
    const get = G.meth(libK, 'Get', 0); if (!get) return out;
    const lib = G.callSafe(get, null, []);
    if (!lib || lib.isNull() || LAST_THREW) return out;
    const f = G.fld(libK, 'items'); const off = f ? G.off(f) : -1;
    if (off <= 0) return out;
    let arr = null; try { arr = lib.add(off).readPointer(); } catch (e) { arr = null; }
    const raw = readArray(arr, 256);
    if (!raw) return out;
    const offs = new Map();
    for (const el of raw) {
      let klass = null; try { klass = el.readPointer(); } catch (e) { klass = null; }
      if (!klass || klass.isNull()) continue;
      const ck = klass.toString();
      let koff = offs.get(ck + '|k'), poff = offs.get(ck + '|p');
      if (koff === undefined) {
        let kf = null, pf = null;
        for (const rf of rawFields(klass)) {
          if (rf.name === 'key') kf = rf.f;
          else if (rf.name === 'prefab') pf = rf.f;
        }
        koff = kf ? G.off(kf) : -1; poff = pf ? G.off(pf) : -1;
        offs.set(ck + '|k', koff); offs.set(ck + '|p', poff);
      }
      if (koff <= 0) continue;
      let sp = null, prefab = null;
      try {
        sp = el.add(koff).readPointer();
        if (poff > 0) prefab = el.add(poff).readPointer();
      } catch (e) { continue; }
      if (!prefab || prefab.isNull()) prefab = null;
      const key = il2Str(sp, 96);
      if (key) out.push({ key, prefab });
    }
    return out;
  }
  let GO_CCI = undefined;
  function goCompChild(go, k) {
    if (!go || go.isNull() || !k) return null;
    if (GO_CCI === undefined) {
      try { GO_CCI = scanMethod(GO, 'GetComponentInChildren', 1) || null; } catch (e) { GO_CCI = null; }
    }
    if (!GO_CCI) return null;
    const c = G.callSafe(GO_CCI, go, [G.type(k)]);
    return c && !c.isNull() ? c : null;
  }
  function prefabHasComponent(prefab, k) {
    if (!prefab || prefab.isNull() || !k) return null;
    const c = G.callSafe(m.comp, prefab, [G.type(k)]);
    if (c && !c.isNull()) return c;
    return goCompChild(prefab, k);
  }
  function addGunName(raw, nade, info) {
    info = info || {};
    const name = cleanName(raw); if (!name) return null;
    if (NOISE_NAME.test(name) || NOISE_VALUE.test(name)) return null;
    const list = nade ? D.grenades : D.guns;
    const map = nade ? D.grenadeMap : D.gunMap;
    const key = name.toLowerCase();
    if (!map.has(key) && list.length >= 64) return null;
    const rank = (s) => s === 'library' ? 8 : s === 'go' ? 4 : (s === 'live' || s === 'live-str') ? 3 : s === 'static-arr' ? 2 : s === 'static-obj' ? 1 : 0;
    let e = map.get(key);
    if (!e) {
      e = { name, key, libKey: info.libKey || '', prefab: null, template: null, cls: info.cls || '', k: info.k || null, enumCls: '',
            src: info.src || '', value: info.value, idx: list.length + 1 };
      map.set(key, e); list.push(e);
    }
    if (!nade && info.value !== undefined) D.gunEnums.set(key, info.value);
    if (info.src === 'enum' && info.cls) e.enumCls = info.cls;
    if (info.libKey) e.libKey = info.libKey;
    if (info.prefab && (!e.prefab || rank(info.src) > rank(e.src) || info.src === 'library')) {
      e.prefab = info.prefab; e.src = info.src || e.src;
      if (info.k) { e.k = info.k; e.cls = info.cls || e.cls; }
    }
    if (info.template && !e.template) { e.template = info.template; if (info.k) e.k = info.k; }
    if (e.value === undefined && info.value !== undefined) e.value = info.value;
    return e;
  }
  function scanGuns(quiet) {
    if (D.gunScanning) return;
    D.gunScanning = true;
    try {
      D.guns = []; D.gunMap = new Map(); D.grenades = []; D.grenadeMap = new Map();
      D.gunEnums = new Map(); D.spawnHooks = [];
      // Seed gun/grenade entries from the real ItemPrefabLibrary before generic scans.
      try {
        const libK = vcls('itemLibrary');
        const lib = itemLibraryEntries();
        const nadeK = vcls('grenade');
        const gunK = vcls('networkedGun') || vcls('gun');
        let lg = 0, ln = 0;
        for (const le of lib) {
          const prefab = le.prefab;
          let nm = '';
          if (prefab) { const js = G.callSafe(m.name, prefab, []); nm = cleanName(il2Str(js, 80)); }
          if (!nm) nm = cleanName(le.key);
          if (prefab) {
            const isNade = !!(nadeK && prefabHasComponent(prefab, nadeK));
            const isGun = !!(gunK && prefabHasComponent(prefab, gunK));
            if (!isNade && !isGun) continue;
            if (!nm) continue;
            addGunName(nm, isNade, { prefab, libKey: le.key, src: 'library', cls: 'ItemPrefabLibrary', k: libK });
            if (isNade) ln++; else lg++;
          } else if (le.key && nm) {
            if (NADE_WORD.test(le.key)) {
              addGunName(nm, true, { libKey: le.key, src: 'library-key', cls: 'ItemPrefabLibrary', k: libK }); ln++;
            } else if (isGunName(nm, true)) {
              addGunName(nm, false, { libKey: le.key, src: 'library-key', cls: 'ItemPrefabLibrary', k: libK }); lg++;
            }
          }
        }
        if (lib.length) send('[wd:guns] library=' + lib.length + ' guns=' + lg + ' grenades=' + ln);
      } catch (e) { send('[wd:guns] library error ' + e); }
      const haveLibrary = !!(D.guns.length && D.grenades.length);
      // Generic scan is fallback only when ItemPrefabLibrary yielded no entries.
      if (!haveLibrary) {
      let buf = null; try { buf = Memory.alloc(24); } catch (e) { buf = null; }
      let fieldErrs = 0;
      for (const gc of gunClassList()) {
        const name = gc.name;
        const isGunCls = /gun|weapon|firearm|rifle|pistol|shotgun|sniper|smg|launcher|catalog|database|registry|loadout|inventory/i.test(name);
        const isNadeCls = /grenade|explosive|throwable/i.test(name);
        const enumish = /(type|kind|id|enum|list|catalog|database|registry|names?|definitions?|data|info|prefab)/i.test(name);
        const fields = rawFields(gc.k);
        for (const f of fields) {
          const targetNade = isNadeCls || NADE_WORD.test(f.name);
          if (!f.static || !buf) continue;
          try {
            if (f.tc === 0x0e) {
              buf.writePointer(ptr(0)); F.fStatic(f.f, buf);
              const sp = buf.readPointer();
              if (!validPtr(sp)) continue;
              const sv = il2Str(sp, 64);
              if (!sv) continue;
              const fldName = /(name|id|key|title|model|gun|weapon|type|item)/i.test(f.name);
              const noise = /desc|description|text|message|tip|info|hint|help|prompt/i.test(f.name);
              if (targetNade || NADE_WORD.test(sv)) {
                if (!noise && (isNadeCls || NADE_WORD.test(sv) || /grenade|nade|frag/i.test(f.name))) {
                  addGunName(sv, true, { src: 'static-str', cls: name, k: gc.k });
                }
              } else if (isGunCls && !noise && fldName && isGunName(sv, true) &&
                         (GUN_WORD.test(sv) || sv.split(/\s+/).length <= 3)) {
                addGunName(sv, false, { src: 'static-str', cls: name, k: gc.k });
              }
            } else if ((isFieldNum(f.tc) || f.tc === 0x55 || f.tc === 0x11 || /enum/i.test(f.type)) &&
                       /(type|kind|id|enum|names?|list)$/i.test(name) && enumish && (isGunCls || isNadeCls)) {
              const fn = cleanName(f.name);
              if (fn) {
                const isNadeFn = targetNade || (isNadeCls && NADE_WORD.test(fn));
                if (isNadeFn ? (isNadeCls || NADE_WORD.test(fn)) : (isGunCls && isGunName(fn, true))) {
                  let val;
                  try { buf.writeS64(0); F.fStatic(f.f, buf); val = buf.readS32(); } catch (e) { val = undefined; }
                  addGunName(fn, isNadeFn, { src: 'enum', cls: name, k: gc.k, value: val });
                }
              }
            } else if (f.tc === 0x12 || f.tc === 0x1c || f.tc === 0x1d || f.tc === 0x14) {
              const isArr = /array|\[\]$/i.test(f.type) || f.tc === 0x1d || f.tc === 0x14;
              const isStrArr = isArr && /String\[\]$/i.test(f.type);
              const baseName = /^(GameObject|Component|MonoBehaviour|Transform|Behaviour|ScriptableObject)$/;
              const basePrefab = /^(GameObject|Component|MonoBehaviour|Transform|Behaviour)$/;
              let safeName = false, canPrefab = false;
              if (isArr) {
                const elemName = String(f.type || '').replace(/\[\]$/i, '');
                if (isStrArr) { safeName = true; canPrefab = false; }
                else if (baseName.test(elemName)) { safeName = true; canPrefab = basePrefab.test(elemName); }
              } else {
                const tk = f.tk || null;
                if (tk && UO && F.isAssign) {
                  try {
                    safeName = tk.equals(UO) || !!F.isAssign(UO, tk);
                    canPrefab = !!(F.isAssign(CP, tk) || F.isAssign(GO, tk) || tk.equals(GO) || tk.equals(CP) || tk.equals(TR));
                  } catch (e) { safeName = false; canPrefab = false; }
                }
                if (!safeName) {
                  const tn = String(f.type || '');
                  safeName = baseName.test(tn) || tn === 'Object';
                  canPrefab = basePrefab.test(tn);
                }
              }
              if (!safeName) continue;
              buf.writePointer(ptr(0)); F.fStatic(f.f, buf);
              const p = buf.readPointer();
              if (!validPtr(p)) continue;
              const fieldsOk = /(name|names|id|ids|gun|guns|weapon|weapons|item|items|list|prefab|prefabs|model|models|title|key|type)/i.test(f.name) &&
                !/desc|description|text|message|tip|info|hint|help|prompt/i.test(f.name);
              if (isArr) {
                const arr = readArray(p, 64);
                if (!arr) continue;
                for (const el of arr) {
                  let nm = '';
                  if (isStrArr) { if (validPtr(el)) nm = cleanName(il2Str(el, 64)); }
                  else nm = cleanName(objName(el));
                  if (!nm || NOISE_NAME.test(nm)) continue;
                  const asNade = isNadeCls || targetNade || NADE_WORD.test(nm);
                  const okNade = asNade && (isNadeCls || targetNade || NADE_WORD.test(nm));
                  const okGun = !asNade && isGunCls && (GUN_WORD.test(nm) || (fieldsOk && isGunName(nm, true)));
                  if (!okNade && !okGun) continue;
                  const realPrefab = (!isStrArr && canPrefab) ? prefabOf(el) : null;
                  addGunName(nm, asNade, { prefab: realPrefab, src: realPrefab ? 'static-arr' : 'static-arr-name', cls: name, k: gc.k });
                }
              } else {
                const nm = cleanName(objName(p)); if (!nm || NOISE_NAME.test(nm)) continue;
                const asNade = isNadeCls || targetNade || NADE_WORD.test(nm);
                if (asNade || (isGunCls && isGunName(nm, true))) {
                  const realPrefab = canPrefab ? prefabOf(p) : null;
                  addGunName(nm, asNade, { prefab: realPrefab, src: realPrefab ? 'static-obj' : 'static-obj-name', cls: name, k: gc.k });
                }
              }
            }
          } catch (e) {
            if (fieldErrs++ < 2) send('[wd:guns] field error ' + name + '.' + f.name + ': ' + e);
          }
        }
        let liveIsComp = false;
        try {
          if (gc.k) liveIsComp = !!(gc.k.equals(GO) || gc.k.equals(TR) || gc.k.equals(CP) || (F.isAssign && F.isAssign(CP, gc.k)));
        } catch (e) { liveIsComp = false; }
        for (const o of findObjs(gc.k, 80)) {
          const livePrefab = liveIsComp ? prefabOf(o) : null;
          const nm = cleanName(objName(o));
          if (nm) {
            const nade = isNadeCls || NADE_WORD.test(nm);
            if (nade || (isGunCls && !NOISE_NAME.test(nm) && isGunName(nm, true))) {
              addGunName(nm, nade, { prefab: livePrefab, template: livePrefab, src: livePrefab ? 'live' : 'live-name', cls: name, k: gc.k });
            }
          }
          for (const f of fields) {
            if (f.static || f.tc !== 0x0e || f.off <= 0 || f.off > 0x2000) continue;
            if (!/name|id|model|type|title|gun|weapon|item|skin|variant/i.test(f.name)) continue;
            let sp = null; try { sp = o.add(f.off).readPointer(); } catch (e) { continue; }
            if (!validPtr(sp)) continue;
            const sv = il2Str(sp, 64); if (!sv) continue;
            const nade = isNadeCls || NADE_WORD.test(sv) || /grenade|nade|frag/i.test(f.name);
            if (nade ? (NADE_WORD.test(sv) || isNadeCls || /grenade|nade|frag/i.test(f.name)) : ((isGunCls || /gun|weapon/i.test(f.name)) && isGunName(sv, true))) {
              addGunName(sv, nade, { prefab: livePrefab, template: livePrefab, src: livePrefab ? 'live-str' : 'live-str-name', cls: name, k: gc.k });
            }
          }
        }
      }
      for (const go of findObjs(GO, 3000)) {
        const nm = cleanName(objName(go));
        if (!nm || NOISE_NAME.test(nm)) continue;
        if (NADE_WORD.test(nm)) addGunName(nm, true, { prefab: go, src: 'go', cls: 'GameObject' });
        else if (isGunName(nm, false)) addGunName(nm, false, { prefab: go, src: 'go', cls: 'GameObject' });
      }
      }
      D.guns.sort((a, b) => a.name.localeCompare(b.name));
      D.grenades.sort((a, b) => a.name.localeCompare(b.name));
      D.guns.forEach((g, i) => { g.idx = i + 1; if (g.value === undefined && D.gunEnums.has(g.key)) g.value = D.gunEnums.get(g.key); });
      D.grenades.forEach((g, i) => { g.idx = i + 1; });
      collectSpawnHooks();
      D.gunsAt = Date.now();
      if (S.open && S.page === 'spawn') { try { refresh(); } catch (e) {} }
      if (!quiet || D.guns.length || D.grenades.length) {
        send('[wd:guns] guns=' + D.guns.length + ' grenades=' + D.grenades.length +
          ' names=' + D.guns.slice(0, 24).map((g) => g.name).join(', ') +
          (D.grenades.length ? ' | nades=' + D.grenades.slice(0, 8).map((g) => g.name).join(', ') : ''));
      }
    } catch (e) {
      try { send('[wd:guns] scan failed ' + e); } catch (e2) {}
    } finally { D.gunScanning = false; }
  }
  function collectSpawnHooks() {
    D.spawnHooks = [];
    const add = (id, name, argc) => {
      const k = vcls(id); if (!k) return;
      const mm = G.meth(k, name, argc); if (!mm) return;
      const sp = VSPEC[id];
      const params = [];
      for (let i = 0; i < Math.min(argc, 6); i++) params.push(paramType(mm, i));
      D.spawnHooks.push({ k, cls: sp[1], full: (sp[0] ? sp[0] + '.' : '') + sp[1], mm, name, argc,
        params, ret: lastReturnType(mm), static: methodStatic(mm), score: 100 });
    };
    // Verified spawn/loadout methods from WARDRAFT 1.0.0 metadata.
    add('itemNetwork', 'Spawn', 4);
    add('localLife', 'SpawnGun', 0);
    add('localLife', 'GiveLoadoutNowOrLater', 0);
    add('localLife', 'SpawnGunOnGround', 1);
    add('localLife', 'SpawnGunInHolster', 1);
    add('deathmatchItems', 'Loadout', 0);
  }
  function ensureGuns(force) {
    if (D.gunScanning || D.scanning) return;
    if (force || Date.now() - (D.gunsAt || 0) > 4000) scanGuns(!force);
  }
  // Used by the spawner page: run the heavy scan off the render path.
  function queueGunScan() {
    if (D.gunScanning || D.scanning || D.gunsQueued) return;
    if (Date.now() - (D.gunsAt || 0) <= 4000) return;
    D.gunsQueued = true;
    setTimeout(() => { D.gunsQueued = false; try { ensureGuns(false); } catch (e) {} }, 0);
  }
  function itemNetworkInstance() {
    const k = vcls('itemNetwork'); if (!k) return null;
    const gm = G.meth(k, 'get_Main', 0);
    if (gm) {
      const r = G.callSafe(gm, null, []);
      if (r && !r.isNull() && !LAST_THREW) return r;
    }
    const a = instances(k);
    return a.length ? a[0] : null;
  }
  function libraryKeyFor(entry, wantNade) {
    if (entry && entry.libKey) return entry.libKey;
    const lib = itemLibraryEntries();
    const nm = String((entry && entry.name) || '').toLowerCase();
    if (nm) {
      for (const le of lib) {
        if (!le.key) continue;
        const kl = le.key.toLowerCase();
        if (kl === nm) return le.key;
        if (le.prefab) {
          const pn = cleanName(il2Str(G.callSafe(m.name, le.prefab, []), 80)).toLowerCase();
          if (pn && pn === nm) return le.key;
        }
      }
      for (const le of lib) {
        if (!le.key) continue;
        const kl = le.key.toLowerCase();
        if (kl.indexOf(nm) >= 0 || nm.indexOf(kl) >= 0) return le.key;
      }
    }
    // Only synthetic guess entries may fall back to the first item of a kind.
    // A mismatched scanned name must fail instead of spawning a different gun.
    const allowDefault = !entry || entry.src === 'guess' || !nm;
    if (allowDefault) {
      const nadeK = vcls('grenade');
      const gunK = vcls('networkedGun') || vcls('gun');
      for (const le of lib) {
        if (!le.key || !le.prefab) continue;
        if (wantNade && nadeK && prefabHasComponent(le.prefab, nadeK)) return le.key;
        if (!wantNade && gunK && prefabHasComponent(le.prefab, gunK)) return le.key;
      }
    }
    return '';
  }
  function verifiedSpawnItem(entry, wantNade, pos, vel) {
    const k = vcls('itemNetwork'); if (!k) return { ok: false, obj: null, hook: null };
    const net = itemNetworkInstance(); if (!net) return { ok: false, obj: null, hook: null };
    const sp = G.meth(k, 'Spawn', 4); if (!sp) return { ok: false, obj: null, hook: null };
    const key = libraryKeyFor(entry, wantNade);
    if (!key) return { ok: false, obj: null, hook: null };
    const p = pos || { x: 0, y: 0, z: 0 };
    // Spawn(string key, Vector3 position, Quaternion rotation, SpawnOptions options).
    // A zeroed 64-byte buffer covers the 48-byte value struct.
    const args = [jstr(key) || ptr(0), G.vec(p.x, p.y, p.z), G.quat(0, 0, 0, 1), G.zero64()];
    const r = G.callSafe(sp, net, args);
    if (LAST_THREW) return { ok: false, obj: null, hook: null };
    if (r && !r.isNull()) return { ok: true, obj: r, hook: { cls: 'ItemNetwork', name: 'Spawn', key } };
    return { ok: false, obj: null, hook: null };
  }
  function trySpawnByApi(entry, wantNade, pos, vel) {
    return verifiedSpawnItem(entry, wantNade, pos, vel);
  }
  function tfOf(o) {
    if (!o || o.isNull()) return null;
    let t = G.callSafe(m.tr, o, []);
    if (t && !t.isNull() && !LAST_THREW) return t;
    t = G.callSafe(m.goTr, o, []);
    if (t && !t.isNull() && !LAST_THREW) return t;
    return null;
  }
  function prefabOf(o) {
    const t = tfOf(o); if (!t) return null;
    const g = G.callSafe(m.go, t, []);
    return g && !g.isNull() ? g : null;
  }
  function placeSpawned(obj, pos, vel, handT, hold) {
    const t = tfOf(obj); if (!t) return false;
    const go = G.callSafe(m.go, t, []);
    const realGo = go && !go.isNull() ? go : null;
    if (handT) {
      G.callSafe(m.setParent, t, [handT, G.b8(false)]);
      G.callSafe(m.setLpos, t, [G.vec(0, 0, 0)]);
      if (m.setLrot) G.callSafe(m.setLrot, t, [G.quat(0, 0, 0, 1)]);
    } else if (pos) {
      G.callSafe(m.setPos, t, [G.vec(pos.x, pos.y, pos.z)]);
    }
    if (realGo) {
      if (m.active) G.callSafe(m.active, realGo, [G.b8(true)]);
      const rb = G.callSafe(m.comp, realGo, [G.type(RB)]);
      if (rb && !rb.isNull()) {
        if (hold && handT) { G.callSafe(m.kin, rb, [G.b8(true)]); G.callSafe(m.grav, rb, [G.b8(false)]); }
        else {
          G.callSafe(m.kin, rb, [G.b8(false)]);
          G.callSafe(m.grav, rb, [G.b8(true)]);
          if (vel) G.callSafe(m.vel, rb, [G.vec(vel.x, vel.y, vel.z)]);
        }
      }
    }
    return true;
  }
  function instantiateFrom(src, pos, handT, opts) {
    opts = opts || {};
    if (!src || src.isNull()) return null;
    let r = null;
    if (m.inst1) { r = G.callSafe(m.inst1, null, [src]); if (LAST_THREW) r = null; }
    if ((!r || r.isNull()) && m.inst2) {
      r = G.callSafe(m.inst2, null, [src, handT || ptr(0)]);
      if (LAST_THREW) r = null;
    }
    if (!r || r.isNull()) return null;
    const t = tfOf(r);
    if (!t) return null;
    const go = G.callSafe(m.go, t, []);
    const realGo = go && !go.isNull() ? go : null;
    placeSpawned(r, pos, opts.velocity || null, handT || null, !!opts.hold);
    return { t, go: realGo, res: r };
  }
  function triggerGrenade(res, entry) {
    let go = res && res.go ? res.go : null;
    if (!go && res && res.res) {
      const tf = tfOf(res.res);
      if (tf) { const g = G.callSafe(m.go, tf, []); if (g && !g.isNull()) go = g; }
    }
    if (!go || go.isNull()) return false;
    const gk = vcls('grenade'); if (!gk) return false;
    let comp = G.callSafe(m.comp, go, [G.type(gk)]);
    if (!comp || comp.isNull()) comp = goCompChild(go, gk);
    if (!comp || comp.isNull()) return false;
    // Verified path: arm through GoLive(fuse, thrower, local), then call Explode().
    let armed = false;
    const gl = G.meth(gk, 'GoLive', 3);
    if (gl) {
      const ka = localActor();
      G.callSafe(gl, comp, [G.f32(0.05), G.i32(ka === null ? 0 : ka), G.b8(true)]);
      if (!LAST_THREW) armed = true;
    }
    const ex = G.meth(gk, 'Explode', 0);
    if (ex) { G.callSafe(ex, comp, []); if (!LAST_THREW) return true; }
    if (armed) return true;
    const pp = G.meth(gk, 'PullPin', 1);
    if (pp) { G.callSafe(pp, comp, [G.b8(true)]); if (!LAST_THREW) return true; }
    return false;
  }
  function spawnGrenadeAt(pos, opts) {
    opts = opts || {};
    ensureGuns();
    const list = D.grenades.length ? D.grenades : [];
    const guesses = ['Grenade', 'FragGrenade', 'Frag Grenade', 'HE Grenade', 'M67']; 
    const ordered = list.slice().sort((a, b) => ((b.libKey ? 2 : 0) + ((b.prefab || b.template) ? 1 : 0)) - ((a.libKey ? 2 : 0) + ((a.prefab || a.template) ? 1 : 0)));
    let entry = ordered[0] || { name: guesses[0], idx: 1, prefab: null, template: null, cls: '', k: null, src: 'guess' };
    if (!entry.libKey && !entry.prefab && !entry.template) {
      for (const nm of guesses) { if (!D.grenadeMap.has(nm.toLowerCase())) { entry = { name: nm, idx: 1, prefab: null, template: null, cls: '', k: null, src: 'guess' }; break; } }
    }
    let api = trySpawnByApi(entry, true, pos, opts.velocity || null);
    if (!api.ok) {
      for (const e of list) {
        if (e === entry) continue;
        api = trySpawnByApi(e, true, pos, opts.velocity || null);
        if (api.ok) { entry = e; break; }
      }
    }
    if (api.ok) {
      let moved = false;
      if (api.obj) {
        moved = placeSpawned(api.obj, pos, opts.velocity || null, null, false);
        if (opts.explode) {
          const tf = tfOf(api.obj);
          const go = tf ? G.callSafe(m.go, tf, []) : null;
          triggerGrenade({ go: go && !go.isNull() ? go : null, res: api.obj }, entry);
        }
      }
      return { ok: true, moved, obj: api.obj, src: 'api' };
    }
    const src = entry.prefab || entry.template;
    if (src) {
      const res = instantiateFrom(src, pos, null, { velocity: opts.velocity || null, hold: false });
      if (res) {
        if (opts.explode) triggerGrenade(res, entry);
        return { ok: true, moved: true, obj: res.res, src: 'prefab' };
      }
    }
    return { ok: false, moved: false, obj: null, src: 'none' };
  }
  function throwGrenade(drop) {
    const ray = wristRay();
    if (!ray) { bad('wrist'); return false; }
    const target = wristAimPoint(8) || { x: ray.o.x + ray.f.x * 7, y: ray.o.y + ray.f.y * 7, z: ray.o.z + ray.f.z * 7 };
    let origin, vel;
    if (drop) {
      origin = { x: ray.o.x + ray.f.x * 0.25, y: ray.o.y - 0.08, z: ray.o.z + ray.f.z * 0.25 };
      vel = { x: ray.f.x * 0.6, y: -1.4, z: ray.f.z * 0.6 };
    } else {
      origin = { x: target.x, y: target.y + 0.35, z: target.z };
      const d = unitVec({ x: target.x - origin.x, y: target.y - origin.y, z: target.z - origin.z }) || ray.f;
      vel = { x: d.x * 2.5, y: d.y * 2.5, z: d.z * 2.5 };
    }
    const r = spawnGrenadeAt(origin, { velocity: vel, explode: !drop });
    if (r.ok) {
      send('[wd:nade] ' + (drop ? 'drop' : 'spawn') + ' src=' + r.src + ' moved=' + r.moved + ' wrist=' + !ray.fallback);
      say(drop ? 'drop nade' : 'nade');
      return true;
    }
    bad('grenade');
    return false;
  }
  function nuke() {
    const ray = wristRay();
    const target = wristAimPoint(9);
    if (!target || !ray) { bad('wrist aim'); return 0; }
    ensureGuns();
    let placed = 0, ok = 0;
    for (let i = 0; i < 10; i++) {
      const a = (i / 10) * Math.PI * 2;
      const rad = 0.9 + (i % 2) * 0.35;
      const p = { x: target.x + Math.cos(a) * rad, y: target.y + 0.45 + (i % 3) * 0.3, z: target.z + Math.sin(a) * rad };
      const v = { x: -Math.cos(a) * 2.2, y: -1.2, z: -Math.sin(a) * 2.2 };
      const r = spawnGrenadeAt(p, { velocity: v, explode: true });
      if (r.ok) ok++;
      if (r.moved) placed++;
    }
    send('[wd:nuke] target=' + [target.x, target.y, target.z].map((n) => n.toFixed(1)).join(',') +
      ' player=' + (target.player ? 'yes' : 'no') + ' placed=' + placed + ' ok=' + ok + ' viaWrist=' + !ray.fallback);
    if (placed > 0) { say('nuke ' + placed); return placed; }
    if (ok > 0) { say('nade ' + ok + ' not placed'); return ok; }
    bad('grenade');
    return 0;
  }
  function findGunEntry(name) {
    if (!name) return null;
    const key = String(name).toLowerCase();
    if (D.gunMap.has(key)) return D.gunMap.get(key);
    return D.guns.find((g) => g.key.indexOf(key) >= 0 || key.indexOf(g.key) >= 0) || null;
  }
  function spawnInHand(entryOrName) {
    ensureGuns();
    if (!D.guns.length) { bad('gun names'); return false; }
    const g = typeof entryOrName === 'string' ? findGunEntry(entryOrName) : entryOrName;
    if (!g) { bad('gun name'); return false; }
    const w = wristPose();
    const f = w ? (unitVec(w.fwd) || { x: 0, y: 0, z: 1 }) : { x: 0, y: 0, z: 1 };
    const pos = w ? { x: w.pos.x + f.x * 0.25, y: w.pos.y, z: w.pos.z + f.z * 0.25 } : null;
    const handT = w && !w.fallback ? w.t : null;
    const src = g.prefab || g.template;
    const api = trySpawnByApi(g, false, pos, null);
    if (api.ok && api.obj) {
      if (placeSpawned(api.obj, pos, null, handT, !!handT)) {
        send('[wd:hand] ' + g.name + ' via=api moved=true wrist=' + !!handT);
        say(handT ? 'hand ' + g.name : 'gun ' + g.name);
        return true;
      }
    }
    if (src) {
      const res = instantiateFrom(src, pos, handT, { hold: !!handT });
      if (res) {
        send('[wd:hand] ' + g.name + ' via=prefab wrist=' + !!handT);
        say(handT ? 'hand ' + g.name : 'gun ' + g.name);
        return true;
      }
    }
    bad('gun ' + g.name);
    return false;
  }
  function spawnRandomGuns() {
    ensureGuns();
    if (!D.guns.length) { bad('gun names'); return 0; }
    const target = wristAimPoint(8);
    if (!target) { bad('wrist aim'); return 0; }
    const want = 2 + Math.floor(Math.random() * 9);
    const used = [];
    let made = 0;
    for (let i = 0; i < want; i++) {
      const g = D.guns[Math.floor(Math.random() * D.guns.length)];
      used.push(g.name);
      const a = (i / want) * Math.PI * 2;
      const rad = 0.7 + (i % 3) * 0.35;
      const p = { x: target.x + Math.cos(a) * rad, y: target.y + 0.35 + (i % 2) * 0.3, z: target.z + Math.sin(a) * rad };
      let ok = false;
      const r = trySpawnByApi(g, false, p, null);
      if (r.ok) {
        ok = true;
        if (r.obj) placeSpawned(r.obj, p, { x: 0, y: 0.4, z: 0 }, null, false);
      }
      if (!ok) {
        const src = g.prefab || g.template;
        if (src) {
          const res = instantiateFrom(src, p, null, { velocity: { x: 0, y: 0.4, z: 0 }, hold: false });
          ok = !!res;
        }
      }
      if (ok) made++;
    }
    send('[wd:spawn] random guns ' + made + '/' + want + ': ' + used.join(', '));
    if (made > 0) { say('guns ' + made); return made; }
    bad('gun spawn');
    return 0;
  }
  function dumpGunNames() {
    ensureGuns();
    for (const g of D.guns) {
      send('[wd:gun] ' + g.name + ' src=' + (g.src || 'none') + ' prefab=' + (g.prefab ? 'yes' : 'no') +
        ' template=' + (g.template ? 'yes' : 'no') + ' libKey=' + (g.libKey || '-') + (g.value !== undefined ? ' value=' + g.value : ''));
    }
    for (const g of D.grenades) {
      send('[wd:nade-name] ' + g.name + ' src=' + (g.src || 'none') + ' prefab=' + (g.prefab ? 'yes' : 'no') +
        ' template=' + (g.template ? 'yes' : 'no'));
    }
    for (const h of D.spawnHooks.slice(0, 20)) {
      send('[wd:spawn-hook] ' + (h.full || h.cls) + '.' + h.name + ' argc=' + h.argc + ' params=' + h.params.join(',') + (h.static ? ' static' : ''));
    }
    send('[wd:guns] total guns=' + D.guns.length + ' grenades=' + D.grenades.length + ' spawnHooks=' + D.spawnHooks.length);
    say('guns ' + D.guns.length);
  }

  // ------------------------------------------------------------------- unban
  const UB = { on: false, hooks: [], names: [] };
  const VERIFIED_BAN_METHODS = [
    ['hubVerdicts', 'Banned', 1],
    ['hubVerdicts', 'BannedByHub', 1],
    ['hubVerdicts', 'BannedByRelay', 1],
    ['hubVerdicts', 'get_AnyBan', 0],
    ['backendBoot', 'get_Banned', 0],
    ['hubVerdictLink', 'UidExcluded', 1]
  ];
  function unbanSet(on) {
    if (!on) {
      for (const l of UB.hooks) { try { l.detach(); } catch (e) {} }
      UB.hooks = []; UB.names = []; UB.on = false;
      return true;
    }
    if (UB.on) return true;
    const seenCode = new Set();
    for (const spec of VERIFIED_BAN_METHODS) {
      const id = spec[0], name = spec[1], argc = spec[2];
      const k = vcls(id); if (!k) continue;
      const mm = G.meth(k, name, argc); if (!mm) continue;
      let code = null; try { code = mm.readPointer(); } catch (e) { code = null; }
      if (!code || code.isNull()) continue;
      const key = code.toString();
      if (seenCode.has(key)) continue;
      const range = Process.findRangeByAddress(code);
      if (!range || !range.protection.includes('x')) continue;
      seenCode.add(key);
      const clsN = VSPEC[id][1];
      try {
        const l = Interceptor.attach(code, { onLeave(v) { try { v.replace(ptr(0)); } catch (e) {} } });
        UB.hooks.push(l); UB.names.push(clsN + '.' + name);
        send('[wd:unban] ' + clsN + '.' + name + ' -> false');
      } catch (e) {}
    }
    if (!UB.hooks.length) { bad('unban hook'); return false; }
    UB.on = true;
    send('[wd:unban] armed ' + UB.hooks.length + ' verified ban checks');
    return true;
  }

  // --------------------------------------------------------------------- mods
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
  function scaleBody() {
    if (S.scale === 1 && S.lastScale === 1) { S.scaleKey = ''; return; }
    const b = body(); if (!b || !b.p) return;
    const t = tfAny(b.p); if (!t) return;
    const key = b.p.toString();
    if (S.scaleKey !== key) { S.scaleKey = key; S.lastScale = 1; }
    S.lastScale = S.scale;
    const s = S.scale;
    // Apply every tick while changed so a respawn or animation cannot reset it.
    G.callSafe(m.scale, t, [G.vec(s, s, s)]);
  }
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
  function rigNodesFor(root) {
    const out = [];
    const blocked = camChainSet();
    let level = [root];
    for (let d = 0; d < 3 && level.length && out.length < 6; d++) {
      const next = [];
      for (const tr of level) {
        const cnt = G.int(G.callSafe(m.childCount, tr, []));
        for (let i = 0; i < cnt && i < 24 && out.length < 6; i++) {
          const ch = G.callSafe(m.child, tr, [G.i32(i)]);
          if (!ch || ch.isNull()) continue;
          const s = il2Str(G.callSafe(m.name, ch, []), 64);
          const match = /visual|rig|body|avatar|model/i.test(s);
          // Never disable a node that contains the VR camera.
          if (match && !blocked.has(ch.toString())) {
            const go = G.callSafe(m.go, ch, []);
            if (go && !go.isNull()) out.push(go);
          } else {
            next.push(ch);
          }
        }
      }
      level = next;
    }
    if (out.length) return out;
    // Fall back to named parents, but never disable the player root or camera ancestors.
    let cur = G.callSafe(m.parent, root, []);
    for (let i = 0; i < 4 && cur && !cur.isNull() && out.length < 3; i++) {
      const s = il2Str(G.callSafe(m.name, cur, []), 64);
      if (/visual|rig|body|avatar|model/i.test(s) && !blocked.has(cur.toString())) {
        const go = G.callSafe(m.go, cur, []);
        if (go && !go.isNull()) out.push(go);
      }
      const p2 = G.callSafe(m.parent, cur, []);
      cur = p2 && !p2.isNull() ? p2 : null;
    }
    return out;
  }
  function restoreGhostTracked(keep) {
    const kept = keep ? new Set(keep.map((go) => go.toString())) : null;
    for (const go of S.rigNodes) {
      if (!kept || !kept.has(go.toString())) G.callSafe(m.active, go, [G.b8(true)]);
    }
    S.rigNodes = keep || [];
  }
  function hideRigApply(p, announce) {
    const root = p ? tfAny(p) : null;
    if (!root) {
      restoreGhostTracked();
      S.ghostOwner = '';
      if (announce) bad('rig');
      return false;
    }
    const nodes = rigNodesFor(root);
    restoreGhostTracked(nodes);
    for (const go of nodes) G.callSafe(m.active, go, [G.b8(false)]);
    S.ghostOwner = nodes.length ? p.toString() : '';
    S.ghostAt = Date.now();
    if (announce) say(nodes.length ? 'rig hidden' : 'no rig found');
    return nodes.length > 0;
  }
  function hideRig(on) {
    const p = S.localPtr || localPlayer();
    if (on) {
      if (S.rigNodes.length && p && S.ghostOwner === p.toString()) return true;
      S.ghostOwner = '';
      return hideRigApply(p, true);
    }
    // Restore every tracked node first, then rescan the current rig, so a
    // respawn cannot leave hidden nodes behind.
    restoreGhostTracked();
    if (p) {
      const root = tfAny(p);
      if (root) for (const go of rigNodesFor(root)) G.callSafe(m.active, go, [G.b8(true)]);
    }
    S.ghostOwner = ''; S.ghostAt = 0;
    say('rig shown');
    return true;
  }
  function ghostSync(now) {
    if (!S.toggles.ghost) return;
    if (now - (S.ghostAt || 0) < 500) return;
    S.ghostAt = now;
    const p = S.localPtr || localPlayer();
    if (!p) { restoreGhostTracked(); S.ghostOwner = ''; return; }
    const root = tfAny(p);
    if (!root) { restoreGhostTracked(); S.ghostOwner = ''; return; }
    const fresh = rigNodesFor(root);
    restoreGhostTracked(fresh);
    for (const go of fresh) G.callSafe(m.active, go, [G.b8(false)]);
    S.ghostOwner = fresh.length ? p.toString() : '';
  }
  function noclip(on) {
    const b = body(); if (!b || !b.rb) return false;
    G.callSafe(m.kin, b.rb, [G.b8(on)]);
    return !LAST_THREW;
  }
  const PLAT = [];
  function platform() {
    const b = body(); if (!b || !b.p) return;
    const p = posOf(b.p);
    const h = prim(3, 1.2, 0.06, T().line, 1, 'wd_plat', true);
    if (!h) return;
    G.callSafe(m.setPos, h.t, [G.vec(p.x, p.y - 0.55, p.z)]);
    PLAT.push(h);
    if (PLAT.length > 3) kill1(PLAT.shift());
  }
  function dropPlatforms() { while (PLAT.length) kill1(PLAT.pop()); }

  function realMaxHealth() {
    const kd = vcls('dmgProfile');
    if (kd) {
      const ga = G.meth(kd, 'get_Active', 0);
      if (ga) {
        const a = G.callSafe(ga, null, []);
        if (a && !a.isNull() && !LAST_THREW) {
          const f = G.fld(kd, 'maxHealth');
          const off = f ? G.off(f) : 0;
          if (off > 0) {
            try { const v = a.add(off).readS32(); if (v > 0 && v < 100000) return v; } catch (e) {}
          }
        }
      }
    }
    return 0;
  }
  function localHealth() {
    const k = vcls('pcs'); if (!k) return null;
    const gh = G.meth(k, 'get_Health', 0);
    const sh = G.meth(k, 'SetHealth', 1) || G.meth(k, 'set_Health', 1);
    if (!gh || !sh) return null;
    const p = S.localPtr || verifiedLocal();
    if (!p || p.isNull()) return null;
    const r = G.callSafe(gh, p, []);
    if (!r || r.isNull() || LAST_THREW) return null;
    const hp = G.int(r);
    if (!isFinite(hp) || hp < 0) return null;
    const gd = G.meth(k, 'get_IsDead', 0);
    const sd = G.meth(k, 'set_IsDead', 1) || G.meth(k, 'SetIsDead', 1);
    return { p: p, get: gh, set: sh, hp: hp, deadGet: gd, deadSet: sd };
  }
  function writeHealth(h, hp) {
    G.callSafe(h.set, h.p, [G.i32(hp)]);
    return !LAST_THREW;
  }
  function deadFlag(h) {
    if (!h.deadGet) return false;
    const r = G.callSafe(h.deadGet, h.p, []);
    return !!(r && !r.isNull() && !LAST_THREW && G.bool(r));
  }
  function clearDead(h) {
    if (!h.deadSet || !deadFlag(h)) return false;
    G.callSafe(h.deadSet, h.p, [G.b8(false)]);
    return !LAST_THREW;
  }
  function healthTop(h) {
    const real = realMaxHealth();
    if (real > 0) { S.healthMax = real; return real; }
    if (S.healthMax <= 0 || h.hp > S.healthMax) S.healthMax = Math.max(100, S.healthMax || 0, h.hp);
    return S.healthMax;
  }
  function healthMax() {
    const h = localHealth();
    if (!h) return 0;
    return healthTop(h);
  }
  function applyHealthMods() {
    if (!S.toggles.god) return;
    const h = localHealth(); if (!h) return;
    const max = healthTop(h);
    if (h.hp <= 0) { clearDead(h); writeHealth(h, max); return; }
    if (h.hp < max) writeHealth(h, max);
    if (deadFlag(h)) clearDead(h);
  }
  function modsOn() {
    // Persistent mods count as active even when every toggle is off, so
    // speed, scale and gravity still settle after the menu closes or panic.
    if (S.selfGrav || S.speed !== 1 || S.speedApplied !== 1 || S.scale !== 1 || S.lastScale !== 1) return true;
    for (const k in S.toggles) if (S.toggles[k]) return true;
    return false;
  }
  function mods(now) {
    if (S.toggles.noGrav || S.toggles.noclip || S.toggles.fly || S.selfGrav) {
      const b = body();
      if (b && b.rb) {
        if (S.toggles.noGrav) { G.callSafe(m.grav, b.rb, [G.b8(false)]); S.selfGrav = true; }
        else if (S.selfGrav) { G.callSafe(m.grav, b.rb, [G.b8(true)]); S.selfGrav = false; }
        if (S.toggles.noclip) G.callSafe(m.kin, b.rb, [G.b8(true)]);
        if (S.toggles.fly && !S.open) {
          const c = camT();
          const f = c ? fwdOf(c) : { x: 0, y: 0, z: 1 };
          G.callSafe(m.vel, b.rb, [G.vec(f.x * 3, f.y * 3 + 1.2, f.z * 3)]);
        }
      }
    }
    if (S.toggles.plat && now - (S.platAt || 0) > 120) { S.platAt = now; platform(); }
    if (S.toggles.tele && !S.open && now - (S.teleAt || 0) > 420) { S.teleAt = now; teleToAim(); }
    ghostSync(now);
    speed(); scaleBody(); applyWeaponMods(); applyHealthMods();
  }

  // --------------------------------------------------------------------- ESP
  function boxedColor(r) {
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
  function readColor(mm) {
    if (m.hasProp && m.colGetName) {
      const nm = jstr('_BaseColor');
      if (nm) {
        const h = G.callSafe(m.hasProp, mm, [nm]);
        if (h && !h.isNull() && !LAST_THREW && G.bool(h)) {
          const c = boxedColor(G.callSafe(m.colGetName, mm, [nm]));
          if (c) return c;
        }
      }
    }
    if (!m.colGet) return null;
    return boxedColor(G.callSafe(m.colGet, mm, []));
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
  function tintTarget(p) {
    if (!m.compsInChild || !RN) return;
    let arr = null;
    try { arr = G.callSafe(m.compsInChild, p, [G.type(RN)]); } catch (e) { arr = null; }
    if (!arr || arr.isNull() || LAST_THREW) return;
    let n = 0;
    try { n = arr.add(ARRLEN).readU32(); } catch (e) { return; }
    const key = p.toString();
    for (let i = 0; i < n && i < 24; i++) {
      let rp = null;
      try { rp = arr.add(ARR0 + i * Process.pointerSize).readPointer(); } catch (e) { rp = null; }
      if (!rp || rp.isNull()) continue;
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
        S.tinted.set(mk, { m: mp, c: orig, p: key });
        writeColor(mp, want);
      }
    }
  }
  function pruneTinted(list) {
    const alive = new Set();
    for (const p of list) alive.add(p.toString());
    for (const entry of Array.from(S.tinted.entries())) {
      if (alive.has(entry[1].p)) continue;
      writeColor(entry[1].m, entry[1].c);
      S.tinted.delete(entry[0]);
    }
  }
  function restoreEsp() {
    if (!S.tinted.size) return;
    // Keep every saved color until here, so a target that goes inactive and
    // comes back never has its ESP color saved as the original.
    for (const entry of Array.from(S.tinted.entries())) {
      writeColor(entry[1].m, entry[1].c);
      S.tinted.delete(entry[0]);
    }
  }
  function clearTags() {
    for (const entry of Array.from(S.tags.entries())) kill1(entry[1].h);
    S.tags.clear();
  }
  function applyTags(list) {
    const cam = camT();
    const camP = cam ? posOf(cam) : null;
    const camF = cam ? fwdOf(cam) : null;
    const alive = new Set();
    let idx = 0;
    for (const p of list) {
      if (idx >= 16) break;
      idx++;
      const key = p.toString();
      alive.add(key);
      const q = posOf(p);
      let label = clip(nameOf(p), 20);
      if (camP) {
        const d = Math.hypot(q.x - camP.x, q.y - camP.y, q.z - camP.z);
        if (isFinite(d)) label += '  ' + Math.round(d) + 'm';
      }
      let tag = S.tags.get(key);
      if (!tag) {
        const h = text(label, 44, espHex(), 4, 1, 0.0045);
        if (!h) continue;
        tag = { h, txt: label };
        S.tags.set(key, tag);
      } else if (tag.txt !== label) {
        tag.txt = label;
        G.callSafe(m.tText, tag.h.tm, [jstr(label)]);
      }
      G.callSafe(m.setPos, tag.h.t, [G.vec(q.x, q.y + 1.9, q.z)]);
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
    const list = players();
    if (esp) { pruneTinted(list); for (const p of list) tintTarget(p); }
    if (tags) applyTags(list);
  }

  // ------------------------------------------------------------- aim + target
  function aimTarget() {
    const c = camT(); if (!c) return null;
    const o = posOf(c), f = fwdOf(c);
    const cos = Math.cos(AIM_DEG * Math.PI / 180);
    let best = null, bd = 1e9;
    for (const p of players()) {
      const q = posOf(p);
      const dx = q.x - o.x, dy = q.y - o.y, dz = q.z - o.z;
      const d = Math.hypot(dx, dy, dz);
      if (d < 0.2 || d > AIM_MAX) continue;
      if ((dx * f.x + dy * f.y + dz * f.z) / d < cos) continue;
      if (d < bd) { bd = d; best = p; }
    }
    return best;
  }
  function teleToAim() {
    const t = aimTarget(); if (!t) return;
    const c = posOf(t), b = body(); if (!b || !b.p) return;
    const tr = tfAny(b.p); if (!tr) return;
    G.callSafe(m.setPos, tr, [G.vec(c.x, c.y + 0.1, c.z)]);
  }
  function target() {
    if (S.target && players().some((p) => p.equals(S.target))) return S.target;
    S.target = null;
    return null;
  }
  function contact(now) {
    if (!S.toggles.touchFling && !S.toggles.touchKill) return;
    if (S.open) return;
    if (now - S.cAt < 160) return;
    S.cAt = now;
    const b = body(); if (!b || !b.p) return;
    const me = posOf(b.p);
    for (const p of players()) {
      const k = p.toString();
      if (now - (S.cd[k] || 0) < TOUCH_CD) continue;
      const q = posOf(p);
      const dx = q.x - me.x, dy = q.y - me.y, dz = q.z - me.z;
      if (dx * dx + dy * dy + dz * dz > TOUCH_R * TOUCH_R) continue;
      S.cd[k] = now;
      if (Object.keys(S.cd).length > 64) S.cd = {};
      if (S.toggles.touchFling) fling(p, true);
      if (S.toggles.touchKill) kill(p, true);
    }
  }
  function aimFire(now) {
    if (!S.toggles.aimFling && !S.toggles.aimKill && !S.toggles.aimTele) {
      S.aimLatch = false;
      return;
    }
    const on = held('rt');
    if (!on) { S.aimLatch = false; return; }
    if (S.open || S.aimLatch) return;
    S.aimLatch = true;
    if (now - S.aimAt < AIM_CD) return;
    S.aimAt = now;
    const t = aimTarget(); if (!t) return;
    if (S.toggles.aimTele) { teleTo(t) ? say('tp') : bad('tp'); }
    if (S.toggles.aimFling) fling(t, true);
    if (S.toggles.aimKill) kill(t, true);
  }

  // ------------------------------------------------------------ auto hooks
  const TCNAME = {
    0x01: 'void', 0x02: 'bool', 0x03: 'char', 0x04: 'sbyte', 0x05: 'byte', 0x06: 'short', 0x07: 'ushort',
    0x08: 'int', 0x09: 'uint', 0x0a: 'long', 0x0b: 'ulong', 0x0c: 'float', 0x0d: 'double', 0x0e: 'string',
    0x0f: 'ptr', 0x11: 'struct', 0x12: 'class', 0x14: 'array', 0x15: 'interface', 0x18: 'uintptr',
    0x19: 'intptr', 0x1c: 'object', 0x1d: 'array', 0x55: 'enum'
  };
  const D = {
    ready: false, scanning: false, imageCount: 0, classCount: 0, capped: false, note: '',
    names: [], others: [], list: [], player: null,
    localFields: [], localMethods: [], nameFields: [], nameMethods: [],
    weaponHooks: { recoil: [], spread: [], ammo: [] },
    killHooks: [], kickHooks: [], unlockHooks: [], spawnHooks: [],
    guns: [], gunMap: new Map(), grenades: [], grenadeMap: new Map(), gunEnums: new Map(),
    gunsAt: 0, gunScanning: false,
    roles: { weapons: 0, health: 0, cosmetics: 0, spawners: 0, network: 0 },
    lines: [], roleLines: []
  };
  const FLAGBUF = Memory.alloc(4);
  function tcName(tc) { return TCNAME[tc] || ''; }
  function typeLabel(tc, cn) {
    if (tc === 0x1d) return /\[\]$/.test(cn || '') ? cn : (cn || 'array') + '[]';
    if (tc === 0x11 || tc === 0x12) return cn || tcName(tc) || ('t' + tc.toString(16));
    return tcName(tc) || cn || ('t' + tc.toString(16));
  }
  function fieldType(f) {
    let tc = 0, cn = '', k = null;
    try {
      const t = F.fType ? F.fType(f) : null;
      if (t && !t.isNull()) {
        if (F.tType) tc = F.tType(t);
        if (F.tClass) { k = F.tClass(t); if (k && !k.isNull()) cn = kNameOf(k); else k = null; }
      }
    } catch (e) {}
    return { tc: tc, label: typeLabel(tc, cn), k: k };
  }
  function methodStatic(mm) {
    if (!F.mFlags) return false;
    try { FLAGBUF.writeU32(0); return (F.mFlags(mm, FLAGBUF) & 0x10) !== 0; } catch (e) { return false; }
  }
  function scoreClass(name) {
    let s = 0;
    if (/^(Local)?Player(Controller|Character|Rig|Network|Entity|Script|Object|Handler|State)?$/i.test(name)) s += 140;
    else if (/^(VRPlayer|NetworkPlayer|WardraftPlayer|PlayerCharacter|PlayerNetwork|PlayerController|LocalPlayer)/i.test(name)) s += 120;
    else if (/player/i.test(name)) s += 55;
    if (/health|vital|damage|hittable/i.test(name)) s += 75;
    if (/weapon|firearm|rifle|pistol|shotgun|sniper|smg|launcher|blaster|grenade|explosive|throwable|(^|[^a-z])gun([^a-z]|$)|shoot|recoil|ammo|magazine|bullet/i.test(name)) s += 70;
    if (/(weapon|gun|item)/i.test(name) && /(catalog|database|registry|definition|prefab|config|info|data|list)/i.test(name)) s += 40;
    if (/cosmetic|unlock|inventory|wardrobe|skin|shop|purchase|owned|loadout/i.test(name)) s += 65;
    if (/spawn/i.test(name)) s += 45;
    if (/network|room|match|lobby|session/i.test(name)) s += 35;
    if (/kill|respawn/i.test(name)) s += 30;
    if (/(^|[^a-z])(rig|body|hands?|arms?)([^a-z]|$)/i.test(name)) s += 25;
    if (/locomotion|movement|grab|climb/i.test(name)) s += 20;
    if (/avatar/i.test(name)) s += 45;
    if (/manager|system|service|data|list|ui|hud|menu|button|text|view|icon|prefab|audio|sound|animation/i.test(name)) s -= 15;
    if (/test|dummy|mock/i.test(name)) s -= 40;
    return s;
  }
  function isGameImage(n) {
    if (/^Assembly-CSharp/i.test(n)) return true;
    if (/^(UnityEngine|Unity\.|System|mscorlib|Mono\.|netstandard|Microsoft|Windows|Photon|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|DOTween|Newtonsoft|Novell|I18N|Il2Cpp|BepInEx|Firebase|Google|PlayFab|Pico|OpenXR|com\.|Fusion\.|Fusion$|Mirror\.|Mirror$|FishNet|Netcode|Steamworks|Cinemachine|Vuplex|Spatial|Nakama)/i.test(n)) return false;
    return /\.dll$/i.test(n);
  }
  function introspect(ci) {
    ci.parent = ''; ci.component = false;
    const parents = [];
    if (F.kParent) {
      try {
        const chain = [];
        let p = F.kParent(ci.k);
        for (let i = 0; i < 6 && p && !p.isNull(); i++) {
          const n = kNameOf(p);
          if (n) { chain.push(n); parents.push({ p: p, n: n }); }
          p = F.kParent(p);
        }
        ci.parent = chain[0] || '';
        ci.component = chain.some((n) => n === 'MonoBehaviour' || n === 'Behaviour' || n === 'Component');
      } catch (e) {}
    }
    const skipBase = { MonoBehaviour: 1, Behaviour: 1, Component: 1, Object: 1 };
    const seenF = new Set(), seenM = new Set();
    const readFields = (k, inherited) => {
      if (!F.flds || !F.fName) return;
      const it = Memory.alloc(Process.pointerSize); it.writePointer(ptr(0));
      for (let i = 0; i < 160 && ci.fields.length < 200; i++) {
        let f = null; try { f = F.flds(k, it); } catch (e) { break; }
        if (!f || f.isNull()) break;
        const nm = cRead(F.fName(f));
        if (!nm || nm.indexOf('<') >= 0 || seenF.has(nm)) continue;
        seenF.add(nm);
        let flags = 0; try { flags = F.fFlags ? F.fFlags(f) : 0; } catch (e) {}
        const ft = fieldType(f);
        const off = G.off(f);
        ci.fields.push({ f: f, name: nm, off: off, tc: ft.tc, type: ft.label, static: !!(flags & 0x10), inherited: !!inherited });
      }
    };
    const readMethods = (k, inherited) => {
      if (!F.meths || !F.mName) return;
      const it = Memory.alloc(Process.pointerSize); it.writePointer(ptr(0));
      for (let i = 0; i < 256 && ci.methods.length < 300; i++) {
        let mm = null; try { mm = F.meths(k, it); } catch (e) { break; }
        if (!mm || mm.isNull()) break;
        const nm = cRead(F.mName(mm));
        if (!nm || nm.indexOf('<') >= 0 || nm.indexOf('>') >= 0) continue;
        const argc = F.mPar ? (F.mPar(mm) >>> 0) : 0;
        const params = [];
        const lim = Math.min(argc, 6);
        for (let j = 0; j < lim; j++) {
          const t = paramType(mm, j);
          params.push(tcName(t) || ('t' + t.toString(16)));
        }
        // Keep overloads that share a name and argument count but differ in types.
        const mkey = nm + '|' + argc + '|' + params.join(',');
        if (seenM.has(mkey)) continue;
        seenM.add(mkey);
        if (argc > lim) params.push('...');
        ci.methods.push({ mm: mm, name: nm, argc: argc, ret: lastReturnType(mm), params: params, static: methodStatic(mm), inherited: !!inherited });
      }
    };
    readFields(ci.k, false);
    readMethods(ci.k, false);
    for (const pa of parents) {
      if (skipBase[pa.n]) continue;
      // Merge base-class members (for example NetworkBehaviour.IsOwner).
      readFields(pa.p, true);
      readMethods(pa.p, true);
    }
  }

  function addVerifiedClass(list, ns, name) {
    const k = cls(ns, name); if (!k) return null;
    const old = list.find((c) => c.k && c.k.equals(k));
    if (old) return old;
    const ci = { k, ns, name, score: 500, img: 'verified', parent: '', component: false, fields: [], methods: [] };
    introspect(ci);
    list.push(ci);
    return ci;
  }
  function buildVerifiedPlayer() {
    const k = vcls('pcs'); if (!k) return false;
    const ci = { k, ns: 'Wardraft.Combat', name: 'PlayerCombatState', score: 999, img: 'verified', parent: '', component: false, fields: [], methods: [] };
    introspect(ci);
    D.player = ci;
    D.localFields = []; D.localMethods = []; D.nameFields = []; D.nameMethods = [];
    const lf = G.fld(k, '<IsLocal>k__BackingField');
    if (lf) {
      const off = G.off(lf), ft = fieldType(lf);
      if (off > 0) D.localFields.push({ off, name: '<IsLocal>k__BackingField', tc: ft.tc || 0x02 });
    }
    const lm = G.meth(k, 'get_IsLocal', 0);
    if (lm) D.localMethods.push({ mm: lm, name: 'get_IsLocal' });
    return true;
  }
  function buildVerifiedKillHooks() {
    D.killHooks = [];
    const k = vcls('pcs'); if (!k) return;
    for (const spec of [['ApplyState', 5], ['SetHealth', 1], ['Die', 2]]) {
      const mm = G.meth(k, spec[0], spec[1]); if (!mm) continue;
      D.killHooks.push({ ci: null, k, cls: 'PlayerCombatState', full: 'Wardraft.Combat.PlayerCombatState', mm, name: spec[0], argc: spec[1], static: false });
    }
  }
  function buildVerifiedUnlockHooks() {
    D.unlockHooks = [];
    for (const spec of [
      ['arsenalStore', 'ApplyServerInventory', 2], ['arsenalStore', 'GrantPending', 1],
      ['arsenalStore', 'Grant', 1], ['arsenalStore', 'Save', 0], ['bundleGrants', 'ApplyAllOwned', 0]
    ]) {
      const k = vcls(spec[0]); if (!k) continue;
      const mm = G.meth(k, spec[1], spec[2]); if (!mm) continue;
      const sp = VSPEC[spec[0]];
      D.unlockHooks.push({ k, cls: sp[1], full: (sp[0] ? sp[0] + '.' : '') + sp[1], mm, name: spec[1], argc: spec[2], static: methodStatic(mm) });
    }
  }
  function classify() {
    D.player = null; D.localFields = []; D.localMethods = []; D.nameFields = []; D.nameMethods = [];
    D.weaponHooks = { recoil: [], spread: [], ammo: [] };
    D.killHooks = []; D.kickHooks = []; D.unlockHooks = []; D.roleLines = [];
    D.roles = { weapons: 0, health: 0, cosmetics: 0, spawners: 0, network: 0 };
    const list = D.list;

    // Verified player component from WARDRAFT 1.0.0 IL2CPP metadata.
    const haveVerifiedPlayer = buildVerifiedPlayer();
    if (!haveVerifiedPlayer) {
      // Fallback only when PlayerCombatState is absent.
      let best = null, bs = -1e9;
      for (const ci of list) {
        let sc = ci.score || 0;
        if (ci.component) sc += 45;
        if (/^(Local)?Player(Controller|Character|Rig|Network|Entity|Script|Object|Handler)?$/i.test(ci.name)) sc += 40;
        if (/^(Local)?(Vr|VR)?(Player)?Avatar(Rig|Controller)?$/i.test(ci.name)) sc += 40;
        if (/health|damage|hitbox|inventory|spawner|manager|list|system|ui|hud|prefab|data|profile|settings|score/i.test(ci.name)) sc -= 80;
        for (const f of ci.fields) {
          if (/^(is)?local$|^isMine$|^isOwner$|^isOwned$|^hasAuthority$|^isLocalPlayer$|^localPlayer$/i.test(f.name)) sc += 60;
        }
        if (sc > bs) { bs = sc; best = ci; }
      }
      if (best && bs > 0 && /player|character|rig|body|avatar/i.test(best.name)) D.player = best;
    }

    for (const ci of list) {
      const nm = ci.name;
      const weaponish = /weapon|firearm|rifle|pistol|shotgun|sniper|smg|launcher|blaster|grenade|explosive|throwable|(^|[^a-z])gun([^a-z]|$)|shoot|recoil|ammo|magazine|bullet|projectile|hitscan/i.test(nm) &&
                       !/ui|hud|icon|view|text|label|audio|sound|anim/i.test(nm);
      const cardish = /cosmetic|unlock|inventory|wardrobe|skin|shop|purchase|owned|collection|loadout/i.test(nm);
      if (weaponish) D.roles.weapons++;
      if (/health|damage|hittable|vital/i.test(nm)) D.roles.health++;
      if (cardish) D.roles.cosmetics++;
      if (/spawn/i.test(nm)) D.roles.spawners++;
      if (/network|room|match|lobby|session|server/i.test(nm)) D.roles.network++;

    }
    buildVerifiedWeaponHooks();

    if (!haveVerifiedPlayer && D.player) {
      const p = D.player;
      for (const f of p.fields) {
        if (f.static || f.off <= 0 || f.off > 0x2000) continue;
        if (D.localFields.length < 6 && (f.tc === 0x02 || isFieldInt(f.tc)) &&
            /^(is)?local$|^isMine$|^isOwner$|^isOwned$|^hasAuthority$|^isLocalPlayer$|^localPlayer$/i.test(f.name)) {
          D.localFields.push({ off: f.off, name: f.name, tc: f.tc });
        }
        if (D.nameFields.length < 6 && f.tc === 0x0e && /name|username|display|nick/i.test(f.name)) {
          D.nameFields.push({ off: f.off, name: f.name });
        }
      }
      for (const mm of p.methods) {
        if (mm.argc === 0 && D.localMethods.length < 6 && /^(get_)?(isLocal|isMine|isOwner|isOwned|hasAuthority|isLocalPlayer)$/i.test(mm.name) && mm.ret === 0x02) {
          D.localMethods.push({ mm: mm.mm, name: mm.name });
        }
        if (mm.argc === 0 && D.nameMethods.length < 6 && /^get_(Username|PlayerName|DisplayName|Name|UserName|Nickname)$/i.test(mm.name)) {
          D.nameMethods.push({ mm: mm.mm, name: mm.name });
        }
      }
    }

    // Verified health/death calls on PlayerCombatState.
    buildVerifiedKillHooks();
    // WARDRAFT 1.0.0 has no client-side kick method in the APK metadata.
    D.kickHooks = [];
    // Verified arsenal/economy calls from Wardraft.Arsenal.
    buildVerifiedUnlockHooks();
    collectSpawnHooks();

    // Human-readable role summary, sent before the class dump.
    const full = (ci) => (ci.ns ? ci.ns + '.' : '') + ci.name;
    D.roleLines.push('[wd:role] player=' + (D.player ? full(D.player) + ' component=' + D.player.component +
      ' fields=' + D.player.fields.length + ' methods=' + D.player.methods.length + (haveVerifiedPlayer ? ' verified=yes' : ' verified=no') : 'none'));
    D.roleLines.push('[wd:role] local fields=' + (D.localFields.map((f) => f.name + '@0x' + f.off.toString(16)).join(',') || 'none') +
      ' getters=' + (D.localMethods.map((x) => x.name).join(',') || 'none') +
      ' names=' + (D.nameFields.map((f) => f.name + '@0x' + f.off.toString(16)).join(',') || 'none'));
    const hl = (arr) => {
      if (!arr.length) return 'none';
      const names = arr.slice(0, 8).map((h) => (h.full || h.cls) + '.' + h.name);
      if (arr.length > 8) names.push('+' + (arr.length - 8));
      return names.join(',');
    };
    D.roleLines.push('[wd:role] weaponHooks recoil=' + hl(D.weaponHooks.recoil) + ' spread=' + hl(D.weaponHooks.spread) + ' ammo=' + hl(D.weaponHooks.ammo));
    D.roleLines.push('[wd:role] unlock=' + hl(D.unlockHooks));
    D.roleLines.push('[wd:role] kill=' + hl(D.killHooks) + ' kick=none (no client kick API in APK metadata)');
  }

  function buildDump() {
    D.lines = [];
    for (const ci of D.list) {
      if (D.lines.length >= 460) break;
      const full = (ci.ns ? ci.ns + '.' : '') + ci.name;
      D.lines.push('[wd:hook] class ' + full + (ci.component ? ' <MonoBehaviour>' : '') +
        ' fields=' + ci.fields.length + ' methods=' + ci.methods.length + ' score=' + ci.score);
      let fc = 0;
      for (const f of ci.fields) {
        if (fc++ >= 12 || D.lines.length >= 460) break;
        D.lines.push('[wd:hook]   f ' + f.type + ' ' + f.name + (f.static ? ' static' : ' @0x' + f.off.toString(16)));
      }
      let mc = 0;
      for (const mm of ci.methods) {
        if (mc++ >= 18 || D.lines.length >= 460) break;
        D.lines.push('[wd:hook]   m ' + (tcName(mm.ret) || 'void') + ' ' + mm.name + '(' + mm.params.join(',') + ')' + (mm.static ? ' static' : ''));
      }
    }
  }

  function pruneToggles() {
    const off = (id, ok) => { if (!ok && S.toggles[id]) S.toggles[id] = false; };
    off('recoil', D.weaponHooks.recoil.length);
    off('spread', D.weaponHooks.spread.length);
    off('ammo', D.weaponHooks.ammo.length);
    off('touchKill', D.killHooks.length);
    off('aimKill', D.killHooks.length);
    // A rescan can change the player class; drop stale fast-path state.
    S.localPtr = null; S.pAt = 0; S.pCache = []; S.target = null; S.ghostAt = 0;
    try { restoreEsp(); } catch (e) {}
    try { clearTags(); } catch (e) {}
    S.espAt = 0;
  }

  function scanHooks(quietDump) {
    if (D.scanning) return;
    D.scanning = true;
    try {
      D.imageCount = 0; D.classCount = 0; D.capped = false; D.note = '';
      D.names = []; D.others = []; D.list = []; D.player = null; D.lines = []; D.roleLines = [];
      D.weaponHooks = { recoil: [], spread: [], ammo: [] };
      D.killHooks = []; D.kickHooks = []; D.unlockHooks = []; D.spawnHooks = [];
      D.guns = []; D.gunMap = new Map(); D.grenades = []; D.grenadeMap = new Map(); D.gunEnums = new Map();
      D.localFields = []; D.localMethods = []; D.nameFields = []; D.nameMethods = [];
      D.roles = { weapons: 0, health: 0, cosmetics: 0, spawners: 0, network: 0 };
      if (!F.imgCount || !F.imgClass || !F.imgName) {
        D.note = 'image exports missing';
        send('[wd:scan] image exports missing; hook dump unavailable');
        return;
      }
      const allImgs = IMGS.map((im) => ({ im: im, name: cRead(F.imgName(im)) })).filter((x) => x.name);
      let use = allImgs.filter((x) => isGameImage(x.name));
      const asmImgs = allImgs.filter((x) => /^Assembly-CSharp/i.test(x.name));
      if (asmImgs.length) use = asmImgs.concat(use.filter((x) => !/^Assembly-CSharp/i.test(x.name)));
      if (!use.length) use = allImgs;
      const seen = new Set();
      outer:
      for (const img of use) {
        let cnt = 0; try { cnt = F.imgCount(img.im) >>> 0; } catch (e) { cnt = 0; }
        D.imageCount++;
        if (cnt > 30000) cnt = 30000;
        for (let i = 0; i < cnt; i++) {
          let k = null; try { k = F.imgClass(img.im, i); } catch (e) { break; }
          if (!k || k.isNull()) continue;
          const name = kNameOf(k);
          if (!name || name[0] === '<' || name.indexOf('>') >= 0 || name.indexOf('$') >= 0) continue;
          const ns = F.kNs ? kNsOf(k) : '';
          if (/^(UnityEngine|Unity\.|System|mscorlib|Mono|Photon|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|Newtonsoft|DOTween|Firebase|Google|Mirror|Fusion|FishNet)/.test(ns)) continue;
          D.classCount++;
          const key = ns + '.' + name;
          if (seen.has(key)) continue;
          seen.add(key);
          if (D.names.length >= 12000) { D.capped = true; break outer; }
          const sc = scoreClass(name);
          if (sc > 0) D.names.push({ k: k, ns: ns, name: name, score: sc, img: img.name });
          else if (D.others.length < 24 && (!asmImgs.length || /^Assembly-CSharp/i.test(img.name))) D.others.push({ k: k, ns: ns, name: name, score: 0, img: img.name });
        }
      }
      const sel = D.names.slice().sort((a, b) => b.score - a.score).slice(0, 64);
      if (sel.length < 16) {
        for (const o of D.others) { if (sel.length >= 16) break; sel.push(o); }
      }
      for (const s of sel) {
        const ci = { k: s.k, ns: s.ns, name: s.name, score: s.score, img: s.img, parent: '', component: false, fields: [], methods: [] };
        introspect(ci);
        D.list.push(ci);
      }
      // Put metadata-verified Wardraft classes at the front of the hook dump.
      const vciList = [];
      for (const spec of [
        ['Wardraft.Combat', 'PlayerCombatState'], ['Wardraft.Combat', 'CombatNetwork'], ['Wardraft.Combat', 'LocalPlayerLife'],
        ['Wardraft.Combat', 'PlayerNames'], ['Wardraft.Player', 'PlayerProfile'], ['Wardraft.Player', 'LocalAvatar'],
        ['Wardraft.Weapons', 'Gun'], ['Wardraft.Weapons', 'GunData'], ['Wardraft.Weapons', 'GunRecoil'],
        ['Wardraft.Weapons', 'Magazine'], ['Wardraft.Weapons', 'TubeMagazine'], ['Wardraft.Weapons', 'Grenade'], ['Wardraft.Weapons', 'GrenadeBelt'],
        ['Wardraft.Network.Items', 'ItemNetwork'], ['Wardraft.Network.Items', 'ItemPrefabLibrary'],
        ['Wardraft.Match', 'DeathmatchItems'], ['Wardraft.Arsenal', 'ArsenalStore'], ['Wardraft.Arsenal', 'ArsenalCatalog'],
        ['Wardraft.Arsenal', 'ArsenalItemDefinition'], ['Wardraft.Arsenal', 'BundleGrants'],
        ['Wardraft.Player', 'HubVerdicts'], ['Wardraft.Backend', 'BackendBoot'], ['Wardraft.Network', 'HubVerdictLink']
      ]) addVerifiedClass(vciList, spec[0], spec[1]);
      D.list = vciList.concat(D.list.filter((c) => !vciList.some((v) => v.k.equals(c.k))));
      classify();
      buildDump();
      pruneToggles();
      // Gun names use Unity prefab calls. Leave that to ensureGuns() when the
      // menu or an action needs it, after the game has finished loading.
      const summary = '[wd:scan] images=' + D.imageCount + ' classes=' + D.classCount + ' matches=' + D.names.length +
        ' dumped=' + D.list.length + ' player=' + (D.player ? D.player.name : 'none') +
        ' recoil=' + D.weaponHooks.recoil.length + ' spread=' + D.weaponHooks.spread.length + ' ammo=' + D.weaponHooks.ammo.length +
        ' unlock=' + D.unlockHooks.length + ' kill=' + D.killHooks.length + ' kick=' + (D.kickHooks.length || 'none') +
        ' guns=' + D.guns.length + ' grenades=' + D.grenades.length + ' spawnHooks=' + D.spawnHooks.length + (D.capped ? ' CAP' : '');
      send(summary);
      for (const l of D.roleLines) { try { send(l); } catch (e) {} }
      for (const l of D.lines) {
        if (quietDump && !D.player) continue;
        try { send(l); } catch (e) {}
      }
    } catch (e) {
      D.note = String(e);
      try { send('[wd:scan] failed ' + e); } catch (e2) {}
    } finally {
      D.scanning = false; D.ready = true;
      if (S.open) { try { refresh(); } catch (e) {} }
    }
  }
  function dumpHooks(rolesOnly) {
    if (!D.lines.length && !D.roleLines.length) { bad('no dump yet'); return; }
    for (const l of D.roleLines) { try { send(l); } catch (e) {} }
    if (!rolesOnly) for (const l of D.lines) { try { send(l); } catch (e) {} }
    say(rolesOnly ? 'roles dumped' : 'dumped ' + D.lines.length);
  }

  // ---------------------------------------------------------------------- UI
  function btn(label, x, y, w, h, act, o) {
    o = o || {};
    const T_ = T();
    const base = o.danger ? T_.danger : T_.card;
    const z = o.z === undefined ? 0.002 : o.z;
    const fs = o.fs || 44;
    const h1 = prim(5, w, h, base, 1, 'wd_btn');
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
    const h1 = prim(5, w, h, T().card, 1, 'wd_sld');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, 0.002);
    const barW = w - 0.014;
    const f = clamp(val, 0, 1);
    const fw = Math.max(barW * f, 0.004);
    const fill = prim(5, fw, 0.005, T().accent, 1, 'wd_fill');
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
    const bar = prim(5, PW, 0.04, T().card, 1, 'wd_bar');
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
    const vp = prim(5, PW - 0.028, h, T().bg, 1, 'wd_vp');
    if (vp) place(vp, 0, centerY, 0.0005);
    // Rows stay in panel coordinates, so hit boxes match the drawn rows.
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
    ['mods', 'MODS', 'movement + rig'], ['players', 'PLAYERS', 'target + aim + esp'],
    ['weapons', 'WEAPONS', 'auto weapon hooks'], ['spawn', 'SPAWNER', 'guns + grenades'],
    ['chaos', 'CHAOS', 'lobby wide'], ['cosmetics', 'COSMETICS', 'auto unlock'],
    ['hooks', 'HOOKS', 'auto hook dump'], ['acct', 'ACCOUNT', 'unban + tools']
  ];
  function clip(s, n) { s = String(s); return s.length > n ? s.slice(0, n - 1) + '.' : s; }

  function pHome() {
    header('WARDRAFT', false);
    const cw = (PW - 0.03) / 2;
    CATS.forEach(([id, lb, sb], i) => {
      const x = -PW / 2 + 0.014 + (i % 2) * (cw + 0.006) + cw / 2;
      const y = 0.064 - Math.floor(i / 2) * 0.043;
      const b = btn(lb, x, y, cw, 0.036, () => go(id), { fs: 40 });
      if (b) addText(sb, 20, T().dim, x - cw / 2 + 0.007, y - 0.011, 0.004, 3, 0);
    });
    const g = btn('SETTINGS', 0, -0.112, PW - 0.028, 0.026, () => go('set'));
    if (g) { g.base = T().line; tint(g, T().line, 1); }
  }

  function pPlayers() {
    header('PLAYERS', true);
    const ps = players();
    const tgt = target();
    const rows = [];
    rows.push({ t: 'tog', label: 'ESP TINT', id: 'esp', act: (on) => {
      S.espAt = 0;
      if (on && (!m.compsInChild || !m.col)) { S.toggles.esp = false; bad('esp tint'); return; }
      if (!on) { try { restoreEsp(); } catch (e) {} }
    } });
    rows.push({ t: 'tog', label: 'ESP NAMETAGS', id: 'nametags', act: (on) => {
      S.espAt = 0;
      if (!on) { try { clearTags(); } catch (e) {} }
    } });
    rows.push({ label: 'ESP COLOR: ' + ESP_COLS[S.espCol].name, act: () => {
      S.espCol = (S.espCol + 1) % ESP_COLS.length;
      recolorEsp();
      say('esp ' + ESP_COLS[S.espCol].name.toLowerCase());
      refresh();
    } });
    ps.forEach((p) => rows.push({
      label: (tgt && p.equals(tgt) ? '> ' : '') + clip(nameOf(p), 20),
      act: () => { S.target = p; say('target ' + nameOf(p)); refresh(); }
    }));
    if (!ps.length) rows.push({
      label: !D.ready ? 'scanning hooks...' : (D.player ? 'nobody else here' : 'no player hook yet'),
      act: () => { if (D.scanning) say('scanning'); else { scanHooks(); refresh(); } }
    });
    rows.push({ t: 'tog', label: 'TOUCH FLING', id: 'touchFling' });
    rows.push({ t: 'tog', label: 'TOUCH KILL', id: 'touchKill', act: (on) => {
      if (on && !D.killHooks.length) { S.toggles.touchKill = false; bad('kill hook'); }
    } });
    rows.push({ label: 'KICK: NO GAME API', act: () => bad('kick: no game API') });
    rows.push({ t: 'tog', label: 'AIM FLING [RT]', id: 'aimFling' });
    rows.push({ t: 'tog', label: 'AIM KILL [RT]', id: 'aimKill', act: (on) => {
      if (on && !D.killHooks.length) { S.toggles.aimKill = false; bad('kill hook'); }
    } });
    rows.push({ t: 'tog', label: 'AIM TELEPORT [RT]', id: 'aimTele' });
    rows.push({ t: 'tog', label: 'AUTO TELEPORT', id: 'tele' });
    if (tgt) {
      const nm = clip(nameOf(tgt), 14);
      rows.push({ label: 'TELEPORT TO ' + nm, act: () => (teleTo(tgt) ? say('tp') : bad('tp')) });
      rows.push({ label: 'FLING ' + nm, act: () => { if (fling(tgt)) say('flung'); } });
      rows.push({ label: 'GRAVITY OFF ' + nm, act: () => (gravOff(tgt, true) ? say('grav off') : bad('grav')) });
      rows.push({ label: 'GRAVITY ON ' + nm, act: () => (gravOff(tgt, false) ? say('grav on') : bad('grav')) });
      rows.push({ label: 'KILL ' + nm, danger: true, act: () => (kill(tgt) ? say('killed') : false) });
    }
    viewport(-0.005, VIEW_H);
    drawRows(rows);
    arrows();
  }

  function pMods() {
    header('MODS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { t: 'tog', label: 'FLIGHT', id: 'fly' },
      { t: 'sld', label: 'SPEED x' + S.speed.toFixed(1), key: 'speed', val: (S.speed - 1) / 3,
        act: (f) => { S.speed = 1 + f * 3; }, fmt: (f) => 'SPEED x' + (1 + f * 3).toFixed(1) },
      { t: 'sld', label: 'JUMP x' + S.jump.toFixed(1), key: 'jump', val: (S.jump - 1) / 3,
        act: (f) => { S.jump = 1 + f * 3; }, fmt: (f) => 'JUMP x' + (1 + f * 3).toFixed(1) },
      { t: 'sld', label: 'SCALE x' + S.scale.toFixed(1), key: 'scale', val: (S.scale - 1) / 2,
        act: (f) => { S.scale = 1 + f * 2; }, fmt: (f) => 'SCALE x' + (1 + f * 2).toFixed(1) },
      { t: 'tog', label: 'GHOST RIG', id: 'ghost', act: (on) => {
        if (on && !hideRig(true)) S.toggles.ghost = false;
        else if (!on) hideRig(false);
      } },
      { t: 'tog', label: 'NOCLIP', id: 'noclip', act: (on) => {
        if (!noclip(on)) { S.toggles.noclip = false; bad('noclip'); }
      } },
      { t: 'tog', label: 'NO GRAVITY', id: 'noGrav' },
      { t: 'tog', label: 'GOD MODE', id: 'god', act: (on) => {
        if (on && !healthMax()) { S.toggles.god = false; bad('health'); }
        else if (on) say('god mode');
      } },
      { label: 'REFILL HEALTH', act: () => {
        const h = localHealth(); if (!h) { bad('health'); return; }
        const max = healthTop(h);
        if (deadFlag(h)) clearDead(h);
        if (writeHealth(h, max)) say('health ' + max); else bad('health');
      } },
      { t: 'tog', label: 'PLATFORM', id: 'plat', act: (on) => { if (!on) dropPlatforms(); } },
      { label: 'MEGA JUMP', act: () => {
        const b = body(); if (!b || !b.rb) return bad('jump');
        G.callSafe(m.vel, b.rb, [G.vec(0, 11 * S.jump, 0)]); say('jump');
      } },
      { label: 'RESET SLIDERS', act: () => { try { resetSpeed(); } catch (e) {} S.jump = 1; S.scale = 1; refresh(); } }
    ]);
    arrows();
  }

  function pWeapons() {
    header('WEAPONS', true);
    viewport(-0.005, VIEW_H);
    const rc = D.weaponHooks.recoil.length, sp = D.weaponHooks.spread.length, am = D.weaponHooks.ammo.length;
    drawRows([
      { t: 'tog', label: 'NO RECOIL [' + rc + ']', id: 'recoil', act: (on) => {
        if (on && !D.weaponHooks.recoil.length) { S.toggles.recoil = false; bad('recoil hook'); }
      } },
      { t: 'tog', label: 'NO SPREAD [' + sp + ']', id: 'spread', act: (on) => {
        if (on && !D.weaponHooks.spread.length) { S.toggles.spread = false; bad('spread hook'); }
      } },
      { t: 'tog', label: 'INFINITE MAGS [' + am + ']', id: 'ammo', act: (on) => {
        if (on && !D.weaponHooks.ammo.length) { S.toggles.ammo = false; bad('ammo hook'); }
      } },
      { label: 'DUMP WEAPON HOOKS', act: () => {
        let n = 0;
        for (const kind of ['recoil', 'spread', 'ammo']) {
          for (const h of D.weaponHooks[kind]) {
            send('[wd:weapon] ' + kind + ' ' + (h.full || h.cls) + '.' + h.name + ' @0x' + h.off.toString(16) + ' tc=' + h.tc.toString(16));
            n++;
          }
        }
        send('[wd:weapon] total=' + n + ' local=' + wInstances().length);
        say('weapon hooks ' + n);
      } },
      { label: 'DUMP PLAYER HOOKS', act: () => {
        const p = D.player;
        if (!p) { bad('player hook'); return; }
        send('[wd:player] ' + (p.ns ? p.ns + '.' : '') + p.name + ' component=' + p.component + ' fields=' + p.fields.length + ' methods=' + p.methods.length);
        send('[wd:player] localFields=' + (D.localFields.map((f) => f.name + '@0x' + f.off.toString(16)).join(',') || 'none') +
             ' getters=' + (D.localMethods.map((x) => x.name).join(',') || 'none'));
        send('[wd:player] nameFields=' + (D.nameFields.map((f) => f.name + '@0x' + f.off.toString(16)).join(',') || 'none') +
             ' nameGetters=' + (D.nameMethods.map((x) => x.name).join(',') || 'none'));
        say('player hooks');
      } }
    ]);
    arrows();
  }

  function pCosmetics() {
    header('COSMETICS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'UNLOCK EVERYTHING', act: () => unlockAll() },
      { label: 'UNLOCK HOOKS [' + D.unlockHooks.length + ']', act: () => {
        if (!D.unlockHooks.length) { bad('unlock hook'); return; }
        for (const h of D.unlockHooks) {
          send('[wd:unlock-hook] ' + (h.full || h.cls) + '.' + h.name + ' argc=' + h.argc + (h.static ? ' static' : ''));
        }
        say('unlock hooks ' + D.unlockHooks.length);
      } },
      { label: 'DUMP COSMETIC CLASSES', act: () => {
        let n = 0;
        for (const ci of D.list) {
          if (!/cosmetic|unlock|inventory|wardrobe|shop|purchase|owned|collection|loadout/i.test(ci.name)) continue;
          send('[wd:cosmetic] ' + ci.name + ' fields=' + ci.fields.length + ' methods=' + ci.methods.length + ' component=' + ci.component);
          n++;
        }
        say('cosmetic classes ' + n);
      } }
    ]);
    arrows();
  }

  function pChaos() {
    header('CHAOS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'KILL ALL', danger: true, act: () => {
        if (!D.killHooks.length) { bad('kill hook'); return; }
        let n = 0; for (const p of players()) if (kill(p, true)) n++;
        say('kill ' + n);
      } },
      { label: 'FLING ALL', act: () => { let n = 0; for (const p of players()) if (fling(p, true)) n++; say('fling ' + n); } },
      { label: 'GRAVITY OFF ALL', act: () => { let n = 0; for (const p of players()) if (gravOff(p, true)) n++; say('grav ' + n); } },
      { label: 'GRAVITY ON ALL', act: () => { let n = 0; for (const p of players()) if (gravOff(p, false)) n++; say('grav on ' + n); } },
      { label: 'PULL ALL TO ME', act: () => {
        const b = body(); if (!b || !b.p) return bad('pull');
        const me = posOf(b.p); let n = 0;
        for (const p of players()) if (pullTo(p, me)) n++;
        say('pull ' + n);
      } },
      { label: 'TIME SCALE 0.3', act: () => { G.callSafe(m.ts, null, [G.f32(0.3)]); say('slowmo'); } },
      { label: 'TIME SCALE 1', act: () => { G.callSafe(m.ts, null, [G.f32(1)]); say('normal'); } }
    ]);
    arrows();
  }

  function pHooks() {
    header('HOOKS', true);
    viewport(-0.005, VIEW_H);
    const pn = D.player ? ((D.player.ns ? D.player.ns + '.' : '') + D.player.name) : 'none';
    const state = !D.ready ? 'scanning...' : (D.scanning ? 'scanning...' : 'dumped ' + D.list.length + '/' + D.classCount);
    drawRows([
      { label: 'RESCAN HOOKS', act: () => {
        if (D.scanning) { say('scanning'); return; }
        scanHooks();
        refresh();
      } },
      { label: 'DUMP HOOKS', act: () => dumpHooks(false) },
      { label: 'DUMP ROLES', act: () => dumpHooks(true) },
      { label: 'PLAYER: ' + clip(pn, 16), act: () => say(D.note || ('player ' + pn)) },
      { label: 'WEAPON HOOKS: ' + (D.weaponHooks.recoil.length + D.weaponHooks.spread.length + D.weaponHooks.ammo.length), act: () => {
        say('r' + D.weaponHooks.recoil.length + ' s' + D.weaponHooks.spread.length + ' a' + D.weaponHooks.ammo.length);
      } },
      { label: 'UNLOCK HOOKS: ' + D.unlockHooks.length, act: () => say('unlock ' + D.unlockHooks.length) },
      { label: 'KILL ' + D.killHooks.length + '  KICK ' + (D.kickHooks.length || 'n/a'), act: () => say('kill ' + D.killHooks.length + ' kick ' + (D.kickHooks.length || 'n/a')) },
      { label: 'GUNS ' + D.guns.length + '  NADES ' + D.grenades.length, act: () => say('guns ' + D.guns.length + ' nades ' + D.grenades.length) },
      { label: 'SCANNED: ' + clip(state, 20), act: () => say(D.note || state) }
    ]);
    arrows();
  }

  function pSpawn() {
    header('SPAWNER', true);
    queueGunScan();
    viewport(-0.005, VIEW_H);
    const rows = [
      { label: 'NUKE x10 [WRIST]', danger: true, act: () => { nuke(); } },
      { label: 'DROP GRENADE [WRIST]', act: () => { throwGrenade(true); } },
      { label: 'SPAWN GRENADE [WRIST]', act: () => { throwGrenade(false); } },
      { label: 'RANDOM GUNS [WRIST]', act: () => { spawnRandomGuns(); } },
      { label: 'SCAN GUN NAMES [' + D.guns.length + '/' + D.grenades.length + ']', act: () => { scanGuns(false); refresh(); } },
      { label: 'DUMP GUN NAMES', act: () => dumpGunNames() }
    ];
    for (const g of D.guns) {
      rows.push({ label: 'GUN: ' + clip(g.name, 20), act: () => { spawnInHand(g); } });
    }
    if (!D.guns.length) {
      rows.push({ label: 'no gun names yet - scan in match', act: () => { scanGuns(false); refresh(); } });
    }
    drawRows(rows);
    arrows();
  }

  function pAcct() {
    header('ACCOUNT', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { t: 'tog', label: 'UNBAN HOOKS', id: 'unban', act: (on) => {
        if (!unbanSet(on)) S.toggles.unban = false;
      } },
      { label: 'BAN HOOKS: ' + UB.hooks.length, act: () => say('ban hooks ' + UB.hooks.length) },
      { label: 'DUMP BAN HOOKS', act: () => {
        if (!UB.names.length) { bad('ban hooks'); return; }
        for (const n of UB.names) send('[wd:unban] ' + n + ' -> false');
        send('[wd:unban] total=' + UB.names.length);
        say('ban hooks ' + UB.names.length);
      } },
      { label: 'RESCAN HOOKS', act: () => { scanHooks(false); refresh(); } },
      { label: 'PANIC', act: () => panic(), danger: true },
      { label: 'UNLOAD', act: () => globalThis.__WARDRAFT.dispose(), danger: true }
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
      { label: 'PANEL SMALL', act: () => { S.panelScale = 1; if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1, 1, 1)]); say('scale 1.0'); } },
      { label: 'PANEL LARGE', act: () => { S.panelScale = 1.4; if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1.4, 1.4, 1.4)]); say('scale 1.4'); } },
      { label: 'PANIC', act: () => panic(), danger: true },
      { label: 'UNLOAD', act: () => globalThis.__WARDRAFT.dispose(), danger: true }
    ]);
    arrows();
  }

  const PAGES = { home: pHome, mods: pMods, players: pPlayers, weapons: pWeapons,
                  spawn: pSpawn, acct: pAcct, cosmetics: pCosmetics, chaos: pChaos,
                  hooks: pHooks, set: pSet };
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
      if (Math.abs(lx - w.x) <= w.w / 2 && Math.abs(ly - w.y) <= w.h / 2) return { i: i, lx: lx };
    }
    return { i: -1, lx: lx };
  }
  function pick() {
    if (!S.panel) return { i: -1, lx: 0 };
    const srcs = [];
    if (S.cursor === 'hand') {
      for (const t of handTs()) srcs.push(t);
    }
    // The head ray is always a fallback, so hand mode never leaves the menu stuck.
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

  // -------------------------------------------------------------------- panel
  // The panel stays fixed in the world while open. If it followed the head,
  // the head ray would hit the same spot and could never reach other rows.
  function placePanel() {
    if (!S.panel) return;
    const c = camT(); if (!c) return;
    const o = G.v3(G.callSafe(m.pos, c, [])), f = G.v3(G.callSafe(m.fwd, c, []));
    const x = o.x + f.x * 0.42, y = o.y + f.y * 0.42, z = o.z + f.z * 0.42;
    G.callSafe(m.setPos, S.panel.t, [G.vec(x, y, z)]);
    // Face local -Z toward the camera, so forward equals camera.forward.
    G.callSafe(m.setFwd, S.panel.t, [G.vec(f.x, f.y, f.z)]);
  }

  // -------------------------------------------------------------------- panic
  function panic() {
    const ghostOn = !!S.toggles.ghost || S.rigNodes.length > 0;
    S.toggles = {};
    try { restoreEsp(); } catch (e) {}
    try { clearTags(); } catch (e) {}
    S.espAt = 0;
    try { if (UB.on) unbanSet(false); } catch (e) {}
    try { if (ghostOn) hideRig(false); } catch (e) {}
    S.rigNodes = []; S.ghostOwner = ''; S.ghostAt = 0;
    try { const b = body(); if (b && b.rb) G.callSafe(m.kin, b.rb, [G.b8(false)]); } catch (e) {}
    try { dropPlatforms(); } catch (e) {}
    // Restore remote gravity only for players that still exist.
    try {
      const live = (D.player && D.player.k) ? instances(D.player.k) : [];
      for (const k of Object.keys(S.grav)) {
        const e = S.grav[k];
        if (!e || !e.rb) continue;
        if (live.some((p) => p.equals(e.p))) G.callSafe(m.grav, e.rb, [G.b8(true)]);
      }
    } catch (e) {}
    S.grav = {};
    S.selfGrav = false;
    try {
      const b = body();
      if (b && b.rb) G.callSafe(m.grav, b.rb, [G.b8(true)]);
      if (b && b.p) { const tr = tfAny(b.p); if (tr) G.callSafe(m.scale, tr, [G.vec(1, 1, 1)]); }
    } catch (e) {}
    try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    try { resetSpeed(); } catch (e) {}
    S.jump = 1; S.scale = 1; S.lastScale = 1; S.scaleKey = '';
    S.target = null; S.pCache = []; S.pAt = 0; S.cd = {};
    S.aimLatch = true; S.hold = false; S.dragKey = null;
    say('panic');
    if (S.open) refresh();
  }

  // --------------------------------------------------------------------- tick
  function tick() {
    if (S.dead) return;
    const now = Date.now();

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
          S.hold = true; S.dragKey = null; setActive(S.panel, true); placePanel(); render();
        }
      } else { S.hold = false; S.dragKey = null; clearTracked(); setActive(S.panel, false); }
    }
    S.keys.menu = menu;

    // With the menu closed and every toggle off, do not scan the scene every
    // frame. That work at game start could stall tracking and the first frames.
    const active = S.open || modsOn();
    if (active) {
      S.localPtr = localPlayer();
      mods(now);
      contact(now);
      aimFire(now);
      tickVisuals(now);
    } else if (S.wasActive) {
      tickVisuals(now);
      S.pCache = [];
      S.pAt = 0;
      S.target = null;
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

    // panic chord
    if (now - (S.panicAt || 0) >= 90) {
      S.panicAt = now;
      const ls = held('lstick'), rs = held('rstick');
      if (ls && rs && !S.keys.panic) { S.keys.panic = true; panic(); }
      S.keys.panic = ls && rs ? S.keys.panic : false;
    }
  }

  // -------------------------------------------------------------------- boot
  function dispose() {
    if (S.dead) return;
    S.dead = true;
    try { clearInterval(S.tick); } catch (e) {}
    try { for (const l of ENT.hooks) l.detach(); } catch (e) {}
    ENT.hooks = [];
    try { panic(); } catch (e) {}
    try { clearTracked(); } catch (e) {}
    try { if (S.panel) kill1(S.panel); } catch (e) {}
    S.panel = null; S.bg = null; S.content = null; S.footTx = null; S.footShown = '';
    S.localPtr = null; S.pCache = []; S.target = null; S.ghostOwner = ''; S.ghostAt = 0;
    try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    globalThis.__WARDRAFT = null;
    send('[wd] unloaded');
  }

  let autoTries = 0, autoDumped = false;
  function autoScan() {
    if (S.dead) return;
    const quiet = autoDumped && autoTries > 0;
    try { scanHooks(quiet); } catch (e) { try { send('[wd:scan] auto failed ' + e); } catch (e2) {} }
    if (D.lines.length && (!quiet || D.player)) autoDumped = true;
    autoTries++;
    // Retry a few times if the game domain or player class was not ready yet.
    if (!S.dead && autoTries < 3 && (!D.player || !D.list.length)) setTimeout(autoScan, 8000);
  }

  globalThis.__WARDRAFT = {
    dispose, panic, state: S, scan: scanHooks, dump: dumpHooks, hooks: D, pick: pick,
    scanGuns: () => scanGuns(false),
    get guns() { return D.guns; }, get grenades() { return D.grenades; },
    spawnGun: spawnInHand, randomGuns: spawnRandomGuns, nuke: nuke,
    dropGrenade: () => throwGrenade(true), spawnGrenade: () => throwGrenade(false),
    unban: unbanSet, wristAim: wristAimPoint
  };
  function ensurePanel() {
    if (S.panel && S.bg) return true;
    try {
      if (!S.panel) S.panel = empty('wd_root');
      if (!S.panel) return false;
      S.bg = prim(5, PW, PH, T().bg, 0.97, 'wd_bg');
      if (!S.bg) { kill1(S.panel); S.panel = null; return false; }
      G.callSafe(m.setParent, S.bg.t, [S.panel.t, G.b8(false)]);
      G.callSafe(m.setLpos, S.bg.t, [G.vec(0, 0, 0)]);
      setActive(S.panel, false);
      return true;
    } catch (e) { return false; }
  }

  bindKeys();
  S.tick = setInterval(tick, 33);
  send('[wd] WARDRAFT ' + VERSION + ' up, input ' + BSRC + ', auto hook scan armed');
  // Wait for the game to finish loading before the first metadata scan.
  setTimeout(autoScan, bootTries > 0 ? 10000 : 3000);
  }

  boot();
})();
