// Починка битых (дважды закодированных) комментариев в .properties файлах.
// Применяется точечно: файл должен читаться как UTF-8 и «распаковываться» в кириллицу.
const fs = require('fs');

const MOJIBAKE = /[\u00C0-\u00D4][\u0080-\u00BF]/;

for (const p of process.argv.slice(2)) {
  const text = fs.readFileSync(p, 'utf8');
  if (!MOJIBAKE.test(text)) {
    console.log('SKIP (уже чистый):', p);
    continue;
  }
  const recovered = Buffer.from(text, 'latin1').toString('utf8');
  if (recovered.includes('\uFFFD') || !/[\u0410-\u044F]/.test(recovered)) {
    console.log('SKIP (не удалось восстановить однозначно):', p);
    continue;
  }
  fs.writeFileSync(p, recovered, 'utf8');
  console.log('FIXED:', p);
}
