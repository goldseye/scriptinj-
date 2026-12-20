// ============================================================================
//  YEETWORK 3.3  —  Yeeps Hide and Seek 2.33.4 wrist menu
//  loader: goldseye/scriptinj-    install: src/main/assets/presets/Yeeps.js
// ============================================================================
//  v3.3 — Yeeps 2.33.4 metadata names: MasterPlayer.AttemptKill, glider, grapple, bomb and decoy spawns,
//  Player.get_isMaster, Player ID getters, body rigidbody fallback.
//  Start+X open, typed call args, strict kill/unlock hooks,
//  camera-safe ghost sync, live-checked gravity restore, respawn-safe mods.
//  every mod reversible; panic restores everything.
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
  if (globalThis.__YEETWORK) { try { globalThis.__YEETWORK.dispose(); } catch (e) {} }

  const PW = 0.40, PH = 0.30, ROW_H = 0.026, ROW_GAP = 0.002;
  const ROWS = 5, VIEW_H = ROWS * ROW_H + (ROWS - 1) * ROW_GAP;
  const STEP = ROW_H + ROW_GAP, CLICK_MS = 130, VERSION = 'v3.3';
  const CHAR_SIZE = 0.0028;
  const PTR64 = Process.pointerSize === 8;
  const BOX = PTR64 ? 0x10 : 0x8;
  const STRLEN = PTR64 ? 0x10 : 0x8, STRCH = STRLEN + 4;
  const ARRLEN = PTR64 ? 0x18 : 0xc, ARR0 = PTR64 ? 0x20 : 0x10;
  const LIST_W = PW - 0.06;
  const TOUCH_R = 0.85, TOUCH_CD = 450, AIM_DEG = 13, AIM_MAX = 30, AIM_CD = 350;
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
    clsName: nf('il2cpp_class_from_name', 'pointer', ['pointer', 'pointer', 'pointer']),
    mFrom: nf('il2cpp_class_get_method_from_name', 'pointer', ['pointer', 'pointer', 'int']),
    meths: nf('il2cpp_class_get_methods', 'pointer', ['pointer', 'pointer']),
    mName: nf('il2cpp_method_get_name', 'pointer', ['pointer']),
    mPar: nf('il2cpp_method_get_param_count', 'uint32', ['pointer']),
    fFrom: nf('il2cpp_class_get_field_from_name', 'pointer', ['pointer', 'pointer']),
    fOff: nf('il2cpp_field_get_offset', 'int32', ['pointer']),
    fStatic: nf('il2cpp_field_static_get_value', 'void', ['pointer', 'pointer']),
    flds: nf('il2cpp_class_get_fields', 'pointer', ['pointer', 'pointer']),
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
      try { send('[menu] init failed (' + initTries + '): ' + e); } catch (e2) {}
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
    for (const im of IMGS) { const c = F.clsName(im, cstr(ns), cstr(name)); if (c && !c.isNull()) { r = c; break; } }
    CC.set(k, r);
    return r;
  }

  const G = {};
  const SCR = Memory.alloc(1024);
  const EXC = Memory.alloc(Process.pointerSize);
  let LAST_THREW = false;
  let ring = 0;
  const MC = new Map(), TYPES = new Map(), RTC = new Map();
  // A fresh 16-byte slot for each value argument, so two arguments in one call
  // never share the same scratch memory.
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
  function isIntType(tc) {
    return tc === 0x03 || (tc >= 0x04 && tc <= 0x0b) || tc === 0x18 || tc === 0x19 || tc === 0x55;
  }
  function paramClass(mm, i) {
    try {
      const p = F.mParam ? F.mParam(mm, i) : null;
      const k = p && !p.isNull() && F.tClass ? F.tClass(p) : null;
      return k && !k.isNull() ? k : null;
    } catch (e) { return null; }
  }
  function canPassPlayer(mm, i) {
    const pk = paramClass(mm, i);
    if (!pk || !G.Player) return false;
    if (pk.equals(G.Player)) return true;
    try { if (F.isAssign && F.isAssign(pk, G.Player)) return true; } catch (e) {}
    try {
      const n = F.kName ? F.kName(pk) : null;
      const s = n && !n.isNull() ? n.readUtf8String() : '';
      return s === 'Player' || s === 'MasterPlayer' || s === 'Object' || s === 'Component' || s === 'MonoBehaviour';
    } catch (e) { return false; }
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
  function clsLabel(k) {
    try { const n = k && F.kName ? F.kName(k) : null; return n && !n.isNull() ? n.readUtf8String() : '?'; } catch (e) { return '?'; }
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
        FT = cls('UnityEngine', 'Font'), TM = cls('UnityEngine', 'TextMesh'),
        TI = cls('UnityEngine', 'Time'), IN = cls('UnityEngine', 'Input'),
        CP = cls('UnityEngine', 'Component'), KB = cls('UnityEngine', 'TouchScreenKeyboard'),
        OVR = cls('', 'OVRInput'),
        OVRH = cls('', 'OVRHand') || cls('OVR', 'OVRHand');

  G.Player = cls('', 'Player');
  G.MasterPlayer = cls('', 'MasterPlayer');
  G.Spawner = cls('', 'ItemSpawner');
  G.ItemMgr = cls('', 'ItemManager');
  G.Blocks = cls('', 'BuildBlockManager');
  G.Cosmetics = cls('', 'CosmeticsManager');
  G.Status = cls('', 'PlayerStatusManager');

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
    scale: G.meth(TR, 'set_localScale', 1),
    prim: G.meth(GO, 'CreatePrimitive', 1), active: G.meth(GO, 'SetActive', 1),
    addComp: G.meth(GO, 'AddComponent', 1),
    mat: G.meth(RN, 'get_material', 0), col: G.meth(MT, 'set_color', 1),
    main: G.meth(CM, 'get_main', 0), trig: G.meth(CO, 'set_isTrigger', 1),
    vel: G.meth(RB, 'set_velocity', 1), getVel: G.meth(RB, 'get_velocity', 0), kin: G.meth(RB, 'set_isKinematic', 1),
    grav: G.meth(RB, 'set_useGravity', 1),
    font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
    tText: G.meth(TM, 'set_text', 1), tFont: G.meth(TM, 'set_font', 1),
    tSize: G.meth(TM, 'set_fontSize', 1), tChar: G.meth(TM, 'set_characterSize', 1),
    tAnchor: G.meth(TM, 'set_anchor', 1), tAlign: G.meth(TM, 'set_alignment', 1),
    tCol: G.meth(TM, 'set_color', 1), ts: G.meth(TI, 'set_timeScale', 1),
    key: G.meth(IN, 'GetKey', 1), oGet: null,
    kbOpen: G.meth(KB, 'Open', 7), kbText: G.meth(KB, 'get_text', 0),
    kbDone: G.meth(KB, 'get_done', 0), kbActive: G.meth(KB, 'get_active', 0),
    kbSetActive: G.meth(KB, 'set_active', 1)
  };
  const m = M;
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
  m.oGet = ovrRawGet();
  if (F.mParam) {
    // Font has both string and string[] overloads; Input.GetKey has KeyCode and string.
    m.font = scanMethod(FT, 'CreateDynamicFontFromOSFont', 2, (mm) => paramType(mm, 0) === 0x0e) ||
             G.meth(FT, 'CreateDynamicFontFromOSFont', 2);
    m.key = scanMethod(IN, 'GetKey', 1, (mm) => paramType(mm, 0) !== 0x0e) ||
            G.meth(IN, 'GetKey', 1);
  }

  const S = {
    open: false, page: 'home', cursor: 'hand', theme: 'dark', dead: false,
    scroll: 0, maxScroll: 0, viewTop: 0, viewBot: 0, rows: [], tracked: [],
    content: null, panel: null, bg: null, hover: -1, clickAt: 0, hold: false, dragKey: null,
    toggles: {}, query: '', kind: 'all', amount: 1, status: '', statusAt: 0,
    speed: 1, jump: 1, arms: 1, scale: 1, lastSpeed: 1, speedOut: null, speedApplied: 1, lastArms: 1, lastScale: 1, speedKey: '', scaleKey: '',
    localPtr: null, target: null, pCache: [], pAt: 0, cd: {}, memo: {}, grav: {},
    aimLatch: false, aimAt: 0, cAt: 0, burstQ: [], burstT: 0, tick: null, keys: {},
    kb: null, kbAt: 0, rigNodes: [], ghostOwner: '', ghostAt: 0, platAt: 0, panelScale: 1,
    footTx: null, footDefault: '', footShown: '', wasActive: false
  };
  const T = () => THEMES[S.theme];
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

  function say(msg) {
    S.status = String(msg).slice(0, 56);
    S.statusAt = Date.now();
    if (S.open) footText(S.status);
    send('[menu] ' + msg);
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
    const go = h.o;
    G.callSafe(m.active, go, [G.b8(on)]);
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

  // ------------------------------------------------------------------- players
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
  function methodStr(k, obj, name, max) {
    const mm = G.meth(k, name, 0);
    if (!mm || lastReturnType(mm) !== 0x0e) return null;
    const r = G.callSafe(mm, obj, []);
    if (!r || r.isNull()) return null;
    return il2Str(r, max || 72) || null;
  }
  function nameOf(p) {
    for (const n of ['Username', 'PlayerName', 'DisplayName', 'Name']) {
      const f = G.fld(G.Player, n);
      if (!f) continue;
      const off = G.off(f);
      if (off <= 0) continue;
      const s = strAt(p, off);
      if (s) return s;
    }
    const s = methodStr(G.Player, p, 'get_userID') || methodStr(G.Player, p, 'get_accountID');
    if (s) return s;
    return 'player';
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
  function localPlayer() {
    if (!G.Player) return null;
    const all = instances(G.Player);
    if (!all.length) return null;
    const im = G.meth(G.Player, 'get_isMaster', 0);
    if (im) {
      for (const p of all) {
        const r = G.callSafe(im, p, []);
        if (r && !r.isNull() && G.bool(r)) return p;
      }
    }
    const f = G.fld(G.Player, 'isLocal') || G.fld(G.Player, 'IsLocal') || G.fld(G.Player, 'isMine');
    if (f) {
      const off = G.off(f);
      if (off > 0) for (const p of all) { try { if (p.add(off).readU8()) return p; } catch (e) {} }
    }
    const c = camT(); if (!c) return all.length === 1 ? all[0] : null;
    const hp = G.v3(G.callSafe(m.pos, c, []));
    let best = null, bd = 1e9;
    for (const p of all) {
      const v = posOf(p);
      const d = Math.hypot(v.x - hp.x, v.y - hp.y, v.z - hp.z);
      if (d < bd) { bd = d; best = p; }
    }
    return bd < 3 ? best : null;
  }
  function players() {
    if (S.pAt && Date.now() - S.pAt < 500) return S.pCache;
    S.pAt = Date.now();
    if (!G.Player) return (S.pCache = []);
    const lp = S.localPtr || localPlayer();
    if (!lp) return (S.pCache = []);
    S.localPtr = lp;
    S.pCache = instances(G.Player).filter((p) => !p.equals(lp));
    return S.pCache;
  }
  function body() {
    const p = S.localPtr || localPlayer();
    if (!p) return null;
    let rb = G.callSafe(m.compC, p, [G.type(RB)]);
    if (!rb || rb.isNull()) {
      const bt = G.meth(G.Player, 'GetBodyTransform', 0);
      if (bt) {
        const tr = G.callSafe(bt, p, []);
        if (tr && !tr.isNull()) {
          const go = G.callSafe(m.go, tr, []);
          if (go && !go.isNull()) {
            const brb = G.callSafe(m.comp, go, [G.type(RB)]);
            if (brb && !brb.isNull()) rb = brb;
          }
        }
      }
    }
    return { p: p, rb: rb && !rb.isNull() ? rb : null };
  }

  // ------------------------------------------------------------------ actions
  function kick(t, quiet) {
    if (!t) { if (!quiet) bad('kick'); return false; }
    const own = G.meth(G.Player, 'Kick', 0) || G.meth(G.Player, 'kick', 0);
    if (own && G.did(own, t, [])) return true;
    const mp = G.meth(G.MasterPlayer, 'KickPlayer', 1) || G.meth(G.MasterPlayer, 'Kick', 1);
    if (mp) {
      if (G.did(mp, null, [t])) return true;
      const mi = instances(G.MasterPlayer);
      if (mi.length && G.did(mp, mi[0], [t])) return true;
    }
    if (!quiet) bad('kick');
    return false;
  }
  function readPtrAt(p, off) {
    if (!p || off <= 0) return null;
    try { const q = p.add(off).readPointer(); return q && !q.isNull() ? q : null; } catch (e) { return null; }
  }
  function readPtrField(k, obj, names) {
    if (!k || !obj) return null;
    for (const n of names) {
      const f = G.fld(k, n); if (!f) continue;
      const q = readPtrAt(obj, G.off(f)); if (q) return q;
    }
    return null;
  }
  function statusObj(t) {
    if (!t || !G.Status) return null;
    const all = instances(G.Status);
    if (!all.length) return null;
    const link = ['player', 'Player', 'owner', 'Owner', 'target', 'Target', 'character', 'Character', 'entity', 'Entity', 'root', 'Root', 'avatar', 'Avatar'];
    for (const s of all) {
      const q = readPtrField(G.Status, s, link);
      if (q && q.equals(t)) return s;
    }
    const own = readPtrField(G.Player, t, ['status', 'Status', 'statusManager', 'StatusManager', 'playerStatus', 'PlayerStatus', 'health', 'Health']);
    if (own && all.some((s) => s.equals(own))) return own;
    const gl = methodsMatching(G.Player, /^(get_)?(status|statusManager|playerStatus|health)$/i, 0);
    for (const c of gl) {
      const r = G.callSafe(c.mm, t, []);
      if (r && !r.isNull() && all.some((s) => s.equals(r))) return r;
    }
    return null;
  }
  const KILL_RE = /^(kill|killplayer|killtarget|die|damage|damageplayer|takedamage|hurt|slay)$/i;
  function kill(t, quiet) {
    if (!t) { if (!quiet) bad('kill'); return false; }
    const ak = G.meth(G.MasterPlayer, 'AttemptKill', 1);
    if (ak && canPassPlayer(ak, 0)) {
      for (const mp of instances(G.MasterPlayer)) {
        if (G.did(ak, mp, [t])) return true;
      }
    }
    if (G.Status) {
      const own = statusObj(t);
      const list = methodsMatching(G.Status, KILL_RE, 2);
      const managers = own ? [own] : instances(G.Status);
      // Only pass the target through a one-argument method that accepts it.
      for (const c of list) {
        if (c.argc !== 1 || !canPassPlayer(c.mm, 0)) continue;
        for (const so of managers) {
          if (G.flex(c.mm, so, { num: 9999, player: t })) return true;
        }
      }
      // A zero-argument kill can hit the local player, so only call it on the
      // status object that belongs to the target.
      if (own) {
        for (const c of list) {
          if (c.argc === 0 && G.did(c.mm, own, [])) return true;
        }
      }
    }
    // Fallback to a kill/die method on the target player object.
    const all = G.Player ? methodsMatching(G.Player, KILL_RE, 1) : [];
    for (const c of all) {
      if (c.argc === 0) { if (G.did(c.mm, t, [])) return true; }
      else if (canPassPlayer(c.mm, 0)) { if (G.did(c.mm, t, [t])) return true; }
      else if (G.flex(c.mm, t, { num: 9999, player: t })) return true;
    }
    if (!quiet) bad('kill');
    return false;
  }
  function rbOf(t) {
    if (!t) return null;
    const rb = G.callSafe(m.compC, t, [G.type(RB)]);
    if (rb && !rb.isNull() && !LAST_THREW) return rb;
    const tr = tfAny(t); if (!tr) return null;
    const go = G.callSafe(m.go, tr, []);
    if (!go || go.isNull() || LAST_THREW) return null;
    const r2 = G.callSafe(m.comp, go, [G.type(RB)]);
    return r2 && !r2.isNull() && !LAST_THREW ? r2 : null;
  }
  function fling(t, quiet) {
    if (!t) { if (!quiet) bad('fling'); return false; }
    const b = body(); if (!b) { if (!quiet) bad('fling'); return false; }
    const a = posOf(b.p), c = posOf(t);
    let dx = c.x - a.x, dz = c.z - a.z;
    const l = Math.hypot(dx, dz) || 1;
    dx /= l; dz /= l;
    const dy = Math.max(0, c.y - a.y);
    const rb = rbOf(t);
    if (!rb) { if (!quiet) bad('fling'); return false; }
    G.callSafe(m.kin, rb, [G.b8(false)]);
    G.callSafe(m.vel, rb, [G.vec(dx * 13, 7 + dy * 4, dz * 13)]);
    if (LAST_THREW) { if (!quiet) bad('fling'); return false; }
    return true;
  }
  function teleTo(t) {
    if (!t) return false;
    const b = body(); if (!b) return false;
    const c = posOf(t);
    const tr = tfAny(b.p); if (!tr) return false;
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
    const rb = rbOf(t);
    if (!rb) return false;
    G.callSafe(m.grav, rb, [G.b8(!on)]);
    if (LAST_THREW) return false;
    if (on) {
      S.grav[t.toString()] = { p: t, rb: rb };
      G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    } else delete S.grav[t.toString()];
    return true;
  }

  // Build arguments from the real method signature so value types get raw value
  // pointers and object types get the object pointer directly.
  G.flex = function (mm, obj, spec) {
    if (!mm || !F.mPar) return false;
    const n = F.mPar(mm) >>> 0;
    const args = [];
    let usedPlayer = false;
    const num = spec.num !== undefined ? spec.num : 1;
    for (let i = 0; i < n && i < 8; i++) {
      const tc = paramType(mm, i);
      if (tc === 0x02) {
        args.push(G.b8(spec.bool !== undefined ? spec.bool : (spec.num !== undefined ? spec.num !== 0 : true)));
      } else if (tc === 0x0c) {
        args.push(G.f32(num));
      } else if (tc === 0x0d) {
        args.push(G.f64(num));
      } else if (isIntType(tc)) {
        args.push(G.num(tc, spec.num !== undefined ? spec.num : 1));
      } else if (tc === 0x0e) {
        args.push(ptr(0));
      } else if (tc === 0x11) {
        args.push(G.zero64());
      } else if (spec.player && !usedPlayer && canPassPlayer(mm, i)) {
        args.push(spec.player); usedPlayer = true;
      } else {
        args.push(ptr(0));
      }
    }
    return G.did(mm, obj, args);
  };
  G.methRe = function (k, re, argc) {
    const exact = argc !== null && argc !== undefined;
    const list = methodsMatching(k, re);
    const hit = exact ? list.find((c) => c.argc === argc) : list[0];
    return hit ? hit.mm : null;
  };

  // ------------------------------------------------------------------- spawner
  const RAW = `
pin throwingBasicBomb throwingImpulseBomb throwingFreezeBomb throwingSmokeBomb throwingPillowBomb throwingRadiationBomb throwingPumpkinBomb throwingFireBomb throwingBlackHoleBomb
explosiveGrenade explosiveGrenade_frag impulseGrenade freezeGrenade smokeGrenade pillowGrenade radiationGrenade pumpkinGrenade fireGrenade pinGrenade
throwingTeleporter_alien throwingTeleporter umbrellaGlider umbrellaGlider_leaf snowball snowball_skull snowball_snowPile detonator paintBrush terrainMaterialPaintBrush
machete machete_samurai machete_pirate machete_spartan machete_voyager throwingMegaphone throwingDecoy magnifyingGlass magnifyingGlass_invisible firework firework_ringmaster
pelletGun pelletGun_pirate pelletGun_army pelletGun_voyager pelletSniper pelletShotgun pelletShotgun_exterminator pelletShotgun_outlaw gatlingGun gatlingGunMagazine
pelletSniper_YAWP hotCoco frisbee selfieStick cameraDrone handCamera handGimbalCamera headCameraReverse RCHandCamera FPVGoggles
buttjo buttjo_electric buttjo_techno microphone microphonePitchUp microphonePitchDown microphoneCursed rose ballot freezeGlove freezeGlove_yeti
grapplingHook grapplingHook_golden grapplingHook_spider sled sled_skateboard paintRollerSled confettiGun confettiGun_impulse sparkler sparkler_ringmaster
flipper innerTube innerTube_duck wristPropellor anchor surfboard surfboard_fishingBoat key dungeonKey geigerCounter horrorDetector
candyExplosive candyFreeze candySpeed candyStuffing candyRainbow candyBlindness candyFire candyFeign candyTaze candyGravity candySpicy
witchesBroom crossbow crossbow_steampunk shield shield_knight shield_superyeep RCToyRemote wristRCToyRemote RCSimpleCar paintRoomba
RCAdvancedCar RCAdvancedCar_red RCAdvancedCar_blue RCAdvancedCar_green RCTrain RCTank RCBiplane RCBiplane_sleigh RCFighterJet RCUFO RCBoat
plushYP1C1 plushYP1C2 plushYP1C3 plushYP11 plushYP12 plushYP13 wishlistScroll letter letter_scroll petNametag handBell giftBox coal
windupBomb windupBomb_frankenbot throwingSnowflake missile missile_gogNuke bazooka bazooka_krampus potion
ingredient_mushroom ingredient_flowerGood ingredient_flowerEvil ingredient_berries ingredient_leaf ingredient_tentacle ingredient_feather ingredient_bone ingredient_eyeball ingredient_tail ingredient_frogLeg ingredient_mushroomLong ingredient_pumaShoe
ingredient_garbage ingredient_burntGarbage ingredient_flour ingredient_beef ingredient_fruit ingredient_egg ingredient_tomato ingredient_sugar ingredient_steak ingredient_friedEgg ingredient_bread ingredient_jelly ingredient_syrup ingredient_cheese
ingredient_spaghettiAndMeatballs ingredient_lasagna ingredient_chickenParm ingredient_frenchToast ingredient_stirFry ingredient_hamburger ingredient_friedEggSandwich ingredient_steakSub ingredient_baconSandwich ingredient_cheeseSandwich ingredient_pizza ingredient_bagel ingredient_jellySandwich ingredient_cheeseburger
ingredient_grilledCheeseSandwich ingredient_hawaiianPizza ingredient_pizzaBagel ingredient_lettuce ingredient_milk ingredient_noodle ingredient_bacon ingredient_chicken ingredient_potato ingredient_friedChicken ingredient_tortilla ingredient_batter ingredient_frenchFry
ingredient_tacoBeef ingredient_tacoChicken ingredient_macAndCheese ingredient_cake ingredient_chickenNoodleSoup ingredient_tomatoSoup ingredient_ramen ingredient_fruitSalad ingredient_pie ingredient_crepe ingredient_pancake ingredient_quesadilla ingredient_beefStew
ingredient_breakfast ingredient_cookie ingredient_hotdog ingredient_chickenTender ingredient_salad ingredient_bakedPotato ingredient_dumpling ingredient_sausage ingredient_friedChickenSandwich ingredient_fancyMacAndCheese ingredient_donut ingredient_pepperoniPizza
ingredient_pumpkin ingredient_pumpkinBread ingredient_pumpkinPie ingredient_pumpkinSpiceLatte ingredient_fishSticks ingredient_steamedFish ingredient_tacoFish ingredient_fishAndChips ingredient_fish ingredient_crab ingredient_steamedCrab ingredient_crabCake ingredient_crabBurger ingredient_lobsterRoll
ingredientDiscard_plateLarge ingredientDiscard_plateSmall ingredientDiscard_bowl ingredientDiscard_appleCore arrow grapplingArrow dagger dagger_spy amoogusKnife tennisBall petBrush petLaserPointer petStopSign petBackflipSign
pet_cat pet_dog pet_chicken pet_rat pet_pig pet_sheep pet_bunny pet_cow pet_platypus pet_panda pet_monkey pet_fox pet_grub pet_snail pet_lizard pet_hedgehog pet_spider pet_deer pet_dino pet_turtle pet_alien pet_dragon pet_puma
biggieBat buttcoin silverBean randomPetEgg saddle propSelector terrainShaper record tape drumstick discLauncher warHorn fireburst fireburst_golden soundboard soundboard_halloween
chainsaw chainsaw_evilScientist cameraTarget mobSpawnEgg autoTurretTargeter healingGun healingDart sawbladeLauncher lootSack lootSack_ccJuly2025 megaLootSack spear spear_swarmslayer spear_trident
wristVacuum hiddenBlade windStaff wristAirBlaster loot_wood loot_sticks loot_flint loot_stone loot_obsidian loot_coalOre loot_copperOre loot_ironOre loot_sulfurOre
loot_copperIngot loot_ironIngot loot_goldIngot loot_uranium loot_blueCrystal loot_redCrystal loot_purpleCrystal loot_desertTablet loot_seashell loot_pearl loot_horn loot_tooth loot_insectWing loot_batWing loot_fabric loot_alienEgg loot_briefcase
boxingGlove spikedShield powerSword frostSword compass headTurret mace mace_candy flySwatter boomerang minecart revolver revolver_bone bullet flameThrower flameThrowerDragon fireExtinguisher
stealable_painting stealable_chalice stealable_moneyBag stealable_diamondNecklace stealable_banana lighter match fireAxe fireAxe_bone flareGun flareGun_dragon flashlight
localKey_diamond localKey_star localKey_crescent keyCard explosiveCharge jackInTheBox bearTrap lostNote helmetFlashlight stuffedFlashlight stuffedFlashlight_lich scythe basketball football baseball baseballBat
dragonEgg_black dragonEgg_green dragonEgg_purple snowGlobe banner wristWing wristWing_angel wristWing_demon wristWing_bob wristBatSwarm candyCaneHook freezeRay freezeRay_villain cardGun
airGrabber airGrabber_octopus balloon_anniversary balloon fish fishingRod_basic fishingRod_intermediate fishingRod_advanced fishBucket fishingJunk_boot fishingJunk_can fishingJunk_licensePlate
fishingJunk_toiletSeat fishingJunk_messageInBottle fishingJunk_messageInBottle_message fishingJunk_cellPhone fishingBait_worm fishingBait_minnow fishingBait_magnet fishingBait_jellyFish crab crabCage harpoonGun harpoon
plushBat pumaShoe pumaShoeLauncher plushBatProxy plushSleepCapProxy_blue plushSleepCapProxy_red plushFrisbeeProxy plushStickyImpulseBombProxy plushStickyBasicBombProxy plushStickySmokeBombProxy plushFireworkProxy plushTopHatProxy_black plushTopHatProxy_white plushSuitVestProxy_black plushSuitVestProxy_white
flail flail_golden pumaShoe_pumpkinGrenade pumaShoeBola flag pumaClaw wristCape wristCape_royal wristCape_villain smashGlove lightningHammer poisonApple alarmClock superpowerModule rubberChicken
minionController minionCapsule wristWebShooter blankGun blankHelmet blankWrist blankPalm blankWand jetpack laserGun wristLaserTagGun transformerGun magnet
laserSword_basic laserSword_doubleSided laserSword_crossGuard laserSword_short laserSword_curved crewTaskList portalGun tronDisc tronDisc_RGB
tradingCard tradingCardBinder tradingCardPack throwableCake wristTradingCardDisplay puzzlePiece puzzlePiece_horror2 paintGun paintBomb sprayCan paintJar meleePaintBrush
wearableBackpack_medium wearableBackpack_small wearableBackpack_large holster_medium holster_small bowAndArrow explosiveArrow fireArrow freezeArrow dumbbell taser detonator_gameMaker package securityHeadset
candyBag wristGhostGoo plushCountdownBox_YP11 plushCountdownBox_YP12 plushCountdownBox_YP13 trickOrTreatCandyPiece candyBasket_big candyBasket_small voodooDoll voodooPin birdCage sodaRocket ninjaStar ninjaStarBunch nunchucks throwingRope
potion_speed potion_slowness potion_regen potion_poison potion_strength potion_weakness potion_levitation potion_slowFalling potion_big potion_small potion_nightVision potion_blindness potion_love potion_haste potion_invisibility potion_visibility potion_neutralizer potion_partialInvisibility potion_legs
record_suburbTheme record_snowTheme record_oceanTheme record_fantasyTheme record_desertTheme record_spaceTheme record_halloweenTheme record_holidayTheme record_8BitsOfBoogie record_afterglow record_anotherWorld record_aquaParadise record_boogieDown record_cyberConquest record_voidStorm record_yeepsBreakcore record_tag record_run record_tomb record_saturn
tape_airHorn tape_boom tape_chaChing tape_clock tape_explosion tape_success tape_fail tape_powerOn tape_powerOff tape_release tape_siren tape_spooky tape_wahWah tape_what tape_woo tape_wrong tape_reveal tape_dunDunDun tape_knock tape_heroAlarm tape_growl
mobSpawnEgg_grazingYak mobSpawnEgg_wasp mobSpawnEgg_bitingBat mobSpawnEgg_grazingSheep mobSpawnEgg_wolf mobSpawnEgg_yeti mobSpawnEgg_crab mobSpawnEgg_hermitCrab mobSpawnEgg_grazingHog mobSpawnEgg_insectSoldier mobSpawnEgg_insectExploder mobSpawnEgg_insectTank mobSpawnEgg_insectHatchling mobSpawnEgg_eggSack mobSpawnEgg_insectQueen mobSpawnEgg_spittingSnail mobSpawnEgg_scorpion mobSpawnEgg_frogling mobSpawnEgg_spittingFrog mobSpawnEgg_rat mobSpawnEgg_ratKing mobSpawnEgg_armadillo mobSpawnEgg_spittingLizard mobSpawnEgg_alienHopper mobSpawnEgg_alienEye mobSpawnEgg_horrorBear mobSpawnEgg_horrorChild mobSpawnEgg_horrorMother mobSpawnEgg_horrorFather mobSpawnEgg_horrorGrandma mobSpawnEgg_horrorFisherman mobSpawnEgg_horrorEmpty mobSpawnEgg_shark mobSpawnEgg_horrorChimp mobSpawnEgg_horrorFrankenstein mobSpawnEgg_horrorYeepingAngel mobSpawnEgg_horrorGhost_boy mobSpawnEgg_horrorGhost_girl mobSpawnEgg_horrorGhost_pet
`.trim().split(/\s+/).filter(Boolean);

  const NAMES = {
    machete: 'Bat', machete_samurai: 'Samurai Bat', machete_pirate: 'Pirate Bat', machete_spartan: 'Spartan Bat',
    pelletGun: 'Pellet Gun', pelletSniper: 'Pellet Sniper', pelletShotgun: 'Pellet Shotgun',
    throwingBasicBomb: 'Sticky Bomb', throwingFreezeBomb: 'Freeze Bomb', throwingBlackHoleBomb: 'Black Hole Bomb',
    buttjo: 'Buttjo', hotCoco: 'Hot Coco', grapplingHook: 'Grapple', RCToyRemote: 'RC Remote',
    pet_cat: 'Pet Cat', pet_dog: 'Pet Dog', mobSpawnEgg: 'Mob Egg', buttcoin: 'Buttcoin'
  };
  const human = (id) => NAMES[id] || id.replace(/_/g, ' ').replace(/([a-z])([A-Z])/g, '$1 $2').replace(/^./, (c) => c.toUpperCase());

  const KINDS = [
    ['all', 'ALL', () => true],
    ['weap', 'WEAPONS', (i) => /bomb|grenade|sword|blade|machete|spear|bow|arrow|missile|bazooka|taser|flail|nunchuck|ninjaStar|bat$|saw|dart|trap|revolver|gun$/i.test(i)],
    ['tool', 'TOOLS', (i) => /wand|brush|rod|hook|sensor|detector|compass|key|camera|drone|gimbal|turret|shovel|axe|drill|wrist|holster|backpack|helmet/i.test(i)],
    ['food', 'FOOD', (i) => /^ingredient|potion|candy|cake|pizza|burger|coco|donut/i.test(i)],
    ['pet', 'PETS', (i) => /^pet_|egg$|saddle|plush/i.test(i)],
    ['loot', 'LOOT', (i) => /^loot|stealable|coin|bean/i.test(i)],
    ['fun', 'FUN', (i) => /^rc|balloon|record|tape|sound|firework|sled|surf|toy|disc|ball$/i.test(i)]
  ];

  function list() {
    const k = KINDS.find((x) => x[0] === S.kind) || KINDS[0];
    const q = S.query.toLowerCase();
    return RAW.filter((i) => k[2](i) && (!q || i.toLowerCase().includes(q) || human(i).toLowerCase().includes(q)));
  }
  function spawnMethod(k) {
    if (!k || !F.meths) return null;
    const it = Memory.alloc(Process.pointerSize);
    it.writePointer(ptr(0));
    let fallback = null;
    const canType = !!(F.mParam && F.tType);
    for (let i = 0; i < 512; i++) {
      let mm;
      try { mm = F.meths(k, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      const nm = F.mName(mm);
      if (!nm || nm.isNull()) continue;
      const s = nm.readUtf8String();
      if (!s || !/spawn/i.test(s)) continue;
      if (F.mPar(mm) < 1) continue;
      if (!canType) { if (!fallback) fallback = mm; continue; }
      if (paramType(mm, 0) === 0x0e) return mm;
    }
    return fallback;
  }
  function spawnId(id) {
    let mm = null, k = null;
    for (const cand of [G.Spawner, G.ItemMgr]) {
      if (!cand) continue;
      mm = spawnMethod(cand);
      if (mm) { k = cand; break; }
    }
    if (!mm) return false;
    const inst = instances(k);
    const n = F.mPar(mm);
    const sid = jstr(id);
    if (!sid) return false;
    const args = [sid];
    for (let i = 1; i < n && i < 8; i++) {
      const tc = paramType(mm, i);
      if (tc === 0x02) args.push(G.b8(false));
      else if (tc === 0x0c) args.push(G.f32(1));
      else if (tc === 0x0d) args.push(G.f64(1));
      else if (tc === 0x0a || tc === 0x0b) args.push(G.i64(1));
      else if (isIntType(tc)) args.push(G.i32(1));
      else if (tc === 0x11) args.push(G.zero64());
      else args.push(ptr(0));
    }
    return G.did(mm, inst.length ? inst[0] : null, args);
  }
  function burst(id, n) {
    S.burstQ = [];
    for (let i = 0; i < n; i++) S.burstQ.push(id);
    say('spawn ' + n + 'x ' + human(id));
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
    if (S.scale === 1 && S.arms === 1 && S.lastScale === 1 && S.lastArms === 1) { S.scaleKey = ''; return; }
    const b = body(); if (!b) return;
    const t = tfAny(b.p); if (!t) return;
    const key = b.p.toString();
    if (S.scaleKey !== key) {
      S.scaleKey = key;
      S.lastScale = 1;
      S.lastArms = -1;
    }
    S.lastScale = S.scale;
    S.lastArms = S.arms;
    const s = S.scale * S.arms;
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
    return true;
  }
  const PLAT = [];
  function platform() {
    const b = body(); if (!b) return;
    const p = posOf(b.p);
    const h = prim(3, 1.2, 0.06, T().line, 1, 'ye_plat', true);
    if (!h) return;
    G.callSafe(m.setPos, h.t, [G.vec(p.x, p.y - 0.55, p.z)]);
    PLAT.push(h);
    if (PLAT.length > 3) kill1(PLAT.shift());
  }
  function dropPlatforms() { while (PLAT.length) kill1(PLAT.pop()); }

  function modsOn() {
    if (S.speed !== 1 || S.speedApplied !== 1 || S.scale !== 1 || S.arms !== 1 || S.burstQ.length) return true;
    for (const k in S.toggles) if (S.toggles[k]) return true;
    return false;
  }
  function mods(now) {
    if (S.toggles.noclip || S.toggles.fly) {
      const b = body();
      if (b && b.rb) {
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
    speed(); scaleBody();
    if (S.burstQ.length && now - S.burstT > 90) {
      S.burstT = now;
      const id = S.burstQ.pop();
      if (id && !spawnId(id)) S.burstQ = [];
    }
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
    const c = posOf(t);
    const b = body(); if (!b) return;
    const tr = tfAny(b.p); if (!tr) return;
    G.callSafe(m.setPos, tr, [G.vec(c.x, c.y + 0.1, c.z)]);
  }
  function target() {
    if (S.target && S.pCache.some((p) => p.equals(S.target))) return S.target;
    S.target = null;
    return null;
  }

  // ---------------------------------------------------------- contact + aim fire
  function contact(now) {
    if (!S.toggles.touchKick && !S.toggles.touchFling && !S.toggles.touchKill) return;
    if (S.open || S.kb) return;
    if (now - S.cAt < 160) return;
    S.cAt = now;
    const b = body(); if (!b) return;
    const me = posOf(b.p);
    for (const p of players()) {
      const k = p.toString();
      if (now - (S.cd[k] || 0) < TOUCH_CD) continue;
      const q = posOf(p);
      const dx = q.x - me.x, dy = q.y - me.y, dz = q.z - me.z;
      if (dx * dx + dy * dy + dz * dz > TOUCH_R * TOUCH_R) continue;
      S.cd[k] = now;
      if (Object.keys(S.cd).length > 64) S.cd = {};
      if (S.toggles.touchKick) kick(p, true);
      if (S.toggles.touchFling) fling(p, true);
      if (S.toggles.touchKill) kill(p, true);
    }
  }
  function aimFire(now) {
    if (!S.toggles.aimKick && !S.toggles.aimFling && !S.toggles.aimKill) {
      S.aimLatch = false;
      return;
    }
    const on = held('rt');
    if (!on) { S.aimLatch = false; return; }
    if (S.open || S.kb) return;
    if (S.aimLatch) return;
    S.aimLatch = true;
    if (now - S.aimAt < AIM_CD) return;
    S.aimAt = now;
    const t = aimTarget(); if (!t) return;
    if (S.toggles.aimKick) kick(t, true);
    if (S.toggles.aimFling) fling(t, true);
    if (S.toggles.aimKill) kill(t, true);
  }

  // ---------------------------------------------------------------------- UI
  function btn(label, x, y, w, h, act, o) {
    o = o || {};
    const T_ = T();
    const base = o.danger ? T_.danger : T_.card;
    const z = o.z === undefined ? 0.002 : o.z;
    const fs = o.fs || 44;
    const h1 = prim(5, w, h, base, 1, 'ye_btn');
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
    const h1 = prim(5, w, h, T().card, 1, 'ye_sld');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, 0.002);
    const barW = w - 0.014;
    const f = clamp(val, 0, 1);
    const fw = Math.max(barW * f, 0.004);
    const fill = prim(5, fw, 0.005, T().accent, 1, 'ye_fill');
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
    const bar = prim(5, PW, 0.04, T().card, 1, 'ye_bar');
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
    const vp = prim(5, PW - 0.028, h, T().bg, 1, 'ye_vp');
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
    ['spawn', 'SPAWNER', 'every item'], ['players', 'PLAYERS', 'touch + aim'],
    ['fun', 'MODS', 'movement'], ['chaos', 'CHAOS', 'ruin the lobby'],
    ['custom', 'CUSTOMIZE', 'look'], ['acct', 'ACCOUNT', 'hooks / unload']
  ];

  function pHome() {
    header('YEETWORK', false);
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

  function pSpawn() {
    header('SPAWNER', true);
    const searchY = 0.094;
    const bar = prim(5, PW - 0.09, 0.026, T().card, 1, 'ye_srch');
    if (bar) {
      place(bar, -0.01, searchY, 0.002);
      S.rows.push({ o: bar.o, t: bar.t, r: bar.r, x: -0.01, y: searchY, w: PW - 0.09, h: 0.026,
                    act: () => { kbOpen(); refresh(); }, base: T().card, label: 'search', kind: 'btn', hot: T().card });
    }
    addText(S.query || (S.kb ? '...' : 'tap to search'), 34, S.query ? T().ink : T().dim,
            -0.01 - (PW - 0.09) / 2 + 0.008, searchY, 0.004, 3, 0);
    const ab = btn(String(S.amount), PW / 2 - 0.032, searchY, 0.036, 0.026, () => {
      S.amount = S.amount >= 10 ? 1 : S.amount + 1; refresh();
    }, { fs: 34 });
    if (ab) { ab.base = T().line; tint(ab, T().line, 1); }
    const cw = (PW - 0.03) / KINDS.length;
    const tabY = 0.062;
    KINDS.forEach((k, i) => {
      const kb = btn(k[1], -PW / 2 + 0.014 + i * cw + cw / 2, tabY, cw - 0.004, 0.022, () => {
        S.memo[S.kind] = S.scroll;
        S.kind = k[0];
        S.scroll = S.memo[k[0]] || 0;
        refresh();
      }, { fs: 28 });
      if (kb) {
        kb.base = k[0] === S.kind ? T().accent : T().line;
        tint(kb, kb.base, 1);
      }
    });
    viewport(-0.028, VIEW_H);
    const items = list();
    drawRows(items.map((id) => ({
      label: human(id),
      act: () => {
        if (S.amount > 1) burst(id, S.amount);
        else if (spawnId(id)) say(human(id));
        else bad('spawn');
      }
    })));
    arrows();
  }

  function pPlayers() {
    header('PLAYERS', true);
    const ps = players();
    const tgt = target();
    const rows = [];
    ps.forEach((p) => rows.push({
      label: (tgt && p.equals(tgt) ? '> ' : '') + nameOf(p),
      act: () => { S.target = p; say('target ' + nameOf(p)); refresh(); }
    }));
    if (!ps.length) rows.push({ label: 'nobody else here', act: () => {} });
    rows.push({ t: 'tog', label: 'TOUCH KICK', id: 'touchKick' });
    rows.push({ t: 'tog', label: 'TOUCH FLING', id: 'touchFling' });
    rows.push({ t: 'tog', label: 'TOUCH KILL', id: 'touchKill' });
    rows.push({ t: 'tog', label: 'AIM KICK [RT]', id: 'aimKick' });
    rows.push({ t: 'tog', label: 'AIM FLING [RT]', id: 'aimFling' });
    rows.push({ t: 'tog', label: 'AIM KILL [RT]', id: 'aimKill' });
    if (tgt) {
      rows.push({ label: 'KICK ' + nameOf(tgt), act: () => { if (kick(tgt)) say('kicked'); } });
      rows.push({ label: 'FLING ' + nameOf(tgt), act: () => { if (fling(tgt)) say('flung'); } });
      rows.push({ label: 'KILL ' + nameOf(tgt), act: () => { if (kill(tgt)) say('killed'); }, danger: true });
      rows.push({ label: 'TELEPORT TO', act: () => (teleTo(tgt) ? say('tp') : bad('tp')) });
      rows.push({ label: 'GRAVITY OFF', act: () => (gravOff(tgt, true) ? say('grav off') : bad('grav')) });
      rows.push({ label: 'GRAVITY ON', act: () => (gravOff(tgt, false) ? say('grav on') : bad('grav')) });
    }
    viewport(-0.005, VIEW_H);
    drawRows(rows);
    arrows();
  }

  function pFun() {
    header('MODS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { t: 'tog', label: 'FLIGHT', id: 'fly' },
      { t: 'sld', label: 'SPEED x' + S.speed.toFixed(1), key: 'speed', val: (S.speed - 1) / 3,
        act: (f) => { S.speed = 1 + f * 3; }, fmt: (f) => 'SPEED x' + (1 + f * 3).toFixed(1) },
      { t: 'sld', label: 'JUMP x' + S.jump.toFixed(1), key: 'jump', val: (S.jump - 1) / 3,
        act: (f) => { S.jump = 1 + f * 3; }, fmt: (f) => 'JUMP x' + (1 + f * 3).toFixed(1) },
      { t: 'sld', label: 'ARMS x' + S.arms.toFixed(1), key: 'arms', val: (S.arms - 1) / 3,
        act: (f) => { S.arms = 1 + f * 3; }, fmt: (f) => 'ARMS x' + (1 + f * 3).toFixed(1) },
      { t: 'sld', label: 'BODY x' + S.scale.toFixed(1), key: 'scale', val: (S.scale - 1) / 2,
        act: (f) => { S.scale = 1 + f * 2; }, fmt: (f) => 'BODY x' + (1 + f * 2).toFixed(1) },
      { t: 'tog', label: 'GHOST RIG', id: 'ghost', act: (on) => {
        if (on && !hideRig(true)) S.toggles.ghost = false;
        else if (!on) hideRig(false);
      } },
      { t: 'tog', label: 'NOCLIP', id: 'noclip', act: (on) => noclip(on) },
      { t: 'tog', label: 'PLATFORM', id: 'plat', act: (on) => { if (!on) dropPlatforms(); } },
      { t: 'tog', label: 'AUTO TELEPORT', id: 'tele' },
      { label: 'MEGA JUMP', act: () => { const b = body(); if (!b || !b.rb) return bad('jump'); G.callSafe(m.vel, b.rb, [G.vec(0, 11 * S.jump, 0)]); say('jump'); } },
      { label: 'RANDOM ITEM', act: () => { const it = RAW[Math.floor(Math.random() * RAW.length)]; spawnId(it) ? say(human(it)) : bad('spawn'); } },
      { label: 'SPAWN GLIDER', act: () => (spawnId('umbrellaGlider') ? say('glider') : bad('spawn')) },
      { label: 'SPAWN GRAPPLE HOOK', act: () => (spawnId('grapplingHook') ? say('grapple') : bad('spawn')) },
      { label: 'SPAWN BOMB', act: () => (spawnId('throwingBasicBomb') ? say('bomb') : bad('spawn')) },
      { label: 'SPAWN DECOY', act: () => (spawnId('throwingDecoy') ? say('decoy') : bad('spawn')) },
      { label: 'RESET SLIDERS', act: () => { try { resetSpeed(); } catch (e) {} S.jump = 1; S.arms = 1; S.scale = 1; refresh(); } }
    ]);
    arrows();
  }

  function pChaos() {
    header('CHAOS', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'KICK ALL', act: () => { let n = 0; for (const p of players()) if (kick(p, true)) n++; say('kick ' + n); } },
      { label: 'FLING ALL', act: () => { let n = 0; for (const p of players()) if (fling(p, true)) n++; say('fling ' + n); } },
      { label: 'KILL ALL', act: () => { let n = 0; for (const p of players()) if (kill(p, true)) n++; say('kill ' + n); }, danger: true },
      { label: 'GRAVITY OFF ALL', act: () => { let n = 0; for (const p of players()) if (gravOff(p, true)) n++; say('grav ' + n); } },
      { label: 'PULL ALL TO ME', act: () => {
        const b = body(); if (!b) return bad('pull');
        const me = posOf(b.p); let n = 0;
        for (const p of players()) if (pullTo(p, me)) n++;
        say('pull ' + n);
      } },
      { label: 'TIME SCALE 0.3', act: () => { G.callSafe(m.ts, null, [G.f32(0.3)]); say('slowmo'); } },
      { label: 'TIME SCALE 1', act: () => { G.callSafe(m.ts, null, [G.f32(1)]); say('normal'); } },
      { label: 'SPAWN 20 BOMBS', act: () => burst('throwingBasicBomb', 20) },
      { label: 'SPAWN 10 TURRETS', act: () => burst('headTurret', 10) },
      { label: 'SPAWN 5 UFOs', act: () => burst('RCUFO', 5) }
    ]);
    arrows();
  }

  const UNLOCK_RE = /^(unlock|unlockall[a-z]*|unlockitem|unlockitems|unlockeverything|unlockcosmetic|unlockcosmetics|unlockskin|unlockskins|grant|grantall[a-z]*|grantitem|grantitems|granteverything|own|ownall[a-z]*|ownitem|setowned|setallowned|setownedall|award|awardall[a-z]*|giveall[a-z]*|addall[a-z]*|claimall[a-z]*)$/i;
  function unlockManager(k) {
    if (!k) return '';
    const inst = instances(k);
    if (!inst.length) return '';
    const list = methodsMatching(k, UNLOCK_RE, 1);
    if (!list.length) return '';
    const pref = (n) => (/^unlock/i.test(n) ? 0 : /^grant/i.test(n) ? 1 : 2);
    list.sort((a, b) => pref(a.name) - pref(b.name) || a.argc - b.argc);
    const c = list.find((x) => x.argc === 0) || list.find((x) => x.argc === 1);
    if (!c) return '';
    const ok = c.argc === 0 ? G.did(c.mm, inst[0], []) : G.flex(c.mm, inst[0], { bool: true, num: 1 });
    return ok ? c.name : '';
  }

  function pCustom() {
    header('CUSTOMIZE', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'CURSOR: ' + (S.cursor === 'hand' ? 'HAND' : 'HEAD'), act: () => { S.cursor = S.cursor === 'hand' ? 'head' : 'hand'; refresh(); } },
      { label: 'THEME: ' + (S.theme === 'dark' ? 'DARK' : 'LIGHT'), act: () => { S.theme = S.theme === 'dark' ? 'light' : 'dark'; refresh(); } },
      { label: 'PANEL SMALL', act: () => { S.panelScale = 1; if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1, 1, 1)]); say('scale 1.0'); } },
      { label: 'PANEL LARGE', act: () => { S.panelScale = 1.4; if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1.4, 1.4, 1.4)]); say('scale 1.4'); } },
      { label: 'UNLOCK EVERYTHING', act: () => {
        let n = 0;
        for (const k of [G.ItemMgr, G.Blocks, G.Cosmetics]) {
          const nm = unlockManager(k);
          if (nm) { n++; send('[menu] unlock ' + clsLabel(k) + '.' + nm); }
        }
        n ? say('unlock ' + n) : bad('unlock');
      } }
    ]);
    arrows();
  }

  function pAcct() {
    header('ACCOUNT', true);
    viewport(-0.005, VIEW_H);
    drawRows([
      { label: 'DUMP HOOKS', act: () => {
        const kk = G.meth(G.Player, 'Kick', 0) || G.meth(G.Player, 'kick', 0) ||
                   G.meth(G.MasterPlayer, 'KickPlayer', 1) || G.meth(G.MasterPlayer, 'Kick', 1);
        const ak = G.meth(G.MasterPlayer, 'AttemptKill', 1);
        const im = G.meth(G.Player, 'get_isMaster', 0);
        send('[menu] player=' + !!G.Player + ' spawner=' + !!(G.Spawner || G.ItemMgr) + ' status=' + !!G.Status +
             ' kick=' + !!kk + ' kill=' + !!ak + ' local=' + !!im + ' input=' + BSRC);
        say('dumped');
      } },
      { label: 'CLEAR COOLDOWNS', act: () => { S.cd = {}; say('cd clear'); } },
      { label: 'UNLOAD MENU', act: () => globalThis.__YEETWORK.dispose(), danger: true }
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
      { label: 'UNLOAD', act: () => globalThis.__YEETWORK.dispose(), danger: true }
    ]);
    arrows();
  }

  const PAGES = { home: pHome, spawn: pSpawn, players: pPlayers, fun: pFun, chaos: pChaos, custom: pCustom, acct: pAcct, set: pSet };

  function go(p) {
    if (S.page === 'spawn') S.memo[S.kind] = S.scroll;
    S.page = p;
    S.scroll = p === 'spawn' ? (S.memo[S.kind] || 0) : 0;
    refresh();
  }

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

  // ----------------------------------------------------------------- keyboard
  function kbOpen() {
    if (!m.kbOpen || S.kb) return;
    const kq = jstr(S.query || '');
    const kp = jstr('search');
    if (!kq || !kp) { bad('kbd'); return; }
    const k = G.callSafe(m.kbOpen, null, [kq, G.i32(0), G.b8(false), G.b8(false), G.b8(false), kp, G.i32(24)]);
    if (!k || k.isNull()) { bad('kbd'); return; }
    S.kb = k;
    say('typing');
  }
  function kbPoll(now) {
    if (!S.kb) return;
    if (now - S.kbAt < 150) return;
    S.kbAt = now;
    const prev = S.query;
    const r = G.callSafe(m.kbText, S.kb, []);
    if (r && !r.isNull()) S.query = il2Str(r, 31);
    const d = G.callSafe(m.kbDone, S.kb, []);
    const a = G.callSafe(m.kbActive, S.kb, []);
    const done = G.bool(d);
    const active = a && !a.isNull() ? G.bool(a) : true;
    if (done || !active) {
      S.kb = null;
      say(S.query || 'cleared');
      refresh();
    } else if (S.query !== prev) {
      refresh();
    }
  }
  function kbClose() {
    if (!S.kb) return;
    G.callSafe(m.kbSetActive, S.kb, [G.b8(false)]);
    S.kb = null;
  }

  // -------------------------------------------------------------------- panic
  function panic() {
    const ghostOn = !!S.toggles.ghost || S.rigNodes.length > 0;
    S.toggles = {};
    try { kbClose(); } catch (e) {}
    try { if (ghostOn) hideRig(false); } catch (e) {}
    try { noclip(false); } catch (e) {}
    try { dropPlatforms(); } catch (e) {}
    // Restore remote gravity only for players that still exist.
    try {
      const live = G.Player ? instances(G.Player) : [];
      for (const k of Object.keys(S.grav)) {
        const e = S.grav[k];
        if (!e || !e.p) continue;
        const cur = live.find((p) => p.equals(e.p));
        if (!cur) continue;
        const rb = rbOf(cur) || (e.rb && !e.rb.isNull() ? e.rb : null);
        if (rb) G.callSafe(m.grav, rb, [G.b8(true)]);
      }
    } catch (e) {}
    S.grav = {}; S.rigNodes = []; S.ghostOwner = ''; S.ghostAt = 0;
    S.target = null; S.pCache = []; S.pAt = 0; S.cd = {};
    S.burstQ = [];
    try { resetSpeed(); } catch (e) {}
    S.jump = 1; S.arms = 1; S.scale = 1;
    S.lastScale = 1; S.lastArms = -1; S.scaleKey = '';
    try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    try { scaleBody(); } catch (e) {}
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
      kbClose();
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

    const active = S.open || modsOn();
    if (active) {
      S.localPtr = localPlayer();
      mods(now);
      contact(now);
      aimFire(now);
      if (S.kb) kbPoll(now);
    } else if (S.wasActive) {
      S.pCache = []; S.pAt = 0; S.target = null;
    }
    S.wasActive = active;

    if (S.open) {
      const p = pick();
      if (p.i !== S.hover) { S.hover = p.i; hoverPaint(); }
      const click = held('rt') || held('a');
      if (click) S.aimLatch = true;
      if (click && !S.hold && p.i >= 0 && !S.kb) {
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
    try { kbClose(); } catch (e) {}
    try { panic(); } catch (e) {}
    try { clearTracked(); } catch (e) {}
    try { if (S.panel) kill1(S.panel); } catch (e) {}
    S.panel = null; S.bg = null; S.content = null; S.footTx = null; S.footShown = '';
    S.localPtr = null; S.pCache = []; S.target = null; S.kb = null;
    try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    globalThis.__YEETWORK = null;
    send('[menu] unloaded');
  }

  function ensurePanel() {
    if (S.panel && S.bg) return true;
    try {
      if (!S.panel) S.panel = empty('ye_root');
      if (!S.panel) return false;
      S.bg = prim(5, PW, PH, T().bg, 0.97, 'ye_bg');
      if (!S.bg) { kill1(S.panel); S.panel = null; return false; }
      G.callSafe(m.setParent, S.bg.t, [S.panel.t, G.b8(false)]);
      G.callSafe(m.setLpos, S.bg.t, [G.vec(0, 0, 0)]);
      setActive(S.panel, false);
      return true;
    } catch (e) { return false; }
  }

  globalThis.__YEETWORK = { dispose, panic, state: S, spawn: spawnId };
  bindKeys();
  S.tick = setInterval(tick, 33);
  send('[menu] YEETWORK ' + VERSION + ' up, input ' + BSRC);
  }

  boot();
})();
