/**
 * Mother account STATUS (v2.71)
 *
 * Every mother account has a status that only the admin changes:
 *    pending (default)  ->  working  ->  paid   (the amount is added to the owner's balance)
 *                                    ->  rejected (needs a reason, the owner sees it)
 * The admin can change the status again at any time (paid -> rejected takes the amount back).
 *
 * SETUP
 *  1. Paste this file into your Apps Script project (new file: MotherStatus.gs).
 *  2. In handleRemote(e) (the switch with the r_ cases) add these 3 lines:
 *
 *        case 'r_slist': return rJson_(sList_(p));    // admin: all mother accounts with status
 *        case 'r_sset':  return rJson_(sSet_(p));     // admin: change status (working / paid / rejected / pending)
 *        case 'r_smine': return rJson_(sMine_(p));    // phone: own accounts with status + balance
 *
 *  3. Deploy > Manage deployments > pencil > Version: New version > Deploy.
 *
 * Uses the existing helpers of RemoteInbox.gs: rSS_, rMS_, rLS_, rLedger_, rTotals_, rMRateGet_, rIsAdmin_.
 * The sheet tab "mothers" gets 3 new columns (added automatically):  I status | J reason | K statusTs
 * "paid" writes one ledger line of type "claim" (amount) and a status change away from "paid" writes the
 * opposite line, so the balance (earned + adjustments - payouts) always matches the statuses.
 */

var S_VALID_ = {pending: 1, working: 1, paid: 1, rejected: 1};

function sSheet_() {
  var sh = rMS_(rSS_());
  if (String(sh.getRange(1, 12).getValue()) !== 'removed') {
    sh.getRange(1, 9, 1, 4).setValues([['status', 'reason', 'statusTs', 'removed']]);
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
      led.appendRow([now, d, 'claim', -oldAmt, ('undo ' + email).substring(0, 80)]);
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
