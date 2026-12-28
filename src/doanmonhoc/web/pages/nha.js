// Trang chọn: hai thiết bị và sợi dây có trọng lượng nối giữa chúng
const san = $('san');
let tt = trangThaiCu(), pHien = tt.p, vuaXong = '', nhacBat = false, henXong;
const daNoi = () => tt.vaoRoi && !tt.mat;

/* ===== Sợi dây =====
 * Dây là 30 điểm nối nhau (mô phỏng Verlet): mỗi khung hình các điểm rơi theo trọng lực,
 * rồi được kéo lại cho đúng khoảng cách với điểm kề bên. Một đầu gắn vào laptop, đầu kia là phích cắm.
 */
const SO_DIEM = 30, GIUA = 15, TRONG_LUC = .42, DAI_PHICH = 38;
const diem = [], phich = { x: 0, y: 0, vx: 0, vy: 0 };
let congServer, congLaptop, congTuong, matSan; // vị trí đo theo khung .san; congTuong là ổ cắm của máy chủ ở máy khác
let doan = 0;                 // khoảng cách giữa hai điểm kề nhau
let dangChay = false, dungYen = 0, khung = 0;
let keo = null;               // vị trí chuột khi đang kéo phích
let daCam = false, giuPhich = 0; // giuPhich: giữ phích trong cổng thêm một chút lúc chập điện
let dut = false, khe = 0;     // dây đứt ở GIUA; khe là khoảng hở đang khép lại sau khi nối
const chayDeu = new ChayDeu();
let le = 1;                   // vẽ giữa hai bước tính: 0 là bước trước, 1 là bước vừa tính
let xung = -1, pha = 0;       // đốm sáng chạy một lượt khi vừa cắm; pha của các hạt dữ liệu

const HAT = 5, BUOC_PHA = .006;
$('d-goi').append(...Array.from({ length: HAT }, () => theSvg('circle', { r: 3.5 })));
$('n-nhieu').append(...Array.from({ length: 14 }, () => theSvg('rect')));
$$('#n-den rect').forEach((r, i) => r.style.setProperty('--i', i));

