// Trang Client: hai khung tệp, truyền tệp và sợi dây tiến độ. Bố cục và tên nút theo cửa sổ LabFTP Client bản Swing
let tt = trangThaiCu(), nhatKyTu = 0;
let dangGoi = 0;          // số thao tác đang chờ Server trả lời
let vuaBatDau = false;    // vừa gửi lệnh truyền; lần hỏi trạng thái kế tiếp mới thấy lượt truyền mới
let theoDoi = false;      // đang chờ một lượt truyền kết thúc
let baoCao = null;        // kết quả kiểm tra SHA-256 hoặc hủy, hiện thay cho lượt truyền
let dangRoi = false;      // đang ngắt kết nối
let danhThuc = () => {};  // cho vòng cập nhật đang nghỉ chạy tiếp ngay, để vừa bấm Tải lên là dây chạy
let vuaDen = null;        // tệp vừa truyền xong, chờ đường tiến độ chạy tới nơi rồi mới tóe sáng

// Hình vẽ của sợi dây
const KHE_DUT = 12;                      // nửa khoảng hở của dây đứt
let pHien = tt.p, khe = 0, rut = 0;      // tiến độ đang vẽ (chạy êm theo số thật); độ hở; phần dây đã rút 0..1
const chayDeu = new ChayDeu();
let dangRut = false, dangVa = false, dangVe = false, pha = 0;

/* ===== Hai bảng tệp ===== */
const HINH = { tm: 'M1.5 3.5h4.5l1.5 2h7v8h-13z', tep: 'M3.5 1.5h6l3 3v10h-9zM9.5 1.5v3h3', khoa: 'M3.5 7.5h9v6h-9zM5.5 7.5V5a2.5 2.5 0 0 1 5 0v2.5' };
function oTen(m) {
  const td = the('td', { title: m.name }), hinh = theSvg('svg', { class: 'i', viewBox: '0 0 16 16', 'aria-hidden': 'true' });
  hinh.append(theSvg('path', { d: m.directory ? HINH.tm : m.access ? HINH.khoa : HINH.tep }));
  td.append(hinh, m.name);
  if (m.access) td.append(the('span', { className: 'cua-ai', textContent: `của ${m.owner}, ${m.access === 'WAITING' ? 'chờ admin duyệt' : 'chưa có quyền tải'}` }));
  return td;
}
const oCo = m => the('td', { className: 'so', textContent: m.size });
const duoi = m => { const i = m.name.lastIndexOf('.'); return m.directory ? 'Thư mục' : i > 0 && i < m.name.length - 1 ? m.name.slice(i + 1).toUpperCase() : 'FILE'; };

const may = new Bang($('ds-may'), {
  o: m => [oTen(m), the('td', { textContent: duoi(m) }), oCo(m)],
  mo: m => m.directory && moMay(m.name), doi: () => veNut(), hang: (tr, m) => keoDuoc(tr, m, true), trong: 'Thư mục trống', nhieu: true,
});
const chu = new Bang($('ds-chu'), {
  o: m => [oTen(m), oCo(m), the('td', { className: 'ma', textContent: m.sha })],
  mo: m => m.directory && !tt.t?.running && moChu(m.name), doi: () => veNut(), hang: (tr, m) => keoDuoc(tr, m, false), nhieu: true,
});
const hangCua = (bang, ten) => bang.than.children[bang.muc.findIndex(m => m.name === ten)];

for (const [bang, khung, loc] of [[may, 'khung-may', 'loc-may'], [chu, 'khung-chu', 'loc-chu']]) {
  $(loc).oninput = e => { bang.loc = e.target.value; bang.ve(); };
  // Bấm tên cột để xếp. Thư mục luôn đứng trước tệp
  const cot = $$('th', $(khung)).filter(th => /^(Tên|Kích)/.test(th.textContent));
  const xep = (i, nguoc) => {
    bang.xep = (a, b) => b.directory - a.directory || (nguoc ? -1 : 1) * (i ? a.bytes - b.bytes : a.name.localeCompare(b.name, 'vi', { numeric: true }));
    cot.forEach((th, j) => { th.ariaSort = i === j ? (nguoc ? 'descending' : 'ascending') : 'none'; th.firstChild.textContent = th.dataset.ten + (i === j ? (nguoc ? ' ↓' : ' ↑') : ''); });
    bang.ve();
  };
  cot.forEach((th, i) => {
    th.dataset.ten = th.textContent;
    th.replaceChildren(the('button', { onclick: () => xep(i, th.ariaSort === 'ascending') }));
  });
  xep(0, false);
}

/** Kéo sang khung bên kia là truyền. Hàng đang kéo nằm trong nhóm đã chọn thì kéo cả nhóm. */
function keoDuoc(tr, m, tuMay) {
  tr.draggable = true;
  tr.ondragstart = e => {
    if (dangBan()) { e.preventDefault(); return; }
    const bang = tuMay ? may : chu;
    bang.ten = m.name;
    if (!bang.them.has(m.name)) bang.them = new Set([m.name]);
    bang.danhDau();
    e.dataTransfer.setData('text', m.name);
    setTimeout(() => $(tuMay ? 'khung-chu' : 'khung-may').classList.add('dich'));
  };
  tr.ondragend = () => $$('.may').forEach(k => k.classList.remove('dich'));
}
// Chặn cả việc thả tệp từ Windows vào trang, vì trình duyệt sẽ rời trang để mở tệp đó
document.ondragover = e => e.preventDefault();
document.ondrop = e => {
  e.preventDefault();
  const dich = e.target.closest?.('.may.dich');
  if (dich) dich.id === 'khung-chu' ? truyen(true, may.dsChon) : truyen(false, chu.dsChon);
};

