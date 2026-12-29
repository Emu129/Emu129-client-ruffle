// Plays the gestures of the web chat in the installed game, with the real mouse and keyboard.
//   node gestures.mjs <ruffle> <client> <output> [window size]
import { spawn, execFileSync } from 'node:child_process';
import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';
import * as input_ from './input.mjs';

const [ruffle, client, output, size = '1700x700'] = process.argv.slice(2);
const API = 'http://127.0.0.1:8080';
// Without a graphics card, the game draws two or three frames per second.
const slowness = Number(process.env.SLOWNESS ?? 1);
const wait = ms => new Promise(ok => setTimeout(ok, ms < 200 ? ms : ms * slowness));
const root = path.resolve(output, '..');
fs.mkdirSync(output, { recursive: true });

// Between the game and the server: reads the protocol.
const messages = [];
function proxy(from, to) {
  net.createServer(socket => {
    const server = net.connect(to, '127.0.0.1');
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
proxy(450, 1450);
proxy(5555, 5556);
const until = async (pattern, since = 0, timeout = 60_000) => {
  for (const end = Date.now() + timeout; Date.now() < end; await wait(100)) {
    if (messages.slice(since).some(message => pattern.test(message))) return;
  }
  throw new Error(`No ${pattern}: ${messages.slice(-5).map(m => m.slice(0, 120)).join(' ¤ ')}`);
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
const log = fs.openSync(path.join(output, 'ruffle.log'), 'w');
const game = spawn(path.resolve(ruffle), [
  '--config', path.join(root, 'config'), '--save-directory', path.join(root, 'saves'), '--cache-directory', path.join(root, 'cache'),
  '--socket-allow=127.0.0.1:450', '--socket-allow=127.0.0.1:5555', '--tcp-connections', 'deny', '--filesystem-access-mode', 'allow',
  '--no-gui', '--quality', 'low', '--letterbox', 'on', '--width', String(width), '--height', String(height), '--spoof-url', 'http://127.0.0.1/client/loader.swf', '--frame-rate', '60',
  ...Object.entries(variables).map(([name, value]) => `-P${name}=${value}`), 'loader.swf',
], { cwd: path.resolve(client), stdio: ['ignore', log, log], env: { ...process.env, RUST_LOG: 'error' } });
game.on('exit', code => { console.log('game stopped', code); process.exit(1); });

const input = await input_.open(game.pid);
const click = async ([x, y], count = 1) => {
  await input.move(x, y);
  await wait(300);
  for (let i = 0; i < count; i++) { await input.click(); await wait(40); }
};
let shots = 0;
const shot = (name, isLast = false) => {
  // On Mac, each screenshot opens a question of the system, which takes the keyboard
  if (process.platform === 'darwin' && !isLast) return;
  const file = path.join(output, `${String(++shots).padStart(2, '0')}-${name}.png`);
  try {
    if (process.platform === 'win32') {
      execFileSync('powershell', ['-NoProfile', '-Command', `Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[System.Windows.Forms.SystemInformation]::VirtualScreen; $i=New-Object System.Drawing.Bitmap $b.Width,$b.Height; [System.Drawing.Graphics]::FromImage($i).CopyFromScreen($b.X,$b.Y,0,0,$i.Size); $i.Save('${file}')`]);
    } else if (process.platform === 'darwin') execFileSync('screencapture', ['-x', file]);
    else execFileSync('import', ['-window', 'root', file]);
  } catch (error) { console.log('no screenshot', error.message); }
};
// 742 x 556 scene in the middle of the window, as large as possible
const scene = ([x, y]) => {
  const scale = Math.min(width / 742, height / 556);
  return [Math.round((width - 742 * scale) / 2 + x * scale), Math.round((height - 556 * scale) / 2 + y * scale)];
};
const enter = async (pattern, choice, button) => {
  for (let i = 0; i < 5 && !messages.some(message => pattern.test(message)); i++) {
    await click(scene(choice));
    await input.state?.();
    await wait(700);
    await click(scene(button));
    await wait(3000);
  }
  await until(pattern, 0, 1000);
};
const step = async (name, action) => {
  try {
    await action();
    console.log('ok ', name);
  } catch (error) {
    console.log('FAILED', name, error.message);
    process.exitCode = 1;
  }
  shot(name.replaceAll(' ', '-'));
};
const said = async (text, action) => {
  const since = messages.length;
  await action();
  await until(new RegExp(`^cMK\\|\\d+\\|[^|]+\\|${text}(\\||$)`), since, 15_000);
};

// The window is wider than the game and the half chat: the free space is on the other side of the game
const S = height / 556, G = 742 * S;
const panel = Math.round((width - G) / 2);
const besideRight = ([x, y]) => [Math.round(width - panel - G + x * S), Math.round(y * S)];
const besideLeft = ([x, y]) => [Math.round(panel + x * S), Math.round(y * S)];
try {
  await until(/^AxK/, 0, 240_000);
  await wait(5000);
  await click(scene([5, 300]));
  await click(scene([698, 8])); await wait(3000);
  for (const place of [[422, 113], [432, 292], [386, 332]]) { await click(scene(place)); await wait(1500); }
  await wait(4000);
  shot('server-choice-chat-right');
  await click(besideRight([484, 461])); await wait(1500);
  await step('move the chat before the game', async () => { await click([width - 22, 20]); await wait(4000); });
  const enterLeft = async (pattern, choice, button) => {
    for (let i = 0; i < 5 && !messages.some(message => pattern.test(message)); i++) {
      await click(besideLeft(choice)); await wait(700); await click(besideLeft(button)); await wait(3000);
    }
    await until(pattern, 0, 1000);
  };
  await step('choose the server beside the chat', () => enterLeft(/^ALK/, [117, 270], [544, 436]));
  await wait(3000);
  shot('character-choice');
  await step('choose the character beside the chat', () => enterLeft(/^GDM\|/, [116, 300], [369, 442]));
  await wait(6000);
  await step('type in the chat', async () => {
    await click([panel - 150, height - 22]);
    await wait(800);
    await said('bonjour', async () => { await input.type('bonjour'); await input.key('Enter'); });
  });
} catch (error) {
  console.log('FAILED', error.message);
  shot('failure', true);
  process.exitCode = 1;
}
shot('end', true);
game.removeAllListeners('exit');
game.kill();
process.exit();
