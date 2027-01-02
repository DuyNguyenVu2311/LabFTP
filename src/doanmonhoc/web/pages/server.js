// Trang Server: bật tắt Server, xem máy đang kết nối, tài khoản và lịch sử truyền
let tt = trangThaiCu(), nhatKyTu = 0, dangChay = null, phienTruoc = '', quyen = [], soLanXin = null, coCong = false;
const duocTai = ten => quyen.filter(q => q.granted && q.grantee === ten).map(q => q.owner);
const o = (chu, lop = '') => the('td', { textContent: chu, className: lop });
const gio = s => { const d = new Date(s); return isNaN(d) ? s : d.toLocaleString('vi-VN'); };

const phien = new Bang($('ds-phien'), {
  khoa: p => p.id, trong: 'Chưa có máy nào kết nối. Khởi động Server rồi nhập địa chỉ ở trên vào máy Client.',
  o: p => [...[p.id, p.ip, p.user || '-', p.dir].map(x => o(x)), o(p.status, p.status.startsWith('Đang tải') ? 'dang-truyen' : '')],
});
const tk = new Bang($('ds-tk'), {
  khoa: u => u.username, trong: 'Chưa có tài khoản.', 
  o: u => [o(u.username), o(u.role), o(u.home), o(u.email || 'Chưa có, chỉ dùng mật khẩu', u.email ? '' : 'mo'), o(u.admin ? 'Mọi tài khoản' : duocTai(u.username).join(', ') || '-'), o(u.active ? 'Hoạt động' : 'Đã khóa', u.active ? 'ok' : 'error')],
});
const ls = new Bang($('ds-ls'), {
  khoa: l => l.time + l.path + l.status, tim: l => l.user + ' ' + l.path, trong: 'Chưa có lần truyền nào.',
  o: l => [o(gio(l.time)), o(l.user), o(l.action), o(l.path), o(l.size), o(l.resumed), o(l.status), o(l.sha, { 'Khớp': 'ok', 'Lệch': 'error' }[l.sha])],
});

async function lam(nut, viec) {
  nut.disabled = true;
  try { await viec(); } catch (e) { await baoLoi(e); } finally { nut.disabled = false; }
}
async function docTk() {
  // Supabase chưa có bảng quyền thì vẫn hiện danh sách tài khoản, rồi mới báo lỗi
  let loi;
  const [ds, q] = await Promise.all([goi('server/users'), goi('server/permissions').catch(e => { loi = e; return { items: [] }; })]);
  quyen = q.items;
  tk.dat(ds.items);
  veXin();
  if (loi) throw loi;
}
/** Các yêu cầu đang chờ, mỗi dòng có nút Duyệt và Từ chối. */
function veXin() {
  const cho = quyen.filter(q => !q.granted);
  datChu($('so-xin'), cho.length ? String(cho.length) : '');
  $('ds-xin').hidden = !cho.length;
  $('ds-xin').replaceChildren(...cho.map(({ grantee, owner }) => {
    const nut = (chu, allowed, lop) => { const e = the('button', { textContent: chu, className: 'nut ' + lop, onclick: () => lam(e, async () => { await goi('server/permissions/set', { grantee, owner, allowed }); await docTk(); }) }); return e; };
    return the('li', {}, the('span', {}, the('b', { textContent: grantee }), ' xin quyền tải tệp của ', the('b', { textContent: owner })), nut('Duyệt', true, 'nut-chinh'), nut('Từ chối', false, ''));
  }));
}
/** Hộp đánh dấu: tài khoản này được tải tệp của những ai. Trả về các ô đã đổi, null nếu không lưu. */
function hoiQuyen(grantee) {
  return new Promise(xong => {
    const co = duocTai(grantee), khac = tk.goc.filter(u => !u.admin && u.username !== grantee);
    const oChon = khac.map(u => the('input', { type: 'checkbox', value: u.username, checked: co.includes(u.username) }));
    const dong = v => { hop.close(); hop.remove(); xong(v); };
    const hop = the('dialog', {}, the('h2', { textContent: 'Cấp quyền tải cho ' + grantee }),
      the('p', { textContent: khac.length ? `Đánh dấu tài khoản mà ${grantee} được tải tệp trong thư mục shared. Bỏ dấu là thu hồi.` : 'Chưa có tài khoản sinh viên nào khác.' }),
      the('div', { className: 'ds-quyen' }, ...oChon.map(e => the('label', {}, e, e.value))),
      the('div', { className: 'hop-nut' }, the('button', { textContent: 'Hủy', className: 'nut', onclick: () => dong(null) }),
        the('button', { textContent: 'Lưu quyền', className: 'nut nut-chinh', onclick: () => dong(oChon.filter(e => e.checked !== e.defaultChecked).map(e => ({ grantee, owner: e.value, allowed: e.checked }))) })));
    oChon.forEach(e => { e.defaultChecked = e.checked; });
    hop.oncancel = e => { e.preventDefault(); dong(null); };
    document.body.append(hop);
    hop.showModal();
  });
}
const docLs = async () => ls.dat((await goi('server/history')).items);

/* ----- Ba tab ----- */
const tab = [1, 2, 3].map(i => $('tab-' + i));
function moTab(i) {
  tab.forEach((t, j) => { t.ariaSelected = i === j; t.tabIndex = i === j ? 0 : -1; $('khung-' + (j + 1)).hidden = i !== j; });
  if (i === 1) lam($('tai-tk'), docTk);
  if (i === 2) lam($('tai-ls'), docLs);
}
tab.forEach((t, i) => {
  t.onclick = () => moTab(i);
  t.onkeydown = e => { const b = { ArrowRight: 1, ArrowLeft: 2 }[e.key]; if (b) { const m = (i + b) % 3; tab[m].focus(); moTab(m); } };
});