function motTep(ds) { return ds.length === 1 && !ds[0].directory ? ds[0] : null; }
function taDaChon(ds) {
  if (!ds.length) return 'Chưa chọn. Giữ Ctrl để chọn nhiều mục';
  if (ds.length === 1) return ds[0].name + (ds[0].size ? ', ' + ds[0].size : '');
  const tm = ds.filter(m => m.directory).length, tep = ds.length - tm;
  return 'Đã chọn ' + [tm && tm + ' thư mục', tep && tep + ' tệp'].filter(Boolean).join(', ');
}
function dangBan() { return tt.t?.running || dangGoi > 0 || dangRut || dangRoi; }
function veNut() {
  const ban = dangBan(), t = tt.t;
  for (const id of ['lam-moi', 'tao-tm', 'len-chu']) $(id).disabled = ban;
  $('tai-len').disabled = ban || !may.dsChon.length;
  $('tai-xuong').disabled = ban || !chu.dsChon.length;
  $('xin-quyen').hidden = motTep(chu.dsChon)?.access !== 'LOCKED';
  $('xin-quyen').disabled = ban;
  for (const id of ['xoa', 'kiem-tra']) $(id).disabled = ban || !motTep(chu.dsChon);
  for (const [id, bang] of [['chon-may', may], ['chon-chu', chu]]) datChu($(id), taDaChon(bang.dsChon));
  const con = tt.dangDo && !dangRut && !dangRoi, dangO = document.activeElement.id;
  $('tam-dung').hidden = !con || !t.running;
  $('tiep-tuc').hidden = !con || t.running;
  $('huy').hidden = !con;
  // Nút đang có con trỏ bàn phím vừa ẩn đi thì chuyển sang nút thay chỗ nó
  const thay = { 'tam-dung': 'tiep-tuc', 'tiep-tuc': 'tam-dung' }[dangO];
  if (thay && $(dangO).hidden) $(thay).focus();
}

/** Đường dẫn bấm được từng nấc. Dài quá thì giữ nấc đầu và hai nấc cuối. */
function veVet(khung, dir, mo) {
  const cach = dir.includes('\\') ? '\\' : '/', nac = dir.split(cach).filter(Boolean), goc = cach === '/' ? '/' : nac.shift() + '\\';
  const muc = [[goc, goc], ...nac.map((ten, i) => [ten, goc + nac.slice(0, i + 1).join(cach)])];
  const hien = muc.length > 4 ? [muc[0], ['…', muc.at(-3)[1]], ...muc.slice(-2)] : muc;
  khung.title = dir;
  khung.replaceChildren(...hien.flatMap(([ten, toi], i) => {
    const e = i === hien.length - 1 ? the('b', { textContent: ten }) : the('button', { textContent: ten, title: toi, onclick: () => mo(toi) });
    return i > 1 || (i === 1 && goc !== '/') ? [the('i', { textContent: '›' }), e] : [e];
  }));
}

/* ===== Gọi Server ===== */
/** Chạy một thao tác: khóa nút trong lúc chờ, lỗi thì hiện ở dải báo. ten là hàng cần rung khi bị từ chối. */
async function lam(viec, ten) {
  $('bao').hidden = true;
  dangGoi++; veNut();
  try { return await viec(); } catch (e) { await xuLyLoi(e, ten); } finally { dangGoi--; veNut(); capNhat().catch(() => {}).then(() => danhThuc()); }
}
async function xuLyLoi(e, ten) {
  if ($('lam-viec').hidden || dangRoi) return;
  if (/^530\b/.test(e.message)) { await biMoiRa(e.message); return; }
  $('bao-chu').textContent = ten && /^550 Permission/.test(e.message) ? `${e.message}: ${ten} là tệp của tài khoản khác, ${tt.user} không xóa được.` : e.message;
  $('bao').hidden = false;
  nhay($('bao'), 'bao-ra');
  const hang = ten && hangCua(chu, ten);
  if (hang) nhay(hang, 'bi-chan');
}
$('bao-dong').onclick = () => { $('bao').hidden = true; };

const nhoThuMuc = () => 'thuMuc:' + tt.user; // nhớ thư mục đã chọn của từng tài khoản
async function docMay(go) { const kq = await goi('client/local', { go }); veVet($('vet-may'), kq.dir, moMay); may.dat(kq.items); localStorage[nhoThuMuc()] = kq.dir; may.dir = kq.dir; }
async function docChu(cd) { const kq = await goi('client/remote', { cd }); chu.trong = 'Thư mục trống. Chọn một tệp ở khung Máy cá nhân rồi bấm Tải lên.'; veVet($('vet-chu'), kq.dir, moChu); chu.dat(kq.items); }
const moMay = go => lam(() => docMay(go));
const moChu = cd => { if (!dangBan()) lam(() => docChu(cd)); };

