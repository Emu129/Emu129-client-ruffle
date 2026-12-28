// Plays the same scene in the installed game with the Flash chat, then with the web chat, and logs memory and frame times.
//   node measure.mjs <flash|web|setup> <ruffle> <client> <output> [seconds per phase] [window size]
import { spawn, execFileSync, execFile } from 'node:child_process';
import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';

const [chat, ruffle, client, output, seconds = '20', size = '1280x720'] = process.argv.slice(2);
const isWindows = process.platform === 'win32';
const API = 'http://127.0.0.1:8080';
const wait = ms => new Promise(ok => setTimeout(ok, ms));
const root = path.resolve(output, '..');
fs.mkdirSync(output, { recursive: true });

// Between the game and the server: reads the protocol and adds chat messages.
const messages = [];
let gameSocket;
function proxy(from, to, isGame) {
  net.createServer(socket => {
    const server = net.connect(to, '127.0.0.1');
    if (isGame) gameSocket = socket;
    socket.setNoDelay(true);
    let rest = '';
    socket.on('data', data => server.write(data));
    server.on('data', data => {
      const parts = (rest + data.toString('utf8')).split('\0');
      rest = parts.pop();
      for (const part of parts) {
        const message = part.replace(/^(\s*AYK127\.0\.0\.1:)5556/, '$15555');
        messages.push(message.trim());
        socket.write(message + '\0');
      }
    });
    for (const [a, b] of [[socket, server], [server, socket]]) {
      a.on('error', () => {});
      a.on('close', () => b.destroy());
    }
  }).listen(from, '127.0.0.1');
}
proxy(450, 1450, false);
proxy(5555, 5556, true);
const until = async (pattern, since = 0, timeout = 60_000) => {
  for (const end = Date.now() + timeout; Date.now() < end; await wait(100)) {
    if (messages.slice(since).some(message => pattern.test(message))) return;
  }
  throw new Error(`No ${pattern}: ${messages.slice(-5).map(m => m.slice(0, 80)).join(' ¤ ')}`);
};

const post = async (url, options) => {
  const response = await fetch(API + '/api' + url, { method: 'POST', ...options });
  if (!response.ok) throw new Error(`${url} ${response.status}`);
  return response;
};
const session = await post('/session', { headers: { 'Content-Type': 'application/json' }, body: '{"username":"admin","password":"admin"}' });
const cookie = session.headers.getSetCookie().map(value => value.split(';')[0]).join('; ');
const { username, token } = await (await post('/session/play-token', { headers: { Cookie: cookie } })).json();

const [width, height] = size.split('x').map(Number);
const variables = { allowResize: 'true', framerate60: 'true', htmlLogin: username, htmlPassword: token, htmlConfiguration: 'Perso', htmlServer: 'Local' };
if (chat === 'web') variables.webChat = 'true';
const log = fs.openSync(path.join(output, 'ruffle.log'), 'w');
const game = spawn(path.resolve(ruffle), [
  '--config', path.join(root, 'config'), '--save-directory', path.join(root, 'saves'), '--cache-directory', path.join(root, 'cache'),
  '--socket-allow=127.0.0.1:450', '--socket-allow=127.0.0.1:5555', '--tcp-connections', 'deny', '--filesystem-access-mode', 'allow',
  '--no-gui', '--letterbox', 'on', '--width', String(width), '--height', String(height), '--spoof-url', 'http://127.0.0.1/client/loader.swf', '--frame-rate', '60',
  ...Object.entries(variables).map(([name, value]) => `-P${name}=${value}`), 'loader.swf',
], { cwd: path.resolve(client), stdio: ['ignore', log, log],
  env: { ...process.env, RUST_LOG: 'error,ruffle_desktop=info', EMU_DRIVE_PORT: '9100', EMU_FRAME_LOG: path.join(output, 'frames.csv'),
    WEBVIEW2_USER_DATA_FOLDER: path.join(root, 'webview') } });