/* ----- Nút bấm ----- */
$('cau-hinh').onsubmit = e => {
  e.preventDefault();
  lam($('bat-tat'), async () => {
    if (!tt.chay) $('bat-tat').textContent = 'Đang khởi động...';
    const coClient = tt.chay && tt.cungMay && !tt.mat;
    // Để dành cú chập điện cho trang có sợi dây, vì trang này không có dây
    if (await batTatServer(tt, $('cong').value) && coClient) sessionStorage.vuaDut = '1';
    await capNhat();
  }).then(() => { $('bat-tat').textContent = dangChay ? 'Dừng Server' : 'Khởi động Server'; });
};
$('chep').onclick = async () => {
  const chu = $('chep').querySelector('span');
  try { await navigator.clipboard.writeText($('dia-chi').textContent); chu.textContent = 'Đã chép'; } catch { chu.textContent = 'Không chép được'; }
  setTimeout(() => { chu.textContent = 'Chép địa chỉ'; }, 1500);
};
$('tao-tk').onsubmit = e => {
  e.preventDefault();
  lam(e.submitter ?? $('tai-tk'), async () => { await goi('server/users/create', Object.fromEntries(new FormData(e.target))); e.target.reset(); await docTk(); });
};
$('khoa').onclick = () => !tk.chon ? baoLoi('Bấm chọn một tài khoản sinh viên trong bảng trước, rồi bấm Khóa / Mở khóa.') : lam($('khoa'), async () => { const { username, active } = tk.chon; await goi('server/users/lock', { username, locked: active }); await docTk(); });
$('cap-quyen').onclick = async () => {
  if (!tk.chon) return baoLoi('Bấm chọn một tài khoản sinh viên trong bảng trước, rồi bấm Cấp quyền tải.');
  if (tk.chon.admin) return baoLoi('Quản trị viên đã tải được mọi tệp, không cần cấp quyền.');
  const doi = await hoiQuyen(tk.chon.username);
  if (doi?.length) lam($('cap-quyen'), async () => { try { for (const q of doi) await goi('server/permissions/set', q); } finally { await docTk(); } });
};
$('doi-email').onclick = async () => {
  if (!tk.chon) return baoLoi('Bấm chọn một tài khoản trong bảng trước, rồi bấm Email nhận mã.');
  const { username, email } = tk.chon;
  const moi = await hoi({ tieuDe: 'Email nhận mã của ' + username, noiDung: 'Mỗi lần đăng nhập, mã 6 số được gửi tới email này. Để trống là chỉ cần mật khẩu.', nhap: true, giaTri: email, nut: [['Hủy', null], ['Lưu email', true, 'nut-chinh']] });
  if (moi !== null && moi !== email) lam($('doi-email'), async () => { await goi('server/users/email', { username, email: moi }); await docTk(); });
};
$('tai-tk').onclick = () => lam($('tai-tk'), docTk);
$('tai-ls').onclick = () => lam($('tai-ls'), docLs);
$('loc-ls').oninput = e => { ls.loc = e.target.value; ls.ve(); };

/* ----- Vẽ và cập nhật mỗi giây ----- */
function ve() {
  veDau(tt);
  const sv = tt.sv, vuaBat = dangChay === false && sv.running;
  // Mở thẳng trang này thì lần vẽ đầu chưa biết cổng, nên điền ở lần đầu có số
  if (sv.port && (sv.running !== dangChay || !coCong)) { $('cong').value = sv.port; if (!coCong) $('bat-tat').disabled = false; coCong = true; }
  if (sv.running !== dangChay) {
    if (dangChay !== null) nhay(document.querySelector('.cong'), 'doi-tt');
    dangChay = sv.running;
    const diaChi = dangChay ? `${sv.ips[0]}:${sv.port}` : 'Chưa mở';
    datChu($('nhac'), dangChay ? 'Máy Client nhập địa chỉ này' + (sv.vpn ? `. Máy ở mạng khác nhập ${sv.vpn}:${sv.port}` : '') : 'Chọn cổng rồi bấm Khởi động Server');
    // Vừa bấm khởi động thì địa chỉ hiện ra từng ký tự
    $('dia-chi').replaceChildren(...(vuaBat ? [...diaChi].map((c, i) => { const s = the('span', { className: 'ky', textContent: c }); s.style.setProperty('--i', i); return s; }) : [diaChi]));
    $('chep').hidden = !dangChay;
    $('cong').disabled = dangChay;
    $('bat-tat').textContent = dangChay ? 'Dừng Server' : 'Khởi động Server';
    $('bat-tat').className = 'nut ' + (dangChay ? 'nut-xoa' : 'nut-chinh');
  }
  $('nhac-mail').hidden = sv.twoFactor !== false;
  if (sv.askCount !== undefined && sv.askCount !== soLanXin) { soLanXin = sv.askCount; docTk().catch(() => {}); }
  const moi = JSON.stringify(sv.sessions);
  if (moi !== phienTruoc) { phienTruoc = moi; phien.dat(sv.sessions); datChu($('so-phien'), sv.sessions.length ? String(sv.sessions.length) : ''); }
}
const capNhat = noiDuoi(async () => {
  tt = await hoiTrangThai(nhatKyTu);
  ve();
  nhatKyTu = ghiNhatKy($('nhat-ky'), nhatKyTu, tt.sv, x => the('div', { className: 'dong tron', textContent: x }));
});
moTab(0);
ve();
xemDb();
setInterval(xemDb, 15000);
(async () => {
  while (true) {
    await capNhat().catch(e => { datChu($('nhac'), e.message); datLop($('dau-cs'), 'cham loi'); dangChay = null; });
    await giay(1000);
  }
})();
