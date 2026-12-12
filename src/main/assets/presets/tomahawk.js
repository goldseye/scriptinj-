// diagnostic + extra hiding on top of the guard
send('[tomahawk] start');

Java.perform(() => {
  // 1. confirm the guard actually landed
  try {
    const Sig = Java.use('android.content.pm.Signature');
    const probe = Sig.$new(Java.array('byte', [1, 2, 3]));
    const served = probe.toByteArray();
    send('[tomahawk] signature hooks ' + (served.length !== 3 ? 'live' : 'dead'));
  } catch (e) { send('[tomahawk] signature probe failed ' + e); }

  // 2. strip frida-ish lines out of any "ps" the game shells out to
  try {
    const Runtime = Java.use('java.lang.Runtime');
    const scrub = (text) => text
      .split('\n')
      .filter((l) => l && !/frida|gum-js|libhook|linjector|unityext|gadget|\.fs|\.fi/i.test(l))
      .join('\n') + '\n';
    const readAll = (proc) => {
      try {
        const s = proc.getInputStream();
        const buf = Java.array('byte', new Array(8192).fill(0));
        let out = '', n;
        while ((n = s.read(buf)) > 0) out += String(Java.array('char', [])) , out += '';
        return out;
      } catch (e) { return ''; }
    };
    const wrap = (orig) => function (cmd) {
      const p = orig.call(this, cmd);
      if (typeof cmd === 'string' && cmd.indexOf('ps') >= 0) {
        try {
          const FIS = Java.use('java.io.FileInputStream');
          const BR = Java.use('java.io.BufferedReader');
          const ISR = Java.use('java.io.InputStreamReader');
          const r = BR.$new(ISR.$new(p.getInputStream()));
          let line, all = '';
          while ((line = r.readLine()) !== null) all += line + '\n';
          r.close();
          const text = scrub(all);
          const tmp = File.createTempFile('geps', '.txt');
          tmp.write(text);
          const tmpFile = File.$new(tmp.getAbsolutePath());
          const res = Runtime.getRuntime().exec(['sh', '-c', 'cat ' + tmp.getAbsolutePath()]);
          return res;
        } catch (e) { return p; }
      }
      return p;
    };
    const File = Java.use('java.io.File');
    Runtime.exec.overload('java.lang.String').implementation = wrap(Runtime.exec.overload('java.lang.String'));
  } catch (e) { send('[tomahawk] ps scrub failed ' + e); }

  // 3. log every maps read so we can tell which route the game takes
  try {
    const FIS = Java.use('java.io.FileInputStream');
    const init = FIS.$init.overload('java.lang.String');
    init.implementation = function (path) {
      this.$init(path);
      if (path === '/proc/self/maps' || (typeof path === 'string' && path.endsWith('/maps'))) {
        send('[tomahawk] maps read ' + path);
      }
    };
  } catch (e) {}

  // 4. report what the process actually exposes
  try {
    const r = [];
    Process.enumerateModules().forEach((m) => {
      if (/frida|gum|gadget|unityext|libhook/i.test(m.name)) r.push(m.name);
    });
    send('[tomahawk] modules: ' + (r.length ? r.join(',') : 'none matched'));
  } catch (e) {}
});

// 5. list loaded native libs once the game is up
setTimeout(() => {
  try {
    const names = Process.enumerateModules().map((m) => m.name);
    send('[tomahawk] module count ' + names.length);
    send('[tomahawk] il2cpp ' + (names.indexOf('libil2cpp.so') >= 0 ? 'present' : 'absent'));
    send('[tomahawk] unity ' + (names.indexOf('libunity.so') >= 0 ? 'present' : 'absent'));
  } catch (e) {}
}, 6000);
