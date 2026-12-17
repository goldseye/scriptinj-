package ai.venice.goldeneyes

import android.content.Context

private const val PLAY = "com.android.vending"
private val JAVA_USE = Regex("\\bJava\\s*\\.")

// Frida 17 removed the built in Java bridge. Scripts that use Java need the
// bundled bridge first, or Java.use throws before the script starts.
fun withJavaBridge(ctx: Context, script: String): String {
    if (!JAVA_USE.containsMatchIn(script)) return script
    if (script.contains("// ge-java-bridge")) return script
    val bridge = runCatching {
        ctx.assets.open("ge-java-bridge.js").use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrNull() ?: return script
    return "// ge-java-bridge\nif (typeof Java === 'undefined') {\n$bridge\n}\n" + script
}

// ------------------------------------------------------------------ guard
fun guardScript(pkg: String, cert: ByteArray, delay: Int, stealth: Int = 1, fullJava: Boolean = true): String {
    val hex = cert.joinToString("") { "%02x".format(it) }
    val level = stealth.coerceIn(0, 2)
    return """
// GoldenEyes guard - generated, do not edit
const GE_PKG = "$pkg";
const GE_HEX = "$hex";
const GE_DELAY = $delay;
const GE_LEVEL = $level;
const GE_JAVA = $fullJava;
const GE_PLAY = "$PLAY";
const GE_DOLLAR = String.fromCharCode(36);
const GE_NOISE = /frida|gum-js|gumjs|linjector|unityext|gadget|libhook|re\.frida|\.gmaps|\.gstatus|\.gtcp|\.gunix|ge-upload|ge-part|ge-next|ge-run|\/data\/local\/tmp|\/data\/adb|magisk|kernelsu|\.fs\b|\.fi\b/i;
const GE_THREAD_NOISE = /frida|gum|linjector|gadget|gmain|pool-frida|gdbus|unityext|libhook/i;
const GE_HIDE_PATH = /frida|gum-js|gumjs|linjector|unityext|libhook|gadget|ge-upload-|ge-part-|ge-next-|ge-run-|\.gmaps|\.gstatus|\.gtcp6?|\.gunix|\.gminfo|\.gmounts|\.gps|(?:^|\/)(?:\.fs|\.fi|\.s\.js|\.fi\.log|\.gm|\.sp\.js|\.sp\.log|re\.frida(?:\.server)?)(?:\/|\b)|(?:^|\/)(?:system|vendor)\/(?:x?bin|sbin)\/(?:su|daemonsu|busybox)(?:\/|\b)|(?:^|\/)sbin\/su(?:\/|\b)|(?:^|\/)su\/bin\/su(?:\/|\b)|(?:^|\/)system\/app\/Superuser\.apk(?:\/|\b)|(?:^|\/)data\/adb(?:\/|\b)|(?:^|\/)data\/local\/tmp(?:\/|\b)|(?:^|\/)dev\/\.?magisk(?:\/|\b)/i;
const GE_ROOT_PKGS = [
  'com.topjohnwu.magisk', 'io.github.huskydg.magisk', 'io.github.vvb2060.magisk',
  'com.noshufou.android.su', 'com.noshufou.android.su.elite', 'eu.chainfire.supersu',
  'com.koushikdutta.superuser', 'com.thirdparty.superuser', 'com.yellowes.su',
  'com.kingroot.kinguser', 'com.kingo.root', 'com.smedialink.oneclickroot',
  'com.zhiqupk.root.global', 'com.alephzain.framaroot', 'com.ramdroid.appquarantine',
  'com.ramdroid.appquarantinepro', 'com.devadvance.rootcloak', 'com.devadvance.rootcloakplus',
  'com.formyhm.hideroot', 'com.formyhm.hiderootPremium', 'de.robv.android.xposed.installer',
  'com.saurik.substrate', 'me.weishu.kernelsu', 'com.rifsxd.ksunext', 'com.dergoogler.mmrl'
];
const GE_PROPS = {
  'ro.debuggable': '0',
  'ro.secure': '1',
  'ro.build.tags': 'release-keys',
  'ro.build.type': 'user',
  'ro.boot.verifiedbootstate': 'green',
  'ro.boot.flash.locked': '1',
  'ro.boot.vbmeta.device_state': 'locked',
  'ro.boot.veritymode': 'enforcing',
  'ro.boot.warranty_bit': '0',
  'ro.warranty_bit': '0',
  'ro.boot.dm_verity': '1',
  'sys.oem_unlock_allowed': '0',
  'ro.adb.secure': '1',
  'service.adb.root': '0'
};
let geGfxName = null;
let geSelfFn = null;
let geSetNameFn = null;
let geMissingPtr = null;
let geBaseDir = null;
let geMapsTmp = null;
let geStatusTmp = null;
let geTcpTmp = null;
let geTcp6Tmp = null;
let geUnixTmp = null;
let geMountInfoTmp = null;
let geMountsTmp = null;
let geMapsPtr = null;
let geStatusPtr = null;
let geTcpPtr = null;
let geTcp6Ptr = null;
let geUnixPtr = null;
let geMountInfoPtr = null;
let geMountsPtr = null;
let geInternalTid = -1;

globalThis.__geGuardActive = true;

function geExport(name) {
  try { const p = Module.getGlobalExportByName(name); if (p) return p; } catch (e) {}
  try { const p = Module.findGlobalExportByName(name); if (p && !p.isNull()) return p; } catch (e) {}
  try { const p = Module.getExportByName(null, name); if (p && !p.isNull()) return p; } catch (e) {}
  return null;
}

function geBytes(h) {
  const n = h.length / 2, a = [];
  for (let i = 0; i < n; i++) {
    let v = parseInt(h.substr(i * 2, 2), 16);
    if (v > 127) v -= 256;
    a.push(v);
  }
  return Java.array('byte', a);
}

function geSame(a, b) {
  if (!a || !b || a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

function geReset() {
  try { Interceptor.detachAll(); } catch (e) {}
  const t = globalThis.__geTimers || [];
  for (const x of t) { try { clearTimeout(x); clearInterval(x); } catch (e) {} }
  globalThis.__geTimers = [];
}

geReset();

if (!globalThis.__geTimerWrapped) {
  const st = globalThis.setTimeout;
  const si = globalThis.setInterval;
  const track = function (id) {
    try { if (globalThis.__geTimers) globalThis.__geTimers.push(id); } catch (e) {}
    return id;
  };
  const rest = function (args) { return Array.prototype.slice.call(args, 2); };
  // Frida 17 makes setTimeout and setInterval read-only. Wrapping is only
  // a cleanup aid, so skip it quietly when the runtime refuses.
  try {
    globalThis.setTimeout = function (fn, ms) {
      const more = rest(arguments);
      if (typeof fn === 'string') return track(st.apply(globalThis, [fn, ms].concat(more)));
      return track(st.apply(globalThis, [function () { try { fn.apply(null, more); } catch (e) {} }, ms]));
    };
    globalThis.setInterval = function (fn, ms) {
      return track(si.apply(globalThis, [fn, ms].concat(rest(arguments))));
    };
    globalThis.__geTimerWrapped = true;
  } catch (e) {}
}

function geBase() {
  if (geBaseDir) return geBaseDir;
  try {
    if (typeof Java !== 'undefined') {
      const ActivityThread = Java.use('android.app.ActivityThread');
      const app = ActivityThread.currentApplication();
      if (app !== null) {
        geBaseDir = String(app.getCacheDir().getAbsolutePath());
        return geBaseDir;
      }
    }
  } catch (e) {}
  return '/data/data/' + GE_PKG + '/cache';
}

function geIsInternal() {
  if (geInternalTid < 0) return false;
  try { return Process.getCurrentThreadId() === geInternalTid; } catch (e) { return false; }
}

function geWithInternal(fn) {
  let tid = -1;
  try { tid = Process.getCurrentThreadId(); } catch (e) {}
  const prev = geInternalTid;
  geInternalTid = tid;
  try { return fn(); } finally { geInternalTid = prev; }
}

function geReadText(path) {
  return geWithInternal(function () {
    const f = new File(path, 'r');
    try { return f.readAll().toString(); } finally { try { f.close(); } catch (e) {} }
  });
}

function geWriteText(path, text) {
  return geWithInternal(function () {
    const f = new File(path, 'w');
    try { f.write(text); f.flush(); } finally { try { f.close(); } catch (e) {} }
    return true;
  });
}

function geHidePath(p) {
  if (typeof p !== 'string' || !p) return false;
  try { return GE_HIDE_PATH.test(p); } catch (e) { return false; }
}

function geProcPath(p, leaf) {
  if (typeof p !== 'string') return false;
  if (p === '/proc/self/' + leaf || p === '/proc/thread-self/' + leaf) return true;
  try { if (p === '/proc/' + Process.id + '/' + leaf) return true; } catch (e) {}
  if (leaf === 'maps' || leaf === 'smaps') {
    if (/^\/proc\/(self|thread-self|\d+)\/task\/\d+\/(maps|smaps)$/.test(p)) return true;
  }
  return false;
}

function geScrubThreads() {
  try {
    const self = geExport('pthread_self');
    const setName = geExport('pthread_setname_np');
    if (self && setName) {
      if (geSelfFn === null) geSelfFn = new NativeFunction(self, 'pointer', []);
      if (geSetNameFn === null) geSetNameFn = new NativeFunction(setName, 'int', ['pointer', 'pointer']);
      if (geGfxName === null) geGfxName = Memory.allocUtf8String('UnityGfx');
      geSetNameFn(geSelfFn(), geGfxName);
    }
    const map = { 'gmain': 'UnityWorker', 'pool-frida': 'UnityJob', 'gdbus': 'UnityWorker' };
    const threads = Process.enumerateThreads();
    for (const th of threads) {
      const tid = String(th.id);
      if (!/^[0-9]+$/.test(tid)) continue;
      try {
        const name = geWithInternal(function () {
          const c = new File('/proc/self/task/' + tid + '/comm', 'r');
          try { return c.readAll().toString().trim(); } finally { try { c.close(); } catch (e) {} }
        });
        let target = map[name];
        if (!target && GE_THREAD_NOISE.test(name)) target = 'UnityThread';
        if (!target) continue;
        geWithInternal(function () {
          const nf = new File('/proc/self/task/' + tid + '/comm', 'w');
          try { nf.write(target + '\n'); nf.flush(); } finally { try { nf.close(); } catch (e) {} }
        });
      } catch (e) {}
    }
  } catch (e) {}
}

function geTcpClean(raw) {
  try {
    const out = [];
    const lines = raw.split('\n');
    for (const l of lines) {
      if (!l) continue;
      if (l.indexOf('local_address') >= 0) { out.push(l); continue; }
      // Hide every loopback socket, in any state, on IPv4 and IPv6. This
      // covers the helper listener and its random port connections.
      if (/\s0100007F:[0-9A-F]{4}\s/.test(l)) continue;
      if (/\s[0-9A-F]{8}:[0-9A-F]{4}\s+0100007F:[0-9A-F]{4}\s/.test(l)) continue;
      if (l.indexOf('00000000000000000000000001000000') >= 0 || l.indexOf('FFFF00000100007F') >= 0) continue;
      if (/:(69A2|69A3)\b/i.test(l)) continue;
      out.push(l);
    }
    return out.join('\n') + '\n';
  } catch (e) { return raw; }
}

function geUnixClean(raw) {
  try {
    const out = [];
    const lines = raw.split('\n');
    for (const l of lines) {
      if (!l) continue;
      if (/frida|gum-js|gumjs|linjector|re\.frida|unityext|libhook|gadget/i.test(l)) continue;
      out.push(l);
    }
    return out.join('\n') + '\n';
  } catch (e) { return raw; }
}

function geMountClean(raw) {
  try {
    const out = [];
    const lines = raw.split('\n');
    for (const l of lines) {
      if (!l) continue;
      if (/magisk|kernelsu|ksu|frida|gadget|libhook|unityext|re\.frida|\/data\/adb|\/data\/local\/tmp/i.test(l)) continue;
      out.push(l);
    }
    return out.join('\n') + '\n';
  } catch (e) { return raw; }
}

function geScrubProc() {
  const base = geBase();
  try {
    const raw = geReadText('/proc/self/maps');
    const keep = [];
    const lines = raw.split('\n');
    for (const l of lines) if (l.length && !GE_NOISE.test(l)) keep.push(l);
    geMapsTmp = base + '/.gmaps';
    if (geWriteText(geMapsTmp, keep.join('\n') + '\n')) {
      globalThis.__geMapsTmp = geMapsTmp;
      if (geMapsPtr === null) geMapsPtr = Memory.allocUtf8String(geMapsTmp);
    }
  } catch (e) {}
  try {
    const raw = geReadText('/proc/self/status');
    const out = [];
    const lines = raw.split('\n');
    for (const l of lines) {
      if (/^TracerPid:/.test(l)) out.push('TracerPid:\t0');
      else if (l.length) out.push(l);
    }
    geStatusTmp = base + '/.gstatus';
    if (geWriteText(geStatusTmp, out.join('\n') + '\n')) {
      globalThis.__geStatusTmp = geStatusTmp;
      if (geStatusPtr === null) geStatusPtr = Memory.allocUtf8String(geStatusTmp);
    }
  } catch (e) {}
  try {
    geTcpTmp = base + '/.gtcp';
    if (geWriteText(geTcpTmp, geTcpClean(geReadText('/proc/net/tcp')))) {
      globalThis.__geTcpTmp = geTcpTmp;
      if (geTcpPtr === null) geTcpPtr = Memory.allocUtf8String(geTcpTmp);
    }
  } catch (e) {}
  try {
    geTcp6Tmp = base + '/.gtcp6';
    if (geWriteText(geTcp6Tmp, geTcpClean(geReadText('/proc/net/tcp6')))) {
      globalThis.__geTcp6Tmp = geTcp6Tmp;
      if (geTcp6Ptr === null) geTcp6Ptr = Memory.allocUtf8String(geTcp6Tmp);
    }
  } catch (e) {}
  try {
    geUnixTmp = base + '/.gunix';
    if (geWriteText(geUnixTmp, geUnixClean(geReadText('/proc/net/unix')))) {
      globalThis.__geUnixTmp = geUnixTmp;
      if (geUnixPtr === null) geUnixPtr = Memory.allocUtf8String(geUnixTmp);
    }
  } catch (e) {}
  try {
    geMountInfoTmp = base + '/.gminfo';
    if (geWriteText(geMountInfoTmp, geMountClean(geReadText('/proc/self/mountinfo')))) {
      globalThis.__geMountInfoTmp = geMountInfoTmp;
      if (geMountInfoPtr === null) geMountInfoPtr = Memory.allocUtf8String(geMountInfoTmp);
    }
  } catch (e) {}
  try {
    geMountsTmp = base + '/.gmounts';
    if (geWriteText(geMountsTmp, geMountClean(geReadText('/proc/self/mounts')))) {
      globalThis.__geMountsTmp = geMountsTmp;
      if (geMountsPtr === null) geMountsPtr = Memory.allocUtf8String(geMountsTmp);
    }
  } catch (e) {}
}

function geSwapPath(args, idx, s) {
  if (!s) return;
  if (geProcPath(s, 'maps') || geProcPath(s, 'smaps')) { if (geMapsPtr) args[idx] = geMapsPtr; return; }
  if (geProcPath(s, 'status')) { if (geStatusPtr) args[idx] = geStatusPtr; return; }
  if (s === '/proc/net/tcp' && geTcpPtr) { args[idx] = geTcpPtr; return; }
  if (s === '/proc/net/tcp6' && geTcp6Ptr) { args[idx] = geTcp6Ptr; return; }
  if (s === '/proc/net/unix' && geUnixPtr) { args[idx] = geUnixPtr; return; }
  if (s === '/proc/self/mountinfo') { if (geMountInfoPtr) args[idx] = geMountInfoPtr; return; }
  if (s === '/proc/self/mounts' || s === '/proc/mounts') { if (geMountsPtr) args[idx] = geMountsPtr; return; }
  if (geHidePath(s)) args[idx] = geMissingPtr;
}

function gePathHook(name, idx) {
  const fn = geExport(name);
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        try {
          if (geIsInternal()) return;
          const p = args[idx];
          if (!p || p.isNull()) return;
          const s = p.readUtf8String();
          geSwapPath(args, idx, s);
        } catch (e) {}
      }
    });
  } catch (e) {}
}

function geHookSyscall() {
  const fn = geExport('syscall');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        try {
          if (geIsInternal()) return;
          const nr = args[0].toInt32();
          let idx = -1;
          // arm64: openat 56, faccessat 48, faccessat2 439, readlinkat 78,
          // newfstatat 79, statx 291. every one takes dirfd then pathname.
          if (nr === 56 || nr === 48 || nr === 439 || nr === 78 || nr === 79 || nr === 291) idx = 2;
          if (idx < 0) return;
          const p = args[idx];
          if (!p || p.isNull()) return;
          geSwapPath(args, idx, p.readUtf8String());
        } catch (e) {}
      }
    });
  } catch (e) {}
}

function geHookProps() {
  const fn = geExport('__system_property_get');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        this.geKey = '';
        this.geBuf = args[1];
        try { if (!args[0].isNull()) this.geKey = args[0].readUtf8String(); } catch (e) {}
      },
      onLeave: function (ret) {
        try {
          const v = GE_PROPS[this.geKey];
          if (!v) return;
          if (this.geBuf && !this.geBuf.isNull()) this.geBuf.writeUtf8String(v);
          ret.replace(v.length);
        } catch (e) {}
      }
    });
  } catch (e) {}
}

function geInstallHooks() {
  if (geMissingPtr === null) geMissingPtr = Memory.allocUtf8String('/ge-missing-7f3a');
  const hooks = [
    ['open', 0], ['open64', 0], ['__open_2', 0],
    ['openat', 1], ['openat64', 1], ['__openat_2', 1],
    ['fopen', 0], ['fopen64', 0],
    ['stat', 0], ['stat64', 0], ['lstat', 0], ['lstat64', 0],
    ['__xstat', 1], ['__lxstat', 1],
    ['access', 0], ['faccessat', 1],
    ['fstatat', 1], ['statx', 1],
    ['readlink', 0], ['readlinkat', 1],
    ['opendir', 0]
  ];
  for (const h of hooks) gePathHook(h[0], h[1]);
  geHookSyscall();
  geHookProps();
}

function geJavaFileHooks() {
  const File = Java.use('java.io.File');
  const hide = function (p) {
    try { return typeof p === 'string' && geHidePath(p); } catch (e) { return false; }
  };
  const hideName = function (n) {
    try { return typeof n === 'string' && GE_HIDE_PATH.test(n); } catch (e) { return false; }
  };
  File.exists.implementation = function () {
    let p = '';
    try { p = String(this.getAbsolutePath()); } catch (e) {}
    if (hide(p)) return false;
    return this.exists();
  };
  File.isFile.implementation = function () {
    let p = '';
    try { p = String(this.getAbsolutePath()); } catch (e) {}
    if (hide(p)) return false;
    return this.isFile();
  };
  File.isDirectory.implementation = function () {
    let p = '';
    try { p = String(this.getAbsolutePath()); } catch (e) {}
    if (hide(p)) return false;
    return this.isDirectory();
  };
  File.canRead.implementation = function () {
    let p = '';
    try { p = String(this.getAbsolutePath()); } catch (e) {}
    if (hide(p)) return false;
    return this.canRead();
  };
  File.canWrite.implementation = function () {
    let p = '';
    try { p = String(this.getAbsolutePath()); } catch (e) {}
    if (hide(p)) return false;
    return this.canWrite();
  };
  File.canExecute.implementation = function () {
    let p = '';
    try { p = String(this.getAbsolutePath()); } catch (e) {}
    if (hide(p)) return false;
    return this.canExecute();
  };
  File.length.implementation = function () {
    let p = '';
    try { p = String(this.getAbsolutePath()); } catch (e) {}
    if (hide(p)) return 0;
    return this.length();
  };
  try {
    const oList = File.list.overload();
    oList.implementation = function () {
      const p = String(this.getAbsolutePath());
      if (hide(p)) return null;
      const r = oList.call(this);
      if (r === null) return null;
      try {
        const a = [];
        for (let i = 0; i < r.length; i++) {
          const n = String(r[i]);
          if (!hideName(n) && !hide(p + '/' + n)) a.push(n);
        }
        if (a.length === r.length) return r;
        return Java.array('java.lang.String', a);
      } catch (e) { return r; }
    };
  } catch (e) {}
  try {
    const oListFiles = File.listFiles.overload();
    oListFiles.implementation = function () {
      const p = String(this.getAbsolutePath());
      if (hide(p)) return null;
      const r = oListFiles.call(this);
      if (r === null) return null;
      try {
        const a = [];
        for (let i = 0; i < r.length; i++) {
          const f = r[i];
          if (!hide(String(f.getAbsolutePath()))) a.push(f);
        }
        if (a.length === r.length) return r;
        try { return Java.array('java.io.File', a); } catch (e) { return r; }
      } catch (e) { return r; }
    };
  } catch (e) {}
}

function geJavaPsHook() {
  const Runtime = Java.use('java.lang.Runtime');
  const BR = Java.use('java.io.BufferedReader');
  const ISR = Java.use('java.io.InputStreamReader');
  const JFile = Java.use('java.io.File');
  const FOS = Java.use('java.io.FileOutputStream');
  const scrubRe = /frida|gum-js|gumjs|linjector|unityext|libhook|gadget|re\.frida|\.fs\b|\.fi\b|\.gm|\.gps|geps|ge-run-|ge-upload-|ge-part-|magisk|kernelsu|\bksu\b|\bsu\b|\/data\/local\/tmp|\/data\/adb|\.gmaps|\.gstatus|\.gtcp|\.gunix/i;
  const isScan = function (s) {
    return /\b(ps|top|pidof|ls|find|grep|which|mount|cat|command)\b/.test(s) ||
      /\/data\/local\/tmp|\/data\/adb|\/proc\/(self|[0-9]+)\/(maps|smaps|status|task|net|mountinfo|mounts)/.test(s);
  };
  const quote = function (s) { return "'" + String(s).replace(/'/g, "'\\''") + "'"; };
  const toBytes = function (text) {
    const a = [];
    for (let i = 0; i < text.length; i++) a.push(text.charCodeAt(i) & 0xff);
    return Java.array('byte', a);
  };
  const scrub = function (text) {
    const lines = String(text).split('\n');
    const out = [];
    for (const l of lines) {
      if (!l) continue;
      if (/^TracerPid:/.test(l)) { out.push('TracerPid:\t0'); continue; }
      if (scrubRe.test(l)) continue;
      if (/\s0100007F:[0-9A-F]{4}\s/.test(l)) continue;
      if (/\s[0-9A-F]{8}:[0-9A-F]{4}\s+0100007F:[0-9A-F]{4}\s/.test(l)) continue;
      if (l.indexOf('00000000000000000000000001000000') >= 0 || l.indexOf('FFFF00000100007F') >= 0) continue;
      if (/:(69A2|69A3)\b/i.test(l)) continue;
      out.push(l);
    }
    return out.join('\n') + '\n';
  };
  const filtered = function (self, proc) {
    const r = BR[GE_DOLLAR + 'new'](ISR[GE_DOLLAR + 'new'](proc.getInputStream()));
    let all = '';
    let line = null;
    try {
      while ((line = r.readLine()) !== null) all += String(line) + '\n';
    } finally { try { r.close(); } catch (e) {} }
    return geWithInternal(function () {
      let tmp = null;
      try {
        tmp = JFile.createTempFile('.gps', '.tmp');
        const fo = FOS[GE_DOLLAR + 'new'](tmp);
        try { fo.write(toBytes(scrub(all))); } finally { try { fo.close(); } catch (e) {} }
        const p = String(tmp.getAbsolutePath());
        const cmd = 'cat ' + quote(p) + '; rm -f ' + quote(p);
        return oArr.call(self, ['sh', '-c', cmd]);
      } catch (e) {
        try { if (tmp) tmp.delete(); } catch (e2) {}
        return proc;
      }
    });
  };
  const oStr = Runtime.exec.overload('java.lang.String');
  const oArr = Runtime.exec.overload('[Ljava.lang.String;');
  oStr.implementation = function (cmd) {
    const s = String(cmd);
    if (!isScan(s)) return oStr.call(this, cmd);
    const p = oStr.call(this, cmd);
    try { return filtered(this, p); } catch (e) { return p; }
  };
  oArr.implementation = function (cmd) {
    let s = '';
    try {
      if (cmd && cmd.length !== undefined) {
        const bits = [];
        for (let i = 0; i < cmd.length; i++) bits.push(String(cmd[i]));
        s = bits.join(' ');
      }
    } catch (e) {}
    if (!isScan(s)) return oArr.call(this, cmd);
    const p = oArr.call(this, cmd);
    try { return filtered(this, p); } catch (e) { return p; }
  };
}

function geJavaRootHooks() {
  const nfName = 'android.content.pm.PackageManager' + GE_DOLLAR + 'NameNotFoundException';
  try {
    const APM = Java.use('android.app.ApplicationPackageManager');
    const gp = APM.getPackageInfo.overload('java.lang.String', 'int');
    gp.implementation = function (name, flags) {
      const n = String(name);
      if (GE_ROOT_PKGS.indexOf(n) >= 0) {
        const NF = Java.use(nfName);
        throw NF[GE_DOLLAR + 'new'](n);
      }
      return gp.call(this, name, flags);
    };
    try {
      const gl = APM.getInstalledPackages.overload('int');
      gl.implementation = function (flags) {
        const list = gl.call(this, flags);
        try {
          const ArrayList = Java.use('java.util.ArrayList');
          const out = ArrayList[GE_DOLLAR + 'new']();
          for (let i = 0; i < list.size(); i++) {
            const pi = list.get(i);
            let n = '';
            try { n = String(pi.packageName.value); } catch (e) {}
            if (GE_ROOT_PKGS.indexOf(n) < 0) out.add(pi);
          }
          return out;
        } catch (e) { return list; }
      };
    } catch (e) {}
    // Android 13 moved these calls to a PackageInfoFlags overload.
    try {
      const fl = 'android.content.pm.PackageManager' + GE_DOLLAR + 'PackageInfoFlags';
      const gp2 = APM.getPackageInfo.overload('java.lang.String', fl);
      gp2.implementation = function (name, flags) {
        const n = String(name);
        if (GE_ROOT_PKGS.indexOf(n) >= 0) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gp2.call(this, name, flags);
      };
    } catch (e) {}
    try {
      const fl = 'android.content.pm.PackageManager' + GE_DOLLAR + 'PackageInfoFlags';
      const gl2 = APM.getInstalledPackages.overload(fl);
      gl2.implementation = function (flags) {
        const list = gl2.call(this, flags);
        try {
          const ArrayList = Java.use('java.util.ArrayList');
          const out = ArrayList[GE_DOLLAR + 'new']();
          for (let i = 0; i < list.size(); i++) {
            const pi = list.get(i);
            let n = '';
            try { n = String(pi.packageName.value); } catch (e) {}
            if (GE_ROOT_PKGS.indexOf(n) < 0) out.add(pi);
          }
          return out;
        } catch (e) { return list; }
      };
    } catch (e) {}
  } catch (e) {}
}

function geJavaBuildHooks() {
  try {
    const Build = Java.use('android.os.Build');
    const set = function (name, val) {
      try { const f = Build[name]; if (f) f.value = val; } catch (e) {}
    };
    set('TAGS', 'release-keys');
    set('TYPE', 'user');
    set('DEBUGGABLE', false);
  } catch (e) {}
  try {
    const Debug = Java.use('android.os.Debug');
    Debug.isDebuggerConnected.implementation = function () { return false; };
  } catch (e) {}
  try {
    const Sys = Java.use('java.lang.System');
    const gp = Sys.getProperty.overload('java.lang.String');
    gp.implementation = function (key) {
      const k = String(key);
      if (Object.prototype.hasOwnProperty.call(GE_PROPS, k)) return GE_PROPS[k];
      return gp.call(this, key);
    };
  } catch (e) {}
}

function geJavaHooks() {
  try {
    if (typeof Java === 'undefined') return;
    Java.perform(function () {
      if (globalThis.__geJavaHooked) return;
      globalThis.__geJavaHooked = true;
      // The Runtime.exec and PackageManager hooks do not survive a second
      // attach in Frida 17 and crash the game on a later Java call. Live
      // attach sets GE_JAVA to false: file and property hooks stay on.
      // Patched copies run one agent from the start and keep all of them.
      try { geJavaFileHooks(); } catch (e) {}
      try { if (GE_JAVA) geJavaPsHook(); } catch (e) {}
      try { if (GE_JAVA) geJavaRootHooks(); } catch (e) {}
      try { geJavaBuildHooks(); } catch (e) {}
    });
  } catch (e) {}
}

function geCertOk() {
  try {
    if (GE_HEX.length < 32) return true;
    const ActivityThread = Java.use('android.app.ActivityThread');
    const app = ActivityThread.currentApplication();
    if (app === null) return true;
    const pm = app.getPackageManager();
    const info = pm.getPackageInfo(GE_PKG, 0x08000000);
    const si = info.signingInfo.value;
    const want = geBytes(GE_HEX);
    const got = [];
    if (si.hasMultipleSigners()) {
      const arr = si.getApkContentsSigners();
      for (let i = 0; i < arr.length; i++) got.push(arr[i].toByteArray());
    } else {
      const hist = si.getSigningCertificateHistory();
      for (let i = 0; i < hist.length; i++) got.push(hist[i].toByteArray());
    }
    for (const g of got) if (geSame(want, g)) return true;
    return false;
  } catch (e) {
    return true;
  }
}

function geCheck() {
  try {
    if (!geCertOk()) console.log('[ge] signature does not match the store copy');
  } catch (e) {}
}

geScrubThreads();
geScrubProc();
geInstallHooks();
geJavaHooks();
const gePeriod = GE_LEVEL >= 2 ? 400 : (GE_LEVEL >= 1 ? 800 : 1200);
setInterval(function () {
  try { geScrubThreads(); } catch (e) {}
  try { geScrubProc(); } catch (e) {}
  try { if (!globalThis.__geJavaHooked) geJavaHooks(); } catch (e) {}
}, gePeriod);
if (GE_DELAY > 0) setTimeout(geCheck, GE_DELAY); else geCheck();
""".trimIndent()
}
