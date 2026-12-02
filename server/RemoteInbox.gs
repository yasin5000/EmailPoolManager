/**
 * Remote inbox: the admin phone sends a .txt (email|password lines) to another phone.
 *
 * SETUP (once)
 *  1. Paste this whole file into your Apps Script project (new file: RemoteInbox.gs).
 *  2. At the very TOP of your existing doGet(e) add this line:
 *
 *        if (String((e.parameter || {}).a || '').indexOf('r_') === 0) return handleRemote(e);
 *
 *  3. Project Settings (gear icon) > Script properties > Add property:
 *        ADMIN_KEY = any long secret you choose (type the same secret in the app's Admin card)
 *  4. Select the function  rSetup  in the toolbar and press Run. Accept the permission prompts.
 *     (It creates the sheet "EmailPool Remote" in your Drive that stores devices + inbox.)
 *  5. Deploy > Manage deployments > pencil icon > Version: New version > Deploy.
 *     The /exec URL stays the same, so the app needs no URL change.
 */

function handleRemote(e) {
  var p = e.parameter || {};
  var lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    switch (p.a) {
      case 'r_pull':  return rJson_(rPull_(p));
      case 'r_ack':   return rJson_(rAck_(p));
      case 'r_users': return rJson_(rUsers_(p));
      case 'r_push':  return rJson_(rPush_(p));
      case 'r_madd':   return rJson_(rMAdd_(p));     // phone: a YES email = mother account, goes to the admin
      case 'r_mine':   return rJson_(rMine_(p));     // phone: how many of its mothers were claimed + balance
      case 'r_mlist':  return rJson_(rMList_(p));    // admin: list of mother accounts
      case 'r_mclaim': return rJson_(rMClaim_(p));   // admin: claim one -> adds the rate to its owner's balance
      case 'r_mrate':  return rJson_(rMRate_(p));    // admin: amount credited per claim
      case 'r_munclaim': return rJson_(rMUnclaim_(p)); // admin: undo a claim
      case 'r_blist':  return rJson_(rBList_(p));    // admin: every phone with earned / adjusted / paid / balance
      case 'r_badj':   return rJson_(rBAdj_(p));     // admin: add or subtract an amount on one phone
      case 'r_bpay':   return rJson_(rBPay_(p));     // admin: pay out (reduces the balance)
      case 'r_bhist':  return rJson_(rBHist_(p));    // admin: ledger of one phone
      case 'r_slist':  return rJson_(sList_(p));     // admin: all mother accounts with status (MotherStatus.gs)
      case 'r_sset':   return rJson_(sSet_(p));      // admin: change status working / paid / rejected (+ reason)
      case 'r_smine':  return rJson_(sMine_(p));     // phone: own accounts with status + balance
      case 'r_scancel': return rJson_(sCancel_(p));  // phone: owner cancels his own pending / working account
      case 'r_sremove': return rJson_(sRemove_(p));  // admin: remove a paid / rejected account from the list
    }
    return rJson_({ok: false, msg: 'Unknown action'});
  } catch (err) {
    return rJson_({ok: false, msg: String(err)});
  } finally {
    lock.releaseLock();
  }
}

function rSetup() {
  var ss = rSS_();
  Logger.log('Sheet ready: ' + ss.getUrl());
  Logger.log('ADMIN_KEY set: ' + !!PropertiesService.getScriptProperties().getProperty('ADMIN_KEY'));
}

function rJson_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

function rSS_() {
  var props = PropertiesService.getScriptProperties();
  var id = props.getProperty('REMOTE_SS');
  var ss = null;
  if (id) { try { ss = SpreadsheetApp.openById(id); } catch (e) { ss = null; } }
  if (!ss) {
    ss = SpreadsheetApp.create('EmailPool Remote');
    props.setProperty('REMOTE_SS', ss.getId());
    var d = ss.getSheets()[0];
    d.setName('devices');
    d.appendRow(['id', 'name', 'lastSeen', 'queue', 'ver']);
    var ib = ss.insertSheet('inbox');
    ib.appendRow(['id', 'device', 'text', 'ts']);
    ib.getRange('A:C').setNumberFormat('@');   // plain text, so nothing is treated as a formula
  }
  return ss;
}