let isRunning = true;
game.on('exit', code => { isRunning = false; console.log('game stopped', code); });
let drive;
for (let i = 0; ; i++) {
  drive = net.connect(9100, '127.0.0.1');
  if (await new Promise(ok => { drive.on('connect', () => ok(true)); drive.on('error', () => ok(false)); })) break;
  if (i > 150 || !isRunning) throw new Error('The game never opened');
  await wait(200);
}
drive.setNoDelay(true);
const tell = command => drive.write(command + '\n');
const click = async ([x, y], count = 1) => {
  tell(`move ${x} ${y}`);
  await wait(300);
  for (let i = 0; i < count; i++) {
    tell(`down ${x} ${y}`);
    await wait(40);
    tell(`up ${x} ${y}`);
    await wait(40);
  }
};
let shots = 0;
const shot = name => {
  const file = path.join(output, `${++shots}-${name}.png`);
  try {
    if (isWindows) {
      execFileSync('powershell', ['-NoProfile', '-Command', `Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[System.Windows.Forms.SystemInformation]::VirtualScreen; $i=New-Object System.Drawing.Bitmap $b.Width,$b.Height; [System.Drawing.Graphics]::FromImage($i).CopyFromScreen($b.X,$b.Y,0,0,$i.Size); $i.Save('${file}')`]);
    } else execFileSync('import', ['-window', 'root', file]);
  } catch (error) { console.log('no screenshot', error.message); }
};

// The game and the processes of its web view.
function processes() {
  if (!isWindows) {
    const lines = execFileSync('ps', ['-eo', 'pid,ppid,comm'], { encoding: 'utf8' }).split('\n').slice(1).map(line => line.trim().split(/\s+/));
    const pids = new Set([String(game.pid)]);
    for (let size = 0; size !== pids.size;) {
      size = pids.size;
      for (const [pid, parent] of lines) if (pids.has(parent)) pids.add(pid);
    }
    return lines.filter(([pid]) => pids.has(pid)).map(([pid, , name]) => {
      const rollup = fs.readFileSync(`/proc/${pid}/smaps_rollup`, 'utf8');
      const stat = fs.readFileSync(`/proc/${pid}/stat`, 'utf8').split(') ')[1].split(' ');
      return { name, memory: Number(/^Pss:\s+(\d+)/m.exec(rollup)[1]) / 1024, cpu: (Number(stat[11]) + Number(stat[12])) / 100 };
    });
  }
  const script = `$all=Get-CimInstance Win32_Process | Select ProcessId,ParentProcessId,Name; $ids=@(${game.pid}); do { $n=$ids.Count; $ids=@($ids + ($all | ? { $ids -contains $_.ParentProcessId } | % { $_.ProcessId }) | Select -Unique) } while ($ids.Count -ne $n);`
    + ` $perf=Get-CimInstance Win32_PerfFormattedData_PerfProc_Process | ? { $ids -contains $_.IDProcess }; @($perf | % { $p=Get-Process -Id $_.IDProcess; [pscustomobject]@{name=$p.Name; memory=$_.WorkingSetPrivate/1MB; commit=$_.PrivateBytes/1MB; cpu=$p.CPU} }) | ConvertTo-Json -Compress`;
  const found = JSON.parse(execFileSync('powershell', ['-NoProfile', '-Command', script], { encoding: 'utf8' }));
  return Array.isArray(found) ? found : [found];
}

