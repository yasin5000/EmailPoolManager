/**
 * Email Pool — activation server (Google Apps Script, runs free on your own Google account).
 *
 * It does seven things:
 *   1. keeps the list of keys you generate (keygen.html registers them here),
 *   2. locks every key to ONE phone the first time it is activated,
 *   3. lets keygen.html show which phone uses which key, whether it is online, and lets you
 *      move / disable / delete keys,
 *   4. (v2.30) remote inbox: the admin phone can send a .txt (email|password lines) to a user's phone.
 *   5. app updates: keygen.html card 5 uploads an APK here (u_up), the app checks it (u_check).
 *   6. (NEW v2.69) mother accounts + claim + BALANCE system (r_madd, r_mine, r_mlist, r_mclaim,
 *   7. (NEW v2.71) mother account STATUS (r_slist, r_sset, r_smine). Code is at the very bottom of this file.
 *      r_munclaim, r_mrate, r_blist, r_badj, r_bpay, r_bhist). Code is at the very bottom of this file.
 *
 * SET YOUR OWN PASSWORD ON THE NEXT LINE BEFORE DEPLOYING.
 */
const ADMIN_PASSWORD = 'yasin123@#';

const SHEET_NAME = 'keys';
const COLS = ['id', 'label', 'seconds', 'lifetime', 'created', 'deviceId', 'deviceName',
              'activated', 'expires', 'lastSeen', 'run', 'revoked', 'appVer', 'keyText'];
const NC = COLS.length;

/* ------------------------------------------------------------------ entry points */

// The app talks to the server with GET requests.
function doGet(e) {
  try {
    const p = (e && e.parameter) || {};
    if (String(p.a || '') === 'u_check') return out_(handleUpdateCheck_());   // app update check
    if (String(p.a || '').indexOf('r_') === 0) return out_(remote_(p));       // v2.30 remote inbox (+ v2.69 balance)
    return out_(app_(p));
  }
  catch (err) { return out_({ ok: false, code: 'error', msg: String(err) }); }
}

// keygen.html (admin) talks with POST + JSON.
function doPost(e) {
  // APK upload from keygen.html card 5 (must come before the JSON parsing)
  if (String(((e && e.parameter) || {}).a || '') === 'u_up') {
    try { return out_(handleUpdatePost_(e)); }
    catch (err) { return out_({ ok: false, code: 'error', msg: String(err) }); }
  }
  if (['r_push', 'r_xfer'].indexOf(String(((e && e.parameter) || {}).a || '')) >= 0) {          // v2.98: big chunks by POST (fewer calls for long lists); v2.99: r_xfer = pool transfer between users
    try {
      const q = {}; Object.keys(e.parameter).forEach(k => { q[k] = e.parameter[k]; });
      q.t = String((e.postData && e.postData.contents) || '');
      return out_(remote_(q));
    } catch (err) { return out_({ ok: false, msg: String(err) }); }
  }
  if (String(((e && e.parameter) || {}).a || '') === 'r_bulk') {          // v2.97: bulk status update from the admin phone
    try { const r = withLock_(() => sBulk_(e.parameter, String((e.postData && e.postData.contents) || ''))); cClear_(); return out_(r); }
    catch (err) { return out_({ ok: false, msg: String(err) }); }
  }
  let req;
  try { req = JSON.parse(e.postData.contents); }
  catch (err) { return out_({ ok: false, code: 'bad', msg: 'Bad request' }); }
  try { return out_(admin_(req)); }
  catch (err) { return out_({ ok: false, code: 'error', msg: String(err) }); }
}

function out_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

function withLock_(fn) {
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try { return fn(); } finally { lock.releaseLock(); }
}

/* ------------------------------------------------------------------ sheet helpers */

function sheet_() {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  let sh = ss.getSheetByName(SHEET_NAME);
  if (!sh) {
    sh = ss.insertSheet(SHEET_NAME);
    sh.getRange(1, 1, sh.getMaxRows(), NC).setNumberFormat('@');   // plain text: ids must never turn into numbers
    sh.appendRow(COLS);
    sh.setFrozenRows(1);
  }
  return sh;
}

function row2obj_(r, rowNo) {
  const s = i => (r[i] === undefined || r[i] === null) ? '' : String(r[i]);
  const n = i => { const x = Number(s(i)); return isFinite(x) ? x : 0; };
  return { row: rowNo, id: s(0), label: s(1), seconds: n(2), lifetime: s(3) === '1', created: n(4),
           deviceId: s(5), deviceName: s(6), activated: n(7), expires: n(8), lastSeen: n(9),
           run: s(10) === '1', revoked: s(11) === '1', appVer: s(12), keyText: s(13) };
}

function obj2row_(o) {
  return [o.id, o.label, o.seconds, o.lifetime ? '1' : '', o.created, o.deviceId, o.deviceName,
          o.activated, o.expires, o.lastSeen, o.run ? '1' : '', o.revoked ? '1' : '', o.appVer, o.keyText];
}

function load_(sh) {
  const v = sh.getDataRange().getValues();
  const out = [];
  for (let i = 1; i < v.length; i++) if (v[i][0] !== '' && v[i][0] !== undefined) out.push(row2obj_(v[i], i + 1));
  return out;
}

function save_(sh, o) { sh.getRange(o.row, 1, 1, NC).setValues([obj2row_(o)]); }

function find_(all, id) { for (const o of all) if (o.id === id) return o; return null; }

/* ------------------------------------------------------------------ app side (phones) */