/* ===== Đăng nhập, ngắt kết nối ===== */
const form = $('form-dang-nhap');
const DICH_530 = [[/wrong code/i, 'Mã chưa đúng, xem lại thư mới nhất.'], [/code expired/i, 'Mã đã hết hạn hoặc sai quá 5 lần. Bấm Gửi lại mã.'], [/session expired/i, 'Phiên đăng nhập đã hết, hãy đăng nhập lại.'], [/too many/i, 'Sai mật khẩu quá nhiều lần nên máy chủ tạm chặn. Chờ hết số giây trong ngoặc rồi thử lại.'], [/locked/i, 'Tài khoản đang bị khóa. Nhờ quản trị viên mở khóa ở trang Server.'], [/invalid|credential/i, 'Sai tên đăng nhập hoặc mật khẩu.']];
const dich530 = loi => { const c = DICH_530.find(([mau]) => mau.test(loi)); return /^530\b/.test(loi) && c ? `${c[1]} (${loi})` : loi; };
function baoDangNhap(loi, tuChoi) {
  $('loi-dang-nhap').replaceChildren(loi);
  $('loi-dang-nhap').hidden = !loi;
  form.classList.toggle('tu-choi', tuChoi);
  if (tuChoi) nhay(form, 'lac');
}
function hienDangNhap(loi = '', tuChoi = false) {
  $('lam-viec').hidden = $('viec-client').hidden = true;
  $('dang-nhap').hidden = false;
  hienMaOtp(false);
  document.title = 'LabFTP Client';
  tt.vaoRoi = false; rut = khe = 0; baoCao = null; theoDoi = false;
  form.password.value = '';
  form.password.focus();
  baoDangNhap(loi, tuChoi);
}
function hienLamViec() {
  $('dang-nhap').hidden = true;
  $('lam-viec').hidden = $('viec-client').hidden = false;
  document.title = tt.cl.title + ' - LabFTP Client';
  $('nhat-ky').textContent = ''; nhatKyTu = 0;
  $('bao').hidden = true;
  chu.trong = 'Chưa đọc được danh sách. Bấm Làm mới.'; // hiện tới khi đọc xong, hoặc khi Server đang tắt
  may.dat([]); chu.dat([]);
  baoCao = null; rut = 0; khe = dayHong() ? KHE_DUT : 0; pHien = tt.p; theoDoi = !!tt.t?.running;
  veDsTep();
  veTruyen();
}
const docHaiBen = thuMuc => lam(async () => { await docMay(thuMuc).catch(() => docMay()); if (!tt.t?.running) await docChu(); });

async function vaoLamViec() {
  await capNhat();
  await chuyenCanh(hienLamViec, 'di-phai');
  docHaiBen(localStorage[nhoThuMuc()]);
}

/* ----- Lớp thứ hai: mã 6 số gửi qua email ----- */
const formMa = $('form-ma');
let henGuiLai;
function hienMaOtp(co) {
  form.hidden = co; formMa.hidden = !co;
  formMa.reset(); baoMa('');
  clearInterval(henGuiLai);
  if (co) { form.password.value = ''; formMa.code.focus(); }
}
function baoMa(loi) { $('loi-ma').textContent = loi; $('loi-ma').hidden = !loi; formMa.classList.toggle('tu-choi', !!loi); if (loi) nhay(formMa, 'lac'); }
/** Chờ 30 giây mới cho gửi lại, vì thư thường tới chậm vài giây. */
function demGuiLai() {
  let con = 30;
  const ve = () => { $('gui-lai').disabled = con > 0; $('gui-lai').textContent = con > 0 ? `Gửi lại mã (${con})` : 'Gửi lại mã'; if (con-- <= 0) clearInterval(henGuiLai); };
  clearInterval(henGuiLai);
  henGuiLai = setInterval(ve, 1000);
  ve();
}
formMa.code.oninput = () => { formMa.code.value = formMa.code.value.replace(/\D/g, ''); if (formMa.code.value.length === 6 && !$('xac-nhan').disabled) formMa.requestSubmit(); };
formMa.onsubmit = async e => {
  e.preventDefault();
  const nut = $('xac-nhan');
  if (nut.disabled) return;
  nut.disabled = true; baoMa('');
  try { await goi('client/code', { code: formMa.code.value }); await vaoLamViec(); }
  catch (err) { baoMa(dich530(err.message)); formMa.code.select(); }
  nut.disabled = false;
};
$('gui-lai').onclick = async () => {
  $('gui-lai').disabled = true; baoMa('');
  try { await goi('client/code/send'); demGuiLai(); formMa.reset(); formMa.code.focus(); } catch (err) { baoMa(err.message); $('gui-lai').disabled = false; }
};
$('ma-lai').onclick = () => { goi('client/code/cancel').catch(() => {}); hienDangNhap(); };

