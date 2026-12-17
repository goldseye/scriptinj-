// forces Boolean ban/moderation checks to return false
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
    const fromName = exp('il2cpp_class_from_name');
    const clsName = exp('il2cpp_class_get_name');
    const getMethods = exp('il2cpp_class_get_methods');
    const mName = exp('il2cpp_method_get_name');
    const retType = exp('il2cpp_method_get_return_type');
    const tName = exp('il2cpp_type_get_name');
    if (!domFn || !attachFn || !fromName || !clsName || !getMethods || !mName || !retType || !tName) return;
    const dom = new NativeFunction(domFn, 'pointer', []);
    const attach = new NativeFunction(attachFn, 'void', ['pointer']);

    const d = dom();
    if (d.isNull()) return;
    attach(d);

    const fCls = new NativeFunction(clsName, 'pointer', ['pointer']);
    const fMethods = new NativeFunction(getMethods, 'pointer', ['pointer', 'pointer']);
    const fName = new NativeFunction(mName, 'pointer', ['pointer']);
    const fRet = new NativeFunction(retType, 'pointer', ['pointer']);
    const fType = new NativeFunction(tName, 'pointer', ['pointer']);

    const classHit = /ban|moderat|suspend|blocklist|penal/i;
    const seenClass = new Set();
    const seenMethod = new Set();
    const seenCode = new Set();
    const ps = Process.pointerSize;

    function str(p) { try { return p.readUtf8String() || ''; } catch (e) { return ''; } }

    Interceptor.attach(fromName, {
      onLeave(r) {
        if (r.isNull()) return;
        const cls = str(fCls(r));
        if (!cls || !classHit.test(cls) || seenClass.has(cls)) return;
        seenClass.add(cls);
        send('[unban] class ' + cls);

        const iter = Memory.alloc(ps);
        iter.writePointer(NULL);
        while (true) {
          const m = fMethods(r, iter);
          if (!m || m.isNull()) break;
          if (seenMethod.has(m.toString())) continue;
          const mn = str(fName(m));
          if (!mn || !/ban|suspend|block|penal/i.test(mn)) continue;
          if (str(fType(fRet(m))) !== 'System.Boolean') continue;
          seenMethod.add(m.toString());
          // MethodInfo is metadata, not code. Hook its native method pointer.
          const code = m.readPointer();
          if (!code || code.isNull()) continue;
          const range = Process.findRangeByAddress(code);
          if (!range || !range.protection.includes('x')) continue;
          if (seenCode.has(code.toString())) continue;
          seenCode.add(code.toString());
          try {
            Interceptor.attach(code, { onLeave(v) { v.replace(ptr(0)); } });
            send('[unban] ' + cls + '.' + mn + ' -> false');
          } catch (e) {}
        }
      }
    });

    send('[unban] armed, join a server');
  } catch (e) {
    send('[unban] boot failed ' + e);
  }
}