function app_(p) {
  const a = String(p.a || '');
  if (a === '' || a === 'hello') return { ok: true, name: 'Email Pool license server' };
  const dev = String(p.d || '');
  if (!/^[0-9A-Za-z_-]{6,64}$/.test(dev)) return { ok: false, code: 'bad', msg: 'Bad device' };
  const name = String(p.n || '').slice(0, 60);
  const ver = String(p.v || '').slice(0, 20);
  const ids = String(p.k || '').split(',').filter(x => /^[0-9a-f]{12}$/.test(x)).slice(0, 12);
  if (!ids.length) return { ok: false, code: 'bad', msg: 'Bad key' };

  return withLock_(() => {
    const sh = sheet_();
    const all = load_(sh);
    const now = Date.now();

    if (a === 'act') {
      const k = find_(all, ids[0]);
      if (!k) return { ok: false, code: 'unknown', msg: 'This key is not valid', now: now };
      if (k.revoked) return { ok: false, code: 'revoked', msg: 'This key has been disabled', now: now };
      if (k.deviceId && k.deviceId !== dev)
        return { ok: false, code: 'other', msg: 'This key is already used on another device', now: now };

      if (!k.deviceId) {                                   // first activation -> lock to this phone
        const mine = all.filter(o => o.deviceId === dev && !o.revoked && o.id !== k.id);
        let exp;
        if (k.lifetime) {
          exp = -1;
        } else {
          if (mine.some(o => o.expires === -1))
            return { ok: false, code: 'life', msg: 'Lifetime access is already active on this device', now: now };
          let base = now;
          for (const o of mine) if (o.expires > base) base = o.expires;     // new time stacks on what is left
          exp = base + k.seconds * 1000;
        }
        k.deviceId = dev; k.deviceName = name; k.activated = now; k.expires = exp;
      }
      k.lastSeen = now; k.appVer = ver; if (name) k.deviceName = name;
      save_(sh, k);
      return { ok: true, code: 'ok', exp: k.expires, now: now };
    }

    if (a === 'ping') {
      const keys = {};
      for (const id of ids) {
        const k = find_(all, id);
        if (!k) { keys[id] = { st: 'gone' }; continue; }
        if (k.revoked) { keys[id] = { st: 'revoked' }; continue; }
        if (k.deviceId !== dev) { keys[id] = { st: 'other' }; continue; }
        k.lastSeen = now; k.run = String(p.r || '') === '1'; k.appVer = ver; if (name) k.deviceName = name;
        save_(sh, k);
        keys[id] = { st: 'ok', exp: k.expires };
      }
      return { ok: true, now: now, keys: keys };
    }

    // YES from the floating tool: save  email | yes | password | name  into the user's sheet.
    //   p.e = email, p.p = password, p.n = name set in the app
    if (a === 'yes') {
      const live = all.some(o => ids.indexOf(o.id) >= 0 && o.deviceId === dev && !o.revoked &&
                                 (o.expires === -1 || o.expires > now));
      if (!live) return { ok: false, code: 'nolic', msg: 'No active key on this device', now: now };

      const email = String(p.e || '').trim().toLowerCase();
      if (email.length > 200 || !/^[0-9a-z._%+'\-]+@[0-9a-z\-]+(\.[0-9a-z\-]+)*\.[a-z]{2,}$/.test(email))
        return { ok: false, code: 'bademail', msg: 'Bad email' };
      const pass = String(p.p || '').slice(0, 200);
      const who = String(p.n || '').trim().slice(0, 60);   // NOTE: for "yes", p.n is the name typed in the app
      const sid = String(p.s || '');
      if (!/^[0-9A-Za-z_-]{20,120}$/.test(sid)) return { ok: false, code: 'bad', msg: 'Bad sheet link' };
      const tab = String(p.t || '').slice(0, 80);

      let ss;
      try { ss = SpreadsheetApp.openById(sid); }
      catch (err) { return { ok: false, code: 'nosheet', msg: 'Cannot open that Google Sheet. Check the link, and that the Google account that owns this script can edit it' }; }
      const tsh = tab ? ss.getSheetByName(tab) : ss.getSheets()[0];
      if (!tsh) return { ok: false, code: 'notab', msg: 'Tab "' + tab + '" was not found in that sheet' };

      const last = tsh.getLastRow();
      if (last > 0 && tsh.getRange(1, 1, last, 1).createTextFinder(email).matchEntireCell(true).matchCase(false).findNext())
        return { ok: true, dup: true };                       // already saved (a retry) -> no duplicate row
      const rng = tsh.getRange(last + 1, 1, 1, 4);
      rng.setNumberFormat('@');                               // plain text, never a formula
      rng.setValues([[email, 'yes', pass, who]]);             // A = email | B = yes | C = password | D = name
      return { ok: true };
    }

    // CANCEL from the app (v2.92): remove every row of this email (column A) from the user's sheet.
    //   p.e = email, p.s = sheet id, p.t = tab name. Not found = fine (it was never written / already removed).
    if (a === 'yesdel') {
      const live2 = all.some(o => ids.indexOf(o.id) >= 0 && o.deviceId === dev && !o.revoked &&
                                  (o.expires === -1 || o.expires > now));
      if (!live2) return { ok: false, code: 'nolic', msg: 'No active key on this device', now: now };

      const email2 = String(p.e || '').trim().toLowerCase();
      if (!email2 || email2.length > 200) return { ok: false, code: 'bademail', msg: 'Bad email' };
      const sid2 = String(p.s || '');
      if (!/^[0-9A-Za-z_-]{20,120}$/.test(sid2)) return { ok: false, code: 'bad', msg: 'Bad sheet link' };
      const tab2 = String(p.t || '').slice(0, 80);

      let ss2;
      try { ss2 = SpreadsheetApp.openById(sid2); }
      catch (err) { return { ok: false, code: 'nosheet', msg: 'Cannot open that Google Sheet' }; }
      const tsh2 = tab2 ? ss2.getSheetByName(tab2) : ss2.getSheets()[0];
      if (!tsh2) return { ok: false, code: 'notab', msg: 'Tab "' + tab2 + '" was not found in that sheet' };

      const last2 = tsh2.getLastRow();
      let removed = 0;
      if (last2 > 0) {
        const col = tsh2.getRange(1, 1, last2, 1).getValues();
        for (let i = col.length - 1; i >= 0; i--) {                 // bottom up: row numbers stay valid
          if (String(col[i][0]).trim().toLowerCase() === email2) { tsh2.deleteRow(i + 1); removed++; }
        }
      }
      return { ok: true, removed: removed };
    }
    return { ok: false, code: 'bad', msg: 'Unknown action' };
  });
}

/* ------------------------------------------------------------------ remote inbox (v2.30)
 * Admin phone  -> r_users (list phones), r_push (send one chunk of lines to a phone),
 *                r_grant (give N days / lifetime to a phone, no key), r_revoke (remove access)
 * User phones  -> r_pull (register, get license state, download waiting chunks), r_ack (confirm saved -> delete from inbox)
 * The admin key typed in the app is the same as ADMIN_PASSWORD above.
 * Data lives in two extra tabs of this spreadsheet: "devices" and "inbox".
 */

const DEV_SHEET = 'devices';
const INBOX_SHEET = 'inbox';

function rSheet_(name, header) {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  let sh = ss.getSheetByName(name);
  if (!sh) {
    sh = ss.insertSheet(name);
    sh.getRange(1, 1, sh.getMaxRows(), header.length).setNumberFormat('@');   // plain text, never a formula
    sh.appendRow(header);
    sh.setFrozenRows(1);
  }
  return sh;
}

function rIsAdmin_(p) {
  return ADMIN_PASSWORD !== 'CHANGE_ME' && String(p.ak || '') === ADMIN_PASSWORD;
}

function remote_(p) {
  const a = String(p.a || '');
  // v2.96: chat does NOT wait for the global lock (that lock is held by every phone's r_pull) and uses a cache
  switch (a) {
    case 'r_cs':       return cSend_(p);       // phone: message to the admin
    case 'r_cg':       return cGet_(p);        // phone: the messages of this phone (both directions)
    case 'r_cthreads': return cThreads_(p);    // admin: every conversation with its unread count
    case 'r_cunread':  return cUnread_(p);     // admin: unread count + who wrote last (cached, very cheap)
    case 'r_cthread':  return cThread_(p);     // admin: one conversation (marks the phone's messages as read)
    case 'r_creply':   return cReply_(p);      // admin: reply to a phone
  }
  const runner = LOCKLESS_[a] ? (f => f()) : withLock_;       // v2.97: read-only actions never wait for the global lock
  const result = runner(() => {
    const now = Date.now();

    // ---------- user phone: register, get its license state + download what the admin sent
    if (a === 'r_pull') {
      const dev = String(p.d || '');
      if (!/^[0-9A-Za-z_-]{6,64}$/.test(dev)) return { ok: false, msg: 'Bad device' };
      const cache = CacheService.getScriptCache();
      let lic = null;
      const lc = cache.get('lic:' + dev);                  // keys / grants of this phone (cached 20 s)
      if (lc) { try { lic = JSON.parse(lc); } catch (e) { lic = null; } }
      if (!lic) {
        lic = load_(sheet_()).filter(k => k.deviceId === dev && !k.revoked).slice(0, 12).map(k => ({ id: k.id, exp: k.expires }));
        cache.put('lic:' + dev, JSON.stringify(lic), 20);
      }
      const mine = lic;

      const dname = String(p.n || '').slice(0, 60), dq = Number(p.q) || 0, dver = String(p.v || '').slice(0, 20);
      const dkey = dname + '|' + dq + '|' + dver;
      if (cache.get('ds:' + dev) !== dkey) {               // write the device row only when something changed, or once a minute
        const dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
        const dl = dsh.getLastRow();
        const rec = [dev, dname, now, dq, dver];
        let at = -1;
        if (dl > 1) {
          const ids = dsh.getRange(2, 1, dl - 1, 1).getValues();
          for (let i = 0; i < ids.length; i++) if (String(ids[i][0]) === dev) { at = i + 2; break; }
        }
        if (at > 0) dsh.getRange(at, 1, 1, 5).setValues([rec]);
        else if (dl < 3000) dsh.appendRow(rec);
        cache.put('ds:' + dev, dkey, 60);
      }

      const items = [];
      if (mine.length) {                                   // only phones with access get files
        const ib = rSheet_(INBOX_SHEET, ['id', 'device', 'text', 'ts']);
        const il = ib.getLastRow();
        if (il > 1) {
          const rows = ib.getRange(2, 1, il - 1, 3).getValues();
          for (let j = 0; j < rows.length && items.length < 20; j++)
            if (String(rows[j][1]) === dev) items.push({ id: String(rows[j][0]), t: String(rows[j][2]) });
        }
      }
      const out = { ok: true, now: now, items: items, lic: mine };
      const gc = mine.length ? gGet_() : null;                         // v2.100: host code + sheet link set by the admin
      if (gc && gc.v && String(gc.v) !== String(p.gv || '')) out.g = gc;
      const xo = xOrderTake_(dev);                                     // v2.101: a pending admin transfer/export order, if any
      if (xo) out.xo = xo;
      return out;
    }

    // ---------- user phone: it saved the chunks, delete them from the inbox
    if (a === 'r_ack') {
      const dev = String(p.d || '');
      const want = {};
      String(p.ids || '').split(',').forEach(x => { if (x) want[x] = true; });
      const ib = rSheet_(INBOX_SHEET, ['id', 'device', 'text', 'ts']);
      const il = ib.getLastRow();
      if (il > 1) {
        const rows = ib.getRange(2, 1, il - 1, 2).getValues();
        for (let i = rows.length - 1; i >= 0; i--)
          if (String(rows[i][1]) === dev && want[String(rows[i][0])]) ib.deleteRow(i + 2);
      }
      return { ok: true };
    }

    // ---------- admin: list of phones
    if (a === 'r_users') {
      if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
      const keys = load_(sheet_());
      const label = {};                                    // device id -> key label you gave in keygen.html
      const expOf = {};                                    // device id -> -1 lifetime | ms end time | missing = no access
      keys.forEach(k => {
        if (!k.deviceId || k.revoked) return;
        if (k.label && k.label.indexOf('Grant') !== 0 && !label[k.deviceId]) label[k.deviceId] = k.label;
        const cur = expOf[k.deviceId];
        if (k.expires === -1) expOf[k.deviceId] = -1;
        else if (cur !== -1 && (cur === undefined || k.expires > cur)) expOf[k.deviceId] = k.expires;
      });
      const pend = {};
      const ib = rSheet_(INBOX_SHEET, ['id', 'device', 'text', 'ts']);
      const il = ib.getLastRow();
      if (il > 1) ib.getRange(2, 2, il - 1, 1).getValues().forEach(r => { const d = String(r[0]); pend[d] = (pend[d] || 0) + 1; });
      const dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
      const dl = dsh.getLastRow();
      const users = [];
      if (dl > 1) {
        dsh.getRange(2, 1, dl - 1, 6).getValues().forEach(r => {
          const id = String(r[0]);
          const alias = String(r[5] || '');
          const nm = alias ? alias : (label[id] ? label[id] + ' • ' : '') + String(r[1]);
          users.push({ id: id, name: nm, seen: Number(r[2]) || 0, queue: Number(r[3]) || 0, pending: pend[id] || 0,
                       exp: expOf[id] === undefined ? 0 : expOf[id] });
        });
      }
      users.sort((x, y) => y.seen - x.seen);
      return { ok: true, now: now, users: users.slice(0, 200) };
    }

    // ---------- admin: add one chunk of lines to a phone's inbox
    if (a === 'r_push') {
      if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
      const dev = String(p.d || ''), t = String(p.t || '');
      if (!dev || !t) return { ok: false, msg: 'Missing device or text' };
      if (t.length > 6000) return { ok: false, msg: 'Chunk too big' };
      const dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
      const dl = dsh.getLastRow();
      let known = false;
      if (dl > 1) known = dsh.getRange(2, 1, dl - 1, 1).getValues().some(r => String(r[0]) === dev);
      if (!known) return { ok: false, msg: 'Unknown device' };
      const ib = rSheet_(INBOX_SHEET, ['id', 'device', 'text', 'ts']);
      if (ib.getLastRow() > 5000) return { ok: false, msg: 'Inbox is full - wait for phones to download' };
      ib.appendRow([Utilities.getUuid(), dev, t, now]);
      return { ok: true };
    }

    // ---------- admin: give access to a phone for N days (0 = lifetime), no key needed
    if (a === 'r_grant') {
      if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
      const dev = String(p.d || '');
      const days = Math.floor(Number(p.days));
      if (!/^[0-9A-Za-z_-]{6,64}$/.test(dev)) return { ok: false, msg: 'Bad device' };
      if (!(days >= 0 && days <= 3650)) return { ok: false, msg: 'Bad number of days' };
      const sh = sheet_();
      const all = load_(sh);
      const mine = all.filter(o => o.deviceId === dev && !o.revoked);
      let exp;
      if (days === 0) {
        exp = -1;
      } else {
        if (mine.some(o => o.expires === -1)) return { ok: false, msg: 'This phone already has lifetime access' };
        let base = now;
        for (const o of mine) if (o.expires > base) base = o.expires;          // new time stacks on what is left
        exp = base + days * 86400000;
      }
      let id;
      do { id = Utilities.getUuid().replace(/-/g, '').slice(0, 12); } while (all.some(o => o.id === id));
      let dname = '';
      const dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
      const dl = dsh.getLastRow();
      if (dl > 1) dsh.getRange(2, 1, dl - 1, 2).getValues().forEach(r => { if (String(r[0]) === dev) dname = String(r[1]); });
      const rng = sh.getRange(sh.getLastRow() + 1, 1, 1, NC);
      rng.setNumberFormat('@');
      rng.setValues([obj2row_({ id: id, label: days === 0 ? 'Grant lifetime' : 'Grant ' + days + 'd',
        seconds: days * 86400, lifetime: days === 0, created: now, deviceId: dev, deviceName: dname,
        activated: now, expires: exp, lastSeen: 0, run: false, revoked: false, appVer: '', keyText: '' })]);
      return { ok: true, exp: exp };
    }

    // ---------- admin: take all access away from a phone
    if (a === 'r_revoke') {
      if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
      const dev = String(p.d || '');
      const sh = sheet_();
      let n = 0;
      load_(sh).forEach(o => { if (o.deviceId === dev && !o.revoked) { o.revoked = true; save_(sh, o); n++; } });
      return { ok: true, revoked: n };
    }

    // ---------- v2.99: pool transfer between two user phones
    if (a === 'r_gset')   return gSet_(p, now);          // admin: host code + sheet link for ALL users
    if (a === 'r_gget')   return rIsAdmin_(p) ? { ok: true, g: gGet_() } : { ok: false, msg: 'Wrong admin key' };
    if (a === 'r_xusers') return xUsers_(p, now);       // phone: list of the other users it can send to
    if (a === 'r_xfer')   return xfer_(p, now);         // phone: send a chunk of its pool to another user
    if (a === 'r_xorder') return xOrder_(p);           // admin: queue a transfer/export order for a phone to carry out on its next check-in

    // ---------- NEW v2.69: mother accounts + claim + balance (code at the bottom of this file)
    switch (a) {
      case 'r_madd':     return rMAdd_(p);       // phone: a YES email = mother account, goes to the admin
      case 'r_mine':     return rMine_(p);       // phone: its mothers / claimed / balance
      case 'r_mlist':    return rMList_(p);      // admin: list of mother accounts
      case 'r_mclaim':   return rMClaim_(p);     // admin: claim one -> adds the amount to its owner's balance
      case 'r_munclaim': return rMUnclaim_(p);   // admin: undo a claim
      case 'r_mrate':    return rMRate_(p);      // admin: amount per claim
      case 'r_blist':    return rBList_(p);      // admin: every phone with earned / adjust / paid / balance
      case 'r_badj':     return rBAdj_(p);       // admin: add or subtract an amount
      case 'r_bpay':     return rBPay_(p);       // admin: pay out
      case 'r_bhist':    return rBHist_(p);      // admin: ledger of one phone
      case 'r_aall':     return rAAll_(p);       // admin: everything about every phone (admin page)
      case 'r_rename':   return rRename_(p);     // admin: give a phone your own name (empty = back to its own name)
      case 'r_slist':    return sList_(p);       // admin: all mother accounts with status (v2.71)
      case 'r_sset':     return sSet_(p);        // admin: change status pending / working / paid / rejected
      case 'r_smine':    return sMine_(p);       // phone: own accounts with status + balance
      case 'r_scancel':  return sCancel_(p);     // phone: owner cancels his own pending / working account (v2.87)
      case 'r_sremove':  return sRemove_(p);     // admin: remove a paid / rejected account from the admin list (v2.87)
      case 'r_sclear':   return sClear_(p);      // admin: CLEAR HISTORY - remove ALL paid / rejected accounts from the admin list at once
      case 'r_wreq':     return wReq_(p);        // phone: withdraw request (bKash / Nagad)
      case 'r_wmine':    return wMine_(p);       // phone: own withdraw requests + available balance
      case 'r_wcancel':  return wCancel_(p);     // phone: cancel an own pending request
      case 'r_wlist':    return wList_(p);       // admin: all withdraw requests
      case 'r_wset':     return wSet_(p);        // admin: mark paid / rejected
    }

    return { ok: false, msg: 'Unknown action' };
  });
  if (!LOCKLESS_[a]) cClear_();                                // a write happened: forget the cached totals / ledger
  return result;
}

const LOCKLESS_ = { r_gget: 1, r_xusers: 1, r_pull: 1, r_users: 1, r_mine: 1, r_mlist: 1, r_blist: 1, r_bhist: 1, r_aall: 1, r_slist: 1, r_smine: 1, r_wmine: 1, r_wlist: 1 };

function cClear_() { try { CacheService.getScriptCache().removeAll(['tot', 'led']); } catch (e) {} }

/* ------------------------------------------------------------------ admin side (keygen.html) */

function admin_(req) {
  if (ADMIN_PASSWORD === 'CHANGE_ME')
    return { ok: false, code: 'setup', msg: 'Set ADMIN_PASSWORD in the script first, then deploy a new version' };
  if (String(req.pw || '') !== ADMIN_PASSWORD) return { ok: false, code: 'auth', msg: 'Wrong password' };
  const a = String(req.a || '');
  const now = Date.now();

  return withLock_(() => {
    const sh = sheet_();
    if (a === 'auth') return { ok: true, now: now };

    if (a === 'list') {
      const keys = load_(sh).map(o => { delete o.row; return o; });
      return { ok: true, now: now, keys: keys };
    }

    if (a === 'reg') {
      const all = load_(sh);
      const seen = {}; all.forEach(o => { seen[o.id] = true; });
      const rows = [];
      for (const k of (req.keys || []).slice(0, 300)) {
        const id = String(k.id || '');
        if (!/^[0-9a-f]{12}$/.test(id) || seen[id]) continue;
        seen[id] = true;
        const secs = Math.max(0, Math.floor(Number(k.seconds) || 0));
        rows.push(obj2row_({ id: id, label: String(k.label || '').slice(0, 40), seconds: secs,
          lifetime: secs === 0, created: now, deviceId: '', deviceName: '', activated: 0, expires: 0,
          lastSeen: 0, run: false, revoked: false, appVer: '', keyText: String(k.key || '').slice(0, 200) }));
      }
      if (rows.length) {
        const rng = sh.getRange(sh.getLastRow() + 1, 1, rows.length, NC);
        rng.setNumberFormat('@');
        rng.setValues(rows);
      }
      return { ok: true, added: rows.length };
    }

    const all = load_(sh);
    const k = find_(all, String(req.id || ''));
    if (!k) return { ok: false, code: 'unknown', msg: 'Key not found' };

    if (a === 'revoke') { k.revoked = !!req.on; save_(sh, k); return { ok: true }; }

    if (a === 'unbind') {                                   // move the key to another phone, keeping the time left
      if (k.deviceId && !k.lifetime)                         // never hand back more than was originally granted
        k.seconds = Math.min(k.seconds, Math.max(0, Math.round((k.expires - now) / 1000)));
      k.deviceId = ''; k.deviceName = ''; k.activated = 0; k.expires = 0; k.lastSeen = 0; k.run = false;
      save_(sh, k);
      return { ok: true };
    }

    if (a === 'del') { sh.deleteRow(k.row); return { ok: true }; }
    return { ok: false, code: 'bad', msg: 'Unknown action' };
  });
}

/* ------------------------------------------------------------------ app updates
 * keygen.html card 5  ->  POST ?a=u_up&ak=..&code=..&name=..&notes=..&force=0|1   body = base64 APK
 * the app             ->  GET  ?a=u_check   returns {ok, code, name, notes, force, time, url}
 * The APK is stored in your Google Drive (link-shared); the old one is trashed on each new upload.
 * Run uSetup() once from the editor to allow Drive access, then Deploy a NEW version.
 */

function handleUpdatePost_(e) {
  const p = e.parameter || {};
  if (ADMIN_PASSWORD === 'CHANGE_ME' || String(p.ak || '') !== ADMIN_PASSWORD)
    return { ok: false, msg: 'Wrong admin key' };

  const code = Math.floor(Number(p.code));
  if (!(code >= 1)) return { ok: false, msg: 'Bad versionCode' };

  const props = PropertiesService.getScriptProperties();
  const oldCode = Number(props.getProperty('u_code') || 0);
  if (code < oldCode)                                   // same code allowed = re-upload / fix the same version
    return { ok: false, msg: 'versionCode must not be lower than the current one (' + oldCode + ')' };

  const b64 = String((e.postData && e.postData.contents) || '');
  if (b64.length < 1000) return { ok: false, msg: 'APK data missing or too small' };

  let blob;
  try {
    blob = Utilities.newBlob(Utilities.base64Decode(b64), 'application/vnd.android.package-archive',
                             'email-pool-' + code + '.apk');
  } catch (err) { return { ok: false, msg: 'APK data is not valid' }; }

  const file = DriveApp.createFile(blob);
  try { file.setSharing(DriveApp.Access.ANYONE_WITH_LINK, DriveApp.Permission.VIEW); } catch (err) {}
  if (file.getSharingAccess() !== DriveApp.Access.ANYONE_WITH_LINK && file.getSharingAccess() !== DriveApp.Access.ANYONE) {
    file.setTrashed(true);
    return { ok: false, msg: 'Your Google account does not allow "anyone with the link" sharing (Workspace policy). Use a normal @gmail.com account for this script.' };
  }

  const oldId = props.getProperty('u_file');
  if (oldId) { try { DriveApp.getFileById(oldId).setTrashed(true); } catch (err) {} }

  props.setProperties({
    u_code: String(code),
    u_name: String(p.name || '').slice(0, 30),
    u_notes: String(p.notes || '').slice(0, 300),
    u_force: p.force === '1' ? '1' : '0',
    u_file: file.getId(),
    u_time: String(Date.now())
  });
  return { ok: true, code: code };
}

function handleUpdateCheck_() {
  const pr = PropertiesService.getScriptProperties();
  const code = Number(pr.getProperty('u_code') || 0);
  if (!code) return { ok: true, code: 0 };
  return { ok: true, code: code, name: pr.getProperty('u_name') || '', notes: pr.getProperty('u_notes') || '',
           force: pr.getProperty('u_force') === '1', time: Number(pr.getProperty('u_time') || 0),
           url: 'https://drive.usercontent.google.com/download?id=' + pr.getProperty('u_file') + '&export=download&confirm=t' };
}

// Run this ONCE from the editor (Run > uSetup) to grant Drive permission.
function uSetup() {
  const f = DriveApp.createFile('uSetup-test.txt', 'ok');
  f.setTrashed(true);
  Logger.log('Drive access OK');
}

/* ------------------------------------------------------------------ v2.69 helper */
function rSS_() { return SpreadsheetApp.getActiveSpreadsheet(); }

// ---------------------------------------------------------------- mother accounts + claim / balance
// Sheet "mothers" (created automatically):  A email | B password | C name | D device | E ts | F claimed | G amount | H claimedTs
// (the case lines are already added inside remote_() above)

function rMS_(ss) {
  var sh = ss.getSheetByName('mothers');
  if (!sh) {
    sh = ss.insertSheet('mothers');
    sh.appendRow(['email', 'password', 'name', 'device', 'ts', 'claimed', 'amount', 'claimedTs']);
    sh.getRange('A:D').setNumberFormat('@');   // plain text, so nothing is treated as a formula
  }
  return sh;
}

function rMRateGet_() {
  return Number(PropertiesService.getScriptProperties().getProperty('M_RATE')) || 0;
}

/** Phone: one YES email (name, email, password). Same email twice is ignored. */
function rMAdd_(p) {
  var email = String(p.e || '').trim().toLowerCase();
  var d = String(p.d || '');
  if (!email || email.indexOf('@') < 1) return {ok: false, code: 'bademail', msg: 'No email'};
  if (!d) return {ok: false, msg: 'No device'};
  var sh = rMS_(rSS_());
  var last = sh.getLastRow();
  if (last > 1) {
    var col = sh.getRange(2, 1, last - 1, 1).getValues();
    for (var i = 0; i < col.length; i++) {
      if (String(col[i][0]).trim().toLowerCase() === email) return {ok: true, dup: true};
    }
  }
  var done = rLedger_();
  for (var j = 0; j < done.length; j++) {
    if (done[j].t === 'claim' && done[j].n.trim().toLowerCase() === email) return {ok: true, dup: true};   // claimed + removed before
  }
  sh.appendRow([email, String(p.p || ''), String(p.n || ''), d, Date.now(), '', 0, '']);
  return {ok: true};
}

/** Phone: its own totals. balance = earned (claimed mothers) + adjustments - payouts. */
function rMine_(p) {
  var d = String(p.d || '');
  var t = rTotals_()[d] || rZero_();
  var hist = rLedger_().filter(function (r) { return r.d === d; }).slice(-15).reverse();
  return {ok: true, total: t.total, claimed: t.claimed, earned: t.earned, adj: t.adj, paid: t.paid,
          balance: t.earned + t.adj - t.paid, hist: hist};
}

/** Admin: newest first (max 300). */
function rMList_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var sh = rMS_(rSS_());
  var last = sh.getLastRow();
  var rows = last > 1 ? sh.getRange(2, 1, last - 1, 8).getValues() : [];
  var total = rows.length, claimed = 0;
  var items = rows.map(function (r) {
    var c = String(r[5]) === 'yes';
    if (c) claimed++;
    return {e: String(r[0]), p: String(r[1]), n: String(r[2]), d: String(r[3]),
            ts: Number(r[4]) || 0, c: c, a: Number(r[6]) || 0};
  });
  items.sort(function (a, b) { return b.ts - a.ts; });
  var done = rLedger_().filter(function (l) { return l.t === 'claim'; }).length;
  return {ok: true, rate: rMRateGet_(), total: total, claimed: claimed, done: done, items: items.slice(0, 300)};
}

/** Admin: claim one mother account.
 *  The amount (typed, or the current rate) is added to its owner's balance as a "claim" line in the ledger,
 *  then the account is REMOVED from the "mothers" tab (a copy is kept in the "claimed_archive" tab). */
function rMClaim_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var email = String(p.e || '').trim().toLowerCase();
  var ss = rSS_();
  var sh = rMS_(ss);
  var last = sh.getLastRow();
  if (last < 2) return {ok: false, msg: 'Not found'};
  var col = sh.getRange(2, 1, last - 1, 1).getValues();
  for (var i = 0; i < col.length; i++) {
    if (String(col[i][0]).trim().toLowerCase() !== email) continue;
    var row = i + 2;
    var r = sh.getRange(row, 1, 1, 8).getValues()[0];
    var amount;
    if (String(r[5]) === 'yes') {                    // claimed by an older version: keep its amount, just move it out
      amount = Number(r[6]) || 0;
    } else {
      amount = rMRateGet_();
      if (String(p.v || '') !== '') {                // admin typed an amount for this one claim
        var cv = Number(p.v);
        if (isNaN(cv) || cv < 0 || cv > 1000000) return {ok: false, msg: 'Bad amount'};
        amount = cv;
      }
    }
    var dev = String(r[3]), now = Date.now();
    rLS_(ss).appendRow([now, dev, 'claim', amount, email]);                               // balance + (earned)
    rCS_(ss).appendRow([String(r[0]), String(r[1]), String(r[2]), dev, r[4], amount, now]); // archive copy
    sh.deleteRow(row);                                                                    // gone from the list
    return {ok: true, amount: amount, removed: true, d: dev};
  }
  return {ok: false, msg: 'Not found'};
}