form.onsubmit = async e => {
  e.preventDefault();
  const nut = $('ket-noi'), f = Object.fromEntries(new FormData(form));
  nut.disabled = true; nut.textContent = 'Đang kết nối...'; baoDangNhap('', false);
  try {
    const { codeEmail } = await goi('client/login', f);
    localStorage.dangNhap = JSON.stringify([f.host, f.port, f.username]);
    if (codeEmail) { $('ma-email').textContent = codeEmail; hienMaOtp(true); demGuiLai(); }
    else await vaoLamViec();
  } catch (err) {
    baoDangNhap(dich530(err.message), true);
    // Nối vào chính máy này mà Server chưa bật: chỉ luôn chỗ bật
    if (!tt.chay && ['127.0.0.1', 'localhost', ...tt.sv.ips].includes(f.host.trim()) && !/^530/.test(err.message)) {
      $('loi-dang-nhap').append(' ', the('a', { href: '/server', textContent: 'Mở trang Server để khởi động' }));
    }
  }
  nut.disabled = false; nut.textContent = 'Kết nối';
};
/** Rút phích khỏi máy chủ, cuộn dây về, rồi về trang đăng nhập. Lệnh thoát được gửi ngay, không đợi hiệu ứng. */
async function roiDi(mau, loi = '', tuChoi = false) {
  if (dangRoi) return;
  dangRoi = true; veNut();
  const thoat = goi('client/logout');
  if (!dayHong()) { const p = cuoiDay(); tia(p.x, p.y, mau, 14); await chayTu(560, k => { rut = Math.max(.001, k * k); veTruyen(); }); }
  try { await thoat; } catch (e) { loi ||= e.message; }
  await chuyenCanh(() => hienDangNhap(loi, tuChoi), 'di-trai');
  dangRoi = false;
  capNhat().catch(() => {});
}
const biMoiRa = loi => roiDi('do', dich530(loi), true);
$('ngat').onclick = async () => {
  const t = tt.t;
  if (t?.running && !await hoi({ tieuDe: 'Ngắt kết nối?', noiDung: `Đang truyền ${t.name} (${Math.floor(tt.p * 100)}%). Ngắt bây giờ thì dừng truyền, ${t.files ? 'các tệp đã truyền xong được giữ lại' : 'phần đã nhận được giữ lại để lần sau truyền tiếp'}.`, nut: [['Tiếp tục truyền', null], ['Ngắt kết nối', true, 'nut-xoa']] })) return;
  roiDi('vang');
};

/* ===== Nút bấm trong hai khung ===== */
$('lam-moi').onclick = () => lam(async () => { await docMay(); await docChu(); });
$('len-may').onclick = () => moMay('..');
$('len-chu').onclick = () => moChu('..');
$('chon-tm').onclick = async () => { const dir = await chonThuMuc(may.dir); if (dir) moMay(dir); };
$('tao-tm').onclick = async () => {
  const name = await hoi({ tieuDe: 'Nhập tên thư mục mới', nhap: true, nut: [['Hủy', null], ['Tạo thư mục', true, 'nut-chinh']] });
  if (name) lam(async () => { await goi('client/mkdir', { name }); await docChu(); });
};
$('xin-quyen').onclick = () => { const { name } = motTep(chu.dsChon); lam(async () => { await goi('client/ask', { name }); await docChu(); }); };
$('xoa').onclick = async () => {
  const { name } = motTep(chu.dsChon);
  if (await hoi({ tieuDe: 'Xóa tệp', noiDung: `Xác nhận xóa tệp ${name}?\nTệp bị xóa trên máy chủ và không lấy lại được.`, nut: [['Không xóa', null], ['Xóa', true, 'nut-xoa']] }))
    lam(async () => { await goi('client/delete', { name }); await docChu(); }, name);
};
$('kiem-tra').onclick = () => {
  const { name } = motTep(chu.dsChon), cho = baoCao = { t1: 'Kiểm tra ' + name, t2: 'Đang tính SHA-256 trên máy chủ...' };
  veTruyen();
  lam(async () => {
    let kq;
    try { kq = await goi('client/hash', { name }); } catch (e) { if (baoCao === cho) { baoCao = null; veTruyen(); } throw e; }
    if (baoCao !== cho) return;
    baoCao = { t1: 'Kiểm tra ' + name, lop: kq.level, pt: { ok: 'Khớp', error: 'Lệch', warn: '' }[kq.level], ma: kq.stored ? [kq.stored, kq.actual] : null,
      t2: { ok: 'Toàn vẹn dữ liệu: mã SHA-256 tính lại trùng với mã lúc tải lên.', error: 'Tệp trên máy chủ đã bị thay đổi sau khi tải lên.', warn: kq.text }[kq.level] };
    hienMa(kq.level === 'error', name);
  });
};
/** Hai mã hiện ra từng ký tự. Lệch thì dây chớp đỏ và hàng của tệp rung. */
function hienMa(lech, ten) {
  veTruyen();
  nhay($('hai-ma'), 'so-ma');
  if (!lech) return;
  nhay($('ban'), 'vua-lech');
  const hang = hangCua(chu, ten);
  if (hang) nhay(hang, 'bi-chan');
}