const frames = () => fs.readFileSync(path.join(output, 'frames.csv'), 'utf8').split('\n').slice(0, -1).map(line => line.split(','));
const quantile = (values, ratio) => values.length ? values.sort((a, b) => a - b)[Math.min(values.length - 1, Math.floor(values.length * ratio))] : 0;
const round = value => Math.round(value * 100) / 100;
const results = {};
let marks = 0;
async function phase(name, action) {
  const before = processes();
  tell('mark');
  const start = Date.now();
  await action();
  await wait(Math.max(0, Number(seconds) * 1000 - (Date.now() - start)));
  tell('mark');
  const elapsed = (Date.now() - start) / 1000;
  const after = processes();
  await wait(500);
  const all = frames();
  const at = all.filter(([, kind]) => kind === 'mark').map(([time]) => Number(time));
  const [from, to] = at.slice(marks, marks + 2);
  marks += 2;
  const inside = all.filter(([time]) => Number(time) >= from && Number(time) < to);
  const of = kind => inside.filter(([, other]) => other === kind).map(([time, , duration]) => [Number(time), Number(duration)]);
  const stats = kind => { const values = of(kind).map(([, duration]) => duration); return { perSecond: round(values.length / elapsed), mean: round(values.reduce((a, b) => a + b, 0) / (values.length || 1)), p95: round(quantile(values, 0.95)), max: round(quantile(values, 1)) }; };
  const presents = of('present').map(([time]) => time);
  const gaps = presents.slice(1).map((time, i) => time - presents[i]);
  const cpu = list => list.reduce((sum, process) => sum + (process.cpu ?? 0), 0);
  results[name] = {
    tick: stats('tick'), render: stats('render'), present: stats('present'),
    gap: { mean: round(gaps.reduce((a, b) => a + b, 0) / (gaps.length || 1)), p95: round(quantile(gaps, 0.95)), max: round(quantile(gaps, 1)) },
    busyMsPerSecond: round(['tick', 'render', 'present'].flatMap(of).reduce((sum, [, duration]) => sum + duration, 0) / elapsed),
    cpuPercent: round((cpu(after) - cpu(before)) / elapsed * 100),
    memory: round(after.reduce((sum, process) => sum + process.memory, 0)),
    commit: round(after.reduce((sum, process) => sum + (process.commit ?? 0), 0)),
    processes: after.map(process => `${process.name}:${Math.round(process.memory)}`).join(' '),
  };
  console.log(chat, name, JSON.stringify(results[name]));
  shot(name);
}
const flood = async perSecond => {
  const count = Number(seconds) * perSecond;
  for (let i = 0; i < count; i++) {
    const symbol = ['', '%', '?', ':'][i % 4];
    gameSocket.write(`cMK${symbol}|${100 + i % 7}|Joueur${i % 7}|Message ${i} : je vends une panoplie du bouftou et je cherche un groupe pour le donjon|\0`);
    await wait(1000 / perSecond);
  }
};

try {
  await until(/^AxK/);
  await wait(4000);
  shot('servers');
  for (let i = 0; !messages.some(message => /^ALK/.test(message)) && i < 5; i++) { await click(scene([117, 270]), 2); await wait(3000); }
  await until(/^ALK/);
  await wait(2500);
  shot('characters');
  for (let i = 0; !messages.some(message => /^GDM\|/.test(message)) && i < 5; i++) { await click(scene([116, 300]), 2); await wait(3000); }
  await until(/^GDM\|/);
  await wait(5000);
  shot('in-game');
  if (chat === 'setup') {
    for (const place of [[1064, 10], [707, 83], [720, 315], [660, 366]]) { await click(place); await wait(1500); shot('options'); }
    await wait(3000);
  } else {
    await phase('idle', async () => {});
    await phase('chat 1 per second', () => flood(1));
    await phase('chat 10 per second', () => flood(10));
    await phase('idle after', async () => {});
    await phase('walk with chat 1 per second', () => Promise.all([flood(1), (async () => {
      for (let i = 0; i < Number(seconds) / 3; i++) { await click(i % 2 ? [560, 260] : [330, 340]); await wait(2600); }
    })()]));
    fs.writeFileSync(path.join(output, 'results.json'), JSON.stringify(results, null, 1));
  }
} catch (error) {
  console.log('FAILED', error.message);
  shot('failure');
  process.exitCode = 1;
}
tell('exit');
for (let i = 0; isRunning && i < 50; i++) await wait(100);
game.kill();
process.exit();

// 742 x 556 scene in the middle of the window, as large as possible
function scene([x, y]) {
  const scale = Math.min(width / 742, height / 556);
  return [Math.round((width - 742 * scale) / 2 + x * scale), Math.round((height - 556 * scale) / 2 + y * scale)];
}