function doViTri() {
  const goc = san.getBoundingClientRect();
  const tam = (id, x) => {
    // Trừ phần thiết bị đang bị nhấc lên khi rê chuột, để cổng không chạy theo
    const r = $(id).getBoundingClientRect(), m = new DOMMatrix(getComputedStyle($(id).closest('.ve')).transform);
    return { x: r.left - goc.left + r.width * x - m.m41, y: r.top - goc.top + r.height / 2 - m.m42 };
  };
  congServer = tam('cong-sv', 1);
  congLaptop = tam('cong-may', 1);
  matSan = congLaptop.y + 8;
  san.style.setProperty('--y', congLaptop.y - 34 + 'px');
  congTuong = { x: congServer.x + (congLaptop.x - congServer.x) * .2, y: congServer.y + (congLaptop.y - congServer.y) * .35 };
  $('o-tuong').setAttribute('transform', `translate(${congTuong.x} ${congTuong.y})`);
}
const choNamSan = () => ({ x: congServer.x + (congLaptop.x - congServer.x) * .34, y: matSan - 7 });
const congDich = () => tt.cungMay ? congServer : congTuong;
/** Phích còn nằm trong cổng: đang nối, hoặc đứt mạng tới máy khác (phích vẫn cắm, dây đứt ở giữa). */
const phichTrongCong = () => daNoi() || (tt.vaoRoi && (!tt.cungMay || performance.now() < giuPhich));
const gocPhich = () => Math.max(-.7, Math.min(.7, phich.vy * .03));
/** Dây dài theo khoảng cách hai đầu, để không bị rối khi phích nằm gần. */
function doanCanCo() {
  const nhac = Math.max(0, Math.min(1, (matSan - phich.y) / 120));
  return Math.hypot(phich.x + DAI_PHICH - congLaptop.x, phich.y - congLaptop.y) * (1.012 + nhac * .1) * (dut ? .84 : 1) / (SO_DIEM - 1);
}
/** Tính một bước. Trả về độ động của dây, gần 0 nghĩa là dây đã nằm yên. */
function buoc() {
  const dich = keo ?? (phichTrongCong() ? congDich() : choNamSan()), [luc, ham] = keo ? [.35, 0] : [.055, .8];
  for (const p of [phich, ...diem]) { p.xt = p.x; p.yt = p.y; }
  phich.vx = keo ? (dich.x - phich.x) * luc : (phich.vx + (dich.x - phich.x) * luc) * ham;
  phich.vy = keo ? (dich.y - phich.y) * luc : (phich.vy + (dich.y - phich.y) * luc) * ham;
  phich.x += phich.vx;
  phich.y = Math.min(phich.y + phich.vy, matSan - 7);
  doan += (doanCanCo() - doan) * .12;

  for (const p of diem) {
    const vx = (p.x - p.x0) * .975, vy = (p.y - p.y0) * .975;
    p.x0 = p.x; p.y0 = p.y;
    p.x += vx; p.y += vy + TRONG_LUC;
  }
  const cos = Math.cos(gocPhich()), sin = Math.sin(gocPhich()), cuoi = SO_DIEM - 1;
  const ghim = (i, x, y) => { diem[i].x = x; diem[i].y = y; };
  for (let lan = 0; lan < 22; lan++) {
    ghim(0, phich.x + DAI_PHICH * cos, phich.y + DAI_PHICH * sin);
    ghim(1, diem[0].x + doan * cos, diem[0].y + doan * sin);
    ghim(cuoi, congLaptop.x, congLaptop.y);
    ghim(cuoi - 1, congLaptop.x - doan, congLaptop.y);
    for (let i = 0; i < cuoi; i++) {
      if (dut && i === GIUA) continue;
      const a = diem[i], b = diem[i + 1], x = b.x - a.x, y = b.y - a.y, d = Math.hypot(x, y) || .01;
      const k = (d - (i === GIUA && khe > doan ? khe : doan)) / d / 2;
      a.x += x * k; a.y += y * k; b.x -= x * k; b.y -= y * k;
    }
    for (const p of diem) if (p.y > matSan) { p.y = matSan; p.x0 += (p.x - p.x0) * .5; }
  }
  let dong = Math.abs(phich.vx) + Math.abs(phich.vy);
  for (const p of diem) dong = Math.max(dong, Math.hypot(p.x - p.x0, p.y - p.y0));

  if (khe) {
    khe *= .88;
    if (khe < doan * 1.1) { khe = 0; tiaSan(diem[GIUA], 'ngoc', 14); if (daNoi()) xung = khung; }
    dong = 1;
  }
  const trongCong = phichTrongCong() && !keo && Math.hypot(dich.x - phich.x, dich.y - phich.y) < 5;
  if (trongCong && !daCam) { daCam = true; vongSang($('d-no'), dich.x, dich.y, 46); tiaSan(dich, 'ngoc', 12); xung = khung; }
  if (!trongCong && daCam) {
    daCam = false; xung = -1;
    if (!keo && !phichTrongCong()) { tiaSan(phich, 'vang', 12); phich.vx = 15; phich.vy = -9; } // phích bật khỏi cổng
  }
  if (tt.kieu === 'gui') pha += BUOC_PHA;
  return dong;
}
function tiaSan(p, mau, so) { const g = san.getBoundingClientRect(); tia(g.left + p.x, g.top + p.y, mau, so); }

