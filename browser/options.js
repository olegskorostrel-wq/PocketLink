'use strict';
const api = typeof browser !== 'undefined' ? browser : chrome;
const $ = selector => document.querySelector(selector);
let chosen = '';
let generation = 0;
function status(text, ok = false) {
  $('#status').textContent = text;
  $('#status').dataset.ok = String(ok);
}
async function check() {
  const request = ++generation;
  $('#check').disabled = true;
  try {
    const health = await api.runtime.sendMessage({ type: 'pocketlink.check' });
    if (generation !== request) return;
    if (health?.connected) {
      status('Подключено · ' + (health.title || 'YouTube') + (health.error ? '\n' + health.error : ''), !health.error);
    } else {
      status(health?.error || 'Нет связи с расширением. Открой YouTube');
    }
    const select = $('#tab');
    select.replaceChildren(new Option('Выбирать автоматически', ''));
    for (const tab of health?.tabs || []) select.add(new Option(tab.title, String(tab.id)));
    select.value = chosen;
    if (chosen && (health?.needsTab || select.value !== chosen)) {
      const unavailable = new Option('Выбери другую вкладку', 'missing', false, true);
      unavailable.disabled = true;
      select.add(unavailable);
    }
    select.disabled = !chosen && !health?.tabs?.length;
  } catch (_) {
    if (generation === request) status('Не удалось проверить. Открой расширение заново');
  } finally {
    if (generation === request) $('#check').disabled = false;
  }
}
function saved(hasKey) {
  $('#disconnect').hidden = !hasKey;
  $('#settings').open = !hasKey;
  $('#token').value = '';
  $('#token').placeholder = hasKey ? 'Ключ сохранён · введи новый для замены' : '64 символа из PocketLink';
}
async function readSettings() {
  const values = await api.storage.local.get(['port', 'token', 'selectedTab']);
  $('#port').value = values.port || 48210;
  chosen = String(values.selectedTab || '');
  saved(Boolean(values.token));
  await check();
}
function failure() { status('Не удалось сохранить настройки. Открой расширение заново'); }
$('#connection').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const port = Number($('#port').value);
    const token = $('#token').value.trim().toLowerCase() || (await api.storage.local.get('token')).token;
    if (!Number.isInteger(port) || port < 48210 || port > 48219 || !/^[0-9a-f]{64}$/.test(token || '')) {
      status('Проверь порт и полный ключ из PocketLink на ПК'); return;
    }
    await api.storage.local.set({ port, token });
    saved(true);
    status('Подключаюсь…');
    await check();
  } catch (_) { failure(); }
});
$('#tab').addEventListener('change', async () => {
  const selection = $('#tab').value;
  try {
    if (api.storage.session) await api.storage.session.set({ tabId: selection });
    await api.storage.local.set({ selectedTab: selection });
    chosen = selection;
    await check();
  } catch (_) { failure(); }
});
$('#check').addEventListener('click', check);
$('#disconnect').addEventListener('click', async () => {
  try {
    await api.storage.local.remove(['token', 'selectedTab']);
    if (api.storage.session) await api.storage.session.remove('tabId');
    chosen = '';
    saved(false);
    await check();
    status('Отключено. Ключ удалён из этого браузера.');
  } catch (_) { failure(); }
});
readSettings().catch(() => status('Не удалось прочитать настройки расширения'));
