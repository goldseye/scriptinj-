// Tomahawk anti-cheat bypass.
//
// Works with the guard: the guard hides Goldeneyes, Ocular Migraine, Frida,
// root files and props from the game. On top of that this script hooks the
// TomahawkGamePlugin and TomahawkCore checks confirmed by Yeeps 2.33.4
// metadata (T_CV, T_CVR, T_FC, IsFailed, ForceTerminate,
// tomahawkCoreIsFailed, tomahawkCoreGetErrorCount, ...), then walks all
// loaded anti-cheat il2cpp classes and forces their detection checks to
// answer "clean". If no guard is active it also installs Java hiding for
// package, process and task lists.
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
    if (globalThis.__geGuardActive) { log('guard active, java hiding already on'); return; }
    try {
      const HIDE = /^(golds\.script\.inj|ai\.venice\.goldeneyes|.*ocularmigraine.*|re\.frida.*|.*frida.*|com\.petermg\..*)$/i;
      const hide = function (n) { try { return HIDE.test(String(n)); } catch (e) { return false; } };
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
        const bad = /frida|gum-js|gumjs|linjector|unityext|libhook|gadget|ocularmigraine|golds\.script\.inj|re\.frida|magisk|kernelsu|libgemod_/i;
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
          if (typeof cmd !== 'string' || !/\b(ps|top|pidof|ls|find|which)\b/.test(cmd)) return ex.call(this, cmd);
          const p = ex.call(this, cmd);
          try {
            const r = BR.$new(ISR.$new(p.getInputStream()));
            let line, all = '';
            while ((line = r.readLine()) !== null) all += line + '\n';
            r.close();
            const tmp = JFile.createTempFile('.gps', '.tmp');
            const fo = FOS.$new(tmp);
            fo.write(toBytes(scrub(all)));
            fo.close();
            const path = tmp.getAbsolutePath();
            return Runtime.getRuntime().exec(['sh', '-c', 'cat \'' + String(path).replace(/'/g, "'\\''") + '\'; rm -f \'' + String(path).replace(/'/g, "'\\''") + '\'']);
          } catch (e) { return p; }
        };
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
    if (!F.domGet || !F.domAsm || !F.imgCount || !F.imgClass || !F.clsName || !F.meths || !F.mName) return null;
    return F;
  }
  function readC(p) {
    try { return p && !p.isNull() ? String(p.readUtf8String()) : ''; } catch (e) { return ''; }
  }
  function readI(p, off) {
    try { const len = p.add(off).readS32(); return len > 0 && len < 200 ? (p.add(off + 4).readUtf16String(len) || '') : ''; }
    catch (e) { return ''; }
  }

  const CLASS_RE = /tomahawk|anti.?cheat|anticheat|integrity|attest|tamper|root.?detect|security.?check|cheat.?detect/i;
  const WANT_TRUE = /^(isvalid|isclean|istrusted|islegit|isgenuine|isok|isgood|isallowed|isverified|verify|validate|checkintegrity|integrityok|pass|passed|genuine)$/i;
  const WANT_FALSE = /^(is)?(root(ed)?|hack(ed|ing)?|cheat(ing)?|tamper(ed|ing)?|modif(ied)?|inject(ed)?|hook(ed)?|debugg?(ed|ing|er)?|emulat(or|ed)|jailbreak(en)?|compromis(ed)?|spoof(ed)?|flag(ged)?|banned|blocked|bad|invalid|detected)(check)?$/i;
  const CHECKISH = /detect|isroot|ishack|ischeat|tamper|integrity|verify|valid|genuine|trust|clean|attest|integrityfail|fail|ban|flag/i;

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
      if (T.hooks.length >= 200) return false;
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

  function hookTomahawkNative() {
    if (!T.seenTomahawk) return;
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
      const lim = Math.min(n, 40000);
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
        for (let j = 0; j < 300; j++) {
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
          // bool is 0x02 and int is 0x08 in Il2CppTypeEnum.
          if (ret !== 0x02 && ret !== 0x08) continue;
          let wantTrue = false;
          if (WANT_TRUE.test(mn)) wantTrue = true;
          else if (WANT_FALSE.test(mn)) wantTrue = false;
          else if (/^(is|has|can|was|check|verify|validate|get_?is)/i.test(mn)) wantTrue = /valid|clean|trust|legit|genuine|ok|good|allow|pass|verify/i.test(mn);
          else continue;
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
      let ok = false;
      if (g && !g.isNull()) {
        const mp = g.readPointer();
        if (isExec(mp)) {
          Interceptor.attach(mp, { onLeave(retval) { try { retval.replace(ptr(1)); } catch (e) {} } });
          ok = true;
        }
      }
      if (ok) { T.genuineDone = true; log('Application.genuine forced true'); }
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
        for (let i = 0; i < len && i < 256; i++) {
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
    if (T.seenTomahawk) {
      try { hookTomahawkNative(); } catch (e) { log('native error: ' + e); }
    }
    // Keep watching for a while: anti-cheat assemblies can load late or on join.
    if (tries < 80 || images.length === 0) setTimeout(step, 2000);
    else log('done, ' + T.hooks.length + ' hooks on ' + T.classes + ' classes, exact=' + T.exact + ', native=' + T.native);
  }

  if (typeof Java !== 'undefined' && Java.available) {
    try { if (typeof Java.perform === 'function') Java.perform(javaFallback); else javaFallback(); }
    catch (e) { try { javaFallback(); } catch (e2) {} }
  }
  setTimeout(step, 1200);
})();