/* ===== Truyền tệp ===== */
/** Một tệp thì truyền như cũ. Nhiều mục hoặc có thư mục thì gửi cả danh sách, chương trình truyền song song. */
async function truyen(len, ds) {
  if (!ds.length || dangBan()) return;
  const { name } = ds[0], gui = motTep(ds) ? { name } : { names: ds.map(m => m.name) }, viec = len ? 'client/upload' : 'client/download';
  const bat = choice => lam(async () => {
    const kq = await goi(viec, { ...gui, choice });
    if (kq.ask) return kq;
    baoCao = null; pHien = 0; vuaBatDau = true;
    bay(ds.length > 1 ? ds.length + ' mục' : name, hangCua(len ? may : chu, name), $(len ? 'p1' : 'p2'), false);
  });
  const kq = await bat();
  if (!kq?.ask) return;
  const choice = await hoi(kq.overwrite
    ? { tieuDe: len ? 'Tệp đã có trên máy chủ' : 'Tệp đã có trên máy này', noiDung: kq.ask, nut: [['Hủy', null], ['Ghi đè', 'restart'], ['Giữ cả hai', 'keep', 'nut-chinh']] }
    : { tieuDe: 'Tiếp tục truyền tệp', noiDung: kq.ask, nut: [['Đóng', null], ...(kq.keep ? [['Giữ cả hai', 'keep']] : []), [kq.keep ? 'Ghi đè từ đầu' : 'Truyền lại từ đầu', 'restart'], ['Truyền tiếp', 'resume', 'nut-chinh']] });
  if (choice) bat(choice);
}
$('tai-len').onclick = () => truyen(true, may.dsChon);
$('tai-xuong').onclick = () => truyen(false, chu.dsChon);
for (const [id, viec] of [['tam-dung', 'pause'], ['tiep-tuc', 'resume'], ['huy', 'cancel']]) {
  $(id).onclick = () => { if (!dangGoi) lam(async () => { baoCao = null; await goi('client/' + viec); vuaBatDau = true; }); };
}

/** Lượt truyền vừa dừng lại, vì xong, tạm dừng, hủy hay lỗi. */
async function ketThuc() {
  const { t, kieu } = tt;
  if (kieu === 'loi' && /\b530\b/.test(t.text)) { await biMoiRa(t.text.slice(t.text.indexOf('530'))); return; }
  if (kieu === 'huy') await rutVe(t);
  if (kieu === 'lech') hienMa(true, t.name);
  if (kieu === 'xong') { vuaDen = t; if (giamChuyenDong.matches || pHien > .99) mungXong(); }
  if (kieu === 'dung' || tt.mat) return;
  await lam(async () => { await docMay(); await docChu(); });
  const hang = kieu === 'xong' && hangCua(t.upload ? chu : may, t.roots?.[0] ?? t.saved);
  if (hang) { hang.scrollIntoView({ block: 'nearest' }); nhay(hang, 'moi-den'); bay(t.name, $(t.upload ? 'p2' : 'p1'), hang, true); }
}
function mungXong() {
  const r = $(vuaDen.upload ? 'p2' : 'p1').getBoundingClientRect();
  tia(r.left + r.width / 2, r.top, 'ngoc', 18);
  vuaDen = null;
}

