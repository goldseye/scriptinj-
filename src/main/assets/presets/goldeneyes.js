// ============================================================================
//  GOLDENEYES MENU v3.2  —  goldeneyes.js
//  Universal in-game menu for Unity IL2CPP games (Meta Quest).
//
//  This is the in-game half of the Goldeneyes game menu. It never uses the
//  Oculus headlock prop, so head tracking and hand tracking stay normal.
//  In Gorilla Tag it never moves the rig or camera transforms: flight becomes
//  body velocity along the right wrist (the gtagmenu.js WRIST FLY idea) and
//  orbit, teleports, flips and spin stay off. Long arms tries the game's own
//  arm length method (PlayerArms), then the real controller transform fields
//  with a LateUpdate hook (the gtagmenu.js method), then hand stretch.
//
//  Features: velocity flight (right hand / left hand / head direction),
//  orbit, teleport up / forward / through walls, noclip, long arms with a
//  length choice, pull players, backflip, frontflip, chaos spin, panic.
//
//  Controls: the menu open key (default A, set in the app) opens a world
//  panel. Look at a button and pull RT (or A when the open key is not A).
//  L-stick scrolls up, R-stick scrolls down. Both sticks at once = panic.
//  The app page writes .ge-menu.json into this game's files folder; this
//  script polls it and applies toggles, values, keybinds and one-shot
//  commands (teleport, flips, reset...).
//
//  The classes are discovered at runtime from the loaded game. No other
//  game's hooks or classes are used.
// ============================================================================

