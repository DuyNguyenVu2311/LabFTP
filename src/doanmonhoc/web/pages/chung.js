// Phần dùng chung của ba trang. Tệp này nạp trong <head>, nên các hàm chỉ đụng tới thẻ HTML khi được gọi.
const $ = id => document.getElementById(id);
const $$ = (chon, trong = document) => [...trong.querySelectorAll(chon)];
const giamChuyenDong = matchMedia('(prefers-reduced-motion: reduce)');
if (localStorage.nen === 'sang') document.documentElement.classList.add('sang');

// Mỗi tab trình duyệt có một mã riêng, nên mở hai tab là hai phiên đăng nhập khác nhau
const TAB = sessionStorage.labftp ||= crypto.randomUUID();

async function goi(viec, duLieu = {}) {
  let res;
  try {
    res = await fetch('/api/' + viec, { method: 'POST', headers: { 'X-LabFTP': TAB }, body: JSON.stringify(duLieu) });
  } catch {
    throw new Error('Chương trình LabFTP trên máy này đã tắt. Mở lại chương trình rồi tải lại trang.');
  }
  const kq = await res.json();
  if (!res.ok) throw new Error(kq.error);
  return kq;
}

/** Các lần gọi nối đuôi nhau: hai lần cập nhật chồng lên nhau sẽ ghi lặp nhật ký hoặc vẽ lại trạng thái cũ. */
function noiDuoi(viec) {
  let truoc = Promise.resolve();
  return () => truoc = truoc.catch(() => {}).then(viec);
}

/** Tạo thẻ HTML; chữ luôn đi qua textContent nên tên tệp chứa ký tự lạ cũng không thành mã HTML. */
function the(ten, thuoc = {}, ...con) {
  const e = Object.assign(document.createElement(ten), thuoc);
  e.append(...con);
  return e;
}

/** Hộp thoại chung. Trả về giá trị của nút đã bấm (hoặc chữ đã nhập), null nếu nhấn Esc. */
function hoi({ tieuDe, noiDung = '', nut, nhap = false, giaTri = '' }) {
  return new Promise(xong => {
    const o = nhap ? the('input', { className: 'o', ariaLabel: tieuDe, value: giaTri, spellcheck: false }) : '';
    const hop = the('dialog', {}, the('h2', { textContent: tieuDe }), the('p', { textContent: noiDung, hidden: !noiDung }), o,
      the('div', { className: 'hop-nut' }, ...nut.map(([chu, tra, lop = '']) =>
        the('button', { textContent: chu, className: 'nut ' + lop, onclick: () => dong(nhap && tra ? o.value.trim() : tra) }))));
    const dong = v => { hop.close(); hop.remove(); xong(v); };
    hop.oncancel = e => { e.preventDefault(); dong(null); };
    if (nhap) o.onkeydown = e => { if (e.key === 'Enter') dong(o.value.trim()); };
    document.body.append(hop);
    hop.showModal();
  });
}
const baoLoi = loi => hoi({ tieuDe: 'Thông báo lỗi', noiDung: loi.message ?? loi, nut: [['Đóng', null, 'nut-chinh']] });

