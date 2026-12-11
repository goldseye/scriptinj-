// goldeneyes preset: floating menu
// Yeeps / Gorilla Tag / Animal Company / any il2cpp unity vr game.
// aim with your head, hold the dot on a button for 0.6s to press it.

const G = (() => {
  const m = Process.findModuleByName('libil2cpp.so');
  if (!m) return null;
  const f = (n, r, a) => {
    const p = m.findExportByName(n);
    return p ? new NativeFunction(p, r, a) : null;
  };
  const P = 'pointer', V = 'void', I = 'int', U = 'uint', Z = 'uint8';
  const a = {
    dg: f('il2cpp_domain_get', P, []),
    da: f('il2cpp_domain_get_assemblies', P, [P, P]),
    ai: f('il2cpp_assembly_get_image', P, [P]),
    cn: f('il2cpp_class_from_name', P, [P, P, P]),
    cm: f('il2cpp_class_get_methods', P, [P, P]),
    ct: f('il2cpp_class_get_type', P, [P]),
    to: f('il2cpp_type_get_object', P, [P]),
    mn: f('il2cpp_method_get_name', P, [P]),
    mp: f('il2cpp_method_get_param_count', U, [P]),
    ri: f('il2cpp_runtime_invoke', P, [P, P, P, P]),
    ta: f('il2cpp_thread_attach', P, [P]),
    sn: f('il2cpp_string_new', P, [P])
  };
  for (const k in a) if (!a[k]) return null;
  const dom = a.dg();
  a.ta(dom);
  const cnt = Memory.alloc(8);
  const list = a.da(dom, cnt);
  const n = cnt.readU32();
  const imgs = [];
  for (let i = 0; i < n; i++) imgs.push(list.add(i * 8).readPointer());

  function cls(ns, name) {
    const n1 = Memory.allocUtf8String(ns);
    const n2 = Memory.allocUtf8String(name);
    for (let i = 0; i < imgs.length; i++) {
      const k = a.cn(imgs[i], n1, n2);
      if (k && !k.isNull()) return k;
    }
    return null;
  }

  function meth(k, name, argc) {
    const it = Memory.alloc(8);
    it.writePointer(ptr(0));
    for (let guard = 0; guard < 4096; guard++) {
      const mm = a.cm(k, it);
      if (!mm || mm.isNull()) return null;
      if (a.mn(mm).readUtf8String() === name && a.mp(mm) === argc) return mm;
    }
    return null;
  }

  function type(k) {
    return a.to(a.ct(k));
  }

  function call(mm, obj, vals) {
    let arr = ptr(0);
    if (vals && vals.length) {
      arr = Memory.alloc(vals.length * 8);
      for (let i = 0; i < vals.length; i++) arr.add(i * 8).writePointer(vals[i]);
    }
    return a.ri(mm, obj, arr, ptr(0));
  }

  function find(k) {
    const o = cls('UnityEngine', 'Object');
    const mm = o && meth(o, 'FindObjectsOfType', 1);
    if (!mm) return [];
    const t = Memory.alloc(8);
    t.writePointer(type(k));
    const arr = call(mm, ptr(0), [t]);
    if (!arr || arr.isNull()) return [];
    const len = arr.add(0x18).readS32();
    const out = [];
    for (let i = 0; i < len && i < 4096; i++) {
      const p = arr.add(0x20 + i * 8).readPointer();
      if (p && !p.isNull()) out.push(p);
    }
    return out;
  }

  function comp(obj, k) {
    const c = cls('UnityEngine', 'Component');
    const mm = c && meth(c, 'GetComponent', 1);
    if (!mm) return null;
    const t = Memory.alloc(8);
    t.writePointer(type(k));
    const r = call(mm, obj, [t]);
    return r && !r.isNull() ? r : null;
  }

  function on(o, v) {
    const b = cls('UnityEngine', 'Behaviour');
    const mm = b && meth(b, 'set_enabled', 1);
    if (!mm) return;
    const p = Memory.alloc(1);
    p.writeU8(v ? 1 : 0);
    call(mm, o, [p]);
  }

  function vec(x, y, z) {
    const p = Memory.alloc(12);
    p.writeFloat(x);
    p.add(4).writeFloat(y);
    p.add(8).writeFloat(z);
    return p;
  }

  function pos(t) {
    const tr = cls('UnityEngine', 'Transform');
    const mm = tr && meth(tr, 'get_position', 0);
    const r = mm ? call(mm, t, []) : null;
    if (!r || r.isNull()) return { x: 0, y: 0, z: 0 };
    return { x: r.readFloat(), y: r.add(4).readFloat(), z: r.add(8).readFloat() };
  }

  function setPos(t, x, y, z) {
    const tr = cls('UnityEngine', 'Transform');
    const mm = tr && meth(tr, 'set_position', 1);
    if (mm) call(mm, t, [vec(x, y, z)]);
  }

  function fwd(t) {
    const tr = cls('UnityEngine', 'Transform');
    const mm = tr && meth(tr, 'get_forward', 0);
    const r = mm ? call(mm, t, []) : null;
    if (!r || r.isNull()) return { x: 0, y: 0, z: 1 };
    return { x: r.readFloat(), y: r.add(4).readFloat(), z: r.add(8).readFloat() };
  }

  function parent(t) {
    const tr = cls('UnityEngine', 'Transform');
    const mm = tr && meth(tr, 'get_parent', 0);
    const r = mm ? call(mm, t, []) : null;
    return r && !r.isNull() ? r : null;
  }

  function transform(o) {
    const c = cls('UnityEngine', 'Component');
    const mm = c && meth(c, 'get_transform', 0);
    const r = mm ? call(mm, o, []) : null;
    return r && !r.isNull() ? r : null;
  }

  function cam() {
    const c = cls('UnityEngine', 'Camera');
    const mm = c && meth(c, 'get_main', 0);
    const r = mm ? call(mm, ptr(0), []) : null;
    return r && !r.isNull() ? r : null;
  }

  function scale() {
    const t = cls('UnityEngine', 'Time');
    const mm = t && meth(t, 'set_timeScale', 1);
    if (!mm) return;
    const p = Memory.alloc(4);
    p.writeFloat(SPEED);
    call(mm, ptr(0), [p]);
  }

  function make(name, x, y, w, h, col) {
    const g = cls('UnityEngine', 'GameObject');
    const mm = g && meth(g, 'CreatePrimitive', 1);
    if (!mm) return null;
    const t = Memory.alloc(4);
    t.writeS32(3);
    const o = call(mm, ptr(0), [t]);
    if (!o || o.isNull()) return null;
    const tr = transform(o);
    if (!tr) return null;
    const tp = cls('UnityEngine', 'Transform');
    const sp = tp && meth(tp, 'set_localScale', 1);
    if (sp) call(sp, tr, [vec(w, h, 0.02)]);
    setPos(tr, x, y, 0);
    const nm = g && meth(g, 'set_name', 1);
    if (nm) call(nm, o, [a.sn(Memory.allocUtf8String('ge_' + name))]);
    const r = cls('UnityEngine', 'Renderer');
    const rm = r && meth(r, 'get_material', 0);
    const mat = rm ? call(rm, o, []) : null;
    if (mat && !mat.isNull()) {
      const mc = cls('UnityEngine', 'Material');
      const cm = mc && meth(mc, 'set_color', 1);
      if (cm) call(cm, mat, [col]);
    }
    return { obj: o, tr: tr };
  }
  return { cls, meth, type, call, find, comp, on, vec, pos, setPos, fwd, parent, transform, cam, scale, make, sn: a.sn };
})();