function veDay() {
  // Dây tính 60 bước mỗi giây; màn hình 120 hay 144 Hz thì vẽ thêm vị trí ở giữa hai bước cho khỏi rung
  const giua = q => ({ x: (q.xt ?? q.x) + (q.x - (q.xt ?? q.x)) * le, y: (q.yt ?? q.y) + (q.y - (q.yt ?? q.y)) * le });
  const s = n => n.toFixed(1), p = diem.map(giua), f = giua(phich), cuoi = SO_DIEM - 1;
  let d = `M${s(f.x + 32)} ${s(f.y)}L${s(p[0].x)} ${s(p[0].y)}`;
  for (let i = 1; i < cuoi; i++) {
    d += dut && i === GIUA ? `L${s(p[i].x)} ${s(p[i].y)}M${s(p[i + 1].x)} ${s(p[i + 1].y)}`
      : `Q${s(p[i].x)} ${s(p[i].y)} ${s((p[i].x + p[i + 1].x) / 2)} ${s((p[i].y + p[i + 1].y) / 2)}`;
  }
  d += `L${s(congLaptop.x)} ${s(congLaptop.y)}`;
  for (const id of ['d-bong', 'd-vien', 'd-than', 'd-sang', 'd-chay', 'd-quet']) $(id).setAttribute('d', d);
  $('phich').setAttribute('transform', `translate(${s(f.x)} ${s(f.y)}) rotate(${s(gocPhich() * 57.3)})`);
  $('d-toe').setAttribute('d', dut ? dauToe(p[GIUA], p[GIUA - 1], 9) + dauToe(p[GIUA + 1], p[GIUA + 2], 9) : '');
  veXung();
  veTienDo();
}
/** Vừa cắm xong thì một đốm sáng chạy dọc dây tới laptop, tới nơi thì màn hình laptop sáng lên. */
function veXung() {
  const f = xung < 0 ? 2 : Math.max(0, khung - 1 + le - xung) / 40;
  $('d-xung').style.display = f <= 1 ? 'block' : '';
  if (f <= 1) {
    const day = $('d-than'), q = day.getPointAtLength(day.getTotalLength() * f);
    $('d-xung').setAttribute('cx', q.x); $('d-xung').setAttribute('cy', q.y);
  } else if (xung >= 0) { xung = -1; nhay(san, 'sang-man'); }
}
function veTienDo() {
  const hien = daNoi() && tt.dangDo, chay = $('d-chay'), len = tt.t?.upload;
  chay.style.display = $('d-goi').style.display = hien ? '' : 'none';
  $('d-quet').style.display = hien && ['bam', 'doi'].includes(tt.kieu) ? 'block' : '';
  if (!hien) return;
  const dai = chay.getTotalLength(), n = dai * pHien, dangTruyen = tt.t.running && tt.kieu !== 'cho';
  chay.style.stroke = dangTruyen ? '' : ['lech', 'loi'].includes(tt.kieu) ? 'var(--do)' : 'var(--vang)';
  chay.style.strokeDasharray = `${n} ${dai + 30}`;
  chay.style.strokeDashoffset = len ? n - dai : 0; // tải lên thì sáng từ laptop, tải xuống thì sáng từ Server
  datLop($('d-goi'), 'hat' + (dangTruyen ? '' : ' dung'));
  [...$('d-goi').children].forEach((c, i) => {
    const f = (pha + le * BUOC_PHA + i / HAT) % 1, q = chay.getPointAtLength((len ? 1 - f * pHien : f * pHien) * dai);
    c.setAttribute('cx', q.x); c.setAttribute('cy', q.y);
    c.style.opacity = Math.min(1, f * 6, (1 - f) * 6);
  });
}
/** Chạy mô phỏng. Dây nằm yên thì tự dừng để máy khỏi phải vẽ liên tục. */
function chayDay() {
  if (!diem.length || !$('day-that').clientWidth) return;
  dungYen = 0;
  if (giamChuyenDong.matches) { pHien = tt.p; for (let i = 0; i < 260; i++) buoc(); le = 1; veDay(); return; }
  if (dangChay) return;
  dangChay = true;
  let cu = 0, du = 0;
  requestAnimationFrame(function nhip(luc) {
    const ms = Math.min(50, luc - (cu || luc)); cu = luc;
    du += ms;
    let dong = 0, daTinh = false;
    while (du >= 16.6) { dong = Math.max(dong, buoc()); du -= 16.6; khung++; daTinh = true; }
    le = du / 16.6;
    pHien = chayDeu.buoc(pHien, ms);
    veDay();
    if (daTinh) dungYen = dong < .06 && pHien === tt.p ? dungYen + 1 : 0;
    if (dungYen > 45 && xung < 0 && !tt.t?.running && !keo) { dangChay = false; return; }
    requestAnimationFrame(nhip);
  });
}
function datDay(roiXuong = false) {
  if (!san.clientWidth) return;
  doViTri();
  if (!diem.length) {
    const cho = phichTrongCong() ? congDich() : choNamSan(), x0 = cho.x + DAI_PHICH;
    Object.assign(phich, cho);
    daCam = phichTrongCong(); // đang nối sẵn thì không diễn lại cảnh cắm dây
    doan = doanCanCo();
    for (let i = 0; i < SO_DIEM; i++) {
      const f = i / (SO_DIEM - 1), x = x0 + (congLaptop.x - x0) * f, y = cho.y + (congLaptop.y - cho.y) * f;
      diem.push({ x, y, x0: x, y0: y });
    }
    for (let i = 0; i < 260; i++) buoc();
    if (roiXuong && !giamChuyenDong.matches) { for (const p of diem) p.y0 = p.y -= 170; phich.y -= 120; }
  }
  le = 1;
  veDay();
  chayDay();
}

