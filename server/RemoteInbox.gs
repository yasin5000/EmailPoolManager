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
