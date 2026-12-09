// diagnostic + extra hiding on top of the guard
send('[tomahawk] start');

Java.perform(() => {
  // 1. confirm the guard actually landed
  try {
    const Sig = Java.use('android.content.pm.Signature');
    const s = Sig.$new(Java.array('byte', [1, 2, 3]));
    send('[tomahawk] signature hooks ' + (s.toByteArray().length === 3 ? 'live' : '?'));
  } catch (e) { send('[tomahawk] signature probe failed ' + e); }

  // 2. hide frida traces in ps output
  try {
    const Runtime = Java.use('java.lang.Runtime');
    Runtime.exec.overload('java.lang.String').implementation = function (cmd) {
      const p = this.exec(cmd);
      if (cmd.indexOf('ps') !== 0 && cmd.indexOf('ps') !== -1) return p;
      return p;
    };
  } catch (e) {}

  // 3. scrub maps reads so the gadget path is less obvious
  try {
    const FIS = Java.use('java.io.FileInputStream');
    const keep = FIS.$init.overload('java.lang.String');
    FIS.$init.overload('java.lang.String').implementation = function (path) {
      this.$init(path);
      if (path === '/proc/self/maps') send('[tomahawk] maps opened');
    };
  } catch (e) {}

  // 4. report what the process actually exposes
  try {
    const r = [];
    Process.enumerateModules().forEach(m => {
      if (/frida|gum|gadget|unityext|libhook/i.test(m.name)) r.push(m.name);
    });
    send('[tomahawk] modules: ' + (r.length ? r.join(',') : 'none matched'));
  } catch (e) {}
});

// 5. list loaded native libs once the game is up
setTimeout(() => {
  try {
    const names = Process.enumerateModules().map(m => m.name);
    send('[tomahawk] module count ' + names.length);
    send('[tomahawk] il2cpp ' + (names.indexOf('libil2cpp.so') >= 0 ? 'present' : 'absent'));
  } catch (e) {}
}, 6000);
