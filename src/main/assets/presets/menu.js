// floating overlay that calls il2cpp methods directly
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

function exp(n) { try { return Module.getGlobalExportByName(n); } catch (e) { return null; } }

let tries = 0;
const timer = setInterval(() => {
  tries++;
  try {
    const d = exp('il2cpp_domain_get');
    if (!d) { if (tries > 120) clearInterval(timer); return; }
    const dom = new NativeFunction(d, 'pointer', []);
    if (dom().isNull()) { if (tries > 120) clearInterval(timer); return; }
    clearInterval(timer);
    boot();
  } catch (e) { if (tries > 120) clearInterval(timer); }
}, 500);

const GE = {};
let clickSeq = 0;
let runSeq = 0;

function boot() {
  try {
    const E = n => {
      const p = exp(n);
      if (!p) throw new Error('missing export ' + n);
      return p;
    };
    const ps = Process.pointerSize;

    GE.dom = new NativeFunction(E('il2cpp_domain_get'), 'pointer', []);
    GE.attach = new NativeFunction(E('il2cpp_thread_attach'), 'pointer', ['pointer']);
    GE.asms = new NativeFunction(E('il2cpp_domain_get_assemblies'), 'pointer', ['pointer', 'pointer']);
    GE.asmImg = new NativeFunction(E('il2cpp_assembly_get_image'), 'pointer', ['pointer']);
    GE.fromName = new NativeFunction(E('il2cpp_class_from_name'), 'pointer', ['pointer', 'pointer', 'pointer']);
    GE.getMethod = new NativeFunction(E('il2cpp_class_get_method_from_name'), 'pointer', ['pointer', 'pointer', 'int']);
    GE.invoke = new NativeFunction(E('il2cpp_runtime_invoke'), 'pointer', ['pointer', 'pointer', 'pointer', 'pointer']);
    GE.newStr = new NativeFunction(E('il2cpp_string_new'), 'pointer', ['pointer']);
    GE.className = new NativeFunction(E('il2cpp_class_get_name'), 'pointer', ['pointer']);

    const d = GE.dom();
    if (d.isNull()) throw new Error('il2cpp not up yet');
    GE.attach(d);

    const cnt = Memory.alloc(ps);
    cnt.writeULong(0);
    GE.arr = GE.asms(d, cnt);
    GE.count = cnt.readULong().toNumber();

    GE.findClass = function (ns, name) {
      const nsP = Memory.allocUtf8String(ns);
      const nP = Memory.allocUtf8String(name);
      for (let i = 0; i < GE.count; i++) {
        const img = GE.asmImg(GE.arr.add(i * ps).readPointer());
        if (img.isNull()) continue;
        const k = GE.fromName(img, nsP, nP);
        if (!k.isNull()) return k;
      }
      return NULL;
    };

    GE.instanceOf = function (k) {
      const names = ['get_Instance', 'get_instance', 'get_LocalPlayer', 'get_Local', 'get_Player'];
      for (const n of names) {
        try {
          const m = GE.getMethod(k, Memory.allocUtf8String(n), 0);
          if (m.isNull()) continue;
          const exc = Memory.alloc(ps);
          const r = GE.invoke(m, NULL, NULL, exc);
          if (!r.isNull() && exc.readPointer().isNull()) return r;
        } catch (e) {}
      }
      return NULL;
    };

    GE.call = function (ns, cls, meth, args) {
      const k = GE.findClass(ns, cls);
      if (k.isNull()) return 'no class ' + cls;
      const m = GE.getMethod(k, Memory.allocUtf8String(meth), args.length);
      if (m.isNull()) return 'no method ' + meth;

      const params = Memory.alloc(ps * Math.max(args.length, 1));
      const hold = [];
      for (let i = 0; i < args.length; i++) {
        const a = args[i];
        const slot = Memory.alloc(8);
        slot.writeU64(0);
        if (typeof a === 'number') {
          if (Number.isInteger(a)) slot.writeInt(a);
          else slot.writeFloat(a);
        } else if (a && typeof a === 'object' && typeof a.f === 'number') {
          // Float argument, even when the value is a whole number such as 1.0.
          slot.writeFloat(a.f);
        } else {
          slot.writePointer(GE.newStr(Memory.allocUtf8String(String(a))));
        }
        hold.push(slot);
        params.add(i * ps).writePointer(slot);
      }

      GE.attach(GE.dom());
      const exc = Memory.alloc(ps);
      GE.invoke(m, GE.instanceOf(k), args.length ? params : NULL, exc);
      const e = exc.readPointer();
      if (!e.isNull()) return 'threw';
      return 'ok';
    };

    GE.dump = function () {
      if (GE._dumpArmed) { send('[menu] dump already armed'); return; }
      GE._dumpArmed = true;
      const interesting = /player|cheat|network|room|score|ban|auth|session|shop|item|coin/i;
      const seen = new Set();
      Interceptor.attach(exp('il2cpp_class_from_name'), {
        onLeave(r) {
          if (r.isNull()) return;
          try {
            const s = GE.className(r).readUtf8String();
            if (s && !seen.has(s) && interesting.test(s)) { seen.add(s); send('[class] ' + s); }
          } catch (e) {}
        }
      });
      send('[menu] dump armed');
    };

    send('[menu] il2cpp ready');
    hookActivity();
  } catch (e) {
    send('[menu] boot failed ' + e);
  }
}