/** Chọn thư mục trên máy đang chạy LabFTP. Trả về đường dẫn, null nếu không chọn. */
function chonThuMuc(batDau) {
  return new Promise(xong => {
    let hienTai = null;
    const o = the('input', { className: 'o', ariaLabel: 'Đường dẫn thư mục', spellcheck: false });
    const noi = the('div', { className: 'noi-hay-dung' }), ds = the('ul', { className: 'ds-thu-muc' }), loi = the('p', { className: 'bao-loi' });
    const len = the('button', { textContent: 'Lên', className: 'nut' });
    const hop = the('dialog', {}, the('h2', { textContent: 'Chọn thư mục' }), noi, o, ds, loi, the('div', { className: 'hop-nut' }, len,
      the('button', { textContent: 'Hủy', className: 'nut', onclick: () => dong(null) }),
      the('button', { textContent: 'Chọn thư mục này', className: 'nut nut-chinh', onclick: async () => { if (o.value === hienTai || await mo(o.value)) dong(hienTai); } })));
    const dong = v => { hop.close(); hop.remove(); xong(v); };
    const mo = async dir => {
      try {
        const kq = await goi('folders', { dir });
        loi.textContent = '';
        o.value = hienTai = kq.dir;
        len.disabled = !kq.parent;
        len.onclick = () => mo(kq.parent);
        noi.replaceChildren(...kq.places.map(p => the('button', { textContent: p.name, className: 'nut', onclick: () => mo(p.dir) })));
        const cach = kq.dir.includes('\\') ? '\\' : '/';
        ds.replaceChildren(...kq.folders.map(t => the('li', {}, the('button', { textContent: t, onclick: () => mo(kq.dir + (kq.dir.endsWith(cach) ? '' : cach) + t) }))));
        return true;
      } catch (e) { loi.textContent = e.message; return false; }
    };
    o.onkeydown = e => { if (e.key === 'Enter') mo(o.value); };
    hop.oncancel = e => { e.preventDefault(); dong(null); };
    document.body.append(hop);
    hop.showModal();
    mo(batDau).then(ok => ok || mo(''));
  });
}

/** Bảng chọn từng hàng: bấm để chọn, nhấp đúp hoặc Enter để mở, mũi tên lên xuống để di chuyển.
 *  Bảng có nhieu: true thì chọn nhiều hàng như Windows: giữ Ctrl, giữ Shift, hoặc Ctrl+A. */
class Bang {
  constructor(than, { o, mo = () => {}, doi = () => {}, hang = () => {}, trong = '', khoa = x => x.name, tim = khoa, nhieu = false }) {
    Object.assign(this, { than, o, mo, doi, hang, trong, khoa, tim, nhieu, goc: [], muc: [], ten: null, them: new Set(), moc: 0, loc: '', xep: null });
    if (nhieu) than.parentElement.ariaMultiSelectable = true;
    than.onclick = e => { const i = this.viTri(e.target); if (i >= 0) this.chonHang(i, e); };
    than.ondblclick = e => { const i = this.viTri(e.target); if (i >= 0) this.mo(this.muc[i]); };
    than.onkeydown = e => {
      const i = this.viTri(e.target), buoc = { ArrowDown: 1, ArrowUp: -1 }[e.key];
      if (i < 0) return;
      if (buoc) this.chonHang(Math.max(0, Math.min(this.muc.length - 1, i + buoc)), { shiftKey: e.shiftKey });
      else if (e.key === ' ') this.chonHang(i, e);
      else if (this.nhieu && e.ctrlKey && e.key.toLowerCase() === 'a') { this.them = new Set(this.muc.map(this.khoa)); this.danhDau(); }
      else if (e.key === 'Enter') this.mo(this.muc[i]);
      else return;
      e.preventDefault();
    };
  }
  viTri(e) { return this.muc.length ? [...this.than.children].indexOf(e.closest('tr')) : -1; }
  get chon() { return this.muc.find(m => this.khoa(m) === this.ten && this.them.has(this.ten)); }
  /** Mọi hàng đang chọn, theo thứ tự trên bảng. */
  get dsChon() { return this.muc.filter(m => this.them.has(this.khoa(m))); }
  dat(muc) { this.goc = muc; this.ve(); }
  /** Vẽ lại theo chữ đang lọc và cột đang xếp. Tệp bị lọc mất thì bỏ chọn, tránh xóa nhầm tệp không nhìn thấy. */
  ve() {
    const muc = this.muc = this.goc.filter(m => this.tim(m).toLowerCase().includes(this.loc.toLowerCase()));
    if (this.xep) muc.sort(this.xep);
    this.them = new Set(this.dsChon.map(this.khoa));
    if (!this.chon) this.ten = null;
    this.moc = 0;
    const soCot = this.than.parentElement.tHead.rows[0].cells.length;
    this.than.replaceChildren(...(muc.length ? muc.map(m => { const tr = the('tr', {}, ...this.o(m)); this.hang(tr, m); return tr; }) : [the('tr', {}, the('td', { className: 'trong', colSpan: soCot, textContent: this.goc.length ? 'Không có tên nào khớp.' : this.trong }))]));
    this.danhDau();
  }
  chonHang(i, phim = {}) {
    const k = this.ten = this.khoa(this.muc[i]);
    if (this.nhieu && phim.shiftKey) this.them = new Set(this.muc.slice(Math.min(i, this.moc), Math.max(i, this.moc) + 1).map(this.khoa));
    else {
      if (this.nhieu && phim.ctrlKey) this.them.has(k) ? this.them.delete(k) : this.them.add(k);
      else this.them = new Set([k]);
      this.moc = i;
    }
    this.danhDau();
    this.than.children[i].focus();
  }
  danhDau() {
    if (this.muc.length) [...this.than.children].forEach((tr, i) => {
      tr.ariaSelected = this.them.has(this.khoa(this.muc[i]));
      tr.tabIndex = this.khoa(this.muc[i]) === this.ten || (this.ten === null && i === 0) ? 0 : -1;
    });
    this.doi();
  }
}

