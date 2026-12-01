/**
 * App update server: the admin uploads the new APK from the app's Admin card, every user phone sees
 * "Update available" (notification + card in the app) and installs it with one tap.
 *
 * SETUP (once)
 *  1. Paste this whole file into your Apps Script project (new file: UpdateServer.gs).
 *  2. At the very TOP of your existing doGet(e) add this line (next to the r_ one):
 *
 *        if (String((e.parameter || {}).a || '').indexOf('u_') === 0) return handleUpdate(e);
 *
 *  3. Your script already has a doPost(e) (the keygen page uses it). Add this line at the very TOP of it,
 *     BEFORE it reads the JSON body (the APK upload is a POST whose body is base64, not JSON):
 *
 *        if (String((e.parameter || {}).a || '') === 'u_up') return handleUpdatePost(e);
 *
 *     Do NOT add a second function named doPost: Apps Script allows only one.
 *  4. ADMIN_KEY (Project Settings > Script properties) is the same secret the app's Admin card uses.
 *  5. Select the function  uSetup  and press Run. Accept the Drive permission prompt (the APK is stored in your Drive).
 *  6. Deploy > Manage deployments > pencil icon > Version: New version > Deploy. The /exec URL stays the same.
 *
 * Every new build must have a HIGHER versionCode in app/build.gradle than the one before, otherwise phones ignore it.
 */

function uSetup() {
  DriveApp.getRootFolder();                       // forces the Drive permission prompt
  Logger.log('ADMIN_KEY set: ' + !!PropertiesService.getScriptProperties().getProperty('ADMIN_KEY'));
  Logger.log('Published update: ' + JSON.stringify(uCheck_()));
}

function uJson_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

function uIsAdmin_(p) {
  var k = PropertiesService.getScriptProperties().getProperty('ADMIN_KEY');
  return !!k && String(p.ak || '') === k;
}

/** GET: u_check (every phone) and u_set (admin, when the APK is hosted somewhere else: you give the direct link). */
function handleUpdate(e) {
  var p = e.parameter || {};
  try {
    if (p.a === 'u_check') return uJson_(uCheck_());
    if (p.a === 'u_set') return uJson_(uSet_(p));
    return uJson_({ok: false, msg: 'Unknown action'});
  } catch (err) {
    return uJson_({ok: false, msg: String(err)});
  }
}

function uCheck_() {
  var s = PropertiesService.getScriptProperties();
  return {
    ok: true,
    code: Number(s.getProperty('UPD_CODE')) || 0,
    name: s.getProperty('UPD_NAME') || '',
    notes: s.getProperty('UPD_NOTES') || '',
    force: s.getProperty('UPD_FORCE') === '1',
    url: s.getProperty('UPD_URL') || ''
  };
}

function uStore_(code, name, notes, force, url, fileId) {
  var s = PropertiesService.getScriptProperties();
  s.setProperty('UPD_CODE', String(code));
  s.setProperty('UPD_NAME', String(name || ''));
  s.setProperty('UPD_NOTES', String(notes || '').slice(0, 500));
  s.setProperty('UPD_FORCE', force ? '1' : '0');
  s.setProperty('UPD_URL', url);
  if (fileId !== undefined) s.setProperty('UPD_FILE', fileId || '');
}

function uSet_(p) {
  if (!uIsAdmin_(p)) return {ok: false, msg: 'Wrong admin key'};
  var code = Number(p.code) || 0;
  var url = String(p.url || '');
  if (code < 1 || url.indexOf('https://') !== 0) return {ok: false, msg: 'Need code and an https:// link'};
  uStore_(code, p.name, p.notes, String(p.force) === '1', url);
  return {ok: true};
}

/** POST a=u_up: the body is the APK as base64. Query: ak, code, name, notes, force. Stored in your Drive (anyone with the link can download). */
function handleUpdatePost(e) {
  var p = e.parameter || {};
  var lock = LockService.getScriptLock();
  lock.waitLock(30000);
  try {
    if (!uIsAdmin_(p)) return uJson_({ok: false, msg: 'Wrong admin key'});
    var code = Number(p.code) || 0;
    if (code < 1) return uJson_({ok: false, msg: 'Bad version code'});
    var body = e.postData && e.postData.contents;
    if (!body || body.length < 1000) return uJson_({ok: false, msg: 'Empty upload'});
    var bytes = Utilities.base64Decode(body);
    if (bytes.length < 1000 || bytes[0] !== 80 || bytes[1] !== 75) return uJson_({ok: false, msg: 'That is not an APK file'});   // "PK"
    var blob = Utilities.newBlob(bytes, 'application/vnd.android.package-archive', 'EmailPool-' + code + '.apk');

    var s = PropertiesService.getScriptProperties();
    var old = s.getProperty('UPD_FILE');
    var file = DriveApp.createFile(blob);
    file.setSharing(DriveApp.Access.ANYONE_WITH_LINK, DriveApp.Permission.VIEW);
    var url = 'https://drive.google.com/uc?export=download&id=' + file.getId();
    uStore_(code, p.name, p.notes, String(p.force) === '1', url, file.getId());
    if (old) { try { DriveApp.getFileById(old).setTrashed(true); } catch (x) { } }   // keep only the newest APK
    return uJson_({ok: true, code: code, size: bytes.length});
  } catch (err) {
    return uJson_({ok: false, msg: String(err)});
  } finally {
    lock.releaseLock();
  }
}
