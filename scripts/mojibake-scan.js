// Сканер «мусорных» (битых) комментариев: ищет файлы, в которых кириллица
// записана дважды-закодированной (utf8 -> latin1 -> utf8), т.е. выглядит как «кракозябры».
const fs = require('fs');
const path = require('path');

const SKIP = new Set(['node_modules', '.git', 'target', 'dist', '.idea', '.mvn']);
const MOJIBAKE = /[\u00C0-\u00D4][\u0080-\u00BF]/;

const files = [];
(function walk(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    if (SKIP.has(e.name)) continue;
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p);
    else files.push(p);
  }
})(process.argv[2] || '.');

let found = 0;
for (const p of files) {
  const buf = fs.readFileSync(p);
  if (buf.includes(0)) continue; // бинарники (картинки и т.п.)
  let text;
  try {
    text = buf.toString('utf8');
  } catch (e) {
    console.log('NOT-UTF8:', p);
    continue;
  }
  if (MOJIBAKE.test(text)) {
    const recovered = Buffer.from(text, 'latin1').toString('utf8');
    const recoverable = !recovered.includes('\uFFFD') && /[\u0410-\u044F]/.test(recovered);
    console.log('MOJIBAKE:', p, recoverable ? '(восстанавливается)' : '(не восстанавливается)');
    found++;
  }
}
console.log(found === 0 ? 'Чистых файлов проверено: ' + files.length + ', битых нет.' : 'Битых файлов: ' + found);
