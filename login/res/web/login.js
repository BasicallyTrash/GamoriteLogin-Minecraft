'use strict';
const ticket = location.hash.slice(1);
history.replaceState(null, '', '/login');
const get = id => document.getElementById(id);
const form = document.querySelector('form');
const statusLine = get('status');
const labels = statusLine.dataset;

async function post(path, data) {
  const response = await fetch(path, {
    method: 'POST', cache: 'no-store', credentials: 'omit', redirect: 'error',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ ticket, ...data }).toString()
  });
  if (!response.ok) throw new Error('Login unavailable');
  return response.json();
}

function retry() {
  form.reset();
  form.hidden = true;
  statusLine.textContent = labels.retry;
}

if (/^[a-f0-9]{64}$/.test(ticket)) {
  post('/details', {}).then(data => {
    statusLine.textContent = labels.signingIn.replaceAll('{player}', () => data.player);
    get('choice').hidden = !data.optional;
    get('override').checked = data.show;
    get('mandatory').hidden = data.optional || !data.show;
    form.hidden = false;
  }).catch(retry);
}

form.addEventListener('submit', async event => {
  event.preventDefault();
  form.hidden = true;
  const pending = post('/submit', { token: get('token').value.trim(), override: get('override').checked });
  form.reset();
  statusLine.textContent = labels.preparing;
  try {
    const result = await pending;
    statusLine.textContent = labels.confirm + ' Keep the code private.';
    get('command').textContent = '/login confirm ' + result.code;
    get('confirmation').hidden = false;
    get('command').focus();
  } catch { retry(); }
});

get('copy').addEventListener('click', async () => {
  try {
    await navigator.clipboard.writeText(get('command').textContent);
    get('copy').textContent = get('copy').dataset.copied;
  } catch { get('copy').textContent = get('copy').dataset.manual; }
});

window.addEventListener('pagehide', () => {
  form.reset();
  get('command').textContent = '';
  get('confirmation').hidden = true;
  retry();
});
