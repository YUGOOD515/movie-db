// 后台任务：全站一个轻量轮询，任务本身都在服务端运行。
//
// 平时收起：固定在左上角菜单按钮旁的圆钮，所有页面都在同一位置，只在有任务时出现。
//   排队的任务叠成一串圆形海报（最多 3 张），正在处理的在最右、外圈是它的进度环；
//   它完成后向右滑出，后面的依次往右挪一格接上。
//   有事件（提交、完成、失败）时圆钮横向展开成胶囊，几秒后缩回，类似灵动岛的实时活动。
// 唤出：点圆钮，任务在圆钮下方排成一列胶囊卡片（左边海报，右边进度和状态）；点卡片原地展开当前进度：
//   关联分四步（核对资料 → 获取链接 → 读取参数 → 写入媒体库），展开时按需读取逐集详情（/manager/tasks/detail），
//   画成按季分行的小格；出错时才显示错误内容和重试等操作。扫描、评分、IMDb 只显示汇总里有的进度。
// 结束：成功的任务显示“完成”后向右滑出并清除；写入媒体库后就算完成，之后补海报、评分不再占位。
//   失败或需处理的任务留着、圆钮带提醒点，直到重试或忽略。
// 换页：先用上一页缓存的状态立即渲染，圆钮在新页面直接出现在原位。
//
// 对外：TaskCenter.arrive(groups, sources) 关联页确认后调用，海报从列表飞进圆钮；
//       progress / result / clear / has 供 StatusBar 的 task 层使用；open(id) 展开某个任务。
(() => {
    const root = document.querySelector('[data-task-center]');
    if (!root) return;
    const $ = selector => root.querySelector(selector);
    const orb = $('[data-task-orb]'), stack = $('[data-orb-stack]'), orbRing = $('[data-orb-ring]'), orbMore = $('[data-orb-more]');
    const orbBadge = $('[data-orb-badge]');
    const orbTitle = $('[data-orb-title]'), orbCaption = $('[data-orb-caption]');
    const list = $('[data-task-list]');
    const panel = $('[data-task-panel]') || list;
    const aiSection = $('[data-ai-section]');
    const aiEnabled = Boolean(aiSection && root.dataset.aiOverviewUrl);
    const aiSubtitle = $('[data-ai-subtitle]'), aiQuickScan = $('[data-ai-quick-scan]'), aiReply = $('[data-ai-reply]');
    const aiIssues = $('[data-ai-issues]'), aiEmpty = $('[data-ai-empty]');
    const aiChatForm = $('[data-ai-chat-form]'), aiChatInput = $('[data-ai-chat-input]'), aiChatSend = $('[data-ai-chat-send]');
    const summary = $('[data-orb-summary]'); // Android 顶部任务岛，桌面仍使用独立圆钮。
    const reduced = () => matchMedia('(prefers-reduced-motion: reduce)').matches;
    const SPRING = 'cubic-bezier(0.32, 0.72, 0, 1)';
    const STACK = 3;

    const ACTIVE = ['running', 'waiting', 'queued'];
    // 已可播放和后台任务结束是两个不同的时间点。
    const written = task => task.kind === 'import' && task.files > 0 && task.core >= task.files;
    const active = task => ACTIVE.includes(task.state);
    const enriching = task => task.kind === 'import' && active(task) &&
        (written(task) || ['image', 'rating', 'derive', 'enrich'].includes(task.phase));
    const problem = task => ['failed', 'partial'].includes(task.state);
    const read = key => { try { const value = JSON.parse(sessionStorage.getItem(key) || '{}'); return value && typeof value === 'object' && !Array.isArray(value) ? value : {}; } catch { return {}; } };
    const save = (key, value) => { try { sessionStorage.setItem(key, JSON.stringify(Object.fromEntries(Object.entries(value).slice(-300)))); } catch {} };
    const seen = read('tasks-seen'), dismissed = read('tasks-dismissed'), posters = read('tasks-posters');
    const cached = read('tasks-state');
    let state = Array.isArray(cached.tasks) ? {tasks: cached.tasks, services: cached.services || [], active: !!cached.active, pending_issues: Number(cached.pending_issues || 0)} : {tasks: [], services: [], active: false, pending_issues: 0};
    let etag = null, timer = null, inFlight = false, requested = false, stopped = false, stale = false;
    let open = false, openSeq = 0, expandedId = null, ready = false, liveTimer = null, arriveMomentTimer = null, hiding = null, showingAnim = null;
    let incoming = new Set();  // 正在飞进来的任务：它们的圆形海报等落地再显示，不播淡入
    let aiState = {loading: false, busy: false, overview: null, reply: '', replyTone: ''};
    let lastPendingIssues = Number(state.pending_issues || 0);
    let aiLoadSeq = 0;
    let expandedIssueId = null;
    let morphSlot = null; // {issueId, optId} — 点击按钮后原地变形为输入框的槽位
    let aiDeferredRefresh = false;
    // 已拍板的待处理项：点下去就离场，不等服务端。resolving 是提交中的（失败要放回原位），
    // settled 记成功时刻，晚到的旧列表里再出现同一项时据此剔除，避免卡片闪回。
    const resolving = new Map(), settled = new Map(), issueErrors = new Map(), exitingIssues = new Set();
    const cardBusy = new Set(), expandedFiles = new Set(), hintDrafts = new Map(), autoAdvised = new Set();
    const rows = new Map(), stackNodes = new Map(), local = new Map(), placeholders = new Map(), leaving = new Map(), leaveAnims = new Map(), stackAnims = new Map(), pending = new Set(), errors = new Map();
    const signatures = new Map();
    const activeFlyers = new Set();
    let activeFlySettle = null;
    const MAX_FLIGHTS = 3;
    // 关联任务的逐集详情：只在展开时读取，之后随轮询更新（ETag 不变就不重画）
    const details = new Map(), loadingDetails = new Set(), picked = new Map();

    const labels = {metadata: '核对资料', probe: '读取参数', write: '写入媒体库', retry: '等待重试', queued: '排队', scan: '扫描', recognizing: '识别',
        rating: '刷新评分', 'imdb-download': '下载单集数据', 'imdb-build': '建立单集索引', complete: '完成', failed: '失败', partial: '需处理', cancelled: '已停止'};
    const STEPS = ['核对资料', '获取链接', '读取参数', '写入媒体库'];
    const KIND_ICON = {import: 'film', scan: 'folder', rating: 'star', imdb: 'database', local: 'list-todo'};

    const el = (tag, className = '', text = '') => {
        const node = document.createElement(tag); node.className = className; node.textContent = text; return node;
    };
    const icon = name => window.appIcon(name);
    const fingerprint = task => JSON.stringify([task.state, task.phase, task.detail, task.updated_at, task.done, task.total, task.issues]);
    const serviceName = service => state.services.find(item => item.service === service)?.name || service;
    const posterOf = task => task.poster ? root.dataset.imageBase + task.poster : posters[task.id] || '';
    const countLabel = (done, total) => total > 0 ? `${Math.min(done, total)}/${total}` : '';
    const titleUrl = task => {
        const titleId = task.kind === 'import' ? task.id.split(':')[1] : '';
        return /^(?:tt\d+|tmdb-(?:m|tv)-\d+|local-[a-z0-9]{6,24})$/.test(titleId || '') && root.dataset.titleUrl ? root.dataset.titleUrl.replace('__ID__', titleId) : '';
    };

    // 关联四步：当前在第几步（0–3，4 表示已写入），以及这一步完成的比例
    function stepOf(task) {
        const part = (done, total) => total > 0 ? Math.max(0, Math.min(1, done / total)) : 0;
        if (written(task) || ['complete', 'partial'].includes(task.state)) return {index: 4, part: 0, count: ''};
        if (task.phase === 'write') return {index: 3, part: part(task.core, task.files), count: countLabel(task.core, task.files)};
        if (task.phase === 'probe') return {index: 2, part: part(task.done, task.total), count: countLabel(task.done, task.total)};
        if (task.linked > 0) return {index: 1, part: part(task.linked, task.files), count: countLabel(task.linked, task.files)};
        return {index: 0, part: 0, count: ''};
    }

    // 0–1；未知进度返回 null
    function ratio(task) {
        if (!active(task)) return 1;
        if (task.state !== 'running') return null;
        if (enriching(task)) return task.total > 0 && task.done < task.total ? task.done / task.total : null;
        if (task.kind === 'import') { const step = stepOf(task); return Math.max(0.04, (step.index + step.part) / STEPS.length); }
        return task.total > 0 ? Math.max(0, Math.min(1, task.done / task.total)) : null;
    }

    // 排队的关联前面还有几项（按列表顺序数进行中和排队的关联）
    function ahead(task) {
        const queue = visible().filter(item => item.kind === 'import' && active(item) && !leaving.has(item.id));
        const index = queue.findIndex(item => item.id === task.id);
        return index < 0 ? 0 : index;
    }

    function caption(task) {
        if (task.state === 'cancelled') return '已停止';
        if (leaving.has(task.id) || task.state === 'complete') return task.kind === 'import' ? (task.files > 0 ? `已入库 ${task.files} 个视频` : '关联完成') : '完成';
        if (enriching(task)) {
            const label = task.state === 'waiting' ? '等待重试' : task.state === 'queued' ? '等待补资料' :
                ({image: '补图', rating: '更新评分', derive: '生成预览'})[task.phase] || '补充资料';
            return [written(task) ? '已入库 ·' : `已入库 ${task.core}/${task.files} ·`, label, countLabel(task.done, task.total)].filter(Boolean).join(' ');
        }
        if (task.state === 'waiting') return '等待重试';
        if (task.submitting) return '正在提交';
        if (task.state === 'queued') {
            if (task.kind !== 'import') return '排队中';
            const count = ahead(task);
            return count ? `排队中 · 前面还有 ${count} 项` : '排队中 · 下一个开始';
        }
        if (task.state === 'failed') return task.kind === 'import' ? '关联失败' : '失败';
        if (task.state === 'partial') return '需处理';
        if (task.kind === 'import') { const step = stepOf(task); return [STEPS[step.index], step.count].filter(Boolean).join(' '); }
        return [labels[task.phase] || task.phase || '进行中', countLabel(task.done, task.total)].filter(Boolean).join(' ');
    }

    function countdown(until) {
        const time = el('time', 'task-countdown'); time.dataset.until = until; return time;
    }
    function updateClocks() {
        if (document.hidden) return;
        root.querySelectorAll('[data-until]').forEach(node => {
            const seconds = Math.max(0, Math.ceil(Number(node.dataset.until) - Date.now() / 1000));
            node.textContent = seconds > 3600 ? `${Math.ceil(seconds / 3600)}h` : seconds > 90 ? `${Math.ceil(seconds / 60)}m` : `${seconds}s`;
            node.title = seconds ? `约 ${seconds} 秒后可重试` : '等待下一次状态更新';
        });
    }

    // ---- 哪些任务留着 -------------------------------------------------------

    function all() {
        const known = new Set(state.tasks.map(task => task.id));
        for (const id of placeholders.keys()) if (known.has(id)) placeholders.delete(id);
        return [...state.tasks, ...placeholders.values(), ...local.values()];
    }
    // 列表顺序：正在结束的、进行中的、排队的在前，需处理的在后
    const rank = task => leaving.has(task.id) ? 0 : task.state === 'running' && active(task) ? 1 : active(task) ? 2 : 3;
    function visible() {
        return all().filter(task => leaving.has(task.id) || (active(task) || problem(task)) && dismissed[task.id] !== fingerprint(task))
            .map((task, index) => [task, index]).sort(([a, i], [b, j]) => rank(a) - rank(b) || i - j).map(([task]) => task);
    }
    function dismiss(task) {
        dismissed[task.id] = fingerprint(task); save('tasks-dismissed', dismissed);
    }

    // 本次浏览中看着结束的任务：先显示“完成”，再滑出；之前就已结束的直接清掉。
    function observe() {
        let changed = false;
        for (const task of all()) {
            if (active(task) && dismissed[task.id]) { delete dismissed[task.id]; changed = true; }
            const wasActive = ACTIVE.includes(seen[task.id]);
            if (!active(task) && !problem(task) && dismissed[task.id] !== fingerprint(task) && !leaving.has(task.id)) {
                if (wasActive) {
                    leaving.set(task.id, setTimeout(() => leave(task.id), 2400));
                    moment(task.name, task.state === 'cancelled' ? '已停止' : task.kind === 'import' ? '关联完成' : '完成', task.state === 'cancelled' ? '' : 'success');
                } else { dismissed[task.id] = fingerprint(task); changed = true; }
            }
            if (wasActive && problem(task)) moment(task.name, task.state === 'failed' ? (task.kind === 'import' ? '关联失败' : '失败') : '需处理', task.state === 'failed' ? 'danger' : 'warning');
            if (active(task) && leaveAnims.has(task.id)) {
                leaveAnims.get(task.id).forEach(anim => anim.cancel());
                leaveAnims.delete(task.id);
                clearTimeout(leaving.get(task.id));
                leaving.delete(task.id);
            }
            if (!active(task) && leaving.has(task.id) && problem(task)) {
                leaveAnims.get(task.id)?.forEach(anim => anim.cancel());
                leaveAnims.delete(task.id);
                clearTimeout(leaving.get(task.id));
                leaving.delete(task.id);
            }
            seen[task.id] = active(task) || problem(task) ? task.state : 'complete';
        }
        if (changed) save('tasks-dismissed', dismissed);
        save('tasks-seen', seen);
    }

    // 向右滑出：列表打开时是那张卡片（之后收起高度）；收起时是叠放里的那张海报，后面的往右接上。
    function leave(id, commit = () => { const task = all().find(item => item.id === id); if (task) dismiss(task); }) {
        clearTimeout(leaving.get(id));
        leaveAnims.get(id)?.forEach(anim => anim.cancel());
        leaveAnims.delete(id);
        rows.get(id)?.resizeAnimation?.cancel();
        let settled = false;
        const finish = () => {
            if (settled) return;
            settled = true;
            leaveAnims.delete(id);
            leaving.delete(id);
            commit();
            if (expandedId === id) expandedId = null;
            render();
        };
        const card = rows.get(id)?.node, poster = stackNodes.get(id);
        const target = open ? card : poster;
        if (reduced() || root.hidden || !target?.isConnected) return finish();
        const anims = [];
        leaveAnims.set(id, anims);
        const animation = target.animate([
            {transform: 'translateX(0) scale(1)', opacity: 1},
            {transform: `translateX(${open ? '2.25rem' : '1.5rem'}) scale(${open ? 0.98 : 0.84})`, opacity: 0},
        ], {duration: 240, easing: 'ease-out', fill: 'forwards'});
        anims.push(animation);
        animation.finished.then(() => {
            if (leaveAnims.get(id) !== anims) return;
            // 收起时：先保留这张透明的海报，让重画时记下其余海报的旧位置，再一起往右平移接上
            if (!open || target !== card || !card.isConnected) return finish();
            const collapse = card.animate([{height: `${card.offsetHeight}px`, marginBottom: '0px'}, {height: '0px', marginBottom: '-0.5rem'}], {duration: 160, easing: 'ease-out', fill: 'forwards'});
            anims.push(collapse);
            collapse.finished.then(() => {
                if (leaveAnims.get(id) !== anims) return;
                rows.delete(id); card.remove(); finish();
            }, () => {});
        }, () => {});
    }

    // ---- 收起状态：圆钮 -----------------------------------------------------

    function thumb(task, className) {
        const frame = el('span', className);
        frame.append(icon(task ? KIND_ICON[task.kind] || 'list-todo' : aiEnabled && !state.services.length ? 'sparkles' : 'hourglass'));
        const src = task?.kind === 'import' ? posterOf(task) : '';
        if (src) {
            const img = el('img'); img.alt = ''; img.decoding = 'async'; img.src = src;
            img.addEventListener('error', () => { img.remove(); frame.classList.remove('has-image'); });
            frame.append(img);
            frame.classList.add('has-image');
        }
        return frame;
    }
    const artClass = task => task?.kind === 'import' ? 'island-poster' : 'island-glyph';
    const artKey = task => JSON.stringify(task ? [task.kind, posterOf(task)] : [aiEnabled && !state.services.length ? 'ai-idle' : 'services']);

    function ring(task) {
        if (!orbRing.firstChild) orbRing.innerHTML = '<svg viewBox="0 0 36 36"><circle class="ring-track" cx="18" cy="18" r="16"/><circle class="ring-value" cx="18" cy="18" r="16" pathLength="100"/></svg>';
        const idleAi = !task && aiEnabled && !state.services.length;
        orbRing.hidden = idleAi;
        if (idleAi) return;
        const value = task ? ratio(task) : null;
        const running = task && active(task);
        orbRing.classList.toggle('is-indeterminate', Boolean(running && value === null && task.state === 'running'));
        orbRing.style.setProperty('--ring', !task ? 0 : running ? Math.round((value ?? 0) * 100) : 100);
        orbRing.dataset.tone = !task ? 'warning' : leaving.has(task.id) ? 'success' : task.state === 'failed' ? 'danger' : problem(task) ? 'warning' : '';
    }

    // 叠放的海报：DOM 顺序从后往前（最右是最前一张）。位置变化用 FLIP 平移过去，新来的从左边淡入。
    function renderStack(tasks) {
        const idleKey = aiEnabled && !state.services.length ? 'ai-idle' : 'services';
        const shown = tasks.length ? tasks.slice(0, STACK) : [null];
        const ids = shown.map(task => task?.id || idleKey);
        const before = new Map([...stackNodes].map(([id, node]) => [id, node.getBoundingClientRect().left]));
        for (const [id, node] of stackNodes) if (!ids.includes(id)) { node.remove(); stackNodes.delete(id); }
        const fresh = [];
        [...shown].reverse().forEach((task, index) => {
            const id = task?.id || idleKey;
            let node = stackNodes.get(id);
            if (!node) { node = el('span', 'orb-stack-item'); node.dataset.id = id; stackNodes.set(id, node); fresh.push(node); }
            const key = artKey(task);
            if (node.dataset.key !== key) { node.dataset.key = key; node.replaceChildren(thumb(task, artClass(task))); }
            if (stack.children[index] !== node) stack.insertBefore(node, stack.children[index] || null);
        });
        if (!summary) stack.lastElementChild.append(orbRing);
        ring(shown[0]);
        orbMore.textContent = tasks.length > STACK ? `+${tasks.length - STACK}` : '';
        if (!ready || reduced() || orb.hidden) return;
        for (const [id, node] of stackNodes) {
            const from = before.get(id);
            if (from === undefined) continue;
            const delta = from - node.getBoundingClientRect().left;
            if (Math.abs(delta) > 0.5) {
                stackAnims.get(id)?.cancel();
                stackAnims.set(id, node.animate([{transform: `translateX(${delta}px)`}, {transform: 'translateX(0)'}], {duration: 320, easing: SPRING}));
            }
        }
        fresh.filter(node => !incoming.has(node.dataset.id)).forEach(node => {
            const id = node.dataset.id;
            stackAnims.get(id)?.cancel();
            stackAnims.set(id, node.animate([{opacity: 0, transform: 'translateX(-0.625rem) scale(0.75)'}, {opacity: 1, transform: 'none'}], {duration: 280, easing: SPRING}));
        });
    }

    function headline(tasks) {
        if (!tasks.length) {
            if (state.services.length) return ['接口等待恢复', state.services.map(item => item.name).join('、')];
            const pendingCount = Number(state.pending_issues || 0);
            return ['AI 导入助手', pendingCount > 0 ? `${pendingCount} 项待确认` : '更新网盘与异常整理'];
        }
        if (tasks.length === 1) return [tasks[0].name, caption(tasks[0])];
        const running = tasks.filter(task => active(task) && task.state === 'running').length;
        const queued = tasks.filter(task => active(task) && task.state !== 'running').length;
        const problems = tasks.filter(task => problem(task) && !leaving.has(task.id)).length;
        const parts = [running ? `${running} 进行中` : '', queued ? `${queued} 排队` : '', problems ? `${problems} 需处理` : ''].filter(Boolean).join(' · ');
        return [tasks.every(task => task.kind === 'import') ? `关联 ${tasks.length} 部` : `${tasks.length} 项任务`, parts || caption(tasks[0])];
    }

    // 实时活动：圆钮横向展开成胶囊显示这件事，几秒后缩回。
    function moment(title, text, tone = '') {
        if (!ready || open) return;
        clearTimeout(liveTimer);
        orbTitle.textContent = title; orbCaption.textContent = text;
        orb.dataset.moment = tone;
        orb.classList.add('is-live');
        liveTimer = setTimeout(() => { orb.classList.remove('is-live'); delete orb.dataset.moment; liveTimer = null; render(); }, 2800);
    }

    function compactLabel(tasks) {
        if (open) return tasks.length ? `后台任务 · ${tasks.length}` : 'AI 导入助手';
        if (stale) return '正在重连';
        if (!tasks.length) {
            if (state.services.length) return '等待恢复';
            const pendingCount = Number(state.pending_issues || 0);
            return pendingCount > 0 ? `${pendingCount} 项待确认` : 'AI 导入';
        }
        if (tasks.length > 1) return `${tasks.length} 项任务`;
        const task = tasks[0];
        if (task.state === 'queued') return '排队中';
        if (task.state !== 'running' || !active(task)) return caption(task);
        const value = ratio(task);
        const label = {scan: '扫描', rating: '评分', import: '关联', imdb: '更新'}[task.kind];
        if (value === null) return label ? label + '中' : '进行中';
        return [label, Math.round(value * 100) + '%'].filter(Boolean).join(' ');
    }

    function renderHosts(tasks) {
        const hasTasks = tasks.length > 0 || state.services.length > 0;
        const showing = hasTasks || aiEnabled;
        const pendingCount = Number(state.pending_issues || 0);
        const alert = stale ? 'warning' : tasks.some(task => task.state === 'failed' && !leaving.has(task.id)) ? 'danger' : tasks.some(task => problem(task) && !leaving.has(task.id)) ? 'warning' : '';
        let [title, text] = headline(tasks);
        if (stale) text = '连接中断，正在重试';
        orb.dataset.alert = alert;
        orb.classList.toggle('is-idle-ai', !hasTasks && aiEnabled);
        if (orbBadge) {
            const showBadge = !hasTasks && aiEnabled && pendingCount > 0;
            orbBadge.hidden = !showBadge;
            orbBadge.textContent = showBadge ? (pendingCount > 99 ? '99+' : String(pendingCount)) : '';
        }
        if (summary) summary.textContent = compactLabel(tasks);
        if (!liveTimer) { orbTitle.textContent = title; orbCaption.textContent = text; }
        orb.setAttribute('aria-label', hasTasks
            ? `后台任务：${title}，${text}。点击${open ? '收起' : '查看'}`
            : `AI 导入助手：${text}。点击${open ? '收起' : '打开'}`);
        orb.title = hasTasks
            ? tasks.map(task => `${task.name} · ${caption(task)}`).join('\n')
            : (pendingCount > 0 ? `AI 导入助手 · ${pendingCount} 项待确认` : 'AI 导入助手 · 更新网盘或一键解决导入异常');
        if (showing) {
            hiding?.cancel(); hiding = null;
            root.hidden = false;
            if (orb.hidden) {
                orb.hidden = false;
                if (summary && ready && hasTasks) moment(title, text);
                if (ready && !reduced()) {
                    showingAnim?.cancel();
                    showingAnim = (summary ? root : orb).animate([{opacity: 0, transform: 'scale(0.84)'}, {opacity: 1, transform: 'scale(1)'}], {duration: 220, easing: SPRING});
                }
            }
            renderStack(tasks);
        } else if (!orb.hidden && !hiding) {
            if (open) return setOpen(false, {focus: false});
            const done = () => { hiding = null; orb.hidden = true; root.hidden = true; stack.replaceChildren(); stackNodes.clear(); stackAnims.clear(); };
            if (!ready || reduced()) return done();
            showingAnim?.cancel(); showingAnim = null;
            hiding = (summary ? root : orb).animate([{opacity: 1, transform: 'scale(1)'}, {opacity: 0, transform: 'scale(0.9)'}], {duration: 160, easing: 'ease-out', fill: 'forwards'});
            hiding.finished.then(() => { hiding?.cancel(); done(); }, () => {});
        }
    }

    // ---- 展开状态：胶囊卡片 -------------------------------------------------

    function progressTrack(task, track) {
        const value = ratio(task);
        track.className = `task-progress${value === null ? ' is-indeterminate' : ''}`;
        const percent = Math.round((value ?? 0) * 100);
        track.style.setProperty('--progress-scale', value === null ? '0.25' : String(percent / 100));
        track.setAttribute('role', 'progressbar');
        track.setAttribute('aria-label', task.name);
        track.setAttribute('aria-valuetext', caption(task));
        track.setAttribute('aria-valuemin', '0'); track.setAttribute('aria-valuemax', '100');
        if (value === null) track.removeAttribute('aria-valuenow'); else track.setAttribute('aria-valuenow', percent);
        return percent;
    }

    function renderCard(task) {
        let row = rows.get(task.id);
        if (!row) {
            const node = el('li', 'island-card'); node.dataset.taskId = task.id;
            const head = el('button', 'island-card-head'); head.type = 'button';
            const detailId = `island-task-${rows.size}-${Date.now().toString(36)}`;
            head.setAttribute('aria-controls', detailId);
            const text = el('span', 'island-card-text'), top = el('span', 'island-card-top');
            const name = el('span', 'island-card-name'), value = el('span', 'island-card-value'), meta = el('span', 'island-card-caption'), track = el('span');
            top.append(name, value);
            text.append(top, meta, track);
            head.append(el('span'), text);
            head.addEventListener('click', () => toggleTask(node.dataset.taskId));
            const detail = el('div', 'island-card-detail'); detail.id = detailId; detail.hidden = true;
            // 完成时在百分比的位置换成“打开作品页”（链接不能放进按钮里，所以叠在卡片右上角）
            const link = el('a', 'island-card-link', '打开作品页'); link.hidden = true;
            // 进行中、排队中的任务在卡片右侧直接给“停止”（按钮不能放进卡片头部的按钮里，所以叠在右侧）
            const stop = el('button', 'btn icon-btn island-card-stop'); stop.type = 'button'; stop.hidden = true;
            stop.append(icon('x'));
            stop.addEventListener('click', () => { const current = all().find(item => item.id === node.dataset.taskId); if (current) action(current, 'cancel'); });
            node.append(head, link, stop, detail);
            row = {node, head, name, value, meta, track, link, stop, detail}; rows.set(task.id, row);
        }
        const finishing = leaving.has(task.id) || !active(task) && !problem(task);
        row.node.classList.toggle('is-problem', problem(task) && !finishing);
        row.node.classList.toggle('is-failed', task.state === 'failed');
        row.node.classList.toggle('is-done', finishing);
        const key = artKey(task);
        if (row.head.dataset.key !== key) { row.head.dataset.key = key; row.head.firstChild.replaceWith(thumb(task, artClass(task))); }
        // 完成的任务只剩一行“关联完成”，不再展开
        const expanded = expandedId === task.id && !finishing;
        row.name.textContent = task.name;
        row.meta.textContent = caption(task);
        const percent = progressTrack(task, row.track);
        const running = active(task) && !finishing && task.state === 'running';
        // 排队、等待重试时没有进度可画。展开时也保留这条总进度，卡片头部高度不变，展开时内容不会跳
        row.track.hidden = !running;
        row.value.textContent = running && ratio(task) !== null ? `${percent}%` : '';
        row.head.setAttribute('aria-expanded', String(expanded));
        row.head.setAttribute('aria-label', `${task.name}，${row.meta.textContent}，${expanded ? '收起' : '展开'}详情`);
        const href = finishing && task.state !== 'cancelled' ? titleUrl(task) : '';
        row.link.hidden = !href;
        if (href) { row.link.href = href; row.link.setAttribute('aria-label', `打开作品页：${task.name}`); }
        row.stop.hidden = expanded || finishing || !active(task) || actionType(task) !== 'cancel';
        row.stop.disabled = pending.has(task.id);
        row.stop.setAttribute('aria-label', `${stopLabel(task)}：${task.name}`);
        row.stop.title = stopLabel(task);
        row.detail.hidden = !expanded;
        if (expanded) renderDetail(task, row.detail);
        return row.node;
    }

    function renderSteps(task) {
        const step = stepOf(task);
        const steps = el('ol', 'island-steps');
        steps.setAttribute('aria-label', '关联进度');
        STEPS.forEach((label, index) => {
            const stepState = index < step.index ? 'done' : index === step.index ? 'active' : 'pending';
            const item = el('li', 'island-step'); item.dataset.state = stepState;
            const bar = el('span', 'island-step-bar');
            if (stepState === 'active') {
                const clamped = Math.max(6, Math.round(step.part * 100));
                bar.style.setProperty('--part-scale', String(clamped / 100));
            }
            // “获取链接”“读取参数”按文件计数，标在步骤名下面
            const count = (index === 1 || index === 2) && stepState !== 'pending' && task.files > 1 ?
                (stepState === 'done' ? countLabel(task.files, task.files) : step.count || countLabel(0, task.files)) : '';
            const text = el('span', 'island-step-label', label);
            if (count) text.append(el('span', 'island-step-count', count));
            item.append(bar, text);
            item.setAttribute('aria-label', `${label}：${{done: '已完成', active: '进行中', pending: '未开始'}[stepState]}${count ? ` ${count}` : ''}`);
            steps.append(item);
        });
        return steps;
    }

    const actionType = task => task.localAction ? 'retry' : task.cancel_ids?.length ? 'cancel' :
        task.retry_ids?.length || problem(task) && ['scan', 'rating', 'imdb'].includes(task.kind) ? 'retry' : null;
    const stopLabel = task => task.kind === 'scan' ? '停止扫描' : enriching(task) ? '停止补资料' : task.state === 'queued' ? '取消排队' : '停止关联';

    // 扫描、评分、IMDb：只用汇总里已有的字段，没有的不编
    function otherLine(task) {
        if (task.kind === 'scan') {
            if (task.phase === 'recognizing') return [task.total ? `已识别 ${countLabel(task.done, task.total)}` : '', task.detail].filter(Boolean).join(' · ');
            return task.total ? `已扫描目录 ${countLabel(task.done, task.total)}` : '正在列出目录';
        }
        if (task.kind === 'rating') return [task.detail ? `正在刷新：${task.detail}` : '', countLabel(task.done, task.total)].filter(Boolean).join(' · ');
        return task.detail || '';
    }

    const FILE_STATE = {done: '已关联', active: '进行中', pending: '等待', failed: '失败', skipped: '未写入'};
    const fileLabel = file => [file.position, file.name, file.detail].filter(Boolean).join(' · ');

    // 逐集小格：每个视频一格，按季分行；悬停或点按在下面一行显示文件名和读到的参数，默认那一行是各状态的计数
    function fileGrid(task, files) {
        const wrap = el('div', 'island-files');
        const grid = el('div', 'island-files-grid');
        const seasons = new Map();
        files.forEach((file, index) => {
            const key = file.season ?? '';
            if (!seasons.has(key)) seasons.set(key, []);
            seasons.get(key).push([file, index]);
        });
        for (const [season, items] of seasons) {
            const line = el('div', 'island-files-row');
            line.append(el('span', 'island-files-season', season === '' ? '其他' : `S${season}`));
            const cells = el('span', 'island-files-cells');
            items.forEach(([file, index]) => {
                // 不进 Tab 顺序（一部剧可能有上百格）；屏幕阅读器仍能逐格读到
                const cell = el('button', 'island-file'); cell.type = 'button'; cell.tabIndex = -1;
                if (summary) {
                    const episode = /^S\d+E(\d+)$/.exec(file.position);
                    if (episode) cell.textContent = String(Number(episode[1]));
                }
                cell.dataset.state = file.state; cell.dataset.index = index;
                cell.setAttribute('aria-label', `${fileLabel(file)}（${FILE_STATE[file.state] || ''}）`);
                cell.setAttribute('aria-pressed', String(picked.get(task.id) === index));
                cells.append(cell);
            });
            line.append(cells);
            grid.append(line);
        }
        const counts = Object.entries(FILE_STATE).map(([key, name]) => [name, files.filter(file => file.state === key).length])
            .filter(([, count]) => count).map(([name, count]) => `${name} ${count}`).join(' · ');
        const info = el('p', 'island-files-info text-truncate');
        const show = index => {
            const file = files[index];
            info.textContent = file ? fileLabel(file) : counts;
            info.title = info.textContent;
        };
        show(picked.get(task.id));
        grid.addEventListener('pointerover', event => { const cell = event.target.closest('.island-file'); if (cell) show(Number(cell.dataset.index)); });
        grid.addEventListener('pointerleave', () => show(picked.get(task.id)));
        grid.addEventListener('click', event => {
            const cell = event.target.closest('.island-file');
            if (!cell) return;
            const index = Number(cell.dataset.index);
            if (picked.get(task.id) === index) picked.delete(task.id); else picked.set(task.id, index);
            grid.querySelectorAll('.island-file').forEach(node => node.setAttribute('aria-pressed', String(picked.get(task.id) === Number(node.dataset.index))));
            show(picked.get(task.id));
        });
        wrap.append(grid, info);
        return wrap;
    }

    // 展开内容只放“现在怎么样”：第一行是类型 · 年份 · 视频数；进行中给四步、正在处理的文件和逐集小格，
    // 等待给接口、原因、倒计时和第几次重试，出错按集列原因并配重试 / 忽略。
    function renderDetail(task, target) {
        const info = task.kind === 'import' ? details.get(task.id)?.data : null;
        const signature = JSON.stringify([task, pending.has(task.id), errors.get(task.id), leaving.has(task.id), info, picked.get(task.id)]);
        if (signatures.get(task.id) === signature && target.childElementCount) return;
        signatures.set(task.id, signature);
        const focusedRole = target.contains(document.activeElement) ? document.activeElement.dataset.role : null;
        target.replaceChildren();
        const finishing = leaving.has(task.id) || !active(task) && !problem(task);
        const files = info?.files || [];
        if (info?.meta) target.append(el('p', 'island-meta text-truncate', info.meta));
        if (task.core > 0 && titleUrl(task)) {
            const link = el('a', 'btn btn-sm chip-btn align-self-start', '打开作品页');
            link.href = titleUrl(task);
            target.append(link);
        }
        if (enriching(task)) {
            const lines = (task.stages || []).filter(item => ['image', 'rating', 'derive'].includes(item.key))
                .map(item => `${item.name} ${countLabel(item.done, item.total) || item.done}${item.failed ? `（失败 ${item.failed}）` : ''}`);
            target.append(el('p', '', lines.join(' · ') || '正在准备图片和评分'));
        } else if (task.kind === 'import' && task.state === 'running') target.append(renderSteps(task));
        if (active(task)) {
            const current = task.current?.length ? task.current.join('、') + (task.current_more ? ` 等 ${task.current.length + task.current_more} 个` : '') : '';
            const line = info?.current ? `正在读取 ${info.current}` : current ? `正在处理：${current}` :
                task.kind !== 'import' ? otherLine(task) : task.placeholder ? '已提交，等待开始' : '';
            if (line) { const node = el('p', 'text-truncate', line); node.title = line; target.append(node); }
            if (task.state === 'waiting' && task.retry_at && !Object.keys(task.waits || {}).length) {
                const note = el('p', 'text-warning-emphasis', '等待服务恢复，');
                note.append(countdown(task.retry_at), '后自动重试。');
                target.append(note);
            }
            for (const [service, wait] of Object.entries(task.waits || {})) {
                const note = el('p', 'text-warning-emphasis', `${serviceName(service)} · ${wait.reason}`);
                if (wait.until || task.retry_at) { note.append(' · '); note.append(countdown(wait.until || task.retry_at)); }
                if (task.attempts > 1) note.append(` · 第 ${task.attempts} 次重试`);
                target.append(note);
            }
        }
        // 电影只有一个视频：不画格子，写成一行“文件名 · 参数”（出错时原因写在下面的错误列表里，这里只留文件名）
        if (files.length === 1 && !finishing) {
            const file = files[0];
            const line = el('p', 'text-truncate', ['done', 'active'].includes(file.state) ? fileLabel({...file, position: ''}) : file.name);
            line.title = line.textContent; target.append(line);
        }
        else if (files.length > 1 && !finishing) target.append(fileGrid(task, files));
        if (problem(task) && !finishing) {
            // 多个视频才需要“已入库 10 集，2 集失败”这样的汇总；单个视频看卡片上的“关联失败”就够了
            if (info?.outcome && files.length > 1) target.append(el('p', 'island-outcome', info.outcome));
            const failedFiles = files.filter(file => file.state === 'failed');
            const positions = new Set(failedFiles.map(file => file.position).filter(Boolean));
            const reasons = new Set(failedFiles.map(file => file.detail));
            const issues = [
                // 汇总里的问题与按集列出的重复时跳过（同一集或同一原因）
                ...(task.issues || []).filter(issue => !(issue.stage === 'probe' && !issue.label) && !positions.has(issue.label) && !reasons.has(issue.reason))
                    .map(issue => [issue.label, issue.service && serviceName(issue.service), issue.reason].filter(Boolean).join(' · ')),
            ].filter(Boolean);
            if (failedFiles.length || issues.length) {
                const box = el('ul', 'island-issues');
                failedFiles.slice(0, 5).forEach(file => {
                    const line = el('li', '', `${file.position || file.name} · ${file.detail}`);
                    if (file.job_id && !active(task)) {
                        const retry = el('button', 'btn btn-sm chip-btn ms-2', '重试此文件');
                        retry.type = 'button'; retry.disabled = pending.has(task.id);
                        retry.setAttribute('aria-label', `重试 ${file.position || file.name}`);
                        retry.addEventListener('click', () => action(task, 'retry', file));
                        line.append(retry);
                    }
                    box.append(line);
                });
                if (failedFiles.length > 5) box.append(el('li', '', `另有 ${failedFiles.length - 5} 个文件失败`));
                [...new Set(issues)].forEach(issue => box.append(el('li', '', issue)));
                target.append(box);
            }
        }
        if (errors.get(task.id)) { const error = el('p', 'text-danger-emphasis', errors.get(task.id)); error.setAttribute('role', 'alert'); target.append(error); }
        const actions = el('div', 'island-actions');
        if (problem(task) && !finishing) {
            const ignore = el('button', 'btn btn-sm chip-btn', '忽略'); ignore.type = 'button'; ignore.dataset.role = 'ignore';
            ignore.setAttribute('aria-label', `忽略任务：${task.name}`);
            ignore.addEventListener('click', () => leave(task.id));
            actions.append(ignore);
        }
        const type = actionType(task);
        if (type && !finishing && !(type === 'cancel' && !active(task))) {
            const button = el('button', `btn btn-sm ${type === 'cancel' ? 'chip-btn' : 'media-primary-action is-compact'}`, task.actionLabel || (type === 'cancel' ? stopLabel(task) : '重试'));
            button.type = 'button'; button.dataset.role = 'action'; button.disabled = pending.has(task.id);
            button.addEventListener('click', () => action(task, type));
            actions.append(button);
        }
        if (actions.childElementCount) target.append(actions);
        if (!target.childElementCount) target.append(el('p', '', caption(task)));
        if (focusedRole) (target.querySelector(`[data-role="${focusedRole}"]:not(:disabled)`) || rows.get(task.id)?.head)?.focus({preventScroll: true});
        updateClocks();
    }

    function pipelineCard(data) {
        const card = list.querySelector('.island-pipeline') || el('li', 'island-pipeline p-3');
        card.replaceChildren(el('div', 'fw-semibold mb-2', data.titles ? `已入库 ${data.titles} 部 · ${data.files} 个视频` : '正在整理媒体库'));
        for (const [name, done, total] of [
            ['扫描目录项', data.scanned, data.total], ['识别作品', data.recognized, data.to_recognize],
            ['关联视频', data.files, data.file_total], ['补充图片', data.images, data.planned],
            ['查询评分', data.ratings, data.rating_total],
        ]) {
            if (!total) continue;
            const row = el('div', 'd-flex align-items-center gap-2 small mt-1');
            const bar = el('span', 'progress flex-grow-1');
            const filled = el('span', 'progress-bar');
            filled.style.width = `${Math.min(100, 100 * done / total)}%`;
            bar.append(filled);
            row.append(el('span', '', name), bar, el('span', 'text-end text-body-secondary', countLabel(done, total)));
            card.append(row);
        }
        const speed = data.transfer?.bytes_per_second || 0;
        if (speed || data.transfer?.active) {
            const rate = speed >= 1048576 ? `${(speed / 1048576).toFixed(1)} MiB/s` : `${Math.round(speed / 1024)} KiB/s`;
            const note = el('div', 'small mt-2 text-body-secondary', `图片下载 · ${rate} · ${data.transfer.active} 路请求中`);
            note.title = '近 5 秒接收的图片数据，不含本地缓存';
            card.append(note);
        }
        return card;
    }

    function renderList(tasks) {
        if (!open) return;
        // 开启 AI 导入助手时，失败的导入任务与已结束的扫描提醒都已归口到 AI 列表，避免顶部重复堆叠卡片
        const displayTasks = aiEnabled
            ? tasks.filter(task => active(task) || leaving.has(task.id) || (task.kind !== 'import' && task.kind !== 'scan'))
            : tasks;
        const ids = new Set(displayTasks.map(task => task.id));
        for (const [id, row] of rows) if (!ids.has(id) && !row.node.getAnimations().length) { row.node.remove(); rows.delete(id); signatures.delete(id); details.delete(id); picked.delete(id); }
        const nodes = [];
        if (!aiEnabled && state.pipeline) nodes.push(pipelineCard(state.pipeline));
        else list.querySelector('.island-pipeline')?.remove();
        if (state.services.length) {
            const note = list.querySelector('.island-note') || el('li', 'island-note');
            note.replaceChildren(icon('hourglass'), el('span', '', state.services.map(service => `${service.name} · ${service.reason}`).join('；')));
            const until = Math.min(...state.services.map(service => service.until || Infinity));
            if (Number.isFinite(until)) note.append(countdown(until));
            nodes.push(note);
        } else list.querySelector('.island-note')?.remove();
        nodes.push(...displayTasks.map(renderCard));
        const queued = displayTasks.filter(task => task.kind === 'import' && task.state === 'queued' && !enriching(task) && task.cancel_ids?.length && !leaving.has(task.id));
        let footer = list.querySelector('.island-footer');
        if (queued.length > 1) {
            if (!footer) {
                footer = el('li', 'island-footer');
                const button = el('button', 'btn btn-sm chip-btn'); button.type = 'button';
                button.addEventListener('click', () => cancelQueued(button));
                footer.append(button);
            }
            const button = footer.firstChild;
            button.textContent = `取消排队中的 ${queued.length} 项`;
            button.disabled = queuedPending;
            nodes.push(footer);
        } else footer?.remove();
        nodes.forEach((node, index) => { if (list.children[index] !== node) list.insertBefore(node, list.children[index] || null); });
        if (aiEnabled) list.hidden = nodes.length === 0;
        updateClocks();
    }

    // ---- AI 导入助手：决策卡 + 轻对话 -------------------------------------

    async function aiJson(url, body) {
        const response = await fetch(url, {
            method: body === undefined ? 'GET' : 'POST',
            headers: body === undefined ? {Accept: 'application/json'} : {'Content-Type': 'application/json', Accept: 'application/json'},
            body: body === undefined ? undefined : JSON.stringify(body),
            cache: 'no-store',
        });
        const data = await response.json().catch(() => ({}));
        if (!response.ok || data.ok === false) {
            throw new Error(data.error || data.message || `操作失败（HTTP ${response.status}）`);
        }
        return data;
    }

    const isTypingInAi = () => Boolean(document.activeElement && aiIssues?.contains(document.activeElement) && document.activeElement.tagName === 'INPUT');

    // 收下一份待处理列表：剔除提交中的、以及在这次请求发出之后才处理完的项
    function acceptOverview(data, requestedAt) {
        const issues = data.issues || [];
        const kept = issues.filter(issue => !resolving.has(issue.id) && !(settled.get(issue.id) > requestedAt));
        aiState.overview = {...data, issues: kept};
        setPendingCount(Math.max(kept.length, Number(data.issue_count || 0) - (issues.length - kept.length)));
    }

    function setPendingCount(count) {
        if (aiState.overview) aiState.overview.issue_count = count;
        state.pending_issues = count;
        lastPendingIssues = count;
    }

    async function loadAiOverview({silent = false} = {}) {
        if (!aiEnabled) return;
        const seq = ++aiLoadSeq, requestedAt = performance.now();
        if (!silent) { aiState.loading = true; renderAi(); }
        try {
            const data = await aiJson(root.dataset.aiOverviewUrl);
            if (seq !== aiLoadSeq) return;
            acceptOverview(data, requestedAt);
            renderHosts(visible());
        } catch (error) {
            if (seq !== aiLoadSeq) return;
            if (!silent) { aiState.reply = error.message; aiState.replyTone = 'danger'; }
        } finally {
            if (seq === aiLoadSeq) {
                aiState.loading = false;
                if (silent && isTypingInAi()) {
                    aiDeferredRefresh = true;
                    renderAiHeader();
                } else {
                    renderAi();
                }
            }
        }
    }

    function issuePosterSrc(issue) {
        if (issue.poster) return root.dataset.imageBase + issue.poster;
        if (issue.tmdb_id && root.dataset.posterUrl) {
            const type = issue.media_type === 'movie' ? 'movie' : 'tv';
            return `${root.dataset.posterUrl}?type=${encodeURIComponent(type)}&tmdb_id=${encodeURIComponent(issue.tmdb_id)}`;
        }
        return '';
    }

    function issuePosterThumb(issue) {
        const frame = el('span', 'ai-poster');
        const fallbackIcon = ['non_media', 'unrecognized'].includes(issue.category) && !issue.tmdb_id ? 'folder' : 'film';
        frame.append(icon(fallbackIcon));
        const src = issuePosterSrc(issue);
        if (src) {
            const img = el('img');
            img.alt = '';
            img.loading = 'lazy';
            img.decoding = 'async';
            img.src = src;
            img.addEventListener('error', () => { img.remove(); frame.classList.remove('has-image'); });
            frame.append(img);
            frame.classList.add('has-image');
        }
        return frame;
    }

    function openMorphSlot(issueId, optId, triggerBtn = null) {
        const commit = () => {
            morphSlot = {issueId, optId};
            renderAi({animateMorph: true});
            const input = aiIssues.querySelector(`[data-issue-id="${CSS.escape(issueId)}"] .ai-morph-input`);
            if (input) {
                input.focus({preventScroll: true});
                input.setSelectionRange(input.value.length, input.value.length);
            }
        };
        const label = triggerBtn?.querySelector('.ai-action-label');
        if (label && !reduced()) {
            const exit = label.animate([
                {transform: 'translateX(0)', opacity: 1},
                {transform: 'translateX(-16px)', opacity: 0},
            ], {duration: 130, easing: 'ease-out', fill: 'forwards'});
            exit.finished.then(commit, commit);
        } else {
            commit();
        }
    }

    function closeMorphSlot() {
        if (!morphSlot) return;
        morphSlot = null;
        aiDeferredRefresh = false;
        renderAi();
    }

    function toggleIssue(issue) {
        const next = expandedIssueId === issue.id ? null : issue.id;
        expandedIssueId = next;
        if (morphSlot && morphSlot.issueId !== next) morphSlot = null;
        aiDeferredRefresh = false;
        const heights = new Map([...aiIssues.children].map(row => [row.dataset.issueId, row.offsetHeight]));
        renderAi();
        for (const row of aiIssues.children) if (heights.has(row.dataset.issueId)) growRow(row, heights.get(row.dataset.issueId));
        issueRow(issue.id)?.querySelector('.ai-row-head').focus({preventScroll: true});
        if (next && ['obfuscated_movie', 'obfuscated_series', 'unrecognized'].includes(issue.category)
            && !issue.ai_refined && !autoAdvised.has(issue.id)) {
            autoAdvised.add(issue.id);
            adviseAiIssue(issue, '', {silent: true});
        }
    }

    const QUEUES_TASK = ['import_tmdb', 'import_custom', 'import_enable_auto', 'retry_job'];
    const issueTitle = issue => issue.display_title || issue.title_name || issue.name || '未命名内容';
    const issueRow = id => aiIssues.querySelector(`[data-issue-id="${CSS.escape(id)}"]`);

    // 拍板后卡片立即离场：海报飞进上方任务，原位收起，下面的卡片跟上；提交在后台进行。
    // 失败时撤回任务，卡片回到原来的位置并展开，写明原因，三个选项仍可直接再点。
    async function applyAiOption(issue, option, triggerBtn = null) {
        if (!aiEnabled || cardBusy.has(issue.id) || resolving.has(issue.id)) return;
        if (option?.action?.kind === 'focus_hint') {
            openMorphSlot(issue.id, option.id, triggerBtn);
            return;
        }
        const index = Math.max(0, (aiState.overview?.issues || []).findIndex(item => item.id === issue.id));
        const row = issueRow(issue.id);
        const hadFocus = row?.contains(document.activeElement);
        const placeholder = QUEUES_TASK.includes(option?.action?.kind) ? `resolve:${issue.id}` : '';
        resolving.set(issue.id, {issue, index});
        issueErrors.delete(issue.id);
        aiState.reply = '';
        if (aiState.overview?.issues) aiState.overview.issues = aiState.overview.issues.filter(item => item.id !== issue.id);
        setPendingCount(Math.max(0, Number(state.pending_issues || 0) - 1));
        if (expandedIssueId === issue.id) expandedIssueId = null;
        if (morphSlot?.issueId === issue.id) morphSlot = null;
        if (placeholder) {
            posters[placeholder] = issuePosterSrc(issue);
            placeholders.set(placeholder, {id: placeholder, kind: 'import', name: option.action?.title_name || issueTitle(issue), state: 'queued', phase: 'queued',
                done: 0, total: 0, core: 0, files: option.action?.items?.length || issue.file_count || 0, placeholder: true, submitting: true, titleId: option.action?.title_id || '', prior: new Set(state.tasks.map(t => t.id))});
        }
        render();
        leaveIssue(issue.id, row, placeholder);
        if (hadFocus) aiIssues.querySelector(`.ai-row:not([data-issue-id="${CSS.escape(issue.id)}"]) .ai-row-head`)?.focus({preventScroll: true});
        try {
            const result = await aiJson(root.dataset.aiApplyUrl, {
                issue_id: issue.id,
                option_id: option.id,
                action: option.action,
            });
            resolving.delete(issue.id);
            if (result.kind === 'focus_hint') {
                restoreIssue(issue, index, placeholder);
                openMorphSlot(issue.id, option.id);
                return;
            }
            settled.set(issue.id, performance.now());
            const submitted = placeholders.get(placeholder);
            if (submitted) {
                Object.assign(submitted, {submitting: false, settledAt: performance.now(), taskId: result.task_id || result.jobs?.[0]?.task_id});
                adoptPlaceholders();
            }
            window.dispatchEvent(new CustomEvent('tasks:action', {detail: {kind: 'ai-import', action: result.kind}}));
            render();
            refresh();
            loadAiOverview({silent: true});
        } catch (error) {
            resolving.delete(issue.id);
            issueErrors.set(issue.id, error.message);
            restoreIssue(issue, index, placeholder);
            moment(issueTitle(issue), '没有提交成功', 'danger');
        }
    }

    function leaveIssue(id, row, placeholder) {
        const card = placeholder && rows.get(placeholder)?.node;
        if (!open || reduced() || !row?.isConnected) return renderAi();
        exitingIssues.add(id);
        row.inert = true;
        const thumbFrom = row.querySelector('.ai-poster');
        if (card) {
            // 上方任务从零高度展开；海报从待处理卡片飞到任务卡片里的海报位
            const height = card.offsetHeight;
            const target = card.querySelector('.island-card-head > span');
            const from = thumbFrom.getBoundingClientRect(), to = target.getBoundingClientRect();
            card.animate([{height: '0px', opacity: 0}, {height: `${height}px`, opacity: 1}], {duration: 320, easing: SPRING});
            const flyer = el('span', 'island-flyer ai-decision-flyer');
            const image = thumbFrom.querySelector('img');
            if (image) { const copy = el('img'); copy.alt = ''; copy.src = image.currentSrc || image.src; flyer.append(copy); }
            else flyer.append(icon('film'));
            Object.assign(flyer.style, {left: `${from.left}px`, top: `${from.top}px`, width: `${from.width}px`, height: `${from.height}px`});
            document.body.append(flyer);
            thumbFrom.style.visibility = 'hidden';
            target.style.opacity = '0';
            const dx = to.left + to.width / 2 - from.left - from.width / 2, dy = to.top + to.height / 2 - from.top - from.height / 2;
            const scale = to.height / from.height;
            const land = () => { flyer.remove(); target.style.opacity = ''; };
            flyer.animate([
                {transform: 'none'},
                {offset: 0.45, transform: `translate(${dx * 0.3 - 8}px, ${dy * 0.55}px) scale(${(1 + scale) / 2})`},
                {transform: `translate(${dx}px, ${dy}px) scale(${scale})`},
            ], {duration: 360, easing: 'cubic-bezier(0.4, 0, 0.2, 1)', fill: 'forwards'}).finished.then(land, land);
        }
        row.style.overflow = 'hidden';
        const exit = row.animate([
            {height: `${row.offsetHeight}px`, marginBottom: '0px', opacity: 1},
            {offset: 0.4, opacity: 0},
            {height: '0px', marginBottom: '-0.25rem', opacity: 0},
        ], {duration: 300, easing: SPRING, fill: 'forwards'});
        const finish = () => { exitingIssues.delete(id); row.remove(); renderAi(); };
        exit.finished.then(finish, finish);
    }

    // 待处理卡片的高度过渡；动画期间裁掉溢出的内容
    function growRow(row, from) {
        const to = row.offsetHeight;
        if (reduced() || Math.abs(from - to) < 2) return;
        row.style.overflow = 'hidden';
        const clear = () => { row.style.overflow = ''; };
        row.animate([{height: `${from}px`, opacity: from ? 1 : 0}, {height: `${to}px`, opacity: 1}], {duration: 300, easing: SPRING}).finished.then(clear, clear);
    }

    function restoreIssue(issue, index, placeholder) {
        if (placeholder) { placeholders.delete(placeholder); delete posters[placeholder]; }
        exitingIssues.delete(issue.id);
        const issues = aiState.overview?.issues;
        if (issues && !issues.some(item => item.id === issue.id)) {
            issues.splice(Math.min(index, issues.length), 0, issue);
            setPendingCount(Number(state.pending_issues || 0) + 1);
        }
        expandedIssueId = issue.id;
        resize(render);
        renderAi();
        const row = open && issueRow(issue.id);
        if (!row) return;
        growRow(row, 0);
        row.scrollIntoView({block: 'nearest'});
    }

    // 服务端的正式任务出现后接替占位卡片：沿用同一张卡片和圆钮海报，不重新入场
    function adoptPlaceholders() {
        for (const [id, item] of placeholders) {
            if (!item.prior) continue;
            const real = state.tasks.find(task => task.kind === 'import' && (item.taskId
                ? task.id === item.taskId
                : !item.prior.has(task.id) && !rows.has(task.id) && (item.titleId ? task.id.startsWith(`import:${item.titleId}:`) : item.name === task.name)));
            if (!real) {
                if (performance.now() - item.settledAt > 12000) { placeholders.delete(id); delete posters[id]; }
                continue;
            }
            if (rows.has(real.id)) {
                placeholders.delete(id);
                delete posters[id];
                continue;
            }
            for (const map of [rows, stackNodes]) {
                const node = map.get(id);
                if (!node) continue;
                map.delete(id);
                map.set(real.id, node);
                if (map === stackNodes) node.dataset.id = real.id;
                else node.node.dataset.taskId = real.id;
            }
            if (posters[id] && !posters[real.id]) posters[real.id] = posters[id];
            delete posters[id];
            seen[real.id] = 'queued';
            placeholders.delete(id);
        }
    }

    async function adviseAiIssue(issue, hint, {silent = false} = {}) {
        if (!aiEnabled || cardBusy.has(issue.id)) return;
        if (!silent) { cardBusy.add(issue.id); aiState.reply = ''; renderAi(); }
        try {
            const result = await aiJson(root.dataset.aiAdviseUrl, {issue_id: issue.id, hint});
            if (result.issue && aiState.overview?.issues) {
                aiState.overview.issues = aiState.overview.issues.map(item => item.id === issue.id ? result.issue : item);
            }
            if (hint) {
                hintDrafts.delete(issue.id);
                if (morphSlot?.issueId === issue.id) morphSlot = null;
                aiState.reply = '';
                aiState.replyTone = '';
            }
        } catch (error) {
            if (!silent) { aiState.reply = error.message; aiState.replyTone = 'danger'; }
        } finally {
            cardBusy.delete(issue.id);
            if (silent && isTypingInAi()) {
                aiDeferredRefresh = true;
            } else {
                renderAi();
            }
        }
    }

    async function sendAiChat(message, {directAction = false} = {}) {
        const text = (message || '').trim();
        if (!aiEnabled || !text || aiState.busy) return;
        aiState.busy = true;
        const requestedAt = performance.now();
        if (directAction) { aiState.reply = ''; aiState.replyTone = ''; }
        renderAiHeader();
        try {
            const result = await aiJson(root.dataset.aiChatUrl, {message: text});
            if (result.overview) {
                acceptOverview(result.overview, requestedAt);
            }
            const quietIntent = directAction || ['scan_all', 'scan_scope'].includes(result.intent);
            aiState.reply = quietIntent ? '' : (result.reply || '');
            aiState.replyTone = quietIntent ? '' : 'success';
            if (!directAction && aiChatInput) aiChatInput.value = '';
            renderHosts(visible());
            refresh();
        } catch (error) {
            aiState.reply = error.message;
            aiState.replyTone = 'danger';
        } finally {
            aiState.busy = false;
            if (isTypingInAi()) {
                aiDeferredRefresh = true;
                renderAiHeader();
            } else {
                renderAi();
            }
        }
    }

    function renderAiHeader() {
        if (!aiEnabled || !open) return;
        aiSection.hidden = false;
        if (aiChatSend && !aiChatSend.childElementCount) aiChatSend.append(icon('arrow-right'));

        const ov = aiState.overview;
        const scan = ov?.scan || {};
        const taskScanning = state.tasks.some(t => t.kind === 'scan' && active(t));
        const scanning = taskScanning || scan.status === 'running' || scan.status === 'recognizing';
        const issues = ov?.issues || [];
        if (aiSubtitle) {
            aiSubtitle.textContent = scanning
                ? (scan.total ? `正在扫描 ${scan.done || 0}/${scan.total}` : '正在扫描…')
                : issues.length ? `${issues.length} 项待定` : '';
        }
        if (aiQuickScan) {
            aiQuickScan.disabled = aiState.busy || scanning;
            aiQuickScan.textContent = scanning ? '扫描中…' : '更新网盘';
        }
        if (aiChatInput && aiChatInput.disabled !== aiState.busy) aiChatInput.disabled = aiState.busy;
        if (aiChatSend && aiChatSend.disabled !== aiState.busy) aiChatSend.disabled = aiState.busy;

        if (aiReply) {
            aiReply.hidden = !aiState.reply;
            aiReply.textContent = aiState.reply;
            aiReply.dataset.tone = aiState.replyTone || '';
        }
    }

    function buildMorphForm(issue, {primary = true, busy = false, animate = false} = {}) {
        const form = el('form', `ai-action-morph${primary ? ' is-primary' : ''}${animate ? ' is-entering' : ''}`);
        form.autocomplete = 'off';
        const input = el('input', 'ai-morph-input');
        input.type = 'text';
        input.maxLength = 200;
        input.placeholder = busy ? '正在匹配海报…' : '输入真实片名，回车匹配…';
        input.value = hintDrafts.get(issue.id) || '';
        input.disabled = busy;
        input.addEventListener('input', () => hintDrafts.set(issue.id, input.value));
        input.addEventListener('keydown', event => {
            if (event.key === 'Escape') {
                event.preventDefault();
                event.stopPropagation();
                closeMorphSlot();
            }
        });
        const submit = el('button', 'ai-morph-submit');
        submit.type = 'submit';
        submit.disabled = busy;
        submit.setAttribute('aria-label', '匹配片名');
        submit.append(icon(busy ? 'loader-circle' : 'arrow-right'));
        form.addEventListener('submit', event => {
            event.preventDefault();
            const value = input.value.trim();
            if (!value) { input.focus(); return; }
            adviseAiIssue(issue, value);
        });
        form.append(input, submit);
        return form;
    }

    function renderAi({animateMorph = false} = {}) {
        if (!aiEnabled || !open) return;
        renderAiHeader();
        if (exitingIssues.size) return; // 离场动画结束后会再画一次

        const ov = aiState.overview;
        const scan = ov?.scan || {};
        const taskScanning = state.tasks.some(t => t.kind === 'scan' && active(t));
        const scanning = taskScanning || scan.status === 'running' || scan.status === 'recognizing';
        const issues = ov?.issues || [];

        if (aiState.loading && !ov) {
            aiIssues.replaceChildren();
            aiEmpty.hidden = false;
            aiEmpty.replaceChildren(el('p', 'ai-empty-text', '正在读取网盘待处理项…'));
            return;
        }

        if (!issues.length) {
            aiIssues.replaceChildren();
            aiEmpty.hidden = false;
            aiEmpty.replaceChildren();
            const text = el('p', 'ai-empty-text', scanning
                ? '正在扫描网盘，识别明确的作品会自动入库；遇到异常会列在这里。'
                : '当前没有需要你拍板的异常，网盘新存了内容点右上角「更新网盘」即可。');
            aiEmpty.append(text);
            return;
        }

        aiEmpty.hidden = true;
        if (expandedIssueId && !issues.some(item => item.id === expandedIssueId)) expandedIssueId = null;
        if (morphSlot && morphSlot.issueId !== expandedIssueId) morphSlot = null;

        const fragment = document.createDocumentFragment();
        for (const issue of issues) {
            const busy = cardBusy.has(issue.id);
            const expanded = expandedIssueId === issue.id;
            const row = el('article', `ai-row${expanded ? ' is-expanded' : ''}${busy ? ' is-busy' : ''}`);
            row.dataset.issueId = issue.id;

            const head = el('button', 'ai-row-head');
            head.type = 'button';
            head.setAttribute('aria-expanded', String(expanded));
            const titleText = issueTitle(issue);
            const statusText = issue.short_status || issue.diagnosis || '';
            const textWrap = el('span', 'ai-row-text');
            const nameNode = el('span', 'ai-row-title', titleText);
            nameNode.title = issue.name || titleText;
            const statusNode = el('span', 'ai-row-status', statusText);
            textWrap.append(nameNode, statusNode);
            const chevron = el('span', 'ai-row-chevron');
            chevron.setAttribute('aria-hidden', 'true');
            chevron.append(icon('chevron-down'));
            head.append(issuePosterThumb(issue), textWrap, chevron);
            head.addEventListener('click', () => toggleIssue(issue));
            row.append(head);

            if (expanded) {
                const detail = el('div', 'ai-row-detail');
                const failure = issueErrors.get(issue.id);
                if (failure) {
                    const note = el('p', 'ai-row-error');
                    note.setAttribute('role', 'alert');
                    note.append(icon('circle-alert'), el('span', '', `没有提交成功：${failure}`));
                    detail.append(note);
                }
                if (issue.diagnosis) detail.append(el('p', 'ai-diagnosis', issue.diagnosis));

                const actionsBox = el('div', 'ai-actions');
                for (const opt of (issue.options || []).slice(0, 3)) {
                    const isMorphing = morphSlot?.issueId === issue.id && morphSlot?.optId === opt.id;
                    if (isMorphing) {
                        actionsBox.append(buildMorphForm(issue, {primary: Boolean(opt.recommended), busy, animate: animateMorph}));
                    } else {
                        const btn = el('button', `ai-action-btn${opt.recommended ? ' is-primary' : ''}`);
                        btn.type = 'button';
                        btn.disabled = busy;
                        btn.append(el('span', 'ai-action-label', opt.label || ''));
                        btn.addEventListener('click', () => applyAiOption(issue, opt, btn));
                        actionsBox.append(btn);
                    }
                }
                detail.append(actionsBox);

                const isInlineMorph = morphSlot?.issueId === issue.id && morphSlot?.optId === '__inline__';
                if (isInlineMorph && issue.source_kind !== 'job') {
                    detail.append(buildMorphForm(issue, {primary: false, busy, animate: animateMorph}));
                }

                const metaLinks = el('div', 'ai-row-links');
                if (issue.sample_files?.length) {
                    const filesOpen = expandedFiles.has(issue.id);
                    const toggle = el('button', 'ai-text-link', filesOpen ? '收起文件' : `查看 ${issue.file_count || issue.sample_files.length} 个文件`);
                    toggle.type = 'button';
                    toggle.addEventListener('click', () => {
                        if (expandedFiles.has(issue.id)) expandedFiles.delete(issue.id);
                        else expandedFiles.add(issue.id);
                        renderAi();
                    });
                    metaLinks.append(toggle);
                }
                const hasHintBtn = (issue.options || []).some(opt => opt?.action?.kind === 'focus_hint');
                if (issue.source_kind !== 'job' && !isInlineMorph && !hasHintBtn) {
                    const hintToggle = el('button', 'ai-text-link', '不对？输入片名');
                    hintToggle.type = 'button';
                    hintToggle.addEventListener('click', () => openMorphSlot(issue.id, '__inline__'));
                    metaLinks.append(hintToggle);
                }
                if (metaLinks.childElementCount) detail.append(metaLinks);

                if (expandedFiles.has(issue.id) && issue.sample_files?.length) {
                    const sampleBox = el('ul', 'ai-sample-files');
                    issue.sample_files.forEach(fname => sampleBox.append(el('li', 'text-truncate', fname)));
                    if ((issue.file_count || 0) > issue.sample_files.length) {
                        sampleBox.append(el('li', '', `另有 ${issue.file_count - issue.sample_files.length} 个文件`));
                    }
                    detail.append(sampleBox);
                }

                row.append(detail);
            }

            fragment.append(row);
        }
        aiIssues.replaceChildren(fragment);
    }

    if (aiEnabled) {
        aiQuickScan?.addEventListener('click', () => sendAiChat('网盘新存了内容，帮我更新一下', {directAction: true}));
        aiChatForm?.addEventListener('submit', event => {
            event.preventDefault();
            sendAiChat(aiChatInput?.value || '');
        });
    }

    // 高度变化（展开 / 收起、详情读到后多出逐集小格）：记下每张卡片原来的高度，重画后从旧高度过渡到新高度
    // （卡片 overflow: hidden），下面的卡片跟着平滑移动。
    function resize(change) {
        const before = new Map([...rows].map(([key, row]) => [key, row.node.offsetHeight]));
        // 先记下可见高度，再取消旧动画；否则详情先返回时，目标高度仍会读到旧动画的中间值。
        for (const row of rows.values()) row.resizeAnimation?.cancel();
        change();
        if (reduced()) return Promise.resolve();
        const animations = [];
        for (const [key, item] of rows) {
            const from = before.get(key), to = item.node.offsetHeight;
            if (from && Math.abs(from - to) > 1) {
                item.resizeAnimation = item.node.animate([{height: `${from}px`}, {height: `${to}px`}], {duration: 340, easing: SPRING});
                animations.push(item.resizeAnimation);
            }
        }
        return Promise.all(animations.map(animation => animation.finished.catch(() => {})));
    }

    // 展开后展开的内容稍后淡入，动画结束后再把展开的卡片滚进可见范围。
    function toggleTask(id) {
        const finished = resize(() => { expandedId = expandedId === id ? null : id; render(); });
        const row = expandedId && rows.get(expandedId);
        const reveal = () => row?.node.scrollIntoView({block: 'nearest', behavior: reduced() ? 'auto' : 'smooth'});
        if (row && !reduced()) {
            row.detailAnimation?.cancel();
            row.detailAnimation = row.detail.animate([{opacity: 0, transform: 'translateY(-0.2rem)'}, {opacity: 1, transform: 'none'}], {duration: 180, delay: 40, easing: 'ease-out', fill: 'backwards'});
        }
        finished.then(reveal, () => {});
        if (expandedId) loadDetail(expandedId);
    }

    // 只给展开着的关联任务读取逐集详情；带 ETag，没变化时服务端回 304。
    async function loadDetail(id) {
        const task = all().find(item => item.id === id);
        if (!task || task.kind !== 'import' || task.placeholder || !root.dataset.detailUrl || loadingDetails.has(id)) return;
        loadingDetails.add(id);
        const cached = details.get(id);
        try {
            const response = await fetch(`${root.dataset.detailUrl}?id=${encodeURIComponent(id)}`, {headers: cached?.etag ? {'If-None-Match': cached.etag} : {}, cache: 'no-cache'});
            if (response.status === 404) details.delete(id);
            else if (response.ok) {
                details.set(id, {data: await response.json(), etag: response.headers.get('ETag')});
                // 第一次读到时多出几行，按高度过渡展开；之后的更新格子数不变，直接重画
                if (open && expandedId === id) cached ? render() : resize(render);
            }
        } catch {} finally { loadingDetails.delete(id); }
    }

    let queuedPending = false;
    async function cancelQueued() {
        const ids = visible().filter(task => task.kind === 'import' && task.state === 'queued' && !enriching(task)).flatMap(task => task.cancel_ids || []);
        if (!ids.length || queuedPending) return;
        queuedPending = true; render();
        try {
            const response = await fetch(root.dataset.jobsUrl, {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({action: 'cancel', ids})});
            if (!response.ok) { const data = await response.json().catch(() => ({})); throw new Error(data.error || '操作失败，请重试'); }
            window.dispatchEvent(new CustomEvent('tasks:action', {detail: {kind: 'import', action: 'cancel'}}));
        } catch (error) { window.showAppToast?.(error.message, 'danger'); }
        finally { queuedPending = false; refresh(); render(); }
    }

    async function action(task, type, file = null) {
        if (pending.has(task.id)) return;
        pending.add(task.id); errors.delete(task.id);
        render();
        try {
            if (task.localAction) await task.localAction();
            else {
                const stopScan = task.kind === 'scan' && type === 'cancel';
                const url = task.kind === 'imdb' ? '/settings/imdb-episodes' : task.kind === 'scan' ? root.dataset.scanUrl + (stopScan ? '' : '?refresh=1') : task.kind === 'rating' ? root.dataset.ratingUrl : root.dataset.jobsUrl;
                const response = await fetch(url, {method: 'POST', headers: {'Content-Type': 'application/json'},
                    body: JSON.stringify(task.kind === 'import' ? {action: type,
                        ids: file ? [file.job_id] : type === 'cancel' ? task.cancel_ids : task.retry_ids,
                        ...(file ? {indexes: [file.index]} : {})} : stopScan ? {action: 'cancel'} : {})});
                if (!response.ok) { const data = await response.json().catch(() => ({})); throw new Error(data.error || '操作失败，请重试'); }
            }
            delete dismissed[task.id]; save('tasks-dismissed', dismissed);
            if (type === 'retry') seen[task.id] = 'queued';
            window.dispatchEvent(new CustomEvent('tasks:action', {detail: {kind: task.kind, action: type}}));
            refresh();
        } catch (error) {
            errors.set(task.id, error.message);
            if (!open || expandedId !== task.id) window.showAppToast?.(error.message, 'danger');
        } finally {
            pending.delete(task.id);
            render();
        }
    }

    function render() {
        const tasks = visible();
        renderHosts(tasks);
        renderList(tasks);
        if (open) renderAiHeader();
    }

    // ---- 唤出 / 收起 -------------------------------------------------------
    // 只中断面板自己的动画，保留任务进度、倒计时和内容的局部过渡。
    let panelAnimations = [];

    function setOpen(value, {focus = true} = {}) {
        if (open === value) return;
        const token = ++openSeq;
        open = value;
        orb.setAttribute('aria-expanded', String(value));
        window.dispatchEvent(new Event('tasks:toggle'));
        const previous = new Map();
        for (const animation of panelAnimations) {
            const node = animation.effect.target;
            if (node.isConnected && animation.playState !== 'idle') {
                const style = getComputedStyle(node);
                previous.set(node, summary ? {height: style.height, opacity: style.opacity}
                    : {transform: style.transform, opacity: style.opacity});
            }
        }
        panelAnimations.forEach(animation => animation.cancel());
        panelAnimations = [];
        if (value) {
            clearTimeout(liveTimer); liveTimer = null;
            clearTimeout(arriveMomentTimer); arriveMomentTimer = null;
            cancelFlights();
            orb.classList.remove('is-live'); delete orb.dataset.moment;
            panel.hidden = false;
            if (!aiEnabled) list.hidden = false;
            render();
            if (aiEnabled) {
                renderAi();
                loadAiOverview({silent: Boolean(aiState.overview)});
            }
            if (summary && !reduced()) {
                panelAnimations = [panel.animate([previous.get(panel) || {height: '0px', opacity: 0}, {height: panel.offsetHeight + 'px', opacity: 1}],
                    {duration: 240, easing: SPRING})];
            } else if (!reduced()) {
                const desktop = document.documentElement.classList.contains('is-desktop');
                const targets = aiEnabled ? [panel] : [...list.children];
                panelAnimations = targets.map((node, index) => node.animate([
                    previous.get(node) || {opacity: 0, transform: aiEnabled ? 'scale(0.9)' : 'translateY(-0.5rem) scale(0.97)'},
                    {opacity: 1, transform: 'none'},
                ], {duration: aiEnabled ? 280 : desktop ? 180 : 240, delay: previous.size ? 0 : Math.min(index, 4) * (desktop ? 12 : 20),
                    easing: desktop && !aiEnabled ? 'ease-out' : SPRING, fill: 'backwards'}));
            }
            if (focus) (list.querySelector('.island-card-head') || aiChatInput)?.focus({preventScroll: true});
            refresh();
            return;
        }
        expandedId = null;
        expandedIssueId = null;
        morphSlot = null;
        aiDeferredRefresh = false;
        const done = () => {
            if (token !== openSeq || open) return;
            panelAnimations.forEach(animation => animation.cancel());
            panelAnimations = [];
            panel.hidden = true;
            list.hidden = true;
            list.replaceChildren(); rows.clear(); signatures.clear();
            render();
        };
        if (!reduced()) {
            const nodes = aiEnabled ? [panel] : [...list.children];
            panelAnimations = summary
                ? [panel.animate([previous.get(panel) || {height: panel.offsetHeight + 'px', opacity: 1},
                    {height: '0px', opacity: 0}], {duration: 160, easing: 'ease-out', fill: 'forwards'})]
                : nodes.map((node, index) => node.animate([
                    previous.get(node) || {opacity: 1, transform: 'none'},
                    {opacity: 0, transform: aiEnabled ? 'scale(0.94)' : 'translateY(-0.375rem) scale(0.97)'},
                ], {duration: 140, delay: Math.min(nodes.length - 1 - index, 3) * 14, easing: 'ease-out', fill: 'both'}));
        }
        if (panelAnimations.length) Promise.allSettled(panelAnimations.map(animation => animation.finished)).then(done);
        else done();
        render();
        if (focus && !orb.hidden) orb.focus({preventScroll: true});
    }

    orb.addEventListener('click', () => setOpen(!open));
    // Keep the Android scrim in place until the tap finishes. Removing it on
    // pointerdown lets WebView retarget the click to a play button underneath.
    document.addEventListener(summary ? 'click' : 'pointerdown', event => {
        if (open && !panel.contains(event.target) && !orb.contains(event.target)) setOpen(false, {focus: false});
    }, true);
    document.addEventListener('keydown', event => { if (event.key === 'Escape' && open) { event.stopPropagation(); setOpen(false); } });
    panel.addEventListener('focusout', event => {
        if (open && event.relatedTarget && !panel.contains(event.relatedTarget) && !orb.contains(event.relatedTarget)) setOpen(false, {focus: false});
    });

    // ---- 海报飞入 ---------------------------------------------------------
    // 沿二次贝塞尔曲线飞向圆钮里的海报槽位，单项保留一道淡残影，落地时轻微回弹。

    const motionPath = CSS.supports?.('offset-path', 'path("M 0 0 L 1 1")');

    // 批量确认时只挑少量代表飞入（最多 MAX_FLIGHTS 张，均匀覆盖首/中/尾），避免满屏副本堆叠。
    function pickRepresentative(items, max) {
        if (items.length <= max) return items;
        if (max <= 1) return [items[0]];
        const chosen = [];
        for (let i = 0; i < max; i++) {
            const idx = Math.round((i * (items.length - 1)) / (max - 1));
            if (!chosen.includes(items[idx])) chosen.push(items[idx]);
        }
        return chosen;
    }

    function cancelFlights() {
        for (const entry of activeFlyers) {
            entry.animation.cancel();
            entry.clone.remove();
        }
        activeFlyers.clear();
        const settle = activeFlySettle;
        activeFlySettle = null;
        settle?.();
    }

    function fly(sources, ids) {
        cancelFlights();
        const visibleSources = sources.filter(({rect}) => rect.width && rect.bottom > 0 && rect.top < innerHeight);
        const flights = pickRepresentative(visibleSources, MAX_FLIGHTS);
        const hidden = new Set();
        let settled = false;
        const settle = () => {
            if (settled) return;
            settled = true;
            incoming = new Set();
            hidden.forEach(node => { node.style.opacity = ''; });
            if (activeFlySettle === settle) activeFlySettle = null;
        };
        activeFlySettle = settle;
        if (summary || reduced() || root.hidden || orb.hidden || !flights.length || !stack.firstElementChild) return settle();
        let landed = 0;
        flights.forEach((source, index) => {
            const {rect} = source;
            // 按作品对上它的任务；没有作品 ID 时按顺序对应
            const id = source.titleId ? ids.find(item => item.startsWith(`import:${source.titleId}:`)) : ids[index];
            // 圆钮里放不下的（排在第 4 个以后）飞向最左边那张
            const own = stackNodes.get(id);
            const node = open ? list : own || stack.firstElementChild;
            if (own && !open) { own.style.opacity = '0'; hidden.add(own); }
            const slot = node.getBoundingClientRect();
            const size = open ? 48 : slot.height - 10;
            const scale = size / rect.height;
            const x0 = rect.left + rect.width / 2, y0 = rect.top + rect.height / 2;
            const x1 = open ? slot.left + 26 : slot.left + slot.width / 2, y1 = open ? slot.top + 34 : slot.top + slot.height / 2;
            // 控制点：先沿原方向离开，再拐向落点，形成一条“被吸过去”的弧线
            const cx = x0 + (x1 - x0) * 0.12, cy = y0 + (y1 - y0) * 0.88 - Math.sign(y1 - y0 || 1) * 24;
            const endRadius = open ? `${14 / scale}px` : '50%';
            const mid = (1 + scale) / 2;
            const frames = motionPath ? [
                {offsetDistance: '0%', transform: 'scale(1)', borderRadius: '8px'},
                {offset: 0.14, offsetDistance: '3%', transform: 'scale(1.05)'},
                {offset: 0.55, offsetDistance: '58%', transform: `scale(${mid * 0.96}, ${mid * 1.08})`},
                {offset: 0.88, offsetDistance: '96%', transform: `scale(${scale * 1.06})`},
                {offsetDistance: '100%', transform: `scale(${scale})`, borderRadius: endRadius},
            ] : [
                {transform: 'translate(0, 0) scale(1)'},
                {offset: 0.55, transform: `translate(${(x1 - x0) * 0.5}px, ${(y1 - y0) * 0.5 - 28}px) scale(${mid})`},
                {transform: `translate(${x1 - x0}px, ${y1 - y0}px) scale(${scale})`, borderRadius: endRadius},
            ];
            const make = (opacity, isGhost, delay) => {
                const clone = el('span', 'island-flyer');
                if (source.src) { const img = el('img'); img.alt = ''; img.src = source.src; clone.append(img); }
                else clone.append(icon('film'));
                // 圆形落点要正方形副本；卡片落点保持海报比例
                const width = open ? rect.width : rect.height;
                Object.assign(clone.style, {width: `${width}px`, height: `${rect.height}px`, opacity: String(opacity)});
                if (motionPath) Object.assign(clone.style, {left: '0px', top: '0px', offsetPath: `path("M ${x0} ${y0} Q ${cx} ${cy} ${x1} ${y1}")`, offsetRotate: '0deg', offsetAnchor: 'center'});
                else Object.assign(clone.style, {left: `${x0 - width / 2}px`, top: `${rect.top}px`});
                if (isGhost) clone.classList.add('is-ghost');
                if (!open) clone.classList.add('is-round');
                document.body.append(clone);
                const animation = clone.animate(frames, {duration: 560, delay: index * 60 + delay, easing: 'cubic-bezier(0.45, 0, 0.2, 1)', fill: 'both'});
                const entry = {clone, animation};
                activeFlyers.add(entry);
                const cleanup = () => { activeFlyers.delete(entry); clone.remove(); };
                return animation.finished.then(cleanup, cleanup);
            };
            // 单项飞入保留一道淡残影；多项批量飞入只飞本体，减少合成层开销。
            if (flights.length === 1) make(0.24, true, 32);
            make(1, false, 0).then(() => { if (!settled && ++landed === flights.length) land(); });
        });
        function land() {
            settle();
            orb.animate([{transform: 'scale(1)'}, {transform: 'scale(1.06, 0.96)', offset: 0.35}, {transform: 'scale(1)'}], {duration: 260, easing: 'ease-out'});
            stack.animate([{filter: 'brightness(1.22)'}, {filter: 'brightness(1)'}], {duration: 240, easing: 'ease-out'});
        }
    }

    // ---- 轮询 -------------------------------------------------------------

    function delay() { return document.hidden ? 15000 : open ? 1000 : state.active || placeholders.size ? 3000 : 20000; }
    async function poll() {
        clearTimeout(timer);
        if (stopped) return;
        if (inFlight) { requested = true; return; }
        inFlight = true; requested = false;
        try {
            const response = await fetch(root.dataset.statusUrl, {headers: etag ? {'If-None-Match': etag} : {}, cache: 'no-cache'});
            if (response.status !== 304) {
                if (!response.ok) throw new Error('任务状态暂不可用');
                const prevPending = lastPendingIssues;
                const prevScan = state.tasks.find(t => t.kind === 'scan')?.state;
                state = await response.json(); etag = response.headers.get('ETag');
                state.pending_issues = Math.max(0, Number(state.pending_issues || 0) - resolving.size);
                lastPendingIssues = state.pending_issues;
                adoptPlaceholders();
                try { sessionStorage.setItem('tasks-state', JSON.stringify(state)); } catch {}
                stale = false; ready = true; observe(); render();
                if (open && expandedId) loadDetail(expandedId);
                const nextScan = state.tasks.find(t => t.kind === 'scan')?.state;
                if (open && aiEnabled && (lastPendingIssues !== prevPending || prevScan !== nextScan)) {
                    loadAiOverview({silent: true});
                }
                window.dispatchEvent(new CustomEvent('tasks:update', {detail: state}));
            } else if (stale || placeholders.size) { stale = false; adoptPlaceholders(); render(); }
        } catch { stale = true; render(); }
        finally { inFlight = false; ready = true; if (!stopped) timer = setTimeout(poll, requested ? 0 : delay()); }
    }
    function refresh() { clearTimeout(timer); poll(); }
    document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
    window.addEventListener('pagehide', () => {
        stopped = true;
        clearTimeout(timer);
        clearTimeout(liveTimer);
        clearTimeout(arriveMomentTimer);
        clearInterval(clock);
        cancelFlights();
    });
    window.addEventListener('pageshow', event => { if (event.persisted) { stopped = false; clock = setInterval(updateClocks, 1000); refresh(); } });
    let clock = setInterval(updateClocks, 1000);

    window.TaskCenter = {
        refresh, active, caption,
        has: key => local.has(key),
        clear: key => { if (local.delete(key)) render(); },
        open(id) { setOpen(true, {focus: false}); if (id && expandedId !== id) toggleTask(id); },
        openAiImport({focusChat = false} = {}) {
            setOpen(true, {focus: false});
            if (aiEnabled) loadAiOverview({silent: Boolean(aiState.overview)});
            if (focusChat) setTimeout(() => aiChatInput?.focus({preventScroll: true}), 60);
        },
        // 确认关联后：先放占位任务让圆钮立即出现，再让海报从列表飞进来。
        // groups: [{id, titleId, name, files, poster}]；sources: [{rect, src, titleId}]
        arrive(groups, sources = []) {
            for (const group of groups) {
                if (!state.tasks.some(task => task.id === group.id)) placeholders.set(group.id, {id: group.id, kind: 'import', name: group.name, state: 'queued', phase: 'queued', done: 0, total: 0, core: 0, files: group.files, placeholder: true});
                if (group.poster && !posters[group.id]) posters[group.id] = group.poster;
                delete dismissed[group.id];
                seen[group.id] = 'queued';
            }
            save('tasks-posters', posters); save('tasks-seen', seen); save('tasks-dismissed', dismissed);
            const ids = groups.map(group => group.id);
            if (sources.length) incoming = new Set(ids);
            render();
            fly(sources, ids);
            if (groups.length) {
                clearTimeout(arriveMomentTimer);
                arriveMomentTimer = setTimeout(() => {
                    arriveMomentTimer = null;
                    moment(groups.length > 1 ? `${groups[0].name} 等 ${groups.length} 部` : groups[0].name, '已加入关联');
                }, reduced() ? 0 : 620);
            }
            refresh();
            setTimeout(() => {
                const before = placeholders.size;
                for (const id of ids) placeholders.delete(id);
                if (placeholders.size !== before) render();
            }, 30000);
        },
        // 成功的结果：圆钮上正显示这项进度时原地变成“完成”再滑出，否则只弹提示；失败或需处理的结果留着，带上重试等操作。
        result(key, spec) {
            if (spec.tone !== 'danger' && spec.tone !== 'warning') {
                const previous = local.get(key);
                if (previous && active(previous) && !root.hidden) {
                    local.set(key, {...previous, name: spec.text, state: 'complete', phase: 'complete'});
                    clearTimeout(leaving.get(key));
                    leaving.set(key, setTimeout(() => leave(key, () => local.delete(key)), 2400));
                    moment(spec.text, '完成', 'success');
                } else {
                    local.delete(key);
                    window.showAppToast?.(spec.text, spec.tone || 'success');
                }
                render();
                return key;
            }
            local.set(key, {id: key, kind: 'local', name: spec.text, state: spec.tone === 'danger' ? 'failed' : 'partial', phase: spec.tone === 'danger' ? 'failed' : 'partial',
                issues: spec.detail ? [{reason: spec.detail}] : [], localAction: spec.action?.run, actionLabel: spec.action?.label});
            delete dismissed[key];
            render();
            moment(spec.text, '需处理', spec.tone);
            return key;
        },
        progress(key, spec) {
            local.set(key, {id: key, kind: 'local', name: spec.text, state: 'running', phase: '', done: spec.done || 0, total: spec.total || 0, detail: spec.detail});
            seen[key] = 'running';
            render();
            return key;
        },
    };
    // 先用上一页缓存的状态立即画出来（不播动画、不判定结束），再去取最新状态。
    render();
    refresh();
})();
