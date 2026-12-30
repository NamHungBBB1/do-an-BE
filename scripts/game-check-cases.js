// Sinh bộ ca kiểm nội dung cho ContentRulesGoldenTest: node scripts/game-check-cases.js <thư mục khuon-days-1>
// Mỗi dòng: { name, game, ops, issues }: lấy game trong games.json, áp các chỗ sửa `ops`, bộ kiểm phải ra đúng `issues`.
// Chỉ sinh lại khi cố ý đổi luật kiểm (check.js).
const fs = require('fs'), path = require('path'), zlib = require('zlib');
const dir = path.resolve(process.argv[2]), out = path.join(__dirname, '../src/test/resources/game');
const check = require(path.join(dir, 'check.js')), rules = require(path.join(dir, 'rules.json')), games = JSON.parse(fs.readFileSync(path.join(out, 'games.json')));
let seed = 3012; const rnd = n => (seed = (seed * 1103515245 + 12345) % 2147483648) % n;
const lines = [];
function run(name, game, ops) {
  const g = structuredClone(games[game]);
  for (const { path: p, value } of ops) { let x = g; for (const k of p.slice(0, -1)) x = x[k]; if (value === undefined) delete x[p.at(-1)]; else x[p.at(-1)] = structuredClone(value); }
  const issues = check(g, rules);
  lines.push(JSON.stringify({ name, game, ops, issues })); return issues;
}
// ---- các kiểu làm hỏng trong test.js
const find = (game, id) => { for (const [c, ch] of games[game].entries()) { const s = ch.scenes.findIndex(x => x.id === id); if (s >= 0) return [c, 'scenes', s]; } throw Error(id); };
const get = (game, p) => p.reduce((x, k) => x[k], games[game]);
const broken = (game, id, rest, change, want) => {
  const p = [...(id ? find(game, id) : [0]), ...rest], old = get(game, p.slice(0, -1))[p.at(-1)], value = typeof change === 'function' ? change(structuredClone(old)) : change;
  if (!run(want, game, [{ path: p, value }]).some(i => i.message.includes(want))) throw Error('không bắt được: ' + want);
};
for (const g of Object.keys(games)) run('nguyên bản', g, []);
const C = 'sample', K = 'store';
broken(C, 'D05_SAY', ['beats', 0, 'cases'], x => x.slice(0, -1), 'trường hợp còn lại');
broken(C, 'D04_TREAT', ['options'], x => x.slice(1), 'không có ở D04_TREAT'); broken(C, 'D04_TREAT', ['day'], 7, 'xảy ra sau');
broken(C, 'D06_BAG', ['options'], x => x.slice(0, 1), 'không bấm được'); broken(C, null, ['assets', 'CG_10'], undefined, 'CG_10');
broken(C, 'D04_HAT', ['options', 1, 'signal'], 'SHOWS', 'NOT_SHOWS'); broken(C, 'D07_CLAIM', ['options', 0, 'effects'], [], 'không cảnh nào đóng');
broken(C, 'D04_HAT', ['options', 0, 'price'], -4, 'số nguyên'); broken(C, 'D05_SAY', ['beats', 0, 'cases'], x => x.reverse(), 'đứng cuối'); broken(C, 'D04_HAT', ['id'], 'D04_TREAT', 'Trùng mã cảnh');
broken(K, 'D11_DEEP_SHOW', ['measure'], undefined, 'phải khai measure EXTRA'); broken(K, 'D07_ADD', ['options', 0, 'refutes'], true, 'chỉ dùng ở cảnh hỏi sâu');
broken(K, 'D07_ADD', ['options', 1, 'effects'], [{ pay: 6, short: 'UP_TO' }], 'phải ghi ở `price`'); broken(K, 'D07_ADD', ['options', 0, 'effects'], [{ open: { key: 'booth-share', amount: 5 } }], 'ghi `PAID`');
broken(K, null, ['scenes'], x => [...x, { id: 'N', day: 14, order: 9, period: 'NIGHT', title: 'n', beats: [], kind: 'RECALL', recall: { caption: 'x', ask: 'x' } }], 'ít nhất một cảnh có hình');
broken(K, 'D02_BET_1', ['measure'], undefined, 'chỉ ván đầu'); broken(K, 'D02_BET_2', ['series'], 'D02_BTE', 'chỉ ván đầu');
// ---- các luật còn lại mà sửa bừa khó chạm tới
const S = 'seed', leaf = (v, op = '==', value = 1) => ({ var: v, op, value });
for (const [v, want] of [['promise:x', 'Khoản treo chưa khai báo'], ['count:x', 'Bộ đếm chưa khai báo'], ['choice:x', 'không tồn tại'], ['la', 'Điều kiện sai'], ['paid', '`paid` chỉ dùng']]) broken(S, 'D01_GIFT', ['when'], { any: [leaf(v)] }, want);
broken(S, 'D01_GIFT', ['when'], leaf('coins', '>'), 'Điều kiện sai'); broken(S, 'D01_WORK', ['day'], 9, 'ngoài chương'); broken(S, 'D01_GIFT', ['order'], 1, 'cùng thứ tự');
broken(S, 'D01_GIFT', ['beats'], x => [...x, { cases: [] }], 'Nhịp trống'); broken(S, 'D01_GIFT', ['beats', 0, 'cases', 0, 'text'], ' ', 'Chưa có lời'); broken(S, 'D01_GIFT', ['options'], undefined, 'chưa có lựa chọn'); broken(S, 'D01_GIFT', ['options', 1, 'id'], 'TAKE', 'Trùng mã lựa chọn');
broken(S, 'D01_GIFT', ['options', 0, 'text'], ' ', 'chữ trên nút'); broken(S, 'D01_GIFT', ['measure', 'key'], 'LA', 'Thước đo lạ'); broken(S, 'D01_GIFT', ['options', 0, 'fact'], [{ if: leaf('coins'), text: 'a' }], 'Chưa đủ chữ');
broken(S, 'D01_GIFT', ['onEnter'], [{ pay: 2 }], 'tự trừ'); broken(S, 'D01_GIFT', ['onEnter'], [{ pay: 2, short: 'OWE', oweKey: 'minh-loan' }], 'bé nợ'); broken(S, 'D01_GIFT', ['onEnter'], [{ gain: 1.5 }], 'nguyên dương');
broken(S, 'D01_GIFT', ['onEnter'], [{ open: { key: 'x', amount: 2 } }], 'chưa khai báo: x'); broken(S, 'D01_GIFT', ['onEnter'], [{ settle: ['x'] }], 'chưa khai báo: x'); broken(S, 'D01_GIFT', ['options', 0, 'short'], 'OWE', 'bé nợ');
const pickScene = games[S].flatMap(c => c.scenes).find(s => s.pick), recallScene = games[S].flatMap(c => c.scenes).find(s => s.recall);
broken(S, pickScene.id, ['pick', 'trait'], 'SCAM', 'Nét lạ'); broken(S, pickScene.id, ['options', 0, 'reading'], '', 'câu đọc cho báo cáo'); broken(S, recallScene.id, ['recall', 'otherwise'], {}, 'nếu chọn khác');
broken(S, games[S].flatMap(c => c.scenes).find(s => s.pick?.fallback).id, ['pick', 'fallback'], false, 'cảnh dự phòng');
// ---- sửa bừa 1–3 chỗ, giữ nguyên kiểu dữ liệu (sai kiểu thì không lưu được nên không tới bộ kiểm)
function mutate(game) {
  let p = [rnd(games[game].length)], x = games[game][p[0]]; const stop = 2 + rnd(9);
  while (x && typeof x === 'object' && Object.keys(x).length && p.length < stop) { const ks = Object.keys(x), k = ks[rnd(ks.length)]; p.push(Array.isArray(x) ? +k : k); x = x[k]; }
  if (p.length < 3) return null;
  const parent = get(game, p.slice(0, -1)), key = p.at(-1);
  if (Array.isArray(parent)) { const a = structuredClone(parent), how = rnd(3); if (how === 0) a.splice(key, 1); else if (how === 1) a.reverse(); else a.push(structuredClone(a[key])); return { path: p.slice(0, -1), value: a }; }
  if (typeof x === 'number') return { path: p, value: [-1, 0, 1, 2.5, 5, 14][rnd(['day', 'order'].includes(key) ? 3 : 6)] };
  if (typeof x === 'string' && rnd(2)) return { path: p, value: ['', 'X', 'OWE', 'MOM', 'EXTRA', 'NOT_SHOWS'][rnd(6)] };
  if (typeof x === 'boolean') return { path: p, value: !x };
  return { path: p };
}
let kept = 0;
while (kept < 400) {
  const game = [S, S, C, K, 'edge'][rnd(5)], ops = Array.from({ length: 1 + rnd(3) }, () => mutate(game)).filter(Boolean), before = lines.length;
  if (!ops.length) continue;
  try { const s = JSON.stringify(run('bừa ' + kept, game, ops)); if (/undefined|NaN|null,"path":"id"/.test(s) || ops.some(o => ['id', 'day', 'order', 'days'].includes(o.path.at(-1)) && o.value === undefined)) lines.length = before; else kept++; } catch { lines.length = before; }
}
fs.writeFileSync(path.join(out, 'check-cases.jsonl.gz'), zlib.gzipSync(lines.join('\n'), { level: 9 }));
const kinds = new Set(lines.flatMap(l => JSON.parse(l).issues.map(i => i.level + ' ' + i.message.replace(/: .*|"[^"]*"|[A-Z0-9_-]{3,}/g, ''))));
console.log(lines.length, 'ca,', kinds.size, 'loại lỗi,', fs.statSync(path.join(out, 'check-cases.jsonl.gz')).size >> 10, 'KB');
if (process.argv[3]) console.log([...kinds].join('\n'));
