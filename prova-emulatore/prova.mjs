/* «Apri con», «Condividi», copia di sicurezza e timer su un Android vero (emulatore): l'app si
   comanda con adb e si interroga dal WebView (le build di prova si lasciano ispezionare). */
import { execFileSync } from "node:child_process";
import fs from "node:fs";
const PK = "com.mauriziosavio.lettore", dorme = ms => new Promise(r => setTimeout(r, ms));
const adb = (...a) => execFileSync("adb", a, { encoding: "utf8", timeout: 60000, maxBuffer: 5e7 });
const sh = c => adb("shell", c).trim();
let ko = 0, fo = 0; fs.mkdirSync("foto", { recursive: true });
const foto = n => { try { fs.writeFileSync(`foto/${++fo}-${n}.png`, execFileSync("adb", ["exec-out", "screencap", "-p"], { maxBuffer: 5e7, timeout: 30000 })); } catch (e) { console.log("foto?", String(e).slice(0, 80)); } };
const prova = async (nome, f) => { let r; try { r = await f(); } catch (e) { r = "eccezione " + String(e).slice(0, 300); } console.log((r === true ? "ok      " : (ko++, "FALLITO ")) + nome + (r === true ? "" : " " + JSON.stringify(r))); foto(nome.replace(/[^a-z0-9]+/gi, "-").slice(0, 40)); };
async function js(expr, attesa = 40000) {
  const fine = Date.now() + attesa; let ultimo = "";
  while (Date.now() < fine) {
    try {
      const pid = sh(`pidof ${PK}`); adb("forward", "tcp:9333", `localabstract:webview_devtools_remote_${pid}`);
      const l = await (await fetch("http://127.0.0.1:9333/json", { signal: AbortSignal.timeout(4000) })).json(), t = l.find(x => x.type === "page" && x.url.includes("localhost"));
      if (!t) throw new Error("nessuna pagina");
      return await new Promise((ok, no) => {
        const w = new WebSocket(t.webSocketDebuggerUrl.replace("localhost", "127.0.0.1")), k = setTimeout(() => { w.close(); no(new Error("tempo")); }, 15000);
        w.onopen = () => w.send(JSON.stringify({ id: 1, method: "Runtime.evaluate", params: { expression: `(async()=>{${expr}})()`, awaitPromise: true, returnByValue: true } }));
        w.onmessage = m => { const d = JSON.parse(m.data); if (d.id !== 1) return; clearTimeout(k); w.close(); d.result.exceptionDetails ? no(new Error(JSON.stringify(d.result.exceptionDetails).slice(0, 300))) : ok(d.result.result.value); };
        w.onerror = () => { clearTimeout(k); no(new Error("websocket")); };
      });
    } catch (e) { ultimo = String(e); await dorme(1000); }
  }
  throw new Error("js: " + ultimo);
}
const finche = async (expr, ms = 40000) => { const fine = Date.now() + ms; let v; while (Date.now() < fine) { v = await js("return " + expr); if (v) return v; await dorme(500); } return v; };

/* i libri nella cartella Download, visti da fuori come li vede File */
const id = {};
const metti = nome => { adb("push", "libri/" + nome, "/sdcard/Download/" + nome); sh(`content call --uri content://media --method scan_file --arg /sdcard/Download/${nome}`); };
for (const n of fs.readdirSync("libri")) metti(n);
await dorme(3000);
for (const r of sh("content query --uri content://media/external/file --projection _id:_display_name").split("\n")) { const m = /_id=(\d+), _display_name=(.*)$/.exec(r.trim()); if (m) id[m[2]] = "content://media/external/file/" + m[1]; }
console.log(id);
const apri = (nome, tipo) => sh(`am start -W -a android.intent.action.VIEW -t ${tipo} -d ${id[nome]} --grant-read-uri-permission -p ${PK}`);
/* -d: «am» dà il permesso di lettura solo per l'indirizzo principale; le app vere, da Android 4.1, anche per EXTRA_STREAM */
const condividi = (nome, tipo) => sh(`am start -W -a android.intent.action.SEND -t ${tipo} -d ${id[nome]} --eu android.intent.extra.STREAM ${id[nome]} --grant-read-uri-permission -n ${PK}/.MainActivity`);
const chi = (tipo, uri) => sh(`cmd package query-activities --brief -a android.intent.action.VIEW -c android.intent.category.DEFAULT -t ${tipo} -d ${uri}`).includes(PK);

