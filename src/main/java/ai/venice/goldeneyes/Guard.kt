package ai.venice.goldeneyes

import android.content.Context
import java.security.MessageDigest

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
fun guardScript(
    pkg: String,
    cert: ByteArray,
    delay: Int,
    stealth: Int = 1,
    fullJava: Boolean = true,
    storeCert: ByteArray? = null,
    nativeMods: List<String> = emptyList()
): String {
    val hex = cert.joinToString("") { "%02x".format(it) }
    val storeHex = storeCert?.joinToString("") { "%02x".format(it) } ?: ""
    val storeSha = if (storeCert != null && storeCert.isNotEmpty())
        MessageDigest.getInstance("SHA-256").digest(storeCert).joinToString("") { "%02x".format(it) }
    else ""
    val lvl = if (pkg == "com.playgilla.gilla") maxOf(stealth, 2) else stealth
    val level = lvl.coerceIn(0, 2)
    return """
// GoldenEyes guard - generated, do not edit
const GE_PKG = "$pkg";
const GE_HEX = "$hex";
const GE_STORE_HEX = "$storeHex";
const GE_STORE_SHA = "$storeSha";
const GE_DELAY = $delay;
const GE_LEVEL = $level;
const GE_JAVA = $fullJava;
const GE_PLAY = "$PLAY";
const GE_DOLLAR = String.fromCharCode(36);
// GOT slots hold raw callbacks that stay behind if the injector stops, so use
// them only for Gilla. Other games use Interceptor hooks, which unload cleanly.
const GE_GOT = GE_PKG === "com.playgilla.gilla";
const GE_MODS = [${nativeMods.joinToString(", ") { "\"$it\"" }}];
const GE_MODS_WAIT = ["libil2cpp.so", "libunity.so", "libmono.so", "libmonobdwgc-2.0.so"];
const GE_GILLA = GE_PKG === "com.playgilla.gilla";
const GE_GILLA_WORDS = /singularity|relapse|fugu|sukernel|superuser|supersu|daemonsu|busybox|apatch/i;
const GE_NOISE_BASE = /susfs|tricky_store|supolicy|libsupol|nohello|frida|ocularmigraine|golds\.script\.inj|ai\.venice\.goldeneyes|gum-js|gumjs|gum-js-loop|\bgmain\b|pool-frida|\bgdbus\b|linjector|unityext|gadget|libhook|\.ge-live\.js|\.ge-menu\.json|re\.frida|\.g(?:maps|smaps|numa|cmd|comm|status|stat|tstatus|tcomm|pstatus|environ|tcp6?|unix|minfo|mounts|props|enforce|new)(?:-[0-9]+)*\b|\.gps\d+\.tmp\b|ge-upload|ge-part|ge-next|ge-run|ge-tr-|kugel|one_root|ge_one|uar466|com\.lumi\.singularity|dev\.verlari\.relapse|com\.singularity\.magisk|\/data\/local\/tmp|\/data\/adb|debug_ramdisk|magisk|kernelsu|apatch|lsposed|edxposed|zygisk|shamiko|libriru|\bksu\b|\.fs\b|\.fi\b|libgemod_/i;
const GE_NOISE = GE_GILLA ? new RegExp(GE_NOISE_BASE.source + '|' + GE_GILLA_WORDS.source, 'i') : GE_NOISE_BASE;
const GE_THREAD_NOISE = /frida|gum|linjector|gadget|gmain|pool-frida|gdbus|unityext|libhook/i;
const GE_HIDE_PATH_BASE = /susfs|tricky_store|supolicy|libsupol|nohello|frida|ocularmigraine|golds\.script\.inj|ai\.venice\.goldeneyes|gameguardian|luckypatcher|lackypatch|lucky\.patcher|catch_\.me_\.if|sxbuIDfx|gum-js|gumjs|linjector|unityext|libhook|gadget|zygisk|shamiko|lsposed|edxposed|libriru|com\.lumi\.singularity|dev\.verlari\.relapse|com\.singularity\.magisk|me\.bmax\.apatch|org\.lsposed\.manager|io\.github\.lsposed\.manager|io\.github\.lsposed\.lspatch|\.ge-live\.js|\.ge-menu\.json|ge-upload-|ge-part-|ge-next-|ge-run-|ge-tr-|(?:^|\/)(?:kugel|one_root|ge_one|uar466)(?:[\/._-]|$)|com\.kugel[^\/]*(?:\/|\b)|\.g(?:maps|smaps|numa|cmd|comm|status|stat|tstatus|tcomm|pstatus|environ|tcp6?|unix|minfo|mounts|props|enforce|new)(?:-[0-9]+)*\b|\.gps\d+\.tmp\b|(?:^|\/)(?:\.fs|\.fi|\.s\.js|\.fi\.log|\.gm|\.sp\.js|\.sp\.log|re\.frida(?:\.server)?)(?:\/|\b)|(?:^|\/)(?:system|vendor|odm|product|system_ext)\/(?:x?bin|sbin)\/(?:su|daemonsu|busybox)(?:\/|\b)|(?:^|\/)system\/bin\/\.ext(?:\/|\b)|(?:^|\/)system\/usr\/we-need-root(?:\/|\b)|(?:^|\/)system\/bin\/failsafe\/su(?:\/|\b)|(?:^|\/)system\/sd\/xbin\/su(?:\/|\b)|(?:^|\/)(?:system|vendor)\/(?:app|priv-app)\/[^\/]*(?:superuser|supersu|magisk|kernelsu|kingroot|rootcloak)[^\/]*\.apk(?:\/|\b)|(?:^|\/)sbin\/su(?:\/|\b)|(?:^|\/)su\/bin\/su(?:\/|\b)|(?:^|\/)debug_ramdisk(?:\/|\b)|(?:^|\/)data\/local\/(?:x?bin\/)?su(?:\/|\b)|(?:^|\/)data\/local\/x?bin\/daemonsu(?:\/|\b)|(?:^|\/)system\/(?:app|priv-app)\/Superuser\.apk(?:\/|\b)|(?:^|\/)data\/(?:adb|misc\/adb)(?:\/|\b)|(?:^|\/)data\/local\/tmp(?:\/|\b)|(?:^|\/)dev\/\.?magisk(?:\/|\b)|(?:^|\/)[^\/]*magisk[^\/]*(?:\/|\b)|(?:^|\/)[^\/]*(?:kernelsu|ksud|\.ksu)[^\/]*(?:\/|\b)|(?:^|\/)(?:\.?su|su-backup)(?:\/|$)|libgemod_/i;
const GE_HIDE_PATH = GE_GILLA ? new RegExp(GE_HIDE_PATH_BASE.source + '|' + GE_GILLA_WORDS.source, 'i') : GE_HIDE_PATH_BASE;
const GE_HIDE_NAME = /^(su|su\.apk|daemonsu|busybox|magisk|magiskhide|magiskd|magiskinit|magiskpolicy|magisk32|magisk64|supolicy|libsupol.*|susfs|nohello|tricky_store|resetprop|ksud|kernelsu|apatch|apatch[._-].*|.*[._-]apatch[._-].*|.*lsposed.*|.*edxposed.*|.*zygisk.*|.*shamiko.*|libriru.*|riru|riru[._-].*|.*[._-]riru[._-].*|superuser\.apk|.*gameguardian.*|.*luckypatcher.*|.*lackypatch.*|.*catch_\.me_.*|.*sxbuIDfx.*|.*frida.*|.*magisk.*|.*kernelsu.*|.*ksud.*|.*ksunext.*|.*ksuwebui.*|.*su\.img.*|.*xposed.*|.*substrate.*|.*rootcloak.*|.*hidemyroot.*|.*rootbeer.*|.*rootexplorer.*|.*rootchecker.*|.*unityext.*|ocularmigraine.*|golds\.script\.inj|ai\.venice\.goldeneyes.*|\.magisk.*|\.ksu.*|ge-tr-.*|\.ge-.*|kugel.*|one_root.*|ge_one.*|.*(?:lumi\.singularity|verlari\.relapse|singularity\.magisk).*|.*uar466.*|re\.frida.*|\.g(?:maps|smaps|numa|cmd|comm|status|stat|tstatus|tcomm|pstatus|environ|tcp6?|unix|minfo|mounts|props|enforce|new)(?:-[0-9]+)*|\.gps\d+\.tmp|\.fi|\.fs|\.s\.js|\.fi\.log|\.gm|\.sp\.js|\.sp\.log|libgemod_.*)$/i;
const GE_ROOT_PKGS = [
  'com.topjohnwu.magisk', 'io.github.huskydg.magisk', 'io.github.vvb2060.magisk',
  'com.noshufou.android.su', 'com.noshufou.android.su.elite', 'eu.chainfire.supersu',
  'com.koushikdutta.superuser', 'com.thirdparty.superuser', 'com.yellowes.su',
  'com.kingroot.kinguser', 'com.kingo.root', 'com.smedialink.oneclickroot',
  'com.zhiqupk.root.global', 'com.alephzain.framaroot', 'com.ramdroid.appquarantine',
  'com.ramdroid.appquarantinepro', 'com.devadvance.rootcloak', 'com.devadvance.rootcloakplus',
  'com.formyhm.hideroot', 'com.formyhm.hiderootPremium', 'de.robv.android.xposed.installer',
  'com.saurik.substrate', 'me.weishu.kernelsu', 'com.rifsxd.ksunext', 'com.dergoogler.mmrl',
  'com.zachspong.temprootremovejb', 'com.amphoras.hidemyroot', 'com.amphoras.hidemyrootadfree',
  'com.chelpus.lackypatch', 'com.dimonvideo.luckypatcher', 'com.forpix.valet', 'me.bmax.apatch',
  'com.superuser', 'com.kingroot.kingo', 'com.topjohnwu.magisk.debug', 'io.github.a13e300.ksuwebui',
  'io.github.huskydg.magisk.debug', 'io.github.vvb2060.magisk.debug',
  'com.singularity.magisk', 'com.singularity.magisk.debug', 'com.lumi.singularity',
  'com.lumi.singularity.debug', 'dev.verlari.relapse', 'dev.verlari.relapse.debug',
  'org.lsposed.manager', 'io.github.lsposed.manager', 'io.github.lsposed.lspatch',
  'org.meowcat.edxposed.manager', 'com.solohsu.android.edxp.manager',
  'com.rifsxd.ksunext.debug', 'me.weishu.kernelsu.debug',
  'com.gameguardian', 'com.gameguardian.pro', 'com.gameguardian.free',
  'com.lucky.patcher', 'com.luckypatcher', 'org.gameguardian',
  'com.kingoroot.supersu', 'com.kingoroot.free', 'com.mgyun.shua.su', 'com.qihoo.root',
  'com.zhiqupk.root', 'com.baidu.root', 'com.shuame.rootgenius', 'com.dianxinos.superuser',
  'com.bitcrack.android.rootchecker', 'com.luckypatchers', 'ru.koalexpert.servicecontroll',
  'com.scottyab.rootbeer', 'com.jrummy.root.browserfree', 'com.jrummy.root.browser',
  'com.speedsoftware.rootexplorer', 'com.stericson.rootchecker', 'com.stericson.rootexplorer',
  'com.koushikdutta.rommanager', 'com.clockworkmod.rommanager', 'com.rootuninstaller.rebootwidget',
  'com.kingoroot', 'com.lumince.singularity', 'com.lumince.singularity.debug',
  'com.cih.game_cih', 'cc.madkite.freedom', 'com.creehack.cyberghost',
  'com.topjohnwu.magisk.alpha', 'com.topjohnwu.magisk.canary', 'io.github.huskydg.magisk.canary',
  'catch_.me_.if_.you_.can_', 'ru.sxbuIDfx.pFSOyagrF'
];
// Package names of root and cheat apps are also hidden as folders and files.
const GE_ROOT_PKG_RE = new RegExp('(?:^|/)(?:' + GE_ROOT_PKGS.map(function (p) { return p.split('.').join('[.]'); }).join('|') + ')(?:-[A-Za-z0-9_.-]+)?(?:/|' + String.fromCharCode(36) + ')', 'i');
// Patcher, mod menu helper and Frida packages are hidden from the game.
const GE_HIDE_PKG = /^(golds\.script\.inj|ai\.venice\.goldeneyes|.*ocularmigraine.*|re\.frida.*|.*frida.*|com\.petermg\..*|com\.gameguardian.*|com\.lucky\.patcher.*|com\.luckypatcher.*|org\.gameguardian.*|catch_\.me_\.if_\.you_\.can_.*|ru\.sxbuIDfx\.pFSOyagrF.*|.*kugel.*|.*one_root.*|.*ge_one.*|.*uar466.*|.*(?:magisk|kernelsu|ksunext|ksuwebui|ksud|apatch|zygisk|lsposed|edxposed|xposed|susfs|tricky_store|nohello|shamiko|libriru|riru|substrate|supersu|superuser|daemonsu|rootcloak|hidemyroot|rootbeer|rootexplorer|rootchecker|kingoroot|kingroot).*)$/i;
function geHidePkg(n) {
  try {
    const s = String(n);
    return GE_ROOT_PKGS.indexOf(s) >= 0 || GE_HIDE_PKG.test(s) || (GE_GILLA && GE_GILLA_WORDS.test(s));
  } catch (e) { return false; }
}
const GE_PROPS = {
  'ro.debuggable': '0',
  'ro.secure': '1',
  'ro.build.tags': 'release-keys',
  'ro.build.type': 'user',
  'ro.boot.verifiedbootstate': 'green',
  'vendor.boot.verifiedbootstate': 'green',
  'vendor.boot.vbmeta.device_state': 'locked',
  'ro.boot.mode': 'normal',
  'ro.bootmode': 'normal',
  'ro.boot.flash.locked': '1',
  'ro.boot.vbmeta.device_state': 'locked',
  'ro.boot.veritymode': 'enforcing',
  'ro.boot.warranty_bit': '0',
  'ro.warranty_bit': '0',
  'ro.boot.dm_verity': '1',
  'sys.oem_unlock_allowed': '0',
  'ro.oem_unlock_supported': '0',
  'ro.adb.secure': '1',
  'service.adb.root': '0',
  'ro.boot.selinux': 'enforcing',
  'ro.build.selinux': '1',
  'service.adb.tcp.port': '',
  'persist.adb.tcp.port': '',
  'service.adb.tls_server.enable': '0',
  'service.adb.tls_server.port': '',
  'persist.adb.tls_server.enable': '0',
  'persist.adb.tls_server.port': '',
  'ro.system.build.type': 'user',
  'ro.vendor.build.type': 'user',
  'ro.product.build.type': 'user',
  'ro.odm.build.type': 'user',
  'ro.system_ext.build.type': 'user',
  'ro.bootimage.build.type': 'user',
  'ro.system.build.tags': 'release-keys',
  'ro.vendor.build.tags': 'release-keys',
  'ro.product.build.tags': 'release-keys',
  'ro.odm.build.tags': 'release-keys',
  'ro.bootimage.build.tags': 'release-keys',
  'ro.system.build.debuggable': '0',
  'ro.vendor.build.debuggable': '0',
  'ro.product.build.debuggable': '0',
  'ro.odm.build.debuggable': '0',
  'ro.system_ext.build.debuggable': '0',
  'ro.bootimage.build.debuggable': '0',
  'ro.secureboot.lockstate': 'locked',
  'service.adb.listen_addrs': '',
  'persist.sys.usb.config': 'none',
  'sys.usb.config': 'none',
  'sys.usb.state': 'none',
  'init.svc.adbd': 'stopped',
  'init.svc.su': 'stopped',
  'init.svc.daemonsu': 'stopped',
  'init.svc.magisk': 'stopped',
  'init.svc.ksud': 'stopped'
};
const GE_PROP_NOISE = /susfs|tricky_store|supolicy|libsupol|nohello|magisk|kernelsu|ksunext|ksuwebui|ksud|\bksu\b|daemonsu|superuser|supersu|sukernel|busybox|rootcloak|resetprop|apatch|lsposed|edxposed|xposed|zygisk|shamiko|riru|frida|gadget|ocularmigraine|golds\.script\.inj|re\.frida|relapse|singularity|fugu|one_root|ge_one|kugel|kugel_q2|ge_kugel|uar466/i;
function gePropFake(key, real) {
  try {
    const cut = function (s) {
      const t = String(s);
      return t.length > 91 ? t.slice(0, 91) : t;
    };
    const k = String(key || '');
    if (Object.prototype.hasOwnProperty.call(GE_PROPS, k)) return cut(GE_PROPS[k]);
    if (!GE_PROP_NOISE.test(k)) return null;
    if (/^init\.svc\./.test(k)) return 'stopped';
    if (/^-?[0-9]+$/.test(String(real || ''))) return '0';
    return '';
  } catch (e) { return null; }
}
let geGfxName = null;
let geSelfFn = null;
let geSetNameFn = null;
let geMissingPtr = null;
let geBaseDir = null;
let geMapsTmp = null;
let geSmapsTmp = null;
let geStatusTmp = null;
let geTcpTmp = null;
let geTcp6Tmp = null;
let geUnixTmp = null;
let geMountInfoTmp = null;
let geMountsTmp = null;
let geCmdTmp = null;
let geCmdPtr = null;
let geCommTmp = null;
let geCommPtr = null;
let geTmpMap = {};
let geLastScrubAt = 0;
let geScrubBusy = false;
let geRenameFn = null;
let geCPtrCache = {};
let geSelfExePtr = null;
let geCmdSeen = {};
let geMapsPtr = null;
let geSmapsPtr = null;
let geStatusPtr = null;
let geTcpPtr = null;
let geTcp6Ptr = null;
let geUnixPtr = null;
let geMountInfoPtr = null;
let geMountsPtr = null;
let geEnforcePtr = null;
let gePropTmp = null;
let gePropPtr = null;
let gePropBusy = false;
let geCmdFakePtrs = {};
let geInternalTid = -1;

globalThis.__geGuardActive = true;
globalThis.__geGuardJavaRoot = false;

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
  try {
    if (globalThis.__geModObs) { try { globalThis.__geModObs.detach(); } catch (e) {} globalThis.__geModObs = null; }
    if (globalThis.__geGotPoll) { clearInterval(globalThis.__geGotPoll); globalThis.__geGotPoll = null; }
    globalThis.__geSmapsSig = null;
    const rs = globalThis.__geGotRestore || [];
    for (const r of rs) {
      try {
        if (r.oldProt) Memory.protect(r.slot, Process.pointerSize, 'rw-');
        r.slot.writePointer(r.orig);
        if (r.oldProt) Memory.protect(r.slot, Process.pointerSize, r.oldProt);
      } catch (e) {}
    }
    globalThis.__geGotRestore = [];
  } catch (e) {}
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

function geCStr(s) {
  const k = String(s);
  try {
    const hit = geCPtrCache[k];
    if (hit) return hit;
    const p = Memory.allocUtf8String(k);
    geCPtrCache[k] = p;
    return p;
  } catch (e) { return Memory.allocUtf8String(k); }
}

function geRenamePath(from, to) {
  try {
    if (geRenameFn === null) {
      const r = geExport('rename');
      if (!r) return false;
      geRenameFn = new NativeFunction(r, 'int', ['pointer', 'pointer']);
    }
    return geRenameFn(geCStr(from), geCStr(to)) === 0;
  } catch (e) { return false; }
}

function geWriteText(path, text) {
  return geWithInternal(function () {
    // Write beside the target and rename, so a reader with the old file open
    // never sees a truncated proc file while the guard refreshes it.
    const tmp = path + '.gnew';
    let moved = false;
    try {
      const f = new File(tmp, 'w');
      try { f.write(text); f.flush(); } finally { try { f.close(); } catch (e) {} }
      moved = geRenamePath(tmp, path);
    } catch (e) { moved = false; }
    if (moved) return true;
    const g = new File(path, 'w');
    try { g.write(text); g.flush(); } finally { try { g.close(); } catch (e) {} }
    return true;
  });
}

function geHidePath(p) {
  if (typeof p !== 'string' || !p) return false;
  try { return GE_HIDE_PATH.test(p) || GE_ROOT_PKG_RE.test(p); } catch (e) { return false; }
}

function geHideNameAny(n) {
  if (typeof n !== 'string' || !n) return false;
  try { return GE_HIDE_NAME.test(n) || GE_ROOT_PKG_RE.test(n) || (GE_GILLA && GE_GILLA_WORDS.test(n)); } catch (e) { return false; }
}

function geProcPath(p, leaf) {
  if (typeof p !== 'string') return false;
  if (p === '/proc/self/' + leaf || p === '/proc/thread-self/' + leaf) return true;
  try { if (p === '/proc/' + Process.id + '/' + leaf) return true; } catch (e) {}
  if (leaf === 'maps' || leaf === 'smaps') {
    if (/^\/proc\/(self|thread-self)\/task\/\d+\/(maps|smaps)$/.test(p)) return true;
    try { if (p.indexOf('/proc/' + Process.id + '/task/') === 0) return true; } catch (e) {}
  }
  if (leaf === 'mounts' && (p === '/proc/mounts' || /^\/proc\/\d+\/mounts$/.test(p))) return true;
  if (leaf === 'mountinfo' && (p === '/proc/mountinfo' || /^\/proc\/\d+\/mountinfo$/.test(p))) return true;
  return false;
}

function geThreadClean(raw) {
  try {
    const out = [];
    let changed = false;
    for (const l of String(raw).split('\n')) {
      if (!l.length) continue;
      if (/^TracerPid:/.test(l)) {
        if (/^TracerPid:\s*0\s*$/.test(l)) out.push(l);
        else { out.push('TracerPid:\t0'); changed = true; }
      } else if (/^Name:/.test(l) && GE_THREAD_NOISE.test(l)) {
        out.push('Name:\tUnityThread'); changed = true;
      } else out.push(l);
    }
    return { text: out.join('\n') + '\n', changed: changed };
  } catch (e) { return { text: raw, changed: false }; }
}

function geStatClean(raw, own) {
  try {
    const s = String(raw);
    const m = /^(\d+) \(([^)]*)\)/.exec(s);
    if (!m) return '';
    const nm = m[2];
    let fake = '';
    if (GE_THREAD_NOISE.test(nm)) fake = 'UnityThread';
    else if (!own && geHideProcCmds(m[1])) fake = 'sh';
    if (!fake || fake === nm) return '';
    return s.replace(/^(\d+) \([^)]*\)/, '$1 (' + fake + ')');
  } catch (e) { return ''; }
}

function geFakeProcStatus(pid, tid) {
  const u = 2000;
  const p = String(pid).replace(/[^0-9]/g, '') || '1';
  const t = String(tid || pid).replace(/[^0-9]/g, '') || p;
  return 'Name:\tsh\nUmask:\t0022\nState:\tS (sleeping)\nTgid:\t' + p + '\nNgid:\t0\nPid:\t' + t +
    '\nPPid:\t1\nTracerPid:\t0\nUid:\t' + u + '\t' + u + '\t' + u + '\t' + u +
    '\nGid:\t' + u + '\t' + u + '\t' + u + '\t' + u +
    '\nFDSize:\t64\nGroups:\t2000\nThreads:\t1\n';
}

function geTmpPtr(key, text) {
  try {
    const k = String(key);
    let e = geTmpMap[k];
    if (!e) {
      e = { path: geBase() + '/.g' + k, ptr: null, text: null };
      geTmpMap[k] = e;
    }
    if (e.ptr !== null && e.text === text) return e.ptr;
    if (!geWriteText(e.path, text)) return null;
    e.text = text;
    if (e.ptr === null) e.ptr = Memory.allocUtf8String(e.path);
    return e.ptr;
  } catch (e) { return null; }
}

function geTmpPath(key, text) {
  try {
    const k = String(key);
    return geTmpPtr(k, text) ? geTmpMap[k].path : null;
  } catch (e) { return null; }
}

// Returns a clean file path for any /proc entry, for this process or another
// one. Covers task views, other pid maps and status, and hidden helper names.
function geProcScrubPath(s) {
  try {
    if (!s || typeof s !== 'string' || geIsInternal()) return null;
    let m = /^\/proc\/([0-9]+)\/cmdline$/.exec(s);
    if (m) return geHideProcCmds(m[1]) ? geTmpPath('cmd-' + m[1], 'sh' + String.fromCharCode(0)) : null;
    m = /^\/proc\/([0-9]+)\/(comm|exe)$/.exec(s);
    if (m && geHideProcCmds(m[1])) {
      if (m[2] === 'exe') return '/proc/self/exe';
      return geTmpPath('comm-' + m[1], 'sh\n');
    }
    m = /^\/proc\/(self|thread-self|\d+)\/environ$/.exec(s);
    if (m) {
      const whoE = m[1];
      const ownE = whoE === 'self' || whoE === 'thread-self' || whoE === String(Process.id);
      const baseE = (whoE === 'self' || whoE === 'thread-self') ? String(Process.id) : whoE;
      if (!ownE && geHideProcCmds(baseE)) return geTmpPath('environ-' + baseE, '');
      const rawE = geReadText(s);
      if (!rawE) return null;
      const keepE = [];
      let changedE = false;
      for (const ent of rawE.split('\0')) {
        if (!ent) continue;
        if (/^LD_PRELOAD=|frida|gum-js|gumjs|linjector|libhook|unityext|magisk|kernelsu|ksud|lsposed|zygisk|rezygisk|susfs|supolicy|libsupol|tricky_store|nohello|singularity|relapse|fugu|sukernel|superuser|supersu|daemonsu|busybox|apatch|shamiko|riru|ge-run|ge-tr-|\.ge-|\.g(?:maps|smaps|cmd|comm|status|environ)/i.test(ent)) { changedE = true; continue; }
        keepE.push(ent);
      }
      return changedE ? geTmpPath('environ-' + baseE, keepE.join('\0')) : null;
    }
    m = /^\/proc\/([0-9]+)\/(cwd|root)$/.exec(s);
    if (m) return geHideProcCmds(m[1]) ? '/proc/self/' + m[2] : null;
    m = /^\/proc\/(self|thread-self|\d+)(?:\/task\/(\d+))?\/(comm|stat|status|maps|smaps)$/.exec(s);
    if (!m) return null;
    const who = m[1];
    const tid = m[2] || '';
    const leaf = m[3];
    const own = who === 'self' || who === 'thread-self' || who === String(Process.id);
    const baseId = (who === 'self' || who === 'thread-self') ? String(Process.id) : who;
    const suffix = baseId + (tid ? '-' + tid : '');
    if (leaf === 'comm') {
      if (!own && geHideProcCmds(baseId)) return geTmpPath('comm-' + suffix, 'sh\n');
      const rawC = geReadText(s);
      if (GE_THREAD_NOISE.test(rawC)) return geTmpPath('tcomm-' + suffix, 'UnityThread\n');
      return null;
    }
    if (leaf === 'stat') {
      const cleanSt = geStatClean(geReadText(s), own);
      if (!cleanSt) return null;
      return geTmpPath('stat-' + suffix, cleanSt.charAt(cleanSt.length - 1) === '\n' ? cleanSt : cleanSt + '\n');
    }
    if (leaf === 'status') {
      if (!own && geHideProcCmds(baseId)) return geTmpPath('pstatus-' + suffix, geFakeProcStatus(baseId, tid || baseId));
      const cl = geThreadClean(geReadText(s));
      if (!cl.changed) return null;
      return geTmpPath('tstatus-' + suffix, cl.text);
    }
    if (leaf === 'maps' || leaf === 'smaps') {
      if (own) {
        if (!geMapsPtr || !geSmapsPtr) geEnsureScrub();
        return leaf === 'maps' ? geMapsTmp : geSmapsTmp;
      }
      const rawM = geReadText(s);
      if (!rawM) return null;
      const cleanM = leaf === 'smaps' ? geScrubSmapsText(rawM) : geScrubMapsText(rawM);
      return geTmpPath(leaf + '-' + suffix, cleanM);
    }
  } catch (e) {}
  return null;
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
      // Any LISTEN socket could be a helper or adbd. Hide all of them.
      const tf = l.trim().split(/\s+/);
      if (tf.length > 3 && tf[3] === '0A') continue;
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
      if (GE_NOISE.test(l) || geHidePath(l) || /adb|adbd/i.test(l)) continue;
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
      if (GE_NOISE.test(l) || /magisk|kernelsu|ksu|frida|gadget|libhook|unityext|re\.frida|debug_ramdisk|failsafe|singularity|relapse|fugu|sukernel|superuser|supersu|busybox|ge-tr-|\/data\/adb|\/data\/local\/tmp|\/data\/local\/su|\/system\/bin\/\.ext/i.test(l) || geHidePath(l)) continue;
      // Magisk and other root setups mount systemless overlay or tmpfs layers.
      if (/\boverlay\b/.test(l) && /\/data\/(?:adb|local|misc|user|user_de|data)/.test(l)) continue;
      if (/\b(?:upperdir|lowerdir|workdir)=/.test(l)) continue;
      if (/\b(?:overlay|tmpfs|worker|KSU|APatch)\b/.test(l) && /\s\/(?:system|vendor|product|system_ext|odm|sbin|debug_ramdisk)(?:\/|\s)/.test(l)) continue;
      out.push(l);
    }
    return out.join('\n') + '\n';
  } catch (e) { return raw; }
}

function geMapKeepLine(l) {
  if (!l) return false;
  if (GE_NOISE.test(l) || geHidePath(l) || GE_ROOT_PKG_RE.test(l)) return false;
  if (GE_LEVEL >= 2 && l.indexOf('/memfd:') >= 0) return false;
  if (GE_LEVEL >= 1) {
    const fm = /^\S+\s+(....)\s+\S+\s+\S+\s+\d+\s*(.*)$/.exec(l);
    if (fm && fm[1].indexOf('x') >= 0) {
      if (!fm[2]) return false;
      const bn = fm[2];
      if (GE_LEVEL >= 2 && bn.charAt(0) === '[' && bn !== '[vdso]' && bn !== '[vvar]' && bn !== '[vsyscall]' && bn !== '[vectors]') return false;
    }
  }
  return true;
}

function geScrubMapsText(raw) {
  const keep = [];
  for (const l of String(raw).split('\n')) {
    if (!l.length) continue;
    if (geMapKeepLine(l)) keep.push(l);
  }
  return keep.join('\n') + '\n';
}

function geScrubSmapsText(raw) {
  const out = [];
  let keep = false;
  let block = [];
  const flush = function () {
    if (block.length && keep) {
      for (const x of block) out.push(x);
    }
    block = [];
  };
  for (const l of String(raw).split('\n')) {
    if (!l.length) continue;
    if (/^[0-9a-f]+-[0-9a-f]+\s/.test(l)) {
      flush();
      keep = geMapKeepLine(l);
      block.push(l);
    } else if (block.length) {
      block.push(l);
    }
  }
  flush();
  return out.join('\n') + '\n';
}

function geScrubProc() {
  if (geScrubBusy) return;
  geScrubBusy = true;
  geLastScrubAt = Date.now();
  try {
  const base = geBase();
  try { geEnforcePtr = geTmpPtr('enforce', '1\n'); } catch (e) {}
  let mapsNow = '';
  try {
    geMapsTmp = base + '/.gmaps';
    mapsNow = geScrubMapsText(geReadText('/proc/self/maps'));
    if (geMapsPtr === null || globalThis.__geMapsText !== mapsNow) {
      if (geWriteText(geMapsTmp, mapsNow)) {
        globalThis.__geMapsTmp = geMapsTmp;
        globalThis.__geMapsText = mapsNow;
        if (geMapsPtr === null) geMapsPtr = Memory.allocUtf8String(geMapsTmp);
      }
    }
  } catch (e) {}
  try {
    geSmapsTmp = base + '/.gsmaps';
    if (geSmapsPtr === null || globalThis.__geSmapsSig !== mapsNow) {
      const smapsText = geScrubSmapsText(geReadText('/proc/self/smaps'));
      if (geWriteText(geSmapsTmp, smapsText)) {
        globalThis.__geSmapsTmp = geSmapsTmp;
        globalThis.__geSmapsSig = mapsNow;
        globalThis.__geSmapsText = smapsText;
        if (geSmapsPtr === null) geSmapsPtr = Memory.allocUtf8String(geSmapsTmp);
      }
    }
  } catch (e) {}
  try {
    const raw = geReadText('/proc/self/status');
    const cl = geThreadClean(raw);
    geStatusTmp = base + '/.gstatus';
    if (geStatusPtr === null || globalThis.__geStatusText !== cl.text) {
      if (geWriteText(geStatusTmp, cl.text)) {
        globalThis.__geStatusTmp = geStatusTmp;
        globalThis.__geStatusText = cl.text;
        if (geStatusPtr === null) geStatusPtr = Memory.allocUtf8String(geStatusTmp);
      }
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
  } finally {
    geScrubBusy = false;
    if (geMapsPtr === null) geLastScrubAt = Date.now() - 80;
  }
}

// Rebuilds the scrubbed proc files before a game reads them, so a spawn
// guard never answers with a snapshot from before the game loaded its libs.
function geEnsureScrub() {
  try {
    if (geScrubBusy) return;
    if (Date.now() - geLastScrubAt < 120) return;
    geScrubProc();
  } catch (e) {}
}

// Hides the command line of helper and root processes from /proc scans.
function geHideProcCmds(pid) {
  try {
    const key = String(pid);
    if (key === String(Process.id)) return false;
    const now = Date.now();
    const seen = geCmdSeen[key];
    if (seen !== undefined && now - Math.abs(seen) < 30000) return seen > 0;
    const raw = geWithInternal(function () {
      const f = new File('/proc/' + key + '/cmdline', 'r');
      try { return f.readAll().toString(); } finally { try { f.close(); } catch (e) {} }
    });
    if (!raw || (!GE_NOISE.test(raw) && !/magisk|kernelsu|ksud|daemonsu|\bsu\b/i.test(raw))) {
      geCmdSeen[key] = -now;
      return false;
    }
    geCmdTmp = geBase() + '/.gcmd';
    if (!geWriteText(geCmdTmp, 'sh' + String.fromCharCode(0))) return false;
    if (geCmdPtr === null) geCmdPtr = Memory.allocUtf8String(geCmdTmp);
    geCmdSeen[key] = now;
    return true;
  } catch (e) { return false; }
}

function geHideCommFile() {
  try {
    if (geCommPtr !== null) return true;
    geCommTmp = geBase() + '/.gcomm';
    if (!geWriteText(geCommTmp, 'sh' + String.fromCharCode(10))) return false;
    geCommPtr = Memory.allocUtf8String(geCommTmp);
    return true;
  } catch (e) { return false; }
}

function geSwapPath(args, idx, s) {
  if (!s) return;
  if (!geIsInternal() && (s.indexOf('/proc/') === 0 || s === '/etc/mtab')) geEnsureScrub();
  const cm = /^\/proc\/([0-9]+)\/cmdline$/.exec(s);
  if (cm && geHideProcCmds(cm[1])) { if (geCmdPtr) args[idx] = geCmdPtr; return; }
  const pc = /^\/proc\/([0-9]+)\/(comm|exe)$/.exec(s);
  if (pc && geHideProcCmds(pc[1])) {
    if (pc[2] === 'exe') { if (geSelfExePtr) args[idx] = geSelfExePtr; return; }
    if (geHideCommFile() && geCommPtr) { args[idx] = geCommPtr; return; }
  }
  if (geProcPath(s, 'maps')) { if (!geMapsPtr) geEnsureScrub(); if (geMapsPtr) args[idx] = geMapsPtr; return; }
  if (geProcPath(s, 'smaps')) { if (!geSmapsPtr) geEnsureScrub(); if (geSmapsPtr) args[idx] = geSmapsPtr; return; }
  if (geProcPath(s, 'status')) { if (!geStatusPtr) geEnsureScrub(); if (geStatusPtr) args[idx] = geStatusPtr; return; }
  const net = /^\/proc\/(?:self|thread-self|\d+)\/net\/(tcp|tcp6|unix)$/.exec(s);
  if (net) {
    if (!geTcpPtr) geEnsureScrub();
    if (net[1] === 'tcp' && geTcpPtr) { args[idx] = geTcpPtr; return; }
    if (net[1] === 'tcp6' && geTcp6Ptr) { args[idx] = geTcp6Ptr; return; }
    if (net[1] === 'unix' && geUnixPtr) { args[idx] = geUnixPtr; return; }
  }
  if (s === '/proc/net/tcp' && geTcpPtr) { args[idx] = geTcpPtr; return; }
  if (s === '/proc/net/tcp6' && geTcp6Ptr) { args[idx] = geTcp6Ptr; return; }
  if (s === '/proc/net/unix' && geUnixPtr) { args[idx] = geUnixPtr; return; }
  if (s === '/sys/fs/selinux/enforce') {
    if (!geEnforcePtr) geEnforcePtr = geTmpPtr('enforce', '1\n');
    if (geEnforcePtr) args[idx] = geEnforcePtr;
    return;
  }
  if (s === '/etc/mtab') { if (!geMountsPtr) geEnsureScrub(); if (geMountsPtr) args[idx] = geMountsPtr; return; }
  if (geProcPath(s, 'mountinfo')) { if (!geMountInfoPtr) geEnsureScrub(); if (geMountInfoPtr) args[idx] = geMountInfoPtr; return; }
  if (geProcPath(s, 'mounts')) { if (!geMountsPtr) geEnsureScrub(); if (geMountsPtr) args[idx] = geMountsPtr; return; }
  if (/^\/proc\/(?:self|thread-self|\d+)(?:\/task\/\d+)?\/numa_maps$/.test(s)) {
    try {
      const rawN = geReadText(s);
      const keepN = [];
      for (const ln of rawN.split('\n')) {
        if (!ln.length) continue;
        if (GE_NOISE.test(ln) || geHidePath(ln)) continue;
        if (GE_LEVEL >= 2 && ln.indexOf('/memfd:') >= 0) continue;
        keepN.push(ln);
      }
      const pN = geTmpPtr('numa', keepN.join('\n') + '\n');
      if (pN) { args[idx] = pN; return; }
    } catch (e) {}
    return;
  }
  const pm = /^\/proc\/(self|thread-self|\d+)(?:\/task\/(\d+))?\/(status|stat|comm)$/.exec(s);
  if (pm) {
    const who = pm[1];
    const tid = pm[2] || '';
    const leaf = pm[3];
    const own = who === 'self' || who === 'thread-self' || who === String(Process.id);
    const baseId = who === 'self' || who === 'thread-self' ? String(Process.id) : who;
    const numId = tid || baseId;
    if (leaf === 'comm') {
      const rootProc = !own && geHideProcCmds(baseId);
      if (rootProc) {
        if (geHideCommFile() && geCommPtr) args[idx] = geCommPtr;
      } else if (own || tid) {
        const rawC = geReadText(s);
        if (GE_THREAD_NOISE.test(rawC)) {
          const pC = geTmpPtr('tcomm-' + numId, 'UnityThread\n');
          if (pC) args[idx] = pC;
        }
      }
    } else if (leaf === 'stat') {
      const rawSt = geReadText(s);
      const cleanSt = geStatClean(rawSt, own);
      if (cleanSt) {
        const pS = geTmpPtr('stat-' + numId, cleanSt.charAt(cleanSt.length - 1) === '\n' ? cleanSt : cleanSt + '\n');
        if (pS) args[idx] = pS;
      }
    } else if (leaf === 'status') {
      const mS = /^\/proc\/(\d+)(?:\/task\/(\d+))?\/status$/.exec(s);
      let fake = null;
      let key = '';
      if (mS && geHideProcCmds(mS[1])) {
        key = 'pstatus-' + mS[1] + (mS[2] ? '-' + mS[2] : '');
        fake = geFakeProcStatus(mS[1], mS[2] || mS[1]);
      } else {
        const rawT = geReadText(s);
        const cl = geThreadClean(rawT);
        if (cl.changed) {
          key = 'tstatus-' + baseId + (tid ? '-' + tid : '');
          fake = cl.text;
        }
      }
      if (fake !== null) {
        const pT = geTmpPtr(key, fake);
        if (pT) args[idx] = pT;
      }
    }
    return;
  }
  const scrubbed = geProcScrubPath(s);
  if (scrubbed) { args[idx] = geCStr(scrubbed); return; }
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
  let geSysFalse = null;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        this.geRead = null;
        this.geBlock = false;
        try {
          if (geIsInternal()) return;
          const nr = args[0].toInt32();
          if (nr === 203 && geBlockedSockAddr(args[2])) this.geBlock = true;
          if (nr === 221 || nr === 281) {
            const pi = nr === 221 ? 1 : 2;
            const ep = args[pi];
            if (ep && !ep.isNull()) {
              const es = ep.readUtf8String(1024);
              if (es && GE_ROOT_EXE.test(es)) {
                if (geSysFalse === null) geSysFalse = Memory.allocUtf8String('/system/bin/false');
                args[pi] = geSysFalse;
              }
            }
            return;
          }
          let idx = -1;
          // arm64: openat 56, faccessat 48, faccessat2 439, readlinkat 78,
          // newfstatat 79, statx 291. every one takes dirfd then pathname.
          if (nr === 56 || nr === 48 || nr === 439 || nr === 437 || nr === 78 || nr === 79 || nr === 291) idx = 2;
          if (nr === 78) this.geRead = { buf: args[3], cap: args[4].toInt32() };
          if (idx < 0) return;
          const p = args[idx];
          if (!p || p.isNull()) return;
          geSwapPath(args, idx, p.readUtf8String());
        } catch (e) {}
      },
      onLeave: function (ret) {
        try {
          if (this.geBlock) { ret.replace(-1); return; }
          if (!this.geRead || !this.geRead.buf || this.geRead.buf.isNull()) return;
          const n = ret.toInt32();
          const cap = this.geRead.cap;
          if (n <= 0 || cap <= 1) return;
          const s = this.geRead.buf.readUtf8String(n);
          if (!s) return;
          if (GE_NOISE.test(s) || geHidePath(s) || (GE_LEVEL >= 2 && s.indexOf('/memfd:') >= 0)) {
            let fake = '/dev/null';
            if (fake.length > cap - 1) fake = fake.slice(0, cap - 1);
            if (!fake) return;
            this.geRead.buf.writeUtf8String(fake);
            ret.replace(fake.length);
          }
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
          if (!this.geKey) return;
          const n = ret.toInt32();
          let real = '';
          try {
            if (n > 0 && this.geBuf && !this.geBuf.isNull()) real = this.geBuf.readUtf8String(Math.min(n, 4096)) || '';
          } catch (e) {}
          const v = gePropFake(this.geKey, real);
          if (v === null) return;
          if (this.geBuf && !this.geBuf.isNull()) this.geBuf.writeUtf8String(v);
          ret.replace(v.length);
        } catch (e) {}
      }
    });
  } catch (e) {}
}

function geHookPropRead() {
  const fn = geExport('__system_property_read');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        this.geName = args[1];
        this.geValue = args[2];
      },
      onLeave: function (ret) {
        try {
          if (!this.geName || this.geName.isNull() || !this.geValue || this.geValue.isNull()) return;
          const k = this.geName.readUtf8String();
          let real = '';
          try { real = this.geValue.readUtf8String() || ''; } catch (e) {}
          const v = gePropFake(k, real);
          if (v === null) return;
          this.geValue.writeUtf8String(v);
          if (ret) ret.replace(v.length);
        } catch (e) {}
      }
    });
  } catch (e) {}
}

function geHookPropCallback() {
  const fn = geExport('__system_property_read_callback');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        const orig = args[1];
        const cookie = args[2];
        if (!orig || orig.isNull()) return;
        this.geCb = new NativeCallback(function (ck, namePtr, valPtr, serial) {
          let called = false;
          try {
            const nm = namePtr && !namePtr.isNull() ? namePtr.readUtf8String() : '';
            let real = '';
            try { if (valPtr && !valPtr.isNull()) real = valPtr.readUtf8String() || ''; } catch (e) {}
            const fv = gePropFake(nm, real);
            if (fv !== null) {
              const fake = Memory.allocUtf8String(fv);
              called = true;
              new NativeFunction(orig, 'void', ['pointer', 'pointer', 'pointer', 'uint'])(ck, namePtr, fake, serial);
              return;
            }
          } catch (e) { if (called) return; }
          try { new NativeFunction(orig, 'void', ['pointer', 'pointer', 'pointer', 'uint'])(ck, namePtr, valPtr, serial); } catch (e) {}
        }, 'void', ['pointer', 'pointer', 'pointer', 'uint']);
        args[1] = this.geCb;
      },
      onLeave: function () {
        this.geCb = null;
      }
    });
  } catch (e) {}
}

function geHookPropFind() {
  const fn = geExport('__system_property_find');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        this.geHide = false;
        try {
          if (!args[0].isNull()) {
            const k = args[0].readUtf8String();
            if (!Object.prototype.hasOwnProperty.call(GE_PROPS, k) && GE_PROP_NOISE.test(k)) this.geHide = true;
          }
        } catch (e) {}
      },
      onLeave: function (ret) {
        try { if (this.geHide) ret.replace(ptr(0)); } catch (e) {}
      }
    });
  } catch (e) {}
}

const GE_ROOT_TOOL = /^(su|daemonsu|busybox|magisk|magiskhide|magiskd|magiskinit|magiskpolicy|magisk32|magisk64|ksud|kernelsu|resetprop|superuser|supersu|apatch|supolicy|susfs|nohello|rezygisk|zygiskd|sukernel|singularity|singularityd|relapse|fugu|frida-server(?:-[0-9.]+)?)(?:\.apk)?$/i;
const GE_ROOT_PROBE = /^(which|type|command|whereis|grep|egrep|fgrep|pgrep|pidof|ps|find|ls|stat|test|\[)$/i;
const GE_ROOT_EXE = /(^|\/)(su|daemonsu|busybox|magisk|magiskhide|magiskd|magiskinit|magiskpolicy|magisk32|magisk64|ksud|resetprop|kernelsu|apatch|supolicy|susfs|nohello|rezygisk|zygiskd|sukernel|superuser|supersu|singularity|singularityd|relapse|fugu)(\/|$)|(^|\/)[^\/]*magisk[^\/]*(\/|$)|(^|\/)[^\/]*(kernelsu|ksud|frida|singularity|relapse|sukernel|supersu|superuser|[._-]?apatch)[^\/]*(\/|$)|^\/debug_ramdisk(\/|$)|^\/data\/local\/tmp\/(?:ge-tr-|\.ge-|frida|re\.frida|singularity|relapse|fugu)[^\/]*(\/|$)/i;

function geToolName(tok) {
  let t = String(tok || '').trim().replace(/^["'`(]+|[\"'`)]+$/g, '');
  const i = t.lastIndexOf('/');
  if (i >= 0) t = t.slice(i + 1);
  return t.toLowerCase();
}

// True only when a root tool is the command itself, an argument to a root
// probe, or the inner command of sh -c. Ordinary game commands stay untouched.
function geIsRootCmd(cmd, depth) {
  if (typeof cmd !== 'string' || !cmd) return false;
  if ((depth || 0) > 2) return false;
  const parts = cmd.split(/\|\||&&|[;|&\n\r`()]/);
  for (let part of parts) {
    let seg = part.trim();
    if (!seg) continue;
    seg = seg.replace(/^(?:[A-Za-z_][A-Za-z0-9_]*=\S*\s+)+/, '');
    seg = seg.replace(/^(?:exec|env|nice|nohup|timeout)\s+/i, '');
    seg = seg.replace(/^(?:if|then|elif|while|until|do|!)\s*/i, '');
    const toks = seg.split(/\s+/);
    if (!toks.length) continue;
    const first = geToolName(toks[0]);
    if (!first) continue;
    if (GE_ROOT_TOOL.test(first)) return true;
    if ((first === 'sh' || first === 'bash' || first === 'mksh' || first === 'ash') &&
        toks.length >= 3 && /^-\w*c\w*$/.test(toks[1])) {
      const inner = toks.slice(2).join(' ').replace(/^["'`]+|[\"'`]+$/g, '');
      if (geIsRootCmd(inner, (depth || 0) + 1)) return true;
    }
    if (GE_ROOT_PROBE.test(first)) {
      for (let i = 1; i < toks.length; i++) {
        if (GE_ROOT_TOOL.test(geToolName(toks[i]))) return true;
      }
    }
  }
  return false;
}

function geFakeProps() {
  if (gePropPtr) return gePropPtr;
  try {
    const popenFn = geExport('popen');
    const freadFn = geExport('fread');
    const pcloseFn = geExport('pclose');
    if (!popenFn || !freadFn || !pcloseFn) return null;
    gePropBusy = true;
    let text = '';
    try {
      const popen = new NativeFunction(popenFn, 'pointer', ['pointer', 'pointer']);
      const fread = new NativeFunction(freadFn, 'size_t', ['pointer', 'size_t', 'size_t', 'pointer']);
      const pclose = new NativeFunction(pcloseFn, 'int', ['pointer']);
      const fp = popen(Memory.allocUtf8String('/system/bin/getprop'), Memory.allocUtf8String('r'));
      if (fp && !fp.isNull()) {
        const buf = Memory.alloc(4096);
        while (true) {
          const n = fread(buf, 1, 4096, fp).toNumber();
          if (n <= 0) break;
          text += buf.readUtf8String(n);
        }
        pclose(fp);
      }
    } finally { gePropBusy = false; }
    const out = [];
    for (const l of text.split('\n')) {
      if (!l) continue;
      const eq = l.indexOf('=');
      if (eq <= 0) continue;
      const k = l.slice(0, eq);
      const v = Object.prototype.hasOwnProperty.call(GE_PROPS, k) ? GE_PROPS[k] : l.slice(eq + 1);
      if (GE_PROP_NOISE.test(k) || GE_PROP_NOISE.test(v) || /debug_ramdisk|\bsu\b/i.test(k + '=' + v)) continue;
      out.push(k + '=' + v);
    }
    gePropTmp = geBase() + '/.gprops';
    if (geWriteText(gePropTmp, out.join('\n') + '\n')) gePropPtr = Memory.allocUtf8String(gePropTmp);
  } catch (e) { gePropBusy = false; }
  return gePropPtr;
}

function geFakeCmd(cmd) {
  try {
    const raw = String(cmd || '').trim();
    if (!raw) return null;
    const qm = /^(?:[^\s;|&]*\/)?(?:sh|mksh|bash|ash)\s+-c\s+(.+)$/.exec(raw);
    if (qm) {
      let inner = qm[1].trim();
      try {
        if (inner.length >= 2) {
          const a = inner.charAt(0), b = inner.charAt(inner.length - 1);
          if ((a === "'" || a === '\x22') && b === a) inner = inner.slice(1, -1).trim();
        }
      } catch (e) {}
      const innerCore = inner.replace(/\s*(?:2>\s*\/dev\/null|2>&1|1>\s*\/dev\/null|>\s*\/dev\/null)\s*$/g, '').trim();
      if (innerCore && innerCore !== raw && !/[;|&]/.test(innerCore)) {
        const sub = geFakeCmd(innerCore);
        if (sub) return sub;
      }
    }
    const c = raw.replace(/\s*(?:2>\s*\/dev\/null|2>&1|1>\s*\/dev\/null|>\s*\/dev\/null)\s*$/g, '').trim();
    if (!c || /[;|&]/.test(c)) return null;
    const cs = /^(?:[^\s;|&]*\/)?cat\s+'?(\/proc\/(?:self|thread-self|[0-9]+)\/(?:maps|smaps))'?$/i.exec(c);
    if (cs) {
      const mp = /smaps$/.test(cs[1]) ? geSmapsTmp : geMapsTmp;
      if (mp) return 'cat ' + mp + ' 2>/dev/null';
    }
    if (/^(?:[^\s;|&]*\/)?getenforce$/i.test(c)) return 'echo Enforcing';
    if (/^(?:[^\s;|&]*\/)?cat\s+'?\/sys\/fs\/selinux\/enforce'?$/i.test(c)) return 'echo 1';
    const pm = /^(?:[^\s;|&]*\/)?getprop(?:\s+([A-Za-z0-9_.\-]+))?$/.exec(c);
    if (pm) {
      const k = pm[1] || '';
      if (k) {
        const fv = gePropFake(k, '');
        if (fv !== null) return 'echo ' + fv;
        return null;
      }
      const fp = geFakeProps();
      if (fp && gePropTmp) return 'cat ' + gePropTmp + ' 2>/dev/null';
    }
    const cm = /^(?:[^\s;|&]*\/)?cat\s+'?(\/proc\/(?:self|thread-self|[0-9]+)\/mounts|\/proc\/mounts|\/etc\/mtab)'?$/i.exec(c);
    if (cm) return geMountsTmp ? 'cat ' + geMountsTmp + ' 2>/dev/null' : null;
    const ci = /^(?:[^\s;|&]*\/)?cat\s+'?(\/proc\/(?:self|thread-self|[0-9]+)\/mountinfo|\/proc\/mountinfo)'?$/i.exec(c);
    if (ci) return geMountInfoTmp ? 'cat ' + geMountInfoTmp + ' 2>/dev/null' : null;
    const cn = /^(?:[^\s;|&]*\/)?cat\s+'?(\/proc\/(?:self|thread-self|[0-9]+)\/net\/(?:tcp|tcp6|unix)|\/proc\/net\/(?:tcp|tcp6|unix))'?$/i.exec(c);
    if (cn) {
      const p = cn[1] || '';
      let fpth = null;
      if (/\/unix$/i.test(p)) fpth = geUnixTmp;
      else if (/\/tcp6$/i.test(p)) fpth = geTcp6Tmp;
      else if (/\/tcp$/i.test(p)) fpth = geTcpTmp;
      if (fpth) return 'cat ' + fpth + ' 2>/dev/null';
      return null;
    }
    if (/^(?:[^\s;|&]*\/)?mount(?:\s+-l)?$/i.test(c)) {
      return 'mount 2>/dev/null | grep -vi -e magisk -e kernelsu -e ksud -e ksu -e frida -e debug_ramdisk -e failsafe -e /data/adb -e /data/local -e /system/bin/su -e /sbin/su -e apatch -e lsposed -e zygisk -e shamiko -e riru -e kugel -e one_root -e ge_one -e relapse -e singularity -e sukernel -e superuser -e supersu -e daemonsu -e busybox -e fugu -e uar466 -e ge-tr- -e gmaps -e gsmaps -e gstatus -e gtcp -e gunix -e gminfo -e gmounts -e gcmd -e gcomm -e gprops -e genforce -e gnew';
    }
    if (/^(?:[^\s;|&]*\/)?ps(?:\s+[-A-Za-z0-9=]+)*$/i.test(c)) {
      return c + ' 2>/dev/null | grep -vi -e frida -e magisk -e kernelsu -e ksud -e daemonsu -e debug_ramdisk -e golds.script.inj -e ai.venice.goldeneyes -e ocularmigraine -e singularity -e relapse -e sukernel -e superuser -e supersu -e busybox -e fugu -e unityext -e libhook -e gadget -e apatch -e lsposed -e zygisk -e shamiko -e riru -e kugel -e one_root -e ge_one -e uar466 -e ge-tr- -e /data/local/tmp -e .ge-live -e .ge-menu -e gmaps -e gsmaps -e gstatus -e gtcp -e gunix -e gminfo -e gmounts -e gcmd -e gcomm -e gprops -e genforce -e gnew';
    }
    if (/^(?:[^\s;|&]*\/)?(?:pm|cmd\s+package)\s+list\s+packages(?:\s+[-A-Za-z0-9]+)*$/i.test(c)) {
      return c + ' 2>/dev/null | grep -vi -e magisk -e kernelsu -e ksunext -e ksuwebui -e ksud -e singularit -e relapse -e sukernel -e superuser -e supersu -e daemonsu -e busybox -e fugu -e golds.script.inj -e ai.venice.goldeneyes -e ocularmigraine -e lackypatch -e luckypatcher -e gameguardian -e catch_.me -e sxbuIDfx -e chainfire -e topjohnwu -e apatch -e lsposed -e edxposed -e xposed -e zygisk -e shamiko -e riru -e kingoroot -e qihoo -e mgyun -e shuame -e rootgenius -e dianxinos -e bitcrack -e koalexpert -e luckypatchers -e rootbeer -e rootexplorer -e rootchecker';
    }
  } catch (e) {}
  return null;
}

function geHookSelinux() {
  const names = ['security_getenforce', 'selinux_status_getenforce'];
  for (const name of names) {
    const fn = geExport(name);
    if (!fn) continue;
    try {
      Interceptor.attach(fn, {
        onLeave: function (ret) { try { ret.replace(1); } catch (e) {} }
      });
    } catch (e) {}
  }
}

function geHookExec() {
  const falseStr = Memory.allocUtf8String('false');
  const falseBin = Memory.allocUtf8String('/system/bin/false');
  const guardCmd = function (args, idx) {
    try {
      if (gePropBusy) return;
      const p = args[idx];
      if (!p || p.isNull()) return;
      const s = p.readUtf8String(4096);
      if (!s) return;
      if (geIsRootCmd(s, 0)) { args[idx] = falseStr; return; }
      const fake = geFakeCmd(s);
      if (fake) {
        let fp = geCmdFakePtrs[fake];
        if (!fp) { fp = Memory.allocUtf8String(fake); geCmdFakePtrs[fake] = fp; }
        args[idx] = fp;
      }
    } catch (e) {}
  };
  const argvRoot = function (argvPtr) {
    try {
      if (!argvPtr || argvPtr.isNull()) return false;
      const sz = Process.pointerSize;
      for (let i = 1; i <= 3; i++) {
        const a = argvPtr.add(sz * i).readPointer();
        if (a.isNull()) break;
        if (geIsRootCmd(a.readUtf8String(1024), 0)) return true;
      }
      return false;
    } catch (e) { return false; }
  };
  const guardExe = function (args, pathIdx, argvIdx) {
    try {
      const p = args[pathIdx];
      if (!p || p.isNull()) return;
      const s = p.readUtf8String(1024);
      if (!s) return;
      if (GE_ROOT_EXE.test(s) || (argvIdx >= 0 && argvRoot(args[argvIdx]))) args[pathIdx] = falseBin;
    } catch (e) {}
  };
  const attach = function (names, fn) {
    for (const name of names) {
      const p = geExport(name);
      if (!p) continue;
      try { Interceptor.attach(p, fn); } catch (e) {}
    }
  };
  attach(['system', 'popen'], { onEnter: function (args) { guardCmd(args, 0); } });
  attach(['execve', 'execv', 'execvp', 'execvpe'], {
    onEnter: function (args) { guardExe(args, 0, 1); }
  });
  attach(['execl', 'execlp', 'execle'], {
    onEnter: function (args) { guardExe(args, 0, -1); }
  });
  attach(['posix_spawn', 'posix_spawnp'], {
    onEnter: function (args) { guardExe(args, 1, 4); }
  });
}

function geHookPrctl() {
  const fn = geExport('prctl');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        this.geBuf = null;
        try { if (args[0].toInt32() === 16) this.geBuf = args[1]; } catch (e) {}
      },
      onLeave: function (ret) {
        try {
          if (ret.toInt32() !== 0 || !this.geBuf || this.geBuf.isNull()) return;
          const s = this.geBuf.readUtf8String(64) || '';
          if (s && GE_THREAD_NOISE.test(s)) this.geBuf.writeUtf8String('UnityThread'.slice(0, 15));
        } catch (e) {}
      }
    });
  } catch (e) {}
}

function geHookPtrace() {
  const fn = geExport('ptrace');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) { this.geBlock = args[0].toInt32() === 0; },
      onLeave: function (ret) { if (this.geBlock) { try { ret.replace(0); } catch (e) {} } }
    });
  } catch (e) {}
}

function geHookThreadName() {
  const fn = geExport('pthread_getname_np');
  if (!fn) return;
  try {
    Interceptor.attach(fn, {
      onEnter: function (args) {
        this.geBuf = args[1];
        this.geCap = args[2].toInt32();
      },
      onLeave: function (ret) {
        try {
          if (ret.toInt32() !== 0 || !this.geBuf || this.geBuf.isNull() || this.geCap <= 1) return;
          const s = this.geBuf.readUtf8String(Math.min(this.geCap, 64)) || '';
          if (!s || !GE_THREAD_NOISE.test(s)) return;
          let fake = 'UnityThread';
          if (fake.length > this.geCap - 1) fake = fake.slice(0, this.geCap - 1);
          if (fake.length) this.geBuf.writeUtf8String(fake);
        } catch (e) {}
      }
    });
  } catch (e) {}
}

function geHookReaddir() {
  const names = ['readdir', 'readdir64'];
  for (const name of names) {
    const fn = geExport(name);
    if (!fn) continue;
    try {
      Interceptor.attach(fn, {
        onLeave: function (ret) {
          try {
            if (!ret || ret.isNull()) return;
            const p = ret.add(19);
            const nm = p.readCString();
            if (nm && nm.length >= 2 && nm.length <= 255 && geHideNameAny(nm)) p.writeUtf8String('sh');
          } catch (e) {}
        }
      });
    } catch (e) {}
  }
}

function geHookReadlink() {
  const add = function (name, bufIdx, capIdx) {
    const fn = geExport(name);
    if (!fn) return;
    try {
      Interceptor.attach(fn, {
        onEnter: function (args) {
          this.geBuf = args[bufIdx];
          this.geCap = args[capIdx].toInt32();
          this.geSkip = geIsInternal();
        },
        onLeave: function (ret) {
          try {
            if (this.geSkip || !this.geBuf || this.geBuf.isNull()) return;
            const n = ret.toInt32();
            if (n <= 0 || this.geCap <= 1) return;
            const s = this.geBuf.readUtf8String(n);
            if (!s) return;
            if (GE_NOISE.test(s) || geHidePath(s) || (GE_LEVEL >= 2 && s.indexOf('/memfd:') >= 0)) {
              let fake = '/dev/null';
              if (fake.length > this.geCap - 1) fake = fake.slice(0, this.geCap - 1);
              if (!fake) return;
              this.geBuf.writeUtf8String(fake);
              ret.replace(fake.length);
            }
          } catch (e) {}
        }
      });
    } catch (e) {}
  };
  add('readlink', 1, 2);
  add('readlinkat', 2, 3);
}

// GOT import hooks keep libc text clean when a game compares libc memory
// with the file on disk. Gilla does this in GillaCodeCheck.
let geOrigCache = {};
let geGotCbs = {};
let geGotSeen = {};
let geGotKeep = [];

function geNum(v) {
  try {
    if (typeof v === 'number') return v;
    if (v && typeof v.toNumber === 'function') return v.toNumber();
    if (v && typeof v.toInt32 === 'function') return v.toInt32();
    return Number(v);
  } catch (e) { return 0; }
}

function gePtrInt(v) {
  try {
    if (typeof v === 'number') return v;
    if (v && typeof v.toInt32 === 'function') return v.toInt32();
    if (v && typeof v.toNumber === 'function') return v.toNumber();
    return Number(v);
  } catch (e) { return 0; }
}

function geGotFn(name, ret, args) {
  if (Object.prototype.hasOwnProperty.call(geOrigCache, name)) return geOrigCache[name];
  let p = geExport(name);
  let fn = null;
  if (p) {
    try { fn = new NativeFunction(p, ret, args); } catch (e) { fn = null; }
  }
  geOrigCache[name] = fn;
  return fn;
}

function geGotAdd(name, cb) {
  if (!geGotCbs[name]) {
    geGotCbs[name] = cb;
    geGotKeep.push(cb);
  }
  return geGotCbs[name];
}

function geGotSwap(a, idx) {
  try {
    if (geIsInternal()) return;
    const p = a[idx];
    if (!p || p.isNull()) return;
    const s = p.readUtf8String();
    if (s) geSwapPath(a, idx, s);
  } catch (e) {}
}

function geGotPath(name, ret, types, pathIdx) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, ret, types);
  if (!fn) return null;
  const n = types.length;
  const cb = new NativeCallback(function (a0, a1, a2, a3, a4) {
    const a = [a0, a1, a2, a3, a4];
    try {
      geGotSwap(a, pathIdx);
      if (n === 1) return fn(a[0]);
      if (n === 2) return fn(a[0], a[1]);
      if (n === 3) return fn(a[0], a[1], a[2]);
      if (n === 4) return fn(a[0], a[1], a[2], a[3]);
      return fn(a[0], a[1], a[2], a[3], a[4]);
    } catch (e) {
      try {
        if (n === 1) return fn(a0);
        if (n === 2) return fn(a0, a1);
        if (n === 3) return fn(a0, a1, a2);
        if (n === 4) return fn(a0, a1, a2, a3);
        return fn(a0, a1, a2, a3, a4);
      } catch (e2) { return ret === 'pointer' ? ptr(0) : 0; }
    }
  }, ret, types);
  return geGotAdd(name, cb);
}

function geGotReadlink(name, pathIdx, bufIdx, capIdx, types) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'long', types);
  if (!fn) return null;
  const n = types.length;
  const cb = new NativeCallback(function (a0, a1, a2, a3) {
    const a = [a0, a1, a2, a3];
    try {
      geGotSwap(a, pathIdx);
      let r;
      if (n === 3) r = geNum(fn(a[0], a[1], a[2]));
      else r = geNum(fn(a[0], a[1], a[2], a[3]));
      if (r > 0 && !geIsInternal()) {
        const buf = a[bufIdx];
        const cap = geNum(a[capIdx]);
        if (buf && !buf.isNull() && cap > 1) {
          const s = buf.readUtf8String(Math.min(r, cap));
          if (s && (GE_NOISE.test(s) || geHidePath(s) || (GE_LEVEL >= 2 && s.indexOf('/memfd:') >= 0))) {
            let fake = '/dev/null';
            if (fake.length > cap - 1) fake = fake.slice(0, cap - 1);
            if (fake.length) {
              buf.writeUtf8String(fake);
              return fake.length;
            }
          }
        }
      }
      return r;
    } catch (e) { return -1; }
  }, 'long', types);
  return geGotAdd(name, cb);
}

function geGotReaddir(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'pointer', ['pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (d) {
    try {
      if (geIsInternal()) return fn(d);
      for (let i = 0; i < 4096; i++) {
        const r = fn(d);
        if (!r || r.isNull()) return r;
        const np = r.add(19);
        const nm = np.readCString();
        if (nm && nm.length >= 2 && nm.length <= 255 && geHideNameAny(nm)) continue;
        return r;
      }
      return ptr(0);
    } catch (e) { return ptr(0); }
  }, 'pointer', ['pointer']);
  return geGotAdd(name, cb);
}

// scandir fills a NULL ended array of dirent pointers. Drop hidden names from
// that array, so a game listing its own folder never sees the guard files.
function geGotScandir(name, pathIdx, types) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'int', types);
  if (!fn) return null;
  const n = types.length;
  const listIdx = pathIdx + 1;
  const cb = new NativeCallback(function (a0, a1, a2, a3, a4) {
    const a = [a0, a1, a2, a3, a4];
    try {
      geGotSwap(a, pathIdx);
      const r = geNum(n === 4 ? fn(a[0], a[1], a[2], a[3]) : fn(a[0], a[1], a[2], a[3], a[4]));
      if (r > 0 && !geIsInternal()) {
        const nl = a[listIdx];
        if (nl && !nl.isNull()) {
          const sz = Process.pointerSize;
          let keep = 0;
          for (let i = 0; i < r; i++) {
            const ent = nl.add(i * sz).readPointer();
            let hidden = false;
            try {
              if (ent && !ent.isNull()) {
                const nm = ent.add(19).readCString();
                if (nm && nm.length >= 2 && nm.length <= 255 && geHideNameAny(nm)) hidden = true;
              }
            } catch (e) {}
            if (!hidden) {
              if (keep !== i) nl.add(keep * sz).writePointer(ent);
              keep++;
            }
          }
          nl.add(keep * sz).writePointer(ptr(0));
          return keep;
        }
      }
      return r;
    } catch (e) { return -1; }
  }, 'int', types);
  return geGotAdd(name, cb);
}

function geGotDlIterate(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'int', ['pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (origCb, data) {
    try {
      if (!origCb || origCb.isNull()) return geNum(fn(origCb, data));
      const origFn = new NativeFunction(origCb, 'int', ['pointer', 'size_t', 'pointer']);
      const ps = Process.pointerSize;
      const ourCb = new NativeCallback(function (info, size, cookie) {
        try {
          if (info && !info.isNull()) {
            const np = info.add(ps).readPointer();
            if (np && !np.isNull()) {
              const nm = np.readUtf8String() || '';
              if (nm && (GE_NOISE.test(nm) || geHidePath(nm) || nm.indexOf('/memfd:') >= 0)) return 0;
            }
          }
        } catch (e) {}
        try { return origFn(info, size, cookie); } catch (e) { return 0; }
      }, 'int', ['pointer', 'size_t', 'pointer']);
      return geNum(fn(ourCb, data));
    } catch (e) { return 0; }
  }, 'int', ['pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function geGotDlsym(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'pointer', ['pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (h, sym) {
    try {
      if (sym && !sym.isNull()) {
        const s = sym.readUtf8String() || '';
        if (/frida|gum-js|gumjs|\bgum\b|linjector|gadget|libhook|ocularmigraine|goldeneyes|golds\.script/i.test(s)) return ptr(0);
        if (s === 'pthread_getname_np') return geGotThreadName(s) || fn(h, sym);
        if (s === 'prctl') return geGotPrctl(s) || fn(h, sym);
        if (s === 'ptrace') return geGotPtrace(s) || fn(h, sym);
      }
      return fn(h, sym);
    } catch (e) { return ptr(0); }
  }, 'pointer', ['pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function geGotThreadName(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'int', ['pointer', 'pointer', 'size_t']);
  if (!fn) return null;
  const cb = new NativeCallback(function (th, buf, cap) {
    let r = -1;
    try { r = geNum(fn(th, buf, cap)); } catch (e) { return -1; }
    try {
      const n = geNum(cap);
      if (r === 0 && buf && !buf.isNull() && n > 1) {
        const s = buf.readUtf8String(Math.min(n, 64)) || '';
        if (s && GE_THREAD_NOISE.test(s)) {
          let fake = 'UnityThread';
          if (fake.length > n - 1) fake = fake.slice(0, n - 1);
          if (fake.length) buf.writeUtf8String(fake);
        }
      }
    } catch (e) {}
    return r;
  }, 'int', ['pointer', 'pointer', 'size_t']);
  return geGotAdd(name, cb);
}

function geGotPrctl(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'int', ['int', 'pointer', 'pointer', 'pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (opt, a1, a2, a3, a4) {
    let r = -1;
    try { r = geNum(fn(opt, a1, a2, a3, a4)); } catch (e) { return -1; }
    try {
      if (opt === 16 && a1 && !a1.isNull()) {
        const s = a1.readUtf8String(64) || '';
        if (s && GE_THREAD_NOISE.test(s)) a1.writeUtf8String('UnityThread'.slice(0, 15));
      }
    } catch (e) {}
    return r;
  }, 'int', ['int', 'pointer', 'pointer', 'pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function geGotPtrace(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'long', ['int', 'int', 'pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (req, pid, addr, data) {
    try { if (geNum(req) === 0) return 0; } catch (e) {}
    try { return geNum(fn(req, pid, addr, data)); } catch (e2) { return -1; }
  }, 'long', ['int', 'int', 'pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function gePortBlocked(port) {
  return (port >= 27040 && port <= 27060) ||
    port === 1234 || port === 4444 || port === 4445 || port === 5037 || port === 5038 || port === 5039 ||
    port === 5554 || port === 5555 || port === 5556 || port === 5557 || port === 5558 ||
    port === 8700 || port === 9222 || port === 12345 || port === 23946 || port === 31337;
}

function geBlockedSockAddr(addr) {
  try {
    if (!addr || addr.isNull()) return false;
    const fam = addr.readU16();
    if (fam !== 2 && fam !== 10) return false;
    const port = (addr.add(2).readU8() << 8) | addr.add(3).readU8();
    if (!gePortBlocked(port)) return false;
    if (fam === 2) return addr.add(4).readU8() === 127;
    let zero = true;
    for (let i = 0; i < 15; i++) if (addr.add(8 + i).readU8() !== 0) { zero = false; break; }
    if (zero && addr.add(23).readU8() === 1) return true;
    let pz = true;
    for (let i = 0; i < 10; i++) if (addr.add(8 + i).readU8() !== 0) { pz = false; break; }
    if (pz) {
      const b10 = addr.add(18).readU8(), b11 = addr.add(19).readU8();
      if (((b10 === 0 && b11 === 0) || (b10 === 0xff && b11 === 0xff)) && addr.add(20).readU8() === 127) return true;
    }
    return false;
  } catch (e) { return false; }
}

function geGotConnect(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'int', ['int', 'pointer', 'uint']);
  if (!fn) return null;
  const cb = new NativeCallback(function (fd, addr, len) {
    if (geBlockedSockAddr(addr)) return -1;
    try { return geNum(fn(fd, addr, len)); } catch (e2) { return -1; }
  }, 'int', ['int', 'pointer', 'uint']);
  return geGotAdd(name, cb);
}

let geFalseReq = null;
function geFalsePath() {
  if (!geFalseReq) geFalseReq = Memory.allocUtf8String('/system/bin/false');
  return geFalseReq;
}

function geGotArgvRoot(argvPtr) {
  try {
    if (!argvPtr || argvPtr.isNull()) return false;
    const sz = Process.pointerSize;
    for (let i = 0; i < 4; i++) {
      const a = argvPtr.add(sz * i).readPointer();
      if (!a || a.isNull()) break;
      const s = a.readUtf8String(1024) || '';
      if (s && geIsRootCmd(s, 0)) return true;
    }
  } catch (e) {}
  return false;
}

function geGotShell(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const isPopen = name === 'popen';
  const fn = geGotFn(name, isPopen ? 'pointer' : 'int', isPopen ? ['pointer', 'pointer'] : ['pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (a0, a1) {
    let cmd = a0;
    try {
      if (a0 && !a0.isNull() && !geIsInternal() && !gePropBusy) {
        const s = a0.readUtf8String(4096) || '';
        if (s) {
          if (geIsRootCmd(s, 0)) cmd = geFalsePath();
          else {
            const fake = geFakeCmd(s);
            if (fake) cmd = geCStr(fake);
          }
        }
      }
    } catch (e) {}
    try { return isPopen ? fn(cmd, a1) : fn(cmd); }
    catch (e2) { return isPopen ? ptr(0) : -1; }
  }, isPopen ? 'pointer' : 'int', isPopen ? ['pointer', 'pointer'] : ['pointer']);
  return geGotAdd(name, cb);
}

function geGotExec(name, ret, types, pathIdx, argvIdx) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, ret, types);
  if (!fn) return null;
  const n = types.length;
  const cb = new NativeCallback(function (a0, a1, a2, a3, a4, a5) {
    const a = [a0, a1, a2, a3, a4, a5];
    try {
      if (!geIsInternal()) {
        const p = a[pathIdx];
        if (p && !p.isNull()) {
          const s = p.readUtf8String(1024) || '';
          if (GE_ROOT_EXE.test(s) || (argvIdx >= 0 && geGotArgvRoot(a[argvIdx]))) a[pathIdx] = geFalsePath();
        }
      }
      if (n === 2) return fn(a[0], a[1]);
      if (n === 3) return fn(a[0], a[1], a[2]);
      if (n === 4) return fn(a[0], a[1], a[2], a[3]);
      if (n === 5) return fn(a[0], a[1], a[2], a[3], a[4]);
      return fn(a[0], a[1], a[2], a[3], a[4], a[5]);
    } catch (e) {
      try {
        if (n === 2) return fn(a0, a1);
        if (n === 3) return fn(a0, a1, a2);
        if (n === 4) return fn(a0, a1, a2, a3);
        if (n === 5) return fn(a0, a1, a2, a3, a4);
        return fn(a0, a1, a2, a3, a4, a5);
      } catch (e2) { return -1; }
    }
  }, ret, types);
  return geGotAdd(name, cb);
}

function geGotSyscall(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'long', ['pointer', 'pointer', 'pointer', 'pointer', 'pointer', 'pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (p0, p1, p2, p3, p4, p5, p6) {
    try {
      if (geIsInternal()) return geNum(fn(p0, p1, p2, p3, p4, p5, p6));
      const nr = gePtrInt(p0);
      const a = [p0, p1, p2, p3, p4, p5, p6];
      if (nr === 203 && geBlockedSockAddr(a[2])) return -1;
      if (nr === 221 || nr === 281) {
        const pi = nr === 221 ? 1 : 2;
        const ai = nr === 221 ? 2 : 3;
        const pp = a[pi];
        if (pp && !pp.isNull()) {
          const s = pp.readUtf8String(1024) || '';
          if (GE_ROOT_EXE.test(s) || geGotArgvRoot(a[ai])) a[pi] = geFalsePath();
        }
      } else if (nr === 56 || nr === 48 || nr === 439 || nr === 437 || nr === 78 || nr === 79 || nr === 291) geGotSwap(a, 2);
      const r = geNum(fn(a[0], a[1], a[2], a[3], a[4], a[5], a[6]));
      if (nr === 78 && r > 0 && a[3] && !a[3].isNull()) {
        const cap = gePtrInt(a[4]);
        if (cap > 1) {
          const s = a[3].readUtf8String(Math.min(r, cap));
          if (s && (GE_NOISE.test(s) || geHidePath(s) || (GE_LEVEL >= 2 && s.indexOf('/memfd:') >= 0))) {
            let fake = '/dev/null';
            if (fake.length > cap - 1) fake = fake.slice(0, cap - 1);
            if (fake.length) {
              a[3].writeUtf8String(fake);
              return fake.length;
            }
          }
        }
      }
      return r;
    } catch (e) { return -1; }
  }, 'long', ['pointer', 'pointer', 'pointer', 'pointer', 'pointer', 'pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function geGotPropGet(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'int', ['pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (namePtr, buf) {
    let key = '';
    try { if (namePtr && !namePtr.isNull()) key = namePtr.readUtf8String() || ''; } catch (e) {}
    let n = 0;
    try { n = geNum(fn(namePtr, buf)); } catch (e) { return 0; }
    try {
      if (key) {
        let real = '';
        if (n > 0 && buf && !buf.isNull()) real = buf.readUtf8String(Math.min(n, 4096)) || '';
        const v = gePropFake(key, real);
        if (v !== null) {
          if (buf && !buf.isNull()) buf.writeUtf8String(v);
          return v.length;
        }
      }
    } catch (e) {}
    return n;
  }, 'int', ['pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function geGotPropFind(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'pointer', ['pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (namePtr) {
    try {
      if (namePtr && !namePtr.isNull()) {
        const k = namePtr.readUtf8String() || '';
        if (!Object.prototype.hasOwnProperty.call(GE_PROPS, k) && GE_PROP_NOISE.test(k)) return ptr(0);
      }
      return fn(namePtr);
    } catch (e) { return ptr(0); }
  }, 'pointer', ['pointer']);
  return geGotAdd(name, cb);
}

function geGotPropRead(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'int', ['pointer', 'pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (pi, namePtr, valPtr) {
    let n = 0;
    try { n = geNum(fn(pi, namePtr, valPtr)); } catch (e) { return 0; }
    try {
      if (valPtr && !valPtr.isNull()) {
        let k = '';
        try { if (namePtr && !namePtr.isNull()) k = namePtr.readUtf8String() || ''; } catch (e) {}
        if (k) {
          let real = '';
          try { real = valPtr.readUtf8String() || ''; } catch (e) {}
          const v = gePropFake(k, real);
          if (v !== null) {
            valPtr.writeUtf8String(v);
            return String(v).length;
          }
        }
      }
    } catch (e) {}
    return n;
  }, 'int', ['pointer', 'pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function geGotPropReadCallback(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, 'void', ['pointer', 'pointer', 'pointer']);
  if (!fn) return null;
  const cb = new NativeCallback(function (pi, origCb, cookie) {
    try {
      if (!origCb || origCb.isNull()) { fn(pi, origCb, cookie); return; }
      const origFn = new NativeFunction(origCb, 'void', ['pointer', 'pointer', 'pointer', 'uint']);
      const ourCb = new NativeCallback(function (ck, nmPtr, valPtr, serial) {
        let called = false;
        try {
          let nm = '';
          try { if (nmPtr && !nmPtr.isNull()) nm = nmPtr.readUtf8String() || ''; } catch (e) {}
          let real = '';
          try { if (valPtr && !valPtr.isNull()) real = valPtr.readUtf8String() || ''; } catch (e) {}
          const fv = nm ? gePropFake(nm, real) : null;
          if (fv !== null) {
            const fake = Memory.allocUtf8String(fv);
            called = true;
            origFn(ck, nmPtr, fake, serial);
            return;
          }
        } catch (e) { if (called) return; }
        try { origFn(ck, nmPtr, valPtr, serial); } catch (e2) {}
      }, 'void', ['pointer', 'pointer', 'pointer', 'uint']);
      fn(pi, ourCb, cookie);
    } catch (e) {}
  }, 'void', ['pointer', 'pointer', 'pointer']);
  return geGotAdd(name, cb);
}

function geGotOne(name, ret, types, value) {
  if (geGotCbs[name]) return geGotCbs[name];
  const fn = geGotFn(name, ret, types);
  if (!fn) return null;
  const cb = new NativeCallback(function () { return value; }, ret, types);
  return geGotAdd(name, cb);
}

function geGotMakeCb(name) {
  if (geGotCbs[name]) return geGotCbs[name];
  switch (name) {
    case 'open': case 'open64': return geGotPath(name, 'int', ['pointer', 'int', 'int'], 0);
    case '__open_2': return geGotPath(name, 'int', ['pointer', 'int'], 0);
    case 'openat': case 'openat64': return geGotPath(name, 'int', ['int', 'pointer', 'int', 'int'], 1);
    case '__openat_2': case '__openat64_2': return geGotPath(name, 'int', ['int', 'pointer', 'int'], 1);
    case 'openat2': return geGotPath(name, 'int', ['int', 'pointer', 'pointer', 'size_t'], 1);
    case 'fopen': case 'fopen64': return geGotPath(name, 'pointer', ['pointer', 'pointer'], 0);
    case 'stat': case 'stat64': case 'lstat': case 'lstat64': return geGotPath(name, 'int', ['pointer', 'pointer'], 0);
    case 'statfs': case 'statfs64': case 'statvfs': case 'statvfs64': return geGotPath(name, 'int', ['pointer', 'pointer'], 0);
    case 'pthread_getname_np': return geGotThreadName(name);
    case '__xstat': case '__lxstat': return geGotPath(name, 'int', ['int', 'pointer', 'pointer'], 1);
    case 'fstatat': case 'fstatat64': return geGotPath(name, 'int', ['int', 'pointer', 'pointer', 'int'], 1);
    case 'statx': return geGotPath(name, 'int', ['int', 'pointer', 'int', 'uint', 'pointer'], 1);
    case 'access': return geGotPath(name, 'int', ['pointer', 'int'], 0);
    case 'faccessat': case 'faccessat2': return geGotPath(name, 'int', ['int', 'pointer', 'int', 'int'], 1);
    case 'opendir': return geGotPath(name, 'pointer', ['pointer'], 0);
    case 'scandir': return geGotScandir(name, 0, ['pointer', 'pointer', 'pointer', 'pointer']);
    case 'scandirat': return geGotScandir(name, 1, ['int', 'pointer', 'pointer', 'pointer', 'pointer']);
    case 'realpath': return geGotPath(name, 'pointer', ['pointer', 'pointer'], 0);
    case 'canonicalize_file_name': return geGotPath(name, 'pointer', ['pointer'], 0);
    case 'readlink': return geGotReadlink(name, 0, 1, 2, ['pointer', 'pointer', 'size_t']);
    case 'readlinkat': return geGotReadlink(name, 1, 2, 3, ['int', 'pointer', 'pointer', 'size_t']);
    case 'readdir': case 'readdir64': return geGotReaddir(name);
    case 'dl_iterate_phdr': return geGotDlIterate(name);
    case 'dlopen': return geGotPath(name, 'pointer', ['pointer', 'int'], 0);
    case 'dlsym': return geGotDlsym(name);
    case 'prctl': return geGotPrctl(name);
    case 'ptrace': return geGotPtrace(name);
    case 'connect': return geGotConnect(name);
    case 'system': case 'popen': return geGotShell(name);
    case 'execve': return geGotExec(name, 'int', ['pointer', 'pointer', 'pointer'], 0, 1);
    case 'execv': case 'execvp': case 'execvpe': return geGotExec(name, 'int', ['pointer', 'pointer'], 0, 1);
    case 'posix_spawn': case 'posix_spawnp': return geGotExec(name, 'int', ['pointer', 'pointer', 'pointer', 'pointer', 'pointer', 'pointer'], 1, 4);
    case 'syscall': return geGotSyscall(name);
    case '__system_property_get': return geGotPropGet(name);
    case '__system_property_find': return geGotPropFind(name);
    case '__system_property_read': return geGotPropRead(name);
    case '__system_property_read_callback': return geGotPropReadCallback(name);
    case 'security_getenforce': case 'selinux_status_getenforce': return geGotOne(name, 'int', [], 1);
    default: return null;
  }
}

function geGotHookModule(mod) {
  try {
    if (!mod || !mod.name) return;
    const name = String(mod.name);
    const path = String(mod.path || '');
    if (name.length < 4 || name.slice(-3) !== '.so') return;
    const inApp = path.indexOf('/data/app/') === 0 || path.indexOf('/data/user/') === 0 || path.indexOf('/data/data/') === 0;
    if (!inApp && name !== 'libil2cpp.so' && !/(?:anti|cheat|guard|security|protect|tamper|integrity|obfuscat|lck|tomahawk|gmw|game|nesec|tersafe|anogs|ace|shield|pandora)/i.test(name)) return;
    const key = String(mod.base) + '|' + name;
    if (geGotSeen[key]) return;
    let imps = [];
    try {
      if (typeof mod.enumerateImports === 'function') imps = mod.enumerateImports();
      else imps = Module.enumerateImports(name);
    } catch (e) { return; }
    if (!imps || !imps.length) return;
    geGotSeen[key] = true;
    for (let i = 0; i < imps.length; i++) {
      const imp = imps[i];
      if (!imp || !imp.name || !imp.slot) continue;
      let sym = String(imp.name);
      const at = sym.indexOf('@');
      if (at > 0) sym = sym.slice(0, at);
      const slot = imp.slot;
      if (slot.isNull && slot.isNull()) continue;
      const cb = geGotMakeCb(sym);
      if (!cb) continue;
      try {
        let oldProt = null;
        try { const qp = Memory.queryProtection(slot); if (qp) oldProt = qp; } catch (e) {}
        const orig = slot.readPointer();
        if (!Memory.protect(slot, Process.pointerSize, 'rw-')) continue;
        try {
          slot.writePointer(cb);
        } finally {
          if (oldProt) { try { Memory.protect(slot, Process.pointerSize, oldProt); } catch (e) {} }
        }
        if (orig) {
          if (!globalThis.__geGotRestore) globalThis.__geGotRestore = [];
          globalThis.__geGotRestore.push({ slot: slot, orig: orig, oldProt: oldProt });
        }
      } catch (e) {}
    }
  } catch (e) {}
}

function geInstallGotHooks() {
  if (geMissingPtr === null) geMissingPtr = Memory.allocUtf8String('/ge-missing-7f3a');
  if (geSelfExePtr === null) geSelfExePtr = Memory.allocUtf8String('/proc/self/exe');
  const one = function (m) { try { geGotHookModule(m); } catch (e) {} };
  try {
    const ms = Process.enumerateModules();
    for (let i = 0; i < ms.length; i++) one(ms[i]);
  } catch (e) {}
  try {
    if (Process.attachModuleObserver) {
      globalThis.__geModObs = Process.attachModuleObserver({
        onAdded: function (m) { one(m); },
        onRemoved: function (m) {}
      });
    }
  } catch (e) {}
  try {
    if (!globalThis.__geGotPoll) {
      globalThis.__geGotPoll = setInterval(function () {
        try {
          const ms = Process.enumerateModules();
          for (let i = 0; i < ms.length; i++) one(ms[i]);
        } catch (e) {}
      }, 120);
    }
  } catch (e) {}
}

function geInstallHooks() {
  if (geMissingPtr === null) geMissingPtr = Memory.allocUtf8String('/ge-missing-7f3a');
  if (geSelfExePtr === null) geSelfExePtr = Memory.allocUtf8String('/proc/self/exe');
  const hooks = [
    ['open', 0], ['open64', 0], ['__open_2', 0],
    ['openat', 1], ['openat64', 1], ['__openat_2', 1], ['__openat64_2', 1], ['openat2', 1],
    ['fopen', 0], ['fopen64', 0],
    ['stat', 0], ['stat64', 0], ['lstat', 0], ['lstat64', 0],
    ['statfs', 0], ['statfs64', 0], ['statvfs', 0], ['statvfs64', 0],
    ['__xstat', 1], ['__lxstat', 1], ['fstatat64', 1],
    ['access', 0], ['faccessat', 1], ['faccessat2', 1],
    ['fstatat', 1], ['statx', 1],
    ['readlink', 0], ['readlinkat', 1],
    ['opendir', 0], ['scandir', 0], ['scandirat', 1],
    ['realpath', 0], ['canonicalize_file_name', 0]
  ];
  for (const h of hooks) gePathHook(h[0], h[1]);
  geHookSyscall();
  geHookReadlink();
  geHookProps();
  geHookPropFind();
  geHookPropRead();
  geHookPropCallback();
  geHookSelinux();
  geHookReaddir();
  geHookThreadName();
  geHookPrctl();
  geHookPtrace();
  geHookExec();
}

// Java streams do not go through the game's GOT, so redirect hidden and proc
// files to the guard's scrubbed copies before Java opens them.
function geProcRedirect(p) {
  try {
    if (geIsInternal()) return null;
    const s = String(p || '');
    if (!s) return null;
    if (geHidePath(s)) return '/ge-missing-7f3a';
    if (s.indexOf('/proc/') !== 0 && s !== '/etc/mtab' && s !== '/sys/fs/selinux/enforce') return null;
    if (s === '/sys/fs/selinux/enforce') {
      if (!geEnforcePtr) geEnforcePtr = geTmpPtr('enforce', '1\n');
      return geEnforcePtr ? geBase() + '/.genforce' : '/ge-missing-7f3a';
    }
    if (geProcPath(s, 'maps')) { if (!geMapsPtr) geEnsureScrub(); return geMapsPtr ? geMapsTmp : null; }
    if (geProcPath(s, 'smaps')) { if (!geSmapsPtr) geEnsureScrub(); return geSmapsPtr ? geSmapsTmp : null; }
    if (geProcPath(s, 'status')) { if (!geStatusPtr) geEnsureScrub(); return geStatusPtr ? geStatusTmp : null; }
    if (s === '/etc/mtab' || geProcPath(s, 'mounts')) { if (!geMountsPtr) geEnsureScrub(); return geMountsPtr ? geMountsTmp : null; }
    if (geProcPath(s, 'mountinfo')) { if (!geMountInfoPtr) geEnsureScrub(); return geMountInfoPtr ? geMountInfoTmp : null; }
    const otherView = geProcScrubPath(s);
    if (otherView) return otherView;
    if (/^\/proc\/(?:self|thread-self|\d+)\/net\/unix$|^\/proc\/net\/unix$/.test(s)) { if (!geUnixPtr) geEnsureScrub(); return geUnixPtr ? geUnixTmp : null; }
    if (/^\/proc\/(?:self|thread-self|\d+)\/net\/tcp6$|^\/proc\/net\/tcp6$/.test(s)) { if (!geTcp6Ptr) geEnsureScrub(); return geTcp6Ptr ? geTcp6Tmp : null; }
    if (/^\/proc\/(?:self|thread-self|\d+)\/net\/tcp$|^\/proc\/net\/tcp$/.test(s)) { if (!geTcpPtr) geEnsureScrub(); return geTcpPtr ? geTcpTmp : null; }
  } catch (e) {}
  return null;
}

function geJavaFileHooks() {
  const File = Java.use('java.io.File');
  const hide = function (p) {
    try { if (geIsInternal()) return false; return typeof p === 'string' && geHidePath(p); } catch (e) { return false; }
  };
  const hideName = function (n) {
    try { if (geIsInternal()) return false; return typeof n === 'string' && (GE_HIDE_PATH.test(n) || GE_ROOT_PKG_RE.test(n)); } catch (e) { return false; }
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
  // Filtered listing overloads. Hidden names must be removed before the
  // caller's filter runs, or the filter callback still sees su and magisk.
  try {
    const oListF = File.list.overload('java.io.FilenameFilter');
    oListF.implementation = function (filter) {
      const p = String(this.getAbsolutePath());
      if (hide(p)) return null;
      const raw = File.list.overload().call(this);
      if (raw === null) return null;
      try {
        const clean = [];
        for (let i = 0; i < raw.length; i++) {
          const n = String(raw[i]);
          if (!hideName(n) && !hide(p + '/' + n)) clean.push(n);
        }
        const a = [];
        for (let i = 0; i < clean.length; i++) {
          if (filter && !filter.accept(this, clean[i])) continue;
          a.push(clean[i]);
        }
        if (a.length === raw.length) return raw;
        return Java.array('java.lang.String', a);
      } catch (e) { return raw; }
    };
  } catch (e) {}
  try {
    const oListFilesFF = File.listFiles.overload('java.io.FileFilter');
    oListFilesFF.implementation = function (filter) {
      const p = String(this.getAbsolutePath());
      if (hide(p)) return null;
      const raw = File.listFiles.overload().call(this);
      if (raw === null) return null;
      try {
        const clean = [];
        for (let i = 0; i < raw.length; i++) {
          const f = raw[i];
          const fp = String(f.getAbsolutePath());
          if (!hide(fp) && !hideName(String(f.getName()))) clean.push(f);
        }
        const a = [];
        for (let i = 0; i < clean.length; i++) {
          if (filter && !filter.accept(clean[i])) continue;
          a.push(clean[i]);
        }
        if (a.length === raw.length) return raw;
        try { return Java.array('java.io.File', a); } catch (e) { return raw; }
      } catch (e) { return raw; }
    };
  } catch (e) {}
  try {
    const oListFilesNF = File.listFiles.overload('java.io.FilenameFilter');
    oListFilesNF.implementation = function (filter) {
      const p = String(this.getAbsolutePath());
      if (hide(p)) return null;
      const raw = File.listFiles.overload().call(this);
      if (raw === null) return null;
      try {
        const clean = [];
        for (let i = 0; i < raw.length; i++) {
          const f = raw[i];
          const fp = String(f.getAbsolutePath());
          if (!hide(fp) && !hideName(String(f.getName()))) clean.push(f);
        }
        const a = [];
        for (let i = 0; i < clean.length; i++) {
          if (filter && !filter.accept(this, String(clean[i].getName()))) continue;
          a.push(clean[i]);
        }
        if (a.length === raw.length) return raw;
        try { return Java.array('java.io.File', a); } catch (e) { return raw; }
      } catch (e) { return raw; }
    };
  } catch (e) {}
  // Android 8+ java.nio.file.Files calls do not go through java.io.File.
  try {
    const Files = Java.use('java.nio.file.Files');
    const hideP = function (p) {
      try { if (geIsInternal()) return false; return p !== null && geHidePath(String(p.toString())); } catch (e) { return false; }
    };
    const lo = '[Ljava.nio.file.LinkOption;';
    try {
      const ex = Files.exists.overload('java.nio.file.Path', lo);
      ex.implementation = function (p, o) {
        if (hideP(p)) return false;
        try { return ex.call(Files, p, o); } catch (e) { return false; }
      };
    } catch (e) {}
    try {
      const nx = Files.notExists.overload('java.nio.file.Path', lo);
      nx.implementation = function (p, o) {
        if (hideP(p)) return true;
        try { return nx.call(Files, p, o); } catch (e) { return true; }
      };
    } catch (e) {}
    try {
      const isd = Files.isDirectory.overload('java.nio.file.Path', lo);
      isd.implementation = function (p, o) {
        if (hideP(p)) return false;
        try { return isd.call(Files, p, o); } catch (e) { return false; }
      };
    } catch (e) {}
    try {
      const isf = Files.isRegularFile.overload('java.nio.file.Path', lo);
      isf.implementation = function (p, o) {
        if (hideP(p)) return false;
        try { return isf.call(Files, p, o); } catch (e) { return false; }
      };
    } catch (e) {}
    try {
      const ir = Files.isReadable.overload('java.nio.file.Path');
      ir.implementation = function (p) {
        if (hideP(p)) return false;
        try { return ir.call(Files, p); } catch (e) { return false; }
      };
      const ix = Files.isExecutable.overload('java.nio.file.Path');
      ix.implementation = function (p) {
        if (hideP(p)) return false;
        try { return ix.call(Files, p); } catch (e) { return false; }
      };
      const iw = Files.isWritable.overload('java.nio.file.Path');
      iw.implementation = function (p) {
        if (hideP(p)) return false;
        try { return iw.call(Files, p); } catch (e) { return false; }
      };
      const fsz = Files.size.overload('java.nio.file.Path');
      fsz.implementation = function (p) {
        if (hideP(p)) return 0;
        return fsz.call(Files, p);
      };
    } catch (e) {}
  } catch (e) {}
  // Stream reads of hidden root files and of proc files get the missing path
  // or the scrubbed guard copy instead.
  try {
    const FIS = Java.use('java.io.FileInputStream');
    const c1 = FIS[GE_DOLLAR + 'init'].overload('java.io.File');
    c1.implementation = function (f) {
      let r = null;
      try { if (f !== null) r = geProcRedirect(String(f.getAbsolutePath())); } catch (e) {}
      return r ? c1.call(this, File[GE_DOLLAR + 'new'](r)) : c1.call(this, f);
    };
    const c2 = FIS[GE_DOLLAR + 'init'].overload('java.lang.String');
    c2.implementation = function (s) {
      let r = null;
      try { r = geProcRedirect(String(s)); } catch (e) {}
      return r ? c2.call(this, r) : c2.call(this, s);
    };
  } catch (e) {}
  try {
    const RAF = Java.use('java.io.RandomAccessFile');
    const r1 = RAF[GE_DOLLAR + 'init'].overload('java.io.File', 'java.lang.String');
    r1.implementation = function (f, mode) {
      let r = null;
      try { if (f !== null) r = geProcRedirect(String(f.getAbsolutePath())); } catch (e) {}
      return r ? r1.call(this, File[GE_DOLLAR + 'new'](r), mode) : r1.call(this, f, mode);
    };
    const r2 = RAF[GE_DOLLAR + 'init'].overload('java.lang.String', 'java.lang.String');
    r2.implementation = function (s, mode) {
      let r = null;
      try { r = geProcRedirect(String(s)); } catch (e) {}
      return r ? r2.call(this, r, mode) : r2.call(this, s, mode);
    };
  } catch (e) {}
  try {
    const FR = Java.use('java.io.FileReader');
    const f1 = FR[GE_DOLLAR + 'init'].overload('java.io.File');
    f1.implementation = function (f) {
      let r = null;
      try { if (f !== null) r = geProcRedirect(String(f.getAbsolutePath())); } catch (e) {}
      return r ? f1.call(this, File[GE_DOLLAR + 'new'](r)) : f1.call(this, f);
    };
    const f2 = FR[GE_DOLLAR + 'init'].overload('java.lang.String');
    f2.implementation = function (s) {
      let r = null;
      try { r = geProcRedirect(String(s)); } catch (e) {}
      return r ? f2.call(this, r) : f2.call(this, s);
    };
  } catch (e) {}
  try {
    const NFiles = Java.use('java.nio.file.Files');
    const Paths = Java.use('java.nio.file.Paths');
    const pg = Paths.get.overload('java.lang.String', '[Ljava.lang.String;');
    const pathOf = function (r) {
      return pg.call(Paths, r, Java.array('java.lang.String', []));
    };
    try {
      const mb = NFiles.readAllBytes.overload('java.nio.file.Path');
      mb.implementation = function (p) {
        let r = null;
        try { r = geProcRedirect(String(p.toString())); } catch (e) {}
        return r ? mb.call(NFiles, pathOf(r)) : mb.call(NFiles, p);
      };
    } catch (e) {}
    try {
      const rl = NFiles.readAllLines.overload('java.nio.file.Path');
      rl.implementation = function (p) {
        let r = null;
        try { r = geProcRedirect(String(p.toString())); } catch (e) {}
        return r ? rl.call(NFiles, pathOf(r)) : rl.call(NFiles, p);
      };
    } catch (e) {}
    try {
      const oo = '[Ljava.nio.file.OpenOption;';
      const ni = NFiles.newInputStream.overload('java.nio.file.Path', oo);
      ni.implementation = function (p, opts) {
        let r = null;
        try { r = geProcRedirect(String(p.toString())); } catch (e) {}
        return r ? ni.call(NFiles, pathOf(r), opts) : ni.call(NFiles, p, opts);
      };
    } catch (e) {}
  } catch (e) {}
}

function geJavaPsHook() {
  const Runtime = Java.use('java.lang.Runtime');
  const BR = Java.use('java.io.BufferedReader');
  const ISR = Java.use('java.io.InputStreamReader');
  const JFile = Java.use('java.io.File');
  const FOS = Java.use('java.io.FileOutputStream');
  const scrubRe = /susfs|tricky_store|supolicy|libsupol|nohello|frida|gum-js|gumjs|linjector|unityext|libhook|gadget|re\.frida|\.fs\b|\.fi\b|\.gm\b|\.gps\b|\.gcmd|\.genviron|\.gminfo|\.gmounts|geps|ge-run-|ge-upload-|ge-part-|ge-tr-|magisk|kernelsu|ksunext|ksuwebui|\bksu\b|\bsu\b|kingroot|kingo\.root|superuser|supersu|sukernel|daemonsu|busybox|singularity|relapse|fugu|rootcloak|substrate|apatch|hidemyroot|luckypatcher|lackypatch|gameguardian|lucky\.patcher|sxbuIDfx|catch_\.me\.if|ksuwebui|\/data\/local\/tmp|\/data\/adb|\.ge-menu\.json|\.gsmaps|\.gmaps|\.gnuma|\.gstatus|\.gtcp|\.gunix|\.g(?:stat|tstatus|tcomm|pstatus)(?:-[0-9]+)*\b/i;
  const extraNoise = /susfs|tricky_store|supolicy|libsupol|nohello|ocularmigraine|golds\.script\.inj|ai\.venice\.goldeneyes|debug_ramdisk|one_root|ge_one|one\.sh|uar466|com\.singularity\.magisk|com\.lumi\.singularity|dev\.verlari\.relapse|singularity|relapse|sukernel|superuser|supersu|daemonsu|busybox|fugu|kugel_q2|ge_kugel|kugel|apatch|lsposed|edxposed|xposed|zygisk|shamiko|libriru/i;
  const isRootCmd = function (s) {
    return /\b(su|daemonsu|busybox|magisk|magiskhide|magisk32|magisk64|ksud|resetprop|superuser|supersu|supolicy|susfs|nohello|rezygisk|zygiskd|sukernel|singularity|singularityd|relapse|fugu|frida-server)\b/i.test(s);
  };
  const isScan = function (s) {
    return /\b(ps|top|pidof|ls|find|grep|which|mount|cat|command|su|daemonsu|busybox|magisk|ksud|getprop|getenforce|selinux)\b/.test(s) ||
      /\bpm\s+(list|path|dump|get-installer|get-install-source)\b|\bcmd\s+package\s+(list|path)\b/.test(s) ||
      /\/data\/local\/tmp|\/data\/adb|\/sys\/fs\/selinux|\/proc\/(self|[0-9]+)\/(maps|smaps|status|task|net|mountinfo|mounts|cmdline)|\/proc\/mounts\b|\/etc\/mtab\b/.test(s);
  };
  const quote = function (s) { return "'" + String(s).replace(/'/g, "'\\''") + "'"; };
  const toBytes = function (text) {
    const a = [];
    for (let i = 0; i < text.length; i++) a.push(text.charCodeAt(i) & 0xff);
    return Java.array('byte', a);
  };
  const scrub = function (text, cmd) {
    const c = String(cmd || '');
    const enforceFile = /\/sys\/fs\/selinux\/enforce/.test(c);
    const enforceCmd = /\bgetenforce\b/.test(c);
    const propCmd = /\bgetprop\b/.test(c);
    let propKey = '';
    if (propCmd) {
      const gm = c.match(/\bgetprop\b/g);
      if (gm && gm.length === 1) {
        const km = /\bgetprop\s+([A-Za-z0-9_.\-]+)\b/.exec(c);
        if (km) propKey = km[1];
      }
    }
    const lines = String(text).split('\n');
    const out = [];
    for (const l of lines) {
      if (!l) continue;
      if (/^TracerPid:/.test(l)) { out.push('TracerPid:\t0'); continue; }
      if (/\buid=0\b/.test(l) || /^Uid:\s+0\b/.test(l)) continue;
      if (scrubRe.test(l) || extraNoise.test(l)) continue;
      if (/\s0100007F:[0-9A-F]{4}\s/.test(l)) continue;
      if (/\s[0-9A-F]{8}:[0-9A-F]{4}\s+0100007F:[0-9A-F]{4}\s/.test(l)) continue;
      if (l.indexOf('00000000000000000000000001000000') >= 0 || l.indexOf('FFFF00000100007F') >= 0) continue;
      if (/:(69A2|69A3)\b/i.test(l)) continue;
      if (propCmd) {
        const eq = l.indexOf('=');
        if (eq > 0) {
          const pk = l.slice(0, eq);
          const fv = gePropFake(pk, l.slice(eq + 1));
          if (fv !== null) { out.push(pk + '=' + fv); continue; }
        } else if (propKey) {
          const fv = gePropFake(propKey, l);
          if (fv !== null) { out.push(fv); continue; }
        }
      }
      if (enforceCmd && /^\s*(Permissive|Enforcing)\s*$/.test(l)) { out.push('Enforcing'); continue; }
      if (enforceFile && /^\s*[01]\s*$/.test(l)) { out.push('1'); continue; }
      out.push(l);
    }
    return out.join('\n') + '\n';
  };
  const filtered = function (self, proc, cmd) {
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
        try { fo.write(toBytes(scrub(all, cmd))); } finally { try { fo.close(); } catch (e) {} }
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
    if (geIsInternal()) return oStr.call(this, cmd);
    const s = String(cmd);
    if (isRootCmd(s)) return oArr.call(this, ['sh', '-c', 'exit 1']);
    if (!isScan(s)) return oStr.call(this, cmd);
    const p = oStr.call(this, cmd);
    try { return filtered(this, p, s); } catch (e) { return p; }
  };
  oArr.implementation = function (cmd) {
    if (geIsInternal()) return oArr.call(this, cmd);
    let s = '';
    try {
      if (cmd && cmd.length !== undefined) {
        const bits = [];
        for (let i = 0; i < cmd.length; i++) bits.push(String(cmd[i]));
        s = bits.join(' ');
      }
    } catch (e) {}
    if (isRootCmd(s)) return oArr.call(this, ['sh', '-c', 'exit 1']);
    if (!isScan(s)) return oArr.call(this, cmd);
    const p = oArr.call(this, cmd);
    try { return filtered(this, p, s); } catch (e) { return p; }
  };
  // ProcessBuilder root checks go through the same scrub as Runtime.exec.
  try {
    const RT = Runtime.getRuntime();
    const PB = Java.use('java.lang.ProcessBuilder');
    const start0 = PB.start.overload();
    start0.implementation = function () {
      if (geIsInternal()) return start0.call(this);
      let s = '';
      try {
        const cmds = this.command();
        const bits = [];
        for (let i = 0; i < cmds.size(); i++) bits.push(String(cmds.get(i)));
        s = bits.join(' ');
      } catch (e) {}
      if (isRootCmd(s)) return oArr.call(RT, ['sh', '-c', 'exit 1']);
      const p = start0.call(this);
      if (!isScan(s)) return p;
      try { return filtered(RT, p, s); } catch (e) { return p; }
    };
  } catch (e) {}
}

function geJavaRootHooks() {
  const nfName = 'android.content.pm.PackageManager' + GE_DOLLAR + 'NameNotFoundException';
  try {
    const APM = Java.use('android.app.ApplicationPackageManager');
    const gp = APM.getPackageInfo.overload('java.lang.String', 'int');
    gp.implementation = function (name, flags) {
      const n = String(name);
      if (geHidePkg(n)) {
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
            if (!geHidePkg(n)) out.add(pi);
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
        if (geHidePkg(n)) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gp2.call(this, name, flags);
      };
    } catch (e) {}
    // Android 10+ adds VersionedPackage overloads that also name a package.
    try {
      const gv = APM.getPackageInfo.overload('android.content.pm.VersionedPackage', 'int');
      gv.implementation = function (vp, flags) {
        let n = '';
        try { n = String(vp.getPackageName()); } catch (e) {}
        if (geHidePkg(n)) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gv.call(this, vp, flags);
      };
    } catch (e) {}
    try {
      const fl = 'android.content.pm.PackageManager' + GE_DOLLAR + 'PackageInfoFlags';
      const gv2 = APM.getPackageInfo.overload('android.content.pm.VersionedPackage', fl);
      gv2.implementation = function (vp, flags) {
        let n = '';
        try { n = String(vp.getPackageName()); } catch (e) {}
        if (geHidePkg(n)) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gv2.call(this, vp, flags);
      };
    } catch (e) {}
    try {
      const gai = APM.getApplicationInfo.overload('java.lang.String', 'int');
      gai.implementation = function (name, flags) {
        const n = String(name);
        if (geHidePkg(n)) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gai.call(this, name, flags);
      };
    } catch (e) {}
    try {
      const fl = 'android.content.pm.PackageManager' + GE_DOLLAR + 'ApplicationInfoFlags';
      const gai2 = APM.getApplicationInfo.overload('java.lang.String', fl);
      gai2.implementation = function (name, flags) {
        const n = String(name);
        if (geHidePkg(n)) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gai2.call(this, name, flags);
      };
    } catch (e) {}
    try {
      const gu = APM.getPackageUid.overload('java.lang.String', 'int');
      gu.implementation = function (name, flags) {
        const n = String(name);
        if (geHidePkg(n)) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gu.call(this, name, flags);
      };
    } catch (e) {}
    try {
      const fl = 'android.content.pm.PackageManager' + GE_DOLLAR + 'PackageInfoFlags';
      const gu2 = APM.getPackageUid.overload('java.lang.String', fl);
      gu2.implementation = function (name, flags) {
        const n = String(name);
        if (geHidePkg(n)) {
          const NF = Java.use(nfName);
          throw NF[GE_DOLLAR + 'new'](n);
        }
        return gu2.call(this, name, flags);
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
            if (!geHidePkg(n)) out.add(pi);
          }
          return out;
        } catch (e) { return list; }
      };
    } catch (e) {}
    const filterApps = function (list) {
      try {
        const ArrayList = Java.use('java.util.ArrayList');
        const out = ArrayList[GE_DOLLAR + 'new']();
        for (let i = 0; i < list.size(); i++) {
          const ai = list.get(i);
          let n = '';
          try { n = String(ai.packageName.value); } catch (e) {}
          if (!geHidePkg(n)) out.add(ai);
        }
        return out;
      } catch (e) { return list; }
    };
    try {
      const ga = APM.getInstalledApplications.overload('int');
      ga.implementation = function (flags) {
        const list = ga.call(this, flags);
        try { return filterApps(list); } catch (e) { return list; }
      };
    } catch (e) {}
    try {
      const fl = 'android.content.pm.PackageManager' + GE_DOLLAR + 'ApplicationInfoFlags';
      const ga2 = APM.getInstalledApplications.overload(fl);
      ga2.implementation = function (flags) {
        const list = ga2.call(this, flags);
        try { return filterApps(list); } catch (e) { return list; }
      };
    } catch (e) {}
    // Launcher and intent queries can also list our package and cheat apps.
    try {
      const qf = function (list) {
        try {
          if (list === null || list === undefined) return list;
          const ArrayList = Java.use('java.util.ArrayList');
          const out = ArrayList[GE_DOLLAR + 'new']();
          for (let i = 0; i < list.size(); i++) {
            const it = list.get(i);
            let n = '';
            try { n = String(it.activityInfo.value.packageName.value); } catch (e) {}
            if (!geHidePkg(n)) out.add(it);
          }
          return out;
        } catch (e) { return list; }
      };
      const q1 = APM.queryIntentActivities.overload('android.content.Intent', 'int');
      q1.implementation = function (intent, flags) { return qf(q1.call(this, intent, flags)); };
      const rfl = 'android.content.pm.PackageManager' + GE_DOLLAR + 'ResolveInfoFlags';
      const q2 = APM.queryIntentActivities.overload('android.content.Intent', rfl);
      q2.implementation = function (intent, flags) { return qf(q2.call(this, intent, flags)); };
    } catch (e) {}
    const riPkg = function (r) {
      if (!r) return r;
      try {
        let n = '';
        try { n = String(r.activityInfo.value.packageName.value || ''); } catch (e) {}
        if (!n) { try { n = String(r.serviceInfo.value.packageName.value || ''); } catch (e) {} }
        if (n && geHidePkg(n)) return null;
      } catch (e) {}
      return r;
    };
    try {
      const glp = APM.getLaunchIntentForPackage.overload('java.lang.String');
      glp.implementation = function (name) {
        if (geHidePkg(String(name))) return null;
        return glp.call(this, name);
      };
      const gll = APM.getLeanbackLaunchIntentForPackage.overload('java.lang.String');
      gll.implementation = function (name) {
        if (geHidePkg(String(name))) return null;
        return gll.call(this, name);
      };
    } catch (e) {}
    try {
      const ra = APM.resolveActivity.overload('android.content.Intent', 'int');
      ra.implementation = function (intent, flags) { return riPkg(ra.call(this, intent, flags)); };
    } catch (e) {}
    try {
      const rfl2 = 'android.content.pm.PackageManager' + GE_DOLLAR + 'ResolveInfoFlags';
      const ra2 = APM.resolveActivity.overload('android.content.Intent', rfl2);
      ra2.implementation = function (intent, flags) { return riPkg(ra2.call(this, intent, flags)); };
    } catch (e) {}
  } catch (e) {}
}

// Filters hidden packages out of ActivityManager process, task and service lists.
function geJavaActivityHooks() {
  const filterList = function (list, nameOf) {
    try {
      if (list === null || list === undefined) return list;
      const ArrayList = Java.use('java.util.ArrayList');
      const out = ArrayList[GE_DOLLAR + 'new']();
      for (let i = 0; i < list.size(); i++) {
        const item = list.get(i);
        let n = '';
        try { n = String(nameOf(item) || ''); } catch (e) {}
        if (!geHidePkg(n)) out.add(item);
      }
      return out;
    } catch (e) { return list; }
  };
  try {
    const AM = Java.use('android.app.ActivityManager');
    try {
      const m = AM.getRunningAppProcesses.overload();
      m.implementation = function () {
        const list = m.call(this);
        return filterList(list, function (p) { return p.processName.value; });
      };
    } catch (e) {}
    try {
      const m = AM.getRunningTasks.overload('int');
      m.implementation = function (max) {
        const list = m.call(this, max);
        return filterList(list, function (t) {
          try {
            if (t.topActivity.value) return t.topActivity.value.getPackageName();
            if (t.baseActivity.value) return t.baseActivity.value.getPackageName();
          } catch (e) {}
          return '';
        });
      };
    } catch (e) {}
    try {
      const m = AM.getRunningServices.overload('int');
      m.implementation = function (max) {
        const list = m.call(this, max);
        return filterList(list, function (s) {
          try {
            if (s.service.value) return s.service.value.getPackageName();
            if (s.process.value) return s.process.value;
          } catch (e) {}
          return '';
        });
      };
    } catch (e) {}
    try {
      const m = AM.getRecentTasks.overload('int', 'int');
      m.implementation = function (max, flags) {
        const list = m.call(this, max, flags);
        return filterList(list, function (t) {
          try {
            if (t.topActivity.value) return t.topActivity.value.getPackageName();
            if (t.baseIntent.value) return t.baseIntent.value.getComponent().getPackageName();
          } catch (e) {}
          return '';
        });
      };
    } catch (e) {}
  } catch (e) {}
}

function geJavaSettingsHooks() {
  const zeroKey = function (key) {
    try {
      const k = String(key);
      return k === 'adb_enabled' || k === 'development_settings_enabled' || k === 'adb_wifi_enabled' || k === 'adb_wifi_port';
    } catch (e) { return false; }
  };
  const zero = function (clazz) {
    try {
      const cls = Java.use(clazz);
      try {
        const m3 = cls.getInt.overload('android.content.ContentResolver', 'java.lang.String', 'int');
        m3.implementation = function (cr, key, def) {
          try { if (zeroKey(key)) return 0; } catch (e) {}
          return m3.call(this, cr, key, def);
        };
      } catch (e) {}
      try {
        const m2 = cls.getInt.overload('android.content.ContentResolver', 'java.lang.String');
        m2.implementation = function (cr, key) {
          try { if (zeroKey(key)) return 0; } catch (e) {}
          return m2.call(this, cr, key);
        };
      } catch (e) {}
      try {
        const m4 = cls.getIntForUser.overload('android.content.ContentResolver', 'java.lang.String', 'int', 'int');
        m4.implementation = function (cr, key, def, user) {
          try { if (zeroKey(key)) return 0; } catch (e) {}
          return m4.call(this, cr, key, def, user);
        };
      } catch (e) {}
      try {
        const ms = cls.getString.overload('android.content.ContentResolver', 'java.lang.String');
        ms.implementation = function (cr, key) {
          try { if (zeroKey(key)) return '0'; } catch (e) {}
          return ms.call(this, cr, key);
        };
      } catch (e) {}
      try {
        const ml = cls.getLong.overload('android.content.ContentResolver', 'java.lang.String', 'long');
        ml.implementation = function (cr, key, def) {
          try { if (zeroKey(key)) return 0; } catch (e) {}
          return ml.call(this, cr, key, def);
        };
      } catch (e) {}
      try {
        const ml2 = cls.getLong.overload('android.content.ContentResolver', 'java.lang.String');
        ml2.implementation = function (cr, key) {
          try { if (zeroKey(key)) return 0; } catch (e) {}
          return ml2.call(this, cr, key);
        };
      } catch (e) {}
    } catch (e) {}
  };
  zero('android.provider.Settings' + GE_DOLLAR + 'Global');
  zero('android.provider.Settings' + GE_DOLLAR + 'Secure');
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
    try { Debug.waitingForDebugger.implementation = function () { return false; }; } catch (e) {}
  } catch (e) {}
  try {
    const Sys = Java.use('java.lang.System');
    const gp = Sys.getProperty.overload('java.lang.String');
    gp.implementation = function (key) {
      const k = String(key);
      const real = gp.call(this, key);
      const fv = gePropFake(k, real === null || real === undefined ? '' : String(real));
      if (fv !== null) return fv;
      return real;
    };
  } catch (e) {}
  try {
    const SEL = Java.use('android.os.SELinux');
    try { SEL.isSELinuxEnforced.implementation = function () { return true; }; } catch (e) {}
    try { SEL.isSELinuxEnabled.implementation = function () { return true; }; } catch (e) {}
  } catch (e) {}
}

// Games compare the installed signing certificate with the original signature
// saved inside the game (Gilla keeps one in GillaBuildStamp.json, other games
// keep a hash or compare Signature objects). A patched copy has a new key, so
// answer Signature and PackageManager calls with the original certificate that
// was read from the game's apk before rebuild. This runs for every game.
// Only the exact patched certificate is replaced, so other signatures stay.
function geJavaCertHooks() {
  try {
    if (GE_STORE_HEX.length < 32 || GE_STORE_HEX === GE_HEX) return;
    const patched = geBytes(GE_HEX);
    const store = geBytes(GE_STORE_HEX);
    const Sig = Java.use('android.content.pm.Signature');
    const mToBytes = Sig.toByteArray.overload();
    const raw = function (sig) {
      try { return mToBytes.call(sig); } catch (e) { return null; }
    };
    const isPatched = function (b) {
      try { return !!b && geSame(b, patched); } catch (e) { return false; }
    };
    let storeHash = 0;
    try {
      let h = 1;
      for (let i = 0; i < store.length; i++) h = (Math.imul(31, h) + (store[i] | 0)) | 0;
      storeHash = h;
    } catch (e) { storeHash = 0; }
    try { console.log('[ge] signature answer ready, store certificate ' + (GE_STORE_SHA ? 'and digest' : 'only')); } catch (e) {}
    mToBytes.implementation = function () {
      const b = mToBytes.call(this);
      try {
        if (isPatched(b)) {
          if (!globalThis.__geCertAnswered) {
            globalThis.__geCertAnswered = true;
            try { console.log('[ge] answered an app signature check with the store certificate'); } catch (e) {}
          }
          return geBytes(GE_STORE_HEX);
        }
      } catch (e) {}
      return b;
    };
    try {
      const mHash = Sig.hashCode.overload();
      mHash.implementation = function () {
        const r = mHash.call(this);
        try { if (isPatched(raw(this))) return storeHash; } catch (e) {}
        return r;
      };
    } catch (e) {}
    try {
      const mChars = Sig.toCharsString.overload();
      mChars.implementation = function () {
        const r = mChars.call(this);
        try {
          if (isPatched(raw(this))) {
            const s = String(r || '');
            const up = s.length > 0 && s === s.toUpperCase();
            return up ? GE_STORE_HEX.toUpperCase() : GE_STORE_HEX.toLowerCase();
          }
        } catch (e) {}
        return r;
      };
    } catch (e) {}
    try {
      const mToChars = Sig.toChars.overload();
      mToChars.implementation = function () {
        const r = mToChars.call(this);
        try {
          if (isPatched(raw(this))) return Java.array('char', GE_STORE_HEX.split(''));
        } catch (e) {}
        return r;
      };
    } catch (e) {}
    try {
      const mToChars2 = Sig.toChars.overload('[C', '[I');
      mToChars2.implementation = function (existing, outLen) {
        try {
          if (isPatched(raw(this))) {
            const hex = GE_STORE_HEX;
            const need = hex.length;
            let text = existing;
            if (text === null || text === undefined || text.length < need) text = Java.array('char', hex.split(''));
            else for (let i = 0; i < need; i++) text[i] = hex.charAt(i);
            if (outLen !== null && outLen !== undefined && outLen.length > 0) outLen[0] = need;
            return text;
          }
        } catch (e) {}
        return mToChars2.call(this, existing, outLen);
      };
    } catch (e) {}
    try {
      const mWrite = Sig.writeToParcel.overload('android.os.Parcel', 'int');
      mWrite.implementation = function (dest, flags) {
        try {
          if (isPatched(raw(this))) {
            const s = Sig[GE_DOLLAR + 'new'](store);
            if (s) return mWrite.call(s, dest, flags);
          }
        } catch (e) {}
        return mWrite.call(this, dest, flags);
      };
    } catch (e) {}
    try {
      const mEq = Sig.equals.overload('java.lang.Object');
      mEq.implementation = function (other) {
        try {
          if (other !== null && other !== undefined) {
            const nm = String(other.getClass().getName());
            if (nm === 'android.content.pm.Signature') {
              const a = raw(this);
              const b = raw(other);
              if (isPatched(a) || isPatched(b)) {
                const aa = isPatched(a) ? store : a;
                const bb = isPatched(b) ? store : b;
                if (geSame(aa, bb)) return true;
              }
            }
          }
        } catch (e) {}
        return mEq.call(this, other);
      };
    } catch (e) {}
    // PackageManager.hasSigningCertificate asks system_server, so it never sees
    // the Signature hooks above. Answer it for the store certificate itself.
    try {
      if (GE_STORE_SHA.length === 64) {
        const APM = Java.use('android.app.ApplicationPackageManager');
        const shaBytes = geBytes(GE_STORE_SHA);
        const mHas = APM.hasSigningCertificate.overload('java.lang.String', '[B', 'int');
        mHas.implementation = function (packageName, certificate, type) {
          try {
            if (String(packageName) === GE_PKG && certificate !== null && certificate !== undefined) {
              if (geSame(certificate, shaBytes) || geSame(certificate, store)) return true;
            }
          } catch (e) {}
          return mHas.call(this, packageName, certificate, type);
        };
        try {
          const JProcess = Java.use('android.os.Process');
          const mHas2 = APM.hasSigningCertificate.overload('int', '[B', 'int');
          mHas2.implementation = function (uid, certificate, type) {
            try {
              if (certificate !== null && certificate !== undefined && uid === JProcess.myUid()) {
                if (geSame(certificate, shaBytes) || geSame(certificate, store)) return true;
              }
            } catch (e) {}
            return mHas2.call(this, uid, certificate, type);
          };
        } catch (e) {}
      }
    } catch (e) {}
  } catch (e) {}
}

// A patched copy is sideloaded, so answer the app's own installer question
// with the store package that installed the original copy.
function geJavaInstallHooks() {
  try {
    const APM = Java.use('android.app.ApplicationPackageManager');
    try {
      const gi = APM.getInstallerPackageName.overload('java.lang.String');
      gi.implementation = function (name) {
        try { if (String(name) === GE_PKG) return 'com.oculus.horizon'; } catch (e) {}
        return gi.call(this, name);
      };
    } catch (e) {}
  } catch (e) {}
  try {
    const ISI = Java.use('android.content.pm.InstallSourceInfo');
    const names = ['getInstallerPackageName', 'getInitiatingPackageName', 'getOriginatingPackageName'];
    for (const nm of names) {
      try { ISI[nm].overload().implementation = function () { return 'com.oculus.horizon'; }; } catch (e) {}
    }
    try { ISI.getPackageSource.overload().implementation = function () { return 1; }; } catch (e) {}
  } catch (e) {}
}

function geJavaNetHooks() {
  try {
    const Sock = Java.use('java.net.Socket');
    const blocked = function (ep) {
      try {
        if (ep === null || ep === undefined) return false;
        if (!gePortBlocked(Number(ep.getPort()))) return false;
        const ad = ep.getAddress();
        return ad !== null && ad !== undefined && !!ad.isLoopbackAddress();
      } catch (e) { return false; }
    };
    const refuse = function () {
      const CE = Java.use('java.net.ConnectException');
      throw CE[GE_DOLLAR + 'new']('Connection refused');
    };
    const c1 = Sock.connect.overload('java.net.SocketAddress', 'int');
    c1.implementation = function (ep, timeout) {
      if (blocked(ep)) refuse();
      return c1.call(this, ep, timeout);
    };
    const c2 = Sock.connect.overload('java.net.SocketAddress');
    c2.implementation = function (ep) {
      if (blocked(ep)) refuse();
      return c2.call(this, ep);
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
      // attach in Frida 17 and crash the game on a later Java call. A repeat
      // live attach to the same process sets GE_JAVA to false: file and
      // property hooks stay on. The first attach and patched copies keep all.
      try { geJavaFileHooks(); } catch (e) {}
      try { if (GE_JAVA) geJavaCertHooks(); } catch (e) {}
      try { if (GE_JAVA) geJavaPsHook(); } catch (e) {}
      try {
        if (GE_JAVA) {
          geJavaRootHooks();
          globalThis.__geGuardJavaRoot = true;
        }
      } catch (e) {}
      try { if (GE_JAVA) geJavaInstallHooks(); } catch (e) {}
      try { if (GE_JAVA) geJavaActivityHooks(); } catch (e) {}
      try { geJavaBuildHooks(); } catch (e) {}
      try { geJavaSettingsHooks(); } catch (e) {}
      try { if (GE_JAVA) geJavaNetHooks(); } catch (e) {}
      // Java is ready now, so build the scrubbed proc files at once.
      try { geScrubProc(); } catch (e) {}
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
    const wants = [];
    if (GE_HEX.length >= 32) wants.push(geBytes(GE_HEX));
    if (GE_STORE_HEX.length >= 32) wants.push(geBytes(GE_STORE_HEX));
    const got = [];
    if (si.hasMultipleSigners()) {
      const arr = si.getApkContentsSigners();
      for (let i = 0; i < arr.length; i++) got.push(arr[i].toByteArray());
    } else {
      const hist = si.getSigningCertificateHistory();
      for (let i = 0; i < hist.length; i++) got.push(hist[i].toByteArray());
    }
    for (const g of got) {
      for (const w of wants) if (geSame(w, g)) return true;
    }
    return false;
  } catch (e) {
    return true;
  }
}

function geCheck() {
  try {
    // Live attach does not install the certificate hooks, so the installed
    // copy is the stock one there and there is nothing to compare.
    if (GE_JAVA && !geCertOk()) console.log('[ge] signature does not match the store copy');
  } catch (e) {}
}

// dll loader: native mod libraries embedded in the patched apk. They load
// once the game engine is up, the way MelonLoader loads mods after start.
let geModsStarted = false;
function geModsEngine() {
  try {
    for (let i = 0; i < GE_MODS_WAIT.length; i++) {
      if (Process.findModuleByName(GE_MODS_WAIT[i])) return GE_MODS_WAIT[i];
    }
  } catch (e) {}
  return '';
}

// Raw dlopen does not run JNI_OnLoad. A mod that asks for the Java VM in
// JNI_OnLoad gets one call here, the same way System.loadLibrary would do.
function geJniInit(modName) {
  try {
    const m = Process.findModuleByName(modName);
    if (!m) return '';
    let p = null;
    try { p = m.findExportByName('JNI_OnLoad'); } catch (e) {}
    if (!p) { try { p = Module.findExportByName(modName, 'JNI_OnLoad'); } catch (e) {} }
    if (!p) {
      try {
        const ex = m.enumerateExports();
        for (let i = 0; i < ex.length; i++) {
          if (ex[i] && ex[i].name === 'JNI_OnLoad' && ex[i].address) { p = ex[i].address; break; }
        }
      } catch (e) {}
    }
    if (!p || p.isNull()) return '';
    let get = null;
    try { get = geExport('JNI_GetCreatedJavaVMs'); } catch (e) {}
    if (!get) {
      try {
        const art = Process.getModuleByName('libart.so');
        get = art.findExportByName('JNI_GetCreatedJavaVMs');
      } catch (e) {}
    }
    if (!get) return 'JNI_OnLoad skipped: JavaVM lookup unavailable';
    const vm = Memory.alloc(Process.pointerSize);
    const n = Memory.alloc(4);
    vm.writePointer(ptr(0));
    n.writeS32(0);
    const r = new NativeFunction(get, 'int', ['pointer', 'int', 'pointer'])(vm, 1, n);
    const jvm = vm.readPointer();
    if (r !== 0 || n.readS32() < 1 || jvm.isNull()) return 'JNI_OnLoad skipped: JavaVM not found';
    const res = new NativeFunction(p, 'int', ['pointer', 'pointer'])(jvm, ptr(0));
    if (res === -1) return 'JNI_OnLoad failed';
    return '';
  } catch (e) { return 'JNI_OnLoad error: ' + String(e).slice(0, 200); }
}

function geModsLoad(engine) {
  let dir = '';
  try {
    const AT = Java.use('android.app.ActivityThread');
    const app = AT.currentApplication();
    if (app !== null) {
      const info = app.getApplicationInfo();
      const d = info.nativeLibraryDir.value;
      if (d) dir = String(d);
    }
  } catch (e) {}
  if (!dir) {
    try {
      const m = Process.findModuleByName('libunityext.so');
      if (m && m.path) dir = m.path.replace(/\/[^\/]+$/, '');
    } catch (e) {}
  }
  if (!dir) {
    try { console.log('[ge] dll loader: native library folder not found; trying system load'); } catch (e) {}
  }
  try { geScrubProc(); } catch (e) {}
  const errText = function (e) { try { return String(e).slice(0, 300); } catch (e2) { return 'unknown error'; } };
  let ok = 0, failed = 0;
  for (let i = 0; i < GE_MODS.length; i++) {
    const name = GE_MODS[i];
    const path = dir ? dir + '/lib' + name + '.so' : '';
    let loaded = false;
    let first = '';
    let second = '';
    let jniNote = '';
    // Log before the load too, so a mod that crashes the game in its
    // constructor is named as the last line in logcat.
    try { console.log('[ge] dll loading ' + name); } catch (e) {}
    // Module.load runs dlopen from the gadget, which shares the game's
    // linker namespace. The Java fallbacks use the app class loader path.
    if (dir) {
      try {
        geWithInternal(function () { Module.load(path); });
        loaded = true;
        jniNote = geJniInit('lib' + name + '.so');
      } catch (e) {
        first = errText(e);
      }
    }
    if (!loaded) {
      try {
        geWithInternal(function () {
          const S = Java.use('java.lang.System');
          S.loadLibrary(name);
        });
        loaded = true;
      } catch (e2) {
        second = errText(e2);
      }
    }
    if (!loaded && path) {
      try {
        geWithInternal(function () {
          const S = Java.use('java.lang.System');
          S.load(path);
        });
        loaded = true;
      } catch (e3) {
        second = (second ? second + ' | ' : '') + errText(e3);
      }
    }
    if (loaded) {
      ok++;
      // Refresh the spoofed proc views now, so this library is hidden before
      // the next mod or game check reads them.
      try { geScrubProc(); } catch (e) {}
      try { console.log('[ge] dll loaded ' + name + (engine ? ' after ' + engine : '') + (jniNote ? ' (' + jniNote + ')' : '')); } catch (e) {}
    } else {
      failed++;
      try { console.log('[ge] dll failed ' + name + ': ' + (first ? first + ' | ' : '') + second); } catch (e) {}
    }
  }
  try { geScrubProc(); } catch (e) {}
  try { console.log('[ge] dll loader done, ' + ok + ' of ' + GE_MODS.length + (failed ? ' (' + failed + ' failed)' : '')); } catch (e) {}
}

function geModsReady() {
  try {
    const d = geExport('il2cpp_domain_get');
    if (!d) return false;
    const dom = new NativeFunction(d, 'pointer', [])();
    if (dom.isNull()) return false;
    // The domain exists before il2cpp_init finishes; wait until the game
    // assemblies are listed so class lookups in a dll constructor work.
    const a = geExport('il2cpp_domain_get_assemblies');
    if (a) {
      const fn = new NativeFunction(a, 'pointer', ['pointer', 'pointer']);
      const cnt = Memory.alloc(Process.pointerSize);
      cnt.writeULong(0);
      fn(dom, cnt);
      if (cnt.readULong().toNumber() < 1) return false;
    }
    return true;
  } catch (e) { return false; }
}

function geLoadMods() {
  if (geModsStarted || GE_MODS.length === 0) return;
  geModsStarted = true;
  const start = Date.now();
  let engineAt = 0;
  let readyAt = 0;
  let hasApi = false;
  let hasListApi = false;
  const step = function () {
    const engine = geModsEngine();
    if (engine && !engineAt) engineAt = Date.now();
    const now = Date.now();
    const seenFor = now - (engineAt || start);
    let go = false;
    if (engine === 'libil2cpp.so') {
      if (!hasApi) {
        try {
          hasApi = !!geExport('il2cpp_domain_get');
          hasListApi = !!geExport('il2cpp_domain_get_assemblies');
        } catch (e) {}
      }
      if (!readyAt && geModsReady()) readyAt = now;
      if (readyAt && now - readyAt >= 1000) go = true;
      if (!go) {
        // Do not load a mod into a half-started IL2CPP domain: a
        // constructor that calls engine functions there can crash the game.
        // When the game lists assemblies, a domain that never finishes is
        // skipped instead of forced. A game that hides its IL2CPP exports
        // gets a best-effort load after a short wait.
        if (hasApi && hasListApi) {
          if (seenFor > 45000) {
            try { console.log('[ge] dll loader: IL2CPP did not finish starting; dll mods were not loaded to keep the game safe'); } catch (e) {}
            return;
          }
        } else if (seenFor > 15000) {
          go = true;
        }
      }
    } else if (engine) {
      if (seenFor > 2000) go = true;
    } else if (now - start > 30000) {
      go = true;
      try { console.log('[ge] dll loader: engine library not seen, loading dlls anyway'); } catch (e) {}
    }
    if (!go) { setTimeout(step, 250); return; }
    try {
      geModsLoad(engine);
    } catch (e) {
      try { console.log('[ge] dll loader failed: ' + e); } catch (e2) {}
    }
  };
  setTimeout(step, 300);
}

// live script channel: the app writes a new preset here over wireless debugging
const GE_LIVE = '/sdcard/Android/data/' + GE_PKG + '/files/.ge-live.js';
const geLiveBase = {};
(function () { try { for (const k of Object.keys(globalThis)) geLiveBase[k] = true; } catch (e) {} })();
let geLiveLast = null;
let geLiveBad = '';
function geLiveMenusNow() {
  const out = [];
  try {
    for (const k of Object.keys(globalThis)) {
      if (geLiveBase[k]) continue;
      const v = globalThis[k];
      if (v && (typeof v === 'object' || typeof v === 'function') && typeof v.dispose === 'function') out.push({ key: k, obj: v });
    }
  } catch (e) {}
  return out;
}
function geLiveDispose() {
  const list = geLiveMenusNow();
  for (const h of list) {
    try {
      if (globalThis[h.key] === h.obj) h.obj.dispose();
    } catch (e) {}
    try {
      if (globalThis[h.key] === h.obj || globalThis[h.key] === null) delete globalThis[h.key];
    } catch (e) {}
  }
}
function geLiveSwap(text) {
  let fn = null;
  try { fn = new Function(text); } catch (e) {
    console.log('[ge] live script did not compile: ' + e);
    return false;
  }
  geLiveDispose();
  try { fn(); } catch (e) {
    console.log('[ge] live script failed: ' + e);
    return false;
  }
  return true;
}
function geLivePoll() {
  let text = null;
  try {
    text = geWithInternal(function () {
      let f = null;
      try { f = new File(GE_LIVE, 'r'); return f.readAll().toString(); }
      catch (e) { return null; }
      finally { try { if (f) f.close(); } catch (e) {} }
    });
  } catch (e) { text = null; }
  if (text === null || text === undefined) return;
  text = String(text);
  if (!text.trim() || text === geLiveLast || text === geLiveBad) return;
  if (/^\/\/\s*ge-live-stop\b/.test(text)) {
    geLiveDispose();
    geLiveLast = text;
    console.log('[ge] live script stopped');
    return;
  }
  if (geLiveSwap(text)) {
    geLiveLast = text;
    geLiveBad = '';
    console.log('[ge] live script swapped');
  } else {
    geLiveBad = text;
  }
}
try {
  setTimeout(geLivePoll, 800);
  setInterval(geLivePoll, 1200);
} catch (e) {}
geScrubThreads();
geScrubProc();
if (GE_GOT) { try { geInstallGotHooks(); } catch (e) {} } else { geInstallHooks(); }
geJavaHooks();
try { geLoadMods(); } catch (e) {}
const gePeriod = GE_LEVEL >= 2 ? 400 : (GE_LEVEL >= 1 ? 800 : 1200);
setInterval(function () {
  try { geScrubThreads(); } catch (e) {}
  try { geScrubProc(); } catch (e) {}
  try { if (!globalThis.__geJavaHooked) geJavaHooks(); } catch (e) {}
}, gePeriod);
if (GE_DELAY > 0) setTimeout(geCheck, GE_DELAY); else geCheck();
""".trimIndent()
}