function rCS_(ss) {
  var sh = ss.getSheetByName('claimed_archive');
  if (!sh) {
    sh = ss.insertSheet('claimed_archive');
    sh.appendRow(['email', 'password', 'name', 'device', 'ts', 'amount', 'claimedTs']);
    sh.getRange('A:D').setNumberFormat('@');
  }
  return sh;
}

/** Admin: amount added to the owner's balance for each claim from now on. */
function rMRate_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var v = Number(p.v);
  if (isNaN(v) || v < 0 || v > 1000000) return {ok: false, msg: 'Bad amount'};
  PropertiesService.getScriptProperties().setProperty('M_RATE', String(v));
  return {ok: true, rate: v};
}


/** Admin: undo an OLD-style claim (new claims are removed from the list; use Subtract on the Users tab to take balance back). */
function rMUnclaim_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var email = String(p.e || '').trim().toLowerCase();
  var sh = rMS_(rSS_());
  var last = sh.getLastRow();
  if (last < 2) return {ok: false, msg: 'Not found'};
  var col = sh.getRange(2, 1, last - 1, 1).getValues();
  for (var i = 0; i < col.length; i++) {
    if (String(col[i][0]).trim().toLowerCase() !== email) continue;
    sh.getRange(i + 2, 6, 1, 3).setValues([['', 0, '']]);
    return {ok: true};
  }
  return {ok: false, msg: 'Not found'};
}

