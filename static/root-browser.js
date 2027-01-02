// 设置页和手动关联页的目录选择器，和首次引导同一套规则：点名称选中（可多选），点箭头看下级，
// 选中上级后下级自动包含在内。已添加的目录显示为已选、不能重复添加。
//   roots()   返回已添加的目录路径
//   onChoose(paths, automatic, merged)   merged 是被新选上级包含、应一并移除的已有目录；返回 false 时弹窗保留
window.createRootBrowser = (roots, onChoose) => {
    const browser = document.getElementById("root-browser");
    const $ = selector => browser.querySelector(selector);
    const tree = $("[data-root-folders]"), automatic = $("[data-root-automatic]"), choose = $("[data-root-choose]"), target = $("[data-root-target]");
    const reduced = () => matchMedia("(prefers-reduced-motion: reduce)").matches;
    const nameOf = path => path.split("/").filter(Boolean).pop() || path;
    const selected = new Set();
    let request = 0;
    const el = (tag, classes = "", text = "") => {
        const node = document.createElement(tag);
        node.className = classes;
        node.textContent = text;
        if (tag === "button") node.type = "button";
        return node;
    };

    function state(path) {
        const added = roots();
        if (selected.has(path)) return "on";
        if (added.includes(path)) return "added";
        const all = [...selected, ...added];
        if (all.some(parent => path.startsWith(`${parent}/`))) return "in";
        return all.some(child => child.startsWith(`${path}/`)) ? "part" : "off";
    }

    function sync() {
        for (const row of tree.querySelectorAll(".folder-row")) {
            const value = state(row.dataset.path), fixed = value === "in" || value === "added";
            const hit = row.querySelector(".folder-hit");
            row.dataset.pick = value === "added" ? "in" : value;
            hit.setAttribute("aria-checked", value === "part" ? "mixed" : String(value !== "off"));
            hit.setAttribute("aria-disabled", String(fixed));
            row.querySelector(".folder-note").textContent = value === "added" ? "已添加" : value === "in" ? "已包含" : "";
        }
        const names = [...selected].map(nameOf), merged = covered().map(nameOf);
        choose.disabled = !selected.size;
        choose.textContent = selected.size > 1 ? `添加 ${selected.size} 个目录` : "添加目录";
        target.textContent = merged.length ? `会合并已添加的${merged.map(name => `「${name}」`).join("")}` : names.length ? names.join("、") : "点名称选择，点箭头查看下级";
    }
    const covered = () => roots().filter(path => [...selected].some(parent => path.startsWith(`${parent}/`)));

    function toggle(path) {
        if (["in", "added"].includes(state(path))) return;
        if (!selected.delete(path)) {
            for (const child of selected) if (child.startsWith(`${path}/`)) selected.delete(child);
            selected.add(path);
        }
        sync();
    }

    function rowFor(folder, depth) {
        const item = el("li");
        const row = el("div", "folder-row");
        row.dataset.path = folder.path;
        row.style.setProperty("--depth", depth);
        const peek = el("button", "icon-btn folder-peek");
        peek.append(window.appIcon("chevron-right"));
        peek.setAttribute("aria-label", `查看 ${folder.name} 的下级目录`);
        peek.setAttribute("aria-expanded", "false");
        peek.addEventListener("click", () => expand(item, folder, depth));
        const hit = el("button", "folder-hit");
        hit.setAttribute("role", "checkbox");
        const box = el("span", "folder-box");
        box.append(window.appIcon("check"));
        hit.append(box, el("span", "text-truncate flex-grow-1", folder.name), el("span", "folder-note"));
        hit.addEventListener("click", () => toggle(folder.path));
        row.append(peek, hit);
        item.append(row);
        return item;
    }

    async function expand(item, folder, depth, force) {
        const peek = item.querySelector(".folder-peek");
        const open = force ?? peek.getAttribute("aria-expanded") !== "true";
        peek.setAttribute("aria-expanded", String(open));
        let list = item.querySelector("ul");
        if (!open) {
            if (!list) return;
            const from = list.offsetHeight;
            const done = () => { if (peek.getAttribute("aria-expanded") === "false") list.hidden = true; };
            if (reduced()) return done();
            list.animate([{ height: `${from}px`, opacity: 1 }, { height: "0px", opacity: 0 }], { duration: 180, easing: "ease-out" }).finished.then(done, done);
            return;
        }
        if (list?.dataset.ready) { list.hidden = false; grow(list); return; }
        list?.remove();
        list = el("ul", "folder-children list-unstyled mb-0");
        item.append(list);
        await fill(list, folder.path, depth + 1);
    }

    function grow(list) {
        if (reduced()) return;
        list.animate([{ height: "0px", opacity: 0 }, { height: `${list.offsetHeight}px`, opacity: 1 }], { duration: 260, easing: "cubic-bezier(.16,1,.3,1)" });
    }

    async function fill(list, path, depth) {
        const id = request;
        const loading = el("li", "folder-message");
        loading.style.setProperty("--depth", depth);
        loading.append(el("span", "spinner-border spinner-border-sm"), el("span", "", "读取中…"));
        list.replaceChildren(loading);
        try {
            const response = await fetch(`${browser.dataset.browseUrl}?${new URLSearchParams({ path })}`, { cache: "no-store" });
            const data = await response.json();
            if (id !== request) return;
            if (!response.ok) throw new Error(data.error || "无法读取目录");
            list.replaceChildren(...data.folders.map(folder => rowFor(folder, depth)));
            if (!data.folders.length) { loading.replaceChildren(el("span", "", "没有下级目录")); list.append(loading); }
            list.dataset.ready = "1";
            sync();
            if (depth) grow(list);
        } catch (error) {
            if (id !== request) return;
            const retry = el("button", "btn btn-sm chip-btn", "重试");
            retry.addEventListener("click", () => fill(list, path, depth));
            loading.replaceChildren(el("span", "", error.message), retry);
        }
    }

    tree.addEventListener("keydown", event => {
        const row = event.target.closest(".folder-row");
        if (!row || !event.key.startsWith("Arrow")) return;
        event.preventDefault();
        const rows = [...tree.querySelectorAll(".folder-row")].filter(node => node.offsetParent);
        const peek = row.querySelector(".folder-peek"), open = peek.getAttribute("aria-expanded") === "true";
        let next = null;
        if (event.key === "ArrowDown") next = rows[rows.indexOf(row) + 1];
        else if (event.key === "ArrowUp") next = rows[rows.indexOf(row) - 1];
        else if (event.key === "ArrowRight") { if (!open) peek.click(); else next = row.parentElement.querySelector("ul .folder-row"); }
        else if (open) peek.click();
        else next = row.parentElement.parentElement.closest("li")?.querySelector(".folder-row");
        next?.querySelector(".folder-hit").focus();
    });

    choose.addEventListener("click", async () => {
        if (!selected.size) return;
        choose.disabled = true;
        const id = request;
        const saved = await onChoose([...selected], automatic.checked, covered());
        if (request !== id) return;
        if (saved !== false) bootstrap.Modal.getInstance(browser)?.hide();
        else choose.disabled = false;
    });

    // path 是网盘挂载（/夸克网盘）时只列这个网盘；"/" 先列出全部网盘。logo 为可选的图片节点
    return (path, { logo = null, title = "" } = {}) => {
        request += 1;
        selected.clear();
        automatic.checked = true;
        const mark = $("[data-root-logo]");
        mark.replaceChildren(logo || window.appIcon(path === "/" ? "hard-drive" : "folder"));
        $("[data-root-heading]").textContent = title || (path === "/" ? "全部网盘" : nameOf(path));
        delete tree.dataset.ready;
        sync();
        bootstrap.Modal.getOrCreateInstance(browser).show();
        fill(tree, path, 0);
    };
};