/** Thêm các dòng nhật ký mới và cuộn xuống cuối. Trả về số dòng đã có, để lần sau chỉ xin dòng mới. */
function ghiNhatKy(khung, daCo, { log: dong, logNext }, taoDong) {
  if (logNext < daCo) { khung.textContent = ''; return 0; } // chương trình vừa được mở lại
  if (!dong.length) return daCo;
  khung.append(...dong.map(taoDong));
  while (khung.children.length > 500) khung.firstChild.remove();
  khung.scrollTop = khung.scrollHeight;
  return logNext;
}

/* ----- Trạng thái chung: Server trên máy này và phiên Client của tab này ----- */
const KHONG_LAY_NHAT_KY = 1e12;
async function hoiTrangThai(nkServer = KHONG_LAY_NHAT_KY, nkClient = KHONG_LAY_NHAT_KY) {
  const [sv, cl] = await Promise.all([goi('server/state', { logFrom: nkServer }), goi('client/state', { logFrom: nkClient })]);
  const cu = trangThaiCu(), moi = gopTrangThai(sv, cl);
  sessionStorage.trangThai = JSON.stringify([{ ...sv, log: [] }, { ...cl, log: [] }]);
  // Server trên máy này vừa được bật lại: Client gửi một lệnh để nối lại thật, không đợi người dùng bấm Làm mới
  if (!cu.chay && moi.chay && moi.cungMay && moi.vaoRoi && !moi.t?.running) goi('client/remote').catch(() => {});
  return moi;
}
/** Trạng thái lần trước của tab này, để trang mới mở vẽ được ngay trong lúc chờ câu trả lời đầu tiên. */
function trangThaiCu() {
  return gopTrangThai(...JSON.parse(sessionStorage.trangThai ?? '[{"running":false,"ips":[],"sessions":[]},{"loggedIn":false}]'));
}
function gopTrangThai(sv, cl) {
  const [, user = '', host = '', port = ''] = (cl.title ?? '').match(/^(.*) @ (.*):(\d+)$/) ?? [];
  // ips còn trống là Server chưa bật lần nào ở trang này, khi đó 127.0.0.1 có thể là Server của bản Swing
  const cungMay = sv.ips.length > 0 && port === sv.port && ['127.0.0.1', 'localhost', ...sv.ips].includes(host);
  const mat = cl.loggedIn && (cl.lost || (cungMay && !sv.running)), t = cl.transfer, kieu = kieuTruyen(t, mat);
  // Tải lại từ đầu sau khi lệch mã: trong lúc chờ, số byte còn là của lần trước
  const p = !t || kieu === 'huy' || (kieu === 'bam' && t.done >= t.total) ? 0 : kieu === 'xong' ? 1 : t.total ? t.done / t.total : t.percent / 100;
  return { sv, cl, chay: sv.running, vaoRoi: cl.loggedIn, user, host, port, cungMay, mat, t, kieu, p,
    dangDo: !!t && (t.running || t.canResume) };
}
const CHO_MANG_MS = 3000;
/**
 * Lượt truyền đang ở bước nào:
 * bam (đang tính SHA-256), gui (đang gửi), cho (lâu không có byte nào đi), doi (đủ byte, đang đối chiếu SHA-256),
 * dung (tạm dừng), dut (mất kết nối), noi (đã nối lại, chờ bấm Tiếp tục), lech (SHA-256 không khớp), loi (lỗi khác), xong, huy.
 */