// ---------------------------------------------------------------- balance ledger
// Sheet "ledger" (auto-created):  A ts | B device | C type (adj / pay) | D amount | E note
//   adj = admin adds (+) or subtracts (-) an amount, pay = admin paid the phone out (reduces the balance)
// balance = sum of claimed mother amounts + sum(adj) - sum(pay)

function rLS_(ss) {
  var sh = ss.getSheetByName('ledger');
  if (!sh) {
    sh = ss.insertSheet('ledger');
    sh.appendRow(['ts', 'device', 'type', 'amount', 'note']);
    sh.getRange('B:B').setNumberFormat('@');
    sh.getRange('E:E').setNumberFormat('@');
  }
  return sh;
}

function rZero_() { return {total: 0, claimed: 0, earned: 0, adj: 0, paid: 0}; }

function rLedger_() {
  var cc = CacheService.getScriptCache(), hit = cc.get('led');
  if (hit) { try { return JSON.parse(hit); } catch (e) {} }
  var out = rLedgerRead_();
  try { cc.put('led', JSON.stringify(out), 20); } catch (e) {}
  return out;
}

function rLedgerRead_() {
  var sh = rLS_(rSS_());
  var last = sh.getLastRow();
  var rows = last > 1 ? sh.getRange(2, 1, last - 1, 5).getValues() : [];
  return rows.map(function (r) {
    return {ts: Number(r[0]) || 0, d: String(r[1]), t: String(r[2]), a: Number(r[3]) || 0, n: String(r[4] || '')};
  });
}

/** {deviceId: {total, claimed, earned, adj, paid}}
 *  - mothers rows: counted as total; "claimed" = status paid (or old F='yes', whose amount is added from column G)
 *  - ledger "claim" lines: always change earned; they only add to total/claimed when the account is NOT in the
 *    mothers tab any more (old-style claim that removed the row). Status "paid" lines (row stays) and "undo" lines
 *    are not counted again. */
function rTotals_() {
  var cc = CacheService.getScriptCache(), hit = cc.get('tot');
  if (hit) { try { return JSON.parse(hit); } catch (e) {} }
  var m = rTotalsCalc_();
  try { cc.put('tot', JSON.stringify(m), 20); } catch (e) {}
  return m;
}

function rTotalsCalc_() {
  var map = {};
  function g(d) { return map[d] || (map[d] = rZero_()); }
  var ms = rMS_(rSS_());
  var last = ms.getLastRow();
  var inSheet = {};
  if (last > 1) {
    ms.getRange(2, 1, last - 1, 9).getValues().forEach(function (r) {
      inSheet[String(r[0]).trim().toLowerCase()] = 1;
      var t = g(String(r[3]));
      t.total++;
      var st = String(r[8]);
      if (String(r[5]) === 'yes' && !st) { t.claimed++; t.earned += Number(r[6]) || 0; }   // old-style, no status yet
      else if (st === 'paid') t.claimed++;                             // status paid: money is in the ledger
    });
  }
  rLedger_().forEach(function (l) {
    var t = g(l.d);
    if (l.t === 'adj') t.adj += l.a;
    else if (l.t === 'pay') t.paid += l.a;
    else if (l.t === 'claim') {
      t.earned += l.a;
      var em = l.n.trim().toLowerCase();
      if (l.a >= 0 && em.indexOf('undo ') !== 0 && !inSheet[em]) { t.total++; t.claimed++; }   // claimed + removed mother account
    }
  });
  return map;
}

