// Writes the screenshots in the log as text.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const directory = path.resolve(process.argv[2]);
for (const name of fs.readdirSync(directory).filter(name => name.endsWith('.png'))) {
  const file = path.join(directory, name);
  const small = file.replace(/png$/, 'jpg');
  if (process.platform === 'win32') {
    execFileSync('powershell', ['-NoProfile', '-Command', `Add-Type -AssemblyName System.Drawing; $i=[System.Drawing.Image]::FromFile('${file}'); $b=New-Object System.Drawing.Bitmap $i,1200,([int](1200*$i.Height/$i.Width)); $b.Save('${small}',[System.Drawing.Imaging.ImageFormat]::Jpeg)`]);
  } else execFileSync('sips', ['-s', 'format', 'jpeg', '-Z', '1200', file, '--out', small]);
  console.log(`SHOT ${name.replace('.png', '')}`);
  console.log(fs.readFileSync(small).toString('base64').replace(/(.{4000})/g, '$1\n'));
  console.log('SHOT-END');
}
