'use strict';
const api = typeof browser !== 'undefined' ? browser : chrome;
const $ = selector => document.querySelector(selector);
let chosen = '';
async function check() {
  $('#check').disabled = true;
  try {
    const health = await api.runtime.sendMessage({ type: 'pocketlink.check' });
    $('#status').textContent = health?.connected ? 'Подключено · ' + (health.title || 'YouTube') + (health.error ? '\n' + health.error : '') : health?.error || 'Нет связи с расширением. Открой YouTube';
    $('#status').dataset.ok = String(Boolean(health?.connected));
    const select = $('#tab');
    select.replaceChildren(new Option('Выбирать автоматически', ''));
    for (const tab of health?.tabs || []) select.add(new Option(tab.title, String(tab.id)));
    select.value = chosen;
    if (chosen && select.value !== chosen) { chosen = ''; await api.storage.local.set({ selectedTab: '' }); }
  } catch (_) { $('#status').textContent = 'Не удалось проверить. Закрой и снова открой окно расширения'; }
  finally { $('#check').disabled = false; }
}
api.storage.local.get(['port', 'token', 'selectedTab']).then(values => {
  $('#port').value = values.port || 48210;
  $('#token').value = values.token || '';
  chosen = String(values.selectedTab || '');
  check();
});
$('#save').addEventListener('click', async () => {
  const port = Number($('#port').value);
  const token = $('#token').value.trim().toLowerCase();
  if (!Number.isInteger(port) || port < 48210 || port > 48219 || !/^[0-9a-f]{64}$/.test(token)) {
    $('#status').textContent = 'Проверь порт и полный ключ из PocketLink на ПК'; return;
  }
  await api.storage.local.set({ port, token });
  $('#status').textContent = 'Подключаюсь…';
  await check();
});
$('#tab').addEventListener('change', async () => { chosen = $('#tab').value; await api.storage.local.set({ selectedTab: chosen }); await check(); });
$('#check').addEventListener('click', check);

$('#disconnect').addEventListener('click', async () => { await api.storage.local.remove('token'); $('#token').value = ''; await check(); });