/** Admin: every phone with its numbers, biggest balance first. */
function rBList_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var tot = rTotals_();
  var names = {};
  var dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
  var dl = dsh.getLastRow();
  var real = {};
  if (dl > 1) dsh.getRange(2, 1, dl - 1, 6).getValues().forEach(function (r) {
    real[String(r[0])] = String(r[1]);
    names[String(r[0])] = String(r[5] || '') || String(r[1]);   // your own name (column F) wins over the phone's name
  });
  var ids = {};
  Object.keys(tot).forEach(function (k) { ids[k] = 1; });
  Object.keys(names).forEach(function (k) { ids[k] = 1; });
  var items = Object.keys(ids).map(function (id) {
    var t = tot[id] || rZero_();
    return {id: id, name: names[id] || '', real: real[id] || '', total: t.total, claimed: t.claimed, earned: t.earned,
            adj: t.adj, paid: t.paid, balance: t.earned + t.adj - t.paid};
  });
  items.sort(function (a, b) { return b.balance - a.balance; });
  var sum = 0, paid = 0;
  items.forEach(function (i) { sum += i.balance; paid += i.paid; });
  return {ok: true, rate: rMRateGet_(), owed: sum, paid: paid, items: items.slice(0, 300)};
}

/** Admin: +/- amount on one phone (v may be negative). */
function rBAdj_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var d = String(p.d || ''), v = Number(p.v);
  if (!d) return {ok: false, msg: 'No phone'};
  if (isNaN(v) || v === 0 || Math.abs(v) > 1000000) return {ok: false, msg: 'Bad amount'};
  rLS_(rSS_()).appendRow([Date.now(), d, 'adj', v, String(p.note || '').substring(0, 80)]);
  cClear_();
  var t = rTotals_()[d] || rZero_();
  return {ok: true, balance: t.earned + t.adj - t.paid};
}

/** Admin: pay out v (> 0) to a phone. Cannot be more than its balance. */
function rBPay_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var d = String(p.d || ''), v = Number(p.v);
  if (!d) return {ok: false, msg: 'No phone'};
  if (isNaN(v) || v <= 0 || v > 1000000) return {ok: false, msg: 'Bad amount'};
  var t = rTotals_()[d] || rZero_();
  var bal = t.earned + t.adj - t.paid;
  if (v > bal + 0.0001) return {ok: false, msg: 'More than the balance (' + bal + ')'};
  rLS_(rSS_()).appendRow([Date.now(), d, 'pay', v, String(p.note || '').substring(0, 80)]);
  return {ok: true, balance: bal - v};
}

/** Admin: ledger of one phone, newest first (max 50). */
function rBHist_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var d = String(p.d || '');
  var hist = rLedger_().filter(function (r) { return r.d === d; }).slice(-50).reverse();
  return {ok: true, d: d, hist: hist};
}

/** Admin: your own name for a phone. Stored in column F ("alias") of the devices tab; the phone never overwrites it. */
function rRename_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var d = String(p.d || ''), nm = String(p.name || '').trim().substring(0, 60);
  if (!d) return {ok: false, msg: 'No phone'};
  var sh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
  var last = sh.getLastRow();
  if (last < 2) return {ok: false, msg: 'Unknown device'};
  var ids = sh.getRange(2, 1, last - 1, 1).getValues();
  for (var i = 0; i < ids.length; i++) {
    if (String(ids[i][0]) !== d) continue;
    if (!String(sh.getRange(1, 6).getValue())) sh.getRange(1, 6).setValue('alias');
    var c = sh.getRange(i + 2, 6);
    c.setNumberFormat('@');
    c.setValue(nm);
    return {ok: true, name: nm};
  }
  return {ok: false, msg: 'Unknown device'};
}


/** Admin page: ONE call with everything about every phone (access, queue, last seen, mothers, balance). */
function rAAll_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var now = Date.now();
  var tot = rTotals_();
  var label = {}, expOf = {};
  load_(sheet_()).forEach(function (k) {
    if (!k.deviceId || k.revoked) return;
    if (k.label && k.label.indexOf('Grant') !== 0 && !label[k.deviceId]) label[k.deviceId] = k.label;
    var cur = expOf[k.deviceId];
    if (k.expires === -1) expOf[k.deviceId] = -1;
    else if (cur !== -1 && (cur === undefined || k.expires > cur)) expOf[k.deviceId] = k.expires;
  });
  var pend = {};
  var ib = rSheet_(INBOX_SHEET, ['id', 'device', 'text', 'ts']);
  var il = ib.getLastRow();
  if (il > 1) ib.getRange(2, 2, il - 1, 1).getValues().forEach(function (r) { var d = String(r[0]); pend[d] = (pend[d] || 0) + 1; });
  var dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
  var dl = dsh.getLastRow();
  var items = [], seen = {};
  function mk(id, real, alias, ls, q, ver) {
    var t = tot[id] || rZero_();
    return {id: id, name: alias || real || '', real: real || '', alias: alias || '', label: label[id] || '',
            seen: ls || 0, queue: q || 0, ver: ver || '', pending: pend[id] || 0,
            exp: expOf[id] === undefined ? 0 : expOf[id],
            total: t.total, claimed: t.claimed, earned: t.earned, adj: t.adj, paid: t.paid,
            balance: t.earned + t.adj - t.paid};
  }
  if (dl > 1) dsh.getRange(2, 1, dl - 1, 6).getValues().forEach(function (r) {
    var id = String(r[0]); seen[id] = 1;
    items.push(mk(id, String(r[1]), String(r[5] || ''), Number(r[2]) || 0, Number(r[3]) || 0, String(r[4])));
  });
  Object.keys(tot).forEach(function (id) { if (!seen[id]) items.push(mk(id, '', '', 0, 0, '')); });
  items.sort(function (a, b) { return b.seen - a.seen; });
  var owed = 0, paid = 0;
  items.forEach(function (i) { owed += i.balance; paid += i.paid; });
  return {ok: true, now: now, rate: rMRateGet_(), owed: owed, paid: paid, items: items.slice(0, 300)};
}

/* ================================================================== v2.71 mother account STATUS
 * pending -> working -> paid | rejected. Only the admin changes it. Sheet "mothers" gets I status | J reason | K statusTs.
 */
var S_VALID_ = {pending: 1, working: 1, paid: 1, rejected: 1};

function sSheet_() {
  var sh = rMS_(rSS_());
  var cc = CacheService.getScriptCache();
  if (!cc.get('sh12')) {
    if (String(sh.getRange(1, 12).getValue()) !== 'removed') sh.getRange(1, 9, 1, 4).setValues([['status', 'reason', 'statusTs', 'removed']]);
    cc.put('sh12', '1', 21600);
  }
  return sh;
}

function sNorm_(v) {
  v = String(v || '').toLowerCase();
  if (v === 'yes') return 'paid';            // old "claimed" rows
  return S_VALID_[v] ? v : 'pending';
}

function sRows_(sh) {
  var last = sh.getLastRow();
  if (last < 2) return [];
  return sh.getRange(2, 1, last - 1, 12).getValues();
}

/** Admin: every mother account (newest first, max 500) + counters. */
function sList_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var rows = sRows_(sSheet_()).filter(function (r) { return String(r[11]) !== 'removed'; });   // removed = hidden from the admin
  var cnt = {pending: 0, working: 0, paid: 0, rejected: 0};
  var items = rows.map(function (r) {
    var st = String(r[8]) ? sNorm_(r[8]) : sNorm_(r[5]);
    cnt[st]++;
    return {e: String(r[0]), p: String(r[1]), n: String(r[2]), d: String(r[3]), ts: Number(r[4]) || 0,
            s: st, a: Number(r[6]) || 0, r: String(r[9] || ''), st: Number(r[10]) || Number(r[7]) || 0};
  });
  items.sort(function (a, b) { return b.ts - a.ts; });
  return {ok: true, rate: rMRateGet_(), total: rows.length, cnt: cnt, items: items.slice(0, 500)};
}

/**
 * Admin: p.e = email, p.s = pending | working | paid | rejected,
 *        p.v = amount (only for paid, empty = current rate), p.r = reason (required for rejected).
 */
function sSet_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var email = String(p.e || '').trim().toLowerCase();
  var ns = String(p.s || '').toLowerCase();
  if (!S_VALID_[ns]) return {ok: false, msg: 'Bad status'};
  var reason = String(p.r || '').trim().substring(0, 200);
  if (ns === 'rejected' && !reason) return {ok: false, msg: 'Type the reject reason'};

  var sh = sSheet_();
  var rows = sRows_(sh);
  for (var i = 0; i < rows.length; i++) {
    var r = rows[i];
    if (String(r[0]).trim().toLowerCase() !== email) continue;
    var row = i + 2, d = String(r[3]);
    var old = String(r[8]) ? sNorm_(r[8]) : sNorm_(r[5]);
    if (old === 'paid' || old === 'rejected') return {ok: false, msg: old.charAt(0).toUpperCase() + old.slice(1) + ' is final - it can only be removed'};
    var oldAmt = Number(r[6]) || 0;
    var amount = oldAmt;
    var now = Date.now();
    var led = rLS_(rSS_());

    if (old === 'paid' && ns !== 'paid') {                 // take the money back
      // old-style paid row (no status yet): its money is counted from columns F/G, which are cleared below,
      // so no ledger line is needed (it would take the amount back twice)
      if (String(r[8])) led.appendRow([now, d, 'claim', -oldAmt, ('undo ' + email).substring(0, 80)]);
      amount = 0;
    }
    if (ns === 'paid' && old !== 'paid') {                 // credit the owner
      amount = rMRateGet_();
      if (String(p.v || '') !== '') {
        var cv = Number(p.v);
        if (isNaN(cv) || cv < 0 || cv > 1000000) return {ok: false, msg: 'Bad amount'};
        amount = cv;
      }
      led.appendRow([now, d, 'claim', amount, email.substring(0, 80)]);
    }
    // F (claimed) stays empty on purpose: the money is counted through the ledger line above
    sh.getRange(row, 6, 1, 3).setValues([['', amount, ns === 'paid' ? now : '']]);
    sh.getRange(row, 9, 1, 3).setValues([[ns, ns === 'rejected' ? reason : '', now]]);
    return {ok: true, e: email, d: d, s: ns, a: amount, r: ns === 'rejected' ? reason : ''};
  }
  return {ok: false, msg: 'Not found'};
}

/** Phone: own accounts with status + the balance numbers. */
function sMine_(p) {
  var d = String(p.d || '');
  if (!d) return {ok: false, msg: 'No device'};
  var cnt = {pending: 0, working: 0, paid: 0, rejected: 0};
  var items = [];
  sRows_(sSheet_()).forEach(function (r) {
    if (String(r[3]) !== d) return;
    var st = String(r[8]) ? sNorm_(r[8]) : sNorm_(r[5]);
    cnt[st]++;
    items.push({e: String(r[0]), s: st, a: st === 'paid' ? (Number(r[6]) || 0) : 0, r: String(r[9] || ''),
                ts: Number(r[4]) || 0, st: Number(r[10]) || Number(r[7]) || 0});
  });
  items.sort(function (a, b) { return b.ts - a.ts; });
  var t = rTotals_()[d] || rZero_();
  var hist = rLedger_().filter(function (x) { return x.d === d; }).slice(-30).reverse();
  return {ok: true, cnt: cnt, items: items.slice(0, 300), earned: t.earned, adj: t.adj, paid: t.paid,
          balance: t.earned + t.adj - t.paid, hist: hist, now: Date.now()};
}