(function () {
  'use strict';
  if (globalThis.__GOLDENEYES_MENU) { try { globalThis.__GOLDENEYES_MENU.dispose(); } catch (e) {} }

  const VERSION = 'v3.2';
  const PW = 0.46, PH = 0.37, VIS = 6, STEP = 0.036;
  const ROW_W = PW - 0.06, ROW_H = 0.030, ROW0_Y = 0.077;
  const TAB_W = (PW - 0.06 - 4 * 0.004) / 5;
  const TAB_NAMES = ['MOVE', 'ARMS', 'PULL', 'STUNTS', 'INFO'];
  const CLICK_MS = 140;
  const PTR64 = Process.pointerSize === 8;
  const BOX = PTR64 ? 0x10 : 0x8;
  const STRLEN = PTR64 ? 0x10 : 0x8, STRCH = STRLEN + 4;
  const ARRLEN = PTR64 ? 0x18 : 0xc, ARR0 = PTR64 ? 0x20 : 0x10;
  const COL = { bg: '#141414', card: '#242424', hot: '#404040', line: '#3A3A3A', ink: '#F2F2F2', dim: '#9A9A9A', accent: '#D4AF37', accentHot: '#F0D060', danger: '#8E2B2B', foot: '#1B1B1B' };
  const OVR_MASKS = [-2147483648, -1, 3];
  const LEGACY = { menu: 357, a: 350, b: 351, x: 352, y: 353, lg: 354, rg: 355, lstick: 358, rstick: 359 };
  const CODE_BTN = { 1: 'rt', 2: 'lt', 3: 'rg', 4: 'lg', 5: 'a', 6: 'b', 7: 'x', 8: 'y', 9: 'rstick', 10: 'lstick' };
  const CODE_TAG = { 0: '-', 1: 'RT', 2: 'LT', 3: 'RG', 4: 'LG', 5: 'A', 6: 'B', 7: 'X', 8: 'Y', 9: 'RS', 10: 'LS', 11: 'RT+LT' };

  // Feature ids match AdbMenu.kt / goldeneyes.js.
  const MOD_KEYS = ['vel_fly', 'orbit', 'noclip', 'long_arms', 'pull', 'chaos_spin'];
  const VAL_KEYS = ['c_dir', 'c_speed', 'c_orbit', 'c_tp', 'c_arm', 'c_pull', 'c_spin'];
  const KEY_KEYS = ['vel_fly', 'orbit', 'tp_up', 'tp_fwd', 'tp_wall', 'noclip', 'long_arms', 'pull', 'pull_all', 'backflip', 'frontflip', 'chaos_spin', 'reset_move', 'reset_arms', 'reset_rot'];
  const DEF_KEY = { vel_fly: 1, orbit: 0, tp_up: 2, tp_fwd: 3, tp_wall: 4, noclip: 0, long_arms: 0, pull: 0, pull_all: 8, backflip: 7, frontflip: 6, chaos_spin: 0, reset_move: 0, reset_arms: 0, reset_rot: 0 };
  const DIRS = ['Right Hand', 'Left Hand', 'Head'];
  // Slider ranges, same as the app page. The in-game panel lets you drag them.
  const SLIDERS = {
    c_speed: { min: 2, max: 40, step: 1, unit: ' m/s', dec: 0 },
    c_orbit: { min: 1, max: 10, step: 0.5, unit: ' m', dec: 1 },
    c_tp: { min: 1, max: 40, step: 1, unit: ' m', dec: 0 },
    c_arm: { min: 1, max: 5, step: 0.25, unit: 'x', dec: 2 },
    c_pull: { min: 2, max: 30, step: 1, unit: '', dec: 0 },
    c_spin: { min: 90, max: 1080, step: 30, unit: ' deg/s', dec: 0 }
  };

  const JC = {};
  function juse(n) {
    if (!JC[n]) JC[n] = Java.use(n);
    return JC[n];
  }

  const S = {
    dead: false, open: false, tab: 0, scroll: 0, maxScroll: 0, hover: -1, hold: false, clickAt: 0, scrollAt: 0, dragId: '',
    rows: [], tracked: [], panel: null, bg: null, footTx: null, footShown: '', footDefault: '',
    keys: {}, openKey: 5,
    tog: { vel_fly: false, orbit: false, noclip: false, long_arms: false, pull: false, chaos_spin: false },
    val: { c_dir: 0, c_speed: 8, c_orbit: 2.5, c_tp: 5, c_arm: 2, c_pull: 8, c_spin: 360 },
    key: { vel_fly: 1, orbit: 0, tp_up: 2, tp_fwd: 3, tp_wall: 4, noclip: 0, long_arms: 0, pull: 0, pull_all: 8, backflip: 7, frontflip: 6, chaos_spin: 0, reset_move: 0, reset_arms: 0, reset_rot: 0 },
    cfgPaths: null, cfgPath: '', cfgRaw: '', cfgAt: 0, cfgLoads: 0, cfgCmdN: 0, cfgErrAt: 0,
    root: null, rootAt: 0, rb: null, rbAt: 0, hands: null, handsAt: 0,
    orbitC: null, noclipCols: [], noclipKey: '', wall: null,
    armSync: {}, armOn: false, handErrAt: 0, armApi: null, armSearched: false, armApplied: 0, armOkAt: 0, armFailAt: 0, armSource: '',
    isGtag: false, gtFld: null, gtFldAt: 0, gtObj: null, gtObjAt: 0, gtArm: {}, gtArmOn: false, gtMaxOff: -1, gtBaseMax: 1,
    gtHeadT: null, gtHook: null, gtHooked: false, gtHookAt: 0, gtFlyOn: false, gtFlyHeld: false,
    tgts: [], tgtAt: 0, cand: null, imgCheckAt: 0, rbCache: {}, pullAt: 0, pullBurstUntil: 0, pullN: 0,
    flip: null, flipSaveRot: null, spin: null,
    status: '', statusAt: 0, errAt: 0, input: 'none', tickId: 0, lastTick: 0,
    camT: null, camAt: 0
  };
  function say(m) {
    S.status = String(m).slice(0, 60);
    S.statusAt = Date.now();
    if (S.open) footText(S.status);
    try { send('[goldeneyes] ' + m); } catch (e) {}
  }
  function reportErr(e) {
    const now = Date.now();
    if (now - S.errAt > 4000) { S.errAt = now; try { send('[goldeneyes] error: ' + e); } catch (e2) {} }
  }
  function clamp(v, a, b) { return v < a ? a : (v > b ? b : v); }
  function clampI(v, a, b) { v = Math.round(v); return v < a ? a : (v > b ? b : v); }
  function keyTag(c) { return CODE_TAG[c] || '-'; }
  function fmtVal(id) {
    const v = Number(S.val[id]) || 0;
    const sl = SLIDERS[id];
    if (!sl) return String(v);
    let s;
    if (sl.dec === 0) s = String(Math.round(v));
    else s = v.toFixed(sl.dec).replace(/0+$/, '').replace(/\.$/, '');
    return s + sl.unit;
  }
  function setSlider(id, frac) {
    const sl = SLIDERS[id];
    if (!sl) return;
    const raw = sl.min + clamp(frac, 0, 1) * (sl.max - sl.min);
    const steps = Math.round((raw - sl.min) / sl.step);
    S.val[id] = Math.round((sl.min + steps * sl.step) * 1000) / 1000;
  }

  // ---------------------------------------------------------------- il2cpp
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
      fFrom: nf('il2cpp_class_get_field_from_name', 'pointer', ['pointer', 'pointer']),
      fOff: nf('il2cpp_field_get_offset', 'int32', ['pointer']),
      fStatic: nf('il2cpp_field_static_get_value', 'void', ['pointer', 'pointer']),
      invoke: nf('il2cpp_runtime_invoke', 'pointer', ['pointer', 'pointer', 'pointer', 'pointer']),
      clsType: nf('il2cpp_class_get_type', 'pointer', ['pointer']),
      typeObj: nf('il2cpp_type_get_object', 'pointer', ['pointer']),
      strNew: nf('il2cpp_string_new', 'pointer', ['pointer']),
      threadAttach: nf('il2cpp_thread_attach', 'pointer', ['pointer']),
      objNew: nf('il2cpp_object_new', 'pointer', ['pointer']),
      objInit: nf('il2cpp_runtime_object_init', 'void', ['pointer']),
      mRet: nf('il2cpp_method_get_return_type', 'pointer', ['pointer']),
      mParam: nf('il2cpp_method_get_param', 'pointer', ['pointer', 'uint32']),
      mFlags: nf('il2cpp_method_get_flags', 'uint32', ['pointer', 'pointer']),
      tType: nf('il2cpp_type_get_type', 'int32', ['pointer']),
      tClass: nf('il2cpp_class_from_il2cpp_type', 'pointer', ['pointer'])
    };
    if (!F.clsName || !F.invoke || !F.strNew || !F.clsType || !F.typeObj || !F.threadAttach || !F.objNew) return null;
    return F;
  }

  let bootTries = 0;
  function boot() {
    let F = null;
    try { F = resolveF(); } catch (e) { F = null; }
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
      if (bootTries > 240) { try { send('[goldeneyes] il2cpp missing, cannot start'); } catch (e) {} return; }
      setTimeout(boot, 500);
      return;
    }
    try { init(F); } catch (e) { try { send('[goldeneyes] init failed: ' + e); } catch (e2) {} }
  }

  function init(F) {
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
    const CC = new Map();
    function cls(ns, name) {
      const k = ns + '|' + name;
      if (CC.has(k)) return CC.get(k);
      let r = null;
      for (const im of IMGS) {
        const c = F.clsName(im, cstr(ns), cstr(name));
        if (c && !c.isNull()) { r = c; break; }
      }
      CC.set(k, r);
      return r;
    }
    function refreshImages() {
      const fresh = loadImages();
      if (fresh.length > IMGS.length) { IMGS = fresh; CC.clear(); S.cand = null; S.rbCache = {}; }
      S.imgCheckAt = Date.now();
    }

    // ---------------------------------------------------------- call helpers
    const G = {};
    const SCR = Memory.alloc(1024);
    const EXC = Memory.alloc(Process.pointerSize);
    let LAST_THREW = false;
    let ring = 0;
    const MC = new Map(), TYPES = new Map();
    function slot() { return SCR.add(256 + (ring++ % 48) * 16); }
    G.b8 = (v) => { const p = slot(); p.writeS64(0); p.writeU8(v ? 1 : 0); return p; };
    G.f32 = (v) => { const p = slot(); p.writeS64(0); p.writeFloat(v); return p; };
    G.i32 = (v) => { const p = slot(); p.writeS64(0); p.writeS32(v); return p; };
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
    G.type = (k) => {
      if (!k) return ptr(0);
      const key = k.toString();
      if (TYPES.has(key)) return TYPES.get(key);
      let t = null;
      try { const ct = F.clsType(k); if (ct && !ct.isNull()) t = F.typeObj(ct); } catch (e) { t = null; }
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
    function lastReturnType(mm) {
      try { const t = F.mRet ? F.mRet(mm) : null; return t && !t.isNull() && F.tType ? F.tType(t) : 0; } catch (e) { return 0; }
    }
    function paramType(mm, i) {
      try { const p = F.mParam ? F.mParam(mm, i) : null; return p && !p.isNull() && F.tType ? F.tType(p) : 0; } catch (e) { return 0; }
    }
    function paramClass(mm, i) {
      try {
        const p = F.mParam ? F.mParam(mm, i) : null;
        const k = p && !p.isNull() && F.tClass ? F.tClass(p) : null;
        return k && !k.isNull() ? k : null;
      } catch (e) { return null; }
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
    function clsLabel(k) {
      try { const n = k && F.kName ? F.kName(k) : null; return n && !n.isNull() ? n.readUtf8String() : '?'; }
      catch (e) { return '?'; }
    }

    // ------------------------------------------------------------ unity api
    const TR = cls('UnityEngine', 'Transform'), GO = cls('UnityEngine', 'GameObject'),
          UO = cls('UnityEngine', 'Object'), CP = cls('UnityEngine', 'Component'),
          CM = cls('UnityEngine', 'Camera'), CO = cls('UnityEngine', 'Collider'),
          RB = cls('UnityEngine', 'Rigidbody'), TI = cls('UnityEngine', 'Time'),
          IN = cls('UnityEngine', 'Input'), TM = cls('UnityEngine', 'TextMesh'),
          FT = cls('UnityEngine', 'Font'), RN = cls('UnityEngine', 'Renderer'),
          MT = cls('UnityEngine', 'Material'),
          OVR = cls('', 'OVRInput') || cls('OVR', 'OVRInput') || cls('Oculus', 'OVRInput') ||
                cls('Oculus.VR', 'OVRInput') || cls('Meta', 'OVRInput'),
          OVRH = cls('', 'OVRHand') || cls('OVR', 'OVRHand') || cls('Oculus', 'OVRHand');
    if (!TR || !GO || !UO) throw new Error('unity classes missing');

    const m = {
      find: G.meth(UO, 'FindObjectsOfType', 1),
      find2: G.meth(UO, 'FindObjectsByType', 2),
      find3: G.meth(UO, 'FindObjectsByType', 3),
      uName: G.meth(UO, 'get_name', 0),
      destroy: G.meth(UO, 'Destroy', 1),
      go: G.meth(CP, 'get_gameObject', 0),
      tr: G.meth(CP, 'get_transform', 0),
      compC: G.meth(CP, 'GetComponent', 1),
      goTr: G.meth(GO, 'get_transform', 0),
      childCount: G.meth(TR, 'get_childCount', 0),
      child: G.meth(TR, 'GetChild', 1),
      comp: G.meth(GO, 'GetComponent', 1),
      pos: G.meth(TR, 'get_position', 0),
      setPos: G.meth(TR, 'set_position', 1),
      lpos: G.meth(TR, 'get_localPosition', 0),
      setLpos: G.meth(TR, 'set_localPosition', 1),
      fwd: G.meth(TR, 'get_forward', 0),
      up: G.meth(TR, 'get_up', 0),
      right: G.meth(TR, 'get_right', 0),
      parent: G.meth(TR, 'get_parent', 0),
      setParent: G.meth(TR, 'SetParent', 2),
      setFwd: G.meth(TR, 'set_forward', 1),
      uSetName: G.meth(UO, 'set_name', 1),
      scale: G.meth(TR, 'set_localScale', 1),
      rot: G.meth(TR, 'get_rotation', 0),
      setRot: G.meth(TR, 'set_rotation', 1),
      rotateAround: G.meth(TR, 'RotateAround', 3),
      rotate: G.meth(TR, 'Rotate', 2),
      prim: G.meth(GO, 'CreatePrimitive', 1),
      active: G.meth(GO, 'SetActive', 1),
      addComp: G.meth(GO, 'AddComponent', 1),
      col: G.meth(MT, 'set_color', 1),
      rnOn: G.meth(RN, 'set_enabled', 1),
      main: G.meth(CM, 'get_main', 0),
      collOn: G.meth(CO, 'set_enabled', 1) || G.meth(CP, 'set_enabled', 1),
      collEnabled: G.meth(CO, 'get_enabled', 0) || G.meth(CP, 'get_enabled', 0),
      vel: G.meth(RB, 'set_velocity', 1) || G.meth(RB, 'set_linearVelocity', 1),
      getVel: G.meth(RB, 'get_velocity', 0) || G.meth(RB, 'get_linearVelocity', 0),
      kin: G.meth(RB, 'set_isKinematic', 1),
      trigger: G.meth(CO, 'set_isTrigger', 1),
      font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
      tText: G.meth(TM, 'set_text', 1),
      tFont: G.meth(TM, 'set_font', 1),
      tSize: G.meth(TM, 'set_fontSize', 1),
      tChar: G.meth(TM, 'set_characterSize', 1),
      tAnchor: G.meth(TM, 'set_anchor', 1),
      tAlign: G.meth(TM, 'set_alignment', 1),
      tCol: G.meth(TM, 'set_color', 1),
      delta: G.meth(TI, 'get_deltaTime', 0),
      key: G.meth(IN, 'GetKey', 1),
      compsInChild: G.meth(CP, 'GetComponentsInChildren', 1) || G.meth(GO, 'GetComponentsInChildren', 1),
      compInChild: G.meth(CP, 'GetComponentInChildren', 1) || G.meth(GO, 'GetComponentInChildren', 1),
      oGet: G.meth(OVR, 'Get', 2),
      ovrPose: G.meth(OVRH, 'get_PointerPose', 0)
    };
    m.goCtor = G.meth(GO, '.ctor', 0);
    if (F.mParam) {
      const og = scanMethod(OVR, 'Get', 2, (mm) => {
        if (lastReturnType(mm) !== 0x02) return false;
        const pk = paramClass(mm, 0);
        return !!pk && /RawButton$/.test(clsLabel(pk));
      });
      if (og) m.oGet = og;
      const g1 = scanMethod(CP, 'GetComponentInChildren', 1, (mm) => paramType(mm, 0) !== 0x02);
      if (g1) m.compInChild = g1;
      const g2 = scanMethod(CP, 'GetComponentsInChildren', 1, (mm) => paramType(mm, 0) !== 0x02);
      if (g2) m.compsInChild = g2;
      const fs = scanMethod(FT, 'CreateDynamicFontFromOSFont', 2, (mm) => paramType(mm, 0) === 0x0e);
      if (fs) m.font = fs;
      const ky = scanMethod(IN, 'GetKey', 1, (mm) => paramType(mm, 0) !== 0x0e);
      if (ky) m.key = ky;
    }

    // ---------------------------------------------------------------- input
    const B = { menu: 0x00100100, a: 0x00000001, b: 0x00000002, x: 0x00000100, y: 0x00000200,
                rt: 0x04000000, lt: 0x10000000, lg: 0x20000000, rg: 0x08000000,
                lstick: 0x00000400, rstick: 0x00000004 };
    function bindKeys() {
      const raw = m.oGet ? paramClass(m.oGet, 0) : (OVR || null);
      const read = (name, fallback) => {
        if (!raw || !F.fFrom || !F.fStatic) return fallback;
        try {
          const f = F.fFrom(raw, cstr(name));
          if (!f) return fallback;
          const buf = Memory.alloc(8);
          F.fStatic(f, buf);
          const v = buf.readS32();
          return v ? v : fallback;
        } catch (e) { return fallback; }
      };
      const a0 = read('A', 0x00000001);
      const b0 = read('B', 0x00000002);
      const x0 = read('X', 0x00000100);
      const y0 = read('Y', 0x00000200);
      B.menu = ((read('Start', 0x00100000) | read('X', 0x00000100)) >>> 0) || 0x00100100;
      if (a0) B.a = a0;
      if (b0) B.b = b0;
      if (x0) B.x = x0;
      if (y0) B.y = y0;
      const rt = read('RIndexTrigger', 0x04000000); if (rt) B.rt = rt;
      const lt = read('LIndexTrigger', 0x10000000); if (lt) B.lt = lt;
      const lg = read('LHandTrigger', 0x20000000); if (lg) B.lg = lg;
      const rg = read('RHandTrigger', 0x08000000); if (rg) B.rg = rg;
      const ls = read('LThumbstick', 0x00000400); if (ls) B.lstick = ls;
      const rs = read('RThumbstick', 0x00000004); if (rs) B.rstick = rs;
      if (OVR && m.oGet) S.input = 'ovr';
      else if (IN && m.key) S.input = 'legacy';
      else S.input = 'none';
    }
    function held(k) {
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
    function heldCode(c) {
      c = Math.round(Number(c) || 0);
      if (c <= 0) return false;
      if (c === 11) return held('rt') && held('lt');
      const k = CODE_BTN[c];
      return k ? held(k) : false;
    }

    // -------------------------------------------------------------- objects
    function deltaTime() {
      if (!m.delta) return 0.033;
      const r = G.callSafe(m.delta, null, []);
      if (!r || r.isNull() || LAST_THREW) return 0.033;
      let v = 0;
      try { v = r.add(BOX).readFloat(); } catch (e) { v = 0; }
      if (!isFinite(v) || v <= 0) return 0.033;
      return clamp(v, 0.001, 0.1);
    }
    function tfAny(o) {
      if (!o) return null;
      const t = G.callSafe(m.tr, o, []);
      if (t && !t.isNull() && !LAST_THREW) return t;
      const go = G.callSafe(m.go, o, []);
      if (go && !go.isNull() && !LAST_THREW) {
        const t2 = G.callSafe(m.goTr, go, []);
        if (t2 && !t2.isNull() && !LAST_THREW) return t2;
      }
      return null;
    }
    function posOfT(t) { return t ? G.v3(G.callSafe(m.pos, t, [])) : { x: 0, y: 0, z: 0 }; }
    function fwdOf(t) { return t ? G.v3(G.callSafe(m.fwd, t, [])) : { x: 0, y: 0, z: 1 }; }
    function upOf(t) { return t ? G.v3(G.callSafe(m.up, t, [])) : { x: 0, y: 1, z: 0 }; }
    function rightOf(t) { return t ? G.v3(G.callSafe(m.right, t, [])) : { x: 1, y: 0, z: 0 }; }
    function nameOfT(t) {
      try {
        if (!t) return '';
        const go = G.callSafe(m.go, t, []);
        if (go && !go.isNull() && !LAST_THREW && m.uName) {
          const sp = G.callSafe(m.uName, go, []);
          const s = il2Str(sp, 64);
          if (s) return s;
        }
      } catch (e) {}
      return '';
    }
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
    function camT() {
      const now = Date.now();
      if (S.camT && now - S.camAt < 800) return S.camT;
      S.camAt = now;
      let t = null;
      if (m.main) {
        const c = G.callSafe(m.main, null, []);
        if (c && !c.isNull() && !LAST_THREW) t = G.callSafe(m.tr, c, []);
      }
      if ((!t || t.isNull()) && CM) {
        const arr = instancesOf(CM);
        if (arr.length) t = tfAny(arr[0]);
      }
      if (t && t.isNull()) t = null;
      S.camT = t;
      return t;
    }
    // Finds the player rig root above the camera. It must never return the
    // camera itself or a tracked head node: writing those each frame fights
    // head tracking and feels like a headlock while flying.
    function localRoot() {
      const c = camT();
      if (!c) return null;
      const chain = [];
      let cur = c;
      for (let i = 0; i < 24; i++) {
        const p = G.callSafe(m.parent, cur, []);
        if (!p || p.isNull() || LAST_THREW) break;
        let kids = 0;
        if (m.childCount) {
          const cc = G.callSafe(m.childCount, p, []);
          if (cc && !cc.isNull() && !LAST_THREW) kids = G.int(cc);
        }
        let nm = '';
        try { nm = nameOfT(p); } catch (e) { nm = ''; }
        chain.push({ t: p, kids: kids, nm: nm });
        cur = p;
      }
      if (!chain.length) return null;
      const bad = /^(?:head|main ?camera|camera|eye|neck|face|tracked.*|world.*|scene.*|map|level.*|environment.*|game)$/i;
      // Prefer a named player rig above the camera (XR Origin, Player, Rig...).
      for (let i = chain.length - 1; i >= 0; i--) {
        const nm = chain[i].nm;
        if (!nm || bad.test(nm)) continue;
        if (/player|origin|rig|avatar|character/i.test(nm)) return chain[i].t;
      }
      // No named rig: stop directly below the first container with many children.
      for (let i = 0; i < chain.length; i++) {
        if (chain[i].kids > 64) {
          if (i === 0) return null;
          const t = chain[i - 1].t;
          const nm = chain[i - 1].nm;
          if (t.equals(c) || (nm && bad.test(nm))) return null;
          return t;
        }
      }
      // Small hierarchy: use the parent unless it looks like a head or world node.
      const p0 = chain[0];
      if (p0 && !p0.t.equals(c) && !(p0.nm && bad.test(p0.nm))) return p0.t;
      return null;
    }
    function ensureRoot(force) {
      const now = Date.now();
      if (!force && S.root && now - S.rootAt < 900) return S.root;
      let next = null;
      try { next = localRoot(); } catch (e) { next = null; }
      try { const cam = camT(); if (next && cam && next.equals(cam)) next = null; } catch (e) {}
      if (next && next.isNull()) next = null;
      if (!next || S.root !== next) { S.rbAt = 0; }
      S.root = next;
      S.rootAt = now;
      return S.root;
    }
    function playerRb(force) {
      const now = Date.now();
      if (!force && now - S.rbAt < 900) return S.rb;
      S.rbAt = now;
      let rb = null;
      const root = ensureRoot();
      if (root && RB && m.compInChild) {
        const r = G.callSafe(m.compInChild, root, [G.type(RB)]);
        if (r && !r.isNull() && !LAST_THREW) rb = r;
      }
      S.rb = rb;
      return rb;
    }
    function zeroVel(force) {
      const rb = playerRb(force);
      if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    }

    // --------------------------------------------------------------- hands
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
    function findHands(force) {
      const now = Date.now();
      const base = ensureRoot() || localRoot();
      const rk = base ? base.toString() : '';
      if (!force && S.hands && S.handsRoot === rk && now - S.handsAt < 2500) return S.hands;
      S.handsAt = now;
      S.handsRoot = rk;
      let bestR = null, bestL = null, scR = 0, scL = 0;
      if (base) {
        const queue = [{ t: base, d: 0 }];
        const seen = new Set();
        let nodes = 0;
        while (queue.length && nodes < 140) {
          const cur = queue.shift(); nodes++;
          const t = cur.t;
          const key = t.toString();
          if (seen.has(key)) continue;
          seen.add(key);
          const nm = nameOfT(t);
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
          if (cur.d < 6 && m.childCount && m.child) {
            const cn = G.callSafe(m.childCount, t, []);
            let n = 0;
            if (cn && !cn.isNull() && !LAST_THREW) n = G.int(cn);
            for (let i = 0; i < n && i < 24; i++) {
              const ch = G.callSafe(m.child, t, [G.i32(i)]);
              if (ch && !ch.isNull() && !LAST_THREW) queue.push({ t: ch, d: cur.d + 1 });
            }
          }
        }
      }
      if ((!bestR || !bestL) && OVRH) {
        const arr = instancesOf(OVRH);
        for (let i = 0; i < arr.length && i < 4; i++) {
          const h = arr[i];
          let tr = null;
          if (m.ovrPose) { const r = G.callSafe(m.ovrPose, h, []); if (r && !r.isNull() && !LAST_THREW) tr = r; }
          if (!tr) tr = tfAny(h);
          if (!tr) continue;
          const g = G.callSafe(m.go, h, []);
          const nm = nameOfT(tr) + ' ' + (g ? nameOfT(tfAny(h)) : '');
          const side = handSide(nm) || (bestR ? 'l' : 'r');
          if (side === 'r' && !bestR) bestR = tr;
          if (side === 'l' && !bestL) bestL = tr;
        }
      }
      if (!bestR && !bestL && now - (S.handErrAt || 0) > 8000) {
        S.handErrAt = now;
        try { send('[goldeneyes] no hand anchors found under the player rig'); } catch (e) {}
      }
      S.hands = { r: bestR, l: bestL };
      return S.hands;
    }

    // ------------------------------------------------------------ config io
    function cfgPaths() {
      const out = [];
      try {
        const AT = juse('android.app.ActivityThread');
        const app = AT.currentApplication();
        if (app !== null && app !== undefined) {
          const d = app.getExternalFilesDir(null);
          if (d !== null && d !== undefined) out.push(String(d.getAbsolutePath()) + '/.ge-menu.json');
        }
      } catch (e) {}
      try {
        const pk = (typeof GE_PKG === 'string' && GE_PKG) ? GE_PKG : '';
        if (pk) out.push('/sdcard/Android/data/' + pk + '/files/.ge-menu.json');
        if (pk !== 'golds.script.inj') out.push('/sdcard/Android/data/golds.script.inj/files/.ge-menu.json');
      } catch (e) {}
      return out;
    }
    function readCfgText() {
      const run = function () {
        try {
          if (!S.cfgPaths) S.cfgPaths = cfgPaths();
          const paths = S.cfgPath ? [S.cfgPath] : S.cfgPaths;
          for (let i = 0; i < paths.length; i++) {
            const p = paths[i];
            try {
              const F_ = juse('java.io.File');
              const f = F_.$new(p);
              if (!f.exists() || !f.isFile()) continue;
              const len = Number(f.length());
              if (!(len > 0) || len > 200000) continue;
              if (S.cfgPath !== p) S.cfgPath = p;
              const FIS = juse('java.io.FileInputStream');
              const BS = juse('java.io.ByteArrayOutputStream');
              const input = FIS.$new(f);
              const buf = Java.array('byte', new Array(4096).fill(0));
              const out = BS.$new();
              let total = 0;
              while (total < 200000) {
                const r = input.read(buf);
                if (r <= 0) break;
                out.write(buf, 0, r);
                total += r;
              }
              input.close();
              const bytes = out.toByteArray();
              const n = Math.min(bytes.length, 200000);
              let s = '';
              for (let k = 0; k < n; k++) s += String.fromCharCode(bytes[k] & 0xff);
              return s;
            } catch (e) {}
          }
        } catch (e) {}
        return null;
      };
      // The guard hides .ge-menu.json from the game. Run this read as guard
      // internal I/O so the menu itself can still open its own config.
      try { if (typeof geWithInternal === 'function') return geWithInternal(run); } catch (e) {}
      return run();
    }
    function applyCfg(cfg, first) {
      if (!cfg || typeof cfg !== 'object') return;
      if (typeof cfg.open_key === 'number') S.openKey = clampI(cfg.open_key, 0, 11);
      if (cfg.mods) for (let i = 0; i < MOD_KEYS.length; i++) {
        const k = MOD_KEYS[i];
        if (typeof cfg.mods[k] === 'boolean') S.tog[k] = cfg.mods[k];
      }
      if (cfg.vals) for (let i = 0; i < VAL_KEYS.length; i++) {
        const k = VAL_KEYS[i];
        if (typeof cfg.vals[k] === 'number' && isFinite(cfg.vals[k])) S.val[k] = cfg.vals[k];
      }
      S.val.c_dir = clampI(S.val.c_dir, 0, 2);
      // Gorilla Tag owns its rig with physics; transform moves stay off there.
      if (S.isGtag) { S.tog.orbit = false; S.tog.chaos_spin = false; }
      if (cfg.keys) for (let i = 0; i < KEY_KEYS.length; i++) {
        const k = KEY_KEYS[i];
        if (typeof cfg.keys[k] === 'number') S.key[k] = clampI(cfg.keys[k], 0, 11);
      }
      const cm = cfg.cmd;
      if (cm && typeof cm.n === 'number') {
        if (first) S.cfgCmdN = cm.n;
        else if (cm.n !== S.cfgCmdN) {
          S.cfgCmdN = cm.n;
          try { runAction(String(cm.id || '')); } catch (e) { reportErr(e); }
        }
      }
      // Turning features off from the app must restore the rig right away.
      if (!S.tog.long_arms && S.armOn) restoreArms();
      if (!S.tog.noclip && (S.noclipCols.length || S.noclipKey)) restoreNoclip();
      if (!S.tog.chaos_spin && S.spin) stopSpin(true);
      if (!S.tog.orbit) S.orbitC = null;
      if (S.open) refresh();
    }
    function tickConfig(now) {
      const gap = S.cfgRaw ? 420 : 700;
      if (now - S.cfgAt < gap) return;
      S.cfgAt = now;
      const raw = readCfgText();
      if (!raw || raw === S.cfgRaw) return;
      let cfg = null;
      try { cfg = JSON.parse(raw); } catch (e) { return; }
      if (!cfg || typeof cfg !== 'object') return;
      S.cfgRaw = raw;
      const first = S.cfgLoads === 0;
      S.cfgLoads++;
      applyCfg(cfg, first);
    }

    // ------------------------------------------------- Gorilla Tag mode
    // Gorilla Tag owns the rig with physics and gorilla hands. Moving the rig
    // or camera transforms there fights head tracking (feels like a headlock),
    // so on Gorilla Tag this script uses no transform flight: flight becomes
    // body velocity along the right wrist (gtagmenu.js WRIST FLY) and long arms
    // uses the real controller transforms (gtagmenu.js method).
    function detectGtag() {
      try {
        const pk = (typeof GE_PKG === 'string' ? GE_PKG : '').toLowerCase();
        if (/gorilla|gtag|anotheraxiom/.test(pk)) return true;
      } catch (e) {}
      try {
        if (cls('GorillaLocomotion', 'Player') || cls('GorillaLocomotion', 'GTPlayer') ||
            cls('', 'GorillaTagger') || cls('', 'VRRig')) return true;
      } catch (e) {}
      return false;
    }
    function fldOff(k, names) {
      if (!k || !F.fFrom || !F.fOff) return -1;
      for (let i = 0; i < names.length; i++) {
        let f = null;
        try { f = F.fFrom(k, cstr(names[i])); } catch (e) { f = null; }
        if (!f || f.isNull()) continue;
        let o = 0;
        try { o = F.fOff(f) | 0; } catch (e) { o = 0; }
        if (o > 0) return o;
      }
      return -1;
    }
    function gtFields() {
      if (S.gtFld) return S.gtFld;
      const now = Date.now();
      if (S.gtFldAt && now - S.gtFldAt < 3000) return null;
      S.gtFldAt = now;
      const list = [['GorillaLocomotion', 'GTPlayer'], ['GorillaLocomotion', 'Player'], ['', 'GorillaPlayer'], ['GorillaGame', 'GorillaPlayer'], ['', 'Player'], ['', 'PlayerController']];
      for (let i = 0; i < list.length; i++) {
        const k = cls(list[i][0], list[i][1]);
        if (!k || k.isNull()) continue;
        const lc = fldOff(k, ['leftControllerTransform', 'LeftControllerTransform']);
        const rc = fldOff(k, ['rightControllerTransform', 'RightControllerTransform']);
        if (lc <= 0 && rc <= 0) continue;
        S.gtFld = {
          k: k, lc: lc, rc: rc,
          hc: fldOff(k, ['headCollider', 'HeadCollider']),
          max: fldOff(k, ['maxArmLength', 'MaxArmLength']),
          rb: fldOff(k, ['rb', 'Rigidbody', 'bodyRb'])
        };
        try { send('[goldeneyes] controller arm fields on ' + clsLabel(k) + ' (lc=' + lc + ' rc=' + rc + ' max=' + S.gtFld.max + ')'); } catch (e) {}
        return S.gtFld;
      }
      return null;
    }
    function ptrAt(obj, off) {
      if (!obj || off <= 0) return null;
      try { const p = obj.add(off).readPointer(); return p && !p.isNull() ? p : null; } catch (e) { return null; }
    }
    function gtPlayerObj(force) {
      const now = Date.now();
      if (!force && S.gtObj && !S.gtObj.isNull() && now - S.gtObjAt < 3000) return S.gtObj;
      S.gtObjAt = now;
      let k = S.gtFld ? S.gtFld.k : null;
      if (!k) {
        const list = [['GorillaLocomotion', 'GTPlayer'], ['GorillaLocomotion', 'Player'], ['', 'GorillaPlayer'], ['GorillaGame', 'GorillaPlayer']];
        for (let i = 0; i < list.length && !k; i++) k = cls(list[i][0], list[i][1]);
      }
      if (!k) { S.gtObj = null; return null; }
      let p = null;
      // Static Instance field.
      if (F.fFrom && F.fStatic) {
        const buf = Memory.alloc(Process.pointerSize);
        const names = ['Instance', 'instance'];
        for (let i = 0; i < names.length && !p; i++) {
          let f = null;
          try { f = F.fFrom(k, cstr(names[i])); } catch (e) { f = null; }
          if (!f || f.isNull()) continue;
          try { F.fStatic(f, buf); p = buf.readPointer(); } catch (e) { p = null; }
          if (p && p.isNull()) p = null;
        }
      }
      // Static getter.
      if (!p) {
        const getts = ['get_Instance', 'get_instance'];
        for (let i = 0; i < getts.length && !p; i++) {
          const mm = G.meth(k, getts[i], 0);
          if (!mm || mm.isNull()) continue;
          const r = G.callSafe(mm, null, []);
          if (r && !r.isNull() && !LAST_THREW) p = r;
        }
      }
      if (!p) { const arr = instancesOf(k); if (arr.length) p = arr[0]; }
      S.gtObj = p && !p.isNull() ? p : null;
      return S.gtObj;
    }
    function rbOn(o) {
      if (!o || !RB) return null;
      const mm = m.compC || G.meth(CP, 'GetComponent', 1);
      if (!mm) return null;
      let rb = G.callSafe(mm, o, [G.type(RB)]);
      if (rb && !rb.isNull() && !LAST_THREW) return rb;
      let cur = tfAny(o);
      for (let i = 0; i < 5 && cur && !cur.isNull(); i++) {
        rb = G.callSafe(mm, cur, [G.type(RB)]);
        if (rb && !rb.isNull() && !LAST_THREW) return rb;
        const p = G.callSafe(m.parent, cur, []);
        cur = p && !p.isNull() && !LAST_THREW ? p : null;
      }
      return null;
    }
    function gtRb() {
      const f = gtFields();
      const p = gtPlayerObj();
      if (f && p && f.rb > 0) { const rb = ptrAt(p, f.rb); if (rb) return rb; }
      const rb = p ? rbOn(p) : null;
      if (rb) return rb;
      return playerRb();
    }
    function gtWristDir() {
      const f = gtFields();
      const p = gtPlayerObj();
      if (!f || !p) return null;
      const rcTr = f.rc > 0 ? ptrAt(p, f.rc) : null;
      if (rcTr) {
        const d = fwdOf(rcTr);
        if (isFinite(d.x) && isFinite(d.y) && isFinite(d.z) && Math.hypot(d.x, d.y, d.z) > 0.01) return d;
      }
      const hs = findHands();
      if (hs.r) {
        const d = fwdOf(hs.r);
        if (isFinite(d.x) && isFinite(d.y) && isFinite(d.z) && Math.hypot(d.x, d.y, d.z) > 0.01) return d;
      }
      return null;
    }
    function gtWristFly() {
      if (!S.isGtag || !S.tog.vel_fly || S.open || !S.gtFlyOn) return;
      const rb = gtRb();
      if (!rb || !m.vel) return;
      let d = gtWristDir();
      if (!d) { const c = camT(); if (c) d = fwdOf(c); }
      if (!d) return;
      const len = Math.hypot(d.x, d.y, d.z);
      if (!isFinite(len) || len < 0.01) return;
      const sp = Math.max(0.5, Number(S.val.c_speed) || 8);
      G.callSafe(m.vel, rb, [G.vec((d.x / len) * sp, (d.y / len) * sp, (d.z / len) * sp)]);
    }
    function gtZeroVel() {
      const rb = gtRb();
      if (rb && m.vel) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    }

    // ------------------------------------------------------------ movement
    function tickFly(dt) {
      if (S.isGtag || !S.tog.vel_fly || S.open) return;
      const k = S.key.vel_fly;
      if (k > 0 && !heldCode(k)) return;
      const root = ensureRoot();
      if (!root) return;
      let d = null;
      const dir = clampI(S.val.c_dir, 0, 2);
      if (dir === 2) {
        const c = camT();
        if (c) d = fwdOf(c);
      } else {
        const hs = findHands();
        const h = dir === 1 ? hs.l : hs.r;
        if (h) d = fwdOf(h);
        if (!d || Math.hypot(d.x, d.y, d.z) < 0.01) {
          const c = camT();
          if (c) d = fwdOf(c);
        }
      }
      if (!d) return;
      const len = Math.hypot(d.x, d.y, d.z);
      if (!isFinite(len) || len < 0.01) return;
      const sp = Math.max(0.5, Number(S.val.c_speed) || 8);
      const p = posOfT(root);
      G.callSafe(m.setPos, root, [G.vec(p.x + (d.x / len) * sp * dt, p.y + (d.y / len) * sp * dt, p.z + (d.z / len) * sp * dt)]);
      if (!LAST_THREW) zeroVel(false);
    }
    function tickOrbit(dt) {
      if (!S.tog.orbit || S.open || S.isGtag) { S.orbitC = null; return; }
      const root = ensureRoot(); const cam = camT();
      if (!root || !cam) return;
      const cp = posOfT(cam);
      if (!S.orbitC || S.orbitC.root !== root.toString()) {
        S.orbitC = { root: root.toString(), x: cp.x, y: cp.y, z: cp.z, a: 0 };
      }
      S.orbitC.a += 1.9 * dt;
      const r = Math.max(0.5, Number(S.val.c_orbit) || 2.5);
      const tx = S.orbitC.x + Math.sin(S.orbitC.a) * r;
      const tz = S.orbitC.z + Math.cos(S.orbitC.a) * r;
      const rp = posOfT(root);
      G.callSafe(m.setPos, root, [G.vec(rp.x + (tx - cp.x), rp.y, rp.z + (tz - cp.z))]);
      if (!LAST_THREW) zeroVel(false);
    }
    function disableCols(root) {
      if (!root || !m.collOn || !m.compsInChild || !CO) return null;
      const arr = G.callSafe(m.compsInChild, root, [G.type(CO)]);
      if (!arr || arr.isNull() || LAST_THREW) return null;
      let n = 0;
      try { n = arr.add(ARRLEN).readU32(); } catch (e) { return null; }
      const saved = [];
      for (let i = 0; i < n && i < 64; i++) {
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
    function setCol(c, on) { if (m.collOn) G.callSafe(m.collOn, c, [G.b8(on)]); }
    function noclipHas(c) {
      const k = c.toString();
      for (let i = 0; i < S.noclipCols.length; i++) if (S.noclipCols[i].c.toString() === k) return true;
      return false;
    }
    function restoreNoclip() {
      const list = S.noclipCols;
      S.noclipCols = []; S.noclipKey = '';
      for (let i = 0; i < list.length; i++) setCol(list[i].c, !!list[i].was);
    }
    function restoreWall() {
      if (!S.wall) return;
      const list = S.wall.cols;
      S.wall = null;
      for (let i = 0; i < list.length; i++) if (!noclipHas(list[i].c)) setCol(list[i].c, !!list[i].was);
    }
    function tickNoclip(now) {
      if (!S.tog.noclip) { if (S.noclipCols.length || S.noclipKey) restoreNoclip(); return; }
      const root = ensureRoot(); if (!root || !m.collOn) return;
      const key = root.toString();
      if (S.noclipKey !== key) {
        restoreNoclip();
        const saved = disableCols(root);
        if (saved) { S.noclipCols = saved; S.noclipKey = key; }
        return;
      }
      if (S.wall && now >= S.wall.at) restoreWall();
      if (m.collEnabled) {
        for (let i = 0; i < S.noclipCols.length; i++) {
          const s = S.noclipCols[i];
          const r = G.callSafe(m.collEnabled, s.c, []);
          if (r && !r.isNull() && !LAST_THREW && G.bool(r)) setCol(s.c, false);
        }
      }
    }
    function tickWall(now) {
      if (S.wall && now >= S.wall.at) restoreWall();
    }
    function tpMove(dx, dy, dz, wall) {
      if (S.isGtag) { say('Gorilla Tag: teleports off, use gtagmenu wrist fly'); return false; }
      const root = ensureRoot(true);
      if (!root) { say('no player rig'); return false; }
      const p = posOfT(root);
      G.callSafe(m.setPos, root, [G.vec(p.x + dx, p.y + dy, p.z + dz)]);
      if (LAST_THREW) { say('teleport blocked'); return false; }
      zeroVel(true);
      if (wall && m.collOn && CO && m.compsInChild) {
        restoreWall();
        const saved = disableCols(root);
        if (saved) S.wall = { cols: saved, at: Date.now() + 450 };
      }
      say(wall ? 'teleported through wall' : 'teleported');
      return true;
    }
    function tpUp() {
      const a = Math.max(0.5, Number(S.val.c_tp) || 5);
      tpMove(0, a, 0, false);
    }
    function tpFwd() {
      const c = camT(); if (!c) { say('no camera'); return; }
      const f = fwdOf(c); const len = Math.hypot(f.x, f.y, f.z);
      if (!isFinite(len) || len < 0.01) { say('no direction'); return; }
      const a = Math.max(0.5, Number(S.val.c_tp) || 5);
      tpMove((f.x / len) * a, (f.y / len) * a, (f.z / len) * a, false);
    }
    function tpWall() {
      const c = camT(); if (!c) { say('no camera'); return; }
      const f = fwdOf(c); const len = Math.hypot(f.x, f.y, f.z);
      if (!isFinite(len) || len < 0.01) { say('no direction'); return; }
      const a = Math.max(0.5, Number(S.val.c_tp) || 5);
      tpMove((f.x / len) * a, (f.y / len) * a, (f.z / len) * a, true);
    }
    function resetMove() {
      S.tog.vel_fly = false; S.tog.orbit = false; S.tog.noclip = false;
      S.orbitC = null;
      restoreWall();
      restoreNoclip();
      zeroVel(true);
      if (S.isGtag) { S.gtFlyOn = false; S.gtFlyHeld = false; try { gtZeroVel(); } catch (e) {} }
      say('movement reset');
      if (S.open) refresh();
    }

    // --------------------------------------------------------------- arms
    function armFloatArg(mm) {
      try {
        const t = paramType(mm, 0);
        return t === 0x0c || t === 0x0d;
      } catch (e) { return false; }
    }
    function armIsStatic(mm) {
      try {
        if (!F.mFlags) return true;
        const buf = Memory.alloc(4);
        const fl = F.mFlags(mm, buf) >>> 0;
        return (fl & 0x0010) !== 0;
      } catch (e) { return true; }
    }
    function scanArmSetter(k) {
      if (!k) return null;
      const names = ['set_armLength', 'SetArmLength', 'set_ArmLength', 'set_armReach', 'SetArmReach', 'set_ArmsLength'];
      for (let i = 0; i < names.length; i++) {
        const mm = G.meth(k, names[i], 1);
        if (mm && !mm.isNull() && armFloatArg(mm)) return mm;
      }
      if (!F.meths || !F.mName || !F.mPar) return null;
      const it = Memory.alloc(Process.pointerSize);
      it.writePointer(ptr(0));
      for (let i = 0; i < 512; i++) {
        let mm;
        try { mm = F.meths(k, it); } catch (e) { break; }
        if (!mm || mm.isNull()) break;
        const np = F.mName(mm);
        if (!np || np.isNull()) continue;
        let nm = '';
        try { nm = np.readUtf8String() || ''; } catch (e) { continue; }
        if (!/^set_?arm_?s?_?(?:length|reach|scale)$/i.test(nm)) continue;
        let argc = 0;
        try { argc = F.mPar(mm) >>> 0; } catch (e) { continue; }
        if (argc === 1 && armFloatArg(mm)) return mm;
      }
      return null;
    }
    function armAddClass(out, seen, k) {
      if (!k || k.isNull()) return;
      const key = k.toString();
      if (seen.has(key)) return;
      seen.add(key); out.push(k);
    }
    function directArmClasses() {
      const out = [];
      const seen = new Set();
      const names = ['PlayerArms', 'PlayerArm', 'Arms', 'ArmController', 'ArmLength', 'ArmsController'];
      const nss = ['', 'Yeeps', 'Game', 'Player', 'Characters'];
      for (let i = 0; i < names.length; i++) for (let j = 0; j < nss.length; j++) armAddClass(out, seen, cls(nss[j], names[i]));
      const fb = ['PlayerArms', 'Player', 'PlayerController', 'PlayerCharacter'];
      for (let i = 0; i < fb.length; i++) armAddClass(out, seen, cls('', fb[i]));
      return out;
    }
    function scannedArmClasses() {
      const out = [];
      if (!F.imgCount || !F.imgClass || !F.kName) return out;
      const seen = new Set();
      let total = 0;
      for (let ii = 0; ii < IMGS.length && out.length < 4; ii++) {
        let n = 0;
        try { n = F.imgCount(IMGS[ii]) >>> 0; } catch (e) { n = 0; }
        const lim = Math.min(n, 30000);
        for (let i = 0; i < lim && total < 40000 && out.length < 4; i++) {
          total++;
          let k = null;
          try { k = F.imgClass(IMGS[ii], i); } catch (e) { continue; }
          if (!k || k.isNull()) continue;
          let nm = '';
          try { const sp = F.kName(k); if (sp && !sp.isNull()) nm = sp.readUtf8String() || ''; } catch (e) { continue; }
          if (/^(?:player)?arms?(?:controller|manager|length)?$/i.test(nm)) armAddClass(out, seen, k);
        }
      }
      return out;
    }
    function armApi() {
      if (S.armSearched) return S.armApi;
      S.armSearched = true;
      S.armApi = null;
      try {
        const pick = function (list) {
          for (let i = 0; i < list.length; i++) {
            const mm = scanArmSetter(list[i]);
            if (mm) return { k: list[i], m: mm, cls: clsLabel(list[i]), static: armIsStatic(mm) };
          }
          return null;
        };
        S.armApi = pick(directArmClasses());
        if (!S.armApi && !S.isGtag) S.armApi = pick(scannedArmClasses());
      } catch (e) { S.armApi = null; }
      try { send('[goldeneyes] arms: ' + (S.armApi ? 'game method ' + S.armApi.cls : (gtFields() ? 'controller fields ' + clsLabel(S.gtFld.k) : 'hand stretch fallback'))); } catch (e) {}
      return S.armApi;
    }
    function armLocalObject(k) {
      const root = ensureRoot();
      const arr = instancesOf(k);
      if (root) {
        for (let i = 0; i < arr.length && i < 24; i++) {
          const t = tfAny(arr[i]);
          if (t && isUnder(t, root)) return arr[i];
        }
      }
      // Not parented under the rig: ask for the singleton / local instance.
      const getters = ['get_Instance', 'get_instance', 'get_LocalPlayer', 'get_localPlayer', 'get_Local', 'get_Player', 'get_Arms', 'get_PlayerArms', 'get_Current'];
      for (let i = 0; i < getters.length; i++) {
        const mm = G.meth(k, getters[i], 0);
        if (!mm || mm.isNull()) continue;
        const r = G.callSafe(mm, null, []);
        if (r && !r.isNull() && !LAST_THREW) return r;
      }
      if (arr.length && /arm/i.test(clsLabel(k))) return arr[0];
      return null;
    }
    function invokeArm(reach) {
      const api = S.armApi || armApi();
      if (!api) return false;
      let obj = null;
      if (!api.static) {
        obj = armLocalObject(api.k);
        if (!obj) return false;
      }
      G.callSafe(api.m, obj, [G.f32(reach)]);
      if (LAST_THREW) return false;
      S.armApplied = reach;
      return true;
    }
    function restoreArmsStretch() {
      const keys = Object.keys(S.armSync);
      for (let i = 0; i < keys.length; i++) {
        const rec = S.armSync[keys[i]];
        if (!rec || !rec.t) continue;
        try {
          const cur = posOfT(rec.t);
          const near = Math.abs(cur.x - rec.lx) < 0.002 && Math.abs(cur.y - rec.ly) < 0.002 && Math.abs(cur.z - rec.lz) < 0.002;
          if (near && rec.orig) G.callSafe(m.setPos, rec.t, [G.vec(rec.orig.x, rec.orig.y, rec.orig.z)]);
        } catch (e) {}
      }
      S.armSync = {};
    }
    function restoreArms() {
      if (S.armOkAt) {
        invokeArm(1);
        S.armOkAt = 0;
        S.armApplied = 1;
      }
      restoreArmsStretch();
      if (S.gtArmOn || Object.keys(S.gtArm).length || S.gtMaxOff > 0) restoreGtArms();
      S.armOn = false;
      S.armSource = '';
    }
    // Real controller transforms (the gtagmenu.js long arms method): stretch
    // left/right controller transforms away from the head and raise the game's
    // arm length clamp. Called every tick and from the Player.LateUpdate hook.
    function gtArmTick(reach) {
      if (!S.tog.long_arms) return false;
      const f = gtFields();
      const p = gtPlayerObj();
      if (!f || !p) return false;
      const lc = f.lc > 0 ? ptrAt(p, f.lc) : null;
      const rc = f.rc > 0 ? ptrAt(p, f.rc) : null;
      if (!lc && !rc) return false;
      const hc = f.hc > 0 ? ptrAt(p, f.hc) : null;
      let headT = hc ? tfAny(hc) : null;
      if (!headT) { if (!S.gtHeadT || S.gtHeadT.isNull()) S.gtHeadT = camT(); headT = S.gtHeadT; }
      if (!headT) return false;
      const head = posOfT(headT);
      if (!isFinite(head.x) || !isFinite(head.y) || !isFinite(head.z)) return false;
      if (!S.gtArmOn) {
        S.gtArmOn = true;
        S.gtArm = {};
        S.gtMaxOff = -1;
        if (f.max > 0) {
          try {
            const v = p.add(f.max).readFloat();
            S.gtBaseMax = (isFinite(v) && v > 0.05 && v < 100) ? v : 1;
            S.gtMaxOff = f.max;
          } catch (e) { S.gtMaxOff = -1; }
        }
      }
      // Raise the game's arm length clamp so stretched reach is not cut off.
      if (S.gtMaxOff > 0) { try { p.add(S.gtMaxOff).writeFloat(S.gtBaseMax * reach); } catch (e) {} }
      const trs = [lc, rc];
      let moved = 0;
      for (let i = 0; i < 2; i++) {
        const tr = trs[i];
        if (!tr) continue;
        const cur = posOfT(tr);
        const key = tr.toString();
        const rec = S.gtArm[key];
        let rel = null;
        if (rec && Math.abs(cur.x - rec.lx) < 0.0015 && Math.abs(cur.y - rec.ly) < 0.0015 && Math.abs(cur.z - rec.lz) < 0.0015) {
          // Tracking has not overwritten our write yet: reuse the raw offset (no compounding).
          rel = rec.rel;
        } else {
          rel = { x: cur.x - head.x, y: cur.y - head.y, z: cur.z - head.z };
        }
        const tx = head.x + rel.x * reach, ty = head.y + rel.y * reach, tz = head.z + rel.z * reach;
        G.callSafe(m.setPos, tr, [G.vec(tx, ty, tz)]);
        if (!LAST_THREW) {
          S.gtArm[key] = { t: tr, rel: rel, lx: tx, ly: ty, lz: tz, orig: rec ? rec.orig : { x: cur.x, y: cur.y, z: cur.z } };
          moved++;
        }
      }
      return moved > 0;
    }
    function restoreGtArms() {
      const p = gtPlayerObj();
      if (p && S.gtMaxOff > 0) {
        try { p.add(S.gtMaxOff).writeFloat(S.gtBaseMax || 1); } catch (e) {}
      }
      // Put the hands back if the game has not overwritten our write yet.
      const keys = Object.keys(S.gtArm);
      for (let i = 0; i < keys.length; i++) {
        const rec = S.gtArm[keys[i]];
        if (!rec || !rec.t || !rec.orig) continue;
        try {
          const cur = posOfT(rec.t);
          if (Math.abs(cur.x - rec.lx) < 0.002 && Math.abs(cur.y - rec.ly) < 0.002 && Math.abs(cur.z - rec.lz) < 0.002) {
            G.callSafe(m.setPos, rec.t, [G.vec(rec.orig.x, rec.orig.y, rec.orig.z)]);
          }
        } catch (e) {}
      }
      S.gtArm = {};
      S.gtMaxOff = -1;
      S.gtArmOn = false;
    }
    // Frame sync: run controller arms and Gorilla Tag wrist fly inside the
    // game's own Player LateUpdate / Update (gtagmenu.js does the same).
    function installGtHook() {
      if (S.gtHooked || typeof Interceptor === 'undefined') return;
      const now = Date.now();
      if (S.gtHookAt && now - S.gtHookAt < 2000) return;
      S.gtHookAt = now;
      const f = gtFields();
      let k = f ? f.k : null;
      if (!k) {
        const list = [['GorillaLocomotion', 'GTPlayer'], ['GorillaLocomotion', 'Player'], ['', 'GorillaPlayer']];
        for (let i = 0; i < list.length && !k; i++) k = cls(list[i][0], list[i][1]);
      }
      if (!k) return;
      let mm = null;
      try { mm = G.meth(k, 'LateUpdate', 0); } catch (e) { mm = null; }
      if (!mm || mm.isNull()) { try { mm = G.meth(k, 'Update', 0); } catch (e) { mm = null; } }
      if (!mm || mm.isNull()) return;
      let mp = null;
      try { mp = mm.readPointer(); } catch (e) { mp = null; }
      if (!mp || mp.isNull()) return;
      try {
        if (typeof Process.findRangeByAddress === 'function') {
          const range = Process.findRangeByAddress(mp);
          if (!range || !/x/.test(range.protection || '')) return;
        }
      } catch (e) {}
      try {
        S.gtHook = Interceptor.attach(mp, {
          onEnter: function () {
            if (S.dead) return;
            try { if (S.tog.long_arms) gtArmTick(Number(S.val.c_arm) || 2); } catch (e) {}
            try { if (S.isGtag && S.tog.vel_fly && !S.open) gtWristFly(); } catch (e) {}
          }
        });
        S.gtHooked = true;
        try { send('[goldeneyes] frame hook on ' + clsLabel(k) + ' (controller arms + wrist fly)'); } catch (e) {}
      } catch (e) { S.gtHook = null; }
    }
    function armSrcShort() {
      if (S.armSource === 'api') return 'game';
      if (S.armSource === 'fields') return 'fields';
      if (S.armSource === 'stretch') return 'stretch';
      if (S.armApi) return 'game';
      try { if (gtFields()) return 'fields'; } catch (e) {}
      return 'stretch';
    }
    function tickArms() {
      if (!S.gtHooked && (S.isGtag || S.tog.long_arms)) { try { installGtHook(); } catch (e) {} }
      const on = !!S.tog.long_arms;
      const reach = Number(S.val.c_arm) || 2;
      if (on && reach > 1.001) {
        const now = Date.now();
        const api = armApi();
        if (api) {
          if (S.armOkAt && S.armApplied === reach && now - S.armOkAt < 700) { S.armOn = true; S.armSource = 'api'; return; }
          if (now - (S.armFailAt || 0) > 2500) {
            if (invokeArm(reach)) {
              S.armOkAt = now;
              S.armOn = true;
              S.armSource = 'api';
              restoreArmsStretch();
              if (S.gtArmOn) restoreGtArms();
              return;
            }
            S.armFailAt = now;
            S.armOkAt = 0;
          }
          if (S.armOkAt) { S.armOn = true; S.armSource = 'api'; return; }
        } else if (S.armOkAt) { S.armOkAt = 0; }
        // Second path: real controller transforms (Gorilla Tag / gtagmenu way).
        if (gtArmTick(reach)) {
          restoreArmsStretch();
          S.armOn = true;
          S.armSource = 'fields';
          return;
        }
        if (S.gtArmOn) restoreGtArms();
        // Last path: stretch the real hand transforms.
        const root = ensureRoot(); const cam = camT();
        if (!root || !cam) return;
        const rk = root.toString();
        if (S.armRoot !== rk) {
          if (S.armRoot) restoreArmsStretch();
          S.armRoot = rk;
        }
        const head = posOfT(cam);
        const hs = findHands();
        const list = [hs.l, hs.r];
        let moved = 0;
        for (let i = 0; i < 2; i++) {
          const tr = list[i];
          if (!tr) continue;
          const cur = posOfT(tr);
          const key = tr.toString();
          let rec = S.armSync[key];
          if (!rec) {
            rec = { t: tr, orig: { x: cur.x, y: cur.y, z: cur.z }, rel: null, lx: 0, ly: 0, lz: 0 };
            S.armSync[key] = rec;
          }
          let rel;
          if (rec.rel && Math.abs(cur.x - rec.lx) < 0.0015 && Math.abs(cur.y - rec.ly) < 0.0015 && Math.abs(cur.z - rec.lz) < 0.0015) {
            // Tracking has not overwritten our write yet: reuse the raw offset (no compounding).
            rel = rec.rel;
          } else {
            rel = { x: cur.x - head.x, y: cur.y - head.y, z: cur.z - head.z };
            rec.rel = rel;
          }
          const tx = head.x + rel.x * reach;
          const ty = head.y + rel.y * reach;
          const tz = head.z + rel.z * reach;
          G.callSafe(m.setPos, tr, [G.vec(tx, ty, tz)]);
          if (!LAST_THREW) { rec.lx = tx; rec.ly = ty; rec.lz = tz; moved++; }
        }
        S.armOn = moved > 0;
        S.armSource = moved > 0 ? 'stretch' : '';
      } else {
        if (S.armOkAt) {
          invokeArm(1);
          S.armOkAt = 0;
          S.armApplied = 1;
          S.armOn = false;
        }
        if (S.armOn || Object.keys(S.armSync).length) restoreArmsStretch();
        if (S.gtArmOn || Object.keys(S.gtArm).length || S.gtMaxOff > 0) restoreGtArms();
        S.armOn = false;
        S.armSource = '';
      }
    }

    // ------------------------------------------------------------- targets
    function instancesOf(k) {
      if (!k) return [];
      const t = G.type(k);
      if (!t || t.isNull()) return [];
      let r = null;
      if (m.find) r = G.callSafe(m.find, null, [t]);
      if ((!r || r.isNull() || LAST_THREW) && m.find2) r = G.callSafe(m.find2, null, [t, G.i32(0)]);
      if ((!r || r.isNull() || LAST_THREW) && m.find3) r = G.callSafe(m.find3, null, [t, G.i32(0), G.i32(0)]);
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
    const NOISE_NS = /^(UnityEngine|Unity|System|mscorlib|Mono|Microsoft|Windows|Photon|Fusion|Oculus|OVR|Meta|XR|TMPro|TextMeshPro|DOTween|Newtonsoft|Il2Cpp|Interop|Firebase|Google|PlayFab|Pico|OpenXR|Mirror|FishNet|Steamworks|Cinemachine|Spatial|Nakama|BepInEx|MelonLoader|JetBrains|Sirenix|DG|Cysharp|UniTask|Audio|Render|UI)/i;
    const BAD_NAME = /rigidbody|ragdoll|rigbuilder|rigging|rigsettings|config|setting|button|menu|canvas|input|handler|spawn|damage|health|animator|animation|locomotion|movement|audio|sound|hud|networkrunner|networkobject|networkbehaviour|networktransform|networkinput|playerref|playerloop|charactercontroller|monobehaviour|manager|director|catalog|factory|cache|save|steam|playfab|auth|gameobject|collider|renderer|material|shader|texture|mesh|bone|skeleton|footstep|voice|chat|microphone|inventory|shop|quest|cosmetic|leaderboard|server|session|login|account|title|screen|panel|frame|fade|loading|effect|particle|flare|spawner|board|door|glass|corpse|sonar|wound|pickup|item|weapon|gun|tool|grab|rigid|structure|layout|style|property|event|data|info|zone|area|trigger|label|text|icon|slot|preview|template|dummy/i;
    const CAND_RE = /player|character|avatar|creature|monster|entity|pawn|gorilla|ape|zombie|npc|animal|rig/i;
    function candidates() {
      if (S.cand) return S.cand;
      const out = [];
      const seen = new Set();
      function consider(k, nm, ns) {
        if (!k || !nm) return;
        if (!CAND_RE.test(nm) || BAD_NAME.test(nm)) return;
        if (ns && NOISE_NS.test(ns)) return;
        const key = k.toString();
        if (seen.has(key)) return;
        seen.add(key);
        let sc = 1;
        if (/player/i.test(nm)) sc += 4;
        if (/networkplayer|playercharacter|playercontroller|playerrig|playeravatar/i.test(nm)) sc += 2;
        if (/^(player|character)$/i.test(nm)) sc += 1;
        if (/monster|enemy|npc/i.test(nm)) sc += 1;
        out.push({ k: k, name: nm, ns: ns || '', score: sc });
      }
      if (F.imgCount && F.imgClass && F.kName) {
        let total = 0;
        for (let ii = 0; ii < IMGS.length; ii++) {
          let n = 0;
          try { n = F.imgCount(IMGS[ii]) >>> 0; } catch (e) { n = 0; }
          const lim = Math.min(n, 30000);
          for (let i = 0; i < lim && total < 100000; i++) {
            total++;
            let k = null;
            try { k = F.imgClass(IMGS[ii], i); } catch (e) { continue; }
            if (!k || k.isNull()) continue;
            let nm = '';
            try { const np = F.kName(k); if (np && !np.isNull()) nm = np.readUtf8String() || ''; } catch (e) { continue; }
            if (!nm || !CAND_RE.test(nm) || BAD_NAME.test(nm)) continue;
            let ns = '';
            try { const sp = F.kNs ? F.kNs(k) : null; if (sp && !sp.isNull()) ns = sp.readUtf8String() || ''; } catch (e) { ns = ''; }
            consider(k, nm, ns);
          }
        }
      }
      const fb = [['', 'Player'], ['', 'PlayerController'], ['', 'PlayerCharacter'], ['', 'NetworkPlayer'], ['', 'PlayerAvatar'], ['', 'Character']];
      for (let i = 0; i < fb.length; i++) { const k = cls(fb[i][0], fb[i][1]); if (k) consider(k, fb[i][1], fb[i][0]); }
      out.sort((a, b) => b.score - a.score || a.name.localeCompare(b.name));
      S.cand = out.slice(0, 32);
      return S.cand;
    }
    function targets(force) {
      const now = Date.now();
      if (!force && S.tgtAt && now - S.tgtAt < 700) return S.tgts;
      S.tgtAt = now;
      if ((!S.tgts || S.tgts.length === 0) && now - S.imgCheckAt > 3000) refreshImages();
      const root = ensureRoot();
      const panelT = S.panel ? S.panel.t : null;
      const out = [];
      const seenO = new Set(), seenT = new Set();
      const list = candidates();
      for (let ci = 0; ci < list.length && out.length < 24; ci++) {
        const c = list[ci];
        const arr = instancesOf(c.k);
        for (let i = 0; i < arr.length && out.length < 24; i++) {
          const o = arr[i];
          const ok = o.toString();
          if (seenO.has(ok)) continue;
          const t = tfAny(o);
          if (!t) continue;
          const tk = t.toString();
          if (seenT.has(tk)) continue;
          if (root && isUnder(t, root)) continue;
          if (panelT && isUnder(t, panelT)) continue;
          let dup = false;
          for (let j = 0; j < out.length; j++) {
            if (isUnder(t, out[j].t) || isUnder(out[j].t, t)) { dup = true; break; }
          }
          if (dup) continue;
          seenO.add(ok); seenT.add(tk);
          let nm = nameOfT(t);
          if (!nm) nm = c.name;
          out.push({ p: o, t: t, name: nm });
        }
      }
      S.tgts = out;
      return out;
    }
    function rbOfObj(o) {
      if (!o || !RB || !m.compInChild) return null;
      const k = o.toString();
      if (S.rbCache[k] !== undefined) return S.rbCache[k];
      let rb = null;
      const r = G.callSafe(m.compInChild, o, [G.type(RB)]);
      if (r && !r.isNull() && !LAST_THREW) rb = r;
      if (Object.keys(S.rbCache).length > 128) S.rbCache = {};
      S.rbCache[k] = rb;
      return rb;
    }
    function doPull(now, mult) {
      const cam = camT();
      if (!cam) return;
      const me = posOfT(cam);
      const list = targets(false);
      const base = Math.max(1, Number(S.val.c_pull) || 8) * (mult || 1);
      let n = 0;
      for (let i = 0; i < list.length; i++) {
        const it = list[i];
        const tp = posOfT(it.t);
        let dx = me.x - tp.x, dy = (me.y - 0.25) - tp.y, dz = me.z - tp.z;
        const dist = Math.hypot(dx, dy, dz);
        if (!isFinite(dist) || dist < 0.35 || dist > 90) continue;
        dx /= dist; dy /= dist; dz /= dist;
        const sp = Math.min(base, dist * 3.0 + 1.0);
        const rb = rbOfObj(it.p);
        if (rb && m.vel) {
          if (m.kin) G.callSafe(m.kin, rb, [G.b8(false)]);
          G.callSafe(m.vel, rb, [G.vec(dx * sp, dy * sp, dz * sp)]);
          if (!LAST_THREW) n++;
        } else {
          G.callSafe(m.setPos, it.t, [G.vec(tp.x + dx * sp * 0.05, tp.y + dy * sp * 0.05, tp.z + dz * sp * 0.05)]);
          if (!LAST_THREW) n++;
        }
      }
      S.pullN = n;
    }
    function tickPull(now) {
      if (now < S.pullBurstUntil) {
        if (now - S.pullAt > 45) { S.pullAt = now; doPull(now, 1.7); }
        return;
      }
      if (!S.tog.pull || S.open) return;
      const k = S.key.pull;
      if (k > 0 && !heldCode(k)) return;
      if (now - S.pullAt > 45) { S.pullAt = now; doPull(now, 1); }
    }

    // -------------------------------------------------------- flips and spin
    function copyRot(t, dst) {
      if (!m.rot) return false;
      const r = G.callSafe(m.rot, t, []);
      if (!r || r.isNull() || LAST_THREW) return false;
      try {
        for (let i = 0; i < 16; i++) dst.add(i).writeU8(r.add(BOX + i).readU8());
        return true;
      } catch (e) { return false; }
    }
    function startFlip(sign) {
      if (S.isGtag) { say('Gorilla Tag: flips off, head stays free'); return; }
      const root = ensureRoot(); const cam = camT();
      if (!root || !cam) { say('no player rig'); return; }
      if (!m.rot || !m.setRot) { say('rotation not found'); return; }
      if (S.flip) finishFlip(true);
      if (!S.flipSaveRot) S.flipSaveRot = Memory.alloc(16);
      if (!copyRot(root, S.flipSaveRot)) { say('rotation not found'); return; }
      const p = posOfT(root);
      const hp = posOfT(cam);
      const rv = rightOf(cam);
      const len = Math.hypot(rv.x, rv.y, rv.z);
      if (!isFinite(len) || len < 0.01) { say('no axis'); return; }
      S.flip = { root: root, t0: Date.now(), dur: 380, axis: { x: rv.x / len, y: rv.y / len, z: rv.z / len }, sign: sign, done: 0,
                 ox: p.x - hp.x, oy: p.y - hp.y, oz: p.z - hp.z };
      say(sign < 0 ? 'backflip' : 'frontflip');
    }
    function finishFlip(restore) {
      const f = S.flip;
      if (!f) return;
      S.flip = null;
      if (restore && S.flipSaveRot && m.setRot) {
        G.callSafe(m.setRot, f.root, [S.flipSaveRot]);
        // Put the rig back at its normal offset from the head where the head
        // is now, so a flip never teleports the player back to an old spot.
        const cam = camT();
        if (cam) {
          const cp = posOfT(cam);
          G.callSafe(m.setPos, f.root, [G.vec(cp.x + f.ox, cp.y + f.oy, cp.z + f.oz)]);
        }
      }
    }
    function tickFlip(now) {
      const f = S.flip;
      if (!f) return;
      const curRoot = ensureRoot();
      if (!curRoot || curRoot.toString() !== f.root.toString()) { S.flip = null; return; }
      if (!m.rotateAround && !m.rotate) { finishFlip(true); return; }
      const p = clamp((now - f.t0) / f.dur, 0, 1);
      const e = p < 0.5 ? 2 * p * p : 1 - 2 * (1 - p) * (1 - p);
      const want = 360 * e;
      const delta = want - f.done;
      if (delta > 0.001) {
        const cam = camT();
        const hp = cam ? posOfT(cam) : posOfT(f.root);
        if (m.rotateAround) {
          G.callSafe(m.rotateAround, f.root, [G.vec(hp.x, hp.y, hp.z), G.vec(f.axis.x, f.axis.y, f.axis.z), G.f32(f.sign * delta)]);
        } else {
          G.callSafe(m.rotate, f.root, [G.vec(f.axis.x, f.axis.y, f.axis.z), G.f32(f.sign * delta)]);
        }
        if (!LAST_THREW) f.done = want;
      }
      if (p >= 1) finishFlip(true);
    }
    function stopSpin(restore) {
      const sp = S.spin;
      S.spin = null;
      if (!sp) return;
      if (restore && sp.root && sp.saveRot && m.setRot) {
        G.callSafe(m.setRot, sp.root, [sp.saveRot]);
        // Keep the player where they are now: restore the rig offset relative
        // to the current head position instead of the old world position.
        const cam = camT();
        if (cam) {
          const cp = posOfT(cam);
          G.callSafe(m.setPos, sp.root, [G.vec(cp.x + sp.ox, cp.y + sp.oy, cp.z + sp.oz)]);
        }
      }
    }
    function tickSpin(dt) {
      if (S.isGtag || !S.tog.chaos_spin || S.open) { if (S.spin) stopSpin(true); return; }
      const root = ensureRoot(); const cam = camT();
      if (!root || !cam || !m.setRot || !m.rot || !m.rotateAround) return;
      if (!S.spin || S.spin.root.toString() !== root.toString()) {
        if (S.spin) S.spin = null;
        const save = Memory.alloc(16);
        if (!copyRot(root, save)) return;
        const p = posOfT(root);
        const hp0 = posOfT(cam);
        S.spin = { root: root, saveRot: save, ox: p.x - hp0.x, oy: p.y - hp0.y, oz: p.z - hp0.z };
      }
      if (S.flip) return;
      const hp = posOfT(cam);
      const axes = [rightOf(cam), upOf(cam), fwdOf(cam)];
      const mult = [1.0, 0.8, 0.6];
      const spd = Math.max(60, Number(S.val.c_spin) || 360);
      for (let i = 0; i < 3; i++) {
        const a = axes[i];
        const len = Math.hypot(a.x, a.y, a.z);
        if (!isFinite(len) || len < 0.01) continue;
        G.callSafe(m.rotateAround, root, [G.vec(hp.x, hp.y, hp.z), G.vec(a.x / len, a.y / len, a.z / len), G.f32(spd * mult[i] * dt)]);
      }
    }
    function resetRot() {
      S.tog.chaos_spin = false;
      finishFlip(true);
      stopSpin(true);
      say('rotation reset');
      if (S.open) refresh();
    }

    // ---------------------------------------------------------------- UI
    function hex(c, a) {
      const h = (c || '#FFFFFF').replace('#', '');
      return { r: parseInt(h.slice(0, 2), 16) / 255, g: parseInt(h.slice(2, 4), 16) / 255, b: parseInt(h.slice(4, 6), 16) / 255, a: a === undefined ? 1 : a };
    }
    function tint(h, c, a) {
      if (!h || !h.r || !m.mat || !m.col) return;
      const col = hex(c, a);
      const mm = G.callSafe(m.mat, h.r, []);
      if (!mm || mm.isNull() || LAST_THREW) return;
      if (!h.mat) h.mat = mm;
      const cp = SCR.add(240);
      cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(col.a);
      G.callSafe(m.col, mm, [cp]);
    }
    function tcol(h, c) {
      if (!h || !h.tm || !m.tCol) return;
      const col = hex(c);
      const cp = SCR.add(240);
      cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(1);
      G.callSafe(m.tCol, h.tm, [cp]);
    }
    function setActive(h, on) {
      if (!h || !h.o || !m.active) return;
      G.callSafe(m.active, h.o, [G.b8(on)]);
    }
    function empty(nm) {
      try {
        if (!F.objNew) return null;
        const go = F.objNew(GO);
        if (!go || go.isNull()) return null;
        let ok = false;
        if (m.goCtor) { G.callSafe(m.goCtor, go, []); ok = !LAST_THREW; }
        if (!ok && F.objInit) { try { F.objInit(go); ok = true; } catch (e) { ok = false; } }
        if (!ok) { G.callSafe(m.destroy, null, [go]); return null; }
        if (nm) { const js = jstr(nm); if (js) G.callSafe(m.uSetName, go, [js]); }
        const t = G.callSafe(m.goTr, go, []);
        if (!t || t.isNull()) { G.callSafe(m.destroy, null, [go]); return null; }
        return { o: go, t: t, r: null };
      } catch (e) { return null; }
    }
    function prim(type, w, h, c, a, nm) {
      if (!m.prim) return null;
      const go = G.callSafe(m.prim, null, [G.i32(type)]);
      if (!go || go.isNull() || LAST_THREW) return null;
      if (nm) { const js = jstr(nm); if (js) G.callSafe(m.uSetName, go, [js]); }
      const t = G.callSafe(m.goTr, go, []);
      if (!t || t.isNull()) { G.callSafe(m.destroy, null, [go]); return null; }
      G.callSafe(m.scale, t, [G.vec(w, h, 1)]);
      const r = m.comp ? G.callSafe(m.comp, go, [G.type(RN)]) : null;
      const rr = (r && !r.isNull() && !LAST_THREW) ? r : null;
      const h1 = { o: go, t: t, r: rr };
      tint(h1, c, a);
      return h1;
    }
    const FONTS = new Map();
    function fontFor(size) {
      if (!m.font) return null;
      if (FONTS.has(size)) return FONTS.get(size);
      let f = null;
      const names = ['Roboto', 'Noto Sans', 'Droid Sans', 'Arial', 'sans-serif'];
      for (let i = 0; i < names.length; i++) {
        const js = jstr(names[i]);
        if (!js) continue;
        f = G.callSafe(m.font, null, [js, G.i32(size)]);
        if (f && !f.isNull() && !LAST_THREW) break;
      }
      if (!f || f.isNull()) f = null;
      FONTS.set(size, f);
      return f;
    }
    function text(str, size, c, anchor, align, charSize) {
      if (!TM || !m.addComp) return null;
      const go = empty(null);
      if (!go) return null;
      const tm = G.callSafe(m.addComp, go.o, [G.type(TM)]);
      if (!tm || tm.isNull() || LAST_THREW) { kill1(go); return null; }
      const f = fontFor(size);
      if (f) G.callSafe(m.tFont, tm, [f]);
      G.callSafe(m.tSize, tm, [G.i32(size)]);
      G.callSafe(m.tChar, tm, [G.f32(charSize === undefined ? 0.002 : charSize)]);
      G.callSafe(m.tAnchor, tm, [G.i32(anchor === undefined ? 3 : anchor)]);
      G.callSafe(m.tAlign, tm, [G.i32(align === undefined ? 0 : align)]);
      const js = jstr(String(str));
      if (js) G.callSafe(m.tText, tm, [js]);
      const h1 = { o: go.o, t: go.t, tm: tm, r: null };
      tcol(h1, c);
      return h1;
    }
    function kill1(h) {
      if (!h) return;
      if (h.o) { try { G.callSafe(m.destroy, null, [h.o]); } catch (e) {} }
      if (h.mat) { const mm = h.mat; h.mat = null; try { G.callSafe(m.destroy, null, [mm]); } catch (e) {} }
    }
    function place(h, x, y, z) {
      if (!h || !S.panel) return;
      const zz = -(z === undefined ? 0.001 : z);
      G.callSafe(m.setParent, h.t, [S.panel.t, G.b8(false)]);
      G.callSafe(m.setLpos, h.t, [G.vec(x, y, zz)]);
      S.tracked.push(h);
    }
    function addText(str, size, c, x, y, z, anchor, align, charSize) {
      const h1 = text(str, size, c, anchor, align, charSize);
      if (h1) place(h1, x, y, z === undefined ? 0.004 : z);
      return h1;
    }
    function clearTracked() {
      for (let i = 0; i < S.tracked.length; i++) kill1(S.tracked[i]);
      S.tracked = [];
      S.rows = [];
      S.hover = -1;
      S.footTx = null;
      S.footShown = '';
    }
    function btn(label, x, y, w, h, act, o) {
      o = o || {};
      const base = o.danger ? COL.danger : (o.on ? COL.accent : COL.card);
      const z = o.z === undefined ? 0.004 : o.z;
      const fs = o.fs || 30;
      const h1 = prim(5, w, h, base, 1, 'ge_btn');
      if (!h1) return null;
      h1.w = w; h1.h = h;
      place(h1, x, y, z);
      let fill = null;
      const fillW = w - 0.008;
      const fillX = x - w / 2 + 0.004;
      const fillH = h - 0.008;
      if (o.frac !== undefined) {
        const fw = Math.max(0.004, fillW * clamp(o.frac, 0, 1));
        fill = prim(5, fw, fillH, COL.accent, 0.55, 'ge_fill');
        if (fill) place(fill, fillX + fw / 2, y, z + 0.001);
      }
      const small = !!o.center || w < 0.06;
      const fg = o.on ? COL.bg : (o.danger ? '#FFFFFF' : COL.ink);
      const tx = small
        ? addText(label, fs, fg, x, y, z + 0.002, 4, 1, o.cs === undefined ? 0.0015 : o.cs)
        : addText(label, fs, fg, x - w / 2 + 0.009, y, z + 0.002, 3, 0, o.cs === undefined ? 0.0019 : o.cs);
      const rec = { o: h1.o, t: h1.t, r: h1.r, x: x, y: y, w: w, h: h, act: act, base: base, on: !!o.on, danger: !!o.danger,
                    label: label, kind: 'btn', hotColor: base, lbl: tx, fg: fg,
                    slider: o.sliderId || '', fill: fill, fillW: fillW, fillX: fillX, fillH: fillH, fillZ: z + 0.001 };
      S.rows.push(rec);
      return rec;
    }
    function tabBtn(label, x, y, active, act) {
      return btn(label, x, y, TAB_W, 0.026, act, { on: active, center: true, fs: 24, cs: 0.0015, z: 0.004 });
    }

    // ---------------------------------------------------------- menu state
    function valText(id) {
      if (id === 'c_dir') return DIRS[clampI(Number(S.val.c_dir), 0, 2)];
      return fmtVal(id);
    }
    function tglRow(name, id) {
      const on = !!S.tog[id];
      const tag = keyTag(S.key[id]);
      return {
        label: name + ': ' + (on ? 'ON' : 'OFF') + (tag !== '-' ? '   [' + tag + ']' : ''),
        on: on,
        act: function () { toggle(id); }
      };
    }
    function cycleRow(name, id, arr, extra) {
      return {
        label: name + ': ' + valText(id) + (extra ? '   ' + extra : ''),
        act: function () {
          if (id === 'c_dir') S.val.c_dir = (clampI(S.val.c_dir, 0, 2) + 1) % 3;
          else if (arr) {
            let best = 0, bd = 1e9;
            const cur = Number(S.val[id]) || 0;
            for (let i = 0; i < arr.length; i++) { const d = Math.abs(arr[i] - cur); if (d < bd) { bd = d; best = i; } }
            S.val[id] = arr[(best + 1) % arr.length];
          }
          if (S.open) refresh();
        }
      };
    }
    function sliderRow(name, id) {
      return { label: name + ': ' + fmtVal(id), slider: id, act: function () {}, on: false };
    }
    function actRow(name, fn, extra) {
      return { label: name + (extra ? '   ' + extra : ''), act: fn };
    }
    function keyTagFor(id) { const t = keyTag(S.key[id]); return t === '-' ? '' : '[' + t + ']'; }
    function rowsFor(tab) {
      if (tab === 0) {
        if (S.isGtag) {
          return [
            tglRow('WRIST FLY', 'vel_fly'),
            sliderRow('FLY SPEED', 'c_speed'),
            actRow('GT MODE', function () { say('Gorilla Tag: body velocity only, head stays free'); }),
            tglRow('NOCLIP', 'noclip'),
            actRow('RESET MOVEMENT', resetMove),
            actRow('FULL GT MENU', function () { say('gtagmenu.js has wrist fly, long arms, rig and player mods'); })
          ];
        }
        return [
          tglRow('VELOCITY FLIGHT', 'vel_fly'),
          cycleRow('FLY DIRECTION', 'c_dir', null),
          sliderRow('FLY SPEED', 'c_speed'),
          tglRow('ORBIT', 'orbit'),
          sliderRow('ORBIT RADIUS', 'c_orbit'),
          actRow('TELEPORT UP', tpUp, keyTagFor('tp_up')),
          actRow('TELEPORT FORWARD', tpFwd, keyTagFor('tp_fwd')),
          actRow('TELEPORT THROUGH WALLS', tpWall, keyTagFor('tp_wall')),
          sliderRow('TELEPORT AMOUNT', 'c_tp'),
          tglRow('NOCLIP', 'noclip'),
          actRow('RESET MOVEMENT', resetMove)
        ];
      }
      if (tab === 1) {
        return [
          tglRow('LONG ARMS', 'long_arms'),
          sliderRow('ARM LENGTH', 'c_arm'),
          actRow('RESET ARMS', function () { S.tog.long_arms = false; restoreArms(); say('arms reset'); if (S.open) refresh(); }),
          actRow('ARM SOURCE', function () {
            const a = armApi();
            if (a) { say('game method: ' + a.cls); return; }
            const gf = gtFields();
            if (gf) { say('controller fields: ' + clsLabel(gf.k)); return; }
            say('hand stretch fallback');
          }),
          actRow('HANDS FOUND', function () { S.handsAt = 0; const hs = findHands(true); say('right ' + (hs.r ? 'ok' : 'no') + ', left ' + (hs.l ? 'ok' : 'no')); }),
          actRow('HOW IT WORKS', function () { say('game method, then controller fields, then hand stretch'); })
        ];
      }
      if (tab === 2) {
        return [
          tglRow('PULL PLAYERS', 'pull'),
          sliderRow('PULL STRENGTH', 'c_pull'),
          actRow('PULL EVERYONE NOW', function () { S.pullBurstUntil = Date.now() + 1400; doPull(Date.now(), 1.6); say('pulling ' + S.pullN); }),
          actRow('PLAYERS SEEN', function () { const n = targets(true).length; say(n + ' players seen'); }),
          actRow('NOTE', function () { say('pull is best effort, server can snap back'); })
        ];
      }
      if (tab === 3) {
        return [
          actRow('BACKFLIP', function () { startFlip(-1); }, keyTagFor('backflip')),
          actRow('FRONTFLIP', function () { startFlip(1); }, keyTagFor('frontflip')),
          tglRow('CHAOS SPIN', 'chaos_spin'),
          sliderRow('SPIN SPEED', 'c_spin'),
          actRow('RESET ROTATION', resetRot),
          actRow('NOTE', function () { say('flips and spin are smooth and fast'); })
        ];
      }
      return [
        actRow('RECENTER PANEL', function () { if (placePanel()) { say('recentered'); refresh(); } }),
        actRow('PANIC / STOP ALL', function () { panic(); refresh(); }, '[LS+RS]'),
        actRow('CONFIG LINK', function () { say(S.cfgRaw ? 'linked to app config' : 'waiting for app config'); }),
        actRow('INPUT', function () { say('input ' + S.input); }),
        actRow('60 HZ / OCULAR', function () { say('60 Hz, recording and Ocular Migraine are in the app page'); }),
        actRow('STATUS', function () {
          const hs = findHands();
          say('rig ' + (ensureRoot() ? 'ok' : 'no') + ' hands ' + ((hs.r || hs.l) ? 'ok' : 'no') + ' arms ' + armSrcShort() + ' tgts ' + (S.tgts ? S.tgts.length : 0));
        }),
        actRow('VERSION', function () { say('GOLDENEYES ' + VERSION); }, VERSION),
        actRow('UNLOAD MENU', function () { dispose(); }, '')
      ];
    }
    function footDefault() {
      return 'RT click   L-stick up / R-stick down   ' + (S.tab + 1) + '/' + TAB_NAMES.length;
    }
    function footText(txt) {
      const t = String(txt);
      if (S.footShown === t) return;
      S.footShown = t;
      if (S.footTx && S.footTx.tm && m.tText) { const js = jstr(t); if (js) G.callSafe(m.tText, S.footTx.tm, [js]); }
    }
    function hoverPaint() {
      for (let i = 0; i < S.rows.length; i++) {
        const r = S.rows[i];
        const hovered = i === S.hover;
        const want = hovered ? (r.on ? COL.accentHot : COL.hot) : r.base;
        if (r.hotColor !== want) { r.hotColor = want; tint(r, want, 1); }
      }
    }
    function render() {
      if (!S.panel || S.dead) return;
      clearTracked();
      addText('GOLDENEYES', 46, COL.accent, -PW / 2 + 0.03, 0.155, 0.004, 3, 0, 0.0032);
      addText(S.isGtag ? ('GAME MENU ' + VERSION + '  -  GT wrist fly') : ('GAME MENU ' + VERSION + '  -  no headlock'), 22, COL.dim, PW / 2 - 0.03, 0.155, 0.004, 5, 2, 0.0014);
      for (let i = 0; i < TAB_NAMES.length; i++) {
        (function (idx) {
          tabBtn(TAB_NAMES[idx], -PW / 2 + 0.03 + TAB_W / 2 + idx * (TAB_W + 0.004), 0.117, idx === S.tab, function () {
            S.tab = idx; S.scroll = 0; refresh();
          });
        })(i);
      }
      const list = rowsFor(S.tab);
      S.maxScroll = Math.max(0, list.length - VIS);
      if (S.scroll > S.maxScroll) S.scroll = S.maxScroll;
      if (S.scroll < 0) S.scroll = 0;
      const shown = Math.min(list.length, S.scroll + VIS);
      for (let i = S.scroll; i < shown; i++) {
        const d = list[i];
        const o = { on: !!d.on, danger: !!d.danger, fs: 30, cs: 0.0019, z: 0.004 };
        if (d.slider) {
          const sl = SLIDERS[d.slider];
          o.sliderId = d.slider;
          o.frac = sl ? (Number(S.val[d.slider]) - sl.min) / (sl.max - sl.min) : 0;
        }
        btn(d.label, 0, ROW0_Y - (i - S.scroll) * STEP, ROW_W, ROW_H, d.act, o);
      }
      const fb = prim(5, PW - 0.04, 0.032, COL.foot, 1, 'ge_foot');
      if (fb) place(fb, 0, -0.155, 0.003);
      S.footTx = addText(S.status && Date.now() - S.statusAt < 2600 ? S.status : footDefault(), 24, COL.accent, -PW / 2 + 0.03, -0.155, 0.005, 3, 0, 0.0016);
      S.footShown = S.footTx ? (S.status && Date.now() - S.statusAt < 2600 ? S.status : footDefault()) : '';
      hoverPaint();
    }
    function refresh() { if (!S.dead) { try { render(); } catch (e) { reportErr(e); } } }
    function pickFrom(src) {
      const o = posOfT(src), f = fwdOf(src);
      const pt = S.panel.t;
      const p = posOfT(pt), n = fwdOf(pt);
      const den = n.x * f.x + n.y * f.y + n.z * f.z;
      if (Math.abs(den) < 1e-4) return { i: -1, lx: NaN };
      const t = ((p.x - o.x) * n.x + (p.y - o.y) * n.y + (p.z - o.z) * n.z) / den;
      if (t < 0.05 || t > 3) return { i: -1, lx: NaN };
      const rr = rightOf(pt), uu = upOf(pt);
      const dx = o.x + f.x * t - p.x, dy = o.y + f.y * t - p.y, dz = o.z + f.z * t - p.z;
      const lx = dx * rr.x + dy * rr.y + dz * rr.z;
      const ly = dx * uu.x + dy * uu.y + dz * uu.z;
      for (let i = 0; i < S.rows.length; i++) {
        const w = S.rows[i];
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
      const o = posOfT(c), f = fwdOf(c), u = upOf(c);
      const dist = 0.58;
      G.callSafe(m.setPos, S.panel.t, [G.vec(o.x + f.x * dist - u.x * 0.02, o.y + f.y * dist - u.y * 0.02, o.z + f.z * dist - u.z * 0.02)]);
      if (LAST_THREW) return false;
      if (m.rot && m.setRot) {
        const qr = G.callSafe(m.rot, c, []);
        if (qr && !qr.isNull() && !LAST_THREW) G.callSafe(m.setRot, S.panel.t, [qr.add(BOX)]);
      } else {
        G.callSafe(m.setFwd, S.panel.t, [G.vec(f.x, f.y, f.z)]);
      }
      return true;
    }

    // -------------------------------------------------------------- actions
    function toggle(id) {
      if (S.isGtag && (id === 'orbit' || id === 'chaos_spin')) {
        S.tog[id] = false;
        say('Gorilla Tag: ' + id.replace(/_/g, ' ') + ' off, use gtagmenu.js');
        if (S.open) refresh();
        return;
      }
      S.tog[id] = !S.tog[id];
      if (id === 'vel_fly' && !S.tog.vel_fly && S.isGtag) { S.gtFlyOn = false; S.gtFlyHeld = false; try { gtZeroVel(); } catch (e) {} }
      if (id === 'long_arms' && !S.tog.long_arms) restoreArms();
      if (id === 'noclip' && !S.tog.noclip) restoreNoclip();
      if (id === 'chaos_spin' && !S.tog.chaos_spin) stopSpin(true);
      if (id === 'orbit' && !S.tog.orbit) S.orbitC = null;
      if (id === 'orbit' && S.tog.orbit) S.orbitC = null;
      say(id.replace(/_/g, ' ') + (S.tog[id] ? ' on' : ' off'));
      if (S.open) refresh();
    }
    function runAction(id) {
      if (id === 'tp_up') { tpUp(); return; }
      if (id === 'tp_fwd') { tpFwd(); return; }
      if (id === 'tp_wall') { tpWall(); return; }
      if (id === 'reset_move') { resetMove(); return; }
      if (id === 'reset_arms') { S.tog.long_arms = false; restoreArms(); say('arms reset'); if (S.open) refresh(); return; }
      if (id === 'pull_all') { S.pullBurstUntil = Date.now() + 1400; doPull(Date.now(), 1.6); say('pulling ' + S.pullN); return; }
      if (id === 'backflip') { startFlip(-1); return; }
      if (id === 'frontflip') { startFlip(1); return; }
      if (id === 'reset_rot') { resetRot(); return; }
      if (id === 'unload') { dispose(); return; }
    }
    function panic() {
      S.tog.vel_fly = false; S.tog.orbit = false; S.tog.noclip = false;
      S.tog.long_arms = false; S.tog.pull = false; S.tog.chaos_spin = false;
      S.orbitC = null; S.pullBurstUntil = 0;
      try { restoreArms(); } catch (e) {}
      try { finishFlip(true); } catch (e) {}
      try { stopSpin(true); } catch (e) {}
      try { restoreWall(); } catch (e) {}
      try { restoreNoclip(); } catch (e) {}
      try { zeroVel(true); } catch (e) {}
      if (S.isGtag) { try { gtZeroVel(); } catch (e) {} }
      S.gtFlyOn = false; S.gtFlyHeld = false;
      say('panic: all mods off');
      if (S.open) refresh();
    }

    function dragSlider(row, lx) {
      const sl = SLIDERS[row.slider];
      if (!sl) return;
      const frac = clamp((lx - (row.x - row.w / 2)) / row.w, 0, 1);
      setSlider(row.slider, frac);
      const fw = Math.max(0.004, row.fillW * frac);
      if (row.fill) {
        G.callSafe(m.scale, row.fill.t, [G.vec(fw, row.fillH, 1)]);
        G.callSafe(m.setLpos, row.fill.t, [G.vec(row.fillX + fw / 2, row.y, -row.fillZ)]);
      }
      if (row.lbl && row.lbl.tm && m.tText) {
        const txt = row.label.split(':')[0] + ': ' + fmtVal(row.slider);
        const js = jstr(txt);
        if (js) G.callSafe(m.tText, row.lbl.tm, [js]);
      }
    }

    // ----------------------------------------------------------------- tick
    function tickMenu(now) {
      const ok = S.openKey > 0 ? heldCode(S.openKey) : false;
      if (ok && !S.keys.openKey) {
        S.open = !S.open;
        S.clickAt = 0; S.hold = false; S.dragId = '';
        if (S.open) {
          S.tab = 0; S.scroll = 0; S.status = '';
          placePanel();
          setActive(S.panel, true);
          render();
        } else {
          clearTracked();
          setActive(S.panel, false);
        }
      }
      S.keys.openKey = ok;
      if (S.open) {
        const p = pick();
        if (p.i !== S.hover) { S.hover = p.i; hoverPaint(); }
        const clickNow = held('rt') || (held('a') && S.openKey !== 5);
        if (clickNow && !S.hold && p.i >= 0 && now - S.clickAt > CLICK_MS) {
          const row = S.rows[p.i];
          if (row && row.act) {
            S.clickAt = now;
            S.hold = true;
            if (row.slider) {
              S.dragId = row.slider;
              dragSlider(row, p.lx);
            } else {
              S.dragId = '';
              try { row.act(); } catch (e) { reportErr(e); }
              return;
            }
          }
        }
        if (clickNow && S.dragId) {
          let drow = null;
          for (let i = 0; i < S.rows.length; i++) if (S.rows[i].slider === S.dragId) { drow = S.rows[i]; break; }
          if (drow && !isNaN(p.lx)) dragSlider(drow, p.lx);
        }
        if (!clickNow) S.dragId = '';
        S.hold = clickNow;
        const ls = held('lstick'), rs = held('rstick');
        if (now - (S.scrollAt || 0) > 190) {
          if (ls && S.scroll > 0) { S.scroll--; S.scrollAt = now; refresh(); }
          else if (rs && S.scroll < S.maxScroll) { S.scroll++; S.scrollAt = now; refresh(); }
        }
        S.keys.panic = false;
      } else {
        S.hold = false; S.keys.openKey = ok;
        const ls = held('lstick'), rs = held('rstick');
        if (ls && rs && !S.keys.panic) { S.keys.panic = true; panic(); }
        if (!ls || !rs) S.keys.panic = false;
      }
    }
    function tickMods(now) {
      const dt = deltaTime();
      // Key edges for one-shot actions and toggle keys when the panel is closed.
      if (!S.open) {
        const acts = [['tp_up', tpUp], ['tp_fwd', tpFwd], ['tp_wall', tpWall], ['backflip', function () { startFlip(-1); }], ['frontflip', function () { startFlip(1); }], ['pull_all', function () { S.pullBurstUntil = Date.now() + 1400; doPull(Date.now(), 1.6); say('pulling ' + S.pullN); }], ['reset_move', resetMove], ['reset_arms', function () { S.tog.long_arms = false; restoreArms(); say('arms reset'); }], ['reset_rot', resetRot]];
        for (let i = 0; i < acts.length; i++) {
          const id = acts[i][0];
          const k = S.key[id];
          const on = k > 0 ? heldCode(k) : false;
          if (on && !S.keys['a_' + id]) {
            S.keys['a_' + id] = true;
            try { acts[i][1](); } catch (e) { reportErr(e); }
          }
          if (!on) S.keys['a_' + id] = false;
        }
        const tgls = ['orbit', 'noclip', 'long_arms', 'chaos_spin'];
        for (let i = 0; i < tgls.length; i++) {
          const id = tgls[i];
          const k = S.key[id];
          const on = k > 0 ? heldCode(k) : false;
          if (on && !S.keys['a_' + id]) {
            S.keys['a_' + id] = true;
            if (!S.open) toggle(id);
          }
          if (!on) S.keys['a_' + id] = false;
        }
      } else {
        // Clear action and toggle key edges while the panel is open so
        // closing it does not fire a buffered button.
        const ids = ['tp_up', 'tp_fwd', 'tp_wall', 'backflip', 'frontflip', 'pull_all', 'reset_move', 'reset_arms', 'reset_rot', 'orbit', 'noclip', 'long_arms', 'chaos_spin'];
        for (let i = 0; i < ids.length; i++) S.keys['a_' + ids[i]] = true;
      }
      if (S.isGtag) {
        // Gorilla Tag: no transform flight. Wrist fly sets body velocity
        // (gtagmenu.js style) so the head and camera stay fully free.
        const fk = S.key.vel_fly;
        const keyOk = fk <= 0 || heldCode(fk);
        S.gtFlyOn = !!S.tog.vel_fly && !S.open && keyOk;
        if (S.gtFlyOn) { try { gtWristFly(); } catch (e) { reportErr(e); } }
        else if (S.gtFlyHeld) { try { gtZeroVel(); } catch (e) {} }
        S.gtFlyHeld = S.gtFlyOn;
      } else {
        S.gtFlyOn = false;
        tickFly(dt);
        tickOrbit(dt);
        tickFlip(now);
        tickSpin(dt);
      }
      tickArms();
      tickNoclip(now);
      tickWall(now);
      tickPull(now);
    }
    function tick() {
      if (S.dead) return;
      const now = Date.now();
      try { tickConfig(now); } catch (e) { reportErr(e); }
      if (S.dead) return;
      try { tickMenu(now); } catch (e) { reportErr(e); }
      if (S.dead) return;
      try { tickMods(now); } catch (e) { reportErr(e); }
      if (S.dead) return;
      if (S.open && S.status && now - S.statusAt > 2600 && S.footShown !== footDefault()) footText(footDefault());
      S.lastTick = now;
    }

    // --------------------------------------------------------------- boot
    function dispose() {
      if (S.dead) return;
      S.dead = true;
      try { clearInterval(S.tickId); } catch (e) {}
      try { if (S.gtHook) S.gtHook.detach(); } catch (e) {}
      S.gtHook = null; S.gtHooked = false;
      try { panic(); } catch (e) {}
      try { clearTracked(); } catch (e) {}
      try { if (S.bg) kill1(S.bg); } catch (e) {}
      try { if (S.panel) kill1(S.panel); } catch (e) {}
      S.panel = null; S.bg = null; S.footTx = null;
      globalThis.__GOLDENEYES_MENU = null;
      try { send('[goldeneyes] unloaded'); } catch (e) {}
    }

    try {
      S.isGtag = detectGtag();
      if (S.isGtag) {
        gtFields();
        gtPlayerObj();
        try { send('[goldeneyes] Gorilla Tag mode: no transform flight, wrist fly via body velocity, controller arms'); } catch (e2) {}
      }
    } catch (e) {}
    bindKeys();
    globalThis.__GOLDENEYES_MENU = { dispose: dispose, panic: panic, state: S };
    S.panel = empty('goldeneyes_root');
    if (!S.panel) throw new Error('panel');
    S.panel.t = S.panel.t || G.callSafe(m.goTr, S.panel.o, []);
    S.bg = prim(5, PW, PH, COL.bg, 0.98, 'goldeneyes_bg');
    if (!S.bg) throw new Error('panel bg');
    G.callSafe(m.setParent, S.bg.t, [S.panel.t, G.b8(false)]);
    G.callSafe(m.setLpos, S.bg.t, [G.vec(0, 0, 0)]);
    setActive(S.panel, false);
    tickConfig(Date.now());
    S.tickId = setInterval(tick, 33);
    let imgN = 0, candN = 0;
    try { imgN = IMGS.length; candN = candidates().length; } catch (e) {}
    try { send('[goldeneyes] ' + VERSION + ' up, input=' + S.input + ' images=' + imgN + ' classes=' + candN + ' cfg=' + (S.cfgPath || 'waiting') + ' gt=' + (S.isGtag ? 'yes' : 'no')); } catch (e) {}
  }

  boot();
})();
