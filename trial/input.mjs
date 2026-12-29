// The real mouse and keyboard of the system. Positions are those of the window of the game.
import { execFileSync, spawn } from 'node:child_process';
import fs from 'node:fs';

const wait = ms => new Promise(ok => setTimeout(ok, ms));

export async function open(pid) {
  if (process.platform === 'linux') return linux(pid);
  if (process.platform === 'win32') return windows(pid);
  return mac(pid);
}

async function linux(pid) {
  const run = (...args) => execFileSync('xdotool', args.map(String), { encoding: 'utf8' }).trim();
  let id;
  for (let i = 0; !id && i < 100; i++) {
    await wait(300);
    try { id = run('search', '--onlyvisible', '--pid', pid, '--name', '.').split('\n')[0]; } catch { /* not open yet */ }
  }
  run('windowfocus', id);
  const names = { Enter: 'Return', Up: 'Up', Shift: 'shift' };
  return {
    move: async (x, y) => run('mousemove', '--window', id, x, y),
    click: async () => { run('mousedown', 1); await wait(40); run('mouseup', 1); },
    type: async text => run('type', '--delay', 80, text),
    key: async name => run('key', names[name]),
    control: async key => run('key', 'ctrl+' + key),
    down: async name => run('keydown', names[name]),
    up: async name => run('keyup', names[name]),
    resize: async (width, height) => run('windowsize', id, width, height),
  };
}

async function windows(pid) {
  const helper = spawn('powershell', ['-NoProfile', '-Command', '-'], { stdio: ['pipe', 'pipe', 'inherit'] });
  const waiting = [];
  let rest = '';
  helper.stdout.on('data', data => {
    const lines = (rest + data).split(/\r?\n/);
    rest = lines.pop();
    for (const line of lines) {
      if (line.startsWith('DONE')) waiting.shift()?.();
      else console.log(line);
    }
  });
  const run = command => new Promise(ok => { waiting.push(ok); helper.stdin.write(command + "; Write-Output 'DONE'\n"); });
  const source = new URL('./input.cs', import.meta.url).pathname.slice(1);
  if (!fs.existsSync(source)) throw new Error(source);
  await run(`Add-Type -Path '${source}'; [void][U]::SetProcessDPIAware()`);
  await run(`while (-not [U]::Find('Ruffle - loader.swf')) { Start-Sleep -Milliseconds 300 }; [void][U]::SetForegroundWindow([U]::H)`);
  const codes = { Enter: 0x0D, Up: 0x26, Shift: 0x10, Control: 0x11, ' ': 0x20 };
  const code = key => codes[key] ?? key.toUpperCase().charCodeAt(0);
  const event = (key, up) => run(`[U]::Key(${code(key)}, $${up})`);
  const press = async key => { await event(key, false); await wait(40); await event(key, true); await wait(40); };
  return {
    move: (x, y) => run(`[U]::Move(${x}, ${y})`),
    click: async () => { await run('[U]::Button(2)'); await wait(40); await run('[U]::Button(4)'); },
    type: async text => { for (const key of text) await press(key); },
    key: press,
    control: async key => { await event('Control', false); await press(key); await event('Control', true); },
    down: key => event(key, false),
    up: key => event(key, true),
    state: () => run('[U]::State()'),
    resize: (width, height) => run(`[void][U]::SetWindowPos([U]::H, [IntPtr]::Zero, 0, 0, ${width}, ${height}, 2)`),
  };
}

async function mac(pid) {
  const program = process.env.INPUT_PROGRAM;
  const helper = spawn(program, [String(pid)], { stdio: ['pipe', 'pipe', 'inherit'] });
  const waiting = [];
  let rest = '';
  helper.stdout.on('data', data => {
    const lines = (rest + data).split('\n');
    rest = lines.pop();
    for (const line of lines) {
      if (line === 'DONE') waiting.shift()?.();
      else console.log(line);
    }
  });
  const run = command => new Promise(ok => { waiting.push(ok); helper.stdin.write(command + '\n'); });
  await run('window');
  const order = 'asdfhgzxcv bqweryt';
  const codes = { Enter: 36, Up: 126, Shift: 56, Control: 55, ' ': 49, o: 31, u: 32, i: 34, p: 35, l: 37, j: 38, k: 40, n: 45, m: 46 };
  const code = key => codes[key] ?? order.indexOf(key);
  const event = (key, direction) => run(`key ${code(key)} ${direction}`);
  const press = async key => { await event(key, 'down'); await wait(40); await event(key, 'up'); await wait(40); };
  return {
    move: (x, y) => run(`move ${x} ${y}`),
    click: async () => { await run('down'); await wait(40); await run('up'); },
    type: async text => { for (const key of text) await press(key); },
    key: press,
    control: async key => { await event('Control', 'down'); await press(key); await event('Control', 'up'); },
    down: key => event(key, 'down'),
    up: key => event(key, 'up'),
    resize: async (width, height) => {
      execFileSync('osascript', ['-e', `tell application "System Events" to set size of window 1 of (first process whose unix id is ${pid}) to {${width}, ${height}}`]);
    },
  };
}