/**
 * Phone: the owner cancels his own account (p.d = device, p.e = email). Only while it is pending / working:
 * once it is PAID or REJECTED it is final. The row is deleted, so the email can be sent again later.
 */
function sCancel_(p) {
  var d = String(p.d || '');
  var email = String(p.e || '').trim().toLowerCase();
  if (!d || !email) return {ok: false, msg: 'Bad request'};
  var sh = sSheet_();
  var rows = sRows_(sh);
  for (var i = 0; i < rows.length; i++) {
    var r = rows[i];
    if (String(r[0]).trim().toLowerCase() !== email || String(r[3]) !== d) continue;
    var st = String(r[8]) ? sNorm_(r[8]) : sNorm_(r[5]);
    if (st === 'paid') return {ok: false, code: 'final', msg: 'Already paid - cannot be cancelled'};
    if (st === 'rejected') return {ok: false, code: 'final', msg: 'Already rejected - cannot be cancelled'};
    sh.deleteRow(i + 2);
    return {ok: true, e: email};
  }
  return {ok: true, e: email, gone: true};          // not on the server (never arrived / already cancelled)
}

/** Admin: take a PAID or REJECTED account off the admin list (p.e = email). Balance and the owner's history are not touched. */
function sRemove_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var email = String(p.e || '').trim().toLowerCase();
  var sh = sSheet_();
  var rows = sRows_(sh);
  for (var i = 0; i < rows.length; i++) {
    var r = rows[i];
    if (String(r[0]).trim().toLowerCase() !== email) continue;
    var st = String(r[8]) ? sNorm_(r[8]) : sNorm_(r[5]);
    if (st !== 'paid' && st !== 'rejected') return {ok: false, msg: 'Only Paid or Rejected accounts can be removed'};
    sh.getRange(i + 2, 12).setValue('removed');
    return {ok: true, e: email};
  }
  return {ok: false, msg: 'Not found'};
}


/**
 * Admin: CLEAR HISTORY. Hides every PAID and/or REJECTED account from the admin list in one pass.
 * p.w = 'paid' | 'rejected' | 'both' (default both).
 * Only hides (column L = 'removed'): balances, the ledger and the owners' own history stay untouched.
 */
function sClear_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var w = String(p.w || 'both').toLowerCase();
  if (w !== 'paid' && w !== 'rejected' && w !== 'both') return {ok: false, msg: 'Bad option'};
  var sh = sSheet_();
  var rows = sRows_(sh);
  if (!rows.length) return {ok: true, n: 0, paid: 0, rejected: 0};
  var col = [], np = 0, nr = 0;
  rows.forEach(function (r) {
    var cur = String(r[11]);
    if (cur !== 'removed') {
      var st = String(r[8]) ? sNorm_(r[8]) : sNorm_(r[5]);
      if (st === 'paid' && (w === 'paid' || w === 'both')) { cur = 'removed'; np++; }
      else if (st === 'rejected' && (w === 'rejected' || w === 'both')) { cur = 'removed'; nr++; }
    }
    col.push([cur]);
  });
  if (np + nr) sh.getRange(2, 12, col.length, 1).setValues(col);
  return {ok: true, n: np + nr, paid: np, rejected: nr};
}


/* ================================================================== v2.96 CHAT: user <-> admin messages (fast)
 * Sheet "chat" (auto-created):  A id | B device | C from ('u' = user, 'a' = admin) | D text | E ts | F read ('1' = admin has read a user message)
 * v2.96: no global lock, CacheService makes the 6-second polling nearly free, only the last CHAT_TAIL rows are read,
 *        every phone gets its own short ID (shown as  Name #ABC123  to the admin).
 */
const CHAT_SHEET = 'chat';
const CHAT_HDR = ['id', 'device', 'from', 'text', 'ts', 'read'];
const CHAT_MAXLEN = 500;
const CHAT_TAIL = 3000;

function cSheet_() { return rSheet_(CHAT_SHEET, CHAT_HDR); }
function cCache_() { return CacheService.getScriptCache(); }

function cDev_(p) {
  const d = String(p.d || '');
  return /^[0-9A-Za-z_-]{6,64}$/.test(d) ? d : '';
}

/** Short unique ID of a phone (last 6 characters of its device id). */
function cShort_(d) { return String(d).slice(-6).toUpperCase(); }

function cAll_() {
  const sh = cSheet_();
  const last = sh.getLastRow();
  if (last < 2) return { sh: sh, start: 2, rows: [] };
  const start = Math.max(2, last - CHAT_TAIL + 1);
  return { sh: sh, start: start, rows: sh.getRange(start, 1, last - start + 1, 6).getValues() };
}

function cMsg_(r) { return { i: String(r[0]), f: String(r[2]), t: String(r[3]), ts: Number(r[4]) || 0 }; }

function cAdd_(dev, from, text) {
  const lock = LockService.getDocumentLock();               // own lock: never waits for the r_pull traffic
  lock.waitLock(8000);
  let ts;
  try {
    const sh = cSheet_();
    if (sh.getLastRow() > 20000) return false;
    ts = Date.now();
    const rng = sh.getRange(sh.getLastRow() + 1, 1, 1, 6);
    rng.setNumberFormat('@');
    rng.setValues([[Utilities.getUuid(), dev, from, text, ts, '']]);
  } finally { lock.releaseLock(); }
  const c = cCache_();
  c.put('cl:' + dev, String(ts), 21600);                    // newest message time of this phone
  c.remove('ct');
  if (from === 'u') c.remove('cu');                         // admin unread summary is stale now
  return true;
}

/** Phone: one message to the admin. */
function cSend_(p) {
  const d = cDev_(p);
  if (!d) return { ok: false, msg: 'Bad device' };
  const t = String(p.t || '').trim().slice(0, CHAT_MAXLEN);
  if (!t) return { ok: false, msg: 'Empty message' };
  const now = Date.now();
  let recent = 0;                                           // at most 20 messages per phone per 10 minutes
  cAll_().rows.forEach(r => { if (String(r[1]) === d && String(r[2]) === 'u' && now - (Number(r[4]) || 0) < 600000) recent++; });
  if (recent >= 20) return { ok: false, msg: 'Too many messages - wait a few minutes' };
  if (!cAdd_(d, 'u', t)) return { ok: false, msg: 'Chat is full' };
  return { ok: true, now: Date.now() };
}

/** Phone: this phone's conversation. s = only messages newer than this timestamp (0 = the last 100). */
function cGet_(p) {
  const d = cDev_(p);
  if (!d) return { ok: false, msg: 'Bad device' };
  const s = Number(p.s) || 0;
  const cache = cCache_();
  if (s > 0) {                                              // the 6-second poll: answered from the cache, no sheet read
    const L = cache.get('cl:' + d);
    if (L !== null && Number(L) <= s) return { ok: true, now: Date.now(), items: [] };
  }
  let newest = 0;
  const items = [];
  cAll_().rows.forEach(r => {
    if (String(r[1]) !== d) return;
    const ts = Number(r[4]) || 0;
    if (ts > newest) newest = ts;
    if (ts > s) items.push(cMsg_(r));
  });
  cache.put('cl:' + d, String(newest), 21600);
  items.sort((a, b) => a.ts - b.ts);
  return { ok: true, now: Date.now(), items: items.slice(-100) };
}

/** device id -> "Name #ID" (the name you gave in Admin > Rename wins over the phone's own name). */
function cNames_() {
  const names = {};
  const dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
  const dl = dsh.getLastRow();
  if (dl > 1) dsh.getRange(2, 1, dl - 1, 6).getValues().forEach(r => {
    const nm = String(r[5] || '') || String(r[1] || '');
    names[String(r[0])] = nm;
  });
  return names;
}

function cLabel_(names, d) {
  const nm = names[d] || '';
  return (nm ? nm + ' ' : '') + '#' + cShort_(d);
}

/** Admin: how many user messages are unread, who wrote the newest one and what it says (cached). */
function cUnread_(p) {
  if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
  const cache = cCache_();
  const hit = cache.get('cu');
  if (hit) { try { return JSON.parse(hit); } catch (e) {} }
  let n = 0, last = 0, ld = '', lt = '';
  const senders = {};
  cAll_().rows.forEach(r => {
    if (String(r[2]) === 'u' && String(r[5]) !== '1') {
      n++; senders[String(r[1])] = 1;
      const ts = Number(r[4]) || 0;
      if (ts >= last) { last = ts; ld = String(r[1]); lt = String(r[3]).slice(0, 100); }
    }
  });
  const res = { ok: true, unread: n, last: last, who: Object.keys(senders).length, d: ld, id: ld ? cShort_(ld) : '',
                name: ld ? cLabel_(cNames_(), ld) : '', t: lt };
  cache.put('cu', JSON.stringify(res), 600);
  return res;
}

/** Admin: conversations, newest activity first. */
function cThreads_(p) {
  if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
  const cc = cCache_(), hit = cc.get('ct');
  if (hit) { try { return JSON.parse(hit); } catch (e) {} }
  const names = cNames_(), map = {};
  cAll_().rows.forEach(r => {
    const d = String(r[1]);
    const m = map[d] || (map[d] = { d: d, id: cShort_(d), name: cLabel_(names, d), unread: 0, ts: 0, t: '', f: '' });
    const ts = Number(r[4]) || 0;
    if (String(r[2]) === 'u' && String(r[5]) !== '1') m.unread++;
    if (ts >= m.ts) { m.ts = ts; m.t = String(r[3]).slice(0, 80); m.f = String(r[2]); }
  });
  const items = Object.keys(map).map(k => map[k]);
  items.sort((a, b) => (b.unread > 0) - (a.unread > 0) || b.ts - a.ts);
  const res = { ok: true, now: Date.now(), items: items.slice(0, 200) };
  try { cc.put('ct', JSON.stringify(res), 60); } catch (e) {}
  return res;
}