function rIsAdmin_(p) {
  var k = PropertiesService.getScriptProperties().getProperty('ADMIN_KEY');
  return !!k && String(p.ak || '') === k;
}

function rDevices_(ss) {
  var sh = ss.getSheetByName('devices');
  var last = sh.getLastRow();
  var rows = last > 1 ? sh.getRange(2, 1, last - 1, 5).getValues() : [];
  return {sh: sh, rows: rows};
}

/** Phone calls this every ~30 s: registers itself and gets its waiting chunks (max 20). */
function rPull_(p) {
  var id = String(p.d || '');
  if (!id) return {ok: false, msg: 'No device'};
  var ss = rSS_();
  var dv = rDevices_(ss);
  var now = Date.now();
  var rec = [id, String(p.n || ''), now, Number(p.q) || 0, String(p.v || '')];
  var at = -1;
  for (var i = 0; i < dv.rows.length; i++) { if (String(dv.rows[i][0]) === id) { at = i; break; } }
  if (at >= 0) dv.sh.getRange(at + 2, 1, 1, 5).setValues([rec]);
  else dv.sh.appendRow(rec);

  var ib = ss.getSheetByName('inbox');
  var last = ib.getLastRow();
  var items = [];
  if (last > 1) {
    var rows = ib.getRange(2, 1, last - 1, 3).getValues();
    for (var j = 0; j < rows.length && items.length < 20; j++) {
      if (String(rows[j][1]) === id) items.push({id: String(rows[j][0]), t: String(rows[j][2])});
    }
  }
  return {ok: true, items: items};
}

/** Phone confirms it saved these chunks; they are deleted from the inbox. */
function rAck_(p) {
  var id = String(p.d || '');
  var want = {};
  String(p.ids || '').split(',').forEach(function (x) { if (x) want[x] = true; });
  var ib = rSS_().getSheetByName('inbox');
  var last = ib.getLastRow();
  if (last > 1) {
    var rows = ib.getRange(2, 1, last - 1, 2).getValues();
    for (var i = rows.length - 1; i >= 0; i--) {
      if (String(rows[i][1]) === id && want[String(rows[i][0])]) ib.deleteRow(i + 2);
    }
  }
  return {ok: true};
}

/** Admin: list of phones. */
function rUsers_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var ss = rSS_();
  var dv = rDevices_(ss);
  var pend = {};
  var ib = ss.getSheetByName('inbox');
  var last = ib.getLastRow();
  if (last > 1) {
    ib.getRange(2, 2, last - 1, 1).getValues().forEach(function (r) {
      var d = String(r[0]); pend[d] = (pend[d] || 0) + 1;
    });
  }
  var users = dv.rows.map(function (r) {
    return {id: String(r[0]), name: String(r[1]), seen: Number(r[2]) || 0,
            queue: Number(r[3]) || 0, pending: pend[String(r[0])] || 0};
  });
  users.sort(function (a, b) { return b.seen - a.seen; });
  return {ok: true, now: Date.now(), users: users.slice(0, 200)};
}

/** Admin: add one chunk of lines to a phone's inbox. */
function rPush_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var d = String(p.d || ''), t = String(p.t || '');
  if (!d || !t) return {ok: false, msg: 'Missing device or text'};
  if (t.length > 6000) return {ok: false, msg: 'Chunk too big'};
  var ss = rSS_();
  var dv = rDevices_(ss);
  var known = dv.rows.some(function (r) { return String(r[0]) === d; });
  if (!known) return {ok: false, msg: 'Unknown device'};
  var ib = ss.getSheetByName('inbox');
  if (ib.getLastRow() > 5000) return {ok: false, msg: 'Inbox is full - wait for phones to download'};
  ib.appendRow([Utilities.getUuid(), d, t, Date.now()]);
  return {ok: true};
}


