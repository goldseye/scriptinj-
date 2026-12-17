// floating overlay that calls il2cpp methods directly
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
    let built = false;
    Act.onResume.implementation = function () {
      this.onResume();
      if (built) return;
      built = true;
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

  function runnable(fn) {
    const R = Java.use('java.lang.Runnable');
    const C = Java.registerClass({
      name: 'ai.venice.goldeneyes.GeRun' + (++runSeq) + '_' + Date.now().toString(36),
      implements: [R],
      methods: {
        run() {
          try { fn(); } catch (e) { send('[menu] run ' + e); }
        }
      }
    });
    return C.$new();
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
