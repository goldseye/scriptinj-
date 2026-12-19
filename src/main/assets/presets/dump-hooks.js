// Dumps gameplay hooks from the running Unity IL2CPP game.
// Copies the dump to the headset clipboard, writes hooks-dump.txt to the game's
// files folder, and saves a copy to Download. Falls back to send() lines.
(function () {
  'use strict';
  const MAX_CLASSES = 1500, MAX_CHARS = 2000000;
  const DUMP_NOISE_NS = /^(UnityEngine|Unity|System|mscorlib|Mono|Microsoft|Windows|Photon|Fusion|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|DOTween|Newtonsoft|Il2Cpp|Interop|Firebase|Google|PlayFab|Pico|OpenXR|Mirror|FishNet|Steamworks|Cinemachine|Spatial|Nakama|BepInEx|MelonLoader|JetBrains|Sirenix|DG|Cysharp|UniTask|Audio|Render|UI|MessagePack|YamlDotNet|BouncyCastle|ICSharpCode|Sentry|LiteDB|SQLite|CsvHelper|GLTF|MagicLeap|Huawei|Vive|Valve|Purchasing|Localization|Addressables|Burst|Collections|Mathematics|Rendering|ShaderGraph|VisualScripting|Timeline|Tilemap|Video|Analytics|InputSystem|Accessibility)/i;
  const DUMP_GP_CLASS = /coin|money|cash|currency|wallet|balance|bolt|shop|store|price|cost|buy|purchase|reward|earn|grant|owner|moderator|modmenu|room|party|player|ape|monster|avatar|network|rpc|remote|save|profile|progress|level|rank|score|item|inventory|skin|spawn|door|ban|kick|anticheat|integrity|devtool|unlock|upgrade|trade|gift|bonus|gem|gold|token|credit|economy|quest|data|stats/i;
  const DUMP_CORE = /coin|money|currency|wallet|shop|store|grant|owner|modmenu|room|party|network|rpc|save|profile|devtool|anticheat|ban|door/i;

  let F = null;
  let tries = 0;
  const timer = setInterval(waitBoot, 500);

  function exp(n) {
    try { return Module.getGlobalExportByName(n); }
    catch (e) { try { return Module.getExportByName(null, n); } catch (e2) { return null; } }
  }
  function nf(n, r, a) {
    const p = exp(n);
    return p ? new NativeFunction(p, r, a) : null;
  }
  function resolveF() {
    const out = {
      domGet: nf('il2cpp_domain_get', 'pointer', []),
      domAsm: nf('il2cpp_domain_get_assemblies', 'pointer', ['pointer', 'pointer']),
      asmImg: nf('il2cpp_assembly_get_image', 'pointer', ['pointer']),
      imgCount: nf('il2cpp_image_get_class_count', 'uint32', ['pointer']),
      imgClass: nf('il2cpp_image_get_class', 'pointer', ['pointer', 'uint32']),
      kName: nf('il2cpp_class_get_name', 'pointer', ['pointer']),
      kNs: nf('il2cpp_class_get_namespace', 'pointer', ['pointer']),
      meths: nf('il2cpp_class_get_methods', 'pointer', ['pointer', 'pointer']),
      mName: nf('il2cpp_method_get_name', 'pointer', ['pointer']),
      mPar: nf('il2cpp_method_get_param_count', 'uint32', ['pointer']),
      mParam: nf('il2cpp_method_get_param', 'pointer', ['pointer', 'uint32']),
      mFlags: nf('il2cpp_method_get_flags', 'uint32', ['pointer', 'pointer']),
      tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
      flds: nf('il2cpp_class_get_fields', 'pointer', ['pointer', 'pointer']),
      fName: nf('il2cpp_field_get_name', 'pointer', ['pointer']),
      fType: nf('il2cpp_field_get_type', 'pointer', ['pointer']),
      tName: nf('il2cpp_type_get_name', 'pointer', ['pointer']),
      threadAttach: nf('il2cpp_thread_attach', 'pointer', ['pointer'])
    };
    if (!out.domGet || !out.domAsm || !out.asmImg || !out.imgCount || !out.imgClass ||
        !out.kName || !out.meths || !out.mName || !out.mPar) return null;
    return out;
  }

  function waitBoot() {
    tries++;
    try {
      if (!F) F = resolveF();
      let ready = false;
      if (F) {
        const dom = F.domGet();
        if (dom && !dom.isNull()) {
          const n = Memory.alloc(8);
          F.domAsm(dom, n);
          ready = n.readU32() > 0;
          if (ready && F.threadAttach) { try { F.threadAttach(dom); } catch (e) {} }
        }
      }
      if (ready) {
        clearInterval(timer);
        setTimeout(function () { runDump(0); }, 3000);
        return;
      }
      if (tries > 240) {
        clearInterval(timer);
        try { send('[hooks] il2cpp not ready, dump stopped'); } catch (e) {}
      }
    } catch (e) {
      if (tries > 240) clearInterval(timer);
    }
  }

  const SSTR = new Map();
  function cstr(s) {
    let p = SSTR.get(s);
    if (!p) {
      if (SSTR.size > 2048) SSTR.clear();
      p = Memory.allocUtf8String(String(s));
      SSTR.set(s, p);
    }
    return p;
  }
  function loadImages() {
    const out = [];
    try {
      const dom = F.domGet();
      if (!dom || dom.isNull()) return out;
      const n = Memory.alloc(8);
      const arr = F.domAsm(dom, n);
      const len = n.readU32();
      for (let i = 0; i < len && i < 512; i++) {
        const a = arr.add(i * Process.pointerSize).readPointer();
        if (!a || a.isNull()) continue;
        const im = F.asmImg(a);
        if (im && !im.isNull()) out.push(im);
      }
    } catch (e) {}
    return out;
  }
  function fieldTypeName(f) {
    try {
      if (!F.fType || !F.tName) return '?';
      const t = F.fType(f);
      if (!t || t.isNull()) return '?';
      const sp = F.tName(t);
      if (!sp || sp.isNull()) return '?';
      return sp.readUtf8String() || '?';
    } catch (e) { return '?'; }
  }
  function classOk(name, ns) {
    if (!name || name.length > 96) return false;
    if (/[<>`@$]/.test(name)) return false;
    if (/^(U3D|.*Delegate$|.*EventArgs$|.*Exception$|.*Attribute$|.*Comparer$|.*Builder$|.*Factory$|.*Pool$)/.test(name)) return false;
    if (ns && DUMP_NOISE_NS.test(ns)) return false;
    return true;
  }
  function collectClasses(imgs) {
    const out = [], seen = new Set();
    let total = 0;
    for (let ii = 0; ii < imgs.length; ii++) {
      let n = 0;
      try { n = F.imgCount(imgs[ii]) >>> 0; } catch (e) { n = 0; }
      const lim = Math.min(n, 30000);
      for (let i = 0; i < lim && total < 120000; i++) {
        total++;
        let k = null;
        try { k = F.imgClass(imgs[ii], i); } catch (e) { continue; }
        if (!k || k.isNull()) continue;
        let nm = '';
        try { const np = F.kName(k); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
        let ns = '';
        try { const sp = F.kNs ? F.kNs(k) : null; if (sp && !sp.isNull()) ns = sp.readUtf8String() || ''; } catch (e) { ns = ''; }
        if (!classOk(nm, ns)) continue;
        const key = k.toString();
        if (seen.has(key)) continue;
        seen.add(key);
        let sc = 0;
        if (!ns) sc += 2;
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
    let st = '';
    try {
      if (F.mFlags) {
        const fp = Memory.alloc(4); fp.writeU32(0);
        if (((F.mFlags(mm, fp) >>> 0) & 0x10) !== 0) st = '*';
      }
    } catch (e) {}
    return st + nm + '/' + argc + sig;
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
        if (out.f.length < mf) out.f.push(nm + ':' + fieldTypeName(f));
        else out.fMore++;
      }
    }
    return out;
  }
  function gamePkg() {
    try {
      if (typeof GE_PKG === 'string' && GE_PKG) return GE_PKG;
    } catch (e) {}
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
          cm.setPrimaryClip(CD.newPlainText('hooks', JStr.$new(clip)));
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
      const lim = maxChunks || 60;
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
  function buildDump(imgs, list) {
    const lines = [];
    lines.push('GE HOOK DUMP v1');
    lines.push('pkg=' + (gamePkg() || '?') + ' images=' + imgs.length + ' game_classes=' + list.length);
    lines.push('# [hook] class ns=... fields=Name:Type,... methods=[*]Name/argc[:types] (B bool,I int,J long,F float,D double,C char,S string,O other; * static; + more params)');
    let shown = 0, chars = 0, cut = false;
    for (let i = 0; i < list.length && shown < MAX_CLASSES; i++) {
      const c = list[i];
      const mem = classMembers(c.k, 260, 160);
      if (!mem.m.length && !mem.f.length) continue;
      const fs = mem.f.length ? mem.f.join(',') + (mem.fMore ? ',+' + mem.fMore : '') : '-';
      const ms = mem.m.length ? mem.m.join(',') + (mem.mMore ? ',+' + mem.mMore : '') : '-';
      const line = '[hook] ' + c.name + ' ns=' + (c.ns || '-') + ' fields=' + fs + ' methods=' + ms;
      if (chars + line.length + 1 > MAX_CHARS) { cut = true; break; }
      lines.push(line); chars += line.length + 1; shown++;
    }
    if (cut || list.length > shown) lines.push('# truncated: shown ' + shown + ' of ' + list.length + ' classes');
    return { text: lines.join('\n'), scanned: list.length, shown: shown, images: imgs.length };
  }
  function runDump(attempt) {
    try {
      const imgs = loadImages();
      const list = collectClasses(imgs);
      if ((!list.length && attempt < 8) || (list.length < 50 && attempt < 5)) {
        setTimeout(function () { runDump(attempt + 1); }, 2000);
        return;
      }
      if (!list.length) {
        send('[hooks] no gameplay classes found');
        return;
      }
      const built = buildDump(imgs, list);
      const del = deliverText(built.text, 'hooks-dump.txt');
      if (!del.copied && !del.path && !del.dl) sendChunks('[hooks:dump]', built.text, 60);
      send('[hooks] classes=' + built.shown + '/' + built.scanned + ' images=' + imgs.length +
        ' copied=' + (del.copied ? 1 : 0) + ' file=' + (del.path || '-') + ' download=' + (del.dl || '-'));
    } catch (e) {
      try { send('[hooks] dump failed ' + e); } catch (e2) {}
      if (attempt < 3) setTimeout(function () { runDump(attempt + 1); }, 2000);
    }
  }
})();