function hookActivity() {
  Java.perform(() => {
    const Act = Java.use('android.app.Activity');
    const built = new Set();
    Act.onResume.implementation = function () {
      this.onResume();
      let key = '';
      try { key = this.getClass().getName() + '#' + this.hashCode(); } catch (e) { key = 'a'; }
      if (built.has(key)) return;
      built.add(key);
      const act = this;
      Java.scheduleOnMainThread(() => {
        try { ui(act); } catch (e) { send('[menu] ui ' + e); }
      });
    };
    send('[menu] waiting for a resume, open a menu');
  });
}

function ui(act) {
  const V = Java.use('android.widget.LinearLayout');
  const B = Java.use('android.widget.Button');
  const T = Java.use('android.widget.TextView');
  const LP = Java.use('android.view.ViewGroup$LayoutParams');
  const G = Java.use('android.graphics.Color');
  const CL = Java.use('android.view.View$OnClickListener');

  function clickListener(fn) {
    const C = Java.registerClass({
      name: 'ai.venice.goldeneyes.GeClick' + (++clickSeq) + '_' + Date.now().toString(36),
      implements: [CL],
      methods: {
        onClick() {
          try { fn(); } catch (e) { send('[menu] click ' + e); }
        }
      }
    });
    return C.$new();
  }

  let pendingRun = null, runObj = null;
  function runnable(fn) {
    pendingRun = fn;
    if (!runObj) {
      const R = Java.use('java.lang.Runnable');
      const C = Java.registerClass({
        name: 'ai.venice.goldeneyes.GeRun_' + (++runSeq) + '_' + Date.now().toString(36),
        implements: [R],
        methods: {
          run() {
            try { if (pendingRun) pendingRun(); } catch (e) { send('[menu] run ' + e); }
          }
        }
      });
      runObj = C.$new();
    }
    return runObj;
  }

  const box = V.$new(act);
  box.setOrientation(1);
  box.setBackgroundColor(G.parseColor('#E6141414'));
  box.setPadding(24, 24, 24, 24);
  box.setX(60);
  box.setY(160);

  const tab = T.$new(act);
  tab.setText('GE');
  tab.setTextColor(G.parseColor('#FFD4AF37'));
  tab.setBackgroundColor(G.parseColor('#E6141414'));
  tab.setPadding(22, 12, 22, 12);
  tab.setTextSize(13);
  tab.setX(60);
  tab.setY(160);
  tab.setVisibility(4);

  let open = false;

  function fadeIn(view, dur) {
    try {
      view.animate().cancel();
      view.setAlpha(0);
      view.setTranslationY(26);
      const a = view.animate().alpha(1).translationY(0);
      a.setDuration(dur);
      a.start();
    } catch (e) {
      try { view.setAlpha(1); } catch (e2) {}
      try { view.setTranslationY(0); } catch (e2) {}
    }
  }

  function showTab() {
    try { tab.setVisibility(0); } catch (e) {}
    fadeIn(tab, 160);
  }

  function showBox() {
    if (open) return;
    open = true;
    try { tab.setVisibility(4); } catch (e) {}
    try { box.setVisibility(0); } catch (e) {}
    fadeIn(box, 190);
  }

  function hideBox() {
    if (!open) return;
    open = false;
    let started = false;
    try {
      box.animate().cancel();
      const a = box.animate().alpha(0).translationY(26);
      a.setDuration(150);
      a.start();
      started = true;
    } catch (e) {
      started = false;
    }
    const finish = () => {
      try {
        if (open) return;
        box.setVisibility(4);
        showTab();
      } catch (e) {
        send('[menu] hide ' + e);
      }
    };
    if (!started) {
      finish();
      return;
    }
    try {
      box.postDelayed(runnable(finish), 170);
    } catch (e) {
      finish();
    }
  }

  tab.setOnClickListener(clickListener(() => showBox()));

  const title = T.$new(act);
  title.setText('GOLDENEYE');
  title.setTextColor(G.parseColor('#FFD4AF37'));
  title.setTextSize(15);
  box.addView(title);

  function btn(label, fn) {
    const b = B.$new(act);
    b.setText(label);
    b.setTextColor(G.parseColor('#FFD4AF37'));
    b.setBackgroundColor(G.parseColor('#FF242424'));
    b.setOnClickListener(clickListener(() => {
      try {
        const r = fn();
        if (r) send('[menu] ' + label + ': ' + r);
      } catch (e) { send('[menu] ' + label + ' ' + e); }
    }));
    box.addView(b);
  }

  btn('dump hooks', () => { GE.dump(); return 'armed'; });
  btn('2x speed', () => GE.call('UnityEngine', 'Time', 'set_timeScale', [{ f: 2 }]));
  btn('normal speed', () => GE.call('UnityEngine', 'Time', 'set_timeScale', [{ f: 1 }]));
  btn('long arms', () => GE.call('', 'PlayerArms', 'set_armLength', [{ f: 1.8 }]));
  btn('own cosmetics', () => GE.call('', 'Cosmetics', 'UnlockAll', []));
  btn('own items', () => GE.call('', 'Inventory', 'UnlockAll', []));
  btn('own blocks', () => GE.call('', 'Blocks', 'UnlockAll', []));
  btn('mod powers', () => GE.call('', 'Player', 'set_IsModerator', [1]));
  btn('dev powers', () => GE.call('', 'Player', 'set_IsDeveloper', [1]));
  btn('spawn present', () => GE.call('', 'Spawner', 'SpawnPresent', []));

  const close = B.$new(act);
  close.setText('hide');
  close.setTextColor(G.parseColor('#FF8A8A8A'));
  close.setOnClickListener(clickListener(() => hideBox()));
  box.addView(close);

  act.addContentView(tab, LP.$new(-2, -2));
  act.addContentView(box, LP.$new(-2, -2));
  showBox();
  send('[menu] ready');
}