/** Admin: one conversation; the phone's messages are marked as read. */
function cThread_(p) {
  if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
  const d = cDev_(p);
  if (!d) return { ok: false, msg: 'Bad device' };
  const s = Number(p.s) || 0;
  if (s > 0) {                                              // admin chat page poll: nothing new = no sheet read
    const L = cCache_().get('cl:' + d);
    if (L !== null && Number(L) <= s) return { ok: true, now: Date.now(), d: d, items: [] };
  }
  const all = cAll_();
  const items = [];
  const mark = [];
  all.rows.forEach((r, i) => {
    if (String(r[1]) !== d) return;
    if ((Number(r[4]) || 0) > s) items.push(cMsg_(r));
    if (String(r[2]) === 'u' && String(r[5]) !== '1') mark.push(all.start + i);
  });
  mark.forEach(row => all.sh.getRange(row, 6).setValue('1'));
  if (mark.length) { cCache_().remove('cu'); cCache_().remove('ct'); }
  items.sort((a, b) => a.ts - b.ts);
  return { ok: true, now: Date.now(), d: d, id: cShort_(d), name: cLabel_(cNames_(), d), items: items.slice(-100) };
}

/** Admin: reply to a phone (also starts a conversation). */
function cReply_(p) {
  if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
  const d = cDev_(p);
  if (!d) return { ok: false, msg: 'Bad device' };
  const t = String(p.t || '').trim().slice(0, CHAT_MAXLEN);
  if (!t) return { ok: false, msg: 'Empty message' };
  if (!cAdd_(d, 'a', t)) return { ok: false, msg: 'Chat is full' };
  return { ok: true, now: Date.now() };
}


/* ================================================================== v2.97 BULK status update (admin)
 * POST ?a=r_bulk&ak=..   body = JSON {p: "<text>", w: "<text>", r: "<text>", reason: "<text>"}
 *   p = accepted -> PAID at the current amount per claim (credited to the owner's balance)
 *   w = WORKING
 *   r = REJECTED (reason = one text for all, default "Rejected")
 * Each text holds one account per line (the email is found inside the line, "email|password" is fine).
 * Pending / working accounts are changed; paid / rejected are final and are skipped. Everything is read once and written once.
 */