function kieuTruyen(t, mat) {
  if (!t) return '';
  if (t.running) return !t.sending ? 'bam' : t.done >= t.total ? 'doi' : t.idleMs > CHO_MANG_MS ? 'cho' : 'gui';
  if (t.level === 'ok') return 'xong';
  if (!t.canResume) return 'huy';
  if (mat) return 'dut';
  if (/mất kết nối/i.test(t.text)) return 'noi';
  return t.level === 'warn' ? 'dung' : t.text.includes('552') ? 'lech' : 'loi';
}

function datChu(e, chu) { if (e.textContent !== chu) e.textContent = chu; }
function datLop(e, lop) { if (e.getAttribute('class') !== lop) e.setAttribute('class', lop); }

/** Thanh trên: hai mục Server và Client luôn hiện trạng thái, đứng ở trang nào cũng thấy. */
function veDau(tt) {
  const pt = tt.dangDo ? `, ${Math.floor(tt.p * 100)}%` : '';
  datLop($('dau-cs'), 'cham' + (tt.chay ? '' : ' tat'));
  datChu($('dau-ts'), tt.chay ? 'đang chạy' : 'đang dừng');
  datLop($('dau-cc'), 'cham' + (!tt.vaoRoi ? ' tat' : tt.mat ? ' vang' : tt.t?.running ? ' song' : ''));
  datChu($('dau-tc'), !tt.vaoRoi ? 'chưa đăng nhập' : tt.mat ? 'mất kết nối' : tt.user + pt);
}
async function xemDb() {
  let kq;
  try { kq = await goi('server/db'); } catch (e) { kq = { text: e.message, level: 'error' }; }
  datChu($('db'), kq.text);
  datLop($('cham-db'), 'cham ' + { ok: '', warn: 'vang', error: 'loi' }[kq.level]);
}

/** Bật hoặc tắt Server trên máy này. Đang có máy kết nối thì hỏi trước khi tắt. Trả về false nếu người dùng thôi. */
async function batTatServer(tt, port) {
  if (!tt.chay) { await goi('server/start', { port }); return true; }
  const so = tt.sv.sessions.length;
  if (so && !await hoi({ tieuDe: 'Dừng Server', noiDung: `Đang có ${so} phiên kết nối. Dừng Server sẽ ngắt tất cả.`, nut: [['Để chạy tiếp', null], ['Dừng Server', true, 'nut-xoa']] })) return false;
  await goi('server/stop');
  return true;
}

/* ----- Hiệu ứng. Mọi hàm ở đây tự bỏ qua khi máy tắt chuyển động ----- */
const SVG = 'http://www.w3.org/2000/svg';
function theSvg(ten, thuoc = {}) {
  const e = document.createElementNS(SVG, ten);
  for (const [k, v] of Object.entries(thuoc)) e.setAttribute(k, v);
  return e;
}
const giay = ms => new Promise(xong => setTimeout(xong, ms));
const emHaiDau = k => k < .5 ? 2 * k * k : 1 - (2 - 2 * k) ** 2 / 2;
/** Gọi f(0..1) mỗi khung hình trong ms. f trả về false thì dừng sớm. Tab bị ẩn thì nhảy thẳng tới cuối. */
function chayTu(ms, f) {
  return new Promise(xong => {
    if (giamChuyenDong.matches || document.hidden) { f(1); xong(); return; }
    let dau = 0;
    const nhip = luc => {
      dau ||= luc;
      const k = document.hidden ? 1 : Math.min(1, (luc - dau) / ms);
      if (f(k) === false || k === 1) xong(); else requestAnimationFrame(nhip);
    };
    requestAnimationFrame(nhip);
    // Trình duyệt ngừng vẽ khi tab bị ẩn giữa chừng, nên phải tự kết thúc
    setTimeout(() => { if (document.hidden) { f(1); xong(); } }, ms + 100);
  });
}
/**
 * Số tiến độ vẽ trên dây, đi đều tới số thật. Số thật cứ khoảng 0,3 giây mới có một lần: chia đều quãng còn lại
 * cho 0,4 giây thì dây chạy liền mạch, không khựng lại rồi vọt lên theo từng lần có số mới.
 */