await prova("filtri: chi propone il Lettore", async () => {
  const v = [chi("application/epub+zip", "content://a.b/1"), chi("application/pdf", "file:///sdcard/x.pdf"), chi("application/octet-stream", "content://a.b/d/Il.mio.libro.v2.fb2"), chi("application/zip", "content://a.b/x.fb2.zip"), chi("application/octet-stream", "content://a.b/programma.bin"), chi("application/zip", "content://a.b/foto.zip"), chi("image/jpeg", "content://a.b/1")];
  return v.join() === "true,true,true,true,false,false,false" || v;
});
await prova("filtri: maiuscole, molti punti e alias di Condividi", async () => {
  const v = ["PDF", "DOCX", "TXT", "FB2", "EPUB", "FB2.ZIP"].map(e =>
    chi("application/octet-stream", "content://a.b/d/Il.mio.libro.in.tante.parti.v2." + e));
  if (+sh("getprop ro.build.version.sdk") >= 31)
    v.push(chi("application/zip", "content://a.b/a.b.c.d.e.f.g.h.i.j.k.l.m.Fb2.Zip"));
  for (const tipo of ["text/xml", "application/xml", "application/x-zip-compressed"])
    v.push(sh(`cmd package query-activities --brief -a android.intent.action.SEND -c android.intent.category.DEFAULT -t ${tipo}`).includes(PK));
  return v.every(Boolean) || v;
});
await prova("a freddo: Apri con un EPUB", async () => {
  apri("Libro.epub", "application/epub+zip"); await finche("typeof book!=='undefined'&&book&&sents.length>0");
  const v = await js("return [book.key,book.name,sents.length,recenti().length]"); return v[0] === "Libro.epub|" + fs.statSync("libri/Libro.epub").size && v[2] > 10 || v;
});
await prova("a caldo: Apri con un TXT mentre legge", async () => {
  await js("setIndex(5);setPlaying(true);return 1"); await dorme(1500);
  apri("Capitoli.txt", "text/plain"); await finche("book&&book.key.startsWith('Capitoli')");
  const v = await js("const l=Object.keys(localStorage).filter(k=>k.startsWith('lettore:pos:Libro'));return [book.key,playing,+localStorage.getItem(l[0])>=5,recenti().length,toastEl.textContent]"); return v[1] === false && v[2] && v[3] === 2 || v;
});
await prova("Condividi: FB2 come binario, e il primo libro ritrova il segno", async () => {
  await js("setIndex(9);return 1"); condividi("Terzo.fb2", "application/octet-stream"); await finche("book&&book.key.startsWith('Terzo')");
  condividi("Capitoli.txt", "text/plain"); await finche("book&&book.key.startsWith('Capitoli')"); const v = await js("return [idx,recenti().length]"); return v.join() === "9,3" || v;
});
await prova("nome senza estensione: si guarda dentro", async () => {
  condividi("Senzanome", "application/octet-stream"); const k = await finche("book&&book.key.startsWith('Senzanome')&&book.key", 15000); return String(k).startsWith("Senzanome.epub|") || k || await js("return toastEl.textContent");
});
await prova("errori chiari: testo senza file, file proibito, file sparito", async () => {
  const v = []; sh(`am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT ciao -n ${PK}/.MainActivity`); await dorme(1500); v.push(await js("return toastEl.textContent"));
  sh(`am start -W -a android.intent.action.VIEW -t application/pdf -d file:///data/data/${PK}/shared_prefs/lettura.xml -n ${PK}/.MainActivity`); await dorme(1500); v.push(await js("return toastEl.textContent"));
  sh(`am start -W -a android.intent.action.VIEW -t application/pdf -d content://media/external/file/99999999 -n ${PK}/.MainActivity`); await dorme(1500); v.push(await js("return toastEl.textContent")); console.log(v);
  return /Non è arrivato nessun libro/.test(v[0]) && /non mi lascia/.test(v[1]) && /Non trovo più|non mi lascia/.test(v[2]) || v;
});
await prova("la copia provvisoria non resta", async () => { const l = sh(`run-as ${PK} ls cache/aperti 2>/dev/null || true`); return l === "" || l; });
await prova("riaperta dopo la chiusura: il libro di prima, non il file di allora", async () => {
  const k = await js("return book.key"); sh("input keyevent HOME"); await dorme(1000); sh(`am kill ${PK}`); await dorme(500); sh(`am force-stop ${PK}`); sh(`monkey -p ${PK} -c android.intent.category.LAUNCHER 1`);
  await finche("typeof book!=='undefined'&&book&&sents.length>0"); const v = await js("return [book.key,toastEl.textContent]"); return v[0] === k && !/Ho aperto/.test(v[1]) || v;
});
await prova("timer a fine capitolo: arriva al servizio e si rilegge", async () => {
  apri("Capitoli.txt", "text/plain");
  if (!await finche("book&&book.key.startsWith('Capitoli')&&sents.length>4")) return "libro non aperto";
  // A freddo il comando deve essere visibile già prima del primo play. Un segno
  // su disco con la stessa chiave non basta per dire che il servizio è partito.
  try {
    const prima = await js(`const l=CAP.LetturaService;
      await l.timer({minuti:45}); const m=await l.getPos();
      await l.timer({minuti:0,fineCapitolo:true}); const c=await l.getPos();
      return [m.timer>2600,m.timerDi,c.timerCapitolo,c.timer,c.timerDi];`);
    if (prima.join() !== "true,45,true,0,0") return { prima };
    await js("setIndex(0);setPlaying(true);return true");
    if (!await finche("CAP.LetturaService.getPos().then(p=>p.playing&&p.chiave===book.key)"))
      return ["servizio non partito", await js("return CAP.LetturaService.getPos()")];
    const v = await js(`const l=CAP.LetturaService;
      const a=await l.getPos();setSleep(30,true);const b=await l.getPos();
      return [a.timerCapitolo,a.timer,b.timerCapitolo,b.timer>1700,b.timerDi];`);
    return v.join() === "true,0,false,true,30" || v;
  } finally { await js("setSleep(0,true);setPlaying(false);return true"); }
});
await prova("passo: il salto da fermo supera la pausa", async () => {
  const v = await js(`const l=CAP.LetturaService, p=await l.getPos(), passo=Math.max(Date.now(),p.passo||0)+1;
    const eventi=[], h=await l.addListener("mediaAction",d=>{if(d.chiave===book.key&&d.azione==="stato")eventi.push(d)});
    try {
      await l.pause(); await l.salta({chiave:book.key,a:3,leggi:false,passo});
      const q=await l.getPos(), fine=Date.now()+3000;
      while(Date.now()<fine&&!eventi.some(e=>e.passo===passo)) await new Promise(r=>setTimeout(r,50));
      return [q.i,q.playing,q.passo===passo,eventi.some(e=>e.passo===p.passo&&!e.playing),
        eventi.some(e=>e.passo===passo&&e.i===3&&!e.playing)];
    } finally { await h.remove(); }`);
  return v.join() === "3,false,true,true,true" || v;
});
await prova("annullamento senza scaricamento: ok falso", async () =>
  await js("return (await CAP.LetturaService.annullaVoceLettore()).ok===false"));
