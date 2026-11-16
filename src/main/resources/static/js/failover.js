/**
 * 容灾切换中心（/failover）
 *
 * 只做三件事：渲染集群主备卡片、任务栏（左侧抽屉）、任务详情（步骤时间线）。
 * 权限：入口仅管理员可见，接口 /api/admin/switch/** 服务端还会二次校验。
 */
(function () {
    'use strict';

    const state = {
        types: [],
        targets: [],
        tasks: [],
        runningCount: 0,
        activeType: '',
        detailTaskId: null,
        detailTask: null,
        pollTimer: null,
        detailTimer: null,
        drawerOpen: false
    };

    const TASK_STATUS = {
        PENDING: { text: '排队中', cls: 'idle' },
        RUNNING: { text: '执行中', cls: 'run' },
        SUCCESS: { text: '成功', cls: 'ok' },
        FAILED: { text: '失败', cls: 'bad' }
    };

    const STEP_STATUS = {
        PENDING: { text: '未执行', cls: 'idle', icon: '' },
        RUNNING: { text: '执行中', cls: 'run', icon: '▶' },
        SUCCESS: { text: '成功', cls: 'ok', icon: '✓' },
        FAILED: { text: '失败', cls: 'bad', icon: '!' }
    };

    const TARGET_STATUS = {
        HEALTHY: { text: '健康', cls: 'ok' },
        DEGRADED: { text: '降级', cls: 'warn' },
        UNKNOWN: { text: '未知', cls: 'idle' }
    };

    // ==================== 初始化 ====================

    document.addEventListener('DOMContentLoaded', () => {
        if (!Auth.isLoggedIn()) {
            window.location.href = '/login';
            return;
        }
        if (!isAdmin(Auth.getUser())) {
            document.getElementById('fcMain').hidden = true;
            document.getElementById('fcRail').hidden = true;
            document.getElementById('fcDenied').hidden = false;
            return;
        }
        document.addEventListener('keydown', event => {
            if (event.key !== 'Escape') return;
            if (!document.getElementById('taskModal').classList.contains('show')) {
                closeDrawer();
            } else {
                closeDetail();
            }
        });
        init();
    });

    async function init() {
        try {
            await loadTypes();
            await Promise.all([loadTargets(), loadTasks()]);
            state.pollTimer = setInterval(refreshSilently, 2500);
        } catch (e) {
            document.getElementById('targetGrid').innerHTML =
                '<div class="empty-state"><h3>加载失败</h3><p>' + escapeHtml(e.message) + '</p></div>';
            Toast.show('容灾数据加载失败：' + e.message, 'error');
        }
    }

    async function refreshSilently() {
        try {
            await Promise.all([loadTargets(true), loadTasks()]);
        } catch (e) {
            // 轮询失败不打扰用户，下一轮继续
        }
    }

    // ==================== 数据加载 ====================

    async function loadTypes() {
        const list = await http.get('/admin/switch/types');
        state.types = list || [];
        renderTypeChips();
        renderTaskFilter();
    }

    async function loadTargets(silent) {
        const list = await http.get('/admin/switch/targets');
        state.targets = list || [];
        renderTargets();
        document.getElementById('statTargets').textContent = state.targets.length;
        if (!silent) {
            document.getElementById('lastUpdated').textContent = nowText();
        }
    }

    async function loadTasks(notify) {
        const filter = document.getElementById('taskFilter');
        const bizType = filter ? filter.value : '';
        const data = await http.get('/admin/switch/tasks', { bizType, limit: 50 });
        state.tasks = (data && data.tasks) || [];
        state.runningCount = (data && data.runningCount) || 0;
        renderTasks();
        updateStats();
        if (notify) {
            Toast.show('任务列表已刷新，共 ' + state.tasks.length + ' 条');
        }
    }

    function updateStats() {
        document.getElementById('statRunning').textContent = state.runningCount;
        document.getElementById('statTasks').textContent = state.tasks.length;
        const badge = document.getElementById('railBadge');
        badge.hidden = state.runningCount <= 0;
        badge.textContent = state.runningCount > 9 ? '9+' : String(state.runningCount);
    }

    // ==================== 类型筛选 ====================

    function renderTypeChips() {
        const total = state.types.reduce((sum, t) => sum + (t.targetCount || 0), 0);
        const items = [{ bizType: '', bizName: '全部对象', targetCount: total }].concat(state.types);
        document.getElementById('typeChips').innerHTML = items.map(item => `
            <button type="button" class="fc-chip ${item.bizType === state.activeType ? 'active' : ''}"
                    onclick="Failover.setType('${escapeAttr(item.bizType)}')">
                ${escapeHtml(item.bizName)}
                <span class="fc-chip-count">${item.targetCount || 0}</span>
            </button>`).join('');
    }

    function renderTaskFilter() {
        const select = document.getElementById('taskFilter');
        const current = select.value;
        select.innerHTML = '<option value="">全部切换类型</option>' + state.types.map(type =>
            `<option value="${escapeAttr(type.bizType)}">${escapeHtml(type.bizName)}（${type.targetCount || 0}）</option>`
        ).join('');
        if (current) {
            select.value = current;
        }
    }

    function setType(bizType) {
        state.activeType = bizType || '';
        renderTypeChips();
        renderTargets();
    }

    // ==================== 集群卡片 ====================

    function renderTargets() {
        const grid = document.getElementById('targetGrid');
        const list = state.activeType
            ? state.targets.filter(t => t.bizType === state.activeType)
            : state.targets;

        if (!list.length) {
            grid.innerHTML = '<div class="empty-state"><h3>暂无切换对象</h3><p>当前筛选条件下没有可切换对象</p></div>';
            return;
        }
        grid.innerHTML = list.map(renderCard).join('');
    }

    function renderCard(target) {
        const status = TARGET_STATUS[target.status] || TARGET_STATUS.UNKNOWN;
        const busy = !!target.switching;
        const degraded = target.status === 'DEGRADED';
        const activePrimary = target.activeSide === 'PRIMARY';

        return `
        <article class="fc-card ${busy ? 'busy' : ''} ${degraded ? 'degraded' : ''}">
            <div class="fc-card-head">
                <div>
                    <div class="fc-card-name">
                        ${escapeHtml(target.name)}
                        <span class="fc-card-id">${escapeHtml(target.id)}</span>
                    </div>
                    <div class="fc-card-meta">
                        <span>${escapeHtml(target.region || '')}</span>
                        <span class="dot-sep">·</span>
                        <span>${escapeHtml(target.domain || '')}</span>
                        <span class="dot-sep">·</span>
                        <span>${escapeHtml(target.bizName || '')}</span>
                    </div>
                </div>
                <span class="fc-badge ${busy ? 'run' : status.cls}">
                    <i></i>${busy ? '切换中' : status.text}
                </span>
            </div>

            <div class="fc-nodes">
                ${renderNode(target, 'PRIMARY', '主集群', activePrimary)}
                <div class="fc-arrow">⇄</div>
                ${renderNode(target, 'STANDBY', '备集群', !activePrimary)}
            </div>

            ${target.note ? `<div class="fc-card-note">💡 ${escapeHtml(target.note)}</div>` : ''}

            <div class="fc-card-foot">
                <div class="fc-last-switch">
                    最近切换：<b>${target.lastSwitchAt ? fmtShort(target.lastSwitchAt) : '从未'}</b>
                </div>
                <button type="button"
                        class="btn btn-primary fc-switch-btn ${busy ? 'running' : ''}"
                        ${busy ? 'disabled' : ''}
                        title="${busy ? '该对象已有切换任务在执行' : '触发主备切换任务'}"
                        onclick="Failover.confirmSwitch('${escapeAttr(target.bizType)}', '${escapeAttr(target.id)}')">
                    ${busy ? '<span class="fc-mini-spin"></span>切换中' : '⇄ 切换'}
                </button>
            </div>
        </article>`;
    }

    function renderNode(target, side, label, active) {
        const node = side === 'PRIMARY' ? target.primary : target.standby;
        if (!node) {
            return '<div class="fc-node fc-node-empty">节点信息缺失</div>';
        }
        const nodeStatus = TARGET_STATUS[node.status] || TARGET_STATUS.UNKNOWN;
        return `
        <div class="fc-node ${active ? 'active' : ''}">
            <div class="fc-node-top">
                <span class="fc-side ${side === 'PRIMARY' ? 'primary' : 'standby'}">${label}</span>
                ${active ? '<span class="fc-badge ok" style="padding:1px 7px;font-size:10.5px;">承载流量</span>' : ''}
            </div>
            <div class="fc-node-name" title="${escapeAttr(node.name)}">${escapeHtml(node.name)}</div>
            <div class="fc-node-meta">
                <span>${escapeHtml(node.zone || '')}</span>
                <span>·</span>
                <span>${escapeHtml(node.detail || '')}</span>
            </div>
            <div class="fc-node-meta" style="margin-top:4px;">
                <span class="fc-badge ${nodeStatus.cls}" style="padding:1px 7px;font-size:10.5px;"><i></i>${nodeStatus.text}</span>
            </div>
        </div>`;
    }

    // ==================== 触发切换 ====================

    async function confirmSwitch(bizType, targetId) {
        const target = state.targets.find(t => t.id === targetId && t.bizType === bizType);
        if (!target) {
            Toast.show('找不到该切换对象，请刷新后重试', 'error');
            return;
        }
        const activeNode = target.activeSide === 'PRIMARY' ? target.primary : target.standby;
        const nextNode = target.activeSide === 'PRIMARY' ? target.standby : target.primary;
        const ok = await ConfirmDialog.show(
            '确定对「' + target.name + '」执行主备切换吗？\n' +
            '当前承载：' + (activeNode ? activeNode.name : target.activeSide) + '\n' +
            '切换后流量：' + (nextNode ? nextNode.name : '对侧节点') + '\n' +
            '执行期间该对象不可重复触发。'
        );
        if (!ok) {
            return;
        }

        try {
            const task = await http.post('/admin/switch/targets/' + encodeURIComponent(targetId) + '/switch',
                { bizType });
            Toast.show('切换任务已创建：' + task.id);
            await Promise.all([loadTargets(true), loadTasks()]);
            await openDetail(task.id);
        } catch (e) {
            Toast.show(e.message, 'error');
        }
    }

    // ==================== 任务栏 ====================

    function renderTasks() {
        const box = document.getElementById('taskList');
        if (!state.tasks.length) {
            box.innerHTML = '<div class="empty-state" style="padding:40px 12px;"><h3>暂无切换任务</h3><p>点击集群卡片上的「切换」即可创建</p></div>';
            return;
        }
        box.innerHTML = state.tasks.map(task => {
            const status = TASK_STATUS[task.status] || TASK_STATUS.PENDING;
            const dots = (task.steps || []).map(step => {
                const cls = step.status === 'SUCCESS' ? 'success'
                    : step.status === 'FAILED' ? 'failed'
                        : step.status === 'RUNNING' ? 'running' : '';
                return `<span class="fc-mini-step ${cls}" title="${escapeAttr(step.name + ' · ' + (STEP_STATUS[step.status] || STEP_STATUS.PENDING).text)}"></span>`;
            }).join('');
            const done = (task.steps || []).filter(s => s.status === 'SUCCESS').length;
            const total = (task.steps || []).length;
            return `
            <div class="fc-task-item s-${String(task.status || '').toLowerCase()}"
                 onclick="Failover.openDetail('${escapeAttr(task.id)}')">
                <div class="fc-task-item-top">
                    <span class="fc-task-title" title="${escapeAttr(task.title)}">${escapeHtml(task.title)}</span>
                    <span class="fc-badge ${status.cls}"><i></i>${status.text}</span>
                </div>
                <div class="fc-task-item-meta">
                    <span>${escapeHtml(task.bizName)}</span>
                    <span>·</span>
                    <span>${fmtShort(task.createdAt)}</span>
                    <span>·</span>
                    <span>${escapeHtml(task.operator || '—')}</span>
                    <span>·</span>
                    <span>${done}/${total} 步</span>
                </div>
                <div class="fc-task-item-steps">${dots}</div>
                <div class="fc-task-item-foot">
                    <span class="fc-task-id">${escapeHtml(task.id)}</span>
                    <button type="button" class="fc-link-btn"
                            onclick="event.stopPropagation();Failover.openDetail('${escapeAttr(task.id)}')">详细 →</button>
                </div>
            </div>`;
        }).join('');
    }

    function openDrawer() {
        state.drawerOpen = true;
        document.getElementById('fcDrawer').classList.add('open');
        document.getElementById('fcDrawer').setAttribute('aria-hidden', 'false');
        document.getElementById('fcMask').classList.add('show');
    }

    function closeDrawer() {
        state.drawerOpen = false;
        document.getElementById('fcDrawer').classList.remove('open');
        document.getElementById('fcDrawer').setAttribute('aria-hidden', 'true');
        document.getElementById('fcMask').classList.remove('show');
    }

    function toggleDrawer(force) {
        const open = typeof force === 'boolean' ? force : !state.drawerOpen;
        if (open) {
            openDrawer();
            loadTasks().catch(() => { /* 静默 */ });
        } else {
            closeDrawer();
        }
    }

    // ==================== 任务详情 ====================

    async function openDetail(taskId) {
        state.detailTaskId = taskId;
        // 从任务栏点「详细」时先收起抽屉，避免遮罩叠遮罩
        if (state.drawerOpen) {
            closeDrawer();
        }
        const cached = state.tasks.find(t => t.id === taskId);
        if (cached) {
            renderDetail(cached);
        } else {
            document.getElementById('mdSteps').innerHTML = '<div class="loading">加载中...</div>';
        }
        document.getElementById('taskModal').classList.add('show');
        try {
            await refreshDetail();
        } catch (e) {
            Toast.show('任务详情加载失败：' + e.message, 'error');
        }
    }

    async function refreshDetail() {
        if (!state.detailTaskId) {
            return;
        }
        const task = await http.get('/admin/switch/tasks/' + encodeURIComponent(state.detailTaskId));
        renderDetail(task);
    }

    function renderDetail(task) {
        state.detailTask = task;
        document.getElementById('mdBiz').textContent =
            (task.bizName || '任务') + ' · ' + (task.direction === 'PRIMARY_TO_STANDBY' ? '主 → 备' : '备 → 主');
        document.getElementById('mdTitle').textContent = task.title || '切换任务';
        document.getElementById('mdMeta').innerHTML = `
            <span>任务号 ${escapeHtml(task.id)}</span>
            <span>触发人 ${escapeHtml(task.operator || '—')}</span>
            <span>创建于 ${fmtTime(task.createdAt)}</span>`;

        const status = TASK_STATUS[task.status] || TASK_STATUS.PENDING;
        const done = (task.steps || []).filter(s => s.status === 'SUCCESS').length;
        const total = (task.steps || []).length;
        const duration = task.startedAt ? durationText(task.startedAt, task.finishedAt) : '—';
        document.getElementById('mdBanner').innerHTML = `
            <div class="fc-task-banner-main">
                <span class="fc-badge ${status.cls}" style="margin-right:8px;"><i></i>${status.text}</span>
                <b>${done}/${total}</b> 步完成 · 耗时 ${duration}<br>
                <span style="color:#64748b;">${escapeHtml(task.message || '')}</span>
            </div>
            <div>${task.status === 'FAILED' ? '<span class="fc-badge bad"><i></i>等待人工重试</span>' : ''}</div>`;

        document.getElementById('mdSteps').innerHTML = (task.steps || []).map((step, index) => {
            const stepStatus = STEP_STATUS[step.status] || STEP_STATUS.PENDING;
            return `
            <li class="fc-step s-${String(step.status || '').toLowerCase()}">
                <div class="fc-step-dot">${stepStatus.icon || (index + 1)}</div>
                <div class="fc-step-body">
                    <div class="fc-step-head">
                        <span class="fc-step-name">${escapeHtml(step.name)}</span>
                        <span class="fc-badge ${stepStatus.cls}"><i></i>${stepStatus.text}</span>
                    </div>
                    <div class="fc-step-desc">${escapeHtml(step.description || '')}</div>
                    <div class="fc-step-msg">${escapeHtml(step.message || '—')}</div>
                    <div class="fc-step-foot">
                        <span class="fc-step-time">
                            ${step.startedAt ? fmtTime(step.startedAt) + ' 开始' : '尚未开始'}
                            ${step.finishedAt ? ' · ' + fmtTime(step.finishedAt) + ' 结束' : ''}
                            ${step.attempt > 0 ? ' · 第 ' + step.attempt + ' 次执行' : ''}
                        </span>
                        <span class="fc-step-actions">${renderRetryAction(task, step)}</span>
                    </div>
                </div>
            </li>`;
        }).join('');

        document.getElementById('mdFootLeft').textContent =
            '任务号 ' + task.id + (task.finishedAt ? ' · 结束于 ' + fmtTime(task.finishedAt) : '');

        scheduleDetailRefresh(task);
    }

    function renderRetryAction(task, step) {
        if (step.status === 'FAILED' && task.status === 'FAILED') {
            return `<button type="button" class="btn btn-danger btn-sm fc-retry-btn"
                            onclick="Failover.retryStep('${escapeAttr(task.id)}', '${escapeAttr(step.code)}')">↻ 重试</button>`;
        }
        if (step.status === 'SUCCESS') {
            return '<button type="button" class="btn btn-outline btn-sm fc-retry-btn" disabled title="该步骤已成功，不可重试">重试</button>'
                + '<span class="fc-retry-hint">已成功，不可重试</span>';
        }
        if (step.status === 'RUNNING') {
            return '<button type="button" class="btn btn-outline btn-sm fc-retry-btn" disabled>执行中</button>';
        }
        return '<button type="button" class="btn btn-outline btn-sm fc-retry-btn" disabled title="该步骤尚未执行，无需重试">重试</button>'
            + '<span class="fc-retry-hint">未执行</span>';
    }

    function scheduleDetailRefresh(task) {
        clearInterval(state.detailTimer);
        state.detailTimer = null;
        const active = task && (task.status === 'RUNNING' || task.status === 'PENDING');
        if (active) {
            state.detailTimer = setInterval(() => {
                refreshDetail().catch(() => { /* 下一轮继续 */ });
            }, 1500);
        }
    }

    function closeDetail() {
        state.detailTaskId = null;
        state.detailTask = null;
        clearInterval(state.detailTimer);
        state.detailTimer = null;
        document.getElementById('taskModal').classList.remove('show');
    }

    // ==================== 重试 ====================

    async function retryStep(taskId, stepCode) {
        const step = state.detailTask && (state.detailTask.steps || [])
            .find(item => item.code === stepCode);
        const stepName = step ? step.name : stepCode;
        const ok = await ConfirmDialog.show('重试步骤「' + stepName + '」吗？\n' +
            '重试成功后，任务会从该步骤继续执行后续步骤。');
        if (!ok) {
            return;
        }
        try {
            const task = await http.post('/admin/switch/tasks/' + encodeURIComponent(taskId)
                + '/steps/' + encodeURIComponent(stepCode) + '/retry', {});
            Toast.show('已提交重试');
            renderDetail(task);
            await Promise.all([loadTargets(true), loadTasks()]);
        } catch (e) {
            Toast.show(e.message, 'error');
        }
    }

    // ==================== 工具 ====================

    function fmtTime(iso) {
        if (!iso) return '—';
        const date = new Date(iso);
        if (isNaN(date.getTime())) return String(iso);
        const p = n => String(n).padStart(2, '0');
        return date.getFullYear() + '-' + p(date.getMonth() + 1) + '-' + p(date.getDate())
            + ' ' + p(date.getHours()) + ':' + p(date.getMinutes()) + ':' + p(date.getSeconds());
    }

    function fmtShort(iso) {
        if (!iso) return '—';
        const date = new Date(iso);
        if (isNaN(date.getTime())) return String(iso);
        const p = n => String(n).padStart(2, '0');
        return p(date.getMonth() + 1) + '-' + p(date.getDate()) + ' ' + p(date.getHours()) + ':' + p(date.getMinutes());
    }

    function durationText(startIso, endIso) {
        if (!startIso) return '—';
        const start = new Date(startIso).getTime();
        const end = endIso ? new Date(endIso).getTime() : Date.now();
        if (isNaN(start) || isNaN(end) || end < start) return '—';
        const seconds = Math.round((end - start) / 1000);
        if (seconds < 60) return seconds + ' 秒';
        return Math.floor(seconds / 60) + ' 分 ' + (seconds % 60) + ' 秒';
    }

    function nowText() {
        const date = new Date();
        const p = n => String(n).padStart(2, '0');
        return p(date.getHours()) + ':' + p(date.getMinutes()) + ':' + p(date.getSeconds());
    }

    // ==================== 对外 API ====================

    window.Failover = {
        setType,
        toggleDrawer,
        loadTasks,
        openDetail,
        closeDetail,
        confirmSwitch,
        retryStep
    };
})();