/* ----- Kéo phích bằng chuột: thả vào cổng Server thì sang trang đăng nhập ----- */
const viTriChuot = e => { const g = san.getBoundingClientRect(); return { x: e.clientX - g.left - 20, y: e.clientY - g.top }; };
$('phich').onpointerdown = e => { if (phichTrongCong()) return; $('phich').setPointerCapture(e.pointerId); keo = viTriChuot(e); chayDay(); };
$('phich').onpointermove = e => { if (keo) { keo = viTriChuot(e); chayDay(); } };
$('phich').onpointerup = $('phich').onpointercancel = e => {
  if (!keo) return;
  const gan = Math.min(Math.hypot(phich.x - congServer.x, phich.y - congServer.y), Math.hypot(keo.x - congServer.x, keo.y - congServer.y)) < 80;
  keo = null;
  if (gan && e.type === 'pointerup') {
    if (tt.chay) { vongSang($('d-no'), congServer.x, congServer.y, 46); location.href = '/client'; }
    else { nhay($('tb-server').querySelector('.ve'), 'lac'); nhacBat = true; ve(); setTimeout(() => { nhacBat = false; ve(); }, 3500); }
  }
  chayDay();
};
// Quệt chuột qua dây thì dây đung đưa
san.addEventListener('pointermove', e => {
  const g = san.getBoundingClientRect(), x = e.clientX - g.left, y = e.clientY - g.top;
  $('anh-sang').style.transform = `translate(${x}px,${y}px)`;
  if (keo || giamChuyenDong.matches) return;
  const cham = diem.filter(p => Math.hypot(p.x - x, p.y - y) < 34);
  for (const p of cham) { p.y0 += Math.min(3, Math.abs(e.movementY) * .25 + .8); p.x0 -= Math.max(-3, Math.min(3, e.movementX * .25)); }
  if (cham.length) chayDay();
});
for (const trang of ['server', 'client']) $(`tb-${trang}`).querySelector('.ve').onclick = () => { location.href = '/' + trang; };

/* ----- Chập điện khi mất kết nối ----- */
const phongDien = taoTiaDien($('day-that'), $('phich'));
function veNhieu(het) {
  $('n-nhieu').style.display = het ? '' : 'block';
  if (!het) for (const r of $('n-nhieu').children) {
    for (const [k, v] of Object.entries({ x: 66 + Math.random() * 120, y: 24 + Math.random() * 178, width: 40 + Math.random() * 190, height: 1 + Math.random() * 7 })) r.setAttribute(k, v);
    r.style.opacity = .2 + Math.random() * .6;
  }
}
async function chapDien() {
  if (giamChuyenDong.matches || document.hidden) { dut = !tt.cungMay; chayDay(); return; }
  giuPhich = performance.now() + 420;
  if (tt.cungMay) san.classList.add('chap');
  const cong = congDich();
  tiaSan(cong, 'vang', 10);
  setTimeout(() => tiaSan(cong, 'trang', 8), 160);
  setTimeout(() => {
    if (!tt.cungMay && tt.mat) { dut = true; khe = 0; diem[GIUA].y0 += 9; diem[GIUA + 1].y0 += 9; tiaSan(diem[GIUA], 'vang', 16); }
    chayDay();
  }, 430);
  chayDay();
  await phongDien(() => [{ x: phich.x + 30, y: phich.y }, ...diem.filter((p, i) => i % 2 === 0)], 620, veNhieu);
  setTimeout(() => san.classList.remove('chap'), 500);
}
function noiLienDay() {
  if (!dut) return;
  dut = false;
  khe = Math.hypot(diem[GIUA + 1].x - diem[GIUA].x, diem[GIUA + 1].y - diem[GIUA].y);
}
// Đầu dây đứt thỉnh thoảng còn tóe lửa, để nhìn là biết chưa nối lại
setInterval(() => { if (dut) tiaSan(diem[GIUA], 'vang', 3); }, 2600);

