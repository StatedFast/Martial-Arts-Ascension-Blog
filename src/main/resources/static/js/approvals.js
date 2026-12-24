/**
 * 发布审批中心（仅管理员）。
 *
 * 页面只负责展示与发起操作；角色、审批状态、幂等键校验全部由服务端强制执行。
 * 批准和发布是两个独立动作：批准后不会自动发布，仍需要管理员再次确认执行。
 */
(function () {
    'use strict';

    const STATUS = {
        PENDING: { label: '待审批', tone: 'pending' },
        APPROVED: { label: '已批准 · 待执行', tone: 'approved' },
        REJECTED: { label: '已拒绝', tone: 'rejected' },
        EXECUTED: { label: '已执行', tone: 'executed' },
        FAILED: { label: '执行失败', tone: 'failed' }
    };
    const STATUS_FILTERS = [
        { value: '', label: '全部' },
        { value: 'PENDING', label: '待审批' },
        { value: 'APPROVED', label: '待执行' },
        { value: 'REJECTED', label: '已拒绝' },
        { value: 'EXECUTED', label: '已执行' },
        { value: 'FAILED', label: '失败' }
    ];

    let records = [];
    let activeStatus = '';
    let query = '';
    let decision = null;

    function statusOf(record) {
        return String(record && record.status || '').toUpperCase();
    }

    function statusMeta(record) {
        const status = statusOf(record);
        return STATUS[status] || { label: status || '未知状态', tone: 'failed' };
    }

    function fullTime(value) {
        if (!value) return '—';
        const date = new Date(value);
        if (Number.isNaN(date.getTime())) return String(value);
        const pad = n => String(n).padStart(2, '0');
        return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate())
            + ' ' + pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds());
    }

    function parseParams(record) {
        try {
            if (!record || !record.paramsSummary) return {};
            const value = typeof record.paramsSummary === 'string'
                ? JSON.parse(record.paramsSummary) : record.paramsSummary;
            return value && typeof value === 'object' ? value : {};
        } catch (e) {
            return {};
        }
    }

    function draftTitle(record) {
        const params = parseParams(record);
        return params.title ? String(params.title) : '审批单 #' + record.id;
    }

    function articleIdOf(record) {
        const params = parseParams(record);
        return record.articleId != null ? record.articleId : (params.articleId != null ? params.articleId : '—');
    }

    function idemStorageKey(id) {
        return 'spring-blog:approval-execute:' + id;
    }

    function getExecutionKey(id) {
        const storageKey = idemStorageKey(id);
        let key = localStorage.getItem(storageKey);
        if (!key) {
            key = (window.crypto && typeof window.crypto.randomUUID === 'function')
                ? window.crypto.randomUUID()
                : 'approval-' + id + '-' + Date.now() + '-' + Math.random().toString(36).slice(2);
            localStorage.setItem(storageKey, key);
        }
        return key;
    }

    function clearExecutionKey(id) {
        try { localStorage.removeItem(idemStorageKey(id)); } catch (e) { /* localStorage 不可用时忽略 */ }
    }

    function escapeAll(value) {
        return escapeHtml(value == null ? '' : value);
    }

    function matchesQuery(record) {
        if (!query) return true;
        const haystack = [
            record.id, record.applicantUsername, record.toolName, record.paramsSummary,
            record.status, record.approverUsername, record.executionResult
        ].filter(Boolean).join(' ').toLowerCase();
        return haystack.includes(query);
    }

    function visibleRecords() {
        return records.filter(record =>
            (!activeStatus || statusOf(record) === activeStatus) && matchesQuery(record));
    }

    function updateStats() {
        const counts = { '': records.length, PENDING: 0, APPROVED: 0, REJECTED: 0, EXECUTED: 0, FAILED: 0 };
        records.forEach(record => {
            const status = statusOf(record);
            if (Object.prototype.hasOwnProperty.call(counts, status)) counts[status]++;
        });
        document.getElementById('apStatTotal').textContent = counts[''];
        document.getElementById('apStatPending').textContent = counts.PENDING;
        document.getElementById('apStatApproved').textContent = counts.APPROVED;
        document.getElementById('apStatExecuted').textContent = counts.EXECUTED || 0;
        return counts;
    }

    function renderFilters(counts) {
        document.getElementById('apFilters').innerHTML = STATUS_FILTERS.map(item =>
            '<button type="button" class="ap-filter' + (item.value === activeStatus ? ' active' : '')
            + '" data-filter="' + escapeAttr(item.value) + '" aria-pressed="'
            + (item.value === activeStatus ? 'true' : 'false') + '">'
            + escapeAll(item.label) + ' <span class="ap-count">' + (counts[item.value] || 0) + '</span></button>'
        ).join('');
    }

    function renderChips(record) {
        const params = parseParams(record);
        const chips = [];
        if (params.category) chips.push(params.category);
        if (params.tags) {
            const tags = Array.isArray(params.tags) ? params.tags : String(params.tags).split(/[,，]/);
            tags.map(tag => String(tag).trim()).filter(Boolean).forEach(tag => chips.push('#' + tag));
        }
        if (params.contentLength != null) chips.push(String(params.contentLength) + ' 字');
        if (!chips.length) return '';
        return '<div class="ap-chips">' + chips.map(chip => '<span class="ap-chip">' + escapeAll(chip) + '</span>').join('') + '</div>';
    }

    function renderAudit(record) {
        const params = parseParams(record);
        const paramsText = Object.keys(params).length ? JSON.stringify(params, null, 2) : '—';
        const applicant = (record.applicantUsername || '—') + '（ID ' + (record.applicantId != null ? record.applicantId : '—') + '）';
        const approver = record.approverUsername
            ? record.approverUsername + '（ID ' + (record.approverId != null ? record.approverId : '—') + '）'
            : '—';
        return '<details class="ap-audit"><summary>查看审计记录与完整参数</summary>'
            + '<div class="ap-audit-body"><dl class="ap-kv">'
            + '<dt>申请人</dt><dd>' + escapeAll(applicant) + '</dd>'
            + '<dt>工具名</dt><dd>' + escapeAll(record.toolName || '—') + '</dd>'
            + '<dt>参数摘要</dt><dd><pre class="ap-code">' + escapeAll(paramsText) + '</pre></dd>'
            + '<dt>参数哈希</dt><dd><span class="ap-inline-code">' + escapeAll(record.paramsHash || '—') + '</span></dd>'
            + '<dt>审批人</dt><dd>' + escapeAll(approver) + '</dd>'
            + '<dt>审批时间</dt><dd>' + escapeAll(fullTime(record.decidedAt)) + '</dd>'
            + '<dt>审批意见</dt><dd>' + escapeAll(record.decisionComment || '—') + '</dd>'
            + '<dt>执行时间</dt><dd>' + escapeAll(fullTime(record.executedAt)) + '</dd>'
            + '<dt>执行结果</dt><dd>' + escapeAll(record.executionResult || '—') + '</dd>'
            + '<dt>幂等键</dt><dd><span class="ap-inline-code">' + escapeAll(record.idempotencyKey || '—') + '</span></dd>'
            + '<dt>创建时间</dt><dd>' + escapeAll(fullTime(record.createTime)) + '</dd>'
            + '</dl></div></details>';
    }

    function renderCard(record) {
        const status = statusOf(record);
        const meta = statusMeta(record);
        const params = parseParams(record);
        const id = escapeAttr(record.id);
        const summary = params.summary
            ? '<p class="ap-summary">' + escapeAll(params.summary) + '</p>' : '';
        let actions = '<button class="btn btn-outline btn-sm" type="button" data-act="draft" data-id="' + id + '">查看草稿</button>';
        if (status === 'PENDING') {
            actions += '<button class="btn btn-primary btn-sm" type="button" data-act="approve" data-id="' + id + '">批准</button>'
                + '<button class="btn btn-danger btn-sm" type="button" data-act="reject" data-id="' + id + '">拒绝</button>';
        } else if (status === 'APPROVED') {
            actions += '<button class="btn btn-danger btn-sm" type="button" data-act="execute" data-id="' + id + '">执行发布</button>';
        }
        return '<article class="ap-card" data-approval-id="' + id + '">'
            + '<div class="ap-card-main">'
            + '<div class="ap-card-top"><span class="ap-id">审批单 #' + escapeAll(record.id) + '</span>'
            + '<span class="ap-status ap-status-' + meta.tone + '">' + escapeAll(meta.label) + '</span></div>'
            + '<h2 class="ap-card-title">' + escapeAll(draftTitle(record)) + '</h2>'
            + '<div class="ap-meta"><span>申请人 <b>' + escapeAll(record.applicantUsername || '—') + '</b></span>'
            + '<span>工具 <b>' + escapeAll(record.toolName || '—') + '</b></span>'
            + '<span>文章 <b>#' + escapeAll(articleIdOf(record)) + '</b></span></div>'
            + summary + renderChips(record)
            + '</div>'
            + '<div class="ap-side"><div class="ap-side-time">提交于 ' + escapeAll(fullTime(record.createTime)) + '</div>'
            + '<div class="ap-actions">' + actions + '</div></div>'
            + renderAudit(record)
            + '</article>';
    }

    function renderList() {
        const listEl = document.getElementById('apList');
        const list = visibleRecords();
        if (!list.length) {
            const title = records.length ? '没有匹配的审批单' : '暂无发布审批单';
            const hint = records.length
                ? '换一个状态筛选或搜索关键词试试。'
                : '让机器人生成待发布草稿并提交审批后，记录会出现在这里。';
            listEl.innerHTML = '<div class="empty-state ap-empty"><h3>' + escapeAll(title) + '</h3>'
                + '<p>' + escapeAll(hint) + '</p></div>';
            return;
        }
        listEl.innerHTML = list.map(renderCard).join('');
    }

    function renderAll() {
        const counts = updateStats();
        renderFilters(counts);
        renderList();
    }

    async function loadApprovals(showToast) {
        const refreshBtn = document.getElementById('apRefresh');
        refreshBtn.disabled = true;
        document.getElementById('apLast').textContent = '正在加载…';
        try {
            const data = await http.get('/admin/approvals');
            records = Array.isArray(data) ? data : [];
            records.forEach(record => {
                if (statusOf(record) !== 'APPROVED') clearExecutionKey(record.id);
            });
            document.getElementById('apLast').textContent = '最后刷新：' + fullTime(new Date());
            renderAll();
            if (showToast) Toast.show('审批列表已刷新', 'success');
        } catch (err) {
            document.getElementById('apLast').textContent = '加载失败';
            document.getElementById('apList').innerHTML = '<div class="empty-state ap-empty">'
                + '<h3>审批列表加载失败</h3><p>' + escapeAll(err.message || '请稍后重试') + '</p>'
                + '<p style="margin-top:14px;"><button class="btn btn-primary btn-sm" type="button" data-act="retry">重新加载</button></p></div>';
            if (showToast) Toast.show(err.message || '加载失败', 'error', 4000);
        } finally {
            refreshBtn.disabled = false;
        }
    }

    function findRecord(id) {
        return records.find(record => String(record.id) === String(id));
    }

    async function openDraft(id) {
        const modal = document.getElementById('apDraftModal');
        document.getElementById('apDraftHeading').textContent = '待发布草稿 #' + id;
        document.getElementById('apDraftMeta').textContent = '正在加载…';
        document.getElementById('apDraftTitle').textContent = '';
        document.getElementById('apDraftSummary').textContent = '';
        document.getElementById('apDraftContent').textContent = '';
        modal.classList.add('show');
        try {
            const article = await http.get('/admin/approvals/' + encodeURIComponent(id) + '/draft');
            const category = article.category ? '分类：' + article.category : '未分类';
            const tags = article.tags ? ' · 标签：' + article.tags : '';
            document.getElementById('apDraftHeading').textContent = '待发布草稿 #' + article.id;
            document.getElementById('apDraftMeta').textContent =
                '状态：' + (article.status === 0 ? '草稿' : '状态 ' + article.status)
                + ' · ' + category + tags + ' · 创建于 ' + fullTime(article.createTime);
            document.getElementById('apDraftTitle').textContent = article.title || '（无标题）';
            document.getElementById('apDraftSummary').textContent = article.summary || '（无摘要）';
            document.getElementById('apDraftContent').textContent = article.content || '（无正文）';
        } catch (err) {
            closeDraft();
            Toast.show(err.message || '草稿加载失败', 'error', 4000);
        }
    }

    function closeDraft() {
        document.getElementById('apDraftModal').classList.remove('show');
    }

    function openDecision(id, action) {
        const record = findRecord(id);
        if (!record || statusOf(record) !== 'PENDING') {
            Toast.show('该审批单已不是待审批状态，请刷新列表', 'warning');
            loadApprovals(false);
            return;
        }
        decision = { id: id, action: action };
        const isApprove = action === 'approve';
        document.getElementById('apDecisionEyebrow').textContent = isApprove ? 'APPROVE REQUEST' : 'REJECT REQUEST';
        document.getElementById('apDecisionHeading').textContent =
            (isApprove ? '批准发布申请 #' : '拒绝发布申请 #') + id;
        document.getElementById('apDecisionIntro').textContent = isApprove
            ? '草稿：《' + draftTitle(record) + '》\n\n批准只代表同意发布，不会立即发布；随后还需要点击「执行发布」并再次确认。'
            : '草稿：《' + draftTitle(record) + '》\n\n拒绝后该申请将不能继续执行。建议填写拒绝原因，便于追溯。';
        document.getElementById('apDecisionWarn').textContent = isApprove
            ? '注意：批准后仍需单独执行发布，执行操作受幂等键与服务端状态校验保护。'
            : '';
        const input = document.getElementById('apDecisionComment');
        input.value = '';
        const submitBtn = document.getElementById('apDecisionSubmit');
        submitBtn.textContent = isApprove ? '确认批准' : '确认拒绝';
        submitBtn.className = isApprove ? 'btn btn-primary' : 'btn btn-danger';
        document.getElementById('apDecisionModal').classList.add('show');
        window.setTimeout(() => input.focus(), 50);
    }

    function closeDecision() {
        decision = null;
        const modal = document.getElementById('apDecisionModal');
        if (modal) modal.classList.remove('show');
    }

    async function submitDecision() {
        if (!decision) return;
        const action = decision.action;
        const id = decision.id;
        const comment = document.getElementById('apDecisionComment').value.trim();
        const submitBtn = document.getElementById('apDecisionSubmit');
        if (submitBtn.disabled) return;
        submitBtn.disabled = true;
        try {
            await http.post('/admin/approvals/' + encodeURIComponent(id) + '/' + action, { comment: comment || null });
            closeDecision();
            if (action === 'approve') {
                Toast.show('已批准 #' + id + '，尚未发布；请继续点击“执行发布”', 'success', 4500);
            } else {
                Toast.show('已拒绝审批单 #' + id, 'success');
            }
            await loadApprovals(false);
        } catch (err) {
            Toast.show(err.message || '审批操作失败', 'error', 4500);
            await loadApprovals(false);
        } finally {
            submitBtn.disabled = false;
        }
    }

    async function executeApproval(id, button) {
        const record = findRecord(id);
        if (!record || statusOf(record) !== 'APPROVED') {
            Toast.show('该审批单当前不可执行，请刷新列表', 'warning');
            await loadApprovals(false);
            return;
        }
        const ok = await ConfirmDialog.show(
            '审批单 #' + id + '：《' + draftTitle(record) + '》\n\n确认后会立即发布为公开文章，且不可仅凭此操作撤回。\n请确认已经查看过草稿正文。',
            { title: '确认执行发布', okText: '执行发布', danger: true }
        );
        if (!ok) return;
        button.disabled = true;
        const key = getExecutionKey(id);
        try {
            const updated = await http.request('/admin/approvals/' + encodeURIComponent(id) + '/execute', {
                method: 'POST',
                headers: { 'Idempotency-Key': key }
            });
            clearExecutionKey(id);
            Toast.show('审批单 #' + id + ' 已执行发布' + (updated && updated.articleId ? '，文章 #' + updated.articleId : ''), 'success', 4500);
            await loadApprovals(false);
        } catch (err) {
            Toast.show(err.message || '执行发布失败', 'error', 5000);
            await loadApprovals(false);
        } finally {
            button.disabled = false;
        }
    }

    function handleListClick(event) {
        const button = event.target.closest('button[data-act]');
        if (!button) return;
        const act = button.getAttribute('data-act');
        const id = button.getAttribute('data-id');
        if (act === 'retry') {
            loadApprovals(true);
        } else if (act === 'draft') {
            openDraft(id);
        } else if (act === 'approve' || act === 'reject') {
            openDecision(id, act);
        } else if (act === 'execute') {
            executeApproval(id, button);
        }
    }

    function bindEvents() {
        document.getElementById('apFilters').addEventListener('click', event => {
            const button = event.target.closest('button[data-filter]');
            if (!button) return;
            activeStatus = button.getAttribute('data-filter') || '';
            renderAll();
        });
        document.getElementById('apQuery').addEventListener('input', event => {
            query = event.target.value.trim().toLowerCase();
            renderList();
        });
        document.getElementById('apRefresh').addEventListener('click', () => loadApprovals(true));
        document.getElementById('apList').addEventListener('click', handleListClick);
        document.getElementById('apDecisionSubmit').addEventListener('click', submitDecision);
        document.addEventListener('keydown', event => {
            if (event.key === 'Escape') {
                closeDecision();
                closeDraft();
            }
        });
    }

    async function init() {
        if (!Auth.isLoggedIn()) {
            window.location.href = '/login';
            return;
        }
        if (!isAdmin(Auth.getUser())) {
            document.getElementById('apDenied').hidden = false;
            return;
        }
        document.getElementById('apHero').hidden = false;
        document.getElementById('apMain').hidden = false;
        bindEvents();
        await loadApprovals(false);
    }

    window.ApprovalPage = { closeDraft: closeDraft, closeDecision: closeDecision };
    document.addEventListener('DOMContentLoaded', init);
})();