/* ----- Chữ ở bảng dưới ----- */
function conLai(t) {
  const s = Math.ceil((t.total - t.done) / t.speed);
  return s < 60 ? `${s} giây` : `${Math.floor(s / 60)} phút ${s % 60} giây`;
}
function noiDungTruyen() {
  const { t, kieu, mat } = tt;
  if (rut) return { t1: 'Đang ngắt kết nối', t2: 'Phích đã rời khỏi máy chủ' };
  if (baoCao) return baoCao;
  const t1 = t && (t.upload ? 'Tải lên ' : 'Tải xuống ') + (t.saved ?? t.name);
  if (dangRut) return { t1, t2: 'Đang hủy, thu hồi phần đã truyền', lop: 'error', pt: '%' };
  if (mat && !tt.dangDo) return { t1: 'Mất kết nối tới máy chủ', t2: 'Kiểm tra mạng và Server, rồi bấm Làm mới.', lop: 'error' };
  if (!t) return { t1: 'Chưa có phiên truyền tệp', t2: 'Chọn tệp hoặc thư mục rồi bấm Tải lên hoặc Tải xuống. Cũng có thể kéo sang khung bên kia.' };
  const [soByte = '', tocDo = '', rest = ''] = t.stats.split(' | '), daCo = pHien > 0 ? '%' : '';
  const dem = t.files && t.filesTotal ? `Xong ${t.filesDone}/${t.filesTotal} tệp, ` : '';
  const ma = t.text.match(/expected (\w+) got (\w+)/i);
  return { t1, ...{
    bam: { t2: mat ? 'Đang nối lại máy chủ...' : t.level === 'warn' || t.files ? t.text : t.upload ? 'Đang tính SHA-256 của tệp trước khi gửi' + (t.hashPercent >= 0 ? `: ${t.hashPercent}%` : '') : 'Đang yêu cầu tệp từ máy chủ', lop: t.level, pt: daCo },
    gui: { t2: `${dem}${soByte.replace(/ \(\d+%\)/, '')}, ${tocDo}${t.speed > 0 ? ', còn khoảng ' + conLai(t) : ''}${rest ? ', tiếp từ byte ' + rest.slice(5) : ''}`, pt: '%' },
    cho: { t2: 'Chưa có dữ liệu mới, đang chờ mạng...', lop: 'warn', pt: '%' },
    doi: { t2: dem + (dem ? 'đ' : 'Đ') + 'ã đủ byte, đang đối chiếu SHA-256', pt: '%' },
    dung: { t2: t.text, lop: 'warn', pt: '%' },
    dut: { t2: t.text, lop: 'error', pt: '%' },
    noi: { t2: 'Đã nối lại máy chủ. Bấm Tiếp tục để truyền tiếp từ chỗ dở.', lop: 'warn', pt: '%' },
    lech: { t2: t.upload ? t.text : 'Đã nhận đủ byte nhưng nội dung khác bản gốc nên tệp không được lưu. Bấm Tiếp tục để tải lại từ đầu.', lop: 'error', pt: 'Lệch', ma: ma && ma.slice(1) },
    // 550 Offset out of range: tệp gốc giờ ngắn hơn phần đã tải, phần dở đã bị xóa nên lần sau tải từ đầu
    loi: { t2: /offset out of range/i.test(t.text) ? 'Tệp trên máy chủ đã đổi, ngắn hơn phần đã tải. Bấm Tiếp tục để tải lại từ đầu. (550 Offset out of range)' : t.text, lop: 'error', pt: daCo },
    xong: { t2: t.text, lop: 'ok', pt: '%' },
    huy: { t2: t.text },
  }[kieu] };
}
function hangTep(f) {
  const li = the('li', { className: f.error ? 'error' : '', title: f.error }, the('span', { textContent: f.name }),
    ...(f.error ? [the('em', { textContent: f.error })] : [the('div', { className: 'vach' }, the('i')), the('b')]));
  li.dataset.khoa = f.name + f.error;
  return li;
}
/** Truyền nhiều tệp: từng tệp đang chạy có thanh tiến độ riêng, tệp lỗi có lý do. */
function veDsTep() {
  const ds = tt.dangDo && tt.t.files || [];
  $('ds-tep').hidden = !ds.length;
  const cu = new Map([...$('ds-tep').children].map(li => [li.dataset.khoa, li]));
  // Giữ lại hàng của tệp đang chạy để thanh tiến độ trượt tiếp, không vẽ lại từ đầu mỗi 0,3 giây
  const hang = ds.map(f => cu.get(f.name + f.error) ?? hangTep(f));
  if (hang.length !== cu.size || hang.some((li, i) => li !== $('ds-tep').children[i])) $('ds-tep').replaceChildren(...hang);
  ds.forEach((f, i) => {
    if (f.error) return;
    hang[i].querySelector('i').style.transform = `scaleX(${f.percent / 100})`;
    datChu(hang[i].querySelector('b'), f.percent + '%');
  });
}
let maDangHien = '';
function veTruyen() {
  const { t1, t2, lop = '', pt = '', ma } = noiDungTruyen(), kieu = baoCao || rut ? '' : tt.kieu;
  datChu($('t1'), t1);
  datChu($('t2'), t2);
  datLop($('t2'), lop);
  $('pt').hidden = !pt;
  datChu($('pt'), pt === '%' ? Math.floor(pHien * 100 + .001) + '%' : pt);
  datLop($('pt'), 'pt' + (pt === 'Lệch' ? ' error' : ''));
  $('hai-ma').hidden = !ma;
  if (ma && maDangHien !== ma.join()) {
    maDangHien = ma.join();
    ['ma-goc', 'ma-nay'].forEach((id, j) => {
      $(id).title = ma[j];
      $(id).replaceChildren(...[...ma[j].slice(0, 12)].map((c, i) => {
        const s = the('span', { textContent: c, className: ma[0][i] === ma[1][i] ? '' : 'khac' });
        s.style.setProperty('--i', i);
        return s;
      }));
    });
  }
  $('ban').classList.toggle('vang', ['dung', 'noi'].includes(kieu));
  $('ban').classList.toggle('do', dangRut || ['dut', 'lech', 'loi'].includes(kieu));
  $('ban').classList.toggle('cho-mang', kieu === 'cho');
  veDay(kieu);
  veNut();
}

/* ===== Sợi dây =====
 * Đường tiến độ là một bản sao của dây, chỉ hiện một đoạn dài bằng phần đã truyền (stroke-dasharray).
 * Tải lên thì sáng từ máy cá nhân, tải xuống thì sáng từ máy chủ.
 */
const HAT = 7;
$('hat').append(...Array.from({ length: HAT }, () => theSvg('circle', { r: 3 })));
const phongDien = taoTiaDien($('d'));

const dayHong = () => tt.mat;
/** Chỗ đứt là chỗ dữ liệu đang tới; không truyền gì thì ở giữa dây. */
function choDut() {
  const dai = $('vo').getTotalLength(), n = !tt.dangDo ? dai / 2 : dai * (tt.t.upload ? pHien : 1 - pHien);
  return { dai, x: Math.max(60, Math.min(dai - 60, n)), n };
}
const raMan = q => { const r = $('d').getBoundingClientRect(); return { x: r.left + q.x, y: r.top + q.y }; };
const cuoiDay = () => raMan($('vo').getPointAtLength($('vo').getTotalLength()));