// ---------------------------------------------------------------- mother accounts + claim / balance
// Sheet "mothers" (created automatically):  A email | B password | C name | D device | E ts | F claimed | G amount | H claimedTs
// Server additions: add the 5 cases above to handleRemote (already done in this file), then Deploy > New version.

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
  return {ok: true, rate: rMRateGet_(), total: total, claimed: claimed, items: items.slice(0, 300)};
}

/** Admin: claim one mother account (once). The CURRENT rate is stored with it and counts for its owner. */
function rMClaim_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var email = String(p.e || '').trim().toLowerCase();
  var sh = rMS_(rSS_());
  var last = sh.getLastRow();
  if (last < 2) return {ok: false, msg: 'Not found'};
  var col = sh.getRange(2, 1, last - 1, 1).getValues();
  for (var i = 0; i < col.length; i++) {
    if (String(col[i][0]).trim().toLowerCase() !== email) continue;
    var row = i + 2;
    if (String(sh.getRange(row, 6).getValue()) === 'yes') return {ok: true, dup: true, amount: Number(sh.getRange(row, 7).getValue()) || 0};
    var rate = rMRateGet_();
    if (String(p.v || '') !== '') {               // admin typed an amount for this one claim
      var cv = Number(p.v);
      if (isNaN(cv) || cv < 0 || cv > 1000000) return {ok: false, msg: 'Bad amount'};
      rate = cv;
    }
    sh.getRange(row, 6, 1, 3).setValues([['yes', rate, Date.now()]]);
    return {ok: true, amount: rate};
  }
  return {ok: false, msg: 'Not found'};
}

/** Admin: amount added to the owner's balance for each claim from now on. */
function rMRate_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var v = Number(p.v);
  if (isNaN(v) || v < 0 || v > 1000000) return {ok: false, msg: 'Bad amount'};
  PropertiesService.getScriptProperties().setProperty('M_RATE', String(v));
  return {ok: true, rate: v};
}


/** Admin: undo a claim (the amount leaves the owner's earned total). */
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
  var sh = rLS_(rSS_());
  var last = sh.getLastRow();
  var rows = last > 1 ? sh.getRange(2, 1, last - 1, 5).getValues() : [];
  return rows.map(function (r) {
    return {ts: Number(r[0]) || 0, d: String(r[1]), t: String(r[2]), a: Number(r[3]) || 0, n: String(r[4] || '')};
  });
}

/** {deviceId: {total, claimed, earned, adj, paid}} */
function rTotals_() {
  var map = {};
  function g(d) { return map[d] || (map[d] = rZero_()); }
  var ms = rMS_(rSS_());
  var last = ms.getLastRow();
  if (last > 1) {
    ms.getRange(2, 4, last - 1, 4).getValues().forEach(function (r) {
      var t = g(String(r[0]));
      t.total++;
      if (String(r[2]) === 'yes') { t.claimed++; t.earned += Number(r[3]) || 0; }
    });
  }
  rLedger_().forEach(function (l) {
    var t = g(l.d);
    if (l.t === 'adj') t.adj += l.a;
    else if (l.t === 'pay') t.paid += l.a;
    else if (l.t === 'claim') t.earned += l.a;      // status "paid" (MotherStatus.gs); negative when taken back
  });
  return map;
}

/** Admin: every phone with its numbers, biggest balance first. */
function rBList_(p) {
  if (!rIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var tot = rTotals_();
  var names = {};
  rDevices_(rSS_()).rows.forEach(function (r) { names[String(r[0])] = String(r[1]); });
  var ids = {};
  Object.keys(tot).forEach(function (k) { ids[k] = 1; });
  Object.keys(names).forEach(function (k) { ids[k] = 1; });
  var items = Object.keys(ids).map(function (id) {
    var t = tot[id] || rZero_();
    return {id: id, name: names[id] || '', total: t.total, claimed: t.claimed, earned: t.earned,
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