const NHIP_SO_MS = 400;
class ChayDeu {
  dich = 0; van = 0;
  moi(dang, dich) { this.dich = dich; this.van = (dich - dang) / NHIP_SO_MS; }
  buoc(dang, ms) {
    const sau = dang + this.van * ms;
    if ((this.dich - sau) * this.van > 0 || !this.van) return sau;
    this.van = 0;
    return this.dich;
  }
}
/** Chạy lại một chuyển động CSS từ đầu. */
function nhay(e, lop) { e.classList.remove(lop); e.getBoundingClientRect(); e.classList.add(lop); }
/** Các đốm sáng bắn ra từ một điểm trên màn hình. */
function tia(x, y, mau, so) {
  if (giamChuyenDong.matches || document.hidden) return;
  for (let i = 0; i < so; i++) {
    const e = the('i', { className: 'tia ' + mau }), goc = Math.random() * 6.28, xa = 24 + Math.random() * 52;
    const dx = Math.cos(goc) * xa, dy = Math.sin(goc) * xa - 14;
    document.body.append(e);
    e.animate([
      { transform: `translate(${x}px,${y}px)`, opacity: 1 },
      { transform: `translate(${x + dx * .8}px,${y + dy}px) scale(.9)`, opacity: 1, offset: .45 },
      { transform: `translate(${x + dx}px,${y + dy + 34}px) scale(.2)`, opacity: 0 },
    ], { duration: 520 + Math.random() * 320, easing: 'cubic-bezier(.2,.7,.4,1)' }).onfinish = () => e.remove();
  }
}
/** Tia điện: đường gấp khúc bám theo dây, đổi hình mỗi 50 ms. Độ sáng giữ nguyên để không chớp màn hình. */
function taoTiaDien(cha, truoc = null) {
  const g = theSvg('g', { class: 'dien' });
  g.append(theSvg('path'), theSvg('path'), theSvg('path'));
  cha.insertBefore(g, truoc);
  const gapKhuc = (diem, lech) => diem.map((p, i) => {
    const sau = diem[Math.min(i + 1, diem.length - 1)], truoc = diem[Math.max(i - 1, 0)];
    const x = sau.x - truoc.x, y = sau.y - truoc.y, dai = Math.hypot(x, y) || 1;
    const k = i && i < diem.length - 1 ? (Math.random() - .5) * 2 * lech : 0;
    return `${i ? 'L' : 'M'}${(p.x - y / dai * k).toFixed(1)} ${(p.y + x / dai * k).toFixed(1)}`;
  }).join('');
  return async (layDiem, ms, themViec = () => {}) => {
    let cuoi = -99;
    g.style.display = 'block';
    await chayTu(ms, k => {
      const luc = performance.now();
      if (luc - cuoi < 50) return;
      cuoi = luc;
      const diem = layDiem(), d = gapKhuc(diem, 13);
      g.children[0].setAttribute('d', d);
      g.children[1].setAttribute('d', d);
      g.children[2].setAttribute('d', gapKhuc(diem, 24));
      themViec(false);
    });
    g.style.display = '';
    themViec(true);
  };
}
/** Đầu dây bị đứt: ba sợi nhỏ tòe ra từ điểm p, theo hướng đi từ q tới p. */
function dauToe(p, q, dai) {
  const huong = Math.atan2(p.y - q.y, p.x - q.x);
  return [-.6, 0, .6].map(o => `M${(p.x - Math.sin(huong) * o * 5).toFixed(1)} ${(p.y + Math.cos(huong) * o * 5).toFixed(1)}l${(Math.cos(huong + o) * dai).toFixed(1)} ${(Math.sin(huong + o) * dai).toFixed(1)}`).join('');
}
function vongSang(e, x, y, rong) {
  if (giamChuyenDong.matches) return;
  e.setAttribute('cx', x); e.setAttribute('cy', y);
  e.animate([{ r: '6px', opacity: 1 }, { r: rong + 'px', opacity: 0 }], { duration: 600, easing: 'cubic-bezier(.2,.8,.2,1)' });
}
// Gợn sóng ở chỗ bấm nút
addEventListener('pointerdown', e => {
  const nut = e.target.closest?.('.nut');
  if (!nut || nut.disabled || giamChuyenDong.matches) return;
  const r = nut.getBoundingClientRect(), g = the('i', { className: 'gon' });
  g.style.left = e.clientX - r.left + 'px'; g.style.top = e.clientY - r.top + 'px';
  nut.prepend(g);
  g.animate([{ transform: 'scale(1)', opacity: .3 }, { transform: `scale(${r.width / 4})`, opacity: 0 }], { duration: 520, easing: 'cubic-bezier(.2,.8,.2,1)' }).onfinish = () => g.remove();
});

