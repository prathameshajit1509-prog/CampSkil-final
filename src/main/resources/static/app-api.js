(function () {
 const API = '/api';
 const OWNER_EMAIL = 'prathameshajit1509@gmail.com';
 const originalFetch = window.fetch.bind(window);

 function getOwnerCredentials() {
  const active = localStorage.getItem('cc_session') === 'active';
  const trueRole = localStorage.getItem('cc_true_role');
  const ownerEmail = (localStorage.getItem('cc_owner_email') || '').toLowerCase().trim();
  const ownerToken = localStorage.getItem('cc_owner_token') || '';
  const authorized = active && trueRole === 'Super Admin' && ownerEmail === OWNER_EMAIL && Boolean(ownerToken);
  return { authorized, ownerEmail, ownerToken };
 }

 function getActorEmail() {
  const { authorized, ownerEmail } = getOwnerCredentials();
  if (authorized) return ownerEmail;
  try {
   const details = JSON.parse(localStorage.getItem('cc_display_details') || '{}');
   return (details.Email || details.email || '').toLowerCase().trim();
  } catch (e) {
   return '';
  }
 }

 window.fetch = function (input, init) {
  const url = typeof input === 'string' ? input : (input && input.url) || '';
  const isLocalApi = url.startsWith('/api/') || url.startsWith(window.location.origin + '/api/');
  if (isLocalApi) {
   const opts = init ? { ...init } : {};
   const headers = new Headers(opts.headers || (typeof input !== 'string' && input && input.headers) || {});
   const actorEmail = getActorEmail();
   const { authorized, ownerToken } = getOwnerCredentials();
   if (actorEmail && !headers.has('X-Actor-Email')) {
    headers.set('X-Actor-Email', actorEmail);
   }
   if (authorized && ownerToken && !headers.has('X-Owner-Token')) {
    headers.set('X-Owner-Token', ownerToken);
   }
   opts.headers = headers;
   return originalFetch(input, opts);
  }
  return originalFetch(input, init);
 };

 async function request(path, options = {}) {
  const response = await window.fetch(API + path, { headers: { 'Content-Type': 'application/json', ...(options.headers || {}) }, ...options });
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

 function isOwnerGatewayAuthorized() {
  return getOwnerCredentials().authorized;
 }

 function switchPortalRole(targetRole) {
  if (!isOwnerGatewayAuthorized()) return;
  localStorage.setItem('cc_current_role', targetRole);
  if (targetRole === 'Super Admin' || targetRole === 'Admin') {
   window.location.href = 'admin-dashboard.html';
  } else if (targetRole === 'TPO') {
   window.location.href = 'tpo-dashboard.html';
  } else {
   window.location.href = 'dashboard.html';
  }
 }

 async function verifyOwnerSession() {
  if (!isOwnerGatewayAuthorized()) return;
  try {
   const res = await window.fetch('/api/auth/owner-session');
   if (!res.ok) return;
   const data = await res.json();
   if (!data.authorized) {
    localStorage.removeItem('cc_true_role');
    localStorage.removeItem('cc_owner_email');
    localStorage.removeItem('cc_owner_token');
    const widget = document.getElementById('ownerGatewayWidget');
    if (widget) widget.remove();
    const sidebarGw = document.getElementById('superAdminGateway');
    if (sidebarGw) sidebarGw.classList.add('hidden');
   }
  } catch (e) {}
 }

 function renderSuperAdminGateway() {
  if (!isOwnerGatewayAuthorized()) return;
  if (document.getElementById('ownerGatewayWidget')) return;

  const currentRole = localStorage.getItem('cc_current_role') || 'Super Admin';
  const widget = document.createElement('div');
  widget.id = 'ownerGatewayWidget';
  widget.style.cssText = 'position:fixed;bottom:16px;left:16px;z-index:9999;background:rgba(15,23,26,0.95);backdrop-filter:blur(12px);border:1px solid rgba(168,85,247,0.45);border-radius:14px;padding:8px 10px;box-shadow:0 10px 30px rgba(0,0,0,0.45);display:flex;align-items:center;gap:6px;flex-wrap:wrap;font-family:Inter,sans-serif;';

  const label = document.createElement('span');
  label.style.cssText = 'font-size:10px;font-weight:700;color:#d8b4fe;text-transform:uppercase;letter-spacing:0.06em;padding:0 6px 0 2px;';
  label.textContent = 'Owner Gateway';
  widget.appendChild(label);

  const roles = [
   { key: 'Super Admin', label: 'Owner Super Admin' },
   { key: 'Admin', label: 'Admin' },
   { key: 'TPO', label: 'TPO' },
   { key: 'Student', label: 'Student' }
  ];
  roles.forEach(r => {
   const btn = document.createElement('button');
   btn.type = 'button';
   const isCurrent = currentRole === r.key;
   btn.textContent = r.label;
   btn.style.cssText = isCurrent
    ? 'font-size:11px;font-weight:700;padding:5px 10px;border-radius:8px;border:1px solid #48B0CA;background:#48B0CA;color:#0B1214;cursor:default;'
    : 'font-size:11px;font-weight:600;padding:5px 10px;border-radius:8px;border:1px solid rgba(255,255,255,0.12);background:rgba(255,255,255,0.06);color:#EBF3F5;cursor:pointer;';
   if (!isCurrent) {
    btn.addEventListener('click', () => switchPortalRole(r.key));
   }
   widget.appendChild(btn);
  });

  document.body.appendChild(widget);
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
  renderSuperAdminGateway();
  verifyOwnerSession();
  document.querySelectorAll('#logoutBtn, #logoutBtnMobile').forEach(btn => {
   btn.addEventListener('click', () => {
    const token = localStorage.getItem('cc_owner_token');
    if (token) {
     try {
      originalFetch('/api/auth/logout', {
       method: 'POST',
       headers: { 'X-Owner-Token': token },
       keepalive: true
      });
     } catch (e) {}
    }
    localStorage.removeItem('cc_true_role');
    localStorage.removeItem('cc_owner_email');
    localStorage.removeItem('cc_owner_token');
   }, true);
  });
 });

 window.CampSkilAPI = { request, syncTpoNotices, switchPortalRole, isOwnerGatewayAuthorized };
})();