/* ===== Chữ trên trang ===== */
function cauTrangThai() {
  const { t, kieu, chay, vaoRoi, mat, cungMay, host, dangDo } = tt, pt = Math.floor(tt.p * 100) + '%', chieu = t?.upload ? 'Tải lên' : 'Tải xuống';
  if (nhacBat) return ['Server chưa chạy nên chưa cắm được', 'Bấm Khởi động ở Server rồi cắm lại.'];
  if (!vaoRoi) return ['Dây chưa cắm', chay ? 'Kéo phích cắm vào Server, hoặc bấm Mở Mini-FTP Client.' : 'Khởi động Server trước, sau đó đăng nhập ở Client.'];
  if (mat) {
    const tiep = dangDo ? 'bấm Tiếp tục ở Client.' : 'bấm Làm mới ở Client.';
    if (!cungMay) return ['Mất mạng giữa máy này và Server', `Kiểm tra dây mạng, Wi‑Fi và Server ${host}, rồi ${tiep}`];
    return chay ? ['Server đã chạy lại', `Để nối lại, ${tiep}`] : ['Client mất kết nối tới Server', `Khởi động lại Server, rồi ${tiep}`];
  }
  if (vuaXong) return ['Đã truyền xong', vuaXong + ', SHA-256 khớp'];
  if (dangDo) return {
    bam: [t.upload ? 'Đang tính SHA-256' + (t.hashPercent >= 0 ? ` ${t.hashPercent}%` : '') : 'Đang yêu cầu tệp', t.name],
    gui: [`${chieu} ${pt}`, t.stats],
    cho: [`${chieu} ${pt}`, 'Chưa có dữ liệu mới, đang chờ mạng.'],
    doi: ['Đang đối chiếu SHA-256', t.name],
    dung: [`Tạm dừng ở ${pt}`, 'Phần đã truyền được giữ lại. Bấm Tiếp tục ở Client.'],
    noi: [`Đã nối lại, còn dở ở ${pt}`, 'Bấm Tiếp tục ở Client để truyền tiếp.'],
    lech: ['SHA-256 không khớp', `${t.name} không được lưu. Mở Client để xem hai mã.`],
    loi: ['Truyền tệp bị lỗi', t.text],
  }[kieu];
  return cungMay ? ['Đã nối với Server trên máy này', 'Sẵn sàng truyền tệp'] : ['Đã nối tới ' + host, 'Máy chủ nằm trên máy khác, không cần bật Server ở đây.'];
}
function ve() {
  const { sv, t, chay, vaoRoi, mat, user, host, port, dangDo } = tt, coi = daNoi();
  veDau(tt);
  for (const [lop, co] of Object.entries({ chay, 'vao-roi': vaoRoi, 'da-noi': coi, truyen: coi && !!t?.running, tuong: vaoRoi && !tt.cungMay })) san.classList.toggle(lop, co);
  datChu($('n-ls'), chay ? `${sv.ips[0]}:${sv.port}` : 'Đang dừng');
  datLop($('n-ls'), chay ? 'lcd' : 'lcd nhat');
  datChu($('n-ps'), !chay ? 'Nhận kết nối, quản lý tài khoản, xem lịch sử' : sv.sessions.length ? `Đang có ${sv.sessions.length} phiên kết nối` : 'Đang chờ máy Client kết nối');
  datChu($('n-bat'), chay ? 'Dừng' : 'Khởi động');
  datChu($('n-lc'), !vaoRoi ? 'Chưa đăng nhập' : mat ? 'Mất kết nối' : dangDo ? Math.floor(tt.p * 100) + '%' : user);
  datLop($('n-lc'), 'lcd' + (!vaoRoi ? ' nhat' : mat ? ' vang' : ''));
  const dongHai = dangDo ? t.name : vaoRoi ? `${host}:${port}` : '';
  datChu($('n-lc2'), dongHai.length > 30 ? dongHai.slice(0, 29) + '…' : dongHai);
  datChu($('n-pc'), vaoRoi ? `${user}, máy chủ ${host}:${port}` : 'Đăng nhập vào máy chủ, tải tệp lên và xuống');
  $('n-thanh').style.transform = `scaleX(${dangDo ? tt.p : 0})`;
  $('n-thanh').style.fill = !dangDo || (t.running && !mat) ? '' : 'var(--vang)';
  // Việc nên làm tiếp theo là nút xanh: chưa có gì chạy thì mở Server, có rồi thì mở Client
  const nenMoClient = vaoRoi ? !mat || chay : chay;
  datLop($('n-ms'), 'nut' + (nenMoClient ? '' : ' nut-chinh'));
  datLop($('n-mc'), 'nut' + (nenMoClient ? ' nut-chinh' : ''));
  const [cau1, cau2] = cauTrangThai();
  datChu($('n-t1'), cau1);
  datChu($('n-t2'), cau2);
}

