// Tomahawk anti-cheat bypass.
//
// Works with the guard: the guard hides Goldeneyes, Ocular Migraine, Frida,
// root files and props from the game. On top of that this script hooks the
// TomahawkGamePlugin and TomahawkCore checks confirmed by Yeeps 2.33.4
// metadata (T_CV, T_CVR, T_FC, IsFailed, ForceTerminate,
// tomahawkCoreIsFailed, tomahawkCoreGetErrorCount, ...), then walks all
// loaded anti-cheat il2cpp classes and forces their detection checks to
// answer "clean". If the guard is missing or its Java root hooks are off,
// it also installs Java hiding for packages, root apps, processes and tasks.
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
  if (globalThis.__GE_TOMAHAWK && globalThis.__GE_TOMAHAWK.on) return;
  const T = {
    on: true, java: false, classes: 0, hooks: [], keep: [],
    ptrSeen: new Set(), nativeSeen: new Set(), exact: 0, native: 0,
    seenTomahawk: false
  };
  globalThis.__GE_TOMAHAWK = T;

  function log(m) {
    try { send('[tomahawk] ' + m); } catch (e) {}
    try { console.log('[tomahawk] ' + m); } catch (e) {}
  }

  function javaFallback() {
    if (typeof Java === 'undefined' || !Java.available) return;
    if (globalThis.__geGuardActive && globalThis.__geGuardJavaRoot) { log('guard active, java root hiding already on'); return; }
    try {
      const HIDE = /^(golds\.script\.inj|ai\.venice\.goldeneyes|.*ocularmigraine.*|re\.frida.*|.*frida.*|com\.petermg\..*|com\.topjohnwu\.magisk.*|io\.github\..*magisk.*|com\.noshufou\.android\.su.*|eu\.chainfire\.supersu|com\.koushikdutta\.superuser|com\.kingroot\..*|com\.kingo\.root|com\.kingoroot\..*|com\.smedialink\.oneclickroot|me\.weishu\.kernelsu.*|com\.rifsxd\.ksunext.*|me\.bmax\.apatch.*|com\.lumi\.singularity.*|dev\.verlari\.relapse.*|com\.singularity\.magisk.*|org\.lsposed\..*|io\.github\.lsposed\..*|com\.dergoogler\.mmrl.*|com\.gameguardian.*|com\.luckypatcher.*|com\.lucky\.patcher.*|de\.robv\.android\.xposed\.installer|com\.saurik\.substrate|com\.ramdroid\.appquarantine.*|com\.devadvance\.rootcloak.*|com\.formyhm\.hideroot.*|com\.chelpus\.lackypatch|com\.dimonvideo\.luckypatcher|com\.forpix\.valet)$/i;
      const hide = function (n) {
        try {
          if (typeof geHidePkg === 'function') return geHidePkg(n);
          return HIDE.test(String(n));
        } catch (e) { return false; }
      };
      const APM = Java.use('android.app.ApplicationPackageManager');
      const NF = Java.use('android.content.pm.PackageManager$NameNotFoundException');
      const fl = 'android.content.pm.PackageManager$PackageInfoFlags';
      const f2 = 'android.content.pm.PackageManager$ApplicationInfoFlags';
      try {
        const gp = APM.getPackageInfo.overload('java.lang.String', 'int');
        gp.implementation = function (name, flags) {
          if (hide(name)) throw NF.$new(String(name));
          return gp.call(this, name, flags);
        };
        const gai = APM.getApplicationInfo.overload('java.lang.String', 'int');
        gai.implementation = function (name, flags) {
          if (hide(name)) throw NF.$new(String(name));
          return gai.call(this, name, flags);
        };
      } catch (e) {}
      try {
        const gp2 = APM.getPackageInfo.overload('java.lang.String', fl);
        gp2.implementation = function (name, flags) {
          if (hide(name)) throw NF.$new(String(name));
          return gp2.call(this, name, flags);
        };
      } catch (e) {}
      try {
        const gai2 = APM.getApplicationInfo.overload('java.lang.String', f2);
        gai2.implementation = function (name, flags) {
          if (hide(name)) throw NF.$new(String(name));
          return gai2.call(this, name, flags);
        };
      } catch (e) {}
      const filter = function (list, get) {
        try {
          const AL = Java.use('java.util.ArrayList');
          const out = AL.$new();
          for (let i = 0; i < list.size(); i++) {
            const it = list.get(i);
            let n = '';
            try {
              const v = get(it);
              n = (v && v.value !== undefined) ? String(v.value) : String(v || '');
            } catch (e) {}
            if (!hide(n)) out.add(it);
          }
          return out;
        } catch (e) { return list; }
      };
      try {
        const gl = APM.getInstalledPackages.overload('int');
        gl.implementation = function (flags) { return filter(gl.call(this, flags), function (p) { return p.packageName; }); };
      } catch (e) {}
      try {
        const gl2 = APM.getInstalledPackages.overload(fl);
        gl2.implementation = function (flags) { return filter(gl2.call(this, flags), function (p) { return p.packageName; }); };
      } catch (e) {}
      try {
        const ga = APM.getInstalledApplications.overload('int');
        ga.implementation = function (flags) { return filter(ga.call(this, flags), function (a) { return a.packageName; }); };
      } catch (e) {}
      try {
        const ga2 = APM.getInstalledApplications.overload(f2);
        ga2.implementation = function (flags) { return filter(ga2.call(this, flags), function (a) { return a.packageName; }); };
      } catch (e) {}
      try {
        const AM = Java.use('android.app.ActivityManager');
        const rp = AM.getRunningAppProcesses.overload();
        rp.implementation = function () { return filter(rp.call(this), function (p) { return p.processName; }); };
        const rt = AM.getRunningTasks.overload('int');
        rt.implementation = function (max) {
          return filter(rt.call(this, max), function (t) {
            try { return t.topActivity.value ? t.topActivity.value.getPackageName() : ''; } catch (e) { return ''; }
          });
        };
      } catch (e) {}
      // ps and file scan scrub for engines that shell out.
      try {
        const Runtime = Java.use('java.lang.Runtime');
        const JFile = Java.use('java.io.File');
        const FOS = Java.use('java.io.FileOutputStream');
        const BR = Java.use('java.io.BufferedReader');
        const ISR = Java.use('java.io.InputStreamReader');
        const bad = /frida|gum-js|gumjs|linjector|unityext|libhook|gadget|ocularmigraine|golds\.script\.inj|re\.frida|ai\.venice\.goldeneyes|magisk|magisk32|magisk64|kernelsu|ksud|apatch|lsposed|zygisk|rezygisk|zygiskd|shamiko|riru|susfs|supolicy|libsupol|tricky_store|nohello|debug_ramdisk|kugel|one_root|ge_one|com\.lumi\.singularity|dev\.verlari\.relapse|uar466|ge-tr-|\.ge-|\/data\/local\/tmp|\/data\/adb|gmaps|gsmaps|gstatus|gtcp|gunix|gminfo|gmounts|gcmd|gcomm|gprops|genforce|gnew|genviron|libgemod_/i;
        const rootCmd = /(?:^|[;&|]\s*)(?:\S*\/)?(?:su|daemonsu|magisk|magiskhide|magiskd|magiskinit|magisk32|magisk64|ksud|kernelsu|resetprop|apatch|supolicy|susfs|nohello|rezygisk|zygiskd)(?:\s|$)/i;
        const rootProbe = /\b(?:which|type|command|whereis)\b[^;&|]*\b(?:su|magisk|kernelsu|ksud|apatch|susfs|supolicy|zygiskd)\b/i;
        const rootTokens = /(?:^|[\s;&|'"/])(?:\S*\/)?(?:su|daemonsu|magisk|magiskhide|magiskd|magiskinit|magisk32|magisk64|ksud|kernelsu|resetprop|apatch|supolicy|susfs|nohello|rezygisk|zygiskd)(?:[\s;&|'"]|$)/i;
        const scrub = function (text) {
          return text.split('\n').filter(function (l) { return l && !bad.test(l); }).join('\n') + '\n';
        };
        const toBytes = function (text) {
          const a = [];
          for (let i = 0; i < text.length; i++) a.push(text.charCodeAt(i) & 0xff);
          return Java.array('byte', a);
        };
        const ex = Runtime.exec.overload('java.lang.String');
        ex.implementation = function (cmd) {
          if (typeof cmd === 'string' && (rootCmd.test(cmd) || rootProbe.test(cmd) || rootTokens.test(cmd))) return Runtime.getRuntime().exec(['sh', '-c', 'exit 1']);
          if (typeof cmd !== 'string' || !/\b(ps|pidof|ls|find|which)\b/.test(cmd)) return ex.call(this, cmd);
          const p = ex.call(this, cmd);
          try {
            const r = BR.$new(ISR.$new(p.getInputStream()));
            let line, all = '';
            while ((line = r.readLine()) !== null) {
              all += line + '\n';
              // Never block forever on a streaming or huge command.
              if (all.length > 262144) { try { p.destroy(); } catch (e) {} break; }
            }
            try { r.close(); } catch (e) {}
            const tmp = JFile.createTempFile('.gps', '.tmp');
            const fo = FOS.$new(tmp);
            fo.write(toBytes(scrub(all)));
            fo.close();
            const path = tmp.getAbsolutePath();
            return Runtime.getRuntime().exec(['sh', '-c', 'cat \'' + String(path).replace(/'/g, "'\\''") + '\'; rm -f \'' + String(path).replace(/'/g, "'\\''") + '\'']);
          } catch (e) { return p; }
        };
        try {
          const exa = Runtime.exec.overload('[Ljava.lang.String;');
          exa.implementation = function (arr) {
            let s = '';
            try { for (let i = 0; i < arr.length; i++) s += String(arr[i]) + ' '; } catch (e) {}
            if (rootTokens.test(s) || rootCmd.test(s.trim()) || rootProbe.test(s)) return Runtime.getRuntime().exec(['sh', '-c', 'exit 1']);
            return exa.call(this, arr);
          };
        } catch (e) {}
        try {
          const PB = Java.use('java.lang.ProcessBuilder');
          const st = PB.start.overload();
          st.implementation = function () {
            let s = '';
            try {
              const cmds = this.command();
              for (let i = 0; i < cmds.size(); i++) s += String(cmds.get(i)) + ' ';
            } catch (e) {}
            if (rootTokens.test(s) || rootCmd.test(s.trim()) || rootProbe.test(s)) return Runtime.getRuntime().exec(['sh', '-c', 'exit 1']);
            return st.call(this);
          };
        } catch (e) {}
      } catch (e) {}
      T.java = true;
      log('java fallback hiding installed');
    } catch (e) { log('java fallback failed: ' + e); }
  }

  // ---- il2cpp anti-cheat scan
  function gexp(n) {
    try { return Module.getGlobalExportByName(n); }
    catch (e) { try { return Module.getExportByName(null, n); } catch (e2) { return null; } }
  }
  function nf(n, r, a) { const p = gexp(n); return p ? new NativeFunction(p, r, a) : null; }
  function getF() {
    const F = {
      domGet: nf('il2cpp_domain_get', 'pointer', []),
      domAsm: nf('il2cpp_domain_get_assemblies', 'pointer', ['pointer', 'pointer']),
      asmImg: nf('il2cpp_assembly_get_image', 'pointer', ['pointer']),
      imgCount: nf('il2cpp_image_get_class_count', 'uint32', ['pointer']),
      imgClass: nf('il2cpp_image_get_class', 'pointer', ['pointer', 'uint32']),
      clsName: nf('il2cpp_class_get_name', 'pointer', ['pointer']),
      kNs: nf('il2cpp_class_get_namespace', 'pointer', ['pointer']),
      meths: nf('il2cpp_class_get_methods', 'pointer', ['pointer', 'pointer']),
      mName: nf('il2cpp_method_get_name', 'pointer', ['pointer']),
      mPar: nf('il2cpp_method_get_param_count', 'uint32', ['pointer']),
      mRet: nf('il2cpp_method_get_return_type', 'pointer', ['pointer']),
      tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
      mFrom: nf('il2cpp_class_get_method_from_name', 'pointer', ['pointer', 'pointer', 'int']),
      clsFromName: nf('il2cpp_class_from_name', 'pointer', ['pointer', 'pointer', 'pointer'])
    };
    if (!F.domGet || !F.domAsm || !F.asmImg || !F.imgCount || !F.imgClass || !F.clsName || !F.meths || !F.mName) return null;
    return F;
  }
  function readC(p) {
    try { return p && !p.isNull() ? String(p.readUtf8String()) : ''; } catch (e) { return ''; }
  }
  function readI(p, off) {
    try { const len = p.add(off).readS32(); return len > 0 && len < 200 ? (p.add(off + 4).readUtf16String(len) || '') : ''; }
    catch (e) { return ''; }
  }

  const CLASS_RE = /tomahawk|anti.?cheat|anticheat|integrity|attest|tamper|root.?detect|root.?check|anti.?root|isroot|rooted|emulator|debug.?detect|frida|cheat.?detect|cheat.?guard|cheat.?prevent|hack.?detect|fair.?play|moderat(?:ion|or|ed)|verdict|ban(?:ned)?(?:check|list|manager)|anti.?ban|report.?system|report.?manager|inject.?detect|hook.?detect|security.?check|environment.?check|client.?integrity/i;
  const WANT_TRUE = /^(is)?(valid|clean|trusted|legit|genuine|ok|good|allowed|verified|unbanned|notbanned|unblocked|unflagged|undetected|unmodified|untampered|unhooked|unrooted|rootless|rootfree|unjailbroken|safe|secure|healthy|nobans?)$|^(verify|validate|checkintegrity|integrityok|pass|passed|genuine|clean|safe)$/i;
  const WANT_FALSE = /^(is)?(root(ed)?|hack(ed|ing)?|cheat(ing)?|tamper(ed|ing)?|modif(ied)?|inject(ed)?|hook(ed)?|patched?|debugg?(ed|ing|er)?|emulat(or|ed)|jailbreak(en)?|compromis(ed)?|spoof(ed)?|flag(ged)?|banned|blocked|bad|invalid|detected|sideload(ed)?|virtual|clone(d)?|frida|magisk|xposed|unlocked|bootloader|malware|exploit(ed)?)(check)?$/i;
  const CHECKISH = /detect|isroot|ishack|ischeat|tamper|integrity|verify|valid|genuine|trust|clean|attest|integrityfail|fail|ban|flag|hook|patch|root|frida|emulat|debug|inject|sideload|unlock|spoof|jailbreak|compromis|virtual|clone|malware|exploit|safe|secure|healthy|allow|pass|good|legit/i;

  function isExec(p) {
    try {
      if (!p || p.isNull()) return false;
      if (typeof Process.findRangeByAddress === 'function') {
        const r = Process.findRangeByAddress(p);
        return !!r && /x/.test(r.protection || '');
      }
      return true;
    } catch (e) { return false; }
  }

  function claim(mm) {
    try {
      const mp = mm.readPointer();
      if (!isExec(mp)) return null;
      const key = mp.toString();
      if (T.ptrSeen.has(key)) return null;
      T.ptrSeen.add(key);
      return mp;
    } catch (e) { return null; }
  }

  function hookMethod(mm, label, wantTrue, F) {
    try {
      if (T.hooks.length >= 400) return false;
      const mp = claim(mm);
      if (!mp) return false;
      Interceptor.attach(mp, {
        onLeave(retval) {
          try { retval.replace(ptr(wantTrue ? 1 : 0)); } catch (e) {}
        }
      });
      T.hooks.push(label + ' -> ' + (wantTrue ? 'true' : 'false'));
      log('hook ' + label + ' = ' + (wantTrue ? 'true' : 'false'));
      return true;
    } catch (e) { return false; }
  }

  function hookRet(mm, label, value) {
    try {
      const mp = claim(mm);
      if (!mp) return false;
      Interceptor.attach(mp, {
        onLeave(retval) {
          try { retval.replace(ptr(value)); } catch (e) {}
        }
      });
      T.hooks.push(label + ' -> ' + value);
      log('hook ' + label + ' = ' + value);
      return true;
    } catch (e) { return false; }
  }

  function replaceVoid(mm, label) {
    try {
      const mp = claim(mm);
      if (!mp) return false;
      const cb = new NativeCallback(function () {}, 'void', []);
      T.keep.push(cb);
      Interceptor.replace(mp, cb);
      T.hooks.push(label + ' -> no-op');
      log('hook ' + label + ' = no-op');
      return true;
    } catch (e) { return false; }
  }

  function hookTomCVR(mm, label) {
    try {
      const mp = claim(mm);
      if (!mp) return false;
      Interceptor.attach(mp, {
        onEnter(args) {
          this.b = args[0];
          try { this.c = args[1].toInt32(); } catch (e) { this.c = 0; }
        },
        onLeave(retval) {
          try {
            if (this.b && !this.b.isNull() && this.c > 0) this.b.writeU8(0);
          } catch (e) {}
          try { retval.replace(ptr(0)); } catch (e) {}
        }
      });
      T.hooks.push(label + ' -> 0 (reason cleared)');
      log('hook ' + label + ' = 0 (reason cleared)');
      return true;
    } catch (e) { return false; }
  }

  const TOM_RET = {
    T_CV: 0, T_FC: 0, MapNativeCVResult: 0,
    IsFailed: 0, tomahawkCoreIsFailed: 0, tomahawkCoreGetErrorCount: 0
  };

  function exactTomahawk(F, k, classLabel) {
    if (!/TomahawkGamePlugin/i.test(classLabel)) return;
    T.seenTomahawk = true;
    const it = Memory.alloc(Process.pointerSize);
    it.writePointer(ptr(0));
    for (let j = 0; j < 128; j++) {
      let mm; try { mm = F.meths(k, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      const mn = readC(F.mName(mm));
      if (!mn) continue;
      let ok = false;
      if (mn === 'T_CVR') ok = hookTomCVR(mm, classLabel + '.' + mn);
      else if (mn === 'ForceTerminate') ok = replaceVoid(mm, classLabel + '.' + mn);
      else if (Object.prototype.hasOwnProperty.call(TOM_RET, mn)) ok = hookRet(mm, classLabel + '.' + mn, TOM_RET[mn]);
      if (ok) T.exact++;
    }
  }

  const NATIVE_RET = {
    tomahawkCoreIsFailed: 0,
    tomahawkCoreGetErrorCount: 0,
    T_CV: 0,
    T_FC: 0
  };

  function findExport(name) {
    try {
      if (typeof Module.findGlobalExportByName === 'function') {
        const p = Module.findGlobalExportByName(name);
        if (p && !p.isNull()) return p;
      }
    } catch (e) {}
    try {
      const p = Module.findExportByName(null, name);
      if (p && !p.isNull()) return p;
    } catch (e) {}
    return null;
  }

  function tomahawkModulePresent() {
    try {
      const ms = Process.enumerateModules();
      for (let i = 0; i < ms.length; i++) {
        const m = ms[i];
        if (/tomahawk/i.test(String(m.name || '')) || /tomahawk/i.test(String(m.path || ''))) return true;
      }
    } catch (e) {}
    return false;
  }

  function hookTomahawkNative() {
    // Generic names such as IsFailed, T_CV and T_CVR exist in other games.
    // Only hook them when a Tomahawk class, module or core export is present.
    if (!T.seenTomahawk && !tomahawkModulePresent()) {
      let core = false;
      for (const ck of ['tomahawkCoreIsFailed', 'tomahawkCoreGetErrorCount']) {
        if (findExport(ck)) { core = true; break; }
      }
      if (!core) return;
    }
    for (const nm of Object.keys(NATIVE_RET).concat(['T_CVR'])) {
      if (T.nativeSeen.has(nm)) continue;
      const p = findExport(nm);
      if (!p) continue;
      T.nativeSeen.add(nm);
      try {
        if (nm === 'T_CVR') {
          Interceptor.attach(p, {
            onEnter(args) {
              this.b = args[0];
              try { this.c = args[1].toInt32(); } catch (e) { this.c = 0; }
            },
            onLeave(rv) {
              try {
                if (this.b && !this.b.isNull() && this.c > 0) this.b.writeU8(0);
              } catch (e) {}
              try { rv.replace(ptr(0)); } catch (e) {}
            }
          });
          T.native++;
          log('native hook T_CVR = 0 (reason cleared)');
        } else {
          const ret = NATIVE_RET[nm];
          Interceptor.attach(p, {
            onLeave(rv) { try { rv.replace(ptr(ret)); } catch (e) {} }
          });
          T.native++;
          log('native hook ' + nm + ' = ' + ret);
        }
      } catch (e) { T.nativeSeen.delete(nm); }
    }
  }

  const seenImg = new Set();
  function scan(F, images, seen) {
    let classes = 0, added = 0;
    for (let ii = 0; ii < images.length; ii++) {
      const im = images[ii];
      const imKey = im.toString();
      // Each image is walked once. New images (late loaded assemblies) are
      // picked up on a later pass without re-reading every class name.
      if (seenImg.has(imKey)) continue;
      seenImg.add(imKey);
      let n = 0;
      try { n = F.imgCount(im) >>> 0; } catch (e) { continue; }
      const lim = Math.min(n, 60000);
      for (let i = 0; i < lim; i++) {
        let k = null;
        try { k = F.imgClass(im, i); } catch (e) { continue; }
        if (!k || k.isNull()) continue;
        const key = k.toString();
        if (seen.has(key)) continue;
        seen.add(key);
        const nm = readC(F.clsName(k));
        const ns = F.kNs ? readC(F.kNs(k)) : '';
        const fullName = ns ? ns + '.' + nm : nm;
        if (/TomahawkGamePlugin/i.test(fullName)) {
          try { exactTomahawk(F, k, fullName); } catch (e) { log('exact error: ' + e); }
          classes++;
          continue;
        }
        if (!CLASS_RE.test(nm) && !CLASS_RE.test(ns)) continue;
        classes++;
        // Hook UnityEngine.Application.genuine as well.
        const it = Memory.alloc(Process.pointerSize);
        it.writePointer(ptr(0));
        for (let j = 0; j < 500; j++) {
          let mm = null;
          try { mm = F.meths(k, it); } catch (e) { break; }
          if (!mm || mm.isNull()) break;
          const mn = readC(F.mName(mm));
          if (!mn || mn === '.ctor' || mn === '.cctor') continue;
          if (!CHECKISH.test(mn) && !WANT_TRUE.test(mn) && !WANT_FALSE.test(mn)) continue;
          let ret = 0;
          try {
            const t = F.mRet ? F.mRet(mm) : null;
            if (t && !t.isNull() && F.tType) ret = F.tType(t);
          } catch (e) { ret = 0; }
          // bool is 0x02; integer, byte, short and char types are 0x03..0x0b.
          if (ret !== 0x02 && !(ret >= 0x03 && ret <= 0x0b)) continue;
          let wantTrue = false;
          if (WANT_TRUE.test(mn)) wantTrue = true;
          else if (WANT_FALSE.test(mn)) wantTrue = false;
          else if (/^(is|has|can|was|check|verify|validate|get_?is)/i.test(mn)) {
            wantTrue = /(?:valid|clean|trusted?|legit|genuine|allowed|verified|unbanned|notbanned|nobans?|unblocked|undetected|unmodified|untampered|unhooked|unrooted|rootless|rootfree|unjailbroken|safe|secure|healthy)$/i.test(mn) ||
              /^(?:is|has|can|was|check|verify|validate)?(?:ok|good|pass|passed|verify)$/i.test(mn);
          } else continue;
          // A method that asks "is root detected" must answer false; one that
          // asks "is the app valid" must answer true.
          if (hookMethod(mm, nm + '.' + mn, wantTrue, F)) added++;
        }
      }
    }
    if (classes) {
      T.classes += classes;
      log('scanned ' + classes + ' anti-cheat classes in ' + images.length + ' images, hooks=' + T.hooks.length);
    }
    return added;
  }

  function genuine(F, images) {
    if (T.genuineDone) return;
    try {
      let cor = null;
      const nsP = Memory.allocUtf8String('UnityEngine');
      const nmP = Memory.allocUtf8String('Application');
      for (let i = 0; i < images.length && !cor; i++) {
        const c = F.clsFromName(images[i], nsP, nmP);
        if (c && !c.isNull()) cor = c;
      }
      if (!cor) return;
      const g = F.mFrom ? F.mFrom(cor, Memory.allocUtf8String('get_genuine'), 0) : null;
      const ga = F.mFrom ? F.mFrom(cor, Memory.allocUtf8String('get_genuineCheckAvailable'), 0) : null;
      const hookOne = function (mm, label) {
        try {
          if (!mm || mm.isNull()) return false;
          const mp = mm.readPointer();
          if (!isExec(mp) || T.ptrSeen.has(mp.toString())) return false;
          T.ptrSeen.add(mp.toString());
          Interceptor.attach(mp, { onLeave(retval) { try { retval.replace(ptr(1)); } catch (e) {} } });
          log(label + ' forced true');
          return true;
        } catch (e) { return false; }
      };
      let ok = hookOne(g, 'Application.genuine');
      if (hookOne(ga, 'Application.genuineCheckAvailable')) ok = true;
      if (ok) T.genuineDone = true;
    } catch (e) {}
  }

  const seen = new Set();
  let tries = 0, lastHookTry = 0;
  function step() {
    if (!T.on) return;
    tries++;
    let F = null;
    try { F = getF(); } catch (e) { F = null; }
    if (!F) {
      if (tries < 120) setTimeout(step, 1500);
      else log('il2cpp never appeared, java hiding only');
      return;
    }
    let images = [];
    try {
      const dom = F.domGet();
      if (dom && !dom.isNull()) {
        const n = Memory.alloc(8);
        const arr = F.domAsm(dom, n);
        const len = n.readU32();
        for (let i = 0; i < len && i < 512; i++) {
          const a = arr.add(i * Process.pointerSize).readPointer();
          if (a.isNull()) continue;
          const im = F.asmImg(a);
          if (im && !im.isNull()) images.push(im);
        }
      }
    } catch (e) {}
    if (images.length > 0) {
      genuine(F, images);
      if (Date.now() - lastHookTry > 1200) {
        lastHookTry = Date.now();
        try { scan(F, images, seen); } catch (e) { log('scan error: ' + e); }
      }
    }
    if (images.length === 0 && tries >= 160) {
      if (!T.noImgLogged) { T.noImgLogged = true; log('no il2cpp assemblies found, stopping'); }
      return;
    }
    try { hookTomahawkNative(); } catch (e) { if (T.seenTomahawk) log('native error: ' + e); }
    // Keep watching: anti-cheat assemblies can load late or on join.
    if (tries < 80 || (images.length === 0 && tries < 160)) {
      setTimeout(step, 2000);
    } else {
      if (!T.doneLogged) {
        T.doneLogged = true;
        log('watching, ' + T.hooks.length + ' hooks on ' + T.classes + ' classes, exact=' + T.exact + ', native=' + T.native);
      }
      setTimeout(step, 5000);
    }
  }

  if (typeof Java !== 'undefined' && Java.available) {
    try { if (typeof Java.perform === 'function') Java.perform(javaFallback); else javaFallback(); }
    catch (e) { try { javaFallback(); } catch (e2) {} }
  }
  setTimeout(step, 1200);
})();