function sEmails_(text) {
  var out = [], seen = {};
  var m = String(text || '').toLowerCase().match(/[0-9a-z._%+'\-]+@[0-9a-z\-]+(?:\.[0-9a-z\-]+)*\.[a-z]{2,}/g) || [];
  m.forEach(function (e) { if (!seen[e]) { seen[e] = 1; out.push(e); } });
  return out;
}

function sBulk_(p, body) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var data;
  try { data = JSON.parse(body); } catch (e) { return {ok: false, msg: 'Bad request'}; }
  var lp = sEmails_(data.p), lw = sEmails_(data.w), lr = sEmails_(data.r);
  if (!lp.length && !lw.length && !lr.length) return {ok: false, msg: 'No email found in the boxes'};
  var rate = rMRateGet_();
  if (lp.length && !(rate > 0)) return {ok: false, msg: 'Set the amount per claim first (it is 0 now)'};
  var reason = String(data.reason || '').trim().substring(0, 200) || 'Rejected';

  var target = {}, conflict = {};                       // email -> 'paid' | 'working' | 'rejected'
  function put(list, st) { list.forEach(function (e) { if (target[e] && target[e] !== st) conflict[e] = 1; else target[e] = st; }); }
  put(lp, 'paid'); put(lw, 'working'); put(lr, 'rejected');

  var sh = sSheet_();
  var last = sh.getLastRow();
  var res = {ok: true, rate: rate, paid: 0, working: 0, rejected: 0, same: 0, amount: 0,
             notfound: [], final: [], conflict: Object.keys(conflict)};
  if (last < 2) { res.notfound = Object.keys(target); return res; }
  var vals = sh.getRange(2, 1, last - 1, 12).getValues();
  var now = Date.now(), ledger = [], found = {}, changed = false;

  for (var i = 0; i < vals.length; i++) {
    var r = vals[i];
    if (String(r[11]) === 'removed') continue;
    var em = String(r[0]).trim().toLowerCase();
    var ns = target[em];
    if (!ns || conflict[em] || found[em]) continue;
    found[em] = 1;
    var old = String(r[8]) ? sNorm_(r[8]) : sNorm_(r[5]);
    if (old === 'paid' || old === 'rejected') { res.final.push(em + ' (' + old + ')'); continue; }
    if (old === ns) { res.same++; continue; }
    if (ns === 'paid') {
      ledger.push([now, String(r[3]), 'claim', rate, em.substring(0, 80)]);
      r[5] = ''; r[6] = rate; r[7] = now; r[8] = 'paid'; r[9] = ''; r[10] = now;
      res.paid++; res.amount += rate;
    } else if (ns === 'rejected') {
      r[5] = ''; r[6] = 0; r[7] = ''; r[8] = 'rejected'; r[9] = reason; r[10] = now;
      res.rejected++;
    } else {
      r[5] = ''; r[6] = 0; r[7] = ''; r[8] = 'working'; r[9] = ''; r[10] = now;
      res.working++;
    }
    changed = true;
  }
  Object.keys(target).forEach(function (e) { if (!found[e] && !conflict[e]) res.notfound.push(e); });
  if (changed) {
    sh.getRange(2, 6, vals.length, 6).setValues(vals.map(function (r) { return [r[5], r[6], r[7], r[8], r[9], r[10]]; }));
    if (ledger.length) {
      var ls = rLS_(rSS_());
      ls.getRange(ls.getLastRow() + 1, 1, ledger.length, 5).setValues(ledger);
    }
  }
  return res;
}


/* ------------------------------------------------------------------ v2.99 pool transfer
 * A user picks another user and an amount. The sending phone removes that many pairs from its own pool and uploads
 * them with r_xfer; the server puts them in the receiver's inbox (same inbox the admin uses), and the receiver's
 * normal r_pull adds them to its pool. Both phones need valid access. Every transfer is logged in the "transfers" tab.
 */
function xAccess_(now) {                                // device id -> true when it has a valid (not revoked, not expired) key
  const ok = {};
  load_(sheet_()).forEach(function (k) {
    if (!k.deviceId || k.revoked) return;
    if (k.expires === -1 || k.expires > now) ok[k.deviceId] = true;
  });
  return ok;
}

function xDevices_() {                                  // device id -> {name, seen}; name = what the admin set (alias / key label) or the phone's own
  const label = {};
  load_(sheet_()).forEach(function (k) {
    if (k.deviceId && !k.revoked && k.label && k.label.indexOf('Grant') !== 0 && !label[k.deviceId]) label[k.deviceId] = k.label;
  });
  const dsh = rSheet_(DEV_SHEET, ['id', 'name', 'lastSeen', 'queue', 'ver']);
  const dl = dsh.getLastRow();
  const out = {};
  if (dl > 1) dsh.getRange(2, 1, dl - 1, 6).getValues().forEach(function (r) {
    const id = String(r[0]), alias = String(r[5] || '');
    out[id] = { name: alias ? alias : (label[id] ? label[id] + ' \u2022 ' : '') + String(r[1]), seen: Number(r[2]) || 0 };
  });
  return out;
}

function xUsers_(p, now) {
  const me = String(p.d || '');
  if (!/^[0-9A-Za-z_-]{6,64}$/.test(me)) return { ok: false, msg: 'Bad device' };
  const acc = xAccess_(now);
  if (!acc[me]) return { ok: false, msg: 'This phone has no active access' };
  const dev = xDevices_();
  const users = [];
  Object.keys(dev).forEach(function (id) {
    if (id !== me) users.push({ id: id, name: dev[id].name, seen: dev[id].seen, a: acc[id] ? 1 : 0 });   // a = has active access (can receive)
  });
  users.sort(function (x, y) { return (y.a - x.a) || (String(x.name).toLowerCase() < String(y.name).toLowerCase() ? -1 : 1); });   // active first
  return { ok: true, now: now, users: users.slice(0, 300) };
}

function xfer_(p, now) {
  const from = String(p.d || ''), to = String(p.to || ''), t = String(p.t || ''), x = String(p.x || '').slice(0, 80);
  const idRe = /^[0-9A-Za-z_-]{6,64}$/;
  if (!idRe.test(from) || !idRe.test(to)) return { ok: false, msg: 'Bad device' };
  if (from === to) return { ok: false, msg: 'You cannot send to yourself' };
  const lines = t.split(/\r?\n/).filter(function (l) { return l.indexOf('@') > 0; });
  if (!lines.length) return { ok: false, msg: 'Nothing to send' };
  if (t.length > 6000) return { ok: false, msg: 'Chunk too big' };
  const cache = CacheService.getScriptCache();
  if (x && cache.get('xf:' + x)) return { ok: true, count: lines.length, dup: true };   // same chunk sent twice: do not add it twice
  const acc = xAccess_(now);
  if (!acc[from]) return { ok: false, msg: 'This phone has no active access' };
  if (!acc[to]) return { ok: false, msg: 'That user has no active access' };
  const dev = xDevices_();
  if (!dev[to]) return { ok: false, msg: 'Unknown user' };
  const ib = rSheet_(INBOX_SHEET, ['id', 'device', 'text', 'ts']);
  if (ib.getLastRow() > 5000) return { ok: false, msg: 'Server is busy - try again in a minute' };
  ib.appendRow([Utilities.getUuid(), to, lines.join('\n'), now]);
  if (x) cache.put('xf:' + x, '1', 21600);
  const lg = rSheet_('transfers', ['time', 'from', 'fromName', 'to', 'toName', 'count']);
  lg.appendRow([now, from, dev[from] ? dev[from].name : '', to, dev[to].name, lines.length]);
  return { ok: true, count: lines.length };
}


/* ------------------------------------------------------------------ v2.101 admin-ordered transfer / export
 * The admin cannot reach into another phone's local pool directly, so instead the admin leaves ONE order for a
 * phone (sheet "xorders"): type 'xfer' (move n pairs out of its pool to another user, same as a self-transfer) or
 * 'export' (send a COPY of n pairs to another device - usually the admin's own phone - leaving its own pool untouched).
 * The order sits until that phone's own next r_pull, which carries it out and removes it. One pending order per phone.
 */
function xoSheet_() { return rSheet_('xorders', ['device', 'type', 'to', 'n', 'ts']); }

/** Admin: p.d = phone the order is FOR, p.to = target device, p.ty = 'xfer' | 'export', p.n = how many pairs. */
function xOrder_(p) {
  if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
  const dev = String(p.d || ''), to = String(p.to || ''), ty = String(p.ty || '');
  const idRe = /^[0-9A-Za-z_-]{6,64}$/;
  if (!idRe.test(dev) || !idRe.test(to)) return { ok: false, msg: 'Bad device' };
  if (dev === to) return { ok: false, msg: 'Pick two different phones' };
  if (ty !== 'xfer' && ty !== 'export') return { ok: false, msg: 'Bad type' };
  let n = Math.floor(Number(p.n));
  if (!(n >= 1)) return { ok: false, msg: 'Type how many' };
  n = Math.min(n, ty === 'export' ? 100000 : 5000);
  const sh = xoSheet_();
  const last = sh.getLastRow();
  if (last > 1) {
    const rows = sh.getRange(2, 1, last - 1, 1).getValues();
    for (let i = rows.length - 1; i >= 0; i--) if (String(rows[i][0]) === dev) sh.deleteRow(i + 2);   // one pending order per phone
  }
  sh.appendRow([dev, ty, to, n, Date.now()]);
  return { ok: true };
}

/** Takes (and clears) the one pending order for this device, if any - called once inside that device's own r_pull. */
function xOrderTake_(dev) {
  const sh = xoSheet_();
  const last = sh.getLastRow();
  if (last < 2) return null;
  const rows = sh.getRange(2, 1, last - 1, 5).getValues();
  for (let i = 0; i < rows.length; i++) {
    if (String(rows[i][0]) === dev) {
      sh.deleteRow(i + 2);
      return { ty: String(rows[i][1]), to: String(rows[i][2]), n: Number(rows[i][3]) || 0 };
    }
  }
  return null;
}


/* ------------------------------------------------------------------ v2.100 admin-set host code + Google Sheet link
 * The admin saves host code / sheet link / tab once (r_gset). Every phone with access receives them inside its normal
 * r_pull answer (only when its version "gv" differs) and applies them. Stored as one script property "GCFG".
 */
function gGet_() {
  try { const s = PropertiesService.getScriptProperties().getProperty('GCFG'); return s ? JSON.parse(s) : null; }
  catch (e) { return null; }
}

function gSet_(p, now) {
  if (!rIsAdmin_(p)) return { ok: false, msg: 'Wrong admin key' };
  const c_ = k => String(p[k] || '').trim().slice(0, 200);
  // v2.102: host code (host = Mako, host_tigo, host_niko) and mother code (mom_mako, mom_tigo, mom_niko) per app
  const g = { v: now, host: c_('host'), host_tigo: c_('host_tigo'), host_niko: c_('host_niko'),
              mom_mako: c_('mom_mako'), mom_tigo: c_('mom_tigo'), mom_niko: c_('mom_niko'),
              sheet: String(p.sheet || '').trim().slice(0, 500), tab: String(p.tab || '').trim().slice(0, 80) };
  PropertiesService.getScriptProperties().setProperty('GCFG', JSON.stringify(g));
  return { ok: true, g: g };
}


/* ================================================================== WITHDRAW (bKash / Nagad)
 * Sheet "withdraws" (auto-created):
 *   A id | B device | C method ('bkash' | 'nagad') | D number | E amount | F status (pending | paid | rejected)
 *   G reason | H ts | I doneTs
 * The user asks to withdraw part (or all) of his balance. While a request is PENDING its amount is reserved, so he cannot
 * ask for more than he has. The admin sends the money by hand from bKash / Nagad, then taps PAID: that writes a normal
 * "pay" line into the ledger (so Balance / Paid out stay right). REJECTED writes nothing: the amount is free again.
 */
const W_SHEET = 'withdraws';
const W_HDR = ['id', 'device', 'method', 'number', 'amount', 'status', 'reason', 'ts', 'doneTs'];
const W_MIN = 0;            // smallest amount a user may ask for (0 = no minimum). Change it here if you want one.
const W_MAX = 1000000;

function wSheet_() {
  var ss = rSS_(), sh = ss.getSheetByName(W_SHEET);
  if (!sh) {
    sh = ss.insertSheet(W_SHEET);
    sh.appendRow(W_HDR);
    sh.setFrozenRows(1);
    sh.getRange('A:D').setNumberFormat('@');     // ids / numbers stay text (leading 0 kept)
  }
  return sh;
}

function wRows_(sh) {
  var last = sh.getLastRow();
  return last > 1 ? sh.getRange(2, 1, last - 1, 9).getValues() : [];
}

function wItem_(r) {
  return {i: String(r[0]), d: String(r[1]), m: String(r[2]), n: String(r[3]), v: Number(r[4]) || 0, s: String(r[5]),
          r: String(r[6] || ''), ts: Number(r[7]) || 0, dt: Number(r[8]) || 0};
}

/** Number as the user typed it -> 01XXXXXXXXX, or '' when it is not a Bangladesh mobile number. */
function wNum_(v) {
  var n = String(v || '').replace(/[\s\-]/g, '');
  n = n.replace(/^\+?88/, '');
  return /^01[3-9][0-9]{8}$/.test(n) ? n : '';
}

function wBal_(d) {
  var t = rTotals_()[d] || rZero_();
  return t.earned + t.adj - t.paid;
}

function wReserved_(rows, d) {
  var sum = 0;
  rows.forEach(function (r) { if (String(r[1]) === d && String(r[5]) === 'pending') sum += Number(r[4]) || 0; });
  return sum;
}

/** Phone: new request. p.d device, p.m bkash|nagad, p.num number, p.v amount. */
function wReq_(p) {
  var d = String(p.d || '');
  if (!d) return {ok: false, msg: 'No device'};
  var m = String(p.m || '').toLowerCase();
  if (m !== 'bkash' && m !== 'nagad') return {ok: false, msg: 'Choose bKash or Nagad'};
  var num = wNum_(p.num);
  if (!num) return {ok: false, code: 'badnum', msg: 'Type a valid 11-digit mobile number (01XXXXXXXXX)'};
  var v = Math.round(Number(p.v) * 100) / 100;
  if (isNaN(v) || v <= 0 || v > W_MAX) return {ok: false, msg: 'Bad amount'};
  if (v < W_MIN) return {ok: false, msg: 'Minimum withdraw is ' + W_MIN};
  var sh = wSheet_(), rows = wRows_(sh);
  var avail = wBal_(d) - wReserved_(rows, d);
  if (v > avail + 0.0001) return {ok: false, code: 'low', msg: 'More than your available balance (' + (Math.round(avail * 100) / 100) + ')', avail: avail};
  var id = 'W' + Date.now().toString(36) + Math.floor(Math.random() * 1296).toString(36);
  sh.appendRow([id, d, m, num, v, 'pending', '', Date.now(), '']);
  return {ok: true, id: id, avail: avail - v};
}

/** Phone: own requests (newest first, max 50) + balance numbers. */
function wMine_(p) {
  var d = String(p.d || '');
  if (!d) return {ok: false, msg: 'No device'};
  var rows = wRows_(wSheet_()), items = [];
  rows.forEach(function (r) { if (String(r[1]) === d) items.push(wItem_(r)); });
  items.sort(function (a, b) { return b.ts - a.ts; });
  var bal = wBal_(d), res = wReserved_(rows, d);
  return {ok: true, items: items.slice(0, 50), balance: bal, reserved: res, avail: Math.max(0, bal - res), min: W_MIN};
}

/** Phone: cancel an own request, only while it is pending. */
function wCancel_(p) {
  var d = String(p.d || ''), id = String(p.i || '');
  if (!d || !id) return {ok: false, msg: 'Bad request'};
  var sh = wSheet_(), rows = wRows_(sh);
  for (var i = 0; i < rows.length; i++) {
    if (String(rows[i][0]) !== id || String(rows[i][1]) !== d) continue;
    if (String(rows[i][5]) !== 'pending') return {ok: false, code: 'final', msg: 'Already ' + rows[i][5] + ' - cannot be cancelled'};
    sh.deleteRow(i + 2);
    return {ok: true, i: id};
  }
  return {ok: true, i: id, gone: true};
}

/** Admin: every request (newest first, max 300) with the owner's name and current balance. */
function wList_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var rows = wRows_(wSheet_()), names = cNames_(), tot = rTotals_();
  var items = rows.map(function (r) {
    var it = wItem_(r), t = tot[it.d] || rZero_();
    it.l = cLabel_(names, it.d);
    it.b = t.earned + t.adj - t.paid;
    return it;
  });
  items.sort(function (a, b) { return b.ts - a.ts; });
  var cnt = {pending: 0, paid: 0, rejected: 0}, sum = 0;
  items.forEach(function (i) { if (cnt[i.s] !== undefined) cnt[i.s]++; if (i.s === 'pending') sum += i.v; });
  return {ok: true, items: items.slice(0, 300), cnt: cnt, pendingSum: sum};
}

/** Admin: p.i id, p.s paid | rejected, p.r reason (required for rejected). */
function wSet_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var id = String(p.i || ''), st = String(p.s || '');
  if (st !== 'paid' && st !== 'rejected') return {ok: false, msg: 'Bad status'};
  var reason = String(p.r || '').trim().substring(0, 200);
  if (st === 'rejected' && !reason) return {ok: false, msg: 'Type the reject reason'};
  var sh = wSheet_(), rows = wRows_(sh);
  for (var i = 0; i < rows.length; i++) {
    var r = rows[i];
    if (String(r[0]) !== id) continue;
    var cur = String(r[5]);
    if (cur !== 'pending') return {ok: false, msg: 'Already ' + cur};
    var d = String(r[1]), v = Number(r[4]) || 0;
    if (st === 'paid') {
      var bal = wBal_(d);
      if (v > bal + 0.0001) return {ok: false, msg: 'The balance is now only ' + (Math.round(bal * 100) / 100) + ' - reject it or add balance first'};
      rLS_(rSS_()).appendRow([Date.now(), d, 'pay', v, (String(r[2]) === 'nagad' ? 'Nagad ' : 'bKash ') + String(r[3])]);
      sh.getRange(i + 2, 6, 1, 4).setValues([['paid', '', Number(r[7]) || 0, Date.now()]]);
    } else {
      sh.getRange(i + 2, 6, 1, 4).setValues([['rejected', reason, Number(r[7]) || 0, Date.now()]]);
    }
    return {ok: true, i: id, s: st};
  }
  return {ok: false, msg: 'Not found'};
}