function veDay(kieu) {
  const w = $('d').clientWidth;
  if (!w) return;
  const a = w < 700 ? 40 : 72, b = w - a, y = 44, r = 16, vo = $('vo'), chay = $('chay'), len = tt.t?.upload;
  const d = `M${a} 6V${y - r}Q${a} ${y} ${a + r} ${y}H${b - r}Q${b} ${y} ${b} ${y - r}V6`;
  for (const x of [vo, chay, $('quet')]) x.setAttribute('d', d);
  $('quet').style.display = ['bam', 'doi'].includes(kieu) && !khe && !dangRut ? 'block' : '';
  $('p1').setAttribute('x', a - 14); $('p2').setAttribute('x', b - 14);

  const dai = vo.getTotalLength(), n = dai * pHien, hien = pHien > 0 && !['', 'huy'].includes(dangRut ? 'rut' : kieu) && !(tt.mat && !tt.dangDo);
  chay.style.display = $('dau').style.display = hien ? '' : 'none';
  chay.style.strokeDasharray = `${n} ${dai + 20}`;
  chay.style.strokeDashoffset = len ? 0 : n - dai;
  const q = vo.getPointAtLength(len ? n : dai - n);
  $('dau').setAttribute('cx', q.x); $('dau').setAttribute('cy', q.y);

  vo.style.strokeDasharray = '';
  $('toe').setAttribute('d', '');
  $('p2').style.transform = '';
  if (khe) {
    const cho = choDut(), trai = cho.x - khe, phai = cho.x + khe, tai = i => vo.getPointAtLength(i);
    vo.style.strokeDasharray = `${trai} ${phai - trai} ${dai}`;
    chay.style.strokeDasharray = len ? `${Math.min(cho.n, trai)} ${dai + 20}` : `0 ${Math.max(cho.n, phai)} ${dai}`;
    chay.style.strokeDashoffset = 0;
    $('dau').style.display = 'none';
    $('toe').setAttribute('d', dauToe(tai(trai), tai(trai - 3), 8 * khe / KHE_DUT) + dauToe(tai(phai), tai(phai + 3), 8 * khe / KHE_DUT));
  }
  if (rut) {
    const con = dai * (1 - rut), p = vo.getPointAtLength(con), cuoi = vo.getPointAtLength(dai);
    vo.style.strokeDasharray = `${con} ${dai + 20}`;
    $('p2').style.transform = `translate(${p.x - cuoi.x}px, ${p.y - cuoi.y}px)`;
  }
  veHat(kieu, dai, n, len);
}
/** Các hạt sáng chạy dọc phần đã truyền, đứng yên khi tạm dừng. */
function veHat(kieu, dai, n, len) {
  const hien = ['gui', 'cho', 'dung', 'noi'].includes(kieu) && !khe && !dangRut && !giamChuyenDong.matches;
  $('hat').style.display = hien ? '' : 'none';
  if (!hien) return;
  datLop($('hat'), 'hat' + (kieu === 'gui' ? '' : ' dung'));
  [...$('hat').children].forEach((c, i) => {
    const k = (pha + i / HAT) % 1, q = $('vo').getPointAtLength(len ? k * n : dai - k * n);
    c.setAttribute('cx', q.x); c.setAttribute('cy', q.y);
    c.style.opacity = Math.min(1, k * 8, (1 - k) * 8);
  });
}
/** Vẽ lại mỗi khung hình khi đang truyền, để số liệu 0,3 giây mới có một lần vẫn chạy êm. */
function chayHinh() {
  if (giamChuyenDong.matches || document.hidden) { if (!dangRut) pHien = tt.p; veTruyen(); return; }
  if (dangVe) return;
  dangVe = true;
  let cu = 0;
  requestAnimationFrame(function nhip(luc) {
    const ms = Math.min(50, luc - (cu || luc)); cu = luc;
    if (!dangRut) pHien = chayDeu.buoc(pHien, ms);
    if (tt.kieu === 'gui') pha += ms / 1500;
    if (vuaDen && pHien === 1) mungXong();
    veTruyen();
    if (tt.t?.running || (!dangRut && pHien !== tt.p)) requestAnimationFrame(nhip); else dangVe = false;
  });
}
new ResizeObserver(() => veTruyen()).observe($('d'));

/* ----- Hiệu ứng: hủy, chập điện, nối lại, tệp bay ----- */
/** Hủy: đường truyền rút về nơi gửi, phần trăm đếm lùi, tệp bay về chỗ cũ. */
async function rutVe(t) {
  const p0 = pHien;
  if (!p0) return;
  dangRut = true;
  await chayTu(450 + 650 * p0, k => { pHien = p0 * (1 - emHaiDau(k)); veTruyen(); });
  dangRut = false; pHien = tt.p = 0;
  veTruyen();
  const phich = $(t.upload ? 'p1' : 'p2'), r = phich.getBoundingClientRect(), hang = hangCua(t.upload ? may : chu, t.roots?.[0] ?? t.name);
  tia(r.left + 14, r.top + 7, 'do', 10);
  if (hang) { hang.scrollIntoView({ block: 'nearest' }); bay(t.name, phich, hang, true); nhay(hang, 'tra-ve'); }
}
/** Mất kết nối: tia điện chạy quanh chỗ đứt rồi dây tách làm hai. */
async function chapDien() {
  pHien = tt.p; // để tia điện đúng chỗ dây sắp đứt
  if (giamChuyenDong.matches || document.hidden) { khe = KHE_DUT; veTruyen(); return; }
  const { dai, x } = choDut(), vo = $('vo'), p = raMan(vo.getPointAtLength(x));
  tia(p.x, p.y, 'vang', 14);
  setTimeout(() => tia(p.x, p.y, 'trang', 10), 170);
  nhay($('tt'), 'lac');
  setTimeout(async () => {
    if (!dayHong()) return;
    tia(p.x, p.y, 'vang', 12);
    await chayTu(260, k => { if (!dayHong()) return false; khe = KHE_DUT * emHaiDau(k); veTruyen(); });
  }, 400);
  await phongDien(() => Array.from({ length: 15 }, (_, i) => vo.getPointAtLength(Math.max(0, Math.min(dai, x - 126 + i * 18)))), 620);
}
async function noiLienDay() {
  if (!khe || dangVa) return;
  dangVa = true;
  const q = $('vo').getPointAtLength(choDut().x), p = raMan(q), k0 = khe;
  await chayTu(320, k => { khe = k0 * (1 - emHaiDau(k)); veTruyen(); });
  dangVa = false; khe = 0;
  veTruyen();
  tia(p.x, p.y, 'ngoc', 12);
  vongSang($('vong'), q.x, q.y, 40);
}
/** Nhãn tên tệp bay theo đường cong từ hàng tới cổng dây (nhoLai) hoặc từ cổng ra hàng (toRa). */
function bay(ten, tu, den, toRa) {
  if (giamChuyenDong.matches || document.hidden || !tu || !den) return;
  const e = the('div', { className: 'the-bay', textContent: ten });
  document.body.append(e);
  const giua = x => { const r = x.getBoundingClientRect(); return [r.left + Math.min(r.width, 400) / 2, r.top + r.height / 2]; };
  const [x, y] = giua(tu), [u, v] = giua(den), cao = Math.min(y, v) - 50, nua = e.offsetWidth / 2;
  const buoc = Array.from({ length: 15 }, (_, i) => {
    const q = i / 14, p = 1 - q, X = p * p * x + p * q * (x + u) + q * q * u, Y = p * p * y + 2 * p * q * cao + q * q * v;
    return { transform: `translate(${X - nua}px,${Y - 16}px) scale(${toRa ? .35 + .65 * q : 1 - .65 * q})`, opacity: Math.min(1, toRa ? .3 + q * 2 : p * 4) };
  });
  e.animate(buoc, { duration: 560, easing: 'cubic-bezier(.45,.05,.3,1)' }).onfinish = () => e.remove();
}