/* ----- Cập nhật ----- */
function doiTrangThai(moi) {
  const truoc = tt;
  tt = moi;
  if (tt.t?.name !== truoc.t?.name || tt.p < pHien - .02) pHien = tt.p; // lượt mới thì không chạy lùi từ lượt cũ
  chayDeu.moi(pHien, tt.p);
  if (truoc.t?.running && tt.kieu === 'xong') {
    vuaXong = tt.t.name;
    clearTimeout(henXong);
    henXong = setTimeout(() => { vuaXong = ''; ve(); }, 4000);
    tiaSan(tt.t.upload ? congDich() : congLaptop, 'ngoc', 18);
  }
  if (tt.mat) vuaXong = '';
  ve();
  if (tt.mat && (!truoc.mat || sessionStorage.vuaDut)) chapDien();
  else if (!tt.mat) noiLienDay();
  delete sessionStorage.vuaDut;
  // Chỉ đánh thức dây khi có gì đổi, nếu không cứ mỗi giây dây lại phải vẽ lại dù đang nằm yên
  const nut = x => [x.mat, x.vaoRoi, x.cungMay, x.kieu, x.p].join();
  if (nut(tt) !== nut(truoc)) chayDay();
}
const capNhat = noiDuoi(async () => doiTrangThai(await hoiTrangThai()));
$('n-bat').onclick = async () => {
  $('n-bat').disabled = true;
  if (!tt.chay) datChu($('n-bat'), 'Đang khởi động...');
  try { await batTatServer(tt, tt.sv.port, tt.sv.rootDir); await capNhat(); } catch (e) { await baoLoi(e); }
  $('n-bat').disabled = false;
  ve(); // lỗi thì trả lại chữ cũ trên nút
};

/* ----- Mở trang ----- */
const lanDau = !sessionStorage.daMo;
sessionStorage.daMo = '1';
if (lanDau) { san.classList.add('mo-man'); setTimeout(() => san.classList.remove('mo-man'), 1500); }
if (sessionStorage.vuaDut) tt.mat = false; // Server vừa bị tắt ở trang Server: để lần cập nhật đầu diễn cảnh mất kết nối
dut = tt.mat && !tt.cungMay;
ve();
datDay(lanDau);
document.fonts.ready.then(() => datDay());
new ResizeObserver(() => datDay()).observe(san);
xemDb();
(async () => {
  while (true) {
    await capNhat().catch(e => { datChu($('n-t1'), 'Không liên lạc được với LabFTP'); datChu($('n-t2'), e.message); });
    await giay(tt.t?.running ? 300 : 1000);
  }
})();
