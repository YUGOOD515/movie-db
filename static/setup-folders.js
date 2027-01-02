// 首次引导只暂存选择，交给 /setup/save 一次写入。路径和名称均来自网盘。
window.createSetupFolders = (root, changed) => {
    const selected = new Map();
    const logos = new Map();
    let preferred = "";
    function remember(name, logo, recent = true) {
        if (!name || name === "*") return;
        if (logo) logos.set("/" + name, logo);
        if (recent) preferred = "/" + name;
    }
    const mount = root.querySelector("[data-mount]");
    const cols = root.querySelector("[data-cols]");
    const tray = root.querySelector("[data-tray]");
    const hint = root.querySelector("[data-suggestions]");
    const calm = matchMedia("(prefers-reduced-motion: reduce)");
    const nameOf = path => path.split("/").at(-1);
    const media = /^(电影|影片|剧集|电视剧|动漫|动画|纪录片|综艺|movies?|tv|series|anime)/i;
    let request = 0;
    const el = (tag, cls, text) => {
        const node = document.createElement(tag);
        node.className = cls;
        if (text != null) node.textContent = text;
        if (tag === "button") node.type = "button";
        return node;
    };
    function animate(node, frames, duration, delay = 0) {
        if (!calm.matches) node.animate(frames, {
            duration, delay, fill: "backwards", easing: "cubic-bezier(.16,1,.3,1)",
        });
    }
    function state(path) {
        if (selected.has(path)) return "on";
        for (const parent of selected.keys()) {
            if (path.startsWith(parent + "/")) return "in";
            if (parent.startsWith(path + "/")) return "part";
        }
        return "off";
    }
    function syncRow(row) {
        const value = state(row.dataset.path);
        row.dataset.pick = value;
        const check = row.querySelector(".folder-hit");
        check.setAttribute("aria-checked", value === "part" ? "mixed" : String(value !== "off"));
        check.setAttribute("aria-disabled", String(value === "in"));
        check.title = value === "in" ? "已随上级目录选中" : nameOf(row.dataset.path);
    }
    function toggle(path, from) {
        if (state(path) === "in") return;
        if (!selected.delete(path)) {
            for (const child of selected.keys()) {
                if (child.startsWith(path + "/")) selected.delete(child);
            }
            selected.set(path, true);
        }
        cols.querySelectorAll(".folder-row").forEach(syncRow);
        renderTray(selected.has(path) ? from : null, path);
        changed();
    }
    function fly(from, target) {
        if (calm.matches) return;
        const a = from.getBoundingClientRect(), b = target.getBoundingClientRect();
        const ghost = el("span", "folder-ghost", from.textContent);
        ghost.style.left = a.left + "px";
        ghost.style.top = a.top + "px";
        document.body.append(ghost);
        const x = b.left - a.left, y = b.top - a.top;
        ghost.animate([
            {transform:"none", opacity:1},
            {transform:`translate(${x / 2}px,${y / 2 - 36}px) scale(.96)`, opacity:1},
            {transform:`translate(${x}px,${y}px) scale(.86)`, opacity:0},
        ], {duration:520, easing:"cubic-bezier(.4,0,.2,1)"}).finished.then(() => ghost.remove());
    }
    function renderTray(from, fresh) {
        const previous = new Map([...tray.children].map(n => [n.dataset.path, n.getBoundingClientRect().top]));
        root.querySelector("[data-picked]").hidden = !selected.size;
        hint.hidden = !!selected.size;
        root.querySelector("[data-count]").textContent = `已选 ${selected.size} 个`;
        tray.replaceChildren();
        for (const [path, auto] of selected) {
            const item = el("li", "");
            item.dataset.path = path;
            const label = el("div", "text-truncate");
            label.title = path;
            label.append(el("b", "d-block text-truncate", nameOf(path)),
                el("small", "d-block text-truncate", path.slice(1, path.lastIndexOf("/")).replaceAll("/", " / ") || "整个网盘"));
            const mode = el("button", "folder-switch");
            mode.setAttribute("role", "switch");
            mode.setAttribute("aria-checked", String(auto));
            mode.setAttribute("aria-label", "自动导入 " + path);
            mode.onclick = () => {
                selected.set(path, !selected.get(path));
                mode.setAttribute("aria-checked", String(selected.get(path)));
            };
            const remove = el("button", "icon-btn");
            remove.setAttribute("aria-label", "移除 " + path);
            remove.append(window.appIcon("x"));
            remove.onclick = () => toggle(path);
            item.append(label, mode, remove);
            tray.append(item);
            if (path === fresh && from) {
                item.scrollIntoView({block:"nearest", inline:"nearest"});
                fly(from, label);
                animate(item, [{opacity:0}, {opacity:1}], 300, 300);
            } else if (previous.has(path)) {
                const dy = previous.get(path) - item.getBoundingClientRect().top;
                if (dy) animate(item, [{transform:`translateY(${dy}px)`}, {transform:"none"}], 380);
            }
        }
    }
    function rowFor(folder) {
        const row = el("div", "folder-row");
        row.dataset.path = folder.path;
        const hit = el("button", "folder-hit");
        hit.setAttribute("role", "checkbox");
        const box = el("span", "folder-box");
        box.append(window.appIcon("check"));
        const name = el("span", "text-truncate", folder.name);
        hit.append(box, name);
        hit.onclick = () => toggle(folder.path, name);
        const arrow = el("button", "icon-btn folder-peek");
        arrow.setAttribute("aria-label", "查看 " + folder.name + " 的子目录");
        arrow.setAttribute("aria-expanded", "false");
        arrow.append(window.appIcon("chevron-right"));
        arrow.onclick = () => peek(row);
        row.append(hit, arrow);
        syncRow(row);
        return row;
    }
    function suggest(col) {
        hint.replaceChildren();
        const rows = [...col.children].filter(row => row.dataset.path && media.test(nameOf(row.dataset.path)));
        if (rows.length) {
            const pick = el("button", "btn folder-pick", `选中这 ${rows.length} 个`);
            pick.onclick = () => {
                for (const row of rows) {
                    if (state(row.dataset.path) === "off") toggle(row.dataset.path, row.querySelector(".text-truncate"));
                }
            };
            hint.append(el("strong", "", "推荐目录"), el("p", "", rows.map(row => nameOf(row.dataset.path)).join("、")), pick);
        }
        if (mount.value) {
            const whole = el("button", "btn onboard-link", "选择整个网盘");
            whole.onclick = () => toggle(mount.value);
            hint.append(whole);
        }
        return rows[0];
    }
    async function browse(path) {
        const response = await fetch(root.dataset.url + "?" + new URLSearchParams({path}), {cache:"no-store"});
        const data = await response.json();
        if (!response.ok || !Array.isArray(data.folders)) throw new Error(data.error || "无法读取目录");
        return data.folders;
    }
    function failure(col, error, retry) {
        const button = el("button", "btn onboard-link", "重试");
        button.onclick = retry;
        col.replaceChildren(el("p", "small text-body-secondary", error.message || "无法读取目录"), button);
    }
    async function column(path, parent, focus = false) {
        const col = el("div", "folder-column");
        cols.append(col);
        col.append(el("div", "folder-loading"));
        animate(col, [{opacity:0, transform:"translateX(-18px)"}, {opacity:1, transform:"none"}], 380);
        if (parent) cols.scrollTo({left:cols.scrollWidth, behavior:calm.matches ? "auto" : "smooth"});
        try {
            const entries = await browse(path);
            if (!col.isConnected) return;
            col.replaceChildren(...entries.map(rowFor));
            if (!entries.length) col.append(el("p", "small text-body-secondary", "没有子目录"));
            [...col.children].slice(0, 12).forEach((row, i) =>
                animate(row, [{opacity:0, transform:"translateY(6px)"}, {opacity:1, transform:"none"}], 300, i * 22));
            if (focus && parent.contains(document.activeElement)) col.querySelector(".folder-hit")?.focus();
            if (!parent) {
                const first = suggest(col);
                if (first) peek(first);
            }
        } catch (error) {
            if (col.isConnected) failure(col, error, () => { col.remove(); column(path, parent, focus); });
        }
    }
    function peek(row, focus = false) {
        const col = row.parentElement, open = row.classList.contains("open");
        while (col.nextElementSibling) col.nextElementSibling.remove();
        for (const item of col.querySelectorAll(".open")) {
            item.classList.remove("open");
            item.querySelector(".folder-peek").setAttribute("aria-expanded", "false");
        }
        if (open) return;
        row.classList.add("open");
        row.querySelector(".folder-peek").setAttribute("aria-expanded", "true");
        column(row.dataset.path, row, focus);
    }
    cols.onkeydown = event => {
        const row = event.target.closest(".folder-row");
        if (!row || !event.key.startsWith("Arrow")) return;
        event.preventDefault();
        const col = row.parentElement;
        if (event.key === "ArrowRight" && !row.classList.contains("open")) return peek(row, true);
        const target = {
            ArrowDown: row.nextElementSibling, ArrowUp: row.previousElementSibling,
            ArrowLeft: col.previousElementSibling?.querySelector(".open"), ArrowRight: col.nextElementSibling,
        }[event.key];
        target?.querySelector(".folder-hit")?.focus();
    };
    mount.onchange = () => {
        cols.replaceChildren();
        hint.replaceChildren();
        root.querySelector("[data-mount-icon]").replaceChildren(logos.get(mount.value)?.cloneNode(true) || window.appIcon("folder"));
        column(mount.value, null);
    };
    async function open() {
        const id = ++request;
        const last = preferred || mount.value;
        mount.disabled = true;
        mount.replaceChildren();
        window.syncSelect(mount);
        hint.replaceChildren();
        const loading = el("div", "folder-loading");
        cols.replaceChildren(loading);
        try {
            const entries = await browse("/");
            if (id !== request) return;
            if (!entries.length) throw new Error("没有可用的网盘，请检查连接。");
            mount.replaceChildren(...entries.map(entry => new Option(entry.name, entry.path)));
            if (entries.some(entry => entry.path === last)) mount.value = last;
            preferred = "";
            mount.disabled = entries.length === 1;
            window.syncSelect(mount);
            mount.onchange();
        } catch (error) {
            if (id === request) {
                loading.className = "folder-column";
                failure(loading, error, open);
            }
        }
    }
    return {open, selected, remember};
};