/* ----- Chuyển cảnh. Trình duyệt không hỗ trợ thì trang vẫn chuyển bình thường, chỉ không có hiệu ứng ----- */
/** Đổi nội dung trong cùng một trang. Trả về lời hứa xong khi nội dung đã đổi, chưa cần đợi hiệu ứng. */
function chuyenCanh(doi, huong) {
  const H = document.documentElement;
  if (!document.startViewTransition || giamChuyenDong.matches) return Promise.resolve(doi());
  H.classList.remove('di-phai', 'di-trai', 'doi-nen');
  H.classList.add(huong);
  const datTen = ten => $$('.man').forEach(m => { m.style.viewTransitionName = ten; }), v = document.startViewTransition(doi);
  if (huong !== 'doi-nen') datTen('man');
  v.ready.catch(() => {});
  v.finished.catch(() => {}).then(() => { datTen(''); H.classList.remove(huong); });
  return v.updateCallbackDone;
}
const tenTrang = url => ({ '/server': 'server', '/client': 'client' })[new URL(url).pathname] ?? 'nha';
/** Phần tử nối giữa hai trang: từ trang chọn thì là hình thiết bị, còn lại là cả khung trang. */
function datTenChuyen(noi) {
  const day = tenTrang(location.href), e = day === 'nha' ? document.querySelector(`#tb-${noi} .ve`) : document.querySelector('.man:not([hidden])');
  if (e) e.style.viewTransitionName = day === 'nha' || noi === 'nha' ? 'mo-ra' : 'man';
  return e;
}
addEventListener('pageswap', e => { if (e.viewTransition && e.activation) datTenChuyen(tenTrang(e.activation.entry.url)); });
addEventListener('pagereveal', e => {
  if (!e.viewTransition || !navigation.activation?.from) return;
  const tu = tenTrang(navigation.activation.from.url), man = datTenChuyen(tu), H = document.documentElement;
  const huong = tenTrang(location.href) === 'client' ? 'di-phai' : 'di-trai';
  H.classList.add(huong);
  e.viewTransition.ready.catch(() => {});
  e.viewTransition.finished.catch(() => {}).then(() => { if (man) man.style.viewTransitionName = ''; H.classList.remove(huong); });
});
addEventListener('DOMContentLoaded', () => {
  const chu = $('nen').querySelector('span'), H = document.documentElement;
  const ghi = () => { chu.textContent = H.classList.contains('sang') ? 'Nền tối' : 'Nền sáng'; };
  ghi();
  $('nen').onclick = () => chuyenCanh(() => { localStorage.nen = H.classList.toggle('sang') ? 'sang' : ''; ghi(); }, 'doi-nen');
});