/* ===== Nhật ký lệnh FTP ===== */
/** Khi truyền song song, mỗi dòng có số của kết nối đứng trước, ví dụ [2] PASV. */
function dongNhatKy(dong) {
  const chieu = dong[0], lenh = dong.slice(2);
  return the('div', { className: 'dong' }, the('span', { className: chieu === '>' ? 'gui' : 'nhan', textContent: chieu }),
    the('span', { textContent: lenh, title: lenh }), the('span', { textContent: giaiThich(chieu, lenh.replace(/^\[\d\] /, '')) }));
}
function datGiaiThich() {
  $('khung-nk').classList.toggle('an-gt', !!localStorage.anGiaiThich);
  $('an-gt').textContent = localStorage.anGiaiThich ? 'Hiện giải thích' : 'Ẩn giải thích';
}
$('an-gt').onclick = () => { localStorage.anGiaiThich = localStorage.anGiaiThich ? '' : '1'; datGiaiThich(); };
datGiaiThich();

/* ===== Hỏi máy chủ web liên tục để lấy nhật ký và tiến độ ===== */
const capNhat = noiDuoi(async () => {
  const luotMoi = vuaBatDau, hongTruoc = dayHong(), daVao = tt.vaoRoi, moi = await hoiTrangThai(undefined, nhatKyTu);
  if (dangRoi) return;
  tt = moi;
  veDau(tt);
  if (!tt.vaoRoi) { if (daVao && !$('lam-viec').hidden) hienDangNhap('Phiên đã hết. Hãy đăng nhập lại.'); return; }
  if ($('lam-viec').hidden) return; // đang đăng nhập, hienLamViec sẽ lo
  if (luotMoi) vuaBatDau = false;
  if (luotMoi || tt.t?.running) theoDoi = true;
  nhatKyTu = ghiNhatKy($('nhat-ky'), nhatKyTu, tt.cl, dongNhatKy);

  if (dayHong() && (!hongTruoc || sessionStorage.vuaDut)) { khe = 0; chapDien(); }
  else if (!dayHong() && hongTruoc) { $('bao').hidden = true; noiLienDay(); if (!tt.dangDo) docHaiBen(); }
  delete sessionStorage.vuaDut;
  if (theoDoi && tt.t && !tt.t.running) { theoDoi = false; ketThuc(); }
  veDsTep();
  chayDeu.moi(pHien, tt.p);
  chayHinh();
});

/* ----- Mở trang ----- */
{
  const [host, port, username] = JSON.parse(localStorage.dangNhap ?? '[]');
  if (host) Object.entries({ host, port, username }).forEach(([o, v]) => { form[o].value = v; });
  else if (tt.sv.port) form.port.value = tt.sv.port;
}
veDau(tt);
// Vẽ ngay theo trạng thái lần trước để chuyển cảnh có hình, rồi mới hỏi lại
if (sessionStorage.vuaDut) tt.mat = false; // Server vừa bị tắt ở trang Server: để lần cập nhật đầu diễn cảnh mất kết nối
if (tt.vaoRoi) hienLamViec(); else hienDangNhap();
(async () => {
  let dau = true;
  while (true) {
    await capNhat().catch(e => { datChu($('t1'), 'Không liên lạc được với LabFTP'); datChu($('t2'), e.message); });
    if (dau && tt.vaoRoi) { if ($('lam-viec').hidden) hienLamViec(); docHaiBen(); }
    dau = false;
    await new Promise(xong => { danhThuc = xong; setTimeout(xong, tt.t?.running ? 300 : 1000); });
  }
})();