if (!G) {
  send('[ge] menu: libil2cpp not found');
} else {
  const RED = G.vec(0.85, 0.2, 0.2, 0);
  const BLU = G.vec(0.2, 0.3, 0.9, 0);
  const GRN = G.vec(0.2, 0.8, 0.3, 0);
  const GRY = G.vec(0.35, 0.35, 0.35, 0);

  let SPEED = 1;
  let ARMS = 1;
  let hidden = false;
  let panel = null;
  let camT = null;
  let rig = null;
  let hands = [];
  let hoverName = '';
  let hoverMs = 0;
  let last = Date.now();

  function findRig() {
    const c = G.cam();
    if (!c) return null;
    let t = G.transform(c);
    for (let i = 0; i < 6 && t; i++) {
      const sm = G.cls('UnityEngine', 'SkinnedMeshRenderer');
      const kids = G.cls('UnityEngine', 'Component');
      const m = kids && G.meth(kids, 'GetComponentInChildren', 1);
      if (sm && m) {
        const ty = Memory.alloc(8);
        ty.writePointer(G.type(sm));
        const r = G.call(m, t, [ty]);
        if (r && !r.isNull()) return t;
      }
      t = G.parent(t);
    }
    return null;
  }

  function findHands() {
    hands = [];
    if (!rig) return;
    const tr = G.cls('UnityEngine', 'Transform');
    if (!tr) return;
    const all = G.find(tr);
    for (const o of all) {
      const nm = G.cls('UnityEngine', 'Object');
      const m = nm && G.meth(nm, 'get_name', 0);
      if (!m) continue;
      const s = G.call(m, o, []);
      if (!s || s.isNull()) continue;
      const txt = G.sn(s).readUtf8String();
      if (!/hand/i.test(txt)) continue;
      hands.push({ t: o, base: G.pos(o), on: false });
    }
  }

  const buttons = [
    { n: 'speed', col: BLU, act: () => {
        SPEED = SPEED >= 3 ? 1 : SPEED + 1;
        G.scale();
        send('[ge] speed ' + SPEED + 'x');
      } },
    { n: 'arms', col: BLU, act: () => {
        ARMS = ARMS >= 3 ? 1 : ARMS + 1;
        send('[ge] arms ' + ARMS + 'x');
      } },
    { n: 'hide', col: GRN, act: () => {
        hidden = !hidden;
        if (!rig) return;
        const r = G.cls('UnityEngine', 'Renderer');
        if (!r) return;
        for (const o of G.find(r)) {
          const t = G.transform(o);
          let p = t;
          let inRig = false;
          for (let i = 0; i < 8 && p; i++) {
            if (p.equals(rig)) { inRig = true; break; }
            p = G.parent(p);
          }
          if (inRig) G.on(o, !hidden);
        }
        send('[ge] hidden ' + hidden);
      } },
    { n: 'ball', col: GRY, act: () => {
        const c = G.cam();
        if (!c) return;
        const t = G.transform(c);
        const p = G.pos(t);
        const f = G.fwd(t);
        const b = G.make('ball', p.x + f.x, p.y + f.y, 0.1, 0.1, GRY);
        if (!b) return;
        const rb = G.cls('UnityEngine', 'Rigidbody');
        const go = G.cls('UnityEngine', 'GameObject');
        const m = go && G.meth(go, 'AddComponent', 1);
        if (rb && m) {
          const ty = Memory.alloc(8);
          ty.writePointer(G.type(rb));
          G.call(m, b.obj, [ty]);
        }
      } },
    { n: 'reset', col: RED, act: () => {
        SPEED = 1;
        G.scale();
        ARMS = 1;
        hidden = false;
        send('[ge] reset');
      } }
  ];

  function build() {
    const c = G.cam();
    if (!c) return false;
    camT = G.transform(c);
    if (!camT) return false;
    const root = G.make('panel', 0, 0, 0.7, 0.7, GRY);
    if (!root) return false;
    panel = root.tr;
    buttons.forEach((b, i) => {
      const x = -0.24 + (i % 3) * 0.24;
      const y = 0.2 - Math.floor(i / 3) * 0.16;
      const q = G.make(b.n, x, y, 0.2, 0.12, b.col);
      if (!q) return;
      const tp = G.cls('UnityEngine', 'Transform');
      const m = tp && G.meth(tp, 'set_parent', 1);
      if (m) G.call(m, q.tr, [panel]);
      b.tr = q.tr;
    });
    return true;
  }

  function ray() {
    if (!camT) return null;
    const o = G.pos(camT);
    const f = G.fwd(camT);
    const org = G.vec(o.x + f.z * 0.12, o.y - 0.08, o.z - f.x * 0.12);
    const dir = G.vec(f.x, f.y, f.z);
    const rayObj = Memory.alloc(24);
    org.copy(rayObj);
    dir.copy(rayObj.add(12));
    const ph = G.cls('UnityEngine', 'Physics');
    const m = ph && G.meth(ph, 'Raycast', 4);
    if (!m) return null;
    const hit = Memory.alloc(128);
    const d = Memory.alloc(4);
    d.writeFloat(4);
    const lm = Memory.alloc(4);
    lm.writeS32(-1);
    const ok = G.call(m, ptr(0), [rayObj, hit, d, lm]);
    if (!ok || ok.isNull()) return null;
    const col = hit.readPointer();
    if (!col || col.isNull()) return null;
    const c = G.cls('UnityEngine', 'Collider');
    const gm = c && G.meth(c, 'get_gameObject', 0);
    const go = gm ? G.call(gm, col, []) : null;
    if (!go || go.isNull()) return null;
    const ob = G.cls('UnityEngine', 'Object');
    const nm = ob && G.meth(ob, 'get_name', 0);
    const s = nm ? G.call(nm, go, []) : null;
    if (!s || s.isNull()) return null;
    return G.sn(s).readUtf8String();
  }

  const tick = setInterval(() => {
    if (!panel) {
      if (!build()) return;
      rig = findRig();
      findHands();
    }
    if (!camT) return;
    const p = G.pos(camT);
    const f = G.fwd(camT);
    G.setPos(panel, p.x + f.x * 1.2, p.y + f.y * 1.2 - 0.1, p.z + f.z * 1.2);
    const tr = G.cls('UnityEngine', 'Transform');
    const look = tr && G.meth(tr, 'set_forward', 1);
    if (look) G.call(look, panel, [G.vec(-f.x, -f.y, -f.z)]);

    const hitName = ray();
    const now = Date.now();
    const dt = now - last;
    last = now;
    if (hitName && hitName.startsWith('ge_')) {
      const id = hitName.substring(3);
      if (id === hoverName) hoverMs += dt;
      else { hoverName = id; hoverMs = 0; }
      if (hoverMs > 600) {
        hoverMs = 0;
        const b = buttons.find((x) => x.n === id);
        if (b) try { b.act(); } catch (e) {}
      }
    } else {
      hoverName = '';
      hoverMs = 0;
    }

    if (ARMS > 1) {
      for (const h of hands) {
        if (!h.base) continue;
        G.setPos(h.t, h.base.x * ARMS, h.base.y * ARMS, h.base.z * ARMS);
      }
    }
  }, 50);

  send('[ge] menu ready');
}
