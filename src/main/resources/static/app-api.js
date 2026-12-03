(function () {
 const API = '/api';
 async function request(path, options = {}) {
  const response = await fetch(API + path, { headers: { 'Content-Type': 'application/json', ...(options.headers || {}) }, ...options });
  if (!response.ok) throw new Error('API request failed (' + response.status + ')');
  return response.status === 204 ? null : response.json();
 }
 function esc(s) { return String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }
 function formatNoticeDate(iso) {
  if (!iso) return 'Recent';
  try {
   const d = new Date(iso);
   if (isNaN(d.getTime())) return 'Recent';
   return d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
  } catch (e) { return 'Recent'; }
 }
 async function status() {
  try { await request('/health'); document.documentElement.dataset.backend = 'connected'; }
  catch (e) { document.documentElement.dataset.backend = 'offline'; }
 }
 async function syncTpoNotices() {
  const popup = document.getElementById('notificationPopup');
  if (!popup) return;
  const badge = popup.querySelector('span.rounded-full');
  const list = popup.querySelector('.overflow-y-auto');
  if (!list) return;
  try {
   const notices = await request('/notices');
   if (badge) badge.textContent = notices.length ? (notices.length + ' Live') : '0 New';
   if (!notices.length) {
    list.innerHTML = '<div class="p-3 text-center text-[11px] text-cs-muted">No TPO announcements right now.</div>';
    return;
   }
   list.innerHTML = notices.map((n, idx) => {
    const borderCls = idx === 0 ? 'border-cs-mint' : 'border-cs-border';
    return '<div class="bg-cs-card border-l-2 ' + borderCls + ' p-3 rounded-r-lg shadow-sm">' +
     '<div class="flex justify-between items-center mb-1 gap-2">' +
      '<span class="text-xs font-bold text-cs-text truncate">' + esc(n.title) + '</span>' +
      '<span class="text-[9px] text-cs-faint whitespace-nowrap">' + esc(formatNoticeDate(n.createdAt)) + '</span>' +
     '</div>' +
     '<p class="text-[11px] text-cs-muted leading-relaxed">' + esc(n.message) + '</p>' +
    '</div>';
   }).join('');
  } catch (e) {
   console.warn('Notice sync unavailable:', e);
  }
 }
 document.addEventListener('DOMContentLoaded', () => {
  status();
  syncTpoNotices();
 });
 window.CampusConnectAPI = { request, syncTpoNotices };
})();