await prova("statistiche unite", async () => { const v = await js("await CAP.LetturaService.unisciStat({totale:7200,libri:3,oggi:0});await CAP.LetturaService.unisciStat({totale:60,libri:1,oggi:0});const s=await CAP.LetturaService.stats();return [s.totale>=7200,s.libri]"); return v.join() === "true,3" || v; });
await prova("copia di sicurezza: selettore di sistema", async () => {
  await js("vaiLibreria();salvaCopia();return 1"); await dorme(4000); foto("selettore");
  sh("uiautomator dump /sdcard/u.xml"); const x = sh("cat /sdcard/u.xml"), m = /text="(?:SAVE|Save)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/.exec(x); if (!m) return "niente pulsante: " + x.slice(0, 600);
  sh(`input tap ${(+m[1] + +m[3]) / 2} ${(+m[2] + +m[4]) / 2}`); await dorme(3000);
  const t = await js("return toastEl.textContent"), f = sh("ls /sdcard/Download"); if (!/Copia salvata/.test(t) || !/Lettore copia .*json/.test(f)) return [t, f];
  return JSON.parse(sh("cat '/sdcard/Download/" + /Lettore copia .*json/.exec(f)[0] + "'")).tipo === "copia-lettore";
});
fs.writeFileSync("foto/logcat.txt", adb("logcat", "-d", "-t", "3000"));
console.log(/FATAL EXCEPTION[\s\S]{0,600}/.exec(fs.readFileSync("foto/logcat.txt", "utf8"))?.[0] || "nessuna chiusura imprevista");
console.log(ko ? "FALLITE " + ko : "tutto a posto"); process.exit(ko ? 1 : 0);
