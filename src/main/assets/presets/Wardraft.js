// ============================================================================
//  WARDRAFT v1.0  —  adaptive VR panel + runtime IL2CPP hook dumper
//  loader: goldseye/scriptinj-    install: src/main/assets/presets/Wardraft.js
// ============================================================================
//  WARDRAFT is a new Unity VR shooter and has no public class dump yet.
//  This preset scans IL2CPP at runtime, dumps useful classes / fields / methods
//  to the log, and resolves player, weapon, unlock and target hooks by name.
//  Movement and rig toggles are restored by PANIC. Weapon writes stop on panic.
// ============================================================================

(function () {
  'use strict';
  if (globalThis.__WARDRAFT) { try { globalThis.__WARDRAFT.dispose(); } catch (e) {} }

  const PW = 0.40, PH = 0.30, ROW_H = 0.026, ROW_GAP = 0.002;
  const ROWS = 5, VIEW_H = ROWS * ROW_H + (ROWS - 1) * ROW_GAP;
  const STEP = ROW_H + ROW_GAP, CLICK_MS = 130, VERSION = 'v1.0';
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
    tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
    tClass: nf('il2cpp_class_from_il2cpp_type', 'pointer', ['pointer']),
    isAssign: nf('il2cpp_class_is_assignable_from', 'bool', ['pointer', 'pointer'])
  };
  if (!F.clsName || !F.invoke || !F.strNew || !F.clsType || !F.typeObj || !F.threadAttach || !F.objNew) return null;
  return F;
  }

  // On a patched copy the gadget starts before Unity loads libil2cpp.
  let bootTries = 0;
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
    init(F);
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
    mat: G.meth(RN, 'get_material', 0), col: G.meth(MT, 'set_color', 1),
    main: G.meth(CM, 'get_main', 0), trig: G.meth(CO, 'set_isTrigger', 1),
    vel: G.meth(RB, 'set_velocity', 1), getVel: G.meth(RB, 'get_velocity', 0), kin: G.meth(RB, 'set_isKinematic', 1),
    grav: G.meth(RB, 'set_useGravity', 1),
    font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
    tText: G.meth(TM, 'set_text', 1), tFont: G.meth(TM, 'set_font', 1),
    tSize: G.meth(TM, 'set_fontSize', 1), tChar: G.meth(TM, 'set_characterSize', 1),
    tAnchor: G.meth(TM, 'set_anchor', 1), tAlign: G.meth(TM, 'set_alignment', 1),
    tCol: G.meth(TM, 'set_color', 1), ts: G.meth(TI, 'set_timeScale', 1),
    key: G.meth(IN, 'GetKey', 1), oGet: null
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
    toggles: {}, status: '', statusAt: 0,
    speed: 1, scale: 1, lastSpeed: 1, lastScale: 1, speedKey: '', scaleKey: '',
    localPtr: null, target: null, pCache: [], pAt: 0, cd: {}, grav: {},
    aimLatch: false, aimAt: 0, cAt: 0, tick: null, keys: {},
    rigNodes: [], ghostOwner: '', ghostAt: 0, panelScale: 1, selfGrav: false, platAt: 0,
    footTx: null, footDefault: '', footShown: ''
  };
  const T = () => THEMES[S.theme];
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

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
  function held(k) {
    const bit = B[k];
    if (m.oGet) {
      const r = G.callSafe(m.oGet, null, [G.i32(bit), G.i32(-2147483648)]);
      if (r && !r.isNull()) return G.bool(r);
    }
    if (IN && m.key && LEGACY[k] !== undefined) {
      const r = G.callSafe(m.key, null, [G.i32(LEGACY[k])]);
      if (r && !r.isNull()) return G.bool(r);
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

  // Build arguments from the real method signature so value types get raw value
  // pointers and object types get the object pointer directly.
  G.flex = function (mm, obj, spec) {
    if (!mm) return false;
    const n = F.mPar(mm);
    const args = [];
    let usedPlayer = false;
    for (let i = 0; i < n && i < 8; i++) {
      const tc = paramType(mm, i);
      if (tc === 0x02) {
        args.push(G.b8(spec.bool !== undefined ? spec.bool : (spec.num !== undefined ? spec.num !== 0 : true)));
      } else if (tc === 0x0c) {
        args.push(G.f32(spec.num !== undefined ? spec.num : 1));
      } else if (tc === 0x0d) {
        args.push(G.f64(spec.num !== undefined ? spec.num : 1));
      } else if (isIntType(tc)) {
        if (tc === 0x0a || tc === 0x0b) args.push(G.i64(spec.num !== undefined ? spec.num : 1));
        else args.push(G.i32(spec.num !== undefined ? spec.num : 1));
      } else if (tc === 0x0e) {
        args.push(ptr(0));
      } else if (tc === 0x11) {
        args.push(G.zero64());
      } else if (spec.player && !usedPlayer) {
        // Only pass the player pointer when the parameter type can accept it.
        let pass = false;
        try {
          const pt = F.mParam ? F.mParam(mm, i) : null;
          const pk = (pt && !pt.isNull() && F.tClass) ? F.tClass(pt) : null;
          if (pk && !pk.isNull() && D.player && D.player.k) {
            if (pk.equals(D.player.k)) pass = true;
            else if (F.isAssign) pass = !!F.isAssign(pk, D.player.k);
            else {
              const pn = kNameOf(pk);
              pass = /^(Object|Component|MonoBehaviour)$/.test(pn) || /player|character|rig|avatar/i.test(pn);
            }
          }
        } catch (e) { pass = false; }
        args.push(pass ? spec.player : ptr(0));
        if (pass) usedPlayer = true;
      } else {
        args.push(ptr(0));
      }
    }
    return G.did(mm, obj, args);
  };

  function localPlayer() {
    const pi = D.player; if (!pi || !pi.k) return null;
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
    return true;
  }
  function teleTo(t) {
    if (!t) return false;
    const b = body(); if (!b) return false;
    const c = posOf(t);
    const tr = b.p ? tfAny(b.p) : null; if (!tr) return false;
    G.callSafe(m.setPos, tr, [G.vec(c.x, c.y + 0.15, c.z)]);
    return true;
  }
  function pullTo(t, dest) {
    if (!t || !dest) return false;
    const tr = tfAny(t); if (!tr) return false;
    G.callSafe(m.setPos, tr, [G.vec(dest.x, dest.y + 0.1, dest.z)]);
    return true;
  }
  function gravOff(t, on) {
    if (!t) return false;
    const rb = componentOnPlayer(t, RB) || G.callSafe(m.compC, t, [G.type(RB)]);
    if (!rb || rb.isNull()) return false;
    if (on) S.grav[t.toString()] = { p: t, rb: rb }; else delete S.grav[t.toString()];
    G.callSafe(m.grav, rb, [G.b8(!on)]);
    if (on) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    return true;
  }
  function kill(t, quiet) {
    if (!t) { if (!quiet) bad('kill hook'); return false; }
    for (const h of D.killHooks) {
      let obj = null;
      if (h.static) obj = null;
      else if (D.player && h.k.equals(D.player.k)) obj = t;
      else obj = componentOnPlayer(t, h.k);
      // Never fall back to an arbitrary instance here: it could be the local health.
      if (!h.static && !obj) continue;
      if (G.flex(h.mm, obj, { num: 9999, player: t })) return true;
    }
    if (!quiet) bad('kill hook');
    return false;
  }
  function kick(t, quiet) {
    if (!t) { if (!quiet) bad('kick hook'); return false; }
    for (const h of D.kickHooks) {
      let obj = null;
      if (h.static) obj = null;
      else if (D.player && h.k.equals(D.player.k)) obj = t;
      else obj = componentOnPlayer(t, h.k) || (instances(h.k)[0] || null);
      if (!h.static && !obj) continue;
      if (G.flex(h.mm, obj, { player: t, bool: true, num: 1 })) return true;
    }
    if (!quiet) bad('kick hook');
    return false;
  }
  function firstObj(h) {
    if (h.static) return null;
    const a = instances(h.k);
    return a.length ? a[0] : null;
  }
  function unlockAll() {
    let n = 0;
    const seen = new Set();
    for (const h of D.unlockHooks) {
      const key = h.k.toString() + '|' + h.name;
      if (seen.has(key)) continue;
      seen.add(key);
      const obj = firstObj(h);
      if (!h.static && !obj) continue;
      if (G.flex(h.mm, obj, { bool: true, num: 1 })) {
        n++;
        if (n <= 12) send('[wd:unlock] ' + (h.full || h.cls) + '.' + h.name + '()');
      }
    }
    n ? say('unlock ' + n) : bad('unlock hook');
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
      else if (tc === 0x08) q.writeS32(n);
      else if (tc === 0x09) q.writeU32(n);
      else if (tc === 0x0a || tc === 0x0b) q.writeS64(n);
    } catch (e) {}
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

  // --------------------------------------------------------------------- mods
  function speed() {
    const b = body(); if (!b || !b.rb) return;
    const key = b.rb.toString();
    if (S.speedKey !== key) { S.speedKey = key; S.lastSpeed = 1; }
    if (S.speed === S.lastSpeed) return;
    const rv = G.callSafe(m.getVel, b.rb, []);
    if (!rv || rv.isNull()) return;
    const v = G.v3(rv);
    const ratio = S.speed / (S.lastSpeed || 1);
    S.lastSpeed = S.speed;
    G.callSafe(m.vel, b.rb, [G.vec(v.x * ratio, v.y, v.z * ratio)]);
  }
  function scaleBody() {
    const b = body(); if (!b || !b.p) return;
    const t = tfAny(b.p); if (!t) return;
    const key = b.p.toString();
    if (S.scaleKey !== key) { S.scaleKey = key; S.lastScale = 1; }
    if (S.scale === S.lastScale) return;
    S.lastScale = S.scale;
    const s = S.scale;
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
    return true;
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

  function mods(now) {
    const b = body();
    if (b && b.rb) {
      if (S.toggles.noGrav) { G.callSafe(m.grav, b.rb, [G.b8(false)]); S.selfGrav = true; }
      else if (S.selfGrav) { G.callSafe(m.grav, b.rb, [G.b8(true)]); S.selfGrav = false; }
      if (S.toggles.noclip) G.callSafe(m.kin, b.rb, [G.b8(true)]);
      if (S.toggles.fly) {
        const c = camT();
        const f = c ? fwdOf(c) : { x: 0, y: 0, z: 1 };
        G.callSafe(m.vel, b.rb, [G.vec(f.x * 3, f.y * 3 + 1.2, f.z * 3)]);
      }
    }
    if (S.toggles.plat && now - (S.platAt || 0) > 120) { S.platAt = now; platform(); }
    if (S.toggles.tele && !S.open && now - (S.teleAt || 0) > 420) { S.teleAt = now; teleToAim(); }
    ghostSync(now);
    speed(); scaleBody(); applyWeaponMods();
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
    if (!S.toggles.touchKick && !S.toggles.touchFling && !S.toggles.touchKill) return;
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
      if (S.toggles.touchKick) kick(p, true);
      if (S.toggles.touchFling) fling(p, true);
      if (S.toggles.touchKill) kill(p, true);
    }
  }
  function aimFire(now) {
    const on = held('rt');
    if (!on) { S.aimLatch = false; return; }
    if (!S.toggles.aimKick && !S.toggles.aimFling && !S.toggles.aimKill && !S.toggles.aimTele) return;
    if (S.open || S.aimLatch) return;
    S.aimLatch = true;
    if (now - S.aimAt < AIM_CD) return;
    S.aimAt = now;
    const t = aimTarget(); if (!t) return;
    if (S.toggles.aimTele) { teleTo(t) ? say('tp') : bad('tp'); return; }
    if (S.toggles.aimKick) kick(t, true);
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
    killHooks: [], kickHooks: [], unlockHooks: [],
    roles: { weapons: 0, health: 0, cosmetics: 0, spawners: 0, network: 0 },
    lines: [], roleLines: []
  };
  const FLAGBUF = Memory.alloc(4);
  function tcName(tc) { return TCNAME[tc] || ''; }
  function typeLabel(tc, cn) {
    if (tc === 0x1d) return (cn || 'array') + '[]';
    if (tc === 0x11 || tc === 0x12) return cn || tcName(tc) || ('t' + tc.toString(16));
    return tcName(tc) || cn || ('t' + tc.toString(16));
  }
  function fieldType(f) {
    let tc = 0, cn = '';
    try {
      const t = F.fType ? F.fType(f) : null;
      if (t && !t.isNull()) {
        if (F.tType) tc = F.tType(t);
        if (F.tClass) { const k = F.tClass(t); if (k && !k.isNull()) cn = kNameOf(k); }
      }
    } catch (e) {}
    return { tc: tc, label: typeLabel(tc, cn) };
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
    if (/weapon|firearm|rifle|pistol|shotgun|sniper|smg|launcher|blaster|(^|[^a-z])gun([^a-z]|$)|shoot|recoil|ammo|magazine|bullet/i.test(name)) s += 70;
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
  // Unlock-like names only. Avoid methods such as OwnerChanged or AwardsList.
  const UNLOCK_RE = /^(unlock|unlockall[a-z]*|unlockitem|unlockitems|unlockeverything|unlockcosmetic|unlockcosmetics|unlockskin|unlockskins|grant|grantall[a-z]*|grantitem|grantitems|granteverything|own|ownall[a-z]*|ownitem|setowned|setallowned|setownedall|award|awardall[a-z]*|giveall[a-z]*|addall[a-z]*|claimall[a-z]*)$/i;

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
    const readFields = (k) => {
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
        ci.fields.push({ f: f, name: nm, off: off, tc: ft.tc, type: ft.label, static: !!(flags & 0x10), inherited: k.a !== ci.k.a });
      }
    };
    const readMethods = (k) => {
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
        ci.methods.push({ mm: mm, name: nm, argc: argc, ret: lastReturnType(mm), params: params, static: methodStatic(mm), inherited: k.a !== ci.k.a });
      }
    };
    readFields(ci.k);
    readMethods(ci.k);
    for (const pa of parents) {
      if (skipBase[pa.n]) continue;
      // Merge base-class members (for example NetworkBehaviour.IsOwner).
      readFields(pa.p);
      readMethods(pa.p);
    }
  }

  function addWeaponHook(kind, ci, f, cap) {
    const arr = D.weaponHooks[kind];
    if (arr.length >= cap) return;
    if (arr.some((h) => h.k.equals(ci.k) && h.off === f.off && h.name === f.name)) return;
    arr.push({ ci: ci, k: ci.k, cls: ci.name, full: (ci.ns ? ci.ns + '.' : '') + ci.name, name: f.name, off: f.off, tc: f.tc });
  }

  function classify() {
    D.player = null; D.localFields = []; D.localMethods = []; D.nameFields = []; D.nameMethods = [];
    D.weaponHooks = { recoil: [], spread: [], ammo: [] };
    D.killHooks = []; D.kickHooks = []; D.unlockHooks = []; D.roleLines = [];
    D.roles = { weapons: 0, health: 0, cosmetics: 0, spawners: 0, network: 0 };
    const list = D.list;

    // Choose the best player component candidate.
    let best = null, bs = -1e9;
    for (const ci of list) {
      let sc = ci.score || 0;
      if (ci.component) sc += 45;
      if (/^(Local)?Player(Controller|Character|Rig|Network|Entity|Script|Object|Handler)?$/i.test(ci.name)) sc += 40;
      if (/^(Local)?(Vr|VR)?(Player)?Avatar(Rig|Controller)?$/i.test(ci.name)) sc += 40;
      // Auxiliary components (health, inventory, manager, UI) are not the player object.
      if (/health|damage|hitbox|inventory|spawner|manager|list|system|ui|hud|prefab|data|profile|settings|score/i.test(ci.name)) sc -= 80;
      for (const f of ci.fields) {
        if (/^(is)?local$|^isMine$|^isOwner$|^isOwned$|^hasAuthority$|^isLocalPlayer$|^localPlayer$/i.test(f.name)) sc += 60;
      }
      if (sc > bs) { bs = sc; best = ci; }
    }
    if (best && bs > 0 && /player|character|rig|body|avatar/i.test(best.name)) D.player = best;

    for (const ci of list) {
      const nm = ci.name;
      const weaponish = /weapon|firearm|rifle|pistol|shotgun|sniper|smg|launcher|blaster|(^|[^a-z])gun([^a-z]|$)|shoot|recoil|ammo|magazine|bullet|projectile|hitscan/i.test(nm) &&
                       !/ui|hud|icon|view|text|label|audio|sound|anim/i.test(nm);
      const cardish = /cosmetic|unlock|inventory|wardrobe|skin|shop|purchase|owned|collection|loadout/i.test(nm);
      if (weaponish) D.roles.weapons++;
      if (/health|damage|hittable|vital/i.test(nm)) D.roles.health++;
      if (cardish) D.roles.cosmetics++;
      if (/spawn/i.test(nm)) D.roles.spawners++;
      if (/network|room|match|lobby|session|server/i.test(nm)) D.roles.network++;

      // Weapon fields. Only numeric instance fields with a safe-looking offset.
      if (weaponish || ci === D.player) {
        for (const f of ci.fields) {
          if (f.static || f.off <= 0 || f.off > 0x2000) continue;
          if (!isFieldNum(f.tc)) continue;
          if (/recoil|kickback|camshake|cameraShake/i.test(f.name) || (weaponish && /kick/i.test(f.name))) addWeaponHook('recoil', ci, f, 24);
          else if (/spread|sway|bloom|inaccuracy|dispersion/i.test(f.name)) addWeaponHook('spread', ci, f, 16);
          else if (/ammo|bullets|magazine|magcount|currentmag|clip|reserve/i.test(f.name) && isFieldInt(f.tc)) addWeaponHook('ammo', ci, f, 16);
        }
      }
    }

    if (D.player) {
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

    // Kill / damage actions on player or health classes.
    for (const ci of list) {
      if (ci !== D.player && !/health|damage|hittable|hitbox|status|player|character/i.test(ci.name)) continue;
      let took = 0;
      for (const mm of ci.methods) {
        if (D.killHooks.length >= 8) break;
        if (took >= 2) break;
        if (mm.argc > 3) continue;
        if (!/^(kill|killplayer|die|dieNow|takedamage|applydamage|dealDamage|hurt|eliminate|slain|damage)$/i.test(mm.name) &&
            !/^(kill|takedamage|applydamage|dealDamage|eliminate)(Player|Now|Server)?$/i.test(mm.name)) continue;
        D.killHooks.push({ ci: ci, k: ci.k, cls: ci.name, full: (ci.ns ? ci.ns + '.' : '') + ci.name, mm: mm.mm, name: mm.name, argc: mm.argc, static: mm.static });
        took++;
      }
    }

    // Kick / ban actions on player, network, room or match classes.
    for (const ci of list) {
      if (D.kickHooks.length >= 6) break;
      if (!/player|network|room|match|lobby|session|server|moderation/i.test(ci.name)) continue;
      for (const mm of ci.methods) {
        if (D.kickHooks.length >= 6) break;
        if (mm.argc > 2) continue;
        if (!/^(kick|kickplayer|ban|banplayer|removeplayer|removefromroom|disconnectplayer|removePlayerFromRoom)$/i.test(mm.name)) continue;
        D.kickHooks.push({ ci: ci, k: ci.k, cls: ci.name, full: (ci.ns ? ci.ns + '.' : '') + ci.name, mm: mm.mm, name: mm.name, argc: mm.argc, static: mm.static });
      }
    }

    // Unlock / grant actions on cosmetic, inventory, shop or player classes.
    for (const ci of list) {
      if (D.unlockHooks.length >= 10) break;
      if (!/cosmetic|inventory|wardrobe|shop|purchase|owned|collection|loadout|unlock|profile|player/i.test(ci.name)) continue;
      let took = 0;
      for (const mm of ci.methods) {
        if (D.unlockHooks.length >= 10 || took >= 3) break;
        if (mm.argc > 2) continue;
        if (!UNLOCK_RE.test(mm.name)) continue;
        D.unlockHooks.push({ ci: ci, k: ci.k, cls: ci.name, full: (ci.ns ? ci.ns + '.' : '') + ci.name, mm: mm.mm, name: mm.name, argc: mm.argc, static: mm.static });
        took++;
      }
    }
    if (!D.unlockHooks.length) {
      for (const ci of list) {
        if (D.unlockHooks.length >= 6) break;
        for (const mm of ci.methods) {
          if (D.unlockHooks.length >= 6) break;
          if (mm.argc > 1) continue;
          if (!UNLOCK_RE.test(mm.name)) continue;
          D.unlockHooks.push({ ci: ci, k: ci.k, cls: ci.name, full: (ci.ns ? ci.ns + '.' : '') + ci.name, mm: mm.mm, name: mm.name, argc: mm.argc, static: mm.static });
        }
      }
    }

    // Human-readable role summary, sent before the class dump.
    const full = (ci) => (ci.ns ? ci.ns + '.' : '') + ci.name;
    D.roleLines.push('[wd:role] player=' + (D.player ? full(D.player) + ' component=' + D.player.component +
      ' fields=' + D.player.fields.length + ' methods=' + D.player.methods.length : 'none'));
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
    D.roleLines.push('[wd:role] kill=' + hl(D.killHooks) + ' kick=' + hl(D.kickHooks));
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
    off('touchKick', D.kickHooks.length);
    off('aimKick', D.kickHooks.length);
    // A rescan can change the player class; drop stale fast-path state.
    S.localPtr = null; S.pAt = 0; S.pCache = []; S.target = null; S.ghostAt = 0;
  }

  function scanHooks(quietDump) {
    if (D.scanning) return;
    D.scanning = true;
    try {
      D.imageCount = 0; D.classCount = 0; D.capped = false; D.note = '';
      D.names = []; D.others = []; D.list = []; D.player = null; D.lines = []; D.roleLines = [];
      D.weaponHooks = { recoil: [], spread: [], ammo: [] };
      D.killHooks = []; D.kickHooks = []; D.unlockHooks = [];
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
      classify();
      buildDump();
      pruneToggles();
      const summary = '[wd:scan] images=' + D.imageCount + ' classes=' + D.classCount + ' matches=' + D.names.length +
        ' dumped=' + D.list.length + ' player=' + (D.player ? D.player.name : 'none') +
        ' recoil=' + D.weaponHooks.recoil.length + ' spread=' + D.weaponHooks.spread.length + ' ammo=' + D.weaponHooks.ammo.length +
        ' unlock=' + D.unlockHooks.length + ' kill=' + D.killHooks.length + ' kick=' + D.kickHooks.length + (D.capped ? ' CAP' : '');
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
    ['mods', 'MODS', 'movement + rig'], ['players', 'PLAYERS', 'target + aim'],
    ['weapons', 'WEAPONS', 'auto weapon hooks'], ['cosmetics', 'COSMETICS', 'auto unlock'],
    ['chaos', 'CHAOS', 'lobby wide'], ['hooks', 'HOOKS', 'auto hook dump']
  ];
  function clip(s, n) { s = String(s); return s.length > n ? s.slice(0, n - 1) + '.' : s; }

  function pHome() {
    header('WARDRAFT', false);
    const cw = (PW - 0.03) / 2;
    CATS.forEach(([id, lb, sb], i) => {
      const x = -PW / 2 + 0.014 + (i % 2) * (cw + 0.006) + cw / 2;
      const y = 0.052 - Math.floor(i / 2) * 0.052;
      const b = btn(lb, x, y, cw, 0.044, () => go(id));
      if (b) addText(sb, 26, T().dim, x - cw / 2 + 0.007, y - 0.013, 0.004, 3, 0);
    });
    const g = btn('SETTINGS', 0, -0.112, PW - 0.028, 0.026, () => go('set'));
    if (g) { g.base = T().line; tint(g, T().line, 1); }
  }

  function pPlayers() {
    header('PLAYERS', true);
    const ps = players();
    const tgt = target();
    const rows = [];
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
    rows.push({ t: 'tog', label: 'TOUCH KICK', id: 'touchKick', act: (on) => {
      if (on && !D.kickHooks.length) { S.toggles.touchKick = false; bad('kick hook'); }
    } });
    rows.push({ t: 'tog', label: 'AIM FLING [RT]', id: 'aimFling' });
    rows.push({ t: 'tog', label: 'AIM KILL [RT]', id: 'aimKill', act: (on) => {
      if (on && !D.killHooks.length) { S.toggles.aimKill = false; bad('kill hook'); }
    } });
    rows.push({ t: 'tog', label: 'AIM KICK [RT]', id: 'aimKick', act: (on) => {
      if (on && !D.kickHooks.length) { S.toggles.aimKick = false; bad('kick hook'); }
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
      rows.push({ label: 'KICK ' + nm, act: () => (kick(tgt) ? say('kicked') : false) });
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
      { t: 'tog', label: 'PLATFORM', id: 'plat', act: (on) => { if (!on) dropPlatforms(); } },
      { label: 'MEGA JUMP', act: () => {
        const b = body(); if (!b || !b.rb) return bad('jump');
        G.callSafe(m.vel, b.rb, [G.vec(0, 11, 0)]); say('jump');
      } },
      { label: 'RESET SLIDERS', act: () => { S.speed = 1; S.scale = 1; refresh(); } }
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
      { t: 'tog', label: 'INFINITE AMMO [' + am + ']', id: 'ammo', act: (on) => {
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
      { label: 'KICK ALL', act: () => {
        if (!D.kickHooks.length) { bad('kick hook'); return; }
        let n = 0; for (const p of players()) if (kick(p, true)) n++;
        say('kick ' + n);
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
      { label: 'KILL ' + D.killHooks.length + '  KICK ' + D.kickHooks.length, act: () => say('kill ' + D.killHooks.length + ' kick ' + D.kickHooks.length) },
      { label: 'SCANNED: ' + clip(state, 20), act: () => say(D.note || state) }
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
                  cosmetics: pCosmetics, chaos: pChaos, hooks: pHooks, set: pSet };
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
    S.speed = 1; S.scale = 1; S.lastScale = 1; S.scaleKey = '';
    S.target = null; S.pCache = []; S.pAt = 0; S.cd = {};
    S.aimLatch = true; S.hold = false; S.dragKey = null;
    say('panic');
    if (S.open) refresh();
  }

  // --------------------------------------------------------------------- tick
  function tick() {
    if (S.dead) return;
    const now = Date.now();
    S.localPtr = localPlayer();
    mods(now);
    contact(now);
    aimFire(now);

    const menu = held('menu');
    if (menu && !S.keys.menu) {
      S.open = !S.open;
      S.scroll = 0;
      S.aimLatch = true;
      if (S.open) { S.hold = true; S.dragKey = null; setActive(S.panel, true); placePanel(); render(); }
      else { S.hold = false; S.dragKey = null; clearTracked(); setActive(S.panel, false); }
    }
    S.keys.menu = menu;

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
    if (held('lstick') && held('rstick') && !S.keys.panic) { S.keys.panic = true; panic(); }
    if (!held('lstick') || !held('rstick')) S.keys.panic = false;
  }

  // -------------------------------------------------------------------- boot
  function dispose() {
    S.dead = true;
    try { clearInterval(S.tick); } catch (e) {}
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
    if (!S.dead && autoTries < 3 && (!D.player || !D.list.length)) setTimeout(autoScan, 6000);
  }

  globalThis.__WARDRAFT = { dispose, panic, state: S, scan: scanHooks, dump: dumpHooks, hooks: D, pick: pick };
  bindKeys();
  S.panel = empty('wd_root');
  if (!S.panel) throw new Error('panel');
  S.bg = prim(5, PW, PH, T().bg, 0.97, 'wd_bg');
  if (!S.bg) throw new Error('panel');
  G.callSafe(m.setParent, S.bg.t, [S.panel.t, G.b8(false)]);
  G.callSafe(m.setLpos, S.bg.t, [G.vec(0, 0, 0)]);
  setActive(S.panel, false);
  S.tick = setInterval(tick, 33);
  send('[wd] WARDRAFT ' + VERSION + ' up, input ' + BSRC + ', auto hook scan armed');
  setTimeout(autoScan, 1500);
  }

  boot();
})();
