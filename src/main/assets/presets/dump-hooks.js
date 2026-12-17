// lists il2cpp classes worth looking at, then stops
const GE = { ready: false };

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

function boot() {
  try {
    const domFn = exp('il2cpp_domain_get');
    const attachFn = exp('il2cpp_thread_attach');
    if (!domFn || !attachFn) return;
    const dom = new NativeFunction(domFn, 'pointer', []);
    const attach = new NativeFunction(attachFn, 'void', ['pointer']);
    const d = dom();
    if (d.isNull()) return;
    attach(d);

    const fromName = exp('il2cpp_class_from_name');
    const getName = exp('il2cpp_class_get_name');
    const imgName = exp('il2cpp_image_get_name');
    if (!fromName || !getName) return;

    const fnName = new NativeFunction(getName, 'pointer', ['pointer']);
    const interesting = /player|cheat|network|room|score|ban|integrity|auth|session|shop|coin|item/i;
    const seen = new Set();

    Interceptor.attach(fromName, {
      onLeave(r) {
        if (r.isNull()) return;
        try {
          const n = fnName(r).readUtf8String();
          if (!n || seen.has(n) || !interesting.test(n)) return;
          seen.add(n);
          send('[class] ' + n);
        } catch (e) {}
      }
    });

    if (imgName) {
      Interceptor.attach(imgName, {
        onLeave(r) {
          try {
            if (!r || r.isNull()) return;
            const s = r.readUtf8String();
            if (s) send('[asm] ' + s);
          } catch (e) {}
        }
      });
    }

    send('[ge] hooks armed, open a menu or join a server');
  } catch (e) {
    send('[ge] boot failed ' + e);
  }
}
