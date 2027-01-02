// 发现页「为你推荐」：一次一张，左滑不喜欢、右滑喜欢。
// 开关、选择和由此算出的口味都只在 localStorage（moviedb.picks）里，本文件没有任何写请求；
// 未开启时也不读取片单。候选片单由本机服务合并片库、热度榜与奖项。
(() => {
    const root = document.querySelector("[data-picks]");
    if (!root) return;
    const $ = name => root.querySelector(`[data-picks-${name}]`);
    const deck = $("deck"), ambient = $("ambient"), shelf = $("shelf");
    const reduced = () => matchMedia("(prefers-reduced-motion: reduce)").matches;
    const SPRING = "cubic-bezier(0.32, 0.72, 0, 1)";
    const KEY = "moviedb.picks";
    const KIND = { movie: "电影", tv: "剧集" };

    let store = { enabled: false, votes: {}, order: [] };
    try { store = { ...store, ...JSON.parse(localStorage.getItem(KEY) || "{}") }; } catch { /* 隐私窗口：只在本页有效 */ }
    const save = () => { try { localStorage.setItem(KEY, JSON.stringify(store)); } catch { /* 同上 */ } };

    let items = [];
    let queue = [];

    async function loadItems() {
        const json = async url => { const res = await fetch(url, { headers: { Accept: "application/json" } }); if (!res.ok) throw new Error(); return res.json(); };
        return (await json(root.dataset.sourceUrl)).items;
    }

    // 口味：喜欢的类型 +1，不喜欢的 -0.5。只用来排后面的顺序。
    function weights() {
        const score = {};
        for (const item of items) {
            const vote = store.votes[item.title_id];
            if (vote) for (const genre of item.genres) score[genre] = (score[genre] || 0) + (vote > 0 ? 1 : -0.5);
        }
        return score;
    }
    const fit = (item, score) => item.genres.reduce((sum, genre) => sum + (score[genre] || 0), 0) / Math.max(1, item.genres.length);

    // 已经露出来的两张不换，其余按口味重排；每第四张留给口味之外的，避免越看越窄
    function rank(keep = 2) {
        const score = weights();
        const fixed = queue.slice(0, keep);
        const rest = queue.slice(keep).map((item, index) => ({ item, index, value: fit(item, score) })).sort((a, b) => b.value - a.value || a.index - b.index).map(entry => entry.item);
        const mixed = [];
        while (rest.length) mixed.push((store.order.length + fixed.length + mixed.length) % 4 === 3 ? rest.splice(Math.floor(rest.length / 2), 1)[0] : rest.shift());
        queue = [...fixed, ...mixed];
    }

    const el = (tag, className = "", text = "") => { const node = document.createElement(tag); node.className = className; node.textContent = text; return node; };
    const picture = (src, className) => { const img = el("img", className); img.src = src; img.alt = ""; img.draggable = false; return img; };

    function titleMark(item, className) {
        const text = el("strong", `${className}-title`, item.title);
        if (!item.logo_url) return [text];
        const logo = picture(item.logo_url, `${className}-logo`);
        text.classList.add("visually-hidden");
        logo.onerror = () => { logo.remove(); text.classList.remove("visually-hidden"); };
        return [logo, text];
    }

    // 只补当前卡片缺失的标志图，避免为整份榜单请求详情。
    async function loadMark(card) {
        const item = card.item;
        if (item.logo_url || !item.enrich_url || item.triedLogo) return;
        item.triedLogo = true;
        try {
            const response = await fetch(item.enrich_url);
            if (!response.ok) return;
            const data = (await response.json()).preview;
            if (!data?.logo_url || !card.isConnected) return;
            item.logo_url = data.logo_url;
            card.querySelector(".picks-title")?.replaceWith(...titleMark(item, "picks"));
        } catch { /* 无网时保留片名 */ }
    }

    function buildCard(item) {
        const card = el("article", "picks-card");
        card.dataset.id = item.title_id;
        card.item = item;
        const backdrop = picture(item.backdrop_url, "picks-backdrop");
        backdrop.onerror = () => backdrop.remove();
        const copy = el("div", "picks-copy");
        const meta = el("p", "picks-meta");
        meta.append(el("span", "picks-kind", KIND[item.media_type] || "影片"), el("span", "", [item.genres.join(" / "), item.year].filter(Boolean).join(" · ")));
        copy.append(...titleMark(item, "picks"), meta);
        const yes = el("span", "picks-intent is-yes"), no = el("span", "picks-intent is-no");
        yes.append(window.appIcon("heart"));
        no.append(window.appIcon("x"));
        card.append(backdrop, el("span", "picks-scrim"), copy, yes, no);
        return card;
    }

    // 卡堆始终是 queue 的前三张；已经在场的节点保留，位置变化交给 CSS 过渡
    function renderDeck() {
        const current = new Map([...deck.children].filter(card => !card.classList.contains("is-leaving")).map(card => [card.dataset.id, card]));
        queue.slice(0, 3).forEach((item, depth) => {
            const card = current.get(item.title_id) || buildCard(item);
            current.delete(item.title_id);
            if (!card.isConnected) { card.dataset.depth = "3"; deck.prepend(card); void card.offsetWidth; }
            card.dataset.depth = depth;
            card.inert = depth > 0;
            card.style.transform = "";
            if (depth === 0) {
                loadMark(card);
                card.tabIndex = 0;
                card.setAttribute("role", "button");
                card.setAttribute("aria-label", `${item.title}，${KIND[item.media_type]}，${item.genres.join("、")}。回车查看简介，左方向键不喜欢，右方向键喜欢`);
            }
        });
        for (const card of current.values()) card.remove();
        setDrag(0);
        const top = queue[0];
        const done = !top;
        deck.hidden = $("controls").hidden = done;
        $("end").hidden = !done;
        if (done) {
            $("controls").hidden = !store.order.length;
            const liked = store.order.filter(id => store.votes[id] > 0).length, skipped = store.order.length - liked;
            $("end-text").textContent = liked ? `你喜欢了 ${liked} 部。有新片入库后会继续出现在这里。` : "还没有喜欢的，可以再看一遍。";
            $("again").hidden = !skipped;
        }
        $("yes").hidden = $("no").hidden = done;
        $("undo").disabled = !store.order.length;
        // 环境色来自当前海报，慢慢换
        const last = ambient.lastElementChild;
        if (top && last?.dataset.id !== top.title_id) {
            const glow = picture(top.backdrop_url, "");
            glow.dataset.id = top.title_id;
            ambient.append(glow);
            glow.animate([{ opacity: 0 }, { opacity: 1 }], { duration: last && !reduced() ? 700 : 0 }).finished.then(() => { while (ambient.firstElementChild !== glow && ambient.contains(glow)) ambient.firstElementChild.remove(); }, () => {});
        }
        if (done) ambient.replaceChildren();
    }

    function renderLiked(added) {
        const liked = store.order.filter(id => store.votes[id] > 0).map(id => items.find(item => item.title_id === id)).filter(Boolean).reverse();
        $("liked").hidden = !liked.length;
        const before = new Map([...shelf.children].map(node => [node.dataset.id, node]));
        const places = new Map([...before].map(([id, node]) => [id, node.getBoundingClientRect().left]));
        shelf.replaceChildren(...liked.map(item => before.get(item.title_id) || (() => {
            const link = el("a", "picks-thumb");
            if (item.detail_url) link.href = item.detail_url;
            else {
                link.href = "#";
                link.addEventListener("click", event => { event.preventDefault(); window.openShowPreview?.(item, link); });
            }
            link.setAttribute("aria-label", item.title);
            link.dataset.id = item.title_id;
            link.append(picture(item.backdrop_url, ""), el("span", "picks-scrim"), ...titleMark(item, "picks-thumb"));
            return link;
        })()));
        if (!reduced() && added) for (const node of shelf.children) {
            const from = places.get(node.dataset.id);
            if (from === undefined) node.animate([{ opacity: 0, transform: "scale(0.86)" }, { opacity: 1, transform: "none" }], { duration: 420, easing: SPRING });
            else node.animate([{ transform: `translateX(${from - node.getBoundingClientRect().left}px)` }, { transform: "none" }], { duration: 420, easing: SPRING });
        }
        const top = Object.entries(weights()).filter(([, value]) => value >= 2).sort((a, b) => b[1] - a[1]).slice(0, 3).map(([genre]) => genre);
        $("taste").textContent = top.length ? `更常喜欢${top.join("、")}，后面会多出现一些` : "";
    }

    // ------------------------------------------------------------ 拖动
    const topCard = () => deck.querySelector('.picks-card[data-depth="0"]:not(.is-leaving)');
    const threshold = () => Math.min(180, deck.offsetWidth * 0.24);

    // value: -1 … 1，到达 ±1 时松手即生效；后面的卡、按钮和意图标记都跟着它走
    function setDrag(value) {
        root.style.setProperty("--pull", Math.min(1, Math.abs(value)).toFixed(3));
        root.style.setProperty("--yes", Math.max(0, Math.min(1, value)).toFixed(3));
        root.style.setProperty("--no", Math.max(0, Math.min(1, -value)).toFixed(3));
    }

    let drag = null;
    deck.addEventListener("pointerdown", event => {
        const card = event.target.closest(".picks-card");
        if (event.button || !card || card !== topCard()) return;
        const box = card.getBoundingClientRect();
        // 抓下半张时反向倾斜，像真的捏着那个角
        drag = { card, id: event.pointerId, x: event.clientX, y: event.clientY, dx: 0, dy: 0, tilt: event.clientY > box.top + box.height / 2 ? -1 : 1, trail: [[event.timeStamp, event.clientX]], moved: false };
    });
    window.addEventListener("pointermove", event => {
        if (!drag || event.pointerId !== drag.id) return;
        drag.dx = event.clientX - drag.x;
        drag.dy = event.clientY - drag.y;
        if (!drag.moved) {
            if (Math.abs(drag.dx) < 6) return;
            drag.moved = true;
            drag.card.setPointerCapture(event.pointerId);
            drag.card.classList.add("is-dragging");
        }
        drag.trail.push([event.timeStamp, event.clientX]);
        if (drag.trail.length > 6) drag.trail.shift();
        drag.card.style.transform = pose(drag);
        setDrag(drag.dx / threshold());
    });
    const pose = ({ dx, dy, tilt }) => `translate3d(${dx}px, ${dy * 0.25}px, 0) rotate(${reduced() ? 0 : (dx / deck.offsetWidth) * 9 * tilt}deg)`;
    function release(event) {
        if (!drag || event.pointerId !== drag.id) return;
        const state = drag;
        drag = null;
        if (!state.moved) { if (event.type === "pointerup") openCard(state.card); return; }
        state.card.classList.remove("is-dragging");
        const [time, x] = state.trail[0];
        const speed = (event.clientX - x) / Math.max(1, event.timeStamp - time);
        const fling = Math.abs(speed) > 0.55 && Math.sign(speed) === Math.sign(state.dx);
        if (event.type === "pointerup" && (Math.abs(state.dx) > threshold() || fling)) decide(state.dx > 0 ? 1 : -1, state, Math.abs(speed));
        else { state.card.style.transform = ""; setDrag(0); }
    }
    window.addEventListener("pointerup", release);
    window.addEventListener("pointercancel", release);

    // ------------------------------------------------------------ 选择
    const exit = (vote, tilt = 1) => `translate3d(${vote * (deck.offsetWidth * 0.5 + innerWidth * 0.55)}px, 24px, 0) rotate(${vote * 14 * tilt}deg)`;

    function decide(vote, from = null, speed = 0) {
        const card = topCard();
        if (!card) return;
        const item = card.item;
        store.votes[item.title_id] = vote;
        store.order = [...store.order.filter(id => id !== item.title_id), item.title_id];
        save();
        queue.shift();
        rank();
        card.classList.add("is-leaving", vote > 0 ? "is-liked" : "is-skipped");
        card.inert = true;
        const start = from ? pose(from) : "none";
        const leave = reduced()
            ? card.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 160, fill: "forwards" })
            : card.animate([{ transform: start }, { transform: exit(vote, from?.tilt) }], { duration: Math.max(240, 460 - speed * 120), easing: from ? "cubic-bezier(0.2, 0.6, 0.4, 1)" : "cubic-bezier(0.5, 0, 0.6, 1)", fill: "forwards" });
        leave.finished.then(() => card.remove(), () => card.remove());
        const button = vote > 0 ? $("yes") : $("no");
        if (!reduced()) button.animate([{ scale: 1 }, { scale: 0.88, offset: 0.3 }, { scale: 1.08, offset: 0.65 }, { scale: 1 }], { duration: 420, easing: "ease-out" });
        const focused = card.contains(document.activeElement);
        renderDeck();
        renderLiked(vote > 0);
        if (focused) topCard()?.focus({ preventScroll: true });
        $("live").textContent = `${vote > 0 ? "已喜欢" : "不喜欢"}《${item.title}》${queue[0] ? `，下一部《${queue[0].title}》` : ""}`;
    }

    function undo() {
        const id = store.order.pop();
        const item = items.find(entry => entry.title_id === id);
        if (!item) { delete store.votes[id]; save(); renderDeck(); return; }
        const vote = store.votes[id];
        delete store.votes[id];
        save();
        for (const card of deck.querySelectorAll(".is-leaving")) card.remove();
        queue.unshift(item);
        renderDeck();
        renderLiked(true);
        const card = topCard();
        // renderDeck 把新节点放在最底层，撤销回来的要在最上面
        deck.append(card);
        if (!reduced()) card.animate([{ transform: exit(vote) }, { transform: "none" }], { duration: 460, easing: SPRING });
        $("live").textContent = `已撤销，回到《${item.title}》`;
    }

    function openCard(card) {
        const item = card.item;
        window.openShowPreview?.(item, card);
    }

    $("yes").addEventListener("click", () => decide(1));
    $("no").addEventListener("click", () => decide(-1));
    $("undo").addEventListener("click", undo);
    document.addEventListener("keydown", event => {
        if (root.dataset.state !== "play" || event.defaultPrevented || event.metaKey || event.ctrlKey || event.altKey || document.querySelector(".modal.show, .offcanvas.show, .dropdown-menu.show") || event.target.closest?.("input, textarea, select, [role=menu]")) return;
        if (event.key === "ArrowRight") decide(1);
        else if (event.key === "ArrowLeft") decide(-1);
        else if (event.key === "Backspace" && store.order.length) undo();
        else if (event.key === "Enter" && event.target === topCard()) openCard(event.target);
        else return;
        event.preventDefault();
    });

    // ------------------------------------------------------------ 开关
    function show(state) {
        root.dataset.state = state;
        $("intro").hidden = state !== "intro";
        $("play").hidden = state !== "play";
        $("menu").hidden = state !== "play";
    }

    async function start() {
        const button = $("on");
        button.disabled = true;
        try {
            if (!items.length) items = await loadItems();
            const seen = new Set(store.order);
            queue = items.filter(item => !seen.has(item.title_id));
            if (store.order.length) rank(0);
            store.enabled = true;
            save();
            show("play");
            deck.replaceChildren();
            deck.classList.add("is-still"); // 首次出现整叠一起进场，不逐张落位
            renderDeck();
            void deck.offsetWidth;
            deck.classList.remove("is-still");
            renderLiked(false);
            if (!reduced()) $("play").animate([{ opacity: 0, transform: "translateY(16px) scale(0.985)" }, { opacity: 1, transform: "none" }], { duration: 520, easing: SPRING });
        } catch {
            show("intro");
            window.showAppToast?.("没有读到片单，请稍后再试。", "danger");
        } finally {
            button.disabled = false;
        }
    }

    $("on").addEventListener("click", start);
    $("again").addEventListener("click", () => {
        store.order = store.order.filter(id => store.votes[id] > 0);
        for (const id of Object.keys(store.votes)) if (store.votes[id] < 0) delete store.votes[id];
        start();
    });
    $("restart").addEventListener("click", () => {
        const previous = JSON.stringify(store);
        store = { enabled: true, votes: {}, order: [] };
        start();
        window.showAppToast?.("已重新开始", "success", { label: "撤销", run: () => { store = JSON.parse(previous); start(); } });
    });
    $("off").addEventListener("click", () => {
        store = { enabled: false, votes: {}, order: [] };
        try { localStorage.removeItem(KEY); } catch { /* 同上 */ }
        queue = [];
        items = [];
        shelf.replaceChildren();
        deck.replaceChildren();
        ambient.replaceChildren();
        show("intro");
        window.showAppToast?.("已关闭推荐，偏好已从这台设备清除");
    });

    if (store.enabled) start(); else show("intro");
})();
