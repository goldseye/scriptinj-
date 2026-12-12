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
    const JFile = Java.use('java.io.File');
    const FOS = Java.use('java.io.FileOutputStream');
    const BR = Java.use('java.io.BufferedReader');
    const ISR = Java.use('java.io.InputStreamReader');
    const scrub = (text) => text
      .split('\n')
      .filter((l) => l && !/frida|gum-js|libhook|linjector|unityext|gadget|\.fs|\.fi/i.test(l))
      .join('\n') + '\n';
    const toBytes = (text) => {
      const a = [];
      for (let i = 0; i < text.length; i++) a.push(text.charCodeAt(i) & 0xff);
      return Java.array('byte', a);
    };
    const orig = Runtime.exec.overload('java.lang.String');
    orig.implementation = function (cmd) {
      if (typeof cmd !== 'string' || cmd.indexOf('ps') < 0) return orig.call(this, cmd);
      const p = orig.call(this, cmd);
      try {
        const r = BR.$new(ISR.$new(p.getInputStream()));
        let line, all = '';
        while ((line = r.readLine()) !== null) all += line + '\n';
        r.close();
        const tmp = JFile.createTempFile('geps', '.txt');
        const fo = FOS.$new(tmp);
        fo.write(toBytes(scrub(all)));
        fo.close();
        // the temp file is left behind on purpose, the child reads it after we return
        return Runtime.getRuntime().exec(['sh', '-c', 'cat ' + tmp.getAbsolutePath()]);
      } catch (e) {
        return p;
      }
    };
  } catch (e) { send('[tomahawk] ps scrub failed ' + e); }

  // 3. log maps reads and keep the guard's redirect, since assigning
  //    .implementation again replaces whatever was there before
  try {
    const FIS = Java.use('java.io.FileInputStream');
    const init = FIS.$init.overload('java.lang.String');
    init.implementation = function (path) {
      if (path === '/proc/self/maps' && globalThis.__geMapsTmp) {
        send('[tomahawk] maps read via java, redirected');
        this.$init(globalThis.__geMapsTmp);
        return;
      }
      this.$init(path);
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
