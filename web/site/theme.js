// The Light / Dark / Auto switch (#theme), shared by every page. The saved choice is applied before
// the page paints by a small inline script in each page's <head>; this wires the switch.
const THEME_KEY = 'simplecpusim.theme';

function applyTheme(t) {
  if (t === 'light' || t === 'dark') document.documentElement.dataset.theme = t;
  else delete document.documentElement.dataset.theme;   // auto: follow the system
  for (const input of document.querySelectorAll('#theme input')) input.checked = input.value === (t || 'auto');
}

let saved = 'auto';
try { saved = localStorage.getItem(THEME_KEY) || 'auto'; } catch { /* storage unavailable */ }
applyTheme(saved);
document.getElementById('theme')?.addEventListener('change', e => {
  applyTheme(e.target.value);
  try { localStorage.setItem(THEME_KEY, e.target.value); } catch { /* storage unavailable */ }
});
