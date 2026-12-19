(function () {
  'use strict';
  var input = document.getElementById('qr');
  var csrfHeader = document.querySelector('meta[name=csrf-header]').content;
  var csrfToken = document.querySelector('meta[name=csrf-token]').content;
  var busy = false, stopped = false;
  function show(v) {
    document.getElementById('heading').textContent = v.heading || '';
    document.getElementById('name').textContent = v.name || '';
    document.getElementById('time').textContent = v.time || '';
    document.getElementById('message').textContent = v.message || '';
  }
  function idle() {
    show({ heading: 'QRをかざしてください', name: '', time: '', message: '読み取り待機中' });
    input.disabled = false; input.value = ''; input.focus(); busy = false;
  }
  function stop(v) { stopped = true; show(v); input.disabled = true; input.value = ''; }
  function post(path, fields) {
    var body = new URLSearchParams(fields), headers = {};
    headers[csrfHeader] = csrfToken;
    return fetch(path, { method: 'POST', headers: headers, body: body, credentials: 'same-origin', cache: 'no-store' })
      .then(function (r) { return r.json().then(function (j) { return { status: r.status, json: j }; }, function () { return { status: r.status, json: null }; }); },
            function () { return { status: 0, json: null }; });
  }
  var unknown = { heading: '結果未確認', name: '', time: '', message: '再打刻せず、職員にお問い合わせください。' };
  var refused = { heading: '受付停止中', name: '', time: '', message: '職員にお問い合わせください。' };
  function delay(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }
  async function run(qr) {
    var r1 = await post('/punch/request-id', { qr: qr });
    if (!r1.json || !r1.json.requestId) { show(refused); await delay(3000); idle(); return; }
    var r2 = await post('/punch', { qr: qr, requestId: r1.json.requestId, version: r1.json.version });
    if (!r2.json || r2.json.status !== 'RESULT') {
      r2 = await post('/punch/result', { qr: qr, requestId: r1.json.requestId }); // one read-only confirmation, never re-execute
    }
    qr = null;
    if (!r2.json || r2.json.status !== 'RESULT') { stop((r2.json && r2.json.view) || unknown); return; }
    show(r2.json.view);
    if (!r2.json.ack) { stop(r2.json.view); return; }
    await delay(3200);
    var a = await post('/punch/ack', {});
    if (a.json && a.json.status === 'READY') { idle(); } else { stop(unknown); }
  }
  input.addEventListener('keydown', function (e) {
    if (e.key !== 'Enter' || busy || stopped) return;
    e.preventDefault();
    var qr = input.value; input.value = ''; input.disabled = true; busy = true;
    run(qr).catch(function () { stop(unknown); });
  });
})();
