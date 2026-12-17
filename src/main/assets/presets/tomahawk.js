// diagnostic + extra hiding on top of the guard
send('[tomahawk] start');

Java.perform(() => {
  // 1. confirm the java bridge is live
  try {
    const Sig = Java.use('android.content.pm.Signature');
    const probe = Sig.$new(Java.array('byte', [1, 2, 3]));
    const served = probe.toByteArray();
    send('[tomahawk] java bridge live, signature bytes ' + served.length);
  } catch (e) { send('[tomahawk] java probe failed ' + e); }

  // 2. the guard already hides these. only add them if an old guard is present,
  //    because assigning .implementation again would replace the guard hook.
  if (!globalThis.__geGuardActive) {
    try {
      const Runtime = Java.use('java.lang.Runtime');
      const JFile = Java.use('java.io.File');
      const FOS = Java.use('java.io.FileOutputStream');
      const BR = Java.use('java.io.BufferedReader');
      const ISR = Java.use('java.io.InputStreamReader');
      const scrub = (text) => text
        .split('\n')
        .filter((l) => l && !/frida|gum-js|libhook|linjector|unityext|gadget|re\.frida|\.fs\b|\.fi\b|magisk/i.test(l))
        .join('\n') + '\n';
      const toBytes = (text) => {
        const a = [];
        for (let i = 0; i < text.length; i++) a.push(text.charCodeAt(i) & 0xff);
        return Java.array('byte', a);
      };
      const quote = (s) => "'" + String(s).replace(/'/g, "'\\''") + "'";
      const orig = Runtime.exec.overload('java.lang.String');
      orig.implementation = function (cmd) {
        if (typeof cmd !== 'string' || !/\b(ps|top|pidof|ls|find|which|cat)\b/.test(cmd)) return orig.call(this, cmd);
        const p = orig.call(this, cmd);
        try {
          const r = BR.$new(ISR.$new(p.getInputStream()));
          let line, all = '';
          while ((line = r.readLine()) !== null) all += line + '\n';
          r.close();
          const tmp = JFile.createTempFile('.gps', '.tmp');
          const fo = FOS.$new(tmp);
          fo.write(toBytes(scrub(all)));
          fo.close();
          const path = tmp.getAbsolutePath();
          return Runtime.getRuntime().exec(['sh', '-c', 'cat ' + quote(path) + '; rm -f ' + quote(path)]);
        } catch (e) {
          return p;
        }
      };
    } catch (e) { send('[tomahawk] ps scrub failed ' + e); }

    // 3. keep the guard's redirect if the guard is old or missing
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
  }

  // 4. report what the process actually exposes to this script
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
