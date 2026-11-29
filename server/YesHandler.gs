/**
 * Paste this into your Apps Script project (same project as your license server).
 * Then, inside your existing doGet(e), add near the top:
 *
 *     if (e.parameter.a === 'yes') return handleYes(e);
 *
 * (keep your existing license check for k / d before it, if you have one)
 * Then: Deploy > Manage deployments > Edit > New version > Deploy.
 *
 * Sheet columns:  A = email | B = yes | C = password | D = name
 * For "email | password | name" without yes, use:
 *     sh.appendRow([email, p.p || '', p.n || '']);
 */
function handleYes(e) {
  var p = e.parameter;
  var email = String(p.e || '').trim().toLowerCase();
  if (!email) return yesJson({ok: false, code: 'bademail', msg: 'No email'});

  var ss = SpreadsheetApp.openById(p.s);
  var sh = p.t ? ss.getSheetByName(p.t) : ss.getSheets()[0];
  if (!sh) return yesJson({ok: false, msg: 'Tab not found: ' + p.t});

  // skip duplicates (column A)
  var last = sh.getLastRow();
  if (last > 0) {
    var col = sh.getRange(1, 1, last, 1).getValues();
    for (var i = 0; i < col.length; i++) {
      if (String(col[i][0]).trim().toLowerCase() === email) return yesJson({ok: true, dup: true});
    }
  }

  sh.appendRow([email, 'yes', p.p || '', p.n || '']);
  return yesJson({ok: true});
}

function yesJson(o) {
  return ContentService.createTextOutput(JSON.stringify(o))
    .setMimeType(ContentService.MimeType.JSON);
}
