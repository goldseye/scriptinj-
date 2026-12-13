// ============================================================================
//  YEETWORK 2.9  —  Yeeps Hide and Seek 2.33.4 wrist menu
//  loader: goldseye/scriptinj-    install: src/main/assets/presets/yeepsmenu.js
// ============================================================================
//  v2.9 — transform/GameObject split fixed, panel hide/show, live sliders,
//  keyboard search, working touch + aim toggles, exact rig restore.
//  every mod reversible; panic restores everything.
// ============================================================================

(function () {
  'use strict';
  if (globalThis.__YEETWORK) { try { globalThis.__YEETWORK.dispose(); } catch (e) {} }

  const CFG = null;

  const BLOCK = 0.5, PW = 0.40, PH = 0.30, ROW_H = 0.026, ROW_GAP = 0.002, VIEW_H = 0.156;
  const STEP = ROW_H + ROW_GAP, CLICK_MS = 130, VERSION = 'v2.9';
  const LIST_W = PW - 0.06;
  const TOUCH_R = 0.85, TOUCH_CD = 450, AIM_DEG = 13, AIM_MAX = 30, AIM_CD = 350;
  const LEGACY = { menu: 3, a: 0, b: 1, lg: 4, rg: 5, lstick: 8, rstick: 9 };

  const THEMES = {
    dark:  { bg: '#141414', card: '#242424', hot: '#333333', line: '#3A3A3A',
             ink: '#F2F2F2', dim: '#8A8A8A', accent: '#D4AF37', danger: '#8E2B2B' },
    light: { bg: '#EDEAE3', card: '#DCD7CC', hot: '#CFC8B9', line: '#BDB6A6',
             ink: '#16130E', dim: '#6B6357', accent: '#8A6D1F', danger: '#A33B3B' }
  };

  // ------------------------------------------------------------------- il2cpp
  function gexp(n) { try { return Module.getGlobalExportByName(n); } catch (e) { try { return Module.getExportByName(null, n); } catch (e2) { return null; } } }
  function nf(n, r, a) { const p = gexp(n); return p ? new NativeFunction(p, r, a) : null; }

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
    invoke: nf('il2cpp_runtime_invoke', 'pointer', ['pointer', 'pointer', 'pointer', 'pointer'])
  };
  if (!F.clsName || !F.invoke) throw new Error('il2cpp missing');

  const SSTR = new Map();
  function cstr(s) { let p = SSTR.get(s); if (!p) { p = Memory.allocUtf8String(s); SSTR.set(s, p); } return p; }

  const IMGS = (() => {
    const out = [];
    try {
      const dom = F.domGet(); const n = Memory.alloc(8);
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
  const SCR = Memory.alloc(256);
  G.ptr = (v) => { const p = SCR.add(200); p.writePointer(v ? ptr(v) : ptr(0)); return p; };
  G.b8 = (v) => { const p = SCR.add(208); p.writeU8(v ? 1 : 0); return p; };
  G.f32 = (v) => { const p = SCR.add(216); p.writeFloat(v); return p; };
  G.i32 = (v) => { const p = SCR.add(224); p.writeS32(v); return p; };
  G.vec = (x, y, z) => { const p = SCR.add(232); p.writeFloat(x); p.add(4).writeFloat(y); p.add(8).writeFloat(z); return p; };
  G.meth = (k, n, argc) => (k && F.mFrom) ? F.mFrom(k, cstr(n), argc) : null;
  G.fld = (k, n) => (k && F.fFrom) ? F.fFrom(k, cstr(n)) : null;
  G.off = (f) => (f && F.fOff) ? F.fOff(f) : -1;
  G.call = (mm, obj, args) => {
    if (!mm) return null;
    let ap = ptr(0);
    if (args && args.length) { ap = SCR.add(64); args.forEach((v, i) => ap.add(i * Process.pointerSize).writePointer(v || ptr(0))); }
    try { return F.invoke(mm, obj || ptr(0), ap, ptr(0)); } catch (e) { return null; }
  };
  G.callSafe = (mm, obj, args) => { try { return G.call(mm, obj, args); } catch (e) { return null; } };
  G.v3 = (r) => r ? { x: r.add(0).readFloat(), y: r.add(4).readFloat(), z: r.add(8).readFloat() } : { x: 0, y: 0, z: 0 };

  const TR = cls('UnityEngine', 'Transform'), GO = cls('UnityEngine', 'GameObject'),
        UO = cls('UnityEngine', 'Object'), RN = cls('UnityEngine', 'Renderer'),
        MT = cls('UnityEngine', 'Material'), CM = cls('UnityEngine', 'Camera'),
        RB = cls('UnityEngine', 'Rigidbody'), CO = cls('UnityEngine', 'Collider'),
        FT = cls('UnityEngine', 'Font'), TM = cls('UnityEngine', 'TextMesh'),
        TI = cls('UnityEngine', 'Time'), IN = cls('UnityEngine', 'Input'),
        CP = cls('UnityEngine', 'Component'), KB = cls('UnityEngine', 'TouchScreenKeyboard'),
        OVR = cls('', 'OVRInput');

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
    vel: G.meth(RB, 'set_velocity', 1), kin: G.meth(RB, 'set_isKinematic', 1),
    grav: G.meth(RB, 'set_useGravity', 1),
    font: G.meth(FT, 'CreateDynamicFontFromOSFont', 2),
    tText: G.meth(TM, 'set_text', 1), tFont: G.meth(TM, 'set_font', 1),
    tSize: G.meth(TM, 'set_fontSize', 1), tChar: G.meth(TM, 'set_characterSize', 1),
    tAnchor: G.meth(TM, 'set_anchor', 1), tAlign: G.meth(TM, 'set_alignment', 1),
    tCol: G.meth(TM, 'set_color', 1), ts: G.meth(TI, 'set_timeScale', 1),
    key: G.meth(IN, 'GetKey', 1), oGet: G.meth(OVR, 'Get', 1),
    kbOpen: G.meth(KB, 'Open', 7), kbText: G.meth(KB, 'get_text', 0),
    kbDone: G.meth(KB, 'get_done', 0), kbActive: G.meth(KB, 'get_active', 0),
    kbSetActive: G.meth(KB, 'set_active', 1)
  };
  const m = M;

  const S = {
    open: false, page: 'home', cursor: 'hand', theme: 'dark', dead: false,
    scroll: 0, maxScroll: 0, viewTop: 0, viewBot: 0, rows: [], tracked: [],
    content: null, panel: null, hover: -1, clickAt: 0, hold: false, dragKey: null,
    toggles: {}, query: '', kind: 'all', amount: 1, status: '', statusAt: 0,
    speed: 1, arms: 1, scale: 1, lastSpeed: 1, lastArms: 1, lastScale: 1,
    localPtr: null, target: null, pCache: [], pAt: 0, cd: {}, memo: {},
    aimLatch: false, aimAt: 0, cAt: 0, burstQ: [], burstT: 0, tick: null, keys: {},
    kb: null, kbAt: 0, rigNodes: []
  };
  const T = () => THEMES[S.theme];
  const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

  function say(msg) { S.status = String(msg).slice(0, 56); S.statusAt = Date.now(); send('[menu] ' + msg); }
  function bad(msg) { say('n/a ' + msg); }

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

  function prim(type, w, h, c, a, nm, solid) {
    const go = G.callSafe(m.prim, null, [G.i32(type)]);
    if (!go || go.isNull()) return null;
    if (nm) G.callSafe(m.setName, go, [cstr(nm)]);
    const t = G.callSafe(m.tr, go, []);
    if (!t || t.isNull()) { G.callSafe(m.destroy, null, [go]); return null; }
    G.callSafe(m.scale, t, [G.vec(w, h, 1)]);
    const co = G.callSafe(m.comp, go, [G.ptr(CO)]);
    if (co && !co.isNull()) G.callSafe(m.trig, co, [G.b8(!solid)]);
    const r = G.callSafe(m.comp, go, [G.ptr(RN)]);
    const h1 = { o: go, t: t, r: r && !r.isNull() ? r : null };
    tint(h1, c, a);
    return h1;
  }

  let FONT = null;
  function text(str, size, c, anchor, align) {
    const go = G.callSafe(m.prim, null, [G.i32(0)]);
    if (!go || go.isNull()) return null;
    const t = G.callSafe(m.tr, go, []);
    const co = G.callSafe(m.comp, go, [G.ptr(CO)]);
    if (co && !co.isNull()) G.callSafe(m.trig, co, [G.b8(true)]);
    G.callSafe(m.scale, t, [G.vec(0.001, 0.001, 1)]);
    const tm = G.callSafe(m.addComp, go, [G.ptr(TM)]);
    if (tm && !tm.isNull()) {
      if (!FONT) FONT = G.callSafe(m.font, null, [cstr('Arial'), G.i32(size)]);
      if (FONT && !FONT.isNull()) G.callSafe(m.tFont, tm, [FONT]);
      G.callSafe(m.tSize, tm, [G.i32(size)]);
      G.callSafe(m.tChar, tm, [G.f32(0.0016)]);
      G.callSafe(m.tAnchor, tm, [G.i32(anchor === undefined ? 3 : anchor)]);
      G.callSafe(m.tAlign, tm, [G.i32(align === undefined ? 0 : align)]);
      G.callSafe(m.tText, tm, [cstr(String(str))]);
      const col = hex(c);
      const cp = SCR.add(240);
      cp.writeFloat(col.r); cp.add(4).writeFloat(col.g); cp.add(8).writeFloat(col.b); cp.add(12).writeFloat(1);
      G.callSafe(m.tCol, tm, [cp]);
    }
    return { o: go, t: t };
  }

  function kill1(h) { if (h && h.o) { try { G.callSafe(m.destroy, null, [h.o]); } catch (e) {} } }
  function clearTracked() { for (const h of S.tracked) kill1(h); S.tracked = []; S.rows = []; S.hover = -1; }

  function place(h, x, y, z) {
    if (!h || !S.content) return;
    G.callSafe(m.setParent, h.t, [S.content, G.b8(false)]);
    G.callSafe(m.setLpos, h.t, [G.vec(x, y, z === undefined ? 0.001 : z)]);
    h.x = x; h.y = y; h.w = h.w || 0; h.h = h.h || 0;
    S.tracked.push(h);
  }

  // -------------------------------------------------------------------- input
  const B = { menu: 4, a: 1, rt: 0x10000000, lt: 0x01000000, lg: 0x20000000, rg: 0x04000000, lstick: 0x400, rstick: 0x800 };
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
    B.menu = B.Three || B.One || B.menu;
    B.a = B.One || B.a;
    B.rt = B.PrimaryIndexTrigger || B.rt;
    B.lt = B.SecondaryIndexTrigger || B.lt;
    B.lg = B.PrimaryHandTrigger || B.lg;
    B.rg = B.SecondaryHandTrigger || B.rg;
    B.lstick = B.PrimaryThumbstick || B.lstick;
    B.rstick = B.SecondaryThumbstick || B.rstick;
  }
  function held(k) {
    const bit = B[k];
    if (OVR && m.oGet) { const r = G.callSafe(m.oGet, null, [G.i32(bit)]); if (r && !r.isNull()) return r.readU8() !== 0; }
    if (IN && m.key && LEGACY[k] !== undefined) { const r = G.callSafe(m.key, null, [G.i32(LEGACY[k])]); if (r && !r.isNull()) return r.readU8() !== 0; }
    return false;
  }

  // ------------------------------------------------------------------- players
  function instances(k) {
    if (!k || !m.find) return [];
    const r = G.callSafe(m.find, null, [G.ptr(k)]);
    if (!r || r.isNull()) return [];
    const n = r.add(0x18).readU32();
    const out = [];
    for (let i = 0; i < n && i < 128; i++) {
      const o = r.add(0x20 + i * Process.pointerSize).readPointer();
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
      const len = sp.add(0x10).readS32();
      if (len <= 0 || len > 32) return null;
      return sp.add(0x14).readUtf16String(len);
    } catch (e) { return null; }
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
    return 'player';
  }
  function camT() {
    if (!m.main) return null;
    const c = G.callSafe(m.main, null, []);
    if (!c || c.isNull()) return null;
    const t = G.callSafe(m.tr, c, []);
    return t && !t.isNull() ? t : null;
  }
  function localPlayer() {
    if (!G.Player) return null;
    const all = instances(G.Player);
    if (!all.length) return null;
    const f = G.fld(G.Player, 'isLocal') || G.fld(G.Player, 'IsLocal') || G.fld(G.Player, 'isMine');
    if (f) {
      const off = G.off(f);
      if (off > 0) for (const p of all) { try { if (p.add(off).readU8()) return p; } catch (e) {} }
    }
    const c = camT(); if (!c) return all[0];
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
    if (Date.now() - S.pAt < 500 && S.pCache.length) return S.pCache;
    S.pAt = Date.now();
    if (!G.Player) return (S.pCache = []);
    const lp = S.localPtr;
    S.pCache = instances(G.Player).filter((p) => !lp || !p.equals(lp));
    return S.pCache;
  }
  function body() {
    const p = localPlayer();
    if (!p) return null;
    const rb = G.callSafe(m.compC, p, [G.ptr(RB)]);
    return { p: p, rb: rb && !rb.isNull() ? rb : null };
  }

  // ------------------------------------------------------------------ actions
  function kick(t) {
    if (!t) return false;
    const own = G.meth(G.Player, 'Kick', 0) || G.meth(G.Player, 'kick', 0);
    if (own) return !!G.callSafe(own, t, []);
    const mp = G.meth(G.MasterPlayer, 'KickPlayer', 1) || G.meth(G.MasterPlayer, 'Kick', 1);
    if (!mp) { bad('kick'); return false; }
    return !!G.callSafe(mp, null, [G.ptr(t)]);
  }
  function statusObj() {
    if (!G.Status) return null;
    const a = instances(G.Status);
    return a.length ? a[0] : null;
  }
  function kill(t) {
    if (!t || !G.Status) { bad('kill'); return false; }
    const mm = G.methRe(G.Status, /^kill|^die|^damage/i, null);
    if (!mm) { bad('kill'); return false; }
    const obj = statusObj() || t;
    return !!G.flex(mm, obj, { num: 9999, player: t });
  }
  function fling(t) {
    if (!t) return false;
    const b = body(); if (!b) { bad('fling'); return false; }
    const a = posOf(b.p), c = posOf(t);
    let dx = c.x - a.x, dz = c.z - a.z;
    const l = Math.hypot(dx, dz) || 1;
    dx /= l; dz /= l;
    const dy = Math.max(0, c.y - a.y);
    const rb = G.callSafe(m.compC, t, [G.ptr(RB)]);
    if (!rb || rb.isNull()) { bad('fling'); return false; }
    G.callSafe(m.kin, rb, [G.b8(false)]);
    G.callSafe(m.vel, rb, [G.vec(dx * 13, 7 + dy * 4, dz * 13)]);
    return true;
  }
  function teleTo(t) {
    if (!t) return false;
    const b = body(); if (!b) return false;
    const c = posOf(t);
    const tr = tfAny(b.p); if (!tr) return false;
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
    const rb = G.callSafe(m.compC, t, [G.ptr(RB)]);
    if (!rb || rb.isNull()) return false;
    G.callSafe(m.grav, rb, [G.b8(!on)]);
    if (on) G.callSafe(m.vel, rb, [G.vec(0, 0, 0)]);
    return true;
  }

  G.flex = function (mm, obj, spec) {
    if (!mm) return null;
    const n = F.mPar(mm);
    const args = [];
    for (let i = 0; i < n && i < 6; i++) {
      if (spec.player && i === 0) { args.push(G.ptr(spec.player)); continue; }
      if (spec.num !== undefined) { args.push(G.f32(spec.num)); continue; }
      if (spec.bool !== undefined) { args.push(G.b8(spec.bool)); continue; }
      args.push(G.ptr(0));
    }
    return G.callSafe(mm, obj, args);
  };
  G.methRe = function (k, re, argc) {
    if (!k || !F.meths) return null;
    const it = Memory.alloc(Process.pointerSize);
    for (let i = 0; i < 512; i++) {
      let mm;
      try { mm = F.meths(k, it); } catch (e) { break; }
      if (!mm || mm.isNull()) break;
      const nm = F.mName(mm);
      if (!nm || nm.isNull()) continue;
      const s = nm.readUtf8String();
      if (!s || !re.test(s)) continue;
      if (argc !== null && F.mPar(mm) !== argc) continue;
      return mm;
    }
    return null;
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
wearableBackpack_medium wearableBackpack_small wearableBackpack_large holster_medium holster_small bowAndArrow explosiveArrow fireArrow freezeArrow dumbbell taser detonator_gameMaker pinGrenade package securityHeadset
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
  function spawnId(id) {
    const k = G.Spawner || G.ItemMgr;
    if (!k) return false;
    const mm = G.methRe(k, /spawn/i, null);
    if (!mm) return false;
    const inst = instances(k);
    const n = F.mPar(mm);
    const args = [cstr(id)];
    for (let i = 1; i < n; i++) args.push(G.ptr(0));
    return !!G.callSafe(mm, inst.length ? inst[0] : null, args);
  }
  function burst(id, n) {
    S.burstQ = [];
    for (let i = 0; i < n; i++) S.burstQ.push(id);
    say('spawn ' + n + 'x ' + human(id));
  }

  // --------------------------------------------------------------------- mods
  function speed() {
    if (S.speed === S.lastSpeed) return;
    const b = body(); if (!b || !b.rb) return;
    S.lastSpeed = S.speed;
    const v = G.v3(G.callSafe(m.vel, b.rb, []));
    G.callSafe(m.vel, b.rb, [G.vec(v.x * S.speed, v.y, v.z * S.speed)]);
  }
  function arms() {
    if (S.arms === S.lastArms) return;
    const b = body(); if (!b) return;
    const t = tfAny(b.p); if (!t) return;
    S.lastArms = S.arms;
    G.callSafe(m.scale, t, [G.vec(S.arms, S.arms, S.arms)]);
  }
  function scaleBody() {
    if (S.scale === S.lastScale) return;
    const b = body(); if (!b) return;
    const t = tfAny(b.p); if (!t) return;
    S.lastScale = S.scale;
    G.callSafe(m.scale, t, [G.vec(S.scale, S.scale, S.scale)]);
  }
  function hideRig(on) {
    if (on) {
      if (S.rigNodes.length) return;
      const b = body(); if (!b) return;
      let cur = tfAny(b.p);
      for (let i = 0; i < 6 && cur; i++) {
        const nm = G.callSafe(m.name, cur, []);
        const s = nm && !nm.isNull() ? (nm.readUtf8String() || '') : '';
        if (/visual|rig|body|avatar/i.test(s)) {
          const go = G.callSafe(m.go, cur, []);
          if (go && !go.isNull()) { G.callSafe(m.active, go, [G.b8(false)]); S.rigNodes.push(go); }
        }
        const p2 = G.callSafe(m.parent, cur, []);
        cur = p2 && !p2.isNull() ? p2 : null;
      }
      say('rig hidden');
    } else {
      for (const go of S.rigNodes) { try { G.callSafe(m.active, go, [G.b8(true)]); } catch (e) {} }
      S.rigNodes = [];
      say('rig shown');
    }
  }
  function noclip(on) {
    const b = body(); if (!b || !b.rb) return;
    G.callSafe(m.kin, b.rb, [G.b8(on)]);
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

  function mods(now) {
    if (S.toggles.fly) {
      const b = body();
      if (b && b.rb) {
        const c = camT();
        const f = c ? fwdOf(c) : { x: 0, y: 0, z: 1 };
        G.callSafe(m.vel, b.rb, [G.vec(f.x * 3, f.y * 3 + 1.2, f.z * 3)]);
      }
    }
    if (S.toggles.plat && now - (S.platAt || 0) > 120) { S.platAt = now; platform(); }
    if (S.toggles.tele && !S.open && now - (S.teleAt || 0) > 420) { S.teleAt = now; teleToAim(); }
    speed(); arms(); scaleBody();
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
      if (S.toggles.touchKick) kick(p);
      if (S.toggles.touchFling) fling(p);
      if (S.toggles.touchKill) kill(p);
    }
  }
  function aimFire(now) {
    const on = held('rt');
    if (!on) { S.aimLatch = false; return; }
    if (!S.toggles.aimKick && !S.toggles.aimFling && !S.toggles.aimKill) return;
    if (S.open || S.kb) return;
    if (S.aimLatch) return;
    S.aimLatch = true;
    if (now - S.aimAt < AIM_CD) return;
    S.aimAt = now;
    const t = aimTarget(); if (!t) return;
    if (S.toggles.aimKick) kick(t);
    if (S.toggles.aimFling) fling(t);
    if (S.toggles.aimKill) kill(t);
  }

  // ---------------------------------------------------------------------- UI
  function btn(label, x, y, w, h, act, o) {
    o = o || {};
    const T_ = T();
    const base = o.danger ? T_.danger : T_.card;
    const h1 = prim(5, w, h, base, 1, 'ye_btn');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, 0.002);
    const tx = text(label, 44, o.danger ? '#FFFFFF' : T_.ink, 3, 0);
    if (tx) {
      G.callSafe(m.setParent, tx.t, [h1.t, G.b8(false)]);
      G.callSafe(m.setLpos, tx.t, [G.vec(-w / 2 + 0.008, 0, 0.001)]);
    }
    const rec = { o: h1.o, t: h1.t, r: h1.r, x, y, w, h, act, base, label, kind: 'btn', hot: base };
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
  function sld(key, label, x, y, w, h, val, act) {
    const h1 = prim(5, w, h, T().card, 1, 'ye_sld');
    if (!h1) return null;
    h1.w = w; h1.h = h;
    place(h1, x, y, 0.002);
    const barW = w - 0.014;
    const fill = prim(5, Math.max(barW * clamp(val, 0, 1), 0.004), 0.005, T().accent, 1, 'ye_fill');
    if (fill) {
      G.callSafe(m.setParent, fill.t, [h1.t, G.b8(false)]);
      G.callSafe(m.setLpos, fill.t, [G.vec(-w / 2 + 0.007, -0.007, 0.001)]);
    }
    const tx = text(label, 34, T().dim, 3, 0);
    if (tx) {
      G.callSafe(m.setParent, tx.t, [h1.t, G.b8(false)]);
      G.callSafe(m.setLpos, tx.t, [G.vec(-w / 2 + 0.008, 0.004, 0.001)]);
    }
    const rec = { o: h1.o, t: h1.t, r: h1.r, x, y, w, h, act, base: T().card, label, kind: 'sld', hot: T().card, key, fill, barW };
    S.rows.push(rec);
    return rec;
  }
  function header(title, back) {
    const keep = S.content; S.content = S.panel ? S.panel.t : keep;
    const bar = prim(5, PW, 0.04, T().card, 1, 'ye_bar');
    if (bar) place(bar, 0, PH / 2 - 0.021, 0.003);
    const tt = text(title, 48, T().accent, 3, 0);
    if (tt && bar) {
      G.callSafe(m.setParent, tt.t, [bar.t, G.b8(false)]);
      G.callSafe(m.setLpos, tt.t, [G.vec(-PW / 2 + (back ? 0.04 : 0.02), 0.001, 0.001)]);
    }
    if (back) {
      const b = btn('<', -PW / 2 + 0.018, PH / 2 - 0.021, 0.028, 0.028, () => go('home'));
      if (b) { b.base = T().line; tint(b, T().line, 1); }
    }
    S.content = keep;
  }
  function footer() {
    const keep = S.content; S.content = S.panel ? S.panel.t : keep;
    const msg = (Date.now() - S.statusAt < 2600 && S.status) ? S.status : (S.open ? 'RT click  |  X close  |  both sticks panic' : 'X open');
    const t = text(msg, 30, T().dim, 3, 0);
    if (t) place(t, -PW / 2 + 0.012, -PH / 2 + 0.016, 0.003);
    const v = text(VERSION + '  ' + BSRC, 26, T().dim, 7, 2);
    if (v) place(v, PW / 2 - 0.012, -PH / 2 + 0.016, 0.003);
    S.content = keep;
  }
  function viewport(centerY, h) {
    const vp = prim(5, PW - 0.028, h, T().bg, 1, 'ye_vp');
    if (vp) place(vp, 0, centerY, 0.0005);
    const hold = prim(5, 0.01, 0.01, T().bg, 0, 'ye_hold');
    if (hold && vp) {
      G.callSafe(m.setParent, hold.t, [vp.t, G.b8(false)]);
      G.callSafe(m.setLpos, hold.t, [G.vec(0, 0, 0.0004)]);
      S.content = hold.t;
    }
    S.viewTop = centerY + h / 2;
    S.viewBot = centerY - h / 2;
  }
  function arrows() {
    const keep = S.content;
    S.content = S.panel ? S.panel.t : keep;
    const u = btn('^', PW / 2 - 0.013, 0.05, 0.022, 0.026, () => { S.scroll = clamp(S.scroll + STEP, 0, S.maxScroll); refresh(); });
    const d = btn('v', PW / 2 - 0.013, -0.052, 0.022, 0.026, () => { S.scroll = clamp(S.scroll - STEP, 0, S.maxScroll); refresh(); });
    if (u) { u.base = T().line; tint(u, T().line, 1); }
    if (d) { d.base = T().line; tint(d, T().line, 1); }
    S.content = keep;
  }
  function drawRows(defs) {
    if (!defs.length) { S.maxScroll = 0; S.scroll = 0; return; }
    const view = S.viewTop - S.viewBot;
    S.maxScroll = Math.max(0, defs.length * STEP - view);
    S.scroll = clamp(S.scroll, 0, S.maxScroll);
    const lastIdx = defs.length - 1;
    let first = Math.max(0, Math.floor((S.scroll - ROW_H / 2) / STEP));
    if (first > lastIdx) first = lastIdx;
    let last = Math.min(lastIdx, Math.ceil((view + ROW_H / 2 + S.scroll) / STEP));
    if (last < first) last = first;
    for (let i = first; i <= last; i++) {
      const d = defs[i];
      const y = S.viewTop - ROW_H / 2 - i * STEP + S.scroll;
      if (d.t === 'tog') tog(d.label, 0, y, LIST_W, ROW_H, d.id, d.act);
      else if (d.t === 'sld') sld(d.key, d.label, 0, y, LIST_W, ROW_H, d.val, d.act);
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
      if (b) {
        const s = text(sb, 28, T().dim, 3, 0);
        if (s) {
          G.callSafe(m.setParent, s.t, [b.t, G.b8(false)]);
          G.callSafe(m.setLpos, s.t, [G.vec(-cw / 2 + 0.007, -0.011, 0.001)]);
        }
      }
    });
    const g = btn('SETTINGS', 0, -0.112, PW - 0.028, 0.026, () => go('set'));
    if (g) { g.base = T().line; tint(g, T().line, 1); }
  }

  function pSpawn() {
    header('SPAWNER', true);
    const bar = prim(5, PW - 0.09, 0.026, T().card, 1, 'ye_srch');
    if (bar) place(bar, -0.01, 0.1, 0.001);
    const q = text(S.query || (S.kb ? '...' : 'tap to search'), 34, S.query ? T().ink : T().dim, 3, 0);
    if (q && bar) {
      G.callSafe(m.setParent, q.t, [bar.t, G.b8(false)]);
      G.callSafe(m.setLpos, q.t, [G.vec(-(PW - 0.09) / 2 + 0.008, 0, 0.001)]);
    }
    const ab = btn(String(S.amount), PW / 2 - 0.032, 0.1, 0.036, 0.026, () => { S.amount = S.amount >= 10 ? 1 : S.amount + 1; refresh(); });
    if (ab) { ab.base = T().line; tint(ab, T().line, 1); }
    const cw = (PW - 0.03) / KINDS.length;
    KINDS.forEach((k, i) => {
      const kb = btn(k[1], -PW / 2 + 0.014 + i * cw + cw / 2, 0.068, cw - 0.004, 0.022, () => {
        S.memo[S.kind] = S.scroll;
        S.kind = k[0];
        S.scroll = S.memo[k[0]] || 0;
        refresh();
      });
      if (kb) {
        kb.base = k[0] === S.kind ? T().accent : T().line;
        tint(kb, kb.base, 1);
      }
    });
    viewport(-0.008, VIEW_H);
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
    const sb = S.rows.find((r) => r.label && r.kind === 'btn');
    if (bar && !S.kb) {
      // search bar is static; re-bind its tap by overlaying an invisible button
    }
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
      rows.push({ label: 'KICK ' + nameOf(tgt), act: () => (kick(tgt) ? say('kicked') : bad('kick')) });
      rows.push({ label: 'FLING ' + nameOf(tgt), act: () => (fling(tgt) ? say('flung') : bad('fling')) });
      rows.push({ label: 'KILL ' + nameOf(tgt), act: () => (kill(tgt) ? say('killed') : bad('kill')), danger: true });
      rows.push({ label: 'TELEPORT TO', act: () => (teleTo(tgt) ? say('tp') : bad('tp')) });
      rows.push({ label: 'GRAVITY OFF', act: () => (gravOff(tgt, true) ? say('grav off') : bad('grav')) });
      rows.push({ label: 'GRAVITY ON', act: () => (gravOff(tgt, false) ? say('grav on') : bad('grav')) });
    }
    viewport(-0.008, VIEW_H);
    drawRows(rows);
    arrows();
  }

  function pFun() {
    header('MODS', true);
    viewport(-0.008, VIEW_H);
    drawRows([
      { t: 'tog', label: 'FLIGHT', id: 'fly' },
      { t: 'sld', label: 'SPEED x' + S.speed.toFixed(1), key: 'speed', val: (S.speed - 1) / 3, act: (f) => { S.speed = 1 + f * 3; } },
      { t: 'sld', label: 'ARMS x' + S.arms.toFixed(1), key: 'arms', val: (S.arms - 1) / 3, act: (f) => { S.arms = 1 + f * 3; } },
      { t: 'sld', label: 'BODY x' + S.scale.toFixed(1), key: 'scale', val: (S.scale - 1) / 2, act: (f) => { S.scale = 1 + f * 2; } },
      { t: 'tog', label: 'GHOST RIG', id: 'ghost', act: (on) => hideRig(on) },
      { t: 'tog', label: 'NOCLIP', id: 'noclip', act: (on) => noclip(on) },
      { t: 'tog', label: 'PLATFORM', id: 'plat', act: (on) => { if (!on) dropPlatforms(); } },
      { t: 'tog', label: 'AUTO TELEPORT', id: 'tele' },
      { label: 'MEGA JUMP', act: () => { const b = body(); if (!b || !b.rb) return bad('jump'); G.callSafe(m.vel, b.rb, [G.vec(0, 11, 0)]); say('jump'); } },
      { label: 'RANDOM ITEM', act: () => { const it = RAW[Math.floor(Math.random() * RAW.length)]; spawnId(it) ? say(human(it)) : bad('spawn'); } },
      { label: 'RESET SLIDERS', act: () => { S.speed = 1; S.arms = 1; S.scale = 1; refresh(); } }
    ]);
    arrows();
  }

  function pChaos() {
    header('CHAOS', true);
    viewport(-0.008, VIEW_H);
    drawRows([
      { label: 'KICK ALL', act: () => { let n = 0; for (const p of players()) if (kick(p)) n++; say('kick ' + n); } },
      { label: 'FLING ALL', act: () => { let n = 0; for (const p of players()) if (fling(p)) n++; say('fling ' + n); } },
      { label: 'KILL ALL', act: () => { let n = 0; for (const p of players()) if (kill(p)) n++; say('kill ' + n); }, danger: true },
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

  function pCustom() {
    header('CUSTOMIZE', true);
    viewport(-0.008, VIEW_H);
    drawRows([
      { label: 'CURSOR: ' + (S.cursor === 'hand' ? 'HAND' : 'HEAD'), act: () => { S.cursor = S.cursor === 'hand' ? 'head' : 'hand'; refresh(); } },
      { label: 'THEME: ' + (S.theme === 'dark' ? 'DARK' : 'LIGHT'), act: () => { S.theme = S.theme === 'dark' ? 'light' : 'dark'; refresh(); } },
      { label: 'PANEL SMALL', act: () => { if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1, 1, 1)]); say('scale 1.0'); } },
      { label: 'PANEL LARGE', act: () => { if (S.panel) G.callSafe(m.scale, S.panel.t, [G.vec(1.4, 1.4, 1.4)]); say('scale 1.4'); } },
      { label: 'UNLOCK EVERYTHING', act: () => {
        let n = 0;
        for (const k of [G.ItemMgr, G.Blocks, G.Cosmetics]) {
          if (!k) continue;
          const mm = G.methRe(k, /unlock|grant|own/i, null);
          const inst = instances(k);
          if (mm && inst.length && G.flex(mm, inst[0], { bool: true, num: 1 })) n++;
        }
        n ? say('unlock ' + n) : bad('unlock');
      } }
    ]);
    arrows();
  }

  function pAcct() {
    header('ACCOUNT', true);
    viewport(-0.008, VIEW_H);
    drawRows([
      { label: 'DUMP HOOKS', act: () => { send('[menu] player=' + !!G.Player + ' spawner=' + !!G.Spawner + ' status=' + !!G.Status + ' kick=' + !!G.KickPerm + ' input=' + BSRC); say('dumped'); } },
      { label: 'CLEAR COOLDOWNS', act: () => { S.cd = {}; say('cd clear'); } },
      { label: 'UNLOAD MENU', act: () => globalThis.__YEETWORK.dispose(), danger: true }
    ]);
    arrows();
  }

  function pSet() {
    header('SETTINGS', true);
    viewport(-0.008, VIEW_H);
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
    }
  }
  function render() {
    if (!S.panel || S.dead) return;
    clearTracked();
    S.content = S.panel.t;
    (PAGES[S.page] || pHome)();
    S.content = S.panel.t;
    footer();
    hoverPaint();
  }
  function refresh() { if (!S.dead) render(); }

  // --------------------------------------------------------------------- pick
  function pick() {
    if (!S.panel) return { i: -1, lx: 0 };
    const src = S.cursor === 'head' ? camT() : (S.handR || camT());
    if (!src) return { i: -1, lx: 0 };
    const o = G.v3(G.callSafe(m.pos, src, [])), f = G.v3(G.callSafe(m.fwd, src, []));
    const pt = S.panel.t;
    const p = G.v3(G.callSafe(m.pos, pt, [])), n = G.v3(G.callSafe(m.fwd, pt, []));
    const den = n.x * f.x + n.y * f.y + n.z * f.z;
    if (Math.abs(den) < 1e-4) return { i: -1, lx: 0 };
    const t = ((p.x - o.x) * n.x + (p.y - o.y) * n.y + (p.z - o.z) * n.z) / den;
    if (t < 0.05 || t > 3) return { i: -1, lx: 0 };
    const rr = G.v3(G.callSafe(m.right, pt, [])), uu = G.v3(G.callSafe(m.up, pt, []));
    const dx = o.x + f.x * t - p.x, dy = o.y + f.y * t - p.y, dz = o.z + f.z * t - p.z;
    const lx = dx * rr.x + dy * rr.y + dz * rr.z;
    const ly = dx * uu.x + dy * uu.y + dz * uu.z;
    for (let i = 0; i < S.rows.length; i++) {
      const w = S.rows[i];
      if (Math.abs(lx - w.x) <= w.w / 2 && Math.abs(ly - w.y) <= w.h / 2) return { i, lx };
    }
    return { i: -1, lx };
  }

  // -------------------------------------------------------------------- panel
  function placePanel() {
    if (!S.panel) return;
    const c = camT(); if (!c) return;
    const o = G.v3(G.callSafe(m.pos, c, [])), f = G.v3(G.callSafe(m.fwd, c, []));
    const x = o.x + f.x * 0.42, y = o.y + f.y * 0.42 - 0.1, z = o.z + f.z * 0.42;
    G.callSafe(m.setPos, S.panel.t, [G.vec(x, y, z)]);
    G.callSafe(m.setFwd, S.panel.t, [G.vec(-f.x, -f.y, -f.z)]);
  }

  // ----------------------------------------------------------------- keyboard
  function kbOpen() {
    if (!m.kbOpen || S.kb) return;
    const k = G.callSafe(m.kbOpen, null, [cstr(S.query || ''), G.i32(0), G.b8(false), G.b8(false), G.b8(false), cstr('search'), G.i32(24)]);
    if (!k || k.isNull()) { bad('kbd'); return; }
    S.kb = k;
    say('typing');
  }
  function kbPoll(now) {
    if (!S.kb) return;
    if (now - S.kbAt < 150) return;
    S.kbAt = now;
    const r = G.callSafe(m.kbText, S.kb, []);
    if (r && !r.isNull()) {
      const len = r.add(0x10).readS32();
      S.query = len > 0 && len < 32 ? (r.add(0x14).readUtf16String(len) || '') : '';
    }
    const d = G.callSafe(m.kbDone, S.kb, []);
    const a = G.callSafe(m.kbActive, S.kb, []);
    if ((d && d.readU8()) || (a && !a.readU8())) { S.kb = null; say(S.query || 'cleared'); }
    refresh();
  }
  function kbClose() {
    if (!S.kb) return;
    G.callSafe(m.kbSetActive, S.kb, [G.b8(false)]);
    S.kb = null;
  }

  // -------------------------------------------------------------------- panic
  function panic() {
    S.toggles = {};
    try { hideRig(false); } catch (e) {}
    try { noclip(false); } catch (e) {}
    try { dropPlatforms(); } catch (e) {}
    try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    S.speed = 1; S.arms = 1; S.scale = 1;
    S.burstQ = [];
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
    if (S.kb) kbPoll(now);

    const menu = held('menu');
    if (menu && !S.keys.menu) {
      S.open = !S.open;
      S.scroll = 0;
      S.aimLatch = true;
      kbClose();
      if (S.open) { setActive(S.panel, true); placePanel(); render(); }
      else { clearTracked(); setActive(S.panel, false); }
    }
    S.keys.menu = menu;

    if (S.open) {
      placePanel();
      const p = pick();
      if (p.i !== S.hover) { S.hover = p.i; hoverPaint(); }
      const click = held('rt') || held('a');
      if (click && !S.hold && p.i >= 0 && !S.kb) {
        const row = S.rows[p.i];
        if (row.kind === 'sld') S.dragKey = row.key;
        else if (now - S.clickAt > CLICK_MS) { S.clickAt = now; if (row.act) row.act(); }
      }
      if (S.hold && S.dragKey) {
        const row = S.rows.find((r) => r.kind === 'sld' && r.key === S.dragKey);
        if (row) {
          const frac = clamp((p.lx - (row.x - row.w / 2)) / row.w, 0, 1);
          if (row.fill) G.callSafe(m.scale, row.fill.t, [G.vec(Math.max(row.barW * frac, 0.004), 0.005, 1)]);
          if (row.act) row.act(frac);
        }
      }
      S.hold = click;
      if (!click) S.dragKey = null;
    } else {
      S.hold = false;
      S.dragKey = null;
    }

    // panic chord
    if (held('lstick') && held('rstick') && !S.keys.panic) { S.keys.panic = true; panic(); }
    if (!held('lstick') || !held('rstick')) S.keys.panic = false;
  }

  // -------------------------------------------------------------------- boot
  function dispose() {
    S.dead = true;
    try { clearInterval(S.tick); } catch (e) {}
    try { kbClose(); } catch (e) {}
    try { panic(); } catch (e) {}
    try { clearTracked(); } catch (e) {}
    try { if (S.panel) kill1(S.panel); } catch (e) {}
    S.panel = null; S.localPtr = null; S.pCache = [];
    try { G.callSafe(m.ts, null, [G.f32(1)]); } catch (e) {}
    globalThis.__YEETWORK = null;
    send('[menu] unloaded');
  }

  globalThis.__YEETWORK = { dispose, panic, state: S, spawn: spawnId };
  bindKeys();
  S.panel = prim(5, PW, PH, T().bg, 0.97, 'ye_root');
  if (!S.panel) throw new Error('panel');
  setActive(S.panel, false);
  S.handR = null;
  S.tick = setInterval(tick, 33);
  send('[menu] YEETWORK ' + VERSION + ' up, input ' + BSRC);
})();